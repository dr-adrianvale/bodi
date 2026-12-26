package app.bodi.core.action

/** The apps on this phone, ready to be found by the name someone says. Built once, because asking Android for every name is slow. */
class Apps(installed: List<Pair<String, String>>) {
    private class App(val name: String, val id: String)
    private val apps = installed.map { App(norm(it.first), it.second) }

    fun find(spoken: String): String? {
        val w = norm(spoken)
        if (w.isEmpty()) return null
        exact(w)?.let { return it }
        // Only an unambiguous partial match counts.
        only { it.name.startsWith(w) && w.length >= 3 }?.let { return it }
        only { w.length >= 4 && w in it.name }?.let { return it }
        return soundsLike(w)
    }

    /** True if [spoken] is one app's whole name and no other app's name carries on from it, as "Google" does into "Google Maps". */
    fun isCertain(spoken: String): Boolean {
        val w = norm(spoken)
        val id = exact(w) ?: return false
        return apps.none { it.id != id && it.name.startsWith(w) }
    }

    private fun exact(w: String): String? =
        apps.firstOrNull { it.name == w }?.id ?: ALIASES[w]?.let { ids -> apps.firstOrNull { it.id in ids }?.id }

    private fun only(fits: (App) -> Boolean) = apps.filter(fits).distinctBy { it.id }.singleOrNull()?.id

    /** Speech recognition writes "what's up" for WhatsApp. One clear winner is needed, or nothing opens. */
    private fun soundsLike(w: String): String? {
        val allowed = when { w.length >= 7 -> 2; w.length >= 5 -> 1; else -> return null }
        val near = apps.map { it to distance(w, it.name) }.filter { it.second <= allowed }
        val best = near.minOfOrNull { it.second } ?: return null
        return near.filter { it.second == best }.distinctBy { it.first.id }.singleOrNull()?.first?.id
    }

    companion object {
        private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

        private fun distance(a: String, b: String): Int {
            var row = IntArray(b.length + 1) { it }
            for (i in 1..a.length) {
                val next = IntArray(b.length + 1).also { it[0] = i }
                for (j in 1..b.length) next[j] = minOf(next[j - 1] + 1, row[j] + 1, row[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                row = next
            }
            return row[b.length]
        }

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
