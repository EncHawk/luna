package app.luna.chess.engine.analysis

import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.Position
import app.luna.chess.engine.uci.EnginePool
import app.luna.chess.engine.uci.Go
import app.luna.chess.engine.uci.InfoRecord
import app.luna.chess.engine.uci.engineError
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow

/** Multi-PV analysis of positions, wherever Stockfish runs: [Analyzer] on this phone, or the app's cloud. */
interface PositionAnalyzer {
    /** An exact search gives the same answer every time: one thread and a clean hash. Evidence needs that. */
    val repeatable: Boolean

    suspend fun analyze(fen: String, opts: AnalyzeOptions = AnalyzeOptions(), onProgress: ((AnalysisProgress) -> Unit)? = null): AnalysisResult

    /** One result per position, in order: a whole game for a review. */
    fun analyzeAll(fens: List<String>, opts: AnalyzeOptions): Flow<AnalysisResult> = flow { fens.forEach { emit(analyze(it, opts)) } }

    /**
     * Progress at most every 100 ms (10 Hz) for each complete depth, then one [AnalysisEvent.Done]. Cancelling
     * the collector cancels the search (the engine gets `stop` and drains before the flow finishes).
     */
    fun analyzeStream(fen: String, opts: AnalyzeOptions = AnalyzeOptions()): Flow<AnalysisEvent> = channelFlow {
        val queue = Channel<AnalysisProgress>(Channel.UNLIMITED)
        val work = async {
            try {
                analyze(fen, opts) { queue.trySend(it) }
            } finally {
                queue.close()
            }
        }
        var last = Long.MIN_VALUE / 2
        for (progress in queue) {
            val wait = 100 - (System.nanoTime() / 1_000_000 - last)
            if (wait > 0) delay(wait)
            last = System.nanoTime() / 1_000_000
            send(AnalysisEvent.Progress(progress))
        }
        send(AnalysisEvent.Done(work.await()))
    }
}

/** Turns Stockfish's info lines for one position into lines with SAN and scores from White's side. */
class SearchTrace(private val pos: Position, private val multipv: Int) {
    private val legal = pos.legalMoves()
    private val expected = minOf(multipv, legal.size)
    private val latest = HashMap<Int, InfoRecord>()
    private val depths = HashMap<Int, HashMap<Int, InfoRecord>>()
    private val emitted = HashSet<Int>()

    /** The answer for a finished game, which needs no engine; null while there are legal moves. */
    fun terminal(engine: String?): AnalysisResult? {
        val status = pos.status()
        if (!status.checkmate && !status.stalemate) return null
        val winner = if (status.checkmate) (if (pos.turn == Color.WHITE) "b" else "w") else null
        return AnalysisResult(
            pos.fen(), 0, multipv, engine ?: "unavailable",
            terminal = if (status.checkmate) "checkmate" else "stalemate",
            winner = winner,
            score = Score(
                cp = if (status.stalemate) 0 else null,
                mate = if (status.checkmate) 0 else null,
                winPct = when (winner) { "w" -> 100.0; "b" -> 0.0; else -> 50.0 },
            ),
            lines = emptyList(),
        )
    }

    /** Takes one info line; [onProgress] hears about each completed depth (from depth 6). */
    fun accept(info: InfoRecord, onProgress: ((AnalysisProgress) -> Unit)?) {
        if (info.bound != null || info.multipv > expected) return
        val previous = latest[info.multipv]
        if (previous == null || info.depth >= previous.depth) latest[info.multipv] = info
        val records = depths.getOrPut(info.depth) { HashMap() }
        records[info.multipv] = info
        if (info.depth >= 6 && records.size == expected && emitted.add(info.depth)) {
            onProgress?.invoke(AnalysisProgress(info.depth, ordered(records), info.nps ?: 0, info.timeMs ?: 0))
        }
    }

    fun result(engine: String): AnalysisResult {
        if (latest.size != expected) throw engineError("engine_crashed", "Engine finished without all requested PV lines")
        val lines = ordered(latest)
        return AnalysisResult(pos.fen(), lines.minOf { it.depth }, multipv, engine, null, null, lines[0].score, lines)
    }

    private fun ordered(records: Map<Int, InfoRecord>): List<Line> = records.values.sortedBy { it.multipv }.map(::line)

    private fun line(info: InfoRecord): Line {
        val firstMove = legal.firstOrNull { it.uci == info.pv[0] }
            ?: throw engineError("engine_crashed", "Engine returned an illegal first PV move")
        var current = pos
        val pvSan = ArrayList<String>(info.pv.size)
        for (uci in info.pv) {
            val move = current.legalMoves().firstOrNull { it.uci == uci }
                ?: throw engineError("engine_crashed", "Engine returned an illegal PV continuation")
            pvSan += move.san
            current = current.play(uci)
        }
        val stm = Score(info.score.cp, info.score.mate, WinProb.winPct(info.score, info.wdl), info.wdl)
        return Line(info.multipv, firstMove, WinProb.forSide(stm, pos.turn), info.depth, info.pv.toList(), pvSan)
    }
}

/**
 * Port of server/engine/analyze.ts: validated multi-PV analysis with SAN PVs, White-POV scores, terminal
 * positions answered without the engine, progress per complete depth (from depth 6) and a cache keyed by
 * engine identity. Cancellation of the caller replaces the desktop AbortSignal.
 */
class Analyzer(
    val pool: EnginePool,
    private val cache: AnalysisCache? = null,
    private val defaultDepth: Int = 18,
    private val defaultMultipv: Int = 3,
) : PositionAnalyzer {
    override val repeatable: Boolean get() = pool.engines.all { it.options.threads == 1 }

    override suspend fun analyze(fen: String, opts: AnalyzeOptions, onProgress: ((AnalysisProgress) -> Unit)?): AnalysisResult {
        val depth = opts.depth ?: defaultDepth
        val multipv = opts.multipv ?: defaultMultipv
        if (depth !in 1..30 || multipv !in 1..5 || (opts.movetime != null && opts.movetime !in 1..30_000)) {
            throw engineError("bad_request", "Invalid analysis options")
        }
        val pos = Position.fromStrictFen(fen)
        val canonical = pos.fen()
        val trace = SearchTrace(pos, multipv)
        trace.terminal(pool.name)?.let { return it }
        // Engine options and the result format are part of the cache namespace, not just the engine name.
        val first = pool.engines.first().options
        val identity = if (opts.exact) {
            JsJson.array(pool.name, first.threads, first.hashMb, "analysis-v1", "exact", depth, multipv)
        } else {
            JsJson.array(pool.name, first.threads, first.hashMb, "analysis-v1")
        }
        // The live board searches with the hash left by the previous move, so its results depend on what was looked at
        // before: they get their own namespace, and repeatable work (reviews, evidence) never reads them.
        val live = opts.live && !opts.exact
        val liveIdentity = JsJson.array(identity, "live")
        if (opts.movetime == null) {
            (cache?.get(canonical, identity, depth, multipv) ?: if (live) cache?.get(canonical, liveIdentity, depth, multipv) else null)?.let { return it }
        }

        val result = pool.run(opts.priority) { engine ->
            engine.search(
                canonical,
                Go(
                    depth = if (opts.movetime == null) depth else null,
                    movetime = opts.movetime,
                    multipv = multipv,
                    // Other depth searches start with a clean hash, independent of the slot's previous task.
                    fresh = if (live) false else if (opts.movetime == null) true else opts.fresh ?: true,
                ),
            ) { trace.accept(it, onProgress) }
            trace.result(engine.name!!)
        }
        if (opts.movetime == null && result.depth >= depth) cache?.put(if (live) liveIdentity else identity, result)
        return result
    }
}
