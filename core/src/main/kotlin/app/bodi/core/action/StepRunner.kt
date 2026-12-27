package app.bodi.core.action

import app.bodi.core.safety.RiskGate
import app.bodi.core.safety.Verdict
import app.bodi.core.screen.Again
import app.bodi.core.screen.Changes
import app.bodi.core.screen.Emoji
import app.bodi.core.screen.LabelGuesser
import app.bodi.core.screen.Place
import app.bodi.core.screen.ScreenSnapshot
import app.bodi.core.screen.ScreenWriter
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

/** One step and the screens on either side of it. */
class Move(val number: Int, val step: Step, /** What it was done to, or what lay under the spot. */ val on: UiNode?, val before: ScreenSnapshot, val after: ScreenSnapshot, val retried: Boolean, val ms: Long)

class BatchResult(
    val done: List<DoneStep>,
    val screen: ScreenSnapshot,
    /** Null when every step ran. Otherwise why it stopped, in words for the model. */
    val stopped: String?,
    val declined: Boolean = false,
    val moves: List<Move> = emptyList(),
) {
    /** The last step stayed on its page and the page is finished, so there is nothing more to wait for. */
    val steady get() = moves.lastOrNull()?.let { it.step !is Step.OpenApp && it.step !is Step.OpenUrl && it.after === screen && screen.nodes.size >= BARE && Changes.samePage(it.before, it.after) } == true

    private companion object { const val BARE = 5 }
}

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

    /** Numbers in [steps] are from [origin], the screen they were chosen on. [start] is how the phone looks now. */
    suspend fun run(steps: List<Step>, origin: ScreenSnapshot, userRequest: String, start: ScreenSnapshot = origin): BatchResult {
        val done = ArrayList<DoneStep>()
        val moves = ArrayList<Move>()
        var now = start
        // The next thing was seen before the page had finished arriving.
        var hurried = false
        fun stop(why: String, declined: Boolean = false) = BatchResult(done, now, why, declined, moves)

        for ((i, step) in steps.withIndex()) {
            val n = i + 1
            interrupted()?.let { return stop("step $n was not done: $it") }
            val began = clock()
            var node: UiNode? = null
            val target = step.target
            val spot = step.spot
            if (spot != null) {
                // Places come from a picture, and are only good for as long as the screen looks like it.
                if (i > 0 && ScreenWriter.isOpaque(now) && !spot.square && !now.game) return stop("step $n was not done: the screen may have changed since the picture, so look again first")
                now = phone.screen()
                if (!looksLike(origin, now) && !stillThere(spot, origin, now)) return stop("step $n was not done: the screen has changed since the picture, so look again first")
                node = under(spot, now)
                if (step is Step.Type && node?.editable != true) return stop("step $n: there is no text box at that spot")
            } else if (target != null || step is Step.Type) {
                node = locate(target, origin, now)
                // It may still be sliding in. One short second look, then give up.
                if (node == null) {
                    now = phone.settle(now, 1200)
                    node = locate(target, origin, now)
                }
                if (node == null) return stop("step $n: ${describe(target)} ${if (target is Target.Words) TextFinder.why(now, target.words) else if (target == null) "can't be told apart here, so use ref" else "is not on this screen any more"}")
                if (step is Step.Tap || step is Step.LongPress) node = holder(node, step, now)
                if (!node.enabled) return stop("step $n: ${describe(target)} is disabled")
            }

            var gated = false
            var verdict = gate.judge(step, node, now, userRequest)
            if (hurried && verdict is Verdict.Ask) {
                // What is asked about must be the finished page.
                delay(FINISH_MS)
                now = phone.screen()
                node = locate(target, origin, now)?.let { if (step is Step.Tap || step is Step.LongPress) holder(it, step, now) else it } ?: return stop("step $n: ${describe(target)} is not on this screen any more")
                verdict = gate.judge(step, node, now, userRequest)
            }
            hurried = false
            when (val v = verdict) {
                is Verdict.No -> return stop("step $n refused: ${v.reason}")
                is Verdict.Ask -> {
                    gated = true
                    val asked = now
                    if (!approver.approve(v.question, v.warning)) return stop("step $n: the user said no. Do not try it another way.", declined = true)
                    // Seconds may have passed. What was approved must still be what is there.
                    now = phone.screen()
                    if (spot != null) {
                        if (!looksLike(asked, now)) return stop("step $n: the screen changed while waiting for approval")
                        node = under(spot, now)
                    } else if (node != null) {
                        val button = node
                        val which = Selector.of(button, asked)
                        node = which.find(now) ?: return stop("step $n: the screen changed while waiting for approval")
                        // One of several identical buttons with nothing beside it to tell them apart.
                        if (which.matches > 1 && RiskGate.rowOf(button, asked) == null && (now.allText != asked.allText || !Again.stayed(button, node))) return stop("step $n: the list changed while waiting for approval")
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

            if (step is Step.WaitChange) {
                val problem = watch(step)
                now = phone.screen()
                if (problem != null) return stop("step $n: $problem")
                done += DoneStep(step, null, false)
                continue
            }

            var before = now
            if (!perform(step, node, before)) {
                now = phone.screen()
                // Lists are redrawn all the time, and the row that was there a moment ago is now another object.
                val again = node?.takeIf { !gated && spot == null && !(step is Step.Type && step.submit) }?.let { Again.find(it, before, now) }
                if (again == null || !again.enabled || gate.judge(step, again, now, userRequest) != Verdict.Go || !perform(step, again, now)) return stop("step $n: ${name(step)} did not work")
                node = again; before = now
            }
            val next = steps.getOrNull(i + 1)
            now = when (step) {
                is Step.Wait -> phone.screen()
                is Step.OpenApp -> opened(step.name, before)
                else -> ahead(next, before)?.also { hurried = true } ?: phone.settle(before)
            }
            // Some apps say yes to a press and do nothing with it. A finger on the glass is harder to ignore.
            var retried = false
            if (!gated && spot == null && node != null && isDead(step, node, before, now)) Place.spotOn(node, now)?.let { (x, y) ->
                if (interrupted() == null && phone.touch(Touch(x, y, ms = if (step is Step.LongPress) Touch.HOLD else Touch.TAP), now)) { retried = true; now = phone.settle(now) }
            }
            // A spot has no name to find it by another day.
            done += DoneStep(step, if (spot == null) node?.let { Selector.of(it, before) } else null, gated)
            moves += Move(n, step, node, before, now, retried, clock() - began)
        }
        return BatchResult(done, now, null, moves = moves)
    }

    /**
     * When the next step names something that was not there before, that thing standing still is all the
     * arriving there needs to be. Null if it takes too long to be worth guessing.
     */
    private suspend fun ahead(next: Step?, before: ScreenSnapshot): ScreenSnapshot? {
        val words = (next?.target as? Target.Words)?.words ?: return null
        if (TextFinder.why(before, words) != TextFinder.ABSENT) return null
        var was: UiNode? = null
        var waited = 0L
        while (waited < AHEAD_MS) {
            delay(PEEK_MS); waited += PEEK_MS
            val s = phone.screen()
            val found = TextFinder.find(s, words)
            if (found != null && found.bounds == was?.bounds) return s
            was = found
        }
        return null
    }

    /** Pressed, and not one thing is different. Left alone if a second press could undo or repeat the first. */
    private fun isDead(step: Step, n: UiNode, before: ScreenSnapshot, now: ScreenSnapshot): Boolean {
        if (!(step is Step.Tap && n.clickable || step is Step.LongPress && n.longClickable && step.millis == 0L) || n.editable) return false
        val name = n.spokenLabel.ifEmpty { LabelGuesser.guess(n) ?: return false }
        return Changes.none(before, now) && !REPEATS.containsMatchIn(name) && Emoji.of(name) == null && gate.judge(step, n, now, "") == Verdict.Go
    }

    /** A picture or some words in a row are pressed by pressing the row, if the row can be. */
    private fun holder(n: UiNode, step: Step, s: ScreenSnapshot): UiNode {
        if (n.actionable) return n
        val row = Place.under(n.bounds.centerX, n.bounds.centerY, s).node ?: return n
        val takes = if (step is Step.LongPress) row.longClickable else row.clickable
        return if (takes && row.layer == n.layer && Place.holds(row.bounds, n.bounds)) row else n
    }

    private fun under(spot: Target.Spot, s: ScreenSnapshot) = Place.under(Place.x(spot.x, s), Place.y(spot.y, s), s).node
    /**
     * Something else on the page moved or arrived, but the very same named thing is still at that spot. Nearly all of the page
     * has to be the same too, because the next video in a feed has a "Like" in the same place as this one.
     */
    private fun stillThere(spot: Target.Spot, was: ScreenSnapshot, now: ScreenSnapshot): Boolean {
        if (was.packageName != now.packageName || was.keyboardOpen != now.keyboardOpen) return false
        val a = under(spot, was) ?: return false; val b = under(spot, now) ?: return false
        if (a.spokenLabel.isBlank() || a.spokenLabel != b.spokenLabel || a.shortId != b.shortId || a.type != b.type || a.actionable != b.actionable) return false
        val names = now.nodes.mapTo(HashSet()) { it.spokenLabel }
        val before = was.nodes.map { it.spokenLabel }.filter { it.isNotBlank() }
        return before.count { it in names } * 100 >= before.size * 85
    }

    private fun looksLike(a: ScreenSnapshot, b: ScreenSnapshot) = a === b || a.packageName == b.packageName && a.structureHash == b.structureHash && a.keyboardOpen == b.keyboardOpen

    /**
     * An app starting cold first leaves the old screen up, then shows an empty one. Sending either to the
     * model wastes a whole trip, so this waits a moment for something to read.
     */
    suspend fun opened(name: String, before: ScreenSnapshot): ScreenSnapshot {
        var s = phone.settle(before)
        val wasOpen = before.appName.contains(name, true)
        var waited = 0L
        var blank = 0L
        while (waited < APP_OPENS_MS && ((!wasOpen && s.packageName == before.packageName) || (s.allText.isBlank() && blank < BLANK_MS))) { if (s.packageName != before.packageName) blank += 100; delay(100); waited += 100; s = phone.screen() }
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

    /** Null once the screen looks different and has had a moment to finish moving, or else why it stopped. */
    private suspend fun watch(step: Step.WaitChange): String? {
        var waited = 0L
        while (true) {
            interrupted()?.let { return "stopped watching, because $it" }
            if (phone.looksDifferent(step.board) ?: return "this phone can't watch for that, so wait a little and look") { delay(LOOK_MS); return null }
            if (waited >= step.millis) return "nothing has changed after ${waited / 1000} seconds. It may be your turn, or the game may be waiting for a button, so look"
            delay(LOOK_MS); waited += LOOK_MS
        }
    }

    private fun locate(target: Target?, origin: ScreenSnapshot, now: ScreenSnapshot): UiNode? = when (target) {
        null -> now.nodes.filter { it.editable && it.enabled }.let { f -> f.firstOrNull { it.focused } ?: f.singleOrNull() }
        is Target.Words -> TextFinder.find(now, target.words)
        is Target.Known -> target.selector.find(now)
        is Target.Id -> now.nodes.filter { it.viewId == target.viewId && it.enabled }.singleOrNull()
        is Target.Ref -> origin.node(target.ref)?.let { if (now === origin) it else Again.find(it, origin, now) }
        is Target.Spot -> under(target, now)
    }

    private suspend fun perform(step: Step, node: UiNode?, on: ScreenSnapshot): Boolean = when (step) {
        is Step.Tap -> if (step.spot != null) touch(step, node, on) { x, y -> Touch(x, y) } else phone.tap(node!!, on)
        is Step.LongPress -> if (step.spot != null || step.millis > 0) touch(step, node, on) { x, y -> Touch(x, y, ms = maxOf(step.millis, Touch.HOLD)) } else phone.longPress(node!!, on)
        is Step.DoubleTap -> touch(step, node, on) { x, y -> Touch(x, y, times = 2) }
        is Step.Swipe -> touch(step, node, on) { x, y ->
            val (toX, toY) = step.to?.let { Place.x(it.x, on) to Place.y(it.y, on) } ?: when (step.direction) {
                Direction.LEFT -> x - on.width * 2 / 5 to y; Direction.RIGHT -> x + on.width * 2 / 5 to y
                Direction.UP -> x to y - on.height * 3 / 10; else -> x to y + on.height * 3 / 10
            }
            Touch(x, y, toX.coerceIn(1, on.width - 2), toY.coerceIn(1, on.height - 2), if (step.hold) Touch.DRAG else Touch.SWIPE, holdMs = if (step.hold) Touch.HOLD else 0)
        }
        is Step.Type -> (if (step.add && node!!.text.isNotBlank()) node.text.trimEnd() + (if (step.text.startsWith("\n")) "" else " ") + step.text else step.text).let { all -> phone.type(node!!, on, all) && (!step.submit || submit(node, on, all)) }
        is Step.Scroll -> phone.scroll(node, on, step.direction)
        is Step.Press -> phone.press(step.key)
        is Step.OpenApp -> phone.openApp(step.name)
        is Step.OpenUrl -> phone.openUrl(step.url)
        is Step.WaitFor, is Step.WaitChange -> error("handled by run")
        is Step.Wait -> { delay(step.millis.coerceIn(0, 5000)); true }
    }

    /** Submits only once the words really are in the box, so a half-typed message never goes out. */
    private suspend fun submit(node: UiNode, on: ScreenSnapshot, text: String): Boolean {
        val typed = phone.settle(on, 600)
        val field = Selector.of(node, on).find(typed) ?: return false
        return field.text.trim() == text.trim() && phone.submit(field, typed)
    }

    private suspend fun touch(step: Step, node: UiNode?, on: ScreenSnapshot, how: (Int, Int) -> Touch): Boolean {
        val (x, y) = step.spot?.let { Place.x(it.x, on) to Place.y(it.y, on) } ?: Place.spotOn(node!!, on) ?: return false
        return phone.touch(how(x, y), on)
    }

    private fun describe(t: Target?) = when (t) {
        null -> "a text box"
        is Target.Ref -> "[${t.ref}]"
        is Target.Words -> "“${t.words}”"
        is Target.Known -> "“${t.selector.label.ifBlank { t.selector.viewId.substringAfterLast('/') }}”"
        is Target.Spot -> "the spot at ${t.x}, ${t.y}"
        is Target.Id -> "“${t.viewId.substringAfterLast('/')}”"
    }

    private fun name(step: Step) = when (step) {
        is Step.OpenApp -> "opening ${step.name}: no app here is called that${phone.near(step.name).let { if (it.isEmpty()) "" else ". The nearest are ${it.joinToString(", ")}" }}. If none is it, search the Play Store, so opening"
        else -> step::class.simpleName!!.lowercase()
    }

    private fun clock() = System.nanoTime() / 1_000_000

    private companion object {
        const val APP_OPENS_MS = 4_000L
        /** Some apps, such as a camera, never have anything to read. */
        const val BLANK_MS = 1_200L
        /** How often newer phones allow a picture, with some to spare. */
        const val LOOK_MS = 700L
        const val PEEK_MS = 40L
        const val AHEAD_MS = 1_000L
        const val FINISH_MS = 120L
        val REPEATS = Regex("\\b(?:like|follow|play|pause|mute|unmute|record|take|shutter|photo|capture|add|plus|minus|next|previous|skip|increase|decrease|more|less|volume|save|bookmark|refresh|undo|redo)\\b|^[+−–-]$", RegexOption.IGNORE_CASE)
    }
}
