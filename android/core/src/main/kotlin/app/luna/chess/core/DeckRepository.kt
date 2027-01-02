package app.luna.chess.core

import app.luna.chess.core.model.Move
import app.luna.chess.core.model.Phase
import app.luna.chess.core.model.ThemeTag
import kotlinx.coroutines.flow.StateFlow

/** Spaced-repetition blunder deck (cards + card_log tables in the web spec). */
interface DeckRepository {
    val stats: StateFlow<DeckStats>

    /** Cards due now, soonest first. Answers are withheld until [grade]. */
    suspend fun dueCards(): List<Card>
    suspend fun card(id: String): Card?

    /** Grades a guess: [elapsedMs] and [hintsUsed] feed the SM-2 quality like the desktop. */
    suspend fun grade(cardId: String, uci: String, elapsedMs: Long = 0, hintsUsed: Int = 0): CardGrade

    /** Cards from a finished review's mistakes and blunders, deduplicated by FEN (duplicates are [MakeCardsResult.skipped]). */
    suspend fun makeCardsFromReview(reviewId: String): MakeCardsResult

    /** How many cards were made from this game, whichever review they came from. */
    suspend fun madeFrom(gameId: String): Int
}

enum class CardState { NEW, LEARNING, REVIEW }

data class Card(
    val id: String,
    val fen: String,
    val tags: List<ThemeTag>,
    val phase: Phase,
    val source: String,
    val ply: Int?,
    val dueAtMillis: Long,
    val state: CardState,
)

data class CardGrade(
    val correct: Boolean,
    val bestMove: Move,
    val accepted: List<Move>,
    val playedMove: Move,
    val nextDueMillis: Long,
    val intervalDays: Int,
)

data class DeckStats(
    val due: Int = 0,
    val total: Int = 0,
    val newRemaining: Int = 0,
    val recurringPattern: ThemeTag? = null,
    val byTag: Map<ThemeTag, Int> = emptyMap(),
    val byPhase: Map<Phase, Int> = emptyMap(),
)

data class MakeCardsResult(val created: Int, val skipped: Int)
