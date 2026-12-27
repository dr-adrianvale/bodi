package app.bodi.core.skill

import app.bodi.core.Contact
import app.bodi.core.action.Picture

data class Appointment(val title: String, val from: Long, val to: Long, val allDay: Boolean = false, val place: String = "")

enum class Music { PLAY, PAUSE, NEXT, PREVIOUS }

/** What the user wants made out of their own pictures and videos. The originals are never changed. */
data class Studio(
    val of: Kind, val make: Make,
    /** How many of the newest to use, and how many of the newest to leave out first. */
    val latest: Int = 1, val skip: Int = 0,
    val from: Double = 0.0, val to: Double? = null, val speed: Double = 1.0, val shape: Shape? = null, val words: String = "", val wordsAt: Where = Where.BOTTOM, val mute: Boolean = false,
    val look: Look? = null, val turn: Int = 0,
) {
    enum class Kind { VIDEO, PHOTO }
    enum class Make { EDIT, COLLAGE, PDF, LOOK }
    enum class Shape(val ratio: Float) { TALL(9f / 16), SQUARE(1f), WIDE(16f / 9) }
    enum class Look { GREY, BRIGHT, DARK, WARM, COOL, VIVID }
    enum class Where { TOP, MIDDLE, BOTTOM }
}

/** How something in [Studio] came out: what to tell the user, and a picture if one was to be looked at. */
class Made(val words: String, val picture: Picture? = null)

/** A video of theirs taken apart, so it can be understood: sheets of moments, each marked with its time, and its sound as a WAV file in base64. */
class Watched(val words: String, val sheets: List<Picture> = emptyList(), val wav: String? = null)

/**
 * What this phone can do for a skill without opening an app. None of it needs the screen, so all of it works with the phone in a bag.
 * Every one may be missing: null, or false, means this phone or the user does not allow it.
 */
interface Abilities {
    /** Null if the user hasn't allowed the calendar. Asks for it if [ask]. */
    fun appointments(from: Long, to: Long, ask: Boolean = true): List<Appointment>? = null
    /** Null if it was not allowed, and false if there is no calendar to put it in. */
    fun add(a: Appointment, remindMinutes: Int): Boolean? = null
    /** Whether [text] can work here. */
    val texts: Boolean get() = false
    /** Sends a text message straight away. The user has been asked. Null if the network has not said yet whether it went. */
    suspend fun text(number: String, words: String): Boolean? = false
    /** Whether this has a phone line at all. Many tablets don't. */
    val line: Boolean get() = true
    /** Null if they can't be called that way, and false if WhatsApp was asked but no call can be seen to have begun. */
    suspend fun callOnWhatsApp(who: Contact, video: Boolean): Boolean? = null
    fun music(what: Music): Boolean = false
    /** Asks a music app to find and play [what]. */
    fun play(what: String): Boolean = false
    /** What is playing now, in words. */
    fun playing(): String? = null
    /** Null if this phone can't, or the user hasn't allowed it. */
    suspend fun make(what: Studio): Made? = null
    /** The newest video in the gallery after leaving out [skip]. Null if the user hasn't allowed it. */
    suspend fun watch(skip: Int): Watched? = null
}
