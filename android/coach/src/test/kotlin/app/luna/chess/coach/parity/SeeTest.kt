package app.luna.chess.coach.parity

import app.luna.chess.coach.chess.Attacks
import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.MoveFlag
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.chess.See
import org.junit.Test

/** android/parity/see.json: SEE values, capture gains, legal captures, attack maps and distance. */
class SeeTest {
    private val fixture = Fixtures.load("see.json")
    private fun rows(key: String) = Fixtures.list(fixture[key]).map { Fixtures.obj(it) }

    @Test
    fun seeCases() {
        val m = Mismatches("see seeCases")
        for (row in rows("seeCases")) {
            val fen = row["fen"] as String
            val move = row["move"] as String
            val expected = row.filterKeys { it == "result" || it == "error" }
            m.check("$fen $move", expected, Shapes.attempt { Position.fromStrictFen(fen).see(move) })
        }
        m.assertNone()
    }

    @Test
    fun captureGains() {
        val m = Mismatches("see captureGains")
        for (row in rows("captureGains")) {
            val fen = row["fen"] as String
            val p = Position.fromStrictFen(fen)
            val targets = p.pieces().map { it.square }.sorted().associateWith { Shapes.gains(See.captureGains(p.pieces(), it)) }
            m.check(fen, row["targets"], targets)
        }
        m.assertNone()
    }

    @Test
    fun legalCaptures() {
        val m = Mismatches("see legalCaptures")
        for (row in rows("legalCaptures")) {
            val fen = row["fen"] as String
            val p = Position.fromStrictFen(fen)
            val captures = p.legalMoves().filter { MoveFlag.CAPTURE in it.flags }
                .map { mapOf("move" to it.uci) + Shapes.attempt { p.see(it.uci) } }
            m.check(fen, row["captures"], captures)
        }
        m.assertNone()
    }

    @Test
    fun attackMaps() {
        val m = Mismatches("see attackMaps")
        for (row in rows("attackMaps")) {
            val fen = row["fen"] as String
            val p = Position.fromStrictFen(fen)
            val pieces = p.pieces()
            val geometric = mapOf("w" to LinkedHashMap<String, Any?>(), "b" to LinkedHashMap<String, Any?>())
            val positionAttackers = mapOf("w" to LinkedHashMap<String, Any?>(), "b" to LinkedHashMap<String, Any?>())
            for (f in "abcdefgh") for (r in "12345678") for (side in listOf(Color.WHITE, Color.BLACK)) {
                val sq = "$f$r"
                val geo = Attacks.attackers(pieces, sq, side)
                val legal = p.attackers(sq, side).sorted()
                if (geo.isNotEmpty()) geometric.getValue(side.code)[sq] = geo
                if (legal.isNotEmpty()) positionAttackers.getValue(side.code)[sq] = legal
            }
            val defenders = pieces.map { it.square }.sorted().associateWith { p.defenders(it) }
            m.check("$fen [geometric]", row["geometric"], geometric)
            m.check("$fen [positionAttackers]", row["positionAttackers"], positionAttackers)
            m.check("$fen [defenders]", row["defenders"], defenders)
            m.check("$fen [kingSafe]", row["kingSafe"],
                mapOf("w" to Attacks.kingSafe(pieces, Color.WHITE), "b" to Attacks.kingSafe(pieces, Color.BLACK)))
        }
        m.assertNone()
    }

    @Test
    fun distance() {
        val m = Mismatches("see distance")
        for (row in rows("distance")) {
            val a = row["a"] as String
            val b = row["b"] as String
            m.check("$a $b", row["distance"], Attacks.distance(a, b))
        }
        m.assertNone()
    }
}
