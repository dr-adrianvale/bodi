package app.bodi.core

import app.bodi.core.live.Crowd
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sqrt

/** Voices here are pretend: the first sample of each piece says whose it is. */
class CrowdTest {
    private val ada = floatArrayOf(1f, 0f, 0f); private val video = floatArrayOf(0f, 1f, 0f)
    private fun sound(who: Int, loud: Float) = ShortArray(640) { if (it == 0) who.toShort() else ((if (it % 2 == 0) loud else -loud) * 32767).toInt().toShort() }
    private fun ShortArray.silent() = all { it.toInt() == 0 }
    private val whose: (FloatArray, (FloatArray?) -> Unit) -> Unit = { s, then ->
        val mine = (s.indices step 640).count { s[it] * 32768 > 1.5f } * 640f / s.size
        then(floatArrayOf(mine, 1 - mine, 0f).let { v -> val l = sqrt(v[0] * v[0] + v[1] * v[1]); floatArrayOf(v[0] / l, v[1] / l, 0f) })
    }
    private fun Crowd.hear(who: Int, loud: Float, times: Int, playing: Boolean = true) = List(times) { pass(sound(who, loud), playing) }.flatten()

    @Test fun `with nothing playing, every sound passes at once and untouched, whoever it is`() {
        for (owner in listOf(ada, null)) { val c = Crowd(owner, whose); repeat(200) { val s = sound(it % 3, .002f); assertSame(s, c.pass(s, false).single()) } }
    }

    @Test fun `a video is never heard, even when it gets louder`() {
        val c = Crowd(ada, whose); assertTrue(c.hear(1, .03f, 500).all { it.silent() }); assertTrue(c.hear(1, .12f, 500).all { it.silent() })
        assertTrue("timing is kept", c.hear(1, .03f, 25).sumOf { it.size } == 25 * 640)
    }

    @Test fun `the owner is heard over it, first word and all, and then it is deaf again`() {
        val c = Crowd(ada, whose); c.hear(1, .03f, 300)
        val said = c.hear(2, .06f, 50)
        assertEquals("every piece of it", 50, said.count { it[0].toInt() == 2 })
        assertTrue("soon", said.indexOfFirst { !it.silent() } <= 32)
        val after = c.hear(1, .03f, 200); assertTrue("${after.count { !it.silent() }} pieces leaked", after.count { !it.silent() } < 50)
        assertTrue(after.takeLast(100).all { it.silent() })
    }

    @Test fun `without knowing the voice, someone clearly louder is heard`() {
        val c = Crowd(null, whose); assertTrue(c.hear(1, .02f, 300).all { it.silent() })
        assertEquals(40, c.hear(2, .1f, 40).count { it[0].toInt() == 2 }); assertTrue(c.hear(1, .02f, 200).takeLast(100).all { it.silent() })
        val broken = Crowd(ada) { _, then -> then(null) }; broken.hear(1, .02f, 300); assertTrue("nor if it can't be told", broken.hear(2, .1f, 40).any { it[0].toInt() == 2 })
    }

    @Test fun `right after its name it listens at once, and a video that stops leaves nothing behind`() {
        val c = Crowd(ada, whose); c.trust(); assertFalse(c.hear(2, .05f, 60).any { it.silent() }); assertTrue(c.hear(1, .03f, 300).takeLast(100).all { it.silent() })
        val s = sound(2, .01f); assertSame(s, c.pass(s, false).single())
    }

    @Test fun `a slow answer about the voice holds nothing up`() {
        var later: (() -> Unit)? = null; val c = Crowd(ada) { s, then -> later = { whose(s, then) } }
        c.hear(1, .03f, 300); later!!(); later = null; c.hear(2, .06f, 20); assertNotNull(later); later!!(); later = null
        c.hear(2, .06f, 9); later!!(); assertTrue(c.hear(2, .06f, 9).any { !it.silent() })
    }
}
