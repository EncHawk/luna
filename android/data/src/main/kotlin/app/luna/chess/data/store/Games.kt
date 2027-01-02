package app.luna.chess.data.store

import android.database.sqlite.SQLiteDatabase
import app.luna.chess.coach.pgn.ParsedGame
import app.luna.chess.core.Game
import app.luna.chess.core.GamePly
import app.luna.chess.core.GameSource
import app.luna.chess.core.GameSummary
import app.luna.chess.core.ReviewStatus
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
    /** Newest first, of one [source] or of all; each summary carries its best review, if any: a finished one before the others. */
    fun list(limit: Int = 50, offset: Int = 0, source: GameSource? = null): List<GameSummary>
    /** Saves a parsed game, or returns the stored one with the same source and source id. */
    fun save(parsed: ParsedGame, source: GameSource, sourceId: String, side: Side? = null): Game
    /** A game played on this phone; see [app.luna.chess.core.ReviewRepository.savePlayed]. */
    fun savePlayed(id: String?, parsed: ParsedGame, side: Side): Game
    /** False when there was no such game. Its reviews go with it; cards keep their position. */
    fun remove(id: String): Boolean
}

object GamesSql {
    const val GET = "SELECT game_json FROM games WHERE id=?"
    /** Phone: the desktop list plus each game's best review (one query instead of one per game). */
    const val LIST = "SELECT g.game_json AS game_json, b.id AS review_id, b.status AS review_status FROM games g " +
        "LEFT JOIN reviews b ON b.id=(SELECT r.id FROM reviews r WHERE r.game_id=g.id ORDER BY (r.status='done') DESC, CASE WHEN r.status='done' THEN r.depth END DESC, r.created_at DESC, r.id LIMIT 1) " +
        "WHERE (?='' OR g.source=?) ORDER BY g.imported_at DESC, g.id LIMIT ? OFFSET ?"
    const val FIND_BY_SOURCE = "SELECT id FROM games WHERE source=? AND source_id=?"
    const val INSERT = "INSERT INTO games VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)"
    const val UPDATE = "UPDATE games SET result=?, pgn=?, game_json=? WHERE id=?"
    const val REVIEWED = "SELECT id FROM reviews WHERE game_id=? LIMIT 1"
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
    fun decodeSummary(json: String, reviewId: String? = null, reviewStatus: ReviewStatus? = null): GameSummary =
        summary(Json.parse(json).obj(), reviewId).copy(reviewStatus = reviewStatus)

    /** Until 0.9.1 a game from the Play tab was stored only for its review, like a pasted one. */
    private val PLAYED = setOf("Knightly Play", "Luna Play")
    private fun event(o: Map<String, Any?>) = (o["headers"] as? Map<*, *>)?.get("Event")

    private fun summary(o: Map<String, Any?>, reviewId: String?) = GameSummary(
        id = o.str("id"),
        source = Codes.source(o.strOrNull("source") ?: "pgn").let { if (it == GameSource.PGN && event(o) in PLAYED) GameSource.LOCAL else it },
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

    override fun list(limit: Int, offset: Int, source: GameSource?): List<GameSummary> {
        val code = source?.let(Codes::source).orEmpty()
        return db.queryRows(GamesSql.LIST, arrayOf(code, code, limit, offset)) {
            GameJson.decodeSummary(it.string("game_json"), it.stringOrNull("review_id"), it.stringOrNull("review_status")?.let<String, ReviewStatus> { s -> Codes.status(s) })
        }
    }

    override fun save(parsed: ParsedGame, source: GameSource, sourceId: String, side: Side?): Game = db.inTransaction {
        val existing = db.queryRow(GamesSql.FIND_BY_SOURCE, arrayOf(Codes.source(source), sourceId)) { it.string("id") }
        if (existing != null) return@inTransaction get(existing)!!
        insert(GameJson.fromParsed(parsed, newId(), source, side), parsed, sourceId)
    }

    override fun savePlayed(id: String?, parsed: ParsedGame, side: Side): Game = db.inTransaction {
        val old = id?.let(::get)
        val same = old != null && old.plies.map { it.uci } == parsed.plies.map { it.uci }
        // A review belongs to the moves it was made of, so other moves are another game then.
        if (old == null || !same && db.queryRow(GamesSql.REVIEWED, arrayOf(old.summary.id)) { it.string("id") } != null) {
            val new = newId()
            return@inTransaction insert(GameJson.fromParsed(parsed, new, GameSource.LOCAL, side), parsed, new)
        }
        val game = GameJson.fromParsed(parsed, old.summary.id, GameSource.LOCAL, side)
        db.write(GamesSql.UPDATE, game.summary.result, parsed.pgn, GameJson.encode(game), game.summary.id)
        game
    }

    private fun insert(game: Game, parsed: ParsedGame, sourceId: String): Game {
        val s = game.summary
        db.write(
            GamesSql.INSERT, s.id, Codes.source(s.source), sourceId, s.white, s.black, s.result, s.whiteElo, s.blackElo,
            s.playedAt, s.side?.let { Codes.side(it) }, parsed.pgn, clock(), GameJson.encode(game),
        )
        return game
    }

    override fun remove(id: String): Boolean = db.write(GamesSql.DELETE, id) > 0
}
