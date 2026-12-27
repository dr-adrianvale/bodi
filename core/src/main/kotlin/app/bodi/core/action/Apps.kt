package app.bodi.core.action

import app.bodi.core.life.Names

/**
 * The apps on this phone, ready to be found by the name someone says. Built once, because asking Android for every name is slow.
 *
 * What people say is rarely what is written under the icon: "YouTube Music" is "YT Music" there, and "Microsoft Teams" is "Teams".
 * An app's hidden id usually has the full name in it, so both are searched, word by word, with short forms written out.
 */
class Apps(installed: List<Pair<String, String>>) {
    private class App(val label: String, val id: String) {
        val name = norm(label)
        val words = words(label)
        /** Its name with short forms written out: "ytmusic" is "youtubemusic". */
        val full = words.joinToString("")
        val hidden = id.lowercase().split('.', '_').flatMap(::words).filter { it !in EMPTY }.toSet()
    }
    private val apps = installed.map { App(it.first, it.second) }

    /** Every name, for whoever has to choose one. */
    val names: List<String> = apps.map { it.label }.distinct().sortedBy { it.lowercase() }

    fun find(spoken: String): String? {
        val w = norm(spoken)
        if (w.isEmpty()) return null
        exact(w)?.let { return it }
        val full = words(spoken).joinToString("")
        only { it.full == full }?.let { return it }
        // Only an unambiguous partial match counts.
        only { it.name.startsWith(w) && w.length >= 3 }?.let { return it }
        only { w.length >= 4 && w in it.name }?.let { return it }
        return byWords(spoken) ?: soundsLike(w)
    }

    /** True if [spoken] is one app's whole name and no other app's name carries on from it, as "Google" does into "Google Maps". */
    fun isCertain(spoken: String): Boolean {
        val w = norm(spoken); val full = words(spoken).joinToString("")
        val id = exact(w) ?: only { it.full == full } ?: return false
        return apps.none { it.id != id && (it.name.startsWith(w) || it.full.startsWith(full)) }
    }

    /** The nearest names to one that is not here, best first. */
    fun near(spoken: String): List<String> {
        val said = words(spoken).toSet(); val w = words(spoken).joinToString("")
        return apps.map { a -> a.label to said.count { it in a.words || it in a.hidden } * 10 - Names.distance(w, a.full) }
            .sortedByDescending { it.second }.map { it.first }.distinct().take(NEAR)
    }

    private fun exact(w: String): String? =
        apps.firstOrNull { it.name == w }?.id ?: ALIASES[w]?.let { ids -> apps.firstOrNull { it.id in ids }?.id }

    private fun only(fits: (App) -> Boolean) = apps.filter(fits).distinctBy { it.id }.singleOrNull()?.id

    /** Every word they said is in the app's name or in its id, and no other app fits as closely. */
    private fun byWords(spoken: String): String? {
        val said = words(spoken).filter { it !in FILLER }.toSet()
        if (said.isEmpty() || said.sumOf { it.length } < 3) return null
        val fits = apps.filter { a -> said.all { it in a.words || it in a.hidden } }.distinctBy { it.id }
        fits.singleOrNull()?.let { return it.id }
        // "YouTube" fits YouTube and YouTube Music. The one with the least that was not said wins, if there is only one.
        val extra = fits.groupBy { a -> a.words.count { it !in said } }
        return extra.minByOrNull { it.key }?.value?.singleOrNull()?.id
    }

    /** Speech recognition writes "what's up" for WhatsApp. One clear winner is needed, or nothing opens. */
    private fun soundsLike(w: String): String? {
        val allowed = when { w.length >= 7 -> 2; w.length >= 5 -> 1; else -> return null }
        val near = apps.map { it to minOf(Names.distance(w, it.name), Names.distance(w, it.full)) }.filter { it.second <= allowed }
        val best = near.minOfOrNull { it.second } ?: return null
        return near.filter { it.second == best }.distinctBy { it.first.id }.singleOrNull()?.first?.id
    }

    companion object {
        private const val NEAR = 6
        private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

        private val PARTS = Regex("[\\p{L}\\p{N}]+")
        /** The words of a name, with short forms written out. "YouTube" and "PowerPoint" stay whole, whichever way they are said. */
        private fun words(s: String): List<String> {
            val w = PARTS.findAll(s.replace("'", "").replace("’", "")).map { it.value.lowercase() }.toList()
            val all = ArrayList<String>()
            var i = 0
            while (i < w.size) {
                val two = if (i + 1 < w.size) w[i] + w[i + 1] else ""
                if (two in WHOLE) { all += two; i += 2 } else { all += SHORT[w[i]] ?: w[i]; i++ }
            }
            return all
        }
        /** One word that speech recognition may write as two. */
        private val WHOLE = setOf("youtube", "whatsapp", "facebook", "snapchat", "tiktok", "linkedin", "powerpoint", "soundcloud", "onedrive", "onenote", "playstore", "paypal", "duolingo", "netflix", "instagram", "truecaller", "sharechat", "capcut")
        private val SHORT = mapOf("yt" to "youtube", "fb" to "facebook", "ig" to "instagram", "insta" to "instagram", "ms" to "microsoft", "snap" to "snapchat", "msgs" to "messages", "pics" to "photos", "calc" to "calculator", "cal" to "calendar", "wa" to "whatsapp")
        /** Says nothing about which app it is. */
        private val EMPTY = setOf("com", "org", "net", "io", "app", "apps", "android", "mobile", "client", "co", "me", "main", "prod", "release")
        private val FILLER = setOf("the", "my", "app", "application", "please", "up", "a", "an", "for", "me")

        private val BROWSERS = setOf("com.android.chrome", "com.sec.android.app.sbrowser", "org.mozilla.firefox", "com.opera.browser", "com.opera.mini.native", "com.microsoft.emmx", "com.brave.browser")
        private val TEXTS = setOf("com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.mms")
        private val PICTURES = setOf("com.google.android.apps.photos", "com.sec.android.gallery3d", "com.miui.gallery", "com.android.gallery3d")
        private val CALLS = setOf("com.google.android.dialer", "com.samsung.android.dialer", "com.android.dialer")
        private val CAMERAS = setOf("com.google.android.GoogleCamera", "com.sec.android.app.camera", "com.android.camera", "com.android.camera2")
        private val MAIL = setOf("com.google.android.gm", "com.microsoft.office.outlook", "com.samsung.android.email.provider")
        private val CLOCKS = setOf("com.google.android.deskclock", "com.sec.android.app.clockpackage", "com.android.deskclock")
        private val FILES = setOf("com.google.android.apps.nbu.files", "com.sec.android.app.myfiles", "com.google.android.documentsui", "com.android.documentsui")

        /** What people call apps whose real name on the phone is something else. */
        private val ALIASES = mapOf(
            "tiktok" to setOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"), "insta" to setOf("com.instagram.android"), "ig" to setOf("com.instagram.android"),
            "fb" to setOf("com.facebook.katana", "com.facebook.lite"), "facebook" to setOf("com.facebook.katana", "com.facebook.lite"), "messenger" to setOf("com.facebook.orca", "com.facebook.mlite"),
            "snap" to setOf("com.snapchat.android"), "twitter" to setOf("com.twitter.android"), "yt" to setOf("com.google.android.youtube"),
            "whatsup" to setOf("com.whatsapp"), "whatsapp" to setOf("com.whatsapp", "com.whatsapp.w4b"), "wa" to setOf("com.whatsapp"),
            "browser" to BROWSERS, "internet" to BROWSERS, "web" to BROWSERS, "email" to MAIL, "mail" to MAIL, "emails" to MAIL,
            "maps" to setOf("com.google.android.apps.maps"), "map" to setOf("com.google.android.apps.maps"),
            "texts" to TEXTS, "messages" to TEXTS, "sms" to TEXTS, "textmessages" to TEXTS, "pictures" to PICTURES, "photos" to PICTURES, "gallery" to PICTURES,
            "phone" to CALLS, "dialer" to CALLS, "calls" to CALLS, "camera" to CAMERAS, "clock" to CLOCKS, "alarm" to CLOCKS, "alarms" to CLOCKS, "files" to FILES, "myfiles" to FILES,
            "playstore" to setOf("com.android.vending"), "googleplay" to setOf("com.android.vending"), "appstore" to setOf("com.android.vending"),
        )
    }
}
