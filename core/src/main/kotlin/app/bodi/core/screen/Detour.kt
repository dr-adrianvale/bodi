package app.bodi.core.screen

/**
 * Pages that nobody asked for: rate us, verify your number, turn on notifications, try premium.
 *
 * They are the usual reason a job stops half way, and nearly all of them have a way past, in much the same words.
 */
object Detour {
    /** The button that gets past the page in front, or null if this is not such a page, or is just what they [said] they wanted. */
    fun of(s: ScreenSnapshot, said: String = "", /** Nothing went wrong, so only the plainest will do. */ calmly: Boolean = false): UiNode? {
        if (said.isNotBlank() && ASKS.findAll(s.allText).any { m -> said.contains(m.value, true) }) return null
        val top = s.nodes.maxOfOrNull { it.layer } ?: return null
        val buttons = s.nodes.filter { it.layer == top && it.enabled && it.actionable && !it.editable }
        for (ways in WAYS) buttons.filter { ways.matches(it.spokenLabel.trim()) }.let { found -> if (found.isNotEmpty()) return found.singleOrNull()?.takeIf { sure(it, s) && (!calmly || PLAIN.matches(it.spokenLabel.trim())) } }
        return null
    }

    private fun sure(n: UiNode, s: ScreenSnapshot): Boolean {
        // "Not now" is said to nothing else. "Close", "skip" and "later" also belong to players, tabs and lists.
        if (PLAIN.matches(n.spokenLabel.trim())) return true
        return s.nodes.any { it.ref != n.ref && it.layer == n.layer && ASKS.containsMatchIn(it.spokenLabel) }
    }

    /** In the order they are tried: the first says no for now, the last only shuts the page. */
    private val WAYS = listOf(
        "not now|no thanks|no,? thank you|maybe later|not interested|remind me later|ask me later|do it later|i'?ll do (?:it|this) later|skip for now|not right now|later",
        "skip|skip this|skip setup|dismiss|don'?t allow|continue without .{2,30}|stay in (?:the )?browser|no",
        "close|got it|close (?:dialog|popup|pop-up|banner|ad)|x|×|✕",
    ).map { Regex("(?:$it)[.!]?", RegexOption.IGNORE_CASE) }
    private val PLAIN = Regex("(?:not now|no thanks|no,? thank you|maybe later|remind me later|ask me later|skip for now|not right now|don'?t allow)[.!]?", RegexOption.IGNORE_CASE)
    private val ASKS = Regex(
        "\\b(?:verify|verification|confirm (?:your|it'?s you)|phone number|add (?:your|a|an) (?:number|phone|email|payment|photo)|two[- ]factor|save (?:your )?(?:login|password)|rate (?:us|this)|enjoying|rating|review us|" +
            "update available|new version|what'?s new|turn on|enable|notifications?|premium|subscribe|free trial|upgrade|sign (?:in|up)|log ?in|create an account|cookies?|find (?:your )?friends|contacts|location|invite|get the app|personali[sz]ed|back ?up|welcome|introducing|try)\\b",
        RegexOption.IGNORE_CASE,
    )
}
