package app.luna.chess.services

import app.luna.chess.coach.analysis.AnalysisResult
import app.luna.chess.coach.analysis.Line
import app.luna.chess.coach.analysis.ProbeResult
import app.luna.chess.coach.analysis.Score
import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.Move
import app.luna.chess.coach.json.JsJson
import app.luna.chess.core.ThreatProbe
import app.luna.chess.core.model.Side
import app.luna.chess.core.model.Squares
import app.luna.chess.data.json.Json
import app.luna.chess.engine.StockfishEngineAnalysis
import app.luna.chess.engine.coach.CoachAdapter
import app.luna.chess.core.model.Line as CoreLine
import app.luna.chess.core.model.Move as CoreMove
import app.luna.chess.core.model.Score as CoreScore
import app.luna.chess.engine.analysis.AnalysisResult as EngineResult
import app.luna.chess.engine.analysis.Line as EngineLine
import app.luna.chess.engine.analysis.Score as EngineScore

internal fun Color.side() = if (this == Color.WHITE) Side.WHITE else Side.BLACK
internal fun Side.color() = if (this == Side.WHITE) Color.WHITE else Color.BLACK

internal fun Move.core(): CoreMove = StockfishEngineAnalysis.toCore(this)
internal fun Score.core(): CoreScore = StockfishEngineAnalysis.toCore(EngineScore(cp, mate, winPct, wdl))
internal fun Line.core(): CoreLine = CoreLine(rank, move.core(), score.core(), depth, pvSan, pvUci)

/** White's score after a move; a finished game counts as decided for the winner. */
internal fun AnalysisResult.coreScore(): CoreScore {
    val s = checkNotNull(score) { "No score" }
    return if (terminal == "checkmate") CoreScore(null, 0, wonBy = winner?.side()) else s.core()
}

internal fun ProbeResult.core(): ThreatProbe =
    ThreatProbe(real = real, threatMove = threatMove?.core(), pvSan = pvSan.orEmpty(), skippedReason = skipped, after = kind == ProbeResult.AFTER)

internal fun squareIndex(name: String): Int = checkNotNull(Squares.parse(name)) { "Bad square $name" }

/** Desktop `AnalysisResult` JSON, as stored in `analysis_cache` and `review_plies`. */
internal object AnalysisJson {
    fun encode(r: AnalysisResult): String = JsJson.stringify(r)

    fun decode(text: String): AnalysisResult = decode(Json.parse(text))

    fun decode(value: Any?): AnalysisResult {
        val o = value.asObject()
        return AnalysisResult(
            fen = o["fen"] as String, depth = o.number("depth").toInt(), multipv = o.number("multipv").toInt(), engine = o["engine"] as String,
            terminal = o["terminal"] as String?, winner = (o["winner"] as String?)?.let(Color::of), score = o["score"]?.let(::score),
            lines = o["lines"].asList().map(::line),
        )
    }

    private fun line(value: Any?): Line = value.asObject().let {
        Line(it.number("rank").toInt(), move(it["move"]), score(it["score"]), it.number("depth").toInt(), it["pvUci"].strings(), it["pvSan"].strings())
    }

    private fun score(value: Any?): Score = value.asObject().let {
        Score((it["cp"] as Number?)?.toInt(), (it["mate"] as Number?)?.toInt(), it.number("winPct").toDouble(), it["wdl"]?.asList()?.map { n -> (n as Number).toInt() })
    }

    fun move(value: Any?): Move = value.asObject().let {
        Move(it["uci"] as String, it["san"] as String, it["from"] as String, it["to"] as String, it["flags"].strings(), it["captured"] as String?, it["promotion"] as String?)
    }

    fun toEngine(r: AnalysisResult): EngineResult = EngineResult(r.fen, r.depth, r.multipv, r.engine, r.terminal, r.winner?.code, r.score?.engine(),
        r.lines.map { EngineLine(it.rank, it.move, it.score.engine(), it.depth, it.pvUci, it.pvSan) })

    fun fromEngine(r: EngineResult): AnalysisResult = CoachAdapter.result(r)

    private fun Score.engine() = EngineScore(cp, mate, winPct, wdl)
}

@Suppress("UNCHECKED_CAST")
internal fun Any?.asObject(): Map<String, Any?> = this as? Map<String, Any?> ?: throw IllegalArgumentException("Expected an object")
internal fun Any?.asList(): List<Any?> = this as? List<Any?> ?: throw IllegalArgumentException("Expected a list")
internal fun Any?.strings(): List<String> = asList().map { it as String }
internal fun Map<String, Any?>.number(key: String): Number = this[key] as? Number ?: throw IllegalArgumentException("Expected number '$key'")
