package app.bodi.core.screen

/** What a step did, told from the screen before it and the one after. */
object Changes {
    /** Nothing at all is different, down to the last digit. */
    fun none(a: ScreenSnapshot, b: ScreenSnapshot) =
        a === b || a.packageName == b.packageName && a.structureHash == b.structureHash && a.allText == b.allText && a.nodes.size == b.nodes.size && values(a) == values(b)

    /** Different in more than a clock or a video's timer. */
    fun real(a: ScreenSnapshot, b: ScreenSnapshot) =
        a.packageName != b.packageName || a.structureHash != b.structureHash || a.nodes.size != b.nodes.size || plain(a.allText) != plain(b.allText) || values(a) != values(b)

    /** Mostly what was there before, so there is no new page to wait for. */
    fun samePage(a: ScreenSnapshot, b: ScreenSnapshot): Boolean {
        if (a.packageName != b.packageName) return false
        val old = labels(a); val now = labels(b).toSet()
        return old.isNotEmpty() && old.count { it in now } * 2 >= old.size
    }

    /** In a few words, or null if there is nothing useful to say. */
    fun tell(a: ScreenSnapshot, b: ScreenSnapshot): String? {
        if (none(a, b)) return if (labels(b).size < FEW) "nothing readable changed, so look to see" else "nothing on the screen changed"
        if (a.packageName != b.packageName) return "now in ${b.appName.ifBlank { "another app" }}"
        val old = labels(a).toSet()
        val new = b.nodes.filter { it.spokenLabel.isNotEmpty() && !it.password && it.spokenLabel !in old }
        fun list(n: List<UiNode>) = n.take(8).joinToString(", ") { "“${it.spokenLabel.take(30)}”" }
        val wasFront = a.nodes.maxOfOrNull { it.layer } ?: 0; val front = b.nodes.maxOfOrNull { it.layer } ?: 0
        if (front > wasFront) return "a popup opened" + b.nodes.filter { it.layer == front }.let { p -> val named = p.filter { it.spokenLabel.isNotEmpty() }; if (named.isEmpty()) " that names nothing, so look to see it" else ": ${list(named)}" }
        val shut = if (front < wasFront) "the popup closed" else null
        val marked = b.nodes.firstOrNull { it.selected && it.spokenLabel.isNotEmpty() && a.nodes.none { o -> o.selected && o.spokenLabel == it.spokenLabel } }?.let { "“${it.spokenLabel.take(30)}” is now selected" }
        val shows = if (new.isEmpty()) null else "new: ${list(new.take(4))}"
        return listOfNotNull(shut, marked, shows).joinToString(", ").ifEmpty { null }
    }

    private fun labels(s: ScreenSnapshot) = s.nodes.filter { !it.password }.map { it.spokenLabel }.filter { it.isNotEmpty() }
    /** What is typed or switched, which can change without any label doing so. */
    private fun values(s: ScreenSnapshot) = s.nodes.filter { it.editable || it.checkable || it.selected || it.focused }.map { listOf(it.text, it.checked, it.selected, it.focused) }
    private fun plain(s: String) = s.replace(DIGITS, "#")
    private val DIGITS = Regex("\\d+")
    private const val FEW = 3
}
