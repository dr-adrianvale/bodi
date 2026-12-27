package app.bodi

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.AssetManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.Os
import android.system.OsConstants
import app.bodi.core.wake.Ear
import app.bodi.core.wake.Spotter
import app.bodi.core.wake.WakeEar
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/** The two small models behind "Hey Bodi". They are part of the app and run on the phone. */
class WakeModels(assets: AssetManager) : Spotter {
    private val words = KeywordSpotter(
        assets,
        KeywordSpotterConfig(
            featConfig = FeatureConfig(sampleRate = WakeEar.RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(encoder = "wake/encoder.onnx", decoder = "wake/decoder.onnx", joiner = "wake/joiner.onnx"),
                tokens = "wake/tokens.txt", numThreads = 1, modelType = "zipformer2",
            ),
            keywordsFile = "wake/phrases.txt", numTrailingBlanks = 1,
        ),
    )
    private val voices = SpeakerEmbeddingExtractor(assets, SpeakerEmbeddingExtractorConfig(model = "wake/voice.onnx", numThreads = 2))

    override fun fresh(): Ear = object : Ear {
        private val stream = words.createStream()
        override fun hear(sound: FloatArray): String? {
            stream.acceptWaveform(sound, WakeEar.RATE)
            var found: String? = null
            while (words.isReady(stream)) {
                words.decode(stream)
                words.getResult(stream).keyword.takeIf { it.isNotEmpty() }?.let { found = it; words.reset(stream) }
            }
            return found
        }
        override fun close() = stream.release()
    }

    fun print(voice: FloatArray): FloatArray {
        val stream = voices.createStream()
        try { stream.acceptWaveform(voice, WakeEar.RATE); stream.inputFinished(); return voices.compute(stream) } finally { stream.release() }
    }

    fun release() { words.release(); voices.release() }
}

/**
 * Holds the microphone while waiting for "Hey Bodi". Sound is looked at a tenth of a second at a time
 * and forgotten: none of it is saved or sent. Call from the main thread.
 */
class WakeListener(private val context: Context, /** Their microphone is only reached the way a call reaches it. */ private val earbuds: () -> Boolean, private val heard: (voice: FloatArray) -> Unit, private val failed: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var turn = 0
    /** The rest of the sentence goes here once the phrase has been heard. */
    @Volatile private var onwards: ParcelFileDescriptor.AutoCloseOutputStream? = null
    /** Or here, for a live conversation. */
    @Volatile private var taker: ((ByteArray) -> Unit)? = null
    private var worker: Thread? = null
    private var wanted = false

    fun start() {
        if (wanted) return
        wanted = true
        val mine = ++turn
        val before = worker
        worker = thread(name = "hey-bodi") {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            before?.join()
            runCatching { listen(mine) }.onFailure { main.post { if (mine == turn) { wanted = false; failed() } } }
        }
    }

    fun stop() { if (wanted) { wanted = false; turn++ }; letGo() }

    /** Sound from just after the phrase, so "Hey Bodi, open WhatsApp" can be said in one breath. */
    fun rest(): ParcelFileDescriptor? = runCatching {
        val (read, write) = ParcelFileDescriptor.createPipe()
        // If the recogniser stops reading, give up on it instead of waiting for ever.
        if (Build.VERSION.SDK_INT >= 30) Os.fcntlInt(write.fileDescriptor, OsConstants.F_SETFL, OsConstants.O_NONBLOCK)
        onwards = ParcelFileDescriptor.AutoCloseOutputStream(write)
        read
    }.getOrNull()

    /** Gives [to] everything since just after the phrase, on the main thread, until [stop] or [letGo]. */
    fun handOver(to: (ByteArray) -> Unit) { taker = to }

    /** The recogniser has heard enough. */
    fun letGo() { taker = null; onwards?.let { o -> onwards = null; runCatching { o.close() } } }

    @SuppressLint("MissingPermission") // Only started once the microphone is allowed; without it this throws, and is caught.
    private fun listen(mine: Int) {
        val models = models(context)
        val ear = WakeEar(models)
        val format = AudioFormat.Builder().setSampleRate(WakeEar.RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        val mic = AudioRecord.Builder().setAudioSource(if (earbuds()) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION).setAudioFormat(format).setBufferSizeInBytes(WakeEar.RATE * 2)
            .apply { if (Build.VERSION.SDK_INT >= 30) setPrivacySensitive(false) }.build()
        try {
            mic.startRecording()
            check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            val pcm = ShortArray(WakeEar.CHUNK)
            /** What was said while it was still being decided whose voice this is. */
            var held: ArrayList<ShortArray>? = null
            while (mine == turn) {
                // In small pieces while handing over, because the one that is being read when the other microphone opens is lost.
                val want = if (taker != null) CHUNK_OVER else pcm.size
                val n = mic.read(pcm, 0, want)
                if (n < 0) error("microphone lost")
                if (n < want) continue
                taker?.let { to ->
                    val said = held.orEmpty() + pcm.copyOf(n); held = null
                    main.post { if (mine == turn && taker === to) said.forEach { to(bytes(it)) } }
                }
                if (taker != null || n < pcm.size) continue
                val out = onwards
                if (out != null) {
                    runCatching { held?.forEach { out.write(bytes(it)) }; out.write(bytes(pcm)) }.onFailure { letGo() }
                    held = null
                    continue
                }
                held?.let { if (it.size < 20) it += pcm.copyOf() else held = null }
                val voice = ear.hear(FloatArray(n) { pcm[it] / 32768f }) ?: continue
                held = ArrayList()
                val print = models.print(voice)
                main.post { if (mine == turn) heard(print) }
            }
        } finally {
            ear.rest(); runCatching { mic.stop() }; mic.release()
        }
    }

    private fun bytes(s: ShortArray): ByteArray = ByteBuffer.allocate(s.size * 2).order(ByteOrder.LITTLE_ENDIAN).also { it.asShortBuffer().put(s) }.array()

    companion object {
        private const val CHUNK_OVER = WakeEar.RATE / 50
        private var loaded: WakeModels? = null
        /** Loading takes a moment, so they stay for as long as the app does. */
        @Synchronized fun models(c: Context) = loaded ?: WakeModels(c.applicationContext.assets).also { loaded = it }
    }
}

/** Keeps the microphone allowed while the screen is off, and shows that Bodi is waiting for its name. */
class WakeService : Service() {
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (i?.action == OFF) { BodiService.running?.heyBodi(false); stopSelf(); return START_NOT_STICKY }
        val off = PendingIntent.getService(this, 1, Intent(this, WakeService::class.java).setAction(OFF), PendingIntent.FLAG_IMMUTABLE)
        val note = Notification.Builder(this, App.LISTENING).setSmallIcon(R.drawable.ic_mark).setContentTitle("Say “Hey Bodi”").setContentText("Bodi answers only you. Nothing it hears is saved or sent.")
            .addAction(Notification.Action.Builder(null, "Turn off", off).build()).setOngoing(true).build()
        runCatching { if (Build.VERSION.SDK_INT >= 30) startForeground(8, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) else startForeground(8, note) }.onFailure { stopSelf() }
        return START_NOT_STICKY
    }

    companion object {
        private const val OFF = "off"
        /** Android may refuse this from the background, such as after a restart. Then it waits until Bodi's app is opened. */
        fun set(c: Context, on: Boolean) {
            val i = Intent(c, WakeService::class.java)
            // Not startForegroundService: being refused after that would crash the app.
            if (on) runCatching { c.startService(i) } else c.stopService(i)
        }
    }
}
