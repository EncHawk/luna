package app.luna.chess.core.fake

import app.luna.chess.core.Card
import app.luna.chess.core.CardState
import app.luna.chess.core.DailyPhase
import app.luna.chess.core.DailyPuzzle
import app.luna.chess.core.DailyPuzzles
import app.luna.chess.core.DailySet
import app.luna.chess.core.DailyState
import app.luna.chess.core.DeckRepository
import app.luna.chess.core.FollowedPlayer
import app.luna.chess.core.GameSite
import app.luna.chess.core.GameSource
import app.luna.chess.core.PuzzleReason
import app.luna.chess.core.ReviewRepository
import app.luna.chess.core.ThemeMemory
import app.luna.chess.core.model.ThemeTag
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * Follows any name except [UNKNOWN]. Its "new games" are the sample games: they are really reviewed by the fake
 * reviewer and become cards of [deck], so grading a puzzle there is what marks it solved here.
 */
class FakeDailyPuzzles(
    private val reviews: ReviewRepository,
    private val deck: DeckRepository,
    private val scope: CoroutineScope,
    private val stepMillis: Long,
    private val clock: () -> Long = System::currentTimeMillis,
) : DailyPuzzles {
    override val state = MutableStateFlow(DailyState())
    /** Every fetch fails, like a phone without internet. */
    var offline = false

    private val fetched = HashSet<String>()
    private val fresh = HashSet<String>()
    private val set = LinkedHashMap<String, DailyPuzzle>()
    private var day = -1L
    private var running: Job? = null

    override suspend fun follow(site: GameSite, username: String) {
        delay(stepMillis * 5)
        if (offline) throw IOException("No internet connection")
        require(!username.equals(UNKNOWN, ignoreCase = true)) { "No player called $username on ${site.label}" }
        state.update { it.copy(players = it.players + FollowedPlayer(site, username)) }
        start()
    }

    override suspend fun unfollow(player: FollowedPlayer) =
        state.update { s -> s.copy(players = s.players.filterNot { it.site == player.site && it.username == player.username }) }

    override suspend fun sync() = start().join()

    override suspend fun syncIfDue() {
        val last = state.value.lastSyncMillis
        if (state.value.players.isNotEmpty() && (last == null || clock() - last > DailyPuzzles.SYNC_EVERY_MILLIS)) sync()
    }

    @Synchronized private fun start(): Job = running?.takeIf { it.isActive } ?: scope.launch { fetch() }.also { running = it }

    private suspend fun fetch() {
        if (state.value.players.isEmpty()) return
        state.update { it.copy(phase = DailyPhase.FETCHING, gamesDone = 0, gamesTotal = 0) }
        delay(stepMillis * 10)
        if (offline) {
            state.update { s -> s.copy(phase = DailyPhase.IDLE, players = s.players.map { it.copy(error = "No internet connection") }) }
            return
        }
        val games = reviews.games.value.filter { it.source == GameSource.SAMPLE && fetched.add(it.id) }
        var made = 0
        state.update { it.copy(phase = DailyPhase.ANALYSING, gamesTotal = games.size) }
        for (game in games) {
            val review = reviews.startReview(game.id)
            reviews.review(review).collect()
            val before = deck.dueCards().map { it.id }.toSet()
            made += deck.makeCardsFromReview(review).created
            fresh += deck.dueCards().map { it.id } - before
            state.update { it.copy(gamesDone = it.gamesDone + 1) }
        }
        val now = clock()
        state.update { s ->
            s.copy(phase = DailyPhase.IDLE, lastSyncMillis = now, newGames = games.size, newPuzzles = made, players = s.players.map { it.copy(lastSyncMillis = now, error = null) })
        }
    }

    override suspend fun today(): DailySet {
        val today = clock() / DAY
        if (today != day) { day = today; set.clear() }
        if (state.value.players.isNotEmpty() || fresh.isNotEmpty()) deck.dueCards().filter { it.id !in set }.take(DailyPuzzles.PUZZLES_PER_DAY - set.size).forEach { set[it.id] = DailyPuzzle(it, reason(it)) }
        for ((id, p) in set.entries.toList()) {
            val card = deck.card(id) ?: continue
            // The deck moves a card's due time when it is graded; only the first answer of the day counts.
            if (p.solved == null && card.dueAtMillis != p.card.dueAtMillis) set[id] = p.copy(solved = card.state == CardState.REVIEW)
        }
        val answered = DailySet(set.values.toList())
        state.update { it.copy(streakDays = if (answered.answered > 0) 1 else 0) }
        return answered
    }

    private fun reason(card: Card) = when {
        card.id in fresh -> PuzzleReason.NEW_GAME
        ThemeTag.IGNORED_THREAT in card.tags -> PuzzleReason.REPEATED
        ThemeTag.MISSED_MATE in card.tags -> PuzzleReason.WEAK_THEME
        else -> PuzzleReason.DUE
    }

    override suspend fun memory(): List<ThemeMemory> {
        val answers = set.values.filter { it.solved != null }.flatMap { p -> p.card.tags.map { it to (p.solved == true) } }.groupBy({ it.first }, { it.second })
        return deck.stats.value.byTag.map { (tag, mistakes) ->
            val a = answers[tag].orEmpty()
            ThemeMemory(tag, mistakes, a.size, a.count { it }, improving = null)
        }.sortedWith(compareBy<ThemeMemory> { if (it.attempts == 0) 1.0 else it.correct.toDouble() / it.attempts }.thenByDescending { it.mistakes })
    }

    companion object {
        const val UNKNOWN = "nobody"
        private const val DAY = 86_400_000L
    }
}
