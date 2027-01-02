package app.luna.chess.data.store

import android.database.sqlite.SQLiteDatabase
import app.luna.chess.core.CardState
import app.luna.chess.data.db.Row
import app.luna.chess.data.db.inTransaction
import app.luna.chess.data.db.queryRow
import app.luna.chess.data.db.queryRows
import app.luna.chess.data.db.write
import app.luna.chess.data.json.Json
import app.luna.chess.data.json.list
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** A card to create (desktop `DeckCardSource`); [tags] and [phase] are desktop codes. */
data class CardSource(
    val fen: String,
    val bestUci: String,
    val accepted: List<String>,
    val playedUci: String,
    val tags: List<String>,
    val phase: String,
    val gameId: String?,
    val ply: Int?,
)

data class CardSchedule(
    val dueAt: Long,
    val intervalDays: Int,
    val ease: Double,
    val reps: Int,
    val lapses: Int,
    val lastQuality: Int?,
)

data class StoredCard(
    val id: String,
    val source: CardSource,
    val createdAt: Long,
    val schedule: CardSchedule,
) {
    /** Desktop `publicCard.state`: never graded, fewer than two good repetitions, or in review. */
    val state: CardState
        get() = when {
            schedule.lastQuality == null -> CardState.NEW
            schedule.reps < 2 -> CardState.LEARNING
            else -> CardState.REVIEW
        }
}

data class GradeInput(val move: String, val ms: Long, val hintsUsed: Int)

/** What a grader (A10's SM-2) returns; the store persists [schedule] and logs [correct]. */
interface GradeOutcome {
    val correct: Boolean
    val schedule: CardSchedule
}

data class AddResult(val created: Int, val skipped: Int)

data class StoredDeckStats(
    val total: Int,
    val due: Int,
    val newRemaining: Int,
    /** Every theme tag code (themeTagSchema order), zero when unused. */
    val byTag: Map<String, Int>,
    val byPhase: Map<String, Int>,
    val recurringPattern: String?,
)

/** Storage-level deck (port of server/db/repos/cards.ts). Times are epoch milliseconds. */
interface CardsStore {
    /** Adds cards, skipping any whose FEN is already in the deck. */
    fun add(cards: List<CardSource>, now: Long): AddResult
    /** Due cards in schedule order; new cards only up to today's allowance. */
    fun due(limit: Int, now: Long): List<StoredCard>
    fun get(id: String): StoredCard?
    /**
     * Grades a due card in one transaction: [grader] computes the outcome, the store saves its schedule and a
     * `card_log` row. Throws [DataException] `not_found` or `bad_request` (not due, no new cards left today).
     */
    fun <R : GradeOutcome> grade(id: String, input: GradeInput, now: Long, grader: (StoredCard, GradeInput, Long) -> R): R
    fun newRemaining(now: Long): Int
    fun countFrom(gameId: String): Int
    fun stats(now: Long): StoredDeckStats
}

object CardsSql {
    // Desktop statements, verbatim (UPSERT and window functions need SQLite 3.24/3.25: Android 11, our minSdk 30).
    const val INSERT = "INSERT INTO cards (id,fen,best_uci,accepted_json,played_uci,tags_json,phase,game_id,ply,created_at,due_at) " +
        "VALUES (?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(fen) DO NOTHING"
    /** Ranks only new cards, so older scheduled reviews never consume the daily allowance. Args: now, newRemaining, limit. */
    const val DUE = "WITH due AS ( " +
        "SELECT *, SUM(CASE WHEN last_quality IS NULL THEN 1 ELSE 0 END) OVER (ORDER BY due_at, created_at, id) AS new_rank " +
        "FROM cards WHERE due_at<=? " +
        ") SELECT * FROM due WHERE last_quality IS NOT NULL OR new_rank<=? ORDER BY due_at, created_at, id LIMIT ?"
    const val NEW_GRADED_SINCE = "SELECT COUNT(*) AS count FROM (SELECT card_id FROM card_log GROUP BY card_id HAVING MIN(graded_at)>=?)"
    const val GET = "SELECT * FROM cards WHERE id=?"
    const val COUNT_FROM = "SELECT COUNT(*) AS count FROM cards WHERE game_id=?"
    const val UPDATE_SCHEDULE = "UPDATE cards SET due_at=?,interval_days=?,ease=?,reps=?,lapses=?,last_quality=? WHERE id=?"
    const val INSERT_LOG = "INSERT INTO card_log VALUES (?,?,?,?,?,?,?,?)"
    const val STATS = "SELECT tags_json,phase FROM cards"

    fun card(row: Row) = StoredCard(
        id = row.string("id"),
        source = CardSource(
            fen = row.string("fen"), bestUci = row.string("best_uci"),
            accepted = strings(row.string("accepted_json")), playedUci = row.string("played_uci"),
            tags = strings(row.string("tags_json")), phase = row.string("phase"),
            gameId = row.stringOrNull("game_id"), ply = row.intOrNull("ply"),
        ),
        createdAt = row.long("created_at"),
        schedule = CardSchedule(
            dueAt = row.long("due_at"), intervalDays = row.int("interval_days"), ease = row.double("ease"),
            reps = row.int("reps"), lapses = row.int("lapses"), lastQuality = row.intOrNull("last_quality"),
        ),
    )

    fun strings(json: String): List<String> = Json.parse(json).list().map { it as? String ?: it.toString() }

    /** INSERT arguments for a new card (created and due now). */
    fun insertArgs(id: String, c: CardSource, now: Long): Array<Any?> = arrayOf(
        id, c.fen, c.bestUci, Json.write(c.accepted), c.playedUci, Json.write(c.tags), c.phase, c.gameId, c.ply, now, now,
    )
}

/** The pure parts of the deck rules, shared with host tests. */
object CardsLogic {
    const val NEW_PER_DAY = 20

    /** Local midnight of the day containing [now] (desktop `setHours(0, 0, 0, 0)`). */
    fun localMidnight(now: Long, zone: ZoneId = ZoneId.systemDefault()): Long =
        Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()

    fun newRemaining(newGradedToday: Int): Int = maxOf(0, NEW_PER_DAY - newGradedToday)

    /** Desktop `stats` over (tags, phase) rows; [dueCount] and [newRemaining] come from the same instant. */
    fun stats(rows: List<Pair<List<String>, String>>, dueCount: Int, newRemaining: Int): StoredDeckStats {
        val byTag = LinkedHashMap<String, Int>().apply { Codes.THEME_TAGS.forEach { put(it, 0) } }
        val byPhase = LinkedHashMap<String, Int>().apply { Codes.PHASES.forEach { put(it, 0) } }
        for ((tags, phase) in rows) {
            byPhase[phase] = (byPhase[phase] ?: 0) + 1
            for (tag in tags.toSet()) if (tag in byTag) byTag[tag] = byTag.getValue(tag) + 1
        }
        val recurring = Codes.THEME_TAGS.filter { byTag.getValue(it) > 0 }
            .sortedWith(compareByDescending<String> { byTag.getValue(it) }.thenBy { it })
            .firstOrNull()
        return StoredDeckStats(rows.size, dueCount, newRemaining, byTag, byPhase, recurring)
    }
}

class SqliteCardsStore(
    private val db: SQLiteDatabase,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : CardsStore {
    override fun add(cards: List<CardSource>, now: Long): AddResult = db.inTransaction {
        var created = 0
        for (card in cards) created += db.write(CardsSql.INSERT, *CardsSql.insertArgs(newId(), card, now))
        AddResult(created, cards.size - created)
    }

    override fun newRemaining(now: Long): Int {
        val since = CardsLogic.localMidnight(now, zone())
        val graded = db.queryRow(CardsSql.NEW_GRADED_SINCE, arrayOf(since)) { it.int("count") } ?: 0
        return CardsLogic.newRemaining(graded)
    }

    override fun countFrom(gameId: String): Int = db.queryRow(CardsSql.COUNT_FROM, arrayOf(gameId)) { it.int("count") } ?: 0

    override fun due(limit: Int, now: Long): List<StoredCard> =
        db.queryRows(CardsSql.DUE, arrayOf(now, newRemaining(now), limit), CardsSql::card)

    override fun get(id: String): StoredCard? = db.queryRow(CardsSql.GET, arrayOf(id), CardsSql::card)

    override fun <R : GradeOutcome> grade(id: String, input: GradeInput, now: Long, grader: (StoredCard, GradeInput, Long) -> R): R =
        db.inTransaction {
            val card = get(id) ?: throw DataException("not_found", "Card not found")
            if (card.schedule.dueAt > now) throw DataException("bad_request", "This card is not due")
            if (card.schedule.lastQuality == null && newRemaining(now) == 0) {
                throw DataException("bad_request", "Today's ${CardsLogic.NEW_PER_DAY} new cards are complete")
            }
            val result = grader(card, input, now)
            val next = result.schedule
            val quality = requireNotNull(next.lastQuality) { "A graded schedule has a quality" }
            db.write(CardsSql.UPDATE_SCHEDULE, next.dueAt, next.intervalDays, next.ease, next.reps, next.lapses, quality, id)
            db.write(CardsSql.INSERT_LOG, newId(), id, now, input.move, result.correct, quality, input.ms, input.hintsUsed)
            result
        }

    override fun stats(now: Long): StoredDeckStats {
        val rows = db.queryRows(CardsSql.STATS) { CardsSql.strings(it.string("tags_json")) to it.string("phase") }
        return CardsLogic.stats(rows, due(maxOf(rows.size, 1), now).size, newRemaining(now))
    }
}
