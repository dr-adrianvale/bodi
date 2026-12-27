package app.bodi.core.note

import app.bodi.core.action.Approver
import app.bodi.core.action.Phone
import app.bodi.core.action.Step
import app.bodi.core.action.StepRunner
import app.bodi.core.action.Target
import app.bodi.core.safety.Conversation
import app.bodi.core.safety.PrivateApps
import app.bodi.core.safety.RiskGate
import app.bodi.core.screen.Bounds
import app.bodi.core.screen.Buttons
import app.bodi.core.screen.ScreenSnapshot
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Bodi's own ears and mouth, while another app records the user. */
interface Quietly {
    /** Finishes what is being said, falls silent, and lets go of every microphone. False if it could not, and then nothing has changed. */
    suspend fun lend(): Boolean
    /** The recording runs: a buzz, so that the user knows to speak. */
    fun speakNow()
    /** How loud the user has been since the last time this was asked, from 0 to 1. Null if Android keeps the sound for the other app. */
    fun level(): Float?
    /** Listens and talks again. Harmless if it already does. */
    fun back()
}

/** Tells from loudness alone that someone has finished speaking. What was said is never known. */
class Finished {
    private var floor = 1f
    private var loud = 0
    private var quiet = 0L

    /** Give it the loudness of each [ms]. True once they have been silent for long enough. */
    fun hear(level: Float?, ms: Long): Boolean {
        // Without sound there is no telling, so only the orb ends it.
        if (level == null) { quiet = 0; return false }
        // What the room sounds like between words, which can change while they walk about.
        floor = minOf(level, floor * 1.01f)
        if (level > maxOf(floor * CLEARLY, SOFTEST)) { loud++; quiet = 0 } else quiet += ms
        return quiet >= if (loud >= WORDS) QUIET_MS else NOTHING_MS
    }

    companion object {
        /** Longer than anyone stops to think in the middle of a message, and short enough not to feel stuck. */
        const val QUIET_MS = 5_000L
        const val NOTHING_MS = 20_000L
        private const val CLEARLY = 2.5f
        private const val SOFTEST = .008f
        private const val WORDS = 3
    }
}

/**
 * Records a voice note with WhatsApp's own microphone button, and sends it only after a yes.
 *
 * Holding that button records, and letting go sends at once, so the finger first slides up, which locks
 * the recording and brings a send button that the usual gate can guard. While it runs Bodi neither
 * speaks nor listens. It is paused before the question, or both would end up in the message.
 */
class VoiceNote(
    private val phone: Phone,
    private val ears: Quietly,
    private val gate: RiskGate,
    private val privateApps: PrivateApps,
    private val approver: Approver,
    /** Whether the last question got an answer at all. */
    private val answered: () -> Boolean,
    private val locked: () -> Boolean,
    private val status: (String) -> Unit,
    /** A live conversation neither hears nor is heard while this is true. */
    private val mute: (Boolean) -> Unit,
) {
    class Result(val words: String, val sent: Boolean = false)
    private enum class End { DONE, LOCKED, GONE }

    /** [chat] is the open chat with [name]. [done] completes when they press the orb. */
    suspend fun record(chat: ScreenSnapshot, name: String, request: String, done: Deferred<Unit>): Result {
        if (privateApps.isPrivate(chat)) return Result("${chat.appName} is private, so I keep my hands off it.")
        if (Conversation.draft(chat) != null) return Result("Something is already written in the chat with $name. Send it or clear it, then ask me again.")
        if (Buttons.recording(chat) != null) return Result("There is already a recording in the chat with $name. Send it or delete it, then ask me again.")
        val mic = Buttons.microphone(chat) ?: return Result("I can't find the microphone button in the chat with $name.")
        /** Something of ours may be there that nobody has said yes to. */
        var loose = false
        try {
            if (!ears.lend()) return Result("I couldn't let go of the microphone, so nothing was recorded.")
            mute(true)
            loose = true
            val runs = phone.lockRecording(mic, chat) { Buttons.recorder(phone.screen()) != null }
            currentCoroutineContext().ensureActive()
            if (!runs) {
                val s = phone.settle(chat, 1000)
                if (privateApps.isSystemConsent(s.packageName)) { loose = false; return Result("${chat.appName} needs your permission to use the microphone. Choose Allow, then ask me again.") }
                loose = false
                return Result(if (discard()) "I couldn't start the recording. You can hold the microphone button yourself." else UNSURE)
            }
            status("Recording. Tap the orb when you're done")
            ears.speakNow()
            when (untilDone(chat, done)) {
                End.LOCKED -> { loose = false; return Result("The phone was locked, so I stopped. I haven't sent the voice note.") }
                End.GONE -> { loose = false; return Result("The recording went from the screen, so I've left it alone. I haven't sent it.") }
                End.DONE -> Unit
            }
            if (!pause()) { loose = false; return Result(if (discard()) "I couldn't pause the recording, so I deleted it. Nothing was sent." else UNSURE) }
            mute(false); ears.back()

            val ready = phone.screen()
            val send = Buttons.recording(ready)?.second ?: return Result(LEFT).also { loose = false }
            val r = StepRunner(phone, gate, { if (locked()) "the phone was locked" else null }, approver).run(listOf(Step.Tap(Target.Ref(send.ref))), ready, "$request $name")
            loose = false
            return when {
                r.declined && answered() -> Result(if (discard()) "Okay, I've deleted it." else LEFT)
                r.stopped != null -> Result(LEFT)
                !gone() -> Result("I pressed send, but the recording is still there. Please have a look.")
                else -> Result("Sent to $name.", sent = true)
            }
        } finally {
            // "Stop" cancels this, and a recording must not run on, or be left for somebody to send by accident.
            withContext(NonCancellable) { if (loose) runCatching { discard() }; mute(false); ears.back() }
        }
    }

    private suspend fun untilDone(chat: ScreenSnapshot, done: Deferred<Unit>): End {
        val finished = Finished()
        var missing = 0
        for (i in 1..LONGEST_MS / STEP_MS) {
            if (done.isCompleted) return End.DONE
            if (locked()) return End.LOCKED
            delay(STEP_MS)
            if (finished.hear(ears.level(), STEP_MS)) return End.DONE
            if (i % 10 != 0L) continue
            val s = phone.screen()
            missing = if (s.packageName == chat.packageName && Buttons.recorder(s) != null) 0 else missing + 1
            // A notification can cover it for a moment. If they paused it by hand, they have finished.
            if (missing >= 3) return if (Buttons.recording(s) != null) End.DONE else End.GONE
        }
        return End.DONE
    }

    private suspend fun pause(): Boolean {
        val s = phone.screen()
        val r = Buttons.recorder(s) ?: return Buttons.recording(s) != null
        if (!phone.tap(r.pause, s)) return false
        repeat(LOOKS) {
            val now = phone.screen()
            // The same button may stay and now offer to go on.
            if (Buttons.recording(now) != null && Buttons.recorder(now)?.pause?.spokenLabel != r.pause.spokenLabel) return true
            delay(LOOK_MS)
        }
        return false
    }

    /** True once nothing is left of the recording. Only ever used on one that Bodi has just made. */
    private suspend fun discard(): Boolean {
        if (locked()) return false
        repeat(2) {
            val s = phone.screen()
            val delete = Buttons.recording(s)?.first ?: Buttons.confirmsDelete(s) ?: return gone()
            phone.tap(delete, s)
            phone.settle(s, 1000)
        }
        return gone()
    }

    /** The microphone button only comes back when there is no recording. */
    private suspend fun gone(): Boolean {
        repeat(LOOKS) {
            val s = phone.screen()
            if (Buttons.recording(s) == null && Buttons.microphone(s) != null) return true
            delay(LOOK_MS)
        }
        return false
    }

    companion object {
        const val HOW = "Speak after the buzz. When you're done, stay quiet for a moment or tap the orb."
        private const val LEFT = "The voice note is recorded but not sent. It's still in the chat."
        private const val UNSURE = "Something went wrong, and WhatsApp may still be recording. Please look, and delete it if it is. I haven't sent it."
        private const val STEP_MS = 100L
        private const val LONGEST_MS = 10 * 60_000L
        private const val LOOKS = 10
        private const val LOOK_MS = 200L

        /**
         * Where the finger goes: up from the microphone to lock, or, if that never happens, across to the far
         * side, which is how WhatsApp throws a recording away. Whole numbers, as Android wants each stretch to
         * begin exactly where the last one ended.
         */
        fun slide(mic: Bounds, width: Int, height: Int): Pair<Pair<Int, Int>, Pair<Int, Int>> {
            val up = (mic.centerY - height / 4).coerceAtLeast(height / 10)
            return (mic.centerX to up) to ((if (mic.centerX > width / 2) width / 8 else width - width / 8) to mic.centerY)
        }
    }
}
