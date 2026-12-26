package app.bodi.core.screen

import app.bodi.core.safety.Redactor

/**
 * Writes a screen as short text for the model.
 *
 * This is the main reason Bodi is quick. A screenshot has to be uploaded and looked at on
 * every step; this is typically a few hundred tokens of text and needs no vision pass.
 */
class ScreenWriter(private val maxNodes: Int = 140, private val maxLabel: Int = 120) {

    fun write(screen: ScreenSnapshot): String = buildString {
        append("app: ").append(clean(screen.appName, 40)).append(" (").append(screen.packageName).append(")")
        if (screen.title.isNotBlank()) append(" | ").append(clean(screen.title, 60))
        if (screen.keyboardOpen) append(" | keyboard open")
        append('\n')

        val codeScreen = Redactor.mentionsCode(screen.allText)
        val useful = screen.nodes.filter { it.actionable || it.spokenLabel.isNotEmpty() }
        val shown = if (useful.size <= maxNodes) useful else prioritise(useful)
        var previousPlain = ""
        for (n in shown) {
            val secret = Redactor.isSecretField(n)
            val said = if (secret) n.hint.ifBlank { n.description }.ifBlank { "password" } else n.spokenLabel
            val label = clean(if (codeScreen) Redactor.redactLoneCode(said) else said, maxLabel)
            if (!n.actionable) {
                // Containers often repeat their child's text; say it once.
                if (label == previousPlain) continue
                previousPlain = label
                append(if (n.heading) "# " else "- ").append(label).append('\n')
                continue
            }
            previousPlain = ""
            append('[').append(n.ref).append("] ").append(kind(n))
            if (secret) append(" \"").append(label).append("\" (private)")
            else if (label.isNotEmpty()) append(" \"").append(label).append('"')
            else append(" unlabelled").append(LabelGuesser.guess(n)?.let { " (maybe: $it)" } ?: " at ${zone(n, screen)}")
            if (n.editable && !secret && n.text.isBlank()) append(" empty")
            if (n.checkable) append(if (n.checked) " on" else " off")
            if (!n.enabled) append(" disabled")
            if (n.focused) append(" focused")
            append('\n')
        }
        if (shown.size < useful.size) append("(").append(useful.size - shown.size).append(" less important items hidden; scroll or look to see more)\n")
        if (useful.isEmpty()) append("(this app shares no readable content; use look to see it)\n")
    }.trimEnd()

    /** What [write] had to cut short: one item, or everything on screen, with secrets still hidden. */
    fun inFull(screen: ScreenSnapshot, ref: Int?): String? {
        val codeScreen = Redactor.mentionsCode(screen.allText)
        val nodes = if (ref == null) screen.nodes.filter { it.spokenLabel.isNotEmpty() } else listOf(screen.node(ref) ?: return null)
        return nodes.filterNot { Redactor.isSecretField(it) }.map { n ->
            val said = n.text.ifBlank { n.spokenLabel }
            Redactor.redact(if (codeScreen) Redactor.redactLoneCode(said) else said).trim()
        }.distinct().joinToString("\n").take(FULL).ifBlank { null }
    }

    /** Keep every control first, then as much plain text as fits, in reading order. */
    private fun prioritise(nodes: List<UiNode>): List<UiNode> {
        val controls = nodes.filter { it.actionable }.take(maxNodes)
        val room = maxNodes - controls.size
        val keep = (controls + nodes.filter { !it.actionable }.sortedByDescending { it.heading }.take(room)).mapTo(HashSet()) { it.ref }
        return nodes.filter { it.ref in keep }
    }

    private fun kind(n: UiNode) = when {
        n.editable -> "field"
        n.checkable -> "switch"
        n.clickable || n.longClickable -> if (n.type.contains("Image")) "icon" else "button"
        else -> "list"
    }

    private fun clean(s: String, max: Int): String {
        val oneLine = Redactor.redact(s).replace(WHITESPACE, " ").replace('"', '\'').trim()
        return if (oneLine.length <= max) oneLine else oneLine.take(max - 1) + "…"
    }

    companion object {
        private const val FULL = 6_000
        private val WHITESPACE = Regex("\\s+")

        fun zone(n: UiNode, s: ScreenSnapshot): String {
            val v = when { n.bounds.centerY < s.height / 3 -> "top"; n.bounds.centerY > s.height * 2 / 3 -> "bottom"; else -> "middle" }
            val h = when { n.bounds.centerX < s.width / 3 -> "left"; n.bounds.centerX > s.width * 2 / 3 -> "right"; else -> "centre" }
            return "$v $h"
        }
    }
}
