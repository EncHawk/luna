package app.luna.chess.ui.play

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.luna.chess.core.BoardPrefs
import app.luna.chess.core.LastMoveRef
import app.luna.chess.core.Feature
import app.luna.chess.core.HumanLike
import app.luna.chess.core.PlayStrength
import app.luna.chess.core.SocraticSource
import app.luna.chess.core.model.GameStatus
import app.luna.chess.core.model.Move
import app.luna.chess.core.model.PositionView
import app.luna.chess.core.model.Side
import app.luna.chess.core.model.Squares
import app.luna.chess.core.tree.MoveTree
import app.luna.chess.di.AppContainer
import app.luna.chess.di.enabled
import app.luna.chess.di.openReview
import app.luna.chess.ui.luna.LunaChat
import app.luna.chess.ui.luna.LunaPosition
import app.luna.chess.ui.luna.LunaTopic
import app.luna.chess.ui.luna.LunaTopics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter

data class PlayState(
    val setup: Boolean = true,
    val userSide: Side = Side.WHITE,
    /** Index into [PlayStrength.LADDER]. */
    val strengthLevel: Int = PlayStrength.DEFAULT_LEVEL,
    /** Maia rating for the Human move section (separate from the engine's playing strength). */
    val humanRating: Int = 1500,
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
    /** A Socratic level-1 hint for the current position, with its highlighted squares. */
    val hint: String? = null,
    val hintSquares: Set<Int> = emptySet(),
    val reviewing: Boolean = false,
    val error: String? = null,
) {
    val strength: PlayStrength get() = PlayStrength.LADDER[strengthLevel.coerceIn(PlayStrength.LADDER.indices)]
    val latest: Int get() = tree.continuation(MoveTree.ROOT).lastOrNull() ?: MoveTree.ROOT
    val atLatest: Boolean get() = current == latest
    val userToMove: Boolean get() = view.turn == userSide
    val canMove: Boolean get() = !setup && result == null && !thinking && atLatest && userToMove
}

class PlayViewModel(private val c: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(
        c.settings.settings.value.let { s ->
            PlayState(tree = MoveTree.start(c.chess.startFen), view = c.chess.view(c.chess.startFen), strengthLevel = s.playLevel, humanRating = s.humanRating)
        },
    )
    /** Human-move probabilities need lc0/Maia, which phone v1 does not ship (SPEC-ANDROID D8). */
    val humanMoves: Boolean = c.enabled(Feature.HUMAN_MOVES)
    val state: StateFlow<PlayState> = _state.asStateFlow()
    val chat = LunaChat(c.luna, viewModelScope) { c.settings.settings.value.humanRating }
    private var engineJob: Job? = null

    /** Where the game on the board is kept: its id once it is stored, and one save at a time, in the order of the moves. */
    private class Kept(val date: LocalDate = LocalDate.now()) { var id: String? = null; val turn = Mutex() }
    private var kept = Kept()

    init {
        viewModelScope.launch { c.settings.settings.collect { s -> _state.update { it.copy(board = s.board) } } }
    }

    fun setSide(side: Side) = _state.update { it.copy(userSide = side) }
    fun setStrength(level: Int) {
        val l = level.coerceIn(PlayStrength.LADDER.indices)
        _state.update { it.copy(strengthLevel = l) }
        viewModelScope.launch { c.settings.update { it.copy(playLevel = l) } }
    }

    fun newGame() {
        engineJob?.cancel()
        chat.position(null)
        kept = Kept()
        val s = _state.value
        _state.update {
            PlayState(setup = false, userSide = s.userSide, strengthLevel = s.strengthLevel, humanRating = s.humanRating, tree = MoveTree.start(c.chess.startFen), view = c.chess.view(c.chess.startFen),
                orientation = s.userSide, board = s.board)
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
                tree = tree, current = id, view = view, human = null, hint = null, hintSquares = emptySet(),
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
        keep()
        if (_state.value.result == null) engineReply()
    }

    private fun engineReply() {
        _state.update { it.copy(thinking = true, error = null) }
        engineJob = viewModelScope.launch {
            val s = _state.value
            val history = (listOf(MoveTree.ROOT) + s.tree.path(s.current)).dropLast(1).map(s.tree::fenAt)
            val move = runCatching { c.engine.bestMove(s.view.fen, s.strength, history) }
                .onFailure { e -> if (e is CancellationException) throw e; _state.update { it.copy(error = e.message ?: "No move from ${s.strength.opponent}") } }.getOrNull()
            if (move == null) { _state.update { it.copy(thinking = false) }; return@launch }
            val after = c.chess.play(s.view.fen, move.uci) ?: run { _state.update { it.copy(thinking = false) }; return@launch }
            val (tree, id) = _state.value.tree.add(s.current, move.uci, after.lastMove!!.san, after.fen)
            _state.update { it.copy(thinking = false) }
            select(tree, id)
            keep()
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
        keep()
    }

    fun resign() {
        engineJob?.cancel()
        _state.update { it.copy(result = if (it.userSide == Side.WHITE) "0-1" else "1-0", resultReason = "You resigned", thinking = false) }
        keep()
    }

    /** Stores the game after every move, so one that is left or cut off is in Games too. A single move is not a game yet. */
    private fun keep() {
        val s = _state.value
        if (s.tree.mainline.size < 2) return
        val pgn = pgn()
        val game = kept
        viewModelScope.launch {
            runCatching { withContext(NonCancellable) { store(game, pgn, s.userSide) } }
                .onFailure { e -> if (e is CancellationException) throw e; _state.update { it.copy(error = "This game could not be saved in Games${e.message?.let { m -> " ($m)" } ?: ""}.") } }
        }
    }

    private suspend fun store(game: Kept, pgn: String, side: Side): String =
        game.turn.withLock { c.reviews.savePlayed(game.id, pgn, side).id.also { game.id = it } }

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
            val h = runCatching { c.engine.humanMoves(s.view.fen, s.humanRating) }.getOrNull()
            _state.update { it.copy(human = h, humanLoading = false) }
        }
    }

    fun topic(): LunaTopic? {
        val s = _state.value
        val parent = s.tree.parentOf(s.current) ?: return null
        val n = s.tree.node(s.current)
        return LunaTopics.move(n.san, n.side, at = LunaPosition(s.tree.fenAt(parent), lastMoveRef(s.tree, parent)))
    }

    private fun lastMoveRef(tree: MoveTree, id: Int): LastMoveRef? = tree.parentOf(id)?.let { LastMoveRef(tree.fenAt(it), tree.node(id).uci) }

    /** Luna talks about a game once it is over; during it the hint is the only help. */
    fun openLuna() {
        val s = _state.value
        if (s.result == null) return
        chat.position(s.view.fen, lastMoveRef(s.tree, s.current))
        _state.update { it.copy(explainOpen = true) }
    }

    fun closeExplain() = _state.update { it.copy(explainOpen = false) }

    /** Socratic hint level 1 for your move (SPEC-ANDROID 4.2): a nudge, never the answer. */
    fun hint() {
        val s = _state.value
        if (!s.canMove) return
        viewModelScope.launch {
            runCatching {
                val round = c.socratic.start(SocraticSource.FromFen(s.view.fen))
                c.socratic.hint(round.handleId)
            }.onSuccess { h ->
                if (_state.value.view.fen == s.view.fen) _state.update { it.copy(hint = h.text, hintSquares = h.highlight.toSet()) }
            }.onFailure { e -> _state.update { it.copy(error = e.message ?: "No hint available") } }
        }
    }

    /** Stores the game and starts a review of it; [onReady] gets the review id for navigation. */
    fun reviewGame(onReady: (String) -> Unit) {
        val s = _state.value
        if (s.reviewing || s.tree.mainline.isEmpty()) return
        _state.update { it.copy(reviewing = true, error = null) }
        val pgn = pgn()
        val game = kept
        viewModelScope.launch {
            runCatching {
                c.openReview(store(game, pgn, s.userSide), s.userSide)
            }.onSuccess { id -> _state.update { it.copy(reviewing = false) }; onReady(id) }
                .onFailure { e -> _state.update { it.copy(reviewing = false, error = e.message ?: "Could not store the game") } }
        }
    }

    fun pgn(): String {
        val s = _state.value
        val luna = s.strength.opponent
        val white = if (s.userSide == Side.WHITE) "You" else luna
        val black = if (s.userSide == Side.BLACK) "You" else luna
        return s.tree.toPgn(mapOf("Event" to "Knightly Play", "Date" to kept.date.format(PGN_DATE), "White" to white, "Black" to black, "Result" to (s.result ?: "*")), s.result?.replace("½-½", "1/2-1/2") ?: "*")
    }

    private companion object { val PGN_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy.MM.dd", java.util.Locale.ROOT) }
}
