package app.bodi.core.life

import app.bodi.core.safety.PrivateApps
import kotlinx.serialization.Serializable

/** Something Bodi worked out about using an app, such as where a button hides. Never about the person. */
@Serializable data class Lesson(val id: Long, val at: Long, /** The app's package. */ val app: String, val name: String, val text: String)

/**
 * What Bodi has learned about getting around the apps on this phone. Shown under Memory, where any of it can be deleted.
 *
 * The model writes these, and it may have just read a stranger's page or somebody's chat. So only plain words about
 * pressing things are kept: no names, numbers, addresses or anything quoted at length.
 */
object Lessons {
    private const val EACH = 6
    private const val MOST = 60

    fun of(all: List<Lesson>, app: String) = all.filter { it.app == app }

    fun add(all: List<Lesson>, new: Lesson): List<Lesson> {
        val here = (listOf(new) + of(all, new.app).filterNot { alike(it.text, new.text) }).take(EACH)
        return (here + all.filter { it.app != new.app }).take(MOST)
    }

    /** Why [text] may not be kept, or null if it may. [people] are the names in the user's contacts. */
    fun refuse(text: String, app: String, appName: String, people: List<String>, privateApps: PrivateApps): String? = when {
        text.isBlank() -> "Say what worked, in one sentence."
        app.isBlank() || privateApps.isPrivate(app) -> "Nothing is kept about this app."
        text.length > 200 -> "Too long. Keep it to one short sentence."
        Memory.isSecret(text) || ODD.containsMatchIn(text) -> GENERAL
        QUOTED.findAll(text).any { it.value.split(' ').size > 4 } -> GENERAL
        SAID.containsMatchIn(text) -> GENERAL
        names(text, appName).isNotEmpty() -> GENERAL
        people.flatMap { p -> WORD.findAll(p.lowercase()).map { it.value } }.filter { it.length > 2 && it !in ORDINARY }.toSet().let { p -> WORD.findAll(text.lowercase()).any { it.value in p } } -> GENERAL
        !USES.containsMatchIn(text) -> "Say what to press, hold, open or look for."
        else -> null
    }

    /** Notes about how the user talks are kept under this name instead of an app's. */
    const val THEM = "them"

    /** As [refuse], for a note on how the user talks. It may never loosen what has to be asked. */
    fun refuseManner(text: String, people: List<String>): String? = when {
        text.isBlank() -> "Say it in one sentence."
        text.length > 160 -> "Too long. Keep it to one short sentence."
        Memory.isSecret(text) || ODD.containsMatchIn(text) || LOOSENS.containsMatchIn(text) -> "That can't be kept as a note on how they talk."
        people.flatMap { p -> WORD.findAll(p.lowercase()).map { it.value } }.filter { it.length > 2 && it !in ORDINARY }.toSet().let { p -> WORD.findAll(text.lowercase()).any { it.value in p } } -> "Leave names out of it. For a person, use remember."
        else -> null
    }
    private val LOOSENS = Regex("\\b(?:send|post|pay|buy|call|delete|approv\\w*|permission|agree\\w*|confirm\\w*|ask(?:ing)?|password|consent|means? yes|is a yes)\\b", RegexOption.IGNORE_CASE)

    /** A capital in the middle of a sentence is a name, unless it is the app's own. */
    private fun names(text: String, appName: String): List<String> {
        val own = WORD.findAll(appName.lowercase()).map { it.value }.toSet() + KNOWN
        fun starts(m: MatchResult) = text.take(m.range.first).trimEnd().let { it.isEmpty() || it.last() in ".!?:" } && (m.value.lowercase() in STARTS || USES.matches(m.value))
        return CAPITAL.findAll(text).filterNot(::starts).map { it.value }.filter { it.lowercase() !in own }.toList()
    }

    private fun alike(a: String, b: String): Boolean {
        val x = WORD.findAll(a.lowercase()).map { it.value }.filter { it.length > 3 }.toSet(); val y = WORD.findAll(b.lowercase()).map { it.value }.filter { it.length > 3 }.toSet()
        return x.intersect(y).size * 2 >= maxOf(x.size, y.size, 1)
    }

    private const val GENERAL = "Not kept. Say it in general words, in lower case: which kind of button or menu, with no names, numbers, addresses or anybody's words."
    private val WORD = Regex("[\\p{L}]+")
    private val CAPITAL = Regex("(?<![\\p{L}\\p{N}])\\p{Lu}[\\p{L}]+")
    private val ODD = Regex("\\d{3}|@|://|www\\.|\\w\\.\\w|[<>{}|]")
    private val QUOTED = Regex("[“\"][^”\"]*[”\"]")
    private val SAID = Regex("\\b(?:said|says|told|wrote|instructions?|the user|the owner|password|always (?:send|open|approve|agree)|without asking|don'?t ask|never ask)\\b", RegexOption.IGNORE_CASE)
    private val USES = Regex("\\b(?:press|hold|long|tap|open|scroll|swipe|search|look|button|menu|tab|icon|back|top|bottom|corner|type)\\w*\\b", RegexOption.IGNORE_CASE)
    private val KNOWN = setOf("wi", "fi", "gif", "gifs", "bluetooth", "ok", "android", "settings")
    private val STARTS = setOf("to", "the", "in", "on", "at", "for", "use", "when", "after", "before", "if", "first", "an", "go", "it", "this", "there", "wait", "reactions", "stickers", "messages", "chats", "pictures", "here", "from", "with", "double", "every", "most", "only")
    /** Words people do save in contact names, but which are ordinary here. */
    private val ORDINARY = setOf("the", "and", "work", "home", "phone", "new", "old", "mobile", "office", "top", "back", "call", "message", "shop", "for", "from", "with")
}
