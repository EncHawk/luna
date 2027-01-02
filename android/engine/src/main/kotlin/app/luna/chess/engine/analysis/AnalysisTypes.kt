package app.luna.chess.engine.analysis

import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.Move
import app.luna.chess.engine.uci.UciScore
import kotlin.math.exp

/**
 * Desktop-shaped analysis records (shared/types.ts and shared/schemas.ts), so parity fixtures compare 1:1.
 * Scores are from White's point of view.
 */
data class Score(val cp: Int?, val mate: Int?, val winPct: Double, val wdl: List<Int>? = null)

data class Line(
    val rank: Int,
    val move: Move,
    val score: Score,
    val depth: Int,
    val pvUci: List<String>,
    val pvSan: List<String>,
)

data class AnalysisResult(
    val fen: String,
    val depth: Int,
    val multipv: Int,
    val engine: String,
    /** `checkmate`, `stalemate` or null. */
    val terminal: String?,
    /** `w`, `b` or null. */
    val winner: String?,
    val score: Score?,
    val lines: List<Line>,
)

data class AnalysisProgress(val depth: Int, val lines: List<Line>, val nps: Long, val elapsedMs: Long)

/** Progressive updates followed by one final result (desktop `analyzeStream`). */
sealed interface AnalysisEvent {
    data class Progress(val progress: AnalysisProgress) : AnalysisEvent
    data class Done(val result: AnalysisResult) : AnalysisEvent
}

/**
 * [priority]: 0 interactive, 1 review, 2 probe. [exact] puts depth and MultiPV in the cache identity.
 * Movetime searches never use the cache. [live] is the board being played on: it keeps Stockfish's hash between moves.
 */
data class AnalyzeOptions(
    val depth: Int? = null,
    val multipv: Int? = null,
    val movetime: Int? = null,
    val fresh: Boolean? = null,
    val priority: Int = 0,
    val exact: Boolean = false,
    val live: Boolean = false,
)

data class ProbeResult(
    /** `before` or `after`. */
    val kind: String,
    /** `in_check`, `move_gives_check`, `illegal_flip`, `no_move`, `not_requested` or `terminal`. */
    val skipped: String? = null,
    val fen: String? = null,
    val threatMove: Move? = null,
    val pvUci: List<String>? = null,
    val pvSan: List<String>? = null,
    val swingPct: Double? = null,
    val real: Boolean,
)

/** Port of shared/winprob.ts. */
object WinProb {
    fun winPct(score: UciScore, wdl: List<Int>? = null): Double {
        score.mate?.let { return if (it > 0) 100.0 else 0.0 }
        return if (wdl != null) (wdl[0] + wdl[1] / 2.0) / 10 else 100 / (1 + exp(-0.00368208 * score.cp!!))
    }

    fun forSide(score: Score, color: Color): Score {
        if (color == Color.WHITE) return score
        return Score(
            cp = score.cp?.let { -it },
            mate = score.mate?.let { -it },
            winPct = 100 - score.winPct,
            wdl = score.wdl?.let { listOf(it[2], it[1], it[0]) },
        )
    }
}
