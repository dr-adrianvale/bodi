package app.bodi.core.play

import app.bodi.core.screen.Bounds
import kotlin.math.abs

/** A picture as numbers: 0xRRGGBB, row by row. */
class Pixels(val width: Int, val height: Int, private val rgb: IntArray, /** Where something of Bodi's own lies over it. */ private val covered: List<Bounds> = emptyList()) {
    fun covers(b: Squares) = covered.any { it.left < b.left + b.side * 8 && it.right > b.left && it.top < b.top + b.side * 8 && it.bottom > b.top }
    operator fun get(x: Int, y: Int) = rgb[y * width + x]
}

/** What stands on a square, as far as a glance can tell. */
enum class Stands { NOTHING, LIGHT, DARK }

/** Eight by eight squares on the screen, in pixels, from [left] and [top], each [side] wide. */
data class Squares(val left: Float, val top: Float, val side: Float) {
    /** The middle of the square in this column from the left and row from the top. */
    fun middle(across: Int, down: Int) = (left + side * (across + .5f)).toInt() to (top + side * (down + .5f)).toInt()
}

/**
 * Finds a chessboard in a picture and sees which squares are taken, without being told what app it is.
 *
 * A board is the one thing on a screen where two colours take turns sixty-four times, and that shows in the corners of its
 * squares, where no piece reaches. It takes a few hundredths of a second, so nothing has to be asked of a model.
 */
object BoardEye {
    /** [last] is where it was a moment ago, which is looked at first and costs nothing. */
    fun find(p: Pixels, last: Squares? = null): Squares? {
        if (last != null && last.left + last.side * 8 <= p.width && last.top + last.side * 8 <= p.height && score(p, last.left, last.top, last.side, SURE) > 0) return last
        // First roughly, in a small copy, and then to the pixel.
        val f = maxOf(1, minOf(p.width, p.height) / ROUGH)
        val w = p.width / f; val h = p.height / f
        val small = Pixels(w, h, IntArray(w * h) { i -> average(p, i % w * f, i / w * f, f) })
        var best = 0f; var at: Squares? = null
        val most = minOf(w, h) / 8f
        var side = most
        while (side >= most * SMALLEST) {
            val span = side * 8
            var y = 0f
            while (y + span <= h) {
                var x = 0f
                while (x + span <= w) { val v = score(small, x, y, side, best); if (v > best) { best = v; at = Squares(x, y, side) }; x += 1f }
                y += 1f
            }
            side -= .25f
        }
        val r = at ?: return null
        if (best < SURE) return null
        var fine = Squares(r.left * f, r.top * f, r.side * f); best = 0f
        var by = f.toFloat()
        while (by >= .5f) {
            var better = fine
            for (s in -2..2) for (x in -2..2) for (y in -2..2) {
                val wide = s * by / 4
                val c = Squares(fine.left + x * by - wide * 4, fine.top + y * by - wide * 4, fine.side + wide)
                if (c.left < 0 || c.top < 0 || c.left + c.side * 8 > p.width || c.top + c.side * 8 > p.height) continue
                val v = edges(p, c, by * 2); if (v > best) { best = v; better = c }
            }
            if (better == fine) { by /= 2; best = edges(p, fine, by * 2) } else fine = better
        }
        return fine
    }

    /** What stands where, from the top left, row by row. */
    fun see(p: Pixels, b: Squares): List<Stands> {
        val lights = FloatArray(64); val taken = BooleanArray(64)
        for (i in 0..63) {
            val x0 = b.left + b.side * (i % 8); val y0 = b.top + b.side * (i / 8)
            val ground = corner(p, x0, y0, b.side)
            var other = 0; var all = 0; var light = 0L
            val step = maxOf(1, (b.side / 26).toInt())
            var y = (y0 + b.side * .2f).toInt()
            while (y < y0 + b.side * .8f) {
                var x = (x0 + b.side * .24f).toInt()
                while (x < x0 + b.side * .76f) { val c = p[x.coerceIn(0, p.width - 1), y.coerceIn(0, p.height - 1)]; all++; if (apart(c, ground) > UNLIKE) { other++; light += bright(c) }; x += step }
                y += step
            }
            // The dot that shows where a piece may go is much smaller than a piece.
            taken[i] = other > all * FILLS
            if (other > 0) lights[i] = light.toFloat() / other
        }
        val seen = lights.filterIndexed { i, _ -> taken[i] }
        if (seen.isEmpty()) return List(64) { Stands.NOTHING }
        // Two sides, two shades. Halfway between the lightest and the darkest tells them apart in any set of pieces.
        val sorted = seen.sorted(); val split = (sorted[sorted.size / 10] + sorted[sorted.size - 1 - sorted.size / 10]) / 2
        return List(64) { if (!taken[it]) Stands.NOTHING else if (lights[it] > split) Stands.LIGHT else Stands.DARK }
    }

    /** How surely two colours take turns here. Gives up early on most places. */
    private fun score(p: Pixels, x: Float, y: Float, side: Float, atLeast: Float): Float {
        fun at(c: Int, r: Int) = p[(x + side * (c + .1f)).toInt(), (y + side * (r + .12f)).toInt()]
        val a = at(3, 3); val b = at(4, 3)
        if (apart(a, b) < TURNS || apart(a, at(4, 4)) > ALIKE || apart(b, at(3, 4)) > ALIKE) return 0f
        var good = 0
        for (r in 0..7) for (c in 0..7) { val one = at(c, r); val mine = if ((r + c) % 2 == 0) a else b; val other = if ((r + c) % 2 == 0) b else a; if (apart(one, mine) < apart(one, other) && apart(one, mine) < ALIKE * 2) good++; if (r == 2 && c == 7 && good < 16) return 0f }
        val v = good + side / 1000
        return if (v > atLeast) v else 0f
    }

    /** How sharply the colour changes just where the squares should meet. */
    private fun edges(p: Pixels, b: Squares, near: Float): Float {
        var v = 0f
        val d = near.coerceIn(1f, b.side * .12f)
        fun px(x: Float, y: Float) = p[x.toInt().coerceIn(0, p.width - 1), y.toInt().coerceIn(0, p.height - 1)]
        for (r in 0..7) for (c in 1..7) for (at in floatArrayOf(.06f, .94f)) {
            val line = b.left + b.side * c; val along = b.top + b.side * (r + at)
            v += minOf(200, apart(px(line - d, along), px(line + d, along)))
            val over = b.top + b.side * c; val beside = b.left + b.side * (r + at)
            v += minOf(200, apart(px(beside, over - d), px(beside, over + d)))
        }
        return v
    }

    /** The square's own colour, whatever is lit up: the one that most of its corners agree on. */
    private fun corner(p: Pixels, x: Float, y: Float, side: Float): Int {
        val c = listOf(.08f to .08f, .92f to .08f, .08f to .92f, .92f to .92f, .5f to .05f, .05f to .5f).map { (a, b) -> p[(x + side * a).toInt().coerceIn(0, p.width - 1), (y + side * b).toInt().coerceIn(0, p.height - 1)] }
        return c.minBy { one -> c.sortedBy { apart(one, it) }.take(4).sumOf { apart(one, it) } }
    }

    private fun average(p: Pixels, x: Int, y: Int, f: Int): Int {
        var r = 0; var g = 0; var b = 0
        for (j in 0 until f) for (i in 0 until f) { val c = p[x + i, y + j]; r += c shr 16 and 255; g += c shr 8 and 255; b += c and 255 }
        val n = f * f; return (r / n shl 16) or (g / n shl 8) or b / n
    }
    private fun apart(a: Int, b: Int) = abs((a shr 16 and 255) - (b shr 16 and 255)) + abs((a shr 8 and 255) - (b shr 8 and 255)) + abs((a and 255) - (b and 255))
    private fun bright(c: Int) = (c shr 16 and 255) * 3 / 10 + (c shr 8 and 255) * 6 / 10 + (c and 255) / 10

    private const val ROUGH = 150
    private const val SMALLEST = .45f
    /** Squares out of 64 that have to fit. A last move lit up, a finger or a letter in a corner spoils a few. */
    private const val SURE = 52f
    private const val TURNS = 36
    private const val ALIKE = 40
    private const val UNLIKE = 45
    private const val FILLS = .3f
}
