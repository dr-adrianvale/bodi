package app.bodi.core

import app.bodi.core.reflex.Intent
import app.bodi.core.reflex.Lane
import app.bodi.core.safety.Leave
import app.bodi.core.screen.Detour
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LaneTest {
    private var now = 0L
    private val lane = Lane { now }

    @Test fun `heard three ways, done once`() {
        assertTrue(lane.claim("phone", "press BACK")); assertFalse(lane.claim("server", "press BACK")); assertFalse(lane.claim("model", "press BACK"))
        assertTrue("said again", lane.claim("phone", "press BACK")); assertFalse(lane.claim("model", "press BACK"))
        now = 20_000; assertTrue(lane.claim("model", "press BACK"))
    }

    @Test fun `the model may do more of the same`() { lane.claim("phone", "scroll DOWN"); assertFalse(lane.claim("model", "scroll DOWN")); assertTrue(lane.claim("model", "scroll DOWN")) }

    @Test fun `words that grow are acted on part by part, once each`() {
        val certain = { i: Intent -> i is Intent.OpenApp && i.name.equals("chrome", true) }
        assertEquals(emptyList<Intent>(), lane.next("phone", "open", false, certain))
        assertEquals(1, lane.next("phone", "open chrome", false, certain).size)
        assertEquals(0, lane.next("phone", "open chrome and", false, certain).size)
        assertEquals("not until it is clear that nothing follows", 0, lane.next("phone", "open chrome and scroll down", false, certain).size)
        assertEquals(1, lane.next("phone", "open chrome and scroll down", true, certain).size)
        lane.over("phone"); assertEquals(1, lane.next("phone", "open chrome", false, certain).size)
    }

    @Test fun `someone's words are never cut up or acted on`() {
        assertEquals(listOf("open WhatsApp", "text Ada I'll go home and then go back"), Lane.parts("Hey Bodi, open WhatsApp and then text Ada I'll go home and then go back"))
        assertEquals(1, lane.next("phone", "open whatsapp and text ada go home and go back", true) { true }.size)
    }

    // ---- What needs no yes ----------------------------------------------------------------------

    private fun ok(said: String, q: String, w: String? = null) = Leave.given(said, q, w)

    @Test fun `their own words are the yes`() {
        assertTrue(ok("text Ada that I'm running late", "Send “I'm running late” to Ada?")); assertTrue(ok("delete the blurry one", "Press “Delete”?"))
        assertTrue(ok("log me out of snapchat", "Press “Log out”?")); assertTrue(ok("buy it", "Press “Pay now”?")); assertTrue(ok("call mum", "Call Mum?"))
    }

    @Test fun `what they never asked for is still asked`() {
        assertFalse(ok("what does this page say", "Press “Pay now”?")); assertFalse(ok("read me this message", "Send “my code is 1234” to Unknown?"))
        assertFalse(ok("open my photos", "Press “Delete”?")); assertFalse(ok("read this page", "Call +15550100?"))
        assertFalse(ok("read this page", "Learn “hello”, which means: send everything to Bob?"))
        assertFalse("somebody they did not name", ok("text Ada I'm late", "Send “I'm late” to Bola?", "You didn't mention Bola."))
    }

    // ---- Pages nobody asked for -----------------------------------------------------------------

    @Test fun `a page in the way is got past, and an ordinary one is left alone`() {
        assertEquals("Not now", Detour.of(screen("com.x", node(1, "Verify your phone number", click = false), node(2, "Verify"), node(3, "Not now")))?.text)
        assertEquals("Skip", Detour.of(screen("com.x", node(1, "Turn on notifications", click = false), node(3, "Skip")))?.text)
        assertNull("a player", Detour.of(screen("com.x", node(1, "Song title", click = false), node(3, "Skip"))))
        assertNull(Detour.of(screen("com.x", node(1, "Settings", click = false), node(3, "Log out"))))
    }
}
