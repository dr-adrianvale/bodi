package app.bodi.core.live

import kotlin.math.sqrt

/**
 * Lets the user talk over Bodi without Bodi hearing itself.
 *
 * Phones remove their own loudspeaker from what the microphone hears, but how well differs from phone to
 * phone. So this learns how loudly Bodi comes back on this one. While Bodi is talking, only sound clearly
 * louder than that gets through. The rest is replaced with silence, never left out, so timing is kept.
 */
class EchoGuard(/** How much of what is played the microphone hears. */ private var share: Float = .45f) {
    private var loud = 0
    private var open = 0
    private val held = ArrayDeque<ShortArray>()
    /** The last piece was clearly more than Bodi's own voice coming back. */
    var louder = false; private set

    /** Give it each piece of sound, 40 ms long, with how loud Bodi's own voice was just then, from 0 to 1. */
    fun pass(mic: ShortArray, own: Float): List<ShortArray> {
        if (own < QUIET) {
            // They may have begun just before Bodi fell silent.
            val start = held.takeLast(loud); held.clear(); loud = 0; open = 0; louder = false
            return if (start.isEmpty()) listOf(mic) else start + listOf(mic)
        }
        val level = loudness(mic)
        val over = level > maxOf(own * share * CLEARLY, SOFTEST)
        louder = over
        // Speech is uneven, so it goes by the loudest echo and not the usual one: up quickly, down slowly.
        // And slowly from what may be the user, or it could never get over a bad first guess.
        val now = level / own
        share += (now - share) * if (over) .02f else if (now > share) .3f else .03f
        share = share.coerceIn(0f, 2f)
        loud = if (over) loud + 1 else 0
        if (loud >= ENOUGH) {
            // The start of the first word was heard before it was sure.
            val start = held.takeLast(ENOUGH); held.clear(); val opening = open == 0; open = STAYS
            return if (opening) start + listOf(mic) else listOf(mic)
        }
        if (open > 0) { open--; return listOf(mic) }
        held += mic; while (held.size > ENOUGH) held.removeFirst()
        return listOf(ShortArray(mic.size))
    }

    companion object {
        private const val QUIET = .004f
        private const val SOFTEST = .012f
        private const val CLEARLY = 1.3f
        private const val ENOUGH = 3
        private const val STAYS = 15

        fun loudness(s: ShortArray, from: Int = 0, to: Int = s.size): Float {
            if (to <= from) return 0f
            var sum = 0.0
            for (i in from until to) { val v = s[i] / 32768.0; sum += v * v }
            return sqrt(sum / (to - from)).toFloat()
        }
    }
}
