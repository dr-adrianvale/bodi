package app.bodi.core

import app.bodi.core.live.EchoGuard
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class EchoGuardTest {
    private val guard = EchoGuard()
    private fun sound(loud: Float) = ShortArray(640) { (sin(it * 2 * PI / 40) * loud * 1.414 * 32767).toInt().toShort() }
    private fun ShortArray.silent() = all { it.toInt() == 0 }

    @Test fun `with Bodi quiet, everything gets through`() = repeat(10) { val s = sound(.01f); assertSame(s, guard.pass(s, 0f).single()) }

    @Test fun `Bodi does not hear itself, however well the phone removes it`() {
        for (share in listOf(.02f, .2f, .6f)) {
            val g = EchoGuard(); var leaked = 0
            repeat(100) { i -> val own = .05f + .15f * ((i * 7) % 10) / 10; if (g.pass(sound(own * share), own).any { !it.silent() } && i > 25) leaked++ }
            assertEquals("echo at $share", 0, leaked)
        }
    }

    @Test fun `someone talking over it gets through within an eighth of a second, first word and all`() {
        repeat(50) { guard.pass(sound(.01f), .1f) }
        val out = List(5) { guard.pass(sound(.15f), .1f) }
        assertTrue(out[0].all { it.silent() })
        assertEquals("what was held back follows", 4, out[2].count { !it.silent() })
        assertTrue(out[4].none { it.silent() })
    }

    @Test fun `timing is kept while it is silent`() = repeat(20) { assertEquals(640, guard.pass(sound(.01f), .1f).sumOf { it.size }) }
}
