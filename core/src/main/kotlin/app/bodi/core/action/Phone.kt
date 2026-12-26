package app.bodi.core.action

import app.bodi.core.screen.ScreenSnapshot
import app.bodi.core.screen.UiNode

class Picture(val jpegBase64: String, val width: Int, val height: Int)

/**
 * The phone's hands and eyes. Android implements this once; tests implement it with a pretend phone.
 *
 * Every action takes the snapshot its decision was based on. Implementations must check that the
 * live element is still the one described, and return false rather than act on something else.
 */
interface Phone {
    suspend fun screen(): ScreenSnapshot
    suspend fun picture(): Picture?
    suspend fun tap(node: UiNode, on: ScreenSnapshot): Boolean
    suspend fun longPress(node: UiNode, on: ScreenSnapshot): Boolean
    suspend fun type(node: UiNode, on: ScreenSnapshot, text: String): Boolean
    suspend fun submit(node: UiNode, on: ScreenSnapshot): Boolean
    suspend fun scroll(node: UiNode?, on: ScreenSnapshot, direction: Direction): Boolean
    suspend fun press(key: SystemKey): Boolean
    suspend fun openApp(name: String): Boolean
    /** True if [name] can only mean one installed app. Must answer at once. */
    fun isApp(name: String): Boolean = false
    suspend fun openUrl(url: String): Boolean

    /** Returns as soon as the screen has changed and gone quiet, or when [timeoutMs] is up. */
    suspend fun settle(before: ScreenSnapshot, timeoutMs: Long = 2500): ScreenSnapshot
}
