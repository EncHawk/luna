@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.luna.chess.ui.play

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.luna.chess.core.QuestionType
import app.luna.chess.core.Settings
import app.luna.chess.core.model.Side
import app.luna.chess.core.tree.MoveTree
import app.luna.chess.di.FakeAppContainer
import app.luna.chess.nav.LunaNavigator
import app.luna.chess.ui.board.ChessBoard
import app.luna.chess.ui.common.BoardScreenLayout
import app.luna.chess.ui.common.ChoiceChips
import app.luna.chess.ui.common.ControlBar
import app.luna.chess.ui.common.MenuAction
import app.luna.chess.ui.common.MoveStrip
import app.luna.chess.ui.common.Muted
import app.luna.chess.ui.common.PlayerStrip
import app.luna.chess.ui.common.SectionTitle
import app.luna.chess.ui.common.ToolSection
import app.luna.chess.ui.common.ToolSections
import app.luna.chess.ui.common.treeStrip
import app.luna.chess.ui.narration.ExplanationSheet
import app.luna.chess.ui.narration.PgnToolsSheet
import app.luna.chess.ui.theme.LunaTheme

@Composable
fun PlayScreen(vm: PlayViewModel, nav: LunaNavigator) {
    val s by vm.state.collectAsStateWithLifecycle()
    val narration by vm.narration.state.collectAsStateWithLifecycle()
    var pgnOpen by remember { mutableStateOf(false) }
    val engineSide = s.userSide.opposite
    fun name(side: Side) = if (side == s.userSide) "You · ${side.label}" else "Luna · Maia ${s.rating}"

    BoardScreenLayout(
        top = { PlayerStrip(s.orientation.opposite, name(s.orientation.opposite), detail = if (s.thinking && engineSide == s.orientation.opposite) "thinking…" else "", toMove = s.view.turn == s.orientation.opposite) },
        board = { ChessBoard(s.view, s.orientation, interactive = s.canMove, onMove = vm::playMove, prefs = s.board, onSwipe = vm::step) },
        bottom = { PlayerStrip(s.orientation, name(s.orientation), detail = if (s.thinking && engineSide == s.orientation) "thinking…" else s.result?.let { "Result $it" } ?: "", toMove = s.view.turn == s.orientation) },
        moveStrip = {
            MoveStrip(treeStrip(s.tree, s.current), onSelect = vm::goTo, empty = if (s.setup) "Set up a game below." else "Your game’s moves appear here.", leading = {
                TextButton(onClick = vm::toStart) { Text(if (s.current == MoveTree.ROOT) "• Start" else "Start") }
            })
        },
        controls = {
            ControlBar(
                canPrev = s.current != MoveTree.ROOT, canNext = !s.atLatest,
                onFirst = vm::toStart, onPrev = { vm.step(-1) }, onNext = { vm.step(1) }, onLast = vm::toEnd,
                onFlip = vm::flip,
                menu = listOf(
                    MenuAction("New game…") { vm.backToSetup() },
                    MenuAction("Take back", enabled = !s.setup && !s.thinking && s.atLatest) { vm.takeBack() },
                    MenuAction("Resign", enabled = !s.setup && s.result == null) { vm.resign() },
                    MenuAction("Analyze this position") { nav.analyze(s.view.fen) },
                    MenuAction("Game PGN…") { pgnOpen = true },
                ),
            )
        },
        tools = {
            ToolSections(
                sections = listOf(
                    ToolSection("game", if (s.setup) "New game" else "Game") { GameSection(s, vm) },
                    ToolSection("human", "Human move") {
                        Muted("Maia’s most likely moves for a ${s.rating} player in this position.")
                        if (s.humanLoading) Muted("Comparing human preferences…")
                        s.human?.let { h ->
                            h.moves.forEach { m ->
                                Column {
                                    Row { Text(m.move.san + if (m.move.uci == h.engineBest?.uci) " · engine first choice" else "", modifier = Modifier.weight(1f)); Text("%.1f%%".format(m.probability)) }
                                    LinearProgressIndicator(progress = { (m.probability / 100).toFloat() }, modifier = Modifier.fillMaxWidth())
                                }
                            }
                            if (h.hardToFind) Muted("Hard to find: the engine’s best move is rarely played at this rating.")
                            if (h.popularMistake) Muted("Popular mistake: the most likely human move loses ground.")
                            TextButton(onClick = vm::explainHuman) { Text("Explain human comparison") }
                        }
                    },
                ),
                openId = s.openSection, onToggle = vm::toggleSection,
            )
        },
    )

    if (s.explainOpen) {
        ExplanationSheet(narration, s.level, vm::setLevel, { vm.explainHuman() }, vm.narration::stop, vm.narration::retry, {}, vm::closeExplain,
            title = "Human versus engine", primary = QuestionType.HUMAN_VS_ENGINE, primaryLabel = "Explain human comparison")
    }
    if (pgnOpen) PgnToolsSheet(s.view.fen, vm.pgn(), onDismiss = { pgnOpen = false })
}

@Composable
private fun GameSection(s: PlayState, vm: PlayViewModel) {
    if (s.setup) {
        SectionTitle("Play against a human-like engine")
        Muted("Luna replies with Maia-style moves at the rating you pick, so it plays like a person, not a perfect engine.")
        Text("You play", style = MaterialTheme.typography.labelLarge)
        ChoiceChips(listOf(Side.WHITE, Side.BLACK), s.userSide, { it.label }, vm::setSide)
        Text("Opponent rating", style = MaterialTheme.typography.labelLarge)
        ChoiceChips(Settings.HUMAN_RATINGS, s.rating, { it.toString() }, vm::setRating)
        Button(onClick = vm::newGame) { Text("Start game") }
    } else {
        Text(
            when {
                s.result != null -> "Game over · ${s.result}${s.resultReason?.let { " · $it" } ?: ""}"
                s.thinking -> "Luna is thinking…"
                !s.atLatest -> "Browsing earlier moves · go to the last move to play."
                s.userToMove -> "Your move."
                else -> "Waiting for Luna…"
            },
            fontWeight = FontWeight.SemiBold,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = vm::takeBack, enabled = !s.thinking && s.atLatest && s.current != MoveTree.ROOT) { Text("Take back") }
            OutlinedButton(onClick = vm::resign, enabled = s.result == null) { Text("Resign") }
            TextButton(onClick = vm::backToSetup) { Text("New game") }
        }
    }
}

@Preview(showBackground = true, widthDp = 400, heightDp = 860)
@Composable
private fun PlayScreenPreview() {
    val vm = remember { PlayViewModel(FakeAppContainer()) }
    LunaTheme { PlayScreen(vm, LunaNavigator({ _, _ -> }, {})) }
}
