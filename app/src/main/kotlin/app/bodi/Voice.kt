package app.bodi

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.os.Handler
import android.os.Looper

/**
 * Ears and mouth. Prefers speech recognition that runs on the phone: it is quicker and private.
 * Main thread only.
 */
class Voice(private val context: Context, private val events: Events) {
    interface Events { fun onWords(text: String); fun onPartial(text: String); fun onLevel(level: Float); fun onNothingHeard(); fun onSpoken(); fun onProblem(message: String) }

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var onDevice = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
    private var ready = false
    private val waiting = ArrayList<String>()
    private val buffer = StringBuilder()
    private var turn = 0
    private var spokenId = 0; private var finishedId = 0
    var listening = false; private set
    val speaking get() = finishedId < spokenId || waiting.isNotEmpty()

    private val tts: TextToSpeech = TextToSpeech(context) { status ->
        main.post {
            ready = status == TextToSpeech.SUCCESS
            if (ready) { setUp(); waiting.toList().also { waiting.clear() }.forEach(::utter) } else { waiting.clear(); events.onSpoken() }
        }
    }

    private fun setUp() {
        // The accessibility stream has its own volume, so Bodi is heard over a loud video.
        tts.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        tts.setSpeechRate(App.of(context).settings.speechRate)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) = Unit
            override fun onDone(id: String) = finished(id)
            @Deprecated("Deprecated in Java") override fun onError(id: String) = finished(id)
            override fun onError(id: String, code: Int) = finished(id)
            override fun onStop(id: String, interrupted: Boolean) = finished(id)
        })
    }

    private fun finished(id: String) { main.post { finishedId = maxOf(finishedId, id.toInt()); if (!speaking) events.onSpoken() } }

    fun rate(r: Float) { tts.setSpeechRate(r) }

    fun say(text: String) { hush(); text.split(PARAGRAPH).filter { it.isNotBlank() }.forEach(::utter) }

    /** Speaks a reply while it is still being written, one sentence at a time. */
    fun stream(chunk: String) {
        if (chunk.isEmpty()) { buffer.toString().trim().let { if (it.isNotEmpty()) utter(it) }; buffer.clear(); return }
        buffer.append(chunk)
        while (true) {
            val end = SENTENCE.find(buffer) ?: return
            utter(buffer.substring(0, end.range.last + 1).trim())
            buffer.delete(0, end.range.last + 1)
        }
    }

    fun hush() { waiting.clear(); buffer.clear(); if (ready) tts.stop(); finishedId = spokenId }

    private fun utter(s: String) {
        if (s.isEmpty()) return
        stopListening()
        if (!ready) { waiting += s; return }
        spokenId++
        s.chunked(TextToSpeech.getMaxSpeechInputLength() - 1).forEach { tts.speak(it, TextToSpeech.QUEUE_ADD, null, "$spokenId") }
    }

    fun listen() {
        if (listening) return
        if (!onDevice && !SpeechRecognizer.isRecognitionAvailable(context)) return events.onProblem("This phone has no speech recognition. Hold the orb to type instead.")
        listening = true
        val mine = ++turn
        val r = recognizer ?: (if (onDevice && Build.VERSION.SDK_INT >= 31) SpeechRecognizer.createOnDeviceSpeechRecognizer(context) else SpeechRecognizer.createSpeechRecognizer(context)).also { recognizer = it }
        r.setRecognitionListener(object : RecognitionListener {
            private fun end(then: () -> Unit) { if (mine == turn && listening) { listening = false; events.onLevel(0f); then() } }
            override fun onResults(b: Bundle) = end { words(b)?.let(events::onWords) ?: events.onNothingHeard() }
            override fun onPartialResults(b: Bundle) { if (mine == turn) words(b)?.let(events::onPartial) }
            override fun onRmsChanged(db: Float) { if (mine == turn) events.onLevel(((db + 2) / 12).coerceIn(0f, 1f)) }
            override fun onError(code: Int) = end {
                when (code) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> events.onNothingHeard()
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> events.onProblem("I need permission to use the microphone. Open Bodi to turn it on.")
                    else -> {
                        reset()
                        // The language may not be downloaded for on-device use; the standard recogniser covers it.
                        if (onDevice) { onDevice = false; listen() } else events.onNothingHeard()
                    }
                }
            }
            override fun onReadyForSpeech(b: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onBufferReceived(b: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(t: Int, b: Bundle?) = Unit
        })
        r.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true).putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName),
        )
    }

    fun stopListening() { if (listening) { listening = false; turn++; recognizer?.cancel(); events.onLevel(0f) } }
    private fun reset() { recognizer?.destroy(); recognizer = null }
    fun close() { stopListening(); reset(); tts.shutdown() }

    private fun words(b: Bundle) = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()?.ifEmpty { null }

    private companion object {
        val SENTENCE = Regex("[^.!?…\\n]{2,}(?:[.!?…]+(?=\\s)|\\n)")
        val PARAGRAPH = Regex("\\n+")
    }
}
