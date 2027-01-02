package app.luna.chess.coach.training

import app.luna.chess.coach.LunaError
import app.luna.chess.coach.WinProb
import app.luna.chess.coach.analysis.AnalysisResult
import app.luna.chess.coach.analysis.Probes
import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.Move
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.facts.MistakePly
import app.luna.chess.coach.facts.Motifs
import app.luna.chess.coach.facts.phase
import app.luna.chess.coach.json.JsonEncodable

/** What the deck needs from one reviewed ply. */
data class ReviewedPly(
    val ply: Int,
    val color: Color,
    val fenBefore: String,
    val uci: String,
    val move: Move,
    val bestMove: Move,
    val loss: Double,
    val classification: String,
    val flags: List<String>,
    val analysis: AnalysisResult,
    val afterAnalysis: AnalysisResult,
) {
    val isMistake: Boolean get() = classification == "mistake" || classification == "blunder"
}

data class DeckCard(
    val fen: String,
    val bestUci: String,
    val accepted: List<String>,
    val playedUci: String,
    val tags: List<String>,
    val phase: String,
    val gameId: String,
    val ply: Int,
) : JsonEncodable {
    override fun toJson(): Map<String, Any?> = linkedMapOf("fen" to fen, "bestUci" to bestUci, "accepted" to accepted, "playedUci" to playedUci,
        "tags" to tags, "phase" to phase, "gameId" to gameId, "ply" to ply)
}

data class CardAnswer(val correct: Boolean, val bestMove: Move, val accepted: List<Move>, val playedMove: Move, val schedule: Schedule) : JsonEncodable {
    override fun toJson(): Map<String, Any?> = linkedMapOf("correct" to correct,
        "answer" to linkedMapOf("bestMove" to bestMove, "accepted" to accepted, "playedMove" to playedMove), "schedule" to schedule)
}

/** Port of server/training/deck.ts. */
object Deck {
    fun cardsFromPlies(gameId: String, plies: List<ReviewedPly>, side: Color?, probesByPly: Map<Int, Probes> = emptyMap()): List<DeckCard> =
        plies.filter { (side == null || it.color == side) && it.isMistake }.map { ply ->
            val position = Position.fromStrictFen(ply.fenBefore)
            val best = ply.analysis.lines.first()
            fun win(line: app.luna.chess.coach.analysis.Line) = WinProb.forSide(line.score, position.turn).winPct
            DeckCard(
                // Identity ignores clocks; a playable six-field FEN is kept in storage.
                fen = position.fen().split(" ").take(4).joinToString(" ") + " 0 1",
                bestUci = best.move.uci,
                accepted = ply.analysis.lines.filter { win(best) - win(it) <= 2 }.map { it.move.uci },
                playedUci = ply.uci,
                tags = Motifs.mistakeTags(MistakePly(ply.fenBefore, ply.move, ply.bestMove, ply.flags, ply.loss), ply.afterAnalysis, probesByPly[ply.ply]),
                phase = phase(position), gameId = gameId, ply = ply.ply,
            )
        }

    fun grade(fen: String, bestUci: String, accepted: List<String>, playedUci: String, previous: Schedule, move: String, ms: Long, hintsUsed: Int, now: Long): CardAnswer {
        val legal = Position.fromStrictFen(fen).legalMoves()
        if (legal.none { it.uci == move }) throw LunaError("illegal_move", "Choose a legal move for this card")
        val correct = move in accepted
        fun of(uci: String) = legal.first { it.uci == uci }
        return CardAnswer(correct, of(bestUci), accepted.map(::of), of(playedUci), Sm2.schedule(previous, Sm2.answerQuality(correct, ms, hintsUsed), now))
    }
}
