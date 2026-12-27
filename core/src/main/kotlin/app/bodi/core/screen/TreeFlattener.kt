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
    val selected: Boolean get() = false
    val childCount: Int
    fun child(index: Int): RawNode?
}

/**
 * Turns an app's nested view tree into the flat list a person would describe.
 *
 * A chat row is usually an unnamed clickable box with three texts inside. Like a screen reader,
 * this names the box after its contents, so it reads as one button and not as four things.
 *
 * Pictures the app says nothing about are kept too. A sticker or a reaction is often no more than that.
 */
class TreeFlattener(private val maxNodes: Int = 600, private val maxDepth: Int = 60) {

    class Result(val nodes: List<UiNode>, val sources: List<RawNode>)

    /** [layers] says how far in front each root is, and [roots] come front first. */
    fun flatten(roots: List<RawNode>, width: Int, height: Int, layers: List<Int> = emptyList()): Result {
        val nodes = ArrayList<UiNode>()
        val sources = ArrayList<RawNode>()
        val screen = Bounds(0, 0, width, height)

        fun visit(raw: RawNode, depth: Int, layer: Int, insideNamedRow: Boolean, insidePicture: Boolean) {
            if (nodes.size >= maxNodes || depth > maxDepth || !raw.visible) return
            val b = raw.bounds
            val onScreen = !b.isEmpty && b.left < screen.right && b.right > screen.left && b.top < screen.bottom && b.bottom > screen.top
            var rowNamed = insideNamedRow
            var pictured = insidePicture
            if (onScreen) {
                val n = describe(raw, nodes.size, width, height, layer)
                val bare = n.picture && !n.actionable && n.spokenLabel.isEmpty()
                if (if (bare) !insidePicture && (!insideNamedRow || isBig(b, width)) else n.actionable || (n.spokenLabel.isNotEmpty() && !insideNamedRow)) {
                    nodes += n; sources += raw
                    if (n.actionable && !n.scrollable) { rowNamed = rowNamed || speaksFor(raw, n); pictured = pictured || n.picture }
                }
            }
            for (i in 0 until raw.childCount) raw.child(i)?.let { visit(it, depth + 1, layer, rowNamed, pictured) }
        }
        roots.forEachIndexed { i, r -> visit(r, 0, layers.getOrElse(i) { 0 }, insideNamedRow = false, insidePicture = false) }
        return Result(nodes, sources)
    }

    /** One element on its own, which is all it takes to see whether it is still the same one. */
    fun describe(raw: RawNode, ref: Int, width: Int, height: Int, layer: Int = 0): UiNode {
        val ownLabel = hasLabel(raw)
        val row = isRow(raw, height)
        val inside = if (row && !ownLabel) contents(raw) else ""
        val image = "Image" in raw.className
        return UiNode(
            ref = ref,
            type = raw.className.substringAfterLast('.'),
            // Never copied, so it can never be logged, stored or sent.
            text = if (raw.password) "" else raw.text.orEmpty(),
            description = if (inside.isNotEmpty()) inside.take(LONGEST) else raw.description.orEmpty(),
            hint = raw.hint.orEmpty(),
            viewId = raw.viewId.orEmpty(),
            bounds = raw.bounds,
            clickable = raw.clickable, longClickable = raw.longClickable, editable = raw.editable,
            scrollable = raw.scrollable, checkable = raw.checkable, checked = raw.checked,
            enabled = raw.enabled, focused = raw.focused, password = raw.password, heading = raw.heading, selected = raw.selected,
            picture = if (image) !ownLabel && raw.bounds.run { minOf(this.width, this.height) } >= width * SMALLEST else row && holdsPicture(raw, width, any = !ownLabel && inside.isEmpty(), 0),
            layer = layer,
        )
    }

    private fun hasLabel(raw: RawNode) = !raw.text.isNullOrBlank() || !raw.description.isNullOrBlank() || !raw.hint.isNullOrBlank()

    /** Something pressed as a whole. A page that happens to be pressable is not: naming it after all it holds would hide the things on it. */
    private fun isRow(raw: RawNode, height: Int) = (raw.clickable || raw.checkable || raw.longClickable) && !raw.scrollable && !raw.editable && raw.bounds.height <= height * TALLEST

    /** Whether the name given to a row says everything the texts inside it do. */
    private fun speaksFor(raw: RawNode, n: UiNode) = !hasLabel(raw) && n.description.isNotEmpty() && n.description.length < LONGEST

    private fun contents(raw: RawNode) = childText(raw, 0).distinct().joinToString(" · ")

    private fun isBig(b: Bounds, width: Int) = minOf(b.width, b.height) >= width * BIG

    private fun holdsPicture(raw: RawNode, width: Int, any: Boolean, depth: Int): Boolean {
        if (depth > 6) return false
        for (i in 0 until raw.childCount) {
            val c = raw.child(i) ?: continue
            if (!c.visible || c.clickable || c.editable) continue
            if ("Image" in c.className && !hasLabel(c) && (any || isBig(c.bounds, width))) return true
            if (holdsPicture(c, width, any, depth + 1)) return true
        }
        return false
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

    private companion object {
        const val LONGEST = 300
        /** Of the screen's height. */
        const val TALLEST = .45f
        /** Of the screen's width. Smaller pictures without a name are decoration. */
        const val SMALLEST = .07f
        /** A photo or a sticker, and not the face beside a name. */
        const val BIG = .2f
    }
}
