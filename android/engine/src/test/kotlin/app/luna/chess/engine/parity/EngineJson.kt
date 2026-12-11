package app.luna.chess.engine.parity

import app.luna.chess.coach.LunaError
import app.luna.chess.coach.chess.Move
import app.luna.chess.engine.analysis.AnalysisProgress
import app.luna.chess.engine.analysis.AnalysisResult
import app.luna.chess.engine.analysis.Line
import app.luna.chess.engine.analysis.ProbeResult
import app.luna.chess.engine.analysis.Score
import app.luna.chess.engine.uci.BestMoveRecord
import app.luna.chess.engine.uci.IdLine
import app.luna.chess.engine.uci.InfoRecord

/**
 * Engine records as the desktop serializes them (JSON.stringify of shared/types.ts objects): optional fields
 * are absent when unset, while `cp`/`mate` on analysis scores and `terminal`/`winner` are explicit nulls.
 */
object EngineJson {
    private fun MutableMap<String, Any?>.opt(key: String, value: Any?) {
        if (value != null) put(key, value)
    }

    fun info(r: InfoRecord): Map<String, Any?> = buildMap {
        put("multipv", r.multipv)
        put("depth", r.depth)
        opt("seldepth", r.seldepth)
        put("score", if (r.score.cp != null) mapOf("cp" to r.score.cp) else mapOf("mate" to r.score.mate))
        opt("bound", r.bound)
        opt("wdl", r.wdl)
        opt("nodes", r.nodes)
        opt("nps", r.nps)
        opt("timeMs", r.timeMs)
        put("pv", r.pv)
    }

    fun bestMove(r: BestMoveRecord): Map<String, Any?> = buildMap {
        put("bestmove", r.bestmove)
        opt("ponder", r.ponder)
    }

    fun id(r: IdLine): Map<String, Any?> = mapOf("field" to r.field, "value" to r.value)

    fun move(m: Move): Map<String, Any?> = buildMap {
        put("uci", m.uci)
        put("san", m.san)
        put("from", m.from)
        put("to", m.to)
        put("flags", m.flags)
        opt("captured", m.captured)
        opt("promotion", m.promotion)
    }

    fun score(s: Score): Map<String, Any?> = buildMap {
        put("cp", s.cp)
        put("mate", s.mate)
        put("winPct", s.winPct)
        opt("wdl", s.wdl)
    }

    fun line(l: Line): Map<String, Any?> = mapOf(
        "rank" to l.rank, "move" to move(l.move), "score" to score(l.score), "depth" to l.depth,
        "pvUci" to l.pvUci, "pvSan" to l.pvSan,
    )

    /** `evidence` is a desktop-only field (coach facts attached later); it is null in every fixture result. */
    fun result(r: AnalysisResult): Map<String, Any?> = mapOf(
        "fen" to r.fen, "depth" to r.depth, "multipv" to r.multipv, "engine" to r.engine, "terminal" to r.terminal,
        "winner" to r.winner, "score" to r.score?.let(::score), "lines" to r.lines.map(::line), "evidence" to null,
    )

    fun progress(p: AnalysisProgress): Map<String, Any?> =
        mapOf("depth" to p.depth, "lines" to p.lines.map(::line), "nps" to p.nps, "elapsedMs" to p.elapsedMs)

    fun probe(p: ProbeResult): Map<String, Any?> = buildMap {
        put("kind", p.kind)
        opt("skipped", p.skipped)
        opt("fen", p.fen)
        opt("threatMove", p.threatMove?.let(::move))
        opt("pvUci", p.pvUci)
        opt("pvSan", p.pvSan)
        opt("swingPct", p.swingPct)
        put("real", p.real)
    }

    /** Errors compare by code and message (the desktop `name` and empty `details` have no Android counterpart). */
    fun error(e: LunaError): Map<String, Any?> = mapOf("code" to e.code, "message" to e.message)

    fun errorOf(fixture: Any?): Map<String, Any?> = Fixtures.obj(fixture).let { mapOf("code" to it["code"], "message" to it["message"]) }

    // Fixture JSON (numbers parse as Double) back into engine records, for baselines and cache rows.

    private fun int(v: Any?): Int = (v as Number).toInt()
    private fun ints(v: Any?): List<Int>? = (v as List<*>?)?.map { int(it) }

    @Suppress("UNCHECKED_CAST")
    private fun strings(v: Any?): List<String> = v as List<String>

    fun parseMove(v: Any?): Move = Fixtures.obj(v).let {
        Move(
            uci = it["uci"] as String, san = it["san"] as String, from = it["from"] as String, to = it["to"] as String,
            flags = strings(it["flags"]), captured = it["captured"] as String?, promotion = it["promotion"] as String?,
        )
    }

    fun parseScore(v: Any?): Score = Fixtures.obj(v).let {
        Score(cp = it["cp"]?.let(::int), mate = it["mate"]?.let(::int), winPct = (it["winPct"] as Number).toDouble(), wdl = ints(it["wdl"]))
    }

    fun parseLine(v: Any?): Line = Fixtures.obj(v).let {
        Line(int(it["rank"]), parseMove(it["move"]), parseScore(it["score"]), int(it["depth"]), strings(it["pvUci"]), strings(it["pvSan"]))
    }

    fun parseResult(v: Any?): AnalysisResult = Fixtures.obj(v).let {
        AnalysisResult(
            fen = it["fen"] as String, depth = int(it["depth"]), multipv = int(it["multipv"]), engine = it["engine"] as String,
            terminal = it["terminal"] as String?, winner = it["winner"] as String?, score = it["score"]?.let(::parseScore),
            lines = Fixtures.list(it["lines"]).map(::parseLine),
        )
    }
}
