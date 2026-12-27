package app.bodi.core

import app.bodi.core.action.Phone
import app.bodi.core.action.Touch
import app.bodi.core.play.BoardEye
import app.bodi.core.play.Chess
import app.bodi.core.play.ChessHand
import app.bodi.core.play.Pixels
import app.bodi.core.play.Stands
import app.bodi.core.screen.ScreenSnapshot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ChessTest {
    private fun count(c: Chess, depth: Int): Int = if (depth == 0) 1 else c.moves().sumOf { count(c.after(it), depth - 1) }

    /** The known numbers of positions after so many moves. One wrong rule and they are off. */
    @Test fun `the rules are exactly those of chess`() {
        assertEquals(listOf(20, 400, 8902), (1..3).map { count(Chess.start(), it) })
        assertEquals("castling, pins, en passant and promotion", listOf(48, 2039), (1..2).map { count(Chess.read("r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w")!!, it) })
        assertEquals(listOf(14, 191, 2812), (1..3).map { count(Chess.read("8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w")!!, it) })
    }

    @Test fun `the queen can't jump over her pawns`() {
        assertNull(Chess.start().understand("queen to d5")); assertTrue(Chess.start().moves().none { it.toString().startsWith("d1") })
    }

    @Test fun `it takes what is free, sees mate, and doesn't walk into one`() {
        assertEquals("a1a8", Chess.read("6k1/5ppp/8/8/8/8/5PPP/R5K1 w")!!.best(400).toString())
        assertEquals("d1d5", Chess.read("4k3/8/8/3q4/8/8/8/3RK3 w")!!.best(300).toString())
        val after = Chess.start().let { c -> listOf("e4", "e5", "bishop c4", "knight c6", "queen h5").fold(c) { b, m -> b.after(b.understand(m)!!) } }
        val mate = after.moves().filter { m -> after.after(m).let { n -> n.moves().any { n.after(it).over?.contains("checkmate") == true } } }
        assertTrue("it saw the mate coming", after.best(1200) !in mate)
    }

    @Test fun `moves are understood the way people say them`() {
        val c = Chess.start()
        assertEquals(listOf("e2e4", "g1f3", "g1f3", "d2d4", null, null), listOf("e4", "Nf3", "knight to f3", "d2 d4", "e5", "hello").map { c.understand(it)?.toString() })
        val castles = Chess.read("r3k2r/8/8/8/8/8/8/R3K2R w")!!
        assertEquals(listOf("e1g1", "e1c1", "e1g1"), listOf("castle", "castle queenside", "O-O").map { castles.understand(it).toString() })
        assertEquals("pawn to e4", c.spoken(c.understand("e4")!!))
    }

    @Test fun `what can't be a game is turned away`() { assertNull(Chess.read("8/8/8/8/8/8/8/8 w")); assertNull(Chess.read("nonsense")); assertNotNull(Chess.read("4k3/8/8/8/8/8/8/4K3 b")) }

    @Test fun `a board is found on any screen, close enough to press, and a wall of pictures is not one`() {
        for ((light, dark) in listOf(0xEEEED2 to 0x769656, 0xF0D9B5 to 0xB58863, 0xDEE3E6 to 0x8CA2AD)) {
            val p = drawn(1080, 2340, 24, 610, 129, light, dark)
            val b = BoardEye.find(p)!!
            assertTrue("$b", kotlin.math.abs(b.left - 24) < 4 && kotlin.math.abs(b.top - 610) < 4 && kotlin.math.abs(b.side - 129) < 1)
            val seen = BoardEye.see(p, b)
            assertEquals(List(16) { Stands.DARK } + List(32) { Stands.NOTHING } + List(16) { Stands.LIGHT }, seen)
        }
        assertNull(BoardEye.find(Pixels(1080, 2340, IntArray(1080 * 2340) { i -> val x = i % 1080 / 360; val y = i / 1080 / 360; (x * 73 + y * 131) * 40503 and 0xFFFFFF })))
        assertNull(BoardEye.find(Pixels(1080, 2340, IntArray(1080 * 2340) { 0xFFFFFF })))
    }

    private fun drawn(w: Int, h: Int, left: Int, top: Int, side: Int, light: Int, dark: Int) = Pixels(w, h, IntArray(w * h) { i ->
        val x = i % w - left; val y = i / w - top
        if (x < 0 || y < 0 || x >= side * 8 || y >= side * 8) 0x302E2B else {
            val c = x / side; val r = y / side
            val dx = x % side - side / 2; val dy = y % side - side / 2
            val far = dx * dx + dy * dy; val round = side * side / 10
            when {
                r < 2 && far < round -> 0x222222
                r > 5 && far < round * 8 / 10 -> 0xF8F8F8
                r > 5 && far < round -> 0x333333
                r in 4..5 && c == 4 && far < side * side / 60 -> 0x888888
                (r + c) % 2 == 0 -> light
                else -> dark
            }
        }
    })

    /** An app with a board, that lets a piece be moved by pressing, or only by dragging. */
    private class Board(var game: Chess, val turned: Boolean, val drags: Boolean, val answers: Boolean) : Phone by FakePhone(screen("org.lichess", node(0, "Menu"), app = "Lichess")) {
        var picked = -1; val made = ArrayList<String>()
        private fun square(x: Int, y: Int) = ((x - 24) / 129 to (y - 610) / 129).let { (c, r) -> if (turned) r * 8 + 7 - c else (7 - r) * 8 + c }
        override suspend fun screen() = ScreenSnapshot("org.lichess", "Lichess", nodes = listOf(node(0, "Menu")), width = 1080, height = 2340)
        override suspend fun touch(touch: Touch, on: ScreenSnapshot): Boolean {
            val at = square(touch.x, touch.y); val to = square(touch.toX, touch.toY)
            if (drags) { if (at != to) go(at, to) } else if (picked >= 0 && at != picked) { go(picked, at); picked = -1 } else picked = at
            return true
        }
        private fun go(a: Int, b: Int) { val m = game.moves().firstOrNull { it.from == a && it.to == b } ?: return; made += m.toString(); game = game.after(m); if (answers) game = game.after(game.moves()[0]) }
        override suspend fun pixels(clear: Boolean): Pixels {
            val seen = List(64) { i -> val r = i / 8; val c = i % 8; game.piece(if (turned) r * 8 + 7 - c else (7 - r) * 8 + c) }
            return Pixels(540, 1170, IntArray(540 * 1170) { i ->
                val x = i % 540 * 2 - 24; val y = i / 540 * 2 - 610
                if (x < 0 || y < 0 || x >= 1032 || y >= 1032) 0x302E2B else {
                    val c = x / 129; val r = y / 129; val dx = x % 129 - 64; val dy = y % 129 - 64; val p = seen[r * 8 + c]
                    if (p != '.' && dx * dx + dy * dy < 1500) (if (p.isUpperCase()) 0xF4F4F4 else 0x2A2A2A) else if ((r + c) % 2 == 0) 0xEBECD0 else 0x739552
                }
            })
        }
    }
    private fun kotlinx.coroutines.test.TestScope.hand(p: Phone, fen: String? = null) = ChessHand(p, { testScheduler.currentTime }, { true }) { fen }

    @Test fun `it sees the board, moves a piece in any app, and checks that it moved`() = runTest {
        for (drags in listOf(false, true)) {
            val app = Board(Chess.start(), turned = false, drags = drags, answers = false); val h = hand(app)
            val r = h.move("knight to f3"); assertEquals(r.words, listOf("g1f3"), app.made); assertTrue(r.goesOn); assertTrue("other side" in h.move(null).words)
        }
    }

    @Test fun `it plays black from the other side, follows the answers, and turns down what is not legal`() = runTest {
        val app = Board(Chess.start().let { it.after(it.understand("e4")!!) }, turned = true, drags = false, answers = true); val h = hand(app)
        assertTrue("not a legal move" in h.move("queen to d4").words); assertTrue(app.made.isEmpty())
        repeat(5) { val r = h.move(null); assertTrue(r.words, r.words.startsWith("Moved")) }
        assertEquals(5, app.made.size)
    }

    @Test fun `a game already under way is read once, and a wrong reading moves nothing`() = runTest {
        val fen = "r1bqkbnr/pppp1ppp/2n5/4p3/2B1P3/5Q2/PPPP1PPP/RNB1K1NR"
        val app = Board(Chess.read("$fen w")!!, turned = false, drags = false, answers = false)
        assertTrue("read wrongly" in hand(app, "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR").move(null).words)
        assertTrue(hand(app, fen).move(null).words.contains("checkmate")); assertEquals(listOf("f3f7"), app.made)
    }
}
