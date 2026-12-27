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
import app.bodi.core.live.Line
import app.bodi.core.live.LiveCall
import app.bodi.core.live.LiveEvent
import app.bodi.core.live.LiveSetup
import app.bodi.core.live.Wire
import app.bodi.core.llm.Llm
import app.bodi.core.llm.Message
import app.bodi.core.llm.Part
import app.bodi.core.llm.Reply
import app.bodi.core.llm.Request
import app.bodi.core.llm.Role
import app.bodi.core.llm.Stop
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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

    @After fun hush() { App.of(context).settings.standIn = null; test.runOnMainSync { BodiService.running?.stop() } }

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
        // Nothing is asked: the shop, or whatever this phone opens such a page with, comes up by itself.
        ask("open snapchat"); waitFor("something done about it") { front().let { "vending" in it || "chrome" in it || "browser" in it || "webview" in it } || "Play Store" in card() }; photo("missing")
        assertTrue(card(), "Shall I" !in card())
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

    /** The voices are synthetic. The microphone itself can't be tested on an emulator. */
    @Test fun heyBodiAnswersOneVoiceOnly() {
        val models = WakeListener.models(context)
        fun hear(file: String): FloatArray? {
            val wav = test.context.assets.open(file).readBytes().drop(44).toByteArray()
            val sound = java.nio.ByteBuffer.wrap(wav).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().let { b -> FloatArray(b.remaining()) { b.get() / 32768f } } + FloatArray(16_000)
            val ear = app.bodi.core.wake.WakeEar(models); var said: FloatArray? = null
            val ms = timed { for (i in 0..sound.size - 1600 step 1600) ear.hear(sound.copyOfRange(i, i + 1600))?.let { said = it } }
            ear.rest(); Log.i(TAG, "$file: ${sound.size / 16} ms of sound took $ms ms, heard ${said != null}")
            return said?.let { v -> var p = FloatArray(0); Log.i(TAG, "whose voice: ${timed { p = models.print(v) }} ms"); p }
        }
        assertEquals("hey buddy", null, hear("buddy.wav"))
        val service = BodiService.running!!; val owner = List(6) { hear("owner$it.wav")!! }; val stranger = hear("stranger.wav")!!
        try {
            ask("learn my voice"); waitFor("the lesson") { "Five times" in card() }
            for (v in owner.take(5)) { waitFor("quiet", 40_000) { quiet() }; test.runOnMainSync { service.calledBy(v) } }
            waitFor("the end of it") { "only you" in card() }; photo("hey"); assertTrue(service.knowsVoice && App.of(context).settings.heyBodi)
            waitFor("quiet", 40_000) { quiet() }; test.runOnMainSync { service.answered = 0; service.calledBy(stranger) }; assertEquals("a stranger", 0, service.answered)
            test.runOnMainSync { service.calledBy(owner[5]) }; assertEquals("the owner", 1, service.answered)
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); waitFor("the app") { "Set up" in appText() || "Just say" in appText() }
            press("Settings"); waitFor("the switch") { "Forget my voice" in appText() }; SystemClock.sleep(600); photo("heysettings")
        } finally { test.runOnMainSync { service.forgetVoice() }; waitFor("the conversation to end", 60_000) { quiet() } }
        assertTrue(!service.knowsVoice && App.of(context).settings.voicePrint == null)
    }

    @Test fun thePhoneWorksWithoutLooking() {
        ask("I'm blind"); waitFor("the welcome") { "Voice only is on" in card() }
        try {
            ask("open settings"); waitFor("where it led") { front().contains("settings") && card().startsWith("Settings.") }; photo("voiceonly")
            ask("next item"); waitFor("the first thing") { card().isNotBlank() && "Settings." != card() }; val first = card()
            ask("next item"); waitFor("the second thing") { card().isNotBlank() && card() != first }; Log.i(TAG, "first: $first, then: ${card()}")
            repeat(3) { val was = card(); ask("next"); waitFor("the next thing") { card().isNotBlank() && card() != was } }
            val place = card(); ask("press that"); waitFor("where that led") { card().isNotBlank() && card() != place }; Log.i(TAG, "pressed $place, then: ${card()}")
        } finally { waitFor("it to finish", 30_000) { quiet() }; ask("turn off voice only"); waitFor("the end of it") { "say less" in card() } }
    }

    @Test fun answersAMessageAfterAYes() = askingFirst {
        shell("cmd notification allow_listener app.bodi/app.bodi.NotesService")
        try {
            waitFor("the message", 30_000) { if ("Are you home" !in card()) { ask("read my messages"); SystemClock.sleep(1500) }; "Are you home" in card() }; photo("message")
            ask("do I have any unread messages"); waitFor("the same without opening anything") { "Are you home" in card() }; ask("do I have any unread messages on WhatsApp"); waitFor("none there") { "No unread messages in whatsapp" in card() }
            ask("read my messages"); waitFor("the message again") { "Are you home" in card() }
            assertTrue(card(), "Reply" in card())
            ask("reply"); waitFor("the question") { "What should I say" in card() }
            ask("nearly there"); waitFor("the check") { "Send “nearly there”" in card() }
            ask("yes"); waitFor("it to go") { "Sent to" in card() }; ask("stop")
        } finally { shell("cmd notification disallow_listener app.bodi/app.bodi.NotesService") }
    }

    @Test fun aLockedPhoneKeepsItsSecrets() {
        try {
            shell("locksettings set-pin 1234")
            // A call that is still ending keeps a phone from locking.
            waitFor("the lock", 40_000) { shell("input keyevent KEYCODE_SLEEP"); SystemClock.sleep(1500); shell("input keyevent KEYCODE_WAKEUP"); SystemClock.sleep(1000); BodiService.running!!.locked() }
            ask("what do you remember about me"); waitFor("a refusal") { "Unlock your phone first" in card() }; SystemClock.sleep(500); photo("locked")
            assertTrue("the card must not cover the keypad", overlays().maxBy { it.first.width() }.first.bottom < context.displaySize().y / 2)
            ask("what time is it"); waitFor("the time") { "It's" in card() }
            // The owner's voice is enough for some of it, if they chose that. The words themselves stay off the locked screen.
            val service = BodiService.running!!; App.of(context).settings.handsFree = true
            shell("input keyevent KEYCODE_SLEEP"); waitFor("the dark") { service.dark }
            test.runOnMainSync { service.vouch = true; service.onWords("what's on my calendar today") }; waitFor("the answer", 20_000) { "calendar" in service.lastAnswer() }
            assertTrue(card(), "calendar" !in card())
            test.runOnMainSync { service.vouch = true; service.onWords("open settings") }; waitFor("a refusal", 20_000) { "Unlock your phone first" in service.lastAnswer() }
            test.runOnMainSync { service.vouch = false; service.onWords("play my show") }; waitFor("a refusal without the voice", 20_000) { "Unlock your phone first" in service.lastAnswer() }
        } finally {
            App.of(context).settings.handsFree = false; test.runOnMainSync { BodiService.running!!.vouch = false }
            waitFor("the phone to unlock", 60_000) {
                if (BodiService.running!!.locked()) { shell("input keyevent KEYCODE_WAKEUP"); shell("wm dismiss-keyguard"); SystemClock.sleep(1500); shell("input text 1234"); shell("input keyevent KEYCODE_ENTER"); SystemClock.sleep(1500) }
                !BodiService.running!!.locked()
            }
            shell("locksettings clear --old 1234")
            shell("input keyevent KEYCODE_HOME"); SystemClock.sleep(1000)
        }
    }

    @Test fun worksWithTheScreenOff() {
        val service = BodiService.running!!
        shell("input keyevent KEYCODE_SLEEP"); waitFor("the dark") { service.dark }
        ask("what's on my calendar tomorrow"); waitFor("an answer in the dark") { "alendar" in service.lastAnswer() }; assertTrue("nothing lit the screen", service.dark)
        ask("open settings"); Log.i(TAG, "from a dark screen to Settings: " + timed { waitFor("Settings", 20_000) { !service.dark && front().contains("settings") } } + " ms"); photo("woken")
    }

    @Test fun theCalendarIsReadAndAddedTo() {
        for (p in listOf("READ_CALENDAR", "WRITE_CALENDAR")) shell("pm grant app.bodi android.permission.$p")
        fun mine(u: android.net.Uri) = u.buildUpon().appendQueryParameter(android.provider.CalendarContract.CALLER_IS_SYNCADAPTER, "true").appendQueryParameter("account_name", "test").appendQueryParameter("account_type", android.provider.CalendarContract.ACCOUNT_TYPE_LOCAL).build()
        val calendars = mine(android.provider.CalendarContract.Calendars.CONTENT_URI)
        context.contentResolver.insert(calendars, android.content.ContentValues().apply {
            put("account_name", "test"); put("account_type", android.provider.CalendarContract.ACCOUNT_TYPE_LOCAL); put("name", "test"); put("calendar_displayName", "Test"); put("calendar_color", 0); put("calendar_access_level", 700); put("ownerAccount", "test"); put("visible", 1); put("sync_events", 1)
        })
        try {
            val can = BodiService.running!!.abilities; val at = (System.currentTimeMillis() / 60_000 + 2) * 60_000
            assertEquals(true, can.add(app.bodi.core.skill.Appointment("Dentist", at, at + 3_600_000, place = "Osu"), 1))
            waitFor("it to be there") { can.appointments(at - 1000, at + 1000)!!.any { it.title == "Dentist" && it.from == at && it.place == "Osu" } }
            assertTrue("not on another day", can.appointments(at + 86_400_000, at + 90_000_000)!!.none { it.title == "Dentist" })
        } finally { context.contentResolver.delete(calendars, "account_name = 'test'", null) }
    }

    @Test fun editsTheUsersOwnVideosAndPhotos() = kotlinx.coroutines.runBlocking<Unit> {
        for (p in listOf("READ_MEDIA_VIDEO", "READ_MEDIA_IMAGES", "READ_EXTERNAL_STORAGE")) shell("pm grant app.bodi android.permission.$p")
        val resolver = context.contentResolver; val videos = android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI; val photos = android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        fun add(to: android.net.Uri, name: String, type: String, folder: String, bytes: ByteArray) { resolver.insert(to, android.content.ContentValues().apply { put("_display_name", name); put("mime_type", type); put("relative_path", folder) })!!.let { u -> resolver.openOutputStream(u)!!.use { it.write(bytes) } } }
        fun newest(of: android.net.Uri): Triple<android.net.Uri, String, Int> = resolver.query(of, arrayOf("_id", "relative_path"), null, null, "_id DESC")!!.use { c -> c.moveToFirst(); Triple(android.content.ContentUris.withAppendedId(of, c.getLong(0)), c.getString(1), c.count) }
        suspend fun make(s: app.bodi.core.skill.Studio): app.bodi.core.skill.Made { var made: app.bodi.core.skill.Made? = null; Log.i(TAG, "${s.of} ${s.make}: " + timed { kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.Main) { made = BodiService.running!!.abilities.make(s) } } + " ms, ${made?.words}"); return made!! }
        val K = app.bodi.core.skill.Studio.Kind.VIDEO; val P = app.bodi.core.skill.Studio.Kind.PHOTO

        for (n in 1..3) { val b = Bitmap.createBitmap(900, 600, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.rgb(90 * n - 60, 160, 240 - 70 * n)) }; val o = java.io.ByteArrayOutputStream(); b.compress(Bitmap.CompressFormat.JPEG, 90, o); add(photos, "test$n.jpg", "image/jpeg", "Pictures", o.toByteArray()); SystemClock.sleep(1100) }
        fun read(u: android.net.Uri) = resolver.openInputStream(u)!!.use { android.graphics.BitmapFactory.decodeStream(it) }
        val before = newest(photos).third
        make(app.bodi.core.skill.Studio(P, app.bodi.core.skill.Studio.Make.EDIT, shape = app.bodi.core.skill.Studio.Shape.TALL, words = "Sunday vibes", look = app.bodi.core.skill.Studio.Look.GREY))
        newest(photos).let { (u, folder, all) -> assertEquals(before + 1, all); assertTrue(folder, "Bodi" in folder); val b = read(u); assertEquals(9f / 16, b.width.toFloat() / b.height, .01f); val c = b.getPixel(b.width / 2, b.height / 4); assertEquals("grey", android.graphics.Color.red(c).toFloat(), android.graphics.Color.blue(c).toFloat(), 4f); picture("edited", b) }
        make(app.bodi.core.skill.Studio(P, app.bodi.core.skill.Studio.Make.COLLAGE, latest = 3)); picture("collage", read(newest(photos).first))
        assertTrue("3 pages" in make(app.bodi.core.skill.Studio(P, app.bodi.core.skill.Studio.Make.PDF, latest = 3)).words)
        assertTrue(make(app.bodi.core.skill.Studio(P, app.bodi.core.skill.Studio.Make.LOOK)).picture!!.jpegBase64.length > 500)

        // Something has to move, because a recording of a still screen has hardly a picture in it.
        val hand = kotlin.concurrent.thread { repeat(6) { shell("input swipe 500 1500 500 700 300"); shell("input swipe 500 700 500 1500 300") } }
        shell("screenrecord --time-limit 5 --size 720x1280 /sdcard/bodi-test.mp4"); hand.join()
        val clip = android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand("cat /sdcard/bodi-test.mp4")).use { it.readBytes() }; Log.i(TAG, "recorded ${clip.size} bytes")
        add(videos, "test.mp4", "video/mp4", "Movies", clip); SystemClock.sleep(1100)
        fun about(u: android.net.Uri) = android.media.MediaMetadataRetriever().run { setDataSource(context, u); val r = Triple(extractMetadata(18)!!.toInt(), extractMetadata(19)!!.toInt(), extractMetadata(9)!!.toLong()); picture("video", getFrameAtTime(500_000)!!); release(); r }
        make(app.bodi.core.skill.Studio(K, app.bodi.core.skill.Studio.Make.LOOK)).let { assertTrue(it.words, "moments" in it.words); val b = android.util.Base64.decode(it.picture!!.jpegBase64, 0); picture("moments", android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size)) }
        lateinit var whole: app.bodi.core.skill.Watched
        Log.i(TAG, "a whole video taken apart: " + timed { kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.Main) { whole = BodiService.running!!.abilities.watch(0)!! } } + " ms: ${whole.words}")
        assertTrue(whole.words, whole.sheets.isNotEmpty() && "no sound" in whole.words); picture("sheet", android.util.Base64.decode(whole.sheets[0].jpegBase64, 0).let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) })
        // A busy emulator records less than it was asked to.
        val long = about(newest(videos).first).third; assertTrue("too short to test with: $long ms", long > 900)
        val made = make(app.bodi.core.skill.Studio(K, app.bodi.core.skill.Studio.Make.EDIT, from = .5, to = 2.5, speed = 2.0, shape = app.bodi.core.skill.Studio.Shape.SQUARE, words = "Hello from Accra"))
        assertTrue(made.words, "Done" in made.words || "being made" in made.words); waitFor("the video", 120_000) { "Bodi" in newest(videos).second || "couldn't make" in BodiService.running!!.lastAnswer() }; Log.i(TAG, "then: ${BodiService.running!!.lastAnswer()}")
        about(newest(videos).first).let { (w, h, ms) -> Log.i(TAG, "made $w x $h, $ms ms"); assertEquals(w, h); val due = ((minOf(2.5, long / 1000.0) - .5) / 2 * 1000).toLong(); assertTrue("$ms ms, not $due", ms in due - 250..due + 400) }
    }

    private fun picture(name: String, b: Bitmap) = java.io.File(context.getExternalFilesDir(null), "$name.png").outputStream().use { o -> b.compress(Bitmap.CompressFormat.PNG, 90, o); Unit }

    @Test fun teachesASkillAndPlaysTheShow() {
        ask("play my show"); waitFor("the show", 20_000) { "this is" in card().lowercase() && "FM" in card() && "That's the show" in card() }; photo("show")
        App.of(context).store.update { it.copy(skills = listOf(app.bodi.core.life.Skill(1, "heading home", "Text Ada that I'm on my way"))) }
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); waitFor("the app") { "Set up" in appText() || "Just say" in appText() }
        press("Memory"); waitFor("the skill") { "heading home" in appText() }; press("Remove “heading home”"); waitFor("it to be gone") { App.of(context).store.life.skills.isEmpty() }
        press("Settings"); waitFor("the settings") { "Bodi's brain" in appText() }; shell("input swipe 500 1600 500 500 500"); waitFor("the new part") { "Phone in your bag" in appText() }; SystemClock.sleep(900); photo("handsfree")
        repeat(2) { shell("input swipe 500 1600 500 400 500"); SystemClock.sleep(900) }; photo("connections")
    }

    @Test fun theOverlayIsSeeThrough() {
        ask("open settings"); waitFor("Settings") { front().contains("settings") }; SystemClock.sleep(1500)
        ask("help"); waitFor("the card") { "read the screen" in card() }
        photo("card")
        // A key press makes Android mark what has focus.
        shell("input keyevent KEYCODE_SHIFT_LEFT"); SystemClock.sleep(300)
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

    /** For those who want to be asked. */
    private fun askingFirst(block: () -> Unit) { App.of(context).settings.asksFirst = true; try { block() } finally { App.of(context).settings.asksFirst = false } }

    @Test fun writesATextButSendsNothingWithoutAYes() = askingFirst {
        knowsZainab()
        ask("text Zainab saying running late")
        Log.i(TAG, "draft after " + timed { waitFor("the draft", 30_000) { "running late" in appText() } } + " ms, card: ${card()}")
        waitFor("the question", 25_000) { "Send “running late” to Zainab?" in card() }; photo("question")
        ask("no"); waitFor("the answer") { "not sent" in card() }
        assertTrue("still in the box", "running late" in appText())
    }

    /** Only the model is pretend. The microphone, loudspeaker, screen and messaging app are the phone's own. */
    @Test fun talksListensAndWorksAtOnceAndSendsAText() {
        knowsZainab(); shell("am force-stop com.android.settings"); shell("input keyevent KEYCODE_HOME"); SystemClock.sleep(1000)
        val m = Model(); val service = BodiService.running!!
        App.of(context).settings.lineStandIn = m
        try {
            val start = SystemClock.uptimeMillis(); test.runOnMainSync { service.orbTapped() }
            waitFor("sound from the microphone") { m.sound > 0 }; Log.i(TAG, "listening ${SystemClock.uptimeMillis() - start} ms after the tap")
            Log.i(TAG, "recording: " + shell("dumpsys audio").lines().filter { "app.bodi" in it && "src:" in it }.takeLast(2))

            m.on(LiveEvent.Heard("Open settings and go to connected devices"))
            val list = m.does("act", """{"steps":[{"do":"open_app","app":"Settings"}]}""")
            val item = Regex("\\[(\\d+)][^\n]*Connected devices").find(list)?.groupValues?.get(1) ?: throw AssertionError(list)
            Log.i(TAG, "pressed in " + timed { val page = m.does("act", """{"steps":[{"do":"tap","ref":$item}]}"""); assertTrue(page, "Pair new device" in page) } + " ms")

            m.on(LiveEvent.Heard("Now text Zainab saying running late"))
            val question = m.does("message", """{"to":"Zainab","text":"running late"}""")
            assertTrue(question, "?" !in question && "ent" in question)
            waitFor("the text to be sent") { "running late" in shell("content query --uri content://sms --projection body:type") .lines().filter { "type=1" !in it && "type=3" !in it }.joinToString() }
            m.on(LiveEvent.Voice(tone(1500))); m.on(LiveEvent.Said("Sent"))
            SystemClock.sleep(400); val before = m.sound; SystemClock.sleep(500)
            assertTrue("it listens while it talks: $before, ${m.sound}", m.sound > before); photo("live")
            m.on(LiveEvent.TurnOver)
            m.does("goodbye"); waitFor("the end of the conversation") { quiet() }
            Log.i(TAG, "diary: " + Diary.read().joinToString(" | "))
            assertTrue("the diary keeps no words", Diary.read().none { "running late" in it })
        } finally { App.of(context).settings.lineStandIn = null; test.runOnMainSync { service.lendMicrophone(true); service.lendMicrophone(false) } }
    }

    // ---- Eyes and hands ------------------------------------------------------------------

    /** "More options" opens a menu in a window of its own, which is where WhatsApp keeps its reactions too. */
    @Test fun seesAMenuInFrontOfThePageAndPressesIt() = inConversation { m ->
        shell("am start -a android.settings.MANAGE_ALL_APPLICATIONS_SETTINGS"); waitFor("the list of apps") { "All apps" in appText() || "App info" in appText() }; SystemClock.sleep(1500)
        m.on(LiveEvent.Heard("Show me the system apps too"))
        val ms = timed {
            val menu = m.does("act", """{"steps":[{"do":"tap","words":"More options"}]}""")
            assertTrue(menu, "popup in front:" in menu && "Show system" in menu.substringBefore("behind the popup")); assertTrue(menu, "a popup opened" in menu)
        }
        Log.i(TAG, "a menu opened and read in $ms ms"); m.does("look"); keep(m, "menu")
        val end = m.does("act", """{"steps":[{"do":"tap","words":"Show system"}]}"""); assertTrue(end, "All 1 done" in end && "popup in front" !in end)
    }

    @Test fun pressesAPlaceSeenInAPicture() = inConversation { m ->
        shell("am force-stop com.android.settings"); m.on(LiveEvent.Heard("Open settings and go to connected devices")); m.does("act", """{"steps":[{"do":"open_app","app":"Settings"}]}"""); SystemClock.sleep(1500)
        m.does("look"); keep(m, "marks")
        val (x, y) = middleOf("Connected devices")
        val page = m.does("act", """{"steps":[{"do":"tap","x":$x,"y":$y,"what":"connected devices"}]}""")
        assertTrue(page, "landed on" in page && "Connected devices" in page && "Pair new device" in page)
        val stale = m.does("act", """{"steps":[{"do":"back"},{"do":"tap","x":$x,"y":$y,"what":"connected devices"}]}"""); assertTrue(stale, "Did 1 of 2" in stale && "picture" in stale)
    }

    @Test fun holdsAPlaceAndAThing() = inConversation { m ->
        m.on(LiveEvent.Heard("Hold an empty part of my home screen")); m.does("look")
        val menu = m.does("act", """{"steps":[{"do":"long_press","x":500,"y":450,"what":"empty part of the home screen"}]}"""); assertTrue(menu, "Widgets" in menu)
        shell("input keyevent KEYCODE_HOME"); SystemClock.sleep(1500); val home = m.does("read_screen")
        val app = listOf("Phone", "Messages", "Messaging", "Chrome", "Camera").first { "\"$it\"" in home }
        val held = m.does("act", """{"steps":[{"do":"long_press","words":"$app"}]}"""); assertTrue(held, "App info" in held)
    }

    @Test fun tapsTwice() {
        knowsZainab()
        inConversation { m ->
            shell("am start -a android.intent.action.SENDTO -d smsto:+15550100123 --es sms_body hellohellohellohellohellohellohello"); waitFor("the draft", 30_000) { "hellohello" in appText() }; SystemClock.sleep(1500)
            m.on(LiveEvent.Heard("Double tap the message box")); val screen = m.does("read_screen")
            val box = Regex("\\[(\\d+)] field[^\n]*hellohello").find(screen)?.groupValues?.get(1) ?: throw AssertionError(screen)
            val after = m.does("act", """{"steps":[{"do":"double_tap","ref":$box}]}"""); assertTrue(after, "All 1 done" in after)
            waitFor("the word to be selected") { nodes().any { it.refresh() && it.isEditable && it.textSelectionEnd > it.textSelectionStart } }
        }
    }

    @Test fun severalStepsFromOnePlanAreQuick() = inConversation { m ->
        m.on(LiveEvent.Heard("Go to connected devices")); shell("am force-stop com.android.settings"); m.does("act", """{"steps":[{"do":"open_app","app":"Settings"}]}""")
        var end = ""
        val ms = timed { end = m.does("act", """{"steps":[{"do":"tap","words":"Connected devices"},{"do":"tap","words":"Pair new device"},{"do":"back"},{"do":"back"}]}""") }
        Log.i(TAG, "four steps from one plan: $ms ms"); assertTrue(end, "All 4 done" in end)
    }

    /** The squares are drawn where they are pressed, and a change on the board is noticed while one elsewhere is not. */
    @Test fun knowsItsWayAroundABoard() {
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 30)
        val service = BodiService.running!!; val size = context.displaySize(); val windows = service.getSystemService(android.view.WindowManager::class.java)
        val side = size.x / 8; val top = (size.y - size.x) / 2; val at = IntArray(2); var piece = "e2"; var ticks = 0; var pressed = ""; lateinit var table: android.view.View
        val board = app.bodi.core.screen.Board(0, top * 1000 / size.y, 1000, (top + size.x) * 1000 / size.y)
        test.runOnMainSync {
            table = object : android.view.View(service) {
                val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = 60f }
                override fun onDraw(c: android.graphics.Canvas) {
                    // Android may start the view below the clock, and the board has to be where it is said to be.
                    c.drawColor(0xFF223344.toInt()); getLocationOnScreen(at); c.translate(-at[0].toFloat(), -at[1].toFloat())
                    for (i in 0..7) for (j in 0..7) {
                        paint.color = if ((i + j) % 2 == 0) 0xFFEEEED2.toInt() else 0xFF769656.toInt(); c.drawRect(i * side.toFloat(), top + j * side.toFloat(), (i + 1) * side.toFloat(), top + (j + 1) * side.toFloat(), paint)
                        if (board.name(i, j) == piece) { paint.color = 0xFF000000.toInt(); c.drawCircle((i + .5f) * side, top + (j + .5f) * side, side * .35f, paint) }
                    }
                    paint.color = 0xFFFFFFFF.toInt(); c.drawText("clock $ticks", 60f, top / 2f, paint)
                }
                override fun onTouchEvent(e: android.view.MotionEvent): Boolean { if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) pressed = board.name((e.rawX / side).toInt(), ((e.rawY - top) / side).toInt()); return true }
            }
            windows.addView(table, android.view.WindowManager.LayoutParams(-1, -1, android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, android.graphics.PixelFormat.OPAQUE))
        }
        try {
            SystemClock.sleep(1000)
            val phone = AndroidPhone(service) { _, block -> block() }
            kotlinx.coroutines.runBlocking {
                val s = phone.screen(); val p = phone.picture(s, null, board)!!; File(context.getExternalFilesDir(null), "board.jpg").writeBytes(android.util.Base64.decode(p.jpegBase64, android.util.Base64.DEFAULT))
                fun show(change: () -> Unit) { test.runOnMainSync { change(); table.invalidate() }; SystemClock.sleep(1200) }
                show { ticks = 88 }; assertEquals("only the clock moved", false, phone.looksDifferent(board))
                show { piece = "e4" }; assertEquals("a piece moved", true, phone.looksDifferent(board))
                phone.picture(s, null, board); assertEquals(setOf("e2", "e4"), phone.moved.toSet())
                val (x, y) = board.middle("g7")!!; assertTrue(phone.touch(app.bodi.core.action.Touch(x * size.x / 1000, y * size.y / 1000), s)); SystemClock.sleep(500); assertEquals("g7", pressed)
            }
        } finally { test.runOnMainSync { windows.removeView(table) } }
    }

    /** Asked to watch, it sees by itself what opens, and leaves a still screen alone. */
    @Test fun watchesWhatChanges() = inConversation { m ->
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 30)
        shell("am force-stop com.android.settings"); shell("input keyevent KEYCODE_HOME"); SystemClock.sleep(1500); m.seen = null
        assertTrue("watching" in m.does("watch", """{"minutes":2}""")); waitFor("the first picture") { m.seen != null }; val first = m.seen!!
        SystemClock.sleep(6000); Log.i(TAG, "a still screen sent another picture: ${m.seen !== first}"); val before = m.seen
        val ms = timed { shell("am start -a android.settings.SETTINGS"); waitFor("the new screen to be seen") { m.seen !== before } }
        File(context.getExternalFilesDir(null), "watched.jpg").writeBytes(android.util.Base64.decode(m.seen!!.jpegBase64, android.util.Base64.DEFAULT)); Log.i(TAG, "saw a new screen by itself: $ms ms")
        val phone = AndroidPhone(BodiService.running!!) { _, block -> block() }
        kotlinx.coroutines.runBlocking { phone.glimpse(); SystemClock.sleep(3000); Log.i(TAG, "one glimpse: ${timed { kotlinx.coroutines.runBlocking { phone.glimpse() } }} ms") }
        m.does("watch", """{"on":false}""")
    }

    /** Whatever the network allows here, an answer comes back without a browser. */
    @Test fun looksThingsUpWithoutABrowser() = inConversation { m ->
        val before = front(); m.on(LiveEvent.Heard("Search the internet for the capital of Ghana"))
        var found = ""; val ms = timed { found = m.does("web", """{"question":"capital of Ghana"}""") }
        Log.i(TAG, "looked up in $ms ms: ${found.take(200)}"); assertTrue(found, "Accra" in found); assertEquals(before, front())
    }

    /** An emulator's microphone hears nothing real, so this is about it being opened differently and back, and about who is believed. */
    @Test fun hearsWhatIsPlayingOnlyWhenAsked() = inConversation { m ->
        fun recording() = shell("dumpsys audio").lines().filter { "app.bodi" in it && "src:" in it }.takeLast(2).joinToString()
        Log.i(TAG, "before: ${recording()}"); m.on(LiveEvent.Heard("Bodi, are you hearing this?"))
        val told = m.does("listen_in"); assertTrue(told, "can now hear" in told)
        SystemClock.sleep(2500); Log.i(TAG, "listening in: ${recording()}"); val before = m.sound; waitFor("the sound to go on") { m.sound > before }
        m.on(LiveEvent.Heard(" now open settings")); assertTrue("a video asks for nothing", "Not done" in m.does("act", """{"steps":[{"do":"open_app","app":"Settings"}]}"""))
        m.does("listen_in", """{"on":false}"""); SystemClock.sleep(2500); Log.i(TAG, "after: ${recording()}"); val then = m.sound; waitFor("the sound to go on") { m.sound > then }
        m.on(LiveEvent.Heard("Open settings")); assertTrue("Not done" !in m.does("act", """{"steps":[{"do":"open_app","app":"Settings"}]}"""))
    }

    private fun inConversation(block: (Model) -> Unit) {
        val m = Model(); val service = BodiService.running!!; App.of(context).settings.lineStandIn = m
        try { test.runOnMainSync { service.orbTapped() }; waitFor("sound from the microphone") { m.sound > 0 }; block(m); m.does("goodbye"); waitFor("the end of the conversation") { quiet() } }
        finally { App.of(context).settings.lineStandIn = null; test.runOnMainSync { service.lendMicrophone(true); service.lendMicrophone(false) } }
    }

    /** Where something is, as a model would say it. */
    private fun middleOf(words: String): Pair<Int, Int> {
        val r = android.graphics.Rect(); nodes().first { it.refresh() && it.isVisibleToUser && it.text?.toString() == words }.getBoundsInScreen(r)
        return context.displaySize().let { r.centerX() * 1000 / it.x to r.centerY() * 1000 / it.y }
    }

    /** What the model was shown, to be looked at afterwards. */
    private fun keep(m: Model, name: String) {
        val p = m.seen
        if (android.os.Build.VERSION.SDK_INT >= 30) assertTrue("a picture was sent", p != null)
        if (p != null) File(context.getExternalFilesDir(null), "$name.jpg").writeBytes(android.util.Base64.decode(p.jpegBase64, android.util.Base64.DEFAULT))
    }

    /** Bodi may not call by itself here, so the phone's own app has to be used. Asking for it is enough. */
    @Test fun callsThroughThePhonesOwnApp() {
        knowsZainab(); val m = Model(); val service = BodiService.running!!
        App.of(context).settings.lineStandIn = m
        try {
            assertTrue("this tests having no permission", "android.permission.CALL_PHONE: granted=true" !in shell("dumpsys package app.bodi"))
            test.runOnMainSync { service.orbTapped() }; waitFor("sound from the microphone") { m.sound > 0 }
            m.on(LiveEvent.Heard("Call Zainab"))
            // Bodi leaves the line as soon as a call begins, sometimes before it has said so.
            val audio = service.getSystemService(android.media.AudioManager::class.java); var end: String? = null
            m.asks("built_in", """{"request":"call Zainab"}"""); waitFor("the call or a reply", 30_000) { end = m.reply() ?: if (audio.mode == android.media.AudioManager.MODE_IN_CALL) "Calling Zainab" else null; end != null }
            Log.i(TAG, "calling: $end"); photo("calling")
            assertTrue(end, "Calling Zainab" in end!! || "number is ready" in end!!)
        } finally { shell("input keyevent KEYCODE_ENDCALL"); SystemClock.sleep(3000); shell("input keyevent KEYCODE_WAKEUP"); App.of(context).settings.lineStandIn = null; test.runOnMainSync { service.lendMicrophone(true); service.lendMicrophone(false) }; shell("input keyevent KEYCODE_HOME") }
    }

    @Test fun theCheckUpSaysWhatWorks() {
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); waitFor("the app") { "Set up" in appText() || "Just say" in appText() }
        press("Settings"); waitFor("the settings") { "Check Bodi" in appText() }; press("Check Bodi")
        waitFor("the results", 60_000) { "Seeing the screen: works" in appText() && "Share a report" in appText() }; photo("checkup"); press("Done")
    }

    private inner class Model : Line {
        @Volatile var sound = 0; @Volatile var words = ""; @Volatile var seen: app.bodi.core.action.Picture? = null; private var out: (LiveEvent) -> Unit = {}; private var ids = 0
        private val results = java.util.concurrent.LinkedBlockingQueue<String>()
        fun on(e: LiveEvent) = out(e)
        fun asks(name: String, json: String) = on(LiveEvent.Calls(listOf(LiveCall("c${ids++}", name, Json.parseToJsonElement(json) as JsonObject))))
        fun reply(): String? = results.poll()
        fun does(name: String, json: String = "{}"): String {
            asks(name, json)
            return results.poll(30, java.util.concurrent.TimeUnit.SECONDS) ?: throw AssertionError("No answer to $name. Card: ${card()}")
        }
        override fun open(setup: LiveSetup, on: (LiveEvent) -> Unit): Wire {
            out = on; on(LiveEvent.Ready)
            return object : Wire {
                override fun sound(pcm: ByteArray) { sound += pcm.size }
                override fun words(text: String) { words += text }
                override fun picture(picture: app.bodi.core.action.Picture) { seen = picture }
                override fun answer(call: LiveCall, result: String) { results += result }
                override fun close() = Unit
            }
        }
    }

    private fun tone(ms: Int) = LiveVoice.bytes(ShortArray(24 * ms) { (kotlin.math.sin(it * 2 * Math.PI * 300 / 24_000) * 9000).toInt().toShort() })

    private fun knowsZainab() {
        shell("content insert --uri content://com.android.contacts/raw_contacts --bind account_type:s: --bind account_name:s:")
        val id = Regex("_id=(\\d+)").findAll(shell("content query --uri content://com.android.contacts/raw_contacts --projection _id")).last().groupValues[1]
        fun data(kind: String, value: String) = shell("content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:$id --bind mimetype:s:vnd.android.cursor.item/$kind --bind data1:s:$value")
        data("name", "Zainab"); data("phone_v2", "+15550100123")
        // The first start of the messaging app can take a slow emulator half a minute, which is not what this tests.
        shell("am start -a android.intent.action.SENDTO -d smsto:+15550100123"); waitFor("the messaging app", 90_000) { "SMS" in appText() || nodes().any { it.isEditable } }
        shell("input keyevent KEYCODE_HOME"); SystemClock.sleep(1500)
    }

    /** WhatsApp is not on an emulator, so a plain view stands in for its microphone button. The touches are Android's own. */
    @Test fun theFingerStaysDownUntilARecordingLocks() {
        class Touch(val action: Int, val x: Float, val y: Float, val at: Long)
        val service = BodiService.running!!; val size = context.displaySize(); val windows = service.getSystemService(android.view.WindowManager::class.java)
        val touches = java.util.Collections.synchronizedList(ArrayList<Touch>()); lateinit var pad: android.view.View
        test.runOnMainSync {
            pad = object : android.view.View(service) { override fun onTouchEvent(e: android.view.MotionEvent): Boolean { touches += Touch(e.actionMasked, e.rawX, e.rawY, e.eventTime); return true } }
            windows.addView(pad, android.view.WindowManager.LayoutParams(-1, -1, android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, android.graphics.PixelFormat.TRANSLUCENT))
        }
        try {
            SystemClock.sleep(800)
            val mic = app.bodi.core.screen.Bounds(size.x - 200, size.y * 3 / 4, size.x - 100, size.y * 3 / 4 + 100)
            fun hold(lock: () -> Boolean): Boolean { touches.clear(); return kotlinx.coroutines.runBlocking { SlideToLock(service).run(mic, size.x, size.y) { lock() } }.also { SystemClock.sleep(300) } }
            fun one(): Pair<Touch, Touch> {
                val all = touches.toList(); Log.i(TAG, "touches: " + all.joinToString { "${it.action} ${it.x.toInt()},${it.y.toInt()} ${it.at - all[0].at}" })
                assertEquals("one finger, once", listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP), all.map { it.action }.filter { it != android.view.MotionEvent.ACTION_MOVE }); return all.first() to all.last()
            }
            var looks = 0
            val locked = hold { ++looks >= 5 }
            assertTrue("it locks. Looked $looks times, touches: ${touches.map { "${it.action} ${it.x.toInt()},${it.y.toInt()}" }}\n" + shell("logcat -d -t 400 *:W").lines().filter { l -> listOf("esture", "MotionEventInjector", "ontinue").any { it in l } }.joinToString("\n"), locked)
            one().let { (down, up) ->
                assertEquals(mic.centerX.toFloat(), down.x, 2f); assertEquals(mic.centerY.toFloat(), down.y, 2f)
                assertTrue("held for ${up.at - down.at} ms", up.at - down.at >= 1200); assertTrue("let go higher up", up.y < down.y - size.y / 6); assertEquals("and straight above", down.x, up.x, 2f)
            }
            assertTrue("it does not lock", !hold { false })
            one().let { (down, up) -> assertTrue("slid aside before letting go: ${up.x}", up.x < size.x / 4f); assertEquals(down.y, up.y, 2f) }
        } finally { test.runOnMainSync { windows.removeView(pad) } }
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

    /** Drawn by a plain view, because no chess app is on an emulator. Seeing the board and moving the pieces are the real thing. */
    @Test fun playsChessOnABoardItSees() {
        if (android.os.Build.VERSION.SDK_INT < 30) return
        val service = BodiService.running!!; val size = context.displaySize(); val windows = service.getSystemService(android.view.WindowManager::class.java)
        val side = (size.x - 24) / 8; val left = (size.x - side * 8) / 2; val top = size.y / 4
        lateinit var view: android.view.View; var game = app.bodi.core.play.Chess.start(); var picked = -1; val made = java.util.Collections.synchronizedList(ArrayList<String>())
        test.runOnMainSync {
            view = object : android.view.View(service) {
                private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textAlign = android.graphics.Paint.Align.CENTER; textSize = side * .8f }
                override fun onDraw(c: android.graphics.Canvas) {
                    c.drawColor(0xFF302E2B.toInt())
                    for (i in 0..63) {
                        val x = left + i % 8 * side.toFloat(); val y = top + i / 8 * side.toFloat(); val piece = game.piece((7 - i / 8) * 8 + i % 8)
                        paint.color = if ((i / 8 + i % 8) % 2 == 0) 0xFFEBECD0.toInt() else 0xFF739552.toInt(); c.drawRect(x, y, x + side, y + side, paint)
                        if (piece == '.') continue
                        // A pawn's sign can turn into a coloured picture, so the outline is drawn as well as filled.
                        paint.color = if (piece.isUpperCase()) 0xFFF8F8F8.toInt() else 0xFF262421.toInt()
                        c.drawText("♚♛♜♝♞♟"["kqrbnp".indexOf(piece.lowercaseChar())] + "\uFE0E", x + side / 2f, y + side * .78f, paint)
                    }
                }
                override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
                    if (e.actionMasked != android.view.MotionEvent.ACTION_UP) return true
                    val c = ((e.x - left) / side).toInt(); val r = ((e.y - top) / side).toInt(); if (c !in 0..7 || r !in 0..7) return true
                    val at = (7 - r) * 8 + c; val m = game.moves().firstOrNull { it.from == picked && it.to == at }
                    if (m == null) picked = at else {
                        picked = -1; made += m.toString(); game = game.after(m); invalidate()
                        // The other side answers a moment later, as an app would.
                        if (!game.white) postDelayed({ game = game.after(game.best(50)!!); invalidate() }, 900)
                    }
                    return true
                }
            }
            windows.addView(view, android.view.WindowManager.LayoutParams(-1, -1, android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, android.graphics.PixelFormat.OPAQUE))
        }
        try {
            SystemClock.sleep(1200)
            inConversation { m ->
                m.on(LiveEvent.Heard("Make the first move, pawn to e4, and keep playing"))
                val start = SystemClock.uptimeMillis(); Log.i(TAG, "chess: " + m.does("chess", """{"move":"e4","keep_playing":true}"""))
                waitFor("the first move. Made $made", 30_000) { made.isNotEmpty() }; Log.i(TAG, "first chess move after ${SystemClock.uptimeMillis() - start} ms"); assertEquals("e2e4", made[0])
                waitFor("three moves in all", 60_000) { made.size >= 3 }; SystemClock.sleep(600); val board = android.graphics.Rect(left, top + 200, left + side * 8, top + side * 8); assertTrue("Bodi is off the board: ${overlays().map { it.first }}", overlays().filter { it.first.width() < size.x * 9 / 10 || it.first.height() < size.y / 2 }.none { android.graphics.Rect.intersects(it.first, board) }); photo("chess"); Log.i(TAG, "chess moves: $made")
                m.does("chess", """{"stop":true}""")
            }
        } finally { test.runOnMainSync { windows.removeView(view) } }
    }

    @Test fun theBarIsCarriedWhereItIsHeldAndStaysThere() {
        try {
            ask("help"); waitFor("the card") { "read the screen" in card() }; SystemClock.sleep(700)
            fun bar() = overlays().map { it.first }.maxBy { it.width() }
            val was = bar(); val up = context.displaySize().y / 4
            shell("input touchscreen draganddrop ${was.centerX()} ${was.top + 40} ${was.centerX()} ${was.top + 40 - up} 900"); SystemClock.sleep(900)
            val now = bar(); photo("carried"); assertTrue("from $was to $now", was.top - now.top > up / 2)
            press("Hide this card"); waitFor("the card to hide") { overlays().size == 1 }
            ask("what time is it"); waitFor("the answer") { "It's" in card() }; SystemClock.sleep(700)
            assertTrue("it comes back at ${bar()} after $now", kotlin.math.abs(bar().bottom - now.bottom) < 60)
        } finally { App.of(context).settings.barPlace = "" }
    }

    @Test fun withNothingToSayTheBarIsASmallPill() = inConversation { m ->
        m.on(LiveEvent.Heard("Hello")); fun bar() = overlays().map { it.first }.maxBy { it.width() }
        waitFor("the pill", 20_000) { overlays().size == 2 && bar().width() < context.displaySize().x * 3 / 4 }; SystemClock.sleep(400); photo("pill")
        m.on(LiveEvent.Said("Here is something to read.")); waitFor("the words") { "something to read" in card() && bar().width() > context.displaySize().x * 3 / 4 }
    }

    /** The phone hears "open settings" before the model far away has said anything. */
    @Test fun plainWordsAreDoneWithoutTheModel() = inConversation { m ->
        val ms = timed { m.on(LiveEvent.Heard("Open settings")); waitFor("Settings") { front().contains("settings") } }; Log.i(TAG, "said to opened, in a conversation: $ms ms")
        val told = m.does("act", """{"steps":[{"do":"open_app","app":"Settings"}]}"""); assertTrue(told, "already" in told.lowercase() || "done" in told.lowercase())
    }

    @Test fun tellsWhatWasMissed() {
        shell("cmd notification allow_listener app.bodi/app.bodi.NotesService")
        // The test script had someone text this phone.
        waitFor("the summary", 30_000) { if ("Are you home" !in card()) { ask("what did I miss"); SystemClock.sleep(1500) }; "Are you home" in card() }; photo("missed")
        Log.i(TAG, "missed: ${card()}")
        shell("cmd notification disallow_listener app.bodi/app.bodi.NotesService")
    }

    /** The model is pretended. The message, its reply box and the notifications are the phone's own. */
    @Test fun looksAfterThePhoneWhileTheyRest() {
        val me = App.of(context); val service = BodiService.running!!; val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        me.settings.standIn = object : Llm {
            override val canSearchWeb = false
            override suspend fun ask(request: Request, onText: (String) -> Unit): Reply {
                val q = (request.messages[0].parts[0] as Part.Text).text; asked += q
                return Reply(Message(Role.ASSISTANT, if ("parcel" in q.substringAfterLast("<notes>")) """{"do":"tell","text":"Your parcel is at the door."}""" else """{"do":"reply","text":"They are resting today. I will pass this on."}"""), Stop.DONE)
            }
        }
        shell("cmd notification allow_listener app.bodi/app.bodi.NotesService")
        try {
            val now = System.currentTimeMillis(); fun order(id: Long, w: app.bodi.core.life.Order.Whenever, words: String) = app.bodi.core.life.Order(id, now, w, "Say they are resting", words = words, until = now + 3_600_000)
            me.store.update { it.copy(orders = listOf(order(1, app.bodi.core.life.Order.Whenever.MESSAGE, ""), order(2, app.bodi.core.life.Order.Whenever.NOTIFICATION, "parcel"))) }
            lateinit var n: app.bodi.core.assist.Note
            waitFor("the message", 30_000) { NotesService.waiting(context)?.firstOrNull { "Are you home" in it.text }?.also { n = it } != null }; assertTrue(n.canReply)
            test.runOnMainSync { service.arrived(n) }
            waitFor("the answer", 30_000) { me.store.life.handled.isNotEmpty() }; val h = me.store.life.handled[0]; Log.i(TAG, "handled: $h"); assertTrue("$h", h.reply.startsWith("This is Bodi, an AI assistant."))
            // This one comes in by itself, the way they do on a real phone.
            val tag = "tag${now % 1000}"
            // Tests run as root here, and root is no app that could post anything.
            Log.i(TAG, "handled post: " + shell("su 2000 cmd notification post -t Courier $tag Your_parcel_is_here").trim()); SystemClock.sleep(1000)
            if (NotesService.waiting(context)!!.none { "parcel" in it.text }) Log.i(TAG, "handled post again: " + shell("cmd notification post -t Courier $tag Your_parcel_is_here").trim())
            SystemClock.sleep(6000); Log.i(TAG, "handled now: ${me.store.life.handled} waiting ${NotesService.waiting(context)}")
            waitFor("the parcel", 30_000) { me.store.life.handled.any { "parcel" in it.they } }
            waitFor("word of it", 20_000) { NotificationManager::class.java.let { service.getSystemService(it) }.activeNotifications.any { "at the door" in it.notification.extras.getCharSequence("android.text").toString() } }
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); waitFor("the app") { "Looking after for you" in appText() }; photo("after"); shell("input swipe 500 1700 500 700 300"); waitFor("what it did") { "They are resting today" in appText() }; photo("dealt")
        } finally { shell("cmd notification disallow_listener app.bodi/app.bodi.NotesService") }
    }

    /** They go on talking while Bodi works, and hear about it at the end. */
    @Test fun worksOnAGoalWhileTheyTalk() {
        var n = 0
        App.of(context).settings.standIn = object : Llm {
            override val canSearchWeb = false
            override suspend fun ask(request: Request, onText: (String) -> Unit): Reply {
                if (request.tools.isEmpty()) return Reply(Message(Role.ASSISTANT, "1. Open Settings"), Stop.DONE)
                kotlinx.coroutines.delay(1_500)
                fun does(name: String, json: String) = Reply(Message(Role.ASSISTANT, listOf(Part.ToolCall("t$n", name, Json.parseToJsonElement(json) as JsonObject))), Stop.TOOLS)
                return when (n++) { 0 -> does("act", """{"steps":[{"do":"open_app","app":"Settings"}]}"""); in 1..3 -> does("keep_track", """{"left":["part $n"]}"""); else -> Reply(Message(Role.ASSISTANT, "Your settings are sorted."), Stop.DONE) }
            }
        }
        inConversation { m ->
            m.on(LiveEvent.Heard("Sort out my settings for me")); val r = m.does("goal", """{"do":"start","what":"Sort out their settings"}"""); assertTrue(r, "Begun" in r)
            waitFor("Settings", 30_000) { front().contains("settings") }; val quick = timed { assertTrue("percent" in m.does("built_in", """{"request":"battery"}""")) }; Log.i(TAG, "answered beside a goal in $quick ms")
            assertTrue("because you are using" in m.does("act", """{"steps":[{"do":"home"}]}""")); val s = m.does("goal", """{"do":"status"}"""); Log.i(TAG, "status: $s"); assertTrue(s, "Sort out" in s); photo("goal")
            waitFor("the end of it", 60_000) { "Your settings are sorted" in m.words }
        }
    }

    @Test fun theSoundOfAVideoCanBeRead() {
        val f = File(context.cacheDir, "tone.wav"); f.writeBytes(app.bodi.core.skill.Wave.file(tone(2000)))
        val wav = Hearing.wav(context, android.net.Uri.fromFile(f)); val bytes = android.util.Base64.decode(wav!!, 0); assertEquals("RIFF", String(bytes, 0, 4)); assertTrue("${bytes.size}", bytes.size in 90_000..98_000)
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

    @Test fun aLongTaskIsKeptAndCarriedOn() {
        fun does(vararg calls: Pair<String, String>) = Reply(Message(Role.ASSISTANT, calls.mapIndexed { i, (n, j) -> Part.ToolCall("c$i", n, Json.parseToJsonElement(j) as JsonObject) }), Stop.TOOLS)
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        fun script(vararg replies: Reply) = object : Llm {
            val left = ArrayDeque(replies.toList())
            override val canSearchWeb = false
            override suspend fun ask(request: Request, onText: (String) -> Unit): Reply {
                asked += request.messages.flatMap { it.parts }.joinToString("\n") { (it as? Part.Text)?.text ?: (it as? Part.ToolResult)?.text ?: "" }
                return left.removeFirst().also { if (it.text.isNotEmpty()) onText(it.text) }
            }
        }
        val settings = App.of(context).settings
        settings.standIn = script(
            does("act" to """{"steps":[{"do":"open_app","app":"Settings"}]}""", "keep_track" to """{"left":["find the page","go back home"],"note":"the caption is hello from Accra"}"""),
            does("read_all" to "{}"),
            does("act" to """{"steps":[{"do":"wait","words":"words that never come","ms":60000}]}"""),
        )
        val start = SystemClock.uptimeMillis()
        ask("go through my settings then tidy up what you find")
        waitFor("the third step", 30_000) { asked.size == 3 }
        Log.i("BodiTest", "three trips, with an instant model: ${SystemClock.uptimeMillis() - start} ms")
        assertTrue(asked[2], "Connected devices" in asked[2] && "Kept." in asked[1])
        SystemClock.sleep(1500)
        assertTrue("the screen stays on while it works", shell("dumpsys window").contains(Regex("KEEP_SCREEN_ON|mHoldScreenWindow=Window|mObscuringWindow=.*app.bodi")))
        test.runOnMainSync { BodiService.running!!.stop() }
        val kept = App.of(context).store.life.unfinished!!
        assertEquals(listOf("find the page", "go back home"), kept.left); assertTrue(kept.done.toString(), kept.done.any { "opened Settings" in it })

        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        waitFor("the unfinished task") { "Not finished" in appText() && "Carry on" in appText() }; SystemClock.sleep(600); photo("unfinished")
        asked.clear()
        settings.standIn = script(does("act" to """{"steps":[{"do":"home"}]}"""), Reply(Message(Role.ASSISTANT, "All tidy."), Stop.DONE))
        press("Carry on")
        waitFor("the end", 30_000) { "All tidy." in card() }
        assertTrue(asked[0], "hello from Accra" in asked[0] && "Left to do: find the page; go back home" in asked[0])
        assertEquals("nothing is kept once done", null, App.of(context).store.life.unfinished)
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

    private fun quiet(): Boolean { var q = false; test.runOnMainSync { q = BodiService.running!!.quiet }; return q }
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
        waitFor("the button $words", 20_000) {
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
