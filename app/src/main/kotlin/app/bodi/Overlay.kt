package app.bodi

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.delay
import kotlin.math.abs

/** Everything Bodi draws over other apps: the orb, the glass card and the teaching spotlight. Main thread only. */
class Overlay(private val context: Context, private val actions: Actions) {
    interface Actions { fun locked(): Boolean; fun orbTapped(); fun stop(); fun answer(yes: Boolean); fun typed(text: String); fun typingStarted() }

    private val d = context.resources.displayMetrics.density
    private var size = context.displaySize()
    private fun dp(v: Int) = (v * d).toInt()

    private val orb = OrbView(context)
    private val orbWindow = GlassWindow(context, orb, 32 * d, glass = false) {
        width = dp(64); height = dp(64); gravity = Gravity.TOP or Gravity.START
        x = size.x - dp(72); y = size.y * 6 / 10
        flags = flags or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
    }

    private val status = label(14f, Skin.VOLT, medium = true)
    private val words = label(20f, Skin.PAPER).apply { setLineSpacing(0f, 1.2f); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE }
    private val scroll = object : ScrollView(context) {
        override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, MeasureSpec.makeMeasureSpec((size.y * .22f).toInt(), MeasureSpec.AT_MOST))
    }.apply { isVerticalScrollBarEnabled = false; addView(words) }
    private val no = button("No", 0x2EFFFFFF, Color.WHITE) { actions.answer(false) }
    private val yes = button("Yes", Skin.VOLT, Skin.INK) { actions.answer(true) }
    private val choices = row(no, yes).apply { visibility = View.GONE }
    private val input = EditText(context).apply {
        hint = "Type to Bodi"; setTextColor(Color.WHITE); setHintTextColor(0x80FFFFFF.toInt()); textSize = 17f; background = pill(0x1FFFFFFF); setPadding(dp(16), dp(12), dp(16), dp(12))
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES; imeOptions = EditorInfo.IME_ACTION_SEND; visibility = View.GONE
        setOnEditorActionListener { _, _, _ -> text.toString().trim().let { if (it.isNotEmpty()) actions.typed(it) }; text.clear(); showInput(false); true }
    }
    private val typeButton = button("Type", 0x1FFFFFFF, Color.WHITE) { showInput(input.visibility != View.VISIBLE) }
    private val stopButton = button("Stop", 0x1FFFFFFF, Color.WHITE) { actions.stop() }
    private val hideButton = button("Hide", 0x1FFFFFFF, Color.WHITE) { putAway() }.apply { contentDescription = "Hide this card" }
    private val controls = row(typeButton, stopButton, hideButton)
    private val card = object : LinearLayout(context) {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var x0 = 0f; private var y0 = 0f

        /** A swipe down puts the card away, unless it is scrolling the words. */
        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) { x0 = e.rawX; y0 = e.rawY }
            val down = e.rawY - y0
            return e.actionMasked == MotionEvent.ACTION_MOVE && !typing && down > slop && down > abs(e.rawX - x0) && !scroll.canScrollVertically(-1)
        }

        @SuppressLint("ClickableViewAccessibility") // The Hide button does the same for people who can't swipe.
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val down = (e.rawY - y0).coerceAtLeast(0f)
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> alpha = (1 - down / height.coerceAtLeast(1)).coerceIn(.3f, 1f)
                MotionEvent.ACTION_UP -> { alpha = 1f; if (down > dp(48) && !typing) putAway() }
                MotionEvent.ACTION_CANCEL -> alpha = 1f
            }
            return true
        }
    }.apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(16), dp(20), dp(16))
        addView(status); addView(scroll, gap(6)); addView(choices, gap(14)); addView(input, gap(12)); addView(controls, gap(14))
    }
    private val cardWindow = GlassWindow(context, card, 30 * d, glass = true) {
        width = cardWidth(); height = WRAP_CONTENT
        gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; y = dp(20); windowAnimations = android.R.style.Animation_InputMethod
    }
    private val spotlight = SpotlightView(context).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
    private val spotWindow = GlassWindow(context, spotlight, 0f, glass = false) {
        width = MATCH_PARENT; height = MATCH_PARENT; flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
    }
    private var cardShown = false
    /** The user put the card away, so only a question or a new request brings it back. */
    private var away = false

    init {
        orb.onTap = { if (reaching == 0) actions.orbTapped() }
        orb.onHold = { wake(); show(); showInput(true) }
        orb.onDrag = { dx, dy, done -> orbHome = null; if (done) snap() else orbWindow.change { x += dx.toInt(); y = (y + dy.toInt()).coerceIn(dp(24), size.y - dp(96)) } }
        orbWindow.show()
        card.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> card.post(::clearOfCard) }
    }

    /** Where the user left the orb, while a tall card has pushed it up. */
    private var orbHome: Int? = null

    private fun clearOfCard() {
        if (!cardShown || atTop) return
        val top = IntArray(2).also(card::getLocationOnScreen)[1]
        val highest = top - dp(64 + 8)
        val y = orbHome ?: orbWindow.place.y
        if (y > highest) { orbHome = y; orbWindow.change { this.y = highest.coerceAtLeast(dp(24)) } } else orbBack()
    }

    private fun orbBack() { orbHome?.let { home -> orbHome = null; orbWindow.change { y = home } } }

    fun mood(m: Mood) { orb.mood = m }

    /** A long task can't go on behind a locked screen, so the screen stays on until it is finished. */
    fun keepAwake(on: Boolean) { if (awake != on) { awake = on; orbWindow.keepAwake(on) } }
    private var awake = false
    fun level(v: Float) { orb.level = v }
    fun status(t: String?) { status.text = t.orEmpty(); status.visibility = if (t.isNullOrBlank()) View.GONE else View.VISIBLE; if (!t.isNullOrBlank()) show() }

    fun text(t: String, append: Boolean) {
        if (append) words.append(t) else words.text = t
        if (words.text.isNotBlank()) { show(); scroll.post { scroll.fullScroll(View.FOCUS_DOWN) } }
    }

    fun question(q: String?, yesNo: Boolean) {
        choices.visibility = if (q != null && yesNo) View.VISIBLE else View.GONE
        if (q != null) { words.text = q; wake(); show() }
    }

    fun wake() { away = false }
    fun putAway() { hide(); away = true }
    /** The conversation is over. */
    fun rest() { hide(); away = false }

    fun show() { if (!cardShown && !away) { cardShown = true; place(typing || actions.locked()); cardWindow.show(); card.post(::clearOfCard) } }
    fun hide() { if (cardShown) { cardShown = false; showInput(false); cardWindow.hide(); orbBack() } }

    /** A new request starts on a clean card. */
    fun clear() { words.text = "" }

    /** Keeps everything on screen when the phone is turned or unfolded. */
    fun refit() {
        orbBack()
        val old = size
        size = context.displaySize()
        orbWindow.change {
            x = if (x + dp(32) < old.x / 2) dp(8) else size.x - dp(72)
            y = (y.toLong() * size.y / old.y.coerceAtLeast(1)).toInt().coerceIn(dp(24), size.y - dp(96))
        }
        cardWindow.change { width = cardWidth() }
    }

    private fun cardWidth() = minOf(size.x - dp(24), dp(520))
    val typing get() = input.visibility == View.VISIBLE

    /** Up out of the way of a keyboard, or of the PIN pad and emergency button on a locked phone. Otherwise within thumb's reach. */
    private fun place(top: Boolean) {
        atTop = top
        cardWindow.change { gravity = (if (top) Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL; y = dp(if (top) 48 else 20) }
    }
    private var atTop = false

    private fun showInput(on: Boolean) {
        place(on || actions.locked())
        if (on) actions.typingStarted()
        input.visibility = if (on) View.VISIBLE else View.GONE
        cardWindow.typing(on)
        val ime = context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
        if (on) { input.requestFocus(); input.postDelayed({ ime.showSoftInput(input, 0) }, 120) } else ime.hideSoftInputFromWindow(input.windowToken, 0)
    }

    fun spotlight(target: RectF?) { spotlight.target = target; if (target != null) spotWindow.show() else spotWindow.hide() }

    /** Bodi is pressing something itself. Should that ever land on its own card, it must not count as the user's finger. */
    private var reaching = 0

    /** Lets a touch or screenshot reach the app underneath. */
    suspend fun aside(photo: Boolean, block: suspend () -> Unit) {
        val windows = listOf(orbWindow, cardWindow)
        reaching++
        try {
            windows.forEach { it.touchable(false); if (photo) it.unseen(true) }
            // For a touch this is only used when a window really is in the way, and a slow phone takes a while to let touches through one.
            delay(if (photo) 50 else 200)
            block()
        } finally {
            windows.forEach { it.touchable(true); if (photo) it.unseen(false) }
            reaching--
        }
    }

    fun close() = listOf(orbWindow, cardWindow, spotWindow).forEach { it.close() }

    private fun snap() {
        val from = orbWindow.place.x
        val to = if (from + dp(32) < size.x / 2) dp(8) else size.x - dp(72)
        ValueAnimator.ofInt(from, to).apply { duration = 260; interpolator = PathInterpolator(.2f, .9f, .2f, 1f); addUpdateListener { v -> orbWindow.change { x = v.animatedValue as Int } }; start() }
    }

    private fun label(size: Float, color: Int, medium: Boolean = false) = TextView(context).apply {
        textSize = size; setTextColor(color); typeface = context.resources.getFont(if (medium) R.font.words_strong else R.font.words)
    }
    private fun pill(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = 100 * d }
    private fun button(t: String, bg: Int, fg: Int, click: () -> Unit) = label(16f, fg, medium = true).apply {
        text = t; gravity = Gravity.CENTER; minHeight = dp(50); isClickable = true; isFocusable = true
        background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), pill(bg), null); setOnClickListener { if (reaching == 0) click() }
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(v: View, i: android.view.accessibility.AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(v, i); i.className = "android.widget.Button" }
        }
    }
    private fun row(vararg views: View) = LinearLayout(context).apply {
        views.forEachIndexed { i, v -> addView(v, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { if (i > 0) marginStart = dp(10) }) }
    }
    private fun gap(top: Int) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(top) }
}
