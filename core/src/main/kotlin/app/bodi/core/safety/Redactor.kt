package app.bodi.core.safety

import app.bodi.core.screen.ScreenSnapshot
import app.bodi.core.screen.UiNode

/**
 * Strips secrets from text before it leaves the phone.
 *
 * Password fields never reach here (their contents are not captured at all). This catches the
 * secrets that apps show as ordinary text: card numbers and one-time codes.
 */
object Redactor {
    private val CARD = Regex("(?<!\\d)(?:\\d[ -]?){12,18}\\d(?!\\d)")

    // A full stop or comma after a code is only the end of a sentence; one before more digits is an amount.
    private const val BEFORE = "(?<!\\d|\\d[.,]|[£$€₦])"
    private const val AFTER = "(?!\\d|[.,]\\d)"
    private val CODE = Regex("$BEFORE\\d{3}[ -]?\\d{3}$AFTER|$BEFORE\\d{4,8}$AFTER")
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

    /** A box meant for a secret, even when the app forgot to mark it as a password. */
    fun isSecretField(n: UiNode) = n.password || (n.editable && SECRET_FIELD.containsMatchIn("${n.hint} ${n.description} ${n.shortId.replace('_', ' ')}"))

    /** True if a photo of this screen would show something the text version hides. */
    fun showsSecret(screen: ScreenSnapshot): Boolean {
        val codes = mentionsCode(screen.allText)
        return screen.nodes.any { n ->
            val label = n.spokenLabel
            n.password || (isSecretField(n) && n.text.isNotBlank()) || redact(label) != label || (codes && redactLoneCode(label) != label)
        }
    }

    private val SECRET_FIELD = Regex(
        "\\b(password|passcode|pin|otp|cvv|cvc|card number|security code|one[- ]time|ssn|social security|contraseña|mot de passe|passwort|senha)\\b", RegexOption.IGNORE_CASE,
    )
    private val LONE_CODE = Regex("(?:[A-Za-z]{1,2}-)?\\d(?:[ -]?\\d){3,7}")

    internal fun luhn(raw: String): Boolean {
        val d = raw.filter { it.isDigit() }.map { it - '0' }
        if (d.size !in 13..19 || d.distinct().size == 1) return false
        val sum = d.reversed().withIndex().sumOf { (i, v) -> if (i % 2 == 0) v else (v * 2).let { if (it > 9) it - 9 else it } }
        return sum % 10 == 0
    }
}
