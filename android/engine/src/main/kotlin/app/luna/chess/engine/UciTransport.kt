package app.luna.chess.engine

import kotlinx.coroutines.flow.Flow
import java.io.IOException

/**
 * Line-oriented pipe to a UCI engine: stdin writer plus a stdout line flow (spec 3.3, `uci-process.ts`).
 * `UciProcess` (A4) runs its state machine over this; tests use a fake, the phone uses [ProcessTransport].
 */
interface UciTransport : AutoCloseable {
    /**
     * Writes one command and a newline to the engine's stdin. [line] must not contain CR or LF, so one
     * call is always exactly one UCI command (part of the injection guard).
     * @throws TransportClosedException when the engine has exited or the transport is closed.
     */
    fun send(line: String)

    /**
     * Stdout lines in order, without line terminators (LF or CRLF). Completes when the engine exits.
     * Hot and single-consumer: lines are buffered until collected and each line is delivered once.
     */
    val lines: Flow<String>

    val isAlive: Boolean

    /** Suspends until the engine exits and returns its exit code. */
    suspend fun awaitExit(): Int

    /** Asks the engine to `quit`, waits briefly, then kills it. Idempotent; may block for about a second. */
    override fun close()

    /** Kills the engine at once (SIGKILL) without waiting. Idempotent and safe on an engine thread. */
    fun kill()
}

class TransportClosedException(message: String, cause: Throwable? = null) : IOException(message, cause)
