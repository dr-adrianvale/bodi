package app.bodi.core

import app.bodi.core.wake.*
import org.junit.Assert.*
import org.junit.Test

class WakeTest {
    private val quiet = FloatArray(WakeEar.CHUNK); private val loud = FloatArray(WakeEar.CHUNK) { if (it % 2 == 0) .1f else -.1f }

    /** Hears a phrase that began and ended within one ear's life, except in the tenth of a second it is deaf, like the real one. */
    private class Pretend(val phrase: () -> String?) : Spotter {
        var open = 0; var started = 0
        override fun fresh(): Ear { open++; started++; return object : Ear { var n = 0; override fun hear(sound: FloatArray): String? { n++; return if (n == 16) null else phrase() }; override fun close() { open-- } } }
    }

    @Test fun `runs nothing in a quiet room`() {
        val s = Pretend { null }; val w = WakeEar(s); repeat(600) { w.hear(quiet) }
        assertEquals(0, s.started); w.hear(loud); assertEquals(1, s.open); repeat(40) { w.hear(quiet) }; assertEquals("and stops again", 0, s.open)
    }

    @Test fun `is never deaf, whenever the phrase comes`() {
        for (at in 1..60) {
            var say: String? = null; val w = WakeEar(Pretend { say })
            repeat(at) { w.hear(loud) }; say = "bodi"
            val clip = w.hear(loud); assertNotNull("after $at", clip); assertTrue(clip!!.size <= 15 * WakeEar.CHUNK)
            assertNull("once only", w.hear(loud))
        }
    }

    @Test fun `ignores hey buddy, and never runs away with the memory`() {
        var say: String? = "no0"; val s = Pretend { say }; val w = WakeEar(s); w.hear(loud); say = "bodi"; assertNull(w.hear(loud))
        say = null; repeat(5000) { w.hear(loud) }; assertTrue("${s.open} open", s.open <= 4); w.rest(); assertEquals(0, s.open)
    }

    @Test fun `answers the owner, not others, and asks for proof after three tries`() {
        var t = 0L; val d = Doorman { t }; val me = floatArrayOf(1f, 0f, 0f); val hoarse = floatArrayOf(.2f, 1f, 0f)
        assertEquals(Doorman.Answer.YES, d.judge(me, floatArrayOf(.9f, .3f, 0f)))
        val got = List(8) { t += 2000; d.judge(me, hoarse) }
        assertEquals(listOf(Doorman.Answer.NO, Doorman.Answer.NO, Doorman.Answer.PROVE_IT), got.take(3)); assertTrue("not again soon", got.drop(3).all { it == Doorman.Answer.NO })
        val slow = Doorman { t }; assertTrue("a stranger now and then is just ignored", List(10) { t += 20_000; slow.judge(me, hoarse) }.all { it == Doorman.Answer.NO })
    }

    @Test fun `a voice is learnt from samples that agree`() {
        val a = floatArrayOf(1f, .1f); val b = floatArrayOf(10f, 0f); val other = floatArrayOf(0f, 1f)
        assertTrue(VoicePrint.fits(listOf(a), b)); assertFalse(VoicePrint.fits(listOf(a, b), other)); assertTrue(VoicePrint.likeness(VoicePrint.blend(listOf(a, b)), a) > .99f)
        assertEquals(0f, VoicePrint.likeness(a, FloatArray(3))); assertEquals(0f, VoicePrint.likeness(FloatArray(2), a))
    }
}
