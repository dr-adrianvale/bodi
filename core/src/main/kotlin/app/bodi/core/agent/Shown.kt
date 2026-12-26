package app.bodi.core.agent

import app.bodi.core.action.DoneStep
import app.bodi.core.action.Step
import app.bodi.core.action.Target
import app.bodi.core.safety.PrivateApps
import app.bodi.core.safety.Redactor
import app.bodi.core.safety.Untrusted
import app.bodi.core.screen.ScreenSnapshot
import app.bodi.core.screen.ScreenWriter

/** How screens and steps are put to a model, and to the user. */
internal object Shown {
    fun hidden(s: ScreenSnapshot, privateApps: PrivateApps) = privateApps.isPrivate(s) || Redactor.showsSecret(s)

    fun of(s: ScreenSnapshot, privateApps: PrivateApps, writer: ScreenWriter) = "<screen>\n" + when {
        privateApps.isPrivate(s) -> "${s.appName} is a private app. Its contents are hidden from you and you cannot operate it. The user must do this part."
        // The tag is what separates strangers' words from the user's, so nothing on screen may forge it.
        else -> Untrusted.fence(writer.write(s))
    } + "\n</screen>"

    fun summary(d: DoneStep): String {
        // Whatever needed a yes has got one by now, and that is worth knowing before doing it again.
        val on = d.selector?.label?.take(40)?.ifBlank { null }?.let { " “$it”" }.orEmpty() + if (d.gated) " after the user said yes" else ""
        return when (val s = d.step) {
            is Step.Tap -> "pressed$on"
            is Step.LongPress -> "held$on"
            is Step.Type -> "typed “${s.text.take(80)}”" + if (s.submit) " and submitted" else ""
            is Step.Scroll -> "scrolled ${s.direction.name.lowercase()}"
            is Step.Press -> "went ${s.key.name.lowercase()}"
            is Step.OpenApp -> "opened ${s.name}"
            is Step.OpenUrl -> "opened ${s.url.take(80)}"
            is Step.Wait -> "waited"
            is Step.WaitFor -> "waited until “${s.words.take(40)}” ${if (s.gone) "was gone" else "appeared"}"
        }
    }

    fun status(steps: List<Step>) = when (val s = steps.first()) {
        is Step.OpenApp -> "Opening ${s.name}"
        is Step.OpenUrl -> "Opening a page"
        is Step.WaitFor -> "Waiting for it to finish"
        is Step.Type -> "Typing"
        is Step.Scroll -> "Looking further"
        is Step.Tap -> (s.target as? Target.Words)?.let { "Pressing ${it.words}" } ?: "Working"
        else -> "Working"
    }
}
