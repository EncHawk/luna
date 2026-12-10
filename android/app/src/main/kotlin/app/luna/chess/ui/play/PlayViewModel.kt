package app.luna.chess.ui.play

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.luna.chess.core.BoardPrefs
import app.luna.chess.core.ExplainRequest
import app.luna.chess.core.HumanLike
import app.luna.chess.core.QuestionType
import app.luna.chess.core.model.GameStatus
import app.luna.chess.core.model.Level
import app.luna.chess.core.model.Move
import app.luna.chess.core.model.PositionView
import app.luna.chess.core.model.Side
import app.luna.chess.core.model.Squares
import app.luna.chess.core.tree.MoveTree
import app.luna.chess.di.AppContainer
import app.luna.chess.ui.narration.NarrationController
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PlayState(
    val setup: Boolean = true,
    val userSide: Side = Side.WHITE,
    val rating: Int = 1500,
    val tree: MoveTree,
    val current: Int = MoveTree.ROOT,
    val view: PositionView,
    val thinking: Boolean = false,
    val result: String? = null,
    val resultReason: String? = null,
    /** Fixed to the side you play at the start of the game; never flips after a move. */
    val orientation: Side = Side.WHITE,
    val human: HumanLike? = null,
    val humanLoading: Boolean = false,
    val openSection: String? = "game",
    val explainOpen: Boolean = false,
    val board: BoardPrefs = BoardPrefs(),
    val level: Level = Level.INTERMEDIATE,
) {
    val latest: Int get() = tree.continuation(MoveTree.ROOT).lastOrNull() ?: MoveTree.ROOT
    val atLatest: Boolean get() = current == latest
    val userToMove: Boolean get() = view.turn == userSide
    val canMove: Boolean get() = !setup && result == null && !thinking && atLatest && userToMove
}

class PlayViewModel(private val c: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(
        PlayState(tree = MoveTree.start(c.chess.startFen), view = c.chess.view(c.chess.startFen), rating = c.settings.settings.value.humanRating),
    )
    val state: StateFlow<PlayState> = _state.asStateFlow()
    val narration = NarrationController(c.narrator, viewModelScope)
    private var engineJob: Job? = null

    init {
        viewModelScope.launch { c.settings.settings.collect { s -> _state.update { it.copy(board = s.board, level = s.defaultLevel) } } }
    }

    fun setSide(side: Side) = _state.update { it.copy(userSide = side) }
    fun setRating(r: Int) = _state.update { it.copy(rating = r) }

    fun newGame() {
        engineJob?.cancel()
        narration.reset()
        val s = _state.value
        _state.update {
            PlayState(setup = false, userSide = s.userSide, rating = s.rating, tree = MoveTree.start(c.chess.startFen), view = c.chess.view(c.chess.startFen),
                orientation = s.userSide, board = s.board, level = s.level)
        }
        if (s.userSide == Side.BLACK) engineReply()
    }

    fun backToSetup() { engineJob?.cancel(); _state.update { it.copy(setup = true, thinking = false) } }

    private fun moveOf(tree: MoveTree, id: Int): Move? {
        if (id == MoveTree.ROOT) return null
        val n = tree.node(id)
        return Move(n.uci, n.san, Squares.parse(n.uci.substring(0, 2))!!, Squares.parse(n.uci.substring(2, 4))!!)
    }

    private fun select(tree: MoveTree, id: Int) {
        val view = c.chess.view(tree.fenAt(id)).copy(lastMove = moveOf(tree, id))
        val over = view.status != GameStatus.ONGOING
        _state.update {
            it.copy(
                tree = tree, current = id, view = view, human = null,
                result = if (over && id == tree.continuation(MoveTree.ROOT).lastOrNull()) resultFor(view) else it.result,
                resultReason = if (over) view.statusLabel else it.resultReason,
            )
        }
        if (_state.value.openSection == "human") refreshHuman()
    }

    private fun resultFor(v: PositionView): String = when (v.status) {
        GameStatus.CHECKMATE -> if (v.turn == Side.WHITE) "0-1" else "1-0"
        GameStatus.ONGOING -> "*"
        else -> "½-½"
    }

    fun playMove(uci: String) {
        val s = _state.value
        if (!s.canMove) return
        val after = c.chess.play(s.view.fen, uci) ?: return
        val (tree, id) = s.tree.add(s.current, uci, after.lastMove!!.san, after.fen)
        select(tree, id)
        if (_state.value.result == null) engineReply()
    }

    private fun engineReply() {
        _state.update { it.copy(thinking = true) }
        engineJob = viewModelScope.launch {
            val s = _state.value
            val move = runCatching { c.engine.playMove(s.view.fen, s.rating) }.getOrNull()
            if (move == null) { _state.update { it.copy(thinking = false) }; return@launch }
            val after = c.chess.play(s.view.fen, move.uci) ?: run { _state.update { it.copy(thinking = false) }; return@launch }
            val (tree, id) = _state.value.tree.add(s.current, move.uci, after.lastMove!!.san, after.fen)
            _state.update { it.copy(thinking = false) }
            select(tree, id)
        }
    }

    /** Takes back your last move (and the engine's reply), only at the latest position. */
    fun takeBack() {
        val s = _state.value
        if (s.thinking || !s.atLatest || s.current == MoveTree.ROOT) return
        var target = s.current
        val n = s.tree.node(target)
        if (n.side != s.userSide) target = n.parent ?: return
        if (target == MoveTree.ROOT) return
        val (tree, parent) = s.tree.deleteFrom(target)
        _state.update { it.copy(result = null, resultReason = null) }
        select(tree, parent)
    }

    fun resign() = _state.update { it.copy(result = if (it.userSide == Side.WHITE) "0-1" else "1-0", resultReason = "You resigned") }

    fun step(delta: Int) {
        val s = _state.value
        val target = if (delta < 0) s.tree.parentOf(s.current) else s.tree.node(s.current).children.firstOrNull()
        if (target != null) select(s.tree, target)
    }
    fun toStart() = select(_state.value.tree, MoveTree.ROOT)
    fun toEnd() = select(_state.value.tree, _state.value.latest)
    fun goTo(id: Int) = select(_state.value.tree, id)
    fun flip() = _state.update { it.copy(orientation = it.orientation.opposite) }

    fun toggleSection(id: String) {
        _state.update { it.copy(openSection = if (it.openSection == id) null else id) }
        if (_state.value.openSection == "human") refreshHuman()
    }

    private fun refreshHuman() {
        val s = _state.value
        if (s.view.legalMoves.isEmpty()) return
        _state.update { it.copy(humanLoading = true) }
        viewModelScope.launch {
            val h = runCatching { c.engine.humanMoves(s.view.fen, s.rating) }.getOrNull()
            _state.update { it.copy(human = h, humanLoading = false) }
        }
    }

    fun explainHuman() {
        val s = _state.value
        _state.update { it.copy(explainOpen = true) }
        narration.explain(ExplainRequest(s.view.fen, QuestionType.HUMAN_VS_ENGINE, s.level, rating = s.rating))
    }

    fun closeExplain() = _state.update { it.copy(explainOpen = false) }
    fun setLevel(level: Level) { viewModelScope.launch { c.settings.update { it.copy(defaultLevel = level) } } }

    fun pgn(): String {
        val s = _state.value
        val white = if (s.userSide == Side.WHITE) "You" else "Luna ${s.rating}"
        val black = if (s.userSide == Side.BLACK) "You" else "Luna ${s.rating}"
        return s.tree.toPgn(mapOf("Event" to "Luna vs human-like engine", "White" to white, "Black" to black, "Result" to (s.result ?: "*")), s.result?.replace("½-½", "1/2-1/2") ?: "*")
    }
}
