package app.bodi.core.live

import app.bodi.core.Bodi
import app.bodi.core.action.Picture
import app.bodi.core.agent.Tools.str
import app.bodi.core.reflex.Intent
import app.bodi.core.reflex.Reflex
import app.bodi.core.safety.Untrusted
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject

/** The loudspeaker and the card. Called on the thread [Live] runs on. */
interface Stage {
    /** Adds sound to what is being played: 16-bit, 24,000 samples a second. */
    fun play(pcm: ByteArray)
    /** Drops everything not yet played. */
    fun hush()
    /** Whether anything is still being heard from the loudspeaker. */
    val playing: Boolean
    /** Another app is making sound, so a "yes" may be somebody in a video. */
    val othersPlaying: Boolean
    fun heard(words: String)
    /** The next words of what Bodi is saying. [first] starts a new answer. */
    fun said(words: String, first: Boolean)
    /** The line is open, and both can talk. */
    fun open()
    /** The conversation is over. [problem] is why, if it was not meant to end, in words to say aloud. */
    fun closed(problem: String?)
    /** What happened, for finding faults. It may quote things, which must be taken out before it is kept. */
    fun note(what: String) = Unit
}

/** What a live conversation can have done on the phone. */
interface Hands {
    /** What the model should know before it starts. With [personal] that includes what the user has told Bodi. */
    fun briefing(personal: Boolean): String
    suspend fun use(name: String, input: JsonObject): Result
    /** Gives the user's answer to a question. False if nothing is being asked. */
    fun reply(words: String): Boolean
    fun stop()
    fun locked(): Boolean
    fun log(asked: String, answer: String)

    class Result(val text: String, val picture: Picture? = null)
}

/**
 * A spoken conversation in which Bodi listens, talks and works at the same time.
 *
 * One connection carries both voices and everything the model does, so nothing waits its turn: sound
 * from the microphone keeps going out while a voice comes back and the phone is being used.
 *
 * All of it runs on [scope]'s thread. Only [Line] calls in from elsewhere, through a queue.
 */
class Live(
    private val scope: CoroutineScope,
    private val line: Line,
    private val hands: Hands,
    private val stage: Stage,
    private var voice: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val models: List<String> = GeminiLine.MODELS,
    /** Lets a new conversation carry on from the last one. */
    private var handle: String? = null,
) {
    /** A question for the user that some work is waiting on. */
    private class Question(val text: String, val yesNo: Boolean) {
        /** Set once it has been said aloud. A "yes" from before that was to something else. */
        var voiced = false
        /** The model has been told to ask it. */
        var told = false
    }

    /** Something the model has to hear about its work: how it ended, or what it needs to know. */
    private sealed interface News { val text: String }
    private class Ended(override val text: String) : News
    private class Asks(val question: Question) : News {
        override val text = "Ask them ${if (question.yesNo) "exactly " else ""}this, then call answered with what they say: “${question.text}”"
    }

    private class Work { var job: Job? = null; /** The tool call waiting to hear. */ var ear: CompletableDeferred<News>? = null }

    /** A call, and the connection it came on. A later connection knows nothing of it. */
    private class Asked(val call: LiveCall, val on: Int)

    private val events = Channel<Pair<Int, LiveEvent>>(Channel.UNLIMITED)
    private val running = ArrayList<Job>()
    private val lane = Mutex()
    private var wire: Wire? = null
    /** Goes up with every connection, so words from an old one are ignored. */
    private var number = 0
    private var ready = false
    private var dialled = 0L
    private var wasReady = false
    private var over = false
    private var attempt = 0
    private var search = true
    private var personal = false
    private var retries = 0
    /** Sound from before the line opened, or while it was down. */
    private val waiting = ArrayDeque<ByteArray>()

    private var question: Question? = null
    private val works = ArrayList<Work>()
    private var current: Work? = null
    /** News that no tool call was waiting for, as when a question was answered with the buttons. */
    private var unheard: News? = null

    /** What they are saying now, or last said. */
    private var utterance = StringBuilder()
    private var utteranceOver = true
    private var stopped = false
    private val recent = ArrayDeque<String>()
    private var answer = StringBuilder()
    private var speaking = false
    private var lastActive = clock()
    /** When the model last did anything. A television in the room can keep it listening, but not for ever. */
    private var lastAnswer = clock()

    val busy get() = works.isNotEmpty()
    /** So that the next conversation remembers this one. Not from a locked phone, which starts fresh. */
    val carryOver get() = handle?.takeIf { personal }

    fun start() {
        personal = !hands.locked()
        connect()
        running += scope.launch { for ((from, e) in events) if (!over && from == number) on(e) }
        running += scope.launch { while (isActive) { delay(TICK_MS); tick() } }
    }

    private fun connect() {
        val mine = ++number
        dialled = clock()
        ready = false
        val setup = LiveSetup(models[attempt.coerceAtMost(models.lastIndex)], LiveTools.PROMPT + "\n\n" + hands.briefing(personal), LiveTools.ALL, voice, search, handle.takeIf { personal })
        wire = line.open(setup) { events.trySend(mine to it) }
        running += scope.launch { delay(OPENS_MS); if (mine == number && !ready && !over) lost(0, "") }
    }

    /** Sound from the microphone: 16-bit, 16,000 samples a second. */
    fun hear(pcm: ByteArray) {
        if (over) return
        if (ready) wire?.sound(pcm) else { waiting += pcm; while (waiting.sumOf { it.size } > HELD_BYTES) waiting.removeFirst() }
    }

    /** Something typed instead of said. */
    fun type(text: String) {
        if (over) return
        lastActive = clock()
        begin(); utterance.append(text); utteranceOver = true
        question?.voiced = true
        if (ready) wire?.words(text) else whenReady += text
    }
    private val whenReady = ArrayList<String>()

    fun end(problem: String? = null) {
        if (over) return
        finishTurn()
        over = true
        if (busy || question != null) { hands.stop(); works.toList().forEach { it.job?.cancel() } }
        wire?.close(); wire = null
        stage.hush()
        running.toList().forEach { it.cancel() }
        stage.closed(problem)
    }

    /** Work needs an answer from the user. The question goes out as the result of whatever the model asked for. */
    fun ask(text: String, yesNo: Boolean) {
        val q = Question(text, yesNo)
        question = q
        current?.let { news(it, Asks(q)) }
    }
    fun settled() { question = null; lastActive = clock() }

    /** Something the model did not ask for but the user should hear. */
    fun tell(text: String) { running += scope.launch { push(text) } }

    /** What the user has said lately, for judging whether they really mentioned someone. */
    fun lately() = (recent + utterance.toString()).joinToString(". ")

    /** The user has just told Bodi, in these words, to remember something. */
    fun askedToRemember() = REMEMBER.containsMatchIn(lately().takeLast(400))

    private fun on(e: LiveEvent) {
        when (e) {
            LiveEvent.Ready -> {
                stage.note("line open after ${clock() - dialled} ms"); ready = true; wasReady = true; lastActive = clock(); lastAnswer = clock()
                while (waiting.isNotEmpty()) wire?.sound(waiting.removeFirst())
                whenReady.forEach { wire?.words(it) }; whenReady.clear()
                stage.open()
            }
            is LiveEvent.Voice -> { lastActive = clock(); modelActs(); question?.let { if (it.told) it.voiced = true }; speaking = true; stage.play(e.pcm) }
            is LiveEvent.Said -> { modelActs(); stage.said(e.text, first = answer.isEmpty()); answer.append(e.text) }
            is LiveEvent.Heard -> heard(e.text)
            LiveEvent.Interrupted -> { speaking = false; stage.hush(); finishTurn() }
            LiveEvent.TurnOver -> { speaking = false; retries = 0; finishTurn(); yesWithoutModel() }
            is LiveEvent.Calls -> { lastActive = clock(); modelActs(); e.calls.forEach(::call) }
            is LiveEvent.Handle -> handle = e.value
            is LiveEvent.Closed -> lost(e.code, e.reason)
        }
    }

    // ---- What they say ---------------------------------------------------------------------

    private fun begin() {
        if (!utteranceOver) return
        utterance.toString().trim().let { if (it.isNotEmpty()) { recent += it; while (recent.size > 5) recent.removeFirst() } }
        utterance = StringBuilder(); utteranceOver = false; stopped = false
    }

    private fun heard(piece: String) {
        if (piece.isBlank() && utterance.isEmpty()) return
        lastActive = clock()
        begin()
        utterance.append(piece)
        val words = utterance.toString().trim()
        stage.heard(words)
        // Stopping is too important to wait for the model to think about it.
        if (!stopped && busy && Reflex.understand(words) == Intent.Stop) running += scope.launch {
            delay(STOP_MS)
            if (utterance.toString().trim() == words) { stopped = true; halt() }
        }
    }

    /** The model has begun to answer, so whatever comes next is a new sentence. */
    private fun modelActs() { utteranceOver = true; lastAnswer = clock() }

    private fun finishTurn() {
        if (answer.isEmpty()) return
        val asked = utterance.toString().trim()
        if (asked.isNotEmpty()) hands.log(asked, answer.toString().trim())
        answer = StringBuilder()
    }

    /** The Stop button. */
    fun stopWork() = halt()

    private fun halt() {
        hands.stop(); stage.hush()
        question = null; unheard = null
        works.toList().forEach { it.job?.cancel() }
    }

    // ---- What it does ----------------------------------------------------------------------

    private fun call(call: LiveCall) {
        val c = Asked(call, number)
        stage.note("asked for ${call.name}")
        when (call.name) {
            "stop" -> { halt(); reply(c, "Stopped.") }
            "goodbye" -> { reply(c, "Ending."); running += scope.launch { waitForSilence(); end() } }
            "answered" -> running += scope.launch { answered(c) }
            else -> begin(c)
        }
        running.removeAll { it.isCompleted }
    }

    private fun begin(c: Asked) {
        question?.let { return reply(c, "Not done, because the user has not answered this yet: “${it.text}” Ask them, then call answered.") }
        // Never runs the same thing twice because the model missed how the first one ended.
        unheard?.let { unheard = null; return reply(c, "This call was not run. First, here is how the last thing ended: ${it.text}") }
        val w = Work()
        works += w
        listen(w, c)
        w.job = scope.launch(start = CoroutineStart.LAZY) {
            var end = "Stopped before it was finished."
            try {
                lane.withLock {
                    current = w
                    val r = hands.use(c.call.name, c.call.input)
                    // Pictures travel on their own, so one gets a moment to arrive before being spoken of.
                    r.picture?.let { wire?.picture(it); delay(PICTURE_MS) }
                    end = r.text
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                end = "Something went wrong with that, so it stopped there."
            } finally {
                works -= w; lastActive = clock()
                news(w, Ended(end))
            }
        }.also { it.start() }
    }

    /** Gives the next news of [w] to the model as the result of [c]. */
    private fun listen(w: Work, c: Asked) {
        val ear = CompletableDeferred<News>().also { w.ear = it }
        running += scope.launch { val n = ear.await(); if (n is Asks) n.question.told = true; reply(c, n.text) }
    }

    private fun news(w: Work, n: News) {
        w.ear?.let { w.ear = null; it.complete(n); return }
        if (over) return
        unheard = n
        // It may be about to ask. If not, it is told.
        running += scope.launch { delay(LATE_MS); if (unheard === n) { unheard = null; if (n is Asks) n.question.told = true; push(n.text) } }
    }

    private suspend fun answered(c: Asked) {
        val words = c.call.input.str("answer").orEmpty()
        unheard?.let { unheard = null; if (it is Asks) it.question.told = true; return reply(c, it.text) }
        val q = question
        val w = current?.takeIf { it in works } ?: return reply(c, "Nothing is waiting for an answer.")
        if (q == null) return listen(w, c)
        val no = Bodi.isNo(words)
        if (q.yesNo && !no) {
            // The model's word is not enough, because a web page could have put it up to this. The user has to have been heard.
            if (stage.othersPlaying) return reply(c, "Something else is playing out loud, so this needs their finger. Ask them to press Yes or No on the screen.")
            withTimeoutOrNull(HEARD_MS) { while (question === q && !saidYes(q)) delay(50) }
            // The buttons may have been quicker.
            if (question === q && !saidYes(q)) return reply(c, "No clear yes was heard, so nothing was done. Ask again, and tell them to say yes or no.")
        }
        if (!q.yesNo && words.isBlank()) return reply(c, "Say what they answered.")
        listen(w, c)
        if (question === q) { question = null; hands.reply(if (!q.yesNo) words else if (no) "no" else "yes") }
    }

    private fun saidYes(q: Question) = q.voiced && Bodi.isYes(utterance.toString().trim())

    /** They clearly said yes, but the model moved on without passing it on. */
    private fun yesWithoutModel() {
        val q = question ?: return
        if (q.yesNo && saidYes(q) && !stage.othersPlaying) { question = null; hands.reply("yes") }
    }

    private fun reply(c: Asked, text: String) {
        if (over) return
        lastActive = clock()
        stage.note("${c.call.name}: $text")
        if (c.on == number && ready) wire?.answer(c.call, text) else running += scope.launch { push(text) }
    }

    /** Tells the model something between turns. It counts as speaking to it, so it waits for a gap. */
    private suspend fun push(text: String) {
        withTimeoutOrNull(GAP_MS) { while (speaking || !ready || !utteranceOver) delay(50) }
        if (!over && ready) wire?.words("<app>${Untrusted.fence(text)}</app>")
    }

    private suspend fun waitForSilence() { delay(TICK_MS); withTimeoutOrNull(10_000) { while (speaking || stage.playing) delay(50) } }

    // ---- Keeping the line open ---------------------------------------------------------------

    private fun tick() {
        if (over) return
        // The phone has been locked since, and whoever is talking now may not be its owner.
        if (personal && hands.locked()) { personal = false; handle = null; recent.clear(); wire?.close(); stage.hush(); return connect() }
        if (stage.playing || speaking || busy || question != null || !ready) { lastActive = clock(); lastAnswer = clock(); return }
        // With a video on, most of what it hears is not for it. "Hey Bodi" or the orb brings it back.
        if (stage.othersPlaying && clock() - lastAnswer > ASIDE_MS) return end()
        if (clock() - lastActive > QUIET_MS || clock() - lastAnswer > UNANSWERED_MS) end()
    }

    private fun lost(code: Int, reason: String) {
        stage.note("line closed, $code $reason")
        wire?.close(); speaking = false
        val why = reason.lowercase()
        val key = code == 401 || code == 403 || "api key" in why || "api_key" in why || "permission denied" in why || "unauthenticated" in why
        val used = code == 429 || "quota" in why || "exhausted" in why || "rate limit" in why || "billing" in why
        when {
            key -> end("Your Gemini key isn't being accepted. Please check it in Bodi's settings.")
            // A place in an old conversation that has been forgotten, or that the server will not go back to.
            !wasReady && handle != null -> { handle = null; connect() }
            !wasReady && "voice" in why && voice != GeminiLine.VOICE -> { voice = GeminiLine.VOICE; connect() }
            // Searching the web has its own limits, and talking matters more.
            !wasReady && search && code != 0 -> { search = false; connect() }
            used -> end("Your Gemini key has used all it is allowed for now. Google sets that limit, and it resets with time.")
            !wasReady && code != 0 && attempt < models.lastIndex -> { attempt++; connect() }
            wasReady && ++retries <= 3 -> running += scope.launch { delay(300L * retries * retries); if (!over) connect() }
            code == 0 -> end("I can't reach the internet right now.")
            else -> end("Gemini's live voice isn't working right now.")
        }
    }

    private companion object {
        const val TICK_MS = 500L
        const val OPENS_MS = 10_000L
        const val QUIET_MS = 25_000L
        const val ASIDE_MS = 12_000L
        const val UNANSWERED_MS = 90_000L
        const val STOP_MS = 350L
        const val PICTURE_MS = 400L
        const val LATE_MS = 1_500L
        const val HEARD_MS = 2_500L
        const val GAP_MS = 8_000L
        /** About ten seconds of sound. */
        const val HELD_BYTES = 320_000
        val REMEMBER = Regex("\\b(?:remember|don'?t forget|keep in mind|make a note|my name is|call me|know that)\\b", RegexOption.IGNORE_CASE)
    }
}
