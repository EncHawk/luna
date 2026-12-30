package app.luna.chess.ui.openings

import app.luna.chess.core.model.PositionView
import app.luna.chess.di.AppContainer
import app.luna.chess.ui.analyze.AnalysisMemory
import app.luna.chess.ui.analyze.AnalysisUi
import app.luna.chess.ui.analyze.KnownAnalysis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Stockfish on the position in front of the player, as on Analyze: what is already known shows at once and only gets deeper. */
class LiveAnalysis(private val c: AppContainer, private val scope: CoroutineScope) {
    private val memory = AnalysisMemory()
    private val _state = MutableStateFlow(AnalysisUi())
    /** Always about the position last given to [show]. */
    val state: StateFlow<AnalysisUi> = _state.asStateFlow()
    private var view: PositionView? = null
    private var job: Job? = null

    /** [parentFen] is the position before the last move, whose lines may already contain this one. */
    fun show(next: PositionView, parentFen: String? = null) {
        if (next.fen == view?.fen && job?.isActive == true) return
        view = next
        start(parentFen)
    }

    fun toggle() { _state.update { it.copy(enabled = !it.enabled) }; restart() }

    fun restart() = start(null)

    /** Nothing is on the board any more (or Stockfish is walking its own line). */
    fun stop() {
        job?.cancel(); view = null
        _state.update { AnalysisUi(enabled = it.enabled) }
    }

    private fun start(parentFen: String?) {
        job?.cancel()
        val at = view ?: return
        if (!_state.value.enabled) { _state.value = AnalysisUi(enabled = false); return }
        val settings = c.settings.settings.value
        val multiPv = settings.multiPv
        val known = memory.recall(at.fen)
        if (known != null && known.depth >= settings.depth && known.multiPv >= multiPv) {
            _state.value = AnalysisUi(depth = known.depth, lines = known.lines.take(multiPv))
            return
        }
        val shown = known ?: parentFen?.let { fen -> at.lastMove?.let { AnalysisMemory.carry(memory.recall(fen), it.uci, at) } }
        _state.value = AnalysisUi(searching = true, depth = shown?.depth, lines = shown?.lines.orEmpty().take(multiPv))
        job = scope.launch {
            try {
                c.engine.analyze(at.fen, settings.depth, multiPv).collect { u ->
                    memory.remember(at.fen, KnownAnalysis(u.lines, u.depth, multiPv))
                    val (depth, lines) = if (u.final) u.depth to u.lines else AnalysisMemory.merge(shown, u.depth, u.lines, multiPv)
                    _state.update { it.copy(depth = depth, lines = lines, nps = u.nps, terminal = u.terminal) }
                }
                _state.update { it.copy(searching = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                _state.update { it.copy(searching = false, error = t.message ?: "Engine error") }
            }
        }
    }
}
