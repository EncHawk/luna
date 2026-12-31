package app.luna.chess.data.store

import android.database.sqlite.SQLiteDatabase
import app.luna.chess.coach.pgn.ParsedGame
import app.luna.chess.core.Game
import app.luna.chess.core.GamePly
import app.luna.chess.core.GameSource
import app.luna.chess.core.GameSummary
import app.luna.chess.core.model.Side
import app.luna.chess.data.db.inTransaction
import app.luna.chess.data.db.queryRow
import app.luna.chess.data.db.queryRows
import app.luna.chess.data.db.write
import app.luna.chess.data.json.Json
import app.luna.chess.data.json.int
import app.luna.chess.data.json.intOrNull
import app.luna.chess.data.json.list
import app.luna.chess.data.json.obj
import app.luna.chess.data.json.str
import app.luna.chess.data.json.strOrNull
import java.util.UUID

/** Storage-level game library (port of server/db/repos/games.ts). */
interface GamesStore {
    fun get(id: String): Game?
    /** Newest import first; each summary carries its latest review id, if any. */
    fun list(limit: Int = 50, offset: Int = 0): List<GameSummary>
    /** Saves a parsed game, or returns the stored one with the same source and source id. */
    fun save(parsed: ParsedGame, source: GameSource, sourceId: String, side: Side? = null): Game
    /** False when there was no such game. Its reviews go with it; cards keep their position. */
    fun remove(id: String): Boolean
}

object GamesSql {
    const val GET = "SELECT game_json FROM games WHERE id=?"
    /** Phone: the desktop list plus each game's latest review id (one query instead of one per game). */
    const val LIST = "SELECT g.game_json AS game_json, " +
        "(SELECT r.id FROM reviews r WHERE r.game_id=g.id ORDER BY (r.status='done') DESC, CASE WHEN r.status='done' THEN r.depth END DESC, r.created_at DESC, r.id LIMIT 1) AS review_id " +
        "FROM games g ORDER BY g.imported_at DESC, g.id LIMIT ? OFFSET ?"
    const val FIND_BY_SOURCE = "SELECT id FROM games WHERE source=? AND source_id=?"
    const val INSERT = "INSERT INTO games VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)"
    const val DELETE = "DELETE FROM games WHERE id=?"
}

/** The `game_json` column: the desktop `Game` object (summary fields, headers, initialFen, plies). */
object GameJson {
    /** Desktop `rating`: digits only, else absent. */
    fun rating(value: String?): Int? = value?.takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }?.toIntOrNull()

    /** The stored game for a parse, as desktop `save` builds it (the PGN text lives in its own column). */
    fun fromParsed(parsed: ParsedGame, id: String, source: GameSource, side: Side?): Game = Game(
        summary = GameSummary(
            id = id, source = source, white = parsed.white, black = parsed.black, result = parsed.result,
            whiteElo = rating(parsed.headers["WhiteElo"]), blackElo = rating(parsed.headers["BlackElo"]),
            playedAt = parsed.headers["UTCDate"] ?: parsed.headers["Date"],
            plyCount = parsed.plies.size, side = side, warnings = parsed.warnings,
        ),
        initialFen = parsed.initialFen,
        plies = parsed.plies.map { GamePly(it.ply, it.uci, it.san, it.fenBefore, it.fenAfter) },
        headers = LinkedHashMap(parsed.headers),
    )

    fun encode(game: Game): String {
        val s = game.summary
        val out = LinkedHashMap<String, Any?>()
        out["initialFen"] = game.initialFen
        out["plies"] = game.plies.map { linkedMapOf("ply" to it.ply, "uci" to it.uci, "san" to it.san, "fenBefore" to it.fenBefore, "fenAfter" to it.fenAfter) }
        out["headers"] = game.headers
        out["white"] = s.white
        out["black"] = s.black
        out["result"] = s.result
        out["warnings"] = s.warnings
        out["id"] = s.id
        out["source"] = Codes.source(s.source)
        out["plyCount"] = s.plyCount
        s.side?.let { out["side"] = Codes.side(it) }
        s.whiteElo?.let { out["whiteElo"] = it }
        s.blackElo?.let { out["blackElo"] = it }
        s.playedAt?.let { out["playedAt"] = it }
        return Json.write(out)
    }

    fun decode(json: String, reviewId: String? = null): Game {
        val o = Json.parse(json).obj()
        val plies = (o["plies"] ?: emptyList<Any?>()).list().map {
            val p = it.obj()
            GamePly(p.int("ply"), p.str("uci"), p.str("san"), p.str("fenBefore"), p.str("fenAfter"))
        }
        return Game(
            summary = summary(o, reviewId),
            initialFen = o.str("initialFen"),
            plies = plies,
            headers = (o["headers"] ?: emptyMap<String, Any?>()).obj().mapValues { it.value?.toString() ?: "" },
        )
    }

    /** The list view: desktop `list` drops plies, headers and initialFen before returning. */
    fun decodeSummary(json: String, reviewId: String? = null): GameSummary = summary(Json.parse(json).obj(), reviewId)

    private fun summary(o: Map<String, Any?>, reviewId: String?) = GameSummary(
        id = o.str("id"),
        source = Codes.source(o.strOrNull("source") ?: "pgn"),
        white = o.strOrNull("white") ?: "?",
        black = o.strOrNull("black") ?: "?",
        result = o.strOrNull("result") ?: "*",
        whiteElo = o.intOrNull("whiteElo"),
        blackElo = o.intOrNull("blackElo"),
        playedAt = o.strOrNull("playedAt"),
        plyCount = o.intOrNull("plyCount") ?: (o["plies"] as? List<*>)?.size ?: 0,
        side = Codes.side(o.strOrNull("side")),
        warnings = (o["warnings"] as? List<*>)?.mapNotNull { it as? String } ?: emptyList(),
        reviewId = reviewId,
    )
}

class SqliteGamesStore(
    private val db: SQLiteDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : GamesStore {
    override fun get(id: String): Game? = db.queryRow(GamesSql.GET, arrayOf(id)) { GameJson.decode(it.string("game_json")) }

    override fun list(limit: Int, offset: Int): List<GameSummary> =
        db.queryRows(GamesSql.LIST, arrayOf(limit, offset)) {
            GameJson.decodeSummary(it.string("game_json"), it.stringOrNull("review_id"))
        }

    override fun save(parsed: ParsedGame, source: GameSource, sourceId: String, side: Side?): Game = db.inTransaction {
        val existing = db.queryRow(GamesSql.FIND_BY_SOURCE, arrayOf(Codes.source(source), sourceId)) { it.string("id") }
        if (existing != null) return@inTransaction get(existing)!!
        val game = GameJson.fromParsed(parsed, newId(), source, side)
        val s = game.summary
        db.write(
            GamesSql.INSERT, s.id, Codes.source(source), sourceId, s.white, s.black, s.result, s.whiteElo, s.blackElo,
            s.playedAt, side?.let { Codes.side(it) }, parsed.pgn, clock(), GameJson.encode(game),
        )
        game
    }

    override fun remove(id: String): Boolean = db.write(GamesSql.DELETE, id) > 0
}
