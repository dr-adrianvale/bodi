package app.bodi.core.agent

import app.bodi.core.action.Direction
import app.bodi.core.action.Phone
import app.bodi.core.action.SystemKey
import app.bodi.core.action.Touch
import app.bodi.core.screen.Bounds
import app.bodi.core.screen.ScreenSnapshot
import app.bodi.core.screen.Selector
import app.bodi.core.screen.UiNode
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** Draws attention to something on screen. */
interface Pointer {
    fun pointAt(node: UiNode)
    fun say(instruction: String)
    fun clear()
}

/**
 * A phone that never presses anything. Each step is pointed out and Bodi waits for the user to do
 * it, so the same agent that can do a task can also teach it.
 */
class CoachPhone(
    private val real: Phone,
    private val pointer: Pointer,
    private val patienceMs: Long = 90_000,
    private val pollMs: Long = 250,
) : Phone by real {

    override suspend fun tap(node: UiNode, on: ScreenSnapshot) = guide(node, null) { moved(on, it) }
    override suspend fun longPress(node: UiNode, on: ScreenSnapshot) = guide(node, "Press and hold it for a second.") { moved(on, it) }

    /** Only ever shown, like everything else here. */
    override suspend fun touch(touch: Touch, on: ScreenSnapshot): Boolean {
        val r = on.width / 14
        val how = when { touch.times > 1 -> "Tap it twice, quickly."; touch.toX != touch.x || touch.toY != touch.y -> "Put your finger here and slide it."; touch.ms >= Touch.HOLD -> "Press and hold it for a second."; else -> null }
        return guide(UiNode(-1, "", bounds = Bounds(touch.x - r, touch.y - r, touch.x + r, touch.y + r)), how) { moved(on, it) }
    }

    override suspend fun type(node: UiNode, on: ScreenSnapshot, text: String): Boolean {
        val field = Selector.of(node, on)
        return guide(node, "Write: $text") { now -> field.find(now)?.text?.trim().equals(text.trim(), ignoreCase = true) }
    }

    override suspend fun submit(node: UiNode, on: ScreenSnapshot) = guide(node, "Now press the enter key, at the bottom right of the keyboard.") { moved(on, it) }

    override suspend fun scroll(node: UiNode?, on: ScreenSnapshot, direction: Direction): Boolean {
        val finger = when (direction) { Direction.DOWN -> "up"; Direction.UP -> "down"; Direction.LEFT -> "right"; Direction.RIGHT -> "left" }
        return guide(null, "Put one finger on the screen and slide it $finger.") { it.allText != on.allText }
    }

    override suspend fun press(key: SystemKey): Boolean {
        val before = real.screen()
        val how = when (key) {
            SystemKey.BACK -> "Go back: slide from the left edge of the screen, or press the back button at the bottom."
            SystemKey.HOME -> "Go to the home screen: slide up from the very bottom, or press the round button."
            SystemKey.RECENTS -> "Slide up from the bottom and hold for a moment."
            SystemKey.NOTIFICATIONS, SystemKey.QUICK_SETTINGS -> "Slide down from the very top of the screen."
        }
        return guide(null, how) { moved(before, it) }
    }

    // Finding an app among dozens is the hardest part for a beginner, so Bodi does that bit.
    override suspend fun openApp(name: String): Boolean { pointer.say("I'll open $name for you."); return real.openApp(name) }

    private fun moved(before: ScreenSnapshot, now: ScreenSnapshot) = now.structureHash != before.structureHash || now.allText != before.allText

    private suspend fun guide(node: UiNode?, how: String?, finished: (ScreenSnapshot) -> Boolean): Boolean = try {
        node?.let(pointer::pointAt)
        how?.let(pointer::say)
        withTimeoutOrNull(patienceMs) {
            while (!finished(real.screen())) delay(pollMs)
            true
        } ?: false
    } finally {
        pointer.clear()
    }
}
