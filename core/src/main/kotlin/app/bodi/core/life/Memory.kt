package app.bodi.core.life

import app.bodi.core.safety.Redactor
import kotlinx.serialization.Serializable

/** Something the user asked Bodi to remember, in their own words: "My mum is Abena Mensah". */
@Serializable data class Fact(val id: Long, val at: Long, val text: String)

/** Something Bodi was asked, and how it ended. */
@Serializable data class Event(val id: Long, val at: Long, val asked: String, val answer: String)

/** What makes Bodi someone's own. Kept on the phone, and only ever changed by the user or with their yes. */
object Memory {
    const val MOST = 200
    private const val TOLD = 2400

    /** Secrets belong in a password manager. */
    fun isSecret(text: String) = SECRET.containsMatchIn(text) || Redactor.redact(text) != text

    /** A new "my doctor is…" takes the place of the old one. */
    fun add(facts: List<Fact>, new: Fact): List<Fact> {
        val about = SUBJECT.find(new.text)?.groupValues?.get(1)?.lowercase()
        return (listOf(new) + facts.filterNot { it.text.equals(new.text, true) || (about != null && SUBJECT.find(it.text)?.groupValues?.get(1)?.lowercase() == about) }).take(MOST)
    }

    /** Who "my mum" is, if they have said. */
    fun person(facts: List<Fact>, who: String): String? {
        val role = who.trim().lowercase().removePrefix("my ")
        return facts.firstNotNullOfOrNull { f -> PERSON.matchEntire(f.text.trim().trimEnd('.'))?.takeIf { it.groupValues[1].lowercase() == role }?.groupValues?.get(2)?.trim() }
    }

    /** Facts that contain everything [words] is about. */
    fun find(facts: List<Fact>, words: String): List<Fact> {
        val wanted = content(words).ifEmpty { return emptyList() }
        return facts.filter { f -> val has = content(f.text); wanted.all { w -> has.any { same(it, w) } } }
    }

    /** For the model. Newest first, so that what is cut off is what is oldest. */
    fun brief(facts: List<Fact>): String {
        if (facts.isEmpty()) return ""
        val lines = StringBuilder()
        for (f in facts) { if (lines.length + f.text.length > TOLD) break; lines.append("- ").append(f.text).append('\n') }
        return "The user asked you to remember these, in their own words. Use them when they help, without reciting them:\n$lines".trim()
    }

    /** "My mum is Abena" is said back as "your mum is Abena". */
    fun toYou(text: String): String = SWAPS.fold(text.trim().trimEnd('.')) { s, (from, to) -> from.replace(s, to) }

    private fun content(s: String) = WORD.findAll(s.lowercase()).map { it.value.removeSuffix("'s") }.filter { it.length > 1 && it !in EMPTY }.toSet()
    /** "Park" and "parked" are the same thing to remember. */
    private fun same(a: String, b: String) = a == b || (minOf(a.length, b.length) >= 4 && (a.startsWith(b) || b.startsWith(a)))

    private val WORD = Regex("[\\p{L}\\p{N}']+")
    private val SUBJECT = Regex("^(my [\\p{L}' ]{2,40}?) (?:is|are)\\b", RegexOption.IGNORE_CASE)
    private val PERSON = Regex("my ([\\p{L}' ]{2,30}?)(?:'s name)? is (?:called |named |saved as )?([\\p{L}'. -]{2,60})", RegexOption.IGNORE_CASE)
    private val SECRET = Regex("\\b(?:password|passcode|pass ?phrase|pin(?: (?:code|number))?|cvv|cvc|otp|seed phrase|recovery phrase|security code|card number|account number)\\b", RegexOption.IGNORE_CASE)
    private val EMPTY = setOf(
        "my", "me", "is", "are", "was", "were", "the", "an", "what", "what's", "who", "who's", "where", "where's", "when", "when's", "which", "did", "do", "does", "have", "has",
        "that", "about", "in", "on", "at", "to", "of", "and", "you", "your", "remember", "again", "put", "leave", "i'm", "am",
    )
    private val SWAPS = listOf(
        "\\bI am\\b|\\bI'm\\b" to "you are", "\\bI was\\b" to "you were", "\\bI\\b" to "you", "\\bmy\\b" to "your", "\\bmine\\b" to "yours", "\\bmyself\\b" to "yourself", "\\bme\\b" to "you",
    ).map { (from, to) -> Regex(from, RegexOption.IGNORE_CASE) to to }
}
