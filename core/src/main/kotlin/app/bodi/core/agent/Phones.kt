package app.bodi.core.agent

/** How to get around Android itself, which every maker arranges a little differently. */
object Phones {
    /** [gestures] is whether the phone is moved around by swiping from its edges. Null if that isn't known. */
    fun guide(maker: String, gestures: Boolean?): String {
        val m = maker.lowercase()
        val own = OWN.firstOrNull { (names, _) -> names.any { it in m } }?.second
        return buildString {
            append("Getting around this phone").append(if (maker.isBlank()) "" else ", made by ${maker.take(30)}").append(". ")
            append("back, home, recents, notifications and quick_settings always work and need no gesture. ")
            append("open_app is the quickest way into any app, whatever page of the home screen it is on, inside a folder or nowhere at all. ")
            append("If a name isn't found, try its usual name, then its maker's own app for the same job, then go home, scroll up for the list of all apps, and type in the search box there. If scrolling up shows nothing, all apps are on the home screen itself: scroll left and right, and open folders by pressing them. ")
            append("Two copies of an app, or a work profile, bring up a question: ask which, unless they have said. ")
            append("To go between apps, open_app again. It keeps your place in most of them. ")
            if (own != null) append(own)
            append(" If they do it themselves: ").append(when (gestures) {
                true -> "swiping in from either side edge goes back, a short swipe up from the bottom goes home, and swipe up and hold shows open apps."
                false -> "the buttons along the bottom go back, home and to open apps. On some phones back is on the right."
                null -> "either three buttons along the bottom, or swipes: in from the side for back, up from the bottom for home."
            })
        }.replace("  ", " ")
    }

    private val OWN = listOf(
        listOf("samsung") to "On Samsung, swiping up or down on the home screen opens all apps, with a search box at the top, and they may be spread over pages from side to side. Its own Messages, Phone, Gallery, My Files and Internet are often used in place of Google's. The first swipe down shows notifications, and swiping down from the top right shows quick settings.",
        listOf("xiaomi", "redmi", "poco") to "On Xiaomi, Redmi and POCO, some have a list of all apps and some keep every app on the home screen. Swiping down on the left of the top edge shows notifications and on the right shows the control centre. Its Security app holds permissions, battery and app lock.",
        listOf("huawei", "honor") to "On Huawei and Honor, all apps are usually on the home screen, and swiping down in the middle of it opens search. There may be no Google apps: AppGallery is the shop.",
        listOf("oppo", "realme", "oneplus") to "On OPPO, realme and OnePlus, all apps are a swipe up away, or all on the home screen in simple mode. Swiping down on the home screen opens search or notifications.",
        listOf("vivo", "iqoo") to "On vivo and iQOO, all apps are often on the home screen, and swiping down on it opens search. On some, quick settings come up from the bottom.",
        listOf("tecno", "infinix", "itel", "transsion") to "On TECNO, Infinix and itel, a swipe up shows all apps, often sorted into groups by kind, with a search box at the top. Phone Master holds cleaning, app lock and battery. Adverts and suggested apps appear in folders and searches, so check the name before pressing.",
        listOf("google") to "On Pixel, a swipe up shows all apps in order of the alphabet, with a search box that also finds people and settings. The left of the home screen is news.",
        listOf("motorola", "lenovo", "nokia", "hmd", "sony", "nothing", "fairphone") to "This maker stays close to plain Android: a swipe up shows all apps, with a search box at the top.",
    )
}
