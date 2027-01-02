package app.luna.chess.coach.parity

import app.luna.chess.coach.LunaError
import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.facts.Evidence
import app.luna.chess.coach.parity.AnalysisShapes.json
import app.luna.chess.coach.training.Deck
import app.luna.chess.coach.training.Hints
import app.luna.chess.coach.training.ReviewedPly
import app.luna.chess.coach.training.Schedule
import app.luna.chess.coach.training.Sm2
import org.junit.Assert.assertThrows
import org.junit.Test

/** sm2.json, hints.json and deck.json: spaced repetition, hints and card creation against the desktop's results. */
class TrainingTest {
    private fun num(v: Any?) = (v as Number).toDouble()
    private fun schedule(v: Any?) = Fixtures.obj(v).let {
        Schedule(num(it["dueAt"]).toLong(), num(it["intervalDays"]).toInt(), num(it["ease"]), num(it["reps"]).toInt(), num(it["lapses"]).toInt(), (it["lastQuality"] as Number?)?.toInt())
    }
    private fun list(v: Any?) = Fixtures.list(v).map { Fixtures.obj(it) }

    @Test
    fun spacedRepetition() {
        val m = Mismatches("sm2")
        val f = Fixtures.load("sm2.json")
        for (r in list(f["answerQuality"])) m.check("$r", r["quality"], Sm2.answerQuality(r["correct"] as Boolean, num(r["ms"]).toLong(), num(r["hintsUsed"]).toInt()))
        for (r in list(f["single"])) m.check("$r", r["result"], json(Sm2.schedule(schedule(r["previous"]), num(r["quality"]).toInt(), num(r["now"]).toLong())))
        var steps = 0
        for (s in list(f["sequences"])) {
            var current = schedule(f["initial"])
            for (step in list(s["steps"])) {
                current = Sm2.schedule(current, num(step["quality"]).toInt(), num(step["now"]).toLong())
                m.check("${s["name"]} $step", step["result"] ?: step["schedule"], json(current)); steps++
            }
        }
        check(steps > 5)
        assertThrows(IllegalArgumentException::class.java) { Sm2.schedule(schedule(f["initial"]), 6, 0) }
        m.assertNone()
    }

    @Test
    fun hintsAndScores() {
        val m = Mismatches("hints")
        val f = Fixtures.load("hints.json")
        for (r in list(f["cases"])) {
            val c = Fixtures.load("${r["packet"]}.json")
            val inputs = Fixtures.obj(c["inputs"])
            val request = Fixtures.obj(c["request"])
            val packet = Evidence.buildEvidencePacket(Position.fromStrictFen(request["fen"] as String), AnalysisShapes.analysis(inputs["analysis"])!!, request["move"] as String?,
                AnalysisShapes.probes(inputs["threats"]), AnalysisShapes.analysis(inputs["afterAnalysis"]))
            val expected = r.filterKeys { it == "result" || it == "error" }
            val actual = try { mapOf("result" to json(Hints.next(packet, num(r["level"]).toInt(), r["explanationLevel"] as String))) } catch (e: LunaError) { mapOf("error" to Shapes.error(e)) }
            m.check("${r["packet"]} ${r["level"]} ${r["explanationLevel"]}", expected, actual)
        }
        for (r in list(f["socraticScore"])) m.check("$r", r["result"], Hints.score(num(r["loss"]), num(r["hintsUsed"]).toInt()))
        assertThrows(LunaError::class.java) { Hints.score(-1.0, 0) }
        assertThrows(LunaError::class.java) { Hints.score(0.0, 4) }
        assertThrows(LunaError::class.java) { Hints.score(Double.NaN, 0) }
        m.assertNone()
    }

    @Test
    fun deckCardsAndGrades() {
        val m = Mismatches("deck")
        val f = Fixtures.load("deck.json")
        val review = Fixtures.obj(f["review"])
        val gameId = review["gameId"] as String
        val plies = list(review["plies"]).map { p ->
            ReviewedPly(num(p["ply"]).toInt(), Color.of(p["color"] as String), p["fenBefore"] as String, p["uci"] as String, AnalysisShapes.move(p["move"]), AnalysisShapes.move(p["bestMove"]),
                num(p["loss"]), p["classification"] as String, Fixtures.list(p["flags"]).map { it as String }, AnalysisShapes.analysis(p["analysis"])!!, AnalysisShapes.analysis(p["afterAnalysis"])!!)
        }
        val cards = Fixtures.obj(f["cardsFromReview"])
        m.check("all", cards["all"], json(Deck.cardsFromPlies(gameId, plies, null)))
        m.check("black", cards["sideB"], json(Deck.cardsFromPlies(gameId, plies, Color.BLACK)))
        m.check("white", cards["overrideW"], json(Deck.cardsFromPlies(gameId, plies, Color.WHITE)))
        val byFen = Deck.cardsFromPlies(gameId, plies, null).associateBy { it.fen }
        for (r in list(f["gradeCard"])) {
            val card = byFen.getValue(r["card"] as String)
            val input = Fixtures.obj(r["input"])
            val expected = r.filterKeys { it == "result" || it == "error" }
            val actual = try {
                mapOf("result" to json(Deck.grade(card.fen, card.bestUci, card.accepted, card.playedUci, schedule(r["previous"]), input["move"] as String, num(input["ms"]).toLong(), num(input["hintsUsed"]).toInt(), num(r["now"]).toLong())))
            } catch (e: LunaError) { mapOf("error" to Shapes.error(e)) }
            m.check("${r["card"]} $input", expected, actual)
        }
        m.assertNone()
    }
}
