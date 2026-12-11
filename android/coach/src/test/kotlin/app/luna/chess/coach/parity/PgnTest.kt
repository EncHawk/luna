package app.luna.chess.coach.parity

import app.luna.chess.coach.pgn.Pgn
import app.luna.chess.coach.pgn.PgnTrees
import org.junit.Test

/** The android/parity/pgn fixtures (lichess, chesscom, cases): parsePgnText (games, warnings, dedupe keys, every invalid_pgn reason) and parsePgnTree. */
class PgnTest {
    private fun text(input: String) = Shapes.attempt { Pgn.parsePgnText(input).map(Shapes::game) }
    private fun tree(input: String) = Shapes.attempt { Shapes.pgnTree(PgnTrees.parsePgnTree(input)) }
    private fun expected(row: Map<String, Any?>) = row.filterKeys { it == "result" || it == "error" }

    /** A case input is a string, or `{ repeat: { unit, count, joiner } }`. */
    private fun expand(spec: Any?): String {
        if (spec is String) return spec
        val repeat = Fixtures.obj(Fixtures.obj(spec)["repeat"])
        return List((repeat["count"] as Double).toInt()) { repeat["unit"] as String }.joinToString(repeat["joiner"] as String)
    }

    @Test
    fun lichessFixture() {
        val f = Fixtures.load("pgn/lichess.json")
        val input = f["input"] as String
        val m = Mismatches("pgn/lichess.json")
        m.check("parsePgnText", f["parsePgnText"], text(input))
        m.check("parsePgnTree", f["parsePgnTree"], tree(input))
        m.assertNone()
    }

    @Test
    fun chesscomFixture() {
        val m = Mismatches("pgn/chesscom.json")
        for (g in Fixtures.list(Fixtures.load("pgn/chesscom.json")["games"]).map { Fixtures.obj(it) }) {
            val input = g["input"] as String
            m.check("${g["url"]} parsePgnText", g["parsePgnText"], text(input))
            m.check("${g["url"]} parsePgnTree", g["parsePgnTree"], tree(input))
        }
        m.assertNone()
    }

    @Test
    fun parsePgnTextCases() {
        val m = Mismatches("pgn/cases.json parsePgnText")
        for (row in Fixtures.list(Fixtures.load("pgn/cases.json")["parsePgnText"]).map { Fixtures.obj(it) }) {
            m.check(row["name"] as String, expected(row), text(expand(row["input"])))
        }
        m.assertNone()
    }

    @Test
    fun parsePgnTreeCases() {
        val m = Mismatches("pgn/cases.json parsePgnTree")
        for (row in Fixtures.list(Fixtures.load("pgn/cases.json")["parsePgnTree"]).map { Fixtures.obj(it) }) {
            m.check(row["name"] as String, expected(row), tree(expand(row["input"])))
        }
        m.assertNone()
    }
}
