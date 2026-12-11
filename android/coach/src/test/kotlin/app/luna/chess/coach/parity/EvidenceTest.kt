package app.luna.chess.coach.parity

import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.chess.materialAlongPv
import app.luna.chess.coach.facts.Evidence
import app.luna.chess.coach.facts.discoveredByMove
import app.luna.chess.coach.facts.hangingFacts
import app.luna.chess.coach.facts.kingSafetyFacts
import app.luna.chess.coach.facts.lineFacts
import app.luna.chess.coach.facts.moveTactics
import app.luna.chess.coach.facts.phase
import app.luna.chess.coach.facts.renderPieceList
import app.luna.chess.coach.facts.structureFacts
import app.luna.chess.coach.facts.threatFacts
import app.luna.chess.coach.facts.trappedFacts
import app.luna.chess.coach.facts.FactCommon
import app.luna.chess.coach.parity.AnalysisShapes.json
import org.junit.Test
import java.io.File

/**
 * android/parity/evidence/ (the 15 golden packets), narration/ (200 recorded packets) and facts.json (each
 * detector on its own). Inputs are the recorded fake-engine analyses and probes; outputs must equal the desktop's.
 */
class EvidenceTest {
    private fun cases(dir: String): List<Map<String, Any?>> {
        val files = File(Fixtures.dir, dir).listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }
        return files.map { Fixtures.load("$dir/${it.name}") }
    }

    private fun checkCase(m: Mismatches, c: Map<String, Any?>) {
        val id = c["id"] as String
        val request = Fixtures.obj(c["request"])
        val inputs = Fixtures.obj(c["inputs"])
        val expected = Fixtures.obj(c["expected"])
        val position = Position.fromStrictFen(request["fen"] as String)
        val analysis = AnalysisShapes.analysis(inputs["analysis"])!!
        val probes = AnalysisShapes.probes(inputs["threats"])
        m.check("$id computeFacts", expected["computeFacts"], json(Evidence.computeFacts(position, analysis, probes)))
        val packet = Evidence.buildEvidencePacket(position, analysis, request["move"] as String?, probes, AnalysisShapes.analysis(inputs["afterAnalysis"]))
        m.check("$id packet", expected["packet"], json(packet))
    }

    @Test
    fun goldenPackets() {
        val m = Mismatches("evidence golden packets")
        val all = cases("evidence")
        check(all.size == 15) { "expected 15 golden packets, found ${all.size}" }
        for (c in all) checkCase(m, c)
        m.assertNone()
    }

    @Test
    fun narrationPackets() {
        val m = Mismatches("narration packets")
        val all = cases("narration")
        check(all.size == 200) { "expected 200 narration cases, found ${all.size}" }
        for (c in all) checkCase(m, c)
        m.assertNone()
    }

    private val facts = Fixtures.load("facts.json")
    private fun rows(key: String) = Fixtures.list(facts[key]).map { Fixtures.obj(it) }

    @Test
    fun detectorsPerFen() {
        val m = Mismatches("facts perFen")
        for (row in rows("perFen")) {
            val fen = row["fen"] as String
            val p = Position.fromStrictFen(fen)
            m.check("$fen hanging", row["hanging"], json(hangingFacts(p)))
            m.check("$fen lines", row["lines"], json(lineFacts(p)))
            m.check("$fen moveTactics", row["moveTactics"], json(moveTactics(p)))
            m.check("$fen trapped", row["trapped"], json(trappedFacts(p)))
            m.check("$fen kingSafety", row["kingSafety"], json(kingSafetyFacts(p)))
            m.check("$fen structure", row["structure"], json(structureFacts(p)))
            m.check("$fen phase", row["phase"], phase(p))
            m.check("$fen threatsNoProbes", row["threatsNoProbes"], json(threatFacts(null)))
            m.check("$fen computeFacts", row["computeFacts"], json(Evidence.computeFacts(p)))
            m.check("$fen rankFacts3", row["rankFacts3"], json(Evidence.rankFacts(Evidence.computeFacts(p), 3)))
            m.check("$fen pieceList", row["pieceList"], json(renderPieceList(p)))
            m.check("$fen forTurn", row["forTurn"], mapOf(
                "w" to FactCommon.forTurn(p, Color.WHITE)?.fen(), "b" to FactCommon.forTurn(p, Color.BLACK)?.fen()))
        }
        m.assertNone()
    }

    @Test
    fun moveFactsOnlyMoveAndMaterial() {
        val m = Mismatches("facts moveFacts/onlyMove/materialAlongPv")
        for (row in rows("moveFacts")) {
            val p = Position.fromStrictFen(row["fen"] as String)
            val move = p.legalMoves().first { it.uci == row["move"] }
            m.check("${row["fen"]} ${move.uci} computeMoveFacts", row["computeMoveFacts"], json(Evidence.computeMoveFacts(p, move)))
            m.check("${row["fen"]} ${move.uci} discoveredByMove", row["discoveredByMove"], json(discoveredByMove(p, move)))
        }
        for (row in rows("onlyMove")) {
            val p = Position.fromStrictFen(row["fen"] as String)
            val analysis = AnalysisShapes.analysis(row["analysis"])
            m.check("onlyMove ${row["fen"]}", row["onlyMove"], json(Evidence.computeFacts(p, analysis).filter { it.type == "only_move" }))
        }
        for (row in rows("materialAlongPv")) {
            val p = Position.fromStrictFen(row["fen"] as String)
            m.check("materialAlongPv ${row["fen"]}", row["materialAlongPv"], materialAlongPv(p, Fixtures.list(row["pv"]).map { it as String }))
        }
        m.assertNone()
    }
}
