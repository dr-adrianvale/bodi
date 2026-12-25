package app.bodi.core.assist

import app.bodi.core.safety.Conversation
import app.bodi.core.screen.LabelGuesser
import app.bodi.core.screen.ScreenSnapshot
import app.bodi.core.screen.UiNode

/** Puts a screen into words, on the phone, with no network. Works in private apps too. */
object Narrator {

    /** Where you are and what it says: enough to follow, not every button. */
    fun read(s: ScreenSnapshot, maxItems: Int = 30): String {
        val content = s.nodes.filter { it.spokenLabel.length > 1 && !it.password && !it.editable }.distinctBy { it.spokenLabel }
        if (content.isEmpty() && s.nodes.none { it.actionable }) return "You're in ${name(s)}. This app doesn't describe its screen. Ask me to look, and I'll use the picture instead."
        return buildString {
            append("You're in ${name(s)}. ")
            Conversation.recipient(s)?.let { append("This is a chat with $it. ") }
            content.take(maxItems).forEach { append(sentence(it.spokenLabel.replace(" · ", ", "))) }
            if (content.size > maxItems) append("There's more below. ")
            s.nodes.filter { it.editable && !it.password }.forEach { f -> append(if (f.text.isBlank()) "There's an empty box${forWhat(f)}. " else "The box${forWhat(f)} says: ${sentence(f.text)}") }
        }.trim()
    }

    /** The few most useful things to do here, for someone who is lost. */
    fun options(s: ScreenSnapshot, max: Int = 5): String {
        val buttons = s.nodes.filter { (it.clickable || it.editable) && it.enabled }
        val named = buttons.mapNotNull { n -> (n.spokenLabel.ifBlank { null } ?: LabelGuesser.guess(n))?.let { n to it.substringBefore(" · ").take(50) } }
            .distinctBy { it.second.lowercase() }
        if (named.isEmpty()) return "I can't find anything to press here. Say go back, and we'll try from the screen before."
        // Large things in the middle are what a screen is for; small ones round the edge are extras.
        val best = named.sortedByDescending { (n, _) -> score(n, s) }.take(max)
        val rest = named.size - best.size
        return buildString {
            append("Here you can: ")
            append(best.joinToString("; ") { (n, label) -> if (n.editable) "write in ${label.ifBlank { "the box" }}" else "press $label" })
            append(". ")
            if (rest > 0) append("There ${if (rest == 1) "is 1 other thing" else "are $rest other things"}. ")
            append("Tell me which one, or say go back.")
        }
    }

    private fun score(n: UiNode, s: ScreenSnapshot): Double {
        val area = n.bounds.width.toDouble() * n.bounds.height / (s.width.toDouble() * s.height).coerceAtLeast(1.0)
        val central = if (n.bounds.centerY in s.height / 8..s.height * 7 / 8) 0.3 else 0.0
        return area.coerceAtMost(0.3) + central + (if (n.editable) 0.3 else 0.0) + (if (n.spokenLabel.isNotBlank()) 0.1 else 0.0)
    }

    private fun name(s: ScreenSnapshot) = s.appName.ifBlank { "an app" }
    private fun forWhat(n: UiNode) = n.hint.ifBlank { n.description }.let { if (it.isBlank()) "" else " for ${it.lowercase()}" }
    private fun sentence(t: String) = t.trim().let { if (it.last() in ".!?…") "$it " else "$it. " }
}
