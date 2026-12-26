package app.bodi.core.claims

import java.time.Instant
import java.time.temporal.ChronoUnit

/** Warning signs that can be spotted on the phone, instantly and offline. */
object ScamSigns {
    enum class Level { NONE, CAREFUL, DANGER }
    data class Finding(val level: Level, val reasons: List<String>)

    private class Sign(val weight: Int, val reason: String, pattern: String) { val regex = Regex(pattern, RegexOption.IGNORE_CASE) }

    private val SIGNS = listOf(
        Sign(3, "it asks for a code or password, which no real company does", "\\b(?:send|share|give|tell|forward|reply with|confirm)\\b.{0,30}\\b(?:otp|pin|password|passcode|verification code|security code|6[- ]digit code|seed phrase|recovery phrase|cvv)\\b"),
        Sign(3, "it asks to be paid in gift cards", "\\bgift ?cards?\\b.{0,60}\\b(?:code|scratch|pay|send|buy|photo)|\\b(?:pay|buy|send).{0,40}\\bgift ?cards?\\b"),
        Sign(3, "it wants a payment before it will release money", "\\b(?:pay|send|deposit)\\b.{0,40}\\b(?:fee|tax|charge|deposit)\\b.{0,60}\\b(?:release|receive|claim|withdraw|unlock|collect)\\b|\\b(?:processing|clearance|release|activation) fee\\b"),
        Sign(3, "it claims to double your money", "\\b(?:double|triple|10x) your (?:money|cash|crypto|bitcoin|investment|deposit)"),
        Sign(3, "a claimed family member with a new number is a common trick", "\\b(?:mum|mom|dad|grandma|grandpa)\\b.{0,80}\\b(?:new number|lost my phone|broke my phone|phone (?:is )?broken)\\b"),
        Sign(3, "it asks you to let someone control your phone", "\\b(?:install|download)\\b.{0,40}\\b(?:anydesk|teamviewer|quicksupport|rustdesk|remote (?:access|support))\\b"),
        Sign(2, "it promises guaranteed profit, and no real investment can", "\\b(?:guaranteed?|risk[- ]free|zero risk|no risk)\\b.{0,30}\\b(?:returns?|profits?|income|earnings?|money)\\b|\\b(?:returns?|profits?|income)\\b.{0,20}\\bguaranteed\\b"),
        Sign(2, "it promises large earnings for little work", "\\b(?:earn|make|made)\\b.{0,20}[$£€₦]\\s?\\d[\\d,.]*k?\\b.{0,30}\\b(?:a|per|every|in (?:one|a|just)) ?(?:day|week|hour|\\d+ (?:days|minutes|hours))\\b"),
        Sign(2, "it threatens you to rush you", "\\b(?:account|number|card)\\b.{0,40}\\b(?:suspended|blocked|locked|closed|deactivated|limited)\\b|\\b(?:arrest|legal action|warrant|police)\\b.{0,60}\\b(?:pay|call|immediately)\\b"),
        Sign(2, "it says you won something", "\\b(?:you(?:'ve| have)? (?:been selected|won)|congratulations.{0,40}(?:won|winner|prize|selected))\\b"),
        Sign(2, "it asks for payment in crypto or by wire", "\\b(?:send|pay|transfer|deposit)\\b.{0,30}\\b(?:bitcoin|btc|usdt|crypto|ethereum|western union|moneygram|wire)\\b"),
        Sign(1, "it pushes you to act quickly", "\\b(?:act now|urgent(?:ly)?|immediately|expires? (?:today|soon|in)|last chance|limited (?:slots|spots|time)|only \\d+ (?:spots|slots|left)|within \\d+ ?(?:hours|hrs|minutes))\\b"),
        Sign(1, "it moves you to a private chat", "\\b(?:whatsapp|telegram|dm|inbox)\\b.{0,15}\\b(?:me|us|now|group|admin|to (?:join|start))\\b|\\bt\\.me/|\\bwa\\.me/"),
        Sign(1, "it uses a shortened link that hides where it goes", "\\b(?:bit\\.ly|tinyurl\\.com|cutt\\.ly|is\\.gd|rb\\.gy|shorturl\\.at|t\\.ly)/"),
        Sign(1, "it asks you to keep it secret", "\\b(?:don'?t tell|keep (?:this|it) (?:a )?(?:secret|between us|confidential))\\b"),
        Sign(2, "the link imitates a well-known name", "\\bhttps?://[^\\s/]*(?:paypa1|arnazon|g00gle|faceb00k|micros0ft|app1e|whatsapp-|netfl1x|-verify|-secure-|secure-login|account-update)[^\\s/]*"),
    )

    fun check(text: String): Finding {
        val hits = SIGNS.filter { it.regex.containsMatchIn(text) }.sortedByDescending { it.weight }
        val score = hits.sumOf { it.weight }
        // One mild sign is ordinary advertising. Crying wolf would teach people to ignore the warning.
        val level = when { score >= 4 || hits.any { it.weight == 3 } -> Level.DANGER; score >= 2 -> Level.CAREFUL; else -> Level.NONE }
        return Finding(level, if (level == Level.NONE) emptyList() else hits.map { it.reason }.take(3))
    }

    fun spoken(f: Finding) = when (f.level) {
        Level.DANGER -> "Be careful, this looks like a scam: ${join(f.reasons)}. Don't send money or codes, and don't open links in it."
        Level.CAREFUL -> "I'd be careful here: ${join(f.reasons)}."
        Level.NONE -> "I don't see the usual warning signs, but that isn't proof it's safe. Don't share codes or send money unless you're sure who it is."
    }

    /** A site a few weeks old is a strong hint on top of other signs, and worth knowing even alone. */
    fun spoken(f: Finding, site: String?, registered: Instant?, now: Instant): String {
        if (site == null || registered == null || ChronoUnit.DAYS.between(registered, now) > NEW_DAYS) return spoken(f)
        val fresh = "The website $site was only registered ${Library.ago(registered, now)}."
        return if (f.level == Level.NONE) "I'd be careful here. $fresh Scam sites are often new, though so are some honest ones. Don't pay or sign in unless you know who runs it." else "${spoken(f)} $fresh"
    }
    private const val NEW_DAYS = 120

    private fun join(r: List<String>) = if (r.size < 2) r.joinToString() else r.dropLast(1).joinToString(", ") + ", and " + r.last()
}
