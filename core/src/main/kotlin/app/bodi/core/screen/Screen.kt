package app.bodi.core.screen

/** Screen rectangle in physical pixels. */
data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2
    val isEmpty get() = width <= 0 || height <= 0
}

/**
 * One thing on screen, copied out of the live accessibility tree.
 *
 * It is a plain value on purpose: nothing here can go stale halfway through a decision, and
 * everything that reasons about screens can be tested without a phone.
 */
data class UiNode(
    /** Position in this snapshot. Only meaningful together with that snapshot. */
    val ref: Int,
    val type: String,
    val text: String = "",
    val description: String = "",
    val hint: String = "",
    val viewId: String = "",
    val bounds: Bounds,
    val clickable: Boolean = false,
    val longClickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val enabled: Boolean = true,
    val focused: Boolean = false,
    val password: Boolean = false,
    val heading: Boolean = false,
) {
    val actionable get() = clickable || longClickable || editable || scrollable || checkable

    /** What a person would call this, or empty if the app never said. */
    val spokenLabel: String
        get() = when {
            password -> hint.ifBlank { description }.ifBlank { "password" }
            text.isNotBlank() -> text
            description.isNotBlank() -> description
            hint.isNotBlank() -> hint
            else -> ""
        }.trim()

    val isUnlabelled get() = actionable && !scrollable && spokenLabel.isEmpty()

    /** `com.whatsapp:id/send_btn` → `send_btn` */
    val shortId get() = viewId.substringAfterLast('/', "")
}

data class ScreenSnapshot(
    val packageName: String,
    val appName: String,
    val title: String = "",
    val nodes: List<UiNode>,
    val width: Int,
    val height: Int,
    val keyboardOpen: Boolean = false,
    val capturedAtMs: Long = 0,
) {
    fun node(ref: Int): UiNode? = nodes.getOrNull(ref)?.takeIf { it.ref == ref } ?: nodes.firstOrNull { it.ref == ref }

    val allText: String by lazy {
        nodes.asSequence().filterNot { it.password }.map { it.spokenLabel }.filter { it.isNotEmpty() }.distinct().joinToString("\n")
    }

    /** Changes when the screen meaningfully changes, not when a clock ticks or a video plays. */
    val structureHash: Int by lazy {
        var h = packageName.hashCode()
        for (n in nodes) if (n.actionable) h = 31 * h + (n.type + n.shortId + n.checked + stableText(n)).hashCode()
        h
    }

    private fun stableText(n: UiNode) = if (n.password) "" else n.spokenLabel.replace(DIGITS, "#").take(40)

    companion object {
        private val DIGITS = Regex("\\d+")
        val EMPTY = ScreenSnapshot("", "", nodes = emptyList(), width = 0, height = 0)
    }
}
