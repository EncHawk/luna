package app.luna.chess.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.Writer
import java.util.concurrent.TimeUnit

/**
 * [UciTransport] over a child process's stdin and stdout. On the phone the child is
 * `nativeLibraryDir/libstockfish.so` (see `StockfishExecutable`); on the host tests it is any program.
 *
 * One daemon thread reads stdout into an unbounded channel; another drains stderr into a short ring
 * buffer ([stderrTail]) so a chatty stderr can never block the engine.
 */
class ProcessTransport private constructor(
    private val process: Process,
    private val quitTimeoutMs: Long,
) : UciTransport {

    private val stdin: Writer = process.outputStream.bufferedWriter(Charsets.UTF_8)
    private val channel = Channel<String>(Channel.UNLIMITED)
    private val stderrLines = ArrayDeque<String>()
    private val lock = Any()
    @Volatile private var closed = false

    override val lines: Flow<String> = channel.receiveAsFlow()

    override val isAlive: Boolean get() = process.isAlive

    /** Process id, for RSS diagnostics (`/proc/<pid>/status`). */
    val pid: Long? get() = runCatching { pidOf(process) }.getOrNull()

    /** The last [STDERR_TAIL] stderr lines, oldest first. */
    val stderrTail: List<String> get() = synchronized(stderrLines) { stderrLines.toList() }

    init {
        daemon("uci-stdout") {
            try {
                process.inputStream.bufferedReader(Charsets.UTF_8).useLines { seq ->
                    seq.forEach { channel.trySend(it) }
                }
            } catch (_: IOException) {
                // Stream closed by close(); end the flow normally.
            } finally {
                channel.close()
            }
        }
        daemon("uci-stderr") {
            try {
                process.errorStream.bufferedReader(Charsets.UTF_8).useLines { seq ->
                    seq.forEach { line ->
                        synchronized(stderrLines) {
                            if (stderrLines.size == STDERR_TAIL) stderrLines.removeFirst()
                            stderrLines.addLast(line)
                        }
                    }
                }
            } catch (_: IOException) {
            }
        }
    }

    override fun send(line: String) {
        require('\n' !in line && '\r' !in line) { "a UCI command must be a single line" }
        synchronized(lock) {
            if (closed) throw TransportClosedException("transport is closed")
            if (!process.isAlive) throw TransportClosedException("engine exited with ${process.exitValue()}")
            try {
                stdin.write(line)
                stdin.write("\n")
                stdin.flush()
            } catch (e: IOException) {
                throw TransportClosedException("engine stdin closed", e)
            }
        }
    }

    override suspend fun awaitExit(): Int = withContext(Dispatchers.IO) { process.waitFor() }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            if (process.isAlive) {
                try {
                    stdin.write("quit\n")
                    stdin.flush()
                } catch (_: IOException) {
                }
            }
            try {
                stdin.close()
            } catch (_: IOException) {
            }
        }
        if (!process.waitFor(quitTimeoutMs, TimeUnit.MILLISECONDS)) {
            process.destroy()
            if (!process.waitFor(KILL_GRACE_MS, TimeUnit.MILLISECONDS)) process.destroyForcibly()
        }
    }

    override fun kill() {
        synchronized(lock) { closed = true }
        process.destroyForcibly()
    }

    companion object {
        const val STDERR_TAIL = 50
        private const val KILL_GRACE_MS = 500L

        /**
         * Starts [builder]'s command. stderr is kept separate (never merged into the UCI stream).
         * @param quitTimeoutMs how long [close] waits after `quit` before killing the process.
         */
        @Throws(IOException::class)
        fun start(builder: ProcessBuilder, quitTimeoutMs: Long = 1_000L): ProcessTransport {
            builder.redirectErrorStream(false)
            return ProcessTransport(builder.start(), quitTimeoutMs)
        }

        private fun daemon(name: String, body: () -> Unit) =
            Thread(body, name).apply { isDaemon = true; start() }

        // Process.pid() is Java 9+, which Android lacks; its UNIXProcess has a private `pid` field instead.
        private fun pidOf(p: Process): Long =
            runCatching { Process::class.java.getMethod("pid").invoke(p) as Long }.getOrElse {
                val f = p.javaClass.getDeclaredField("pid")
                f.isAccessible = true
                (f.get(p) as Int).toLong()
            }
    }
}
