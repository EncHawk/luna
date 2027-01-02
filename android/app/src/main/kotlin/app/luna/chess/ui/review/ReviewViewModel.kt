package app.luna.chess.ui.review

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.luna.chess.core.BoardPrefs
import app.luna.chess.core.LastMoveRef
import app.luna.chess.core.Game
import app.luna.chess.core.Review
import app.luna.chess.core.ReviewInfo
import app.luna.chess.core.ReviewOptions
import app.luna.chess.core.ReviewPly
import app.luna.chess.core.ReviewStatus
import app.luna.chess.core.model.Line
import app.luna.chess.core.model.Move
import app.luna.chess.core.model.PositionView
import app.luna.chess.core.model.Score
import app.luna.chess.core.model.Side
import app.luna.chess.core.model.Squares
import app.luna.chess.core.tree.GameAt
import app.luna.chess.core.tree.MoveTree
import app.luna.chess.core.tree.gameAt
import app.luna.chess.di.AppContainer
import app.luna.chess.di.covers
import app.luna.chess.di.fullReview
import app.luna.chess.di.onPhoneOnly
import app.luna.chess.di.quickReview
import app.luna.chess.ui.common.BestMoves
import app.luna.chess.ui.luna.LunaChat
import app.luna.chess.ui.luna.LunaPosition
import app.luna.chess.ui.luna.LunaTopic
import app.luna.chess.ui.luna.LunaTopics
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What came of grading a side line's move. */
sealed interface SideGrade {
    data class Done(val ply: ReviewPly) : SideGrade
    data class Failed(val message: String) : SideGrade
}

/** A side line explored from a game ply. It is private to the screen; the stored review never changes. */
data class SideLine(
    val rootPly: Int, val tree: MoveTree, val current: Int,
    /** What the engine already said about [current]. */
    val lines: List<Line> = emptyList(),
    /** By the move's id in [tree]; a move that is missing here is being graded. */
    val grades: Map<Int, SideGrade> = emptyMap(),
) {
    val inSideLine: Boolean get() = current != MoveTree.ROOT
    fun graded(id: Int): ReviewPly? = (grades[id] as? SideGrade.Done)?.ply
    /** The move on the board first, then the newest. */
    val nextToGrade: Int? get() = current.takeIf { inSideLine && it !in grades } ?: tree.nodes.keys.filter { it != MoveTree.ROOT && it !in grades }.maxOrNull()
}

enum class ReviewSheet { LUNA, PGN }

object ReviewSections {
    const val SUMMARY = "summary"
    const val GRAPH = "graph"
    const val MOMENTS = "moments"
    const val LINES = "lines"
}

data class ReviewState(
    val reviewId: String,
    val game: Game? = null,
    val review: Review? = null,
    val selectedPly: Int = 0,
    val view: PositionView? = null,
    val orientation: Side = Side.WHITE,
    val side: SideLine? = null,
    val openSection: String? = ReviewSections.SUMMARY,
    val sheet: ReviewSheet? = null,
    val previewLine: Line? = null,
    val puzzles: PuzzleMaking = PuzzleMaking.Idle,
    val error: String? = null,
    val board: BoardPrefs = BoardPrefs(),
    /** The deeper review of the same game, while the quick one is on screen. */
    val full: Review? = null,
    /** The depth and lines a full review would have now. */
    val fullOptions: ReviewOptions = ReviewOptions(),
    /** The cloud cannot be reached, so this phone does the reviewing. */
    val onPhone: Boolean = false,
    /** Forward was pressed at the end of the line: Stockfish is looking for the move to play. */
    val searching: Boolean = false,
    /** The running review found a critical moment that the player has not looked at. */
    val newMoments: Boolean = false,
) {
    val total: Int get() = game?.plies?.size ?: 0
    val selected: ReviewPly? get() = if (side?.inSideLine == true) null else review?.plies?.firstOrNull { it.ply == selectedPly }
    /** The side line's move on the board, once it is graded. */
    val sideGraded: ReviewPly? get() = side?.takeIf { it.inSideLine }?.let { it.graded(it.current) }
    /** The verdict to show for the move on the board, in the game or beside it. */
    val verdict: ReviewPly? get() = selected ?: sideGraded
    /** The position the move on the board was played in. */
    val before: String? get() = side?.takeIf { it.inSideLine }?.let { it.tree.fenAt(it.tree.parentOf(it.current)!!) } ?: game?.plies?.getOrNull(selectedPly - 1)?.fenBefore
    /** What should have been played when the move on the board went wrong; not while a line from here is being looked at. */
    val better: Move? get() = verdict?.takeIf { it.isCritical && previewLine == null && it.bestMove.san != it.san }?.bestMove
    val gradeError: String? get() = side?.takeIf { it.inSideLine }?.let { (it.grades[it.current] as? SideGrade.Failed)?.message }
    val grading: Boolean get() = side != null && side.inSideLine && side.current !in side.grades
    val lines: List<Line> get() = when {
        side?.inSideLine == true -> sideGraded?.lines ?: side.lines
        selectedPly == 0 -> review?.startLines.orEmpty()
        else -> selected?.lines.orEmpty()
    }
    val score: Score? get() = when {
        side?.inSideLine == true -> sideGraded?.score ?: side.lines.firstOrNull()?.score
        selectedPly == 0 -> review?.startLines?.firstOrNull()?.score
        else -> selected?.score
    }
    /** The review on screen is as deep as Settings ask for. */
    val isFull: Boolean get() = review?.let { ReviewInfo(it.id, it.status, it.depth, it.multiPv).covers(fullOptions) } ?: true
    val fullReady: Boolean get() = full?.status == ReviewStatus.DONE
    val canRunFull: Boolean get() = !isFull && (full == null || full.status == ReviewStatus.FAILED || full.status == ReviewStatus.CANCELLED)
    /** While the full review is being made, a quick one can be read sooner. */
    val canReadQuick: Boolean get() = full == null && review?.running == true && review.let { it.depth > quickReview().depth!! || it.multiPv > 1 }
    val canPrev: Boolean get() = side?.let { it.current != MoveTree.ROOT } ?: (selectedPly > 0)
    val canNext: Boolean get() = canLast || !searching && view?.legalMoves?.isNotEmpty() == true
    val canLast: Boolean get() = side?.let { it.tree.node(it.current).children.isNotEmpty() } ?: (selectedPly < total)
}

class ReviewViewModel(private val c: AppContainer, private val handle: SavedStateHandle) : ViewModel() {
    private val _state = MutableStateFlow(ReviewState(checkNotNull(handle.get<String>("reviewId")) { "reviewId argument missing" }))
    val state: StateFlow<ReviewState> = _state.asStateFlow()
    val chat = LunaChat(c.luna, viewModelScope) { c.settings.settings.value.humanRating }

    private val best = BestMoves(c, c.gameEngine)
    private var bestJob: Job? = null
    private var gradeJob: Job? = null

    init {
        viewModelScope.launch { c.settings.settings.collect { s -> _state.update { it.copy(board = s.board, fullOptions = c.fullReview()) } } }
        viewModelScope.launch { c.cloudOpen.collect { _state.update { it.copy(onPhone = c.onPhoneOnly) } } }
        watch(_state.value.reviewId)
    }

    private var shownJob: Job? = null
    private var fullJob: Job? = null

    private fun collect(id: String, each: suspend (Review) -> Unit) = viewModelScope.launch {
        try {
            c.reviews.review(id).collect { each(it) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (t: Throwable) {
            _state.update { it.copy(error = t.message ?: "Review failed") }
        }
    }

    /** Puts a review on the screen. The board stays where it is. */
    private fun watch(id: String) {
        shownJob?.cancel()
        handle["reviewId"] = id
        gradeJob?.cancel()
        // Grades belong to a review's depth, so another review gives its own.
        _state.update { it.copy(reviewId = id, puzzles = it.puzzles.takeIf { p -> p == PuzzleMaking.Working || p is PuzzleMaking.Made && p.any } ?: PuzzleMaking.Idle, previewLine = null, newMoments = false, side = it.side?.copy(grades = emptyMap())) }
        gradeSide()
        var looked = false
        var ran = false // a review that was finished already has no news
        var moments = 0
        shownJob = collect(id) { r ->
            if (_state.value.game == null) {
                val game = c.reviews.game(r.gameId)
                // Known before the review is on the screen, or the banner would show for a moment.
                val had = try { c.deck.madeFrom(r.gameId) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { 0 }
                _state.update { it.copy(game = game, orientation = game?.summary?.side ?: Side.WHITE, puzzles = if (had > 0 && it.puzzles == PuzzleMaking.Idle) PuzzleMaking.Made(0, had) else it.puzzles) }
                select(0)
            }
            ran = ran || r.running
            val found = r.plies.count { it.isCritical }
            val news = ran && found > moments
            moments = found
            _state.update { it.copy(review = r, newMoments = it.openSection != ReviewSections.MOMENTS && (it.newMoments || news)) }
            if (!looked) { looked = true; findFull(r) }
        }
    }

    /** A deeper review of this game: finished, being made, or cut short. Without internet the last kind waits to be asked for. */
    private suspend fun findFull(shown: Review) {
        if (fullJob?.isActive == true) return
        c.reviews.reviewsOf(shown.gameId)
            .filter { it.id != shown.id && it.status != ReviewStatus.FAILED && it.status != ReviewStatus.CANCELLED }
            .filter { it.depth >= shown.depth && it.multiPv >= shown.multiPv && (it.depth > shown.depth || it.multiPv > shown.multiPv) }
            .sortedByDescending { it.status == ReviewStatus.DONE }
            .firstOrNull { it.status == ReviewStatus.DONE || it.active || !c.onPhoneOnly }
            ?.let { follow(it.id) }
    }

    private fun follow(id: String) {
        fullJob?.cancel()
        fullJob = collect(id) { r -> _state.update { it.copy(full = r) } }
    }

    private fun start(options: ReviewOptions, then: (String) -> Unit) {
        val game = _state.value.game ?: return
        viewModelScope.launch {
            try { then(c.reviews.startReview(game.summary.id, options)) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (t: Throwable) {
                _state.update { it.copy(error = t.message ?: "The review could not start") }
            }
        }
    }

    /** Starts the full review behind the quick one, which stays on screen. */
    fun runFull() { if (_state.value.canRunFull) start(c.fullReview()) { follow(it) } }

    fun cancelFull() { _state.value.full?.id?.let { id -> viewModelScope.launch { c.reviews.cancelReview(id) } } }

    /** From the quick review to the finished full one, at the same move. */
    fun showFull() {
        val full = _state.value.full?.takeIf { it.status == ReviewStatus.DONE } ?: return
        fullJob?.cancel(); fullJob = null
        _state.update { it.copy(review = full, full = null) }
        watch(full.id)
    }

    /** The full review goes on behind a quick one, which this phone makes: the cloud may still be waking up, or be busy with the full one. */
    fun readQuick() {
        val s = _state.value
        val full = s.review?.takeIf { s.canReadQuick } ?: return
        start(quickReview().copy(onPhone = true)) { id -> follow(full.id); watch(id) }
    }

    private fun moveOfUci(uci: String, san: String) =
        Move(uci, san, Squares.parse(uci.substring(0, 2))!!, Squares.parse(uci.substring(2, 4))!!)

    /** Jumps to a game ply (from the graph, moments, strip or arrows). Leaves any side line. */
    fun select(ply: Int) {
        bestJob?.cancel(); gradeJob?.cancel()
        val game = _state.value.game ?: return
        val p = ply.coerceIn(0, game.plies.size)
        val fen = if (p == 0) game.initialFen else game.plies[p - 1].fenAfter
        val last = if (p == 0) null else game.plies[p - 1].let { moveOfUci(it.uci, it.san) }
        _state.update { it.copy(selectedPly = p, side = null, view = c.chess.view(fen).copy(lastMove = last), previewLine = null, searching = false) }
        chat.position(fen, lastMoveRef(game, p))
    }

    /** One ply. Forward follows the game; past its last move, and at the end of a side line, it plays Stockfish's best move. */
    fun step(delta: Int) {
        val s = _state.value
        val side = s.side
        if (delta > 0 && !s.canLast) playBest() else if (side != null) {
            val target = if (delta < 0) side.tree.parentOf(side.current) else side.tree.node(side.current).children.firstOrNull()
            if (target != null) selectSide(side.copy(current = target)) else if (delta < 0) backToGame()
        } else select(s.selectedPly + delta)
    }

    private fun playBest() {
        val s = _state.value
        val fen = s.view?.fen ?: return
        if (!s.canNext) return
        // The stored review's line is on screen, so that is what is played; only then is anything searched.
        if (s.side?.inSideLine != true) best.remember(fen, s.lines)
        (s.lines.takeIf { s.side?.inSideLine != true }?.firstOrNull()?.move ?: best.known(fen))?.let { playOnBoard(it.uci); return }
        bestJob?.cancel()
        _state.update { it.copy(searching = true, error = null) }
        bestJob = viewModelScope.launch {
            try {
                val move = best.find(fen)
                _state.update { it.copy(searching = false) }
                if (move != null) playOnBoard(move.uci)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                _state.update { it.copy(searching = false, error = t.message ?: "Engine error") }
            }
        }
    }

    fun toStart() { val side = _state.value.side; if (side != null) selectSide(side.copy(current = MoveTree.ROOT)) else select(0) }
    fun toEnd() {
        val s = _state.value
        val side = s.side
        if (side != null) selectSide(side.copy(current = side.tree.continuation(side.current).lastOrNull() ?: side.current)) else select(s.total)
    }

    private fun selectSide(to: SideLine) {
        bestJob?.cancel()
        val n = to.tree.node(to.current)
        val side = to.copy(lines = if (to.inSideLine) best.lines(n.fen) else emptyList())
        val last = if (side.current == MoveTree.ROOT) null else moveOfUci(n.uci, n.san)
        _state.update { it.copy(side = side, view = c.chess.view(n.fen).copy(lastMove = last), previewLine = null, searching = false) }
        chat.position(n.fen, lastMoveRef(side, side.current))
        gradeSide()
    }

    /** Grades the side line's moves one after the other, so that each finds the position before it searched already. */
    private fun gradeSide() {
        if (gradeJob?.isActive == true || _state.value.side?.nextToGrade == null) return
        gradeJob = viewModelScope.launch {
            while (true) {
                val side = _state.value.side ?: break
                val id = side.nextToGrade ?: break
                val move = side.tree.node(id)
                val grade = try {
                    SideGrade.Done(c.reviews.gradeMove(_state.value.reviewId, side.tree.fenAt(move.parent!!), move.uci))
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    SideGrade.Failed(t.message ?: "Engine error")
                }
                // Forward plays from here without searching again.
                if (grade is SideGrade.Done) best.remember(move.fen, grade.ply.lines)
                _state.update { s -> s.copy(side = s.side?.let { it.copy(grades = it.grades + (id to grade)) }) }
            }
        }
    }

    fun gradeAgain() {
        _state.update { s -> s.copy(side = s.side?.let { it.copy(grades = it.grades.filterValues { g -> g is SideGrade.Done }) }) }
        gradeSide()
    }

    /** A move on the board: following the game just advances; anything else starts or extends a side line. */
    fun playOnBoard(uci: String) {
        val s = _state.value
        val game = s.game ?: return
        val side = s.side
        if (side == null) {
            if (s.selectedPly < game.plies.size && game.plies[s.selectedPly].uci == uci) { select(s.selectedPly + 1); return }
            val root = MoveTree.start(s.view?.fen ?: return)
            val after = c.chess.play(root.rootFen, uci) ?: return
            best.carry(root.rootFen, uci, after)
            val (tree, id) = root.add(MoveTree.ROOT, uci, after.lastMove!!.san, after.fen)
            selectSide(SideLine(s.selectedPly, tree, id))
        } else {
            val after = c.chess.play(side.tree.fenAt(side.current), uci) ?: return
            best.carry(side.tree.fenAt(side.current), uci, after)
            val (tree, id) = side.tree.add(side.current, uci, after.lastMove!!.san, after.fen)
            selectSide(side.copy(tree = tree, current = id))
        }
    }

    fun goToSideNode(id: Int) { _state.value.side?.let { selectSide(it.copy(current = id)) } }

    fun backToGame() { val root = _state.value.side?.rootPly ?: return; select(root) }

    fun flip() = _state.update { it.copy(orientation = it.orientation.opposite) }

    fun toggleSection(id: String) = _state.update {
        it.copy(openSection = if (it.openSection == id) null else id, newMoments = it.newMoments && id != ReviewSections.MOMENTS)
    }
    fun openSheet(sheet: ReviewSheet) = _state.update { it.copy(sheet = sheet) }
    fun closeSheet() = _state.update { it.copy(sheet = null) }

    /** Tapping an engine line toggles its arrow (the review board is not for playing lines). */
    fun togglePreview(line: Line) = _state.update { it.copy(previewLine = if (it.previewLine?.rank == line.rank) null else line) }

    private fun lastMoveRef(game: Game, ply: Int): LastMoveRef? = if (ply == 0) null else game.plies[ply - 1].let { LastMoveRef(it.fenBefore, it.uci) }
    private fun lastMoveRef(side: SideLine, id: Int): LastMoveRef? = side.tree.parentOf(id)?.let { LastMoveRef(side.tree.fenAt(it), side.tree.node(id).uci) }

    /** What to ask Luna first: the selected move with its verdict, judged from the position before it. */
    fun topic(): LunaTopic? {
        val s = _state.value
        val game = s.game ?: return null
        val side = s.side
        if (side != null) {
            val parent = side.tree.parentOf(side.current) ?: return null
            val n = side.tree.node(side.current)
            val before = lastMoveRef(side, parent) ?: lastMoveRef(game, side.rootPly)
            return LunaTopics.move(n.san, n.side, side.graded(side.current)?.classification, LunaPosition(side.tree.fenAt(parent), before))
        }
        if (s.selectedPly == 0) return null
        val ply = game.plies[s.selectedPly - 1]
        val by = s.view?.turn?.opposite ?: return null
        return LunaTopics.move(ply.san, by, s.selected?.classification, LunaPosition(ply.fenBefore, lastMoveRef(game, s.selectedPly - 1)))
    }

    /** Opens the chat and asks about the selected move. */
    fun explain() { openSheet(ReviewSheet.LUNA); topic()?.let(chat::ask) }

    /** Opens the summary too: that is where it says how it went, also when the menu was used. */
    fun makePuzzles() {
        if (_state.value.puzzles == PuzzleMaking.Working) return
        _state.update { it.copy(puzzles = PuzzleMaking.Working, openSection = ReviewSections.SUMMARY) }
        viewModelScope.launch {
            val made = try { c.deck.makeCardsFromReview(_state.value.reviewId).let { PuzzleMaking.Made(it.created, it.skipped) } } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (t: Throwable) { PuzzleMaking.Failed(t.message) }
            _state.update { it.copy(puzzles = made) }
        }
    }

    fun cancel() { viewModelScope.launch { c.reviews.cancelReview(_state.value.reviewId) } }

    private fun tree(game: Game): MoveTree =
        game.plies.fold(MoveTree.start(game.initialFen) to MoveTree.ROOT) { (t, cur), p -> t.add(cur, p.uci, p.san, p.fenAfter) }.first

    private fun pgn(game: Game, tree: MoveTree) = tree.toPgn(game.headers.filterKeys { it != "FEN" && it != "SetUp" }, game.summary.result)

    fun pgn(): String = _state.value.game?.let { pgn(it, tree(it)) } ?: ""

    /** The whole game at the move on the board, with the side line when that is where the board is. */
    fun gameAt(): GameAt? {
        val s = _state.value
        val game = s.game ?: return null
        val main = tree(game)
        val from = main.mainline.getOrNull(s.selectedPly - 1) ?: MoveTree.ROOT
        val side = s.side ?: return main.gameAt(from, pgn(game, main), s.orientation)
        val (tree, at) = side.tree.path(side.current).map(side.tree::node).fold(main to from) { (t, cur), n -> t.add(cur, n.uci, n.san, n.fen) }
        return tree.gameAt(at, pgn(game, tree), s.orientation)
    }
}
