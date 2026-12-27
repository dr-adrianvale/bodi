package app.bodi

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.bodi.core.assist.VoiceChoice
import app.bodi.core.assist.VoiceInfo
import app.bodi.core.assist.Voices
import app.bodi.core.wake.WakeEar
import java.util.Locale

/**
 * Ears and mouth for taking turns. Uses the phone's usual speech recognition, which hears names and accents far
 * better than the small one that runs on the phone itself. That one is for when there is no internet. Main thread only.
 */
class Voice(private val context: Context, private val events: Events) {
    interface Events { fun onWords(text: String); fun onPartial(text: String); fun onLevel(level: Float); fun onNothingHeard(); fun onSpoken(); fun onProblem(message: String) }

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private val hasOwn = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
    private val hasUsual = SpeechRecognizer.isRecognitionAvailable(context)
    private var ownFails = false
    private var onDevice = false
    private fun online() = context.getSystemService(ConnectivityManager::class.java).run { getNetworkCapabilities(activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true }
    private var ready = false
    /** This phone's speech engine is missing or broken. Everything is still shown on the card. */
    private var mute = false
    private var hiccups = 0
    val canListen get() = hasOwn || hasUsual
    private val waiting = ArrayList<String>()
    private val buffer = StringBuilder()
    private var turn = 0
    private var spokenId = 0; private var finishedId = 0
    var listening = false; private set
    val speaking get() = finishedId < spokenId || waiting.isNotEmpty()

    private val tts: TextToSpeech = TextToSpeech(context) { status ->
        main.post {
            ready = status == TextToSpeech.SUCCESS
            if (ready) { setUp(); waiting.toList().also { waiting.clear() }.forEach(::utter) } else { mute = true; waiting.clear(); events.onSpoken() }
        }
    }

    private fun setUp() {
        through(earbuds)
        tts.setSpeechRate(App.of(context).settings.speechRate)
        App.of(context).settings.voice.let { if (it.isNotEmpty()) use(it) }
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) = started(id)
            override fun onDone(id: String) = finished(id)
            @Deprecated("Deprecated in Java") override fun onError(id: String) = finished(id)
            override fun onError(id: String, code: Int) = finished(id)
            override fun onStop(id: String, interrupted: Boolean) = finished(id)
        })
    }

    /**
     * A speech engine can accept words and then never say them, or never say it has finished. Without a limit
     * Bodi would wait for it for good, with the card in the way and the microphone closed.
     */
    private val stalled = Runnable { if (speaking) { waiting.clear(); finishedId = spokenId; events.onSpoken() } }
    private var patience = 0L
    private var hushedId = 0
    private val lengths = HashMap<Int, Int>()

    private fun allow(ms: Long) {
        patience = maxOf(patience, SystemClock.uptimeMillis() + ms)
        main.removeCallbacks(stalled); main.postAtTime(stalled, patience)
    }

    private fun started(id: String) {
        main.post {
            val n = id.toInt()
            if (n <= hushedId) return@post
            // Given up on too soon: it is talking after all, so don't listen to it.
            if (finishedId >= n) { finishedId = n - 1; stopListening() }
            patience = 0; allow(TO_START_MS + (lengths[n] ?: 0) * A_LETTER_MS)
        }
    }

    private fun finished(id: String) { main.post { lengths.remove(id.toInt()); finishedId = maxOf(finishedId, id.toInt()); if (!speaking) events.onSpoken() } }

    /** Empty until the speech engine has started. */
    fun choices(): List<VoiceChoice> = if (!ready) emptyList() else Voices.choices(
        runCatching { tts.voices }.getOrNull().orEmpty().map { VoiceInfo(it.name, it.locale, it.quality, it.isNetworkConnectionRequired, TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features) },
        Locale.getDefault(),
    )

    val current: String get() = App.of(context).settings.voice.ifEmpty { runCatching { tts.voice?.name }.getOrNull().orEmpty() }

    fun use(id: String): Boolean = runCatching { tts.voices.firstOrNull { it.name == id }?.let { tts.setVoice(it) == TextToSpeech.SUCCESS } }.getOrNull() ?: false

    private var earbuds = false
    /** With the earbuds' microphone open, sound only reaches them the way a call does. */
    fun through(earbuds: Boolean) {
        this.earbuds = earbuds
        // The accessibility stream has its own volume, so Bodi is heard over a loud video.
        val usage = if (earbuds) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY
        if (ready) tts.setAudioAttributes(AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
    }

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

    fun hush() { waiting.clear(); buffer.clear(); if (ready) tts.stop(); finishedId = spokenId; hushedId = spokenId; lengths.clear(); patience = 0; main.removeCallbacks(stalled) }

    private fun utter(s: String) {
        if (s.isEmpty()) return
        stopListening()
        if (mute) { main.post { events.onSpoken() }; return }
        // An engine still loading its voice needs longer.
        allow(if (ready) TO_START_MS else 3 * TO_START_MS)
        if (!ready) { waiting += s; return }
        s.chunked(TextToSpeech.getMaxSpeechInputLength() - 1).forEach {
            val id = "${++spokenId}"
            lengths[spokenId] = it.length
            // The engine never calls back about something it refused to say.
            if (tts.speak(it, TextToSpeech.QUEUE_ADD, null, id) != TextToSpeech.SUCCESS) finished(id)
        }
    }

    /** Whether sound already heard can be handed to the recogniser, so nothing said straight after "Hey Bodi" is lost. */
    val takesSound get() = hasOwn && !ownFails && (!hasUsual || !online()) && Build.VERSION.SDK_INT >= 33 && !refusesSound
    private var refusesSound = false

    /** Listens to [sound] if there is some, and otherwise to the microphone. */
    fun listen(sound: ParcelFileDescriptor? = null) {
        if (listening) { sound?.close(); return }
        if (!canListen) return events.onProblem("This phone has no speech recognition. Hold the orb to type instead.")
        val own = hasOwn && !ownFails && (!hasUsual || !online())
        if (own != onDevice) { onDevice = own; reset() }
        listening = true
        val mine = ++turn
        val r = recognizer ?: (if (onDevice && Build.VERSION.SDK_INT >= 31) SpeechRecognizer.createOnDeviceSpeechRecognizer(context) else SpeechRecognizer.createSpeechRecognizer(context)).also { recognizer = it }
        r.setRecognitionListener(object : RecognitionListener {
            private fun end(then: () -> Unit) { sound?.let { runCatching { it.close() } }; if (mine == turn && listening) { listening = false; events.onLevel(0f); then() } }
            override fun onResults(b: Bundle) = end { hiccups = 0; words(b)?.let(events::onWords) ?: events.onNothingHeard() }
            override fun onPartialResults(b: Bundle) { if (mine == turn) words(b)?.let(events::onPartial) }
            override fun onRmsChanged(db: Float) { if (mine == turn) events.onLevel(((db + 2) / 12).coerceIn(0f, 1f)) }
            override fun onError(code: Int) = end {
                when (code) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> events.onNothingHeard()
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> events.onProblem("I need permission to use the microphone. Open Bodi to turn it on.")
                    // Only this means the phone can't do it alone. Speech then goes to the phone's usual recogniser.
                    SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> {
                        reset()
                        if (onDevice && hasUsual) { ownFails = true; listen() } else events.onNothingHeard()
                    }
                    // It doesn't take sound this way after all, so from now on it uses the microphone itself.
                    else -> if (sound != null) { refusesSound = true; reset(); listen() } else {
                        // Busy, or its service restarted: usually fine a moment later.
                        reset(); if (++hiccups <= 2) main.postDelayed({ if (mine == turn) listen() }, 300) else { hiccups = 0; events.onNothingHeard() }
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
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true).putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
                .apply {
                    if (sound != null && Build.VERSION.SDK_INT >= 33) {
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, sound); putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, WakeEar.RATE); putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                    }
                },
        )
    }

    fun stopListening() { turn++; if (listening) { listening = false; recognizer?.cancel(); events.onLevel(0f) } }
    private fun reset() { recognizer?.destroy(); recognizer = null }
    fun close() { main.removeCallbacks(stalled); stopListening(); reset(); tts.shutdown() }

    private fun words(b: Bundle) = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()?.ifEmpty { null }

    private companion object {
        const val TO_START_MS = 7_000L
        /** About three times slower than anyone speaks. */
        const val A_LETTER_MS = 200L
        val SENTENCE = Regex("[^.!?…\\n]{2,}(?:[.!?…]+(?=\\s)|\\n)")
        val PARAGRAPH = Regex("\\n+")
    }
}
