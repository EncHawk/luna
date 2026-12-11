package app.luna.chess.engine

import app.luna.chess.core.EngineState
import app.luna.chess.core.PlayStrength
import app.luna.chess.engine.analysis.Analyzer
import app.luna.chess.engine.uci.EnginePool
import app.luna.chess.engine.uci.Fakes
import app.luna.chess.engine.uci.START
import app.luna.chess.engine.uci.UciState
import app.luna.chess.engine.uci.codeOf
import app.luna.chess.engine.uci.until
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The :core [app.luna.chess.core.EngineAnalysis] adapter over the fake engine, including Play strength. */
class StockfishEngineAnalysisTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val pools = ArrayList<EnginePool>()

    private suspend fun setup(mode: String = "normal"): Triple<StockfishEngineAnalysis, EnginePool, Fakes> {
        val fakes = Fakes(mode)
        val pool = fakes.pool().also { pools += it }
        fakes.clear()
        return Triple(StockfishEngineAnalysis(pool, Analyzer(pool), scope), pool, fakes)
    }

    @After
    fun tearDown() = runBlocking {
        pools.forEach { it.kill() }
        scope.cancel()
    }

    private fun reset(threads: Int = 1) = listOf(
        "setoption name UCI_LimitStrength value false", "setoption name Skill Level value 20",
        "setoption name Threads value $threads", "isready",
    )

    @Test
    fun `Play by Elo sets strength options, searches by movetime, then resets them`() = runBlocking<Unit> {
        val (engine, _, fakes) = setup()
        val move = engine.bestMove(START, PlayStrength("Club", elo = 1500, movetimeMs = 300))
        assertEquals("e2e4", move?.uci)
        assertEquals(12, move?.from)
        assertEquals(28, move?.to)
        assertEquals(
            listOf(
                "setoption name Threads value 1", "setoption name UCI_LimitStrength value true",
                "setoption name UCI_Elo value 1500", "isready",
                "setoption name MultiPV value 1", "position fen $START", "go movetime 300",
            ) + reset(),
            fakes.commands(),
        )
    }

    @Test
    fun `Play by Skill Level and full strength`() = runBlocking<Unit> {
        val (engine, _, fakes) = setup()
        engine.bestMove(START, PlayStrength("Easy", skill = 3, movetimeMs = 300))
        assertEquals(
            listOf("setoption name Threads value 1", "setoption name UCI_LimitStrength value false", "setoption name Skill Level value 3", "isready"),
            fakes.commands().take(4),
        )
        fakes.clear()
        engine.bestMove(START, PlayStrength("Max"))
        assertEquals(listOf("setoption name Threads value 1", "setoption name UCI_LimitStrength value false", "isready"), fakes.commands().take(3))
        assertTrue("go movetime 500" in fakes.commands())
        assertEquals(reset(), fakes.commands().takeLast(4))
        assertEquals(PlayStrength.ELO_RANGE, 1320..3190)
    }

    @Test
    fun `cancelled Play still resets options and leaves the engine idle`() = runBlocking<Unit> {
        val (engine, pool, fakes) = setup("waitstop")
        val play = async { engine.bestMove(START, PlayStrength("Club", elo = 2000, movetimeMs = 300)) }
        until { fakes.count("go movetime") == 1 }
        play.cancel()
        assertEquals("aborted", codeOf { play.await() })
        assertEquals(listOf("stop") + reset(), fakes.commands().takeLast(5))
        assertEquals(UciState.IDLE, fakes.engine.state)
        assertEquals(0, pool.busy)
    }

    @Test
    fun `no legal move returns null without the engine`() = runBlocking<Unit> {
        val (engine, _, fakes) = setup()
        assertNull(engine.bestMove("7k/6Q1/6K1/8/8/8/8/8 b - - 0 1", PlayStrength("Club", elo = 1500)))
        assertEquals(emptyList<String>(), fakes.commands())
    }

    @Test
    fun `analyze emits progress then one final update in core types`() = runBlocking<Unit> {
        val (engine) = setup("analysis")
        val updates = engine.analyze(START, depth = 8, multiPv = 3).toList()
        assertEquals(listOf(6, 7, 8, 8), updates.map { it.depth })
        assertEquals(listOf(false, false, false, true), updates.map { it.final })
        val last = updates.last()
        assertEquals(3, last.lines.size)
        assertEquals("e2e4", last.lines[0].move.uci)
        assertEquals(listOf("e4", "e5", "Nf3"), last.lines[0].pvSan)
        assertEquals(30, last.lines[0].score.cp)
        assertEquals(400, last.lines[0].score.wdl?.win)
        assertEquals(12345L, last.nps)
        assertNull(last.terminal)
    }

    @Test
    fun `threat runs the null-move probe`() = runBlocking<Unit> {
        val (engine) = setup("evidence")
        val probe = engine.threat("4k3/8/8/3pP3/8/8/8/4K3 w - d6 17 42")
        assertTrue(probe.real)
        assertEquals("d5d4", probe.threatMove?.uci)
        assertEquals(listOf("d4", "Kd1", "d3"), probe.pvSan)
        assertNull(probe.skippedReason)
        assertEquals("in_check", engine.threat("4r1k1/8/8/8/8/8/8/4K3 w - - 0 1").skippedReason)
    }

    @Test
    fun `status reports the pool and no Maia`() = runBlocking<Unit> {
        val (engine) = setup()
        val status = engine.status.value
        assertEquals(EngineState.READY, status.state)
        assertEquals("Fake Stockfish 17.1", status.version)
        assertEquals(1, status.poolSize)
        assertFalse(status.maiaAvailable)
        assertTrue(engine.humanMoves(START, 1500).moves.isEmpty())
    }
}
