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
) {
    suspend fun analyze(fen: String, opts: AnalyzeOptions = AnalyzeOptions(), onProgress: ((AnalysisProgress) -> Unit)? = null): AnalysisResult {
        val depth = opts.depth ?: defaultDepth
        val multipv = opts.multipv ?: defaultMultipv
        if (depth !in 1..30 || multipv !in 1..5 || (opts.movetime != null && opts.movetime !in 1..30_000)) {
            throw engineError("bad_request", "Invalid analysis options")
        }
        val pos = Position.fromStrictFen(fen)
        val canonical = pos.fen()
        val status = pos.status()
        val base = AnalysisResult(canonical, 0, multipv, pool.name ?: "unavailable", null, null, null, emptyList())
        if (status.checkmate || status.stalemate) {
            val winner = if (status.checkmate) (if (pos.turn == Color.WHITE) "b" else "w") else null
            return base.copy(
                terminal = if (status.checkmate) "checkmate" else "stalemate",
                winner = winner,
                score = Score(
                    cp = if (status.stalemate) 0 else null,
                    mate = if (status.checkmate) 0 else null,
                    winPct = when (winner) { "w" -> 100.0; "b" -> 0.0; else -> 50.0 },
                ),
            )
        }
        // Engine options and the result format are part of the cache namespace, not just the engine name.
        val first = pool.engines.first().options
        val identity = if (opts.exact) {
            JsJson.array(pool.name, first.threads, first.hashMb, "analysis-v1", "exact", depth, multipv)
        } else {
            JsJson.array(pool.name, first.threads, first.hashMb, "analysis-v1")
        }
        if (opts.movetime == null) cache?.get(canonical, identity, depth, multipv)?.let { return it }

        val legal = pos.legalMoves()
        val expected = minOf(multipv, legal.size)
        val latest = HashMap<Int, InfoRecord>()
        val depths = HashMap<Int, HashMap<Int, InfoRecord>>()
        val emitted = HashSet<Int>()

        fun line(info: InfoRecord): Line {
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
        fun ordered(records: Map<Int, InfoRecord>): List<Line> = records.values.sortedBy { it.multipv }.map(::line)

        val result = pool.run(opts.priority) { engine ->
            engine.search(
                canonical,
                Go(
                    depth = if (opts.movetime == null) depth else null,
                    movetime = opts.movetime,
                    multipv = multipv,
                    // Depth searches start with a clean hash, independent of the slot's previous task.
                    fresh = if (opts.movetime == null) true else opts.fresh ?: true,
                ),
            ) { info ->
                if (info.bound != null || info.multipv > expected) return@search
                val previous = latest[info.multipv]
                if (previous == null || info.depth >= previous.depth) latest[info.multipv] = info
                val records = depths.getOrPut(info.depth) { HashMap() }
                records[info.multipv] = info
                if (info.depth >= 6 && records.size == expected && emitted.add(info.depth)) {
                    onProgress?.invoke(AnalysisProgress(info.depth, ordered(records), info.nps ?: 0, info.timeMs ?: 0))
                }
            }
            if (latest.size != expected) throw engineError("engine_crashed", "Engine finished without all requested PV lines")
            val lines = ordered(latest)
            base.copy(engine = engine.name!!, depth = lines.minOf { it.depth }, lines = lines, score = lines[0].score)
        }
        if (opts.movetime == null && result.depth >= depth) cache?.put(identity, result)
        return result
    }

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
