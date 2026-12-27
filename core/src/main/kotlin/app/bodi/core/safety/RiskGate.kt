package app.bodi.core.safety

import app.bodi.core.action.Step
import app.bodi.core.action.Target
import app.bodi.core.action.spot
import app.bodi.core.screen.Buttons
import app.bodi.core.screen.LabelGuesser
import app.bodi.core.screen.Place
import app.bodi.core.screen.ScreenSnapshot
import app.bodi.core.screen.Selector
import app.bodi.core.screen.UiNode
import java.net.URI
import java.net.URLDecoder

sealed interface Verdict {
    data object Go : Verdict

    /** Needs a yes. [question] is spoken to the user, so it names exactly what will happen. */
    data class Ask(val question: String, val warning: String? = null, /** The whole message, so a change past what was read out is noticed too. */ val draft: String? = null) : Verdict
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
        if (step is Step.Press || step is Step.Wait || step is Step.WaitFor || step is Step.WaitChange || step is Step.OpenApp) return Verdict.Go
        if (step is Step.OpenUrl) return judgeUrl(step.url, userRequest)

        if (screen.packageName == ownPackage) return Verdict.No("I can't change my own settings. You can do that yourself.")
        if (privateApps.isSystemConsent(screen.packageName)) return Verdict.No("This is a permission screen, so it's your choice to make.")
        if (privateApps.isPrivate(screen)) return Verdict.No("${screen.appName.ifBlank { "This app" }} is private, so I keep my hands off it. I can still read it aloud to you.")
        if (step is Step.Scroll) return Verdict.Go

        if (step is Step.Type) return when {
            node == null -> Verdict.No("There is no text box to type in.")
            Redactor.isSecretField(node) -> Verdict.No("I don't type passwords, PINs or card details. Please enter that yourself.")
            step.submit && !isSearch(node) -> ask(node, screen, userRequest, draft = step.text)
            else -> Verdict.Go
        }

        val spot = step.spot
        if (step is Step.Swipe) return judgeSwipe(step, node, screen, userRequest)
        if (spot != null) {
            val hit = Place.under(Place.x(spot.x, screen), Place.y(spot.y, screen), screen)
            if (hit.owner != null) return Verdict.No("That spot is on ${hit.owner}, which is in front of ${screen.appName.ifBlank { "the app" }}.")
            // Words drawn over something pressable say what it does as much as its own name.
            hit.words?.takeIf { it.ref != node?.ref && isConsequential(it, screen) }?.let { return ask(it, screen, userRequest, Conversation.draft(screen)) }
            if (!hit.readable) judgeUnknown(step, spot, node, screen, userRequest)?.let { return it }
        }

        val n = node ?: return Verdict.Go
        // Letting go would send whatever was heard, with nobody asked.
        if (step is Step.LongPress && Buttons.microphone(screen)?.ref == n.ref) return RECORDS
        if (n.editable) return Verdict.Go
        Expression.judge(step, n, screen, userRequest, Conversation.recipient(screen))?.let { return it }
        // Holding a message or a photo offers a choice of what to do. Its words are what somebody wrote, not what it does.
        if (step is Step.LongPress && n.longClickable && !n.type.contains("Button") && !n.type.contains("Image") && n.shortId.isRiskless()) return Verdict.Go
        // Sharing first opens a choice of where to, which reaches nobody. Whoever is chosen there is asked about.
        if (step is Step.Tap && SHARE.matches(n.spokenLabel.trim()) && screen.nodes.none { it.editable || POSTING.containsMatchIn(it.spokenLabel.take(60)) }) return Verdict.Go
        return if (isConsequential(n, screen)) ask(n, screen, userRequest, Conversation.draft(screen)) else Verdict.Go
    }

    /** Nothing readable is there, so all there is to go by is what is said about it and what lies around it. */
    private fun judgeUnknown(step: Step, spot: Target.Spot, node: UiNode?, screen: ScreenSnapshot, request: String): Verdict? {
        val x = Place.x(spot.x, screen); val y = Place.y(spot.y, screen)
        // Around a picture in a sticker tray, the tray is the better guide.
        if (node != null) Expression.judge(step, node, screen, request, Conversation.recipient(screen))?.let { return it }
        // In a game nearly every press is on something without a name, and an arrow is only an arrow. Money and other people still count.
        if (screen.game) return if (AT_STAKE.containsMatchIn(spot.what)) Verdict.Ask("Press the spot that looks like “${spot.what.take(60)}” in ${screen.appName}?", "It may cost money or reach other people.") else null
        val draft = Conversation.draft(screen)
        val beside = screen.nodes.firstOrNull { it.actionable && !it.editable && !it.scrollable && !Place.isWide(it, screen) && Place.away(it.bounds, x, y) < screen.width / 20 && (saysRisky(it.spokenLabel, alone = true) || idWords(it).any(RISKY_IDS::contains)) }
        val why = when {
            suggests(spot.what) -> "That sounds like it can't be taken back."
            draft != null -> "There is a message written and ready to go."
            beside != null -> "It is right beside “${beside.spokenLabel.ifBlank { LabelGuesser.guess(beside) ?: "a button" }.take(40)}”."
            // Where apps that describe nothing keep their send button.
            suggests(request) && spot.x > 600 && spot.y > 660 -> "It may be what sends it."
            else -> return null
        }
        return Verdict.Ask("Press the spot that looks like “${spot.what.take(60)}” in ${screen.appName}?", "The app doesn't say what is there. $why", draft)
    }

    /** "Slide to pay" is a button too, and so is the red space behind a swiped message. */
    private fun judgeSwipe(step: Step.Swipe, node: UiNode?, screen: ScreenSnapshot, request: String): Verdict {
        val from = step.spot
        val hit = from?.let { Place.under(Place.x(it.x, screen), Place.y(it.y, screen), screen) }
        if (hit?.owner != null) return Verdict.No("That spot is on ${hit.owner}, which is in front of ${screen.appName.ifBlank { "the app" }}.")
        val mic = Buttons.microphone(screen)
        if (mic != null && (node?.ref == mic.ref || from != null && mic.bounds.let { Place.x(from.x, screen) in it.left..it.right && Place.y(from.y, screen) in it.top..it.bottom })) return RECORDS
        val n = hit?.words ?: node
        val says = listOfNotNull(from?.what, step.to?.what, n?.spokenLabel?.takeIf { SLIDE.containsMatchIn(it) || (step.hold.not() && node?.clickable != true && it.length < 40) })
        if (screen.game && says.none(AT_STAKE::containsMatchIn)) return Verdict.Go
        return if (says.any(::suggests)) Verdict.Ask("Slide “${says.first(::suggests).take(80)}” in ${screen.appName}?", null, Conversation.draft(screen)) else Verdict.Go
    }

    private fun suggests(words: String) = words.lowercase().split(NOT_WORD).let { w -> RISKY.containsMatchIn(w.joinToString(" ")) || (w.any { it in ARROWS } && w.none { it == "back" || it == "down" || it == "up" }) }
    private fun String.isRiskless() = replace(CAMEL, "$1_$2").lowercase().split('_', '-', '.').none { it in RISKY_IDS }

    private fun judgeUrl(url: String, request: String): Verdict {
        val scheme = url.substringBefore(':', "").lowercase()
        return when (scheme) {
            "http", "https" -> judgeWeb(url, request)
            // These hand a number or a payment request to another app.
            "tel", "sms", "smsto", "mailto" -> Verdict.Ask("Open $url?")
            else -> Verdict.No("I only open web links.")
        }
    }

    /**
     * Opening a page also tells its owner everything written in the address. Hidden instructions on a
     * screen could use that to send out a private message, so a long address needs a yes.
     */
    private fun judgeWeb(url: String, request: String): Verdict {
        val uri = runCatching { URI(url) }.getOrNull()
        val host = uri?.host?.lowercase() ?: return Verdict.No("That web address doesn't look right.")
        val path = uri.rawPath.orEmpty()
        if (host in SEARCH_HOSTS && (path.length <= 1 || SEARCH_PATHS.any { path.startsWith(it) })) return Verdict.Go
        val carriesData = uri.rawQuery != null || uri.rawUserInfo != null || uri.rawFragment != null || path.length > 80 || host.split('.').any { it.length > 24 }
        val named = host.removePrefix("www.").let { h -> h in request.lowercase() || mentions(request, h.substringBefore('.')) }
        // Looking for what they asked about tells the page nothing they did not say themselves.
        val asked = request.lowercase().split(NOT_WORD).toSet()
        val added = runCatching { URLDecoder.decode(uri.rawPath.orEmpty() + " " + uri.rawQuery.orEmpty(), "UTF-8") }.getOrDefault("?").lowercase().split(NOT_WORD).filter { (it.length > 2 || it.any(Char::isDigit)) && it !in asked && it !in ADDRESS }
        val theirs = uri.rawUserInfo == null && uri.rawFragment == null && url.length < 160 && added.isEmpty()
        return if (!carriesData || named || theirs) Verdict.Go else Verdict.Ask("Open a page on $host?", "Its address carries extra information.", url)
    }

    private fun ask(n: UiNode, screen: ScreenSnapshot, request: String, draft: String?): Verdict {
        val label = n.spokenLabel.ifBlank { LabelGuesser.guess(n) ?: "" }
        val recipient = Conversation.recipient(screen)
        if (Buttons.recording(screen)?.second?.ref == n.ref) return Verdict.Ask("Send your voice note${recipient?.let { " to $it" } ?: ""}?", unsure(recipient, request))
        if (!draft.isNullOrBlank() && (isSend(n) || n.editable || Buttons.sends(n, screen))) {
            val to = recipient?.let { " to $it" } ?: " in ${screen.appName}"
            val warning = unsure(recipient, request)
            val words = draft.trim().let { if (it.length > 400) it.take(400) + "…” and more, “" + it.takeLast(60) else it }
            // A post has no recipient to name. What matters is that strangers will see it.
            if (POST.containsMatchIn(label)) return Verdict.Ask("Post “$words” in ${screen.appName}?", "Other people will be able to see this.", draft)
            return Verdict.Ask("Send “$words”$to?", warning, draft)
        }
        if (label.isBlank()) return Verdict.Ask("Press an unnamed button in ${screen.appName}?", "The app doesn't say what this button does.")
        if (isAnswerToDialog(n, screen)) {
            val about = screen.nodes.filter { it.layer == n.layer && !it.actionable && it.spokenLabel.isNotBlank() }.joinToString(" ") { it.spokenLabel }.take(200)
            return Verdict.Ask("${if (about.isBlank()) "" else "It says: $about. "}Press “$label”?")
        }
        val row = rowOf(n, screen)
        val beside = when {
            row != null -> " next to “${row.take(80)}”"
            recipient != null && CALL.containsMatchIn(label) -> " ($recipient)"
            else -> ""
        }
        // "Confirm" does not say what is being confirmed, but the page does.
        val pays = AGREES.containsMatchIn(label) && PAYS.containsMatchIn(screen.allText)
        val several = if (pays) "This page is about a payment." else if (row == null && Selector.of(n, screen).matches > 1) "There are several of these, and I can't tell which one this is." else null
        return Verdict.Ask("Press “${label.take(120)}”$beside in ${screen.appName}?", several)
    }

    private fun unsure(recipient: String?, request: String) = when {
        recipient == null -> "I can't tell who will get this."
        !mentions(request, recipient) -> "You didn't mention $recipient."
        else -> null
    }

    private fun isSend(n: UiNode) = SEND.containsMatchIn(n.spokenLabel) || "send" in idWords(n)

    private fun isConsequential(n: UiNode, screen: ScreenSnapshot): Boolean {
        if (Buttons.sends(n, screen) || Buttons.recording(screen)?.second?.ref == n.ref) return true
        val label = n.spokenLabel
        if (label.isNotBlank()) {
            val parts = label.split(" · ")
            if (parts.any { saysRisky(it, alone = parts.size == 1) } || isAnswerToDialog(n, screen)) return true
        }
        if (LabelGuesser.guess(n)?.let { RISKY.containsMatchIn(it) } == true) return true
        if (idWords(n).any { it in RISKY_IDS }) return true
        // An icon nobody named, next to a message that is written and ready to go.
        return label.isBlank() && LabelGuesser.guess(n) == null && Conversation.draft(screen) != null
    }

    /**
     * Is this wording a button that does something? A chat preview that merely contains "send" is not,
     * so within a row of several texts only a short text, or one that starts with the verb, counts.
     */
    private fun saysRisky(text: String, alone: Boolean): Boolean {
        val words = text.lowercase().split(NOT_WORD).filter { it.isNotEmpty() }
        val heads = if (alone || words.size <= 4) words.take(5) else words.take(1)
        return RISKY.containsMatchIn(heads.joinToString(" "))
    }

    /** "OK" says nothing by itself. Beside a "Cancel", it is the yes to whatever the dialog asks. */
    private fun isAnswerToDialog(n: UiNode, screen: ScreenSnapshot): Boolean {
        val label = n.spokenLabel.trim().lowercase()
        return label in YES_WORDS || (label in AGREE_WORDS && screen.nodes.any { it.clickable && it.layer == n.layer && it.spokenLabel.trim().lowercase() in REFUSE_WORDS })
    }

    private fun isSearch(n: UiNode) = SEARCH.containsMatchIn("${n.hint} ${n.description} ${n.shortId.replace('_', ' ')}")
    private fun idWords(n: UiNode) = n.shortId.replace(CAMEL, "$1_$2").lowercase().split('_', '-', '.')

    private fun mentions(request: String, name: String): Boolean {
        val asked = request.lowercase().split(NOT_WORD).toSet()
        return name.lowercase().split(NOT_WORD).any { it.length > 1 && it in asked }
    }

    companion object {
        val RECORDS = Verdict.No("Holding this records sound and sends it when I let go. Ask me for a voice note instead.")
        /** The words beside a repeated button, such as the name in a call list. Null if it is the only one. */
        internal fun rowOf(n: UiNode, screen: ScreenSnapshot): String? {
            if (Selector.of(n, screen).matches < 2) return null
            return screen.nodes.filter {
                it.ref != n.ref && !it.scrollable && it.bounds.height < screen.height / 3 && n.bounds.centerY in it.bounds.top until it.bounds.bottom &&
                    it.spokenLabel.isNotBlank() && it.spokenLabel != n.spokenLabel
            }.maxByOrNull { it.spokenLabel.length }?.spokenLabel
        }

        private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")
        private val CAMEL = Regex("([a-z])([A-Z])")

        // English plus the most common wording in Spanish, French, Portuguese, German and Italian.
        private val RISKY = Regex(
            "(^| )(send|post|publish|tweet|reply all|share|forward|pay|buy|purchase|order|checkout|check out|subscribe|donate|tip|transfer|withdraw|deposit|" +
                "book|reserve|bid|delete|remove|erase|trash|move to bin|empty bin|clear|discard|reset|uninstall|install|format|block|report|unfriend|unfollow|leave|" +
                "call|dial|video call|voice call|confirm|submit|accept|agree|approve|authori[sz]e|allow|grant|sign out|log out|logout|" +
                "deactivate|close account|turn off protection|go live|place order|start trial|" +
                "enviar|publicar|pagar|comprar|borrar|eliminar|llamar|aceptar|confirmar|envoyer|publier|payer|acheter|supprimer|appeler|" +
                "accepter|confirmer|ligar|excluir|apagar|aceitar|senden|bezahlen|kaufen|löschen|anrufen|bestätigen|invia|paga|compra|elimina|chiama|conferma)( |$)",
        )
        /** What is worth asking about in a game. */
        private val AT_STAKE = Regex("\\b(?:buy|purchase|pay|checkout|subscribe|price|offer|deal|bet|wager|stake|spin|deposit|withdraw|send|invite|share|post|gift|donate|delete|reset|confirm|install|store|shop)\\b|[$€£¥₵₦₹]", RegexOption.IGNORE_CASE)
        /** What addresses are made of, whoever they belong to. */
        private val ADDRESS = setOf("search", "query", "keyword", "keywords", "results", "result", "html", "find", "term", "text", "page", "type", "lang", "www", "com", "field", "all", "and", "for", "the")
        private val AGREES = Regex("\\b(?:confirm|submit|accept|agree|approve|authori[sz]e|continue|complete)\\b", RegexOption.IGNORE_CASE)
        private val PAYS = Regex("\\b(?:payment|checkout|order summary|total to pay|amount due|card number|pay with|transfer)\\b", RegexOption.IGNORE_CASE)
        /** What people call a send button that is only a picture. */
        private val ARROWS = setOf("arrow", "plane", "tick", "checkmark")
        private val SHARE = Regex("(?:share|forward)(?: (?:video|post|photo|link|this))?(?:[ ,.]+[\\d.,]+ ?[km]?(?: shares?)?)?", RegexOption.IGNORE_CASE)
        /** On the last page before posting, "share" is what posts it. */
        private val POSTING = Regex("\\b(?:your story|close friends|audience|caption|new post|new reel|also share|add to story|tag people|who can see|locations?|access|permissions?|recipients?|selected|password)\\b", RegexOption.IGNORE_CASE)
        private val SLIDE = Regex("\\b(?:slide|swipe)\\b", RegexOption.IGNORE_CASE)
        private val SEND = Regex("(^|\\W)(send|post|reply|submit|enviar|envoyer|senden|invia)(\\W|$)", RegexOption.IGNORE_CASE)
        private val POST = Regex("^(post|publish|tweet|publicar|publier)( now)?$", RegexOption.IGNORE_CASE)
        private val CALL = Regex("(^|\\W)(call|dial|llamar|appeler|ligar|anrufen|chiama)(\\W|$)", RegexOption.IGNORE_CASE)
        private val RISKY_IDS = setOf("send", "pay", "buy", "purchase", "checkout", "order", "delete", "submit", "post", "publish", "call", "confirm", "transfer", "uninstall", "trash", "remove", "discard", "erase", "block", "logout", "signout")
        private val YES_WORDS = setOf("yes", "sí", "oui", "ja", "sim")
        private val AGREE_WORDS = setOf("ok", "okay", "continue", "proceed", "done", "aceptar", "continuar", "continuer", "weiter")
        private val REFUSE_WORDS = setOf("cancel", "no", "not now", "no thanks", "later", "go back", "cancelar", "annuler", "abbrechen", "nein", "non", "annulla")
        private val SEARCH_HOSTS = setOf("google.com", "www.google.com", "maps.google.com", "youtube.com", "www.youtube.com", "m.youtube.com", "www.bing.com", "duckduckgo.com", "en.wikipedia.org")
        private val SEARCH_PATHS = listOf("/search", "/maps", "/results", "/watch", "/wiki/", "/shorts/")
        private val SEARCH = Regex("\\b(search|find|query|url|address bar|buscar|rechercher|suche|pesquisar|cerca)\\b", RegexOption.IGNORE_CASE)
    }
}
