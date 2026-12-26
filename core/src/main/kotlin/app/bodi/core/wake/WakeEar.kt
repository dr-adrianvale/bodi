package app.bodi.core.wake

import kotlin.math.sqrt

/** Finds a phrase in sound. The app supplies one that runs on the phone. */
interface Spotter { fun fresh(): Ear }

interface Ear {
    /** The name of the phrase that just ended, if one did. */
    fun hear(sound: FloatArray): String?
    fun close()
}

/**
 * Listens for "Hey Bodi" in tenths of a second of sound.
 *
 * A single ear starts over after every second and a half of silence, and misses a phrase spoken just
 * then: about one in eight. So several listen at once, each started a little later than the last.
 * In a quiet room none of them run, which saves the battery.
 */
class WakeEar(private val spotter: Spotter) {
    private class Live(val ear: Ear, val born: Long)

    private val ears = ArrayDeque<Live>()
    private val past = ArrayDeque<FloatArray>()
    private var now = 0L
    private var loudAt = NEVER; private var lookAlikeAt = NEVER; private var wokenAt = NEVER
    private var room = QUIETEST

    /** Returns the sound of the phrase, for telling who said it, or null. */
    fun hear(sound: FloatArray): FloatArray? {
        now++
        past.addLast(sound); if (past.size > CLIP) past.removeFirst()
        if (isSound(sound)) loudAt = now
        if (now - loudAt > LINGER) { rest(); return null }

        var heard = false
        if (ears.isEmpty()) {
            // The first sound of a word is soft, so begin a little before it.
            val e = start()
            for (s in past.toList().takeLast(LEAD_IN)) heard = notice(e.hear(s)) || heard
        } else {
            if (now - ears.last().born >= EVERY) start()
            while (now - ears.first().born >= LIFE) ears.removeFirst().ear.close()
            for (e in ears.toList()) heard = notice(e.ear.hear(sound)) || heard
        }
        if (!heard) return null
        wokenAt = now
        return past.fold(FloatArray(0)) { all, s -> all + s }
    }

    fun rest() { ears.forEach { it.ear.close() }; ears.clear() }

    private fun start() = spotter.fresh().also { ears.addLast(Live(it, now)) }

    /** "Hey buddy" is taught as a phrase of its own, so it can be told apart and ignored. */
    private fun notice(name: String?): Boolean {
        if (name == null) return false
        if (name != PHRASE) { lookAlikeAt = now; return false }
        return now - lookAlikeAt > 10 && now - wokenAt > 15
    }

    /** Louder than the room, whose own hum is followed down at once and up slowly. */
    private fun isSound(s: FloatArray): Boolean {
        val level = sqrt(s.fold(0f) { sum, v -> sum + v * v } / s.size.coerceAtLeast(1))
        room = if (level < room) maxOf(level, QUIETEST) else minOf(room * 1.02f, LOUDEST_ROOM)
        return level > room * 1.6f
    }

    companion object {
        const val PHRASE = "bodi"
        const val RATE = 16_000
        const val CHUNK = RATE / 10
        private const val CLIP = 15
        private const val LEAD_IN = 5
        private const val LINGER = 15
        private const val EVERY = 7
        private const val LIFE = 21
        private const val QUIETEST = 0.0006f
        private const val LOUDEST_ROOM = 0.02f
        private const val NEVER = -1_000L
    }
}
