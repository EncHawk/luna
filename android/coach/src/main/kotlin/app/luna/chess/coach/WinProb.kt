package app.luna.chess.coach

import app.luna.chess.coach.analysis.Score
import app.luna.chess.coach.chess.Color
import kotlin.math.exp

/** Port of shared/winprob.ts. */
object WinProb {
    /** Win percentage for White: mate → 100/0, else WDL when given, else the logistic curve over centipawns. */
    fun winPct(cp: Int?, mate: Int?, wdl: List<Int>? = null): Double {
        if (mate != null) return if (mate > 0) 100.0 else 0.0
        if (wdl != null) return (wdl[0] + wdl[1] / 2.0) / 10
        return 100 / (1 + exp(-0.00368208 * (cp ?: 0)))
    }

    /** The score from [color]'s point of view. */
    fun forSide(score: Score, color: Color): Score {
        if (color == Color.WHITE) return score
        return Score(
            cp = score.cp?.let { -it },
            mate = score.mate?.let { -it },
            winPct = 100 - score.winPct,
            wdl = score.wdl?.let { listOf(it[2], it[1], it[0]) },
        )
    }

    fun moveAccuracy(loss: Double): Double =
        // Preserve the exact endpoint despite rounding in the published coefficients.
        if (loss <= 0) 100.0 else maxOf(0.0, minOf(100.0, 103.1668 * exp(-0.04354 * loss) - 3.1669))
}
