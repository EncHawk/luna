package app.luna.chess.coach.analysis

import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.Move

/**
 * Engine output as plain :coach data (desktop `Score`, `Line`, `AnalysisResult`, `ProbeResult`). The engine module
 * adapts its UCI types to these; :coach never depends on the engine.
 */
data class Score(
    /** Centipawns from White's point of view; null when [mate] is set. */
    val cp: Int?,
    /** Moves to mate from White's point of view (negative: Black mates); null when [cp] is set. */
    val mate: Int?,
    val winPct: Double,
    /** Per-mille win/draw/loss for White, when the engine reports it. */
    val wdl: List<Int>? = null,
)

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
    /** "checkmate" or "stalemate" when the position has no moves. */
    val terminal: String?,
    val winner: Color?,
    val score: Score?,
    val lines: List<Line>,
)

/** A null-move threat probe (desktop `ProbeResult`). [skipped] is set, and the rest empty, when no probe ran. */
data class ProbeResult(
    val kind: String,
    val skipped: String? = null,
    val fen: String? = null,
    val threatMove: Move? = null,
    val pvUci: List<String>? = null,
    val pvSan: List<String>? = null,
    val swingPct: Double? = null,
    val real: Boolean,
) {
    companion object {
        const val BEFORE = "before"
        const val AFTER = "after"
    }
}

data class Probes(val threatBefore: ProbeResult, val threatAfter: ProbeResult) {
    companion object {
        /** The packet's placeholder when probes were not requested. */
        fun none() = Probes(ProbeResult(ProbeResult.BEFORE, skipped = "not_requested", real = false), ProbeResult(ProbeResult.AFTER, skipped = "no_move", real = false))
    }
}
