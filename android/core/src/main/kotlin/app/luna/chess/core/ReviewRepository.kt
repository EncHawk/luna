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
    val games: StateFlow<List<GameSummary>>

    suspend fun importPgn(pgn: String, side: Side?): List<GameSummary>
    suspend fun importLichess(usernameOrUrl: String, max: Int, side: Side?): List<GameSummary>
    suspend fun importChessCom(username: String, year: Int, month: Int, side: Side?): List<GameSummary>

    suspend fun game(gameId: String): Game?

    /** Starts (or reuses) a review of a game and returns the review id. */
    suspend fun startReview(gameId: String): String

    /** Live review state: emits as plies are analysed, completes when the review is done. */
    fun review(reviewId: String): Flow<Review>

    suspend fun cancelReview(reviewId: String)
}

enum class GameSource { PGN, LICHESS, CHESSCOM, SAMPLE }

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
    val reviewId: String? = null,
)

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
)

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
) {
    val running: Boolean get() = status == ReviewStatus.QUEUED || status == ReviewStatus.RUNNING
    val counts: Map<Classification, Int>
        get() = Classification.entries.associateWith { c -> plies.count { it.classification == c } }

    /** Largest-loss errors (at most 12), in game order, as the web review shows them. */
    val criticalMoments: List<ReviewPly>
        get() = plies.filter { it.classification.isError || it.missedMate }
            .sortedWith(compareByDescending<ReviewPly> { it.loss }.thenBy { it.ply })
            .take(12)
            .sortedBy { it.ply }
}
