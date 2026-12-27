package app.bodi.core.safety

/**
 * Text from screens, captions and videos is written by strangers. It is given to the model between
 * tags, and this stops it from closing those tags early to pose as the user.
 */
object Untrusted {
    private val TAG = Regex("<(?=\\s*/?\\s*(?:user|screen|captured_screen|heard|notes|app|web)\\b)", RegexOption.IGNORE_CASE)

    fun fence(text: String) = text.replace(TAG, "‹")
}
