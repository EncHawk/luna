package app.luna.chess.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.luna.chess.core.BoardPrefs
import app.luna.chess.core.HubListing
import app.luna.chess.core.ModelLibrary
import app.luna.chess.core.Settings
import app.luna.chess.di.AppContainer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Settings apply immediately (mobile convention) instead of the web form's Save / Discard. */
class SettingsViewModel(private val c: AppContainer) : ViewModel() {
    val settings: StateFlow<Settings> = c.settings.settings
    val models: StateFlow<ModelLibrary> = c.narrator.models

    fun update(transform: (Settings) -> Settings) { viewModelScope.launch { c.settings.update { transform(it).clamped() } } }
    fun updateBoard(transform: (BoardPrefs) -> BoardPrefs) = update { it.copy(board = transform(it.board)) }

    fun resetDefaults() = update { Settings() }
}

internal fun Settings.clamped() = copy(
    depth = depth.coerceIn(Settings.DEPTH_RANGE),
    multiPv = multiPv.coerceIn(Settings.MULTIPV_RANGE),
    reviewDepth = reviewDepth.coerceIn(Settings.REVIEW_DEPTH_RANGE),
    humanRating = if (humanRating in Settings.HUMAN_RATINGS) humanRating else 1500,
)

data class ModelsUi(
    val busy: Boolean = false,
    val message: String? = null,
    val error: String? = null,
    val repo: String = "",
    val listing: HubListing? = null,
    val selectedFile: String? = null,
    val hubAccepted: Boolean = false,
    val catalogAccepted: Set<String> = emptySet(),
    val localPath: String = "",
    val copyLocal: Boolean = false,
    val confirmDelete: String? = null,
)

class ModelsViewModel(private val c: AppContainer) : ViewModel() {
    val library: StateFlow<ModelLibrary> = c.narrator.models
    private val _ui = MutableStateFlow(ModelsUi())
    val ui: StateFlow<ModelsUi> = _ui.asStateFlow()

    private fun action(done: String? = null, work: suspend () -> Unit) {
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true, error = null, message = null) }
        viewModelScope.launch {
            runCatching { work() }
                .onSuccess { _ui.update { it.copy(busy = false, message = done) } }
                .onFailure { e -> _ui.update { it.copy(busy = false, error = e.message ?: "Action failed") } }
        }
    }

    fun refresh() = action("Model list refreshed.") { c.narrator.refreshModels() }
    fun runActive() = action { val state = c.narrator.runActiveModel(); _ui.update { it.copy(message = "Narrator $state.") } }
    fun activate(file: String) = action("Selected in model mode. It loads lazily on your next explanation.") { c.narrator.activate(file) }
    fun askDelete(file: String?) = _ui.update { it.copy(confirmDelete = file) }
    fun delete(file: String) = action("Model removed; disk space freed.") { c.narrator.delete(file); _ui.update { it.copy(confirmDelete = null) } }
    fun acceptCatalog(file: String, accepted: Boolean) = _ui.update { it.copy(catalogAccepted = if (accepted) it.catalogAccepted + file else it.catalogAccepted - file) }
    fun installCatalog(file: String) = action("Download started.") { c.narrator.installFromCatalog(file); _ui.update { it.copy(catalogAccepted = it.catalogAccepted - file) } }
    fun setRepo(text: String) = _ui.update { it.copy(repo = text, listing = null, hubAccepted = false) }
    fun listRepo() = action { val l = c.narrator.listHubRepo(_ui.value.repo); _ui.update { it.copy(listing = l, selectedFile = null, hubAccepted = false) } }
    fun selectHubFile(path: String) = _ui.update { it.copy(selectedFile = path, hubAccepted = false) }
    fun acceptHub(accepted: Boolean) = _ui.update { it.copy(hubAccepted = accepted) }
    fun installHub() {
        val u = _ui.value
        val l = u.listing ?: return
        val file = u.selectedFile ?: return
        if (!u.hubAccepted) return
        action("Download started.") { c.narrator.installFromHub(l.repo, l.revision, file); _ui.update { it.copy(hubAccepted = false) } }
    }
    fun setLocalPath(text: String) = _ui.update { it.copy(localPath = text) }
    fun setCopyLocal(copy: Boolean) = _ui.update { it.copy(copyLocal = copy) }
    fun importLocal() = action("Local model imported. Activate it from the installed list.") { c.narrator.importLocal(_ui.value.localPath, _ui.value.copyLocal) }
    fun pause() = action { c.narrator.pauseDownload() }
    fun resume() = action { c.narrator.resumeDownload() }
    fun cancelDownload() = action("Download cancelled; partial file removed.") { c.narrator.cancelDownload() }
}
