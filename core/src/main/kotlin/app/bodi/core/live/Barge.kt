package app.bodi.core.live

/**
 * Notices within a fraction of a second that somebody is speaking over Bodi.
 *
 * It happens in two steps, because stopping for every cough would break the voice up. At the first sign Bodi only gets quieter,
 * which hides a mistake and lets the user be heard better. If the sound lasts as a word does, Bodi stops.
 */
class Barge {
    enum class Sign { NOTHING, MAYBE, SURELY }
    private var lately = 0
    private var fired = false
    private var still = 0
    private var quieter = false

    /** Give it, for each 40 ms, whether something [louder] than Bodi's own echo was heard. SURELY comes once for each time they speak. */
    fun hear(louder: Boolean): Sign {
        lately = (lately shl 1 or if (louder) 1 else 0) and WINDOW
        still = if (louder) 0 else still + 1
        if (still >= OVER) { fired = false; quieter = false; lately = 0 }
        if (!fired && Integer.bitCount(lately) >= ENOUGH) { fired = true; quieter = true; return Sign.SURELY }
        if (lately and 3 == 3) quieter = true
        return if (quieter) Sign.MAYBE else Sign.NOTHING
    }

    private companion object {
        /** The last nine pieces, of which six have to be loud: about a quarter of a second of voice. */
        const val WINDOW = 0x1FF
        const val ENOUGH = 6
        const val OVER = 7
    }
}
