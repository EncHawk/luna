package app.luna.chess.data.store

import android.database.sqlite.SQLiteDatabase
import app.luna.chess.core.ReviewStatus
import app.luna.chess.core.model.Side
import app.luna.chess.data.db.Row
import app.luna.chess.data.db.inTransaction
import app.luna.chess.data.db.queryRow
import app.luna.chess.data.db.queryRows
import app.luna.chess.data.db.write
import java.util.UUID

/**
 * One analysed ply as the `review_plies` columns hold it. The A6 types (analysis, flags, tags and the full
 * desktop `ReviewPly`) stay opaque JSON text until `:coach` produces them; [classification] is the desktop code.
 */
data class StoredReviewPly(
    val ply: Int,
    val color: Side,
    val fenBefore: String,
    val fenAfter: String,
    val uci: String,
    val san: String,
    val winBefore: Double,
    val winAfter: Double,
    val loss: Double,
    val classification: String,
    val flagsJson: String,
    val bestUci: String,
    val analysisJson: String,
    val tagsJson: String,
    val plyJson: String,
)

data class StoredReview(
    val id: String,
    val gameId: String,
    val status: ReviewStatus,
    val depth: Int,
    val multiPv: Int,
    val side: Side?,
    val done: Int,
    val total: Int,
    val accuracyWhite: Double?,
    val accuracyBlack: Double?,
    val error: String?,
    val createdAt: Long,
    val finishedAt: Long?,
    val plies: List<StoredReviewPly>,
) {
    /** Desktop `counts`: every classification code, zero when absent. */
    val counts: Map<String, Int>
        get() = Codes.CLASSIFICATIONS.associateWith { c -> plies.count { it.classification == c } }
}

/** Storage-level reviews (port of server/db/repos/reviews.ts). */
interface ReviewsStore {
    /** A queued review of [gameId] over [plyCount] plies; returns its id. */
    fun create(gameId: String, plyCount: Int, depth: Int, multiPv: Int, side: Side?): String
    fun get(id: String): StoredReview?
    /** Sets status, accuracy and error; a terminal status stamps `finished_at`, others clear it. */
    fun update(id: String, status: ReviewStatus, accuracyWhite: Double?, accuracyBlack: Double?, error: String? = null)
    /** Stores one ply and moves progress to it, in one transaction. */
    fun addPly(id: String, ply: StoredReviewPly, accuracyWhite: Double?, accuracyBlack: Double?)
    fun latestForGame(gameId: String): String?
    /** Every review of a game, newest first, without the plies. */
    fun forGame(gameId: String): List<StoredReview>
    /** Deletes a review with its plies; the game stays. */
    fun remove(id: String)
    /**
     * Reviews left queued or running by a dead process. The desktop marks these failed on restart; the phone
     * contract resumes them (ReviewRepository.review), so they are reported instead of changed.
     */
    fun interrupted(): List<String>
}

object ReviewsSql {
    const val INSERT = "INSERT INTO reviews VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)"
    const val GET = "SELECT * FROM reviews WHERE id=?"
    const val PLIES = "SELECT * FROM review_plies WHERE review_id=? ORDER BY ply"
    const val UPDATE = "UPDATE reviews SET status=?, accuracy_white=?, accuracy_black=?, error=?, finished_at=? WHERE id=?"
    const val INSERT_PLY = "INSERT INTO review_plies VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)"
    const val PROGRESS = "UPDATE reviews SET progress_done=?, accuracy_white=?, accuracy_black=? WHERE id=?"
    const val LATEST_FOR_GAME = "SELECT id FROM reviews WHERE game_id=? ORDER BY created_at DESC, id LIMIT 1"
    const val FOR_GAME = "SELECT * FROM reviews WHERE game_id=? ORDER BY created_at DESC, id"
    const val DELETE = "DELETE FROM reviews WHERE id=?"
    const val INTERRUPTED = "SELECT id FROM reviews WHERE status IN ('queued','running') ORDER BY created_at, id"

    val TERMINAL = setOf(ReviewStatus.DONE, ReviewStatus.FAILED, ReviewStatus.CANCELLED)

    fun review(row: Row, plies: List<StoredReviewPly>) = StoredReview(
        id = row.string("id"), gameId = row.string("game_id"), status = Codes.status(row.string("status")),
        depth = row.int("depth"), multiPv = row.int("multipv"), side = Codes.side(row.stringOrNull("side")),
        done = row.int("progress_done"), total = row.int("progress_total"),
        accuracyWhite = row.doubleOrNull("accuracy_white"), accuracyBlack = row.doubleOrNull("accuracy_black"),
        error = row.stringOrNull("error"), createdAt = row.long("created_at"), finishedAt = row.longOrNull("finished_at"),
        plies = plies,
    )

    fun ply(row: Row) = StoredReviewPly(
        ply = row.int("ply"), color = Codes.side(row.string("color")) ?: Side.WHITE,
        fenBefore = row.string("fen_before"), fenAfter = row.string("fen_after"), uci = row.string("uci"), san = row.string("san"),
        winBefore = row.double("win_before"), winAfter = row.double("win_after"), loss = row.double("loss"),
        classification = row.string("classification"), flagsJson = row.string("flags_json"), bestUci = row.string("best_uci"),
        analysisJson = row.string("analysis_json"), tagsJson = row.string("tags_json"), plyJson = row.string("ply_json"),
    )

    /** INSERT_PLY arguments, in column order. */
    fun plyArgs(reviewId: String, p: StoredReviewPly): Array<Any?> = arrayOf(
        reviewId, p.ply, Codes.side(p.color), p.fenBefore, p.fenAfter, p.uci, p.san, p.winBefore, p.winAfter, p.loss,
        p.classification, p.flagsJson, p.bestUci, p.analysisJson, p.tagsJson, p.plyJson,
    )
}

class SqliteReviewsStore(
    private val db: SQLiteDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : ReviewsStore {
    override fun create(gameId: String, plyCount: Int, depth: Int, multiPv: Int, side: Side?): String {
        val id = newId()
        db.write(ReviewsSql.INSERT, id, gameId, Codes.status(ReviewStatus.QUEUED), depth, multiPv, side?.let { Codes.side(it) },
            0, plyCount, null, null, null, clock(), null)
        return id
    }

    override fun get(id: String): StoredReview? {
        val plies = db.queryRows(ReviewsSql.PLIES, arrayOf(id), ReviewsSql::ply)
        return db.queryRow(ReviewsSql.GET, arrayOf(id)) { ReviewsSql.review(it, plies) }
    }

    override fun update(id: String, status: ReviewStatus, accuracyWhite: Double?, accuracyBlack: Double?, error: String?) {
        db.write(ReviewsSql.UPDATE, Codes.status(status), accuracyWhite, accuracyBlack, error,
            if (status in ReviewsSql.TERMINAL) clock() else null, id)
    }

    override fun addPly(id: String, ply: StoredReviewPly, accuracyWhite: Double?, accuracyBlack: Double?) = db.inTransaction {
        db.write(ReviewsSql.INSERT_PLY, *ReviewsSql.plyArgs(id, ply))
        db.write(ReviewsSql.PROGRESS, ply.ply, accuracyWhite, accuracyBlack, id)
        Unit
    }

    override fun latestForGame(gameId: String): String? = db.queryRow(ReviewsSql.LATEST_FOR_GAME, arrayOf(gameId)) { it.string("id") }

    override fun forGame(gameId: String): List<StoredReview> = db.queryRows(ReviewsSql.FOR_GAME, arrayOf(gameId)) { ReviewsSql.review(it, emptyList()) }

    override fun remove(id: String) { db.write(ReviewsSql.DELETE, id) }

    override fun interrupted(): List<String> = db.queryRows(ReviewsSql.INTERRUPTED) { it.string("id") }
}
