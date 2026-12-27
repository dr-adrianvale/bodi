package app.bodi.core.live

import app.bodi.core.action.Picture
import kotlin.math.abs

/** A tiny copy of the screen, cheap enough to take twice a second, and the full picture if it turns out to be worth sending. */
class Glimpse(/** Brightness of each of [SIDE] by [SIDE] cells, from 0 to 255, or [COVERED]. */ val cells: IntArray, val picture: suspend () -> Picture?) {
    companion object {
        const val SIDE = 32
        /** Bodi's own card or circle is in front here, and it moves all the time. */
        const val COVERED = -1
        /** There is something to watch, but Android would not allow a picture just now. */
        val MISSED = Glimpse(IntArray(0)) { null }
    }
}

/**
 * Watches the screen on the phone itself, so that the model only sees what is new.
 *
 * Sending every picture would be slow and use up a day's allowance in minutes, and most look like the one before.
 * So each glimpse is compared here, in well under a millisecond, and a picture goes out for one of three reasons:
 * a new scene, something small that moved and then came to rest, such as a chess piece, or a video that has been running a while.
 */
class Eyes(private val clock: () -> Long) {
    private var sent: IntArray? = null
    private var last: IntArray? = null
    private var sentAt = Long.MIN_VALUE / 2
    /** When it last held still. */
    private var rested = Long.MIN_VALUE / 2
    private val times = ArrayDeque<Long>()

    /** Another app, or a while without looking: nothing before this counts. */
    fun forget() { sent = null; last = null }

    fun worthSending(g: IntArray): Boolean {
        if (g.isEmpty()) return false
        val before = last.also { last = g }
        val now = clock()
        val still = before != null && changed(before, g) < REST
        if (still) rested = now
        while (times.isNotEmpty() && now - times.first() > MINUTE) times.removeFirst()
        if (now - sentAt < GAP_MS || times.size >= MOST) return false
        val old = sent
        val news = if (old == null) 1f else changed(old, g)
        val due = when {
            old == null -> true
            news >= SCENE -> true
            news >= MOVED && still -> true
            else -> news >= MOVED && now - maxOf(sentAt, rested) >= ONGOING_MS
        }
        if (due) { sent = g; sentAt = now; times += now }
        return due
    }

    companion object {
        /** As often as Gemini takes pictures. */
        const val GAP_MS = 1_000L
        const val ONGOING_MS = 4_000L
        private const val MINUTE = 60_000L
        /** In any one minute, whatever happens. */
        const val MOST = 25
        private const val SCENE = .30f
        private const val MOVED = .004f
        private const val REST = .002f
        private const val STEP = 22

        /** How much of the picture is different, from 0 to 1. */
        fun changed(a: IntArray, b: IntArray): Float = if (a.size != b.size) 1f else a.indices.count { a[it] != Glimpse.COVERED && b[it] != Glimpse.COVERED && abs(a[it] - b[it]) > STEP } / a.size.toFloat()
    }
}
