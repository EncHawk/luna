package app.luna.chess.services

import app.luna.chess.coach.LunaError
import app.luna.chess.coach.analysis.ProbeResult
import app.luna.chess.coach.analysis.Probes
import app.luna.chess.coach.training.CardAnswer
import app.luna.chess.coach.training.Deck
import app.luna.chess.coach.training.Schedule
import app.luna.chess.coach.training.SocraticRounds
import app.luna.chess.core.Card
import app.luna.chess.core.CardGrade
import app.luna.chess.core.DeckRepository
import app.luna.chess.core.DeckStats
import app.luna.chess.core.GuessResult
import app.luna.chess.core.Hint
import app.luna.chess.core.MakeCardsResult
import app.luna.chess.core.ReviewStatus
import app.luna.chess.core.SettingsStore
import app.luna.chess.core.SocraticCoach
import app.luna.chess.core.SocraticRound
import app.luna.chess.core.SocraticSource
import app.luna.chess.data.store.CardSchedule
import app.luna.chess.data.store.CardSource
import app.luna.chess.data.store.CardsStore
import app.luna.chess.data.store.Codes
import app.luna.chess.data.store.GradeInput
import app.luna.chess.data.store.GradeOutcome
import app.luna.chess.data.store.StoredCard
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The blunder deck in SQLite, scheduled with the desktop's SM-2. */
class LocalDeck(
    private val cards_: () -> CardsStore,
    private val reviews: LocalReviews,
    private val searches: Searches,
    scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val now: () -> Long = System::currentTimeMillis,
) : DeckRepository {
    private val cards get() = cards_()
    private val _stats = MutableStateFlow(DeckStats())
    override val stats: StateFlow<DeckStats> = _stats.asStateFlow()

    init { scope.launch { refreshStats() } }

    internal suspend fun refreshStats() = withContext(io) {
        val s = cards.stats(now())
        _stats.value = DeckStats(
            due = s.due, total = s.total, newRemaining = s.newRemaining, recurringPattern = s.recurringPattern?.let(Codes::tag),
            byTag = s.byTag.mapNotNull { (k, v) -> Codes.tag(k)?.let { it to v } }.toMap(), byPhase = s.byPhase.mapNotNull { (k, v) -> Codes.phase(k)?.let { it to v } }.toMap(),
        )
    }

    private suspend fun toCore(c: StoredCard): Card {
        val g = c.source.gameId?.let { reviews.game(it) }?.summary
        val label = g?.let { "${it.white} – ${it.black}${c.source.ply?.let { p -> ", move ${(p + 1) / 2}" } ?: ""}" } ?: "Saved position"
        return Card(c.id, c.source.fen, c.source.tags.mapNotNull(Codes::tag), checkNotNull(Codes.phase(c.source.phase)), label, c.source.ply, c.schedule.dueAt, c.state)
    }

    override suspend fun dueCards(): List<Card> = withContext(io) { refreshStats(); cards.due(100, now()).map { toCore(it) } }
    override suspend fun card(id: String): Card? = withContext(io) { cards.get(id)?.let { toCore(it) } }

    private class Outcome(val answer: CardAnswer) : GradeOutcome {
        override val correct = answer.correct
        override val schedule = answer.schedule.let { CardSchedule(it.dueAt, it.intervalDays, it.ease, it.reps, it.lapses, it.lastQuality) }
    }

    override suspend fun grade(cardId: String, uci: String, elapsedMs: Long, hintsUsed: Int): CardGrade = withContext(io) {
        val r = cards.grade(cardId, GradeInput(uci, elapsedMs, hintsUsed), now()) { card, input, at ->
            val s = card.schedule
            Outcome(Deck.grade(card.source.fen, card.source.bestUci, card.source.accepted, card.source.playedUci,
                Schedule(s.dueAt, s.intervalDays, s.ease, s.reps, s.lapses, s.lastQuality), input.move, input.ms, input.hintsUsed, at))
        }.answer
        refreshStats()
        CardGrade(r.correct, r.bestMove.core(), r.accepted.map { it.core() }, r.playedMove.core(), r.schedule.dueAt, r.schedule.intervalDays)
    }

    override suspend fun makeCardsFromReview(reviewId: String): MakeCardsResult = withContext(io) {
        val (review, plies) = reviews.reviewed(reviewId)
        require(review.status == ReviewStatus.DONE) { "Finish the review before making cards" }
        val side = review.side?.color()
        val probes = HashMap<Int, Probes>()
        for (ply in plies.filter { it.isMistake && (side == null || it.color == side) }) {
            try {
                probes[ply.ply] = Probes(searches.threatBefore(ply.fenBefore, ply.analysis), ProbeResult("after", skipped = "not_requested", real = false))
            } catch (e: LunaError) {
                // The saved review still makes cards without the engine; a threat is never guessed.
                if (e.code in setOf("engine_unavailable", "engine_crashed", "engine_timeout")) break else throw e
            }
        }
        val made = Deck.cardsFromPlies(review.gameId, plies, side, probes)
        val r = cards.add(made.map { CardSource(it.fen, it.bestUci, it.accepted, it.playedUci, it.tags, it.phase, it.gameId, it.ply) }, now())
        refreshStats()
        MakeCardsResult(r.created, r.skipped)
    }

    override suspend fun madeFrom(gameId: String): Int = withContext(io) { cards.countFrom(gameId) }

    internal suspend fun dueCard(id: String?): Card? = dueCards().let { due -> if (id == null) due.firstOrNull() else due.firstOrNull { it.id == id } }
}

/** Guess-the-move rounds; the engine's answer stays inside [SocraticRounds] until the guess is confirmed. */
class LocalSocratic(
    searches: Searches,
    private val reviews: LocalReviews,
    private val deck: LocalDeck,
    private val settings: SettingsStore,
) : SocraticCoach {
    private val rounds = SocraticRounds(searches)

    override suspend fun start(source: SocraticSource): SocraticRound {
        val (fen, label) = when (source) {
            is SocraticSource.FromFen -> source.fen to "Your position"
            is SocraticSource.FromReview -> {
                val mistakes = reviews.reviewed(source.reviewId).second.filter { it.isMistake }
                val ply = (if (source.ply != null) mistakes.firstOrNull { it.ply == source.ply } else mistakes.maxWithOrNull(compareBy({ it.loss }, { -it.ply })))
                    ?: throw IllegalArgumentException("Choose a reviewed mistake or blunder")
                ply.fenBefore to "From your game, move ${(ply.ply + 1) / 2}"
            }
            is SocraticSource.FromCard -> {
                val card = deck.dueCard(source.cardId) ?: throw IllegalArgumentException("No card is due right now")
                card.fen to card.source
            }
        }
        return SocraticRound(rounds.start(fen), fen, label)
    }

    override suspend fun hint(handleId: String): Hint =
        rounds.hint(handleId, settings.settings.value.defaultLevel.name.lowercase()).let { h ->
            Hint(h.level, listOf("Theme", "Piece", "Destination file")[h.level - 1], h.text, h.highlight.map(::squareIndex), h.scoreCap)
        }

    override suspend fun guess(handleId: String, uci: String): GuessResult = rounds.guess(handleId, uci).let { g ->
        GuessResult(g.move.core(), g.rank, g.loss, checkNotNull(Codes.classification(g.classification)), g.score, g.accepted, g.hintsUsed, g.scoreCap, g.bestMove.core(), g.lines.map { it.core() })
    }
}
