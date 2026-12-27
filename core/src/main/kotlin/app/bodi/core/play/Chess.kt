package app.bodi.core.play

import kotlin.math.abs

/** From one square to another, 0 to 63 from a1 to h8. [promote] is the piece a pawn turns into. */
data class ChessMove(val from: Int, val to: Int, val promote: Char? = null) {
    override fun toString() = Chess.name(from) + Chess.name(to) + (promote?.lowercaseChar() ?: "")
}

/**
 * The rules of chess, and a player good enough to be a real opponent, all on the phone.
 *
 * A language model guesses at chess: it forgets where pieces are and moves a queen through her own pawns. Rules do not guess.
 * Capital letters are white, small letters are black, and '.' is an empty square.
 */
class Chess private constructor(private val at: CharArray, val white: Boolean, /** Who may still castle, as in "KQkq". */ private val castle: String, private val passing: Int) {
    fun piece(square: Int) = at[square]
    val placement get() = String(at)

    /** Every move the rules allow. */
    fun moves(): List<ChessMove> = rough().filter { m -> after(m).let { !it.attacked(it.king(white), !white) } }

    val check get() = attacked(king(white), !white)
    /** How it ended, or null. */
    val over: String? get() = when {
        moves().isNotEmpty() -> if (at.count { it != '.' } == 2) "a draw" else null
        check -> "checkmate, and ${if (white) "black" else "white"} wins"
        else -> "a draw, because there is no move left"
    }

    fun after(m: ChessMove): Chess {
        val b = at.copyOf(); val p = b[m.from]
        val took = b[m.to] != '.'
        b[m.from] = '.'; b[m.to] = m.promote?.let { if (white) it.uppercaseChar() else it.lowercaseChar() } ?: p
        val pawn = p.lowercaseChar() == 'p'
        if (pawn && !took && col(m.from) != col(m.to)) b[row(m.from) * 8 + col(m.to)] = '.'
        if (p.lowercaseChar() == 'k' && abs(m.to - m.from) == 2) {
            val (a, z) = if (m.to > m.from) m.from + 3 to m.from + 1 else m.from - 4 to m.from - 1
            b[z] = b[a]; b[a] = '.'
        }
        val still = castle.filterNot { c -> HOME[c]!!.let { (k, r) -> m.from == k || m.from == r || m.to == r } }
        return Chess(b, !white, still, if (pawn && abs(m.to - m.from) == 16) (m.from + m.to) / 2 else -1)
    }

    private fun king(ofWhite: Boolean) = at.indexOf(if (ofWhite) 'K' else 'k')
    private fun mine(c: Char) = c != '.' && c.isUpperCase() == white

    private fun rough(loud: Boolean = false): List<ChessMove> {
        val all = ArrayList<ChessMove>(48)
        for (s in 0..63) {
            val p = at[s]; if (!mine(p)) continue
            when (p.lowercaseChar()) {
                'p' -> pawn(s, loud, all)
                'n' -> LEAPS.forEach { (x, y) -> step(s, x, y)?.let { go(s, it, loud, all) } }
                'k' -> { WAYS.forEach { (x, y) -> step(s, x, y)?.let { go(s, it, loud, all) } }; if (!loud) castling(s, all) }
                else -> for ((x, y) in WAYS) {
                    if (p.lowercaseChar() == 'r' && x != 0 && y != 0 || p.lowercaseChar() == 'b' && (x == 0 || y == 0)) continue
                    var t = step(s, x, y)
                    while (t != null) { go(s, t, loud, all); if (at[t] != '.') break; t = step(t, x, y) }
                }
            }
        }
        return all
    }

    private fun go(s: Int, t: Int, loud: Boolean, all: MutableList<ChessMove>) { if (if (at[t] == '.') !loud else !mine(at[t])) all += ChessMove(s, t) }

    private fun pawn(s: Int, loud: Boolean, all: MutableList<ChessMove>) {
        val up = if (white) 1 else -1
        fun add(t: Int) { if (row(t) == 0 || row(t) == 7) "qnrb".forEach { all += ChessMove(s, t, it) } else all += ChessMove(s, t) }
        val one = step(s, 0, up) ?: return
        if (at[one] == '.' && (!loud || row(one) == 0 || row(one) == 7)) {
            add(one)
            if (!loud && row(s) == (if (white) 1 else 6)) step(s, 0, 2 * up)?.let { if (at[it] == '.') all += ChessMove(s, it) }
        }
        for (x in intArrayOf(-1, 1)) step(s, x, up)?.let { if (at[it] != '.' && !mine(at[it]) || it == passing) add(it) }
    }

    private fun castling(s: Int, all: MutableList<ChessMove>) {
        for (c in castle) {
            if (c.isUpperCase() != white) continue
            val (k, r) = HOME[c]!!
            if (s != k || at[r].lowercaseChar() != 'r' || !mine(at[r])) continue
            val between = if (r > k) k + 1 until r else r + 1 until k
            val way = if (r > k) 1 else -1
            if (between.all { at[it] == '.' } && (0..2).none { attacked(k + it * way, !white) }) all += ChessMove(k, k + 2 * way)
        }
    }

    private fun attacked(s: Int, byWhite: Boolean): Boolean {
        if (s < 0) return true
        fun their(t: Int?, kinds: String) = t != null && at[t] != '.' && at[t].isUpperCase() == byWhite && at[t].lowercaseChar() in kinds
        val down = if (byWhite) -1 else 1
        if (their(step(s, -1, down), "p") || their(step(s, 1, down), "p")) return true
        if (LEAPS.any { (x, y) -> their(step(s, x, y), "n") }) return true
        for ((x, y) in WAYS) {
            var t = step(s, x, y); var near = true
            while (t != null) {
                if (at[t] != '.') { if (their(t, if (x == 0 || y == 0) "rq" else "bq") || near && their(t, "k")) return true; break }
                t = step(t, x, y); near = false
            }
        }
        return false
    }

    // ---- Choosing -------------------------------------------------------------------------------

    /** The best move it finds within [ms]. Null if there is none. */
    fun best(ms: Long = 900, clock: () -> Long = { System.nanoTime() / 1_000_000 }): ChessMove? {
        var order = moves().sortedByDescending(::promise)
        if (order.size < 2) return order.firstOrNull()
        BOOK[placement]?.let { good -> order.filter { it.toString() in good }.randomOrNull()?.let { return it } }
        val end = clock() + ms
        var best = order[0]
        for (depth in 1..12) {
            var alpha = -WON * 2; val scores = HashMap<ChessMove, Int>()
            for (m in order) {
                val v = try { -after(m).search(depth - 1, -WON * 2, -alpha, 1, end, clock) } catch (_: Late) { return best }
                scores[m] = v
                if (v > alpha) { alpha = v; if (m != best) best = m }
            }
            order = order.sortedByDescending { scores[it] }; best = order[0]
            if (abs(alpha) > WON / 2) return best
        }
        return best
    }

    private object Late : Exception() { private fun readResolve(): Any = Late; override fun fillInStackTrace(): Throwable = this }

    private fun search(depth: Int, low: Int, high: Int, deep: Int, end: Long, clock: () -> Long): Int {
        if (clock() > end) throw Late
        val inCheck = check
        // Never stops in the middle of an exchange, or it would think a taken queen was free.
        if (depth <= 0 && !inCheck || deep > 24) return quiet(low, high, 0)
        var alpha = low; var any = false
        for (m in rough().sortedByDescending(::promise)) {
            val next = after(m)
            if (next.attacked(next.king(white), !white)) continue
            any = true
            val v = -next.search(depth - 1, -high, -alpha, deep + 1, end, clock)
            if (v >= high) return v
            if (v > alpha) alpha = v
        }
        return if (any) alpha else if (inCheck) -WON + deep else 0
    }

    private fun quiet(low: Int, high: Int, deep: Int): Int {
        val now = worth()
        if (now >= high || deep > 6) return now
        var alpha = maxOf(low, now)
        for (m in rough(loud = true).sortedByDescending(::promise)) {
            val next = after(m)
            if (next.attacked(next.king(white), !white)) continue
            val v = -next.quiet(-high, -alpha, deep + 1)
            if (v >= high) return v
            if (v > alpha) alpha = v
        }
        return alpha
    }

    private fun promise(m: ChessMove) = (if (at[m.to] != '.') 10 * value(at[m.to]) - value(at[m.from]) + 1000 else 0) + (if (m.promote == 'q') 9000 else 0) + place(at[m.from], m.to) - place(at[m.from], m.from)

    /** How good it is for whoever moves next, in hundredths of a pawn. */
    private fun worth(): Int {
        var v = 0
        for (s in 0..63) { val p = at[s]; if (p != '.') { val x = value(p) + place(p, s); v += if (p.isUpperCase()) x else -x } }
        return if (white) v else -v
    }

    /** Knights and bishops belong in the middle, pawns forward, and the king at home until few are left. */
    private fun place(p: Char, s: Int): Int {
        val r = if (p.isUpperCase()) row(s) else 7 - row(s); val c = col(s)
        val middle = 6 - (abs(2 * c - 7) + abs(2 * row(s) - 7)) / 2
        return when (p.lowercaseChar()) {
            'p' -> r * r * 2 + if (c in 3..4) r * 9 else if (c == 2 || c == 5) r * 3 else 0
            'n' -> middle * 9 - 25 - inTheWay(p, r, c); 'b' -> middle * 3 - (if (r == 0) 16 else 0) - inTheWay(p, r, c)
            'r' -> if (r == 6) 20 else if (c in 3..4) 6 else 0
            'q' -> middle * 2 - if (r in 2..5) 6 else 0
            else -> if (at.count { it != '.' } > 12) (if (r == 0) (if (c == 6 || c == 2) 35 else 5) else -30 * r) else middle * 8
        }
    }

    /** A piece in front of a middle pawn that has not moved keeps half the army at home. */
    private fun inTheWay(p: Char, r: Int, c: Int) = if (r == 2 && c in 3..4 && at[(if (p.isUpperCase()) 1 else 6) * 8 + c] == (if (p.isUpperCase()) 'P' else 'p')) 35 else 0

    // ---- Words ----------------------------------------------------------------------------------

    /** The move meant by "e4", "e2e4", "knight f3", "Nf3", "queen takes d5" or "castle". Null if none or several fit. */
    fun understand(said: String): ChessMove? {
        val all = moves()
        val s = said.lowercase().replace('-', ' ').replace(Regex("[^a-z0-9 ]"), " ").trim()
        if (Regex("castle|castling|o ?o|0 ?0").containsMatchIn(s)) {
            val far = Regex("queen|long|o ?o ?o|0 ?0 ?0").containsMatchIn(s)
            return all.singleOrNull { at[it.from].lowercaseChar() == 'k' && it.to - it.from == if (far) -2 else 2 }
        }
        val squares = SQUARE.findAll(s).map { square(it.value) }.toList()
        val to = squares.lastOrNull() ?: return null
        val from = squares.dropLast(1).lastOrNull()
        val rest = SQUARE.replace(s, " ")
        val kind = NAMES.entries.firstOrNull { Regex("\\b${it.key}\\b").containsMatchIn(rest) }?.value ?: Regex("(?:^| )([nbrqk])x?[a-h1-8]?(?: |$)").find(rest)?.groupValues?.get(1)?.get(0)
        val turn = Regex("(?:promote|to|into|a|=) ?(?:a )?(queen|rook|bishop|knight)").find(rest)?.groupValues?.get(1)?.let(NAMES::get) ?: Regex("[a-h][18]([qrbn])\\b").find(s)?.groupValues?.get(1)?.get(0) ?: 'q'
        val fits = all.filter { it.to == to && (from == null || it.from == from) && (it.promote == null || it.promote == turn) }
        if (from != null) return fits.singleOrNull()
        return fits.filter { at[it.from].lowercaseChar() == (kind ?: 'p') }.singleOrNull()
    }

    /** "knight to f3, check". */
    fun spoken(m: ChessMove): String {
        val p = at[m.from].lowercaseChar(); val next = after(m)
        val what = if (p == 'k' && abs(m.to - m.from) == 2) "castles" else "${NAMES.entries.first { it.value == p }.key} ${if (at[m.to] != '.') "takes ${NAMES.entries.first { it.value == at[m.to].lowercaseChar() }.key} on" else "to"} ${name(m.to)}"
        return what + (m.promote?.let { c -> ", now a ${NAMES.entries.first { it.value == c }.key}" } ?: "") + when { next.moves().isEmpty() && next.check -> ", checkmate"; next.check -> ", check"; else -> "" }
    }

    companion object {
        private const val WON = 100_000
        private val LEAPS = listOf(1 to 2, 2 to 1, 2 to -1, 1 to -2, -1 to -2, -2 to -1, -2 to 1, -1 to 2)
        private val WAYS = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1, 1 to 1, 1 to -1, -1 to 1, -1 to -1)
        private val HOME = mapOf('K' to (4 to 7), 'Q' to (4 to 0), 'k' to (60 to 63), 'q' to (60 to 56))
        private val NAMES = linkedMapOf("pawn" to 'p', "knight" to 'n', "horse" to 'n', "bishop" to 'b', "rook" to 'r', "castle" to 'r', "queen" to 'q', "king" to 'k')
        private val SQUARE = Regex("[a-h] ?[1-8]")
        private const val START = "RNBQKBNRPPPPPPPP................................pppppppprnbqkbnr"
        /** Sound first moves, so that a game does not begin the same way every time. */
        private val BOOK = mapOf(START to setOf("e2e4", "d2d4", "c2c4", "g1f3", "e7e5", "c7c5", "e7e6", "d7d5", "g8f6"))

        fun start() = Chess(START.toCharArray(), true, "KQkq", -1)

        /** Pieces as in the first part of a FEN, and whose turn it is. Null if that can't be a game. */
        fun read(fen: String): Chess? {
            val parts = fen.trim().split(Regex("\\s+"))
            val rows = parts[0].split('/'); if (rows.size != 8) return null
            val b = CharArray(64) { '.' }
            rows.forEachIndexed { i, r ->
                var c = 0
                for (x in r) { if (x.isDigit()) c += x - '0' else { if (c > 7 || x.lowercaseChar() !in "pnbrqk") return null; b[(7 - i) * 8 + c++] = x } }
                if (c != 8) return null
            }
            return of(b, parts.getOrNull(1) != "b")
        }

        fun of(b: CharArray, white: Boolean): Chess? {
            if (b.count { it == 'K' } != 1 || b.count { it == 'k' } != 1) return null
            // A king and rook still at home may castle, as far as anyone can see.
            val castle = "KQkq".filter { c -> HOME[c]!!.let { (k, r) -> b[k] == (if (c.isUpperCase()) 'K' else 'k') && b[r] == (if (c.isUpperCase()) 'R' else 'r') } }
            return Chess(b.copyOf(), white, castle, -1).takeUnless { it.attacked(it.king(!white), white) }
        }

        fun name(s: Int) = "${'a' + col(s)}${row(s) + 1}"
        fun square(n: String) = n.filter { it != ' ' }.let { (it[1] - '1') * 8 + (it[0] - 'a') }
        fun row(s: Int) = s shr 3
        fun col(s: Int) = s and 7
        private fun step(s: Int, x: Int, y: Int): Int? { val c = col(s) + x; val r = row(s) + y; return if (c in 0..7 && r in 0..7) r * 8 + c else null }
        private fun value(p: Char) = when (p.lowercaseChar()) { 'p' -> 100; 'n' -> 320; 'b' -> 330; 'r' -> 500; 'q' -> 900; 'k' -> 20_000; else -> 0 }
    }
}
