package app.bodi.core.agent

import app.bodi.core.action.Approver
import app.bodi.core.action.DoneStep
import app.bodi.core.action.Phone
import app.bodi.core.action.Step
import app.bodi.core.action.StepRunner
import app.bodi.core.action.SystemKey
import app.bodi.core.action.Target
import app.bodi.core.safety.RiskGate
import kotlinx.serialization.Serializable

/** A task that worked before, kept as steps. `{0}`, `{1}` stand for the parts that change. */
@Serializable
data class Route(val pattern: String, val steps: List<Step>, val endPackage: String, val spoken: String)

/**
 * Muscle memory. The first time Bodi does something the model works it out; after that the same
 * request, even with a different name or search, replays with no model and no network.
 *
 * Replays go through the same safety gate and the same "is this really the right button" checks.
 * Any mismatch hands the task back to the model from wherever it got to.
 */
class Routes(initial: List<Route> = emptyList(), private val onChange: (List<Route>) -> Unit = {}) {
    private var routes = initial
    private var lastUsed: Route? = null

    @Synchronized fun all() = routes

    @Synchronized
    fun learn(request: String, outcome: Outcome, endPackage: String): Route? {
        if (outcome.ending != Ending.DONE || outcome.steered) return null
        val steps = outcome.steps.filterNot { it.step is Step.Wait }
        if (steps.size !in 2..15) return null
        // Must begin somewhere reachable from anywhere.
        val first = steps.first().step
        if (first !is Step.OpenApp && first !is Step.OpenUrl && !(first is Step.Press && first.key == SystemKey.HOME)) return null

        val goal = normalise(request)
        // What was typed is what varies between one request and the next.
        val slots = steps.mapNotNull { (it.step as? Step.Type)?.text?.trim() }.filter { it.length > 1 && occursOnce(goal, it) }.distinct()
            .sortedBy { goal.indexOf(it, ignoreCase = true) }
        if (overlapping(goal, slots)) return null
        fun template(s: String) = slots.foldIndexed(s) { i, acc, v -> acc.replace(v, "{$i}", ignoreCase = true) }

        val kept = steps.map { portable(it, goal, slots, ::template) ?: return null }
        val route = Route(template(goal), kept, endPackage, template(outcome.spoken))
        routes = (listOf(route) + routes.filterNot { it.pattern == route.pattern }).take(MAX)
        lastUsed = route
        onChange(routes)
        return route
    }

    @Synchronized
    fun match(request: String): Pair<Route, List<String>>? {
        val goal = normalise(request)
        for (r in routes) {
            val m = regex(r.pattern).matchEntire(goal) ?: continue
            lastUsed = r
            return r to m.groupValues.drop(1)
        }
        return null
    }

    /** "That's not what I wanted": a route that did the wrong thing is never repeated. */
    @Synchronized
    fun forgetLast(): Boolean {
        val r = lastUsed ?: return false
        routes = routes.filterNot { it.pattern == r.pattern }
        lastUsed = null
        onChange(routes)
        return true
    }

    class Replay(val finished: Boolean, val done: List<DoneStep>, val spoken: String, val declined: Boolean)

    suspend fun replay(route: Route, values: List<String>, request: String, phone: Phone, gate: RiskGate, approver: Approver): Replay {
        val steps = route.steps.map { fill(it, values) }
        val result = StepRunner(phone, gate, approver).run(steps, phone.screen(), request)
        val finished = result.stopped == null && result.screen.packageName == route.endPackage
        return Replay(finished, result.done, fill(route.spoken, values), result.declined)
    }

    private fun portable(d: DoneStep, goal: String, slots: List<String>, template: (String) -> String): Step? {
        fun target(): Target? {
            val s = d.selector ?: return null
            val name = s.label.substringBefore(" · ").trim()
            slots.indexOfFirst { it.equals(name, true) }.let { if (it >= 0) return Target.Words("{$it}") }
            // A row naming something in the request ("Ada · see you soon · 10:32"): find it by that name.
            if (name.length > 1 && occursOnce(goal, name)) return Target.Words(name)
            // Any other multi-part row is live content and will read differently tomorrow.
            return if (" · " in s.label || s.label.length > 60) null else Target.Known(s)
        }
        return when (val step = d.step) {
            is Step.Tap -> target()?.let { Step.Tap(it) }
            is Step.LongPress -> target()?.let { Step.LongPress(it) }
            is Step.Type -> {
                // Typed text the request did not contain was the model's own idea and may not fit next time.
                if (slots.none { it.equals(step.text.trim(), true) }) null
                else Step.Type(target() ?: return null, template(step.text.trim()), step.submit)
            }
            is Step.Scroll -> Step.Scroll(step.direction)
            else -> step
        }
    }

    private fun fill(step: Step, v: List<String>): Step = when (step) {
        is Step.Tap -> Step.Tap(fill(step.target, v))
        is Step.LongPress -> Step.LongPress(fill(step.target, v))
        is Step.Type -> step.copy(target = step.target?.let { fill(it, v) }, text = fill(step.text, v))
        else -> step
    }

    private fun fill(t: Target, v: List<String>) = if (t is Target.Words) Target.Words(fill(t.words, v)) else t
    private fun fill(s: String, v: List<String>) = SLOT.replace(s) { v.getOrElse(it.groupValues[1].toInt()) { "" }.replace("$", "$") }

    private fun regex(pattern: String): Regex {
        val out = StringBuilder()
        var at = 0
        for (m in SLOT.findAll(pattern)) {
            out.append(Regex.escape(pattern.substring(at, m.range.first))).append("(.{1,300}?)")
            at = m.range.last + 1
        }
        return Regex(out.append(Regex.escape(pattern.substring(at))).toString(), RegexOption.IGNORE_CASE)
    }

    private fun occursOnce(goal: String, v: String) = Regex("(?<!\\w)" + Regex.escape(v) + "(?!\\w)", RegexOption.IGNORE_CASE).findAll(goal).count() == 1
    private fun overlapping(goal: String, slots: List<String>): Boolean {
        val ranges = slots.map { s -> goal.indexOf(s, ignoreCase = true).let { it until it + s.length } }
        return ranges.zipWithNext().any { (a, b) -> a.last >= b.first }
    }

    companion object {
        private const val MAX = 100
        private val SLOT = Regex("\\{(\\d)}")
        fun normalise(s: String) = s.trim().trimEnd('.', '!', '?').replace(Regex("\\s+"), " ").replace(Regex("^(please|hey bodi|bodi|can you|could you)[, ]+", RegexOption.IGNORE_CASE), "")
            .replace(Regex("[{}]"), "")
    }
}
