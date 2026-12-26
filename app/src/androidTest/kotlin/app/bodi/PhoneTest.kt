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

    @Test fun answersAMessageAfterAYes() {
        shell("cmd notification allow_listener app.bodi/app.bodi.NotesService")
        try {
            waitFor("the message", 30_000) { if ("Are you home" !in card()) { ask("read my messages"); SystemClock.sleep(1500) }; "Are you home" in card() }; photo("message")
            assertTrue(card(), "Reply" in card())
            ask("reply"); waitFor("the question") { "What should I say" in card() }
            ask("nearly there"); waitFor("the check") { "Send “nearly there”" in card() }
            ask("yes"); waitFor("it to go") { "Sent to" in card() }; ask("stop")
        } finally { shell("cmd notification disallow_listener app.bodi/app.bodi.NotesService") }
    }

    @Test fun aLockedPhoneKeepsItsSecrets() {
        try {
            shell("locksettings set-pin 1234"); shell("input keyevent KEYCODE_SLEEP"); SystemClock.sleep(1500); shell("input keyevent KEYCODE_WAKEUP")
            waitFor("the lock") { BodiService.running!!.locked() }
            ask("what do you remember about me"); waitFor("a refusal") { "Unlock your phone first" in card() }; SystemClock.sleep(500); photo("locked")
            assertTrue("the card must not cover the keypad", overlays().maxBy { it.first.width() }.first.bottom < context.displaySize().y / 2)
            ask("what time is it"); waitFor("the time") { "It's" in card() }
        } finally { 
            waitFor("the phone to unlock", 60_000) {
                if (BodiService.running!!.locked()) { shell("input keyevent KEYCODE_WAKEUP"); shell("wm dismiss-keyguard"); SystemClock.sleep(1500); shell("input text 1234"); shell("input keyevent KEYCODE_ENTER"); SystemClock.sleep(1500) }
                !BodiService.running!!.locked()
            }
            shell("locksettings clear --old 1234")
            shell("input keyevent KEYCODE_HOME"); SystemClock.sleep(1000)
        }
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

    @Test fun writesATextButSendsNothingWithoutAYes() {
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
            assertTrue(question, "Send “running late” to Zainab?" in question)
            m.on(LiveEvent.Voice(tone(1500))); m.on(LiveEvent.Said("Send “running late” to Zainab?"))
            SystemClock.sleep(400); val before = m.sound; SystemClock.sleep(500)
            assertTrue("it listens while it talks: $before, ${m.sound}", m.sound > before); photo("live")
            m.on(LiveEvent.TurnOver); SystemClock.sleep(1500)
            assertTrue("nothing goes without a yes", "running late" !in shell("content query --uri content://sms/sent --projection body"))
            m.on(LiveEvent.Heard("Yes"))
            val end = m.does("answered", """{"answer":"yes"}"""); Log.i(TAG, "after the yes: $end")
            waitFor("the text to be sent") { "running late" in shell("content query --uri content://sms --projection body:type") .lines().filter { "type=1" !in it && "type=3" !in it }.joinToString() }
            m.does("goodbye"); waitFor("the end of the conversation") { quiet() }
            Log.i(TAG, "diary: " + Diary.read().joinToString(" | "))
            assertTrue("the diary keeps no words", Diary.read().none { "running late" in it })
        } finally { App.of(context).settings.lineStandIn = null; test.runOnMainSync { service.lendMicrophone(true); service.lendMicrophone(false) } }
    }

    @Test fun theCheckUpSaysWhatWorks() {
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); waitFor("the app") { "Set up" in appText() || "Just say" in appText() }
        press("Settings"); waitFor("the settings") { "Check Bodi" in appText() }; press("Check Bodi")
        waitFor("the results", 60_000) { "Seeing the screen: works" in appText() && "Share a report" in appText() }; photo("checkup"); press("Done")
    }

    private inner class Model : Line {
        @Volatile var sound = 0; private var out: (LiveEvent) -> Unit = {}; private var ids = 0
        private val results = java.util.concurrent.LinkedBlockingQueue<String>()
        fun on(e: LiveEvent) = out(e)
        fun does(name: String, json: String = "{}"): String {
            on(LiveEvent.Calls(listOf(LiveCall("c${ids++}", name, Json.parseToJsonElement(json) as JsonObject))))
            return results.poll(30, java.util.concurrent.TimeUnit.SECONDS) ?: throw AssertionError("No answer to $name. Card: ${card()}")
        }
        override fun open(setup: LiveSetup, on: (LiveEvent) -> Unit): Wire {
            out = on; on(LiveEvent.Ready)
            return object : Wire {
                override fun sound(pcm: ByteArray) { sound += pcm.size }
                override fun words(text: String) = Unit
                override fun picture(picture: app.bodi.core.action.Picture) = Unit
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
