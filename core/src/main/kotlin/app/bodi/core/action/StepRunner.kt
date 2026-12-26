package app.bodi.core.action

import app.bodi.core.safety.RiskGate
import app.bodi.core.safety.Verdict
import app.bodi.core.screen.ScreenSnapshot
import app.bodi.core.screen.Selector
import app.bodi.core.screen.TextFinder
import app.bodi.core.screen.UiNode
import kotlinx.coroutines.delay

/** Asks the person. Returns true only for a clear yes. */
fun interface Approver {
    suspend fun approve(question: String, warning: String?): Boolean
}

/** What was actually done, in a form that can be replayed on a later day. */
data class DoneStep(val step: Step, val selector: Selector?, val gated: Boolean)

class BatchResult(
    val done: List<DoneStep>,
    val screen: ScreenSnapshot,
    /** Null when every step ran. Otherwise why it stopped, in words for the model. */
    val stopped: String?,
    val declined: Boolean = false,
)

/**
 * Runs several steps from one model reply, checking the real screen before each.
 *
 * One reply that does four things saves three network round trips, which is most of the time a
 * task takes. It is only safe because nothing is assumed: each element is found again on the
 * current screen, and at the first surprise the run stops and the model gets a fresh look.
 */
class StepRunner(
    private val phone: Phone,
    private val gate: RiskGate,
    /** Looked at before every step. Anything but null, such as the user speaking, stops the run and says why. */
    private val interrupted: () -> String? = { null },
    private val approver: Approver,
) {

    suspend fun run(steps: List<Step>, origin: ScreenSnapshot, userRequest: String): BatchResult {
        val done = ArrayList<DoneStep>()
        var now = origin
        fun stop(why: String, declined: Boolean = false) = BatchResult(done, now, why, declined)

        for ((i, step) in steps.withIndex()) {
            val n = i + 1
            interrupted()?.let { return stop("step $n was not done: $it") }
            var node: UiNode? = null
            val target = targetOf(step)
            if (target != null || step is Step.Type) {
                node = locate(target, origin, now)
                // It may still be sliding in. One short second look, then give up.
                if (node == null) {
                    now = phone.settle(now, 1200)
                    node = locate(target, origin, now)
                }
                if (node == null) return stop("step $n: ${describe(target)} is not on this screen (or matches several things)")
                if (!node.enabled) return stop("step $n: ${describe(target)} is disabled")
            }

            var gated = false
            when (val v = gate.judge(step, node, now, userRequest)) {
                is Verdict.No -> return stop("step $n refused: ${v.reason}")
                is Verdict.Ask -> {
                    gated = true
                    val asked = now
                    if (!approver.approve(v.question, v.warning)) return stop("step $n: the user said no. Do not try it another way.", declined = true)
                    // Seconds may have passed. What was approved must still be what is there.
                    now = phone.screen()
                    if (node != null) {
                        val button = node
                        val which = Selector.of(button, asked)
                        node = which.find(now) ?: return stop("step $n: the screen changed while waiting for approval")
                        // One of several identical buttons with nothing beside it to tell them apart.
                        if (which.matches > 1 && RiskGate.rowOf(button, asked) == null && now.allText != asked.allText) return stop("step $n: the list changed while waiting for approval")
                    }
                    if (gate.judge(step, node, now, userRequest) != v) return stop("step $n: what was approved changed while waiting, so nothing was pressed")
                }
                Verdict.Go -> Unit
            }

            if (gated) interrupted()?.let { return stop("step $n was not done: $it") }

            if (step is Step.WaitFor) {
                val problem = waitFor(step, now)
                now = phone.screen()
                if (problem != null) return stop("step $n: $problem")
                done += DoneStep(step, null, false)
                continue
            }

            val selector = node?.let { Selector.of(it, now) }
            val before = now
            if (!perform(step, node, before)) {
                now = phone.screen()
                return stop("step $n: ${name(step)} did not work")
            }
            done += DoneStep(step, selector, gated)
            now = when (step) {
                is Step.Wait -> phone.screen()
                is Step.OpenApp -> opened(step.name, before)
                else -> phone.settle(before)
            }
        }
        return BatchResult(done, now, null)
    }

    /**
     * An app starting cold first leaves the old screen up, then shows an empty one. Sending either to the
     * model wastes a whole trip, so this waits a moment for something to read.
     */
    private suspend fun opened(name: String, before: ScreenSnapshot): ScreenSnapshot {
        var s = phone.settle(before)
        val wasOpen = before.appName.contains(name, true)
        var waited = 0L
        while (waited < APP_OPENS_MS && ((!wasOpen && s.packageName == before.packageName) || s.allText.isBlank())) { delay(100); waited += 100; s = phone.screen() }
        // What appears first is often only half of it.
        return if (waited == 0L) s else phone.settle(s, 600)
    }

    /** Null once it has happened, or else why it stopped waiting. */
    private suspend fun waitFor(step: Step.WaitFor, from: ScreenSnapshot): String? {
        var waited = 0L
        var absent = 0
        while (true) {
            interrupted()?.let { return "stopped waiting, because $it" }
            val s = phone.screen()
            if (step.gone && s.packageName != from.packageName) return "stopped waiting, because another app came to the front"
            absent = if (s.allText.contains(step.words, true)) 0 else absent + 1
            // Progress text can blink as it changes, so one look without it proves nothing.
            if (if (step.gone) absent >= 2 else absent == 0) return null
            if (waited >= step.millis) return "“${step.words}” ${if (step.gone) "is still there" else "has not appeared"} after ${waited / 1000} seconds"
            val pause = if (waited < 10_000) 300L else 1000L
            delay(pause); waited += pause
        }
    }

    private fun locate(target: Target?, origin: ScreenSnapshot, now: ScreenSnapshot): UiNode? = when (target) {
        null -> now.nodes.filter { it.editable && it.enabled }.let { f -> f.firstOrNull { it.focused } ?: f.singleOrNull() }
        is Target.Words -> TextFinder.find(now, target.words)
        is Target.Known -> target.selector.find(now)
        is Target.Id -> now.nodes.filter { it.viewId == target.viewId && it.enabled }.singleOrNull()
        is Target.Ref -> origin.node(target.ref)?.let { if (now === origin) it else Selector.of(it, origin).find(now) }
    }

    private suspend fun perform(step: Step, node: UiNode?, on: ScreenSnapshot): Boolean = when (step) {
        is Step.Tap -> phone.tap(node!!, on)
        is Step.LongPress -> phone.longPress(node!!, on)
        is Step.Type -> phone.type(node!!, on, step.text) && (!step.submit || submit(node, on, step.text))
        is Step.Scroll -> phone.scroll(node, on, step.direction)
        is Step.Press -> phone.press(step.key)
        is Step.OpenApp -> phone.openApp(step.name)
        is Step.OpenUrl -> phone.openUrl(step.url)
        is Step.WaitFor -> error("handled by run")
        is Step.Wait -> { delay(step.millis.coerceIn(0, 5000)); true }
    }

    /** Submits only once the words really are in the box, so a half-typed message never goes out. */
    private suspend fun submit(node: UiNode, on: ScreenSnapshot, text: String): Boolean {
        val typed = phone.settle(on, 600)
        val field = Selector.of(node, on).find(typed) ?: return false
        return field.text.trim() == text.trim() && phone.submit(field, typed)
    }

    private fun targetOf(step: Step): Target? = when (step) {
        is Step.Tap -> step.target
        is Step.LongPress -> step.target
        is Step.Type -> step.target
        is Step.Scroll -> step.target
        else -> null
    }

    private fun describe(t: Target?) = when (t) {
        null -> "a text box"
        is Target.Ref -> "[${t.ref}]"
        is Target.Words -> "“${t.words}”"
        is Target.Known -> "“${t.selector.label.ifBlank { t.selector.viewId.substringAfterLast('/') }}”"
        is Target.Id -> "“${t.viewId.substringAfterLast('/')}”"
    }

    private fun name(step: Step) = when (step) {
        is Step.OpenApp -> "opening ${step.name} (is it installed?)"
        else -> step::class.simpleName!!.lowercase()
    }

    private companion object { const val APP_OPENS_MS = 4_000L }
}
