package app.bodi.core.reflex

import app.bodi.core.action.Direction
import app.bodi.core.action.SystemKey

/**
 * The quick way from ear to hand.
 *
 * The same request can reach Bodi three ways: from the phone's own recogniser, from the words the server heard, and
 * as a tool the model calls once it has thought. Whichever comes first does it, and the others find it done. So a plain
 * "go back" takes as long as saying it, and still happens once.
 */
class Lane(private val clock: () -> Long) {
    private class Seen(val by: String, val what: String, val at: Long)
    private val asked = ArrayList<Seen>()
    private val done = ArrayList<Seen>()

    /** True if [what] has yet to be done, in which case whoever asks has to do it now. */
    fun claim(by: String, what: String): Boolean {
        val now = clock()
        asked.removeAll { now - it.at > WINDOW_MS }; done.removeAll { now - it.at > WINDOW_MS }
        asked += Seen(by, what, now)
        if (asked.count { it.by == by && it.what == what } <= done.count { it.what == what }) return false
        done += Seen(by, what, now)
        return true
    }

    /** It could not be done after all, so the next to ask may try. */
    fun failed(what: String) { done.indexOfLast { it.what == what }.let { if (it >= 0) done.removeAt(it) } }

    fun forget() { asked.clear(); done.clear(); place.clear() }

    private class Place(var words: String = "", var count: Int = 0)
    /** How far each ear has got in what is being said now. */
    private val place = HashMap<String, Place>()

    /**
     * What can be done already, from words that may still be growing. The last part of a sentence could go on, so it only
     * counts once it is [still], or if [certain] says that nothing could follow it.
     */
    fun next(by: String, words: String, still: Boolean, certain: (Intent) -> Boolean): List<Intent> {
        val p = place.getOrPut(by) { Place() }
        // Recognisers change their mind about a word or two. A new sentence starts from the beginning.
        if (words.length < p.words.length / 2 || !words.take(OPENING).equals(p.words.take(OPENING), true)) p.count = 0
        p.words = words
        val parts = parts(words)
        val ready = ArrayList<Intent>()
        while (p.count < parts.size) {
            val i = Reflex.understand(parts[p.count])
            // Whatever needs thought comes in its turn, and so does everything after it.
            if (sign(i) == null) break
            if (p.count == parts.lastIndex && !still && !certain(i)) break
            ready += i; p.count++
        }
        return ready
    }

    /** They have stopped, so what comes next is new, even in the same words. */
    fun over(by: String) { place.remove(by) }

    companion object {
        private const val WINDOW_MS = 9_000L
        private const val OPENING = 6
        private val AND = Regex("(?:[,.;!?]+ *)?\\b(?:and then|and after that|after that|and also|then|and)\\b *,? *|[.;!?]+ +|, +", RegexOption.IGNORE_CASE)
        private val CALLED = Regex("^(?:(?:hey|hi|ok|okay)[ ,]+)?bod(?:i|y|ie|hi)[ ,.!]+", RegexOption.IGNORE_CASE)
        private val WORDY = Regex("\\b(?:tell|text|message|send|say|saying|write|type|remind|remember|reply|search|play|note)\\b", RegexOption.IGNORE_CASE)

        /** "Open WhatsApp and then go back" is two things. Dictated words are never cut up. */
        fun parts(words: String): List<String> {
            val s = CALLED.replaceFirst(words.trim(), "")
            val parts = ArrayList<String>()
            var from = 0
            for (m in AND.findAll(s)) {
                if (WORDY.containsMatchIn(s.substring(from, m.range.first))) break
                s.substring(from, m.range.first).trim().let { if (it.isNotEmpty()) parts += it }
                from = m.range.last + 1
            }
            s.substring(from).trim().let { if (it.isNotEmpty()) parts += it }
            return parts
        }

        /** What [i] does, if it can be done at once: it takes no thought, tells nobody anything, and can be undone. */
        fun sign(i: Intent): String? = when (i) {
            is Intent.OpenApp -> open(i.name)
            is Intent.Press -> press(i.key)
            is Intent.Scroll -> scroll(i.direction)
            is Intent.Torch -> "torch ${i.on}"
            is Intent.Volume -> "volume ${i.up}"
            is Intent.PlayMusic -> if (i.what in setOf("pause", "play", "next", "previous")) "music ${i.what}" else null
            else -> null
        }
        fun open(name: String) = "open ${name.lowercase().filter { it.isLetterOrDigit() }}"
        fun press(key: SystemKey) = "press $key"
        fun scroll(way: Direction) = "scroll $way"
    }
}
