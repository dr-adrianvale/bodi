package app.bodi.core.life

import app.bodi.core.action.Direction
import app.bodi.core.action.Phone
import app.bodi.core.action.SystemKey
import app.bodi.core.screen.ScreenSnapshot
import app.bodi.core.screen.UiNode
import kotlinx.serialization.Serializable

/** REFLEX needed no model, LEARNED replayed an earlier task, NEW was worked out by the model. */
enum class How(val title: String) { REFLEX("Everyday requests"), LEARNED("Tasks done before"), NEW("New tasks") }

/** From the end of the request to the first thing Bodi did, and to the end of the task. */
@Serializable data class Timing(val how: How, val firstMoveMs: Long, val totalMs: Long)

data class Pace(val how: How, val firstMoveMs: Long, val totalMs: Long, val times: Int)

/** Real timings from this phone, so claims about speed can be checked and not just made. */
object Speed {
    const val KEEP = 300

    /** Medians, because one slow connection should not hide what usually happens. */
    fun summary(timings: List<Timing>): List<Pace> = How.entries.mapNotNull { how ->
        val t = timings.filter { it.how == how }.ifEmpty { return@mapNotNull null }
        Pace(how, median(t.map { it.firstMoveMs }), median(t.map { it.totalMs }), t.size)
    }

    fun spoken(timings: List<Timing>): String {
        val paces = summary(timings).ifEmpty { return "I haven't timed anything yet. Ask me to do a few things first." }
        return "On this phone, " + paces.joinToString(". ") { "${it.how.title.lowercase()} start in ${say(it.firstMoveMs)} and finish in ${say(it.totalMs)}" } + "."
    }

    fun say(ms: Long) = if (ms < 1000) "$ms milliseconds" else "%.1f seconds".format(java.util.Locale.ENGLISH, ms / 1000.0)

    private fun median(v: List<Long>) = v.sorted()[v.size / 2]
}

/** Notes when Bodi first does something. Looking at the screen does not count. */
internal class TimedPhone(private val real: Phone, private val clock: () -> Long, /** Something was pressed or submitted. */ private val pressed: () -> Unit = {}) : Phone by real {
    @Volatile var firstMove: Long? = null

    private fun note() { if (firstMove == null) firstMove = clock() }

    override suspend fun tap(node: UiNode, on: ScreenSnapshot): Boolean { note(); return real.tap(node, on).also { if (it) pressed() } }
    override suspend fun submit(node: UiNode, on: ScreenSnapshot) = real.submit(node, on).also { if (it) pressed() }
    override suspend fun longPress(node: UiNode, on: ScreenSnapshot): Boolean { note(); return real.longPress(node, on).also { if (it) pressed() } }
    override suspend fun type(node: UiNode, on: ScreenSnapshot, text: String): Boolean { note(); return real.type(node, on, text) }
    override suspend fun scroll(node: UiNode?, on: ScreenSnapshot, direction: Direction): Boolean { note(); return real.scroll(node, on, direction) }
    override suspend fun press(key: SystemKey): Boolean { note(); return real.press(key) }
    override suspend fun openApp(name: String): Boolean { note(); return real.openApp(name) }
    override suspend fun openUrl(url: String): Boolean { note(); return real.openUrl(url) }
}
