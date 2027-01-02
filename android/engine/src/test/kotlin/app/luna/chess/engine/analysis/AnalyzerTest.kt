package app.luna.chess.engine.analysis

import app.luna.chess.coach.chess.Position
import app.luna.chess.engine.uci.EnginePool
import app.luna.chess.engine.uci.FAST
import app.luna.chess.engine.uci.Fakes
import app.luna.chess.engine.uci.START
import app.luna.chess.engine.uci.UciState
import app.luna.chess.engine.uci.codeOf
import app.luna.chess.engine.uci.nowMs
import app.luna.chess.engine.uci.until
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of tests/integration/analysis.test.ts (engine-level cases) over the scripted fake engine. */
class AnalyzerTest {
    private val pools = ArrayList<EnginePool>()
    private val afterE4 = Position.fromStrictFen(START).play("e2e4").fen()

    private suspend fun setup(mode: String = "analysis", size: Int = 1, repository: CacheRepository? = InMemoryCacheRepository()): Triple<Analyzer, EnginePool, Fakes> {
        val fakes = Fakes(mode, size)
        val pool = fakes.pool().also { pools += it }
        return Triple(Analyzer(pool, repository?.let(::AnalysisCache)), pool, fakes)
    }

    @After
    fun killAll() = runBlocking { pools.forEach { it.kill() } }

    @Test
    fun `legal SAN PVs, bound records ignored, black scores converted once`() = runBlocking<Unit> {
        val (analyzer) = setup("analysis-bounds")
        val white = analyzer.analyze(START)
        assertEquals(18, white.depth)
        assertEquals(3, white.multipv)
        assertNull(white.terminal)
        assertEquals(Score(30, null, 65.0, listOf(400, 500, 100)), white.score)
        assertEquals(listOf("e4", "d4", "Nf3"), white.lines.map { it.move.san })
        assertEquals(listOf("e4", "e5", "Nf3"), white.lines[0].pvSan)
        val black = analyzer.analyze(afterE4)
        assertEquals(Score(-30, null, 35.0, listOf(100, 500, 400)), black.lines[0].score)
    }

    @Test
    fun `mate signs and terminal results are White-relative and bypass the engine`() = runBlocking<Unit> {
        val (analyzer, _, fakes) = setup("analysis-mate")
        analyzer.analyze(START).score!!.let { assertEquals(-3, it.mate); assertEquals(0.0, it.winPct, 0.0) }
        analyzer.analyze(afterE4).score!!.let { assertEquals(3, it.mate); assertEquals(100.0, it.winPct, 0.0) }
        val before = fakes.commands()
        val mate = analyzer.analyze("7k/6Q1/6K1/8/8/8/8/8 b - - 0 1")
        assertEquals("checkmate", mate.terminal)
        assertEquals("w", mate.winner)
        assertEquals(emptyList<Line>(), mate.lines)
        assertEquals(Score(null, 0, 100.0), mate.score)
        val stalemate = analyzer.analyze("7k/5Q2/6K1/8/8/8/8/8 b - - 0 1")
        assertEquals("stalemate", stalemate.terminal)
        assertNull(stalemate.winner)
        assertEquals(Score(0, null, 50.0), stalemate.score)
        assertEquals(before, fakes.commands())
    }

    @Test
    fun `cache serves sufficient depth and MultiPV, splits on clocks only by FEN, ignores movetime`() = runBlocking<Unit> {
        val repository = InMemoryCacheRepository()
        val (analyzer, pool, fakes) = setup(repository = repository)
        val first = analyzer.analyze(START)
        val before = fakes.commands()
        val restored = Analyzer(pool, AnalysisCache(repository))
        assertEquals(first.copy(multipv = 1, lines = first.lines.take(1)), restored.analyze(START, AnalyzeOptions(depth = 8, multipv = 1)))
        assertEquals(before, fakes.commands())
        restored.analyze(START.replace("0 1", "99 1"), AnalyzeOptions(depth = 8))
        restored.analyze(START, AnalyzeOptions(movetime = 10))
        assertEquals(3, fakes.count("go "))
        assertTrue(java.util.Collections.indexOfSubList(fakes.commands(), listOf("ucinewgame", "isready")) >= 0)
    }

    @Test
    fun `cache rules - exact identity, terminal and shallow results`() = runBlocking<Unit> {
        val repository = InMemoryCacheRepository(limit = 2)
        val (analyzer, _, fakes) = setup(repository = repository)
        analyzer.analyze(START, AnalyzeOptions(depth = 8, exact = true))
        analyzer.analyze(START, AnalyzeOptions(depth = 8))
        assertEquals("exact and plain identities are separate entries", 2, fakes.count("go "))
        analyzer.analyze("7k/6Q1/6K1/8/8/8/8/8 b - - 0 1")
        assertEquals(2, repository.size)
        analyzer.analyze(afterE4, AnalyzeOptions(depth = 6))
        assertEquals("oldest row pruned at the limit", 2, repository.size)
    }

    @Test
    fun `stream yields every complete depth 6 to 18 at most 10 Hz, then one result`() = runBlocking<Unit> {
        val (analyzer) = setup()
        val events = ArrayList<Pair<Long, AnalysisEvent>>()
        analyzer.analyzeStream(START).collect { events += nowMs() to it }
        val updates = events.filter { it.second is AnalysisEvent.Progress }
        val progress = updates.map { (it.second as AnalysisEvent.Progress).progress }
        assertEquals((6..18).toList(), progress.map { it.depth })
        assertTrue(progress.all { p -> p.lines.size == 3 && p.lines.all { it.depth == p.depth } })
        val gaps = updates.map { it.first }.zipWithNext { a, b -> b - a }
        assertTrue("gaps $gaps", gaps.all { it >= 95 })
        val done = events.last().second as AnalysisEvent.Done
        assertEquals(18, done.result.depth)
        assertEquals(1, events.count { it.second is AnalysisEvent.Done })
    }

    @Test
    fun `cancelling drains the pool within 500 ms, sends stop and never caches`() = runBlocking<Unit> {
        val repository = InMemoryCacheRepository()
        val (analyzer, pool, fakes) = setup("analysis-hang", repository = repository)
        val work = async { analyzer.analyze(START) }
        until { fakes.count("go depth") == 1 }
        val started = nowMs()
        work.cancel()
        assertEquals("aborted", codeOf { work.await() })
        until { pool.busy == 0 && pool.state == "idle" }
        assertTrue(nowMs() - started < 500)
        assertTrue("stop" in fakes.commands())
        assertEquals(0, repository.size)
    }

    @Test
    fun `an illegal engine PV fails without caching or poisoning the pool`() = runBlocking<Unit> {
        val repository = InMemoryCacheRepository()
        val (analyzer, pool) = setup("analysis-illegal", repository = repository)
        assertEquals("engine_crashed", codeOf { analyzer.analyze(START) })
        until { pool.busy == 0 }
        assertEquals("idle", pool.state)
        assertEquals(0, repository.size)
    }

    @Test
    fun `leaving the stream early cancels the search`() = runBlocking<Unit> {
        val (analyzer, pool, fakes) = setup("analysis-hang")
        val started = nowMs()
        analyzer.analyzeStream(START).first()
        assertEquals(0, pool.busy)
        assertEquals("idle", pool.state)
        assertTrue(nowMs() - started < 500)
        assertTrue("stop" in fakes.commands())
    }

    @Test
    fun `a timeout fails analysis without caching and the pool recovers`() = runBlocking<Unit> {
        val fakes = Fakes("timeout", options = FAST.copy(timeoutMs = 60))
        val pool = fakes.pool().also { pools += it }
        val repository = InMemoryCacheRepository()
        assertEquals("engine_timeout", codeOf { Analyzer(pool, AnalysisCache(repository)).analyze(START, AnalyzeOptions(multipv = 1)) })
        assertEquals(0, pool.busy)
        until { fakes.engine.state == UciState.IDLE }
        assertEquals(1, pool.size)
        assertEquals(0, repository.size)
    }

    @Test
    fun `results are independent of pool slot and prior work, with cold depth searches`() = runBlocking<Unit> {
        val (_, pool, fakes) = setup(size = 2, repository = null)
        val analyzer = Analyzer(pool)
        val (a, b) = listOf(
            async { analyzer.analyze(START, AnalyzeOptions(depth = 8, fresh = false)) },
            async { analyzer.analyze(START, AnalyzeOptions(depth = 8, fresh = false)) },
        ).awaitAll()
        analyzer.analyze(afterE4, AnalyzeOptions(depth = 8))
        assertEquals(a, analyzer.analyze(START, AnalyzeOptions(depth = 8, fresh = false)))
        assertEquals(a, b)
        assertEquals(4, fakes.count("ucinewgame"))
    }

    @Test
    fun `the live board keeps the hash and never feeds repeatable work`() = runBlocking<Unit> {
        val (analyzer, _, fakes) = setup()
        analyzer.analyze(START, AnalyzeOptions(live = true))
        analyzer.analyze(afterE4, AnalyzeOptions(live = true))
        assertEquals(0, fakes.count("ucinewgame"))
        analyzer.analyze(START, AnalyzeOptions(live = true))
        assertEquals("cached for the board", 2, fakes.count("go depth 18"))
        analyzer.analyze(START)
        assertEquals("but searched cleanly elsewhere", 1, fakes.count("ucinewgame"))
    }

    @Test
    fun `invalid options are rejected before the engine`() = runBlocking<Unit> {
        val (analyzer, _, fakes) = setup()
        val before = fakes.commands()
        for (opts in listOf(AnalyzeOptions(depth = 0), AnalyzeOptions(depth = 31), AnalyzeOptions(multipv = 0),
            AnalyzeOptions(multipv = 6), AnalyzeOptions(movetime = 0), AnalyzeOptions(movetime = 30_001))) {
            assertEquals(opts.toString(), "bad_request", codeOf { analyzer.analyze(START, opts) })
        }
        assertEquals("invalid_fen", codeOf { analyzer.analyze("bad fen") })
        assertEquals("bad_request", codeOf { analyzer.analyze(START, AnalyzeOptions(priority = 3)) })
        assertEquals(before, fakes.commands())
        assertEquals(setOf(UciState.IDLE), fakes.engines.map { it.state }.toSet())
        val terminal = analyzer.analyzeStream("7k/6Q1/6K1/8/8/8/8/8 b - - 0 1").toList()
        assertEquals(1, terminal.size)
        assertEquals("checkmate", (terminal.single() as AnalysisEvent.Done).result.terminal)
        assertEquals(before, fakes.commands())
    }
}
