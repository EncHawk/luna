package app.luna.chess.engine.uci

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/**
 * Port of server/engine/pool.ts. Jobs run by priority (0 interactive, 1 review, 2 probe), FIFO within a
 * priority; with two or more engines one slot is kept free of reviews; a task's engine is only released after
 * its search has stopped and drained.
 *
 * Android addition (SPEC-ANDROID 2.3): with one engine the review reservation cannot hold, so a queued
 * priority-0 job **preempts** a running lower-priority job. The pool cancels that task (its search sends
 * `stop` and drains), puts the job back at the head of its priority, and gives the engine to the interactive
 * job. The preempted task later reruns from the start, so a review requeues its ply.
 */
class EnginePool(
    val engines: List<UciProcess>,
    private val preempt: Boolean = true,
    private val unavailableMessage: String = UNAVAILABLE,
) {
    init {
        require(engines.isNotEmpty()) { "Engine pool must have at least one process" }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val loop: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * Runs [block] on [loop] even if the caller is cancelled. Not `withContext(NonCancellable + loop)`: switching
     * dispatchers there resumes the caller cancellably, which throws after the block and skips later cleanup.
     */
    private suspend fun <T> onLoopUncancellable(block: suspend CoroutineScope.() -> T): T =
        withContext(NonCancellable) { withContext(loop, block) }

    private class PoolJob<T>(val priority: Int, val task: suspend (UciProcess) -> T) {
        val result = CompletableDeferred<T>()
        var seq = 0L
        var runner: Job? = null
        var preempted = false
        var starts = 0
    }

    // Touched only on [loop].
    private val leased = LinkedHashMap<UciProcess, PoolJob<*>>()
    private val queue = ArrayList<PoolJob<*>>()
    private var nextSeq = 0L
    private var timer: Job? = null
    @Volatile private var closed = false

    private val _busy = MutableStateFlow(0)

    /** Number of leased engines, as a flow for status badges. */
    val busyFlow: StateFlow<Int> = _busy.asStateFlow()
    val busy: Int get() = _busy.value
    val size: Int get() = engines.count { it.state != UciState.DEAD && it.state != UciState.STARTING }
    val name: String? get() = engines.firstNotNullOfOrNull { it.name }
    val version: String? get() = engines.firstNotNullOfOrNull { it.version }

    /** Desktop pool state: `stopping`, `searching`, `idle`, `starting` or `dead`. */
    val state: String
        get() = when {
            engines.any { it.state == UciState.STOPPING } -> "stopping"
            busy > 0 -> "searching"
            engines.any { it.state == UciState.IDLE } -> "idle"
            engines.any { it.state == UciState.STARTING } -> "starting"
            else -> "dead"
        }

    /** How many times jobs were preempted (diagnostics and tests). */
    @Volatile var preemptions: Int = 0
        private set

    suspend fun start() {
        val results = coroutineScope { engines.map { e -> async { runCatching { e.start() } } }.awaitAll() }
        if (size == 0) throw results.first { it.isFailure }.exceptionOrNull()!!
    }

    /**
     * Runs [task] on a leased engine. Cancelling the caller removes a queued job (it never runs) or cancels a
     * running task; either way this returns only after the engine has been released.
     */
    suspend fun <T> run(priority: Int, task: suspend (UciProcess) -> T): T {
        if (priority !in 0..2) throw engineError("bad_request", "Invalid engine priority")
        currentCoroutineContext().ensureActive()
        if (closed) throw engineError("engine_unavailable", "Engine pool is closed")
        val job = PoolJob(priority, task)
        // NonCancellable: never leave an enqueued job behind if the caller is cancelled during this hop.
        onLoopUncancellable {
            job.seq = nextSeq++
            enqueue(job)
            pump()
        }
        try {
            currentCoroutineContext().ensureActive()
            return job.result.await()
        } catch (e: CancellationException) {
            val runner = onLoopUncancellable {
                if (queue.remove(job)) {
                    pump()
                    null
                } else {
                    job.preempted = false
                    job.runner?.also { it.cancel() }
                }
            }
            withContext(NonCancellable) { runner?.join() }
            throw e
        }
    }

    private fun enqueue(job: PoolJob<*>) {
        val index = queue.indexOfFirst { it.priority > job.priority || (it.priority == job.priority && it.seq > job.seq) }
        if (index < 0) queue += job else queue.add(index, job)
    }

    private fun <T> startJob(job: PoolJob<T>, engine: UciProcess) {
        leased[engine] = job
        _busy.value = leased.size
        job.starts++
        job.runner = scope.launch {
            val outcome = try {
                Result.success(job.task(engine))
            } catch (e: Throwable) {
                Result.failure(e)
            }
            val requeued = withContext(NonCancellable) {
                // A caller throwing from its task must never release a still-searching process.
                runCatching { engine.stop() }
                withContext(loop) {
                    leased.remove(engine)
                    _busy.value = leased.size
                    val again = job.preempted && !closed
                    if (again) {
                        job.preempted = false
                        job.runner = null
                        enqueue(job)
                    }
                    pump()
                    again
                }
            }
            if (!requeued) {
                outcome.fold({ job.result.complete(it) }, { job.result.completeExceptionally(it) })
            }
        }
    }

    private fun pump() {
        timer?.cancel()
        timer = null
        if (queue.isEmpty()) return
        if (closed || engines.none { it.state != UciState.DEAD || it.recovering }) {
            val error = engineError("engine_unavailable", unavailableMessage)
            val rejected = queue.toList()
            queue.clear()
            rejected.forEach { it.result.completeExceptionally(error) }
            return
        }
        for (engine in engines) {
            if (engine in leased || engine.state != UciState.IDLE) continue
            val reviews = leased.values.count { it.priority == 1 }
            val index = queue.indexOfFirst { it.priority != 1 || engines.size == 1 || reviews < engines.size - 1 }
            if (index < 0) continue
            @Suppress("UNCHECKED_CAST")
            startJob(queue.removeAt(index) as PoolJob<Any?>, engine)
        }
        if (preempt) preemptForInteractive()
        if (queue.isNotEmpty()) timer = scope.launch(loop) { delay(25); pump() }
    }

    /** One preemption per waiting priority-0 job, taking the lowest-priority, most recently started lease. */
    private fun preemptForInteractive() {
        val waiting = queue.count { it.priority == 0 }
        if (waiting == 0) return
        if (engines.any { it !in leased && it.state == UciState.IDLE }) return
        val inFlight = leased.values.count { it.preempted }
        var needed = waiting - inFlight
        while (needed > 0) {
            val victim = leased.entries
                .filter { (engine, job) -> job.priority > 0 && !job.preempted && engine.state != UciState.DEAD }
                .maxWithOrNull(compareBy({ it.value.priority }, { it.value.seq }))
                ?: return
            victim.value.preempted = true
            victim.value.runner?.cancel()
            preemptions++
            needed--
        }
    }

    /** Rejects queued work with `engine_unavailable` and closes every engine. Running tasks finish or fail. */
    suspend fun kill() {
        withContext(loop) {
            closed = true
            pump()
        }
        engines.forEach { it.kill() }
    }

    companion object {
        /** Desktop text is about STOCKFISH_PATH and `bun run doctor`; the phone has neither. */
        const val UNAVAILABLE = "Stockfish unavailable; restart the app or reinstall it if this persists"
    }
}
