package app.bodi.core.assist

import app.bodi.core.safety.PrivateApps
import app.bodi.core.safety.Redactor

/** A notification waiting on the phone. */
data class Note(val app: String, val packageName: String, val title: String, val text: String, val at: Long, val fromPerson: Boolean)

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
