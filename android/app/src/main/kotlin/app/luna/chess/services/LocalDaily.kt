package app.luna.chess.services

import android.util.Log
import app.luna.chess.coach.pgn.ParsedGame
import app.luna.chess.coach.pgn.Pgn
import app.luna.chess.core.DailyPhase
import app.luna.chess.core.DailyPuzzle
import app.luna.chess.core.DailyPuzzles
import app.luna.chess.core.DailySet
import app.luna.chess.core.DailyState
import app.luna.chess.core.FollowedPlayer
import app.luna.chess.core.GameSite
import app.luna.chess.core.PuzzleReason
import app.luna.chess.core.ReviewOptions
import app.luna.chess.core.ReviewStatus
import app.luna.chess.core.SettingsStore
import app.luna.chess.core.ThemeMemory
import app.luna.chess.core.model.Side
import app.luna.chess.data.store.CardsStore
import app.luna.chess.data.store.DailyCursor
import app.luna.chess.data.store.DailyGame
import app.luna.chess.data.store.DailyGameState
import app.luna.chess.data.store.DailyPlayer
import app.luna.chess.data.store.DailyStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.UnknownHostException
import java.time.ZoneId

/** What the daily puzzles need from Android. */
interface DailyHost {
    /** Asks the system to run the sync about every hour, or stops asking. */
    fun keepScheduled(on: Boolean)
    fun puzzlesReady(count: Int)
    /** The phone is so warm that the analysis should wait. */
    val tooHot: Boolean
}

/**
 * [DailyPuzzles] over SQLite, the public game lists and Stockfish. A sync runs in [scope], one at a time, whoever
 * asked for it. Each step is stored when it is done (games with how far the account was read, reviews move by move,
 * a game's mistakes together with its cards), so a sync that was cut short goes on where it stopped.
 */
class LocalDaily(
    private val store_: () -> DailyStore,
    private val cards_: () -> CardsStore,
    private val reviews: LocalReviews,
    private val deck: LocalDeck,
    private val searches: Searches,
    private val feed: DailyFeed,
    private val settings: SettingsStore,
    private val host: DailyHost,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    /** Runs after new games were analysed: the opening memory reads them too. */
    private val scanGames: suspend () -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) : DailyPuzzles {
    private val store get() = store_()
    private val mistakes = DailyMistakes(reviews, searches)
    private val _state = MutableStateFlow(DailyState())
    override val state: StateFlow<DailyState> = _state.asStateFlow()

    /** [wanted]: someone using the app asked for it, so the end of a background job does not stop it. */
    private class Run(val job: Job) { @Volatile var wanted = false }
    private val starting = Mutex()
    @Volatile private var current: Run? = null
    private val choosing = Mutex()
    private val reading = Mutex()

    init {
        scope.launch {
            guarded { refresh(); host.keepScheduled(_state.value.players.isNotEmpty()) }
            // An answer changes the deck's numbers; the first one of a day also makes the streak longer.
            deck.stats.collect { guarded { refresh() } }
        }
    }

    /** Nothing here may bring the app down: a sync that fails is tried again. Names of players stay out of the log. */
    private suspend fun guarded(block: suspend () -> Unit) = try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) {
        Log.w("LunaDaily", "Stopped by ${e.javaClass.simpleName}")
        Unit
    }

    /** For calls whose failure the screen shows as it is: storage trouble in plain words, never the database's own. */
    private suspend fun <T> stored(failure: String, block: suspend () -> T): T = try { withContext(io) { block() } } catch (e: CancellationException) { throw e } catch (e: Exception) {
        throw IllegalStateException(failure, e)
    }

    /** One at a time, or a slow reader could put back what a newer one has replaced. */
    private suspend fun refresh() = reading.withLock { withContext(io) { read() } }

    private fun read() {
        val players = store.players()
        val last = store.lastSync()
        val streak = DailyRules.streak(store.answers().map { it.at }, now(), zone())
        _state.update {
            it.copy(
                players = players.mapNotNull { p -> site(p)?.let { s -> FollowedPlayer(s, p.username, p.syncedAt, p.error) } },
                lastSyncMillis = players.mapNotNull { p -> p.syncedAt }.maxOrNull(),
                newGames = last?.newGames ?: 0, newPuzzles = last?.newPuzzles ?: 0, streakDays = streak,
            )
        }
    }

    private fun site(p: DailyPlayer) = GameSite.entries.firstOrNull { it.name == p.site }

    // ---- Following ----

    override suspend fun follow(site: GameSite, username: String) {
        val (where, name) = DailyFeed.parse(site, username)
        if (stored(NOT_SAVED) { store.player(where.name, name.lowercase()) }?.followed != true) {
            val busy = stored(NOT_SAVED) { store.players().any { it.site == where.name && now() < (it.waitUntil ?: 0) } }
            if (busy) throw IOException(pause(where))
            val spelled = try { feed.account(where, name) } catch (e: IOException) { throw IOException(plain(where, e), e) }
            stored(NOT_SAVED) { store.follow(where.name, spelled); refresh() }
            host.keepScheduled(true)
        }
        // A running sync may be past the fetching already, so the new account gets its own.
        scope.launch { current?.job?.join(); syncIfDue() }
    }

    override suspend fun unfollow(player: FollowedPlayer) {
        stored(NOT_SAVED) { store.unfollow(player.site.name, player.username.lowercase()); refresh() }
        if (_state.value.players.isEmpty()) host.keepScheduled(false)
    }

    // ---- Syncing ----

    override suspend fun sync() = run(everyone = true, wanted = true)

    override suspend fun syncIfDue() = guarded { if (unfinished()) run(everyone = false, wanted = true) }

    /** The background job's sync. Returns whether something is left for a later run. */
    suspend fun syncInBackground(): Boolean {
        var left = true
        guarded { if (unfinished()) run(everyone = false, wanted = false); left = unfinished() }
        return left
    }

    /** The system wants its job to end: stops the job's sync, unless someone in the app is waiting for it. */
    fun stopBackground() { current?.takeIf { !it.wanted }?.job?.cancel() }

    private suspend fun unfinished(): Boolean = withContext(io) {
        store.players().any { DailyRules.isDue(it.syncedAt, it.waitUntil, it.retryAt, now()) } || store.pending().isNotEmpty()
    }

    private suspend fun run(everyone: Boolean, wanted: Boolean) {
        val run = starting.withLock {
            (current?.takeIf { it.job.isActive } ?: Run(scope.launch(io) { work(everyone) }).also { current = it }).also { if (wanted) it.wanted = true }
        }
        run.job.join()
    }

    private suspend fun work(everyone: Boolean) {
        try {
            guarded { if (fetch(everyone) or analyse()) finish() }
        } finally {
            withContext(NonCancellable) {
                guarded { refresh() }
                _state.update { it.copy(phase = DailyPhase.IDLE) } // last: whoever sees it finds the final numbers
            }
        }
    }

    /** True when at least one account was read. */
    private suspend fun fetch(everyone: Boolean): Boolean {
        val players = store.players()
        val share = maxOf(DailyRules.GAMES_PER_SYNC / maxOf(1, players.size), DailyRules.MIN_GAMES_PER_PLAYER)
        var read = false
        for (listed in players) {
            // Read again: it may be unfollowed by now, or its site may have asked for a pause.
            val p = store.player(listed.site, listed.player)?.takeIf { it.followed } ?: continue
            val site = site(p) ?: continue
            val at = now()
            if (at < (p.waitUntil ?: 0) || !everyone && !DailyRules.isDue(p.syncedAt, p.waitUntil, p.retryAt, at)) continue
            _state.update { it.copy(phase = DailyPhase.FETCHING, gamesDone = 0, gamesTotal = 0) }
            try {
                fetch(p, site, share)
                store.synced(p, at)
                read = true
            } catch (e: IOException) {
                val code = (e as? SiteException)?.code
                when (code) {
                    429 -> store.siteBusy(p.site, plain(site, e), at + ((e as SiteException).retryAfterMillis ?: PAUSE))
                    in DailyFeed.GONE -> store.fetchFailed(p, plain(site, e), retryAt = at + DailyRules.GONE_MILLIS)
                    else -> store.fetchFailed(p, plain(site, e))
                }
            }
            refresh()
        }
        return read
    }

    private fun pause(site: GameSite) = "${site.label} asks for a pause. Try again in a few minutes."

    private fun plain(site: GameSite, e: IOException): String {
        val code = (e as? SiteException)?.code
        val causes = generateSequence<Throwable>(e) { it.cause }
        return when {
            code == 429 -> pause(site)
            code in DailyFeed.GONE -> "${site.label} no longer has a player with that name."
            code != null -> "${site.label} has a problem right now ($code). Luna will try again."
            causes.any { it is UnknownHostException } -> "No internet connection"
            causes.any { it is IllegalArgumentException } -> "${site.label} sent an answer Luna cannot read. Luna will try again."
            else -> "${site.label} did not answer. Luna will try again."
        }
    }

    private suspend fun fetch(p: DailyPlayer, site: GameSite, share: Int) {
        val seen = store.seen(p)
        val top = p.cursor.newestAt
        if (top == null) {
            val first = feed.games(site, p.username, null, null, minOf(DailyRules.FIRST_GAMES, share), seen)
            return save(p, site, first.games, DailyCursor(first.newest))
        }
        val late = feed.finishedLate(site, p.username, startedBefore = top, endedSince = p.syncedAt ?: top, seen)
        save(p, site, late, p.cursor)
        val taken = seen + late.map { it.sourceId }
        val new = feed.games(site, p.username, top, null, share, taken)
        val newest = maxOf(top, new.newest ?: top)
        // More than fits: the games between the last sync and the oldest one taken now join the backlog.
        val cursor = if (new.more) DailyCursor(newest, p.cursor.backlogFrom ?: top, new.oldest) else p.cursor.copy(newestAt = newest)
        save(p, site, new.games, cursor)
        val room = share - new.games.size
        if (room > 0 && cursor.backlogTo != null) {
            val old = feed.games(site, p.username, cursor.backlogFrom, cursor.backlogTo, room, taken + new.games.map { it.sourceId })
            save(p, site, old.games, if (old.more) cursor.copy(backlogTo = old.oldest ?: cursor.backlogTo) else DailyCursor(newest))
        }
    }

    private suspend fun save(p: DailyPlayer, site: GameSite, games: List<Played>, cursor: DailyCursor) {
        class Read(val from: Played, val game: ParsedGame?, val side: Side?, val note: String?)
        val read = games.map { g ->
            val game = if (g.standard) runCatching { Pgn.parsePgnText(g.pgn).single() }.getOrNull() else null
            val side = OnlineGames.detectSide(g.white, g.black, p.username)
            val opponent = if (side == Side.WHITE) g.black else g.white
            Read(g, game, side, when {
                !g.standard -> "variant"
                game == null -> "unreadable"
                game.plies.size < DailyRules.MIN_PLIES -> "short"
                side == null || opponent.isBlank() || opponent == "?" || opponent.equals(p.username, true) -> "no opponent"
                else -> null
            })
        }
        val good = read.filter { it.note == null }
        // Stored first: if the process dies before the next line, the games are fetched again and found by their source id.
        val ids = if (good.isEmpty()) emptyList() else reviews.save(good.map { Imported(it.game!!, site.source, it.from.sourceId, it.side) }).map { it.id }
        val idOf = good.map { it.from.sourceId }.zip(ids).toMap()
        store.queue(p, read.map {
            DailyGame(p.site, p.player, it.from.sourceId, idOf[it.from.sourceId], it.side, it.from.endedAt, if (it.note == null) DailyGameState.PENDING else DailyGameState.SKIPPED, it.note)
        }, cursor)
    }

    /** True when every waiting game had its turn. */
    private suspend fun analyse(): Boolean {
        val games = store.pending()
        if (games.isEmpty()) return false
        _state.update { it.copy(phase = DailyPhase.ANALYSING, gamesDone = 0, gamesTotal = games.size) }
        for ((i, game) in games.withIndex()) {
            if (host.tooHot) return false
            if (store.player(game.site, game.player)?.followed == true && !analyse(game)) {
                store.players().filter { it.error == null }.forEach { store.setError(it, ENGINE_DOWN) }
                return false
            }
            _state.update { it.copy(gamesDone = i + 1) }
        }
        store.players().filter { it.error == ENGINE_DOWN }.forEach { store.setError(it, null) }
        return true
    }

    /** False when Stockfish itself does not work; a game that cannot be analysed is only counted against that game. */
    private suspend fun analyse(game: DailyGame): Boolean {
        val gameId = game.gameId
        val side = game.side
        if (gameId == null || side == null) { store.skip(game, "deleted", now()); return true }
        val quick = settings.settings.value.quickReview
        var made = game.reviewId
        try {
            // Not cancellable, or a review could be left running that nobody pauses.
            val id = withContext(NonCancellable) {
                reviews.start(gameId, ReviewOptions(if (quick) DailyRules.QUICK_REVIEW_DEPTH else DailyRules.REVIEW_DEPTH, 1, side)) { made = it; store.reviewMade(game, it) }
            }
            // An earlier try that could not be used any more.
            game.reviewId?.takeIf { it != made }?.let { reviews.dropReviews(listOf(it)) }
            val review = try { reviews.follow(id, onScreen = false).last() } catch (e: CancellationException) {
                withContext(NonCancellable) { reviews.pauseReview(id) }
                throw e
            }
            check(review.status == ReviewStatus.DONE) { "The review did not finish" }
            val found = mistakes.find(id, side, quick) { store.cardFens(it) }
            val at = now()
            store.finish(game, found, at) { DailyRules.lapse(it, at) }
            deck.refreshStats()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            made?.takeIf { reviews.getReview(it)?.status in BROKEN }?.let { reviews.dropReviews(listOf(it)) }
            if (reviews.game(gameId) == null) store.skip(game, "deleted", now())
            else if (!reviews.engineWorks(now())) return false
            else store.failed(game, DailyRules.MAX_ATTEMPTS, now())
        }
        return true
    }

    private suspend fun finish() {
        val result = store.finishSync(now())
        refresh()
        if (result.newPuzzles > 0) host.puzzlesReady(result.newPuzzles)
        if (result.newGames > 0) guarded { scanGames() }
        // Last, since the scan reads the reviews. The games, cards and mistakes stay.
        reviews.dropReviews(store.oldReviews(DailyRules.KEPT_REVIEWS))
    }

    // ---- Puzzles ----

    override suspend fun today(): DailySet = choosing.withLock {
        stored("Today's puzzles could not be read. Try again.") {
            // Right after a start nobody may have read the followed players yet, and the screen needs them with the set.
            refresh()
            val at = now()
            val zone = zone()
            val day = DailyRules.day(at, zone)
            val cards = store.cards().associateBy { it.card.id }
            val answered = LinkedHashMap<String, Boolean>().apply { store.answers(DailyRules.startOf(day, zone)).forEach { putIfAbsent(it.cardId, it.correct) } }
            val newLeft = cards_().newRemaining(at)
            val stored = store.set(day.toString())
            val shown = DailyRules.playable(stored.map { it.first }, cards, answered.keys, at, newLeft)
            val picks = DailyRules.pick(
                cards.values.toList(), stored.mapTo(HashSet()) { it.first }, answered.keys,
                room = maxOf(0, DailyPuzzles.PUZZLES_PER_DAY - shown.size),
                newLeft = newLeft - shown.count { it !in answered && cards.getValue(it).card.schedule.lastQuality == null },
                weakLeft = DailyRules.MAX_WEAK - stored.count { it.second == PuzzleReason.WEAK_THEME.name },
                weakest = memoryNow().firstOrNull { it.mistakes + it.attempts - it.correct > 0 }?.tag?.name?.lowercase(),
                now = at, dayEnd = DailyRules.startOf(day.plusDays(1), zone),
            )
            if (picks.isNotEmpty()) { store.extendSet(day.toString(), picks, at); deck.refreshStats() }
            val reasons = stored.toMap() + picks.associate { it.cardId to it.reason }
            DailySet((shown + picks.map { it.cardId }).mapNotNull { id ->
                deck.card(id)?.let { DailyPuzzle(it, PuzzleReason.valueOf(reasons.getValue(id)), answered[id]) }
            })
        }
    }

    private fun memoryNow() = DailyRules.memory(store.mistakeTags(), store.answers())

    override suspend fun memory(): List<ThemeMemory> = withContext(io) { memoryNow() }

    private companion object {
        const val PAUSE = 60_000L
        val BROKEN = setOf(ReviewStatus.FAILED, ReviewStatus.CANCELLED)
        const val NOT_SAVED = "Luna could not save that. Try again."
        const val ENGINE_DOWN = "Stockfish could not start, so the new games are waiting. Luna will try again."
    }
}
