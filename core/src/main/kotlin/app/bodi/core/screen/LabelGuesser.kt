package app.bodi.core.screen

/**
 * Names buttons the app's developer left unnamed.
 *
 * A screen reader says only "button" for these, which leaves blind users stuck. The internal
 * id often gives the purpose away. Callers must present the result as a guess.
 */
object LabelGuesser {
    private val MEANINGS = listOf(
        "send" to "send", "search" to "search", "back" to "go back", "close" to "close", "dismiss" to "close",
        "menu" to "menu", "overflow" to "more options", "more" to "more options", "share" to "share",
        "like" to "like", "heart" to "like", "favorite" to "favourite", "comment" to "comments",
        "camera" to "camera", "mic" to "microphone", "voice" to "voice", "attach" to "attach a file",
        "call" to "call", "video" to "video", "profile" to "profile", "avatar" to "profile", "settings" to "settings",
        "delete" to "delete", "trash" to "delete", "edit" to "edit", "add" to "add", "plus" to "add", "fab" to "main action",
        "play" to "play", "pause" to "pause", "next" to "next", "prev" to "previous", "home" to "home",
        "cart" to "cart", "bookmark" to "bookmark", "save" to "save", "download" to "download", "refresh" to "refresh",
        "filter" to "filter", "emoji" to "emoji", "reaction" to "reaction", "reactions" to "reaction", "react" to "reaction",
        "sticker" to "sticker", "stickers" to "stickers", "gif" to "GIF", "shutter" to "take a picture", "capture" to "take a picture", "bell" to "notifications", "notification" to "notifications",
    ).toMap()

    fun guess(n: UiNode): String? {
        if (n.spokenLabel.isNotEmpty()) return null
        val words = n.shortId.replace(CAMEL, "$1_$2").lowercase().split('_', '-', '.').filter { it.isNotEmpty() }
        return words.firstNotNullOfOrNull { MEANINGS[it] }
    }

    private val CAMEL = Regex("([a-z])([A-Z])")
}
