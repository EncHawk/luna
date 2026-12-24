package app.luna.chess.integration

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.luna.chess.core.EngineState
import app.luna.chess.core.PlayStrength
import app.luna.chess.core.model.Side
import app.luna.chess.di.ChessBinding
import app.luna.chess.di.EngineBinding
import app.luna.chess.di.FakeAppContainer
import app.luna.chess.engine.StockfishService
import app.luna.chess.engine.uci.EnginePool
import app.luna.chess.engine.uci.FakeUciTransport
import app.luna.chess.engine.uci.UciOptions
import app.luna.chess.engine.uci.UciProcess
import app.luna.chess.ui.analyze.AnalyzeViewModel
import app.luna.chess.ui.play.PlayViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Collections
import java.util.concurrent.Executors

/**
 * I2 acceptance on the host: the real `:engine` stack (StockfishService → EnginePool → UciProcess) bound in the
 * app container and driven through the real Analyze and Play ViewModels, over the scripted fake engine instead of
 * Stockfish. Real time throughout; Main is a single real thread, as on the phone.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StockfishEngineIntegrationTest {
    private val mainExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-main").apply { isDaemon = true } }
    private val main = mainExecutor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log: MutableList<String> = Collections.synchronizedList(ArrayList())
    private val store = ViewModelStore()
    private var service: StockfishService? = null

    @Before fun setUp() = Dispatchers.setMain(main)

    @After fun tearDown() {
        runBlocking(main) { store.clear() }
        runBlocking { service?.close() }
        scope.cancel()
        Dispatchers.resetMain()
        main.close()
    }

    private fun container(mode: String): FakeAppContainer {
        val s = StockfishService(scope, cpuSupported = { true }, boot = {
            EnginePool(listOf(UciProcess({ FakeUciTransport(mode, log) }, UciOptions(hashMb = 32)))).also { it.start() }
        })
        service = s
        return FakeAppContainer(chessBinding = ChessBinding.COACH, engineBinding = EngineBinding.STOCKFISH, stockfish = { s })
    }

    private suspend inline fun <reified VM : ViewModel> viewModel(crossinline create: () -> VM): VM = withContext(main) {
        ViewModelProvider(store, viewModelFactory { initializer { create() } })[VM::class.java]
    }

    private fun commands(): List<String> = synchronized(log) { log.toList() }
    private fun count(prefix: String) = commands().count { it.startsWith(prefix) }
    private fun now() = System.nanoTime() / 1_000_000

    private suspend fun until(timeoutMs: Long = 5_000, predicate: () -> Boolean) {
        withTimeout(timeoutMs) { while (!predicate()) delay(2) }
    }

    @Test
    fun `the container binds Stockfish by default and the fake on request`() {
        val real = container("normal")
        assertTrue(real.engine is StockfishService)
        assertTrue(FakeAppContainer(engineBinding = EngineBinding.FAKE, stockfish = { error("unused") }).engine !is StockfishService)
        assertTrue("no factory falls back to the fake", FakeAppContainer(engineBinding = EngineBinding.STOCKFISH).engine !is StockfishService)
    }

    @Test
    fun `a pasted FEN shows 3 lines deepening to 18`() = runBlocking<Unit> {
        val c = container("analysis")
        val vm = viewModel { AnalyzeViewModel(c, SavedStateHandle(mapOf("fen" to AFTER_E4))) }
        val depths = Collections.synchronizedList(ArrayList<Int>())
        val watcher = scope.launch {
            vm.state.map { it.analysis.depth to it.analysis.lines.size }.distinctUntilChanged()
                .collect { (depth, lines) -> if (lines == 3) depths += depth }
        }
        until { vm.state.value.analysis.let { !it.searching && it.depth == 18 } }
        watcher.cancel()
        val analysis = vm.state.value.analysis
        assertEquals(3, analysis.lines.size)
        assertEquals(listOf("e5", "c5", "e6"), analysis.lines.map { it.move.san })
        assertEquals(-30, analysis.lines[0].score.cp)
        val seen = depths.toList()
        assertEquals(18, seen.last())
        assertTrue("depths $seen", seen.size >= 8 && seen.zipWithNext().all { (a, b) -> b > a })
        assertTrue(commands().contains("position fen $AFTER_E4"))
    }

    @Test
    fun `a move aborts the old search and the engine is idle within 500 ms`() = runBlocking<Unit> {
        val c = container("analysis-hang")
        val vm = viewModel { AnalyzeViewModel(c, SavedStateHandle()) }
        until { vm.state.value.analysis.depth == 18 }
        val searches = count("go depth")
        val stops = count("stop")
        val started = now()
        withContext(main) { vm.playMove("e2e4") }
        until { count("go depth") == searches + 1 }
        val handover = now() - started
        assertTrue("old search drained and new one started after $handover ms", handover < 500)
        assertEquals(stops + 1, count("stop"))
        assertEquals("position fen $AFTER_E4", commands().last { it.startsWith("position fen") })

        // Turning analysis off (or leaving the screen) leaves the engine idle within 500 ms.
        val off = now()
        withContext(main) { vm.toggleEngine() }
        val engine = c.engine
        until { engine.status.value.state == EngineState.READY && engine.status.value.busy == 0 }
        assertTrue(now() - off < 500)
        assertFalse(vm.state.value.analysis.searching)
    }

    @Test
    fun `Play answers at the chosen strength`() = runBlocking<Unit> {
        val c = container("normal")
        val vm = viewModel { PlayViewModel(c) }
        val skill = PlayStrength.LADDER[1]
        withContext(main) {
            vm.setStrength(1)
            vm.setSide(Side.BLACK)
            vm.newGame()
        }
        until { vm.state.value.view.lastMove != null && !vm.state.value.thinking }
        assertEquals("e2e4", vm.state.value.view.lastMove?.uci)
        val first = commands()
        assertTrue(first.containsAll(listOf("setoption name UCI_LimitStrength value false", "setoption name Skill Level value ${skill.skill}")))
        val go = first.indexOf("go movetime ${skill.movetimeMs}")
        assertTrue(first.toString(), go > first.indexOf("setoption name Skill Level value ${skill.skill}"))
        assertEquals(RESET, first.subList(go + 1, go + 5))

        val elo = PlayStrength.LADDER[5]
        synchronized(log) { log.clear() }
        withContext(main) {
            vm.setStrength(5)
            vm.newGame()
        }
        until { vm.state.value.view.lastMove != null && !vm.state.value.thinking }
        val second = commands()
        assertEquals(
            listOf("setoption name Threads value 1", "setoption name UCI_LimitStrength value true", "setoption name UCI_Elo value ${elo.elo}", "isready"),
            second.take(4),
        )
        assertTrue("go movetime ${elo.movetimeMs}" in second)
        assertEquals(RESET, second.takeLast(4))
        assertEquals("d2d4", vm.state.value.view.lastMove?.uci)
    }

    private companion object {
        const val AFTER_E4 = "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1"
        val RESET = listOf(
            "setoption name UCI_LimitStrength value false", "setoption name Skill Level value 20",
            "setoption name Threads value 1", "isready",
        )
    }
}
