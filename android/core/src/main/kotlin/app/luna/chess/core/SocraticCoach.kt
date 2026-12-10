package app.luna.chess.core

import app.luna.chess.core.model.Classification
import app.luna.chess.core.model.Line
import app.luna.chess.core.model.Move

/**
 * Guess-the-move rounds (the web app's /api/socratic). The engine answer stays hidden behind a handle
 * until the learner confirms a guess. Kept separate from [EngineAnalysis] so the answer cannot leak.
 */
interface SocraticCoach {
    suspend fun start(source: SocraticSource): SocraticRound

    /** The next of three hints (each lowers the score cap). */
    suspend fun hint(handleId: String): Hint

    /**
     * Confirms the learner's (locked) guess and reveals the answer in one call: the result carries the
     * rank, loss, classification, score, best move and lines (the desktop `guess` + `reveal`).
     */
    suspend fun guess(handleId: String, uci: String): GuessResult

    companion object {
        /** Score cap after 0, 1, 2 and 3 hints (desktop `SOCRATIC_SCORE_CAPS`). */
        val SCORE_CAPS = listOf(100, 90, 70, 50)
    }
}

sealed interface SocraticSource {
    data class FromFen(val fen: String) : SocraticSource
    data class FromReview(val reviewId: String, val ply: Int?) : SocraticSource
    data class FromCard(val cardId: String?) : SocraticSource
}

data class SocraticRound(val handleId: String, val fen: String, val sourceLabel: String)

data class Hint(val level: Int, val label: String, val text: String, val highlight: List<Int>, val scoreCap: Int)

data class GuessResult(
    val move: Move,
    val rank: Int?,
    val loss: Double,
    val classification: Classification,
    val score: Int,
    val accepted: Boolean,
    val hintsUsed: Int,
    val scoreCap: Int,
    val bestMove: Move,
    val lines: List<Line>,
)
