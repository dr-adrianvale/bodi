package app.bodi.core.live

import app.bodi.core.Bodi
import app.bodi.core.action.Picture
import app.bodi.core.agent.Knowhow
import app.bodi.core.agent.Tools.str
import app.bodi.core.reflex.Intent
import app.bodi.core.reflex.Reflex
import app.bodi.core.safety.Untrusted
import app.bodi.core.skill.Skills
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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/** The loudspeaker and the card. Called on the thread [Live] runs on. */
interface Stage {
    /** Adds sound to what is being played: 16-bit, 24,000 samples a second. */
    fun play(pcm: ByteArray)
    /** Drops everything not yet played. */
    fun hush()
    /** All the sound of this sentence has come. */
    fun ended() = Unit
    /** Stops the voice where it is, or lets it go on from there. */
    fun hold(on: Boolean) = Unit
    /** Whether anything is still being heard from the loudspeaker. */
    val playing: Boolean
    /** Another app is making sound, so a "yes" may be somebody in a video. */
    val othersPlaying: Boolean
    fun heard(words: String)
    /** Lets what is playing be heard, or shuts it out again. Returns why that can't be done, or null. */
    fun overhear(on: Boolean): String? = "That can't be heard here."
    /** Words from what is playing, growing as they come. */
    fun overheard(words: String) = Unit
    /** The next words of what Bodi is saying. [first] starts a new answer. */
    fun said(words: String, first: Boolean)
    /** The line is open, and both can talk. */
    fun open()
    /** They have said goodbye while something is being finished, so the microphone closes, or opens again for a question. */
    fun rest(on: Boolean) = Unit
    /** The line dropped, and is being opened again. [open] follows when it is back. */
    fun reconnecting() = Unit
    /** The conversation is over. [problem] is why, if it was not meant to end, in words to say aloud. */
    fun closed(problem: String?)
    /** What happened, for finding faults. It may quote things, which must be taken out before it is kept. */
    fun note(what: String) = Unit
}

/** What a live conversation can have done on the phone. */
interface Hands {
    /** What the model should know before it starts. With [personal] that includes what the user has told Bodi. */
    fun briefing(personal: Boolean): String
    /** What the model has been shown so far, which is what the item numbers in its next call mean. */
    fun sight(): Any? = null
    suspend fun use(name: String, input: JsonObject, sight: Any? = sight()): Result
    /** Gives the user's answer to a question, or null if they moved on without one. False if nothing is being asked. */
    fun reply(words: String?): Boolean
    /** They have asked for something else, so what is being done should stop at the next safe point. */
    fun overtake() = Unit
    /** What is left of a longer job, in its own words, or nothing. */
    fun left(): List<String> = emptyList()
    /** What is being done now is only waiting for something, so it may make way. */
    val waiting: Boolean get() = false
    /** Something goes on by itself, such as a game, so the conversation should too. */
    val engaged: Boolean get() = false
    /** This call touches neither the screen nor anything another call uses, so it needn't wait for one. */
    fun atOnce(name: String, input: JsonObject): Boolean = false
    /** A quick look at the screen, if watching it would help just now and may be done. */
    suspend fun glimpse(): Glimpse? = null
    /**
     * Words that may still be growing, and which ear they came [by]. With [still] nothing has been added for a moment.
     * What is plain, does no harm and can be undone is done at once, before the model has even heard the end.
     */
    fun overhear(words: String, by: String, still: Boolean) = Unit
    /** That sentence is over. */
    fun heardOut(by: String) = Unit
    fun stop()
    /** The conversation is over. What goes on by itself may go on. */
    fun leave() = stop()
    fun locked(): Boolean
    fun log(asked: String, answer: String)

    class Result(val text: String, val picture: Picture? = null, /** It was tried and did not work, though another way might. */ val stuck: Boolean = false, /** To be played first, before the model speaks. */ val sound: ByteArray? = null)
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
    private class Question(val text: String, val yesNo: Boolean, /** When it went up on the card. */ val at: Long, /** It is about something that goes on by itself, so nothing here waits for it. */ val beside: Boolean = false) {
        /** At which event it was first being said aloud, or 0. A "yes" from before that was to something else. */
        var voiced = 0
        /** The model has been told to ask it. */
        var told = false
    }

    /** Something the model has to hear about its work: how it ended, or what it needs to know. */
    private sealed interface News { val text: String }
    private class Ended(override val text: String) : News
    private class Asks(val question: Question) : News {
        override val text = "Ask them ${if (question.yesNo) "exactly " else ""}this, then call answered with what they say: “${question.text}”"
    }

    private class Work(val by: Asked, val at: Long, /** Goes in front of how it ended. */ val before: String, val sight: Any?) {
        var job: Job? = null
        /** The tool calls waiting to hear. */
        val ears = ArrayList<CompletableDeferred<News>>()
        var started = false
        /** Nobody needs to hear how it ended. */
        var dropped = false
    }

    /**
     * Something the model has yet to react to. A model can miss what it was told, or a line can lose it, and to the
     * person waiting that is just silence. So it is [nudge]d once, and after that the line is opened again and it is told [again].
     */
    private enum class Kind { WORDS, RESULT, CUT }
    private class Due(val nudge: () -> String, val again: () -> String, /** It is finishing a sentence, which is no reaction to this. */ val after: Int, var since: Long, val kind: Kind) { var nudged = 0L }

    /** A call, and the connection it came on. A later connection knows nothing of it. */
    private class Asked(val call: LiveCall, val on: Int, /** Calls that came together were meant to be separate. */ val batch: Int = 0)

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
    private var personal = false
    private var retries = 0
    /** Sound from before the line opened, or while it was down. */
    private val waiting = ArrayDeque<ByteArray>()

    private var question: Question? = null
    private val works = ArrayList<Work>()
    private var current: Work? = null
    /** News that no tool call was waiting for, as when a question was answered with the buttons. */
    private var unheard: Pair<Work, News>? = null
    private val refused = HashSet<String>()
    private var due: Due? = null
    /** How many things it has finished saying. */
    private var spoken = 0
    private var thinking = false
    private var cutBefore = false
    private var lastEvent = 0L
    /** When the server means to hang up, or 0. */
    private var leaveBy = 0L
    /** This connection has opened, not only an earlier one. */
    private var opened = false
    private var away = true
    private var tuned = true
    /** The phone has been used in this conversation, so they are in the middle of something. */
    private var handsOn = false
    private val news = ArrayList<String>()

    /** What they are saying now, or last said. */
    private var utterance = StringBuilder()
    private var utteranceOver = true
    private var stopped = false
    private val recent = ArrayDeque<String>()
    /** Counts what arrives, so that it is certain what came first. */
    private var now = 0
    /** When they began to speak, and at which event they were last heard. */
    private var begun = 0L
    private var heardAt = 0
    private var begunAt = 0
    private var answer = StringBuilder()
    /** What Bodi last said, all of it, and what they said yes to if a yes came next. Good for one question. */
    private var aloud = ""
    private var aloudAt = 0
    private var agreed: Pair<String, Long>? = null
    private var speaking = false
    private var lastActive = clock()
    /** When the model last did anything. A television in the room can keep it listening, but not for ever. */
    private var lastAnswer = clock()

    private val overhearing = Overhearing(clock)

    val busy get() = works.isNotEmpty()
    /** So that the next conversation remembers this one. Not from a locked phone, which starts fresh. */
    val carryOver get() = handle?.takeIf { personal }

    fun start() {
        personal = !hands.locked()
        connect()
        running += scope.launch { for ((from, e) in events) if (!over && from == number) on(e) }
        running += scope.launch { while (isActive) { delay(TICK_MS); tick() } }
        running += scope.launch { while (isActive) delay(if (watch()) GLIMPSE_MS else IDLE_MS) }
    }

    private fun connect() {
        val mine = ++number
        dialled = clock(); lastEvent = dialled
        ready = false; opened = false; thinking = false; speaking = false; leaveBy = 0
        val setup = LiveSetup(models[attempt.coerceAtMost(models.lastIndex)], LiveTools.PROMPT + "\n\n" + hands.briefing(personal), LiveTools.ALL, voice, handle.takeIf { personal }, tuned)
        wire = line.open(setup) { events.trySend(mine to it) }
        running += scope.launch { delay(OPENS_MS); if (mine == number && !ready && !over) lost(LATE, "no answer") }
    }

    /** Another app is recording the user. Nothing they say reaches the model, and nothing it says is heard. */
    var aside = false
        set(on) {
            if (field == on) return
            field = on
            if (on) deafen()
            // Without a little silence after it, the model could wait for the rest of the last sentence.
            if (on) { waiting.clear(); if (ready) wire?.sound(ByteArray(PAUSE_BYTES)); hush() }
            utteranceOver = true; lastActive = clock(); lastAnswer = clock()
        }

    // ---- Watching ----------------------------------------------------------------------------

    private val eyes = Eyes(clock)
    /** They asked to be watched with until then. */
    private var watchUntil = 0L

    /** Pictures of what is new on the screen go to the model by themselves, like a video call. They never make it speak. */
    private suspend fun watch(): Boolean {
        if (!ready || aside || !personal || leaving) { eyes.forget(); return false }
        val g = try { hands.glimpse() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        if (g == null) { eyes.forget(); return false }
        if (!eyes.worthSending(g.cells)) return true
        val on = number
        g.picture()?.let { if (ready && on == number && personal && !aside && !hands.locked()) wire?.picture(it) }
        return true
    }
    val watching get() = clock() < watchUntil

    /** Sound from the microphone: 16-bit, 16,000 samples a second. */
    fun hear(pcm: ByteArray) {
        if (leaving && question == null) return
        if (over || aside) return
        if (ready) wire?.sound(pcm) else { waiting += pcm; while (waiting.sumOf { it.size } > HELD_BYTES) waiting.removeFirst() }
    }

    /** Something typed instead of said. */
    fun type(text: String) {
        if (over) return
        lastActive = clock()
        overhearing.trust(); begin(); utterance.append(text); utteranceOver = true
        heardAt = now; question?.let { if (it.voiced == 0) it.voiced = now }; judge()
        owe(words())
        // After a drop, what they said last is told again anyway.
        if (ready) wire?.words(text) else if (!wasReady) whenReady += text
    }
    private val whenReady = ArrayList<String>()

    fun end(problem: String? = null) {
        if (over) return
        finishTurn()
        over = true
        if (busy || question != null) { hands.leave(); works.toList().forEach { it.job?.cancel() } }
        wire?.close(); wire = null
        hush()
        running.toList().forEach { it.cancel() }
        stage.closed(problem)
    }

    /** Work needs an answer from the user. The question goes out as the result of whatever the model asked for. */
    fun ask(text: String, yesNo: Boolean, beside: Boolean = false) {
        // They were asked this aloud a moment ago, for this person and in these words, and said yes. Once is enough.
        val yes = agreed.also { agreed = null }
        if (yesNo && yes != null && clock() - yes.second < AGREED_MS && Assent.covers(yes.first, text) && hands.reply("yes")) return stage.note("already agreed")
        // Whatever is answered next has to be the user's.
        deafen()
        if (leaving) stage.rest(false)
        val q = Question(text, yesNo, clock(), beside)
        question = q
        if (beside) { q.told = true; return tell("The goal being worked on needs them. ${Asks(q).text}") }
        current?.let { news(it, Asks(q)) }
    }
    fun settled() { question = null; lastActive = clock(); if (leaving) stage.rest(true) }

    // ---- Goodbye ------------------------------------------------------------------------------

    /** They have gone. What was begun is finished first, without listening. */
    private var leaving = false
    private var leftAt = 0L
    private fun unfinished() = busy || hands.left().isNotEmpty()
    private fun leave() {
        if (leaving || over) return
        if (!unfinished()) { running += scope.launch { waitForSilence(); end() }; return }
        leaving = true; leftAt = clock(); deafen(); stage.rest(true)
        tell("They have said goodbye and can't be heard any more. If you haven't said goodbye, do so in two or three words. Then finish what they asked for by yourself, without talking on the way, and then say in one short sentence how it ended. If something can't be done without them, leave it.")
    }

    /** Something the model did not ask for but the user should hear. */
    fun tell(text: String) {
        if (over) return
        news += text
        if (news.size == 1) running += scope.launch { push() }
    }

    /** What the user has said lately, for judging whether they really mentioned someone. */
    /** Which sentence of theirs is the latest. */
    val sentence get() = begun
    fun lately() = (recent + utterance.toString()).joinToString(". ")

    /** The user has just told Bodi, in these words, to remember something. */
    fun askedToRemember() = REMEMBER.containsMatchIn(lately().takeLast(400))

    private fun on(e: LiveEvent) {
        now++
        if (e !is LiveEvent.Heard) lastEvent = clock()
        when (e) {
            LiveEvent.Ready -> {
                stage.note("line open after ${clock() - dialled} ms"); ready = true; opened = true; lastActive = clock(); lastAnswer = clock()
                if (wasReady) caughtUp()
                wasReady = true
                while (waiting.isNotEmpty()) wire?.sound(waiting.removeFirst())
                whenReady.forEach { wire?.words(it) }; whenReady.clear()
                if (away) { away = false; stage.open() }
            }
            is LiveEvent.Voice -> if (!muted) { lastActive = clock(); modelActs(); question?.let { if (it.told && it.voiced == 0) it.voiced = now }; if (holding != null && !barged) hush(); speaking = true; if (!aside) stage.play(e.pcm) }
            is LiveEvent.Said -> if (!muted) { modelActs(); if (!aside) { stage.said(e.text, first = answer.isEmpty()); answer.append(e.text); overhearing.said(e.text) } }
            is LiveEvent.Heard -> heard(e.text)
            LiveEvent.Interrupted -> {
                muted = false; barged = false
                // Only the first time, or a noisy street would have it repeat itself for ever.
                if (utteranceOver && answer.isNotEmpty() && !cutBefore) { cutBefore = true; if (!DONE.containsMatchIn(answer)) owe(cutOff(answer.toString())) }
                val noise = utteranceOver && answer.isNotEmpty() && stage.playing
                pause(); if (noise) waitAndHear() else hush(); finishTurn(); lastAct = Long.MIN_VALUE / 2
            }
            LiveEvent.Paused -> { muted = false; barged = false; pause(); if (answer.isNotEmpty() && !answer.endsWith(" ")) { answer.append(' '); stage.said(" ", first = false) } }
            LiveEvent.TurnOver -> { muted = false; barged = false; pause(); retries = 0; val asks = answer.trimEnd().endsWith('?'); finishTurn(); yesWithoutModel(); if (overhearing.answered) deafen() else if (!asks) keepGoing() }
            is LiveEvent.Thinking -> thinking = e.on
            is LiveEvent.Calls -> { lastActive = clock(); modelActs(); e.calls.forEach(::call) }
            is LiveEvent.Dropped -> { refused += e.ids; works.filter { !it.started && it.by.call.id in e.ids }.forEach { it.dropped = true; it.job?.cancel() } }
            is LiveEvent.Leaving -> { stage.note("the server hangs up in ${e.ms} ms"); leaveBy = clock() + e.ms }
            is LiveEvent.Handle -> handle = e.value
            is LiveEvent.Closed -> lost(e.code, e.reason)
        }
    }

    /**
     * The server heard something and stopped the model. If those were words, they get the floor. If it was a door, a cough
     * or Bodi itself, the rest of the sentence has mostly arrived already, so after a moment it is finished.
     */
    private fun waitAndHear() {
        stage.hold(true); holding?.cancel()
        holding = scope.launch { delay(HOLD_MS); holding = null; if (!over) { stage.note("only a noise, so going on"); if (barged) { barged = false; if (++jumpy >= JUMPS) calm = clock() + CALM_MS }; stage.hold(false) } }.also { running += it }
    }
    private var holding: Job? = null

    /**
     * The phone itself heard the user begin to speak, which is well before the server can say so. Bodi stops in the
     * middle of the word and listens. If no words come it goes on from there, and after a few such mistakes in a noisy
     * place it leaves the judging to the server again.
     */
    fun theySpeak() {
        if (over || aside || leaving || overhearing.on || holding != null || clock() < calm || !(speaking || stage.playing)) return
        barged = speaking; stage.note("they are speaking"); waitAndHear()
    }
    /** Stopped here, but the server is still sending the rest. */
    private var barged = false
    /** They spoke over it, so the rest is not wanted. */
    private var muted = false
    private var jumpy = 0
    private var calm = 0L
    /** This place, or this phone's own echo, has been taken for them too often, so nothing is made of sounds for a while. */
    val calmly get() = clock() < calm

    /** Words from the phone's own recogniser, which is quicker than the server. They only ever start what is plain, and never answer a question. */
    fun quickly(words: String, still: Boolean) {
        if (over || aside || leaving || !ready || overhearing.on || overhearing.unsure || question != null || stage.othersPlaying) return
        if (words.isNotBlank()) { lastActive = clock(); if (holding != null) cut(); hands.overhear(words, "phone", still) }
        if (still) return hands.heardOut("phone")
        near = words
        running += scope.launch { delay(STILL_MS); if (!over && near == words && question == null) hands.overhear(words, "phone", still = true) }
    }
    private var near = ""
    /** Those were words, so what Bodi was saying is over. */
    private fun cut() { if (barged) muted = true; barged = false; jumpy = 0; hush() }
    private fun hush() { holding?.cancel(); holding = null; stage.hush() }

    // ---- What they say ---------------------------------------------------------------------

    private fun begin() {
        if (!utteranceOver) return
        utterance.toString().trim().let { if (it.isNotEmpty()) { recent += it; while (recent.size > 5) recent.removeFirst() } }
        hands.heardOut("server")
        utterance = StringBuilder(); utteranceOver = false; stopped = false; begun = clock(); begunAt = now; stuck = false; urged = 0
        if (answer.isNotEmpty()) { aloud = answer.toString(); aloudAt = now }
    }

    private fun heard(piece: String) {
        if (piece.isBlank() && utterance.isEmpty()) return
        lastActive = clock()
        if (overhearing.unsure) { val enough = overhearing.heard(piece); stage.overheard(overhearing.words); if (enough) deafen(); return }
        if (holding != null) cut()
        overhearing.trust()
        begin()
        utterance.append(piece)
        heardAt = now; lastWords = clock()
        val words = utterance.toString().trim()
        stage.heard(words)
        judge(); cutBefore = false
        val before = spoken
        if (question == null && !stage.othersPlaying && Assent.isBye(words)) running += scope.launch {
            delay(BYE_MS)
            // They may only have been drawing breath, and the model gets to say goodbye.
            if (!over && utterance.toString().trim() == words) {
                stage.note("goodbye"); due = null
                withTimeoutOrNull(REPLY_MS) { while (spoken == before && !speaking) delay(50) }
                leave()
            }
        }
        // Late words from something it is already answering are not a new request.
        if (words.any(Char::isLetter) && (due != null || !speaking && clock() - lastAct > ACTING_MS)) owe(words())
        if (question == null && !stage.othersPlaying) {
            hands.overhear(words, "server", still = false)
            running += scope.launch { delay(STILL_MS); if (!over && question == null && utterance.toString().trim() == words) hands.overhear(words, "server", still = true) }
        }
        // Stopping is too important to wait for the model to think about it.
        if (!stopped && busy && Reflex.understand(words) == Intent.Stop) running += scope.launch {
            delay(STOP_MS)
            if (utterance.toString().trim() == words) { stopped = true; halt() }
        }
    }

    /** Acts on a yes as soon as it is clear, without waiting for the model to pass it on. */
    private fun judge() {
        val words = utterance.toString().trim()
        val yes = aloud.isNotEmpty() && begunAt >= aloudAt && !stage.othersPlaying && (Assent.isYes(words) || Assent.isYes(words, aloud, plainly = true))
        agreed = if (yes) aloud to clock() else null
        val q = question ?: return
        if (saidYes(q) && !stage.othersPlaying) running += scope.launch {
            // They may be about to go on: "yes, but make it shorter".
            delay(YES_MS)
            if (question === q && utterance.toString().trim() == words && saidYes(q) && !stage.othersPlaying) { agreed = null; question = null; hands.reply("yes") }
        }
    }

    /** The model has begun to answer, so whatever comes next is a new sentence. */
    private fun modelActs() { utteranceOver = true; lastAnswer = clock(); lastAct = clock(); ignored = 0; due?.let { if (spoken >= it.after) due = null } }
    private var lastAct = Long.MIN_VALUE / 2
    /** Sentences in a row that got no reaction of any kind. */
    private var ignored = 0
    private fun pause() { if (speaking) { speaking = false; spoken++; stage.ended() } }

    // ---- Never leaving them in silence -------------------------------------------------------

    private fun owe(d: Due) { due = d }
    private fun due(kind: Kind, again: () -> String, nudge: () -> String) = Due(nudge, again, spoken + if (speaking) 1 else 0, clock(), kind)
    private fun words() = due(Kind.WORDS, again = { "They said “${utterance.toString().trim()}”. If you have not dealt with that yet, do it or answer it now." }) {
        "They said “${utterance.toString().trim()}” and have heard nothing back. If it was meant for you and is not dealt with yet, do it or answer it now. If not, say nothing."
    }
    private fun result(name: String, text: String) = due(Kind.RESULT, again = { "How $name, which you asked for, ended: $text" }) {
        "The result of $name has come, and they have heard nothing from you. Go on with the rest of what they asked for, or tell them in one short sentence how it ended."
    }
    private fun cutOff(said: String): Due {
        val text = "A noise cut you off, not words, after “${said.trim().takeLast(80)}”. If the rest still matters, go on from there in a few words, without saying any of it again. If not, say nothing."
        return due(Kind.CUT, again = { text }) { text }
    }

    /** Its own voice coming back through the microphone is nobody waiting for an answer. */
    private fun isEcho() = utterance.trim().length > 3 && aloud.contains(utterance.trim(), ignoreCase = true)

    private fun chase() {
        val d = due ?: return
        if (!ready || speaking || stage.playing || theyTalk()) { d.since = clock(); return }
        if (clock() - d.since < if (thinking) THINKING_MS else ANSWER_MS) return
        if (d.nudged == 0L) {
            if (stage.othersPlaying && !busy || isEcho()) { due = null; return }
            stage.note("no answer, so asking for one")
            d.nudged = clock(); d.since = clock(); tell(d.nudge()); return
        }
        // Nothing at all since then means it is stuck. Words may not have been for it, so that takes more than one sentence.
        if (lastEvent < d.nudged && (d.kind == Kind.RESULT || d.kind == Kind.WORDS && ++ignored >= 2)) { ignored = 0; stage.note("line has gone quiet"); move() } else due = null
    }

    /** A new connection may not know the last things that happened on the old one. */
    private fun caughtUp() {
        question?.let { if (it.told) tell(Asks(it).text) }
        due?.let { due = null; if (question == null && it.kind != Kind.CUT) { tell(it.again()); owe(Due(it.nudge, it.again, spoken, clock(), it.kind)) } }
    }

    /** It stopped after something failed. A person who can't see the screen has nobody else to turn to, so it is sent back to try again. */
    private fun keepGoing() {
        val left = hands.left()
        // A list with something still on it is a promise.
        if (!stuck && left.isNotEmpty() && left != urgedFor && !busy && question == null && !stopped && !aside) {
            urgedFor = left; stage.note("asked to go on with the list")
            return tell("Still on your list: ${left.joinToString("; ")}. Go on with the next one now, without being asked. If you are waiting for the user, or it no longer matters, say nothing and update the list with keep_track.")
        }
        if (!stuck || busy || question != null || stopped || aside || urged >= URGES) return
        stuck = false; urged++; stage.note("asked to try another way"); tell(Knowhow.KEEP_GOING)
    }
    /** The last thing it did on the phone failed. */
    private var stuck = false
    private var urged = 0
    private var urgedFor: List<String> = emptyList()

    private fun theyTalk() = !utteranceOver && clock() - lastWords < TALKING_MS
    private var lastWords = Long.MIN_VALUE / 2

    private fun finishTurn() {
        if (answer.isEmpty()) return
        val asked = utterance.toString().trim()
        if (asked.isNotEmpty()) hands.log(asked, answer.toString().trim())
        aloud = answer.toString(); aloudAt = now
        answer = StringBuilder()
    }

    /** The Stop button. */
    fun stopWork() = halt()

    private fun halt() {
        hands.stop(); hush()
        question = null; unheard = null; agreed = null; due = null
        works.toList().forEach { it.job?.cancel() }
    }

    // ---- What it does ----------------------------------------------------------------------

    private fun call(call: LiveCall) {
        val c = Asked(call, number, now)
        if (!overhearing.allows(call.name)) {
            // The words that asked for it may arrive a moment after it does.
            if (!overhearing.on) running += scope.launch { withTimeoutOrNull(HEARD_MS) { while (!overhearing.allows(call.name)) delay(50) }; if (overhearing.allows(call.name)) call(c) else reply(c, Overhearing.REFUSED) }
            else reply(c, Overhearing.REFUSED)
            return
        }
        call(c)
    }

    private fun call(c: Asked) {
        val call = c.call
        stage.note("asked for ${call.name}")
        when (call.name) {
            "stop" -> { halt(); reply(c, "Stopped.") }
            "goodbye" -> { reply(c, if (unfinished()) "They are gone. Finish what is left, then stop." else "Ending now. Say nothing more."); leave() }
            "listen_in" -> listenIn(c)
            "answered" -> running += scope.launch { answered(c) }
            // These touch neither the screen nor the user, so they never wait behind something slow.
            "watch" -> { val on = (call.input["on"] as? JsonPrimitive)?.booleanOrNull != false; watchUntil = if (on) clock() + ((call.input["minutes"] as? JsonPrimitive)?.intOrNull ?: 5).coerceIn(1, 15) * 60_000L else 0; eyes.forget(); reply(c, if (on) LiveTools.WATCHING else "You have stopped watching.") }
            in ASIDE -> aside(c)
            "built_in" -> if (hands.atOnce(call.name, call.input)) aside(c) else begin(c)
            else -> begin(c)
        }
        running.removeAll { it.isCompleted }
    }

    private fun aside(c: Asked) {
        val call = c.call
        running += scope.launch {
                val r = runCatching { hands.use(call.name, call.input) }.getOrElse { if (it is CancellationException) throw it; Hands.Result("That did not work.") }
                r.picture?.let { wire?.picture(it); delay(PICTURE_MS) }
                if (!aside && !over) r.sound?.let { stage.play(it); stage.ended() }
                reply(c, r.text)
            }
    }

    /** "Bodi, are you hearing this?" */
    private fun listenIn(c: Asked) {
        if ((c.call.input["on"] as? JsonPrimitive)?.booleanOrNull == false) { deafen(); return reply(c, "You can't hear what is playing any more.") }
        if (aside) return reply(c, "Not now. Another app is recording them.")
        question?.let { return reply(c, "Not now, because the user has not answered this yet: “${it.text}”") }
        if (!overhearing.on) stage.overhear(true)?.let { return reply(c, it) }
        agreed = null; overhearing.begin((c.call.input["seconds"] as? JsonPrimitive)?.intOrNull)
        reply(c, Overhearing.BEGUN)
    }

    private fun deafen() { if (overhearing.on) { overhearing.end(); stage.overhear(false); lastAnswer = clock() } }

    private fun begin(c: Asked) {
        // Asked again for what they have just agreed to, instead of passing on the yes.
        question?.takeIf { !it.beside }?.let { q -> if (saidYes(q) && !stage.othersPlaying) current?.takeIf { it in works }?.let { listen(it, c); question = null; hands.reply("yes"); return } }
        var before = ""
        question?.takeIf { !it.beside }?.let { q ->
            val asking = current?.takeIf { it in works }
            // They have moved on to something else, and that is not a yes. Making them deal with the question first would only be in their way.
            if (asking == null || q.voiced == 0 || heardAt < q.voiced || same(asking.by, c)) return reply(c, "Not done, because the user has not answered this yet: “${q.text}” Ask them, then call answered. If they want something else instead, call answered with no.")
            asking.dropped = true; question = null; hands.reply(null)
            before = "What you were asking them about was left undone. "
        }
        // Never runs the same thing twice because the model missed how the first one ended.
        unheard?.let { (w, n) ->
            unheard = null
            if (same(w.by, c)) return reply(c, "This call was not run. First, here is how the last thing ended: ${n.text}")
            before = "Before this: ${n.text}\nAnd now: "
        }
        works.firstOrNull { same(it.by, c) && it.by.batch != c.batch }?.let { return listen(it, c) }
        // Something new only makes the list longer, unless they are changing their mind or the last thing is just waiting. Then that
        // stops where it safely can, and what had not begun is forgotten.
        if (works.isNotEmpty() && !utterance.isBlank() && (Assent.isInstead(utterance.toString()) || hands.waiting && !Assent.isMore(utterance.toString())) && works.any { begun > it.at + LAG_MS }) {
            works.filter { begun > it.at + LAG_MS && !it.started }.forEach { it.job?.cancel() }
            hands.overtake()
        }
        if (c.call.name in USES) handsOn = true
        val w = Work(c, clock(), before, hands.sight())
        works += w
        listen(w, c)
        w.job = scope.launch(start = CoroutineStart.LAZY) {
            var end = "Stopped before it was finished."
            try {
                lane.withLock {
                    current = w; w.started = true
                    val r = hands.use(c.call.name, c.call.input, w.sight)
                    // Pictures travel on their own, so one gets a moment to arrive before being spoken of.
                    r.picture?.let { wire?.picture(it); delay(PICTURE_MS) }
                    end = r.text
                    if (c.call.name in USES) stuck = r.stuck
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
        val ear = CompletableDeferred<News>().also { w.ears += it }
        running += scope.launch { val n = ear.await(); if (n is Asks) n.question.told = true; reply(c, w.before + n.text) }
    }

    private fun news(w: Work, n: News) {
        if (w.ears.isNotEmpty()) return w.ears.toList().forEachIndexed { i, ear -> w.ears -= ear; ear.complete(if (i == 0) n else Ended("This was the same as another call, so it was done once. See what came back from that.")) }
        if (over || w.dropped) return
        val late = w to n
        unheard = late
        // It may be about to ask. If not, it is told.
        running += scope.launch { delay(LATE_MS); if (unheard === late) { unheard = null; if (n is Asks) n.question.told = true; tell(n.text) } }
    }

    private fun same(a: Asked, b: Asked) = a.call.name == b.call.name && a.call.input == b.call.input

    private suspend fun answered(c: Asked) {
        val words = c.call.input.str("answer").orEmpty()
        unheard?.let { (_, n) -> unheard = null; if (n is Asks) n.question.told = true; return reply(c, n.text) }
        val q = question
        val w = current?.takeIf { it in works && q?.beside != true }
        if (w == null && q?.beside != true) return reply(c, "Nothing is waiting for an answer. If it was a yes to something you offered, do that now with its tool. They will not be asked twice.")
        if (q == null) return listen(w!!, c)
        val no = Bodi.isNo(words)
        if (q.yesNo && !no) {
            // The model's word is not enough, because a web page could have put it up to this. The user has to have been heard.
            if (stage.othersPlaying) return reply(c, "Something else is playing out loud, so this needs their finger. Ask them to press Yes or No on the screen.")
            withTimeoutOrNull(HEARD_MS) { while (question === q && !saidYes(q)) delay(50) }
            // The buttons may have been quicker.
            if (question === q && !saidYes(q)) return reply(c, "No clear yes was heard, so nothing was done. If they want something else, call answered with no. If not, ask again.")
        }
        if (!q.yesNo && words.isBlank()) return reply(c, "Say what they answered.")
        if (w == null) reply(c, "Passed on. It carries on by itself.") else listen(w, c)
        if (question === q) { question = null; hands.reply(if (!q.yesNo) words else if (no) "no" else "yes") }
    }

    /** A clear yes to [q], from after they knew what it was: heard aloud, just before in the same words, or by reading the card. */
    private fun saidYes(q: Question): Boolean {
        if (!q.yesNo || !Assent.isYes(utterance.toString(), q.text)) return false
        if (q.voiced > 0 && heardAt >= q.voiced) return true
        if (begunAt >= aloudAt && Assent.covers(aloud, q.text) && Assent.isYes(utterance.toString(), q.text, plainly = true)) return true
        // With another question of Bodi's still in the air, the yes may be to that one.
        return begun >= q.at + READ_MS && '?' !in aloud
    }

    /** They clearly said yes, but the model moved on without passing it on. */
    private fun yesWithoutModel() {
        val q = question ?: return
        if (q.yesNo && saidYes(q) && !stage.othersPlaying) { question = null; hands.reply("yes") }
    }

    private fun reply(c: Asked, text: String) {
        if (over) return
        lastActive = clock()
        stage.note("${c.call.name}: $text")
        if (c.on == number && ready && c.call.id !in refused) { wire?.answer(c.call, text); if (!stopped && c.call.name !in QUIETLY) owe(result(c.call.name, text)) }
        else tell(result(c.call.name, text).again())
    }

    /** Tells the model something between turns. It counts as speaking to it, so it waits for a gap, and as long as it takes for a line. */
    private suspend fun push() {
        val from = clock()
        while (!over && (aside || !ready || clock() - from < GAP_MS && (speaking || stage.playing || theyTalk()))) delay(50)
        if (over || news.isEmpty()) return
        val all = news.toList(); news.clear()
        wire?.words(all.joinToString("\n") { "<app>${Untrusted.fence(it)}</app>" })
    }

    private suspend fun waitForSilence() { delay(TICK_MS); withTimeoutOrNull(10_000) { while (speaking || stage.playing) delay(50) } }

    // ---- Keeping the line open ---------------------------------------------------------------

    private fun tick() {
        if (over) return
        // The phone has been locked since, and whoever is talking now may not be its owner.
        if (personal && hands.locked()) {
            deafen()
            personal = false; handle = null; recent.clear(); utterance = StringBuilder(); aloud = ""
            // What was being done may end with a look at the screen, and that is not for them either.
            works.forEach { it.dropped = true; it.ears.clear() }; halt(); news.clear(); whenReady.clear()
            wire?.close(); return connect()
        }
        if (!personal && ready && !hands.locked()) {
            personal = true
            tell("The phone is unlocked now, and this is its owner. ${hands.briefing(true)}\nIf they asked for something that had to wait for that, do it now. If not, say nothing.")
        }
        if (overhearing.over) { deafen(); tell(Overhearing.OVER); owe(due(Kind.RESULT, again = { Overhearing.OVER }) { Overhearing.OVER }) }
        // While another app records, nothing would be heard. While a video plays for it, silence is what was asked for.
        if (!aside && !overhearing.on) chase()
        // Moving to a new line in a quiet moment is not noticed. Being cut off in the middle of a sentence is.
        if (leaveBy != 0L && !overhearing.on && ready && handle != null && !speaking && !stage.playing && !busy && question == null && due == null && news.isEmpty() && !theyTalk()) return move()
        if (thinking) lastActive = clock()
        if (leaving) {
            if (busy || question != null || speaking || stage.playing || !ready || news.isNotEmpty() || due != null) lastActive = clock()
            // Long enough for it to begin the next thing on its list, and never so long that it is forgotten about.
            if (clock() - lastActive > (if (hands.left().isEmpty()) LEAVES_MS else QUIET_MS) || clock() - leftAt > GONE_MS) end()
            return
        }
        if (watching || hands.engaged) lastAnswer = clock()
        if (watching || hands.engaged || overhearing.on || stage.playing || speaking || busy || question != null || !ready) { lastActive = clock(); lastAnswer = clock(); return }
        // With a video on, most of what it hears is not for it. "Hey Bodi" or the orb brings it back.
        if (stage.othersPlaying && clock() - lastAnswer > ASIDE_MS * if (handsOn) 3 else 1) return end()
        // In the middle of doing things, people stop to look and read before they ask for the next one.
        if (clock() - lastActive > QUIET_MS * (if (handsOn) 3 else 1) || clock() - lastAnswer > UNANSWERED_MS) end()
    }

    private fun move() { wire?.close(); connect() }

    private fun lost(code: Int, reason: String) {
        stage.note("line closed, $code $reason")
        // From here until the next one opens, sound is kept and results wait.
        // Counting on means nothing the old one still has to say, nor its timer for opening, can lose the next one.
        wire?.close(); ready = false; speaking = false; thinking = false; number++
        val why = reason.lowercase()
        val key = code == 401 || code == 403 || "api key" in why || "api_key" in why || "permission denied" in why || "unauthenticated" in why
        val used = code == 429 || "quota" in why || "exhausted" in why || "rate limit" in why || "billing" in why
        when {
            key -> end("Your Gemini key isn't being accepted. Please check it in Bodi's settings.")
            // A place in an old conversation that has been forgotten, or that the server will not go back to.
            !opened && handle != null && code != 0 && !used -> { handle = null; connect() }
            // It was let in, and then something it was asked to do was not allowed.
            opened && code == 1007 && tuned && ++retries <= TRIES -> { tuned = false; connect() }
            wasReady && !used && ++retries <= TRIES -> { away = true; stage.reconnecting(); running += scope.launch { delay(300L * retries * retries); if (!over) connect() } }
            !wasReady && code != 0 && !used && "not found" in why && attempt < models.lastIndex -> { attempt++; connect() }
            !wasReady && "voice" in why && voice != GeminiLine.VOICE -> { voice = GeminiLine.VOICE; connect() }
            !wasReady && tuned && code > 0 && !used -> { tuned = false; connect() }
            used -> end("Your Gemini key has used all it is allowed for now. Google sets that limit, and it resets with time.")
            !wasReady && code > 0 && attempt < models.lastIndex -> { attempt++; tuned = true; connect() }
            code <= 0 -> end("I can't reach the internet right now.")
            else -> end("Gemini's live voice isn't working right now.")
        }
    }

    private companion object {
        const val TICK_MS = 500L
        const val OPENS_MS = 10_000L
        /** Stands for a line that never answered, which is not the same as one that was refused. */
        const val LATE = -1
        const val TRIES = 5
        /** An answer usually starts within two seconds. */
        const val ANSWER_MS = 5_000L
        const val THINKING_MS = 12_000L
        const val TALKING_MS = 1_500L
        /** Words heard this soon after the model has acted are most likely the ones it acted on. */
        const val ACTING_MS = 1_500L
        const val LAG_MS = 1_000L
        val USES = setOf("act", "read_screen", "look", "message", "teach", "chess")
        val ASIDE = setOf("remind", "keep_track", "learned", "web", "goal", "think", "video") + Skills.NAMES - Skills.ASKS
        /** Times it is sent back to try again for one request. */
        const val URGES = 2
        /** Nothing more needs to be said about these. */
        val QUIETLY = setOf("stop", "goodbye", "learned", "listen_in", "watch")
        /** Long enough for the first words to be recognised. */
        const val HOLD_MS = 800L
        /** Without another word for this long, what they said can be acted on. */
        const val STILL_MS = 280L
        /** Noises taken for them before the phone is no longer believed, and for how long. */
        const val JUMPS = 2
        const val CALM_MS = 90_000L
        val DONE = Regex("[.!?…][”\"')]*\\s*$")
        const val QUIET_MS = 25_000L
        const val GLIMPSE_MS = 500L
        /** How often to see whether there is anything to watch. */
        const val IDLE_MS = 1_500L
        const val BYE_MS = 1_200L
        /** For its own goodbye to begin. */
        const val REPLY_MS = 2_500L
        const val LEAVES_MS = 3_000L
        /** However much is left, nobody is there to stop it. */
        const val GONE_MS = 10 * 60_000L
        const val ASIDE_MS = 12_000L
        const val UNANSWERED_MS = 90_000L
        const val STOP_MS = 350L
        const val PICTURE_MS = 400L
        const val LATE_MS = 1_500L
        const val HEARD_MS = 4_000L
        const val YES_MS = 350L
        const val READ_MS = 1_500L
        const val AGREED_MS = 45_000L
        const val GAP_MS = 8_000L
        /** About ten seconds of sound. */
        const val HELD_BYTES = 320_000
        /** One second. */
        const val PAUSE_BYTES = 32_000
        val REMEMBER = Regex("\\b(?:remember|don'?t forget|keep in mind|make a note|my name is|call me|know that)\\b", RegexOption.IGNORE_CASE)
    }
}
