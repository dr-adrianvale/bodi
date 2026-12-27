package app.bodi.core.safety

import app.bodi.core.life.Names

/**
 * Whether what they said is already leave to do something.
 *
 * Someone who says "text Ada I'm late" has decided. Asking "shall I send it?" only makes them say it twice, and is worst for
 * those who can't press a button. So their own words are the yes. What is left to ask about is what they never mentioned: a web page
 * or a message can put words on the screen, but it can't put them in the owner's mouth.
 */
object Leave {
    /** [said] is what the owner has said lately, and [question] what would have been asked. */
    fun given(said: String, question: String, warning: String? = null): Boolean {
        // "Read me this message" is about one. Only "message Ada" is leave to send.
        val s = " ${THING.replace(plain(said), "it")} "
        val q = plain(question)
        fun has(r: Regex) = r.containsMatchIn(s)
        val quoted = QUOTED.findAll(question).map { it.groupValues[1] }.toList()
        // It is about to reach somebody they did not name. "Send it to her" or "my streaks" explains that, and "text Ada" does not.
        if (warning != null) UNNAMED.find(warning)?.let { if (!has(ANYONE) && !sounds(s, it.groupValues[1])) return false }
        // It is what is written or who gets it that matters here, not the words in it.
        if (SENDS.containsMatchIn(question)) return if (POSTS.containsMatchIn(question)) has(SHARE) else has(TALK) || has(SHARE) || quoted.isNotEmpty() && shares(s, quoted[0]) || names(s, question.substringAfterLast('”'))
        if (question.startsWith("Learn ") || question.startsWith("Shall I remember")) return shares(s, question)
        if (question.startsWith("Shall I learn")) return false
        if (question.startsWith("From now on")) return has(STANDING)
        if (question.startsWith("Open a page")) return false
        if (question.startsWith("Let ") && !names(s, question.substringBefore('“')) && !shares(s, question)) return false
        if (warning != null && READY.containsMatchIn(warning) || "unnamed button" in question) return has(TALK) || has(SHARE)
        // "OK" means whatever the page above it asks.
        val act = if (question.startsWith("It says:") || quoted.isEmpty()) q else quoted.joinToString(" ", transform = ::plain)
        return when {
            warning != null && "payment" in warning -> has(MONEY)
            MONEY.containsMatchIn(act) -> has(MONEY)
            LOSES.containsMatchIn(act) -> has(LOSES)
            CALLS.containsMatchIn(act) -> has(CALLS) || names(s, question)
            REACHES.containsMatchIn(act) -> has(TALK) || has(SHARE) || shares(s, act)
            else -> true
        }
    }

    /** The same for work that goes on while nobody is looking. Asking for money to be earned is not leave to spend it. */
    fun unattended(said: String, question: String, warning: String? = null) =
        !(warning != null && "payment" in warning) && !MONEY.containsMatchIn(plain(question)) && given(said, question, warning)

    private fun names(said: String, who: String) = plain(who).split(' ').any { it.length > 2 && it !in COMMON && " $it " in said }
    /** Names are often heard a little differently from how they are written. */
    private fun sounds(said: String, name: String): Boolean {
        val w = said.trim().split(' ')
        return plain(name).split(' ').filter { it.length > 2 }.any { n -> w.any { it.length > 2 && Names.distance(it, n) <= (if (n.length > 5) 2 else 1) } }
    }
    /** Most of the longer words in [draft] are their own. */
    private fun shares(said: String, draft: String): Boolean {
        val w = plain(draft).split(' ').filter { it.length > 2 }
        return w.isNotEmpty() && w.count { " $it " in said } * 2 >= w.size
    }
    private fun plain(s: String) = s.lowercase().replace("’", "'").replace("'", "").split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.joinToString(" ")

    private val QUOTED = Regex("“([^”]*)”")
    private val SENDS = Regex("^(?:Send|Post) ")
    private val POSTS = Regex("^Post ")
    private val THING = Regex("\\b(?:this|that|the|my|his|her|their|these|those|new|unread|latest|last|any|voice|whatsapp) (?:text|message|msg|reply|email|mail|comment|answer|story|status|post|order|call|video|phone)s?\\b")
    private val UNNAMED = Regex("You didn't mention (.+)\\.")
    private val READY = Regex("written and ready|may be what sends")
    /** They left it to Bodi to see who is meant. */
    private val ANYONE = Regex("\\b(?:him|her|them|this|that|it|these|those|everyone|everybody|all|friends?|streaks?|my|reply|respond|answer|back|group|chat|whoever|someone|here|mum|mom|dad|mother|father|brother|sister|wife|husband|son|daughter|boss|aunty?|uncle|cousin|love|babe)\\b")
    private val COMMON = setOf("the", "press", "send", "call", "this", "that", "and", "for", "spot", "looks", "like", "whatsapp", "messages", "message", "next", "you", "in", "on", "to", "let", "does", "with")
    private val TALK = Regex("\\b(?:send|sent|sending|text|message|msg|tell|reply|respond|answer|say|write|whatsapp|dm|ask|let (?:him|her|them|\\p{L}+) know|react|forward|streaks?|snap|check (?:up |in )?(?:on|with)|greet|wish|thank|email|mail|comment)\\b")
    private val STANDING = Regex("\\b(?:when|whenever|if|every|each|handle|look after|take (?:care|charge|over)|deal with|answer|reply|respond|manage|cover for|tell me|let me know|watch (?:for|out)|until|today|tonight|from now on)\\b")
    private val SHARE = Regex("\\b(?:post|publish|share|upload|tweet|story|status|forward|go live)\\b")
    private val MONEY = Regex("\\b(?:pay|buy|purchase|order|checkout|check out|subscribe|subscription|donate|tip|transfer|withdraw|deposit|bid|bet|wager|stake|book|reserve|top up|recharge|airtime|money|naira|dollars?|pounds?|euros?|cash|start trial|place order|rent)\\b")
    private val LOSES = Regex("\\b(?:delete|remove|erase|trash|bin|clear|discard|reset|uninstall|format|deactivate|close account|forget|get rid of|wipe|clean|unfriend|block|leave|unfollow|report)\\b")
    private val CALLS = Regex("\\b(?:call|dial|ring|phone|facetime|video)\\b")
    private val REACHES = Regex("\\b(?:send|post|publish|tweet|share|forward|reply all|submit|go live)\\b")
}
