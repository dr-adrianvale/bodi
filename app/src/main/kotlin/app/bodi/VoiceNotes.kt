package app.bodi

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.GestureDescription.StrokeDescription
import android.annotation.SuppressLint
import android.graphics.Path
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import app.bodi.core.live.EchoGuard
import app.bodi.core.note.Quietly
import app.bodi.core.note.VoiceNote
import app.bodi.core.screen.Bounds
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.thread
import kotlin.coroutines.resume

/**
 * Presses WhatsApp's microphone button and slides up until the recording runs by itself.
 *
 * It is one touch made of several stretches, so the screen can be looked at while the finger is still
 * down. Letting go of a recording that has not locked would send it, so then the finger slides aside
 * first, which throws it away. For the same reason nothing may interrupt this half way.
 */
class SlideToLock(private val service: AccessibilityService) {
    private var stroke: StrokeDescription? = null

    suspend fun run(mic: Bounds, width: Int, height: Int, locked: suspend () -> Boolean): Boolean = withContext(NonCancellable) {
        val here = mic.centerX to mic.centerY
        // Android gives up on a finger that stays exactly where it is, so it trembles by a pixel as a real one does.
        fun near(p: Pair<Int, Int>, i: Int) = p.first to p.second + i % 2
        val (up, aside) = VoiceNote.slide(mic, width, height)
        if (!move(here, near(here, 1), HOLD_MS) || !move(near(here, 1), up, SLIDE_MS)) return@withContext false
        for (i in 1..LOOKS) {
            if (runCatching { locked() }.getOrDefault(false)) { move(near(up, i + 1), near(up, i), STAY_MS, last = true); return@withContext true }
            if (!move(near(up, i + 1), near(up, i), STAY_MS)) return@withContext false
        }
        move(near(up, LOOKS), aside, SLIDE_MS) && move(aside, aside, STAY_MS, last = true)
        false
    }

    /** One stretch. Without [last] the finger stays down after it. False if Android took the finger away, as when the user touches the screen. */
    private suspend fun move(from: Pair<Int, Int>, to: Pair<Int, Int>, ms: Long, last: Boolean = false): Boolean {
        val path = Path().apply { moveTo(from.first.toFloat(), from.second.toFloat()); if (to != from) lineTo(to.first.toFloat(), to.second.toFloat()) }
        val next = stroke?.continueStroke(path, 0, ms, !last) ?: StrokeDescription(path, 0, ms, !last)
        stroke = next
        val end = SystemClock.uptimeMillis() + ms
        return (withTimeoutOrNull(ms + ANSWER_MS) {
            suspendCancellableCoroutine { c ->
                val sent = service.dispatchGesture(GestureDescription.Builder().addStroke(next).build(), object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(d: GestureDescription?) { if (c.isActive) c.resume(true) }
                    override fun onCancelled(d: GestureDescription?) { if (c.isActive) c.resume(false) }
                }, null)
                if (!sent && c.isActive) c.resume(false)
            }
        } ?: false).also { delay(end - SystemClock.uptimeMillis()) }
    }

    private companion object {
        const val HOLD_MS = 600L
        const val SLIDE_MS = 350L
        const val STAY_MS = 100L
        const val LOOKS = 12
        const val ANSWER_MS = 2_000L
    }
}

/**
 * Closes Bodi's own microphones and keeps it silent while another app records. Main thread only.
 *
 * Closed, not merely ignored: Android favours a recorder made for calls, which is what Bodi uses to
 * remove its own echo, and could give WhatsApp silence instead. Once WhatsApp records, a plain listener
 * is opened that only measures loudness. By Android's rules the app in front keeps its sound, and if
 * Bodi's share is silenced the orb still ends the note.
 */
class Lender(
    private val speaking: () -> Boolean, private val open: () -> Boolean,
    private val letGo: () -> Unit, private val takeBack: () -> Unit, private val buzz: () -> Unit,
) : Quietly {
    var lent = false; private set
    private var meter: Meter? = null

    override suspend fun lend(): Boolean {
        // It may be in the middle of telling them to wait for the buzz.
        var silent = 0
        withTimeoutOrNull(FINISH_MS) { while (silent < 5) { silent = if (speaking()) 0 else silent + 1; delay(80) } }
        lent = true
        letGo()
        val free = withTimeoutOrNull(CLOSES_MS) { while (open()) delay(20); true } ?: false
        if (!free) back()
        return free
    }

    override fun speakNow() { buzz(); meter = Meter().also { it.start() } }
    override fun level() = meter?.level()
    override fun back() { meter?.stop(); meter = null; if (lent) { lent = false; takeBack() } }

    /** Knows how loud it is and nothing else. No sound leaves this class. */
    private class Meter {
        @Volatile private var on = true
        private var peak = 0f
        private var last = 0f
        private var fresh = false
        /** Sound has come through, and Android has not cut it off since. */
        private var hears = false

        fun start() = thread(name = "bodi-meter") { runCatching { listen() }; synchronized(this) { hears = false } }
        fun stop() { on = false }

        /** Some phones deliver sound in lumps, so without anything new it is as loud as it was. */
        fun level(): Float? = synchronized(this) { if (fresh) { last = peak; peak = 0f; fresh = false }; last.takeIf { hears } }

        @SuppressLint("MissingPermission") // Without it this throws, and is caught.
        private fun listen() {
            val format = AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
            // Never private, so it can't take the sound from the app in front. Android asks phone makers to let an accessibility service share this one.
            val mic = AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION).setAudioFormat(format).setBufferSizeInBytes(RATE / 2).build()
            try {
                mic.startRecording()
                val piece = ShortArray(RATE / 25)
                var count = 0
                while (on && mic.read(piece, 0, piece.size) == piece.size) {
                    val loud = EchoGuard.loudness(piece)
                    val cut = ++count % 10 == 0 && mic.activeRecordingConfiguration?.isClientSilenced == true
                    // A real room is never perfectly silent, so until the first sound arrives Android is keeping it from us.
                    synchronized(this) { peak = maxOf(peak, loud); fresh = true; if (cut) hears = false else if (loud > 0) hears = true }
                }
            } finally { runCatching { mic.stop() }; mic.release() }
        }

        private companion object { const val RATE = 16_000 }
    }

    private companion object { const val FINISH_MS = 12_000L; const val CLOSES_MS = 1_500L }
}
