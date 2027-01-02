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
import app.luna.chess.core.Review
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
import kotlinx.coroutines.delay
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
    /** The result screen is in front of the board. */
    val resultOpen: Boolean = false,
    /** Stockfish's review of the game on the board; it starts by itself when the game ends. */
    val review: Review? = null,
    val error: String? = null,
) {
    /** How the game ended for the player; null while it goes on. */
    val outcome: Outcome? get() = when (result) {
        null -> null
        DRAW -> Outcome.DRAWN
        else -> if ((result == "1-0") == (userSide == Side.WHITE)) Outcome.WON else Outcome.LOST
    }
    /** Only a game with a move of the player's is kept and reviewed. */
    val youMoved: Boolean get() = tree.mainline.any { tree.node(it).side == userSide }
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

enum class Outcome { WON, LOST, DRAWN }

private const val DRAW = "½-½"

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
    private var resultJob: Job? = null
    /** Follows the review of the last game for the result screen. The review itself goes on without it. */
    private var reviewJob: Job? = null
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
        leaveResult()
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

    fun backToSetup() { engineJob?.cancel(); helpJob?.cancel(); leaveResult(); _state.update { it.copy(setup = true, thinking = false, asking = null) } }

    private fun moveOf(tree: MoveTree, id: Int): Move? {
        if (id == MoveTree.ROOT) return null
        val n = tree.node(id)
        return Move(n.uci, n.san, Squares.parse(n.uci.substring(0, 2))!!, Squares.parse(n.uci.substring(2, 4))!!)
    }

    private fun select(tree: MoveTree, id: Int) {
        helpJob?.cancel()
        val view = c.chess.view(tree.fenAt(id)).copy(lastMove = moveOf(tree, id))
        val repeated = view.status == GameStatus.ONGOING && seen(tree, id) >= 3
        val over = repeated || view.status != GameStatus.ONGOING
        _state.update {
            it.copy(
                tree = tree, current = id, view = view, human = null, help = given[view.fen] ?: GivenHelp(), asking = null,
                result = if (over && id == tree.continuation(MoveTree.ROOT).lastOrNull()) (if (repeated) DRAW else resultFor(view)) else it.result,
                resultReason = if (repeated) "Threefold repetition" else if (over) view.statusLabel else it.resultReason,
            )
        }
        if (_state.value.openSection == "human") refreshHuman()
    }

    /** How often the position at [id] has been on the board in this game: the same pieces, side to move, castling and en passant. */
    private fun seen(tree: MoveTree, id: Int): Int {
        fun key(node: Int) = tree.fenAt(node).split(' ').take(4)
        val now = key(id)
        return (listOf(MoveTree.ROOT) + tree.path(id)).count { key(it) == now }
    }

    private fun resultFor(v: PositionView): String = when (v.status) {
        GameStatus.CHECKMATE -> if (v.turn == Side.WHITE) "0-1" else "1-0"
        GameStatus.ONGOING -> "*"
        else -> DRAW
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
        leaveResult()
        _state.update { it.copy(result = null, resultReason = null) }
        select(tree, parent)
        keep()
    }

    fun resign() {
        engineJob?.cancel()
        helpJob?.cancel()
        _state.update { it.copy(result = if (it.userSide == Side.WHITE) "0-1" else "1-0", resultReason = "You resigned", thinking = false, asking = null) }
        keep(resigned = true)
    }

    /**
     * Stores the game after every move, from your first one on, so one that is left or cut off is in Games too. When it
     * has ended, its result comes up and Stockfish starts to review it, whatever the player does next.
     */
    private fun keep(resigned: Boolean = false) {
        val s = _state.value
        val over = s.result != null
        if (over) showResult(wait = !resigned)
        if (!s.youMoved) return
        val pgn = pgn()
        val game = kept
        fun failed(what: String, e: Exception) { if (game === kept) _state.update { it.copy(error = "$what${e.message?.let { m -> " ($m)" } ?: ""}.") } }
        viewModelScope.launch {
            val review = withContext(NonCancellable) {
                val id = try { store(game, pgn, s.userSide) } catch (e: Exception) { failed("This game could not be saved in Games", e); return@withContext null }
                if (!over) null else try { c.openReview(id, s.userSide) } catch (e: Exception) { failed("Stockfish could not start the review", e); null }
            }
            if (review != null && game === kept && _state.value.result != null) follow(review)
        }
    }

    /** [wait]: the move that ended the game is seen on the board first. */
    private fun showResult(wait: Boolean) {
        resultJob?.cancel()
        if (wait) resultJob = viewModelScope.launch { delay(LAST_MOVE_MILLIS); openResult() } else openResult()
    }

    fun openResult() = _state.update { if (it.result == null || it.setup) it else it.copy(resultOpen = true) }

    /** To the last position, where the moves can be looked at. */
    fun closeResult() = _state.update { it.copy(resultOpen = false) }

    private fun leaveResult() {
        resultJob?.cancel(); reviewJob?.cancel()
        _state.update { it.copy(resultOpen = false, review = null) }
    }

    private fun follow(reviewId: String) {
        reviewJob?.cancel()
        reviewJob = viewModelScope.launch {
            try { c.reviews.review(reviewId).collect { r -> _state.update { it.copy(review = r) } } } catch (e: CancellationException) { throw e } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: "The review stopped") }
            }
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

    /** The review that began when the game ended, or a new one if that failed; [onReady] gets its id for navigation. */
    fun reviewGame(onReady: (String) -> Unit) {
        val s = _state.value
        if (s.reviewing || s.result == null || !s.youMoved) return
        _state.update { it.copy(reviewing = true, error = null) }
        val pgn = pgn()
        val game = kept
        viewModelScope.launch {
            runCatching {
                c.openReview(store(game, pgn, s.userSide), s.userSide)
            }.onSuccess { id -> _state.update { it.copy(reviewing = false) }; follow(id); onReady(id) }
                .onFailure { e -> if (e is CancellationException) throw e; _state.update { it.copy(reviewing = false, error = e.message ?: "Could not store the game") } }
        }
    }

    fun pgn(): String {
        val s = _state.value
        val luna = s.strength.opponent
        val result = s.result?.replace(DRAW, "1/2-1/2") ?: "*"
        val white = if (s.userSide == Side.WHITE) "You" else luna
        val black = if (s.userSide == Side.BLACK) "You" else luna
        return s.tree.toPgn(mapOf("Event" to "Knightly Play", "Date" to kept.date.format(PGN_DATE), "White" to white, "Black" to black, "Result" to result), result)
    }

    /** The game so far at the move on the board. */
    fun gameAt(): GameAt = _state.value.let { it.tree.gameAt(it.current, pgn(), it.orientation) }

    private companion object {
        const val LUNA_MILLIS = 2_500L
        const val LAST_MOVE_MILLIS = 1_200L
        val PGN_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy.MM.dd", java.util.Locale.ROOT)
    }
}
