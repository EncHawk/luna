package app.luna.chess.services.cloud

import app.luna.chess.coach.chess.Position
import app.luna.chess.core.AnalysisUpdate
import app.luna.chess.core.EngineAnalysis
import app.luna.chess.core.EngineState
import app.luna.chess.core.EngineStatus
import app.luna.chess.core.HumanLike
import app.luna.chess.core.PlayStrength
import app.luna.chess.core.ThreatProbe
import app.luna.chess.core.model.Move
import app.luna.chess.data.json.Json
import app.luna.chess.engine.StockfishEngineAnalysis.Companion.toCore
import app.luna.chess.engine.analysis.AnalysisEvent
import app.luna.chess.engine.analysis.AnalysisProgress
import app.luna.chess.engine.analysis.AnalysisResult
import app.luna.chess.engine.analysis.AnalyzeOptions
import app.luna.chess.engine.analysis.PositionAnalyzer
import app.luna.chess.engine.analysis.SearchTrace
import app.luna.chess.engine.analysis.nullMoveProbe
import app.luna.chess.engine.uci.UciParser
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Stockfish in the cloud: the same version the phone has, one thread and a clean hash per position, many positions at
 * once. The server passes on what Stockfish says; reading it is the phone's own code. Nothing is answered from a cache
 * on the phone, so every search is a request.
 */
class CloudStockfish(private val server: CloudServer, private val retryMillis: Long = 1_000) : PositionAnalyzer {
    override val repeatable = true

    override suspend fun analyze(fen: String, opts: AnalyzeOptions, onProgress: ((AnalysisProgress) -> Unit)?): AnalysisResult =
        searches(listOf(fen), opts, onProgress).single()

    override fun analyzeAll(fens: List<String>, opts: AnalyzeOptions): Flow<AnalysisResult> = searches(fens, opts, null)

    /** A lost connection asks again for the positions that are still missing. */
    private fun searches(fens: List<String>, opts: AnalyzeOptions, onProgress: ((AnalysisProgress) -> Unit)?): Flow<AnalysisResult> = flow {
        var done = 0
        var failures = 0
        emitAll(
            flow { emitAll(request(fens.drop(done), opts, onProgress)) }
                .onEach { done++; failures = 0 }
                .retryWhen { e, _ ->
                    val again = e is IOException && e !is CloudRefusal && ++failures < ATTEMPTS
                    if (again) delay(retryMillis * failures)
                    again
                },
        )
    }

    private fun request(fens: List<String>, opts: AnalyzeOptions, onProgress: ((AnalysisProgress) -> Unit)?): Flow<AnalysisResult> = flow {
        require(opts.movetime == null) { "The cloud searches to a depth" }
        val multipv = opts.multipv ?: 3
        val positions = fens.map(Position::fromStrictFen)
        val traces = positions.map { SearchTrace(it, multipv) }
        // Finished games need no engine. The rest arrive in any order and leave in the game's.
        val results = traces.mapTo(ArrayList<AnalysisResult?>()) { it.terminal("Stockfish") }
        val asked = results.indices.filter { results[it] == null }
        var next = 0
        suspend fun emitReady() { while (next < results.size) { emit(results[next] ?: return); next++ } }
        emitReady()
        if (asked.isEmpty()) return@flow

        val body = mapOf("positions" to asked.map { positions[it].fen() }, "depth" to (opts.depth ?: 18), "multipv" to multipv, "live" to (opts.live && !opts.exact))
        server.post("/search", body).collect { line ->
            val message = Json.parse(line) as Map<*, *>
            (message["error"] as? String)?.let { throw IOException(it) }
            val i = asked[(message["i"] as? Number ?: return@collect).toInt()]
            (message["info"] as? String)?.let(UciParser::parseInfoLine)?.let { traces[i].accept(it, onProgress) }
            (message["done"] as? String)?.let { engine ->
                results[i] = traces[i].result(engine)
                emitReady()
            }
        }
        if (next < results.size) throw IOException("The connection to Luna's cloud was lost. Try again.")
    }

    private companion object { const val ATTEMPTS = 4 }
}

/** The Analyze tab's engine in the cloud, at the depth and lines the player set. */
class CloudEngineAnalysis(private val stockfish: PositionAnalyzer, private val io: CoroutineDispatcher) : EngineAnalysis {
    private val _status = MutableStateFlow(EngineStatus(name = NAME, maiaAvailable = false, maiaRatings = emptyList()))
    override val status: StateFlow<EngineStatus> = _status.asStateFlow()

    /** Keeps [status] true while [work] runs. Offline lasts until a search succeeds again. */
    private suspend fun <T> searching(work: suspend () -> T): T {
        _status.update { it.copy(state = EngineState.SEARCHING, busy = it.busy + 1, depth = 0) }
        var problem: String? = null
        try {
            return work()
        } catch (e: IOException) {
            problem = e.message
            throw e
        } finally {
            _status.update {
                val busy = it.busy - 1
                it.copy(state = if (problem != null) EngineState.OFFLINE else if (busy > 0) EngineState.SEARCHING else EngineState.READY, busy = busy, error = problem)
            }
        }
    }

    override fun analyze(fen: String, depth: Int, multiPv: Int): Flow<AnalysisUpdate> = flow {
        var nps = 0L
        searching {
            stockfish.analyzeStream(fen, AnalyzeOptions(depth = depth, multipv = multiPv, live = true)).collect { event ->
                val update = when (event) {
                    is AnalysisEvent.Progress -> toCore(event.progress).also { nps = it.nps }
                    is AnalysisEvent.Done -> toCore(event.result, nps)
                }
                _status.update { it.copy(depth = update.depth) }
                emit(update)
            }
        }
    }.flowOn(io)

    override suspend fun threat(fen: String): ThreatProbe = withContext(io) { searching { toCore(nullMoveProbe(fen, "before", stockfish)) } }

    override suspend fun humanMoves(fen: String, rating: Int) =
        HumanLike(rating = rating, moves = emptyList(), engineBest = null, hardToFind = false, popularMistake = false)

    override suspend fun bestMove(fen: String, strength: PlayStrength, history: List<String>): Move? =
        throw UnsupportedOperationException("Games are played against the Stockfish on the phone")

    companion object { const val NAME = "Stockfish in the cloud" }
}
