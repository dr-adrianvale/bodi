package app.bodi.core.safety

import app.bodi.core.screen.ScreenSnapshot
import app.bodi.core.screen.UiNode

/** Reads who a chat is with and what is about to be sent, from the screen itself. */
object Conversation {
    private val NAME_IDS = setOf("conversation_contact_name", "conversation_title", "action_bar_title", "toolbar_title", "chat_title", "header_title", "thread_title")
    private val TO_IDS = setOf("to", "to_field", "recipients", "recipient", "recipients_view", "recipient_text_view")
    private val TO = Regex("(?:to|recipients?|para|à|an|a)(?: *:)?", RegexOption.IGNORE_CASE)

    fun recipient(screen: ScreenSnapshot): String? {
        screen.nodes.firstOrNull { it.shortId in NAME_IDS && it.spokenLabel.isNotBlank() }?.let { return it.spokenLabel.take(60) }
        screen.nodes.firstOrNull { isToField(it) }?.let { to -> return to.text.trim().takeIf { it.isNotEmpty() && it != to.hint }?.take(60) }
        // Only a chat has a single compose box. With none, or several, a header is just a page title.
        if (screen.nodes.count { it.editable && !it.password } != 1) return null
        val top = screen.height / 7
        return screen.nodes.firstOrNull {
            it.bounds.centerY in 1 until top && !it.editable && it.text.isNotBlank() && it.text.length <= 60 && it.text.any(Char::isLetter)
        }?.text?.trim()
    }

    private fun isToField(n: UiNode) = n.editable && (n.shortId in TO_IDS || TO.matches(n.hint.trim()) || TO.matches(n.description.trim()))

    fun draft(screen: ScreenSnapshot): String? =
        screen.nodes.filter { it.editable && !it.password && it.text.isNotBlank() && it.text != it.hint }.let { fields ->
            (fields.firstOrNull { it.focused } ?: fields.maxByOrNull { it.bounds.centerY })?.text
        }
}
