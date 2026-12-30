package app.luna.chess.ui.common

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import app.luna.chess.core.EngineAnalysis
import app.luna.chess.core.model.Line
import app.luna.chess.core.model.Move
import app.luna.chess.core.model.PositionView
import app.luna.chess.core.model.Squares
import app.luna.chess.core.tree.MoveTree
import app.luna.chess.di.AppContainer
import app.luna.chess.ui.analyze.AnalysisMemory
import app.luna.chess.ui.analyze.KnownAnalysis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Finds the move Forward plays past the end of a line. Port of web/state/bestMove.ts. */
class BestMoves(private val c: AppContainer, private val engine: EngineAnalysis = c.engine) {
    private val memory = AnalysisMemory()

    fun lines(fen: String): List<Line> = memory.recall(fen)?.lines.orEmpty()

    /** Lines a screen already shows for [fen], so their rest stays known after the first move. */
    fun remember(fen: String, lines: List<Line>) {
        lines.firstOrNull()?.let { memory.remember(fen, KnownAnalysis(lines, it.depth, lines.size)) }
    }

    /** After [uci] was played from [fen], the rest of its line is what is known about [next]. */
    fun carry(fen: String, uci: String, next: PositionView) {
        AnalysisMemory.carry(memory.recall(fen), uci, next)?.let { memory.remember(next.fen, it) }
    }

    /** The best move already known deeply enough, without searching. */
    fun known(fen: String): Move? = memory.recall(fen)?.takeIf { it.depth >= DEPTH }?.lines?.firstOrNull()?.move

    /** Searches until the answer is no longer a shallow guess. Null when the game is over. */
    suspend fun find(fen: String): Move? {
        known(fen)?.let { return it }
        val s = c.settings.settings.value
        return engine.analyze(fen, s.depth, s.multiPv)
            .onEach { memory.remember(fen, KnownAnalysis(it.lines, it.depth, s.multiPv)) }
            .firstOrNull { it.final || it.depth >= DEPTH && it.lines.isNotEmpty() }?.lines?.firstOrNull()?.move
    }

    /** Depth a search must reach before its first line is played, so a quick press never plays a shallow guess. */
    companion object { const val DEPTH = 12 }
}

data class EngineWalkState(
    /** The position the walk starts from; null while there is nothing to walk (or the answer must stay hidden). */
    val from: PositionView? = null,
    val tree: MoveTree? = null,
    val current: Int = MoveTree.ROOT,
    val view: PositionView? = null,
    val lines: List<Line> = emptyList(),
    val searching: Boolean = false,
    val error: String? = null,
) {
    /** The board is on one of the engine's moves, not on the position itself. */
    val away: Boolean get() = current != MoveTree.ROOT
    val canLast: Boolean get() = tree?.node(current)?.children?.isNotEmpty() == true
    val canNext: Boolean get() = canLast || !searching && (if (away) view else from)?.legalMoves?.isNotEmpty() == true
}

/**
 * Stockfish's own line from one position (a graded card, a revealed guess), walked with the arrows: forward plays its
 * best move for whichever side is to move, back retraces. Nothing is saved. Port of web/hooks/engineLine.tsx.
 */
class EngineWalk(private val c: AppContainer, private val scope: CoroutineScope) {
    private val best = BestMoves(c)
    private val _state = MutableStateFlow(EngineWalkState())
    val state: StateFlow<EngineWalkState> = _state.asStateFlow()
    private var first: String? = null
    private var job: Job? = null

    /** Allows walking from [from]; [bestUci] is the answer already on screen, so it is what the first step plays. */
    fun begin(from: PositionView, bestUci: String, lines: List<Line> = emptyList()) {
        clear()
        first = bestUci
        _state.value = EngineWalkState(from = from)
        known(lines)
    }

    /** Engine lines for the starting position, when they arrive later. */
    fun known(lines: List<Line>) { _state.value.from?.let { best.remember(it.fen, lines) } }

    fun clear() { job?.cancel(); first = null; _state.value = EngineWalkState() }

    fun step(delta: Int) {
        val s = _state.value
        val from = s.from ?: return
        val tree = s.tree
        if (delta < 0) { show(tree ?: return stop(), tree.parentOf(s.current) ?: MoveTree.ROOT); return }
        val next = tree?.node(s.current)?.children?.firstOrNull()
        if (next != null) { show(tree, next); return }
        if (!s.canNext) return
        val fen = if (s.away) s.view!!.fen else from.fen
        (if (s.away) best.known(fen)?.uci else first)?.let { play(it); return }
        stop()
        _state.update { it.copy(searching = true, error = null) }
        job = scope.launch {
            try {
                val move = best.find(fen)
                _state.update { it.copy(searching = false) }
                if (move != null) play(move.uci)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                _state.update { it.copy(searching = false, error = t.message ?: "Engine error") }
            }
        }
    }

    fun toStart() { _state.value.tree?.let { show(it, MoveTree.ROOT) } ?: stop() }
    fun toEnd() { val s = _state.value; s.tree?.let { show(it, it.continuation(s.current).lastOrNull() ?: s.current) } }
    fun goTo(id: Int) { _state.value.tree?.let { if (id in it.nodes) show(it, id) } }

    private fun stop() { job?.cancel(); _state.update { it.copy(searching = false) } }

    private fun play(uci: String) {
        val s = _state.value
        val tree = s.tree ?: MoveTree.start(s.from!!.fen)
        val fen = tree.fenAt(s.current)
        val after = c.chess.play(fen, uci) ?: return
        best.carry(fen, uci, after)
        val (grown, id) = tree.add(s.current, uci, after.lastMove!!.san, after.fen)
        show(grown, id)
    }

    private fun show(tree: MoveTree, id: Int) {
        job?.cancel()
        val n = tree.node(id)
        val view = if (id == MoveTree.ROOT) null else c.chess.view(n.fen).copy(lastMove = Move(n.uci, n.san, Squares.parse(n.uci.substring(0, 2))!!, Squares.parse(n.uci.substring(2, 4))!!))
        _state.update { it.copy(tree = tree, current = id, view = view, lines = if (view == null) emptyList() else best.lines(view.fen), searching = false, error = null) }
    }
}

/** The strip while walking: every engine move so far, tappable, and the way back. */
@Composable
fun EngineWalkStrip(s: EngineWalkState, walk: EngineWalk) {
    MoveStrip(s.tree?.let { treeStrip(it, s.current) }.orEmpty(), onSelect = walk::goTo, leading = {
        TextButton(onClick = walk::toStart) { Text("⟲ Back to position") }
    })
}
