package app.bodi

import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.sin

/**
 * Clear glass: a faint tint, a brighter top edge where light would catch, and a hairline rim.
 * The blur itself is done by the system compositor on the GPU, so it costs the app nothing.
 */
class GlassDrawable(private val radius: Float, private val density: Float, private val blurred: Boolean) : Drawable() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = density }
    private val r = RectF()

    override fun onBoundsChange(b: android.graphics.Rect) {
        r.set(b)
        // White text needs 4.5:1 contrast even over a white app; without blur, busy pictures need more.
        fill.color = if (blurred) Color.argb(172, 17, 20, 14) else Color.argb(228, 19, 22, 16)
        sheen.shader = LinearGradient(0f, r.top, 0f, r.bottom, intArrayOf(Color.argb(26, 255, 255, 255), Color.argb(8, 255, 255, 255), Color.TRANSPARENT), floatArrayOf(0f, .35f, 1f), Shader.TileMode.CLAMP)
        rim.shader = LinearGradient(r.left, r.top, r.right, r.bottom, intArrayOf(Color.argb(130, 255, 255, 255), Color.argb(28, 255, 255, 255), Color.argb(70, 255, 255, 255)), null, Shader.TileMode.CLAMP)
    }

    override fun draw(c: Canvas) {
        c.drawRoundRect(r, radius, radius, fill)
        c.drawRoundRect(r, radius, radius, sheen)
        val h = density / 2
        c.drawRoundRect(r.left + h, r.top + h, r.right - h, r.bottom - h, radius, radius, rim)
    }

    override fun getOutline(o: Outline) = o.setRoundRect(bounds, radius)
    override fun setAlpha(a: Int) = Unit
    override fun setColorFilter(f: ColorFilter?) = Unit
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Bodi's colours. The app's own pages use the same. */
object Skin {
    const val INK = 0xFF0C0E09.toInt()
    const val PAPER = 0xFFF5F4EE.toInt()
    const val VOLT = 0xFFD3F84B.toInt()
}

/** The whole display, including behind the status and navigation bars, which is how Android measures what is on it. */
fun Context.displaySize(): Point {
    val wm = getSystemService(WindowManager::class.java)
    if (Build.VERSION.SDK_INT >= 30) return wm.maximumWindowMetrics.bounds.let { Point(it.width(), it.height()) }
    @Suppress("DEPRECATION") return Point().also { wm.defaultDisplay.getRealSize(it) }
}

/** A floating window with real background blur. Overlay views alone can't have that, but a dialog window can. */
class GlassWindow(service: Context, content: View, private val radius: Float, glass: Boolean, setup: WindowManager.LayoutParams.() -> Unit) {
    private val dialog = Dialog(service, R.style.Glass)
    private val window = dialog.window!!
    private var blur = 0

    init {
        window.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
        window.addFlags(BASE_FLAGS)
        dialog.setCancelable(false)
        dialog.setContentView(content)
        if (glass) {
            val density = service.resources.displayMetrics.density
            val wm = service.getSystemService(WindowManager::class.java)
            fun paint(blur: Boolean) = window.setBackgroundDrawable(GlassDrawable(radius, density, blur))
            if (Build.VERSION.SDK_INT >= 31) {
                blur = (28 * density).toInt(); window.setBackgroundBlurRadius(blur)
                paint(wm.isCrossWindowBlurEnabled)
                // Battery saver turns blur off; the tint follows so text stays readable.
                wm.addCrossWindowBlurEnabledListener { paint(it) }
            } else paint(false)
        } else window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.attributes = window.attributes.apply { dimAmount = 0f; setup() }
    }

    fun show() { if (!dialog.isShowing) runCatching { dialog.show() } }
    fun hide() { if (dialog.isShowing) dialog.hide() }
    fun close() = dialog.dismiss()
    fun change(block: WindowManager.LayoutParams.() -> Unit) { window.attributes = window.attributes.apply(block) }
    /** Out of a photograph. The blur is a thing of its own, and would stay behind and smudge what is under it. */
    fun unseen(on: Boolean) {
        if (Build.VERSION.SDK_INT >= 31 && blur > 0) window.setBackgroundBlurRadius(if (on) 0 else blur)
        change { alpha = if (on) 0f else 1f }
    }
    val place: WindowManager.LayoutParams get() = window.attributes

    fun keepAwake(on: Boolean) = if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    fun touchable(on: Boolean) = if (on) window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) else window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
    fun typing(on: Boolean) = if (on) window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) else window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)

    private companion object {
        const val BASE_FLAGS = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
    }
}

enum class Mood { IDLE, LISTENING, WORKING, SPEAKING }

/** Bodi's face: a drop of light. Still when idle, so it uses no power until spoken to. */
class OrbView(context: Context) : View(context) {
    var onTap: () -> Unit = {}
    var onHold: () -> Unit = {}
    var onDrag: (dx: Float, dy: Float, done: Boolean) -> Unit = { _, _, _ -> }
    var mood = Mood.IDLE
        set(v) { if (field != v) { field = v; stateDescription(v); invalidate() } }
    var level = 0f

    // Its window never takes the keyboard, so the grey square Android draws for focus would mean nothing.
    init { defaultFocusHighlightEnabled = false }

    private val body = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lobe = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val inside = android.graphics.Path()
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f; private var downY = 0f; private var dragging = false
    private val hold = Runnable { dragging = true; performLongClick() }

    init { contentDescription = "Bodi"; isClickable = true; stateDescription(Mood.IDLE) }

    private fun stateDescription(m: Mood) {
        if (Build.VERSION.SDK_INT >= 30) stateDescription = when (m) { Mood.IDLE -> "Double tap to talk"; Mood.LISTENING -> "Listening"; Mood.WORKING -> "Working"; Mood.SPEAKING -> "Speaking" }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val r = minOf(w, h) / 2f
        // Everything is drawn around the middle at full size, and then scaled.
        body.shader = RadialGradient(-r * .22f, -r * .3f, r * 1.05f, intArrayOf(0xFFFBFFE6.toInt(), 0xFFE6FF7E.toInt(), Skin.VOLT, 0xFF7FA31A.toInt(), 0xFF1F2B06.toInt()), floatArrayOf(0f, .22f, .5f, .8f, 1f), Shader.TileMode.CLAMP)
        glow.shader = RadialGradient(0f, 0f, r, intArrayOf(0x8CD3F84B.toInt(), 0x38D3F84B, 0x00D3F84B), floatArrayOf(.45f, .72f, 1f), Shader.TileMode.CLAMP)
        lobe.shader = RadialGradient(0f, 0f, r * .5f, intArrayOf(0xB3FFFFFF.toInt(), 0x4DF4FFC4, 0x00F4FFC4), floatArrayOf(0f, .45f, 1f), Shader.TileMode.CLAMP)
        shine.shader = LinearGradient(0f, -r * .62f, 0f, -r * .1f, 0xA6FFFFFF.toInt(), 0x00FFFFFF, Shader.TileMode.CLAMP)
        arc.shader = android.graphics.SweepGradient(0f, 0f, intArrayOf(0x00FFFFFF, 0x59F2FFBE, 0xFFFFFFFF.toInt(), 0x00FFFFFF), floatArrayOf(0f, .3f, .62f, .64f))
        arc.strokeWidth = r * .07f
        inside.rewind(); inside.addCircle(0f, 0f, r * CORE, android.graphics.Path.Direction.CW)
    }

    /** What is shown runs after what is so, each at its own pace, so that nothing ever jumps. */
    private class Spring(var at: Float, private val stiff: Float, private val damp: Float) {
        var speed = 0f
        fun to(goal: Float, dt: Float): Float { speed += ((goal - at) * stiff - speed * damp) * dt; at += speed * dt; return at }
        fun rests(goal: Float) = abs(goal - at) < .004f && abs(speed) < .02f
    }
    private val awake = Spring(0f, 180f, 22f)
    private val voice = Spring(0f, 420f, 26f)
    private val works = Spring(0f, 140f, 22f)
    private val press = Spring(1f, 520f, 24f)
    private var pressed = false
    private var phase = 0f
    private var drawnAt = 0L

    override fun onDraw(c: Canvas) {
        val now = android.os.SystemClock.uptimeMillis()
        val dt = ((now - drawnAt) / 1000f).coerceIn(.004f, .032f); drawnAt = now
        val on = if (mood == Mood.IDLE) 0f else 1f
        val loud = if (mood == Mood.LISTENING || mood == Mood.SPEAKING) level.coerceIn(0f, 1f) else 0f
        val busy = if (mood == Mood.WORKING) 1f else 0f
        val finger = if (pressed) .88f else 1f
        val a = awake.to(on, dt).coerceIn(0f, 1.2f); val v = voice.to(loud, dt).coerceIn(0f, 1.2f); val w = works.to(busy, dt).coerceIn(0f, 1f)
        phase += dt * (1.1f + 2.6f * w + 3.2f * v)
        val r = minOf(width, height) / 2f
        c.save(); c.translate(width / 2f, height / 2f)
        // At rest it is small and a little see-through, and leaves the app to itself.
        val size = press.to(finger, dt) * (RESTS + (1 - RESTS) * a)
        c.scale(size, size)
        val clear = (255 * (.72f + .28f * a)).toInt().coerceIn(0, 255)
        glow.alpha = (255 * a.coerceAtMost(1f) * (.35f + .65f * v + .25f * w)).toInt().coerceIn(0, 255)
        c.save(); (.86f + .16f * v).let { c.scale(it, it) }; c.drawCircle(0f, 0f, r, glow); c.restore()
        val swell = 1 + .1f * v
        c.save(); c.scale(swell, swell)
        body.alpha = clear; c.drawCircle(0f, 0f, r * CORE, body)
        if (a > .02f) {
            c.clipPath(inside)
            lobe.alpha = (200 * a.coerceAtMost(1f)).toInt().coerceIn(0, 255)
            // Three lights drifting in the glass, further apart the louder it is.
            for (i in 0..2) {
                val turn = phase * (1f + .27f * i) + i * 2.1f; val far = r * (.16f + .26f * v + .1f * w)
                c.save(); c.translate(far * kotlin.math.cos(turn), far * sin(turn * 1.18f)); c.drawCircle(0f, 0f, r * .5f, lobe); c.restore()
            }
        }
        shine.alpha = clear; c.drawOval(-r * .36f, -r * .6f, r * .36f, -r * .14f, shine)
        c.restore()
        if (w > .02f) {
            arc.alpha = (255 * w).toInt(); c.rotate(phase * 95f % 360f)
            c.drawCircle(0f, 0f, r * .8f, arc)
        }
        c.restore()
        if (mood != Mood.IDLE || !awake.rests(on) || !voice.rests(loud) || !works.rests(busy) || !press.rests(finger)) postInvalidateOnAnimation()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; dragging = false; pressed = true; invalidate(); postDelayed(hold, 550) }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.rawX - downX; val dy = e.rawY - downY
                if (!dragging && (abs(dx) > slop || abs(dy) > slop)) { dragging = true; removeCallbacks(hold) }
                if (dragging) { onDrag(dx, dy, false); downX = e.rawX; downY = e.rawY }
            }
            MotionEvent.ACTION_UP -> { pressed = false; invalidate(); removeCallbacks(hold); if (dragging) onDrag(0f, 0f, true) else performClick() }
            MotionEvent.ACTION_CANCEL -> { pressed = false; invalidate(); removeCallbacks(hold); onDrag(0f, 0f, true) }
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); onTap(); return true }
    override fun performLongClick(): Boolean { onHold(); return true }

    private companion object { const val CORE = .66f; const val RESTS = .78f }
}

/** Dims everything except the one thing to press. Never intercepts touches. */
class SpotlightView(context: Context) : View(context) {
    var target: RectF? = null
        set(v) { field = v; invalidate() }
    private val d = resources.displayMetrics.density
    private val shade = Paint().apply { color = Color.argb(120, 0, 0, 0) }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4 * d; color = Skin.VOLT }
    private val path = android.graphics.Path().apply { fillType = android.graphics.Path.FillType.EVEN_ODD }

    override fun onDraw(c: Canvas) {
        val at = IntArray(2).also(::getLocationOnScreen)
        val t = RectF(target ?: return).apply { offset(-at[0].toFloat(), -at[1].toFloat()); inset(-8 * d, -8 * d) }
        path.rewind(); path.addRect(0f, 0f, width.toFloat(), height.toFloat(), android.graphics.Path.Direction.CW); path.addRoundRect(t, 18 * d, 18 * d, android.graphics.Path.Direction.CW)
        c.drawPath(path, shade)
        val beat = (sin(android.os.SystemClock.uptimeMillis() / 260.0).toFloat() + 1) * 3 * d
        t.inset(-beat, -beat)
        c.drawRoundRect(t, 20 * d, 20 * d, ring)
        postInvalidateOnAnimation()
    }
}
