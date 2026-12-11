package app.luna.chess.coach.parity

import app.luna.chess.coach.analysis.AnalysisResult
import app.luna.chess.coach.analysis.Line
import app.luna.chess.coach.analysis.ProbeResult
import app.luna.chess.coach.analysis.Probes
import app.luna.chess.coach.analysis.Score
import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.Move
import app.luna.chess.coach.facts.CoachException
import app.luna.chess.coach.json.JsJson

/** Reads the desktop's recorded engine data into the plain :coach analysis types (what an engine adapter will build). */
object AnalysisShapes {
    private fun int(v: Any?): Int? = (v as Number?)?.toInt()
    private fun strings(v: Any?): List<String> = Fixtures.list(v).map { it as String }

    fun move(v: Any?): Move {
        val o = Fixtures.obj(v)
        return Move(o["uci"] as String, o["san"] as String, o["from"] as String, o["to"] as String, strings(o["flags"]),
            o["captured"] as String?, o["promotion"] as String?)
    }

    fun score(v: Any?): Score {
        val o = Fixtures.obj(v)
        return Score(int(o["cp"]), int(o["mate"]), (o["winPct"] as Number).toDouble(), o["wdl"]?.let { w -> Fixtures.list(w).map { (it as Number).toInt() } })
    }

    fun line(v: Any?): Line {
        val o = Fixtures.obj(v)
        return Line(int(o["rank"])!!, move(o["move"]), score(o["score"]), int(o["depth"])!!, strings(o["pvUci"]), strings(o["pvSan"]))
    }

    fun analysis(v: Any?): AnalysisResult? {
        if (v == null) return null
        val o = Fixtures.obj(v)
        return AnalysisResult(o["fen"] as String, int(o["depth"])!!, int(o["multipv"])!!, o["engine"] as String, o["terminal"] as String?,
            (o["winner"] as String?)?.let(Color::of), o["score"]?.let(::score), Fixtures.list(o["lines"]).map(::line))
    }

    fun probe(v: Any?): ProbeResult {
        val o = Fixtures.obj(v)
        return ProbeResult(
            kind = o["kind"] as String, skipped = o["skipped"] as String?, fen = o["fen"] as String?, threatMove = o["threatMove"]?.let(::move),
            pvUci = o["pvUci"]?.let(::strings), pvSan = o["pvSan"]?.let(::strings), swingPct = (o["swingPct"] as Number?)?.toDouble(),
            real = o["real"] as Boolean,
        )
    }

    fun probes(v: Any?): Probes? = v?.let { Fixtures.obj(it) }?.let { Probes(probe(it["threatBefore"]), probe(it["threatAfter"])) }

    /** The desktop JSON shape of any :coach value. */
    fun json(value: Any?): Any? = JsJson.encode(value)

    /** `{result}` or `{error: {name: "Error", message}}` for the desktop's plain `Error`s. */
    fun attempt(block: () -> Any?): Map<String, Any?> = try {
        mapOf("result" to json(block()))
    } catch (e: CoachException) {
        mapOf("error" to mapOf("name" to "Error", "message" to e.message))
    }
}
