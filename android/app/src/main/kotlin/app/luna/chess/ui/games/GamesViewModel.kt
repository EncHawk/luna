package app.luna.chess.ui.games

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.luna.chess.core.Feature
import app.luna.chess.core.GameSource
import app.luna.chess.core.GameSummary
import app.luna.chess.core.model.Side
import app.luna.chess.di.AppContainer
import app.luna.chess.di.enabled
import app.luna.chess.di.openReview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.YearMonth

enum class GamesTab(val label: String) { IMPORTED("Imported"), LOCAL("Local games") }

data class GamesState(val games: List<GameSummary> = emptyList(), val tab: GamesTab = GamesTab.IMPORTED, val opening: String? = null, val error: String? = null) {
    val shown: List<GameSummary> get() = games.filter { (it.source == GameSource.LOCAL) == (tab == GamesTab.LOCAL) }
}

class GamesViewModel(private val c: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(GamesState())
    val state: StateFlow<GamesState> = _state.asStateFlow()

    init {
        viewModelScope.launch { c.reviews.games.collect { g -> _state.update { it.copy(games = g) } } }
    }

    fun show(tab: GamesTab) = _state.update { it.copy(tab = tab, error = null) }

    fun delete(gameId: String) {
        viewModelScope.launch {
            runCatching { c.reviews.deleteGame(gameId) }.onFailure { e -> _state.update { it.copy(error = e.message) } }
        }
    }

    /** Starts (or reuses) the game's review, then hands the review id to [onReady] for navigation. */
    fun open(gameId: String, onReady: (String) -> Unit) {
        viewModelScope.launch {
            runCatching { c.openReview(gameId) }
                .onSuccess(onReady)
                .onFailure { e -> _state.update { it.copy(error = e.message) } }
        }
    }
}

enum class ImportSource(val label: String) { PGN("PGN"), LICHESS("Lichess"), CHESSCOM("chess.com") }

data class ImportState(
    val source: ImportSource = ImportSource.PGN,
    val pgn: String = "",
    val username: String = "",
    val max: Int = 10,
    val month: String = YearMonth.now().toString(),
    val side: Side? = null,
    val busy: Boolean = false,
    val error: String? = null,
    val games: List<GameSummary> = emptyList(),
    val picked: String? = null,
)

class ImportViewModel(private val c: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(ImportState(games = c.reviews.games.value.filter { it.source != GameSource.LOCAL }))
    val state: StateFlow<ImportState> = _state.asStateFlow()

    /** Lichess and chess.com need the network; phone v1 offers paste, file and share sheet only (D6). */
    val sources: List<ImportSource> =
        if (c.enabled(Feature.NETWORK)) ImportSource.entries else listOf(ImportSource.PGN)

    init {
        // PGN shared from another app (Lichess, chess.com, a file manager) lands here, even while open.
        viewModelScope.launch {
            c.inbox.pgn.collect { pending ->
                if (pending != null) c.inbox.take()?.let { shared -> _state.update { it.copy(pgn = shared, source = ImportSource.PGN, error = null) } }
            }
        }
    }

    fun setSource(s: ImportSource) = _state.update { it.copy(source = s, error = null) }
    fun setPgn(text: String) = _state.update { it.copy(pgn = text) }
    fun setUsername(text: String) = _state.update { it.copy(username = text) }
    fun setMax(n: Int) = _state.update { it.copy(max = n.coerceIn(1, 50)) }
    fun setMonth(m: String) = _state.update { it.copy(month = m) }
    fun setSide(side: Side?) = _state.update { it.copy(side = side) }
    fun pick(id: String) = _state.update { it.copy(picked = id) }

    /** Reads a picked PGN file's text (capped at 1 MB like the web dialog). */
    fun loadFile(bytes: ByteArray?) {
        if (bytes == null) return
        if (bytes.size > 1024 * 1024) { _state.update { it.copy(error = "PGN exceeds 1 MB") }; return }
        _state.update { it.copy(pgn = bytes.decodeToString(), source = ImportSource.PGN, error = null) }
    }

    fun import() {
        val s = _state.value
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            runCatching {
                when (s.source) {
                    ImportSource.PGN -> c.reviews.importPgn(s.pgn, s.side)
                    ImportSource.LICHESS -> c.reviews.importLichess(s.username, s.max, s.side)
                    ImportSource.CHESSCOM -> {
                        val ym = runCatching { YearMonth.parse(s.month) }.getOrElse { throw IllegalArgumentException("Month must look like 2026-12") }
                        c.reviews.importChessCom(s.username, ym.year, ym.monthValue, s.side)
                    }
                }
            }.onSuccess { imported ->
                _state.update { it.copy(busy = false, games = imported + it.games.filterNot { g -> imported.any { i -> i.id == g.id } }, picked = imported.firstOrNull()?.id) }
            }.onFailure { e -> _state.update { it.copy(busy = false, error = e.message ?: "Import failed") } }
        }
    }

    fun reviewPicked(onReady: (String) -> Unit) {
        val id = _state.value.picked ?: return
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            runCatching { c.openReview(id) }
                .onSuccess { _state.update { s -> s.copy(busy = false) }; onReady(it) }
                .onFailure { e -> _state.update { it.copy(busy = false, error = e.message) } }
        }
    }
}
