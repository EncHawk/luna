package app.luna.chess.core

import app.luna.chess.core.model.Move
import app.luna.chess.core.model.Phase
import app.luna.chess.core.model.ThemeTag
import kotlinx.coroutines.flow.StateFlow

/** Spaced-repetition blunder deck (cards + card_log tables in the web spec). */
interface DeckRepository {
    val stats: StateFlow<DeckStats>

    /** Cards due now, soonest first. */
    suspend fun dueCards(): List<Card>
    suspend fun card(id: String): Card?
    suspend fun grade(cardId: String, uci: String): CardGrade
    suspend fun makeCardsFromReview(reviewId: String): MakeCardsResult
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
