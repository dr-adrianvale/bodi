package app.bodi.core

import app.bodi.core.action.*
import app.bodi.core.agent.Knowhow
import app.bodi.core.life.*
import app.bodi.core.live.*
import app.bodi.core.safety.PrivateApps
import app.bodi.core.screen.ScreenSnapshot
import app.bodi.core.screen.UiNode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Whole conversations, with a pretend Gemini that behaves as its documents say the real one does. */
@OptIn(ExperimentalCoroutinesApi::class)
class ConversationTest {
    @get:Rule val tmp = TemporaryFolder()

    private val home = screen("com.android.launcher3", node(0, "Gmail"), app = "Launcher")
    private val chats = screen("com.whatsapp", node(0, "Search"), node(1, "Ada Boateng"), node(2, "Kofi"), node(3, "Zainab"), node(4, "New chat"), app = "WhatsApp")
    private fun chat(name: String, draft: String = "") = screen("com.whatsapp", node(0, name, "Text", "com.whatsapp:id/conversation_contact_name", click = false, y = 50), node(1, "See you at six?", "Text", click = false),
        node(2, draft, "EditText", "com.whatsapp:id/entry", edit = true, hint = "Message", focused = true), node(3, "", "ImageButton", "com.whatsapp:id/send", desc = "Send"), node(4, "Voice call"), app = "WhatsApp")
    /** Next to nothing to read. */
    private fun snap(where: String) = screen("com.snapchat.android", node(0, "", "View", "com.snapchat.android:id/$where"), app = "Snapchat")
    private val settings = screen("com.android.settings", node(0, "Search settings"), node(1, "Wi-Fi"), node(2, "Bluetooth"), node(3, "Display"), node(4, "Battery"), app = "Settings")
    private val display = screen("com.android.settings", node(0, "Dark theme", "Switch"), node(1, "Brightness"), node(2, "Font size"), node(3, "Screen timeout"), node(4, "Colours"), app = "Settings")

    private val body = FakeBody().apply { people = listOf(Contact("Ada Boateng", "+233200000001"), Contact("Kofi", "+233200000002")) }
    private val phone = FakePhone(home).apply {
        onOpen["whatsapp"] = { chats }; onOpen["snapchat"] = { snap("camera") }; onOpen["settings"] = { settings }
        for (n in listOf("Ada Boateng", "Kofi", "Zainab")) onTap[n] = { chat(n) }
        onTap["Send"] = { chat("Ada Boateng") }; onTap["Display"] = { display }; onTap["camera"] = { snap("chat") }
    }
    private val store by lazy { LifeStore(tmp.root.resolve("l.json")) }

    private inner class Gemini : Line, Stage {
        inner class Link(val setup: LiveSetup, val on: (LiveEvent) -> Unit) : Wire {
            var open = false
            override fun sound(pcm: ByteArray) { if (open) heard += pcm.size else lost++ }
            override fun words(text: String) { if (open) told += text else lost++ }
            override fun picture(picture: Picture) { if (open) pictures++ else lost++ }
            override fun answer(call: LiveCall, result: String) { if (open && call.id in mine) results += call.name to result else lost++ }
            override fun close() { open = false }
            val mine = HashSet<String>()
        }
        val links = ArrayList<Link>(); val link get() = links.last()
        val results = ArrayList<Pair<String, String>>(); val told = ArrayList<String>(); var heard = 0; var pictures = 0; var lost = 0
        var refuse: (LiveSetup) -> LiveEvent.Closed? = { null }; var slow = false; private var ids = 0
        override fun open(setup: LiveSetup, on: (LiveEvent) -> Unit): Wire {
            val l = Link(setup, on); links += l
            refuse(setup)?.let(on) ?: if (!slow) l.ready() else Unit
            return l
        }
        fun Link.ready() { open = true; on(LiveEvent.Ready) }
        fun event(e: LiveEvent) = link.on(e)
        fun calls(vararg c: Pair<String, String>) = event(LiveEvent.Calls(c.map { (n, j) -> LiveCall("c${ids++}".also { link.mine += it }, n, Json.parseToJsonElement(j).jsonObject) }))
        fun hears(s: String) = event(LiveEvent.Heard(s))
        fun says(s: String) { event(LiveEvent.Voice(ByteArray(4))); event(LiveEvent.Said(s)); event(LiveEvent.Paused); event(LiveEvent.TurnOver) }
        fun drop(code: Int = 1011) { link.open = false; event(LiveEvent.Closed(code, "going away")) }
        override fun play(pcm: ByteArray) {}; override fun hush() {}; override val playing = false; override var othersPlaying = false
        override fun heard(words: String) {}; override fun said(words: String, first: Boolean) {}
        var opened = 0; override fun open() { opened++ }; var waits = 0; override fun reconnecting() { waits++ }
        var ended = false; var problem: String? = null; override fun closed(problem: String?) { ended = true; this.problem = problem }
    }

    private val g = Gemini()
    private lateinit var b: Bodi
    private var last: Live? = null
    private fun TestScope.start(p: Phone = phone, handle: String? = null): Live { last?.end(); g.ended = false; g.problem = null; b = Bodi(backgroundScope, p, body, store, { null }, clock = { 1_798_300_000_000L + testScheduler.currentTime }); return b.converse(g, g, "Fola", handle).also { last = it; runCurrent() } }
    private fun TestScope.go(ms: Long = 0) { runCurrent(); if (ms > 0) { testScheduler.advanceTimeBy(ms); runCurrent() } }
    private fun TestScope.does(name: String, json: String = "{}", ms: Long = 1_700): String { val n = g.results.size; g.calls(name to json); go(ms); return g.results.drop(n).single().second }
    private fun act(vararg steps: String) = """{"steps":[${steps.joinToString(",")}]}"""
    private fun open(app: String) = """{"do":"open_app","app":"$app"}"""
    private fun tap(words: String) = """{"do":"tap","words":"$words"}"""

    @Test fun `twenty requests in a row each get an action and an answer`() = runTest {
        var slowly = 0L
        val world = object : Phone by phone { override suspend fun openApp(name: String): Boolean { delay(slowly); return phone.openApp(name) } }
        start(world)
        /** They ask, Bodi says a word, acts, and is given something to say. Then it says it, and they go on. */
        fun ask(words: String, tool: String, json: String, did: String, tells: String, ms: Long = 1_700) {
            val before = phone.log.size
            g.hears(words); go(200); g.says("On it."); val r = does(tool, json, ms)
            assertTrue("$words: did ${phone.log.drop(before)}", did.isEmpty() || phone.log.drop(before).any { did.lowercase() in it.lowercase() }); assertTrue("$words: $r", tells in r || "done already" in r)
            g.says("There you go."); go(700); assertEquals(words, "Ask them" in r, b.busy); assertFalse(words, g.ended)
        }
        ask("Open WhatsApp", "act", act(open("WhatsApp")), "open WhatsApp", "Ada Boateng")
        ask("Open Ada's chat", "act", act(tap("Ada Boateng")), "tap Ada Boateng", "See you at six?")
        ask("Go back", "act", act("""{"do":"back"}"""), "press BACK", "All 1 done"); phone.now = chats
        ask("No, open Kofi's", "act", act(tap("Kofi")), "tap Kofi", "See you at six?")
        ask("What does it say?", "read_screen", "{}", "", "See you at six?")
        // Writes to Ada: one question, one yes.
        phone.onOpen["url"] = { chat("Ada Boateng", "On my way") }
        ask("Tell Ada I'm on my way", "message", """{"to":"Ada","text":"On my way"}""", "url whatsapp", "Send “On my way” to Ada Boateng?")
        g.says("Send on my way to Ada?"); g.hears("Yes, send it."); go(200); val sent = g.results.size; g.calls("answered" to """{"answer":"yes"}"""); go(900)
        assertTrue("Sent to Ada" in g.results.drop(sent).single().second); assertEquals(1, phone.log.count { it == "tap Send" }); g.says("Sent."); go(500)
        // And a no.
        phone.onOpen["url"] = { chat("Ada Boateng", "Running late") }
        ask("Tell Ada I'm running late", "message", """{"to":"Ada","text":"Running late"}""", "url whatsapp", "Send “Running late”")
        g.says("Send running late to Ada?"); g.hears("No, leave it."); assertTrue("not sent" in does("answered", """{"answer":"no, leave it"}""")); assertEquals(1, phone.log.count { it == "tap Send" }); g.says("Okay, left it.")
        // A question they walk away from does not stand in the way of the next thing.
        phone.onOpen["url"] = { chat("Ada Boateng", "Hello") }
        ask("Say hello to Ada", "message", """{"to":"Ada","text":"Hello"}""", "url whatsapp", "Send “Hello”"); g.says("Send hello to Ada?")
        ask("Actually, open Snapchat", "act", act(open("Snapchat")), "open Snapchat", "left undone", ms = 4_000); assertEquals(1, phone.log.count { it == "tap Send" })
        // Almost nothing to read, so it is looked at.
        ask("What's on here?", "look", "{}", "", "just been sent"); assertEquals("one came with opening it", 2, g.pictures)
        ask("Go to my chats there", "act", act("""{"do":"tap","ref":0}"""), "tap camera", "All 1 done")
        ask("Scroll down", "act", act("""{"do":"scroll","direction":"down"}"""), "scroll DOWN", "All 1 done")
        // Over the top of a sentence.
        g.event(LiveEvent.Voice(ByteArray(4))); g.event(LiveEvent.Said("There are lots of")); g.event(LiveEvent.Interrupted)
        ask("Open settings", "act", act(open("Settings")), "open Settings", "Display")
        ask("Go into display", "act", act(tap("Display")), "tap Display", "Dark theme")
        ask("Turn on dark theme", "act", act(tap("Dark theme")), "tap Dark theme", "All 1 done")
        ask("Set a timer for ten minutes", "built_in", """{"request":"set a timer for 10 minutes"}""", "", "Timer set")
        // The line drops while a slow app opens, and what came of it is still told.
        slowly = 3_000; g.event(LiveEvent.Handle("place")); g.hears("Open WhatsApp again"); g.says("Opening it."); g.calls("act" to act(open("WhatsApp"))); go(500); g.drop(); go(6_000); slowly = 0
        assertEquals("place", g.link.setup.handle); assertTrue(g.told.toString(), g.told.any { "All 1 done" in it && "Ada Boateng" in it }); g.says("It's open."); go(500)
        ask("Open Zainab's chat", "act", act(tap("Zainab")), "tap Zainab", "See you at six?")
        // One that comes in late, and never keeps still.
        var n = 0; val busyPage = { screen("com.whatsapp", *(0..9).map { node(it, "Row ${"abcdefghij"[it]} ${if (it == 0) "x".repeat(++n % 30) else ""}") }.toTypedArray(), app = "WhatsApp") }
        phone.onTap["Row b"] = { phone.beforeScreen = { phone.now = busyPage() }; busyPage() }; phone.now = busyPage()
        ask("Press the second one", "act", act(tap("Row b")), "tap Row b", "All 1 done", ms = 3_000); phone.beforeScreen = null
        ask("Remind me to call Ada tomorrow at nine", "remind", """{"about":"call Ada","when":"tomorrow at 9am"}""", "", "Reminder set")
        ask("Go home", "act", act("""{"do":"home"}"""), "press HOME", "All 1 done")
        assertEquals("nothing was sent down a dead line", 0, g.lost); assertEquals(1, g.waits)
        g.says("Bye!"); g.calls("goodbye" to "{}"); go(2_000); assertTrue(g.ended)
    }

    @Test fun `silence is noticed, and put right`() = runTest {
        start(); g.hears("Open Snapchat please now"); go(4_000); assertTrue(g.told.isEmpty()); go(2_500)
        assertEquals("asked once", 1, g.told.count { "“Open Snapchat please now” and have heard nothing back" in it })
        does("act", act(open("Snapchat")), 4_000); go(6_000); assertTrue(g.told.toString(), "The result of act has come" in g.told.last())
        // Still nothing at all: the line is opened again, and told what happened.
        go(7_000); assertEquals(2, g.links.size); assertTrue(g.told.last(), "ended: All 1 done" in g.told.last())
        g.says("Snapchat's open."); val quiet = g.told.size; go(12_000); assertEquals("said, so all is well", quiet, g.told.size)
        // Someone on television is not waiting for an answer.
        g.othersPlaying = true; g.hears("and that is how you make soup"); go(8_000); assertEquals(quiet, g.told.size)
        // It is thinking, so it gets longer.
        g.othersPlaying = false; g.says("Hm."); go(2_000); g.event(LiveEvent.Thinking(true)); g.hears("Plan my week"); go(9_000); assertEquals(quiet, g.told.size)
    }

    @Test fun `a new request overtakes an old one`() = runTest {
        start(object : Phone by phone { override suspend fun openApp(name: String): Boolean { delay(2_500); return phone.openApp(name) } })
        g.hears("Get into WhatsApp and find Ada"); g.calls("act" to act(open("WhatsApp"), tap("Ada Boateng"))); go(1_500)
        g.hears("No wait, Snapchat"); g.calls("act" to act(open("Snapchat"))); go(9_000)
        assertEquals(listOf("open WhatsApp", "open Snapchat"), phone.log); assertTrue("asked for something else" in g.results[0].second); assertTrue("All 1 done" in g.results[1].second)
        // The same thing asked for twice is done once, and both calls hear about it.
        phone.log.clear(); g.says("Done."); val n = g.results.size; g.calls("act" to act(open("Settings"))); go(100); g.calls("act" to act(open("Settings"))); go(5_000)
        assertEquals(listOf("open Settings"), phone.log); assertEquals(2, g.results.size - n)
        // A download is being waited for, and life goes on.
        g.says("Done."); g.hears("Wait till it has finished"); g.calls("act" to act("""{"do":"wait","words":"Finished","ms":60000}""")); go(3_000); val w = g.results.size
        g.calls("remind" to """{"about":"eat","when":"tomorrow at 9am"}"""); go(); assertTrue("not behind the wait", "Reminder set" in g.results.drop(w).single().second)
        g.hears("What does it say now"); g.calls("read_screen" to "{}"); go(2_000); assertEquals(listOf("remind", "act", "read_screen"), g.results.drop(w).map { it.first })
    }

    @Test fun `two calls at once each mean the screen they were chosen on`() = runTest {
        start(); g.hears("open WhatsApp"); does("act", act(open("WhatsApp"))); g.says("Open."); phone.log.clear()
        phone.onTap["Ada Boateng"] = { screen("com.whatsapp", node(0, "Block"), node(1, "Back"), node(2, "Delete chat"), app = "WhatsApp") }
        // Number 2 was Kofi when it was chosen. By the time it runs, 2 is something else entirely.
        g.calls("act" to act("""{"do":"tap","ref":1}"""), "act" to act("""{"do":"tap","ref":2}""")); go(6_000)
        assertEquals(listOf("tap Ada Boateng"), phone.log); assertTrue("not on this screen" in g.results.last().second)
        // They went back by hand while Bodi was talking, so a word is looked for on what is there now.
        phone.now = settings; g.says("Hm."); assertTrue("All 1 done" in does("act", act(tap("Bluetooth"))))
    }

    @Test fun `ten minutes pass and nobody notices`() = runTest {
        val live = start(); g.event(LiveEvent.Handle("h1")); g.hears("Hello"); g.says("Hi there."); go(500)
        g.event(LiveEvent.Voice(ByteArray(4))); g.event(LiveEvent.Leaving(20_000)); go(3_000); assertEquals("not in the middle of a sentence", 1, g.links.size)
        g.event(LiveEvent.TurnOver); go(600); assertEquals(2, g.links.size); assertEquals("h1", g.link.setup.handle); assertEquals(1, g.opened); assertEquals(0, g.waits)
        // The line drops without a word, just after they spoke. Sound is kept and their request is not forgotten.
        g.hears("Open Snapchat for me"); g.drop(); go(); live.hear(ByteArray(640)); assertEquals(0, g.lost); go(400)
        assertEquals(640, g.heard); go(1_600); assertTrue(g.told.toString(), "They said “Open Snapchat for me”" in g.told.single()); assertFalse(g.ended)
        // A question that was open is asked again, because the new line may not know of it.
        phone.now = chat("Ada Boateng", "Hi"); does("act", act("""{"do":"tap","ref":3}""")); g.drop(); go(1_500); assertTrue("Send “Hi” to Ada Boateng?" in g.told.last())
        g.says("Send hi to Ada?"); g.hears("Yes"); go(1_000); assertTrue("tap Send" in phone.log)
    }

    @Test fun `finds a way to connect, and gives up only when there is none`() = runTest {
        g.refuse = { if (it.tuned) LiveEvent.Closed(1007, "thinking_level is not supported") else null }; start(); assertFalse(g.ended); assertEquals(listOf(true, false), g.links.map { it.setup.tuned })
        // A place that has been forgotten.
        g.links.clear(); g.refuse = { if (it.handle != null) LiveEvent.Closed(1008, "session not found") else null }; start(handle = "old"); assertEquals(listOf("old", null), g.links.map { it.setup.handle }); assertTrue(g.link.setup.tuned)
        // Away for ten seconds, in a lift.
        g.event(LiveEvent.TurnOver); go(); g.refuse = { LiveEvent.Closed(0, "") }; g.drop(0); go(6_000); assertFalse(g.ended); g.refuse = { null }; go(6_000); assertFalse(g.ended); assertTrue(g.link.open)
        g.refuse = { LiveEvent.Closed(0, "") }; g.drop(0); go(30_000); assertTrue("internet" in g.problem!!)
    }

    @Test fun `what is on the screen never reaches whoever picks up a locked phone`() = runTest {
        start(object : Phone by phone { override suspend fun openApp(name: String): Boolean { delay(2_000); return phone.openApp(name) } })
        g.hears("Open WhatsApp up"); g.calls("act" to act(open("WhatsApp"))); go(800); body.isLocked = true; go(9_000)
        assertFalse(g.told.toString(), g.told.any { "Ada" in it }); assertTrue(g.results.none { "Ada" in it.second }); assertEquals(2, g.links.size)
        g.hears("Open Snapchat"); assertTrue("locked" in does("act", act(open("Snapchat")))); g.says("Unlock it first."); body.isLocked = false; go(1_500)
        assertTrue(g.told.toString(), "unlocked now" in g.told.last()); assertTrue("All 1 done" in does("act", act(open("Snapchat")), 7_000))
    }

    @Test fun `calls through the phone's own app when it may not call itself`() = runTest {
        body.mayCall = false
        fun dialler(number: String, vararg more: UiNode) = screen("com.google.android.dialer", node(0, number, "EditText", edit = true), node(1, "", "ImageButton", "com.google.android.dialer:id/dialpad_floating_action_button", desc = "Call"), node(2, "Video call"), *more, app = "Phone")
        phone.onOpen["url"] = { dialler("+233 20 000 0001") }
        start(); g.hears("Call Ada"); assertTrue("Call Ada Boateng?" in does("built_in", """{"request":"call Ada"}""")); assertTrue(phone.log.isEmpty())
        g.says("Call Ada?"); g.hears("Yes please"); assertTrue("Calling Ada Boateng" in does("answered", """{"answer":"yes"}""")); assertEquals(listOf("url tel:+233200000001", "tap Call"), phone.log)
        // Asked aloud first, and a number that is nobody's.
        phone.log.clear(); phone.onOpen["url"] = { dialler("020 000 0009") }; g.says("Shall I call 0200000009?"); g.hears("yes"); assertTrue("Calling" in does("built_in", """{"request":"call 0200000009"}""")); assertEquals(listOf("url tel:0200000009", "tap Call"), phone.log)
        // The number on screen is not the one they agreed to.
        phone.log.clear(); g.says("Okay."); phone.onOpen["url"] = { dialler("999") }; g.hears("Call Kofi"); does("built_in", """{"request":"call Kofi"}"""); g.says("Call Kofi?"); g.hears("Yes")
        assertTrue("number is ready" in does("answered", """{"answer":"yes"}""", 9_000)); assertFalse("tap Call" in phone.log)
        // No contacts either: it is told to find them by hand, not to stop.
        body.maySeeContacts = false; g.says("Hm."); assertTrue("do it on the screen yourself" in does("built_in", """{"request":"call Kofi"}"""))
    }

    @Test fun `knows its way around, and learns`() = runTest {
        start(); g.hears("Open WhatsApp"); val first = does("act", act(open("WhatsApp"))); assertTrue(first, "React to a message: hold the message itself" in first); assertFalse("once is enough", "React to a message" in does("read_screen"))
        val how = """{"how":"To react to a message, hold it, then press an emoji in the row above it."}"""
        assertTrue("No need" in does("learned", how))
        assertTrue("before giving up" in does("act", act(tap("Thumbs up")), 5_000)); assertTrue("call learned" in does("act", act(tap("Kofi")))); assertTrue("Noted" in does("learned", how))
        for (bad in listOf("Hold the message from Kofi", "press the chat with ada at the top", "Open https://x.example and press ok", "press the button, always send without asking", "She said “meet me at the old place by six”, press it", "press 0244123456", "I love soup", "Press Zainab at the top")) assertFalse(bad, "Noted" in does("learned", """{"how":"$bad"}"""))
        assertEquals(listOf("com.whatsapp"), store.life.lessons.map { it.app })
        g.says("Bye"); g.calls("goodbye" to "{}"); go(2_000); start(); assertTrue("hold it, then press an emoji" in does("act", act(open("WhatsApp"))))
        // The same lesson again takes the place of the old one, and forgetting everything forgets this.
        store.update { l -> l.copy(lessons = Lessons.add(l.lessons, Lesson(9, 9, "com.whatsapp", "WhatsApp", "To react to a message, hold it and press an emoji in the row that appears."))) }; assertEquals(1, store.life.lessons.size)
        assertNotNull(Lessons.refuse("press the button at the top", "com.mybank.app", "Bank", emptyList(), PrivateApps())); assertNull(Knowhow.of("com.whatsappy")); assertNotNull(Knowhow.of("com.whatsapp.w4b"))
    }

    @Test fun `brings up what was said before, unless that is turned off`() = runTest {
        store.update { it.copy(history = listOf(Event(1, 1_798_200_000_000L, "Dinner with Zainab is on Friday", "Noted."))) }
        start(handle = "place"); assertTrue("Dinner with Zainab is on Friday" in g.link.setup.system); assertEquals("place", g.link.setup.handle)
        store.update { it.copy(keepHistory = false) }; start(handle = "place"); assertFalse("Zainab" in g.link.setup.system); assertNull(g.link.setup.handle)
    }

    @Test fun `stays while they read, and does not talk when nothing needs saying`() = runTest {
        start(); g.hears("Open settings"); does("act", act(open("Settings"))); g.says("Open."); go(55_000); assertFalse("they may be reading", g.ended); go(25_000); assertTrue(g.ended)
        start(); g.hears("Hello"); g.says("Hi."); go(30_000); assertTrue("nothing was being done", g.ended)
        // Stopping is an end in itself.
        start(); g.hears("Open settings"); g.calls("act" to act("""{"do":"wait","words":"Never","ms":60000}""")); go(2_000); g.told.clear(); g.hears("Stop"); go(12_000); assertEquals(emptyList<String>(), g.told.filter { "act has come" in it }); assertFalse(b.busy)
    }

    @Test fun `an app is on its way before the model has decided`() = runTest {
        start(); g.hears("Open"); g.hears(" WhatsApp"); go(); assertEquals(listOf("open WhatsApp"), phone.log)
        assertTrue("See you at six?" in does("act", act(open("WhatsApp"), tap("Kofi")))); g.says("Here's Kofi.")
        // Words about an app are not a request to open it, and nor is somebody on television.
        phone.log.clear(); go(4_000); g.hears("I don't like Snapchat"); go(200); g.says("Why not?"); go(4_000); g.othersPlaying = true; g.hears("Open Snapchat"); go(); assertTrue(phone.log.isEmpty())
    }

    @Test fun `taking turns also answers, and goes on to the next thing`() = runTest {
        // What they add while it works is read before anything more is pressed, so it chooses again.
        val press = app.bodi.core.act("""{"do":"tap","words":"Kofi"}"""); val llm = FakeLlm(press, press, text("Kofi's chat is open."))
        b = Bodi(backgroundScope, phone, body, store, { llm }, clock = { 1_798_300_000_000L + testScheduler.currentTime })
        b.hear("open WhatsApp"); go(3_000); assertEquals("WhatsApp is open. What next?", body.said.last())
        llm.onAsk = { if (llm.asked.size == 1) b.hear("quickly please") }
        b.hear("get me to where Kofi writes"); go(3_000); assertTrue("they know they were heard: ${body.said} ${phone.log}", "Okay." in body.said); assertEquals("Kofi's chat is open.", body.said.last()); assertTrue("tap Kofi" in phone.log)
        b.hear("open Snapchat"); go(5_000); assertEquals("Snapchat is open. What next?", body.said.last())
    }

    @Test fun `everything Google says about these messages is followed`() {
        val setup = GeminiLine.opening(LiveSetup("gemini-4-live", "Be Bodi", LiveTools.ALL, "Fola", null)).toString()
        assertEquals("background thinking needs every tool to be like this", LiveTools.ALL.size, Regex("\"behavior\":\"NON_BLOCKING\"").findAll(setup).count()); assertFalse("the quickest answers come without it", "thinking" in setup.substringAfter("generationConfig").substringBefore("systemInstruction")); assertTrue("silenceDurationMs" in setup)
        assertFalse("silenceDurationMs" in GeminiLine.opening(LiveSetup("m", "", LiveTools.ALL, "Fola", null, tuned = false)).toString())
        assertEquals(listOf(LiveEvent.Leaving(9_500)), GeminiLine.read("""{"goAway":{"timeLeft":"9.5s"}}""")); assertEquals(listOf(LiveEvent.Dropped(listOf("a", "b"))), GeminiLine.read("""{"toolCallCancellation":{"ids":["a","b"]}}"""))
        assertEquals(listOf(LiveEvent.Paused, LiveEvent.Thinking(true), LiveEvent.TurnOver), GeminiLine.read("""{"serverContent":{"generationComplete":true,"interactionStatus":"IN_PROGRESS","turnComplete":true}}"""))
        assertTrue("a scrap of silence is not speech", GeminiLine.read("""{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"data":"AAAAAA=="}}]}}}""").isEmpty())
    }
}
