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
        return pick(matching(screen.nodes.filter { it.enabled && !it.password }, w), screen)
    }

    const val ABSENT = "is not on this screen"

    /** Why [find] found nothing, for the model to act on. */
    fun why(screen: ScreenSnapshot, wanted: String): String {
        val found = matching(screen.nodes.filter { !it.password }, norm(wanted))
        return when {
            found.isEmpty() -> ABSENT
            found.none { it.enabled } -> "is there but switched off by the app"
            else -> "matches several things here, so use ref"
        }
    }

    private fun matching(all: List<UiNode>, w: String): List<UiNode> {
        if (w.isEmpty()) return emptyList()
        // Copied from a list where it had been cut short.
        if (w.length > 20 && w.endsWith("…")) return all.filter { norm(it.spokenLabel).startsWith(w.dropLast(1)) }
        all.filter { norm(it.spokenLabel) == w }.let { if (it.isNotEmpty()) return it }
        val word = Regex("(^|\\W)" + Regex.escape(w) + "(\\W|$)")
        // "Thumbs up" is often just a picture of one.
        (Emoji.of(w))?.let { e -> all.filter { Emoji.of(it.spokenLabel) == e }.let { if (it.isNotEmpty()) return it } }
        return all.filter { it.spokenLabel.length < 200 && word.containsMatchIn(norm(it.spokenLabel)) }
    }

    /** One real target, or nothing. Text inside a clickable row resolves to that row. */
    private fun pick(found: List<UiNode>, screen: ScreenSnapshot): UiNode? {
        // What is in front is what they mean.
        val front = found.filter { it.layer > 0 }.ifEmpty { found }
        val targets = front.mapNotNull { if (it.actionable) it else clickableAround(it, screen) }.distinctBy { it.ref }
        // Many apps handle touches themselves and never say that a thing can be pressed. A finger does not care.
        if (targets.isEmpty()) return front.singleOrNull()
        return targets.singleOrNull() ?: targets.filter { t -> targets.all { it.ref == t.ref || contains(it.bounds, t.bounds) } }.singleOrNull()
    }

    private fun clickableAround(n: UiNode, screen: ScreenSnapshot) = screen.nodes
        .filter { it.clickable && it.layer == n.layer && !Place.isWide(it, screen) && contains(it.bounds, n.bounds) }
        .minByOrNull { it.bounds.width.toLong() * it.bounds.height }

    private fun contains(outer: Bounds, inner: Bounds) =
        outer.left <= inner.left && outer.top <= inner.top && outer.right >= inner.right && outer.bottom >= inner.bottom

    private fun norm(s: String) = s.trim().lowercase().replace(Regex("\\s+"), " ")
}
