package app.bodi.core.action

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
}

enum class Direction { UP, DOWN, LEFT, RIGHT }
enum class SystemKey { BACK, HOME, RECENTS, NOTIFICATIONS, QUICK_SETTINGS }

@Serializable
sealed interface Step {
    @Serializable data class Tap(val target: Target) : Step
    @Serializable data class LongPress(val target: Target) : Step
    @Serializable data class Type(val target: Target?, val text: String, val submit: Boolean = false) : Step
    @Serializable data class Scroll(val direction: Direction, val target: Target? = null) : Step
    @Serializable data class Press(val key: SystemKey) : Step
    @Serializable data class OpenApp(val name: String) : Step
    @Serializable data class OpenUrl(val url: String) : Step
    @Serializable data class Wait(val millis: Long) : Step

    /** Waits for [words] to appear, or to go. The phone watches by itself, so a long download costs nothing. */
    @Serializable data class WaitFor(val words: String, val gone: Boolean, val millis: Long) : Step
}
