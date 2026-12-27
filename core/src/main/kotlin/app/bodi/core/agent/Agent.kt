package app.bodi.core.agent

import app.bodi.core.action.Approver
import app.bodi.core.action.DoneStep
import app.bodi.core.action.Phone
import app.bodi.core.action.Step
import app.bodi.core.action.StepRunner
import app.bodi.core.agent.Tools.int
import app.bodi.core.agent.Tools.str
import app.bodi.core.agent.Tools.strings
import app.bodi.core.llm.Llm
import app.bodi.core.llm.LlmException
import app.bodi.core.llm.Reply
import app.bodi.core.llm.Message
import app.bodi.core.llm.Part
import app.bodi.core.llm.Request
import app.bodi.core.llm.Role
import app.bodi.core.llm.Stop
import app.bodi.core.llm.ToolSpec
import app.bodi.core.live.Hands
import app.bodi.core.safety.PrivateApps
import app.bodi.core.safety.RiskGate
import app.bodi.core.safety.Untrusted
import app.bodi.core.screen.Board
import app.bodi.core.screen.ScreenSnapshot
import app.bodi.core.screen.ScreenWriter
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import java.util.concurrent.ConcurrentLinkedQueue

/** The person: what Bodi says to them and how it hears back. */
interface Human : Approver {
    /** A question that needs an answer in words. Null if they did not answer. */
    suspend fun ask(question: String): String?

    /** Whether the last question got any answer at all. Silence is not a yes, but it is not a no either. */
    val answered: Boolean get() = true

    /** The phone is locked, so nothing may be touched until its owner is back. */
    val locked: Boolean get() = false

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

/** PAUSED means it can be picked up again from where it stopped. */
enum class Ending { DONE, DECLINED, FAILED, PAUSED }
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
    /** After this many trips to the model, the user is asked whether to go on, because each one costs them money. */
    private val checkInEvery: Int = 40,
    /** When the conversation grows past this, it restarts from a short summary. */
    private val contextLimit: Int = llm.contextLimit,
    private val notebook: Notebook = Notebook { "Not available." },
    /** Called as a long task moves along, so it can be picked up again if anything cuts it off. */
    private val keep: (Unfinished) -> Unit = {},
    /** What is known about the app on this screen, if it has not been given yet. */
    private val hints: (ScreenSnapshot) -> String = { "" },
    /** Looks something up. Also given what the user has said. */
    private val web: suspend (JsonObject, String) -> String = { _, _ -> "Not available." },
    private val tools: List<ToolSpec> = Tools.ALL,
    /** What the user has really said, if [Agent.run] is given a request in somebody else's words. */
    private val theirs: (() -> String)? = null,
    private val most: Int = MOST,
    /** Runs a tool that is not about the screen. Null if there is none called that. */
    private val skill: suspend (String, JsonObject) -> Hands.Result? = { _, _ -> null },
) {
    private val interjections = ConcurrentLinkedQueue<String>()

    /** Something the user said while a task is running. It reaches the model with the next result. */
    fun interject(words: String) { interjections.add(words) }

    suspend fun run(request: String, alreadyDone: List<DoneStep> = emptyList(), coach: Boolean = false, context: String = "", earlier: Unfinished? = null): Outcome {
        interjections.clear()
        val interrupted = { if (human.locked) "the phone was locked" else if (interjections.isNotEmpty()) "the user spoke" else null }
        val runner = StepRunner(phone, gate, interrupted, human)
        val done = ArrayList(alreadyDone)
        // Everything that must outlive the conversation with the model, including what the user has said
        // since the start, so a restart never goes back to a plan they have changed.
        var kept = earlier ?: Unfinished(request = request, done = alreadyDone.map(::summary))
        var screen = phone.screen()
        fun opening() = opening(request, screen, kept, coach, context, resumed = earlier != null)
        var messages = opening()
        var calls = 0
        var repeatable = earlier == null
        var lastMove: Pair<List<Step>, Int>? = null
        var repeats = 0
        var truncated = 0
        var board: Board? = null
        var boardIn = ""
        var failing = false
        var urged = false
        fun save() = keep(kept.safeToKeep())
        fun isLong() = calls >= 3 || kept.left.isNotEmpty() || earlier != null
        fun end(e: Ending, words: String): Outcome { if (e == Ending.PAUSED) save(); return Outcome(e, words, done, calls, repeatable) }

        while (true) {
            if (calls >= checkInEvery && coach) return end(Ending.FAILED, "Let's stop there for now. Ask me again when you want to go on.")
            if (calls >= most) return end(Ending.PAUSED, "That was a long one, so I've stopped there.")
            if (calls > 0 && calls % checkInEvery == 0 && !human.approve("This is a long one, and I'm still going. Shall I carry on?", null)) return end(Ending.PAUSED, "I've stopped there.")
            calls++
            val reply = think(messages, patient = calls > 3)
            when (reply.stop) {
                Stop.REFUSED -> return end(Ending.FAILED, "I'm not able to help with that one.")
                Stop.TRUNCATED -> {
                    if (++truncated > 1) return end(Ending.FAILED, "I got tangled up on that. Could you say it a different way?")
                    screen = phone.screen()
                    messages = opening()
                    continue
                }
                Stop.PAUSED -> { messages = messages + reply.message; continue }
                else -> Unit
            }

            messages = messages + reply.message
            if (reply.toolCalls.isEmpty()) {
                // They may have spoken during the last sentence; that still counts.
                // One failed try is no reason to hand it back, least of all to someone who can't see the screen.
                if (failing && !urged && interjections.isEmpty() && !reply.text.trimEnd().endsWith('?')) {
                    urged = true; failing = false; screen = phone.screen()
                    messages = messages + Message(Role.USER, "${Knowhow.KEEP_GOING}\n${show(screen)}")
                    continue
                }
                val late = drain() ?: return end(Ending.DONE, reply.text.ifBlank { "Done." })
                repeatable = false
                kept = kept.hearing(late)
                screen = phone.screen()
                messages = messages + Message(Role.USER, "<user>${late}</user>\n${show(screen)}")
                continue
            }

            val results = ArrayList<Part>()
            var read = false
            var moved = false
            for (call in reply.toolCalls) {
                // The screen the model saw is gone once a first call has acted on it.
                val result: Part.ToolResult = if (moved && (call.name == "act" || call.name == "read_all")) {
                    Part.ToolResult(call.id, "Skipped: the screen changed after your previous call. Decide again from the new screen.", isError = true)
                } else when (call.name) {
                    "act" -> {
                        val steps = try { Tools.steps(call.input, board.takeIf { screen.packageName == boardIn }) } catch (e: Tools.BadInput) {
                            results += Part.ToolResult(call.id, "Nothing was done: ${e.message}", isError = true); continue
                        }
                        val move = steps to screen.structureHash
                        // Waiting again for a slow upload is patience, not going round in circles.
                        repeats = if (move == lastMove && steps.none { it is Step.WaitFor || it is Step.WaitChange }) repeats + 1 else 0
                        lastMove = move
                        if (repeats >= 3) return end(Ending.FAILED, "I'm going round in circles here, so I've stopped. Want to show me, or try another way?")
                        human.status(statusFor(steps))
                        val batch = runner.run(steps, screen, theirs?.invoke() ?: (listOf(request) + kept.said).joinToString(". "))
                        moved = true
                        failing = batch.stopped != null && !batch.declined && "refused" !in batch.stopped
                        done += batch.done
                        kept = kept.copy(done = (kept.done + batch.done.map(::summary)).takeLast(Unfinished.DONE))
                        // Written down at once, so that nothing cut off here is ever sent or posted twice.
                        if (isLong() && batch.done.any { it.gated }) save()
                        screen = batch.screen
                        if (batch.declined && interjections.isEmpty()) {
                            return if (human.answered) end(Ending.DECLINED, "Okay, I've left it.") else end(Ending.PAUSED, "I didn't hear a yes, so I stopped before doing that.")
                        }
                        if (human.locked) {
                            if (!unlocked()) return end(Ending.PAUSED, "Your phone is locked, so I've stopped.")
                            screen = phone.screen()
                        }
                        val head = if (batch.declined) "The user said no to that, and told you what they want instead." else if (batch.stopped == null) "All ${steps.size} done." else "Did ${batch.done.size} of ${steps.size}, then stopped. ${batch.stopped}."
                        val picture = if (batch.done.isNotEmpty() && Shown.wantsPicture(steps, screen) && !human.locked && !isHidden(screen)) phone.picture(screen, board = board.takeIf { screen.packageName == boardIn }) else null
                        val nudge = if (repeats >= 1) "\nYou already tried exactly this on this screen. Do something different." else ""
                        val other = if (batch.stopped != null && !batch.declined && nudge.isEmpty()) "\n${Knowhow.WAYS_ROUND}" else ""
                        Part.ToolResult(call.id, "$head$nudge$other\n${Shown.changes(batch.moves, privateApps)}${show(screen)}${hints(screen)}", picture, isError = batch.stopped != null)
                    }
                    "look" -> {
                        repeatable = false
                        human.status("Looking")
                        read = true
                        val s = phone.screen()
                        try { Tools.board(call.input)?.let { board = it; boardIn = s.packageName } } catch (e: Tools.BadInput) { results += Part.ToolResult(call.id, "${e.message}", isError = true); continue }
                        if (s.packageName != boardIn) board = null
                        val picture = if (human.locked || isHidden(s)) null else phone.picture(s, Tools.part(call.input, s), board)
                        if (picture != null) screen = s
                        Part.ToolResult(call.id, if (picture == null) "This screen can't be photographed." else "The screen now. ${Shown.MARKED}\n${show(s)}", picture, isError = picture == null)
                    }
                    "read_all" -> {
                        read = true
                        val words = if (privateApps.isPrivate(screen)) null else writer.inFull(screen, call.input.int("ref"))
                        // Strangers' words, like everything else on a screen.
                        Part.ToolResult(call.id, words?.let { "<screen>\n${Untrusted.fence(it)}\n</screen>" } ?: "There is nothing to read there.", isError = words == null)
                    }
                    "web" -> {
                        repeatable = false
                        human.status("Searching the web")
                        Part.ToolResult(call.id, web(call.input, theirs?.invoke() ?: (listOf(request) + kept.said).joinToString(". ")))
                    }
                    "keep_track" -> {
                        call.input.strings("left")?.let { kept = kept.planning(it) }
                        call.input.str("note")?.takeIf { it.isNotBlank() }?.let { kept = kept.noting(it) }
                        Part.ToolResult(call.id, "Kept.")
                    }
                    "ask_user" -> {
                        repeatable = false
                        val question = call.input.str("question")
                        val answer = question?.let { human.ask(it) }
                        if (!answer.isNullOrBlank()) kept = kept.hearing(answer, "$answer (when asked: $question)")
                        Part.ToolResult(call.id, if (answer.isNullOrBlank()) "No answer." else "<user>$answer</user>")
                    }
                    "remind" -> {
                        repeatable = false
                        val set = reminders.remind(call.input.str("about").orEmpty(), call.input.str("when").orEmpty())
                        Part.ToolResult(call.id, if (set == null) "That time was not understood. Try a form like: tomorrow at 9am" else "Reminder set for $set.", isError = set == null)
                    }
                    "remember" -> { repeatable = false; Part.ToolResult(call.id, notebook.offer(call.input.str("fact").orEmpty())) }
                    else -> skill(call.name, call.input).let { r ->
                        repeatable = false
                        if (r?.picture != null) read = true
                        Part.ToolResult(call.id, r?.text ?: "There is no such tool.", r?.picture, isError = r == null)
                    }
                }
                results += result
            }
            drain()?.let { repeatable = false; kept = kept.hearing(it); results += Part.Text("The user just said: <user>$it</user>") }
            // Not every service says how much it read, so it is also estimated, at about four letters a token.
            val size = maxOf(reply.inputTokens + reply.outputTokens, (messages.sumOf(::letters) + results.sumOf(::letters)) / 4)
            if (size > contextLimit * 3 / 4) results += Part.Text(Prompts.NEARLY_FULL)
            messages = messages + Message(Role.USER, results)
            // Something just read in full, or seen in a picture, gets one more turn so it can be used or noted.
            if (size > contextLimit && (!read || size > contextLimit * 3 / 2)) messages = opening()
            if (isLong()) save()
        }
    }

    private fun Unfinished.hearing(words: String, change: String = words) = copy(said = said + words, changes = changes + change)

    /** A long task is worth waiting for the connection to come back. A short one is quicker to ask for again. */
    private suspend fun think(messages: List<Message>, patient: Boolean): Reply {
        var heard = false
        for (pause in if (patient) WAITS else emptyList()) {
            try {
                return llm.ask(Request(Prompts.AGENT, messages, tools)) { heard = true; human.hear(it) }
            } catch (e: LlmException) {
                // Once words have been spoken, trying again would say them twice.
                if (!e.retryable || heard) throw e
                human.status("Waiting for the connection")
                delay(pause)
            }
        }
        return llm.ask(Request(Prompts.AGENT, messages, tools), human::hear)
    }

    /** Waits for the owner to unlock the phone. False if they don't. */
    private suspend fun unlocked(): Boolean {
        human.status("Unlock your phone and I'll carry on")
        return withTimeoutOrNull(UNLOCK_MS) { while (human.locked) delay(1000); true } ?: false
    }

    private fun opening(
        request: String, screen: ScreenSnapshot, kept: Unfinished, coach: Boolean, context: String, resumed: Boolean,
    ): List<Message> = listOf(
        Message(Role.USER, buildString {
            if (coach) append(Prompts.COACH).append("\n\n")
            if (context.isNotBlank()) append(context).append("\n\n")
            append("<user>").append(request).append("</user>\n")
            if (kept.changes.isNotEmpty()) append("Since then they said, newest last: <user>").append(kept.changes.joinToString(". ") { Untrusted.fence(it) }).append("</user>\n")
            if (kept.done.isNotEmpty()) append("Already done: ").append(kept.done.joinToString("; ") { Untrusted.fence(it) }).append(". Carry on from the current screen.\n")
            if (kept.left.isNotEmpty() || kept.notes.isNotEmpty()) {
                append("<notes>\n")
                if (kept.left.isNotEmpty()) append("Left to do: ").append(kept.left.joinToString("; ") { Untrusted.fence(it) }).append('\n')
                kept.notes.forEach { append("Note: ").append(Untrusted.fence(it)).append('\n') }
                append("</notes>\n")
            }
            if (resumed) append("You were stopped part-way and some time has passed, so see where things stand first. Never send or post anything a second time.\n")
            append(show(screen)).append(hints(screen))
        }),
    )

    private fun letters(m: Message) = m.parts.sumOf(::letters)
    private fun letters(p: Part) = (p as? Part.Text)?.text?.length ?: (p as? Part.ToolResult)?.text?.length ?: 0

    private fun drain(): String? = generateSequence { interjections.poll() }.toList().takeIf { it.isNotEmpty() }?.joinToString(". ")

    private fun isHidden(s: ScreenSnapshot) = Shown.hidden(s, privateApps)

    private fun show(s: ScreenSnapshot) = Shown.of(s, privateApps, writer)

    private fun summary(d: DoneStep) = Shown.summary(d)

    private fun statusFor(steps: List<Step>) = Shown.status(steps)

    private companion object {
        val WAITS = listOf(5_000L, 15_000L, 30_000L)
        const val UNLOCK_MS = 10 * 60_000L
        /** However well it seems to go, something is wrong by then. */
        const val MOST = 160
    }
}
