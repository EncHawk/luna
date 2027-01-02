package app.luna.chess.engine

import app.luna.chess.core.EngineState
import app.luna.chess.core.PlayStrength
import app.luna.chess.engine.uci.FAST
import app.luna.chess.engine.uci.Fakes
import app.luna.chess.engine.uci.START
import app.luna.chess.engine.uci.codeOf
import app.luna.chess.engine.uci.until
import kotlinx.coroutines.CompletableDeferred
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
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class StockfishServiceTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val services = ArrayList<StockfishService>()

    private fun service(cpu: Boolean = true, boot: suspend () -> app.luna.chess.engine.uci.EnginePool) =
        StockfishService(scope, { cpu }, boot).also { services += it }

    @After
    fun tearDown() = runBlocking {
        services.forEach { it.close() }
        scope.cancel()
    }

    @Test
    fun `cpuinfo needs asimddp on every core`() {
        val little = "processor\t: 0\nFeatures\t: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp cpuid asimdrdm lrcpc dcpop asimddp\n"
        val old = "processor\t: 4\nFeatures\t: fp asimd evtstrm aes pmull sha1 sha2 crc32 cpuid\n"
        assertTrue(CpuFeatures.supportsStockfish(little + "\n" + little.replace(": 0", ": 1")))
        assertFalse(CpuFeatures.supportsStockfish(little + "\n" + old))
        assertFalse(CpuFeatures.supportsStockfish(old))
        assertFalse("x86 or unreadable cpuinfo", CpuFeatures.supportsStockfish("flags : fpu vme sse2\n"))
        assertFalse(CpuFeatures.supportsStockfish(""))
        assertEquals(2, CpuFeatures.featureLines(little + little).size)
    }

    @Test
    fun `unsupported CPU never boots and reports offline with the reason`() = runBlocking<Unit> {
        val boots = AtomicInteger()
        val s = service(cpu = false) { boots.incrementAndGet(); error("must not boot") }
        until { s.availability.value is EngineAvailability.Unavailable }
        assertEquals(EngineAvailability.Unavailable(StockfishService.UNSUPPORTED_CPU, StockfishService.UNSUPPORTED_CPU_MESSAGE), s.availability.value)
        assertEquals(EngineState.OFFLINE, s.status.value.state)
        assertEquals(StockfishService.UNSUPPORTED_CPU_MESSAGE, s.status.value.error)
        assertEquals("unsupported_cpu", codeOf { s.analyze(START, 18, 3).toList() })
        assertEquals("unsupported_cpu", codeOf { s.bestMove(START, PlayStrength("Club", elo = 1500)) })
        assertEquals("unsupported_cpu", codeOf { s.threat(START) })
        assertTrue(s.humanMoves(START, 1500).moves.isEmpty())
        assertEquals(0, boots.get())
    }

    @Test
    fun `a failed boot becomes engine_unavailable`() = runBlocking<Unit> {
        val s = service { throw java.io.IOException("exec failed") }
        assertEquals("engine_unavailable", codeOf { s.analyze(START, 18, 3).toList() })
        assertEquals(EngineState.OFFLINE, s.status.value.state)
        assertTrue(s.status.value.error!!.contains("exec failed"))
    }

    @Test
    fun `a start that was too slow is tried again by the next call`() = runBlocking<Unit> {
        val boots = AtomicInteger()
        val s = service { Fakes(if (boots.incrementAndGet() == 1) "handshakehang" else "analysis", options = FAST.copy(handshakeTimeoutMs = 40)).pool() }
        until { s.availability.value is EngineAvailability.Unavailable }
        assertEquals(StockfishService.TOO_SLOW_MESSAGE, s.status.value.error)
        assertEquals("nothing retries on its own", 1, boots.get())
        val both = List(2) { async { s.analyze(START, 8, 3).toList().last().final } }
        assertTrue(both.all { it.await() })
        assertEquals("callers share one new start", 2, boots.get())
        assertEquals(EngineAvailability.Ready, s.availability.value)
        until { s.status.value.state == EngineState.READY }
    }

    @Test
    fun `an engine that could not be restarted after a crash is started anew`() = runBlocking<Unit> {
        val boots = AtomicInteger()
        val s = service { Fakes(if (boots.incrementAndGet() == 1) "restart-fail" else "analysis", options = FAST.copy(handshakeTimeoutMs = 40)).pool() }
        assertEquals("engine_crashed", codeOf { s.bestMove(START, PlayStrength("Club", elo = 1500)) })
        assertEquals("engine_unavailable", codeOf { s.bestMove(START, PlayStrength("Club", elo = 1500)) })
        assertEquals("a restart in progress is waited for", 1, boots.get())
        assertEquals("e2e4", s.bestMove(START, PlayStrength("Club", elo = 1500))?.uci)
        assertEquals(2, boots.get())
    }

    @Test
    fun `calls made while starting wait, then use the pool`() = runBlocking<Unit> {
        val gate = CompletableDeferred<Unit>()
        val fakes = Fakes("analysis")
        val s = service { gate.await(); fakes.pool() }
        assertEquals(EngineAvailability.Starting, s.availability.value)
        assertEquals(EngineState.SEARCHING, s.status.value.state)
        val updates = async { s.analyze(START, 8, 3).toList() }
        kotlinx.coroutines.delay(30)
        assertFalse(updates.isCompleted)
        gate.complete(Unit)
        val list = updates.await()
        assertEquals(listOf(6, 7, 8, 8), list.map { it.depth })
        assertTrue(list.last().final)
        assertEquals(EngineAvailability.Ready, s.availability.value)
        until { s.status.value.state == EngineState.READY }
        assertEquals("Fake Stockfish 17.1", s.status.value.version)
        assertEquals(1, s.status.value.poolSize)
    }
}
