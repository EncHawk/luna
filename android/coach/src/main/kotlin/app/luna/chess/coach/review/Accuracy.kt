package app.luna.chess.coach.review

import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.json.JsonEncodable

data class AccuracyPly(val color: Color, val accuracy: Double)

data class GameAccuracy(val white: Double?, val black: Double?) : JsonEncodable {
    override fun toJson(): Map<String, Any?> = linkedMapOf("white" to white, "black" to black)
}

/** Port of server/review/accuracy.ts (per-move accuracy is [app.luna.chess.coach.WinProb.moveAccuracy]). */
object Accuracy {
    /** Mean move accuracy per colour, or null for a colour with no moves. */
    fun gameAccuracy(plies: List<AccuracyPly>): GameAccuracy {
        fun mean(side: Color): Double? {
            val moves = plies.filter { it.color == side }
            if (moves.isEmpty()) return null
            var sum = 0.0
            for (p in moves) sum += p.accuracy
            return sum / moves.size
        }
        return GameAccuracy(mean(Color.WHITE), mean(Color.BLACK))
    }
}
