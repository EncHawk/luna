package app.luna.chess.data.store

import android.database.sqlite.SQLiteDatabase
import app.luna.chess.coach.analysis.Score
import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.json.JsJson
import app.luna.chess.coach.prep.Chapter
import app.luna.chess.coach.prep.Observation
import app.luna.chess.coach.prep.PrepNode
import app.luna.chess.coach.prep.PrepShape
import app.luna.chess.core.PrepConflictException
import app.luna.chess.core.model.Side
import app.luna.chess.data.db.Row
import app.luna.chess.data.db.inTransaction
import app.luna.chess.data.db.queryRow
import app.luna.chess.data.db.queryRows
import app.luna.chess.data.db.write
import app.luna.chess.data.json.Json
import app.luna.chess.data.json.list
import app.luna.chess.data.json.obj
import app.luna.chess.data.json.str
import app.luna.chess.data.json.strOrNull
import java.util.UUID

data class StoredStudy(val id: String, val title: String)

/** A stored game as the opening scan needs it. */
data class GameSide(val id: String, val side: Side?)

/** A remembered position ([key] is its FEN without counters) and how many of its moves Stockfish called a mistake. */
data class RememberedPosition(val key: String, val mistakes: Int)

/** The opening studio's tables (ports of server/db/repos/studies.ts and prep-memory.ts). */
interface PrepStore {
    fun studies(): List<StoredStudy>
    /** Every chapter, study by study. Unchanged chapters are the same objects as last time. */
    fun chapters(): List<Chapter>
    fun chapter(id: String): Chapter?
    fun createStudy(title: String, id: String = UUID.randomUUID().toString()): String
    fun renameStudy(id: String, title: String)
    /** The study's chapters and explorations go with it; what was remembered stays. */
    fun deleteStudy(id: String)
    /** Adds a chapter at the end of its study; a blank id gets a new one. */
    fun add(chapter: Chapter): Chapter
    /** Saves over the revision [chapter] carries and returns the next one; throws [PrepConflictException] when that is no longer the stored one. */
    fun save(chapter: Chapter): Chapter
    fun deleteChapter(id: String)

    /** The chapter's last explorations, newest first, as desktop JSON. */
    fun explorations(chapterId: String): List<String>
    fun saveExploration(id: String, chapterId: String, json: String)

    /** Remembers a move once per source: a judged one is kept, an unjudged one is replaced. Returns what is stored. */
    fun record(observation: Observation): Observation
    fun find(source: String, sourceId: String): Observation?
    /** Moves from [source] that Stockfish has not judged, newest first. */
    fun unjudged(source: String, limit: Int): List<Observation>
    fun remembered(): List<RememberedPosition>
    /** Newest first. */
    fun observations(key: String): List<Observation>

    /** Newest import first. */
    fun games(): List<GameSide>
    /** Games with remembered moves. */
    fun scannedGames(): Set<String>
    /** Scanned games with an unjudged move and a review that may judge it. */
    fun gamesToJudge(): List<String>
    /** Desktop `ReviewPly` JSON of a game's reviews, the deepest review first. */
    fun reviewedPlies(gameId: String, maxPly: Int): List<String>

    /** Runs [block] so that everything it stores is kept, or nothing. */
    fun <T> transaction(block: () -> T): T
}

object PrepSql {
    const val STUDIES = "SELECT id,title FROM prep_studies ORDER BY created_at,id"
    const val INSERT_STUDY = "INSERT INTO prep_studies VALUES (?,?,?,?)"
    const val RENAME_STUDY = "UPDATE prep_studies SET title=?,updated_at=? WHERE id=?"
    const val DELETE_STUDY = "DELETE FROM prep_studies WHERE id=?"
    const val CHAPTERS = "SELECT c.id AS id,c.revision AS revision FROM prep_chapters c JOIN prep_studies s ON s.id=c.study_id ORDER BY s.created_at,s.id,c.ordinal,c.id"
    const val REVISION = "SELECT revision,length(chapter_json) AS size FROM prep_chapters WHERE id=?"
    /** A large chapter does not fit Android's 2 MB cursor window, so its text is read in parts. */
    const val CHAPTER_PART = "SELECT substr(chapter_json,?,?) AS part FROM prep_chapters WHERE id=?"
    const val COUNT_CHAPTERS = "SELECT COUNT(*) AS count FROM prep_chapters WHERE study_id=?"
    const val INSERT_CHAPTER = "INSERT INTO prep_chapters VALUES (?,?,?,?,?,?)"
    const val SAVE_CHAPTER = "UPDATE prep_chapters SET title=?,revision=?,chapter_json=? WHERE id=? AND revision=?"
    const val TOUCH_STUDY = "UPDATE prep_studies SET updated_at=? WHERE id=?"
    const val DELETE_CHAPTER = "DELETE FROM prep_chapters WHERE id=?"
    const val SAVE_EXPLORATION = "INSERT INTO prep_explorations VALUES (?,?,?,?) ON CONFLICT(id) DO UPDATE SET snapshot_json=excluded.snapshot_json,updated_at=excluded.updated_at"
    const val EXPLORATIONS = "SELECT snapshot_json FROM prep_explorations WHERE chapter_id=? ORDER BY updated_at DESC LIMIT 20"

    const val OBSERVATION = "SELECT observation_json,chapter_id FROM prep_observations WHERE source=? AND source_id=?"
    const val RECORD = "INSERT INTO prep_observations VALUES (?,?,?,?,?,?,?) ON CONFLICT(source,source_id) DO UPDATE SET observation_json=excluded.observation_json"
    const val OBSERVATIONS_AT = "SELECT observation_json,chapter_id FROM prep_observations WHERE fen_key=? ORDER BY created_at DESC,id DESC"
    // Text matches instead of the desktop's json_each: not every supported Android builds SQLite with JSON functions,
    // and both apps write these exact words without spaces.
    private const val UNJUDGED_JSON = "observation_json LIKE '%\"classification\":null%'"
    const val UNJUDGED = "SELECT observation_json,chapter_id FROM prep_observations WHERE source=? AND $UNJUDGED_JSON ORDER BY created_at DESC,id LIMIT ?"
    const val REMEMBERED = "SELECT fen_key,SUM(observation_json LIKE '%\"engineMistake\"%') AS mistakes FROM prep_observations GROUP BY fen_key"

    const val GAMES = "SELECT id,side FROM games ORDER BY imported_at DESC,id"
    /** A game's moves are remembered as `<game id>:<ply>`. */
    private const val GAME = "substr(source_id,1,instr(source_id,':')-1)"
    const val SCANNED_GAMES = "SELECT DISTINCT $GAME AS game FROM prep_observations WHERE source='game'"
    const val GAMES_TO_JUDGE = "SELECT DISTINCT r.game_id AS game FROM reviews r WHERE r.game_id IN (SELECT $GAME FROM prep_observations WHERE source='game' AND $UNJUDGED_JSON)"
    const val REVIEWED_PLIES = "SELECT p.ply_json AS ply_json FROM review_plies p JOIN reviews r ON r.id=p.review_id WHERE r.game_id=? AND p.ply<=? ORDER BY r.depth DESC,p.ply"
}

/** The `chapter_json` column: the desktop `Chapter`, with every field this version does not know kept as it was. */
object ChapterJson {
    private val CHAPTER_KEYS = setOf("studyId", "title", "repertoire", "initialFen", "headers", "rootComment", "rootShapes", "children", "id", "revision")
    private val NODE_KEYS = setOf("id", "uci", "san", "fen", "prepStatus", "shapes", "comment", "nags", "children")

    fun encode(c: Chapter): String = Json.write(
        linkedMapOf(
            "studyId" to c.studyId, "title" to c.title, "repertoire" to c.repertoire?.code, "initialFen" to c.initialFen, "headers" to c.headers,
            "rootComment" to c.rootComment, "rootShapes" to c.rootShapes.map(::shape), "children" to nodes(c.children, ""), "id" to c.id, "revision" to c.revision,
        ) + c.extra,
    )

    /** A node's id is its path from the start, so it is written, never kept. */
    private fun nodes(nodes: List<PrepNode>, prefix: String): List<Any?> = nodes.map { n ->
        val id = prefix + n.uci
        LinkedHashMap<String, Any?>().apply {
            put("id", id); put("uci", n.uci); put("san", n.san); put("fen", n.fen)
            n.status?.let { put("prepStatus", it) }
            n.shapes?.let { put("shapes", it.map(::shape)) }
            n.comment?.let { put("comment", it) }
            if (n.nags.isNotEmpty()) put("nags", n.nags)
            putAll(n.extra)
            put("children", nodes(n.children, "$id."))
        }
    }

    private fun shape(s: PrepShape) = linkedMapOf("from" to s.from, "to" to s.to, "brush" to s.brush)
    private fun shapes(v: Any?) = (v as? List<*>)?.map { it.obj() }?.map { PrepShape(it.str("from"), it.str("to"), it.str("brush")) }

    fun decode(json: String): Chapter {
        val o = Json.parse(json).obj()
        return Chapter(
            id = o.str("id"), studyId = o.str("studyId"), title = o.str("title"), repertoire = o.strOrNull("repertoire")?.let(Color::of),
            initialFen = o.str("initialFen"), children = nodes(o["children"]), revision = (o["revision"] as Number).toInt(),
            headers = (o["headers"] ?: emptyMap<String, Any?>()).obj().mapValues { it.value?.toString().orEmpty() },
            rootComment = o.strOrNull("rootComment").orEmpty(), rootShapes = shapes(o["rootShapes"]).orEmpty(), extra = o - CHAPTER_KEYS,
        )
    }

    private fun nodes(v: Any?): List<PrepNode> = v.list().map {
        val o = it.obj()
        PrepNode(
            uci = o.str("uci"), san = o.str("san"), fen = o.str("fen"), children = nodes(o["children"]), comment = o.strOrNull("comment"),
            nags = (o["nags"] as? List<*>).orEmpty().map { n -> (n as Number).toInt() }, status = o.strOrNull("prepStatus"), shapes = shapes(o["shapes"]), extra = o - NODE_KEYS,
        )
    }
}

/** The `observation_json` column: the desktop `PrepObservation`. */
object ObservationJson {
    private val KEYS = setOf("id", "chapterId", "fen", "move", "san", "source", "side", "sourceId", "classification", "loss", "flags", "book", "repertoire", "createdAt",
        "bestMove", "accepted", "depth", "score")

    fun encode(o: Observation): String = Json.write(
        linkedMapOf<String, Any?>(
            "id" to o.id, "chapterId" to o.chapterId, "fen" to o.fen, "move" to o.move, "san" to o.san, "source" to o.source, "side" to o.side?.code, "sourceId" to o.sourceId,
            "classification" to o.classification, "loss" to o.loss, "flags" to o.flags, "book" to o.book, "repertoire" to o.repertoire, "createdAt" to o.createdAt,
        ).apply {
            o.bestMove?.let { put("bestMove", it) }
            o.accepted?.let { put("accepted", it) }
            o.depth?.let { put("depth", it) }
            o.score?.let { put("score", JsJson.encode(it)) }
            putAll(o.extra)
        },
    )

    /** [chapterId] is the row's own: it becomes null when the chapter is deleted. */
    fun decode(json: String, chapterId: String?): Observation {
        val o = Json.parse(json).obj()
        return Observation(
            id = o.str("id"), chapterId = chapterId, fen = o.str("fen"), move = o.str("move"), san = o.strOrNull("san") ?: o.str("move"), source = o.str("source"),
            side = o.strOrNull("side")?.let(Color::of), sourceId = o.str("sourceId"), classification = o.strOrNull("classification"), loss = (o["loss"] as? Number)?.toDouble(),
            flags = strings(o["flags"]).orEmpty(), book = o["book"] == true, repertoire = o["repertoire"] == true, createdAt = (o["createdAt"] as? Number)?.toLong() ?: 0,
            bestMove = o.strOrNull("bestMove"), accepted = strings(o["accepted"]), depth = (o["depth"] as? Number)?.toInt(),
            score = o["score"]?.obj()?.let { s ->
                Score((s["cp"] as? Number)?.toInt(), (s["mate"] as? Number)?.toInt(), (s["winPct"] as Number).toDouble(), (s["wdl"] as? List<*>)?.map { (it as Number).toInt() })
            },
            extra = o - KEYS,
        )
    }

    private fun strings(v: Any?): List<String>? = (v as? List<*>)?.map { it as String }
}

class SqlitePrepStore(
    private val db: SQLiteDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : PrepStore {
    /** Decoded chapters. This process is the only writer, so an entry is good until its chapter is saved or deleted here. */
    private val cache = HashMap<String, Chapter>()

    override fun studies(): List<StoredStudy> = db.queryRows(PrepSql.STUDIES) { StoredStudy(it.string("id"), it.string("title")) }

    override fun chapters(): List<Chapter> = db.queryRows(PrepSql.CHAPTERS) { it.string("id") to it.int("revision") }.mapNotNull { (id, revision) -> cached(id, revision) ?: load(id) }

    override fun chapter(id: String): Chapter? = load(id)

    private fun cached(id: String, revision: Int) = synchronized(cache) { cache[id]?.takeIf { it.revision == revision } }

    private fun load(id: String): Chapter? {
        val (revision, size) = db.queryRow(PrepSql.REVISION, arrayOf(id)) { it.int("revision") to it.int("size") } ?: return null
        cached(id, revision)?.let { return it }
        val json = buildString { for (at in 1..size step PART) append(db.queryRow(PrepSql.CHAPTER_PART, arrayOf(at, PART, id)) { it.string("part") }.orEmpty()) }
        return ChapterJson.decode(json).also { synchronized(cache) { cache[id] = it } }
    }

    override fun createStudy(title: String, id: String): String {
        val now = clock()
        db.write(PrepSql.INSERT_STUDY, id, title, now, now)
        return id
    }

    override fun renameStudy(id: String, title: String) {
        if (db.write(PrepSql.RENAME_STUDY, title, clock(), id) == 0) throw missing("study")
    }

    override fun deleteStudy(id: String) {
        db.write(PrepSql.DELETE_STUDY, id)
        synchronized(cache) { cache.values.removeAll { it.studyId == id } }
    }

    override fun add(chapter: Chapter): Chapter = transaction {
        if (studies().none { it.id == chapter.studyId }) throw missing("study")
        val added = chapter.copy(id = chapter.id.ifEmpty(newId), revision = 0)
        val ordinal = db.queryRow(PrepSql.COUNT_CHAPTERS, arrayOf(added.studyId)) { it.int("count") } ?: 0
        db.write(PrepSql.INSERT_CHAPTER, added.id, added.studyId, added.title, ordinal, 0, ChapterJson.encode(added))
        added
    }

    override fun save(chapter: Chapter): Chapter = transaction {
        val next = chapter.copy(revision = chapter.revision + 1)
        if (db.write(PrepSql.SAVE_CHAPTER, next.title, next.revision, ChapterJson.encode(next), next.id, chapter.revision) == 0) {
            throw if (chapter(chapter.id) == null) missing("chapter") else PrepConflictException()
        }
        db.write(PrepSql.TOUCH_STUDY, clock(), next.studyId)
        next.also { synchronized(cache) { cache[it.id] = it } }
    }

    override fun deleteChapter(id: String) {
        db.write(PrepSql.DELETE_CHAPTER, id)
        synchronized(cache) { cache.remove(id) }
    }

    override fun explorations(chapterId: String): List<String> = db.queryRows(PrepSql.EXPLORATIONS, arrayOf(chapterId)) { it.string("snapshot_json") }

    override fun saveExploration(id: String, chapterId: String, json: String) { db.write(PrepSql.SAVE_EXPLORATION, id, chapterId, json, clock()) }

    override fun record(observation: Observation): Observation = transaction {
        val previous = find(observation.source, observation.sourceId)
        if (previous != null && (previous.key != observation.key || previous.move != observation.move)) throw DataException("bad_request", "That is remembered as a different move")
        if (previous?.classification != null) return@transaction previous
        val next = if (previous == null) observation else observation.copy(id = previous.id, createdAt = previous.createdAt)
        db.write(PrepSql.RECORD, next.id, next.chapterId, next.key, next.source, next.sourceId, next.createdAt, ObservationJson.encode(next))
        next
    }

    private fun observation(row: Row) = ObservationJson.decode(row.string("observation_json"), row.stringOrNull("chapter_id"))

    override fun find(source: String, sourceId: String): Observation? = db.queryRow(PrepSql.OBSERVATION, arrayOf(source, sourceId), ::observation)
    override fun unjudged(source: String, limit: Int): List<Observation> = db.queryRows(PrepSql.UNJUDGED, arrayOf(source, limit), ::observation)
    override fun remembered(): List<RememberedPosition> = db.queryRows(PrepSql.REMEMBERED) { RememberedPosition(it.string("fen_key"), it.int("mistakes")) }
    override fun observations(key: String): List<Observation> = db.queryRows(PrepSql.OBSERVATIONS_AT, arrayOf(key), ::observation)

    override fun games(): List<GameSide> = db.queryRows(PrepSql.GAMES) { GameSide(it.string("id"), Codes.side(it.stringOrNull("side"))) }
    override fun scannedGames(): Set<String> = db.queryRows(PrepSql.SCANNED_GAMES) { it.string("game") }.toSet()
    override fun gamesToJudge(): List<String> = db.queryRows(PrepSql.GAMES_TO_JUDGE) { it.string("game") }
    override fun reviewedPlies(gameId: String, maxPly: Int): List<String> = db.queryRows(PrepSql.REVIEWED_PLIES, arrayOf(gameId, maxPly)) { it.string("ply_json") }

    override fun <T> transaction(block: () -> T): T = try {
        db.inTransaction(block)
    } catch (e: Throwable) {
        synchronized(cache) { cache.clear() } // nothing that was rolled back may be served
        throw e
    }

    private fun missing(what: String) = DataException("not_found", "That $what is no longer on this phone")

    private companion object {
        const val PART = 400_000
    }
}
