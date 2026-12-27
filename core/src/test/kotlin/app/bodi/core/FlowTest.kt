package app.bodi.core

import app.bodi.core.live.Flow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A loudspeaker and a network, both pretend, going forward five milliseconds at a time. */
class FlowTest {
    private val rate = 24_000
    private class Heard(val holes: List<Int>, val startedAt: Int, val pushed: Int, val all: Int)

    /** [arrivals] is when each piece of [ms] milliseconds comes. Returns the silences between the first and the last sound. */
    private fun play(flow: Flow, arrivals: List<Int>, ms: Int = 40, endsAt: Int? = null, holdsBack: Boolean = false): Heard {
        val step = rate / 200; var written = 0; var head = 0; var pushed = 0; var filling = true; var last = 0; var start = -1; var silent = 0; val holes = ArrayList<Int>()
        val base = clock; val coming = ArrayDeque(arrivals.sorted()); var moving = false
        while (clock - base < (arrivals.max() + arrivals.size * ms + 3000)) {
            val t = (clock - base).toInt()
            while (coming.isNotEmpty() && coming.first() <= t) { flow.add(ShortArray(rate * ms / 1000) { 1 }, clock); coming.removeFirst() }
            if (endsAt != null && t in endsAt until endsAt + 5) flow.end()
            while (written - head < rate / 5) when (val d = flow.next(clock, written - head, moving)) { is Flow.Do.Play -> { written += d.sound.size; last = written }; Flow.Do.Push -> { pushed++; written += rate / 5 }; Flow.Do.Wait -> break }
            // Android waits for a full buffer before the first sound.
            if (filling && (!holdsBack || written - head >= rate / 5)) filling = false
            moving = !filling && head < written
            if (moving) { if (head < last) { if (start < 0) start = t else if (silent > 0) holes += silent; silent = 0 } else if (start >= 0) silent += 5; head = minOf(written, head + step) } else if (start >= 0) silent += 5
            clock += 5
        }
        return Heard(holes, start, pushed, head)
    }
    private var clock = 1_000L

    @Test fun `a late piece leaves no hole while there is still sound to play`() {
        // Every sixth piece is 110 ms late, which on 0.8 and 10.0 put silence in the middle of a word.
        val h = play(Flow(rate), (0 until 60).map { it * 38 + if (it % 6 == 5) 110 else 0 }, endsAt = 2600)
        assertEquals(emptyList<Int>(), h.holes); assertTrue("starts after ${h.startedAt} ms", h.startedAt <= 200)
    }

    @Test fun `after one long wait it keeps more in hand, so the next is not heard`() {
        val f = Flow(rate); fun rough() = (0 until 80).map { it * 40 + (it / 20) * 300 }
        val before = play(f, rough()).holes.size; assertTrue("$before", before in 1..3); assertTrue(f.gaps in 1..3)
        repeat(2) { play(f, rough()) }; assertTrue("${play(f, rough()).holes}", play(f, rough()).holes.size < before)
        repeat(20) { play(f, (0 until 60).map { it * 20 }, endsAt = 1300) }; assertEquals("and is quick again once all is well", 160, f.lead)
    }

    @Test fun `one short word is heard at once, even if the phone waits for a full buffer`() {
        val h = play(Flow(rate), listOf(0, 1), endsAt = 5, holdsBack = true); assertTrue(h.startedAt in 0..150); assertEquals(1, h.pushed)
        val unsaid = play(Flow(rate), listOf(0, 1), holdsBack = true); assertTrue("without being told it is over: ${unsaid.startedAt}", unsaid.startedAt in 0..700)
    }

    @Test fun `falling silent forgets everything`() { val f = Flow(rate); f.add(ShortArray(9_000), 0); f.clear(); assertTrue(f.empty); assertEquals(Flow.Do.Wait, f.next(10, 0, false)) }
}
