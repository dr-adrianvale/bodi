package app.bodi.core.safety

import app.bodi.core.action.Step
import app.bodi.core.action.Target
import app.bodi.core.screen.Emoji
import app.bodi.core.screen.ScreenSnapshot
import app.bodi.core.screen.ScreenWriter
import app.bodi.core.screen.UiNode

/**
 * Reactions, likes and stickers: things other people see, with no button that says "send".
 *
 * A reaction goes without a second question when the user asked for that very one. It is one press, holds no
 * words, and the same press takes it back. Anything else, such as a reaction a web page talked the model into,
 * has to be asked about. A sticker is a message, so it always is.
 */
internal object Expression {
    fun judge(step: Step, n: UiNode, screen: ScreenSnapshot, request: String, recipient: String?): Verdict? {
        val whom = recipient?.let { " to $it" } ?: " in ${screen.appName}"
        if (step is Step.LongPress) return if (records(n, screen)) Verdict.Ask("Record a voice message$whom? It can go as soon as I let go.") else null
        val emoji = Emoji.of(n.spokenLabel)
        if (step is Step.DoubleTap && !screen.game && !WANTS_TWO.containsMatchIn(request) && isSocial(screen)) return Verdict.Ask("Double tap this in ${screen.appName}? In many apps that likes it, and others can see that.")
        if (emoji != null && isReaction(n, screen)) return if (asked(request, emoji)) Verdict.Go else Verdict.Ask("React with ${n.spokenLabel.take(30)}${about(screen)} in ${screen.appName}?", "Others will be able to see it.")
        if (isSticker(n, screen)) {
            val which = listOfNotNull(n.spokenLabel.ifBlank { null }, ((step as? Step.Tap)?.target as? Target.Spot)?.what).firstOrNull()?.let { ", “${it.take(60)}”," }.orEmpty()
            return Verdict.Ask("Send this ${if (GIF.containsMatchIn(n.spokenLabel + " " + n.shortId)) "GIF" else "sticker"}$which$whom?", if (recipient == null) "I can't tell who will get this." else null)
        }
        return null
    }

    private fun asked(request: String, emoji: String): Boolean {
        val named = Emoji.named(request)
        if (named.isNotEmpty()) return emoji in named
        return if (LIKE.containsMatchIn(request)) emoji in LIKES else REACT.containsMatchIn(request)
    }

    /** A row of faces over a message, or the full set that opens from it. Faces for writing with are only put in the box. */
    private fun isReaction(n: UiNode, screen: ScreenSnapshot): Boolean {
        if (REACT.containsMatchIn("${n.spokenLabel} ${n.shortId.replace('_', ' ')}")) return true
        val near = screen.nodes.filter { it.layer == n.layer }
        val row = near.filter { Emoji.of(it.spokenLabel) != null }
        val inLine = row.count { it.bounds.centerY in n.bounds.top until n.bounds.bottom }
        return near.any { it.ref != n.ref && REACT.containsMatchIn("${it.spokenLabel.take(40)} ${it.shortId.replace('_', ' ')}") && it.spokenLabel.length < 40 } || (n.layer > 0 && row.size <= 12) || (inLine in 4..8 && row.size == inLine)
    }

    /** In a tray of them. One in the conversation itself sits above the box for writing, and pressing it sends nothing. */
    private fun isSticker(n: UiNode, screen: ScreenSnapshot): Boolean {
        val box = screen.nodes.filter { it.editable && !SEARCH.containsMatchIn("${it.hint} ${it.description} ${it.shortId}") }.maxByOrNull { it.bounds.centerY }
        if (box != null && n.layer == box.layer && n.bounds.bottom <= box.bounds.top) return false
        val b = n.bounds
        if (minOf(b.width, b.height) < screen.width * .13f || maxOf(b.width, b.height) > screen.width * .7f || n.editable) return false
        if (STICKER.containsMatchIn("${n.spokenLabel} ${n.shortId.replace('_', ' ')}")) return true
        val unnamed = n.picture || n.spokenLabel.isEmpty()
        return unnamed && screen.nodes.any { it.ref != n.ref && it.layer == n.layer && it.spokenLabel.length < 40 && (box == null || it.layer != box.layer || it.bounds.bottom > box.bounds.top) && STICKER.containsMatchIn("${it.spokenLabel} ${it.shortId.replace('_', ' ')}") }
    }

    private fun records(n: UiNode, screen: ScreenSnapshot) = VOICE.containsMatchIn("${n.spokenLabel} ${n.shortId.replace('_', ' ')}") && screen.nodes.any { it.editable }

    private fun isSocial(screen: ScreenSnapshot) = ScreenWriter.isOpaque(screen) || screen.nodes.any { it.editable || (it.actionable && SOCIAL.containsMatchIn(it.spokenLabel.take(40))) }

    private fun about(screen: ScreenSnapshot) = screen.nodes.firstOrNull { it.selected && it.spokenLabel.isNotBlank() && Emoji.of(it.spokenLabel) == null }?.let { " to “${it.spokenLabel.take(60)}”" }.orEmpty()

    private val LIKES = setOf("👍", "❤")
    private val LIKE = Regex("\\blike (?:it|this|that|his|her|their|the|my)\\b|\\bgive (?:it|this|that) a like\\b", RegexOption.IGNORE_CASE)
    private val REACT = Regex("\\breact(?:s|ed|ion|ions)?\\b", RegexOption.IGNORE_CASE)
    private val WANTS_TWO = Regex("\\b(?:double[ -]?(?:tap|click|press)|like (?:it|this|that|his|her|their|the)|love|heart|react|zoom)\\b", RegexOption.IGNORE_CASE)
    private val SOCIAL = Regex("\\b(?:like|likes|comment|comments|share|follow|reply)\\b", RegexOption.IGNORE_CASE)
    private val STICKER = Regex("\\b(?:stickers?|gifs?)\\b", RegexOption.IGNORE_CASE)
    private val GIF = Regex("\\bgif\\b", RegexOption.IGNORE_CASE)
    private val SEARCH = Regex("search|find", RegexOption.IGNORE_CASE)
    private val VOICE = Regex("\\b(?:voice (?:message|note)|record(?: audio| voice)?|push to talk|ptt)\\b", RegexOption.IGNORE_CASE)
}
