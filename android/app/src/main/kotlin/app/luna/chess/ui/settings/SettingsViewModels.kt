package app.luna.chess.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.luna.chess.core.BoardPrefs
import app.luna.chess.core.EngineStatus
import app.luna.chess.core.Feature
import app.luna.chess.core.LunaModelState
import app.luna.chess.core.LunaStatus
import app.luna.chess.core.ModelState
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
    val model: StateFlow<LunaModelState> = c.models.model
    val engine: StateFlow<EngineStatus> = c.engine.status
    val cloud: Boolean = c.cloud
    val deepReview: Boolean = c.enabled(Feature.DEEP_REVIEW)
    val humanMoves: Boolean = c.enabled(Feature.HUMAN_MOVES)

    /** Review depth choices: above 16 only when [Feature.DEEP_REVIEW] is on. */
    val reviewDepthRange: IntRange = if (deepReview) Settings.REVIEW_DEPTH_RANGE else Settings.REVIEW_DEPTH_RANGE.first..16
    /** Marked on the depth sliders. On the phone's own Stockfish these depths would be slow and warm, so only with the cloud. */
    val recommendedDepth: IntRange? = Settings.RECOMMENDED_DEPTH.takeIf { cloud && it.last <= reviewDepthRange.last }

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

data class LunaModelUi(val message: String? = null, val error: String? = null, val confirm: Confirm? = null) {
    enum class Confirm { DELETE, DISCARD, METERED }
}

/** Settings → Luna model. The download itself lives in the store and goes on without this screen. */
class LunaModelViewModel(private val c: AppContainer) : ViewModel() {
    val model: StateFlow<LunaModelState> = c.models.model
    val luna: StateFlow<LunaStatus> = c.luna.status
    val cloud: Boolean = c.cloud
    private val _ui = MutableStateFlow(LunaModelUi())
    val ui: StateFlow<LunaModelUi> = _ui.asStateFlow()

    private fun action(done: String? = null, work: suspend () -> String?) {
        _ui.value = LunaModelUi()
        viewModelScope.launch {
            runCatching { work() }
                .onSuccess { said -> _ui.update { it.copy(message = said ?: done) } }
                .onFailure { e -> _ui.update { it.copy(error = e.message ?: "That did not work") } }
        }
    }

    fun confirm(what: LunaModelUi.Confirm?) = _ui.update { it.copy(confirm = what) }
    /** Starts or resumes; what is already on the phone is never downloaded again. */
    fun download(allowMetered: Boolean = false) = action { c.models.download(allowMetered); null }
    fun pause() = action { c.models.pause(); null }
    fun discard() = action("The partial download is gone.") { c.models.discardDownload(); null }
    /** Android's file access was turned on or off: the model moves, or is found again. */
    fun fileAccessChanged() = action { c.models.refresh(); null }
    fun refresh() = action { c.models.refresh(); if (model.value.state == ModelState.READY) "Luna's model is here and complete." else "No complete model found." }
    fun importLocal(uri: String) = action("Luna's model is installed.") { c.models.importLocal(uri); null }
    fun verify() = action { if (c.models.verify()) "The model file is intact." else throw IllegalStateException("The model file is damaged. Download it again.") }
    fun delete() = action("The model is deleted; its space is free again.") { c.luna.sleep(); c.models.delete(); null }
    fun sleep() = action("Luna is asleep.") { c.luna.sleep(); null }
}
