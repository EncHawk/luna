package app.luna.chess.services

import app.luna.chess.coach.WinProb
import app.luna.chess.coach.analysis.AnalysisResult
import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.facts.Classify
import app.luna.chess.coach.json.JsJson
import app.luna.chess.coach.pgn.ParsedGame
import app.luna.chess.coach.pgn.Pgn
import app.luna.chess.coach.review.Accuracy
import app.luna.chess.coach.review.AccuracyPly
import app.luna.chess.coach.review.GameAccuracy
import app.luna.chess.coach.training.ReviewedPly
import app.luna.chess.core.Game
import app.luna.chess.core.GameSource
import app.luna.chess.core.GameSummary
import app.luna.chess.core.Review
import app.luna.chess.core.ReviewInfo
import app.luna.chess.core.ReviewOptions
import app.luna.chess.core.ReviewPly
import app.luna.chess.core.ReviewRepository
import app.luna.chess.core.ReviewStatus
import app.luna.chess.core.SettingsStore
import app.luna.chess.core.model.Side
import app.luna.chess.data.json.Json
import app.luna.chess.data.store.Codes
import app.luna.chess.data.store.GamesStore
import app.luna.chess.data.store.ReviewsStore
import app.luna.chess.data.store.StoredReview
import app.luna.chess.data.store.StoredReviewPly
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Games and reviews in SQLite (port of server/review/job.ts and the import handlers). A review runs in [scope], so
 * leaving its screen does not stop it; every finished move is stored, and a review cut short by the system goes on
 * from the last stored move the next time it is opened.
 */
class LocalReviews(
    private val games_: () -> GamesStore,
    private val reviews_: () -> ReviewsStore,
    private val searches: Searches,
    private val online: OnlineGames,
    private val settings: SettingsStore,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
) : ReviewRepository {
    private val library get() = games_()
    private val store get() = reviews_()
    private val _games = MutableStateFlow<List<GameSummary>>(emptyList())
    override val games: StateFlow<List<GameSummary>> = _games.asStateFlow()

    private class Running(val state: MutableStateFlow<Review>, val depth: Int, val onPhone: Boolean = false) { var job: Job? = null; @Volatile var paused = false }
    private val running = HashMap<String, Running>()
    private val lock = Mutex()
    /** Reviews a screen asked for since the start; one of them may still be open. */
    private val opened = HashSet<String>()

    /** One change of [_games] at a time: a list read before a game was stored must not replace the one that has it. */
    private val listing = Mutex()

    /** After [listing]: another thread can run this before the constructor is done. */
    init { scope.launch { refresh() } }

    /** Games played here have a limit of their own, or hundreds of fetched ones would push them out. */
    private suspend fun refresh() = listing.withLock {
        withContext(io) { _games.value = (library.list(LIBRARY_LIMIT) + library.list(LIBRARY_LIMIT, source = GameSource.LOCAL)).distinctBy { it.id } }
    }

    // ---- Import ----

    internal suspend fun save(found: List<Imported>): List<GameSummary> = withContext(io) {
        found.map { library.save(it.game, it.source, it.sourceId, it.side).summary }.also { refresh() }
    }

    override suspend fun importPgn(pgn: String, side: Side?): List<GameSummary> =
        save(withContext(io) { Pgn.parsePgnText(pgn) }.map { Imported(it, GameSource.PGN, Pgn.dedupeKey(it), side) })

    /** Called after every move, so it changes one entry of the list instead of reading hundreds of games again. */
    override suspend fun savePlayed(id: String?, pgn: String, side: Side): GameSummary = listing.withLock {
        val saved = withContext(io) { library.savePlayed(id, Pgn.parsePgnText(pgn).single(), side) }.summary
        _games.update { all ->
            val at = all.indexOfFirst { it.id == saved.id }
            if (at < 0) listOf(saved) + all else all.toMutableList().also { it[at] = saved.copy(reviewId = all[at].reviewId, reviewStatus = all[at].reviewStatus) }
        }
        saved
    }

    override suspend fun importLichess(usernameOrUrl: String, max: Int, side: Side?): List<GameSummary> = save(online.lichess(usernameOrUrl.trim(), max, side))

    override suspend fun importChessCom(username: String, year: Int, month: Int, side: Side?): List<GameSummary> = save(online.chessCom(username.trim(), year, month, side))

    override suspend fun game(gameId: String): Game? = withContext(io) { library.get(gameId) }

    override suspend fun deleteGame(gameId: String) {
        lock.withLock { running.values.filter { it.state.value.gameId == gameId } }.forEach { it.job?.cancel(); it.job?.join() }
        withContext(io) { library.remove(gameId) }
        refresh()
    }

    // ---- Reviews ----

    override suspend fun startReview(gameId: String, options: ReviewOptions): String = start(gameId, options) {}

    /** [startReview] that tells [created] the id when it had to make a new review, before the analysis begins. */
    internal suspend fun start(gameId: String, options: ReviewOptions, created: (String) -> Unit): String = lock.withLock {
        withContext(io) {
            val game = library.get(gameId) ?: throw IllegalArgumentException("That game is no longer on this phone")
            require(game.plies.isNotEmpty()) { "This game has no moves to review" }
            val s = settings.settings.value
            val depth = options.depth ?: s.reviewDepth
            val multiPv = options.multiPv ?: s.multiPv
            // A finished review at least this deep is reused, or the same one when it is not finished: a quick review must
            // not wait for a deep one that is still going. A failed or cancelled one starts over.
            val known = store.forGame(gameId)
            (known.filter { it.status == ReviewStatus.DONE && it.depth >= depth && it.multiPv >= multiPv }.maxByOrNull { it.depth }
                ?: known.firstOrNull { (it.status == ReviewStatus.QUEUED || it.status == ReviewStatus.RUNNING) && it.depth == depth && it.multiPv == multiPv })
                ?.let { return@withContext it.id }
            store.create(gameId, game.plies.size, depth, multiPv, options.side ?: game.summary.side).also(created).also { launchReview(store.get(it)!!, game, options.onPhone) }
        }
    }.also { refresh() }

    override suspend fun reviewsOf(gameId: String): List<ReviewInfo> = lock.withLock {
        withContext(io) { store.forGame(gameId) }.map { ReviewInfo(it.id, it.status, it.depth, it.multiPv, active = it.id in running, done = it.done) }
    }

    /** Returns when no shallower review of the same game is running: the phone finishes the quick one first. */
    private suspend fun afterQuicker(gameId: String, depth: Int) {
        while (true) (lock.withLock { running.values.firstOrNull { it.depth < depth && it.state.value.gameId == gameId } }?.job ?: return).join()
    }

    /** Call with [lock] held. */
    private fun launchReview(stored: StoredReview, game: Game, onPhone: Boolean = false): Running {
        running[stored.id]?.let { return it }
        val r = Running(MutableStateFlow(toCore(stored)), stored.depth, onPhone)
        running[stored.id] = r
        r.job = scope.launch(io) {
            try { run(stored, game, r) } catch (e: CancellationException) {
                withContext(NonCancellable) { runCatching { refresh() } } // the list must not go on saying that it runs
                throw e
            } finally { withContext(NonCancellable) { lock.withLock { running.remove(stored.id) } } }
            refresh() // the games list opens the best finished review, which may be this one now
        }
        return r
    }

    private suspend fun run(stored: StoredReview, game: Game, running: Running) {
        val id = stored.id
        val live = running.state
        val done = stored.plies.mapTo(ArrayList()) { AccuracyPly(Color.of(Codes.side(it.color)), accuracyOf(it)) }
        fun finish(status: ReviewStatus, error: String? = null) {
            val a = Accuracy.gameAccuracy(done)
            store.update(id, status, a.white, a.black, error)
            live.update { it.copy(status = status, accuracyWhite = a.white, accuracyBlack = a.black, error = error) }
        }
        try {
            finish(ReviewStatus.RUNNING)
            var before = stored.plies.lastOrNull()?.let { AnalysisJson.decode(Json.parse(it.plyJson).asObject()["afterAnalysis"]) }
            val left = game.plies.drop(stored.plies.size)
            val moves = left.iterator()
            // The whole rest of the game in one go: the cloud searches many positions at once.
            val fens = (if (before == null) listOf(game.initialFen) else emptyList()) + left.map { it.fenAfter }
            val turn = suspend { afterQuicker(stored.gameId, stored.depth) }
            val results = if (running.onPhone) searches.gameOnPhone(fens, stored.depth, stored.multiPv, turn) else searches.game(fens, stored.depth, stored.multiPv, turn)
            results.collect { after ->
                val previous = before
                before = after
                if (previous == null) { live.update { it.copy(startLines = after.lines.map { l -> l.core() }) }; return@collect }
                val ply = reviewPly(moves.next(), previous, after)
                done += AccuracyPly(Color.of(Codes.side(ply.color)), accuracyOf(ply))
                val a: GameAccuracy = Accuracy.gameAccuracy(done)
                store.addPly(id, ply, a.white, a.black)
                live.update { it.copy(done = done.size, plies = it.plies + toCore(ply), accuracyWhite = a.white, accuracyBlack = a.black) }
            }
            finish(ReviewStatus.DONE)
        } catch (e: CancellationException) {
            finish(if (running.paused) ReviewStatus.QUEUED else ReviewStatus.CANCELLED)
            throw e
        } catch (e: Exception) {
            finish(ReviewStatus.FAILED, e.message ?: "The review stopped")
        }
    }

    override fun review(reviewId: String): Flow<Review> = follow(reviewId, onScreen = true)

    internal fun follow(reviewId: String, onScreen: Boolean): Flow<Review> = flow {
        val live = lock.withLock {
            if (onScreen) opened += reviewId
            running[reviewId] ?: withContext(io) {
                val stored = store.get(reviewId) ?: throw IllegalArgumentException("That review is no longer on this phone")
                if (stored.status == ReviewStatus.QUEUED || stored.status == ReviewStatus.RUNNING) {
                    launchReview(stored, library.get(stored.gameId) ?: throw IllegalArgumentException("That game is no longer on this phone"))
                } else Running(MutableStateFlow(toCore(stored)), stored.depth)
            }
        }
        emitAll(live.state.transformWhile { emit(it); it.running })
    }

    override suspend fun getReview(reviewId: String): Review? =
        lock.withLock { running[reviewId] }?.state?.value ?: withContext(io) { store.get(reviewId)?.let(::toCore) }

    private data class Searched(val fen: String, val depth: Int, val multiPv: Int)
    /** Positions of side lines: the one after a move is the one before the next. */
    private val searched = object : LinkedHashMap<Searched, AnalysisResult>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Searched, AnalysisResult>?) = size > 200
    }

    override suspend fun gradeMove(reviewId: String, fen: String, uci: String): ReviewPly = withContext(io) {
        val stored = store.get(reviewId) ?: throw IllegalArgumentException("That review is no longer on this phone")
        val position = Position.fromStrictFen(fen)
        val move = requireNotNull(position.legalMoves().firstOrNull { it.uci == uci }) { "That move is not legal" }
        val next = position.play(uci).fen()
        fun key(f: String) = Searched(f, stored.depth, stored.multiPv)
        fun known(f: String) = synchronized(searched) { searched[key(f)] }
            ?: stored.plies.firstOrNull { it.fenBefore == f }?.let { AnalysisJson.decode(it.analysisJson) }
            ?: stored.plies.lastOrNull()?.takeIf { it.fenAfter == f }?.let { AnalysisJson.decode(Json.parse(it.plyJson).asObject()["afterAnalysis"]) }
        val found = listOf(fen, next).associateWith(::known).toMutableMap()
        val missing = found.filterValues { it == null }.keys.toList()
        // Together, since the cloud searches both at once.
        if (missing.isNotEmpty()) missing.zip(searches.game(missing, stored.depth, stored.multiPv).toList()).forEach { (f, r) ->
            found[f] = r
            synchronized(searched) { searched[key(f)] = r }
        }
        toCore(reviewPly(app.luna.chess.core.GamePly(0, uci, move.san, fen, next), found.getValue(fen)!!, found.getValue(next)!!))
    }

    override suspend fun cancelReview(reviewId: String) {
        val job = lock.withLock { running[reviewId] }?.job ?: return
        job.cancel(); job.join()
    }

    /** Stops a review nobody is watching, but keeps what it has: starting or opening it again goes on from there. */
    internal suspend fun pauseReview(reviewId: String) {
        val r = lock.withLock { running[reviewId] } ?: return
        if (r.state.subscriptionCount.value > 0) return
        r.paused = true
        r.job?.cancel(); r.job?.join()
    }

    /** Deletes reviews that are neither running nor opened on a screen since the start; their games stay. */
    internal suspend fun dropReviews(ids: List<String>) {
        // One that just ended shows its result a moment before it leaves [running].
        ids.forEach { id -> lock.withLock { running[id] }?.takeIf { !it.state.value.running }?.job?.join() }
        val dropped = lock.withLock { ids.filter { it !in running && it !in opened }.onEach { withContext(io) { store.remove(it) } } }
        if (dropped.isNotEmpty()) refresh()
    }

    /** A tiny search that no cache can answer: [move] makes the position a new one. False when reviews cannot run now. */
    internal suspend fun engineWorks(move: Long): Boolean = try {
        searches.review("4k3/8/8/8/8/8/4P3/4K3 w - - 0 ${1 + move % 9000}", 1, 1); true
    } catch (e: CancellationException) { throw e } catch (_: Exception) { false }

    /** What card creation needs; only a finished review has it. */
    internal suspend fun reviewed(reviewId: String): Pair<StoredReview, List<ReviewedPly>> = withContext(io) {
        val stored = store.get(reviewId) ?: throw IllegalArgumentException("That review is no longer on this phone")
        stored to stored.plies.map(::reviewedPly)
    }

    internal companion object {
        const val LIBRARY_LIMIT = 500

        private fun accuracyOf(p: StoredReviewPly) = WinProb.moveAccuracy(p.loss)

        fun reviewPly(entry: app.luna.chess.core.GamePly, before: AnalysisResult, after: AnalysisResult): StoredReviewPly {
            val position = Position.fromStrictFen(entry.fenBefore)
            val move = position.legalMoves().first { it.uci == entry.uci }
            val best = checkNotNull(before.lines.firstOrNull()) { "A game cannot continue after a terminal position" }.move
            val c = Classify.classifyAnalysis(before, after, move, position.turn)
            val tags = if ("missed_mate" in c.flags) listOf("missed_mate") else if (c.loss >= 5) listOf("positional") else emptyList()
            // The desktop's ReviewPly, so a copied database reads the same on both.
            val json = linkedMapOf(
                "ply" to entry.ply, "uci" to entry.uci, "san" to entry.san, "fenBefore" to entry.fenBefore, "fenAfter" to entry.fenAfter,
                "color" to position.turn, "move" to move, "winBefore" to c.winBefore, "winAfter" to c.winAfter, "loss" to c.loss,
                "classification" to c.classification, "flags" to c.flags, "accuracy" to WinProb.moveAccuracy(c.loss), "bestMove" to best,
                "tags" to tags, "analysis" to before, "afterAnalysis" to after,
            )
            return StoredReviewPly(
                entry.ply, position.turn.side(), entry.fenBefore, entry.fenAfter, entry.uci, entry.san, c.winBefore, c.winAfter, c.loss, c.classification,
                JsJson.stringify(c.flags), best.uci, AnalysisJson.encode(before), JsJson.stringify(tags), JsJson.stringify(json),
            )
        }

        fun reviewedPly(p: StoredReviewPly): ReviewedPly {
            val o = Json.parse(p.plyJson).asObject()
            return ReviewedPly(p.ply, p.color.color(), p.fenBefore, p.uci, AnalysisJson.move(o["move"]), AnalysisJson.move(o["bestMove"]), p.loss, p.classification,
                o["flags"].strings(), AnalysisJson.decode(o["analysis"]), AnalysisJson.decode(o["afterAnalysis"]))
        }

        fun toCore(p: StoredReviewPly): ReviewPly {
            val r = reviewedPly(p)
            return ReviewPly(
                ply = p.ply, side = p.color, san = p.san, winBefore = p.winBefore, winAfter = p.winAfter, loss = p.loss,
                classification = checkNotNull(Codes.classification(p.classification)), bestMove = r.bestMove.core(), missedMate = "missed_mate" in r.flags,
                tags = Json.parse(p.tagsJson).strings().mapNotNull(Codes::tag), lines = r.afterAnalysis.lines.map { it.core() }, score = r.afterAnalysis.coreScore(),
            )
        }

        fun toCore(s: StoredReview): Review = Review(
            id = s.id, gameId = s.gameId, status = s.status, done = s.plies.size, total = s.total, accuracyWhite = s.accuracyWhite, accuracyBlack = s.accuracyBlack,
            plies = s.plies.map(::toCore), startLines = s.plies.firstOrNull()?.let { AnalysisJson.decode(it.analysisJson).lines.map { l -> l.core() } }.orEmpty(), error = s.error, depth = s.depth, multiPv = s.multiPv,
        )
    }
}

/** A game to store; [sourceId] keeps a second import of the same game from making a copy. */
class Imported(val game: ParsedGame, val source: GameSource, val sourceId: String, val side: Side?)
