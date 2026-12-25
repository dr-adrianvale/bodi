package app.bodi.core.screen

import kotlinx.serialization.Serializable

/**
 * A way to find "the same button" again on a later screen.
 *
 * Refs die with their snapshot. A selector survives, which lets one model reply carry several
 * steps, and lets a finished task be repeated later with no model at all.
 */
@Serializable
data class Selector(
    val packageName: String,
    val viewId: String,
    val label: String,
    val type: String,
    /** How many identical matches came before this one, so list rows are not confused. */
    val ordinal: Int,
    val matches: Int,
) {
    /**
     * Finds the element, or null when there is any doubt. Tapping the wrong thing is much worse
     * than asking again, so an ambiguous match is treated as no match.
     */
    fun find(screen: ScreenSnapshot): UiNode? {
        if (screen.packageName != packageName) return null
        val same = screen.nodes.filter { matches(it) }
        return when {
            same.size == 1 && matches == 1 -> same[0]
            same.size == matches -> same.getOrNull(ordinal)
            else -> null
        }
    }

    private fun matches(n: UiNode) = n.viewId == viewId && n.type == type && labelOf(n) == label

    companion object {
        fun of(node: UiNode, screen: ScreenSnapshot): Selector {
            val probe = Selector(screen.packageName, node.viewId, labelOf(node), node.type, 0, 1)
            val same = screen.nodes.filter { probe.matches(it) }
            return probe.copy(ordinal = same.indexOfFirst { it.ref == node.ref }.coerceAtLeast(0), matches = same.size.coerceAtLeast(1))
        }

        /** What someone typed is not part of a field's identity. */
        private fun labelOf(n: UiNode) = if (n.editable || n.password) n.hint.trim() else n.spokenLabel
    }
}

/** Finds an element by the words on it, for steps that refer to a screen not seen yet. */
object TextFinder {
    fun find(screen: ScreenSnapshot, wanted: String): UiNode? {
        val w = norm(wanted)
        if (w.isEmpty()) return null
        val candidates = screen.nodes.filter { it.enabled && !it.password }
        val exact = candidates.filter { norm(it.spokenLabel) == w }
        pick(exact, screen)?.let { return it }
        if (exact.isNotEmpty()) return null
        val word = Regex("(^|\\W)" + Regex.escape(w) + "(\\W|$)")
        return pick(candidates.filter { it.spokenLabel.length < 200 && word.containsMatchIn(norm(it.spokenLabel)) }, screen)
    }

    /** One real target, or nothing. Text inside a clickable row resolves to that row. */
    private fun pick(found: List<UiNode>, screen: ScreenSnapshot): UiNode? {
        val targets = found.mapNotNull { if (it.actionable) it else clickableAround(it, screen) }.distinctBy { it.ref }
        return targets.singleOrNull() ?: targets.filter { t -> targets.all { it.ref == t.ref || contains(it.bounds, t.bounds) } }.singleOrNull()
    }

    private fun clickableAround(n: UiNode, screen: ScreenSnapshot) = screen.nodes
        .filter { it.clickable && contains(it.bounds, n.bounds) }
        .minByOrNull { it.bounds.width.toLong() * it.bounds.height }

    private fun contains(outer: Bounds, inner: Bounds) =
        outer.left <= inner.left && outer.top <= inner.top && outer.right >= inner.right && outer.bottom >= inner.bottom

    private fun norm(s: String) = s.trim().lowercase().replace(Regex("\\s+"), " ")
}
