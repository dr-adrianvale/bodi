package app.bodi.core.agent

import app.bodi.core.action.Approver
import app.bodi.core.action.DoneStep
import app.bodi.core.action.Phone
import app.bodi.core.action.Step
import app.bodi.core.action.StepRunner
import app.bodi.core.action.Target
import app.bodi.core.agent.Tools.str
import app.bodi.core.llm.Llm
import app.bodi.core.llm.Message
import app.bodi.core.llm.Part
import app.bodi.core.llm.Request
import app.bodi.core.llm.Role
import app.bodi.core.llm.Stop
import app.bodi.core.safety.PrivateApps
import app.bodi.core.safety.Redactor
import app.bodi.core.safety.RiskGate
import app.bodi.core.safety.Untrusted
import app.bodi.core.screen.ScreenSnapshot
import app.bodi.core.screen.ScreenWriter
import kotlinx.coroutines.channels.Channel

/** The person: what Bodi says to them and how it hears back. */
interface Human : Approver {
    /** A question that needs an answer in words. Null if they did not answer. */
    suspend fun ask(question: String): String?

    /** Words arriving live. Implementations speak them sentence by sentence. */
    fun hear(textChunk: String)

    /** A short note on what is happening, shown on the overlay. */
    fun status(text: String)
}

fun interface Reminders {
    /** Returns a spoken confirmation such as "tomorrow at 9:00", or null if [whenText] made no sense. */
    suspend fun remind(about: String, whenText: String): String?
}

fun interface Notebook {
    /** Offers to remember [fact] and returns what came of it. */
    suspend fun offer(fact: String): String
}

enum class Ending { DONE, DECLINED, FAILED }
/** [repeatable] is false when the result depended on more than the steps, so replaying them would not do the job again. */
class Outcome(val ending: Ending, val spoken: String, val steps: List<DoneStep>, val modelCalls: Int, val repeatable: Boolean)

class Agent(
    private val llm: Llm,
    private val phone: Phone,
    private val human: Human,
    private val reminders: Reminders,
    private val gate: RiskGate = RiskGate(),
    private val privateApps: PrivateApps = PrivateApps(),
    private val writer: ScreenWriter = ScreenWriter(),
    private val maxModelCalls: Int = 30,
    /** When the conversation grows past this, it restarts from a short summary. */
    private val contextLimit: Int = llm.contextLimit,
    private val notebook: Notebook = Notebook { "Not available." },
) {
    private val interjections = Channel<String>(Channel.UNLIMITED)

    /** Something the user said while a task is running. It reaches the model with the next result. */
    fun interject(words: String) { interjections.trySend(words) }

    suspend fun run(request: String, alreadyDone: List<DoneStep> = emptyList(), coach: Boolean = false, context: String = ""): Outcome {
        while (interjections.tryReceive().isSuccess) Unit
        val runner = StepRunner(phone, gate, human)
        val done = ArrayList(alreadyDone)
        var screen = phone.screen()
        var messages = opening(request, screen, done, coach, context)
        var calls = 0
        var repeatable = true
        // Everything said since the start, so a restart never goes back to a plan the user has changed.
        val changes = ArrayList<String>()
        fun restart() = opening(request, screen, done, coach, context, changes)
        var lastMove: Pair<List<Step>, Int>? = null
        var repeats = 0
        var truncated = 0
        fun end(e: Ending, words: String) = Outcome(e, words, done, calls, repeatable)

        while (calls < maxModelCalls) {
            calls++
            val reply = llm.ask(Request(Prompts.AGENT, messages, Tools.ALL), human::hear)
            when (reply.stop) {
                Stop.REFUSED -> return end(Ending.FAILED, "I'm not able to help with that one.")
                Stop.TRUNCATED -> {
                    if (++truncated > 1) return end(Ending.FAILED, "I got tangled up on that. Could you say it a different way?")
                    screen = phone.screen()
                    messages = restart()
                    continue
                }
                Stop.PAUSED -> { messages = messages + reply.message; continue }
                else -> Unit
            }

            messages = messages + reply.message
            if (reply.toolCalls.isEmpty()) {
                // They may have spoken during the last sentence; that still counts.
                val late = drain() ?: return end(Ending.DONE, reply.text.ifBlank { "Done." })
                repeatable = false
                changes += late
                screen = phone.screen()
                messages = messages + Message(Role.USER, "<user>${late}</user>\n${show(screen)}")
                continue
            }

            val results = ArrayList<Part>()
            var moved = false
            for (call in reply.toolCalls) {
                // The screen the model saw is gone once a first call has acted on it.
                val result: Part.ToolResult = if (moved && call.name == "act") {
                    Part.ToolResult(call.id, "Skipped: the screen changed after your previous call. Decide again from the new screen.", isError = true)
                } else when (call.name) {
                    "act" -> {
                        val steps = try { Tools.steps(call.input) } catch (e: Tools.BadInput) {
                            results += Part.ToolResult(call.id, "Nothing was done: ${e.message}", isError = true); continue
                        }
                        val move = steps to screen.structureHash
                        repeats = if (move == lastMove) repeats + 1 else 0
                        lastMove = move
                        if (repeats >= 3) return end(Ending.FAILED, "I'm going round in circles here, so I've stopped. Want to show me, or try another way?")
                        human.status(statusFor(steps))
                        val batch = runner.run(steps, screen, request)
                        moved = true
                        done += batch.done
                        screen = batch.screen
                        if (batch.declined) return end(Ending.DECLINED, "Okay, I've left it.")
                        val head = if (batch.stopped == null) "All ${steps.size} done." else "Did ${batch.done.size} of ${steps.size}, then stopped. ${batch.stopped}."
                        val nudge = if (repeats >= 1) "\nYou already tried exactly this on this screen. Do something different." else ""
                        Part.ToolResult(call.id, "$head$nudge\n${show(screen)}", isError = batch.stopped != null)
                    }
                    "look" -> {
                        repeatable = false
                        human.status("Looking")
                        val s = phone.screen()
                        val picture = if (isHidden(s)) null else phone.picture()
                        Part.ToolResult(call.id, if (picture == null) "This screen can't be photographed." else "The screen now:", picture, isError = picture == null)
                    }
                    "ask_user" -> {
                        repeatable = false
                        val question = call.input.str("question")
                        val answer = question?.let { human.ask(it) }
                        if (!answer.isNullOrBlank()) changes += "$answer (when asked: $question)"
                        Part.ToolResult(call.id, if (answer.isNullOrBlank()) "No answer." else "<user>$answer</user>")
                    }
                    "remind" -> {
                        repeatable = false
                        val set = reminders.remind(call.input.str("about").orEmpty(), call.input.str("when").orEmpty())
                        Part.ToolResult(call.id, if (set == null) "That time was not understood. Try a form like: tomorrow at 9am" else "Reminder set for $set.", isError = set == null)
                    }
                    "remember" -> { repeatable = false; Part.ToolResult(call.id, notebook.offer(call.input.str("fact").orEmpty())) }
                    else -> Part.ToolResult(call.id, "There is no such tool.", isError = true)
                }
                results += result
            }
            drain()?.let { repeatable = false; changes += it; results += Part.Text("The user just said: <user>$it</user>") }
            messages = messages + Message(Role.USER, results)
            // Not every service says how much it read, so it is also estimated, at about four letters a token.
            if (maxOf(reply.inputTokens + reply.outputTokens, messages.sumOf(::letters) / 4) > contextLimit) messages = restart()
        }
        return end(Ending.FAILED, "This is taking longer than it should, so I've stopped where I am.")
    }

    private fun opening(
        request: String, screen: ScreenSnapshot, done: List<DoneStep>, coach: Boolean, context: String, changes: List<String> = emptyList(),
    ): List<Message> = listOf(
        Message(Role.USER, buildString {
            if (coach) append(Prompts.COACH).append("\n\n")
            if (context.isNotBlank()) append(context).append("\n\n")
            append("<user>").append(request).append("</user>\n")
            if (changes.isNotEmpty()) append("Since then they said, newest last: <user>").append(changes.joinToString(". ")).append("</user>\n")
            if (done.isNotEmpty()) append("Already done: ").append(done.takeLast(40).joinToString("; ") { summary(it) }).append(". Carry on from the current screen.\n")
            append(show(screen))
        }),
    )

    private fun letters(m: Message) = m.parts.sumOf { (it as? Part.Text)?.text?.length ?: (it as? Part.ToolResult)?.text?.length ?: 0 }

    private fun drain(): String? = generateSequence { interjections.tryReceive().getOrNull() }.toList().takeIf { it.isNotEmpty() }?.joinToString(". ")

    private fun isHidden(s: ScreenSnapshot) = privateApps.isPrivate(s) || Redactor.showsSecret(s)

    private fun show(s: ScreenSnapshot) = "<screen>\n" + when {
        privateApps.isPrivate(s) -> "${s.appName} is a private app. Its contents are hidden from you and you cannot operate it. The user must do this part."
        // The tag is what separates strangers' words from the user's, so nothing on screen may forge it.
        else -> Untrusted.fence(writer.write(s))
    } + "\n</screen>"

    private fun summary(d: DoneStep): String {
        val on = d.selector?.label?.take(40)?.let(Untrusted::fence)?.ifBlank { null }?.let { " “$it”" }.orEmpty()
        return when (val s = d.step) {
            is Step.Tap -> "pressed$on"
            is Step.LongPress -> "held$on"
            is Step.Type -> "typed “${s.text.take(80)}”" + if (s.submit) " and submitted" else ""
            is Step.Scroll -> "scrolled ${s.direction.name.lowercase()}"
            is Step.Press -> "went ${s.key.name.lowercase()}"
            is Step.OpenApp -> "opened ${s.name}"
            is Step.OpenUrl -> "opened ${s.url.take(80)}"
            is Step.Wait -> "waited"
        }
    }

    private fun statusFor(steps: List<Step>) = when (val s = steps.first()) {
        is Step.OpenApp -> "Opening ${s.name}"
        is Step.OpenUrl -> "Opening a page"
        is Step.Type -> "Typing"
        is Step.Scroll -> "Looking further"
        is Step.Tap -> (s.target as? Target.Words)?.let { "Pressing ${it.words}" } ?: "Working"
        else -> "Working"
    }
}
