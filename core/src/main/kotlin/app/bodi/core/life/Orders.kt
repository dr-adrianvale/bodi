package app.bodi.core.life

import app.bodi.core.assist.Note
import kotlinx.serialization.Serializable

/**
 * Something the owner wants done whenever something happens, without being asked again: "answer everyone today and say I'm
 * resting", "if my boss writes, tell me at once", "every morning at seven, read me my day".
 */
@Serializable
data class Order(
    val id: Long, val at: Long, val whenever: Whenever, /** In the owner's own terms. */ val then: String,
    /** Only from this person, in this app, or with these words. Empty means any. */
    val from: String = "", val app: String = "", val words: String = "",
    /** What they really said when they set it. Only this can allow numbers, links or money in an answer. */ val said: String = "",
    val groups: Boolean = false, /** When it ends by itself. 0 for never. */ val until: Long = 0,
) {
    enum class Whenever { MESSAGE, MISSED_CALL, NOTIFICATION }

    fun active(now: Long) = until == 0L || now < until

    fun fits(n: Note, now: Long): Boolean = active(now) && when (whenever) {
        Whenever.MESSAGE -> n.fromPerson && (groups || !n.group)
        Whenever.MISSED_CALL -> n.missedCall
        Whenever.NOTIFICATION -> !n.fromPerson && !n.missedCall
    } && same(from, n.title) && same(app, n.app) && (words.isBlank() || "${n.title} ${n.text}".contains(words, true))

    fun spoken() = buildString {
        append(when (whenever) { Whenever.MESSAGE -> "When "; Whenever.MISSED_CALL -> "When a call is missed"; Whenever.NOTIFICATION -> "When a notification comes" })
        if (whenever == Whenever.MESSAGE) append(from.ifBlank { "anyone" }).append(" writes") else if (from.isNotBlank()) append(" from ").append(from)
        if (app.isNotBlank()) append(" on ").append(app)
        if (words.isNotBlank()) append(" about “").append(words).append("”")
    }

    private fun same(wanted: String, there: String): Boolean {
        if (wanted.isBlank()) return true
        val w = Names.plainWords(wanted); val t = Names.plainWords(there)
        return w.isNotEmpty() && w.all { it in t }
    }

    companion object { const val MOST = 20 }
}

/** What Bodi did about something while the owner was away. */
@Serializable
data class Handled(val id: Long, val at: Long, val who: String, val app: String, val they: String, val did: String, /** What was sent back, if anything. */ val reply: String = "") { companion object { const val MOST = 60 } }
