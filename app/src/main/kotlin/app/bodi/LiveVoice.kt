package app.bodi

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import app.bodi.core.live.EchoGuard
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Microphone and loudspeaker for a live conversation, both open at the same time. Call from the main thread. */
class LiveVoice(
    context: Context,
    /** Sound for the model, on the main thread. */
    private val heard: (ByteArray) -> Unit,
    /** The microphone works. Called once. */
    private val started: () -> Unit,
    /** The microphone gives nothing but silence, whichever way it is opened. */
    private val deaf: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val speaker = Speaker()
    @Volatile private var on = false
    /** How loud the user is, from 0 to 1. */
    @Volatile var level = 0f; private set

    val playing get() = speaker.playing
    val loudness get() = speaker.loudness()
    fun play(pcm: ByteArray) = speaker.play(pcm)
    fun hush() = speaker.hush()

    /** Another app is making sound, even after being asked to pause. */
    val othersPlaying get() = audio.activePlaybackConfigurations.any { it.audioAttributes.usage in OTHERS }

    fun start() {
        if (on) return
        on = true
        thread(name = "bodi-ears") {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val guard = EchoGuard()
            var told = false
            // The first way removes Bodi's own voice best. Some phones, and some apps in front, only allow another.
            var way = 0
            while (on) {
                val works = runCatching { listen(WAYS[way % WAYS.size], guard, patient = way >= WAYS.size) { if (!told) { told = true; main.post(started) } } }.getOrDefault(false)
                if (!on) break
                if (!works && ++way == WAYS.size) main.post(deaf)
                Thread.sleep(if (way < WAYS.size) 50 else 1000)
            }
        }
    }

    fun stop() { on = false; speaker.close() }

    /**
     * Returns true if it stopped after having heard something, and false if there was only silence.
     * Once every way has been silent it is [patient]: it stays, because the sound comes back by itself when it is allowed to.
     */
    @SuppressLint("MissingPermission") // Without it this throws, and is caught.
    private fun listen(source: Int, guard: EchoGuard, patient: Boolean, works: () -> Unit): Boolean {
        val format = AudioFormat.Builder().setSampleRate(IN_RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        val mic = AudioRecord.Builder().setAudioSource(source).setAudioFormat(format).setBufferSizeInBytes(IN_RATE / 2)
            // Otherwise "Hey Bodi", which is still handing over, would be cut off.
            .apply { if (Build.VERSION.SDK_INT >= 30) setPrivacySensitive(false) }.build()
        val help = listOfNotNull(
            runCatching { AcousticEchoCanceler.create(mic.audioSessionId)?.apply { enabled = true } }.getOrNull(),
            runCatching { NoiseSuppressor.create(mic.audioSessionId)?.apply { enabled = true } }.getOrNull(),
        )
        var alive = false
        try {
            mic.startRecording()
            check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            val piece = ShortArray(PIECE)
            var silent = 0
            while (on) {
                if (mic.read(piece, 0, PIECE) < PIECE) return alive
                // A real room is never perfectly silent. This is Android keeping the sound from us.
                if (piece.all { it.toInt() == 0 }) { if (++silent >= SILENT && !patient) return false } else { silent = 0; if (!alive) { alive = true; works() } }
                level = EchoGuard.loudness(piece)
                val send = guard.pass(piece.copyOf(), speaker.loudness())
                main.post { if (on) send.forEach { heard(bytes(it)) } }
            }
            return true
        } finally {
            help.forEach { runCatching { it.release() } }
            runCatching { mic.stop() }; mic.release()
        }
    }

    /** Plays sound as it arrives, and can fall silent at once. */
    private class Speaker {
        private val format = AudioFormat.Builder().setSampleRate(OUT_RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
        private val room = maxOf(AudioTrack.getMinBufferSize(OUT_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), OUT_RATE / 5 * 2)
        private val track = AudioTrack.Builder().setAudioFormat(format).setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(room)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()).build()
        private val queue = LinkedBlockingQueue<ShortArray>()
        private val lock = Any()
        /** Counted in samples since the last time it was silenced. */
        private var written = 0; private var words = 0
        private val levels = ArrayDeque<Pair<Int, Float>>()
        @Volatile private var on = true

        init {
            thread(name = "bodi-mouth") {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
                runCatching { track.play() }
                while (on) {
                    val next = runCatching { queue.poll(60, TimeUnit.MILLISECONDS) }.getOrNull()
                    if (next != null) write(next, speech = true)
                    // Android holds back the last bit of sound until its buffer is full, so silence pushes it through.
                    else if (synchronized(lock) { written == words && words > 0 }) write(ShortArray(room / 2), speech = false)
                }
                synchronized(lock) { runCatching { track.stop() }; track.release() }
            }
        }

        private fun write(s: ShortArray, speech: Boolean) {
            var i = 0
            val mine = synchronized(lock) { turn }
            while (i < s.size && on) {
                // Never waits for room while holding the lock. A stalled loudspeaker must not stop the microphone or the screen.
                val n = synchronized(lock) {
                    if (mine != turn) return
                    val n = track.write(s, i, minOf(SLICE, s.size - i), AudioTrack.WRITE_NON_BLOCKING)
                    if (n < 0) return
                    written += n
                    if (speech && n > 0) { words = written; levels += written to EchoGuard.loudness(s, i, i + n); while (levels.size > 400) levels.removeFirst() }
                    n
                }
                i += n
                if (n == 0) Thread.sleep(8)
                // New words must not wait behind the silence.
                if (!speech && queue.isNotEmpty()) return synchronized(lock) { if (mine == turn) words = written }
            }
        }

        private var turn = 0
        val playing get() = queue.isNotEmpty() || synchronized(lock) { on && head() < words }
        private fun head() = runCatching { track.playbackHeadPosition }.getOrDefault(words)

        fun play(pcm: ByteArray) { queue += ShortArray(pcm.size / 2).also { ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) } }

        fun hush() {
            queue.clear()
            synchronized(lock) { if (!on) return; turn++; written = 0; words = 0; levels.clear(); runCatching { track.pause(); track.flush(); track.play() } }
        }

        /** How loud Bodi has been in the last moments, allowing for the time sound takes to reach the microphone. */
        fun loudness(): Float = synchronized(lock) {
            if (!on || levels.isEmpty()) return 0f
            val now = head()
            levels.filter { it.first in (now - OUT_RATE * 4 / 10)..(now + OUT_RATE / 10) }.maxOfOrNull { it.second } ?: 0f
        }

        fun close() { queue.clear(); on = false }
    }

    companion object {
        private const val IN_RATE = 16_000
        private const val OUT_RATE = 24_000
        /** 40 ms, which is short enough to feel instant. */
        private const val PIECE = 640
        private const val SLICE = 480
        private const val SILENT = 30
        private val WAYS = listOf(MediaRecorder.AudioSource.VOICE_COMMUNICATION, MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
        private val OTHERS = setOf(AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_GAME, AudioAttributes.USAGE_UNKNOWN)
        fun bytes(s: ShortArray): ByteArray = ByteBuffer.allocate(s.size * 2).order(ByteOrder.LITTLE_ENDIAN).also { it.asShortBuffer().put(s) }.array()
    }
}
