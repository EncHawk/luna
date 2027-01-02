package app.luna.chess.ui.play

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.luna.chess.core.BoardPrefs
import app.luna.chess.core.LastMoveRef
import app.luna.chess.core.Feature
import app.luna.chess.core.HumanLike
import app.luna.chess.core.PlayHelp
import app.luna.chess.core.PlayHint
import app.luna.chess.core.PlayMove
import app.luna.chess.core.PlayStrength
import app.luna.chess.core.model.GameStatus
import app.luna.chess.core.model.Move
import app.luna.chess.core.model.PositionView
import app.luna.chess.core.model.Side
import app.luna.chess.core.model.Squares
import app.luna.chess.core.tree.GameAt
import app.luna.chess.core.tree.MoveTree
import app.luna.chess.core.tree.gameAt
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
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import java.time.format.DateTimeFormatter

data class PlayState(
    val setup: Boolean = true,
    val userSide: Side = Side.WHITE,
    /** The colour is drawn when the game starts; [userSide] holds it from then on. */
    val randomSide: Boolean = false,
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
    /** How many are left in this game. */
    val hintsLeft: Int = PlayHelp.HINTS,
    val movesLeft: Int = PlayHelp.MOVES,
    /** What the player was told about the position on the board. */
    val help: GivenHelp = GivenHelp(),
    /** What is being looked for right now. */
    val asking: Ask? = null,
    val reviewing: Boolean = false,
    val error: String? = null,
) {
    val strength: PlayStrength get() = PlayStrength.LADDER[strengthLevel.coerceIn(PlayStrength.LADDER.indices)]
    val latest: Int get() = tree.continuation(MoveTree.ROOT).lastOrNull() ?: MoveTree.ROOT
    val atLatest: Boolean get() = current == latest
    val userToMove: Boolean get() = view.turn == userSide
    val canHint: Boolean get() = canMove && asking == null && hintsLeft > 0 && help.move == null && help.hints.size < PlayHelp.LEVELS
    val canShowMove: Boolean get() = canMove && asking == null && movesLeft > 0 && help.move == null
    /** The best move if it was shown, otherwise where the last hint points. */
    val helpSquares: Set<Int> get() = if (!canMove) emptySet() else (help.move?.move?.let { listOf(it.from, it.to) } ?: help.hints.lastOrNull()?.squares.orEmpty()).toSet()
    val canMove: Boolean get() = !setup && result == null && !thinking && atLatest && userToMove
}

enum class Ask { HINT, MOVE }

/** [why] is Luna's sentence about [move]; [explaining] while it is worth waiting for. */
data class GivenHelp(val hints: List<PlayHint> = emptyList(), val move: PlayMove? = null, val why: String? = null, val explaining: Boolean = false)

class PlayViewModel(private val c: AppContainer, private val drawSide: () -> Side = { Side.entries.random() }) : ViewModel() {
    private val _state = MutableStateFlow(
        c.settings.settings.value.let { s ->
            PlayState(tree = MoveTree.start(c.chess.startFen), view = c.chess.view(c.chess.startFen), strengthLevel = s.playLevel, humanRating = s.humanRating,
                userSide = s.playSide ?: Side.WHITE, randomSide = s.playSide == null)
        },
    )
    /** Human-move probabilities need lc0/Maia, which phone v1 does not ship (SPEC-ANDROID D8). */
    val humanMoves: Boolean = c.enabled(Feature.HUMAN_MOVES)
    val state: StateFlow<PlayState> = _state.asStateFlow()
    val chat = LunaChat(c.luna, viewModelScope) { c.settings.settings.value.humanRating }
    private var engineJob: Job? = null
    private var helpJob: Job? = null
    /** By position, so that taking a move back or looking at earlier moves does not cost the same hint twice. */
    private val given = HashMap<String, GivenHelp>()

    /** Where the game on the board is kept: its id once it is stored, and one save at a time, in the order of the moves. */
    private class Kept(val date: LocalDate = LocalDate.now()) { var id: String? = null; val turn = Mutex() }
    private var kept = Kept()

    init {
        viewModelScope.launch { c.settings.settings.collect { s -> _state.update { it.copy(board = s.board) } } }
    }

    /** Null draws a colour for every new game. */
    fun setSide(side: Side?) {
        _state.update { it.copy(userSide = side ?: it.userSide, randomSide = side == null) }
        viewModelScope.launch { c.settings.update { it.copy(playSide = side) } }
    }
    fun setStrength(level: Int) {
        val l = level.coerceIn(PlayStrength.LADDER.indices)
        _state.update { it.copy(strengthLevel = l) }
        viewModelScope.launch { c.settings.update { it.copy(playLevel = l) } }
    }

    fun newGame() {
        engineJob?.cancel()
        helpJob?.cancel()
        given.clear()
        chat.position(null)
        kept = Kept()
        val s = _state.value
        val side = if (s.randomSide) drawSide() else s.userSide
        _state.update {
            PlayState(setup = false, userSide = side, randomSide = s.randomSide, strengthLevel = s.strengthLevel, humanRating = s.humanRating, tree = MoveTree.start(c.chess.startFen), view = c.chess.view(c.chess.startFen),
                orientation = side, board = s.board)
        }
        if (side == Side.BLACK) engineReply()
    }

    fun backToSetup() { engineJob?.cancel(); helpJob?.cancel(); _state.update { it.copy(setup = true, thinking = false, asking = null) } }

    private fun moveOf(tree: MoveTree, id: Int): Move? {
        if (id == MoveTree.ROOT) return null
        val n = tree.node(id)
        return Move(n.uci, n.san, Squares.parse(n.uci.substring(0, 2))!!, Squares.parse(n.uci.substring(2, 4))!!)
    }

    private fun select(tree: MoveTree, id: Int) {
        helpJob?.cancel()
        val view = c.chess.view(tree.fenAt(id)).copy(lastMove = moveOf(tree, id))
        val over = view.status != GameStatus.ONGOING
        _state.update {
            it.copy(
                tree = tree, current = id, view = view, human = null, help = given[view.fen] ?: GivenHelp(), asking = null,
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
        helpJob?.cancel()
        _state.update { it.copy(result = if (it.userSide == Side.WHITE) "0-1" else "1-0", resultReason = "You resigned", thinking = false, asking = null) }
        keep()
    }

    /** Stores the game after every move, from your first one on, so one that is left or cut off is in Games too. */
    private fun keep() {
        val s = _state.value
        if (s.tree.mainline.none { s.tree.node(it).side == s.userSide }) return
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

    /** What the best move is for and where to look; a second hint on the same move leaves two squares to choose from. */
    fun hint() {
        val s = _state.value
        if (s.canHint) ask(Ask.HINT, s.view.fen) { fen ->
            val hint = c.help.hint(fen, s.help.hints.size + 1)
            tell(fen) { it.copy(hints = it.hints + hint) }
            _state.update { it.copy(hintsLeft = it.hintsLeft - 1, asking = null) }
        }
    }

    /** Shows the best move at once, then why: in Luna's words if she is quick, otherwise in ours until hers come. */
    fun showMove() {
        val s = _state.value
        if (s.canShowMove) ask(Ask.MOVE, s.view.fen) { fen ->
            coroutineScope {
                val why = async { try { c.help.why(fen) } catch (e: CancellationException) { throw e } catch (_: Exception) { null } }
                val move = c.help.bestMove(fen)
                tell(fen) { it.copy(move = move, explaining = true) }
                _state.update { it.copy(movesLeft = it.movesLeft - 1, asking = null) }
                withTimeoutOrNull(LUNA_MILLIS) { why.join() }
                tell(fen) { it.copy(explaining = false) }
                why.await()?.let { words -> tell(fen) { it.copy(why = words) } }
            }
        }
    }

    private fun ask(what: Ask, fen: String, work: suspend (String) -> Unit) {
        helpJob?.cancel()
        _state.update { it.copy(asking = what, error = null) }
        helpJob = viewModelScope.launch {
            try { work(fen) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                _state.update { it.copy(asking = null, error = e.message ?: "No help available") }
            }
        }
    }

    /** A move on the board cancels the work, so [fen] is still the position shown. */
    private fun tell(fen: String, change: (GivenHelp) -> GivenHelp) {
        val help = change(given[fen] ?: GivenHelp())
        // Kept without the wait, which ends when the player moves on.
        given[fen] = help.copy(explaining = false)
        _state.update { it.copy(help = help) }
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
        val result = s.result?.replace("½-½", "1/2-1/2") ?: "*"
        val white = if (s.userSide == Side.WHITE) "You" else luna
        val black = if (s.userSide == Side.BLACK) "You" else luna
        return s.tree.toPgn(mapOf("Event" to "Knightly Play", "Date" to kept.date.format(PGN_DATE), "White" to white, "Black" to black, "Result" to result), result)
    }

    /** The game so far at the move on the board. */
    fun gameAt(): GameAt = _state.value.let { it.tree.gameAt(it.current, pgn(), it.orientation) }

    private companion object {
        const val LUNA_MILLIS = 2_500L
        val PGN_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy.MM.dd", java.util.Locale.ROOT)
    }
}
