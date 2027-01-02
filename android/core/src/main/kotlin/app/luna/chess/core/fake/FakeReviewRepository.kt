package app.luna.chess.core.fake

import app.luna.chess.core.Game
import app.luna.chess.core.GamePly
import app.luna.chess.core.GameSource
import app.luna.chess.core.GameSummary
import app.luna.chess.core.PgnResult
import app.luna.chess.core.Review
import app.luna.chess.core.ReviewInfo
import app.luna.chess.core.ReviewOptions
import app.luna.chess.core.ReviewPly
import app.luna.chess.core.ReviewRepository
import app.luna.chess.core.ReviewStatus
import app.luna.chess.core.Settings
import app.luna.chess.core.model.Classification
import app.luna.chess.core.model.Side
import app.luna.chess.core.model.ThemeTag
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.exp

/** In-memory games and reviews. Reviews are computed ply by ply with [FakeBrain] so progress is visible. */
class FakeReviewRepository internal constructor(
    private val chess: FakeChessGame,
    private val brain: FakeBrain,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    private val stepMillis: Long,
) : ReviewRepository {
    private val gameStore = LinkedHashMap<String, Game>()
    private val _games = MutableStateFlow<List<GameSummary>>(emptyList())
    override val games: StateFlow<List<GameSummary>> = _games.asStateFlow()
    private val reviews = MutableStateFlow<Map<String, Review>>(emptyMap())
    private val jobs = HashMap<String, Job>()
    private var counter = 0

    init {
        SampleData.GAMES.forEach { add(it.pgn, it.side, GameSource.SAMPLE, it.id) }
    }

    private fun add(pgn: String, side: Side?, source: GameSource, id: String? = null, warnings: List<String> = emptyList(), reviewId: String? = null, reviewStatus: ReviewStatus? = null): GameSummary {
        val parsed = chess.parsePgn(pgn)
        if (parsed is PgnResult.Error) throw IllegalArgumentException(parsed.message)
        parsed as PgnResult.Ok
        val h = parsed.headers
        val gameId = id ?: "g${++counter}"
        var fen = parsed.initialFen
        val plies = parsed.moves.mapIndexed { i, m -> GamePly(i + 1, m.uci, m.san, fen, m.fenAfter).also { fen = m.fenAfter } }
        val summary = GameSummary(
            id = gameId, source = source, white = h["White"] ?: "White", black = h["Black"] ?: "Black",
            result = h["Result"] ?: "*", whiteElo = h["WhiteElo"]?.toIntOrNull(), blackElo = h["BlackElo"]?.toIntOrNull(),
            playedAt = h["Date"], plyCount = plies.size, side = side, warnings = warnings, reviewId = reviewId, reviewStatus = reviewStatus,
        )
        synchronized(gameStore) { gameStore[gameId] = Game(summary, parsed.initialFen, plies, h) }
        _games.update { listOf(summary) + it.filterNot { g -> g.id == gameId } }
        return summary
    }

    /** Splits a multi-game PGN on each "[Event" that follows movetext. */
    private fun splitGames(pgn: String): List<String> =
        pgn.split(Regex("""\n\s*\n(?=\s*\[Event )""")).map { it.trim() }.filter { it.isNotEmpty() }

    override suspend fun importPgn(pgn: String, side: Side?): List<GameSummary> {
        delay(stepMillis * 2)
        require(pgn.length <= 1_048_576) { "PGN exceeds 1 MB" }
        return splitGames(pgn).map { add(it, side, GameSource.PGN) }
    }

    override suspend fun savePlayed(id: String?, pgn: String, side: Side): GameSummary {
        val old = id?.let(::gameNow)
        val same = old != null && old.plies.map { it.uci } == (chess.parsePgn(pgn) as PgnResult.Ok).moves.map { it.uci }
        val listed = games.value.firstOrNull { it.id == id }
        val reviewId = listed?.reviewId
        return add(pgn, side, GameSource.LOCAL, id.takeIf { old != null && (same || reviewId == null) }, reviewId = reviewId.takeIf { same }, reviewStatus = listed?.reviewStatus.takeIf { same })
    }

    override suspend fun importLichess(usernameOrUrl: String, max: Int, side: Side?): List<GameSummary> {
        delay(stepMillis * 8)
        require(usernameOrUrl.isNotBlank()) { "Enter a public username or game URL" }
        val user = usernameOrUrl.substringAfterLast('/').ifBlank { usernameOrUrl }
        return listOf(add(SampleData.OPERA.pgn.replace("Paul Morphy", user), side ?: Side.WHITE, GameSource.LICHESS,
            warnings = listOf("Offline sample: network import arrives with the real repository")))
    }

    override suspend fun importChessCom(username: String, year: Int, month: Int, side: Side?): List<GameSummary> {
        delay(stepMillis * 8)
        require(username.isNotBlank()) { "Enter a public username" }
        return listOf(add(SampleData.IMMORTAL.pgn.replace("Lionel Kieseritzky", username), side ?: Side.BLACK, GameSource.CHESSCOM,
            warnings = listOf("Offline sample for $year-${"%02d".format(month)}: network import arrives with the real repository")))
    }

    override suspend fun game(gameId: String): Game? = synchronized(gameStore) { gameStore[gameId] }

    internal fun gameNow(gameId: String): Game? = synchronized(gameStore) { gameStore[gameId] }
    internal fun reviewNow(reviewId: String): Review? = reviews.value[reviewId]

    override suspend fun deleteGame(gameId: String) {
        val removed = synchronized(gameStore) { gameStore.remove(gameId) } ?: return
        removed.summary.reviewId?.let { jobs.remove(it)?.cancel() }
        for (id in listOf("r-$gameId", "r-$gameId-quick")) { jobs.remove(id)?.cancel(); reviews.update { it - id } }
        _games.update { list -> list.filterNot { it.id == gameId } }
    }

    override suspend fun reviewsOf(gameId: String): List<ReviewInfo> =
        reviews.value.values.filter { it.gameId == gameId }.map { ReviewInfo(it.id, it.status, it.depth, it.multiPv, active = it.running, done = it.done) }

    override suspend fun getReview(reviewId: String): Review? = reviews.value[reviewId]

    override suspend fun startReview(gameId: String, options: ReviewOptions): String {
        val game = gameNow(gameId) ?: throw IllegalArgumentException("Unknown game $gameId")
        val depth = (options.depth ?: 16).coerceIn(Settings.REVIEW_DEPTH_RANGE)
        val multiPv = (options.multiPv ?: 3).coerceIn(Settings.MULTIPV_RANGE)
        val full = "r-$gameId"
        // As in the app, a quick review stands beside a full one and is not needed once that is finished.
        val id = if (depth > Settings.REVIEW_DEPTH_RANGE.first || multiPv > 1 || reviews.value[full]?.status == ReviewStatus.DONE) full else "$full-quick"
        val existing = reviews.value[id]
        if (existing != null && existing.status != ReviewStatus.CANCELLED && existing.status != ReviewStatus.FAILED) return id
        reviews.update { it + (id to Review(id, gameId, ReviewStatus.QUEUED, 0, game.plies.size, null, null, emptyList(), depth = depth, multiPv = multiPv)) }
        _games.update { list -> list.map { if (it.id == gameId) it.copy(reviewId = id, reviewStatus = ReviewStatus.QUEUED) else it } }
        jobs[id] = scope.launch(dispatcher) { run(id, game, depth, multiPv) }
        return id
    }

    private suspend fun run(id: String, game: Game, depth: Int, multiPv: Int) {
        val startLines = brain.lines(game.initialFen, multiPv, depth, jitter = false)
        reviews.update { it + (id to it.getValue(id).copy(status = ReviewStatus.RUNNING, startLines = startLines)) }
        val plies = ArrayList<ReviewPly>()
        for (gp in game.plies) {
            delay(stepMillis)
            plies += reviewPly(gp, depth, multiPv)
            reviews.update { it + (id to it.getValue(id).copy(done = plies.size, plies = plies.toList())) }
        }
        fun accuracy(side: Side): Double? {
            val own = plies.filter { it.side == side }
            if (own.isEmpty()) return null
            val avg = own.sumOf { it.loss } / own.size
            return (103.0 * exp(-0.045 * avg) - 3.0).coerceIn(0.0, 100.0)
        }
        reviews.update { it + (id to it.getValue(id).copy(status = ReviewStatus.DONE, accuracyWhite = accuracy(Side.WHITE), accuracyBlack = accuracy(Side.BLACK))) }
        listStatus(id, ReviewStatus.DONE)
    }

    private fun listStatus(id: String, status: ReviewStatus) = _games.update { list -> list.map { if (it.reviewId == id) it.copy(reviewStatus = status) else it } }

    private fun reviewPly(gp: GamePly, depth: Int, multiPv: Int): ReviewPly {
        val before = chess.view(gp.fenBefore)
        val mover = before.turn
        val ranked = brain.rank(before.fen)
        val best = ranked.first()
        val bestScore = best.score
        val afterScore = brain.score(gp.fenAfter)
        val winBefore = brain.winFor(bestScore, mover)
        val winAfter = brain.winFor(afterScore, mover)
        val loss = (winBefore - winAfter).coerceAtLeast(0.0)
        val classification = when {
            ranked.size == 1 -> Classification.ONLY_MOVE
            gp.uci == best.move.uci -> Classification.BEST
            loss < 8 -> Classification.GOOD
            loss < 14 -> Classification.INACCURACY
            loss < 25 -> Classification.MISTAKE
            else -> Classification.BLUNDER
        }
        val missedMate = bestScore.mate != null && (bestScore.mate > 0) == (mover == Side.WHITE) && afterScore.mate == null
        val afterLines = if (chess.view(gp.fenAfter).legalMoves.isEmpty()) emptyList() else brain.lines(gp.fenAfter, multiPv, depth, jitter = false)
        val tags = when {
            !classification.isError && !missedMate -> emptyList()
            missedMate -> listOf(ThemeTag.MISSED_MATE)
            afterLines.firstOrNull()?.move?.mate == true -> listOf(ThemeTag.KING_EXPOSED)
            afterLines.firstOrNull()?.move?.capture == true -> listOf(ThemeTag.HUNG_PIECE)
            best.move.capture -> listOf(ThemeTag.MISSED_TACTIC)
            else -> listOf(ThemeTag.POSITIONAL)
        }
        return ReviewPly(gp.ply, mover, gp.san, winBefore, winAfter, loss, classification, best.move, missedMate, tags, afterLines, afterScore)
    }

    override fun review(reviewId: String): Flow<Review> =
        reviews.map { it[reviewId] }.filterNotNull().transformWhile { emit(it); it.running }

    override suspend fun gradeMove(reviewId: String, fen: String, uci: String): ReviewPly {
        val r = reviews.value[reviewId] ?: throw IllegalArgumentException("Unknown review $reviewId")
        delay(stepMillis * 2)
        val after = requireNotNull(chess.play(fen, uci)) { "That move is not legal" }
        return reviewPly(GamePly(0, uci, after.lastMove!!.san, fen, after.fen), r.depth, r.multiPv)
    }

    override suspend fun cancelReview(reviewId: String) {
        jobs.remove(reviewId)?.cancel()
        reviews.update { m -> m[reviewId]?.let { m + (reviewId to it.copy(status = ReviewStatus.CANCELLED)) } ?: m }
        listStatus(reviewId, ReviewStatus.CANCELLED)
    }
}
