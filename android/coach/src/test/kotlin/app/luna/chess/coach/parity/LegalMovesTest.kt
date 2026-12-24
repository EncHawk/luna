package app.luna.chess.coach.parity

import app.luna.chess.coach.chess.Position
import org.junit.Test

/** android/parity/legal-moves.json: every FEN any fixture touches, with moves, SAN, flags, play, status, view. */
class LegalMovesTest {
    private val positions = Fixtures.list(Fixtures.load("legal-moves.json")["positions"]).map { Fixtures.obj(it) }

    @Test
    fun legalMovesStatusMaterialViewAndPlay() {
        val m = Mismatches("legal-moves")
        for (row in positions) {
            val fen = row["fen"] as String
            val p = try {
                Position.fromStrictFen(fen)
            } catch (e: Exception) {
                m.fail(fen, "strict read failed: $e"); continue
            }
            val moves = p.legalMoves()
            m.check("$fen [fen]", fen, p.fen())
            m.check("$fen [legalMoves]", row["legalMoves"], moves.map(Shapes::move))
            val play = moves.associate { move ->
                val out = Shapes.attempt { p.play(move.uci).fen() }
                move.uci to (if (out.containsKey("result")) out["result"] else out)
            }
            m.check("$fen [play]", row["play"], play)
            m.check("$fen [status]", row["status"], Shapes.status(p.status()))
            m.check("$fen [material]", row["material"], Shapes.material(p.material()))
            val view = p.view()
            m.check("$fen [view]", row["view"], Shapes.viewWithoutMoves(view))
            m.check("$fen [view.legalMoves]", moves.map(Shapes::move), view.legalMoves.map(Shapes::move))
            m.check("$fen [turn]", row["turn"], p.turn.code)
        }
        m.assertNone()
    }

    @Test
    fun illegalMoveIsRejected() {
        val m = Mismatches("illegal move")
        val p = Position.fromStrictFen(app.luna.chess.coach.Constants.START_FEN)
        m.check("e2e5", mapOf("error" to mapOf("name" to "AppError", "code" to "illegal_move",
            "message" to "Move e2e5 is not legal in this position", "details" to mapOf("move" to "e2e5"))),
            Shapes.attempt { p.play("e2e5").fen() })
        m.assertNone()
    }
}
