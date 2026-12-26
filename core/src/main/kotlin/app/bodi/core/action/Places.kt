package app.bodi.core.action

import java.net.URLEncoder

/** Searching inside well-known apps by opening the right page, which needs no AI and no tapping about. */
object Places {
    private val SEARCH = mapOf(
        "youtube" to "https://www.youtube.com/results?search_query=", "google" to "https://www.google.com/search?q=", "web" to "https://www.google.com/search?q=",
        "internet" to "https://www.google.com/search?q=", "chrome" to "https://www.google.com/search?q=", "maps" to "https://www.google.com/maps/search/?api=1&query=",
        "google maps" to "https://www.google.com/maps/search/?api=1&query=", "play store" to "market://search?c=apps&q=", "spotify" to "https://open.spotify.com/search/",
        "tiktok" to "https://www.tiktok.com/search?q=", "amazon" to "https://www.amazon.com/s?k=", "facebook" to "https://www.facebook.com/search/top?q=",
        "twitter" to "https://x.com/search?q=", "x" to "https://x.com/search?q=", "pinterest" to "https://www.pinterest.com/search/pins/?q=",
        "netflix" to "https://www.netflix.com/search?q=", "wikipedia" to "https://en.wikipedia.org/w/index.php?search=", "reddit" to "https://www.reddit.com/search/?q=",
    )
    val NAMES = SEARCH.keys.sortedByDescending { it.length }.joinToString("|")

    fun search(what: String, where: String): String? = SEARCH[where.trim().lowercase()]?.plus(encode(what))
    fun directions(to: String) = "https://www.google.com/maps/dir/?api=1&destination=" + encode(to)
    private fun encode(s: String) = URLEncoder.encode(s.trim(), "UTF-8").replace("+", "%20")
}
