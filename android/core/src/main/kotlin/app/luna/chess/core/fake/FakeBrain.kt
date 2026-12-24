package app.luna.chess.core.fake

import app.luna.chess.core.ThreatProbe
import app.luna.chess.core.model.GameStatus
import app.luna.chess.core.model.Line
import app.luna.chess.core.model.Move
import app.luna.chess.core.model.PieceType
import app.luna.chess.core.model.Score
import app.luna.chess.core.model.Side
import app.luna.chess.core.model.Squares
import kotlin.math.abs
import kotlin.math.max

/** One candidate move with its score (White's view) and a short principal variation. */
internal data class Ranked(val move: Move, val score: Score, val pv: List<Move>)

/**
 * Deterministic stand-in for an engine: a two-ply material/centre search with greedy PVs.
 * It is not strong; it only has to make every screen show believable, stable data.
 */
internal class FakeBrain(private val game: FakeChessGame) {
    private val rankCache = object : LinkedHashMap<String, List<Ranked>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Ranked>>?) = size > 128
    }

    /** Static evaluation in centipawns from White's view. */
    fun evaluate(p: Position): Int {
        var score = 0
        for (sq in 0 until 64) {
            val pc = p.board[sq] ?: continue
            val f = Squares.file(sq); val r = Squares.rank(sq)
            val centre = (3.5 - max(abs(f - 3.5), abs(r - 3.5))).toInt()
            val advance = if (pc.side == Side.WHITE) r else 7 - r
            val v = pc.type.value * 100 + when (pc.type) {
                PieceType.PAWN -> advance * 6 + if (f in 3..4) 8 else 0
                PieceType.KNIGHT, PieceType.BISHOP -> centre * 9
                PieceType.QUEEN -> centre * 2
                PieceType.KING -> if (advance <= 1) 15 else -10 * advance
                PieceType.ROOK -> 0
            }
            score += if (pc.side == Side.WHITE) v else -v
        }
        return score
    }

    private fun terminalScore(p: Position): Score? {
        if (Rules.hasLegalMove(p)) return null
        return if (Rules.inCheck(p, p.turn)) Score.mate(if (p.turn == Side.WHITE) -1 else 1) else Score.cp(0)
    }

    /** Two-ply score of [move] from the mover's view (higher is better for the mover). */
    private fun twoPly(p: Position, move: Move): Pair<Int, Move?> {
        val after = Rules.apply(p, move)
        val sign = if (p.turn == Side.WHITE) 1 else -1
        val replies = Rules.legalMoves(after)
        if (replies.isEmpty()) return (if (Rules.inCheck(after, after.turn)) 100_000 else 0) to null
        var worst = Int.MAX_VALUE
        var refutation: Move? = null
        for (reply in replies) {
            val v = sign * evaluate(Rules.apply(after, reply))
            if (v < worst) { worst = v; refutation = reply }
        }
        return worst to refutation
    }

    private fun bestMove(p: Position): Move? =
        Rules.legalMoves(p).maxByOrNull { twoPly(p, it).first }

    /** All legal moves ranked best-first for the side to move, each with a short PV. Cached per FEN. */
    fun rank(fen: String): List<Ranked> {
        synchronized(rankCache) { rankCache[fen]?.let { return it } }
        val p = Rules.parse(fen)
        val sign = if (p.turn == Side.WHITE) 1 else -1
        val scored = Rules.legalMoves(p).map { m ->
            val (v, _) = twoPly(p, m)
            Triple(m, v, v >= 100_000)
        }.sortedByDescending { it.second }
        val ranked = scored.mapIndexed { index, (m, v, mates) ->
            val score = if (mates) Score.mate(sign) else Score.cp(sign * v)
            Ranked(m, score, if (index < 5) greedyPv(p, m) else listOf(m))
        }
        synchronized(rankCache) { rankCache[fen] = ranked }
        return ranked
    }

    private fun greedyPv(p: Position, first: Move, plies: Int = 6): List<Move> {
        val pv = arrayListOf(first)
        var cur = Rules.apply(p, first)
        repeat(plies - 1) {
            val next = bestMove(cur) ?: return pv
            pv += next
            cur = Rules.apply(cur, next)
        }
        return pv
    }

    fun lines(fen: String, multiPv: Int, depth: Int, jitter: Boolean): List<Line> =
        rank(fen).take(multiPv).mapIndexed { i, r ->
            val wobble = if (jitter && r.score.cp != null) ((depth * 37 + i * 11) % 15) - 7 else 0
            Line(
                rank = i + 1, move = r.move,
                score = r.score.cp?.let { Score.cp(it + wobble) } ?: r.score,
                depth = depth, pvSan = r.pv.map { it.san }, pvUci = r.pv.map { it.uci },
            )
        }

    /** Best score of the position (White's view); terminal positions are scored directly. */
    fun score(fen: String): Score {
        val p = Rules.parse(fen)
        terminalScore(p)?.let { return it }
        return rank(fen).first().score
    }

    fun status(fen: String): GameStatus = game.view(fen).status

    /** Null-move threat probe: let the opponent move twice and see what they would do. */
    fun threat(fen: String): ThreatProbe {
        val p = Rules.parse(fen)
        if (Rules.inCheck(p, p.turn)) return ThreatProbe(real = false, skippedReason = "in_check")
        val passed = Position(p.board, p.turn.opposite, p.castling, null, p.halfmove, p.fullmove)
        if (Rules.inCheck(passed, passed.turn.opposite)) return ThreatProbe(real = false, skippedReason = "illegal_null_move")
        val ranked = rank(passed.toFen())
        val best = ranked.firstOrNull() ?: return ThreatProbe(real = false)
        val gain = (best.score.cp ?: 10_000) * (if (passed.turn == Side.WHITE) 1 else -1) -
            evaluate(passed) * (if (passed.turn == Side.WHITE) 1 else -1)
        val real = best.move.capture && gain >= 150 || best.move.mate || best.score.mate != null
        return ThreatProbe(real = real, threatMove = best.move, pvSan = best.pv.map { it.san })
    }

    /** Win% for [side] in a scored position. */
    fun winFor(score: Score, side: Side): Double = if (side == Side.WHITE) score.winPct else 100 - score.winPct
}
