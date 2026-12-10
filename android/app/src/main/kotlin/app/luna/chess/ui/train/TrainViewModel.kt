package app.luna.chess.ui.train

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.luna.chess.core.BoardPrefs
import app.luna.chess.core.Card
import app.luna.chess.core.CardGrade
import app.luna.chess.core.DeckStats
import app.luna.chess.core.ExplainRequest
import app.luna.chess.core.QuestionType
import app.luna.chess.core.model.Level
import app.luna.chess.core.model.Line
import app.luna.chess.core.model.PositionView
import app.luna.chess.core.model.Side
import app.luna.chess.di.AppContainer
import app.luna.chess.ui.narration.NarrationController
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

object TrainSections {
    const val CARD = "card"
    const val DUE = "due"
    const val PATTERNS = "patterns"
    const val FEN = "fen"
}

data class TrainState(
    val loading: Boolean = true,
    val due: List<Card> = emptyList(),
    val current: Card? = null,
    val view: PositionView? = null,
    /** Oriented once per card: the side to move sits at the bottom. */
    val orientation: Side = Side.WHITE,
    val guess: String? = null,
    val grading: Boolean = false,
    val result: CardGrade? = null,
    /** Engine lines, requested only after grading so nothing can leak the answer. */
    val lines: List<Line> = emptyList(),
    val linesLoading: Boolean = false,
    val previewLine: Line? = null,
    val stats: DeckStats = DeckStats(),
    val error: String? = null,
    val openSection: String? = TrainSections.CARD,
    val explainOpen: Boolean = false,
    val board: BoardPrefs = BoardPrefs(),
    val level: Level = Level.INTERMEDIATE,
)

class TrainViewModel(private val c: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(TrainState())
    val state: StateFlow<TrainState> = _state.asStateFlow()
    val narration = NarrationController(c.narrator, viewModelScope)
    private var linesJob: Job? = null

    init {
        viewModelScope.launch { c.settings.settings.collect { s -> _state.update { it.copy(board = s.board, level = s.defaultLevel) } } }
        viewModelScope.launch { c.deck.stats.collect { st -> _state.update { it.copy(stats = st) } } }
        load()
    }

    fun load(preferId: String? = null) {
        _state.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            runCatching { c.deck.dueCards() }
                .onSuccess { due ->
                    _state.update { it.copy(loading = false, due = due) }
                    show(due.firstOrNull { it.id == preferId } ?: due.firstOrNull())
                }
                .onFailure { e -> _state.update { it.copy(loading = false, error = e.message) } }
        }
    }

    /** When the current card appeared; the grade sends the thinking time like the desktop deck. */
    private var shownAtMillis = System.currentTimeMillis()

    private fun show(card: Card?) {
        shownAtMillis = System.currentTimeMillis()
        linesJob?.cancel()
        narration.reset()
        val view = card?.let { c.chess.view(it.fen) }
        _state.update {
            it.copy(current = card, view = view, orientation = view?.turn ?: Side.WHITE, guess = null, result = null, lines = emptyList(), previewLine = null, explainOpen = false)
        }
    }

    fun selectCard(id: String) { _state.value.due.firstOrNull { it.id == id }?.let(::show); _state.update { it.copy(openSection = TrainSections.CARD) } }

    fun choose(uci: String) { if (_state.value.result == null && !_state.value.grading) _state.update { it.copy(guess = uci) } }

    fun grade() {
        val s = _state.value
        val card = s.current ?: return
        val guess = s.guess ?: return
        _state.update { it.copy(grading = true, error = null) }
        viewModelScope.launch {
            runCatching { c.deck.grade(card.id, guess, elapsedMs = System.currentTimeMillis() - shownAtMillis, hintsUsed = 0) }
                .onSuccess { g ->
                    _state.update { it.copy(grading = false, result = g, linesLoading = true) }
                    linesJob = viewModelScope.launch {
                        val last = runCatching { c.engine.analyze(card.fen, 8, 3).lastOrNull() }.getOrNull()
                        _state.update { it.copy(lines = last?.lines.orEmpty(), linesLoading = false) }
                    }
                }
                .onFailure { e -> _state.update { it.copy(grading = false, error = e.message) } }
        }
    }

    /** Next due card (also "Skip to next card" before grading). */
    fun next() {
        val s = _state.value
        val remaining = s.due.filterNot { it.id == s.current?.id }
        if (s.result != null) load() else show(remaining.firstOrNull() ?: s.current)
    }

    fun explain() {
        val s = _state.value
        val card = s.current ?: return
        val result = s.result ?: return
        _state.update { it.copy(explainOpen = true) }
        narration.explain(ExplainRequest(card.fen, QuestionType.WHY_MISTAKE, s.level, playedUci = result.playedMove.uci))
    }

    fun closeExplain() = _state.update { it.copy(explainOpen = false) }
    fun flip() = _state.update { it.copy(orientation = it.orientation.opposite) }
    fun togglePreview(line: Line) = _state.update { it.copy(previewLine = if (it.previewLine?.rank == line.rank) null else line) }
    fun toggleSection(id: String) = _state.update { it.copy(openSection = if (it.openSection == id) null else id) }
    fun setLevel(level: Level) { viewModelScope.launch { c.settings.update { it.copy(defaultLevel = level) } } }
}
