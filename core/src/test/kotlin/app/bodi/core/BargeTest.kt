package app.bodi.core

import app.bodi.core.live.Barge
import app.bodi.core.live.Barge.Sign
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BargeTest {
    /** What it makes of a row of 40 ms pieces, where # is loud. */
    private fun hears(b: Barge, sound: String) = sound.map { b.hear(it == '#') }

    @Test fun `a cough only makes it quieter, for a moment`() {
        val r = hears(Barge(), "..###.......")
        assertTrue(Sign.MAYBE in r); assertFalse(Sign.SURELY in r); assertEquals(Sign.NOTHING, r.last())
    }

    @Test fun `a voice stops it within a third of a second, once`() {
        val r = hears(Barge(), "..##.#####.##..###.##")
        assertEquals(1, r.count { it == Sign.SURELY }); assertTrue("after ${r.indexOf(Sign.SURELY)}", r.indexOf(Sign.SURELY) - 2 < 8)
    }

    @Test fun `it is ready for the next time they speak`() = assertEquals(2, hears(Barge(), "########.........########").count { it == Sign.SURELY })

    @Test fun `crackling is nothing`() = assertTrue(hears(Barge(), "#..#..#..#..#...#..#").all { it == Sign.NOTHING })
}
