package app.luna.chess.coach.training

import app.luna.chess.coach.LunaError
import app.luna.chess.coach.WinProb
import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.Move
import app.luna.chess.coach.chess.MoveFlag
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.facts.EvidencePacket
import app.luna.chess.coach.facts.hangingFacts
import app.luna.chess.coach.facts.moveTactics
import app.luna.chess.coach.json.JsJson
import app.luna.chess.coach.json.JsonEncodable
import kotlin.math.floor

/** [level] 1 names a theme, 2 the piece, 3 the destination file. [claims] keep the desktop's JSON shape. */
data class SocraticHint(val level: Int, val text: String, val highlight: List<String>, val scoreCap: Int, val claims: List<Map<String, Any?>>) : JsonEncodable {
    override fun toJson(): Map<String, Any?> =
        linkedMapOf("level" to level, "text" to text, "highlight" to highlight, "scoreCap" to scoreCap, "claims" to claims)
}

/** Port of server/training/hints.ts. Every theme is recomputed from the board, never taken from the packet's word. */
object Hints {
    val SCORE_CAPS = listOf(100, 90, 70, 50)

    /** [explanationLevel] is the desktop code: beginner, intermediate or advanced. */
    fun next(packet: EvidencePacket, level: Int, explanationLevel: String = "intermediate"): SocraticHint {
        val position = Position.fromStrictFen(packet.position.fen)
        val candidate = packet.lines.firstOrNull { it.rank == 1 }?.move
        val best = position.legalMoves().firstOrNull { it.uci == candidate?.uci }
            ?: throw LunaError("bad_request", "No verified engine answer is available for this position")
        var hint = when (level) {
            1 -> {
                val theme = theme(packet, position, best)
                val text = when (theme) {
                    "mate_threat" -> "Your opponent threatens mate."
                    "hanging" -> "Something of yours is hanging."
                    "check" -> "Look for a check."
                    "fork" -> "Look for a move that attacks two targets at once."
                    else -> "Compare your pieces and your opponent's threats before choosing a move."
                }
                SocraticHint(1, text, emptyList(), 90, listOf(
                    if (theme != null) linkedMapOf("type" to "theme", "theme" to theme, "status" to "verified")
                    else linkedMapOf("type" to "principle", "status" to "principle")))
            }
            2 -> SocraticHint(2, "Consider the piece on ${best.from}.", listOf(best.from), 70, listOf(linkedMapOf("type" to "origin", "square" to best.from, "status" to "verified")))
            3 -> {
                val file = best.to.substring(0, 1)
                SocraticHint(3, "Consider the $file-file.", emptyList(), 50, listOf(linkedMapOf("type" to "destination_file", "file" to file, "status" to "verified")))
            }
            else -> throw LunaError("bad_request", "All three hints have been used")
        }
        hint = hint.copy(text = reword(hint.text, explanationLevel))
        // Check the entire public payload, including claim parameters and highlights.
        check(best.to !in JsJson.stringify(hint).lowercase()) { "Hint would reveal the destination square" }
        return hint
    }

    private fun theme(packet: EvidencePacket, position: Position, best: Move): String? {
        val facts = packet.facts[Color.WHITE].orEmpty() + packet.facts[Color.BLACK].orEmpty()
        val threat = packet.threats.threatBefore
        val threatFen = threat.fen
        val threatMove = threat.threatMove
        if (threat.real && threatFen != null && threatMove != null) {
            val flipped = runCatching { Position.fromStrictFen(threatFen) }.getOrNull()
            // The probe position must be this one with the other side to move.
            val same = flipped != null && flipped.fen().substringBefore(' ') == position.fen().substringBefore(' ') && flipped.turn == position.turn.opposite
            if (same && flipped!!.legalMoves().any { it.uci == threatMove.uci } && flipped.play(threatMove.uci).status().checkmate) return "mate_threat"
        }
        val hangingNow = hangingFacts(position)
        if (facts.any { f -> f.type == "hanging" && f.side == position.turn && hangingNow.any { it.type == "hanging" && it.side == f.side && it.data["square"] == f.data["square"] } }) return "hanging"
        if (MoveFlag.CHECK in best.flags || MoveFlag.MATE in best.flags) return "check"
        val forksNow = moveTactics(position).filter { it.type == "fork" && (it.data["move"] as Move).uci == best.uci }
        if (facts.any { f -> f.type == "fork" && f.side == position.turn && (f.data["move"] as? Move)?.uci == best.uci && forksNow.any { it.data["targets"] == f.data["targets"] } }) return "fork"
        return null
    }

    private fun reword(text: String, level: String): String = when (level) {
        "beginner" -> text.replaceFirst("threatens mate", "threatens checkmate (an attack on your king with no escape)")
            .replaceFirst("Something of yours is hanging.", "One of your pieces can be captured without a safe reply.")
            .replaceFirst("Look for a check.", "Look for a check: an attack on the enemy king.")
            .replaceFirst("Consider the piece on", "Look for a move by your piece on")
            .replaceFirst(Regex("""Consider the ([a-h])-file\."""), "Look for a move into the $1-file (the column labelled $1).")
        "advanced" -> text.replaceFirst("Something of yours is hanging.", "Check your loose material.")
            .replaceFirst("Look for a move that attacks two targets at once.", "Look for a fork.")
            .replaceFirst("Compare your pieces and your opponent's threats before choosing a move.", "Assess piece activity and prophylaxis.")
            .replaceFirst("Consider the piece on", "Candidate origin:")
            .replaceFirst("Consider the", "Candidate file:")
        else -> text
    }

    fun score(loss: Double, hintsUsed: Int): Int {
        if (!loss.isFinite() || loss < 0 || loss > 100 || hintsUsed !in 0..3) throw LunaError("bad_request", "Invalid Socratic score inputs")
        return minOf(floor(WinProb.moveAccuracy(loss) + 0.5).toInt(), SCORE_CAPS[hintsUsed])
    }
}
