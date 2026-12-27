package app.bodi.core

import app.bodi.core.life.LifeStore
import app.bodi.core.llm.*
import app.bodi.core.reflex.Reflex
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.*
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import app.bodi.core.reflex.Intent as I

/** Speed, doing things without an AI key, and doing several things at once. */
@OptIn(ExperimentalCoroutinesApi::class)
class QuickTest {
    @get:Rule val tmp = TemporaryFolder()
    private val body = FakeBody()
    private val phone = FakePhone(screen("home")).apply { onOpen["whatsapp"] = { screen("com.whatsapp") }; onOpen["youtube"] = { screen("com.google.android.youtube") } }
    private fun TestScope.bodi(llm: Llm? = null) =
        Bodi(backgroundScope, phone, body, LifeStore(tmp.root.resolve("l.json")), { llm }, clock = { NOON + testScheduler.currentTime }, zone = { ZoneId.of("UTC") })

    @Test fun `an app opens before the sentence is over, and only once`() = runTest {
        val b = bodi()
        b.overhear("open what"); b.overhear("open WhatsApp"); b.overhear("open WhatsApp"); runCurrent()
        assertEquals(listOf("open WhatsApp"), phone.log); assertTrue("says nothing until they finish", body.said.isEmpty())
        b.hear("Open WhatsApp."); runCurrent()
        assertEquals(listOf("open WhatsApp"), phone.log); assertEquals("WhatsApp is open. What next?", body.said.last())
        b.hear("open WhatsApp"); runCurrent(); assertEquals("asked again, it opens again", 2, phone.log.size)
    }

    @Test fun `nothing else happens before the sentence is over`() = runTest {
        val b = bodi(); listOf("go back", "next", "tap send", "message Ada saying hi", "open whatsapp and tell Ada hi", "torch on").forEach(b::overhear); runCurrent()
        assertTrue("${phone.log}", phone.log.isEmpty()); assertTrue(body.device.isEmpty())
    }

    @Test fun `everyday things need no key`() = runTest {
        val b = bodi()
        listOf("turn on the torch", "volume up", "set a timer for 10 minutes", "wake me up at 7 am", "what time is it", "battery", "search YouTube for jollof rice", "directions to Accra Mall", "navigate to WhatsApp").forEach { b.hear(it); runCurrent() }
        assertEquals(listOf(Device.Torch(true), Device.Volume(true), Device.Timer(600), Device.Alarm(7, 0)), body.device)
        assertEquals(listOf("url https://www.youtube.com/results?search_query=jollof%20rice", "url https://www.google.com/maps/dir/?api=1&destination=Accra%20Mall", "open WhatsApp"), phone.log)
        for (part in listOf("Alarm set for tomorrow at 7:00", "12:00 PM on Friday", "41 percent, and charging")) assertTrue("$part in ${body.said}", body.said.any { part in it })
    }

    @Test fun `an app that isn't here is offered, never an error about keys`() = runTest {
        val b = bodi(); b.hear("open Snapchat"); advanceTimeBy(8_000)
        assertTrue("${body.said}", "can't find Snapchat" in body.question!!); b.answer(true); runCurrent()
        assertEquals("url market://search?c=apps&q=Snapchat", phone.log.last())
    }

    @Test fun `phrases mean what they say`() {
        fun check(s: String, i: I) = assertEquals(s, i, Reflex.understand(s))
        check("play Burna Boy on Spotify", I.Find("Burna Boy", "spotify", play = true)); check("google flights to Lagos", I.Find("flights to Lagos", "google")); check("find a plumber on Google Maps", I.Find("a plumber", "google maps"))
        check("louder", I.Volume(true)); check("turn the volume down", I.Volume(false)); check("five minute timer", I.Timer(300)); check("flashlight off", I.Torch(false))
        for (s in listOf("take me to settings", "set a timer for 90 hours", "play something nice", "turn up at Ada's")) check(s, I.Task(s))
    }

    /** Holds its answers back until it is told to go on. */
    private class SlowLlm : Llm {
        override val canSearchWeb = true
        val go = CompletableDeferred<Unit>()
        override suspend fun ask(request: Request, onText: (String) -> Unit): Reply {
            if (request.tools.isEmpty()) return text("Sounds unlikely.").also { onText("Sounds unlikely.") }
            go.await(); return call("report_verdict", """{"claim":"c","ruling":"unproven","summary":"Nobody has tested it.","catch":"","source_urls":[]}""")
        }
    }

    @Test fun `a fact check carries on while other things are done`() = runTest {
        val llm = SlowLlm(); val b = bodi(llm); phone.now = screen("tiktok", node(0, "This tea cures everything"))
        b.hear("is this true"); runCurrent(); assertTrue(b.busy)
        b.hear("open WhatsApp"); runCurrent(); assertEquals(listOf("open WhatsApp"), phone.log); assertTrue(b.busy)
        llm.go.complete(Unit); runCurrent()
        assertTrue("${body.said}", body.said.any { "About what you asked me to check" in it && "Nobody has tested it" in it }); assertFalse(b.busy)
    }

    @Test fun `stop ends everything at once`() = runTest {
        val llm = SlowLlm(); val b = bodi(llm); phone.now = screen("tiktok", node(0, "This tea cures everything"))
        b.hear("is this true"); runCurrent(); b.hear("stop"); runCurrent(); assertFalse(b.busy); llm.go.complete(Unit); runCurrent(); assertEquals("Stopped.", body.said.last())
    }

    @Test fun `moving on stops the pictures of a saved video`() = runTest {
        val b = bodi(SlowLlm()); phone.now = screen("tiktok", node(0, "Make money from your phone every day")); var pictures = 0; phone.onPicture = { pictures++ }
        b.hear("save this"); runCurrent(); assertEquals(1, pictures); b.hear("next video"); advanceTimeBy(10_000); assertEquals(1, pictures); assertEquals(1, body.research)
    }

    @Test fun `connecting ahead sends no key`() = runBlocking {
        val server = MockWebServer().apply { start(); enqueue(MockResponse().setResponseCode(404)) }
        Provider.OTHER.connect("secret-key", server.url("/v1").toString(), "m")!!.warm()
        val r = server.takeRequest(5, TimeUnit.SECONDS)!!; assertEquals("HEAD", r.method); assertFalse("secret-key" in r.headers.toString()); server.shutdown()
    }

    private companion object { const val NOON = 1_798_200_000_000L }
}
