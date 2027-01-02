package app.luna.chess.core.fake

import app.luna.chess.core.Card
import app.luna.chess.core.CardGrade
import app.luna.chess.core.CardState
import app.luna.chess.core.DeckRepository
import app.luna.chess.core.DeckStats
import app.luna.chess.core.MakeCardsResult
import app.luna.chess.core.model.Move
import app.luna.chess.core.model.Phase
import app.luna.chess.core.model.ThemeTag
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** In-memory spaced-repetition deck seeded with a few positions; answers come from [FakeBrain]. */
class FakeDeckRepository internal constructor(
    private val chess: FakeChessGame,
    private val brain: FakeBrain,
    private val reviews: FakeReviewRepository,
    private val stepMillis: Long,
    private val clock: () -> Long = System::currentTimeMillis,
) : DeckRepository {
    private data class Entry(val card: Card, val best: Move, val accepted: List<Move>, val played: Move, val gameId: String? = null)

    private val entries = LinkedHashMap<String, Entry>()
    private val _stats = MutableStateFlow(DeckStats())
    override val stats: StateFlow<DeckStats> = _stats.asStateFlow()
    private var seeded = false

    private fun seed() {
        if (seeded) return
        seeded = true
        SampleData.DECK_POSITIONS.forEachIndexed { i, (fen, label) ->
            val tags = if (i == 3) listOf(ThemeTag.MISSED_MATE) else if (i == 0) listOf(ThemeTag.IGNORED_THREAT) else listOf(ThemeTag.MISSED_TACTIC)
            addCard(fen, tags, label, null, playedUci = null, dueAt = clock() - (4 - i) * 60_000L)
        }
        refreshStats()
    }

    private fun addCard(fen: String, tags: List<ThemeTag>, source: String, ply: Int?, playedUci: String?, dueAt: Long, gameId: String? = null): Boolean {
        val view = chess.view(fen)
        if (entries.values.any { it.card.fen == view.fen }) return false
        val ranked = brain.rank(view.fen)
        if (ranked.isEmpty()) return false
        val best = ranked.first()
        val accepted = ranked.filter { brain.winFor(best.score, view.turn) - brain.winFor(it.score, view.turn) < 3 }.map { it.move }
        val played = view.legalMoves.firstOrNull { it.uci == playedUci } ?: ranked.last().move
        val total = view.material.white + view.material.black
        val phase = when { total > 62 -> Phase.OPENING; total > 30 -> Phase.MIDDLEGAME; else -> Phase.ENDGAME }
        val id = "card-${entries.size + 1}"
        entries[id] = Entry(Card(id, view.fen, tags, phase, source, ply, dueAt, CardState.NEW), best.move, accepted, played, gameId)
        return true
    }

    private fun refreshStats() {
        val now = clock()
        val cards = entries.values.map { it.card }
        val byTag = cards.flatMap { it.tags }.groupingBy { it }.eachCount()
        _stats.value = DeckStats(
            due = cards.count { it.dueAtMillis <= now },
            total = cards.size,
            newRemaining = cards.count { it.state == CardState.NEW },
            recurringPattern = byTag.maxByOrNull { it.value }?.key,
            byTag = byTag,
            byPhase = cards.groupingBy { it.phase }.eachCount(),
        )
    }

    override suspend fun dueCards(): List<Card> {
        delay(stepMillis)
        seed()
        val now = clock()
        return entries.values.map { it.card }.filter { it.dueAtMillis <= now }.sortedBy { it.dueAtMillis }
    }

    override suspend fun card(id: String): Card? { seed(); return entries[id]?.card }

    internal fun answer(id: String): Move? { seed(); return entries[id]?.best }

    override suspend fun grade(cardId: String, uci: String, elapsedMs: Long, hintsUsed: Int): CardGrade {
        delay(stepMillis * 2)
        seed()
        val e = entries[cardId] ?: throw IllegalArgumentException("Unknown card")
        val view = chess.view(e.card.fen)
        val move = view.legalMoves.firstOrNull { it.uci == uci } ?: throw IllegalArgumentException("Illegal move")
        val correct = e.accepted.any { it.uci == uci }
        // Like SM-2 quality: a hinted or slow answer counts as a weaker recall and comes back sooner.
        val days = if (!correct) 0 else if (hintsUsed > 0 || elapsedMs > 60_000) 1 else if (e.card.state == CardState.NEW) 1 else 3
        val next = clock() + if (correct) days * 86_400_000L else 10 * 60_000L
        entries[cardId] = e.copy(card = e.card.copy(dueAtMillis = next, state = if (correct) CardState.REVIEW else CardState.LEARNING))
        refreshStats()
        return CardGrade(correct, e.best, e.accepted, e.played.copy(), next, days)
    }

    override suspend fun makeCardsFromReview(reviewId: String): MakeCardsResult {
        delay(stepMillis * 2)
        seed()
        val review = reviews.reviewNow(reviewId) ?: throw IllegalArgumentException("Review not found")
        val game = reviews.gameNow(review.gameId) ?: throw IllegalArgumentException("Game not found")
        var created = 0; var skipped = 0
        review.plies.filter { it.classification.isError || it.missedMate }.forEach { p ->
            val gp = game.plies[p.ply - 1]
            val ok = addCard(gp.fenBefore, p.tags.ifEmpty { listOf(ThemeTag.POSITIONAL) }, "${game.summary.white} – ${game.summary.black}", p.ply, gp.uci, clock(), game.summary.id)
            if (ok) created++ else skipped++
        }
        refreshStats()
        return MakeCardsResult(created, skipped)
    }

    override suspend fun madeFrom(gameId: String): Int = entries.values.count { it.gameId == gameId }
}
