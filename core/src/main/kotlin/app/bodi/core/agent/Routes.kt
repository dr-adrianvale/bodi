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
data class Route(val pattern: String, val steps: List<Step>, val endPackage: String)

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
        if (outcome.ending != Ending.DONE || !outcome.repeatable || FAILED.containsMatchIn(outcome.spoken)) return null
        val steps = outcome.steps.filterNot { it.step is Step.Wait }
        // How long something took to download says nothing about next time.
        if (steps.size !in 2..15 || steps.any { it.step is Step.WaitFor }) return null
        // Must begin somewhere reachable from anywhere.
        val first = steps.first().step
        if (first !is Step.OpenApp && first !is Step.OpenUrl && !(first is Step.Press && first.key == SystemKey.HOME)) return null

        val goal = normalise(request)
        // The answer to a question changes, so it has to be worked out again each time.
        if (QUESTION.containsMatchIn(goal)) return null
        // What was typed is what varies between one request and the next.
        val slots = steps.mapNotNull { (it.step as? Step.Type)?.text?.trim() }.filter { it.length > 1 && occursOnce(goal, it) }.distinct()
            .sortedBy { whole(it).find(goal)!!.range.first }
        if (overlapping(goal, slots)) return null
        fun template(s: String) = slots.foldIndexed(s) { i, acc, v -> whole(v).replace(acc) { "{$i}" } }

        val kept = steps.map { portable(it, goal, slots, ::template) ?: return null }
        val route = Route(template(goal), kept, endPackage)
        if (slots.isNotEmpty() && !isSpecific(route)) return null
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
            // "Jazz and then text Ada" is more than a search for jazz.
            if (m.groupValues.drop(1).any { SECOND_TASK.containsMatchIn(it) }) continue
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

    class Replay(val finished: Boolean, val done: List<DoneStep>, val declined: Boolean)

    suspend fun replay(route: Route, values: List<String>, request: String, phone: Phone, gate: RiskGate, approver: Approver): Replay {
        val steps = route.steps.map { fill(it, values) }
        val result = StepRunner(phone, gate, approver = approver).run(steps, phone.screen(), request)
        val finished = result.stopped == null && result.screen.packageName == route.endPackage
        return Replay(finished, result.done, result.declined)
    }

    private fun portable(d: DoneStep, goal: String, slots: List<String>, template: (String) -> String): Step? {
        fun target(): Target? {
            val s = d.selector ?: return null
            val name = s.label.substringBefore(" · ").trim()
            slots.indexOfFirst { it.equals(name, true) }.let { if (it >= 0) return Target.Words("{$it}") }
            // A row naming something in the request ("Ada · see you soon · 10:32"): find it by that name.
            if (name.length > 1 && occursOnce(goal, name)) return Target.Words(name)
            // Any other multi-part row is live content and will read differently tomorrow.
            // So is "the third of five identical buttons".
            return if (" · " in s.label || s.label.length > 60 || s.matches > 1) null else Target.Known(s)
        }
        return when (val step = d.step) {
            is Step.Tap -> target()?.let { Step.Tap(it) }
            is Step.LongPress -> target()?.let { step.copy(target = it) }
            is Step.DoubleTap -> target()?.let { Step.DoubleTap(it) }
            // A place in one picture means nothing on another day.
            is Step.Swipe -> null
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
        is Step.LongPress -> step.copy(target = fill(step.target, v))
        is Step.DoubleTap -> Step.DoubleTap(fill(step.target, v))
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

    /** "Find {0}" fits almost anything, so a pattern must name its app or have enough words of its own. */
    private fun isSpecific(r: Route): Boolean {
        val words = SLOT.replace(r.pattern, " ").lowercase().split(Regex("\\W+")).filter { it.isNotEmpty() }
        val app = (r.steps.first() as? Step.OpenApp)?.name?.lowercase()?.split(Regex("\\W+")).orEmpty()
        return words.any { it in app } || words.count { it !in COMMON } >= 2
    }

    private fun whole(v: String) = Regex("(?<!\\w)" + Regex.escape(v) + "(?!\\w)", RegexOption.IGNORE_CASE)
    private fun occursOnce(goal: String, v: String) = whole(v).findAll(goal).count() == 1
    private fun overlapping(goal: String, slots: List<String>): Boolean {
        val ranges = slots.map { s -> whole(s).find(goal)!!.range }
        return ranges.zipWithNext().any { (a, b) -> a.last >= b.first }
    }

    companion object {
        private const val MAX = 100
        private val SLOT = Regex("\\{(\\d)\\}")
        private val QUESTION = Regex("^(?:what|how|who|whose|when|where|why|which|is|are|am|do|does|did|has|have|any|tell me|read|check|count|compare|explain|summari[sz]e|find out|look up)\\b", RegexOption.IGNORE_CASE)
        private val FAILED = Regex("\\?|\\b(?:sorry|unable|unfortunately|no results?|not (?:find|found|able|available)|(?:could|can|did|does|is|was|were)n['’]?t|cannot)\\b", RegexOption.IGNORE_CASE)
        private val SECOND_TASK = Regex("\\b(?:and|then)\\b", RegexOption.IGNORE_CASE)
        private val COMMON = setOf(
            "a", "an", "the", "for", "to", "in", "on", "at", "of", "up", "with", "and", "my", "me", "some", "is", "it", "from", "about", "please",
            "find", "search", "look", "get", "show", "open", "go", "play", "send", "message", "want", "i",
        )
        fun normalise(s: String) = s.trim().trimEnd('.', '!', '?').replace(Regex("\\s+"), " ").replace(Regex("^(please|hey bodi|bodi|can you|could you)[, ]+", RegexOption.IGNORE_CASE), "")
            .replace(Regex("[{}]"), "")
    }
}
