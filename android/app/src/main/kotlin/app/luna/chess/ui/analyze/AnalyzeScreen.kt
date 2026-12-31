@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.luna.chess.ui.analyze

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.luna.chess.core.EngineState
import app.luna.chess.core.model.GameStatus
import app.luna.chess.core.model.Line
import app.luna.chess.core.model.Nag
import app.luna.chess.core.tree.MoveTree
import app.luna.chess.di.FakeAppContainer
import app.luna.chess.di.LocalAppContainer
import app.luna.chess.nav.LunaNavigator
import app.luna.chess.ui.board.ArrowKind
import app.luna.chess.ui.board.BoardArrow
import app.luna.chess.ui.board.ChessBoard
import app.luna.chess.ui.board.EvalBar
import app.luna.chess.ui.common.BoardScreenLayout
import app.luna.chess.ui.common.ChoiceChips
import app.luna.chess.ui.common.ControlBar
import app.luna.chess.ui.common.EngineHeader
import app.luna.chess.ui.common.ErrorText
import app.luna.chess.ui.common.MenuAction
import app.luna.chess.ui.common.MoveStrip
import app.luna.chess.ui.common.Muted
import app.luna.chess.ui.common.NoticeBanner
import app.luna.chess.ui.common.PlayerStrip
import app.luna.chess.ui.common.PvLines
import app.luna.chess.ui.common.SectionTitle
import app.luna.chess.ui.common.ToolSection
import app.luna.chess.ui.common.ToolSections
import app.luna.chess.ui.common.TreeMoves
import app.luna.chess.ui.common.treeStrip
import app.luna.chess.ui.luna.EvidenceSheet
import app.luna.chess.ui.luna.LunaChatSheet
import app.luna.chess.ui.luna.PgnToolsSheet
import app.luna.chess.ui.theme.LunaTheme

@Composable
fun AnalyzeScreen(vm: AnalyzeViewModel, nav: LunaNavigator) {
    val s by vm.state.collectAsStateWithLifecycle()
    val engineStatus by LocalAppContainer.current.gameEngine.status.collectAsStateWithLifecycle()
    val view = s.displayView
    val bottomSide = s.orientation
    val topSide = bottomSide.opposite

    val arrows = buildList {
        if (s.preview == null && s.analysis.enabled && s.board.bestMoveArrow) s.analysis.lines.firstOrNull()?.let { add(BoardArrow(it.move.from, it.move.to, ArrowKind.BEST)) }
        val t = s.threat.probe
        val tm = t?.threatMove
        if (s.threat.enabled && s.preview == null && t?.real == true && tm != null) add(BoardArrow(tm.from, tm.to, ArrowKind.THREAT))
    }

    BoardScreenLayout(
        notice = if (engineStatus.state == EngineState.OFFLINE) {
            @Composable { NoticeBanner("Stockfish offline. The board and FEN import still work. ${engineStatus.error ?: ""}") }
        } else null,
        top = { PlayerStrip(topSide, topSide.label, detail = s.opening?.let { "${it.eco} ${it.name}" } ?: "", toMove = view.turn == topSide, board = view.board) },
        evalBar = { EvalBar(s.analysis.score, s.orientation, loading = s.analysis.searching) },
        board = {
            ChessBoard(
                view = view, orientation = s.orientation,
                interactive = s.preview == null, onMove = vm::playMove,
                lastMove = view.lastMove ?: s.view.lastMove,
                arrows = arrows, prefs = s.board,
                badgeSquare = if (!s.atRoot && s.preview == null) s.view.lastMove?.to else null,
                onBadgeTap = vm::explainFromBadge,
            )
        },
        bottom = { PlayerStrip(bottomSide, bottomSide.label, detail = if (view.turn == bottomSide || view.status != GameStatus.ONGOING) view.statusLabel else "", toMove = view.turn == bottomSide, board = view.board) },
        moveStrip = {
            MoveStrip(treeStrip(s.tree, s.current), onSelect = vm::goTo, empty = "Your moves will appear here.", leading = {
                TextButton(onClick = { vm.goTo(MoveTree.ROOT) }) { Text(if (s.atRoot) "• Start" else "Start") }
            })
        },
        controls = {
            ControlBar(
                canPrev = s.canPrev || (s.preview?.ply ?: 0) > 0, canNext = s.canNext || s.preview != null,
                canLast = s.canLast || s.preview != null,
                onFirst = vm::toStart, onPrev = { vm.step(-1) }, onNext = { vm.step(1) }, onLast = vm::toEnd,
                onFlip = vm::flip, onExplain = { vm.openSheet(AnalyzeSheet.LUNA) },
                menu = listOf(
                    MenuAction(if (s.analysis.enabled) "Stop analysis" else "Enable analysis") { vm.toggleEngine() },
                    MenuAction("${if (s.threat.enabled) "Hide" else "Show"} threat arrow") { vm.toggleThreats() },
                    MenuAction("Play best move", enabled = s.analysis.lines.isNotEmpty() && s.preview == null) { vm.playBest() },
                    MenuAction("Evidence…") { vm.openSheet(AnalyzeSheet.EVIDENCE) },
                    MenuAction("FEN & PGN tools…") { vm.openSheet(AnalyzeSheet.PGN) },
                    MenuAction("Guess from this position") { nav.learn(fen = s.view.fen) },
                    MenuAction("Load FEN…") { if (s.openSection != AnalyzeSections.POSITION) vm.toggleSection(AnalyzeSections.POSITION) },
                    MenuAction("Import game…") { nav.importGame() },
                    MenuAction("Reset board") { vm.reset() },
                ),
            )
        },
        tools = {
            ToolSections(
                sections = listOfNotNull(
                    ToolSection(AnalyzeSections.ENGINE, "Engine") { EngineSection(s, vm) },
                    ToolSection(AnalyzeSections.THREATS, "Threats") { ThreatSection(s, vm) },
                    // lc0/Maia is not in phone v1 (SPEC-ANDROID D8): the section only exists when it can work.
                    if (!vm.humanMoves || !engineStatus.maiaAvailable) null
                    else ToolSection(AnalyzeSections.HUMAN, "Human move") { HumanSection(s, vm, engineStatus.maiaRatings, engineStatus.maiaAvailable) },
                    ToolSection(AnalyzeSections.POSITION, "Position") { PositionSection(s, vm) },
                    ToolSection(AnalyzeSections.ANNOTATE, "Annotate") { AnnotateSection(s, vm) },
                    ToolSection(AnalyzeSections.MOVES, "Moves") { TreeMoves(s.tree, s.current, vm::goTo) },
                ),
                openId = s.openSection, onToggle = vm::toggleSection,
                header = s.preview?.let { p ->
                    @Composable {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Preview · ${p.ply}/${p.line.pvUci.size}", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                            TextButton(onClick = { vm.stepPreview(-1) }, enabled = p.ply > 0) { Text("◀") }
                            TextButton(onClick = { vm.stepPreview(1) }, enabled = p.ply < p.line.pvUci.size) { Text("▶") }
                            TextButton(onClick = vm::exitPreview) { Text("Exit") }
                        }
                    }
                },
            )
        },
    )

    when (s.sheet) {
        AnalyzeSheet.LUNA -> LunaChatSheet(vm.chat, s.orientation, s.board, onModel = { vm.closeSheet(); nav.lunaModel() }, vm::closeSheet, topic = vm.topic())
        AnalyzeSheet.EVIDENCE -> EvidenceSheet(s.evidence, vm::loadEvidence, vm::closeSheet)
        AnalyzeSheet.PGN -> PgnToolsSheet(s.view.fen, vm.exportPgn(), vm::closeSheet, onLoadPgn = vm::loadPgn)
        null -> Unit
    }
}

@Composable
private fun EngineSection(s: AnalyzeState, vm: AnalyzeViewModel) {
    val a = s.analysis
    EngineHeader(a.score, if (a.enabled) a.depth else null, when {
        !a.enabled -> "Engine off"
        a.searching -> "searching"
        a.nps > 0 -> "${a.nps / 1000}k nodes/s"
        else -> ""
    }, enabled = a.enabled, onToggle = vm::toggleEngine)
    PvLines(a.lines, loading = a.searching, onTap = { if (s.preview == null) vm.playMove(it.move.uci) }, max = a.lines.size.coerceAtLeast(3))
    if (a.lines.isNotEmpty() && s.preview == null) LineSelector(a.lines, vm::enterPreview)
    a.terminal?.let { Muted("${if (it == GameStatus.CHECKMATE) "Checkmate" else "Stalemate"} · no engine search needed.") }
    a.error?.let { ErrorText(it); TextButton(onClick = vm::toggleEngine) { Text("Retry") } }
    if (s.view.status == GameStatus.FIFTY_MOVE) Muted("Fifty-move rule: the halfmove clock is at least 100.")
}

/** Picks the engine line to step through; a menu, so five lines take no more room than one. */
@Composable
private fun LineSelector(lines: List<Line>, onSelect: (Line) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) {
            Text("Step through a line")
            Icon(Icons.Default.ArrowDropDown, null, Modifier.padding(start = 4.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            lines.forEach { l ->
                DropdownMenuItem(
                    text = { Text("${l.rank}. ${l.pvSan.take(4).joinToString(" ").ifEmpty { l.move.san }}") },
                    trailingIcon = { Text(l.score.label, style = MaterialTheme.typography.labelMedium) },
                    onClick = { open = false; onSelect(l) },
                )
            }
        }
    }
}

@Composable
private fun ThreatSection(s: AnalyzeState, vm: AnalyzeViewModel) {
    OutlinedButton(onClick = vm::toggleThreats) { Text(if (s.threat.enabled) "Hide threat arrow" else "Show threat arrow") }
    if (s.threat.enabled) {
        val p = s.threat.probe
        Text(
            when {
                s.threat.loading -> "Checking opponent threat…"
                p?.real == true -> "Opponent threatens ${p.threatMove?.san ?: "a continuation"}. Red arrow on the board."
                p?.skippedReason != null -> "Threat probe skipped: ${p.skippedReason.orEmpty().replace('_', ' ')}."
                else -> "No concrete opponent threat detected."
            },
            style = MaterialTheme.typography.bodyMedium,
        )
        s.threat.error?.let { ErrorText(it) }
    }
}

@Composable
private fun HumanSection(s: AnalyzeState, vm: AnalyzeViewModel, ratings: List<Int>, available: Boolean) {
    if (!available) { Muted("Maia is not installed on this phone, so human-move comparison is hidden."); return }
    SectionTitle("Human versus engine · Maia")
    ChoiceChips(ratings, s.humanRating, { it.toString() }, vm::setHumanRating)
    if (s.human.loading) Muted("Comparing human preferences…")
    s.human.data?.let { h ->
        Muted("Engine first choice: ${h.engineBest?.san ?: "—"}. Probabilities describe Maia’s learned preferences, not winning chances.")
        h.moves.forEach { m ->
            Column {
                Row { Text(m.move.san + if (m.move.uci == h.engineBest?.uci) " · engine first choice" else "", modifier = Modifier.weight(1f)); Text("%.1f%%".format(m.probability)) }
                LinearProgressIndicator(progress = { (m.probability / 100).toFloat() }, modifier = Modifier.fillMaxWidth())
            }
        }
        if (h.hardToFind) Text("Hard to find: the engine’s best move has under 10% Maia probability at this rating.", style = MaterialTheme.typography.bodySmall)
        if (h.popularMistake) Text("Popular mistake: Maia’s most likely move loses at least 10 expected-score points.", style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { vm.askAboutHumanMove() }) { Text("Ask Luna about it") }
    }
    s.human.error?.let { ErrorText(it) }
    if (s.preview != null) Muted("Return to the main position to compare moves.")
}

@Composable
private fun PositionSection(s: AnalyzeState, vm: AnalyzeViewModel) {
    var move by remember { mutableStateOf("") }
    var fen by remember { mutableStateOf("") }
    var copied by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            move, { move = it }, label = { Text("Play SAN or UCI") }, placeholder = { Text("e4 or e2e4") }, singleLine = true,
            enabled = s.preview == null, isError = s.moveError != null, modifier = Modifier.weight(1f),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { if (vm.playInput(move)) move = "" }),
        )
        Button(onClick = { if (vm.playInput(move)) move = "" }, enabled = s.preview == null, modifier = Modifier.padding(start = 8.dp)) { Text("Play") }
    }
    s.moveError?.let { ErrorText(it) }
    Text("Material · White ${s.view.material.white} · Black ${s.view.material.black}", style = MaterialTheme.typography.bodyMedium)
    SectionTitle("Import a position")
    OutlinedTextField(
        fen, { fen = it }, label = { Text("FEN or analysis URL") }, placeholder = { Text("Paste a FEN, or type startpos") },
        isError = s.fenError != null, modifier = Modifier.fillMaxWidth(), minLines = 2,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Button(onClick = { vm.loadFen(fen) }) { Text("Load position") }
    }
    ChoiceChips(PRESETS, null as Pair<String, String>?, { it?.first ?: "" }, { p -> p?.let { fen = it.second; vm.loadFen(it.second) } })
    s.fenError?.let { ErrorText(it) }
    s.warnings.forEach { Muted("Repaired: $it") }
    Muted("Canonical FEN")
    Text(s.view.fen, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
    TextButton(onClick = { clipboard.setText(AnnotatedString(s.view.fen)); copied = true }) { Text(if (copied) "Copied" else "Copy FEN") }
    LaunchedEffect(s.view.fen) { copied = false }
}

private val PRESETS: List<Pair<String, String>?> = listOf(
    "Starting position" to "startpos",
    "Castling" to "r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1",
    "En passant" to "4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 1",
    "Promotion" to "4k3/P7/8/8/8/8/8/4K3 w - - 0 1",
)

@Composable
private fun AnnotateSection(s: AnalyzeState, vm: AnalyzeViewModel) {
    if (s.atRoot) { Muted("Select a move to annotate it."); return }
    val node = s.tree.node(s.current)
    var draft by remember(node.id) { mutableStateOf(node.comment ?: "") }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Nag.entries.forEach { nag -> FilterChip(selected = nag in node.nags, onClick = { vm.toggleNag(nag) }, label = { Text(nag.glyph) }) }
    }
    OutlinedTextField(draft, { draft = it }, label = { Text("Comment on ${node.san}") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(onClick = { vm.setComment(draft) }) { Text("Save comment") }
        if (!s.tree.isMainline(s.current)) OutlinedButton(onClick = vm::promoteVariation) { Text("Promote variation") }
        OutlinedButton(onClick = vm::deleteFromHere) { Text("Delete from here") }
    }
}

@Preview(showBackground = true, widthDp = 400, heightDp = 860)
@Composable
private fun AnalyzeScreenPreview() {
    val container = remember { FakeAppContainer() }
    val vm = remember { AnalyzeViewModel(container, SavedStateHandle(mapOf("fen" to "r1bqkbnr/pppp1ppp/2n5/4p3/2B1P3/5N2/PPPP1PPP/RNBQK2R b KQkq - 3 3"))) }
    LunaTheme {
        androidx.compose.runtime.CompositionLocalProvider(LocalAppContainer provides container) {
            AnalyzeScreen(vm, LunaNavigator({ _, _ -> }, {}))
        }
    }
}
