package app.luna.chess.data.store

import android.database.sqlite.SQLiteDatabase
import app.luna.chess.core.model.Side
import app.luna.chess.data.db.Row
import app.luna.chess.data.db.inTransaction
import app.luna.chess.data.db.queryRow
import app.luna.chess.data.db.queryRows
import app.luna.chess.data.db.write
import app.luna.chess.data.json.Json

/** How far an account's games were read: everything up to [newestAt], except what lies between the backlog's ends. */
data class DailyCursor(val newestAt: Long? = null, val backlogFrom: Long? = null, val backlogTo: Long? = null)

/** An account someone follows or followed; [player] is the lower-case name. */
data class DailyPlayer(
    val site: String,
    val player: String,
    val username: String,
    val followed: Boolean = true,
    val cursor: DailyCursor = DailyCursor(),
    val syncedAt: Long? = null,
    /** The site asked not to be called before this time. */
    val waitUntil: Long? = null,
    /** Trying by itself before this time is pointless; the user still may. */
    val retryAt: Long? = null,
    val error: String? = null,
)

enum class DailyGameState { PENDING, DONE, SKIPPED, FAILED }

/** One game of a followed account. Every game ever seen has a row, also those not analysed ([note] says why). */
data class DailyGame(
    val site: String,
    val player: String,
    val sourceId: String,
    val gameId: String?,
    val side: Side?,
    val playedAt: Long,
    val state: DailyGameState = DailyGameState.PENDING,
    val note: String? = null,
    val attempts: Int = 0,
    /** The review the sync made for this game; never one the user started. */
    val reviewId: String? = null,
)

/** A mistake in a real game. [source] is the card for its position, made only when [puzzle] is set. */
data class DailyMistake(val source: CardSource, val loss: Double, val puzzle: Boolean)

/** A card with what choosing today's puzzles needs to know about it. */
data class DailyCard(
    val card: StoredCard,
    val lastGradedAt: Long?,
    /** When a repeat of this mistake in another game was last noticed. */
    val repeatedAt: Long?,
    /** When it last happened in a real game, or null for a card made by hand. */
    val playedAt: Long?,
    val loss: Double?,
)

data class DailyAnswer(val cardId: String, val tags: List<String>, val correct: Boolean, val at: Long)

/** A puzzle to add to a day; [intervalDays] corrects the interval of a card that is taken before its time. */
data class DailyPick(val cardId: String, val reason: String, val intervalDays: Int? = null)

data class DailySyncResult(val finishedAt: Long, val newGames: Int, val newPuzzles: Int)

/** What the daily puzzles remember (phone only). Times are epoch milliseconds, days are local ISO dates. */
interface DailyStore {
    fun players(): List<DailyPlayer>
    fun player(site: String, player: String): DailyPlayer?
    /** Follows an account from now on; one that was followed before keeps its games but starts from its latest ones. */
    fun follow(site: String, username: String)
    fun unfollow(site: String, player: String)
    fun synced(player: DailyPlayer, at: Long)
    fun fetchFailed(player: DailyPlayer, error: String, waitUntil: Long? = null, retryAt: Long? = null)
    /** The site asked every caller to wait, so this holds for all of its accounts. */
    fun siteBusy(site: String, error: String, waitUntil: Long)
    fun setError(player: DailyPlayer, error: String?)

    /** Source ids of all games of this account that were ever read. */
    fun seen(player: DailyPlayer): Set<String>
    /** Remembers [games] and how far the account was read, together, so a crash can neither lose nor repeat a game. */
    fun queue(player: DailyPlayer, games: List<DailyGame>, cursor: DailyCursor)
    /** Games of followed accounts still to analyse, newest first. */
    fun pending(): List<DailyGame>
    fun skip(game: DailyGame, note: String, at: Long)
    /** Counts a failed attempt; after [maxAttempts] the game is given up. */
    fun failed(game: DailyGame, maxAttempts: Int, at: Long)

    fun reviewMade(game: DailyGame, reviewId: String)
    /** Reviews the sync made for games older than the [keep] newest finished ones. */
    fun oldReviews(keep: Int): List<String>

    /** Which of these positions are already cards. */
    fun cardFens(fens: Collection<String>): Set<String>
    /**
     * Stores a finished game's mistakes in one transaction: new cards, and for a position that already is a card a
     * repeat. [lapse] gives the schedule of a card that was answered before the mistake was made again. Returns the
     * number of new cards.
     */
    fun finish(game: DailyGame, mistakes: List<DailyMistake>, at: Long, lapse: (CardSchedule) -> CardSchedule): Int

    /** Closes a sync and counts what was finished since the one before. */
    fun finishSync(at: Long): DailySyncResult
    fun lastSync(): DailySyncResult?

    /** Every card in the deck. */
    fun cards(): List<DailyCard>
    /** The day's puzzles in order: card id and reason. */
    fun set(day: String): List<Pair<String, String>>
    /** Adds puzzles at the end of the day's set and makes them due now, so that they can be graded. */
    fun extendSet(day: String, picks: List<DailyPick>, now: Long)
    /** Theme tags of every mistake in a real game. */
    fun mistakeTags(): List<List<String>>
    /** Answers given since [since], oldest first. */
    fun answers(since: Long = 0): List<DailyAnswer>
}

object DailySql {
    const val PLAYERS = "SELECT * FROM daily_players WHERE followed=1 ORDER BY rowid"
    const val PLAYER = "SELECT * FROM daily_players WHERE site=? AND player=?"
    const val FOLLOW = "INSERT INTO daily_players VALUES (?,?,?,1,NULL,NULL,NULL,NULL,NULL,NULL,NULL) ON CONFLICT(site,player) DO UPDATE SET " +
        "username=excluded.username, newest_at=NULL, backlog_from=NULL, backlog_to=NULL, synced_at=NULL, retry_at=NULL, error=NULL, followed=1 WHERE followed=0"
    const val INSERT_GAME = "INSERT INTO daily_games VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING"
    const val PENDING = "SELECT g.* FROM daily_games g JOIN daily_players p ON p.site=g.site AND p.player=g.player " +
        "WHERE g.state='pending' AND p.followed=1 ORDER BY g.played_at DESC, g.source_id"
    /** By game, since two followed players may have played each other. */
    const val OLD_REVIEWS = "SELECT review_id FROM daily_games WHERE state='done' AND review_id IS NOT NULL AND game_id NOT IN (" +
        "SELECT game_id FROM daily_games WHERE state='done' AND game_id IS NOT NULL ORDER BY played_at DESC, source_id LIMIT ?)"
    const val INSERT_MISTAKE = "INSERT OR REPLACE INTO daily_mistakes VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)"
    const val UNCOUNTED = "SELECT COUNT(*) AS games, COALESCE(SUM(puzzles),0) AS puzzles FROM daily_games WHERE state='done' AND counted=0"
    const val CARDS = "SELECT c.*, (SELECT MAX(graded_at) FROM card_log l WHERE l.card_id=c.id) AS last_graded, " +
        "m.repeated_at, m.played_at, m.loss FROM cards c LEFT JOIN (SELECT card_id, MAX(CASE WHEN repeated=1 THEN noted_at END) AS repeated_at, " +
        "MAX(played_at) AS played_at, MAX(loss) AS loss FROM daily_mistakes WHERE card_id IS NOT NULL GROUP BY card_id) m ON m.card_id=c.id"
    const val ANSWERS = "SELECT l.card_id, l.correct, l.graded_at, c.tags_json FROM card_log l JOIN cards c ON c.id=l.card_id " +
        "WHERE l.graded_at>=? ORDER BY l.graded_at, l.rowid"

    fun player(r: Row) = DailyPlayer(
        r.string("site"), r.string("player"), r.string("username"), r.int("followed") == 1,
        DailyCursor(r.longOrNull("newest_at"), r.longOrNull("backlog_from"), r.longOrNull("backlog_to")),
        r.longOrNull("synced_at"), r.longOrNull("wait_until"), r.longOrNull("retry_at"), r.stringOrNull("error"),
    )

    fun game(r: Row) = DailyGame(
        r.string("site"), r.string("player"), r.string("source_id"), r.stringOrNull("game_id"), Codes.side(r.stringOrNull("side")),
        r.long("played_at"), DailyGameState.valueOf(r.string("state").uppercase()), r.stringOrNull("note"), r.int("attempts"), r.stringOrNull("review_id"),
    )
}

class SqliteDailyStore(private val db: SQLiteDatabase, private val cards: CardsStore) : DailyStore {
    override fun players() = db.queryRows(DailySql.PLAYERS, map = DailySql::player)
    override fun player(site: String, player: String) = db.queryRow(DailySql.PLAYER, arrayOf(site, player), DailySql::player)

    override fun follow(site: String, username: String) { db.write(DailySql.FOLLOW, site, username.lowercase(), username) }
    override fun unfollow(site: String, player: String) { db.write("UPDATE daily_players SET followed=0 WHERE site=? AND player=?", site, player) }

    override fun synced(player: DailyPlayer, at: Long) {
        db.write("UPDATE daily_players SET synced_at=?, wait_until=NULL, retry_at=NULL, error=NULL WHERE site=? AND player=?", at, player.site, player.player)
    }

    override fun fetchFailed(player: DailyPlayer, error: String, waitUntil: Long?, retryAt: Long?) {
        db.write("UPDATE daily_players SET error=?, wait_until=?, retry_at=? WHERE site=? AND player=?", error, waitUntil, retryAt, player.site, player.player)
    }

    override fun siteBusy(site: String, error: String, waitUntil: Long) {
        db.write("UPDATE daily_players SET error=?, wait_until=? WHERE site=?", error, waitUntil, site)
    }

    override fun setError(player: DailyPlayer, error: String?) {
        db.write("UPDATE daily_players SET error=? WHERE site=? AND player=?", error, player.site, player.player)
    }

    override fun seen(player: DailyPlayer): Set<String> =
        db.queryRows("SELECT source_id FROM daily_games WHERE site=? AND player=?", arrayOf(player.site, player.player)) { it.string("source_id") }.toHashSet()

    override fun queue(player: DailyPlayer, games: List<DailyGame>, cursor: DailyCursor) = db.inTransaction {
        for (g in games) db.write(
            DailySql.INSERT_GAME, g.site, g.player, g.sourceId, g.gameId, g.side?.let(Codes::side), g.playedAt, g.state.name.lowercase(), g.note, 0, 0, null, 0, g.reviewId,
        )
        db.write("UPDATE daily_players SET newest_at=?, backlog_from=?, backlog_to=? WHERE site=? AND player=?",
            cursor.newestAt, cursor.backlogFrom, cursor.backlogTo, player.site, player.player)
        Unit
    }

    override fun pending() = db.queryRows(DailySql.PENDING, map = DailySql::game)

    private fun close(g: DailyGame, state: DailyGameState, note: String?, attempts: Int, puzzles: Int, at: Long?) {
        db.write("UPDATE daily_games SET state=?, note=?, attempts=?, puzzles=?, done_at=? WHERE site=? AND player=? AND source_id=?",
            state.name.lowercase(), note, attempts, puzzles, at, g.site, g.player, g.sourceId)
    }

    override fun skip(game: DailyGame, note: String, at: Long) = close(game, DailyGameState.SKIPPED, note, game.attempts, 0, at)

    override fun failed(game: DailyGame, maxAttempts: Int, at: Long) {
        val attempts = game.attempts + 1
        if (attempts >= maxAttempts) close(game, DailyGameState.FAILED, "failed", attempts, 0, at) else close(game, DailyGameState.PENDING, null, attempts, 0, null)
    }

    override fun reviewMade(game: DailyGame, reviewId: String) {
        db.write("UPDATE daily_games SET review_id=? WHERE site=? AND player=? AND source_id=?", reviewId, game.site, game.player, game.sourceId)
    }

    override fun oldReviews(keep: Int): List<String> = db.queryRows(DailySql.OLD_REVIEWS, arrayOf(keep)) { it.string("review_id") }

    private fun cardAt(fen: String): StoredCard? = db.queryRow("SELECT * FROM cards WHERE fen=?", arrayOf(fen), CardsSql::card)

    override fun cardFens(fens: Collection<String>): Set<String> = fens.filterTo(HashSet()) { cardAt(it) != null }

    override fun finish(game: DailyGame, mistakes: List<DailyMistake>, at: Long, lapse: (CardSchedule) -> CardSchedule): Int = db.inTransaction {
        var created = 0
        for (m in mistakes) {
            val s = m.source
            val known = cardAt(s.fen)
            // The card's own verdict stands: a move it accepts is not a mistake.
            if (known != null && s.playedUci in known.accepted()) continue
            if (known == null && m.puzzle) created += cards.add(listOf(s), at).created
            val repeated = known != null && !(known.source.gameId == s.gameId && known.source.ply == s.ply)
            if (repeated && known != null) {
                val graded = db.queryRow("SELECT MAX(graded_at) AS at FROM card_log WHERE card_id=?", arrayOf(known.id)) { it.longOrNull("at") }
                // Only a mistake made after the last answer says that the lesson was forgotten.
                if (graded != null && game.playedAt > graded) lapse(known.schedule).let {
                    db.write(CardsSql.UPDATE_SCHEDULE, it.dueAt, it.intervalDays, it.ease, it.reps, it.lapses, it.lastQuality, known.id)
                }
            }
            db.write(DailySql.INSERT_MISTAKE, game.site, game.player, game.sourceId, s.ply, s.fen, s.playedUci, Json.write(s.tags), s.phase, m.loss,
                (known ?: cardAt(s.fen))?.id, repeated, game.playedAt, at)
        }
        close(game, DailyGameState.DONE, null, game.attempts, created, at)
        created
    }

    private fun StoredCard.accepted() = source.accepted + source.bestUci

    override fun finishSync(at: Long): DailySyncResult = db.inTransaction {
        val result = db.queryRow(DailySql.UNCOUNTED) { DailySyncResult(at, it.int("games"), it.int("puzzles")) }!!
        db.write("UPDATE daily_games SET counted=1 WHERE state='done' AND counted=0")
        db.write("DELETE FROM daily_syncs")
        db.write("INSERT INTO daily_syncs VALUES (?,?,?)", at, result.newGames, result.newPuzzles)
        result
    }

    override fun lastSync(): DailySyncResult? =
        db.queryRow("SELECT * FROM daily_syncs") { DailySyncResult(it.long("finished_at"), it.int("new_games"), it.int("new_puzzles")) }

    override fun cards(): List<DailyCard> = db.queryRows(DailySql.CARDS) {
        DailyCard(CardsSql.card(it), it.longOrNull("last_graded"), it.longOrNull("repeated_at"), it.longOrNull("played_at"), it.doubleOrNull("loss"))
    }

    override fun set(day: String): List<Pair<String, String>> =
        db.queryRows("SELECT card_id, reason FROM daily_sets WHERE day=? ORDER BY position", arrayOf(day)) { it.string("card_id") to it.string("reason") }

    override fun extendSet(day: String, picks: List<DailyPick>, now: Long) = db.inTransaction {
        var position = db.queryRow("SELECT COALESCE(MAX(position),0) AS last FROM daily_sets WHERE day=?", arrayOf(day)) { it.int("last") } ?: 0
        for (p in picks) {
            db.write("INSERT INTO daily_sets VALUES (?,?,?,?)", day, ++position, p.cardId, p.reason)
            db.write("UPDATE cards SET due_at=MIN(due_at,?), interval_days=COALESCE(?,interval_days) WHERE id=?", now, p.intervalDays, p.cardId)
        }
    }

    override fun mistakeTags(): List<List<String>> = db.queryRows("SELECT tags_json FROM daily_mistakes") { CardsSql.strings(it.string("tags_json")) }

    override fun answers(since: Long): List<DailyAnswer> = db.queryRows(DailySql.ANSWERS, arrayOf(since)) {
        DailyAnswer(it.string("card_id"), CardsSql.strings(it.string("tags_json")), it.int("correct") == 1, it.long("graded_at"))
    }
}
