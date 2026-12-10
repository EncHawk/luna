package app.luna.chess.core.fake

import app.luna.chess.core.AnalysisUpdate
import app.luna.chess.core.EngineAnalysis
import app.luna.chess.core.EngineState
import app.luna.chess.core.EngineStatus
import app.luna.chess.core.HumanLike
import app.luna.chess.core.HumanMove
import app.luna.chess.core.ThreatProbe
import app.luna.chess.core.model.GameStatus
import app.luna.chess.core.model.Move
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlin.math.exp
import kotlin.random.Random

/** Fake engine: emits one update per depth with a short delay, from [FakeBrain]'s two-ply search. */
class FakeEngineAnalysis internal constructor(
    private val brain: FakeBrain,
    private val game: FakeChessGame,
    private val dispatcher: CoroutineDispatcher,
    private val stepMillis: Long,
) : EngineAnalysis {
    private val _status = MutableStateFlow(EngineStatus())
    override val status: StateFlow<EngineStatus> = _status.asStateFlow()

    override fun analyze(fen: String, depth: Int, multiPv: Int): Flow<AnalysisUpdate> = flow {
        _status.update { it.copy(state = EngineState.SEARCHING, busy = 1, depth = 0) }
        val view = game.view(fen)
        if (view.status == GameStatus.CHECKMATE || view.status == GameStatus.STALEMATE) {
            emit(AnalysisUpdate(0, emptyList(), 0, view.status))
            return@flow
        }
        brain.rank(view.fen)
        for (d in 1..depth) {
            delay(stepMillis)
            _status.update { it.copy(depth = d) }
            emit(AnalysisUpdate(d, brain.lines(view.fen, multiPv, d, jitter = d < depth), nps = 820_000L + d * 9_000L))
        }
    }.flowOn(dispatcher).onCompletion { _status.update { it.copy(state = EngineState.READY, busy = 0) } }

    override suspend fun threat(fen: String): ThreatProbe = withContext(dispatcher) {
        delay(stepMillis * 3)
        brain.threat(fen)
    }

    override suspend fun humanMoves(fen: String, rating: Int): HumanLike = withContext(dispatcher) {
        delay(stepMillis * 4)
        val view = game.view(fen)
        val ranked = brain.rank(view.fen)
        if (ranked.isEmpty()) return@withContext HumanLike(rating, emptyList(), null, false, false)
        val sign = if (view.turn == app.luna.chess.core.model.Side.WHITE) 1 else -1
        // Lower ratings spread their choices more and like forcing moves; higher ratings follow the engine.
        val temperature = 260.0 - (rating - 1100) * 0.2
        val weights = ranked.map { r ->
            val cp = r.score.cp?.let { it * sign } ?: if ((r.score.mate ?: 0) * sign > 0) 3000 else -3000
            exp(cp / temperature) * (if (r.move.capture || r.move.check) 1.6 else 1.0)
        }
        val total = weights.sum()
        val moves = ranked.zip(weights).map { (r, w) -> HumanMove(r.move, 100 * w / total) }
            .sortedByDescending { it.probability }.take(6)
        val best = ranked.first()
        val bestProb = moves.firstOrNull { it.move.uci == best.move.uci }?.probability ?: 0.0
        val top = moves.first().move
        val topRank = ranked.first { it.move.uci == top.uci }
        val popularMistake = brain.winFor(best.score, view.turn) - brain.winFor(topRank.score, view.turn) >= 10
        HumanLike(rating, moves, best.move, hardToFind = bestProb < 10, popularMistake = popularMistake)
    }

    override suspend fun playMove(fen: String, rating: Int): Move? {
        val human = humanMoves(fen, rating)
        if (human.moves.isEmpty()) return null
        delay(stepMillis * 5)
        val roll = Random(fen.hashCode()).nextDouble() * human.moves.sumOf { it.probability }
        var acc = 0.0
        for (m in human.moves) { acc += m.probability; if (roll <= acc) return m.move }
        return human.moves.first().move
    }
}
