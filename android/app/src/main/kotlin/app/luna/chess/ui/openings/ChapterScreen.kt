package app.luna.chess.ui.openings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.luna.chess.core.EngineState
import app.luna.chess.core.model.Classification
import app.luna.chess.core.model.PositionView
import app.luna.chess.core.tree.MoveTree
import app.luna.chess.di.LocalAppContainer
import app.luna.chess.nav.LunaNavigator
import app.luna.chess.ui.board.ArrowKind
import app.luna.chess.ui.board.BoardArrow
import app.luna.chess.ui.board.ChessBoard
import app.luna.chess.ui.board.EvalBar
import app.luna.chess.ui.board.rememberShadows
import app.luna.chess.ui.common.BoardScreenLayout
import app.luna.chess.ui.common.ControlBar
import app.luna.chess.ui.common.EngineWalkState
import app.luna.chess.ui.common.EngineWalkStrip
import app.luna.chess.ui.common.LunaIcons
import app.luna.chess.ui.common.MenuAction
import app.luna.chess.ui.common.MoveStrip
import app.luna.chess.ui.common.Muted
import app.luna.chess.ui.common.NoticeBanner
import app.luna.chess.ui.common.TextButton
import app.luna.chess.ui.common.ToolSection
import app.luna.chess.ui.common.ToolSections
import app.luna.chess.ui.common.treeStrip
import app.luna.chess.ui.luna.LunaChatSheet
import app.luna.chess.ui.luna.LunaSheet
import app.luna.chess.ui.luna.PgnToolsSheet
import app.luna.chess.ui.theme.ArrowColors
import app.luna.chess.ui.theme.classificationColor

/** One chapter on the board. */
@Composable
fun ChapterScreen(s: OpeningsState, ch: ChapterUi, vm: OpeningsViewModel, nav: LunaNavigator) {
    val live by vm.live.state.collectAsStateWithLifecycle()
    val walk by vm.walk.state.collectAsStateWithLifecycle()
    val app = LocalAppContainer.current
    val engine by app.engine.status.collectAsStateWithLifecycle()
    val view = walk.view ?: ch.view
    val lines = if (walk.away) walk.lines else live.lines
    val searching = if (walk.away) walk.searching else live.searching
    // After a mistake the arrow is the move that should have been played, not the answer to the mistake.
    val mistake = ch.mistake.takeUnless { walk.away }
    val better = remember(mistake) { mistake?.let { m -> app.chess.view(m.fen).legalMoves.firstOrNull { it.san == m.bestSan } } }
    val best = better ?: lines.firstOrNull()?.move?.takeIf { live.enabled && s.board.bestMoveArrow }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // On a short phone the page scrolls a little instead of squeezing the tools under the board to nothing.
        val height = max(maxHeight, maxWidth + CHROME + MIN_TOOLS * LocalDensity.current.fontScale)
        Box(Modifier.verticalScroll(rememberScrollState())) {
            BoardScreenLayout(
                modifier = Modifier.height(height),
                notice = if (ch.problem == null && engine.state != EngineState.OFFLINE) null else { { Problems(ch, engine.state == EngineState.OFFLINE, vm) } },
                top = { Header(ch, view, onBack = { vm.closeChapter() }) },
                evalBar = { EvalBar(lines.firstOrNull()?.score, ch.orientation, loading = searching) },
                board = {
                    ChessBoard(
                        view, ch.orientation, interactive = !walk.away, onMove = vm::play, lastMove = view.lastMove,
                        arrows = listOfNotNull(best?.let { BoardArrow(it.from, it.to, ArrowKind.BEST) }), shadows = rememberShadows(mistake?.fen, better), prefs = s.board,
                        badgeSquare = if (ch.atRoot || walk.away) null else view.lastMove?.to, onBadgeTap = vm::explainFromBadge,
                    )
                },
                moveStrip = { if (walk.away) EngineWalkStrip(walk, vm.walk) else ChapterStrip(ch, vm) },
                controls = {
                    ControlBar(
                        canPrev = walk.away || !ch.atRoot || ch.wantsBest, canNext = ch.canNext(live, walk),
                        canLast = if (walk.away) walk.canLast else ch.next.isNotEmpty(),
                        onFirst = vm::toStart, onPrev = { vm.step(-1) }, onNext = { vm.step(1) }, onLast = vm::toEnd,
                        onFlip = vm::flip, onExplain = { vm.openChapterSheet(ChapterSheet.LUNA) },
                        menu = listOf(
                            MenuAction("Switch chapter…") { vm.openChapterSheet(ChapterSheet.SWITCH) },
                            MenuAction("Rename…") { vm.openChapterSheet(ChapterSheet.RENAME) },
                            MenuAction("Your side…") { vm.openChapterSheet(ChapterSheet.SIDE) },
                            MenuAction("Share PGN…") { vm.sharePgn() },
                            MenuAction("Analyze this position") { nav.analyze(view.fen) },
                            MenuAction("Delete chapter…") { vm.openChapterSheet(ChapterSheet.DELETE_CHAPTER) },
                        ),
                    )
                },
                tools = {
                    ToolSections(
                        sections = listOf(
                            ToolSection(ChapterSections.BOOK, "Book") { BookSection(ch, walk.away, vm) },
                            ToolSection(ChapterSections.ENGINE, "Engine") { EngineSection(live, walk, vm) },
                            ToolSection(ChapterSections.MOVES, "Moves") { MovesSection(ch, walk.away, vm) },
                            ToolSection(ChapterSections.EXPLORE, "Explore") { ExploreSection(ch, vm) },
                            ToolSection(ChapterSections.WEAK_SPOTS, "Weak spots") { SpotsSection(s, ch, vm) },
                        ),
                        openId = ch.section, onToggle = vm::toggleSection,
                        header = if (walk.away || ch.wantsBest || ch.verdict != null) { { WhatHappened(ch, walk, vm) } } else null,
                    )
                },
            )
        }
    }
    ChapterSheets(s, ch, vm, nav, view.fen)
}

/** Header, move strip and controls around the board. */
private val CHROME = 136.dp
/** Room for the section chips and about two rows; grows with the text size. */
private val MIN_TOOLS = 176.dp

@Composable
private fun Problems(ch: ChapterUi, offline: Boolean, vm: OpeningsViewModel) {
    if (offline) NoticeBanner("Stockfish is offline. The board, the book and your notes still work.")
    val p = ch.problem ?: return
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Not saved: ${p.message}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            TextButton(onClick = if (p.conflict) vm::reopen else vm::saveAgain) { Text(if (p.conflict) "Open again" else "Try again") }
        }
    }
}

@Composable
private fun Header(ch: ChapterUi, view: PositionView, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(LunaIcons.Prev, "All openings") }
        Column(Modifier.weight(1f)) {
            Text(ch.chapter.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                ch.opening?.let { "${it.eco} ${it.name}" } ?: "Starting position", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Box(Modifier.padding(start = 8.dp, end = 6.dp)) { SideDot(view.turn) }
        Text(if (ch.chapter.side == view.turn) "Your move" else if (ch.chapter.side == null) "To move" else "Their move", style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

/** The line through the board's position. A move with alternatives (⌥) offers them when it is tapped again. */
@Composable
private fun ChapterStrip(ch: ChapterUi, vm: OpeningsViewModel) {
    var choosing by remember(ch.current) { mutableStateOf(false) }
    Box {
        MoveStrip(
            treeStrip(ch.tree, ch.current), onSelect = { if (it == ch.current && ch.tree.siblings(it).size > 1) choosing = true else vm.goTo(it) },
            empty = "Play a move to begin.", leading = { TextButton(onClick = vm::toStart) { Text(if (ch.atRoot) "• Start" else "Start") } },
        )
        DropdownMenu(choosing, { choosing = false }) {
            ch.tree.siblings(ch.current).map(ch.tree::node).forEachIndexed { i, n ->
                DropdownMenuItem(
                    text = { Text("${n.label} ${n.san}" + if (i == 0) " · main line" else "", fontWeight = if (n.id == ch.current) FontWeight.Bold else null) },
                    onClick = { choosing = false; vm.goTo(n.id) },
                )
            }
        }
    }
}

/** Under the section chips: Stockfish's line while walking it, otherwise what the last move was worth. */
@Composable
private fun WhatHappened(ch: ChapterUi, walk: EngineWalkState, vm: OpeningsViewModel) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        val verdict = ch.verdict
        when {
            walk.away -> {
                Box(Modifier.weight(1f)) { Muted(if (walk.searching) "Stockfish is choosing a move…" else "Stockfish’s own line. Nothing here is saved.") }
                TextButton(onClick = vm::keepWalk) { Text("Add to chapter") }
            }
            ch.wantsBest -> Muted("Stockfish is choosing a move…")
            verdict != null -> {
                val t = describe(verdict, ch.node.san)
                val color = when (t.tone) {
                    Tone.GOOD -> classificationColor(Classification.BEST)
                    Tone.WARN -> ArrowColors.Human
                    Tone.BAD -> ArrowColors.Threat
                    Tone.QUIET -> MaterialTheme.colorScheme.outline
                }
                Surface(Modifier.size(10.dp), shape = RoundedCornerShape(5.dp), color = color.copy(alpha = 1f)) {}
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text(t.label, style = MaterialTheme.typography.labelLarge)
                    Muted(t.detail)
                }
                val pending = verdict is Verdict.Failed || verdict is Verdict.Judged && verdict.seen.classification == null
                if (pending) TextButton(onClick = vm::judgeAgain) { Text("Judge it") }
            }
        }
    }
}

@Composable
private fun ChapterSheets(s: OpeningsState, ch: ChapterUi, vm: OpeningsViewModel, nav: LunaNavigator, fen: String) {
    val close = { vm.openChapterSheet(null) }
    when (ch.sheet) {
        null -> Unit
        ChapterSheet.LUNA -> LunaChatSheet(vm.chat, ch.orientation, s.board, onModel = { close(); nav.lunaModel() }, onDismiss = close, topic = vm.topic())
        ChapterSheet.RENAME -> NameSheet("Rename chapter", ch.chapter.title, "Rename", false, null, vm::rename, close)
        ChapterSheet.SIDE -> LunaSheet("Which side do you play?", close) {
            Muted("The board turns to your side, and your moves are compared with this chapter.")
            SideChips(ch.chapter.side, vm::setChapterSide)
        }
        ChapterSheet.SWITCH -> LunaSheet("Switch chapter", close) {
            s.studies.forEach { study ->
                if (study.chapters.isNotEmpty()) Muted(study.title)
                study.chapters.forEach { c -> ChapterRow(c, s.busy == c.id, selected = c.id == ch.chapter.id) { if (c.id == ch.chapter.id) close() else vm.openChapter(c.id) } }
            }
            TextButton(onClick = { vm.closeChapter(HomeTab.OPENINGS) }) { Text("All openings") }
        }
        ChapterSheet.PGN -> PgnToolsSheet(fen, ch.pgn, close)
        ChapterSheet.DELETE_MOVES -> {
            val after = ch.tree.continuationCount(ch.current)
            ConfirmDialog("Delete ${ch.node.san}?", if (after == 0) "This removes the move from the chapter." else "This removes ${ch.node.san} and the ${OpeningsViewModel.count(after, "move")} after it.", "Delete", false, null, vm::deleteFromHere, close)
        }
        ChapterSheet.DELETE_CHAPTER -> ConfirmDialog("Delete “${ch.chapter.title}”?", "This deletes the chapter with all its moves and notes. It cannot be undone.", "Delete", false, null, vm::deleteChapter, close)
    }
}

/** Every move after [id], side lines included. */
private fun MoveTree.continuationCount(id: Int): Int = node(id).children.sumOf { 1 + continuationCount(it) }
