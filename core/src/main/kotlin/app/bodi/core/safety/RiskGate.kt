package app.bodi.core.safety

import app.bodi.core.action.Step
import app.bodi.core.screen.LabelGuesser
import app.bodi.core.screen.ScreenSnapshot
import app.bodi.core.screen.UiNode

sealed interface Verdict {
    data object Go : Verdict

    /** Needs a yes. [question] is spoken to the user, so it names exactly what will happen. */
    data class Ask(val question: String, val warning: String? = null) : Verdict
    data class No(val reason: String) : Verdict
}

/**
 * Decides whether an action may happen, looking only at the real element about to be touched.
 *
 * The model's opinion is never consulted. A web page or message that tricks the model into tapping
 * "Pay" still ends up here, and the person holding the phone still has to say yes.
 */
class RiskGate(private val privateApps: PrivateApps = PrivateApps(), private val ownPackage: String = "app.bodi") {

    fun judge(step: Step, node: UiNode?, screen: ScreenSnapshot, userRequest: String): Verdict {
        // Leaving is always allowed; being stuck on a private screen helps nobody.
        if (step is Step.Press || step is Step.Wait || step is Step.OpenApp) return Verdict.Go
        if (step is Step.OpenUrl) return judgeUrl(step.url)

        if (screen.packageName == ownPackage) return Verdict.No("I can't change my own settings. You can do that yourself.")
        if (privateApps.isSystemConsent(screen.packageName)) return Verdict.No("This is a permission screen, so it's your choice to make.")
        if (privateApps.isPrivate(screen.packageName)) return Verdict.No("${screen.appName.ifBlank { "This app" }} is private, so I keep my hands off it. I can still read it aloud to you.")
        if (step is Step.Scroll) return Verdict.Go

        if (step is Step.Type) return when {
            node == null -> Verdict.No("There is no text box to type in.")
            node.password || looksSecret(node) -> Verdict.No("I don't type passwords, PINs or card details. Please enter that yourself.")
            step.submit && !isSearch(node) -> ask(node, screen, userRequest, draft = step.text)
            else -> Verdict.Go
        }

        val n = node ?: return Verdict.Go
        if (n.editable) return Verdict.Go
        return if (isConsequential(n, screen)) ask(n, screen, userRequest, Conversation.draft(screen)) else Verdict.Go
    }

    private fun judgeUrl(url: String): Verdict {
        val scheme = url.substringBefore(':', "").lowercase()
        return when (scheme) {
            "http", "https" -> Verdict.Go
            // These hand a number or a payment request to another app.
            "tel", "sms", "smsto", "mailto" -> Verdict.Ask("Open $url?")
            else -> Verdict.No("I only open web links.")
        }
    }

    private fun ask(n: UiNode, screen: ScreenSnapshot, request: String, draft: String?): Verdict {
        val label = n.spokenLabel.ifBlank { LabelGuesser.guess(n) ?: "" }
        val recipient = Conversation.recipient(screen)
        if (!draft.isNullOrBlank() && (isSend(n) || n.editable)) {
            val to = recipient?.let { " to $it" } ?: " in ${screen.appName}"
            val warning = if (recipient != null && !mentions(request, recipient)) "You didn't mention $recipient." else null
            return Verdict.Ask("Send “${draft.trim().take(400)}”$to?", warning)
        }
        if (label.isBlank()) return Verdict.Ask("Press an unnamed button in ${screen.appName}?", "The app doesn't say what this button does.")
        val to = recipient?.takeIf { CALL.containsMatchIn(label) }?.let { " ($it)" }.orEmpty()
        return Verdict.Ask("Press “${label.take(120)}”$to in ${screen.appName}?")
    }

    private fun isSend(n: UiNode) = SEND.containsMatchIn(n.spokenLabel) || "send" in idWords(n)

    private fun isConsequential(n: UiNode, screen: ScreenSnapshot): Boolean {
        val label = n.spokenLabel
        if (label.isNotBlank()) {
            val words = label.lowercase().split(NOT_WORD).filter { it.isNotEmpty() }
            val head = words.take(5).joinToString(" ")
            // A chat preview that merely contains "send" is not a send button; real buttons are short,
            // or put the verb first ("Pay $20 with Visa").
            val isRow = " · " in label && words.size > 5
            if (!isRow && RISKY.containsMatchIn(head)) return true
            if (isRow && RISKY.containsMatchIn(words.take(1).joinToString())) return true
        }
        if (idWords(n).any { it in RISKY_IDS }) return true
        // An icon nobody named, next to a message that is written and ready to go.
        return label.isBlank() && LabelGuesser.guess(n) == null && Conversation.draft(screen) != null
    }

    private fun looksSecret(n: UiNode) = SECRET.containsMatchIn("${n.hint} ${n.description} ${n.shortId.replace('_', ' ')}")
    private fun isSearch(n: UiNode) = SEARCH.containsMatchIn("${n.hint} ${n.description} ${n.shortId.replace('_', ' ')}")
    private fun idWords(n: UiNode) = n.shortId.replace(CAMEL, "$1_$2").lowercase().split('_', '-', '.')

    private fun mentions(request: String, name: String): Boolean {
        val asked = request.lowercase().split(NOT_WORD).toSet()
        return name.lowercase().split(NOT_WORD).any { it.length > 1 && it in asked }
    }

    private companion object {
        val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")
        val CAMEL = Regex("([a-z])([A-Z])")

        // English plus the most common wording in Spanish, French, Portuguese, German and Italian.
        val RISKY = Regex(
            "(^| )(send|post|publish|tweet|reply all|share|forward|pay|buy|purchase|order|checkout|check out|subscribe|donate|tip|transfer|withdraw|deposit|" +
                "book|reserve|bid|delete|remove|erase|clear|discard|reset|uninstall|install|format|block|report|unfriend|unfollow|leave|" +
                "call|dial|video call|voice call|confirm|submit|accept|agree|approve|authori[sz]e|allow|grant|sign out|log out|logout|" +
                "deactivate|close account|turn off protection|go live|place order|start trial|" +
                "enviar|publicar|pagar|comprar|borrar|eliminar|llamar|aceptar|confirmar|envoyer|publier|payer|acheter|supprimer|appeler|" +
                "accepter|confirmer|ligar|excluir|apagar|aceitar|senden|bezahlen|kaufen|löschen|anrufen|bestätigen|invia|paga|compra|elimina|chiama|conferma)( |$)",
        )
        val SEND = Regex("(^|\\W)(send|post|reply|submit|enviar|envoyer|senden|invia)(\\W|$)", RegexOption.IGNORE_CASE)
        val CALL = Regex("(^|\\W)(call|dial|llamar|appeler|ligar|anrufen|chiama)(\\W|$)", RegexOption.IGNORE_CASE)
        val RISKY_IDS = setOf("send", "pay", "buy", "purchase", "checkout", "order", "delete", "submit", "post", "publish", "call", "confirm", "transfer", "uninstall")
        val SECRET = Regex("\\b(password|passcode|pin|otp|cvv|cvc|card number|security code|one[- ]time|ssn|social security|contraseña|mot de passe|passwort|senha)\\b", RegexOption.IGNORE_CASE)
        val SEARCH = Regex("\\b(search|find|query|url|address bar|buscar|rechercher|suche|pesquisar|cerca)\\b", RegexOption.IGNORE_CASE)
    }
}
