package app.bodi.core.assist

import app.bodi.core.screen.LabelGuesser
import app.bodi.core.screen.ScreenSnapshot
import app.bodi.core.screen.Selector
import app.bodi.core.screen.UiNode

/** Remembers a place on the screen, so someone can move through it by voice, one thing at a time. */
class Finger {
    private var at: Selector? = null

    fun reset() { at = null }
    fun on(s: ScreenSnapshot): UiNode? = at?.find(s)

    /** Moves by [steps]. Null at either end. On a new screen it begins at the top. */
    fun move(s: ScreenSnapshot, steps: Int): UiNode? {
        val all = things(s)
        val here = on(s)?.let { n -> all.indexOfFirst { it.ref == n.ref } } ?: -1
        return all.getOrNull(if (here < 0) 0 else here + steps)?.also { put(it, s) }
    }

    fun put(n: UiNode, s: ScreenSnapshot) { at = Selector.of(n, s) }

    companion object {
        /** Everything worth stopping at, in reading order. */
        fun things(s: ScreenSnapshot) = s.nodes.filter { it.spokenLabel.isNotEmpty() || (it.actionable && !it.scrollable) }

        fun describe(n: UiNode): String {
            val name = n.spokenLabel.replace(" · ", ", ").ifEmpty { LabelGuesser.guess(n) ?: "Something without a name" }
            val kind = when {
                n.password -> "password box"
                n.editable -> "text box"
                n.checkable -> if (n.checked) "on" else "off"
                n.clickable -> "button"
                n.heading -> "heading"
                else -> ""
            }
            return listOfNotNull(name.trimEnd('.'), kind.ifEmpty { null }, "not available".takeIf { !n.enabled }).joinToString(", ") + "."
        }

        /** "Cat" as "C, A, T", with the marks named. */
        fun spell(s: String) = s.take(60).map { c -> MARKS[c] ?: if (c.isUpperCase()) "capital $c" else c.uppercase() }.joinToString(", ") + "."

        private val MARKS = mapOf(' ' to "space", '.' to "dot", ',' to "comma", '-' to "dash", '_' to "underscore", '@' to "at", '/' to "slash", ':' to "colon", '\'' to "apostrophe", '!' to "exclamation mark", '?' to "question mark", '#' to "hash", '&' to "and")
    }
}
