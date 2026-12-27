package app.bodi.core.play

import app.bodi.core.action.Phone
import app.bodi.core.action.Picture
import app.bodi.core.action.Touch
import app.bodi.core.screen.Bounds
import app.bodi.core.screen.ScreenSnapshot
import kotlinx.coroutines.delay

/**
 * Plays chess in whatever app shows a board: sees it, knows the rules, chooses, moves, and checks that the piece really moved.
 *
 * No model takes part in a move, so none can be illegal and nothing is waited for. A model is asked once, and only to read
 * a game that was already under way.
 */
class ChessHand(
    private val phone: Phone,
    private val clock: () -> Long,
    /** False if the screen may not be looked at or touched just now. */
    private val allowed: (ScreenSnapshot) -> Boolean,
    /** Reads the pieces off a picture, as the first part of a FEN with white's side at the bottom or, if turned, black's. */
    private val read: suspend (Picture) -> String?,
) {
    private class View(val screen: ScreenSnapshot, val squares: Squares, /** From the top left. */ val stands: List<Stands>, val scale: Float)

    private var game: Chess? = null
    private var app = ""
    /** Where the board was last seen. */
    private var place: Squares? = null
    /** Black is at the bottom. */
    private var turned = false
    /** Which side the user has. */
    private var white = true

    val playing get() = game != null
    fun forget() { game = null }

    private suspend fun view(): View? {
        val s = phone.screen()
        if (!allowed(s)) return null
        // Bodi's own windows only blink out of the picture if they are in the way.
        var p = phone.pixels(clear = false) ?: return null
        var b = BoardEye.find(p, place)
        if (b != null && p.covers(b)) {
            val by = s.width.toFloat() / p.width
            phone.makeRoom(Bounds((b.left * by).toInt(), (b.top * by).toInt(), ((b.left + b.side * 8) * by).toInt(), ((b.top + b.side * 8) * by).toInt())); delay(ROOM_MS)
            p = phone.pixels(clear = false) ?: return null; b = BoardEye.find(p, b)
        }
        if (b == null || p.covers(b)) { p = phone.pixels(clear = true) ?: return null; b = BoardEye.find(p, place) ?: return null }
        place = b
        return View(s, b, BoardEye.see(p, b), s.width.toFloat() / p.width)
    }

    /** What stands on a1 to h8, for whichever way round the board is. */
    private fun View.board(turned: Boolean) = List(64) { sq -> stands[place(sq, turned)] }
    private fun place(sq: Int, turned: Boolean) = if (turned) Chess.row(sq) * 8 + 7 - Chess.col(sq) else (7 - Chess.row(sq)) * 8 + Chess.col(sq)
    private fun Chess.fits(seen: List<Stands>) = (0..63).all { stands(piece(it)) == seen[it] }
    private fun Chess.nearly(seen: List<Stands>) = (0..63).count { stands(piece(it)) != seen[it] } <= 2
    private fun stands(p: Char) = when { p == '.' -> Stands.NOTHING; p.isUpperCase() -> Stands.LIGHT; else -> Stands.DARK }

    /** Finds out where the game stands. Returns what is wrong, or null. */
    private suspend fun follow(v: View): String? {
        if (v.screen.packageName != app) { app = v.screen.packageName; game = null }
        game?.let { g -> after(g, v.board(turned), 3)?.let { game = it; return null } }
        // A new game, or one a move or two old. The side at the bottom is the user's.
        for (t in listOf(false, true)) after(Chess.start(), v.board(t), 2)?.let { turned = t; white = !t; game = it; return null }
        game = null
        val picture = phone.picture() ?: return "This phone doesn't let the screen be photographed."
        val fen = read(picture) ?: return "The pieces couldn't be made out. Say whose turn it is and try again, or start a new game."
        for (t in listOf(false, true)) for (turn in listOf(!t, t)) {
            val g = Chess.read(fen.trim().split(' ')[0] + if (turn) " w" else " b") ?: continue
            // The picture's own colours have the last word on whether it was read well.
            if (g.nearly(v.board(t))) { turned = t; white = !t; game = g; return null }
        }
        return "The pieces were read wrongly, so nothing was moved."
    }

    /** The game after up to [plies] moves that lead to what is seen. */
    private fun after(g: Chess, seen: List<Stands>, plies: Int): Chess? {
        if (g.fits(seen)) return g
        // Each move changes at most four squares.
        if (plies == 0 || (0..63).count { stands(g.piece(it)) != seen[it] } > plies * 4) return null
        for (n in 1..plies) search(g, seen, n)?.let { return it }
        return null
    }
    private fun search(g: Chess, seen: List<Stands>, plies: Int): Chess? {
        for (m in g.moves()) { if (m.promote != null && m.promote != 'q') continue; val next = g.after(m); if (plies == 1) { if (next.fits(seen)) return next } else if ((0..63).count { stands(next.piece(it)) != seen[it] } <= (plies - 1) * 4) search(next, seen, plies - 1)?.let { return it } }
        return null
    }

    class Played(val words: String, /** The game goes on, and the other side is to move. */ val goesOn: Boolean = false)

    /** Makes one move: [said], or the best there is. */
    suspend fun move(said: String?): Played {
        val v = view() ?: return Played("No chess board can be seen on the screen. Open the game first. If a menu or a message covers the board, close it.")
        follow(v)?.let { return Played(it) }
        val g = game!!
        g.over?.let { return Played("The game is over: $it.") }
        if (g.white != white) return Played("It is the other side's turn. You are ${if (white) "white" else "black"}.", goesOn = true)
        val m = if (said.isNullOrBlank()) g.best()!! else g.understand(said) ?: return Played("“${said.take(40)}” is not a legal move here. Legal moves are ${g.moves().take(12).joinToString(" ")}${if (g.moves().size > 12) " and more" else ""}. ${g.best()?.let { "A good one is ${g.spoken(it)}." }.orEmpty()}")
        val words = g.spoken(m)
        for (drag in listOf(false, true)) {
            if (!make(m, v, drag)) continue
            val end = clock() + MOVES_MS
            while (clock() < end) {
                delay(LOOK_MS)
                val now = view() ?: continue
                val next = g.after(m)
                after(next, now.board(turned), 1)?.let { game = it; return Played("Moved: $words." + (it.over?.let { o -> " The game is over: $o." } ?: if (it.white == white) " They have answered already." else ""), goesOn = it.over == null) }
            }
        }
        return Played("The move $words was tried by pressing and by dragging, and the piece did not move. Look: something may be in front of the board, the game may not have started, or it may not be this side's turn.")
    }

    private suspend fun make(m: ChessMove, v: View, drag: Boolean): Boolean {
        fun at(sq: Int) = place(sq, turned).let { i -> v.squares.middle(i % 8, i / 8) }.let { (x, y) -> (x * v.scale).toInt() to (y * v.scale).toInt() }
        val (x, y) = at(m.from); val (toX, toY) = at(m.to)
        val s = phone.screen()
        if (s.packageName != v.screen.packageName || !allowed(s)) return false
        val ok = if (drag) phone.touch(Touch(x, y, toX, toY, DRAG_MS, holdMs = LIFT_MS), s)
        else phone.touch(Touch(x, y), s) && run { delay(BETWEEN_MS); phone.touch(Touch(toX, toY), phone.screen()) }
        // The choice of piece opens on that very square, with the queen first.
        if (ok && m.promote != null) { delay(LOOK_MS); phone.touch(Touch(toX, toY), phone.screen()) }
        return ok
    }

    /** Waits until it is this side's turn. Returns how that went, or null if [until] says to stop or the board has gone. */
    suspend fun wait(until: () -> Boolean): Played? {
        var lost = 0
        while (!until()) {
            delay(WAIT_MS)
            val v = view()
            if (v == null || v.screen.packageName != app) { if (++lost > GONE) { return null }; continue }
            lost = 0
            val was = game ?: return null
            val now = after(was, v.board(turned), 2) ?: continue
            game = now
            now.over?.let { return Played("The game is over: $it.") }
            if (now.white == white) return Played(theirs(was, now)?.let { "They played $it." } ?: "It is your turn.", goesOn = true)
        }
        return null
    }

    private fun theirs(was: Chess, now: Chess) = if (was.white == white) null else was.moves().firstOrNull { was.after(it).placement == now.placement }?.let(was::spoken)

    private companion object {
        const val LOOK_MS = 450L
        const val WAIT_MS = 700L
        const val MOVES_MS = 2_400L
        const val ROOM_MS = 120L
        const val BETWEEN_MS = 130L
        const val DRAG_MS = 280L
        const val LIFT_MS = 90L
        /** Looks in a row without a board, about ten seconds. */
        const val GONE = 14
    }
}
