package app.luna.chess.engine

import app.luna.chess.coach.LunaError
import app.luna.chess.core.AnalysisUpdate
import app.luna.chess.core.EngineAnalysis
import app.luna.chess.core.EngineState
import app.luna.chess.core.EngineStatus
import app.luna.chess.core.HumanLike
import app.luna.chess.core.PlayStrength
import app.luna.chess.core.ThreatProbe
import app.luna.chess.core.model.Move
import app.luna.chess.engine.analysis.AnalysisCache
import app.luna.chess.engine.analysis.Analyzer
import app.luna.chess.engine.analysis.CacheRepository
import app.luna.chess.engine.analysis.InMemoryCacheRepository
import app.luna.chess.coach.chess.Position
import app.luna.chess.engine.maia.MaiaPlayer
import app.luna.chess.engine.uci.EnginePool
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/** Where the real engine is in its lifecycle. [Unavailable.code] is `unsupported_cpu` or `engine_unavailable`. */
sealed interface EngineAvailability {
    data object Starting : EngineAvailability
    data object Ready : EngineAvailability
    data class Unavailable(val code: String, val message: String) : EngineAvailability
}

/**
 * The app's [EngineAnalysis] binding (milestone I2). Construction is cheap: the boot runs in the background on
 * [io] and is, in order, the CPU check ([cpuSupported], before the executable is ever started), then [boot]
 * (installing the net and starting the pool). Calls made while starting wait for it; once the engine is
 * unavailable they fail with that [LunaError] and [status] stays OFFLINE with the reason in `error`, which the
 * screens already show ("Stockfish offline. The board and FEN import still work.").
 *
 * Host-testable: the Android wiring is [app.luna.chess.engine.android.StockfishExecutable.service].
 */
class StockfishService(
    private val scope: CoroutineScope,
    private val cpuSupported: () -> Boolean,
    private val boot: suspend () -> EnginePool,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val cache: () -> CacheRepository = { InMemoryCacheRepository() },
    private val maia: MaiaPlayer? = null,
) : EngineAnalysis {
    private val _availability = MutableStateFlow<EngineAvailability>(EngineAvailability.Starting)
    val availability: StateFlow<EngineAvailability> = _availability.asStateFlow()

    // Starting reads as busy ("SF d0"): a first launch copies the 138 MB net, later launches take well under a second.
    private val _status = MutableStateFlow(EngineStatus(state = EngineState.SEARCHING, maiaAvailable = false, maiaRatings = emptyList()))
    override val status: StateFlow<EngineStatus> = _status.asStateFlow()

    private val engine = CompletableDeferred<Started>()

    private class Started(val pool: EnginePool, val analyzer: Analyzer, val analysis: StockfishEngineAnalysis)

    init {
        scope.launch(io) { start() }
    }

    private suspend fun start() {
        try {
            if (!cpuSupported()) throw LunaError(UNSUPPORTED_CPU, UNSUPPORTED_CPU_MESSAGE)
            val pool = boot()
            val analyzer = Analyzer(pool, AnalysisCache(cache()))
            val analysis = StockfishEngineAnalysis(pool, analyzer, scope)
            engine.complete(Started(pool, analyzer, analysis))
            _availability.value = EngineAvailability.Ready
            analysis.status.collect { _status.value = it }
        } catch (e: CancellationException) {
            engine.completeExceptionally(LunaError("aborted", "Engine startup cancelled"))
            throw e
        } catch (e: Throwable) {
            val error = e as? LunaError ?: LunaError("engine_unavailable", "Cannot start Stockfish: ${e.message ?: e}")
            if (engine.completeExceptionally(error)) {
                _availability.value = EngineAvailability.Unavailable(error.code, error.message ?: error.code)
                _status.value = EngineStatus(state = EngineState.OFFLINE, maiaAvailable = false, maiaRatings = emptyList(), error = error.message)
            }
        }
    }

    private suspend fun started(): Started = engine.await()

    /** The analyzer behind this binding, for evidence and review jobs (waits for startup). */
    suspend fun analyzer(): Analyzer = started().analyzer

    override fun analyze(fen: String, depth: Int, multiPv: Int): Flow<AnalysisUpdate> = flow {
        emitAll(started().analysis.analyze(fen, depth, multiPv))
    }.flowOn(io) // the cache is a database

    override suspend fun threat(fen: String): ThreatProbe = withContext(io) { started().analysis.threat(fen) }

    /** Phone v1 has no lc0/Maia (D8); answers without waiting for Stockfish. */
    override suspend fun humanMoves(fen: String, rating: Int): HumanLike =
        HumanLike(rating = rating, moves = emptyList(), engineBest = null, hardToFind = false, popularMistake = false)

    /** Maia needs no Stockfish, so it also plays on phones where the engine cannot run. */
    override suspend fun bestMove(fen: String, strength: PlayStrength, history: List<String>): Move? {
        val rating = strength.maia ?: return started().analysis.bestMove(fen, strength, history)
        val player = maia ?: throw LunaError("engine_unavailable", "Maia is missing from this build")
        val uci = player.move(history + fen, rating) ?: return null
        return Position.fromStrictFen(fen).legalMoves().firstOrNull { it.uci == uci }?.let(StockfishEngineAnalysis::toCore)
    }

    /** Stops every engine process (app shutdown, tests). */
    suspend fun close() {
        if (!engine.isCompleted) return
        runCatching { engine.await() }.getOrNull()?.pool?.kill()
    }

    companion object {
        const val UNSUPPORTED_CPU = "unsupported_cpu"
        const val UNSUPPORTED_CPU_MESSAGE =
            "This phone's CPU lacks the dot-product extension (asimddp) that this Stockfish build needs, so engine features are off."
    }
}
