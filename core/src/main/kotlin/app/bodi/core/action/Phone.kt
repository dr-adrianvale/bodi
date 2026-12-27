package app.bodi.core.action

import app.bodi.core.live.Glimpse
import app.bodi.core.play.Pixels
import app.bodi.core.screen.Board
import app.bodi.core.screen.Bounds
import app.bodi.core.screen.ScreenSnapshot
import app.bodi.core.screen.UiNode

/** A finger on the glass, in pixels. It stays put unless there is somewhere to go. */
data class Touch(val x: Int, val y: Int, val toX: Int = x, val toY: Int = y, val ms: Long = TAP, val times: Int = 1, /** How long it rests before it moves. */ val holdMs: Long = 0) {
    companion object { const val TAP = 50L; const val HOLD = 650L; const val SWIPE = 220L; const val DRAG = 600L }
}

class Picture(val jpegBase64: String, val width: Int, val height: Int)

/**
 * The phone's hands and eyes. Android implements this once; tests implement it with a pretend phone.
 *
 * Every action takes the snapshot its decision was based on. Implementations must check that the
 * live element is still the one described, and return false rather than act on something else.
 */
interface Phone {
    suspend fun screen(): ScreenSnapshot
    /** The same, for a passing look that nothing will be pressed from. */
    suspend fun peek(): ScreenSnapshot = screen()
    suspend fun picture(): Picture?
    /** The same with the numbers of [on] drawn over what can be pressed, and lines to tell places by. [part] shows only that much, larger, and the squares of [board] get their names. */
    suspend fun picture(on: ScreenSnapshot, part: Bounds? = null, board: Board? = null): Picture? = picture()
    /** Whether the screen, or only its [board], looks different from the last picture taken of it. Null if it can't be told. */
    suspend fun looksDifferent(board: Board? = null): Boolean? = null
    /** After a picture with a board: its squares that changed since the picture before, or none if that can't be told. */
    val moved: List<String> get() = emptyList()
    /** Something is looked at here for a while, so whatever Bodi draws moves off it if it can. */
    fun makeRoom(area: Bounds) = Unit
    /** The screen as plain numbers, perhaps smaller than it is. Null if it can't be photographed. With [clear], Bodi's own windows are moved out of it first. */
    suspend fun pixels(clear: Boolean = true): Pixels? = null
    /** A quick look, for watching. Null if it can't be had just now. */
    suspend fun glimpse(): Glimpse? = null
    suspend fun tap(node: UiNode, on: ScreenSnapshot): Boolean
    suspend fun longPress(node: UiNode, on: ScreenSnapshot): Boolean
    /** A real touch, for whatever does not answer to its name. False if it was not made. */
    suspend fun touch(touch: Touch, on: ScreenSnapshot): Boolean = false
    suspend fun type(node: UiNode, on: ScreenSnapshot, text: String): Boolean
    suspend fun submit(node: UiNode, on: ScreenSnapshot): Boolean
    suspend fun scroll(node: UiNode?, on: ScreenSnapshot, direction: Direction): Boolean
    suspend fun press(key: SystemKey): Boolean

    /**
     * Holds a chat's microphone button and slides up, letting go only once [locked] says that the recording
     * goes on by itself. If it never does, the finger slides aside first, because letting go would send it.
     * Can't be interrupted half way, for the same reason. False if it did not lock.
     */
    suspend fun lockRecording(mic: UiNode, on: ScreenSnapshot, locked: suspend () -> Boolean): Boolean = false
    suspend fun openApp(name: String): Boolean
    /** True if [name] can only mean one installed app. Must answer at once. */
    fun isApp(name: String): Boolean = false
    /** True if [name] leads to some installed app, even if it is not its whole name. Must answer at once. */
    fun finds(name: String): Boolean = isApp(name)
    /** Installed apps whose names are nearest to one that could not be found. */
    fun near(name: String): List<String> = emptyList()
    suspend fun openUrl(url: String): Boolean

    /** Returns as soon as the screen has changed and gone quiet, or when [timeoutMs] is up. */
    suspend fun settle(before: ScreenSnapshot, timeoutMs: Long = 2500): ScreenSnapshot
}
