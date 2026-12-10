package app.luna.chess.core

import app.luna.chess.core.model.GameStatus
import app.luna.chess.core.model.Line
import app.luna.chess.core.model.Move
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Engine boundary. The real implementation will drive Stockfish through the NDK (and lc0/Maia for the
 * human-move model); until then [app.luna.chess.core.fake.FakeEngineAnalysis] produces plausible lines.
 */
interface EngineAnalysis {
    val status: StateFlow<EngineStatus>

    /** Streams one update per completed depth until [depth]. Cancel the collector to stop the search. */
    fun analyze(fen: String, depth: Int, multiPv: Int): Flow<AnalysisUpdate>

    /** Null-move threat probe: what would the opponent do if the side to move passed? */
    suspend fun threat(fen: String): ThreatProbe

    /** Human (Maia) move probabilities at a rating. */
    suspend fun humanMoves(fen: String, rating: Int): HumanLike

    /** The engine's reply when playing a game, at a human-like strength. Null when the game is over. */
    suspend fun playMove(fen: String, rating: Int): Move?
}

enum class EngineState { READY, SEARCHING, OFFLINE }

data class EngineStatus(
    val name: String = "Stockfish",
    val state: EngineState = EngineState.READY,
    val busy: Int = 0,
    val poolSize: Int = 1,
    val depth: Int = 0,
    val maiaAvailable: Boolean = true,
    val maiaRatings: List<Int> = listOf(1100, 1300, 1500, 1700, 1900),
    val error: String? = null,
)

data class AnalysisUpdate(
    val depth: Int,
    val lines: List<Line>,
    val nps: Long,
    val terminal: GameStatus? = null,
)

data class ThreatProbe(
    val real: Boolean,
    val threatMove: Move? = null,
    val pvSan: List<String> = emptyList(),
    val skippedReason: String? = null,
    val after: Boolean = false,
) {
    val summary: String
        get() = "${if (after) "Move’s follow-up" else "Opponent’s threat"}: " + when {
            skippedReason != null -> "Skipped (${skippedReason.replace('_', ' ')})"
            real && threatMove != null -> "${threatMove.san} · ${pvSan.joinToString(" ")}"
            else -> "No qualifying threat"
        }
}

data class HumanMove(val move: Move, val probability: Double)

data class HumanLike(
    val rating: Int,
    val moves: List<HumanMove>,
    val engineBest: Move?,
    val hardToFind: Boolean,
    val popularMistake: Boolean,
)
