package app.bodi.core.screen

/** Matches an emoji with what people and apps call it. */
object Emoji {
    private val NAMES = listOf(
        "👍" to "thumbs up|thumbs-up|thumb up|thumbs up sign", "👎" to "thumbs down|thumbs-down", "❤" to "red heart|heart|love heart|love",
        "😂" to "face with tears of joy|tears of joy|crying laughing|laughing|laugh|haha|lol", "🤣" to "rolling on the floor laughing|rolling on the floor",
        "😮" to "face with open mouth|surprised|shocked|wow", "😢" to "crying face|crying|cry|sad", "🙏" to "folded hands|praying hands|praying|prayer|pray",
        "🔥" to "fire", "🎉" to "party popper|party|celebration", "👏" to "clapping hands|clapping|clap", "😍" to "heart eyes|smiling face with heart-eyes", "😡" to "angry face|angry",
        "👌" to "ok hand", "💯" to "hundred points|hundred", "🤔" to "thinking face|thinking", "😊" to "smiley face|smiling|smiley|smile", "🙌" to "raising hands|raised hands", "💪" to "flexed biceps|muscle", "😭" to "loudly crying",
    ).flatMap { (e, names) -> names.split('|').map { it to e } }.sortedByDescending { it.first.length }

    private val NAMED = Regex("(?<![\\p{L}])(${NAMES.joinToString("|") { Regex.escape(it.first) }})(?![\\p{L}])", RegexOption.IGNORE_CASE)
    private val ABOUT = Regex("(?:react(?:ion|ed)?|with|emoji|button|double tap to|to|[\\s,.:]+)+", RegexOption.IGNORE_CASE)

    /** The emoji a button stands for, without its skin colour. Null if it says anything more than that. */
    fun of(label: String): String? {
        val found = all(label)
        val rest = String(label.codePoints().filter { !isEmoji(it) && !isExtra(it) }.toArray(), 0, label.codePoints().filter { !isEmoji(it) && !isExtra(it) }.count().toInt()).trim()
        if (found.size > 1 || label.length > 60) return null
        val said = NAMED.replace(rest, "").let { ABOUT.replace(it, "") }.isBlank()
        if (!said) return null
        return found.singleOrNull() ?: NAMED.findAll(rest).map { nameOf(it.value) }.distinct().singleOrNull()
    }

    /** Every emoji somebody means, whether written or said in words. */
    fun named(words: String): Set<String> = (all(words) + NAMED.findAll(words).map { nameOf(it.value) }).toSet()

    private fun nameOf(s: String) = NAMES.first { it.first == s.lowercase() }.second

    /** Joined ones, such as a family, count as one. */
    private fun all(s: String): List<String> {
        val out = ArrayList<StringBuilder>()
        var joined = false; var open = false
        for (c in s.codePoints().toArray()) when {
            c == JOINER -> joined = open
            isExtra(c) -> Unit
            isEmoji(c) -> { val flag = c in FLAGS && open && out.last().codePoints().toArray().let { it.size == 1 && it[0] in FLAGS }
                if ((joined || flag) && open) out.last().appendCodePoint(c) else out += StringBuilder().appendCodePoint(c); joined = false; open = true }
            else -> { joined = false; open = false }
        }
        return out.map { it.toString() }.distinct()
    }

    private const val JOINER = 0x200D
    private val FLAGS = 0x1F1E6..0x1F1FF
    private fun isExtra(c: Int) = c == 0xFE0F || c == JOINER || c in 0x1F3FB..0x1F3FF
    private fun isEmoji(c: Int) = !isExtra(c) && (c in 0x1F000..0x1FAFF || c in 0x2600..0x27BF || c in 0x2B00..0x2BFF)
}
