package app.bodi

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.RequiresApi
import app.bodi.core.action.Apps
import app.bodi.core.action.Direction
import app.bodi.core.action.Phone
import app.bodi.core.action.Picture
import app.bodi.core.action.Settling
import app.bodi.core.action.SystemKey
import app.bodi.core.action.Touch
import app.bodi.core.live.Glimpse
import app.bodi.core.play.Pixels
import app.bodi.core.screen.Again
import app.bodi.core.screen.Board
import app.bodi.core.screen.Bounds
import app.bodi.core.screen.Pane
import app.bodi.core.screen.Place
import app.bodi.core.screen.RawNode
import app.bodi.core.screen.ScreenSnapshot
import app.bodi.core.screen.TreeFlattener
import app.bodi.core.screen.UiNode
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Hands and eyes, through Android's accessibility service. */
class AndroidPhone(
    private val service: AccessibilityService,
    /** Keeps Bodi's own windows off this part of the screen from now on. */
    private val clearOf: (Rect) -> Unit = {},
    /** Moves Bodi's own windows out of the way while [block] touches or photographs the screen. */
    private val outOfTheWay: suspend (photo: Boolean, block: suspend () -> Unit) -> Unit,
) : Phone {
    private val changes = AtomicInteger()
    @Volatile private var lastChange = 0L
    private val flattener = TreeFlattener()
    private val captures = ArrayDeque<Pair<ScreenSnapshot, List<RawNode>>>()
    private val names = HashMap<String, String>()

    /** Called for every accessibility event; must stay trivial. */
    fun onChange() { changes.incrementAndGet(); lastChange = SystemClock.uptimeMillis() }

    override suspend fun peek() = lookAt(keep = false)

    override suspend fun screen(): ScreenSnapshot {
        val s = lookAt()
        // While a page is being swapped for another, Android can show nothing at all for a moment.
        return if (s.nodes.isNotEmpty()) s else { delay(150); lookAt() }
    }

    private suspend fun lookAt(keep: Boolean = true): ScreenSnapshot = withContext(Dispatchers.Default) {
        // Bodi's own windows, and anything else that only floats above for accessibility, are not part of the phone's screen.
        val windows = service.windows.filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && it.type != MAGNIFIER }.sortedByDescending { it.layer }
        val apps = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && !it.isInPictureInPictureMode }
        val roots = HashMap<Int, AccessibilityNodeInfo?>()
        fun root(w: AccessibilityWindowInfo) = roots.getOrPut(w.id) { rootOf(w) }
        val front = windows.firstOrNull { it.isActive && it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD && root(it) != null } ?: apps.firstOrNull { root(it) != null }
        val main = front?.let(::root) ?: service.rootInActiveWindow
        val pkg = main?.packageName?.toString().orEmpty()
        val size = service.displaySize()

        // A menu, a dialog or a row of reactions is a window of its own, in front of the page and often not the active one.
        val same = if (front == null) emptyList() else windows.filter { it === front || (it in apps && root(it)?.packageName?.toString() == pkg) }
        fun covers(w: AccessibilityWindowInfo) = area(w).let { it.width >= size.x * .9f && it.height >= size.y * .6f }
        val floor = if (same.lastOrNull()?.let(::covers) != false) 0 else 1
        val layers = same.indices.map { same.lastIndex - it + floor }
        val panes = windows.map { w ->
            val at = same.indexOf(w)
            if (at >= 0) Pane(area(w), layers[at], packageName = pkg)
            else (if (w.type == AccessibilityWindowInfo.TYPE_APPLICATION) root(w)?.packageName?.toString().orEmpty() else "").let { p -> Pane(area(w), -1, ownerOf(w, p), p) }
        }
        val flat = flattener.flatten(if (front == null) listOfNotNull(main?.let(::Live)) else same.mapNotNull { w -> root(w)?.let(::Live) }, size.x, size.y, layers)
        val title = (front?.takeIf { it.isActive } ?: windows.firstOrNull { it.isActive })?.title?.toString().orEmpty()
        val snapshot = ScreenSnapshot(
            pkg, appName(pkg), title, flat.nodes, size.x, size.y,
            windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }, SystemClock.uptimeMillis(), panes, isGame(pkg),
        )
        if (keep) synchronized(captures) { captures.addLast(snapshot to flat.sources); while (captures.size > KEPT) captures.removeFirst() }
        snapshot
    }

    private fun area(w: AccessibilityWindowInfo) = Rect().also(w::getBoundsInScreen).let { Bounds(it.left, it.top, it.right, it.bottom) }

    private fun ownerOf(w: AccessibilityWindowInfo, pkg: String) = when (w.type) {
        AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "the keyboard"
        AccessibilityWindowInfo.TYPE_APPLICATION -> if (pkg.isEmpty()) "another app" else appName(pkg)
        else -> w.title?.toString()?.ifBlank { null }?.let { "the phone's own $it" } ?: "part of the phone itself"
    }

    private fun rootOf(w: AccessibilityWindowInfo): AccessibilityNodeInfo? =
        // Fetching the tree in bulk avoids one cross-process call per node.
        if (Build.VERSION.SDK_INT >= 33) w.getRoot(AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_HYBRID) else w.root

    /**
     * The live element behind [node], but only if it still is what the snapshot said. Apps redraw their
     * lists all the time, so if that object is gone, the same thing is looked for once more.
     */
    private suspend fun live(node: UiNode, on: ScreenSnapshot): AccessibilityNodeInfo? {
        held(node, on)?.let { return it }
        val now = lookAt()
        return Again.same(node, on, now)?.let { held(it, now) }
    }

    private fun held(node: UiNode, on: ScreenSnapshot): AccessibilityNodeInfo? {
        val source = synchronized(captures) { captures.lastOrNull { it.first === on }?.second?.getOrNull(node.ref) } as? Live ?: return null
        if (!source.info.refresh() || !source.info.isVisibleToUser) return null
        val now = flattener.describe(Live(source.info), node.ref, on.width, on.height, node.layer)
        val same = now.viewId == node.viewId && now.type == node.type && (node.editable || now.spokenLabel == node.spokenLabel)
        return source.info.takeIf { same }
    }

    override suspend fun tap(node: UiNode, on: ScreenSnapshot): Boolean {
        val n = live(node, on) ?: return false
        return (n.isClickable && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) || press(n, node, on, Touch.TAP)
    }

    override suspend fun longPress(node: UiNode, on: ScreenSnapshot): Boolean {
        val n = live(node, on) ?: return false
        return (n.isLongClickable && n.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) || press(n, node, on, Touch.HOLD)
    }

    /** Presses the glass over [n], where it is now, at a spot that nothing else covers. */
    private suspend fun press(n: AccessibilityNodeInfo, node: UiNode, on: ScreenSnapshot, ms: Long): Boolean {
        val b = Live(n).bounds
        val (x, y) = Place.spotOn(node, on) ?: return false
        // It may have moved since, as when a list scrolls under it.
        return gesture(Touch(x + b.left - node.bounds.left, y + b.top - node.bounds.top, ms = ms).takeIf { b.has(it.x, it.y) } ?: return false)
    }

    override suspend fun touch(touch: Touch, on: ScreenSnapshot): Boolean {
        val hit = Place.under(touch.x, touch.y, on)
        if (hit.owner != null) return false
        // What is there must still be there.
        hit.node?.let { if (live(it, on)?.let { n -> Live(n).bounds.has(touch.x, touch.y) } != true) return false }
        return gesture(touch)
    }

    override suspend fun type(node: UiNode, on: ScreenSnapshot, text: String): Boolean {
        val n = live(node, on) ?: return false
        if (n.isPassword) return false
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        if (!n.isFocused) n.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        if (n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return true
        n.performAction(AccessibilityNodeInfo.ACTION_CLICK); delay(150)
        return n.refresh() && n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    override suspend fun submit(node: UiNode, on: ScreenSnapshot): Boolean {
        val n = live(node, on) ?: return false
        return Build.VERSION.SDK_INT >= 30 && n.performAction(AccessibilityAction.ACTION_IME_ENTER.id)
    }

    override suspend fun scroll(node: UiNode?, on: ScreenSnapshot, direction: Direction): Boolean {
        val list = (node ?: on.nodes.filter { it.scrollable }.maxWithOrNull(compareBy({ it.layer }, Place::area)))?.let { live(it, on) }
        val exact = when (direction) {
            Direction.UP -> AccessibilityAction.ACTION_SCROLL_UP; Direction.DOWN -> AccessibilityAction.ACTION_SCROLL_DOWN
            Direction.LEFT -> AccessibilityAction.ACTION_SCROLL_LEFT; Direction.RIGHT -> AccessibilityAction.ACTION_SCROLL_RIGHT
        }
        if (list != null && exact in list.actionList && list.performAction(exact.id)) return true
        val w = on.width.toFloat(); val h = on.height.toFloat()
        val (from, to) = when (direction) {
            Direction.DOWN -> (w / 2 to h * .72f) to (w / 2 to h * .28f); Direction.UP -> (w / 2 to h * .28f) to (w / 2 to h * .72f)
            Direction.RIGHT -> (w * .8f to h / 2) to (w * .2f to h / 2); Direction.LEFT -> (w * .2f to h / 2) to (w * .8f to h / 2)
        }
        return gesture(Touch(from.first.toInt(), from.second.toInt(), to.first.toInt(), to.second.toInt(), ms = 180))
    }

    override suspend fun lockRecording(mic: UiNode, on: ScreenSnapshot, locked: suspend () -> Boolean): Boolean {
        val n = live(mic, on) ?: return false
        val r = Rect().also(n::getBoundsInScreen)
        var ok = false
        if (!r.isEmpty) outOfTheWay(false) { ok = SlideToLock(service).run(Bounds(r.left, r.top, r.right, r.bottom), on.width, on.height, locked) }
        return ok
    }

    override suspend fun press(key: SystemKey) = service.performGlobalAction(
        when (key) {
            SystemKey.BACK -> AccessibilityService.GLOBAL_ACTION_BACK; SystemKey.HOME -> AccessibilityService.GLOBAL_ACTION_HOME
            SystemKey.RECENTS -> AccessibilityService.GLOBAL_ACTION_RECENTS; SystemKey.NOTIFICATIONS -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            SystemKey.QUICK_SETTINGS -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
        },
    )

    /** Reading every app's name takes a slow phone a second or more, so it happens before anyone asks. */
    @Volatile private var apps: Apps? = null
    suspend fun learnApps(): Apps = withContext(Dispatchers.Default) {
        val pm = service.packageManager
        Apps(pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0).map { it.loadLabel(pm).toString() to it.activityInfo.packageName }).also { apps = it }
    }

    override fun isApp(name: String) = apps?.isCertain(name) == true

    override fun finds(name: String) = apps?.find(name) != null
    override fun near(name: String) = apps?.near(name).orEmpty()

    override suspend fun openApp(name: String): Boolean {
        val intent = (apps ?: learnApps()).find(name)?.let(service.packageManager::getLaunchIntentForPackage) ?: return false
        return start(intent)
    }

    override suspend fun openUrl(url: String): Boolean {
        val uri = Uri.parse(url)
        val intent = when (uri.scheme?.lowercase()) {
            "smsto", "sms" -> Intent(Intent.ACTION_SENDTO, uri).putExtra("sms_body", url.substringAfter("body=", "").let(Uri::decode))
            "whatsapp" -> Intent(Intent.ACTION_VIEW, uri).setPackage(whatsApp(service.packageManager) ?: "com.whatsapp")
            "tel" -> Intent(Intent.ACTION_DIAL, uri)
            else -> Intent(Intent.ACTION_VIEW, uri)
        }
        return start(intent)
    }

    private fun start(i: Intent) = runCatching { service.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess

    private val settling = Settling(SystemClock::uptimeMillis, changes::get, { lastChange }, ::screen)
    override suspend fun settle(before: ScreenSnapshot, timeoutMs: Long) = settling.settle(before, timeoutMs)

    override suspend fun picture(): Picture? = shoot()?.let { encode(it, PLAIN) }

    override suspend fun picture(on: ScreenSnapshot, part: Bounds?, board: Board?): Picture? = shoot()?.let { full ->
        moved = last?.takeIf { it.width == full.width && it.height == full.height }?.let { was -> board?.let { b -> withContext(Dispatchers.Default) { b.moved { x, y -> differ(was, full, (x * full.width / 10_000).coerceIn(0, full.width - 1), (y * full.height / 10_000).coerceIn(0, full.height - 1)) } } } }.orEmpty()
        last = full
        withContext(Dispatchers.Default) { Marks.draw(full, on, part, service.resources.displayMetrics.density, board) }.let { encode(it, MARKED) }
    }

    override var moved: List<String> = emptyList(); private set

    private fun differ(a: Bitmap, b: Bitmap, x: Int, y: Int): Boolean {
        val p = a.getPixel(x, y); val q = b.getPixel(x, y)
        return kotlin.math.abs(Color.red(p) - Color.red(q)) + kotlin.math.abs(Color.green(p) - Color.green(q)) + kotlin.math.abs(Color.blue(p) - Color.blue(q)) > 90
    }

    /** Bodi's own windows are painted over instead of hidden, because hiding them every second would flicker. */
    override suspend fun glimpse(): Glimpse? {
        if (Build.VERSION.SDK_INT < 30) return null
        // Android 11 allows one picture a second for everything, so most of that is left for when a picture is really needed.
        val now = SystemClock.uptimeMillis()
        if (Build.VERSION.SDK_INT == 30 && now - glimpsed < SPARING_MS) return Glimpse.MISSED
        glimpsed = now
        val shot = photograph { null } ?: return Glimpse.MISSED
        return withContext(Dispatchers.Default) {
            val own = service.windows.filter { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }.map(::area)
                // One that covers everything is a drawing over the screen that can be seen through.
                .filter { it.width * it.height.toLong() < shot.width * shot.height.toLong() * 6 / 10 }
            val full = if (own.isEmpty()) shot else shot.copy(Bitmap.Config.ARGB_8888, true).also { b ->
                val c = Canvas(b); val grey = Paint().apply { color = Color.GRAY }
                own.forEach { c.drawRect(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat(), grey) }
            }
            val small = Bitmap.createScaledBitmap(Bitmap.createScaledBitmap(full, 128, 128, true), Glimpse.SIDE, Glimpse.SIDE, true)
            val px = IntArray(Glimpse.SIDE * Glimpse.SIDE).also { small.getPixels(it, 0, Glimpse.SIDE, 0, 0, Glimpse.SIDE, Glimpse.SIDE) }
            Glimpse(IntArray(px.size) { n ->
                val x = (n % Glimpse.SIDE) * full.width / Glimpse.SIDE; val y = (n / Glimpse.SIDE) * full.height / Glimpse.SIDE
                if (own.any { x < it.right && x + full.width / Glimpse.SIDE >= it.left && y < it.bottom && y + full.height / Glimpse.SIDE >= it.top }) Glimpse.COVERED
                else (Color.red(px[n]) * 3 + Color.green(px[n]) * 6 + Color.blue(px[n])) / 10
            }) { encode(full, WATCHED) }
        }
    }
    private var glimpsed = 0L

    /** The screen as the model last saw it. */
    private var last: Bitmap? = null

    override suspend fun looksDifferent(board: Board?): Boolean? {
        val before = last ?: return null
        val now = shoot() ?: return null
        if (now.width != before.width || now.height != before.height) return true
        return withContext(Dispatchers.Default) {
            val part = board?.let { b -> Bounds(b.left * now.width / 1000, b.top * now.height / 1000, b.right * now.width / 1000, b.bottom * now.height / 1000) } ?: Bounds(0, now.height / 20, now.width, now.height)
            var other = 0
            // The middle of small cells, so that a piece that moved is noticed and a flicker is not.
            for (i in 0 until CELLS) for (j in 0 until CELLS) {
                val x = part.left + part.width * (2 * i + 1) / (2 * CELLS); val y = part.top + part.height * (2 * j + 1) / (2 * CELLS)
                if (differ(before, now, x, y)) other++
            }
            other >= CELLS * CELLS / 400
        }
    }

    /** About five hundred across, which is plenty to tell squares and pieces apart, and quick to go through. */
    override suspend fun pixels(clear: Boolean): Pixels? {
        if (Build.VERSION.SDK_INT < 30) return null
        val full = (if (clear) shoot() else photograph { delay(350); photograph { delay(800); photograph { null } } }) ?: return null
        val own = if (clear) emptyList() else service.windows.filter { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }.map(::area).filter { it.width * it.height.toLong() < full.width * full.height.toLong() * 6 / 10 }
        return withContext(Dispatchers.Default) {
            val by = (full.width / ACROSS).coerceAtLeast(1)
            val small = if (by == 1) full else Bitmap.createScaledBitmap(full, full.width / by, full.height / by, true)
            val px = IntArray(small.width * small.height).also { small.getPixels(it, 0, small.width, 0, 0, small.width, small.height) }
            for (i in px.indices) px[i] = px[i] and 0xFFFFFF
            Pixels(small.width, small.height, px, own.map { Bounds(it.left / by, it.top / by, it.right / by, it.bottom / by) })
        }
    }

    override fun makeRoom(area: Bounds) { service.mainExecutor.execute { clearOf(Rect(area.left, area.top, area.right, area.bottom)) } }

    private suspend fun shoot(): Bitmap? {
        if (Build.VERSION.SDK_INT < 30) return null
        var shot: Bitmap? = null
        // Newer phones allow three pictures a second, older ones one.
        outOfTheWay(true) { shot = photograph { delay(350); photograph { delay(800); photograph { null } } } }
        return shot
    }

    private suspend fun encode(full: Bitmap, longest: Int): Picture = withContext(Dispatchers.Default) {
        val scale = (longest.toFloat() / maxOf(full.width, full.height)).coerceAtMost(1f)
        val small = Bitmap.createScaledBitmap(full, (full.width * scale).toInt(), (full.height * scale).toInt(), true)
        val out = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 75, it) }
        Picture(Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP), small.width, small.height)
    }

    /** Android limits how often the screen may be photographed; [tooSoon] decides what to do then. */
    @RequiresApi(30)
    private suspend fun photograph(tooSoon: suspend () -> Bitmap?): Bitmap? {
        var early = false
        val shot = withTimeoutOrNull(ANSWER_MS) { suspendCancellableCoroutine<Bitmap?> { c ->
                service.takeScreenshot(Display.DEFAULT_DISPLAY, service.mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(r: AccessibilityService.ScreenshotResult) {
                        val b = r.hardwareBuffer.use { buffer -> Bitmap.wrapHardwareBuffer(buffer, r.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false) }
                        if (c.isActive) c.resume(b)
                    }
                    override fun onFailure(code: Int) { early = code == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT; if (c.isActive) c.resume(null) }
                })
        } }
        return if (early) tooSoon() else shot
    }

    private suspend fun gesture(t: Touch): Boolean {
        val finger = Path().apply { moveTo(t.x.toFloat(), t.y.toFloat()) }
        val moves = t.toX != t.x || t.toY != t.y
        val way = if (moves) Path().apply { moveTo(t.x.toFloat(), t.y.toFloat()); lineTo(t.toX.toFloat(), t.toY.toFloat()) } else finger
        return clear(t) {
            if (moves && t.holdMs > 0) {
                // Rest first, then move without lifting.
                val rest = GestureDescription.StrokeDescription(finger, 0, t.holdMs, true)
                send(rest) && send(rest.continueStroke(way, 0, t.ms, false))
            } else send(*Array(t.times) { GestureDescription.StrokeDescription(way, it * (t.ms + BETWEEN_MS), t.ms) })
        }
    }

    /** Bodi's own windows only need to give way if they are in the way. */
    private suspend fun clear(t: Touch, block: suspend () -> Boolean): Boolean {
        val path = Rect(minOf(t.x, t.toX), minOf(t.y, t.toY), maxOf(t.x, t.toX) + 1, maxOf(t.y, t.toY) + 1).apply { inset(-NEAR, -NEAR) }
        // Android 11 can report a window where it used to be.
        val free = Build.VERSION.SDK_INT >= 31 && service.windows.none { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && Rect.intersects(Rect().also(it::getBoundsInScreen), path) }
        if (free) return block()
        var ok = false
        outOfTheWay(false) { ok = block() }
        return ok
    }

    private suspend fun send(vararg strokes: GestureDescription.StrokeDescription): Boolean = withTimeoutOrNull(ANSWER_MS + strokes.sumOf { it.startTime + it.duration }) { suspendCancellableCoroutine { c ->
        val g = GestureDescription.Builder().apply { strokes.forEach(::addStroke) }.build()
        val sent = service.dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { if (c.isActive) c.resume(true) }
            override fun onCancelled(d: GestureDescription?) { if (c.isActive) c.resume(false) }
        }, null)
        if (!sent && c.isActive) c.resume(false)
    } } ?: false

    private val games = HashMap<String, Boolean>()
    private fun isGame(pkg: String): Boolean = synchronized(games) {
        games.getOrPut(pkg) { runCatching { service.packageManager.getApplicationInfo(pkg, 0).category == ApplicationInfo.CATEGORY_GAME }.getOrDefault(false) }
    }

    private fun appName(pkg: String): String = synchronized(names) {
        names.getOrPut(pkg) {
            val pm = service.packageManager
            try { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } catch (_: PackageManager.NameNotFoundException) {
                pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }
            }
        }
    }

    class Live(val info: AccessibilityNodeInfo) : RawNode {
        override val className get() = info.className?.toString().orEmpty()
        // An empty box reports its hint as text; treating that as typed words would be wrong.
        override val text get() = if (info.isShowingHintText) null else info.text?.toString()
        override val description get() = (info.contentDescription ?: info.tooltipText)?.toString()
        override val hint get() = info.hintText?.toString()
        override val viewId get() = info.viewIdResourceName
        override val bounds: Bounds by lazy { Rect().also(info::getBoundsInScreen).let { Bounds(it.left, it.top, it.right, it.bottom) } }
        override val visible get() = info.isVisibleToUser
        override val clickable get() = info.isClickable
        override val longClickable get() = info.isLongClickable
        override val editable get() = info.isEditable
        override val scrollable get() = info.isScrollable
        override val checkable get() = info.isCheckable
        @Suppress("DEPRECATION") override val checked get() = info.isChecked
        override val enabled get() = info.isEnabled
        override val focused get() = info.isFocused
        override val password get() = info.isPassword
        override val heading get() = info.isHeading
        override val selected get() = info.isSelected
        override val childCount get() = info.childCount
        override fun child(index: Int): RawNode? = info.getChild(index)?.let(::Live)
    }

    companion object {
        /** Enough for a page to be read several times over while a step waits, without losing the one it started from. */
        private const val KEPT = 10
        /** The longest side, in pixels. Small print is still readable at the second, which has numbers on it too. */
        private const val PLAIN = 1100
        private const val ACROSS = 500
        private const val MARKED = 1440
        private const val WATCHED = 960
        private const val SPARING_MS = 2_500L
        private const val CELLS = 64
        /** Android has always answered long before this. If it ever does not, everything after would wait for ever. */
        private const val ANSWER_MS = 3_000L
        private const val BETWEEN_MS = 90L
        private const val NEAR = 24
        /** Not named before Android 12. */
        private const val MAGNIFIER = 6
        /** WhatsApp, or WhatsApp Business for people who only have that. */
        fun whatsApp(pm: PackageManager) = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { pm.getLaunchIntentForPackage(it) != null }
    }
}
