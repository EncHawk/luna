package app.luna.chess.coach.parity

import app.luna.chess.coach.chess.Position
import org.junit.Test

/** android/parity/fen-corpus.json: loose import, strict reading and canonical engine FEN. */
class FenCorpusTest {
    private val fixture = Fixtures.load("fen-corpus.json")

    @Test
    fun corpusCases() {
        val m = Mismatches("fen-corpus cases")
        for (row in Fixtures.list(fixture["cases"]).map { Fixtures.obj(it) }) {
            val input = row["input"] as String
            val ctx = "${row["name"]} ${input.take(60)}"
            val actual = LinkedHashMap<String, Any?>()
            try {
                val imported = Position.importFen(input)
                actual["fen"] = imported.position.fen()
                actual["warnings"] = Shapes.warnings(imported.warnings)
                actual["status"] = Shapes.viewStatus(imported.position.view().status)
                actual["strictRoundTrip"] = Position.fromStrictFen(imported.position.fen()).fen()
            } catch (e: app.luna.chess.coach.LunaError) {
                actual["error"] = Shapes.error(e)
            }
            for (key in listOf("fen", "warnings", "status", "strictRoundTrip", "error")) {
                if (row.containsKey(key) || actual.containsKey(key)) m.check("$ctx [$key]", row[key], actual[key])
            }
            m.check("$ctx [strict]", row["strict"], Shapes.attempt { Position.fromStrictFen(input).fen() })
        }
        m.assertNone()
    }

    @Test
    fun strictCases() {
        val m = Mismatches("fen-corpus strictCases")
        for (row in Fixtures.list(fixture["strictCases"]).map { Fixtures.obj(it) }) {
            val input = row["input"] as String
            m.check("$input [strict]", row["strict"], Shapes.attempt { Position.fromStrictFen(input).fen() })
            m.check("$input [loose]", row["loose"], Shapes.attempt {
                val r = Position.importFen(input)
                mapOf("fen" to r.position.fen(), "warnings" to Shapes.warnings(r.warnings))
            })
        }
        m.assertNone()
    }

    @Test
    fun engineFenCases() {
        val m = Mismatches("fen-corpus engineFenCases")
        for (row in Fixtures.list(fixture["engineFenCases"]).map { Fixtures.obj(it) }) {
            val input = row["input"] as String
            m.check(input, row["canonicalEngineFen"], Shapes.attempt { Position.canonicalEngineFen(input) })
        }
        m.assertNone()
    }
}
