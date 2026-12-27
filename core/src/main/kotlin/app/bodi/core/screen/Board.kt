package app.bodi.core.screen

import kotlinx.serialization.Serializable

/**
 * Where a game board is on the screen, so that its squares can be named.
 *
 * A model reads a board well and measures one badly. So it says once where the edges are, sees the squares drawn
 * with their names, and from then on says "e2 to e4" while the sums are done here. Edges run from 0 to 1000 of the screen.
 */
@Serializable
data class Board(val left: Int, val top: Int, val right: Int, val bottom: Int, val columns: Int = 8, val rows: Int = 8, /** Seen from the far side, as when playing black. */ val turned: Boolean = false) {
    val problem get() = when {
        left !in 0..1000 || right !in 0..1000 || top !in 0..1000 || bottom !in 0..1000 -> "The edges go from 0 to 1000."
        columns !in 1..MOST || rows !in 1..MOST -> "A board has 1 to $MOST columns and rows."
        right - left < columns * LEAST || bottom - top < rows * LEAST -> "That board is too small to press. Give its outside edges."
        else -> null
    }

    /** The middle of a square such as "e4", from 0 to 1000 of the screen. Null if there is no such square. */
    fun middle(square: String): Pair<Int, Int>? {
        val m = SQUARE.matchEntire(square.trim().lowercase()) ?: return null
        val c = m.groupValues[1][0] - 'a'; val r = m.groupValues[2].toInt() - 1
        if (c >= columns || r !in 0 until rows) return null
        val across = if (turned) columns - 1 - c else c; val down = if (turned) r else rows - 1 - r
        return (left + (right - left) * (2 * across + 1) / (2 * columns)) to (top + (bottom - top) * (2 * down + 1) / (2 * rows))
    }

    /** What the square drawn at [across] and [down] is called. */
    fun name(across: Int, down: Int) = "${'a' + (if (turned) columns - 1 - across else across)}${if (turned) down + 1 else rows - down}"

    /** Which squares look different, worked out on the phone. [differs] compares one spot, from 0 to 1000 of the screen in tenths. */
    fun moved(differs: (x: Int, y: Int) -> Boolean): List<String> = buildList {
        for (down in 0 until rows) for (across in 0 until columns) {
            var n = 0
            // The middle of the square, where the piece is. Its edges may only be lit up.
            for (i in 1..SPOTS) for (j in 1..SPOTS) {
                val x = left * 10 + (right - left) * 10 * (across * 10 + 2 + 6 * i / (SPOTS + 1)) / (columns * 10)
                val y = top * 10 + (bottom - top) * 10 * (down * 10 + 2 + 6 * j / (SPOTS + 1)) / (rows * 10)
                if (differs(x, y)) n++
            }
            if (n >= SPOTS * SPOTS / 6) add(name(across, down))
        }
    }

    fun bounds(s: ScreenSnapshot) = Bounds(Place.x(left, s), Place.y(top, s), Place.x(right, s), Place.y(bottom, s))

    private companion object {
        const val MOST = 20
        const val LEAST = 8
        const val SPOTS = 6
        val SQUARE = Regex("([a-t]) ?(\\d{1,2})")
    }
}
