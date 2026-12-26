package app.bodi

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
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
import app.bodi.core.action.Direction
import app.bodi.core.action.Phone
import app.bodi.core.action.Picture
import app.bodi.core.action.SystemKey
import app.bodi.core.screen.Bounds
import app.bodi.core.screen.RawNode
import app.bodi.core.screen.ScreenSnapshot
import app.bodi.core.screen.TreeFlattener
import app.bodi.core.screen.UiNode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import androidx.annotation.RequiresApi
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/** Hands and eyes, through Android's accessibility service. */
class AndroidPhone(
    private val service: AccessibilityService,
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

    override suspend fun screen(): ScreenSnapshot = withContext(Dispatchers.Default) {
        val windows = service.windows
        val root = windows.firstOrNull { it.isActive && it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.let(::rootOf)
            ?: windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.maxByOrNull { it.layer }?.let(::rootOf)
            ?: service.rootInActiveWindow
        val size = service.displaySize()
        val pkg = root?.packageName?.toString().orEmpty()
        val flat = flattener.flatten(listOfNotNull(root?.let(::Live)), size.x, size.y)
        val title = windows.firstOrNull { it.isActive }?.title?.toString().orEmpty()
        val snapshot = ScreenSnapshot(
            pkg, appName(pkg), title, flat.nodes, size.x, size.y,
            windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }, SystemClock.uptimeMillis(),
        )
        synchronized(captures) { captures.addLast(snapshot to flat.sources); while (captures.size > 4) captures.removeFirst() }
        snapshot
    }

    private fun rootOf(w: AccessibilityWindowInfo): AccessibilityNodeInfo? =
        // Fetching the tree in bulk avoids one cross-process call per node.
        if (Build.VERSION.SDK_INT >= 33) w.getRoot(AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_HYBRID) else w.root

    /** The live element behind [node], but only if it still is what the snapshot said. */
    private fun live(node: UiNode, on: ScreenSnapshot): AccessibilityNodeInfo? {
        val source = synchronized(captures) { captures.lastOrNull { it.first === on }?.second?.getOrNull(node.ref) } as? Live ?: return null
        if (!source.info.refresh() || !source.info.isVisibleToUser) return null
        val now = flattener.flatten(listOf(Live(source.info)), on.width, on.height).nodes.firstOrNull() ?: return null
        val same = now.viewId == node.viewId && now.type == node.type && (node.editable || now.spokenLabel == node.spokenLabel)
        return source.info.takeIf { same }
    }

    override suspend fun tap(node: UiNode, on: ScreenSnapshot): Boolean {
        val n = live(node, on) ?: return false
        return n.performAction(AccessibilityNodeInfo.ACTION_CLICK) || touch(n, 60)
    }

    override suspend fun longPress(node: UiNode, on: ScreenSnapshot): Boolean {
        val n = live(node, on) ?: return false
        return n.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK) || touch(n, 700)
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
        val list = (node ?: on.nodes.filter { it.scrollable }.maxByOrNull { it.bounds.width.toLong() * it.bounds.height })?.let { live(it, on) }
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
        return gesture(Path().apply { moveTo(from.first, from.second); lineTo(to.first, to.second) }, 180)
    }

    override suspend fun press(key: SystemKey) = service.performGlobalAction(
        when (key) {
            SystemKey.BACK -> AccessibilityService.GLOBAL_ACTION_BACK; SystemKey.HOME -> AccessibilityService.GLOBAL_ACTION_HOME
            SystemKey.RECENTS -> AccessibilityService.GLOBAL_ACTION_RECENTS; SystemKey.NOTIFICATIONS -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            SystemKey.QUICK_SETTINGS -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
        },
    )

    override suspend fun openApp(name: String): Boolean {
        val pm = service.packageManager
        val apps = withContext(Dispatchers.Default) {
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0).map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
        }
        val pkg = AppMatcher.find(name, apps) ?: return false
        val intent = pm.getLaunchIntentForPackage(pkg) ?: return false
        return start(intent)
    }

    override suspend fun openUrl(url: String): Boolean {
        val uri = Uri.parse(url)
        val intent = when (uri.scheme?.lowercase()) {
            "smsto", "sms" -> Intent(Intent.ACTION_SENDTO, uri).putExtra("sms_body", url.substringAfter("body=", "").let(Uri::decode))
            "whatsapp" -> Intent(Intent.ACTION_VIEW, uri).setPackage("com.whatsapp")
            "tel" -> Intent(Intent.ACTION_DIAL, uri)
            else -> Intent(Intent.ACTION_VIEW, uri)
        }
        return start(intent)
    }

    private fun start(i: Intent) = runCatching { service.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess

    override suspend fun settle(before: ScreenSnapshot, timeoutMs: Long): ScreenSnapshot {
        val start = SystemClock.uptimeMillis()
        val seen = changes.get()
        while (true) {
            delay(24)
            val now = SystemClock.uptimeMillis()
            val waited = now - start
            val changed = changes.get() != seen || lastChange > before.capturedAtMs
            if (changed && now - lastChange >= QUIET_MS) break
            // Video and animations never go quiet, so a real change in layout is enough.
            if (changed && waited > 500 && screen().structureHash != before.structureHash) break
            if ((!changed && waited > 700) || waited > timeoutMs) break
        }
        return screen()
    }

    override suspend fun picture(): Picture? {
        if (Build.VERSION.SDK_INT < 30) return null
        var shot: Bitmap? = null
        outOfTheWay(true) {
            shot = photograph { delay(1100); photograph { null } }
        }
        val full = shot ?: return null
        return withContext(Dispatchers.Default) {
            val scale = (1100f / maxOf(full.width, full.height)).coerceAtMost(1f)
            val small = Bitmap.createScaledBitmap(full, (full.width * scale).toInt(), (full.height * scale).toInt(), true)
            val out = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 72, it) }
            Picture(Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP), small.width, small.height)
        }
    }

    /** Android limits how often the screen may be photographed; [tooSoon] decides what to do then. */
    @RequiresApi(30)
    private suspend fun photograph(tooSoon: suspend () -> Bitmap?): Bitmap? {
        var early = false
        val shot = suspendCancellableCoroutine<Bitmap?> { c ->
                service.takeScreenshot(Display.DEFAULT_DISPLAY, service.mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(r: AccessibilityService.ScreenshotResult) {
                        val b = r.hardwareBuffer.use { buffer -> Bitmap.wrapHardwareBuffer(buffer, r.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false) }
                        c.resume(b)
                    }
                    override fun onFailure(code: Int) { early = code == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT; c.resume(null) }
                })
        }
        return if (early) tooSoon() else shot
    }

    private suspend fun touch(n: AccessibilityNodeInfo, ms: Long): Boolean {
        val r = Rect().also(n::getBoundsInScreen)
        if (r.isEmpty) return false
        return gesture(Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }, ms)
    }

    private suspend fun gesture(path: Path, ms: Long): Boolean {
        var ok = false
        outOfTheWay(false) {
            ok = suspendCancellableCoroutine { c ->
                val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build()
                val sent = service.dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(d: GestureDescription?) { if (c.isActive) c.resume(true) }
                    override fun onCancelled(d: GestureDescription?) { if (c.isActive) c.resume(false) }
                }, null)
                if (!sent && c.isActive) c.resume(false)
            }
        }
        return ok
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
        override val description get() = info.contentDescription?.toString()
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
        override val childCount get() = info.childCount
        override fun child(index: Int): RawNode? = info.getChild(index)?.let(::Live)
    }

    private companion object { const val QUIET_MS = 90L }
}

/** Finds an installed app from how someone says its name. */
object AppMatcher {
    fun find(spoken: String, apps: List<Pair<String, String>>): String? {
        val w = norm(spoken)
        if (w.isEmpty()) return null
        apps.firstOrNull { norm(it.first) == w }?.let { return it.second }
        ALIASES[w]?.let { id -> apps.firstOrNull { it.second in id }?.let { return it.second } }
        // Only an unambiguous partial match counts.
        apps.filter { norm(it.first).startsWith(w) && w.length >= 3 }.distinctBy { it.second }.singleOrNull()?.let { return it.second }
        return apps.filter { w.length >= 4 && w in norm(it.first) }.distinctBy { it.second }.singleOrNull()?.second
    }

    private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    private val ALIASES = mapOf(
        "tiktok" to setOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"), "browser" to setOf("com.android.chrome", "com.sec.android.app.sbrowser"),
        "internet" to setOf("com.android.chrome", "com.sec.android.app.sbrowser"), "email" to setOf("com.google.android.gm"), "twitter" to setOf("com.twitter.android"),
        "maps" to setOf("com.google.android.apps.maps"), "texts" to setOf("com.google.android.apps.messaging", "com.samsung.android.messaging"),
        "messages" to setOf("com.google.android.apps.messaging", "com.samsung.android.messaging"), "pictures" to setOf("com.google.android.apps.photos", "com.sec.android.gallery3d"),
    )
}
