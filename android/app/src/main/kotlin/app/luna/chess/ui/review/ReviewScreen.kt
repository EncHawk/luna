@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.luna.chess.ui.review

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.luna.chess.core.Review
import app.luna.chess.core.ReviewPly
import app.luna.chess.core.model.Classification
import app.luna.chess.core.model.Side
import app.luna.chess.di.FakeAppContainer
import app.luna.chess.di.LocalAppContainer
import app.luna.chess.nav.LunaNavigator
import app.luna.chess.ui.board.ArrowKind
import app.luna.chess.ui.board.BoardArrow
import app.luna.chess.ui.board.ChessBoard
import app.luna.chess.ui.board.EvalBar
import app.luna.chess.ui.board.EvalGraph
import app.luna.chess.ui.board.GraphPoint
import app.luna.chess.ui.board.rememberShadows
import app.luna.chess.ui.common.AssistChip
import app.luna.chess.ui.common.BoardScreenLayout
import app.luna.chess.ui.common.Button
import app.luna.chess.ui.common.ButtonRow
import app.luna.chess.ui.common.ControlBar
import app.luna.chess.ui.common.EngineHeader
import app.luna.chess.ui.common.ErrorText
import app.luna.chess.ui.common.MenuAction
import app.luna.chess.ui.common.MoveStrip
import app.luna.chess.ui.common.Muted
import app.luna.chess.ui.common.OutlinedButton
import app.luna.chess.ui.common.PlayerStrip
import app.luna.chess.ui.common.PvLines
import app.luna.chess.ui.common.StripMove
import app.luna.chess.ui.common.TextButton
import app.luna.chess.ui.common.ToolSection
import app.luna.chess.ui.common.ToolSections
import app.luna.chess.ui.common.treeStrip
import app.luna.chess.ui.luna.LunaChatSheet
import app.luna.chess.ui.luna.PgnToolsSheet
import app.luna.chess.ui.theme.LunaTheme
import app.luna.chess.ui.theme.classificationColor

private fun moveLabel(p: ReviewPly) = if (p.ply % 2 == 1) "${(p.ply + 1) / 2}. ${p.san}" else "${p.ply / 2}… ${p.san}"

@Composable
fun ReviewScreen(vm: ReviewViewModel, nav: LunaNavigator) {
    val s by vm.state.collectAsStateWithLifecycle()
    val game = s.game
    val review = s.review
    val sideLine = s.side
    val selected = s.selected
    val verdict = s.verdict

    fun strip(side: Side) = @Composable {
        val name = if (side == Side.WHITE) game?.summary?.white else game?.summary?.black
        val elo = if (side == Side.WHITE) game?.summary?.whiteElo else game?.summary?.blackElo
        val acc = if (side == Side.WHITE) review?.accuracyWhite else review?.accuracyBlack
        PlayerStrip(
            side, name ?: side.label,
            detail = listOfNotNull(elo?.toString(), acc?.let { "%.1f%% accuracy".format(it) }, if (side == s.orientation) game?.summary?.result?.let { "Result $it" } else null).joinToString(" · "),
            toMove = s.view?.turn == side, board = s.view?.board.orEmpty(),
        )
    }

    val arrows = buildList {
        s.previewLine?.let { add(BoardArrow(it.move.from, it.move.to, ArrowKind.ALT)) }
        s.better?.let { add(BoardArrow(it.from, it.to, ArrowKind.BEST)) }
    }
    val shadows = rememberShadows(s.before, s.better)

    BoardScreenLayout(
        notice = s.error?.let { e -> @Composable { ErrorText("$e") } },
        top = strip(s.orientation.opposite),
        evalBar = { EvalBar(s.score, s.orientation, loading = s.score == null) },
        board = {
            ChessBoard(
                s.view, s.orientation, interactive = game != null, onMove = vm::playOnBoard, arrows = arrows, shadows = shadows, prefs = s.board,
                badgeSquare = if (verdict != null && s.previewLine == null) s.view?.lastMove?.to else null,
                badgeLabel = verdict?.classification?.glyph?.ifEmpty { null },
                onBadgeTap = vm::explain,
            )
        },
        bottom = strip(s.orientation),
        moveStrip = {
            if (sideLine != null) {
                MoveStrip(treeStrip(sideLine.tree, sideLine.current).map { m ->
                    val grade = sideLine.graded(m.key)?.classification
                    m.copy(glyph = grade?.glyph ?: "", tone = grade?.takeIf { it.isError }?.let(::classificationColor))
                }, onSelect = vm::goToSideNode, leading = {
                    TextButton(onClick = vm::backToGame) { Text("⟲ Back to game") }
                })
            } else {
                val plies = game?.plies.orEmpty()
                MoveStrip(
                    plies.map { p ->
                        val r = review?.plies?.getOrNull(p.ply - 1)
                        StripMove(
                            key = p.ply,
                            number = if (p.ply % 2 == 1) "${(p.ply + 1) / 2}." else if (p.ply == 1) "1…" else null,
                            san = p.san, glyph = r?.classification?.glyph ?: "",
                            tone = r?.classification?.takeIf { it.isError }?.let(::classificationColor),
                            selected = p.ply == s.selectedPly,
                        )
                    },
                    onSelect = vm::select, empty = "Loading game…",
                    leading = { TextButton(onClick = { vm.select(0) }) { Text(if (s.selectedPly == 0) "• Start" else "Start") } },
                )
            }
        },
        controls = {
            ControlBar(
                canPrev = s.canPrev, canNext = s.canNext, canLast = s.canLast,
                onFirst = vm::toStart, onPrev = { vm.step(-1) }, onNext = { vm.step(1) }, onLast = vm::toEnd,
                onFlip = vm::flip, onExplain = { vm.openSheet(ReviewSheet.LUNA) },
                menu = buildList {
                    add(MenuAction(if (s.puzzles == PuzzleMaking.Working) "Creating puzzles…" else "Create puzzles", enabled = review?.status == app.luna.chess.core.ReviewStatus.DONE && s.puzzles != PuzzleMaking.Working) { vm.makePuzzles() })
                    add(MenuAction("Open blunder deck") { nav.train() })
                    if (review?.status == app.luna.chess.core.ReviewStatus.DONE) add(MenuAction("Train this game") { nav.learn(reviewId = s.reviewId) })
                    if (selected != null && (selected.classification == Classification.MISTAKE || selected.classification == Classification.BLUNDER)) {
                        add(MenuAction("Guess from this mistake") { nav.learn(reviewId = s.reviewId, ply = selected.ply) })
                    }
                    s.view?.let { v -> add(MenuAction("Analyze from here") { nav.analyze(v.fen, vm.gameAt()) }) }
                    add(MenuAction("FEN & PGN…") { vm.openSheet(ReviewSheet.PGN) })
                    if (review?.running == true) add(MenuAction("Cancel review") { vm.cancel() })
                },
            )
        },
        tools = {
            ToolSections(
                sections = listOf(
                    ToolSection(ReviewSections.SUMMARY, if (s.fullReady) "Summary · full review ready" else "Summary") { Summary(s, vm, nav) },
                    ToolSection(ReviewSections.GRAPH, "Accuracy & graph") {
                        if (review == null) Muted("Loading review…") else {
                            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                Text("White ${review.accuracyWhite?.let { "%.1f".format(it) } ?: "—"}%", fontWeight = FontWeight.SemiBold)
                                Text("Black ${review.accuracyBlack?.let { "%.1f".format(it) } ?: "—"}%", fontWeight = FontWeight.SemiBold)
                            }
                            Muted(review.counts.filterValues { it > 0 }.entries.joinToString(" · ") { "${it.key.label} ${it.value}" })
                            EvalGraph(
                                review.plies.map { GraphPoint(it.ply, it.score.winPct, it.classification) }, review.total, s.selectedPly, vm::select,
                            )
                            Muted("Tap the graph to jump the board to that move.")
                        }
                    },
                    ToolSection(ReviewSections.MOMENTS, "Critical moments", glow = if (s.newMoments) classificationColor(Classification.MISTAKE) else null) {
                        val moments = review?.criticalMoments.orEmpty()
                        if (moments.isEmpty()) Muted(if (review?.running == true) "Critical moments appear here as soon as the review finds them." else "No inaccuracies, mistakes or blunders in this game.")
                        moments.forEach { p ->
                            TextButton(onClick = { vm.select(p.ply) }) {
                                Text("${moveLabel(p)} · ${p.classification.label} −${"%.1f".format(p.loss)}", color = classificationColor(p.classification),
                                    fontWeight = if (p.ply == s.selectedPly) FontWeight.Bold else FontWeight.Normal)
                            }
                        }
                    },
                    ToolSection(ReviewSections.LINES, "Engine lines") {
                        EngineHeader(s.score, if (s.lines.isEmpty()) null else s.lines.first().depth, when {
                            s.searching -> "playing best move…"
                            s.grading -> "checking your move…"
                            sideLine?.inSideLine == true -> "side line"
                            review?.running == true -> "reviewing ${review.done}/${review.total}"
                            review != null -> "game review"
                            else -> "loading"
                        })
                        PvLines(s.lines, loading = (review?.running == true || s.grading) && s.lines.isEmpty(), onTap = vm::togglePreview, selectedRank = s.previewLine?.rank)
                    },
                ),
                openId = s.openSection, onToggle = vm::toggleSection,
            )
        },
    )

    when (s.sheet) {
        ReviewSheet.LUNA -> LunaChatSheet(vm.chat, s.orientation, s.board, onModel = { vm.closeSheet(); nav.lunaModel() }, vm::closeSheet, topic = vm.topic())
        ReviewSheet.PGN -> PgnToolsSheet(s.view?.fen ?: "", vm.pgn(), vm::closeSheet)
        null -> Unit
    }
}

@Composable
private fun Summary(s: ReviewState, vm: ReviewViewModel, nav: LunaNavigator) {
    val review = s.review
    if (review?.running == true) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${review.status.name.lowercase()} · ${review.done}/${review.total}", modifier = Modifier.weight(1f))
            TextButton(onClick = vm::cancel) { Text("Cancel") }
        }
        LinearProgressIndicator(progress = { if (review.total == 0) 0f else review.done.toFloat() / review.total }, modifier = Modifier.fillMaxWidth())
    }
    review?.error?.let { ErrorText(it) }
    if (review != null) WhichReview(s, review, vm)
    val side = s.side
    if (side != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Muted(if (side.inSideLine) "Exploring a side line · not part of the reviewed game" else "Side lines open · play a move to branch") }
            TextButton(onClick = vm::backToGame) { Text("Back to game") }
        }
    }
    val sel = s.selected
    val verdict = s.verdict
    val san = if (side?.inSideLine == true) side.tree.node(side.current).san else s.game?.plies?.getOrNull(s.selectedPly - 1)?.san
    Text(
        when {
            verdict != null -> "$san · ${verdict.classification.label} · ${"%.1f".format(verdict.loss)} lost · Best ${verdict.bestMove.san}${if (verdict.missedMate) " · Missed mate" else ""}"
            s.gradeError != null -> "Stockfish could not check $san: ${s.gradeError}"
            s.grading -> "$san · checking with Stockfish…"
            s.selectedPly > 0 -> "Awaiting review of this move."
            else -> "Starting position · select a move to see its result."
        },
        style = MaterialTheme.typography.bodyMedium,
        color = verdict?.classification?.takeIf { it.isError }?.let(::classificationColor) ?: MaterialTheme.colorScheme.onSurface,
    )
    if (s.gradeError != null) OutlinedButton(onClick = vm::gradeAgain) { Text("Try again") }
    ButtonRow {
        if (verdict != null) AssistChip(onClick = { vm.explain() }, label = { Text("Explain this move") })
        if (sel != null && sel.classification.isError) AssistChip(onClick = { nav.learn(reviewId = s.reviewId, ply = sel.ply) }, label = { Text("Guess from this mistake") })
    }
    if (s.game?.summary?.playedOut == true) Button(onClick = nav::newGame) { Text("Start new game") }
    if (review?.status == app.luna.chess.core.ReviewStatus.DONE) PuzzleBanner(s.puzzles, onCreate = vm::makePuzzles, onOpen = nav::train)
}

/** Which review this is, and the way from the quick one to the full one. */
@Composable
private fun WhichReview(s: ReviewState, review: Review, vm: ReviewViewModel) {
    val full = s.full
    Muted("${if (s.isFull) "Reviewed" else "Quick review"} by Stockfish · depth ${review.depth}${if (review.multiPv > 1) " · ${review.multiPv} lines" else ""}" + if (s.onPhone && (review.running || full?.running == true)) " · no internet, so on this phone" else "")
    when {
        s.fullReady -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text("The full review is ready.", modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            Button(onClick = vm::showFull) { Text("Show it") }
        }
        full?.running == true -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (s.onPhone && review.running) "Full review starts after this one" else "Full review · ${full.done}/${full.total}", modifier = Modifier.weight(1f))
                TextButton(onClick = vm::cancelFull) { Text("Stop it") }
            }
            LinearProgressIndicator(progress = { if (full.total == 0) 0f else full.done.toFloat() / full.total }, modifier = Modifier.fillMaxWidth())
        }
        s.canRunFull -> {
            full?.error?.let { ErrorText(it) }
            OutlinedButton(onClick = vm::runFull) { Text("Run the full review") }
            Muted("Depth ${s.fullOptions.depth}. Keep reading this one meanwhile." + if (s.onPhone) " Without internet this phone does it, which takes much longer; it moves to the cloud when you are back online." else "")
        }
        s.canReadQuick -> {
            Button(onClick = vm::readQuick) { Text("Quick review now") }
            Muted(if (s.onPhone) "Without internet this phone does the full review, which takes long. It goes on after the quick one." else "Rougher, but sooner. The full one goes on meanwhile.")
        }
    }
}

@Preview(showBackground = true, widthDp = 400, heightDp = 860)
@Composable
private fun ReviewScreenPreview() {
    val container = remember { FakeAppContainer() }
    val vm = remember { ReviewViewModel(container, SavedStateHandle(mapOf("reviewId" to "r-sample-learner"))) }
    androidx.compose.runtime.LaunchedEffect(Unit) { container.reviews.startReview("sample-learner") }
    LunaTheme { CompositionLocalProvider(LocalAppContainer provides container) { ReviewScreen(vm, LunaNavigator({ _, _ -> }, {})) } }
}
