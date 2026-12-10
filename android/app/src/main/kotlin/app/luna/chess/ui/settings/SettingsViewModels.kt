package app.luna.chess.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.luna.chess.core.BoardPrefs
import app.luna.chess.core.EngineStatus
import app.luna.chess.core.Feature
import app.luna.chess.core.HubListing
import app.luna.chess.core.ModelLibrary
import app.luna.chess.core.Settings
import app.luna.chess.di.AppContainer
import app.luna.chess.di.enabled
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Settings apply immediately (mobile convention) instead of the web form's Save / Discard. */
class SettingsViewModel(private val c: AppContainer) : ViewModel() {
    val settings: StateFlow<Settings> = c.settings.settings
    val models: StateFlow<ModelLibrary> = c.models.models
    val engine: StateFlow<EngineStatus> = c.engine.status
    val deepReview: Boolean = c.enabled(Feature.DEEP_REVIEW)
    val modelNarration: Boolean = c.enabled(Feature.MODEL_NARRATION)
    val humanMoves: Boolean = c.enabled(Feature.HUMAN_MOVES)

    /** Review depth choices: above 16 only when [Feature.DEEP_REVIEW] is on. */
    val reviewDepthRange: IntRange = if (deepReview) Settings.REVIEW_DEPTH_RANGE else Settings.REVIEW_DEPTH_RANGE.first..16

    fun update(transform: (Settings) -> Settings) {
        viewModelScope.launch {
            c.settings.update { old ->
                val next = transform(old).clamped()
                next.copy(reviewDepth = next.reviewDepth.coerceIn(reviewDepthRange))
            }
        }
    }
    fun updateBoard(transform: (BoardPrefs) -> BoardPrefs) = update { it.copy(board = transform(it.board)) }

    fun resetDefaults() = update { Settings() }
}

data class ModelsUi(
    val busy: Boolean = false,
    val message: String? = null,
    val error: String? = null,
    val repo: String = "",
    val listing: HubListing? = null,
    val selectedFile: String? = null,
    val hubAccepted: Boolean = false,
    val catalogAccepted: Set<String> = emptySet(),
    val confirmDelete: String? = null,
)

/** Settings → Narrator models, backed by [app.luna.chess.core.ModelStore]. */
class ModelsViewModel(private val c: AppContainer) : ViewModel() {
    val library: StateFlow<ModelLibrary> = c.models.models
    /** Downloads need the network, which phone v1 does not use (SPEC-ANDROID D6). */
    val downloads: Boolean = c.enabled(Feature.NETWORK)
    private val _ui = MutableStateFlow(ModelsUi())
    val ui: StateFlow<ModelsUi> = _ui.asStateFlow()

    private fun action(done: String? = null, work: suspend () -> Unit) {
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true, error = null, message = null) }
        viewModelScope.launch {
            runCatching { work() }
                .onSuccess { _ui.update { it.copy(busy = false, message = done ?: it.message) } }
                .onFailure { e -> _ui.update { it.copy(busy = false, error = e.message ?: "Action failed") } }
        }
    }

    fun refresh() = action("Model list refreshed.") { c.models.refresh() }
    fun runActive() = action { val state = c.models.runActiveModel(); _ui.update { it.copy(message = "Narrator $state.") } }
    fun activate(file: String) = action("Selected in model mode. It loads lazily on your next explanation.") { c.models.activate(file) }
    fun acceptLicense(file: String) = action("Licence accepted. You can activate the model now.") { c.models.acceptLicense(file) }
    fun verify(file: String) = action { val m = c.models.verify(file); _ui.update { it.copy(message = "${m.name}: ${m.verification.label}.") } }
    fun askDelete(file: String?) = _ui.update { it.copy(confirmDelete = file) }
    fun delete(file: String) = action("Model removed; disk space freed.") { c.models.delete(file); _ui.update { it.copy(confirmDelete = null) } }

    /** [uri] is the SAF document picked by the user; the store copies it into app storage and hashes it. */
    fun importLocal(uri: String, displayName: String?) =
        action("Model imported. Activate it from the installed list.") { c.models.importLocal(uri, displayName) }

    // ---- Downloads (only shown when Feature.NETWORK is on) ----
    fun acceptCatalog(file: String, accepted: Boolean) = _ui.update { it.copy(catalogAccepted = if (accepted) it.catalogAccepted + file else it.catalogAccepted - file) }
    fun installCatalog(file: String) = action("Download started.") { c.models.installFromCatalog(file); _ui.update { it.copy(catalogAccepted = it.catalogAccepted - file) } }
    fun setRepo(text: String) = _ui.update { it.copy(repo = text, listing = null, hubAccepted = false) }
    fun listRepo() = action { val l = c.models.listHubRepo(_ui.value.repo); _ui.update { it.copy(listing = l, selectedFile = null, hubAccepted = false) } }
    fun selectHubFile(path: String) = _ui.update { it.copy(selectedFile = path, hubAccepted = false) }
    fun acceptHub(accepted: Boolean) = _ui.update { it.copy(hubAccepted = accepted) }
    fun installHub() {
        val u = _ui.value
        val l = u.listing ?: return
        val file = u.selectedFile ?: return
        if (!u.hubAccepted) return
        action("Download started.") { c.models.installFromHub(l.repo, l.revision, file); _ui.update { it.copy(hubAccepted = false) } }
    }
    fun pause() = action { c.models.pauseDownload() }
    fun resume() = action { c.models.resumeDownload() }
    fun cancelDownload() = action("Download cancelled; partial file removed.") { c.models.cancelDownload() }
}
