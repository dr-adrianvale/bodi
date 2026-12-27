package app.bodi.core.life

/** Finds who someone means when what was heard is not quite how the name is written: "Kwame" for "Quame", "mom" for "Mummy". */
object Names {
    private val MOTHER = setOf("mum", "mom", "mummy", "mommy", "mama", "mother", "ma", "maa", "mamma")
    private val FATHER = setOf("dad", "daddy", "papa", "father", "dada", "paa", "pa")
    private val NOT_LETTER = Regex("[^\\p{L}\\p{N}]+")

    /** The names among [all] that [spoken] could mean, or none. Only the closest ones are given. */
    fun near(spoken: String, all: List<String>): List<String> {
        val said = parts(spoken).ifEmpty { return emptyList() }
        kin(said.first())?.takeIf { said.size == 1 }?.let { family -> all.filter { n -> parts(n).any { it in family } }.let { found -> if (found.isNotEmpty()) return found.distinct() } }
        val scored = all.distinct().mapNotNull { name -> score(said, parts(name))?.let { name to it } }
        val best = scored.minOfOrNull { it.second } ?: return emptyList()
        return scored.filter { it.second == best }.map { it.first }
    }

    private fun kin(word: String) = when (word) { in MOTHER -> MOTHER; in FATHER -> FATHER; else -> null }

    /** Every word said has to be close to a different word of the name. Null if one is not. */
    private fun score(said: List<String>, name: List<String>): Int? {
        val left = name.toMutableList()
        return said.sumOf { word ->
            val sound = sound(word)
            val allowed = when { sound.length >= 7 -> 2; sound.length >= 4 -> 1; else -> 0 }
            val (match, far) = left.map { it to distance(sound, sound(it)) }.minByOrNull { it.second } ?: return null
            if (far > allowed) return null
            left -= match
            far
        }
    }

    fun plainWords(s: String): List<String> = s.lowercase().split(NOT_LETTER).filter { it.isNotEmpty() }

    private fun parts(s: String) = s.lowercase().split(NOT_LETTER).filter { it.isNotEmpty() && it != "my" }

    /** Spellings that sound the same become the same. */
    private fun sound(word: String) = word.replace("qu", "kw").replace("ck", "k").replace("ph", "f").replace("ch", "#").replace('c', 'k').replace("#", "ch")
        .replace('y', 'i').replace("ie", "i").replace("ee", "i").replace("oo", "u").replace(Regex("(.)\\1"), "$1").let { if (it.length > 3) it.trimEnd('h', 'e') else it }

    internal fun distance(a: String, b: String): Int {
        var row = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val next = IntArray(b.length + 1).also { it[0] = i }
            for (j in 1..b.length) next[j] = minOf(next[j - 1] + 1, row[j] + 1, row[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            row = next
        }
        return row[b.length]
    }
}
