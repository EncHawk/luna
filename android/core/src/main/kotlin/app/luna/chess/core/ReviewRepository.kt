package app.luna.chess.core

import app.luna.chess.core.model.Classification
import app.luna.chess.core.model.Line
import app.luna.chess.core.model.Move
import app.luna.chess.core.model.Score
import app.luna.chess.core.model.Side
import app.luna.chess.core.model.ThemeTag
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** Imported games and their engine reviews (games + reviews + review_plies tables in the web spec). */
interface ReviewRepository {
    /** Stored games, newest first (the Games tab). This also serves as the game library. */
    val games: StateFlow<List<GameSummary>>

    /** Imports every game in PGN text (pasted, read from a SAF file, or received through the share sheet). */
    suspend fun importPgn(pgn: String, side: Side?): List<GameSummary>

    /**
     * Keeps a game from the Play tab as [GameSource.LOCAL]. Called again with the [id] of what it returned, it brings that
     * game up to date; when that one is gone, or was reviewed and has other moves now, the game is stored as a new one.
     */
    suspend fun savePlayed(id: String?, pgn: String, side: Side): GameSummary

    /** Online imports (desktop parity). Hidden behind [Feature.NETWORK]; phone v1 has no INTERNET permission. */
    suspend fun importLichess(usernameOrUrl: String, max: Int, side: Side?): List<GameSummary>
    suspend fun importChessCom(username: String, year: Int, month: Int, side: Side?): List<GameSummary>

    suspend fun game(gameId: String): Game?
    suspend fun deleteGame(gameId: String)

    /**
     * Starts (or reuses a matching) review of a game and returns the review id. Null options fall back to
     * the settings (review depth, MultiPV, the game's side).
     */
    suspend fun startReview(gameId: String, options: ReviewOptions = ReviewOptions()): String

    /**
     * Live review state: emits as plies are analysed and completes when the review is done. A review that
     * was queued or running when the process died resumes when it is collected again.
     */
    fun review(reviewId: String): Flow<Review>

    /** The latest stored state of a review, without starting or resuming work. */
    suspend fun getReview(reviewId: String): Review?

    suspend fun cancelReview(reviewId: String)

    /**
     * Grades [uci], played from [fen], as the review grades the game's own moves: at its depth and by the same rules. For
     * side lines; nothing is stored, and the review stays as it is.
     */
    suspend fun gradeMove(reviewId: String, fen: String, uci: String): ReviewPly

    /** Every review of a game, newest first. */
    suspend fun reviewsOf(gameId: String): List<ReviewInfo>
}

/** [active]: it is being worked on now. [done]: the moves it has so far. */
data class ReviewInfo(val id: String, val status: ReviewStatus, val depth: Int, val multiPv: Int, val active: Boolean = false, val done: Int = 0) {
    val unfinished: Boolean get() = status == ReviewStatus.QUEUED || status == ReviewStatus.RUNNING
}

/** [onPhone]: by the phone's own Stockfish, also when there is a cloud, so that it begins at once. */
data class ReviewOptions(val depth: Int? = null, val multiPv: Int? = null, val side: Side? = null, val onPhone: Boolean = false)

/** [LOCAL]: played here, in the Play tab. */
enum class GameSource { PGN, LICHESS, CHESSCOM, SAMPLE, LOCAL }

data class GameSummary(
    val id: String,
    val source: GameSource,
    val white: String,
    val black: String,
    val result: String,
    val whiteElo: Int? = null,
    val blackElo: Int? = null,
    val playedAt: String? = null,
    val plyCount: Int,
    val side: Side? = null,
    val warnings: List<String> = emptyList(),
    /** Its best review: a finished one if there is any. [reviewStatus] tells whether that one is finished. */
    val reviewId: String? = null,
    val reviewStatus: ReviewStatus? = null,
) {
    /** A game from the Play tab that has ended. */
    val playedOut: Boolean get() = source == GameSource.LOCAL && result != "*"
}

data class GamePly(val ply: Int, val uci: String, val san: String, val fenBefore: String, val fenAfter: String)

data class Game(
    val summary: GameSummary,
    val initialFen: String,
    val plies: List<GamePly>,
    val headers: Map<String, String>,
)

enum class ReviewStatus { QUEUED, RUNNING, DONE, FAILED, CANCELLED }

data class ReviewPly(
    val ply: Int,
    val side: Side,
    val san: String,
    val winBefore: Double,
    val winAfter: Double,
    val loss: Double,
    val classification: Classification,
    val bestMove: Move,
    val missedMate: Boolean,
    val tags: List<ThemeTag>,
    /** Engine lines for the position after this ply. */
    val lines: List<Line>,
    val score: Score,
) {
    val isCritical: Boolean get() = classification.isError || missedMate
}

data class Review(
    val id: String,
    val gameId: String,
    val status: ReviewStatus,
    val done: Int,
    val total: Int,
    val accuracyWhite: Double?,
    val accuracyBlack: Double?,
    val plies: List<ReviewPly>,
    /** Lines for the starting position (ply 0). */
    val startLines: List<Line> = emptyList(),
    val error: String? = null,
    /** How deep Stockfish looks, and how many moves it compares. */
    val depth: Int = 0,
    val multiPv: Int = 0,
) {
    val running: Boolean get() = status == ReviewStatus.QUEUED || status == ReviewStatus.RUNNING
    val counts: Map<Classification, Int>
        get() = Classification.entries.associateWith { c -> plies.count { it.classification == c } }

    /** Largest-loss errors (at most 12), in game order, as the web review shows them. */
    val criticalMoments: List<ReviewPly>
        get() = plies.filter { it.isCritical }
            .sortedWith(compareByDescending<ReviewPly> { it.loss }.thenBy { it.ply })
            .take(12)
            .sortedBy { it.ply }
}
