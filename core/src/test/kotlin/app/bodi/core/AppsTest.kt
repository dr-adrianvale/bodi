package app.bodi.core

import app.bodi.core.action.Apps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppsTest {
    private val apps = listOf(
        "WhatsApp" to "com.whatsapp",
        "WhatsApp Business" to "com.whatsapp.w4b",
        "TikTok" to "com.zhiliaoapp.musically",
        "Chrome" to "com.android.chrome",
        "Google Maps" to "com.google.android.apps.maps",
        "Google Photos" to "com.google.android.apps.photos",
        "Telegram" to "org.telegram.messenger",
    )

    private fun find(spoken: String) = Apps(apps).find(spoken)

    @Test fun `an exact name wins over a longer one`() = assertEquals("com.whatsapp", find("whatsapp"))

    @Test fun `spacing and capitals do not matter`() = assertEquals("com.zhiliaoapp.musically", find("Tik Tok"))

    @Test fun `everyday names reach the installed app`() {
        assertEquals("com.android.chrome", find("browser"))
        assertEquals("com.google.android.apps.maps", find("maps"))
        assertEquals("com.google.android.apps.photos", find("pictures"))
    }

    @Test fun `one partial match is enough`() = assertEquals("org.telegram.messenger", find("tele"))

    @Test fun `names that speech recognition gets wrong still open the right app`() {
        assertEquals("com.whatsapp", Apps(apps.filterNot { "Business" in it.first }).find("what's up")); assertEquals("org.telegram.messenger", find("telegran"))
        assertNull("too far from anything", find("instagram"))
    }

    @Test fun `only a whole, unmistakable name is certain`() {
        assertEquals(listOf(true, true, false, false, false), listOf("tiktok", "Telegram", "whatsapp", "tele", "google").map { Apps(apps).isCertain(it) })
    }

    @Test fun `two partial matches are never guessed between`() = assertNull(find("google"))

    @Test fun `nothing is opened for an app that is missing or for silence`() {
        assertNull(find("Spotify"))
        assertNull(find("texts"))
        assertNull(find("  "))
    }

    @Test fun `the name people say is found, whatever is written under the icon`() {
        val more = Apps(apps + listOf("YT Music" to "com.google.android.apps.youtube.music", "YouTube" to "com.google.android.youtube", "Teams" to "com.microsoft.teams", "Calendar" to "com.google.android.calendar", "Prime Video" to "com.amazon.avod", "My MTN" to "com.mtn.app", "Sheets" to "com.google.android.apps.docs.editors.sheets"))
        assertEquals("com.google.android.apps.youtube.music", more.find("YouTube Music")); assertEquals("com.google.android.apps.youtube.music", more.find("you tube music")); assertEquals("com.google.android.youtube", more.find("YouTube"))
        assertEquals("com.microsoft.teams", more.find("Microsoft Teams")); assertEquals("com.google.android.calendar", more.find("Google Calendar")); assertEquals("com.amazon.avod", more.find("Amazon Prime Video") ?: more.find("Amazon Video"))
        assertEquals("com.google.android.apps.docs.editors.sheets", more.find("google sheets")); assertEquals("com.mtn.app", more.find("the MTN app"))
        assertTrue(more.isCertain("youtube music")); assertEquals("YT Music", more.near("youtube musik player")[0])
    }
}
