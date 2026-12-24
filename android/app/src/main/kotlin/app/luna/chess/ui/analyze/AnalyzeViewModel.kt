package app.luna.chess.ui.analyze

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.luna.chess.core.BoardPrefs
import app.luna.chess.core.ExplainRequest
import app.luna.chess.core.Feature
import app.luna.chess.core.FenResult
import app.luna.chess.core.HumanLike
import app.luna.chess.core.OrientationPref
import app.luna.chess.core.QuestionType
import app.luna.chess.core.Claim
import app.luna.chess.core.ThreatProbe
import app.luna.chess.core.model.GameStatus
import app.luna.chess.core.model.Level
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
import app.luna.chess.di.AppContainer
import app.luna.chess.di.enabled
import app.luna.chess.ui.narration.EvidenceUi
import app.luna.chess.ui.narration.NarrationController
import kotlinx.coroutines.Job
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

enum class AnalyzeSheet { EXPLAIN, EVIDENCE, PGN }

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
    val highlight: Claim? = null,
    val moveError: String? = null,
    val fenError: String? = null,
    val warnings: List<String> = emptyList(),
    val message: String? = null,
    val board: BoardPrefs = BoardPrefs(),
    val level: Level = Level.INTERMEDIATE,
) {
    val displayView: PositionView get() = preview?.view ?: view
    val line: List<Int> get() = tree.lineThrough(current)
    val canPrev: Boolean get() = current != MoveTree.ROOT
    val canNext: Boolean get() = tree.node(current).children.isNotEmpty()
    val atRoot: Boolean get() = current == MoveTree.ROOT
}

class AnalyzeViewModel(private val c: AppContainer, handle: SavedStateHandle) : ViewModel() {
    /** Human-move probabilities need lc0/Maia, which phone v1 does not ship (SPEC-ANDROID D8). */
    val humanMoves: Boolean = c.enabled(Feature.HUMAN_MOVES)
    private val initialFen: String = handle.get<String>("fen")?.let { (c.chess.parseFen(it) as? FenResult.Ok)?.fen } ?: c.chess.startFen
    private val settings get() = c.settings.settings.value

    private val _state = MutableStateFlow(
        AnalyzeState(
            tree = MoveTree.start(initialFen),
            current = MoveTree.ROOT,
            view = c.chess.view(initialFen),
            orientation = when (settings.orientation) {
                OrientationPref.WHITE -> Side.WHITE
                OrientationPref.BLACK -> Side.BLACK
                OrientationPref.AUTO -> c.chess.view(initialFen).turn
            },
            threat = ThreatUi(enabled = settings.showThreats),
            humanRating = settings.humanRating,
            board = settings.board,
            level = settings.defaultLevel,
        ),
    )
    val state: StateFlow<AnalyzeState> = _state.asStateFlow()
    val narration = NarrationController(c.narrator, viewModelScope)

    private var analysisJob: Job? = null
    private var threatJob: Job? = null
    private var humanJob: Job? = null
    private var evidenceJob: Job? = null

    init {
        viewModelScope.launch {
            c.settings.settings.collect { s ->
                _state.update { it.copy(board = s.board, level = s.defaultLevel, humanRating = s.humanRating) }
            }
        }
        viewModelScope.launch {
            c.settings.settings.map { it.depth to it.multiPv }.distinctUntilChanged().collect { restartAnalysis() }
        }
        refreshDerived()
    }

    // ---- Position and tree -------------------------------------------------------------

    private fun moveOf(id: Int): Move? {
        if (id == MoveTree.ROOT) return null
        val n = _state.value.tree.node(id)
        return Move(n.uci, n.san, Squares.parse(n.uci.substring(0, 2))!!, Squares.parse(n.uci.substring(2, 4))!!)
    }

    private fun select(tree: MoveTree, id: Int) {
        val view = c.chess.view(tree.fenAt(id))
        _state.update {
            it.copy(
                tree = tree, current = id, view = view.copy(lastMove = null), preview = null, highlight = null, moveError = null,
                evidence = EvidenceUi(), threat = it.threat.copy(probe = null, error = null), human = HumanUi(),
            )
        }
        _state.update { it.copy(view = it.view.copy(lastMove = moveOf(id))) }
        narration.reset()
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

    /** One ply back (-1) or forward (+1, along the current line's main continuation). */
    fun step(delta: Int) {
        val s = _state.value
        if (s.preview != null) { stepPreview(delta); return }
        val target = if (delta < 0) s.tree.parentOf(s.current) else s.tree.node(s.current).children.firstOrNull()
        if (target != null) select(s.tree, target)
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

    fun exportPgn(): String = _state.value.tree.toPgn(mapOf("Event" to "Luna analysis", "Site" to "Luna on Android"))

    fun setComment(text: String) { val s = _state.value; if (!s.atRoot) _state.update { it.copy(tree = s.tree.withComment(s.current, text)) } }
    fun toggleNag(nag: Nag) { val s = _state.value; if (!s.atRoot) _state.update { it.copy(tree = s.tree.toggleNag(s.current, nag)) } }
    fun promoteVariation() { val s = _state.value; if (!s.atRoot) _state.update { it.copy(tree = s.tree.promote(s.current)) } }
    fun deleteFromHere() { val s = _state.value; if (!s.atRoot) { val (t, parent) = s.tree.deleteFrom(s.current); select(t, parent) } }

    // ---- Engine, threats, human comparison ---------------------------------------------

    fun toggleEngine() {
        _state.update { it.copy(analysis = it.analysis.copy(enabled = !it.analysis.enabled)) }
        restartAnalysis()
    }

    private fun restartAnalysis() {
        analysisJob?.cancel()
        val s = _state.value
        if (!s.analysis.enabled) { _state.update { it.copy(analysis = it.analysis.copy(searching = false)) }; return }
        _state.update { it.copy(analysis = AnalysisUi(enabled = true, searching = true)) }
        val fen = s.view.fen
        analysisJob = viewModelScope.launch {
            try {
                c.engine.analyze(fen, settings.depth, settings.multiPv).collect { u ->
                    _state.update { it.copy(analysis = it.analysis.copy(depth = u.depth, lines = u.lines, nps = u.nps, terminal = u.terminal)) }
                }
                _state.update { it.copy(analysis = it.analysis.copy(searching = false)) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                _state.update { it.copy(analysis = it.analysis.copy(searching = false, error = t.message ?: "Engine error")) }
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
            val probe = runCatching { c.engine.threat(s.view.fen) }
            _state.update { it.copy(threat = it.threat.copy(loading = false, probe = probe.getOrNull(), error = probe.exceptionOrNull()?.message)) }
        }
    }

    private fun refreshHuman() {
        humanJob?.cancel()
        val s = _state.value
        if (!c.engine.status.value.maiaAvailable || s.view.legalMoves.isEmpty()) return
        _state.update { it.copy(human = HumanUi(loading = true)) }
        humanJob = viewModelScope.launch {
            val r = runCatching { c.engine.humanMoves(s.view.fen, s.humanRating) }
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

    fun enterPreview(line: Line) { _state.update { it.copy(preview = PvPreview(line, 0, it.view)) }; previewAt(1) }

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
            val r = runCatching { c.narrator.evidence(fen) }
            _state.update { it.copy(evidence = EvidenceUi(false, r.getOrNull(), r.exceptionOrNull()?.message)) }
        }
    }

    fun explain(type: QuestionType = QuestionType.WHY_BEST) {
        val s = _state.value
        val played = if (type == QuestionType.WHY_MISTAKE && !s.atRoot) s.tree.node(s.current) else null
        val fen = played?.let { s.tree.fenAt(s.tree.parentOf(it.id)!!) } ?: s.view.fen
        narration.explain(
            ExplainRequest(fen, type, s.level, playedUci = played?.uci, rating = s.humanRating),
        )
    }

    /** The floating badge on the last-moved piece: open the explanation and start it. */
    fun explainFromBadge() { openSheet(AnalyzeSheet.EXPLAIN); explain(QuestionType.WHY_BEST) }

    fun setLevel(level: Level) { viewModelScope.launch { c.settings.update { it.copy(defaultLevel = level) } } }
    fun highlight(claim: Claim?) = _state.update { it.copy(highlight = claim, sheet = null) }
    fun clearMessage() = _state.update { it.copy(message = null) }
}
