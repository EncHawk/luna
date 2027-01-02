package app.luna.chess.engine

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runs real child processes (`/bin/sh` scripts standing in for an engine) on the host. */
class ProcessTransportTest {
    private val started = mutableListOf<ProcessTransport>()

    @After fun tearDown() = started.forEach { it.close() }

    private fun sh(script: String, quitTimeoutMs: Long = 1_000) =
        ProcessTransport.start(ProcessBuilder("/bin/sh", "-c", script), quitTimeoutMs).also { started += it }

    /** A tiny line-based fake: answers uci/isready/go, ignores the rest, exits on quit. */
    private val fakeEngine = """
        while IFS= read -r line; do
          case "${'$'}line" in
            uci) printf 'id name Fake 1\r\nid author nobody\r\nuciok\r\n' ;;
            isready) echo readyok ;;
            go*) echo 'info depth 1 score cp 20 nodes 20 nps 1000 pv e2e4'; echo 'bestmove e2e4' ;;
            quit) exit 0 ;;
          esac
        done
    """.trimIndent()

    @Test
    fun `uci handshake round trip with CRLF trimmed`() = runBlocking<Unit> {
        val t = sh(fakeEngine)
        t.send("uci")
        val lines = withTimeout(5_000) { t.lines.take(3).toList() }
        assertEquals(listOf("id name Fake 1", "id author nobody", "uciok"), lines)
        t.send("isready")
        assertEquals("readyok", withTimeout(5_000) { t.lines.first() })
        t.send("position startpos")
        t.send("go depth 1")
        assertEquals("info depth 1 score cp 20 nodes 20 nps 1000 pv e2e4", withTimeout(5_000) { t.lines.first() })
        assertEquals("bestmove e2e4", withTimeout(5_000) { t.lines.first() })
        assertTrue(t.isAlive)
        assertNotNull(t.pid)
    }

    @Test
    fun `close sends quit and the line flow completes`() = runBlocking<Unit> {
        val t = sh(fakeEngine)
        t.close()
        assertEquals(0, withTimeout(5_000) { t.awaitExit() })
        assertEquals(emptyList<String>(), withTimeout(5_000) { t.lines.toList() })
        assertFalse(t.isAlive)
        assertThrows(TransportClosedException::class.java) { t.send("uci") }
        t.close() // idempotent
    }

    @Test
    fun `an engine that ignores quit is killed`() = runBlocking<Unit> {
        val t = sh("trap '' TERM; while true; do sleep 1; done", quitTimeoutMs = 200)
        val start = System.nanoTime()
        t.close()
        withTimeout(5_000) { t.awaitExit() }
        assertFalse(t.isAlive)
        assertTrue((System.nanoTime() - start) / 1_000_000 < 4_000)
    }

    @Test
    fun `a crashed engine ends the flow and send fails`() = runBlocking<Unit> {
        val t = sh("echo 'id name Crashy'; exit 3")
        assertEquals(listOf("id name Crashy"), withTimeout(5_000) { t.lines.toList() })
        assertEquals(3, withTimeout(5_000) { t.awaitExit() })
        assertThrows(TransportClosedException::class.java) { t.send("isready") }
    }

    @Test
    fun `multi-line commands are refused`() {
        val t = sh(fakeEngine)
        assertThrows(IllegalArgumentException::class.java) { t.send("position startpos\nquit") }
        assertThrows(IllegalArgumentException::class.java) { t.send("go\r") }
    }

    @Test
    fun `stderr is kept apart from the UCI stream`() = runBlocking<Unit> {
        val t = sh("echo 'oops' >&2; echo 'warn 2' >&2; echo 'uciok'; read -r x")
        assertEquals("uciok", withTimeout(5_000) { t.lines.first() })
        withTimeout(5_000) { while (t.stderrTail.size < 2) kotlinx.coroutines.delay(10) }
        assertEquals(listOf("oops", "warn 2"), t.stderrTail)
    }

    @Test
    fun `lines written before collection are buffered in order`() = runBlocking<Unit> {
        val t = sh("i=0; while [ \$i -lt 500 ]; do echo line \$i; i=\$((i+1)); done")
        assertEquals(0, withTimeout(5_000) { t.awaitExit() })
        val all = withTimeout(5_000) { t.lines.toList() }
        assertEquals((0 until 500).map { "line $it" }, all)
    }
}
