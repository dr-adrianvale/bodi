package app.bodi.core.safety

/**
 * Strips secrets from text before it leaves the phone.
 *
 * Password fields never reach here (their contents are not captured at all). This catches the
 * secrets that apps show as ordinary text: card numbers and one-time codes.
 */
object Redactor {
    private val CARD = Regex("(?<!\\d)(?:\\d[ -]?){12,18}\\d(?!\\d)")
    private val CODE = Regex("(?<![\\d.,£$€₦])\\d{3}[ -]?\\d{3}(?![\\d.,])|(?<![\\d.,£$€₦])\\d{4,8}(?![\\d.,])")
    private val CODE_CONTEXT = Regex(
        "\\b(otp|one[- ]time|verification|security code|passcode|login code|auth(entication)? code|confirmation code|2fa|" +
            "code is|your code|c[oó]digo|code de|pin)\\b", RegexOption.IGNORE_CASE,
    )

    fun redact(text: String): String {
        if (text.none { it.isDigit() }) return text
        var out = CARD.replace(text) { m -> if (luhn(m.value)) "[card number hidden]" else m.value }
        if (CODE_CONTEXT.containsMatchIn(out)) out = CODE.replace(out, "[code hidden]")
        return out
    }

    /** Apps often put "Your code is" and the code itself in two separate labels. */
    fun mentionsCode(text: String) = CODE_CONTEXT.containsMatchIn(text)

    /** For a label on a screen that talks about codes: hides it if it is nothing but a code. */
    fun redactLoneCode(text: String) = if (LONE_CODE.matches(text.trim())) "[code hidden]" else text

    private val LONE_CODE = Regex("(?:[A-Za-z]{1,2}-)?\\d(?:[ -]?\\d){3,7}")

    internal fun luhn(raw: String): Boolean {
        val d = raw.filter { it.isDigit() }.map { it - '0' }
        if (d.size !in 13..19 || d.distinct().size == 1) return false
        val sum = d.reversed().withIndex().sumOf { (i, v) -> if (i % 2 == 0) v else (v * 2).let { if (it > 9) it - 9 else it } }
        return sum % 10 == 0
    }
}
