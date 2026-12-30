package app.luna.chess.ui.learn

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.luna.chess.core.BoardPrefs
import app.luna.chess.core.GuessResult
import app.luna.chess.core.Hint
import app.luna.chess.core.SocraticCoach
import app.luna.chess.core.SocraticRound
import app.luna.chess.core.SocraticSource
import app.luna.chess.core.model.Level
import app.luna.chess.core.model.Line
import app.luna.chess.core.model.PositionView
import app.luna.chess.core.model.Side
import app.luna.chess.di.AppContainer
import app.luna.chess.ui.common.EngineWalk
import app.luna.chess.ui.luna.LunaChat
import app.luna.chess.ui.luna.LunaTopic
import app.luna.chess.ui.luna.LunaTopics
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class LearnStatus { IDLE, LOADING, ASKING, REVEALED }
enum class SourceKind(val label: String) { BOARD("Current board / FEN"), REVIEW("Review mistake"), CARD("Due card") }
enum class Busy { HINT, GUESS }

data class LearnState(
    val status: LearnStatus = LearnStatus.IDLE,
    val source: SourceKind = SourceKind.BOARD,
    val fen: String,
    val reviewId: String = "",
    val ply: String = "",
    val cardId: String = "",
    val round: SocraticRound? = null,
    val view: PositionView? = null,
    /** Set once per round from the side to move; moves never flip it. */
    val orientation: Side = Side.WHITE,
    val hints: List<Hint> = emptyList(),
    val hintPage: Int? = null,
    val guess: String? = null,
    val confirmed: Boolean = false,
    val busy: Busy? = null,
    val result: GuessResult? = null,
    val error: String? = null,
    val previewLine: Line? = null,
    val explainOpen: Boolean = false,
    val openSection: String? = "round",
    val board: BoardPrefs = BoardPrefs(),
    val level: Level = Level.INTERMEDIATE,
) {
    val scoreCap: Int get() = hints.lastOrNull()?.scoreCap ?: SocraticCoach.SCORE_CAPS[0]
    val revealed: Boolean get() = status == LearnStatus.REVEALED && result != null
    val interactive: Boolean get() = status == LearnStatus.ASKING && busy == null && !confirmed
}

class LearnViewModel(private val c: AppContainer, handle: SavedStateHandle) : ViewModel() {
    private val argFen: String? = handle.get<String>("fen")
    private val argReview: String? = handle.get<String>("reviewId")
    private val argPly: String? = handle.get<String>("ply")
    private val argCard: String? = handle.get<String>("cardId")

    private val _state = MutableStateFlow(
        LearnState(
            source = when { argReview != null -> SourceKind.REVIEW; argCard != null -> SourceKind.CARD; else -> SourceKind.BOARD },
            fen = argFen ?: c.chess.startFen,
            reviewId = argReview ?: "", ply = argPly ?: "", cardId = argCard ?: "",
        ),
    )
    val state: StateFlow<LearnState> = _state.asStateFlow()
    val chat = LunaChat(c.luna, viewModelScope) { c.settings.settings.value.humanRating }

    /** Only after the reveal: before it the arrows would give the answer away. */
    val walk = EngineWalk(c, viewModelScope)

    init {
        viewModelScope.launch { c.settings.settings.collect { s -> _state.update { it.copy(board = s.board, level = s.defaultLevel) } } }
        // Arriving from "Guess this move", "Train this game", a card or a position starts the round at once.
        if (argFen != null || argReview != null || argCard != null) start()
    }

    fun setSource(s: SourceKind) = _state.update { it.copy(source = s) }
    fun setFen(t: String) = _state.update { it.copy(fen = t) }
    fun setReviewId(t: String) = _state.update { it.copy(reviewId = t) }
    fun setPly(t: String) = _state.update { it.copy(ply = t.filter(Char::isDigit)) }
    fun setCardId(t: String) = _state.update { it.copy(cardId = t) }

    fun start() {
        val s = _state.value
        val source = when (s.source) {
            SourceKind.BOARD -> SocraticSource.FromFen(s.fen)
            SourceKind.REVIEW -> SocraticSource.FromReview(s.reviewId, s.ply.toIntOrNull())
            SourceKind.CARD -> SocraticSource.FromCard(s.cardId.ifBlank { null })
        }
        chat.position(null); walk.clear()
        _state.update { it.copy(status = LearnStatus.LOADING, error = null, result = null, hints = emptyList(), guess = null, confirmed = false, previewLine = null) }
        viewModelScope.launch {
            runCatching { c.socratic.start(source) }
                .onSuccess { round ->
                    val view = c.chess.view(round.fen)
                    _state.update { it.copy(status = LearnStatus.ASKING, round = round, view = view, orientation = view.turn) }
                }
                .onFailure { e -> _state.update { it.copy(status = LearnStatus.IDLE, error = e.message ?: "Could not start a round") } }
        }
    }

    fun hint() {
        val round = _state.value.round ?: return
        if (_state.value.hints.size >= 3 || _state.value.confirmed) return
        _state.update { it.copy(busy = Busy.HINT) }
        viewModelScope.launch {
            runCatching { c.socratic.hint(round.handleId) }
                .onSuccess { h -> _state.update { it.copy(busy = null, hints = it.hints + h, hintPage = null) } }
                .onFailure { e -> _state.update { it.copy(busy = null, error = e.message) } }
        }
    }

    fun readHint(index: Int) = _state.update { it.copy(hintPage = index) }

    /** Picking a move on the board (or in the list) only selects the guess; it is locked by [confirm]. */
    fun choose(uci: String) { if (_state.value.interactive) _state.update { it.copy(guess = uci) } }

    fun confirm() {
        val s = _state.value
        val round = s.round ?: return
        val guess = s.guess ?: return
        _state.update { it.copy(confirmed = true, busy = Busy.GUESS, error = null) }
        viewModelScope.launch {
            runCatching { c.socratic.guess(round.handleId, guess) }
                .onSuccess { r ->
                    _state.update { it.copy(busy = null, status = LearnStatus.REVEALED, result = r) }
                    if (_state.value.round == round) _state.value.view?.let { walk.begin(it, r.bestMove.uci, r.lines) }
                }
                .onFailure { e -> _state.update { it.copy(busy = null, error = e.message) } }
        }
    }

    fun newRound() { chat.position(null); walk.clear(); _state.update { it.copy(status = LearnStatus.IDLE, round = null, view = null, result = null, hints = emptyList(), guess = null, confirmed = false, explainOpen = false) } }

    fun topic(): LunaTopic? {
        val r = _state.value.result ?: return null
        return LunaTopics.move(r.move.san, _state.value.view?.turn ?: return null, r.classification)
    }

    /** Only after the reveal: before it Luna would give the answer away. */
    fun explain() {
        val s = _state.value
        if (!s.revealed) return
        _state.update { it.copy(explainOpen = true) }
        chat.position(s.round?.fen)
        topic()?.let(chat::ask)
    }

    fun closeExplain() = _state.update { it.copy(explainOpen = false) }
    fun flip() = _state.update { it.copy(orientation = it.orientation.opposite) }
    fun togglePreview(line: Line) = _state.update { it.copy(previewLine = if (it.previewLine?.rank == line.rank) null else line) }
    fun toggleSection(id: String) = _state.update { it.copy(openSection = if (it.openSection == id) null else id) }
    fun setLevel(level: Level) { viewModelScope.launch { c.settings.update { it.copy(defaultLevel = level) } } }
}
