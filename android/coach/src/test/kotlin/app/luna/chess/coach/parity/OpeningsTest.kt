package app.luna.chess.coach.parity

import app.luna.chess.coach.openings.Opening
import app.luna.chess.coach.openings.Openings
import java.io.File
import java.security.MessageDigest
import org.junit.Test

/** android/parity/openings.json (inline TSV cases) and openings-table.json (the full vendored dataset). */
class OpeningsTest {
    private fun rows(table: Map<String, Opening>) = table.map { (k, v) -> mapOf("key" to k, "eco" to v.eco, "name" to v.name) }
    private fun entries(table: Map<String, Opening>) = table.map { (k, v) -> listOf(k, v.eco, v.name) }

    @Test
    fun inlineTsvCases() {
        val f = Fixtures.load("openings.json")
        val table = Openings.parseOpenings(f["tsv"] as String)
        val m = Mismatches("openings.json")
        m.check("table", f["table"], rows(table))
        for ((i, d) in Fixtures.list(f["deepest"]).map { Fixtures.obj(it) }.withIndex()) {
            val hit = Openings.deepestOpening(table, Shapes.toPath(d["fens"]))
            m.check("deepest $i", d["result"], hit?.let { mapOf("eco" to it.eco, "name" to it.name, "ply" to it.ply) })
        }
        m.check("noHeader", f["noHeader"], Openings.parseOpenings("no header\n1. e4").size)
        m.check("crlf", f["crlf"], rows(Openings.parseOpenings("eco\tname\tpgn\r\nA00\tX\t1. a3\r\n")))
        m.assertNone()
    }

    @Test
    fun vendoredDatasetMatchesDesktopTable() {
        val f = Fixtures.load("openings-table.json")
        val tsv = File(System.getProperty("luna.openings.tsv") ?: "../../vendor/chess-openings/openings.tsv")
        val bytes = tsv.readBytes()
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        val m = Mismatches("openings-table.json")
        m.check("vendored sha256", f["sha256"], sha)
        m.check("parseOpenings(vendored)", f["entries"], entries(Openings.parseOpenings(bytes.toString(Charsets.UTF_8))))
        m.assertNone()
    }

    @Test
    fun bundledTableMatchesDesktopTable() {
        val f = Fixtures.load("openings-table.json")
        val bundled = Openings.bundledTable() ?: throw AssertionError("missing ${Openings.BUNDLED_RESOURCE}")
        val m = Mismatches("bundled openings table")
        m.check("positions", f["positions"], bundled.size)
        m.check("entries", f["entries"], entries(bundled))
        m.assertNone()
    }
}
