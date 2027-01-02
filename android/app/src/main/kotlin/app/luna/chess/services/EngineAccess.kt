package app.luna.chess.services

import app.luna.chess.coach.analysis.AnalysisResult
import app.luna.chess.coach.analysis.ProbeResult
import app.luna.chess.coach.facts.EvidencePacket
import app.luna.chess.coach.training.SocraticEngine
import app.luna.chess.data.store.AnalysisCacheStore
import app.luna.chess.engine.analysis.AnalyzeOptions
import app.luna.chess.engine.analysis.CacheRepository
import app.luna.chess.engine.analysis.PositionAnalyzer
import app.luna.chess.engine.analysis.nullMoveProbe
import app.luna.chess.engine.coach.CoachAdapter
import app.luna.chess.engine.coach.EngineEvidence
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import app.luna.chess.engine.analysis.AnalysisResult as EngineResult

/** The repeatable searches behind reviews, cards, guess rounds and Luna. */
interface Searches : SocraticEngine {
    /** An exact search for a game review: runs behind whatever the player is looking at. */
    suspend fun review(fen: String, depth: Int, multipv: Int): AnalysisResult
    /** [review] for every position of a game, in order. On the phone, which searches one at a time, [turn] returns when this game may have the next search. */
    fun game(fens: List<String>, depth: Int, multipv: Int, turn: suspend () -> Unit = {}): Flow<AnalysisResult> = flow { fens.forEach { turn(); emit(review(it, depth, multipv)) } }
    /** [game] on this phone, also when there is a cloud. */
    fun gameOnPhone(fens: List<String>, depth: Int, multipv: Int, turn: suspend () -> Unit = {}): Flow<AnalysisResult> = game(fens, depth, multipv, turn)
    suspend fun evidence(fen: String, depth: Int, multipv: Int): EvidencePacket
}

/** Over the Stockfish on this phone or the one in the cloud, which takes a whole game [atOnce]. */
class EngineSearches(private val analyzer: suspend () -> PositionAnalyzer, private val io: CoroutineDispatcher, private val atOnce: Boolean = false) : Searches {
    private suspend fun exact(fen: String, depth: Int, multipv: Int, priority: Int) = withContext(io) {
        CoachAdapter.result(analyzer().analyze(fen, AnalyzeOptions(depth = depth, multipv = multipv, exact = true, priority = priority)))
    }
    override suspend fun analyze(fen: String, depth: Int, multipv: Int) = exact(fen, depth, multipv, 0)
    override suspend fun review(fen: String, depth: Int, multipv: Int) = exact(fen, depth, multipv, 1)
    override fun game(fens: List<String>, depth: Int, multipv: Int, turn: suspend () -> Unit): Flow<AnalysisResult> = if (!atOnce) super.game(fens, depth, multipv, turn) else flow {
        emitAll(analyzer().analyzeAll(fens, AnalyzeOptions(depth = depth, multipv = multipv, exact = true, priority = 1)).map(CoachAdapter::result))
    }.flowOn(io)
    override suspend fun threatBefore(fen: String, analysis: AnalysisResult): ProbeResult = withContext(io) {
        CoachAdapter.probe(nullMoveProbe(fen, "before", analyzer(), analysis = AnalysisJson.toEngine(analysis)))
    }
    override suspend fun evidence(fen: String, depth: Int, multipv: Int): EvidencePacket = withContext(io) {
        EngineEvidence(analyzer()).packet(fen, depth = depth, multipv = multipv)
    }
}

/** The engine's cache in the `analysis_cache` table, so a position searched once is instant after a restart. */
class StoredEngineCache(private val store: AnalysisCacheStore) : CacheRepository {
    override fun find(fen: String, engine: String, depth: Int, multipv: Int): EngineResult? =
        store.find(fen, engine, depth, multipv) { AnalysisJson.toEngine(AnalysisJson.decode(it)) }

    override fun put(key: String, fen: String, engine: String, result: EngineResult) =
        store.put(key, fen, engine, result.depth, result.multipv, AnalysisJson.encode(AnalysisJson.fromEngine(result)))
}
