package app.bodi

import android.app.Instrumentation
import android.app.NotificationManager
import android.app.UiAutomation
import android.content.Intent
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Bodi switched on and used on a real Android system, checked only by what appears on screen. */
@RunWith(AndroidJUnit4::class)
class PhoneTest {
    private val test: Instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = test.targetContext
    // By default a test run switches every accessibility service off, Bodi included.
    private val ui: UiAutomation = test.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)

    @Before fun switchOn() {
        ui.serviceInfo = ui.serviceInfo.apply { flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        for (p in listOf("RECORD_AUDIO", "READ_CONTACTS", "POST_NOTIFICATIONS")) shell("pm grant app.bodi android.permission.$p")
        shell("appops set app.bodi SCHEDULE_EXACT_ALARM allow")
        App.of(context).store.update { app.bodi.core.life.Life() }
        shell("settings put secure enabled_accessibility_services app.bodi/app.bodi.BodiService")
        shell("settings put secure accessibility_enabled 1")
        waitFor("Bodi to switch on") { BodiService.running != null }
        shell("input keyevent KEYCODE_HOME"); SystemClock.sleep(800)
    }

    @After fun hush() { test.runOnMainSync { BodiService.running?.stop() } }

    @Test fun theAppOpensAndShowsItsSetup() {
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        waitFor("the home screen") { "Bodi" in appText() && "Connect Claude or another AI" in appText() }
        photo("home")
    }

    @Test fun opensAnAppReadsItAndFindsItsWayBack() {
        val took = timed { ask("open settings"); waitFor("Settings") { front().contains("settings") } }
        Log.i(TAG, "open settings: $took ms")
        SystemClock.sleep(1200)
        val read = timed { ask("read the screen"); waitFor("the screen read out") { card().length > 40 } }
        Log.i(TAG, "read the screen: $read ms"); photo("reading")
        ask("tap connected devices"); waitFor("the page it opens") { "pair new device" in appText().lowercase() }
        ask("go home"); waitFor("the launcher") { !front().contains("settings") }
        Log.i(TAG, "timings: ${App.of(context).store.life.timings}")
    }

    @Test fun opensAppsAtOnceAndNeedsNoKey() {
        val service = BodiService.running!!; val phone = AndroidPhone(service) { _, b -> b() }
        kotlinx.coroutines.runBlocking {
            Log.i(TAG, "learning every app's name: ${timed { phone.learnApps() }} ms, opening one after that: ${timed { assertTrue(phone.openApp("settings")) }} ms")
        }
        waitFor("Settings") { front().contains("settings") }; shell("input keyevent KEYCODE_HOME"); SystemClock.sleep(1500)
        test.runOnMainSync { service.onPartial("open settings") }; waitFor("Settings, before the sentence ends") { front().contains("settings") }
        ask("set a timer for 20 minutes"); waitFor("the timer") { "Timer set for 20 minutes" in card() }
        ask("open snapchat"); waitFor("the offer") { "can't find snapchat" in card() }; photo("missing"); press("No")
    }

    @Test fun whatItRemembersCanBeSeenChangedAndForgotten() {
        ask("remember my mum is Abena Mensah"); waitFor("the answer") { "your mum is Abena Mensah" in card() }
        ask("who is my mum"); waitFor("the answer") { "Your mum is Abena Mensah." in card() }
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        waitFor("the app") { "Just say" in appText() || "Set up" in appText() }; press("Memory")
        waitFor("what it remembers") { "My mum is Abena Mensah" in appText() }; SystemClock.sleep(600); photo("memory")
        press("Settings"); waitFor("the settings") { "Bodi's brain" in appText() }; SystemClock.sleep(400); photo("settings")
        press("Saved"); waitFor("the saved page") { "save this" in appText() }; press("Memory")
        waitFor("the fact") { "My mum is Abena Mensah" in appText() }; press("Change My mum is Abena Mensah"); press("Forget it")
        waitFor("it to be gone") { App.of(context).store.life.facts.isEmpty() && "My mum is Abena Mensah" !in appText() }
    }

    @Test fun theOverlayIsSeeThrough() {
        ask("open settings"); waitFor("Settings") { front().contains("settings") }; SystemClock.sleep(1500)
        ask("help"); waitFor("the card") { "read the screen" in card() }
        photo("card")
        val orb = overlays().minBy { it.first.width() }.first
        val shot = ui.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)
        // The corner of the orb's window is outside the round orb, so it must show the app and not a grey box.
        val x = if (orb.left > shot.width / 2) orb.left - 6 else orb.right + 6
        assertEquals("orb corner", shot.getPixel(x, orb.top + 3), shot.getPixel(if (x < orb.left) orb.left + 3 else orb.right - 3, orb.top + 3))
    }

    @Test fun aDailyReminderIsSetAndCancelledByVoice() {
        ask("remind me to call Ada every day at 8"); waitFor("the answer") { "every day" in card() }
        assertEquals(1, App.of(context).store.life.reminders.single().everyDays)
        ask("stop reminding me to call Ada"); waitFor("the answer") { "won't remind" in card() }
        assertTrue(App.of(context).store.life.reminders.isEmpty())
    }

    @Test fun aReminderArrivesOnTime() {
        ask("remind me to drink water in 1 minute"); waitFor("the answer") { "I'll remind you" in card() }
        val due = App.of(context).store.life.reminders.single().at
        waitFor("the notification", 90_000) { context.getSystemService(NotificationManager::class.java).activeNotifications.any { it.notification.extras.getString("android.title") == "drink water" } }
        val late = System.currentTimeMillis() - due
        Log.i(TAG, "reminder late by $late ms"); assertTrue("late by $late ms", late < 10_000)
    }

    @Test fun writesATextButSendsNothingWithoutAYes() {
        shell("content insert --uri content://com.android.contacts/raw_contacts --bind account_type:s: --bind account_name:s:")
        val id = Regex("_id=(\\d+)").findAll(shell("content query --uri content://com.android.contacts/raw_contacts --projection _id")).last().groupValues[1]
        fun data(kind: String, value: String) = shell("content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:$id --bind mimetype:s:vnd.android.cursor.item/$kind --bind data1:s:$value")
        data("name", "Zainab"); data("phone_v2", "+15550100123")
        // The first start of the messaging app can take a slow emulator half a minute, which is not what this tests.
        shell("am start -a android.intent.action.SENDTO -d smsto:+15550100123"); waitFor("the messaging app", 90_000) { "SMS" in appText() || nodes().any { it.isEditable } }
        shell("input keyevent KEYCODE_HOME"); SystemClock.sleep(1500)
        ask("text Zainab saying running late")
        Log.i(TAG, "draft after " + timed { waitFor("the draft", 30_000) { "running late" in appText() } } + " ms, card: ${card()}")
        waitFor("the question", 25_000) { "Send “running late” to Zainab?" in card() }; photo("question")
        ask("no"); waitFor("the answer") { "not sent" in card() }
        assertTrue("still in the box", "running late" in appText())
    }

    @Test fun theOrbStaysClearOfATallCard() {
        ask("open settings"); waitFor("Settings") { front().contains("settings") }; SystemClock.sleep(1500)
        ask("read the screen"); waitFor("the card") { card().length > 40 }; SystemClock.sleep(500)
        val (orb, card) = overlays().map { it.first }.sortedBy { it.width() }.let { it.first() to it.last() }
        assertTrue("orb $orb card $card", !android.graphics.Rect.intersects(orb, card))
    }

    @Test fun theCardGetsOutOfTheWay() {
        ask("help"); waitFor("the card") { "read the screen" in card() }
        press("Hide this card"); waitFor("the card to hide") { overlays().size == 1 }
        SystemClock.sleep(2500); assertEquals("it stays away while Bodi talks", 1, overlays().size)
        ask("remind me to stretch in 3 hours"); waitFor("a new answer") { "I'll remind you" in card() }
        waitFor("the card to leave by itself", 40_000) { overlays().size == 1 }
    }

    @Test fun tellsWhatWasMissed() {
        shell("cmd notification allow_listener app.bodi/app.bodi.NotesService")
        // The test script had someone text this phone.
        waitFor("the summary", 30_000) { if ("Are you home" !in card()) { ask("what did I miss"); SystemClock.sleep(1500) }; "Are you home" in card() }; photo("missed")
        Log.i(TAG, "missed: ${card()}")
        shell("cmd notification disallow_listener app.bodi/app.bodi.NotesService")
    }

    @Test fun factsCanBeLookedUp() = kotlinx.coroutines.runBlocking<Unit> {
        val web = app.bodi.core.claims.WebLookup()
        val found = web.search("ponzi scheme", patient = true); val since = web.registered("example.com")
        Log.i(TAG, "found ${found.map { it.url }}, example.com since $since")
        assertTrue("$found", found.any { "wikipedia.org" in it.url && it.text.length > 100 }); assertTrue("$since", since != null)
        found.firstOrNull { it.text.isEmpty() }?.let { Log.i(TAG, "read ${it.url}: ${web.read(it.url)?.length} letters") }
    }

    @Test fun aWrongGeminiKeyIsExplained() {
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        waitFor("the home screen") { "Connect Claude or another AI" in appText() }
        press("Turn on"); waitFor("the services") { "OpenRouter" in appText() }
        press("Gemini"); waitFor("where to get a key") { "Get a Gemini key" in appText() }; photo("gemini")
        assertEquals("nothing of Bodi's covers its own buttons", 1, overlays().size)
        val box = nodes().first { it.isEditable }
        box.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, android.os.Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "not-a-real-key") })
        SystemClock.sleep(500); press("Save")
        waitFor("what went wrong", 60_000) { "Save anyway" in appText() }; photo("wrongkey")
        assertTrue(appText(), "key isn't being accepted" in appText() || "can't reach the internet" in appText())
        assertTrue("nothing is saved until the user says so", !App.of(context).settings.ready)
    }

    @Test fun theVoiceCanBeChanged() {
        SystemClock.sleep(4000); val all = test.let { var v = emptyList<app.bodi.core.assist.VoiceChoice>(); it.runOnMainSync { v = BodiService.running!!.voices() }; v }
        Log.i(TAG, "voices: $all")
        ask("change your voice"); waitFor("the answer") { (if (all.size > 1) "How's this one" else "only has one voice") in card() }
    }

    @Test fun survivesBeingTurned() {
        try {
            ask("open settings"); waitFor("Settings") { front().contains("settings") }
            turn(1); waitFor("the screen to turn") { context.displaySize().let { it.x > it.y } }; SystemClock.sleep(1500)
            ask("help"); waitFor("the card") { "read the screen" in card() }; SystemClock.sleep(500); photo("turned")
            val size = context.displaySize()
            for ((r, _) in overlays()) assertTrue("$r is off a $size screen", r.right <= size.x + 2 && r.bottom <= size.y + 2 && r.left >= -2 && r.top >= -2)
        } finally { turn(0); SystemClock.sleep(1000) }
    }

    private fun turn(quarter: Int) { shell("settings put system accelerometer_rotation 0"); shell("settings put system user_rotation $quarter") }

    private fun ask(words: String) = test.runOnMainSync { BodiService.running!!.typed(words) }
    private fun front() = ui.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive }?.root?.packageName?.toString() ?: ui.rootInActiveWindow?.packageName?.toString().orEmpty()
    private fun appText() = ui.windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.joinToString("\n") { textOf(it.root) }
    // The view inside says where it is; Android 11 can report a moved window at its old place.
    private fun overlays() = ui.windows.filter { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }.mapNotNull { it.root }.map { r -> android.graphics.Rect().also(r::getBoundsInScreen) to textOf(r) }
    private fun card() = overlays().joinToString("\n") { it.second }.replace("Bodi", "").trim().removeSuffix("Hide Hide this card").trim().removeSuffix("Stop").trim().removeSuffix("Type").trim()

    private fun textOf(n: AccessibilityNodeInfo?): String {
        if (n == null) return ""
        val own = listOfNotNull(n.text, n.contentDescription).joinToString(" ")
        return (0 until n.childCount).fold(own) { all, i -> all + "\n" + textOf(n.getChild(i)) }.trim()
    }

    private fun nodes(): List<AccessibilityNodeInfo> = ui.windows.mapNotNull { it.root }.flatMap(::under)
    private fun under(n: AccessibilityNodeInfo): List<AccessibilityNodeInfo> = listOf(n) + (0 until n.childCount).mapNotNull(n::getChild).flatMap(::under)
    private fun press(words: String) {
        // A card can show its words a moment before its buttons can be found.
        waitFor("the button $words", 5_000) {
            val found = nodes().filter { it.refresh() && (it.text?.toString() == words || it.contentDescription?.toString() == words) }
            found.any { f ->
                val up = generateSequence(f) { it.parent }.toList()
                (up.firstOrNull { it.isClickable }?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true).also { if (!it) Log.i(TAG, "can't press $words: " + up.joinToString(" < ") { n -> "${n.className} clickable=${n.isClickable}" }) }
            }
        }
    }

    private fun waitFor(what: String, ms: Long = 15_000, ready: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + ms
        while (!runCatching(ready).getOrDefault(false)) {
            if (SystemClock.uptimeMillis() > end) { photo("failed-" + what.filter { it.isLetter() }); throw AssertionError("Waited for $what. In front: ${front()}. Card: ${card()}. Screen: ${appText().take(500)}") }
            SystemClock.sleep(25)
            // Android 11 can go on giving a test the screen as it was. Setting this again makes it look afresh.
            ui.serviceInfo = ui.serviceInfo
        }
    }

    private inline fun timed(block: () -> Unit): Long { val t = SystemClock.uptimeMillis(); block(); return SystemClock.uptimeMillis() - t }
    private fun photo(name: String) { ui.takeScreenshot()?.let { b -> File(context.getExternalFilesDir(null), "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } } }
    private fun shell(c: String): String = ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(c)).bufferedReader().use { it.readText() }

    private companion object { const val TAG = "BodiTest" }
}
