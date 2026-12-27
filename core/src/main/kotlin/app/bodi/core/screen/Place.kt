package app.bodi.core.screen

import app.bodi.core.safety.RiskGate
import kotlin.math.abs

/** Where things are, for whatever has no name to go by. Places a model gives run from 0 to 1000 each way. */
object Place {
    /** What a finger put down at a place would touch. */
    class Hit(
        /** Whose it is, if it is not the app's. */
        val owner: String?,
        /** The button, row or picture there. Null if the app says nothing about that spot. */
        val node: UiNode?,
        /** Words drawn at that spot, which can say more than the thing they are drawn on. */
        val words: UiNode?,
        val layer: Int,
    ) {
        val readable get() = words != null || node?.spokenLabel?.isNotEmpty() == true || node?.let(LabelGuesser::guess) != null
    }

    fun x(permille: Int, s: ScreenSnapshot) = (permille.coerceIn(0, 1000) * s.width / 1000).coerceIn(0, (s.width - 1).coerceAtLeast(0))
    fun y(permille: Int, s: ScreenSnapshot) = (permille.coerceIn(0, 1000) * s.height / 1000).coerceIn(0, (s.height - 1).coerceAtLeast(0))

    fun under(x: Int, y: Int, s: ScreenSnapshot): Hit {
        val pane = s.panes.firstOrNull { it.bounds.has(x, y) }
        if (pane?.owner != null) return Hit(pane.owner, null, null, pane.layer)
        val here = s.nodes.filter { it.bounds.has(x, y) && !isWide(it, s) }
        val layer = pane?.layer ?: here.maxOfOrNull { it.layer } ?: 0
        val on = here.filter { it.layer == layer }
        // A later one of the same size is drawn on top.
        fun smallest(l: List<UiNode>) = l.asReversed().minByOrNull(::area)
        val words = smallest(on.filter { it.spokenLabel.isNotEmpty() && !it.actionable })
        return Hit(null, smallest(on.filter { it.actionable && !it.scrollable || it.scrollable && it.clickable }) ?: words ?: smallest(on.filter { it.picture }), words, layer)
    }

    /** A spot where a finger touches [n] and nothing else, or null if something is in the way. */
    fun spotOn(n: UiNode, s: ScreenSnapshot): Pair<Int, Int>? {
        val b = Bounds(n.bounds.left.coerceAtLeast(0), n.bounds.top.coerceAtLeast(0), n.bounds.right.coerceAtMost(s.width), n.bounds.bottom.coerceAtMost(s.height))
        if (b.isEmpty) return null
        for (across in TRIES) for (down in TRIES) {
            val x = b.left + (b.width * across).toInt(); val y = b.top + (b.height * down).toInt()
            val hit = under(x, y, s)
            // The middle of something large may say nothing at all, and is still part of it.
            if (hit.owner == null && hit.layer == n.layer && (hit.node == null || hit.node.ref == n.ref || !hit.node.actionable || !n.actionable && holds(hit.node.bounds, n.bounds))) return x to y
        }
        return null
    }

    fun holds(outer: Bounds, inner: Bounds) = outer.left <= inner.left && outer.top <= inner.top && outer.right >= inner.right && outer.bottom >= inner.bottom

    /** Covers so much that being inside it says nothing. */
    fun isWide(n: UiNode, s: ScreenSnapshot) = n.spokenLabel.isEmpty() && area(n) > s.width.toLong() * s.height / 4

    /** The nearest words, which is how a person would describe something without a name. */
    fun beside(n: UiNode, s: ScreenSnapshot): String? = s.nodes.asSequence()
        .filter { it.ref != n.ref && it.layer == n.layer && it.spokenLabel.isNotEmpty() && !it.password && !it.editable && !it.bounds.has(n.bounds.centerX, n.bounds.centerY) }
        .map { it to away(it.bounds, n.bounds.centerX, n.bounds.centerY) }.filter { it.second < s.height / 6 }
        .minByOrNull { it.second }?.first?.spokenLabel

    /** How far a spot is from the edge of [b]. Up and down counts double, since things side by side belong together. */
    fun away(b: Bounds, x: Int, y: Int) = maxOf(b.left - x, 0, x - b.right) + 2 * maxOf(b.top - y, 0, y - b.bottom)

    fun area(n: UiNode) = n.bounds.width.toLong() * n.bounds.height

    /** What gets a number on a picture: whatever can be pressed, unless a popup hides it. */
    fun marks(s: ScreenSnapshot, most: Int = 90): List<UiNode> = s.nodes
        .filter { ((it.actionable && !it.scrollable) || it.picture) && area(it) < s.width.toLong() * s.height * 2 / 5 }
        .filter { n -> s.panes.firstOrNull { it.bounds.has(n.bounds.centerX, n.bounds.centerY) }.let { it == null || it.owner == null && it.layer == n.layer } }
        .distinctBy { it.bounds }.take(most)

    /** Half as wide and a third as high as the screen, for seeing small things well. */
    fun around(x: Int, y: Int, s: ScreenSnapshot): Bounds {
        val w = s.width / 2; val h = s.height / 3
        val left = (x - w / 2).coerceIn(0, s.width - w); val top = (y - h / 2).coerceIn(0, s.height - h)
        return Bounds(left, top, left + w, top + h)
    }

    private val TRIES = listOf(.5f, .25f, .75f, .1f, .9f)
}

/** Finds something again after the screen has moved on. */
object Again {
    /** The very same thing, for pressing without deciding afresh. */
    fun same(n: UiNode, old: ScreenSnapshot, now: ScreenSnapshot): UiNode? {
        val which = Selector.of(n, old)
        return which.find(now)?.takeIf { which.matches == 1 || stayed(n, it) }
    }

    /**
     * The same thing with newer words on it: a chat that has had another message, a timer that has counted on.
     * What it says now has to be judged again before it is pressed.
     */
    fun find(n: UiNode, old: ScreenSnapshot, now: ScreenSnapshot): UiNode? {
        same(n, old, now)?.let { return it }
        val name = name(n)
        if (name.isEmpty() || now.packageName != old.packageName) return null
        fun like(s: ScreenSnapshot) = s.nodes.filter { it.type == n.type && it.viewId == n.viewId && it.layer > 0 == n.layer > 0 && name(it) == name }
        val found = like(now)
        if (found.size == 1 && like(old).size == 1) return found[0]
        val row = RiskGate.rowOf(n, old) ?: return null
        return found.filter { RiskGate.rowOf(it, now) == row }.singleOrNull()
    }

    fun stayed(a: UiNode, b: UiNode) = abs(a.bounds.centerX - b.bounds.centerX) <= a.bounds.width / 4 && abs(a.bounds.centerY - b.bounds.centerY) <= a.bounds.height / 4

    private fun name(n: UiNode) = (if (n.editable) n.hint else n.spokenLabel.substringBefore(" · ")).replace(DIGITS, "#").trim().lowercase()
    private val DIGITS = Regex("\\d+")
}
