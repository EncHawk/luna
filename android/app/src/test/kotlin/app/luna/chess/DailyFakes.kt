package app.luna.chess

import app.luna.chess.coach.LunaError
import app.luna.chess.coach.analysis.AnalysisResult
import app.luna.chess.coach.analysis.Line
import app.luna.chess.coach.analysis.ProbeResult
import app.luna.chess.coach.analysis.Score
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.facts.EvidencePacket
import app.luna.chess.coach.pgn.Pgn
import app.luna.chess.data.json.Json
import app.luna.chess.services.Searches
import app.luna.chess.services.SiteException
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.Collections

/** Searches with written-down results: White's win percentage per position, and the good moves where it matters. */
class ScriptedSearches : Searches {
    private val white = HashMap<String, Double>()
    private val moves = HashMap<String, List<Pair<String, Double>>>()
    val searched: MutableList<String> = Collections.synchronizedList(ArrayList())
    @Volatile var down = false
    /** Plies in every line; Stockfish gives about 12 at depth 12. */
    var pvPlies = 1
    @Volatile var breaksOn: String? = null
    /** Runs before every search; suspend in it to hold the analysis at a point. */
    @Volatile var gate: suspend (Int) -> Unit = {}

    private fun key(fen: String) = fen.split(" ").take(4).joinToString(" ")

    /** [after] maps a ply to White's win percentage from there on. */
    fun game(pgn: String, after: Map<Int, Double> = emptyMap()) {
        var now = 50.0
        for (p in Pgn.parsePgnText(pgn).single().plies) {
            white.putIfAbsent(key(p.fenBefore), now)
            now = after[p.ply] ?: now
            white.putIfAbsent(key(p.fenAfter), now)
        }
    }

    /** The engine's lines before [ply]: (move, White's win percentage), best first. */
    fun best(pgn: String, ply: Int, vararg lines: Pair<String, Double>) { moves[key(Pgn.parsePgnText(pgn).single().plies[ply - 1].fenBefore)] = lines.toList() }

    override suspend fun review(fen: String, depth: Int, multipv: Int): AnalysisResult {
        gate(searched.size)
        if (down) throw LunaError("engine_unavailable", "no engine")
        if (breaksOn != null && key(fen) == breaksOn) throw LunaError("engine_crashed", "bad position")
        searched += "$depth/$multipv ${key(fen)}"
        val p = Position.fromStrictFen(fen)
        val win = white[key(fen)] ?: 50.0
        val legal = p.legalMoves()
        val lines = (moves[key(fen)] ?: legal.map { it.uci to win }).take(multipv).mapIndexed { i, (uci, w) ->
            val m = legal.first { it.uci == uci }
            val pv = arrayListOf(m)
            var at = p.play(uci)
            while (pv.size < pvPlies) { val next = at.legalMoves().firstOrNull() ?: break; pv += next; at = at.play(next.uci) }
            Line(i + 1, m, Score(0, null, w, listOf(411, 520, 69).takeIf { pvPlies > 1 }), depth, pv.map { it.uci }, pv.map { it.san })
        }
        return AnalysisResult(fen, depth, multipv, "script", null, null, Score(0, null, win), lines)
    }

    override suspend fun analyze(fen: String, depth: Int, multipv: Int) = review(fen, depth, multipv)
    override suspend fun threatBefore(fen: String, analysis: AnalysisResult) = ProbeResult("before", skipped = "in_check", real = false)
    override suspend fun evidence(fen: String, depth: Int, multipv: Int): EvidencePacket = error("not used")
}

/** Both sites' public game lists, answering as their documentation says. */
class FakeSites {
    class G(val id: String, val at: Long, val white: String, val black: String, val moves: String, val variant: String = "standard", val endedAt: Long = at, val speed: String = "blitz")

    val lichess = ArrayList<G>()
    val chessCom = ArrayList<G>()
    /** Lower-case name to the site's spelling. */
    val accounts = HashMap<String, String>()
    val urls: MutableList<String> = Collections.synchronizedList(ArrayList())
    @Volatile var fail: ((String) -> Throwable?) = { null }

    private fun pgn(g: G) = "[White \"${g.white}\"]\n[Black \"${g.black}\"]\n" + (if (g.variant == "standard" || g.variant == "chess") "" else "[Variant \"${g.variant}\"]\n") + "\n${g.moves}\n"
    private fun plays(g: G, name: String) = g.white.equals(name, true) || g.black.equals(name, true)

    fun fetch(url: String, accept: String): String {
        urls += url
        fail(url)?.let { throw it }
        val path = url.substringBefore('?')
        val query = url.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.associate { it.substringBefore('=') to it.substringAfter('=') }
        return when {
            path.startsWith("https://lichess.org/api/games/user/") -> {
                val name = path.substringAfterLast('/')
                if (accept != "application/x-ndjson") return lichess.filter { plays(it, name) }.joinToString("\n") { "[Site \"https://lichess.org/${it.id}\"]\n" + pgn(it) }
                lichess.filter { plays(it, name) && it.at >= (query["since"]?.toLong() ?: 0) && it.at <= (query["until"]?.toLong() ?: Long.MAX_VALUE) && it.speed in query.getValue("perfType").split(',') }
                    .sortedByDescending { it.at }.take(query.getValue("max").toInt()).joinToString("") { g ->
                        fun user(n: String) = mapOf("user" to mapOf("name" to n, "id" to n.lowercase()))
                        Json.write(mapOf("id" to g.id, "variant" to g.variant, "createdAt" to g.at, "lastMoveAt" to g.endedAt,
                            "players" to mapOf("white" to user(g.white), "black" to user(g.black)), "pgn" to pgn(g))) + "\n"
                    }
            }
            path.startsWith("https://lichess.org/api/user/") -> account(path) { mapOf("id" to it.lowercase(), "username" to it) }
            path.endsWith("/games/archives") -> {
                val name = path.split('/')[5]
                val months = chessCom.filter { plays(it, name) }.map { month(it.at) }.distinct().sorted()
                Json.write(mapOf("archives" to months.map { "https://api.chess.com/pub/player/$name/games/${it.year}/${"%02d".format(it.monthValue)}" }))
            }
            "/games/" in path -> {
                val parts = path.split('/')
                val wanted = YearMonth.of(parts[7].toInt(), parts[8].toInt())
                Json.write(mapOf("games" to chessCom.filter { plays(it, parts[5]) && month(it.at) == wanted }.sortedBy { it.at }.map { g ->
                    mapOf("url" to g.id, "pgn" to pgn(g), "end_time" to g.at / 1000, "rules" to (if (g.variant == "standard") "chess" else g.variant),
                        "white" to mapOf("username" to g.white), "black" to mapOf("username" to g.black))
                }))
            }
            path.startsWith("https://api.chess.com/pub/player/") -> account(path) { mapOf("username" to it.lowercase(), "url" to "https://www.chess.com/member/$it", "status" to "basic") }
            else -> error("unexpected $url")
        }
    }

    private fun month(at: Long) = YearMonth.from(Instant.ofEpochMilli(at).atOffset(ZoneOffset.UTC))
    private fun account(path: String, body: (String) -> Map<String, Any?>): String =
        accounts[path.substringAfterLast('/').lowercase()]?.let { Json.write(body(it)) } ?: throw SiteException(404, "No public games found for that name")
}
