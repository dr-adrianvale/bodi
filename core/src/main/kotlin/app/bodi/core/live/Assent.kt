package app.bodi.core.live

/**
 * Tells a yes from anything else, in the many ways people say one, and works out what it was a yes to.
 *
 * Every word has to belong to a yes. One word too many, or any that could mean "no" or "change it", and it is asked again.
 */
object Assent {
    /**
     * [about] is the question. Its own words may be said back: "yes, send it to Ada" is a yes to sending to Ada, and not to Kofi.
     * With [plainly], "send it to Ada" is not enough without a yes in it, because it could be the request the question came from.
     */
    fun isYes(said: String, about: String? = null, plainly: Boolean = false): Boolean {
        if (said.trim().endsWith('?')) return false
        val all = words(said)
        if (all.isEmpty() || all.any { it in AGAINST } || AGAINST_PAIRS.any { has(all, it) }) return false
        val known = about?.let { words(it).toSet() }
        val parts = said.split(STOPS).map(::words).filter { it.isNotEmpty() }
        // Something said earlier in the same breath doesn't undo a clear yes at the end of it.
        return parts.indices.any { clear(parts.drop(it).flatten(), known, plainly) }
    }

    private fun clear(w: List<String>, known: Set<String>?, plainly: Boolean): Boolean {
        var i = 0
        var yes = false
        while (i < w.size) {
            val phrase = PHRASES.firstOrNull { p -> i + p.size <= w.size && p.indices.all { w[i + it] == p[it] } }
            when {
                phrase != null -> { yes = true; i += phrase.size }
                w[i] in VERBS && (known == null || w[i] in known || w[i] == "press") -> { if (!plainly) yes = true; i++ }
                w[i] in EXTRAS || known != null && w[i] in known -> i++
                else -> return false
            }
        }
        return yes
    }

    /**
     * Whether [aloud], which Bodi has just said, already put [question] to them: the same person, the same words, and as an offer.
     * Then a yes to it is a yes to the question, and asking again would only be tiresome.
     */
    fun covers(aloud: String, question: String): Boolean {
        val last = aloud.trim().split(ENDS).lastOrNull { words(it).isNotEmpty() } ?: return false
        SEND.matchEntire(question)?.let { m ->
            val (draft, who) = m.destructured
            val text = words(draft).ifEmpty { return false }
            return has(words(aloud), text) && named(aloud, who) && words(aloud).any { it in SENDING } && (words(last).any { it in SENDING } || has(words(last), text))
        }
        CALL.matchEntire(question)?.let { m -> return words(last).any { it in CALLING } && named(last, m.groupValues[1]) }
        return false
    }

    /**
     * Whether they themselves [said] exactly this: whom to send to and every word of it. "Tell Ada I'm on my way" is an order
     * to send Ada "I'm on my way", if they have chosen not to be asked about those.
     */
    fun ordered(said: String, question: String): Boolean {
        val (draft, who) = (SEND.matchEntire(question) ?: return false).destructured
        val text = words(draft).ifEmpty { return false }
        // An emoji nobody asked for would be more than their words.
        if (text.size > 60 || draft.any { Character.getType(it).toByte() in PICTURES }) return false
        val spoken = WORD.findAll(said).toList()
        val all = spoken.map { plain(it.value) }
        val at = all.windowed(text.size).lastIndexOf(text)
        if (at < 1) return false
        val before = all.take(at); val after = all.drop(at + text.size)
        // The rest of what they said has to be only the order: "Tell Ada hello Kofi" does not end where the message does.
        if (before.none { it in SENDING } || (before.last() !in LEADS && before.last() !in words(who)) || after.any { it !in TRAILS && it !in words(who) }) return false
        if ((before + after).any { it in AGAINST } || AGAINST_PAIRS.any { has(before + after, it) }) return false
        // A name inside the message is not whom it is for.
        return named(said.substring(0, spoken[at].range.first), who) || named(said.substring(spoken[at + text.size - 1].range.last + 1), who)
    }

    /** "Ada" is enough for "Ada Boateng", but "Ada Mensah" is somebody else. */
    private fun named(aloud: String, who: String): Boolean {
        val name = words(who).ifEmpty { return false }
        val spoken = WORD.findAll(aloud).toList()
        return spoken.indices.any { i ->
            if (plain(spoken[i].value) != name[0]) return@any false
            var n = 1
            while (n < name.size && i + n < spoken.size && plain(spoken[i + n].value) == name[n]) n++
            val next = spoken.getOrNull(i + n)
            n == name.size || next == null || !next.value[0].isUpperCase() || aloud.substring(spoken[i + n - 1].range.last + 1, next.range.first).isNotBlank()
        }
    }

    /** Saying goodbye, and nothing else. "Good night" may be a saying of their own, so the model decides about that. */
    fun isBye(said: String) = BYE.matches(words(said).joinToString(" "))
    private val BYE = Regex(
        "(?:(?:ok|okay|alright|all right|right|thanks|thank you|cool|great|good|nice|perfect|so|well|yeah|yes|thats all|thats it|that is all|for now|very much|so much) )*(?:bodi )?" +
            "(?:bye|goodbye|good bye|bye bye|bye for now|see ya|see you|see you (?:later|soon|tomorrow)|(?:talk|speak) (?:to you )?(?:later|soon|tomorrow)|catch you later)(?: (?:bodi|now|then|for now|thanks|thank you|bye|my friend))*",
    )

    /** More to do, on top of what is being done, and not instead of it. */
    fun isMore(said: String) = words(said).dropWhile { it in setOf("ok", "okay", "yes", "yeah", "good", "great", "um", "uh", "bodi") }.let { w -> MORE.any { w.take(it.size) == it } && w.none { it in setOf("instead", "stop", "cancel", "forget", "rather") } }
    private val MORE = listOf("and", "also", "then", "next", "plus", "after that", "after this", "afterwards", "when you", "once you", "while you", "as well", "oh and").map { it.split(' ') }

    private fun has(all: List<String>, part: List<String>) = part.isNotEmpty() && all.windowed(part.size).any { it == part }
    private fun words(s: String) = WORD.findAll(s).map { plain(it.value) }.toList()
    private fun plain(w: String) = w.lowercase().replace("’", "").replace("'", "")

    private val WORD = Regex("[\\p{L}\\p{N}]+(?:['’][\\p{L}]+)*")
    private val STOPS = Regex("[.!?;…\\n]+")
    private val ENDS = Regex("(?<=[.!?…])\\s+")
    private val SEND = Regex("Send “(.+)” to (.+)\\?", RegexOption.DOT_MATCHES_ALL)
    private val CALL = Regex("Call (.+)\\?")
    private val SENDING = setOf("send", "text", "message", "tell", "reply")
    private val LEADS = setOf("that", "saying", "say", "says", "him", "her", "them", "send", "text", "message", "reply", "with")
    private val TRAILS = setOf("to", "please", "thanks", "thank", "you", "on", "in", "via", "using", "whatsapp", "sms", "bodi", "now", "for", "me", "okay", "ok")
    private val PICTURES = setOf(Character.SURROGATE, Character.OTHER_SYMBOL, Character.PRIVATE_USE)
    private val CALLING = setOf("call", "ring", "phone", "dial")

    private val AGAINST = setOf(
        "no", "not", "nope", "nah", "dont", "never", "cancel", "stop", "wait", "but", "instead", "change", "rather", "actually", "hold", "hang", "until", "unless", "later",
        "maybe", "if", "edit", "wrong", "without", "except", "forget", "leave", "didnt", "cant", "wont", "shouldnt", "add", "remove", "make", "first", "non", "nein", "nao", "não",
    )
    private val AGAINST_PAIRS = listOf(listOf("do", "nothing"), listOf("one", "second"), listOf("one", "moment"))
    private val VERBS = setOf("send", "post", "press", "call", "ring", "dial", "open", "delete", "pay", "buy", "book", "order", "share", "reply", "submit", "confirm", "accept", "remember", "publish")
    private val PHRASES = (
        "yes|yeah|yea|yep|yup|yh|yah|ya|sure|ok|okay|alright|all right|absolutely|definitely|certainly|correct|exactly|confirmed|confirm|approved|approve|agreed|of course|go ahead|go on|go for it|" +
            "carry on|keep going|continue|do it|do that|do so|please do|uh huh|mm hmm|mhm|you can|you may|thats right|thats fine|thats good|thats correct|thats ok|thats okay|thats perfect|thats great|thats it|" +
            "that is right|that is fine|that is good|that is correct|its fine|its good|its ok|its okay|its correct|it is fine|its perfect|looks good|looks fine|looks right|sounds good|sounds great|i approve|i agree|i confirm|" +
            "i said yes|i do|i am sure|im sure|sí|si|oui|ja|sim|aane"
        ).split('|').map { it.split(' ') }.sortedByDescending { it.size }
    private val EXTRAS = setOf(
        "it", "please", "bodi", "now", "thanks", "thank", "you", "just", "and", "then", "so", "oh", "ah", "um", "uh", "er", "erm", "well", "hey", "already", "again", "right", "away", "immediately", "quickly",
        "the", "a", "message", "text", "that", "this", "one", "to", "him", "her", "them", "for", "me", "great", "perfect", "good", "cool", "nice", "fine", "lovely", "i", "said", "man", "bro", "boss", "dear", "through", "off", "very", "much",
    )
}
