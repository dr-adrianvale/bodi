package app.bodi

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi
import app.bodi.core.live.EchoGuard
import app.bodi.core.wake.WakeEar
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The phone's own speech recogniser, listening to the very same sound as the model far away.
 *
 * It understands less, but it is right here, so "open YouTube" can be done while the last word is still being said.
 * Nothing depends on it: if this phone doesn't have one, or it doesn't work with sound that is handed to it, it stays off.
 * The sound never leaves the phone this way. Main thread only.
 */
@RequiresApi(33)
class SecondEar private constructor(private val context: Context, private val words: (text: String, still: Boolean) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var pipe: Pipe? = null
    private var turn = 0
    private var fails = 0
    private var restUntil = 0L
    /** The moments before anyone was sure that it is speech. */
    private val before = ArrayDeque<ByteArray>()
    private var loud = 0

    /** Each piece of sound that is also sent to the model. */
    fun hear(pcm: ByteArray) {
        pipe?.let { return it.put(pcm) }
        before += pcm; while (before.size > PIECES) before.removeFirst()
        val s = ShortArray(pcm.size / 2).also { ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
        loud = if (EchoGuard.loudness(s) > SPEECH) loud + 1 else 0
        // Listens only while there is something to hear.
        if (loud >= 2 && fails < TRIES && SystemClock.uptimeMillis() >= restUntil) runCatching { begin() }.onFailure { failed() }
    }

    private fun begin() {
        loud = 0
        val mine = ++turn
        val r = recognizer ?: SpeechRecognizer.createOnDeviceSpeechRecognizer(context).also { recognizer = it }
        val p = Pipe().also { pipe = it }
        var last = ""
        r.setRecognitionListener(object : RecognitionListener {
            private fun over() { if (mine != turn) return; pipe?.close(); pipe = null; before.clear() }
            override fun onPartialResults(b: Bundle) { if (mine == turn) first(b)?.let { if (it != last) { last = it; words(it, false) } } }
            override fun onResults(b: Bundle) { if (mine != turn) return; over(); fails = 0; words(first(b) ?: last, true) }
            override fun onError(code: Int) {
                if (mine != turn) return
                over()
                if (code == SpeechRecognizer.ERROR_NO_MATCH || code == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) words(last, true) else failed()
            }
            override fun onReadyForSpeech(b: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(db: Float) = Unit
            override fun onBufferReceived(b: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(t: Int, b: Bundle?) = Unit
        })
        r.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true).putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, p.source).putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, WakeEar.RATE).putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1),
        )
        before.forEach(p::put); before.clear()
        // One that never answers would leave this ear deaf for good.
        main.postDelayed({ if (mine == turn && pipe === p) { p.close(); pipe = null; r.cancel(); turn++; if (last.isEmpty()) failed() else words(last, true) } }, LONGEST_MS)
    }

    private fun failed() {
        pipe?.close(); pipe = null
        restUntil = SystemClock.uptimeMillis() + REST_MS
        recognizer?.destroy(); recognizer = null
        if (++fails == TRIES) { Diary.note("the phone's own recogniser can't be used beside the live one"); works = false }
    }

    fun close() { turn++; pipe?.close(); pipe = null; recognizer?.destroy(); recognizer = null; main.removeCallbacksAndMessages(null) }

    private fun first(b: Bundle) = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()?.ifEmpty { null }

    /** Hands sound over without ever making the caller wait. */
    private class Pipe {
        private val ends = ParcelFileDescriptor.createPipe()
        val source: ParcelFileDescriptor = ends[0]
        private val queue = ArrayBlockingQueue<ByteArray>(200)
        @Volatile private var open = true
        init {
            thread(name = "bodi-second-ear", isDaemon = true) {
                runCatching { ParcelFileDescriptor.AutoCloseOutputStream(ends[1]).use { out -> while (open) queue.poll(200, TimeUnit.MILLISECONDS)?.let(out::write) } }
                runCatching { source.close() }
            }
        }
        fun put(pcm: ByteArray) { queue.offer(pcm) }
        /** Closing the reading end first also frees a writer that is stuck. */
        fun close() { open = false; runCatching { source.close() } }
    }

    companion object {
        private const val PIECES = 12
        private const val SPEECH = .012f
        private const val TRIES = 3
        private const val REST_MS = 1_500L
        private const val LONGEST_MS = 20_000L
        /** Until the app is started again. */
        private var works = true

        fun open(context: Context, words: (String, Boolean) -> Unit): SecondEar? =
            if (Build.VERSION.SDK_INT >= 33 && works && runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)) SecondEar(context, words) else null
    }
}
