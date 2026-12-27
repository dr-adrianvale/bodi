package app.bodi.core.safety

import app.bodi.core.screen.Buttons
import app.bodi.core.screen.ScreenSnapshot
import app.bodi.core.screen.UiNode

/** Reads who a chat is with and what is about to be sent, from the screen itself. */
object Conversation {
    private val NAME_IDS = setOf("conversation_contact_name", "conversation_title", "action_bar_title", "toolbar_title", "chat_title", "header_title", "thread_title")
    private val WAY_BACK = setOf("back", "navigate up", "go back", "up")
    private val TO_IDS = setOf("to", "to_field", "recipients", "recipient", "recipients_view", "recipient_text_view")
    private val TO = Regex("(?:to|recipients?|para|à|an|a)(?: *:)?", RegexOption.IGNORE_CASE)

    fun recipient(screen: ScreenSnapshot): String? = named(if (screen.popup) screen.copy(nodes = screen.nodes.sortedBy { it.layer }) else screen)

    private fun named(screen: ScreenSnapshot): String? {
        screen.nodes.firstOrNull { it.shortId.removeSuffix("_container") in NAME_IDS && it.spokenLabel.isNotBlank() }?.let { return nameIn(it).take(60) }
        screen.nodes.firstOrNull { isToField(it) }?.let { to -> return to.text.trim().takeIf { it.isNotEmpty() && it != to.hint }?.take(60) }
        // Only a chat has a single compose box. With none, or several, a header is just a page title.
        val front = screen.nodes.minOfOrNull { it.layer } ?: return null
        if (screen.nodes.count { it.editable && !it.password && it.layer == front } != 1 && Buttons.recording(screen) == null) return null
        val top = screen.height / 7
        return screen.nodes.firstOrNull {
            val name = nameIn(it)
            // Icons describe what they do; only text, or a pressable header holding text, is a name.
            val isText = it.text.isNotBlank() || it.type.endsWith("Layout") || it.type.endsWith("ViewGroup")
            it.bounds.centerY in 1 until top && !it.editable && isText && name.length in 1..60 && name.any(Char::isLetter) && name.lowercase() !in WAY_BACK
        }?.let(::nameIn)
    }

    /** A pressable header reads as "Ada · online"; the name comes first. */
    private fun nameIn(n: UiNode) = n.spokenLabel.substringBefore(" · ").trim()

    private fun isToField(n: UiNode) = n.editable && (n.shortId in TO_IDS || TO.matches(n.hint.trim()) || TO.matches(n.description.trim()))

    fun draft(screen: ScreenSnapshot): String? =
        screen.nodes.filter { it.editable && !it.password && it.text.isNotBlank() && it.text != it.hint }.let { fields ->
            (fields.firstOrNull { it.focused } ?: fields.maxByOrNull { it.bounds.centerY })?.text
        }
}
