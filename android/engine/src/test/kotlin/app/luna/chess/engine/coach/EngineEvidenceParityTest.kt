package app.luna.chess.engine.coach

import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.json.JsJson
import app.luna.chess.engine.analysis.Analyzer
import app.luna.chess.engine.parity.EngineJson
import app.luna.chess.engine.parity.Fixtures
import app.luna.chess.engine.parity.Mismatches
import app.luna.chess.engine.uci.Fakes
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/**
 * parity/evidence/ end to end: real Analyzer and probes over the scripted engine, converted by [CoachAdapter] into
 * the A6 `:coach` inputs, must produce the desktop's evidence packet with the desktop's engine commands.
 */
class EngineEvidenceParityTest {
    private fun cases(): List<Map<String, Any?>> =
        File(Fixtures.dir, "evidence").listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }
            .map { Fixtures.load("evidence/${it.name}") }

    @Test
    fun `golden evidence packets from real engine lines`() = runBlocking<Unit> {
        val all = cases()
        check(all.size == 15) { "expected 15 golden packets, found ${all.size}" }
        val m = Mismatches("evidence via :engine")
        for (case in all) {
            val id = case["id"] as String
            val request = Fixtures.obj(case["request"])
            val fakes = Fakes("evidence")
            val pool = fakes.pool()
            fakes.clear()
            try {
                val packet = EngineEvidence(Analyzer(pool)).packet(
                    request["fen"] as String, request["move"] as String?,
                    (request["depth"] as Number?)?.toInt(), (request["multipv"] as Number?)?.toInt(),
                )
                m.check("$id packet", Fixtures.obj(case["expected"])["packet"], JsJson.encode(packet))
                m.check("$id engineCommands", case["engineCommands"], fakes.commands())
            } finally {
                pool.kill()
            }
        }
        m.assertNone()
    }

    @Test
    fun `adapter maps every field, including the terminal winner`() {
        val analyze = Fixtures.list(Fixtures.load("uci/analysis.json")["analyze"]).map(Fixtures::obj)
        val black = EngineJson.parseResult(analyze[1]["result"])
        val converted = CoachAdapter.result(black)
        assertEquals(black.fen, converted.fen)
        assertEquals(black.depth, converted.depth)
        assertEquals(black.engine, converted.engine)
        assertEquals(black.lines.size, converted.lines.size)
        for ((a, b) in black.lines.zip(converted.lines)) {
            assertEquals(a.move, b.move)
            assertEquals(a.pvSan, b.pvSan)
            assertEquals(a.pvUci, b.pvUci)
            assertEquals(listOf(a.score.cp, a.score.mate, a.score.winPct, a.score.wdl), listOf(b.score.cp, b.score.mate, b.score.winPct, b.score.wdl))
        }
        assertNull(converted.winner)
        assertEquals(Color.WHITE, CoachAdapter.result(EngineJson.parseResult(analyze[7]["result"])).winner)
    }
}
