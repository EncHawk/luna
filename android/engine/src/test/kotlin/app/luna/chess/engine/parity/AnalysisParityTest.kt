package app.luna.chess.engine.parity

import app.luna.chess.coach.LunaError
import app.luna.chess.engine.analysis.AnalysisCache
import app.luna.chess.engine.analysis.AnalysisProgress
import app.luna.chess.engine.analysis.AnalysisResult
import app.luna.chess.engine.analysis.AnalyzeOptions
import app.luna.chess.engine.analysis.Analyzer
import app.luna.chess.engine.analysis.CacheRepository
import app.luna.chess.engine.analysis.cacheKey
import app.luna.chess.engine.analysis.nullMoveProbe
import app.luna.chess.engine.uci.Fakes
import app.luna.chess.engine.uci.until
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.util.Collections

/** parity/uci/analysis.json: analyzer, probes and cache match the desktop over the scripted fake engine. */
class AnalysisParityTest {
    private val fixture = Fixtures.load("uci/analysis.json")

    /** A started one-engine pool whose command log starts empty (the handshake is checked elsewhere). */
    private suspend fun <T> withAnalyzer(mode: String, body: suspend (Analyzer, Fakes) -> T): T {
        val fakes = Fakes(mode)
        val pool = fakes.pool()
        fakes.clear()
        try {
            return body(Analyzer(pool), fakes)
        } finally {
            pool.kill()
        }
    }

    @Test
    fun `analyze cases match the desktop`() = runBlocking<Unit> {
        val m = Mismatches("uci/analysis.json analyze")
        for ((index, case) in Fixtures.list(fixture["analyze"]).map(Fixtures::obj).withIndex()) {
            val mode = case["mode"] as String
            val options = Fixtures.obj(case["options"])
            val label = "analyze[$index] $mode ${options}"
            withAnalyzer(mode) { analyzer, fakes ->
                val progress = Collections.synchronizedList(ArrayList<AnalysisProgress>())
                val opts = AnalyzeOptions(
                    depth = (options["depth"] as Number?)?.toInt(),
                    multipv = (options["multipv"] as Number?)?.toInt(),
                )
                try {
                    val result = analyzer.analyze(case["fen"] as String, opts) { progress += it }
                    m.check("$label result", case["result"], EngineJson.result(result))
                    if (case["error"] != null) m.fail(label, "expected error ${case["error"]}")
                } catch (e: LunaError) {
                    if (case["error"] == null) m.fail(label, "unexpected error ${e.code}: ${e.message}")
                    else m.check("$label error", EngineJson.errorOf(case["error"]), EngineJson.error(e))
                }
                m.check("$label progress", case["progress"], progress.map(EngineJson::progress))
                until { analyzer.pool.busy == 0 }
                m.check("$label engineCommands", case["engineCommands"], fakes.commands())
            }
        }
        m.assertNone()
    }

    @Test
    fun `null-move probes match the desktop`() = runBlocking<Unit> {
        val m = Mismatches("uci/analysis.json probes")
        for (case in Fixtures.list(fixture["probes"]).map(Fixtures::obj)) {
            val label = case["name"] as String
            withAnalyzer("evidence") { analyzer, fakes ->
                val baseline = case["baseline"]?.let(EngineJson::parseResult)
                val result = nullMoveProbe(case["fen"] as String, case["kind"] as String, analyzer, case["move"] as String?, baseline)
                m.check("$label result", case["result"], EngineJson.probe(result))
                m.check("$label engineCommands", case["engineCommands"], fakes.commands())
            }
        }
        m.assertNone()
    }

    @Test
    fun `cache keys match the desktop`() {
        val m = Mismatches("uci/analysis.json cacheKeys")
        for (case in Fixtures.list(fixture["cacheKeys"]).map(Fixtures::obj)) {
            val key = cacheKey(case["fen"] as String, case["engine"] as String, (case["multipv"] as Number).toInt())
            m.check("${case["fen"]} ${case["engine"]} ${case["multipv"]}", case["key"], key)
        }
        m.assertNone()
    }

    @Test
    fun `cache slicing matches the desktop`() {
        val slicing = Fixtures.obj(fixture["cacheSlicing"])
        val source = slicing["stored"] as String
        check(source == "analyze[3].result") { "Unexpected cacheSlicing.stored: $source" }
        val stored = EngineJson.parseResult(Fixtures.obj(Fixtures.list(fixture["analyze"])[3])["result"])
        val cache = AnalysisCache(object : CacheRepository {
            override fun find(fen: String, engine: String, depth: Int, multipv: Int): AnalysisResult = stored
            override fun put(key: String, fen: String, engine: String, result: AnalysisResult) = error("read only")
        })
        val m = Mismatches("uci/analysis.json cacheSlicing")
        for (case in Fixtures.list(slicing["cases"]).map(Fixtures::obj)) {
            val multipv = (case["multipv"] as Number).toInt()
            val result = cache.get(case["requestFen"] as String, "engine", stored.depth, multipv)
            m.check("multipv $multipv", case["result"], result?.let(EngineJson::result))
        }
        m.assertNone()
    }
}
