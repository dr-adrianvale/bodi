package app.bodi.core

import app.bodi.core.action.Picture
import app.bodi.core.life.*
import app.bodi.core.live.*
import app.bodi.core.reflex.Reflex
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import app.bodi.core.reflex.Intent as I

@OptIn(ExperimentalCoroutinesApi::class)
class LiveTest {
    @get:Rule val tmp = TemporaryFolder()
    private val chats = screen("com.whatsapp", node(0, "Ada Boateng"), node(1, "Kofi"), app = "WhatsApp")
    private fun chat(draft: String = "") = screen("com.whatsapp", node(0, "Ada Boateng", "Text", "com.whatsapp:id/conversation_contact_name", click = false, y = 50),
        node(1, "See you at six?", "Text", click = false), node(2, draft, "EditText", "com.whatsapp:id/entry", edit = true, hint = "Message", focused = true), node(3, "", "ImageButton", "com.whatsapp:id/send", desc = "Send"), app = "WhatsApp")
    private val body = FakeBody().apply { people = listOf(Contact("Ada Boateng", "+233200000001"), Contact("Mummy", "+233200000002")) }
    private val phone = FakePhone(screen("com.android.launcher3", node(0, "Gmail"))).apply {
        onOpen["whatsapp"] = { chats }; onTap["Ada Boateng"] = { chat() }; onTap["Send"] = { chat() }
    }
    private val store by lazy { LifeStore(tmp.root.resolve("l.json")) }

    /** Stands in for Gemini: records what it is sent, and says what a test tells it to. */
    private inner class Model : Line, Stage {
        val setups = ArrayList<LiveSetup>(); val results = ArrayList<Pair<String, String>>(); val told = ArrayList<String>(); val pictures = ArrayList<Picture>()
        var sound = 0; var sent = 0; private var on: (LiveEvent) -> Unit = {}; private var ids = 0
        var refuse: (LiveSetup) -> LiveEvent.Closed? = { null }; var quietly = false
        override fun open(setup: LiveSetup, on: (LiveEvent) -> Unit): Wire {
            setups += setup; this.on = on
            refuse(setup)?.let(on) ?: if (!quietly) on(LiveEvent.Ready) else Unit
            return object : Wire {
                override fun sound(pcm: ByteArray) { sent += pcm.size }
                override fun words(text: String) { told += text }
                override fun picture(picture: Picture) { pictures += picture }
                override fun answer(call: LiveCall, result: String) { results += call.name to result }
                override fun close() {}
            }
        }
        fun event(e: LiveEvent) = on(e)
        fun call(name: String, json: String = "{}") = event(LiveEvent.Calls(listOf(LiveCall("c${ids++}", name, Json.parseToJsonElement(json).jsonObject))))
        fun hears(s: String) = event(LiveEvent.Heard(s))
        fun says(s: String) { event(LiveEvent.Voice(ByteArray(4))); event(LiveEvent.Said(s)) }
        override fun play(pcm: ByteArray) { sound += pcm.size }
        var hushed = 0; override fun hush() { hushed++ }
        override val playing = false; override var othersPlaying = false
        val card = ArrayList<String>(); override fun heard(words: String) { card += "you: $words" }
        override fun said(words: String, first: Boolean) { card += (if (first) "bodi: " else "+") + words }
        var opened = 0; override fun open() { opened++ }
        var ended = false; var problem: String? = null; override fun closed(problem: String?) { ended = true; this.problem = problem }
    }

    private val m = Model()
    private fun TestScope.bodi() = Bodi(backgroundScope, phone, body, store, { null }, clock = { START + testScheduler.currentTime })
    private fun TestScope.talk(b: Bodi = bodi()): Live = b.converse(m, m, "Fola").also { runCurrent() }
    private fun TestScope.go(ms: Long = 0) { runCurrent(); if (ms > 0) { testScheduler.advanceTimeBy(ms); runCurrent() } }
    private fun TestScope.does(name: String, json: String = "{}"): String { val n = m.results.size; m.call(name, json); go(1_600); return m.results.drop(n).single().second }

    @Test fun `it leaves a video alone rather than listening to it`() = runTest {
        talk(); m.othersPlaying = true
        repeat(10) { m.hears(" and that's how you make money"); go(1_000) }; assertFalse(m.ended)
        repeat(4) { m.hears(" online"); go(1_000) }; assertTrue(m.ended); assertNull(m.problem)
    }

    @Test fun `a page that loads in parts is shown whole`() = runTest {
        phone.onOpen["whatsapp"] = { backgroundScope.launch { delay(400); phone.now = chats }; screen("com.whatsapp", node(0, "WhatsApp"), app = "WhatsApp") }
        talk(); m.hears("Open WhatsApp"); m.call("act", """{"steps":[{"do":"open_app","app":"WhatsApp"}]}"""); go(3_000)
        assertTrue(m.results.last().second, "Ada Boateng" in m.results.last().second)
    }

    @Test fun `opens an app, goes into a chat, reads it and leaves, all in one conversation`() = runTest {
        talk(); m.hears("Open WhatsApp and read me Ada's chat")
        assertTrue("[0] button \"Ada Boateng\"" in does("act", """{"steps":[{"do":"open_app","app":"WhatsApp"}]}"""))
        assertTrue("See you at six?" in does("act", """{"steps":[{"do":"tap","ref":0}]}"""))
        m.says("She asks: see you at six?"); m.event(LiveEvent.TurnOver); go()
        m.hears("Can you leave this chat"); does("act", """{"steps":[{"do":"back"}]}""")
        assertEquals(listOf("open WhatsApp", "tap Ada Boateng", "press BACK"), phone.log)
        assertTrue("nothing goes through the old voice", body.said.isEmpty())
        assertEquals("She asks: see you at six?", store.life.history.first().answer)
    }

    @Test fun `texts mom, after a yes`() = runTest {
        phone.onOpen["url"] = { chat("On my way") }
        talk(); m.hears("Text mom I'm on my way")
        val ask = does("message", """{"to":"mom","text":"On my way"}""")
        assertTrue(ask, "exactly this" in ask && "Send “On my way” to Ada Boateng?" in ask); assertTrue("Mummy's number was used", phone.log.any { "233200000002" in it })
        assertTrue("the card asks too", body.question!!.startsWith("You didn't mention Ada Boateng") || body.question!!.startsWith("Send")); assertFalse("tap Send" in phone.log)
        m.says("Send On my way?"); go(); m.hears("Yes"); m.hears(" please."); go()
        assertTrue("Sent to Mummy." in does("answered", """{"answer":"yes"}""")); assertEquals(1, phone.log.count { it == "tap Send" })
    }

    @Test fun `the model can't make up a yes`() = runTest {
        phone.now = chat("Hi"); talk(); m.hears("Send it to Ada, yes"); go()
        assertTrue("Waiting is part of the result", "call answered" in does("act", """{"steps":[{"do":"tap","ref":3}]}"""))
        // Said before the question was, so it can't be the answer to it.
        m.call("answered", """{"answer":"yes"}"""); go(3000); assertTrue(m.results.last().second, "No clear yes" in m.results.last().second)
        m.says("Send Hi to Ada?"); go(); m.hears("what a lovely day"); m.call("answered", """{"answer":"yes"}"""); go(3000); assertTrue("No clear yes" in m.results.last().second)
        assertTrue("not twice at once", "has not answered" in does("act", """{"steps":[{"do":"tap","ref":3}]}"""))
        m.othersPlaying = true; m.says("Yes or no?"); m.hears("yes"); go(); assertTrue("needs their finger" in does("answered", """{"answer":"yes"}"""))
        assertFalse("tap Send" in phone.log)
        m.othersPlaying = false; m.says("Yes or no?"); m.hears("no"); go(); assertTrue("said no" in does("answered", """{"answer":"no"}""")); assertFalse("tap Send" in phone.log)
    }

    @Test fun `the Yes button works, and the model hears how it ended`() = runTest {
        phone.now = chat("Hi"); val b = bodi(); talk(b); m.hears("Send it to Ada"); does("act", """{"steps":[{"do":"tap","ref":3}]}""")
        b.answer(true); go(900); assertEquals(1, phone.log.count { it == "tap Send" })
        // Trying again before hearing the end must not send it twice.
        assertTrue("was not run" in does("act", """{"steps":[{"do":"tap","ref":3}]}""")); go(5000); assertEquals(1, phone.log.count { it == "tap Send" }); assertTrue(m.told.isEmpty())
        m.event(LiveEvent.TurnOver); does("act", """{"steps":[{"do":"tap","ref":3}]}"""); b.answer(true); go(12_000)
        assertTrue(m.told.toString(), m.told.single().startsWith("<app>All 1 done."))
    }

    @Test fun `a clear yes counts even if the model forgets to pass it on`() = runTest {
        phone.now = chat("Hi"); talk(); m.hears("Send it to Ada"); does("act", """{"steps":[{"do":"tap","ref":3}]}""")
        m.says("Send Hi to Ada?"); m.event(LiveEvent.TurnOver); m.hears("Yes."); m.says("Great."); go(); assertFalse("tap Send" in phone.log)
        m.event(LiveEvent.TurnOver); go(500); assertTrue("tap Send" in phone.log)
    }

    @Test fun `listens and talks while it works, and stops at a word`() = runTest {
        val slow = object : app.bodi.core.action.Phone by phone { override suspend fun openApp(name: String): Boolean { delay(5000); return phone.openApp(name) } }
        val b = Bodi(backgroundScope, slow, body, store, { null }, clock = { START + testScheduler.currentTime }); val live = b.converse(m, m, "Fola"); go()
        m.hears("Open WhatsApp"); m.call("act", """{"steps":[{"do":"open_app","app":"WhatsApp"},{"do":"tap","words":"Ada Boateng"}]}"""); go(1000)
        assertTrue(b.busy); live.hear(ByteArray(640)); assertEquals("sound still goes out", 640, m.sent)
        m.hears("Can you hear me?"); m.says("Yes, still on it."); go(); assertTrue(m.sound > 0 && b.busy)
        m.event(LiveEvent.TurnOver); m.hears("Stop."); go(500); assertFalse(b.busy); go(6000)
        assertTrue(phone.log.isEmpty()); assertTrue("Stopped" in m.results.single().second)
    }

    @Test fun `nothing said while connecting is lost, and a dropped line carries on`() = runTest {
        m.quietly = true; val live = talk(); live.hear(ByteArray(640)); live.hear(ByteArray(640)); assertEquals(0, m.sent)
        m.event(LiveEvent.Ready); go(); assertEquals(1280, m.sent)
        m.event(LiveEvent.Handle("place")); m.event(LiveEvent.Closed(1011, "going away")); go(); live.hear(ByteArray(640)); go(400)
        assertEquals("place", m.setups[1].handle); m.event(LiveEvent.Ready); go(); assertEquals(1920, m.sent); assertFalse(m.ended); assertEquals("place", live.carryOver)
    }

    @Test fun `says what is wrong when it can't connect`() = runTest {
        fun problem(code: Int, why: String): String? { m.refuse = { LiveEvent.Closed(code, why) }; m.setups.clear(); talk(); return m.problem }
        assertTrue("key isn't being accepted" in problem(1007, "API key not valid. Please pass a valid API key.")!!); assertEquals("no use asking again", 1, m.setups.size)
        assertTrue("allowed for now" in problem(1011, "You exceeded your current quota")!!); assertEquals("tried once more without search", listOf(true, false), m.setups.map { it.search })
        assertTrue("internet" in problem(0, "")!!)
        m.refuse = { if (it.model == "gemini-4-live") LiveEvent.Closed(1008, "model not found") else null }; m.setups.clear(); m.ended = false; talk(); assertFalse(m.ended); assertEquals("gemini-live-1", m.setups.last().model)
        m.refuse = { null }; m.quietly = true; talk(); go(11_000); assertTrue("internet" in m.problem!!)
    }

    @Test fun `ends when nobody is talking, and remembers next time`() = runTest {
        store.update { it.copy(facts = listOf(Fact(1, 1, "My sister is Esi"))) }; talk()
        m.hears("My name is Kwame"); assertEquals("Remembered.", does("remember", """{"fact":"My name is Kwame"}""")); m.says("Nice to meet you, Kwame."); m.event(LiveEvent.TurnOver)
        go(20_000); assertFalse(m.ended); go(8000); assertTrue(m.ended); assertNull(m.problem)
        talk(); m.setups.last().system.let { assertTrue("My name is Kwame" in it && "My sister is Esi" in it && "today they said “My name is Kwame”" in it) }
        // Not asked to by the user, so they decide.
        m.hears("What's the weather like"); assertTrue("Shall I remember" in does("remember", """{"fact":"The boss is Eve"}"""))
    }

    @Test fun `a locked phone gives nothing away`() = runTest {
        store.update { it.copy(facts = listOf(Fact(1, 1, "My sister is Esi"))) }; body.isLocked = true; talk()
        assertFalse("Esi" in m.setups.last().system); assertTrue("locked" in does("read_screen")); assertTrue("locked" in does("built_in", """{"request":"what do you remember"}""")); assertTrue("percent" in does("built_in", """{"request":"battery"}"""))
        body.isLocked = false; val live = talk(); assertTrue("Esi" in m.setups.last().system); m.event(LiveEvent.Handle("h")); go()
        body.isLocked = true; go(600); assertFalse("starts afresh once locked", "Esi" in m.setups.last().system); assertNull(m.setups.last().handle); assertNull(live.carryOver)
    }

    @Test fun `built in abilities, looking, long tasks and goodbye`() = runTest {
        val b = bodi(); talk(b)
        assertTrue("Timer set" in does("built_in", """{"request":"set a timer for 10 minutes"}""")); assertTrue("not built in" in does("built_in", """{"request":"write me a poem"}"""))
        assertTrue("just been sent" in does("look")); assertEquals(1, m.pictures.size)
        assertTrue("Reminder set for tomorrow" in does("remind", """{"about":"call Esi","when":"tomorrow at 9am"}"""))
        does("keep_track", """{"left":["post it"],"note":"Caption: hello"}"""); assertEquals("Caption: hello", store.life.unfinished!!.notes.single())
        assertTrue("Caption: hello" in does("built_in", """{"request":"carry on"}""")); does("keep_track", """{"left":[]}"""); assertNull(store.life.unfinished)
        m.says("Bye!"); m.call("goodbye"); go(1000); assertFalse(m.ended); m.event(LiveEvent.TurnOver); go(1000); assertTrue(m.ended)
        b.hear("battery"); go(); assertTrue("the usual voice is back", "41 percent" in body.said.last())
    }

    @Test fun `speaks Gemini's own format over a real socket`() {
        val got = LinkedBlockingQueue<String>(); val events = LinkedBlockingQueue<LiveEvent>(); val server = MockWebServer()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            // As bytes, which is how Gemini sends it.
            override fun onMessage(webSocket: WebSocket, text: String) { got += text; if ("setup" in text) webSocket.send("""{"setupComplete":{}}""".encodeUtf8()); if ("audio" in text) for (s in listOf(
                """{"serverContent":{"inputTranscription":{"text":"Hi"},"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"AAEC"}}]},"outputTranscription":{"text":"Hello"}}}""",
                """{"toolCall":{"functionCalls":[{"id":"7","name":"act","args":{"steps":[{"do":"home"}]}}]}}""", """{"serverContent":{"interrupted":true}}""", """{"serverContent":{"turnComplete":true}}""",
                """{"sessionResumptionUpdate":{"newHandle":"h1","resumable":true}}""", """{"usageMetadata":{}}""", "nonsense")) webSocket.send(s.encodeUtf8()) else if ("toolResponse" in text) webSocket.close(1011, "quota") }
            override fun onOpen(webSocket: WebSocket, response: Response) = Unit
        }))
        val wire = GeminiLine("secret", server.url("/live").toString().replace("http", "ws")).open(LiveSetup("gemini-4-live", "Be Bodi", LiveTools.ALL, "Fola", true, null)) { events += it }
        fun next() = events.poll(5, TimeUnit.SECONDS)!!
        assertEquals(LiveEvent.Ready, next()); wire.sound(ByteArray(2))
        assertEquals(LiveEvent.Heard("Hi"), next()); assertArrayEquals(byteArrayOf(0, 1, 2), (next() as LiveEvent.Voice).pcm); assertEquals(LiveEvent.Said("Hello"), next())
        val call = (next() as LiveEvent.Calls).calls.single(); assertEquals("act", call.name); assertEquals(LiveEvent.Interrupted, next()); assertEquals(LiveEvent.TurnOver, next()); assertEquals(LiveEvent.Handle("h1"), next())
        wire.answer(call, "done"); assertEquals(LiveEvent.Closed(1011, "quota"), next())
        server.takeRequest().let { assertEquals("secret", it.getHeader("x-goog-api-key")); assertFalse("secret" in it.path!!) }
        val setup = got.poll()!!; assertFalse("additionalProperties" in setup); System.getenv("BODI_SETUP")?.let { java.io.File(it).writeText(setup + "\n" + got.joinToString("\n")) }
        server.shutdown()
    }

    @Test fun `understands more of how people really ask`() {
        for ((said, want) in mapOf(
            "Hey Bodi, can you hear me?" to I.CanYouHear, "are you there" to I.CanYouHear, "can you text mom" to I.Message("mom", "", app.bodi.core.reflex.MessageApp.SMS), "send a message to Kofi" to I.Message("Kofi", "", null),
            "leave this chat" to I.Press(app.bodi.core.action.SystemKey.BACK), "Can you leave this person's chat" to I.Press(app.bodi.core.action.SystemKey.BACK), "click on Bernard" to I.TapOn("Bernard"),
        )) assertEquals(said, want, Reflex.understand(said))
        assertTrue(Reflex.understand("text me the address") is I.Task)
    }

    @Test fun `finds people however their name was heard`() {
        val all = listOf("Kwame Asante", "Akosua Mensah", "Mummy", "Dad Work", "Bernice", "Philip", "Ama", "Yaw")
        for ((heard, want) in mapOf("Quame" to "Kwame Asante", "my mom" to "Mummy", "mum" to "Mummy", "daddy" to "Dad Work", "Akosia" to "Akosua Mensah", "Bernise" to "Bernice", "Fillip" to "Philip", "Akosua Mensa" to "Akosua Mensah"))
            assertEquals(heard, listOf(want), Names.near(heard, all))
        assertTrue(Names.near("Robert", all).isEmpty()); assertTrue("short names must match", Names.near("Amy", all).isEmpty())
    }

    private companion object { const val START = 1_798_300_000_000L }
}
