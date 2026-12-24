package app.luna.chess.engine.uci

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/** Port of tests/integration/uci-process.test.ts over [FakeUciTransport]. */
class UciProcessTest {
    private val created = ArrayList<Fakes>()

    private fun fakes(mode: String = "normal", options: UciOptions = FAST) = Fakes(mode, options = options).also { created += it }

    @After
    fun killAll() = runBlocking { created.forEach { f -> f.engines.forEach { it.kill() } } }

    @Test
    fun `handshake sets options and searches with the canonical FEN`() = runBlocking<Unit> {
        val f = fakes()
        val engine = f.engine
        engine.start()
        assertEquals(UciState.IDLE, engine.state)
        assertEquals("Fake Stockfish 17.1", engine.name)
        assertTrue("UCI_ShowWDL" in engine.optionNames)
        val infos = Collections.synchronizedList(ArrayList<InfoRecord>())
        assertEquals(BestMoveRecord("e2e4", "e7e5"), engine.search(START, Go(depth = 4, fresh = true, multipv = 2)) { infos += it })
        assertEquals(listOf(411, 520, 69), infos[0].wdl)
        val expected = listOf(
            "uci", "setoption name Threads value 1", "setoption name Hash value 64", "setoption name UCI_ShowWDL value true",
            "isready", "ucinewgame", "isready", "setoption name MultiPV value 2", "position fen $START", "go depth 4",
        )
        assertTrue(f.commands().toString(), Collections.indexOfSubList(f.commands(), expected) == 0)
        engine.search(START, Go(movetime = 5))
        assertTrue("go movetime 5" in f.commands())
    }

    @Test
    fun `one search at a time and an explicit stop drains before reuse`() = runBlocking<Unit> {
        val f = fakes("waitstop")
        val engine = f.engine
        engine.start()
        val first = async { engine.search(START, Go(depth = 4)) }
        until { f.count("go depth") == 1 }
        assertEquals("bad_request", codeOf { engine.search(START, Go(depth = 4)) })
        val stopping = async { engine.stop() }
        until { engine.state == UciState.STOPPING }
        stopping.await()
        assertEquals(BestMoveRecord("e2e4"), first.await())
        assertEquals(UciState.IDLE, engine.state)
        val second = async { engine.search(START, Go(depth = 4)) }
        until { f.count("go depth") == 2 }
        engine.stop()
        assertEquals(BestMoveRecord("d2d4"), second.await())
    }

    @Test
    fun `cancelling sends stop and completes only after bestmove has drained`() = runBlocking<Unit> {
        val f = fakes("waitstop")
        val engine = f.engine
        engine.start()
        val search = async { engine.search(START, Go(depth = 4)) }
        until { f.count("go depth") == 1 }
        val started = nowMs()
        search.cancel()
        assertEquals("aborted", codeOf { search.await() })
        // The fake answers stop after 30 ms; the call must not return before that bestmove.
        assertTrue(nowMs() - started >= 25)
        assertTrue("stop" in f.commands())
        assertEquals(UciState.IDLE, engine.state)
    }

    @Test
    fun `cancelling during fresh readiness never sends go`() = runBlocking<Unit> {
        val f = Fakes(readyDelayMs = 150).also { created += it }
        val engine = f.engine
        engine.start()
        val search = async { engine.search(START, Go(depth = 4, fresh = true)) }
        until { f.count("ucinewgame") == 1 }
        search.cancel()
        assertEquals("aborted", codeOf { search.await() })
        assertEquals(UciState.IDLE, engine.state)
        assertFalse(f.commands().any { it.startsWith("go ") })
        assertEquals("e2e4", engine.search(START, Go(depth = 4)).bestmove)
    }

    @Test
    fun `a search cancelled while it is being registered is stopped, not orphaned`() = runBlocking<Unit> {
        val f = fakes()
        val engine = f.engine
        engine.start()
        repeat(20) {
            val search = async(start = CoroutineStart.UNDISPATCHED) { engine.search(START, Go(depth = 4, fresh = true)) }
            search.cancel()
            assertEquals("aborted", codeOf { search.await() })
            assertEquals(UciState.IDLE, engine.state)
        }
        assertFalse(f.commands().any { it.startsWith("go ") })
    }

    @Test
    fun `injected or illegal FEN and invalid go are rejected before writing`() = runBlocking<Unit> {
        val f = fakes()
        val engine = f.engine
        engine.start()
        val before = f.commands()
        for (text in listOf("$START\nquit", "bad fen", "8/8/8/8/8/8/8/8 w - - 0 1")) {
            assertEquals(text, "invalid_fen", codeOf { engine.search(text, Go(depth = 4)) })
        }
        for (depth in listOf(0, 31, -1)) assertEquals("bad_request", codeOf { engine.search(START, Go(depth = depth)) })
        assertEquals("bad_request", codeOf { engine.search(START, Go(depth = 4, multipv = 6)) })
        assertEquals("bad_request", codeOf { engine.search(START, Go()) })
        assertEquals("bad_request", codeOf { engine.search(START, Go(depth = 4, movetime = 5)) })
        assertEquals("aborted", codeOf { coroutineScope { cancel(); engine.search(START, Go(depth = 4)) } })
        assertEquals(before, f.commands())
    }

    @Test
    fun `watchdog kills a hung search, fails it and respawns`() = runBlocking<Unit> {
        val f = fakes("timeout", FAST.copy(timeoutMs = 40))
        val engine = f.engine
        engine.start()
        assertEquals("engine_timeout", codeOf { engine.search(START, Go(depth = 4)) })
        assertEquals(UciState.DEAD, engine.state)
        engine.start()
        assertEquals(UciState.IDLE, engine.state)
    }

    @Test
    fun `a crash fails in-flight work and the next request waits for recovery`() = runBlocking<Unit> {
        val f = fakes("crash-once")
        val engine = f.engine
        engine.start()
        assertEquals("engine_crashed", codeOf { engine.search(START, Go(depth = 4)) })
        assertEquals("e2e4", engine.search(START, Go(depth = 4)).bestmove)
    }

    @Test
    fun `bounded restart attempts give up with engine_unavailable`() = runBlocking<Unit> {
        val f = fakes("restart-fail", FAST.copy(handshakeTimeoutMs = 40))
        val engine = f.engine
        engine.start()
        assertEquals("engine_crashed", codeOf { engine.search(START, Go(depth = 4)) })
        assertEquals("engine_unavailable", codeOf { engine.search(START, Go(depth = 4)) })
        assertEquals(UciState.DEAD, engine.state)
        assertEquals(4, f.count("uci"))
    }

    @Test
    fun `failed startup is bounded`() = runBlocking<Unit> {
        for (mode in listOf("handshakehang", "readyhang", "exit-start")) {
            val f = fakes(mode, FAST.copy(handshakeTimeoutMs = 40))
            val expected = if (mode == "exit-start") "engine_crashed" else "engine_timeout"
            assertEquals(mode, expected, codeOf { f.engine.start() })
            assertEquals(mode, UciState.DEAD, f.engine.state)
            assertFalse(mode, f.engine.recovering)
        }
    }

    @Test
    fun `kill cancels active work and is idempotent`() = runBlocking<Unit> {
        val f = fakes("timeout")
        val engine = f.engine
        engine.start()
        val search = task { engine.search(START, Go(depth = 4)) }
        until { f.count("go depth") == 1 }
        engine.kill()
        assertEquals("aborted", codeOf { search.await() })
        engine.kill()
        assertEquals(UciState.DEAD, engine.state)
        assertEquals("engine_unavailable", codeOf { engine.start() })
    }

    @Test
    fun `configure sends setoption lines and waits for readyok`() = runBlocking<Unit> {
        val f = fakes()
        val engine = f.engine
        engine.start()
        f.clear()
        engine.configure(listOf("setoption name Skill Level value 5"))
        assertEquals(listOf("setoption name Skill Level value 5", "isready"), f.commands())
        assertTrue(runCatching { engine.configure(listOf("go infinite")) }.isFailure)
    }
}
