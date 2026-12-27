package app.bodi.core.action

import app.bodi.core.screen.Board
import app.bodi.core.screen.Selector
import kotlinx.serialization.Serializable

@Serializable
sealed interface Target {
    /** A number from the screen text the model was just shown. */
    @Serializable data class Ref(val ref: Int) : Target

    /** Words expected on a screen that has not appeared yet. */
    @Serializable data class Words(val words: String) : Target

    /** An element remembered from an earlier run. */
    @Serializable data class Known(val selector: Selector) : Target

    /** A view id Bodi already knows, such as WhatsApp's send button. */
    @Serializable data class Id(val viewId: String) : Target

    /** A place seen in a picture, from 0 to 1000 across and down, and [what] the model believes is there. */
    @Serializable data class Spot(val x: Int, val y: Int, val what: String, /** A named square, whose place does not depend on what is on it. */ val square: Boolean = false) : Target
}

enum class Direction { UP, DOWN, LEFT, RIGHT }
enum class SystemKey { BACK, HOME, RECENTS, NOTIFICATIONS, QUICK_SETTINGS }

@Serializable
sealed interface Step {
    @Serializable data class Tap(val target: Target) : Step
    /** [millis] is only for holding longer than it takes to be noticed, as when recording. */
    @Serializable data class LongPress(val target: Target, val millis: Long = 0) : Step
    @Serializable data class DoubleTap(val target: Target) : Step
    /** From [target] to [to], or a short way in [direction]. With [hold] it picks the thing up first, which is dragging. */
    @Serializable data class Swipe(val target: Target, val to: Target.Spot? = null, val direction: Direction? = null, val hold: Boolean = false) : Step
    @Serializable data class Type(val target: Target?, val text: String, val submit: Boolean = false, /** After what is there already. */ val add: Boolean = false) : Step
    @Serializable data class Scroll(val direction: Direction, val target: Target? = null) : Step
    @Serializable data class Press(val key: SystemKey) : Step
    @Serializable data class OpenApp(val name: String) : Step
    @Serializable data class OpenUrl(val url: String) : Step
    @Serializable data class Wait(val millis: Long) : Step

    /** Waits for [words] to appear, or to go. The phone watches by itself, so a long download costs nothing. */
    @Serializable data class WaitFor(val words: String, val gone: Boolean, val millis: Long) : Step

    /** Waits until a picture of the screen would look different, as when the other player has moved. */
    @Serializable data class WaitChange(val millis: Long, val board: Board? = null) : Step
}

/** What a step is done to, if it is done to anything. */
internal val Step.target: Target? get() = when (this) {
    is Step.Tap -> target
    is Step.LongPress -> target
    is Step.DoubleTap -> target
    is Step.Swipe -> target
    is Step.Type -> target
    is Step.Scroll -> target
    else -> null
}

internal val Step.spot: Target.Spot? get() = target as? Target.Spot
