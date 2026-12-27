package app.bodi

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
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
import android.os.SystemClock
import app.bodi.core.live.Barge
import app.bodi.core.live.Crowd
import app.bodi.core.live.EchoGuard
import app.bodi.core.live.Flow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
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
    /** Numbers describing the owner's voice, if it is known, and how to get them for any other. */
    owner: FloatArray? = null,
    private val whose: (FloatArray) -> FloatArray? = { null },
    /** They have begun to speak while Bodi was speaking. On the main thread. */
    private val interrupted: () -> Unit = {},
    /** The microphone in their earbuds, if it is to be used. */
    private val buds: Earbuds? = null,
) {
    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val speaker = Speaker { buds?.linked == true }
    @Volatile private var on = false
    /** Another app is recording, so the microphone is let go until this is false again. */
    @Volatile var lent = false
    /** What other apps play is to be heard too, because the user asked for it. */
    @Volatile var letIn = false
    /** Tells voices apart, which takes too long to do between two pieces of sound. */
    private val judge = Executors.newSingleThreadExecutor()
    private val crowd = Crowd(owner) { sound, then -> runCatching { judge.execute { then(runCatching { whose(sound) }.getOrNull()) } }.onFailure { then(null) } }
    /** The microphone is open. */
    @Volatile var open = false; private set
    /** How loud the user is, from 0 to 1. */
    @Volatile var level = 0f; private set

    val playing get() = speaker.playing
    val loudness get() = speaker.loudness()
    fun play(pcm: ByteArray) = speaker.play(pcm)
    fun hush() = speaker.hush()
    /** All of what is being said has come. */
    fun ended() = speaker.ended()
    fun hold(on: Boolean) = speaker.hold(on)
    /** How often the voice ran dry in the middle of something. */
    val gaps get() = speaker.gaps

    /** Another app is making sound, even after being asked to pause. */
    val othersPlaying get() = player && audio.isMusicActive
    private val player get() = !inEars && audio.getStreamVolume(AudioManager.STREAM_MUSIC) > 0 && audio.activePlaybackConfigurations.any { it.audioAttributes.usage in OTHERS }

    /** Sound goes to a headset, where the microphone can't hear it. Plain Bluetooth and a bare cable may lead to a loudspeaker, so they don't count. */
    val inEars get() = if (Build.VERSION.SDK_INT >= 33) audio.getAudioDevicesForAttributes(MEDIA).let { d -> d.isNotEmpty() && d.all { it.type in EARS } }
        else audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in EARS }

    /** Whoever talks next has just been recognised. Call before [start]. */
    fun trust() = crowd.trust()

    // Asked for a few times a second, by the thread that listens.
    private var looked = 0
    private var ears = false
    private var call = false
    private var music = false
    private var silentFor = 0
    private fun look() {
        if (looked++ % LOOKS != 0) return
        ears = runCatching { inEars || buds?.linked == true && buds.privateLately() }.getOrDefault(false)
        call = audio.mode.let { it != AudioManager.MODE_NORMAL && it != AudioManager.MODE_RINGTONE && !(buds?.acting == true && it == AudioManager.MODE_IN_COMMUNICATION) }
        // Bodi's own voice counts as music to Android, and some apps keep a silent player open. Together they must not shut the owner out.
        silentFor = if (speaker.playing) 0 else silentFor + 1
        val some = runCatching { player }.getOrDefault(false)
        if (!some) music = false else if (silentFor > 10) music = audio.isMusicActive
    }

    fun start() {
        if (on) return
        on = true
        thread(name = "bodi-ears") {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val guard = EchoGuard()
            // Without the phone's help, Bodi's own voice comes back louder.
            val plain = EchoGuard(.8f)
            // The first way removes Bodi's own voice best. Some phones, and some apps in front, only allow another.
            var way = 0
            var plainWay = 0
            while (on) {
                if (lent) { level = 0f; Thread.sleep(40); continue }
                if (letIn) {
                    if (!runCatching { listen(PLAIN[plainWay % PLAIN.size], plain, patient = plainWay >= PLAIN.size, through = true) }.getOrDefault(false)) plainWay++
                    Thread.sleep(50); continue
                }
                val works = runCatching { listen(WAYS[way % WAYS.size], guard, patient = way >= WAYS.size) }.getOrDefault(false)
                if (!on) break
                if (!works && ++way == WAYS.size) main.post(deaf)
                Thread.sleep(if (way < WAYS.size) 50 else 1000)
            }
        }
    }

    private val barge = Barge()
    /** Sounds have been mistaken for the owner here, so the voice stays as it is. */
    @Volatile var steady = false

    /** The first sound has come. */
    private var told = false

    fun stop() { on = false; speaker.close(); judge.shutdown() }

    /**
     * Returns true if it stopped after having heard something, and false if there was only silence.
     * Once every way has been silent it is [patient]: it stays, because the sound comes back by itself when it is allowed to.
     * With [through] the phone must not remove what it is playing, because that is what they want heard.
     */
    @SuppressLint("MissingPermission") // Without it this throws, and is caught.
    private fun listen(source: Int, guard: EchoGuard, patient: Boolean, through: Boolean = false): Boolean {
        val format = AudioFormat.Builder().setSampleRate(IN_RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        val mic = AudioRecord.Builder().setAudioSource(source).setAudioFormat(format).setBufferSizeInBytes(IN_RATE * 2)
            // Otherwise "Hey Bodi", which is still handing over, would be cut off.
            .apply { if (Build.VERSION.SDK_INT >= 30) setPrivacySensitive(false) }.build()
        val help = if (through) emptyList() else listOfNotNull(
            runCatching { AcousticEchoCanceler.create(mic.audioSessionId)?.apply { enabled = true } }.getOrNull(),
            runCatching { NoiseSuppressor.create(mic.audioSessionId)?.apply { enabled = true } }.getOrNull(),
        )
        var alive = false
        open = true
        try {
            mic.startRecording()
            check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            val piece = ShortArray(PIECE)
            var silent = 0
            while (on && !lent && letIn == through) {
                if (mic.read(piece, 0, PIECE) < PIECE) return alive
                // A real room is never perfectly silent. This is Android keeping the sound from us.
                if (piece.all { it.toInt() == 0 }) {
                    // Some phones make a quiet room perfectly silent, so once it has worked it takes more than that to give up on it.
                    if (++silent >= SILENT && !patient && (!alive || silent >= SILENT * 10 || mic.activeRecordingConfiguration?.isClientSilenced == true)) return false
                } else { silent = 0; alive = true; if (!told) { told = true; main.post(started) } }
                // "Hey Bodi" is still handing over its own sound, and silence would be mixed in between.
                if (!told) continue
                level = EchoGuard.loudness(piece)
                look()
                val send = guard.pass(piece.copyOf(), if (ears) 0f else speaker.loudness()).let { all ->
                    // A call is between them and whoever they called.
                    if (call) all.map { ShortArray(it.size) } else if (through) all else all.flatMap { crowd.pass(it, music) }
                }
                // Bodi gets quieter at the first sign of a voice, and stops when it is one.
                if (speaker.playing && !call && !through && !steady) when (barge.hear((if (ears) level > NEAR else guard.louder) && (!music || crowd.letsIn))) {
                    Barge.Sign.NOTHING -> speaker.duck(false)
                    Barge.Sign.MAYBE -> speaker.duck(true)
                    Barge.Sign.SURELY -> { speaker.duck(true); main.post { if (on && !lent) interrupted() } }
                } else { barge.hear(false); speaker.duck(false) }
                main.post { if (on && !lent) send.forEach { heard(bytes(it)) } }
            }
            return true
        } finally {
            help.forEach { runCatching { it.release() } }
            runCatching { mic.stop() }; mic.release(); open = false
        }
    }

    /** Plays sound as it arrives, and can fall silent at once. */
    private class Speaker(private val inBuds: () -> Boolean) {
        private val format = AudioFormat.Builder().setSampleRate(OUT_RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
        private val room = maxOf(AudioTrack.getMinBufferSize(OUT_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), OUT_RATE / 5 * 2)
        /** Null if this phone has none to give just now. */
        private var track: AudioTrack? = null
        private fun build() = runCatching {
            AudioTrack.Builder().setAudioFormat(format).setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(room)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(if (buds) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()).build().also { it.play() }
        }.getOrNull()
        /** Which way the loudspeaker was opened. */
        private var buds = false
        private val flow = Flow(OUT_RATE)
        private val lock = Any()
        /** Counted in samples since the last time it was silenced. */
        private var written = 0; private var words = 0
        private val levels = ArrayDeque<Pair<Int, Float>>()
        @Volatile private var on = true

        init {
            thread(name = "bodi-mouth") {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
                renew()
                var wasAt = 0
                while (on) {
                    if (synchronized(lock) { held }) { Thread.sleep(15); continue }
                    // They were put in, or taken out.
                    if (inBuds() != buds) { renew(); wasAt = 0 }
                    val at = synchronized(lock) { head() }
                    val left = synchronized(lock) { written } - at
                    when (val d = flow.next(SystemClock.uptimeMillis(), left, moving = at != wasAt)) {
                        is Flow.Do.Play -> write(d.sound, speech = true)
                        Flow.Do.Push -> write(ShortArray(room / 2), speech = false)
                        Flow.Do.Wait -> { wasAt = at; Thread.sleep(if (left > 0) 8 else 15) }
                    }
                }
                synchronized(lock) { runCatching { track?.stop() }; track?.release(); track = null }
            }
        }

        /** Starts again with a new one, as after a headset was pulled out and the old one died with it. */
        private fun renew() = synchronized(lock) { runCatching { track?.release() }; buds = inBuds(); track = build(); low = false; turn++; written = 0; words = 0; levels.clear() }

        private fun write(s: ShortArray, speech: Boolean) {
            var i = 0; var stuck = 0
            if (synchronized(lock) { track == null }) renew()
            val mine = synchronized(lock) { turn }
            while (i < s.size && on) {
                // Never waits for room while holding the lock. A stalled loudspeaker must not stop the microphone or the screen.
                if (synchronized(lock) { held }) { Thread.sleep(15); continue }
                val n = synchronized(lock) {
                    if (mine != turn) return
                    val n = track?.write(s, i, minOf(SLICE, s.size - i), AudioTrack.WRITE_NON_BLOCKING) ?: return
                    if (n < 0) return renew()
                    written += n
                    if (speech && n > 0) { words = written; levels += written to EchoGuard.loudness(s, i, i + n); while (levels.size > 400) levels.removeFirst() }
                    n
                }
                i += n
                if (n > 0) stuck = 0 else { Thread.sleep(8); if (++stuck > STUCK) return renew() }
                // New words must not wait behind the silence.
                if (!speech && !flow.empty) return synchronized(lock) { if (mine == turn) words = written }
            }
        }

        private var turn = 0
        val playing get() = !flow.empty || synchronized(lock) { on && head() < words }
        private fun head() = runCatching { track?.playbackHeadPosition }.getOrNull() ?: words

        fun play(pcm: ByteArray) = flow.add(ShortArray(pcm.size / 2).also { ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }, SystemClock.uptimeMillis())
        fun ended() = flow.end()
        val gaps get() = flow.gaps

        /** Stops where it is, and can go on from there. */
        fun hold(on: Boolean) = synchronized(lock) { held = on; runCatching { if (on) track?.pause() else track?.play() }; Unit }
        private var held = false

        private var low = false
        fun duck(on: Boolean) { if (low == on) return; low = on; synchronized(lock) { runCatching { track?.setVolume(if (on) LOW else 1f) } } }

        fun hush() {
            flow.clear(); held = false
            synchronized(lock) { if (!on) return; turn++; written = 0; words = 0; levels.clear(); runCatching { track?.run { pause(); flush(); play() } } }
        }

        /** How loud Bodi has been in the last moments, allowing for the time sound takes to reach the microphone. */
        fun loudness(): Float = synchronized(lock) {
            if (!on || levels.isEmpty()) return 0f
            val now = head()
            levels.filter { it.first in (now - OUT_RATE * 4 / 10)..(now + OUT_RATE / 10) }.maxOfOrNull { it.second } ?: 0f
        }

        fun close() { flow.clear(); on = false }
    }

    companion object {
        private const val IN_RATE = 16_000
        private const val OUT_RATE = 24_000
        /** 40 ms, which is short enough to feel instant. */
        private const val PIECE = 640
        private const val SLICE = 480
        private const val LOW = .22f
        /** Speech this near the earbuds is the wearer's. */
        private const val NEAR = .035f
        private const val SILENT = 30
        /** In pieces: five times a second. */
        private const val LOOKS = 5
        /** About three seconds in which the loudspeaker takes nothing. */
        private const val STUCK = 350
        private val WAYS = listOf(MediaRecorder.AudioSource.VOICE_COMMUNICATION, MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
        private val PLAIN = listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
        private val MEDIA = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
        private val EARS = setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID)
        private val OTHERS = setOf(AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_GAME, AudioAttributes.USAGE_UNKNOWN)
        fun bytes(s: ShortArray): ByteArray = ByteBuffer.allocate(s.size * 2).order(ByteOrder.LITTLE_ENDIAN).also { it.asShortBuffer().put(s) }.array()
    }
}
