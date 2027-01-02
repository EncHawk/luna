package app.luna.chess.ui.analyze

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.luna.chess.core.BoardPrefs
import app.luna.chess.core.Feature
import app.luna.chess.core.FenResult
import app.luna.chess.core.LastMoveRef
import app.luna.chess.core.HumanLike
import app.luna.chess.core.OrientationPref
import app.luna.chess.core.ThreatProbe
import app.luna.chess.core.model.GameStatus
import app.luna.chess.core.model.Line
import app.luna.chess.core.model.Move
import app.luna.chess.core.model.Nag
import app.luna.chess.core.model.Opening
import app.luna.chess.core.model.PositionView
import app.luna.chess.core.model.Score
import app.luna.chess.core.model.Side
import app.luna.chess.core.model.Squares
import app.luna.chess.core.tree.MoveTree
import app.luna.chess.core.tree.PgnImport
import app.luna.chess.core.tree.PgnImporter
import app.luna.chess.core.tree.find
import app.luna.chess.di.AppContainer
import app.luna.chess.ui.common.BestMoves
import app.luna.chess.di.enabled
import app.luna.chess.ui.luna.EvidenceUi
import app.luna.chess.ui.luna.LunaChat
import app.luna.chess.ui.luna.LunaPosition
import app.luna.chess.ui.luna.LunaTopic
import app.luna.chess.ui.luna.LunaTopics
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AnalysisUi(
    val enabled: Boolean = true,
    val searching: Boolean = false,
    val depth: Int? = null,
    val lines: List<Line> = emptyList(),
    val nps: Long = 0,
    val terminal: GameStatus? = null,
    val error: String? = null,
) {
    val score: Score? get() = lines.firstOrNull()?.score
}

data class ThreatUi(val enabled: Boolean = false, val loading: Boolean = false, val probe: ThreatProbe? = null, val error: String? = null)
data class HumanUi(val loading: Boolean = false, val data: HumanLike? = null, val error: String? = null)
data class PvPreview(val line: Line, val ply: Int, val view: PositionView)

enum class AnalyzeSheet { LUNA, EVIDENCE, PGN }

object AnalyzeSections {
    const val ENGINE = "engine"
    const val THREATS = "threats"
    const val HUMAN = "human"
    const val POSITION = "position"
    const val ANNOTATE = "annotate"
    const val MOVES = "moves"
}

data class AnalyzeState(
    val tree: MoveTree,
    val current: Int,
    val view: PositionView,
    val orientation: Side,
    val analysis: AnalysisUi = AnalysisUi(),
    val threat: ThreatUi = ThreatUi(),
    val human: HumanUi = HumanUi(),
    val humanRating: Int = 1500,
    val evidence: EvidenceUi = EvidenceUi(),
    val opening: Opening? = null,
    val preview: PvPreview? = null,
    val openSection: String? = AnalyzeSections.ENGINE,
    val sheet: AnalyzeSheet? = null,
    val moveError: String? = null,
    val fenError: String? = null,
    val warnings: List<String> = emptyList(),
    val message: String? = null,
    val board: BoardPrefs = BoardPrefs(),
    /** Forward was pressed at the end of the line: the best move is played once the search is deep enough. */
    val wantsBest: Boolean = false,
) {
    val displayView: PositionView get() = preview?.view ?: view
    val line: List<Int> get() = tree.lineThrough(current)
    val canPrev: Boolean get() = current != MoveTree.ROOT
    val canLast: Boolean get() = tree.node(current).children.isNotEmpty()
    val canNext: Boolean get() = canLast || analysis.enabled && view.legalMoves.isNotEmpty()
    val atRoot: Boolean get() = current == MoveTree.ROOT
}

class AnalyzeViewModel(private val c: AppContainer, handle: SavedStateHandle) : ViewModel() {
    /** Human-move probabilities need lc0/Maia, which phone v1 does not ship (SPEC-ANDROID D8). */
    val humanMoves: Boolean = c.enabled(Feature.HUMAN_MOVES)
    private val settings get() = c.settings.settings.value

    /** The game the position came from, at that position; or just the position. */
    private val opened: Pair<MoveTree, Int> = handle.get<String>("pgn")
        ?.let { (c.chess.importPgnTree(it) as? PgnImport.Ok)?.tree }
        ?.let { tree -> tree.find(handle.get<String>("at").orEmpty())?.let { tree to it } }
        ?: (MoveTree.start(handle.get<String>("fen")?.let { (c.chess.parseFen(it) as? FenResult.Ok)?.fen } ?: c.chess.startFen) to MoveTree.ROOT)
    private val initialFen: String = opened.first.fenAt(opened.second)

    private val _state = MutableStateFlow(
        AnalyzeState(
            tree = opened.first,
            current = opened.second,
            view = c.chess.view(initialFen).copy(lastMove = moveOf(opened.first, opened.second)),
            orientation = handle.get<String>("bottom")?.let { b -> Side.entries.firstOrNull { it.name == b } } ?: when (settings.orientation) {
                OrientationPref.WHITE -> Side.WHITE
                OrientationPref.BLACK -> Side.BLACK
                OrientationPref.AUTO -> c.chess.view(initialFen).turn
            },
            threat = ThreatUi(enabled = settings.showThreats),
            humanRating = settings.humanRating,
            board = settings.board,
        ),
    )
    val state: StateFlow<AnalyzeState> = _state.asStateFlow()
    val chat = LunaChat(c.luna, viewModelScope) { settings.humanRating }

    private val memory = AnalysisMemory()
    private var analysisJob: Job? = null
    private var threatJob: Job? = null
    private var humanJob: Job? = null
    private var evidenceJob: Job? = null

    init {
        viewModelScope.launch {
            c.settings.settings.collect { s ->
                _state.update { it.copy(board = s.board, humanRating = s.humanRating) }
            }
        }
        viewModelScope.launch {
            c.settings.settings.map { it.depth to it.multiPv }.distinctUntilChanged().collect { restartAnalysis() }
        }
        chat.position(initialFen, lastMoveRef(opened.first, opened.second))
        refreshDerived()
    }

    // ---- Position and tree -------------------------------------------------------------

    private fun moveOf(tree: MoveTree, id: Int): Move? {
        if (id == MoveTree.ROOT) return null
        val n = tree.node(id)
        return Move(n.uci, n.san, Squares.parse(n.uci.substring(0, 2))!!, Squares.parse(n.uci.substring(2, 4))!!)
    }

    private fun select(tree: MoveTree, id: Int) {
        val view = c.chess.view(tree.fenAt(id))
        _state.update {
            it.copy(
                tree = tree, current = id, view = view.copy(lastMove = null), preview = null, moveError = null, wantsBest = false,
                evidence = EvidenceUi(), threat = it.threat.copy(probe = null, error = null), human = HumanUi(),
            )
        }
        _state.update { it.copy(view = it.view.copy(lastMove = moveOf(tree, id))) }
        chat.position(tree.fenAt(id), lastMoveRef(tree, id))
        refreshDerived()
    }

    private fun refreshDerived() {
        val s = _state.value
        val sans = s.tree.path(s.current).map { s.tree.node(it).san }
        _state.update { it.copy(opening = if (s.tree.rootFen == c.chess.startFen) c.chess.opening(sans) else null) }
        restartAnalysis()
        refreshThreat()
        if (s.openSection == AnalyzeSections.HUMAN) refreshHuman()
    }

    fun playMove(uci: String) {
        val s = _state.value
        if (s.preview != null) return
        val after = c.chess.play(s.view.fen, uci) ?: run { _state.update { it.copy(moveError = "That move is not legal here.") }; return }
        val (tree, id) = s.tree.add(s.current, uci, after.lastMove!!.san, after.fen)
        select(tree, id)
    }

    /** Plays a SAN or UCI move typed in Position tools. */
    fun playInput(text: String): Boolean {
        val move = PgnImporter.matchSan(_state.value.view, text.trim())
        if (move == null) { _state.update { it.copy(moveError = "Choose a legal SAN or UCI move from this position.") }; return false }
        playMove(move.uci); return true
    }

    fun goTo(id: Int) { if (id in _state.value.tree.nodes) select(_state.value.tree, id) }

    /**
     * One ply back (-1) or forward (+1, along the current line's main continuation). Forward at the end of the line
     * plays the engine's best move for the side to move.
     */
    fun step(delta: Int) {
        val s = _state.value
        if (s.preview != null) { stepPreview(delta); return }
        val target = if (delta < 0) s.tree.parentOf(s.current) else s.tree.node(s.current).children.firstOrNull()
        if (target != null) select(s.tree, target)
        else if (delta > 0 && s.canNext) {
            _state.update { it.copy(wantsBest = true) }
            if (!playWantedBest() && !s.analysis.searching) restartAnalysis()
        } else _state.update { it.copy(wantsBest = false) }
    }

    /** Plays the move Forward asked for, if the search is far enough that it is not a shallow guess. */
    private fun playWantedBest(): Boolean {
        val s = _state.value
        val best = s.analysis.lines.firstOrNull() ?: return false
        if (!s.wantsBest || s.analysis.searching && (s.analysis.depth ?: 0) < BestMoves.DEPTH) return false
        playMove(best.move.uci)
        return true
    }

    fun toStart() { val s = _state.value; if (s.preview != null) previewAt(0) else select(s.tree, MoveTree.ROOT) }
    fun toEnd() {
        val s = _state.value
        if (s.preview != null) previewAt(s.preview.line.pvUci.size) else select(s.tree, s.tree.continuation(s.current).lastOrNull() ?: s.current)
    }

    fun flip() = _state.update { it.copy(orientation = it.orientation.opposite) }

    fun reset() = select(MoveTree.start(c.chess.startFen), MoveTree.ROOT).also { _state.update { it.copy(warnings = emptyList(), fenError = null) } }

    fun isPgnInput(input: String): Boolean = Regex("""^\s*(?:\[|\d+\.(?:\.\.)?\s*[a-zA-Z0-9]|[KQRBN]?[a-h][1-8](?:\s|$))""").containsMatchIn(input)

    /** Loads a FEN, "startpos" or a Lichess analysis link. A PGN pasted here is loaded as a game instead. */
    fun loadFen(input: String) {
        if (isPgnInput(input)) { loadPgn(input)?.let { e -> _state.update { it.copy(fenError = e) } }; return }
        when (val r = c.chess.parseFen(input)) {
            is FenResult.Error -> _state.update { it.copy(fenError = r.message) }
            is FenResult.Ok -> {
                select(MoveTree.start(r.fen), MoveTree.ROOT)
                _state.update { it.copy(fenError = null, warnings = r.warnings) }
            }
        }
    }

    /** Loads a PGN with its side lines into the analysis tree. Returns an error message or null. */
    fun loadPgn(text: String): String? = when (val r = c.chess.importPgnTree(text)) {
        is PgnImport.Error -> r.message
        is PgnImport.Ok -> {
            select(r.tree, MoveTree.ROOT)
            _state.update { it.copy(message = "PGN loaded.", fenError = null, warnings = r.warnings) }
            null
        }
    }

    fun exportPgn(): String = _state.value.tree.toPgn(mapOf("Event" to "Knightly analysis", "Site" to "Knightly on Android"))

    fun setComment(text: String) { val s = _state.value; if (!s.atRoot) _state.update { it.copy(tree = s.tree.withComment(s.current, text)) } }
    fun toggleNag(nag: Nag) { val s = _state.value; if (!s.atRoot) _state.update { it.copy(tree = s.tree.toggleNag(s.current, nag)) } }
    fun promoteVariation() { val s = _state.value; if (!s.atRoot) _state.update { it.copy(tree = s.tree.promote(s.current)) } }
    fun deleteFromHere() { val s = _state.value; if (!s.atRoot) { val (t, parent) = s.tree.deleteFrom(s.current); select(t, parent) } }

    // ---- Engine, threats, human comparison ---------------------------------------------

    fun toggleEngine() {
        _state.update { it.copy(analysis = it.analysis.copy(enabled = !it.analysis.enabled), wantsBest = false) }
        restartAnalysis()
    }

    private fun restartAnalysis() {
        analysisJob?.cancel()
        val s = _state.value
        if (!s.analysis.enabled) { _state.update { it.copy(analysis = it.analysis.copy(searching = false)) }; return }
        val fen = s.view.fen
        val depth = settings.depth
        val multiPv = settings.multiPv
        val known = memory.recall(fen)
        if (known != null && known.depth >= depth && known.multiPv >= multiPv) { // already answered: nothing to search
            _state.update { it.copy(analysis = AnalysisUi(enabled = true, depth = known.depth, lines = known.lines.take(multiPv))) }
            return
        }
        val shown = known ?: s.tree.parentOf(s.current)?.let { AnalysisMemory.carry(memory.recall(s.tree.fenAt(it)), s.tree.node(s.current).uci, s.view) }
        _state.update { it.copy(analysis = AnalysisUi(enabled = true, searching = true, depth = shown?.depth, lines = shown?.lines.orEmpty().take(multiPv))) }
        analysisJob = viewModelScope.launch {
            try {
                c.gameEngine.analyze(fen, depth, multiPv).collect { u ->
                    memory.remember(fen, KnownAnalysis(u.lines, u.depth, multiPv))
                    val (at, lines) = if (u.final) u.depth to u.lines else AnalysisMemory.merge(shown, u.depth, u.lines, multiPv)
                    _state.update { it.copy(analysis = it.analysis.copy(depth = at, lines = lines, nps = u.nps, terminal = u.terminal)) }
                    // Playing starts the next position's search and cancels this one.
                    if (playWantedBest()) currentCoroutineContext().ensureActive()
                }
                _state.update { it.copy(analysis = it.analysis.copy(searching = false)) }
                if (!playWantedBest()) _state.update { it.copy(wantsBest = false) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                _state.update { it.copy(analysis = it.analysis.copy(searching = false, error = t.message ?: "Engine error"), wantsBest = false) }
            }
        }
    }

    fun toggleThreats() {
        _state.update { it.copy(threat = ThreatUi(enabled = !it.threat.enabled)) }
        refreshThreat()
    }

    private fun refreshThreat() {
        threatJob?.cancel()
        val s = _state.value
        if (!s.threat.enabled || s.preview != null) return
        _state.update { it.copy(threat = it.threat.copy(loading = true)) }
        threatJob = viewModelScope.launch {
            val probe = runCatching { c.gameEngine.threat(s.view.fen) }
            _state.update { it.copy(threat = it.threat.copy(loading = false, probe = probe.getOrNull(), error = probe.exceptionOrNull()?.message)) }
        }
    }

    private fun refreshHuman() {
        humanJob?.cancel()
        val s = _state.value
        if (!c.gameEngine.status.value.maiaAvailable || s.view.legalMoves.isEmpty()) return
        _state.update { it.copy(human = HumanUi(loading = true)) }
        humanJob = viewModelScope.launch {
            val r = runCatching { c.gameEngine.humanMoves(s.view.fen, s.humanRating) }
            _state.update { it.copy(human = HumanUi(false, r.getOrNull(), r.exceptionOrNull()?.message)) }
        }
    }

    fun setHumanRating(rating: Int) {
        viewModelScope.launch {
            c.settings.update { it.copy(humanRating = rating) }
            _state.update { it.copy(humanRating = rating) }
            refreshHuman()
        }
    }

    fun playBest() { _state.value.analysis.lines.firstOrNull()?.let { playMove(it.move.uci) } }

    // ---- PV preview -------------------------------------------------------------------

    fun enterPreview(line: Line) { _state.update { it.copy(preview = PvPreview(line, 0, it.view), wantsBest = false) }; previewAt(1) }

    private fun previewAt(ply: Int) {
        val p = _state.value.preview ?: return
        val target = ply.coerceIn(0, p.line.pvUci.size)
        var view = _state.value.view
        for (uci in p.line.pvUci.take(target)) view = c.chess.play(view.fen, uci) ?: break
        _state.update { it.copy(preview = p.copy(ply = target, view = view)) }
    }

    fun stepPreview(delta: Int) { _state.value.preview?.let { previewAt(it.ply + delta) } }
    fun exitPreview() = _state.update { it.copy(preview = null) }

    // ---- Tools and sheets ---------------------------------------------------------------

    fun toggleSection(id: String) {
        _state.update { it.copy(openSection = if (it.openSection == id) null else id) }
        if (_state.value.openSection == AnalyzeSections.HUMAN) refreshHuman()
    }

    fun openSheet(sheet: AnalyzeSheet) { _state.update { it.copy(sheet = sheet) }; if (sheet == AnalyzeSheet.EVIDENCE) loadEvidence() }
    fun closeSheet() = _state.update { it.copy(sheet = null) }

    fun loadEvidence() {
        evidenceJob?.cancel()
        val fen = _state.value.view.fen
        _state.update { it.copy(evidence = EvidenceUi(loading = true)) }
        evidenceJob = viewModelScope.launch {
            val r = runCatching { c.luna.evidence(fen) }
            _state.update { it.copy(evidence = EvidenceUi(false, r.getOrNull(), r.exceptionOrNull()?.message)) }
        }
    }

    private fun lastMoveRef(tree: MoveTree, id: Int): LastMoveRef? =
        tree.parentOf(id)?.let { LastMoveRef(tree.fenAt(it), tree.node(id).uci) }

    /** What to ask Luna first: the move just played, judged from the position before it. */
    fun topic(): LunaTopic? {
        val s = _state.value
        val parent = s.tree.parentOf(s.current) ?: return null
        val n = s.tree.node(s.current)
        return LunaTopics.move(n.san, n.side, at = LunaPosition(s.tree.fenAt(parent), lastMoveRef(s.tree, parent)))
    }

    /** The badge on the last-moved piece: open the chat and ask about that move. */
    fun explainFromBadge() { openSheet(AnalyzeSheet.LUNA); topic()?.let(chat::ask) }

    fun askAboutHumanMove() {
        val h = _state.value.human.data ?: return
        val top = h.moves.firstOrNull() ?: return
        openSheet(AnalyzeSheet.LUNA)
        chat.ask(LunaTopics.human(top.move.san, top.move.uci == h.engineBest?.uci))
    }

    fun clearMessage() = _state.update { it.copy(message = null) }

}
