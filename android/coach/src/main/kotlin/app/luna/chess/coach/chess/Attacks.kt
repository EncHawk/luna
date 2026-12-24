package app.luna.chess.coach.chess

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sign

/**
 * Port of server/chess/attacks.ts: geometric attacks over a piece list. Geometric attacks include pinned
 * defenders; legal exchange captures are filtered by SEE.
 */
object Attacks {
    fun file(sq: String): Int = sq[0] - 'a'
    fun rank(sq: String): Int = sq[1] - '1'

    fun squareAt(x: Int, y: Int): String? = if (x in 0..7 && y in 0..7) "${"abcdefgh"[x]}${y + 1}" else null

    fun distance(a: String, b: String): Int = max(abs(file(a) - file(b)), abs(rank(a) - rank(b)))

    fun attacks(pieces: List<LocatedPiece>, from: String, to: String): Boolean {
        val piece = pieces.firstOrNull { it.square == from } ?: return false
        if (from == to) return false
        val dx = file(to) - file(from)
        val dy = rank(to) - rank(from)
        val x = abs(dx)
        val y = abs(dy)
        when (piece.type) {
            "p" -> return x == 1 && dy == (if (piece.color == Color.WHITE) 1 else -1)
            "n" -> return x * y == 2
            "k" -> return max(x, y) == 1
        }
        if (!((piece.type != "b" && (dx == 0 || dy == 0)) || (piece.type != "r" && x == y))) return false
        for (i in 1 until max(x, y)) {
            val sq = squareAt(file(from) + dx.sign * i, rank(from) + dy.sign * i)
            if (pieces.any { it.square == sq }) return false
        }
        return true
    }

    /** Attacking squares of [side], sorted as strings (JS `.sort()`). */
    fun attackers(pieces: List<LocatedPiece>, target: String, side: Color): List<String> =
        pieces.filter { it.color == side && attacks(pieces, it.square, target) }.map { it.square }.sorted()

    fun kingSafe(pieces: List<LocatedPiece>, side: Color): Boolean {
        val king = pieces.firstOrNull { it.type == "k" && it.color == side } ?: return false
        return attackers(pieces, king.square, side.opposite).isEmpty()
    }
}
