package app.bodi

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import app.bodi.core.screen.Board
import app.bodi.core.screen.Bounds
import app.bodi.core.screen.Place
import app.bodi.core.screen.ScreenSnapshot

/** Draws on a picture what a model needs to point with: a number on everything that can be pressed, and lines to tell places by. */
object Marks {
    fun draw(full: Bitmap, on: ScreenSnapshot, part: Bounds?, density: Float, board: Board? = null): Bitmap {
        val whole = Bounds(0, 0, full.width, full.height)
        val p = part?.let { Bounds(it.left.coerceIn(0, full.width - 1), it.top.coerceIn(0, full.height - 1), it.right.coerceAtMost(full.width), it.bottom.coerceAtMost(full.height)) }?.takeIf { !it.isEmpty } ?: whole
        // Enlarged before drawing, so the numbers stay small beside what they mark.
        val zoom = if (part == null) 1f else 1.6f
        val out = Bitmap.createBitmap((p.width * zoom).toInt(), (p.height * zoom).toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.scale(zoom, zoom); c.translate(-p.left.toFloat(), -p.top.toFloat())
        c.drawBitmap(full, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
        val d = density / zoom

        val line = Paint().apply { strokeWidth = d; color = 0x5000E5FF }
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11 * d; color = Color.WHITE; typeface = Typeface.DEFAULT_BOLD }
        val back = Paint(Paint.ANTI_ALIAS_FLAG)
        fun tag(text: String, x: Float, y: Float, fill: Int) {
            val w = label.measureText(text) + 5 * d; val h = 14 * d
            val left = x.coerceIn(p.left.toFloat(), (p.right - w).coerceAtLeast(p.left.toFloat())); val top = y.coerceIn(p.top.toFloat(), (p.bottom - h).coerceAtLeast(p.top.toFloat()))
            back.color = fill
            c.drawRoundRect(RectF(left, top, left + w, top + h), 3 * d, 3 * d, back)
            c.drawText(text, left + 2.5f * d, top + h - 3.5f * d, label)
        }

        // The squares say where everything is, so the other lines would only be in the way there.
        val field = board?.bounds(on)
        board?.let { b ->
            val f = field!!
            line.color = 0xC0FF2D95.toInt()
            for (i in 0..b.columns) { val x = f.left + f.width * i / b.columns.toFloat(); c.drawLine(x, f.top.toFloat(), x, f.bottom.toFloat(), line) }
            for (i in 0..b.rows) { val y = f.top + f.height * i / b.rows.toFloat(); c.drawLine(f.left.toFloat(), y, f.right.toFloat(), y, line) }
            val size = label.textSize; label.textSize = 9 * d
            for (across in 0 until b.columns) for (down in 0 until b.rows) tag(b.name(across, down), f.left + f.width * across / b.columns.toFloat(), f.top + f.height * down / b.rows.toFloat(), 0x90000000.toInt())
            label.textSize = size; line.color = 0x5000E5FF
        }

        val every = if (part == null) 100 else 50
        for (i in every until 1000 step every) {
            val x = i * on.width / 1000f; val y = i * on.height / 1000f
            if (x > p.left && x < p.right) { if (field == null) c.drawLine(x, p.top.toFloat(), x, p.bottom.toFloat(), line); tag("x$i", x, p.top.toFloat(), 0xB0006070.toInt()) }
            if (y > p.top && y < p.bottom) { if (field == null) c.drawLine(p.left.toFloat(), y, p.right.toFloat(), y, line); tag("y$i", p.left.toFloat(), y, 0xB0006070.toInt()) }
        }

        val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * d }
        for (n in Place.marks(on)) {
            val b = n.bounds
            if (b.right <= p.left || b.left >= p.right || b.bottom <= p.top || b.top >= p.bottom) continue
            val colour = COLOURS[n.ref % COLOURS.size]
            edge.color = colour
            c.drawRoundRect(RectF(b.left + d, b.top + d, b.right - d, b.bottom - d), 4 * d, 4 * d, edge)
            tag("${n.ref}", b.left.toFloat(), b.top.toFloat(), colour)
        }
        return out
    }

    /** Dark enough for white numbers. Neighbours differ. */
    private val COLOURS = intArrayOf(0xFFD6006C.toInt(), 0xFF6A1BD1.toInt(), 0xFF0B6B2E.toInt(), 0xFFB34700.toInt(), 0xFF0D47C4.toInt())
}
