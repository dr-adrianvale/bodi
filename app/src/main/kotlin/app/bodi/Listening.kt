package app.bodi

import android.app.Activity
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi
import kotlin.concurrent.thread

/** Shows Android's own "allow capture" question, which can only be asked from a screen. */
class ListenActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (Build.VERSION.SDK_INT < 33 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) return done(false)
        val manager = getSystemService(MediaProjectionManager::class.java)
        // Newer phones offer "one app only" first, and then Bodi would go deaf as soon as the app changes.
        val ask = if (Build.VERSION.SDK_INT >= 34) manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay()) else manager.createScreenCaptureIntent()
        @Suppress("DEPRECATION") if (b == null) startActivityForResult(ask, 1)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        if (result != RESULT_OK || data == null) return done(false)
        // The service says when it can really hear.
        startForegroundService(Intent(this, ListenService::class.java).putExtra(ListenService.CONSENT, data))
        finish()
    }

    private fun done(ok: Boolean) { BodiService.running?.listenResult(ok); finish() }
}

/**
 * Hears what the phone is playing and turns it into words on the phone itself. No audio is saved or
 * sent anywhere. Apps may refuse to be captured; then Bodi has only the words on screen.
 */
class ListenService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var recognizer: SpeechRecognizer? = null
    private var pipe: ParcelFileDescriptor? = null
    @Volatile private var on = false
    private var announced = false
    /** Sound can't be heard here, but the words on screen still can be followed. */
    private var deaf = false
    private var paused = false

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (i?.action == STOP || i == null || Build.VERSION.SDK_INT < 33) { stopSelf(); return START_NOT_STICKY }
        val stop = PendingIntent.getService(this, 0, Intent(this, ListenService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val note = Notification.Builder(this, App.LISTENING).setSmallIcon(R.drawable.ic_mark).setContentTitle("Bodi is listening with you").setContentText("Sound becomes text on this phone and is forgotten after two minutes.")
            .addAction(Notification.Action.Builder(null, "Stop", stop).build()).setOngoing(true).build()
        startForeground(7, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        val consent = i.getParcelableExtra(CONSENT, Intent::class.java)
        if (consent == null || on) return START_NOT_STICKY
        projection = getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK, consent)?.also {
            it.registerCallback(object : MediaProjection.Callback() { override fun onStop() = stopSelf() }, main)
            on = true; live = this
            capture(it)
        }
        return START_NOT_STICKY
    }

    @RequiresApi(33)
    @android.annotation.SuppressLint("MissingPermission")
    private fun capture(p: MediaProjection) {
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        val rec = runCatching {
            AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(RATE)
                .setAudioPlaybackCaptureConfig(AudioPlaybackCaptureConfiguration.Builder(p).addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build())
                .build().also { it.startRecording() }
        }.getOrNull() ?: return cannotHear()
        recognise()
        thread(name = "bodi-ears") {
            val buf = ByteArray(RATE / 5)
            while (on) {
                val n = rec.read(buf, 0, buf.size)
                if (n < 0) break
                // The recogniser is swapped now and then; a write to the old pipe simply fails.
                if (n > 0) pipe?.let { runCatching { android.system.Os.write(it.fileDescriptor, buf, 0, n) } }
            }
            rec.stop(); rec.release()
        }
    }

    @RequiresApi(33)
    private fun recognise() {
        if (!on || paused) return
        recognizer?.destroy(); closePipe()
        val (read, write) = ParcelFileDescriptor.createPipe()
        pipe = write
        val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(this).also { recognizer = it }
        fun keep(b: Bundle) = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let { BodiService.running?.heard(it) }
        r.setRecognitionListener(object : RecognitionListener {
            override fun onSegmentResults(b: Bundle) { keep(b) }
            override fun onResults(b: Bundle) { keep(b); again(100) }
            override fun onEndOfSegmentedSession() = again(100)
            override fun onError(code: Int) = when (code) {
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> cannotHear()
                else -> again(1500)
            }
            private fun again(ms: Long) { main.removeCallbacksAndMessages(AGAIN); main.postDelayed({ recognise() }, AGAIN, ms) }
            override fun onPartialResults(b: Bundle?) = Unit
            override fun onReadyForSpeech(b: Bundle?) { if (!announced) { announced = true; BodiService.running?.listenResult(true) } }
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(v: Float) = Unit
            override fun onBufferReceived(b: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(t: Int, b: Bundle?) = Unit
        })
        r.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, read).putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT).putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, RATE)
                .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE),
        )
        main.postDelayed({ runCatching { read.close() } }, 2000)
    }

    private fun cannotHear() { deaf = true; BodiService.running?.listenResult(false); stopSelf() }

    /** Phones usually allow one on-device recogniser at a time, and the user comes first. */
    private fun rest(yes: Boolean) {
        if (paused == yes) return
        paused = yes
        main.removeCallbacksAndMessages(AGAIN)
        if (yes) { recognizer?.destroy(); recognizer = null; closePipe() } else if (Build.VERSION.SDK_INT >= 33) recognise()
    }

    private fun closePipe() { runCatching { pipe?.close() }; pipe = null }

    override fun onDestroy() {
        on = false; live = null
        main.removeCallbacksAndMessages(null)
        recognizer?.destroy(); closePipe(); projection?.stop()
        if (!deaf) BodiService.running?.listeningEnded()
        super.onDestroy()
    }

    companion object { const val CONSENT = "consent"; private const val STOP = "stop"; private const val RATE = 16_000; private val AGAIN = Any()

        @android.annotation.SuppressLint("StaticFieldLeak") private var live: ListenService? = null
        /** Main thread only. */
        fun pause(yes: Boolean) { live?.rest(yes) }
    }
}
