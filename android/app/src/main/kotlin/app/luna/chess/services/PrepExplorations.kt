package app.luna.chess.services

import app.luna.chess.coach.json.JsJson
import app.luna.chess.coach.prep.Exploration
import app.luna.chess.coach.prep.ExploreOptions
import app.luna.chess.coach.prep.Explored
import app.luna.chess.coach.prep.Frontier
import app.luna.chess.coach.prep.PrepInsight
import app.luna.chess.data.json.Json

/** The `snapshot_json` column of `prep_explorations`: the desktop `Exploration`. */
internal object ExplorationJson {
    fun encode(e: Exploration): String = JsJson.stringify(
        linkedMapOf(
            "id" to e.id, "chapterId" to e.chapterId, "initialFen" to e.initialFen, "options" to options(e.options),
            "frontier" to e.frontier.map { f -> linkedMapOf<String, Any?>("path" to f.path, "ply" to f.ply).apply { if (f.heuristic) put("heuristic", true) } },
            "visited" to e.visited, "results" to e.results.map(::result), "status" to e.status, "elapsedMs" to e.elapsedMs,
        ),
    )

    private fun options(o: ExploreOptions) = linkedMapOf(
        "depth" to o.depth, "multipv" to o.multipv, "movetime" to o.movetime, "nodes" to o.nodes, "maxPositions" to o.maxPositions,
        "maxPlies" to o.maxPlies, "branching" to o.branching, "totalMs" to o.totalMs, "prefetch" to o.prefetch,
    )

    private fun result(r: Explored) = linkedMapOf(
        "path" to r.path, "analysis" to JsJson.encode(r.analysis).asObject() + ("evidence" to null),
        "insights" to r.insights.map { linkedMapOf("id" to it.id, "kind" to it.kind, "fen" to it.fen, "text" to it.text, "squares" to it.squares, "source" to it.source) },
        "narration" to r.narration,
    )

    fun decode(json: String): Exploration {
        val e = Json.parse(json).asObject()
        val o = e["options"].asObject()
        fun option(key: String) = o.number(key).toInt()
        return Exploration(
            id = e["id"] as String, chapterId = e["chapterId"] as String, initialFen = e["initialFen"] as String,
            options = ExploreOptions(option("depth"), option("multipv"), option("movetime"), option("nodes"), option("maxPositions"), option("maxPlies"), option("branching"),
                option("totalMs"), option("prefetch")),
            frontier = e["frontier"].asList().map { f -> f.asObject().let { Frontier(it["path"].strings(), it.number("ply").toInt(), it["heuristic"] == true) } },
            visited = e["visited"].strings(),
            results = e["results"].asList().map { r ->
                r.asObject().let { Explored(it["path"].strings(), AnalysisJson.decode(it["analysis"]), it["insights"].asList().map(::insight), it["narration"].asList()) }
            },
            status = e["status"] as String, elapsedMs = e.number("elapsedMs").toDouble(),
        )
    }

    private fun insight(v: Any?) = v.asObject().let { PrepInsight(it["id"] as String, it["kind"] as String, it["fen"] as String, it["text"] as String, it["squares"].strings(), it["source"] as String) }
}
