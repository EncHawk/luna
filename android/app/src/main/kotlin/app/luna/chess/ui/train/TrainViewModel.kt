package app.luna.chess.ui.train

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.luna.chess.core.BoardPrefs
import app.luna.chess.core.Card
import app.luna.chess.core.CardGrade
import app.luna.chess.core.DeckStats
import app.luna.chess.core.model.Line
import app.luna.chess.core.model.PositionView
import app.luna.chess.core.model.Side
import app.luna.chess.di.AppContainer
import app.luna.chess.ui.common.EngineWalk
import app.luna.chess.ui.luna.LunaChat
import app.luna.chess.ui.luna.LunaTopic
import app.luna.chess.ui.luna.LunaTopics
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
)

class TrainViewModel(private val c: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(TrainState())
    val state: StateFlow<TrainState> = _state.asStateFlow()
    val chat = LunaChat(c.luna, viewModelScope) { c.settings.settings.value.humanRating }
    /** Only after grading: before it the arrows would give the answer away. */
    val walk = EngineWalk(c, viewModelScope)
    private var linesJob: Job? = null

    init {
        viewModelScope.launch { c.settings.settings.collect { s -> _state.update { it.copy(board = s.board) } } }
        viewModelScope.launch {
            c.deck.stats.collect { st ->
                val more = st.total > _state.value.stats.total
                _state.update { it.copy(stats = st) }
                if (more && !_state.value.loading) added()
            }
        }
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

    /** Cards were made while the deck was open in its tab. The one on the board stays; an empty deck shows the first. */
    private suspend fun added() {
        val due = runCatching { c.deck.dueCards() }.getOrNull() ?: return
        _state.update { it.copy(due = due) }
        if (_state.value.current == null) show(due.firstOrNull())
    }

    /** When the current card appeared; the grade sends the thinking time like the desktop deck. */
    private var shownAtMillis = System.currentTimeMillis()

    private fun show(card: Card?) {
        shownAtMillis = System.currentTimeMillis()
        linesJob?.cancel()
        walk.clear()
        chat.position(null)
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
                    if (_state.value.current == card) _state.value.view?.let { walk.begin(it, g.bestMove.uci) }
                    linesJob = viewModelScope.launch {
                        val last = runCatching { c.engine.analyze(card.fen, 8, 3).lastOrNull() }.getOrNull()
                        _state.update { it.copy(lines = last?.lines.orEmpty(), linesLoading = false) }
                        if (_state.value.current == card) walk.known(last?.lines.orEmpty())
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

    fun topic(): LunaTopic? {
        val s = _state.value
        return LunaTopics.move(s.result?.playedMove?.san ?: return null, s.view?.turn ?: return null)
    }

    /** Only after grading: before it Luna would give the answer away. */
    fun explain() {
        val card = _state.value.current ?: return
        if (_state.value.result == null) return
        _state.update { it.copy(explainOpen = true) }
        chat.position(card.fen)
        topic()?.let(chat::ask)
    }

    fun closeExplain() = _state.update { it.copy(explainOpen = false) }
    fun flip() = _state.update { it.copy(orientation = it.orientation.opposite) }
    fun togglePreview(line: Line) = _state.update { it.copy(previewLine = if (it.previewLine?.rank == line.rank) null else line) }
    fun toggleSection(id: String) = _state.update { it.copy(openSection = if (it.openSection == id) null else id) }
}
