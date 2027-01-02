package app.luna.chess.coach.parity

import app.luna.chess.coach.WinProb
import app.luna.chess.coach.analysis.Score
import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.Move
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.facts.Classify
import app.luna.chess.coach.facts.MistakePly
import app.luna.chess.coach.facts.Motifs
import app.luna.chess.coach.json.JsJson
import app.luna.chess.coach.parity.AnalysisShapes.json
import app.luna.chess.coach.review.Accuracy
import app.luna.chess.coach.review.AccuracyPly
import org.junit.Assert.assertEquals
import org.junit.Test

/** classify.json, motifs.json, accuracy.json and winprob.json, plus the JS-compat helpers behind fact ranking. */
class ReviewMathTest {
    private fun rows(file: String, key: String) = Fixtures.list(Fixtures.load(file)[key]).map { Fixtures.obj(it) }
    private fun num(v: Any?) = (v as Number).toDouble()

    @Test
    fun classifyMoveBoundaries() {
        val m = Mismatches("classify classifyMove")
        for (row in rows("classify.json", "classifyMove")) {
            m.check("${row["loss"]} ${row["best"]} ${row["only"]}", row["result"],
                Classify.classifyMove(num(row["loss"]), row["best"] as Boolean, row["only"] as Boolean))
        }
        m.assertNone()
    }

    @Test
    fun classifyAnalysis() {
        val m = Mismatches("classify classifyAnalysis")
        for (row in rows("classify.json", "classifyAnalysis")) {
            val before = AnalysisShapes.analysis(row["before"])!!
            val after = AnalysisShapes.analysis(row["after"])!!
            val uci = row["played"] as String
            val played = Position.fromStrictFen(before.fen).legalMoves().firstOrNull { it.uci == uci }
                ?: Move(uci, uci, uci.substring(0, 2), uci.substring(2, 4), emptyList())
            val expected = row.filterKeys { it == "result" || it == "error" }
            m.check(row["name"] as String, expected, AnalysisShapes.attempt { Classify.classifyAnalysis(before, after, played, Color.of(row["color"] as String)) })
        }
        m.assertNone()
    }

    @Test
    fun mistakeTags() {
        val m = Mismatches("motifs mistakeTags")
        for (row in rows("motifs.json", "cases")) {
            val ply = Fixtures.obj(row["ply"])
            val mistake = MistakePly(ply["fenBefore"] as String, AnalysisShapes.move(ply["move"]), AnalysisShapes.move(ply["bestMove"]),
                Fixtures.list(ply["flags"]).map { it as String }, num(ply["loss"]))
            val tags = Motifs.mistakeTags(mistake, AnalysisShapes.analysis(row["afterAnalysis"])!!, AnalysisShapes.probes(row["probes"]))
            m.check(row["name"] as String, row["tags"], tags)
        }
        m.assertNone()
    }

    @Test
    fun accuracy() {
        val m = Mismatches("accuracy")
        for (row in rows("accuracy.json", "moveAccuracy")) m.check("moveAccuracy ${row["loss"]}", row["accuracy"], WinProb.moveAccuracy(num(row["loss"])))
        for (row in rows("accuracy.json", "gameAccuracy")) {
            val plies = Fixtures.list(row["plies"]).map { Fixtures.obj(it) }.map { AccuracyPly(Color.of(it["color"] as String), num(it["accuracy"])) }
            m.check("gameAccuracy $plies", row["result"], json(Accuracy.gameAccuracy(plies)))
        }
        m.assertNone()
    }

    @Test
    fun winProbability() {
        val m = Mismatches("winprob")
        fun cp(row: Map<String, Any?>) = (Fixtures.obj(row["score"])["cp"] as Number?)?.toInt()
        for (row in rows("winprob.json", "cp")) m.check("cp ${cp(row)}", row["winPct"], WinProb.winPct(cp(row), null))
        for (row in rows("winprob.json", "mates")) {
            val mate = (Fixtures.obj(row["score"])["mate"] as Number).toInt()
            m.check("mate $mate", row["winPct"], WinProb.winPct(null, mate))
        }
        for (row in rows("winprob.json", "wdl")) {
            val wdl = Fixtures.list(row["wdl"]).map { (it as Number).toInt() }
            m.check("wdl $wdl", row["winPct"], WinProb.winPct(cp(row), null, wdl))
        }
        for (row in rows("winprob.json", "forSide")) {
            m.check("forSide ${row["score"]} ${row["color"]}", row["result"],
                json(WinProb.forSide(AnalysisShapes.score(row["score"]), Color.of(row["color"] as String))))
        }
        m.assertNone()
    }

    @Test
    fun jsNumberFormatting() {
        val cases = mapOf(
            0.0 to "0", -0.0 to "0", 1.0 to "1", -15.0 to "-15", 0.1 to "0.1", 0.1 + 0.2 to "0.30000000000000004",
            60.830000000000005 to "60.830000000000005", 1e21 to "1e+21", 1.5e-7 to "1.5e-7", 0.000001 to "0.000001",
            123456789012345680000.0 to "123456789012345680000", 2e-7 to "2e-7", 65.1 - 50 to "15.099999999999994", 5e-324 to "5e-324",
        )
        for ((value, text) in cases) assertEquals("JS text of $value", text, JsJson.number(value))
        assertEquals("[\"a\\\"b\",1,2.5,null,true,{\"k\":[]}]", JsJson.stringify(listOf("a\"b", 1, 2.5, null, true, mapOf("k" to emptyList<Int>()))))
        assertEquals("{\"cp\":null,\"mate\":3,\"winPct\":100}", JsJson.stringify(Score(null, 3, 100.0)))
    }

    @Test
    fun jsLocaleCompare() {
        // Expected signs recorded from Bun's String.prototype.localeCompare.
        val cases = listOf(
            Triple("a", "B", -1), Triple("B", "a", 1), Triple("a", "A", -1), Triple("ab", "a", 1), Triple("{\"a", "{\"b", -1),
            Triple("{\"move\"", "{\"mover\"", -1), Triple("_", "-", -1), Triple("9", "a", -1), Triple("[", "{", -1), Triple("\"", "(", -1),
            Triple(",", ":", -1), Triple("Z", "z", 1), Triple("abc", "abc", 0),
        )
        for ((a, b, sign) in cases) assertEquals("'$a' vs '$b'", sign, Integer.signum(JsJson.localeCompare(a, b)))
    }
}
