package app.luna.chess.engine.uci

import app.luna.chess.coach.LunaError
import app.luna.chess.coach.chess.Position
import app.luna.chess.engine.UciTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

data class UciOptions(
    val threads: Int = 1,
    val hashMb: Int = 64,
    val timeoutMs: Long = 30_000,
    val handshakeTimeoutMs: Long = 5_000,
    /**
     * Fixed lines sent after Threads/Hash/UCI_ShowWDL and before `isready`, for example
     * [app.luna.chess.engine.UciCommands.evalFile]. Never built from user text.
     */
    val setup: List<String> = emptyList(),
    /** Crash recovery backoff (desktop: 1, 2 and 4 s). */
    val respawnDelaysMs: List<Long> = listOf(1_000, 2_000, 4_000),
) {
    init {
        for ((key, value) in listOf("threads" to threads.toLong(), "hashMb" to hashMb.toLong(),
            "timeoutMs" to timeoutMs, "handshakeTimeoutMs" to handshakeTimeoutMs)) {
            if (value < 1) throw engineError("bad_request", "Invalid UCI option: $key")
        }
    }
}

/** `go depth N` or `go movetime N` (exactly one), with MultiPV 1..5 (default 3). */
data class Go(val depth: Int? = null, val movetime: Int? = null, val multipv: Int = 3, val fresh: Boolean = false)

/**
 * Port of server/engine/uci-process.ts: one UCI engine over a [UciTransport], with a coroutine state machine
 * (starting, idle, searching, stopping, dead), a 30 s search watchdog, crash respawn with 1/2/4 s backoff
 * and the injection guard. State lives on a single-threaded dispatcher, like the desktop event loop.
 *
 * Cancellation replaces the desktop AbortSignal: cancelling a caller of [search] sends `stop` and the call
 * completes (with the cancellation) only after `bestmove` has drained, so the engine is idle afterwards.
 */
class UciProcess(private val connect: () -> UciTransport, val options: UciOptions = UciOptions()) {
    @OptIn(ExperimentalCoroutinesApi::class)
    private val loop: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + loop)

    /**
     * Runs [block] on [loop] even if the caller is cancelled. Not `withContext(NonCancellable + loop)`: switching
     * dispatchers there resumes the caller cancellably, which throws after the block and skips later cleanup.
     */
    private suspend fun <T> onLoopUncancellable(block: suspend CoroutineScope.() -> T): T =
        withContext(NonCancellable) { withContext(loop, block) }

    private class Waiter(val token: String) {
        val result = CompletableDeferred<Unit>()
    }

    private class ActiveSearch(val onInfo: (InfoRecord) -> Unit) {
        val result = CompletableDeferred<BestMoveRecord>()
        val drained = CompletableDeferred<Unit>()
        var timer: Job? = null
        var sent = false
        var stopped = false
        var error: Throwable? = null
    }

    @Volatile var state: UciState = UciState.DEAD
        private set
    @Volatile var name: String? = null
        private set
    private val supportedOptions: MutableSet<String> = ConcurrentHashMap.newKeySet()

    // Touched only on [loop].
    private var transport: UciTransport? = null
    private val transports = LinkedHashSet<UciTransport>()
    private var waiter: Waiter? = null
    private var active: ActiveSearch? = null
    private var wake: CompletableDeferred<Unit>? = null
    private var started = false

    @Volatile private var recovery: Deferred<Unit>? = null
    @Volatile private var closed = false

    val recovering: Boolean get() = recovery != null
    val version: String? get() = name?.let(UciParser::stockfishVersion)
    val optionNames: Set<String> get() = supportedOptions.toSet()

    suspend fun start() {
        val pending = withContext(loop) {
            if (closed) throw engineError("engine_unavailable", "Engine has been closed")
            recovery ?: run {
                if (state != UciState.DEAD) throw engineError("bad_request", "Engine is already started")
                boot()
                started = true
                null
            }
        }
        pending?.await()
    }

    private suspend fun boot() {
        state = UciState.STARTING
        name = null
        supportedOptions.clear()
        try {
            val t = try {
                connect()
            } catch (e: Exception) {
                throw engineError("engine_unavailable", "Cannot start engine: ${e.message ?: e}")
            }
            transport = t
            transports += t
            scope.launch {
                runCatching { t.awaitExit() }
                transports -= t
            }
            scope.launch { readOutput(t) }
            commandAndWait("uci", "uciok")
            if (name == null) throw engineError("engine_unavailable", "Engine did not send id name")
            send("setoption name Threads value ${options.threads}")
            send("setoption name Hash value ${options.hashMb}")
            send("setoption name UCI_ShowWDL value true")
            options.setup.forEach(::send)
            commandAndWait("isready", "readyok")
            if (closed) throw engineError("aborted", "Engine closed during startup")
            state = UciState.IDLE
        } catch (e: Throwable) {
            val failure = when (e) {
                is LunaError -> e
                is CancellationException -> engineError("aborted", "Engine start cancelled")
                else -> engineError("engine_unavailable", "Cannot start engine: $e")
            }
            withContext(NonCancellable) { fail(failure, recover = false) }
            throw if (e is CancellationException) e else failure
        }
    }

    private fun send(command: String) {
        if (command.any { it == '\r' || it == '\n' || it == '\u0000' }) {
            throw engineError("bad_request", "UCI command must be a single line")
        }
        val t = transport ?: throw engineError("engine_unavailable", "Engine is not running")
        try {
            t.send(command)
        } catch (e: IOException) {
            throw engineError("engine_crashed", "Cannot write to Stockfish: ${e.message}")
        }
    }

    private suspend fun commandAndWait(command: String, token: String) {
        if (waiter != null) throw engineError("internal", "Overlapping UCI handshake")
        val w = Waiter(token)
        waiter = w
        val timer = scope.launch {
            delay(options.handshakeTimeoutMs)
            w.result.completeExceptionally(engineError("engine_timeout", "Engine did not send $token"))
        }
        try {
            send(command)
            w.result.await()
        } finally {
            timer.cancel()
            if (waiter === w) waiter = null
        }
    }

    private suspend fun readOutput(t: UciTransport) {
        try {
            t.lines.collect { raw ->
                if (raw.length > MAX_LINE) throw IOException("Oversized UCI output line")
                if (transport === t) onLine(UciParser.jsTrim(raw))
            }
            if (transport === t) fail(engineError("engine_crashed", "Stockfish exited unexpectedly"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (transport === t) fail(engineError("engine_crashed", "Cannot read Stockfish output: $e"))
        }
    }

    private fun onLine(line: String) {
        val id = UciParser.parseIdLine(line)
        if (id?.field == "name") name = id.value
        OPTION.find(line)?.let { supportedOptions += it.groupValues[1] }
        waiter?.let { if (it.token == line) it.result.complete(Unit) }
        val a = active
        if (a == null || !a.sent) return
        val best = UciParser.parseBestMoveLine(line)
        if (best != null) {
            finish(best)
            return
        }
        val info = UciParser.parseInfoLine(line)
        if (info != null && !a.stopped) {
            try {
                a.onInfo(info)
            } catch (e: Throwable) {
                a.error = e
                scope.launch { runCatching { stop() } }
            }
        }
    }

    /**
     * Searches [fen] (re-serialized by the rules core, so nothing user-typed reaches stdin) and returns the
     * `bestmove`. [onInfo] runs on the engine thread for each parsed `info` line until a stop is requested.
     */
    suspend fun search(fen: String, go: Go, onInfo: (InfoRecord) -> Unit = {}): BestMoveRecord {
        val canonical = Position.canonicalEngineFen(fen)
        val limit = go.movetime ?: go.depth
        if (limit == null || limit < 1 || (go.depth != null && go.depth > 30) ||
            (go.depth != null && go.movetime != null) || go.multipv !in 1..5
        ) {
            throw engineError("bad_request", "Invalid engine search parameters")
        }
        currentCoroutineContext().ensureActive()
        val caller = currentCoroutineContext()[Job]
        var registered: ActiveSearch? = null
        while (registered == null) {
            recovery?.await()
            // NonCancellable: a cancellation racing this block must not lose a search that was already registered
            // (prompt cancellation would drop the result); the try below then stops it.
            registered = onLoopUncancellable { register(caller, canonical, go, onInfo) }
        }
        val a = checkNotNull(registered)
        try {
            currentCoroutineContext().ensureActive()
            return a.result.await()
        } catch (e: CancellationException) {
            onLoopUncancellable {
                if (a.error == null) a.error = engineError("aborted", "Search aborted")
                requestStop(a)
            }
            withContext(NonCancellable) { runCatching { a.drained.await() } }
            throw e
        }
    }

    /** On [loop]: starts a search, or returns null when a crash recovery began meanwhile (the caller waits for it). */
    private fun register(caller: Job?, canonical: String, go: Go, onInfo: (InfoRecord) -> Unit): ActiveSearch? {
        if (caller?.isCancelled == true) throw CancellationException("Search cancelled")
        if (recovery != null) return null
        if (state != UciState.IDLE) {
            throw engineError(if (state == UciState.DEAD) "engine_unavailable" else "bad_request", "Engine is ${state.wire}")
        }
        state = UciState.SEARCHING
        return ActiveSearch(onInfo).also { search ->
            active = search
            search.timer = scope.launch {
                delay(options.timeoutMs)
                if (active === search) fail(engineError("engine_timeout", "Stockfish search timed out"))
            }
            scope.launch { protocol(search, canonical, go) }
        }
    }

    private suspend fun protocol(a: ActiveSearch, fen: String, go: Go) {
        try {
            if (go.fresh) {
                send("ucinewgame")
                commandAndWait("isready", "readyok")
            }
            if (active !== a) return
            if (a.stopped) {
                finish(BestMoveRecord(null))
            } else {
                send("setoption name MultiPV value ${go.multipv}")
                send("position fen $fen")
                a.sent = true
                send(if (go.movetime != null) "go movetime ${go.movetime}" else "go depth ${go.depth}")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (active === a) fail(e as? LunaError ?: engineError("engine_crashed", e.toString()))
        }
    }

    /**
     * Sends fixed `setoption` lines while idle (Play strength, Threads) and waits for `readyok`. The caller
     * must hold the engine (a pool lease), as nothing else may search meanwhile.
     */
    suspend fun configure(lines: List<String>) = withContext(loop) {
        if (state != UciState.IDLE) throw engineError("bad_request", "Engine is ${state.wire}")
        require(lines.all { it.startsWith("setoption name ") }) { "configure only sends setoption lines" }
        try {
            lines.forEach(::send)
            commandAndWait("isready", "readyok")
        } catch (e: LunaError) {
            if (state != UciState.DEAD) fail(e)
            throw e
        }
    }

    /** Asks the active search to stop and waits until its `bestmove` has drained. */
    suspend fun stop() {
        val a = withContext(loop) { active?.also(::requestStop) } ?: return
        a.drained.await()
    }

    private fun requestStop(a: ActiveSearch) {
        if (a.stopped || active !== a) return
        a.stopped = true
        state = UciState.STOPPING
        if (a.sent) {
            try {
                send("stop")
            } catch (e: LunaError) {
                fail(engineError("engine_crashed", e.message ?: "stop failed"))
            }
        }
    }

    private fun finish(result: BestMoveRecord) {
        val a = active ?: return
        a.timer?.cancel()
        active = null
        state = UciState.IDLE
        val error = a.error
        if (error != null) a.result.completeExceptionally(error) else a.result.complete(result)
        a.drained.complete(Unit)
    }

    private fun fail(error: LunaError, recover: Boolean = true) {
        // Publish the recovery before the state and before failing callers, so nobody takes this for a dead engine
        // and one that retries at once waits for it.
        if (recover && started && !closed && recovery == null) {
            recovery = scope.async {
                try {
                    respawn()
                } finally {
                    recovery = null
                }
            }
        }
        state = UciState.DEAD
        val t = transport
        transport = null
        t?.kill()
        waiter?.result?.completeExceptionally(error)
        waiter = null
        active?.let { a ->
            a.timer?.cancel()
            a.result.completeExceptionally(error)
            a.drained.completeExceptionally(error)
            active = null
        }
    }

    private suspend fun respawn() {
        for (delayMs in options.respawnDelaysMs) {
            val w = CompletableDeferred<Unit>()
            wake = w
            withTimeoutOrNull(delayMs) { w.await() }
            wake = null
            if (closed) return
            try {
                boot()
                return
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Retry startup, up to the backoff limit.
            }
        }
        val seconds = options.respawnDelaysMs.map { if (it % 1000 == 0L) "${it / 1000}" else "${it / 1000.0}" }
        val list = if (seconds.size > 1) seconds.dropLast(1).joinToString(", ") + " and " + seconds.last() else seconds.joinToString()
        throw engineError("engine_unavailable", "Stockfish failed to restart after $list seconds")
    }

    /** Closes the engine for good: active work fails with `aborted`; later [start] calls fail. Idempotent. */
    suspend fun kill() {
        val children = withContext(loop) {
            closed = true
            wake?.complete(Unit)
            val list = transports.toList()
            fail(engineError("aborted", "Engine closed"), recover = false)
            list.forEach { it.kill() }
            list
        }
        for (child in children) withTimeoutOrNull(2_000) { runCatching { child.awaitExit() } }
        runCatching { recovery?.await() }
        scope.cancel()
    }

    private companion object {
        const val MAX_LINE = 1024 * 1024
        val OPTION = Regex("^option name (.+?) type ")
    }
}
