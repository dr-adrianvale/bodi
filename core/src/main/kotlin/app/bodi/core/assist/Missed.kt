package app.bodi.core.assist

import app.bodi.core.life.Names
import app.bodi.core.safety.PrivateApps
import app.bodi.core.safety.Redactor
import app.bodi.core.safety.Untrusted

/** A notification waiting on the phone. */
data class Note(val app: String, val packageName: String, val title: String, val text: String, val at: Long, val fromPerson: Boolean, val key: String = "", /** The app lets it be answered from outside. */ val canReply: Boolean = false, /** Every unread message in this chat, oldest first, if the app gives them. */ val all: List<String> = emptyList(), val group: Boolean = false, val missedCall: Boolean = false)

/** Sums up waiting notifications aloud. Nothing here leaves the phone. */
object Missed {
    private const val MOST = 5

    fun spoken(notes: List<Note>, privateApps: PrivateApps = PrivateApps()): String {
        if (notes.isEmpty()) return "You're all caught up. Nothing is waiting."
        val groups = notes.groupBy { if (it.fromPerson) it.packageName to it.title else it.packageName to "" }.values
            .map { g -> g.sortedByDescending { it.at } }
            // People before apps, and the newest first.
            .sortedWith(compareByDescending<List<Note>> { it[0].fromPerson }.thenByDescending { it[0].at })
        val told = groups.take(MOST).joinToString(" ") { g -> tell(g, privateApps.isPrivate(g[0].packageName)) }
        val rest = groups.drop(MOST).sumOf { it.size }
        return "$told${if (rest > 0) " And $rest more." else ""}"
    }

    /** Messages from people, newest first, one entry for each chat. Private apps are left out. */
    fun messages(notes: List<Note>, privateApps: PrivateApps): List<Note> =
        notes.filter { it.fromPerson && it.text.isNotBlank() && !privateApps.isPrivate(it.packageName) }.sortedByDescending { it.at }.distinctBy { it.packageName to it.title }

    /** The answer to "do I have any unread messages?", for the model to put in its own words. */
    fun unread(notes: List<Note>, app: String?, from: String?, privateApps: PrivateApps): String {
        val wanted = app?.trim()?.lowercase()?.ifEmpty { null }; val who = from?.trim()?.ifEmpty { null }
        val all = messages(notes, privateApps).filter { wanted == null || it.app.lowercase().contains(wanted) || wanted.contains(it.app.lowercase()) }
        val near = who?.let { w -> all.filter { it.title.contains(w, true) }.ifEmpty { Names.near(w, all.map { it.title }).toSet().let { n -> all.filter { it.title in n } } } }
        val found = near ?: all
        if (found.isEmpty()) return "No unread messages${who?.let { " from $it" }.orEmpty()}${wanted?.let { " in $app" }.orEmpty()}, going by the notifications on this phone." + if (all.isEmpty() || who == null) " Any they have already swiped away can only be seen in the app itself: offer to look there, and do it only if they want." else " There are some from ${all.take(5).joinToString(", ") { Untrusted.fence(it.title) }}."
        return "Unread in ${found.size} chat${if (found.size == 1) "" else "s"}, newest first:\n" + found.take(12).joinToString("\n") { n ->
            val each = n.all.ifEmpty { listOf(n.text) }
            Untrusted.fence("- ${n.title}, on ${n.app}${if (each.size > 1) ", ${each.size} messages" else ""}${if (n.canReply) "" else " (can't be answered from here)"}: ${each.takeLast(8).joinToString(" / ") { clean(n, it).take(400) }}")
        } + if (found.size > 12) "\nAnd ${found.size - 12} more chats." else ""
    }

    private fun clean(n: Note, words: String) = Redactor.redact(words).let { if (Redactor.mentionsCode(n.title)) Redactor.redactLoneCode(it) else it }.trim()

    fun message(n: Note): String {
        val words = clean(n, n.text).take(500)
        return "${n.title}, on ${n.app}: $words" + if (words.lastOrNull()?.let { it in ".!?…" } == true) "" else "."
    }

    private fun tell(g: List<Note>, private: Boolean): String {
        val n = g[0]
        // Said aloud, perhaps in company.
        if (private) return "${n.app} has ${if (g.size == 1) "something" else "${g.size} things"} for you, which I'll leave you to open."
        val words = Redactor.redact(n.text).let { if (Redactor.mentionsCode(n.title)) Redactor.redactLoneCode(it) else it }.trim().take(160)
        val who = if (n.fromPerson) "${n.title}, on ${n.app}" else n.app
        val what = if (n.fromPerson) words else listOf(Redactor.redact(n.title), words).filter { it.isNotBlank() }.joinToString(". ")
        val end = if (what.lastOrNull()?.let { it in ".!?…" } != false) "" else "."
        return if (g.size == 1) "$who: $what$end" else "$who, ${g.size} ${if (n.fromPerson) "messages" else "notifications"}. The latest: $what$end"
    }
}
