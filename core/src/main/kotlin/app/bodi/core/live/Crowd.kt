package app.bodi.core.live

import app.bodi.core.wake.VoicePrint
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.ln

/**
 * Keeps what the phone is playing out of the conversation, and still lets its owner in.
 *
 * With nothing playing, every sound passes at once and untouched. With a video or music on, sound becomes
 * silence until three things together say it is the owner: it is like their voice, it is unlike the voices
 * just heard in the video, and it is louder than the video has been. What was held back then follows, so no
 * word is lost. Timing is kept by silence, never by gaps. If the owner's voice is not known, loudness alone decides.
 *
 * [whose] describes the voice in a second of sound, now or later and on any thread, or gives null if it can't.
 * Everything else is called from one thread.
 */
class Crowd(private val owner: FloatArray?, private val whose: (sound: FloatArray, then: (FloatArray?) -> Unit) -> Unit) {
    private class Piece(val sound: ShortArray, val loud: Float, val playing: Boolean)
    private class Seen(val at: Int, val print: FloatArray)
    private class Verdict(val at: Int, val print: FloatArray?, val louder: Float)

    /** The last moments, whether or not they were let through. */
    private val window = ArrayDeque<Piece>()
    /** Replaced with silence so far, and still wanted if this turns out to be the owner. */
    private val held = ArrayDeque<Piece>()
    /** How loud the video has been. */
    private val room = ArrayDeque<Float>()
    /** Voices that were not the owner's. */
    private val seen = ArrayDeque<Seen>()
    private val verdicts = ConcurrentLinkedQueue<Verdict>()
    @Volatile private var asking = false

    private var pieces = 0
    private var steps = 0
    private var quiet = 0
    private var open = false
    private var trusted = 0
    private var doubts = 0
    private var last = NONE
    /** It sounded a little like the owner, so it must not be learnt as somebody else. */
    private var maybe = false

    /** What is heard just now is let through. */
    val letsIn get() = open || quiet > 0

    /** Whoever talks in the next seconds is the owner, as when they have just said "Hey Bodi". */
    fun trust() { trusted = TRUSTED; open = true; doubts = 0 }

    /** Give it each piece of sound, 40 ms long, and whether another app can be heard just then. */
    fun pass(mic: ShortArray, playing: Boolean): List<ShortArray> {
        remember(Piece(mic, EchoGuard.loudness(mic), playing))
        if (trusted > 0) trusted--
        if (!playing) {
            held.clear()
            // A video between two clips is still the same video.
            if (++quiet == FORGETS) { room.clear(); seen.clear(); verdicts.clear(); maybe = false; last = NONE; if (trusted == 0) open = false }
            return listOf(mic)
        }
        quiet = 0
        if (++pieces % STEP == 0) ask()
        var start = emptyList<ShortArray>()
        while (true) { val v = verdicts.poll() ?: break; if (judge(v)) start = letIn() }
        if (open) return start + listOf(mic)
        held += window.last(); while (held.size > HOLDS) held.removeFirst()
        return listOf(ShortArray(mic.size))
    }

    private fun remember(p: Piece) {
        window += p
        while (window.size > WINDOW) window.removeFirst().let { old -> if (old.playing && old.loud > 0 && !open && !maybe) { room += old.loud; while (room.size > ROOM) room.removeFirst() } }
    }

    /** How much louder than the video it is now, as a power of e. */
    private fun louder(): Float {
        if (room.size < ROOM / 4) return 0f
        val usual = room.sorted()[room.size * 3 / 4]
        val now = window.takeLast(RECENT).map { it.loud }.let { l -> kotlin.math.sqrt(l.sumOf { (it * it).toDouble() } / l.size).toFloat() }
        return ln(now / usual + 1e-6f).coerceIn(-1.5f, 1.4f)
    }

    private fun ask() {
        steps++
        val at = steps; val by = louder()
        // Knowing whose voice it is takes some work, so not in a pause, and never two at once.
        if (owner == null || by < PAUSE) { verdicts += Verdict(at, null, by); return }
        if (asking || window.size < RECENT) return
        asking = true
        val sound = FloatArray(window.sumOf { it.sound.size }); var i = 0
        for (p in window) for (s in p.sound) sound[i++] = s / 32768f
        whose(sound) { verdicts += Verdict(at, it, by); asking = false }
    }

    /** Returns true if this opens the door. */
    private fun judge(v: Verdict): Boolean {
        val (score, sure, enough) = if (owner == null || v.print == null) Triple(if (v.louder < PAUSE) NONE else v.louder, NEVER, LOUDER) else {
            val own = VoicePrint.likeness(owner, v.print)
            val other = seen.filter { v.at - it.at >= APART }.maxOfOrNull { VoicePrint.likeness(it.print, v.print) } ?: USUAL
            maybe = own >= PERHAPS
            if (!maybe && !open) { seen += Seen(v.at, v.print); while (seen.size > VOICES) seen.removeFirst() }
            Triple(if (own < LEAST) NONE else own - .53f * other.coerceAtLeast(.3f) + .39f * v.louder, SURE, LIKELY)
        }
        val before = last; last = score
        if (open) {
            doubts = if (score < enough * STAYS) doubts + 1 else 0
            if (doubts >= DOUBTS && trusted == 0) { open = false; doubts = 0; last = NONE }
            return false
        }
        if (score < sure && (score < enough || before < enough)) return false
        open = true; doubts = 0
        return true
    }

    /** From where it became louder, or everything if that can't be told. */
    private fun letIn(): List<ShortArray> {
        val usual = if (room.size < ROOM / 4) 0f else room.sorted()[room.size * 3 / 4]
        val from = held.indexOfFirst { it.loud > usual * 1.8f }.coerceAtLeast(0)
        return held.drop(maxOf(0, from - 3)).map { it.sound }.also { held.clear() }
    }

    private companion object {
        /** In pieces of 40 ms. */
        const val STEP = 8
        const val WINDOW = 32
        const val RECENT = 16
        const val HOLDS = 45
        const val ROOM = 192
        const val TRUSTED = 100
        const val FORGETS = 50
        /** In steps. */
        const val APART = 4
        const val VOICES = 28
        const val DOUBTS = 2

        const val NONE = -9f
        const val NEVER = 99f
        const val PAUSE = -.5f
        // Measured with 80 made-up voices, owner and video mixed at different loudness. See docs/PLAN.md.
        const val SURE = .4f
        const val LIKELY = .25f
        const val LEAST = .18f
        const val PERHAPS = .3f
        const val USUAL = .45f
        const val LOUDER = 1f
        const val STAYS = .7f
    }
}
