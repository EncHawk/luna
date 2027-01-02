package app.luna.chess.engine.uci

import app.luna.chess.coach.LunaError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.util.Collections

const val START = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"

/** Desktop timings, except crash recovery backs off 100/200/400 ms instead of 1/2/4 s to keep tests fast. */
val FAST = UciOptions(respawnDelaysMs = listOf(100, 200, 400))

/** One or more [UciProcess]es over [FakeUciTransport]s that share a command [log] and crash marker. */
class Fakes(val mode: String = "normal", size: Int = 1, options: UciOptions = FAST, readyDelayMs: Long = 5) {
    val log: MutableList<String> = Collections.synchronizedList(ArrayList())
    private val marker = FakeUciTransport.Marker()
    val engines = List(size) { UciProcess({ FakeUciTransport(mode, log, marker, readyDelayMs) }, options) }
    val engine get() = engines.single()

    fun commands(): List<String> = synchronized(log) { log.toList() }
    fun clear() = synchronized(log) { log.clear() }
    fun count(prefix: String) = commands().count { it.startsWith(prefix) }

    suspend fun pool(preempt: Boolean = true): EnginePool = EnginePool(engines, preempt).also { it.start() }
}

/** Polls [predicate] every 2 ms for up to [timeoutMs] (real time). */
suspend fun until(timeoutMs: Long = 2_000, predicate: () -> Boolean) {
    withTimeout(timeoutMs) { while (!predicate()) delay(2) }
}

/** The desktop error code of a failed call: a [LunaError] code, `aborted` for cancellation, or the class name. */
suspend fun codeOf(block: suspend () -> Any?): String = try {
    block()
    "no error"
} catch (e: LunaError) {
    e.code
} catch (e: CancellationException) {
    "aborted"
}

fun nowMs(): Long = System.nanoTime() / 1_000_000

/** `async` whose failure (an expected [LunaError]) is read through [codeOf] instead of cancelling the test. */
fun <T> CoroutineScope.task(block: suspend CoroutineScope.() -> T): Deferred<T> = async(SupervisorJob(), block = block)
