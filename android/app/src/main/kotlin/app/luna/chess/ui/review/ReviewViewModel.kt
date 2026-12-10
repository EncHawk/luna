package app.luna.chess.ui.review

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.luna.chess.core.BoardPrefs
import app.luna.chess.core.Claim
import app.luna.chess.core.ExplainRequest
import app.luna.chess.core.Game
import app.luna.chess.core.QuestionType
import app.luna.chess.core.Review
import app.luna.chess.core.ReviewPly
import app.luna.chess.core.model.Level
import app.luna.chess.core.model.Line
import app.luna.chess.core.model.Move
import app.luna.chess.core.model.PositionView
import app.luna.chess.core.model.Score
import app.luna.chess.core.model.Side
import app.luna.chess.core.model.Squares
import app.luna.chess.core.tree.MoveTree
import app.luna.chess.di.AppContainer
import app.luna.chess.ui.narration.NarrationController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A side line explored from a game ply. It is private to the screen; the stored review never changes. */
data class SideLine(val rootPly: Int, val tree: MoveTree, val current: Int) {
    val inSideLine: Boolean get() = current != MoveTree.ROOT
}

enum class ReviewSheet { EXPLAIN, PGN }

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
    val highlight: Claim? = null,
    val makingCards: Boolean = false,
    val cardMessage: String? = null,
    val error: String? = null,
    val board: BoardPrefs = BoardPrefs(),
    val level: Level = Level.INTERMEDIATE,
) {
    val total: Int get() = game?.plies?.size ?: 0
    val selected: ReviewPly? get() = if (side?.inSideLine == true) null else review?.plies?.firstOrNull { it.ply == selectedPly }
    val lines: List<Line> get() = when {
        side?.inSideLine == true -> emptyList()
        selectedPly == 0 -> review?.startLines.orEmpty()
        else -> selected?.lines.orEmpty()
    }
    val score: Score? get() = when {
        side?.inSideLine == true -> null
        selectedPly == 0 -> review?.startLines?.firstOrNull()?.score
        else -> selected?.score
    }
    val canPrev: Boolean get() = side?.let { it.current != MoveTree.ROOT } ?: (selectedPly > 0)
    val canNext: Boolean get() = side?.let { it.tree.node(it.current).children.isNotEmpty() } ?: (selectedPly < total)
}

class ReviewViewModel(private val c: AppContainer, handle: SavedStateHandle) : ViewModel() {
    private val reviewId: String = checkNotNull(handle.get<String>("reviewId")) { "reviewId argument missing" }
    private val _state = MutableStateFlow(ReviewState(reviewId))
    val state: StateFlow<ReviewState> = _state.asStateFlow()
    val narration = NarrationController(c.narrator, viewModelScope)

    init {
        viewModelScope.launch { c.settings.settings.collect { s -> _state.update { it.copy(board = s.board, level = s.defaultLevel) } } }
        viewModelScope.launch {
            try {
                c.reviews.review(reviewId).collect { r ->
                    if (_state.value.game == null) {
                        val game = c.reviews.game(r.gameId)
                        _state.update { it.copy(game = game, orientation = game?.summary?.side ?: Side.WHITE) }
                        select(0)
                    }
                    _state.update { it.copy(review = r) }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                _state.update { it.copy(error = t.message ?: "Review failed") }
            }
        }
    }

    private fun moveOfUci(uci: String, san: String) =
        Move(uci, san, Squares.parse(uci.substring(0, 2))!!, Squares.parse(uci.substring(2, 4))!!)

    /** Jumps to a game ply (from the graph, moments, strip or arrows). Leaves any side line. */
    fun select(ply: Int) {
        val game = _state.value.game ?: return
        val p = ply.coerceIn(0, game.plies.size)
        val fen = if (p == 0) game.initialFen else game.plies[p - 1].fenAfter
        val last = if (p == 0) null else game.plies[p - 1].let { moveOfUci(it.uci, it.san) }
        _state.update { it.copy(selectedPly = p, side = null, view = c.chess.view(fen).copy(lastMove = last), previewLine = null, highlight = null) }
        narration.reset()
    }

    fun step(delta: Int) {
        val s = _state.value
        val side = s.side
        if (side != null) {
            val target = if (delta < 0) side.tree.parentOf(side.current) else side.tree.node(side.current).children.firstOrNull()
            if (target != null) selectSide(side.copy(current = target)) else if (delta < 0) backToGame()
        } else select(s.selectedPly + delta)
    }

    fun toStart() { val side = _state.value.side; if (side != null) selectSide(side.copy(current = MoveTree.ROOT)) else select(0) }
    fun toEnd() {
        val s = _state.value
        val side = s.side
        if (side != null) selectSide(side.copy(current = side.tree.continuation(side.current).lastOrNull() ?: side.current)) else select(s.total)
    }

    private fun selectSide(side: SideLine) {
        val n = side.tree.node(side.current)
        val last = if (side.current == MoveTree.ROOT) null else moveOfUci(n.uci, n.san)
        _state.update { it.copy(side = side, view = c.chess.view(n.fen).copy(lastMove = last), previewLine = null, highlight = null) }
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
            val (tree, id) = root.add(MoveTree.ROOT, uci, after.lastMove!!.san, after.fen)
            selectSide(SideLine(s.selectedPly, tree, id))
        } else {
            val after = c.chess.play(side.tree.fenAt(side.current), uci) ?: return
            val (tree, id) = side.tree.add(side.current, uci, after.lastMove!!.san, after.fen)
            selectSide(side.copy(tree = tree, current = id))
        }
    }

    fun goToSideNode(id: Int) { _state.value.side?.let { selectSide(it.copy(current = id)) } }

    fun backToGame() { val root = _state.value.side?.rootPly ?: return; select(root) }

    fun flip() = _state.update { it.copy(orientation = it.orientation.opposite) }

    fun toggleSection(id: String) = _state.update { it.copy(openSection = if (it.openSection == id) null else id) }
    fun openSheet(sheet: ReviewSheet) = _state.update { it.copy(sheet = sheet) }
    fun closeSheet() = _state.update { it.copy(sheet = null) }

    /** Tapping an engine line toggles its arrow (the review board is not for playing lines). */
    fun togglePreview(line: Line) = _state.update { it.copy(previewLine = if (it.previewLine?.rank == line.rank) null else line) }

    fun explain() {
        val s = _state.value
        val sel = s.selected ?: return
        val game = s.game ?: return
        narration.explain(ExplainRequest(game.plies[sel.ply - 1].fenBefore, QuestionType.REVIEW_MOVE, s.level, playedUci = game.plies[sel.ply - 1].uci, reviewId = reviewId, ply = sel.ply))
    }

    fun explainFromBadge() { openSheet(ReviewSheet.EXPLAIN); explain() }

    fun setLevel(level: Level) { viewModelScope.launch { c.settings.update { it.copy(defaultLevel = level) } } }
    fun highlight(claim: Claim?) = _state.update { it.copy(highlight = claim, sheet = null) }

    fun makeCards() {
        _state.update { it.copy(makingCards = true, cardMessage = null) }
        viewModelScope.launch {
            val r = runCatching { c.deck.makeCardsFromReview(reviewId) }
            _state.update {
                it.copy(makingCards = false, cardMessage = r.fold({ m -> "${m.created} cards created · ${m.skipped} already in your deck" }, { e -> e.message ?: "Could not make cards" }))
            }
        }
    }

    fun cancel() { viewModelScope.launch { c.reviews.cancelReview(reviewId) } }

    fun pgn(): String {
        val game = _state.value.game ?: return ""
        val tree = game.plies.fold(MoveTree.start(game.initialFen) to MoveTree.ROOT) { (t, cur), p -> t.add(cur, p.uci, p.san, p.fenAfter) }.first
        return tree.toPgn(game.headers.filterKeys { it != "FEN" && it != "SetUp" }, game.summary.result)
    }
}
