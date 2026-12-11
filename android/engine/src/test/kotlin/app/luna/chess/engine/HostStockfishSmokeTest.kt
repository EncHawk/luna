package app.luna.chess.engine

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Optional: drives a real host Stockfish through [ProcessTransport]. Skipped unless
 * `-Pluna.hostStockfish=/path/to/stockfish` is given. Runs in a temp directory, so nothing is written
 * next to the binary; depth is kept small to stay cool.
 */
class HostStockfishSmokeTest {
    @Test
    fun `uci, isready and a shallow search`() = runBlocking<Unit> {
        val path = System.getProperty("luna.hostStockfish")
        assumeTrue("set -Pluna.hostStockfish to run", !path.isNullOrBlank() && File(path).canExecute())
        val cwd = kotlin.io.path.createTempDirectory("sf-smoke").toFile()
        val t = ProcessTransport.start(ProcessBuilder(path).directory(cwd))
        try {
            t.send("uci")
            val handshake = withTimeout(10_000) { t.lines.takeWhile { it != "uciok" }.toList() }
            assertTrue(handshake.toString(), handshake.any { it.startsWith("id name Stockfish") })
            val net = File(File(path).parentFile, EngineNet.DEFAULT.fileName)
            if (net.isFile) t.send(UciCommands.evalFile(net))
            t.send("setoption name Threads value 1")
            t.send("isready")
            withTimeout(30_000) { t.lines.first { it == "readyok" } }
            t.send("position startpos")
            t.send("go depth 8")
            val best = withTimeout(30_000) { t.lines.first { it.startsWith("bestmove ") } }
            assertTrue(best, Regex("^bestmove [a-h][1-8][a-h][1-8][qrbn]?( ponder .*)?$").matches(best))
        } finally {
            t.close()
            cwd.deleteRecursively()
        }
    }
}
