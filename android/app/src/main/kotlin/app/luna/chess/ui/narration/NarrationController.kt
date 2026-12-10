package app.luna.chess.ui.narration

import app.luna.chess.core.Claim
import app.luna.chess.core.EvidencePacket
import app.luna.chess.core.ExplainRequest
import app.luna.chess.core.NarrationEvent
import app.luna.chess.core.Narrator
import app.luna.chess.core.NarratorMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class NarrationUi(
    val text: String = "",
    val claims: List<Claim> = emptyList(),
    val status: String? = null,
    val notice: String? = null,
    val mode: NarratorMode? = null,
    val error: String? = null,
    val request: ExplainRequest? = null,
) {
    val streaming: Boolean get() = status != null
}

/** Streams one explanation at a time; a new request cancels the previous stream (as the web panel does). */
class NarrationController(private val narrator: Narrator, private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(NarrationUi())
    val state: StateFlow<NarrationUi> = _state.asStateFlow()
    private var job: Job? = null

    fun explain(request: ExplainRequest) {
        job?.cancel()
        _state.value = NarrationUi(status = "Building evidence…", request = request)
        job = scope.launch {
            try {
                narrator.explain(request).collect { e ->
                    when (e) {
                        is NarrationEvent.Status -> _state.update {
                            it.copy(status = e.message, notice = if (e.message.startsWith("Loading")) e.message else it.notice)
                        }
                        is NarrationEvent.Claims -> _state.update { it.copy(claims = e.claims) }
                        is NarrationEvent.Token -> _state.update { it.copy(text = it.text + e.text) }
                        is NarrationEvent.Done -> _state.update { it.copy(text = e.text, mode = e.mode, status = null) }
                        is NarrationEvent.Error -> _state.update { it.copy(error = e.message, status = null) }
                    }
                }
                _state.update { it.copy(status = null) }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                _state.update { it.copy(error = t.message ?: "Explanation failed", status = null) }
            }
        }
    }

    fun stop() {
        job?.cancel(); job = null
        _state.update { it.copy(status = null) }
    }

    fun reset() { stop(); _state.value = NarrationUi() }

    fun retry() { _state.value.request?.let(::explain) }
}

data class EvidenceUi(val loading: Boolean = false, val packet: EvidencePacket? = null, val error: String? = null)
