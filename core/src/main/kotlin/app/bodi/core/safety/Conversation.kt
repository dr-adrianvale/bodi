package app.bodi.core.safety

import app.bodi.core.screen.ScreenSnapshot

/** Reads who a chat is with and what is about to be sent, from the screen itself. */
object Conversation {
    private val NAME_IDS = setOf("conversation_contact_name", "conversation_title", "action_bar_title", "toolbar_title", "chat_title", "header_title", "thread_title")

    fun recipient(screen: ScreenSnapshot): String? {
        screen.nodes.firstOrNull { it.shortId in NAME_IDS && it.spokenLabel.isNotBlank() }?.let { return it.spokenLabel.take(60) }
        // Only a chat has a compose box; without one, a header is just a page title.
        if (screen.nodes.none { it.editable && !it.password }) return null
        val top = screen.height / 7
        return screen.nodes.firstOrNull {
            it.bounds.centerY in 1 until top && !it.editable && it.text.isNotBlank() && it.text.length <= 60 && it.text.any(Char::isLetter)
        }?.text?.trim()
    }

    fun draft(screen: ScreenSnapshot): String? =
        screen.nodes.filter { it.editable && !it.password && it.text.isNotBlank() && it.text != it.hint }.let { fields ->
            (fields.firstOrNull { it.focused } ?: fields.maxByOrNull { it.bounds.centerY })?.text
        }
}
