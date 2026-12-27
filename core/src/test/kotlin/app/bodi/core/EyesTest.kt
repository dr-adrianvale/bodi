package app.bodi.core

import app.bodi.core.agent.Phones
import app.bodi.core.live.Assent
import app.bodi.core.live.Eyes
import app.bodi.core.live.Glimpse
import app.bodi.core.screen.Board
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EyesTest {
    private var now = 0L
    private val eyes = Eyes { now }
    private fun scene(level: Int, vararg piece: Int) = IntArray(Glimpse.SIDE * Glimpse.SIDE) { if (it in piece) 255 else level }
    private fun sees(g: IntArray, after: Long = 500): Boolean { now += after; return eyes.worthSending(g) }

    @Test fun `a picture goes only when there is something new in it`() {
        val board = scene(90, *(0..7).toList().toIntArray()); val moved = scene(90, *(100..107).toList().toIntArray())
        assertTrue("the first", sees(board)); repeat(20) { assertFalse(sees(board)) }
        assertFalse("a piece in mid-air", sees(moved)); assertTrue("and put down", sees(moved)); repeat(20) { assertFalse(sees(moved)) }
        assertFalse("a clock ticking", sees(scene(90, *(100..107).toList().toIntArray() + 900))); assertTrue("a new scene, at once", sees(scene(10)))
    }

    @Test fun `a video is followed, and never more often than is sensible`() {
        var sent = 0; repeat(120 * 2) { if (sees(scene(if (it % 2 == 0) 20 else 200))) sent++ }
        assertTrue("$sent", sent in 40..2 * Eyes.MOST)
        now += 90_000; eyes.forget(); assertTrue(sees(scene(5)))
        // Something small that never rests, like a face talking.
        sent = 0; repeat(60) { if (sees(scene(5, *(it * 8 until it * 8 + 8).toList().toIntArray()))) sent++ }
        assertTrue("$sent", sent in 5..9)
    }

    @Test fun `its own card moving is not news, nor is a picture that could not be had`() {
        val covered = scene(90).also { it.fill(Glimpse.COVERED, 0, 200) }
        assertTrue(sees(scene(90))); assertFalse(sees(covered)); assertFalse(sees(covered)); assertFalse(sees(Glimpse.MISSED.cells)); assertFalse(sees(scene(90)))
    }

    @Test fun `it names the squares where something moved`() {
        val b = Board(0, 250, 1000, 750); fun inside(name: String, x: Int, y: Int) = b.middle(name)!!.let { (mx, my) -> kotlin.math.abs(x - mx * 10) < 500 && kotlin.math.abs(y - my * 10) < 250 }
        assertEquals(listOf("e4", "e2"), b.moved { x, y -> inside("e2", x, y) || inside("e4", x, y) }); assertTrue(b.moved { _, _ -> false }.isEmpty())
    }

    @Test fun `every phone gets directions, and its own maker's`() {
        assertTrue("My Files" in Phones.guide("samsung", true)); assertTrue("control centre" in Phones.guide("Xiaomi", false)); assertTrue("Phone Master" in Phones.guide("INFINIX MOBILITY LIMITED", null))
        assertTrue("open_app" in Phones.guide("", null)); assertFalse("Samsung" in Phones.guide("Acme", null))
        assertTrue("side edge" in Phones.guide("Google", true)); assertTrue("buttons along the bottom" in Phones.guide("Google", false))
    }

    @Test fun `only a whole order in their own words counts as one`() {
        val q = "Send “I'm on my way” to Ada Boateng?"
        for (s in listOf("Tell Ada I'm on my way", "Bodi, send Ada a message saying I'm on my way", "text Ada Boateng that I'm on my way please", "Send I'm on my way to Ada on WhatsApp", "Open WhatsApp and tell Ada I'm on my way.")) assertTrue(s, Assent.ordered(s, q))
        for (s in listOf("Tell Ada I'm on my way home", "Tell Ada Mensah I'm on my way", "Tell Kofi I'm on my way", "Don't tell Ada I'm on my way", "Tell Ada I'm on my way, no wait", "Ada said I'm on my way", "Tell Ada something nice", "I'm on my way",
            "Tell Ada that Kofi said I'm on my way", "Tell Ada I'm on my way if it rains")) assertFalse(s, Assent.ordered(s, q))
        assertFalse("the name is only in the message", Assent.ordered("Tell Kofi Ada is late", "Send “Ada is late” to Ada?"))
        assertFalse("an emoji they never asked for", Assent.ordered("Tell Ada okay", "Send “okay 😂” to Ada?")); assertFalse(Assent.ordered("Tell Ada okay", "Call Ada?"))
    }

    @Test fun `goodbyes and additions are told from other things`() {
        for (s in listOf("Bye", "Okay, bye for now", "Thanks Bodi, bye bye", "Alright, talk to you later", "See you tomorrow", "Goodbye Bodi", "That's all, bye")) assertTrue(s, Assent.isBye(s))
        for (s in listOf("Tell Ada bye", "Say bye to Kofi", "By the way", "Text him see you tomorrow", "Later", "Buy it", "Thank you", "See you at six")) assertFalse(s, Assent.isBye(s))
        for (s in listOf("And then open Snapchat", "Also text Kofi", "Okay, after that call mum")) assertTrue(s, Assent.isMore(s))
        for (s in listOf("Open Snapchat instead", "And cancel that", "No, Kofi", "Actually then forget it")) assertFalse(s, Assent.isMore(s))
    }
}
