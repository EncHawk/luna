package app.luna.chess.engine

import app.luna.chess.coach.chess.MoveFlag
import app.luna.chess.coach.chess.Position
import app.luna.chess.core.AnalysisUpdate
import app.luna.chess.core.EngineAnalysis
import app.luna.chess.core.EngineState
import app.luna.chess.core.EngineStatus
import app.luna.chess.core.HumanLike
import app.luna.chess.core.PlayStrength
import app.luna.chess.core.ThreatProbe
import app.luna.chess.core.model.GameStatus
import app.luna.chess.core.model.Line
import app.luna.chess.core.model.Move
import app.luna.chess.core.model.PieceType
import app.luna.chess.core.model.Score
import app.luna.chess.core.model.Wdl
import app.luna.chess.engine.analysis.AnalysisEvent
import app.luna.chess.engine.analysis.AnalysisProgress
import app.luna.chess.engine.analysis.AnalysisResult
import app.luna.chess.engine.analysis.AnalyzeOptions
import app.luna.chess.engine.analysis.Analyzer
import app.luna.chess.engine.analysis.ProbeResult
import app.luna.chess.engine.analysis.nullMoveProbe
import app.luna.chess.engine.uci.EnginePool
import app.luna.chess.engine.uci.Go
import app.luna.chess.engine.uci.UciProcess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.luna.chess.coach.chess.Move as CoachMove
import app.luna.chess.engine.analysis.Line as EngineLine
import app.luna.chess.engine.analysis.Score as EngineScore

/**
 * The real [EngineAnalysis] over the UCI pool (milestone A4; bound in `AppContainer` at I2). Host-testable:
 * no android.* imports. Maia/lc0 is not in v1 (D8), so [humanMoves] is empty and `maiaAvailable` is false.
 */
class StockfishEngineAnalysis(
    private val pool: EnginePool,
    private val analyzer: Analyzer,
    scope: CoroutineScope,
) : EngineAnalysis {
    private val _status = MutableStateFlow(snapshot(0))
    override val status: StateFlow<EngineStatus> = _status.asStateFlow()

    init {
        scope.launch { pool.busyFlow.collect { _status.value = snapshot(_status.value.depth) } }
    }

    private fun snapshot(depth: Int) = EngineStatus(
        name = "Stockfish",
        version = pool.name,
        state = when (pool.state) {
            "searching", "stopping" -> EngineState.SEARCHING
            "idle" -> EngineState.READY
            else -> if (pool.engines.any { it.recovering }) EngineState.SEARCHING else EngineState.OFFLINE
        },
        busy = pool.busy,
        poolSize = pool.engines.size,
        depth = depth,
        maiaAvailable = false,
        maiaRatings = emptyList(),
        error = if (pool.state == "dead" && pool.engines.none { it.recovering }) "Stockfish is not running" else null,
    )

    override fun analyze(fen: String, depth: Int, multiPv: Int): Flow<AnalysisUpdate> = flow {
        var nps = 0L
        analyzer.analyzeStream(fen, AnalyzeOptions(depth = depth, multipv = multiPv, live = true)).collect { event ->
            when (event) {
                is AnalysisEvent.Progress -> {
                    nps = event.progress.nps
                    _status.value = snapshot(event.progress.depth)
                    emit(toCore(event.progress))
                }
                is AnalysisEvent.Done -> {
                    _status.value = snapshot(event.result.depth)
                    emit(toCore(event.result, nps))
                }
            }
        }
    }

    override suspend fun threat(fen: String): ThreatProbe = toCore(nullMoveProbe(fen, "before", analyzer))

    override suspend fun humanMoves(fen: String, rating: Int): HumanLike =
        HumanLike(rating = rating, moves = emptyList(), engineBest = null, hardToFind = false, popularMistake = false)

    /**
     * Play: `UCI_LimitStrength` + `UCI_Elo` or `Skill Level`, Threads 1, `go movetime`, MultiPV 1, then every
     * option is reset before the engine goes back to the pool. Never touches the analysis cache.
     */
    override suspend fun bestMove(fen: String, strength: PlayStrength, history: List<String>): Move? {
        require(strength.maia == null) { "Maia's moves come from MaiaPlayer" }
        val position = Position.fromStrictFen(fen)
        if (position.legalMoves().isEmpty()) return null
        val best = pool.run(0) { engine ->
            engine.configure(playOptions(strength))
            try {
                engine.search(position.fen(), Go(movetime = strength.movetimeMs, multipv = 1, fresh = false)).bestmove
            } finally {
                withContext(NonCancellable) { runCatching { engine.configure(resetOptions(engine)) } }
            }
        } ?: return null
        return position.legalMoves().firstOrNull { it.uci == best }?.let { toCore(it) }
    }

    companion object {
        fun playOptions(strength: PlayStrength): List<String> = buildList {
            add("setoption name Threads value 1")
            when {
                strength.elo != null -> {
                    add("setoption name UCI_LimitStrength value true")
                    add("setoption name UCI_Elo value ${strength.elo}")
                }
                strength.skill != null -> {
                    add("setoption name UCI_LimitStrength value false")
                    add("setoption name Skill Level value ${strength.skill}")
                }
                else -> add("setoption name UCI_LimitStrength value false")
            }
        }

        fun resetOptions(engine: UciProcess): List<String> = listOf(
            "setoption name UCI_LimitStrength value false",
            "setoption name Skill Level value 20",
            "setoption name Threads value ${engine.options.threads}",
        )

        /** Squares 0..63 with 0 = a1 (the :core convention). */
        private fun square(name: String): Int = (name[0] - 'a') + (name[1] - '1') * 8

        fun toCore(move: CoachMove): Move = Move(
            uci = move.uci,
            san = move.san,
            from = square(move.from),
            to = square(move.to),
            promotion = move.promotion?.let { PieceType.fromLetter(it[0]) },
            capture = MoveFlag.CAPTURE in move.flags,
            check = MoveFlag.CHECK in move.flags,
            mate = MoveFlag.MATE in move.flags,
            castle = MoveFlag.CASTLE in move.flags,
            captured = move.captured?.let { PieceType.fromLetter(it[0]) },
        )

        fun toCore(p: AnalysisProgress) = AnalysisUpdate(p.depth, p.lines.map { toCore(it) }, p.nps)

        /** The last update of a search; [nps] is the last speed it reported. */
        fun toCore(r: AnalysisResult, nps: Long): AnalysisUpdate {
            val terminal = when (r.terminal) {
                "checkmate" -> GameStatus.CHECKMATE
                "stalemate" -> GameStatus.STALEMATE
                else -> null
            }
            return AnalysisUpdate(r.depth, r.lines.map { toCore(it) }, nps, terminal, final = true)
        }

        fun toCore(probe: ProbeResult) = ThreatProbe(
            real = probe.real,
            threatMove = probe.threatMove?.let { toCore(it) },
            pvSan = probe.pvSan.orEmpty(),
            skippedReason = probe.skipped,
            after = false,
        )

        fun toCore(score: EngineScore): Score =
            Score(score.cp, score.mate, score.wdl?.let { Wdl(it[0], it[1], it[2]) })

        fun toCore(line: EngineLine): Line =
            Line(line.rank, toCore(line.move), toCore(line.score), line.depth, line.pvSan, line.pvUci)
    }
}
