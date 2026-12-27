package app.bodi.core.agent

import app.bodi.core.action.DoneStep
import app.bodi.core.action.Move
import app.bodi.core.action.Step
import app.bodi.core.action.Target
import app.bodi.core.action.spot
import app.bodi.core.safety.PrivateApps
import app.bodi.core.safety.Redactor
import app.bodi.core.safety.Untrusted
import app.bodi.core.screen.Changes
import app.bodi.core.screen.ScreenSnapshot
import app.bodi.core.screen.ScreenWriter

/** How screens and steps are put to a model, and to the user. */
internal object Shown {
    fun hidden(s: ScreenSnapshot, privateApps: PrivateApps) = privateApps.isPrivate(s) || privateApps.isBeside(s) || Redactor.showsSecret(s)

    fun of(s: ScreenSnapshot, privateApps: PrivateApps, writer: ScreenWriter) = "<screen>\n" + when {
        privateApps.isPrivate(s) -> "${s.appName} is a private app. Its contents are hidden from you and you cannot operate it. The user must do this part."
        // The tag is what separates strangers' words from the user's, so nothing on screen may forge it.
        else -> Untrusted.fence(writer.write(s))
    } + "\n</screen>" + if (s.nodes.isNotEmpty() && ScreenWriter.isOpaque(s) && !privateApps.isPrivate(s)) "\nThe app describes little of what it shows. Use look to see it, then press by x and y." else ""

    fun summary(d: DoneStep): String {
        // Whatever needed a yes has got one by now, and that is worth knowing before doing it again.
        val on = d.selector?.label?.take(40)?.ifBlank { null }?.let { " “$it”" }.orEmpty() + if (d.gated) " after the user said yes" else ""
        return when (val s = d.step) {
            is Step.Tap -> "pressed${on.ifEmpty { spot(s.target) }}"
            is Step.LongPress -> "held${on.ifEmpty { spot(s.target) }}"
            is Step.DoubleTap -> "double tapped${on.ifEmpty { spot(s.target) }}"
            is Step.Swipe -> (if (s.hold) "dragged" else "swiped") + on.ifEmpty { spot(s.target) }
            is Step.Type -> "typed “${s.text.take(80)}”" + if (s.submit) " and submitted" else ""
            is Step.Scroll -> "scrolled ${s.direction.name.lowercase()}"
            is Step.Press -> "went ${s.key.name.lowercase()}"
            is Step.OpenApp -> "opened ${s.name}"
            is Step.OpenUrl -> "opened ${s.url.take(80)}"
            is Step.Wait -> "waited"
            is Step.WaitChange -> "watched for a change"
            is Step.WaitFor -> "waited until “${s.words.take(40)}” ${if (s.gone) "was gone" else "appeared"}"
        }
    }

    private fun spot(t: Target) = (t as? Target.Spot)?.let { " the spot at ${it.x}, ${it.y}, taken to be “${it.what.take(40)}”" }.orEmpty()

    /** What each step did, so that a press that landed wrong or did nothing is not taken for one that worked. */
    fun changes(moves: List<Move>, privateApps: PrivateApps): String {
        val lines = moves.mapNotNull { m ->
            if (listOf(m.before, m.after).any { privateApps.isPrivate(it) || Redactor.showsSecret(it) }) return@mapNotNull null
            val landed = if (m.step.spot != null) m.on?.let { n -> "landed on " + (n.spokenLabel.take(40).ifEmpty { null }?.let { "“$it”" } ?: "something without a name") } ?: "landed on nothing the app describes" else null
            val news = Changes.tell(m.before, m.after)
            listOfNotNull(landed, news, "by a real touch, as pressing it by name did nothing".takeIf { m.retried }).joinToString("; ").ifEmpty { null }?.let { "${m.number}: ${Redactor.redact(it)}" }
        }
        return if (lines.isEmpty()) "" else "What each step did:\n<screen>\n${Untrusted.fence(lines.joinToString("\n"))}\n</screen>\n"
    }

    /** Pressing by place, or an app that describes nothing: only a picture shows what came of it. */
    fun wantsPicture(steps: List<Step>, s: ScreenSnapshot) = steps.any { it is Step.WaitChange || it.spot?.square == true } || (ScreenWriter.isOpaque(s) || s.game) && steps.any { it.spot != null || it is Step.OpenApp }

    const val MARKED = "Numbers drawn on it are refs. For anything without a number, give x and y from 0 to 1000: x goes right from the left edge, y goes down from the top, and the thin lines are 100 apart."

    fun status(steps: List<Step>) = when (val s = steps.first()) {
        is Step.OpenApp -> "Opening ${s.name}"
        is Step.OpenUrl -> "Opening a page"
        is Step.WaitFor -> "Waiting for it to finish"
        is Step.WaitChange -> "Watching"
        is Step.Type -> "Typing"
        is Step.Scroll -> "Looking further"
        is Step.Tap -> (s.target as? Target.Words)?.let { "Pressing ${it.words}" } ?: "Working"
        else -> "Working"
    }
}
