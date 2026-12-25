package app.bodi.core.screen

/** The little that Bodi needs from a live accessibility node. The Android layer adapts to it. */
interface RawNode {
    val className: String
    val text: String?
    val description: String?
    val hint: String?
    val viewId: String?
    val bounds: Bounds
    val visible: Boolean
    val clickable: Boolean
    val longClickable: Boolean
    val editable: Boolean
    val scrollable: Boolean
    val checkable: Boolean
    val checked: Boolean
    val enabled: Boolean
    val focused: Boolean
    val password: Boolean
    val heading: Boolean
    val childCount: Int
    fun child(index: Int): RawNode?
}

/**
 * Turns an app's nested view tree into the flat list a person would describe.
 *
 * A chat row is usually an unnamed clickable box with three texts inside. Like a screen reader,
 * this names the box after its contents, so it reads as one button and not as four things.
 */
class TreeFlattener(private val maxNodes: Int = 600, private val maxDepth: Int = 60) {

    class Result(val nodes: List<UiNode>, val sources: List<RawNode>)

    fun flatten(roots: List<RawNode>, width: Int, height: Int): Result {
        val nodes = ArrayList<UiNode>()
        val sources = ArrayList<RawNode>()
        val screen = Bounds(0, 0, width, height)

        fun visit(raw: RawNode, depth: Int, insideNamedRow: Boolean) {
            if (nodes.size >= maxNodes || depth > maxDepth || !raw.visible) return
            val b = raw.bounds
            val onScreen = !b.isEmpty && b.left < screen.right && b.right > screen.left && b.top < screen.bottom && b.bottom > screen.top
            val acts = raw.clickable || raw.longClickable || raw.editable || raw.scrollable || raw.checkable
            val ownLabel = !raw.text.isNullOrBlank() || !raw.description.isNullOrBlank() || !raw.hint.isNullOrBlank()
            var rowNamed = insideNamedRow

            if (onScreen && (acts || (ownLabel && !insideNamedRow))) {
                var description = raw.description.orEmpty()
                if ((raw.clickable || raw.checkable) && !ownLabel && !raw.scrollable) {
                    description = childText(raw, 0).distinct().joinToString(" · ").take(300)
                    rowNamed = description.isNotEmpty()
                }
                nodes += UiNode(
                    ref = nodes.size,
                    type = raw.className.substringAfterLast('.'),
                    // Never copied, so it can never be logged, stored or sent.
                    text = if (raw.password) "" else raw.text.orEmpty(),
                    description = description,
                    hint = raw.hint.orEmpty(),
                    viewId = raw.viewId.orEmpty(),
                    bounds = b,
                    clickable = raw.clickable, longClickable = raw.longClickable, editable = raw.editable,
                    scrollable = raw.scrollable, checkable = raw.checkable, checked = raw.checked,
                    enabled = raw.enabled, focused = raw.focused, password = raw.password, heading = raw.heading,
                )
                sources += raw
            }
            for (i in 0 until raw.childCount) raw.child(i)?.let { visit(it, depth + 1, rowNamed) }
        }
        roots.forEach { visit(it, 0, false) }
        return Result(nodes, sources)
    }

    private fun childText(raw: RawNode, depth: Int): List<String> {
        if (depth > 6) return emptyList()
        val out = ArrayList<String>()
        for (i in 0 until raw.childCount) {
            val c = raw.child(i) ?: continue
            // Something clickable inside a row is its own button.
            if (!c.visible || c.password || c.clickable || c.editable) continue
            val label = c.text?.takeIf { it.isNotBlank() } ?: c.description?.takeIf { it.isNotBlank() }
            if (label != null) out += label.trim() else out += childText(c, depth + 1)
        }
        return out
    }
}
