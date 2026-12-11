package app.luna.chess.coach.facts

import app.luna.chess.coach.Constants.ClassificationThresholds
import app.luna.chess.coach.WinProb
import app.luna.chess.coach.analysis.AnalysisResult
import app.luna.chess.coach.analysis.Probes
import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.Move
import app.luna.chess.coach.chess.MoveFlag
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.json.JsonEncodable

data class Classification(
    val winBefore: Double,
    val winAfter: Double,
    val loss: Double,
    val classification: String,
    /** Either empty or `["missed_mate"]`. */
    val flags: List<String>,
) : JsonEncodable {
    override fun toJson(): Map<String, Any?> =
        linkedMapOf("winBefore" to winBefore, "winAfter" to winAfter, "loss" to loss, "classification" to classification, "flags" to flags)
}

/** Port of server/facts/classify.ts. */
object Classify {
    /** "only_move", "best", "good", "inaccuracy", "mistake" or "blunder" from the win-percentage [loss]. */
    fun classifyMove(loss: Double, best: Boolean, only: Boolean): String = when {
        best && only -> "only_move"
        best || loss <= ClassificationThresholds.BEST -> "best"
        loss < ClassificationThresholds.INACCURACY -> "good"
        loss < ClassificationThresholds.MISTAKE -> "inaccuracy"
        loss < ClassificationThresholds.BLUNDER -> "mistake"
        else -> "blunder"
    }

    fun classifyAnalysis(before: AnalysisResult, after: AnalysisResult, played: Move, color: Color): Classification {
        if (before.score == null || after.score == null) throw CoachException("Classification requires two scores")
        val winBefore = WinProb.forSide(before.score, color).winPct
        val winAfter = WinProb.forSide(after.score, color).winPct
        val loss = maxOf(0.0, winBefore - winAfter)
        val best = before.lines.getOrNull(0)
        val second = before.lines.getOrNull(1)
        val only = best != null && second != null &&
            WinProb.forSide(best.score, color).winPct - WinProb.forSide(second.score, color).winPct >= ClassificationThresholds.BLUNDER
        fun forcedMate(result: AnalysisResult): Boolean {
            val mate = result.score?.mate
            return result.winner == color || mate != null && (if (color == Color.WHITE) mate > 0 else mate < 0)
        }
        val flags = if (forcedMate(before) && !forcedMate(after)) listOf("missed_mate") else emptyList()
        return Classification(winBefore, winAfter, loss, classifyMove(loss, best?.move?.uci == played.uci, only), flags)
    }
}

/** The fields of a reviewed ply that [Motifs.mistakeTags] reads (shared/types.ts ReviewPly). */
data class MistakePly(val fenBefore: String, val move: Move, val bestMove: Move, val flags: List<String>, val loss: Double)

/** Port of server/facts/motifs.ts. */
object Motifs {
    fun startsTactic(position: Position, move: Move): Boolean {
        if (MoveFlag.MATE in move.flags) return true
        return moveTactics(position).any { f ->
            f.side == position.turn && (f.type == "fork" || f.type == "discovered") && (f.data["move"] as Move).uci == move.uci
        } || lineFacts(position.play(move.uci)).any { f -> f.side == position.turn && f.type == "skewer" && f.data["attacker"] == move.to }
    }

    /** Theme tags for a reviewed move, e.g. "hung_piece", "missed_tactic" or, failing all else, "positional". */
    fun mistakeTags(ply: MistakePly, afterAnalysis: AnalysisResult, probes: Probes? = null): List<String> {
        val position = Position.fromStrictFen(ply.fenBefore)
        val after = position.play(ply.move.uci)
        val moveFacts = Evidence.computeMoveFacts(position, ply.move, probes, afterAnalysis, ply.loss)
        val tags = ArrayList<String>()
        if (ply.loss >= 10 && probes?.threatBefore?.real == true && !moveFacts.parriesThreat) tags += "ignored_threat"
        if (ply.loss >= 10 && moveFacts.leavesHanging.isNotEmpty()) tags += "hung_piece"
        if (startsTactic(position, ply.bestMove) && !startsTactic(position, ply.move)) tags += "missed_tactic"
        if ("missed_mate" in ply.flags) tags += "missed_mate"
        val refutation = moveFacts.refutation
        if (refutation != null && startsTactic(after, refutation.move)) tags += "allowed_tactic"
        if (ply.loss >= 10 && kingSafetyFacts(after).any { f ->
                f.type == "king_safety" && f.side == position.turn && (f.data["attackers"] as List<*>).size >= 3
            }
        ) tags += "king_exposed"
        if (tags.isEmpty() && ply.loss >= 10) tags += if (phase(position) == "endgame") "endgame_technique" else "positional"
        return tags
    }
}
