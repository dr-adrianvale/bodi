package app.bodi.core.live

/**
 * Keeps a voice that arrives in pieces from breaking up.
 *
 * Pieces come unevenly, even on fast internet. So a sentence starts only once a little of it is in hand, and if it
 * still runs dry, more is gathered before going on: one short pause between words, not many holes inside them.
 * Every time that happens a bit more is kept in hand from then on, and less again once things have gone well.
 *
 * It never touches the loudspeaker. [next] says what to do, and is asked again every few milliseconds.
 */
class Flow(private val rate: Int) {
    sealed interface Do {
        class Play(val sound: ShortArray) : Do
        /** Android holds back the last bit of sound until its buffer is full, so silence pushes it through. */
        data object Push : Do
        data object Wait : Do
    }

    private val held = ArrayDeque<ShortArray>()
    private var samples = 0
    private var flowing = false
    private var ended = false
    private var arrived = 0L
    private var first = 0L
    private var said = 0
    private var dried = false
    private var still = 0L
    /** How much is gathered before starting, in milliseconds. */
    var lead = LEAST; private set
    /** How often a sentence has run dry. */
    var gaps = 0; private set

    val empty @Synchronized get() = held.isEmpty()

    @Synchronized fun add(sound: ShortArray, now: Long) {
        if (sound.isEmpty()) return
        if (held.isEmpty() && !flowing) first = now
        held += sound; samples += sound.size; arrived = now; ended = false
    }

    /** All of this sentence has come. */
    @Synchronized fun end() { ended = true }

    @Synchronized fun clear() { held.clear(); samples = 0; flowing = false; ended = false; said = 0; dried = false; still = 0 }

    /** [unplayed] is how many samples the loudspeaker still has, and [moving] whether it is playing them. */
    @Synchronized fun next(now: Long, unplayed: Int, moving: Boolean): Do {
        if (flowing && held.isEmpty() && unplayed <= rate / 100) {
            flowing = false
            if (ended || now - arrived > OVER) { if (!dried && said > rate * 2) lead = (lead - EASE).coerceAtLeast(LEAST); said = 0; dried = false; ended = false }
            // Something may still be coming. If it does, this was a hole in the middle.
            else dried = true
        }
        if (held.isNotEmpty()) {
            if (!flowing) {
                if (dried && now - arrived < OVER) { dried = false; gaps++; lead = (lead + MORE).coerceAtMost(MOST); first = maxOf(first, arrived) }
                val enough = ended || samples >= rate * lead / 1000 || now - first >= lead * 3L
                if (!enough) return Do.Wait
                flowing = true
            }
            still = 0
            return Do.Play(held.removeFirst().also { samples -= it.size; said += it.size })
        }
        // Never while it is playing: that would put a hole in front of whatever comes next.
        if (unplayed <= 0 || moving) { still = 0; return Do.Wait }
        if (still == 0L) still = now
        if (now - still < STILL) return Do.Wait
        still = 0; return Do.Push
    }

    private companion object {
        const val LEAST = 160
        const val MOST = 900
        const val MORE = 180
        const val EASE = 60
        /** Quiet for this long means the sentence was over, whether or not anybody said so. */
        const val OVER = 1_500L
        const val STILL = 80L
    }
}
