@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.luna.chess.ui.play

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import app.luna.chess.core.PlayStrength
import app.luna.chess.core.model.Side
import app.luna.chess.core.tree.MoveTree
import app.luna.chess.di.FakeAppContainer
import app.luna.chess.nav.LunaNavigator
import app.luna.chess.ui.board.ArrowKind
import app.luna.chess.ui.board.BoardArrow
import app.luna.chess.ui.board.ChessBoard
import app.luna.chess.ui.common.BoardScreenLayout
import app.luna.chess.ui.common.ChoiceChips
import app.luna.chess.ui.common.ControlBar
import app.luna.chess.ui.common.ErrorText
import app.luna.chess.ui.common.MenuAction
import app.luna.chess.ui.common.MoveStrip
import app.luna.chess.ui.common.Muted
import app.luna.chess.ui.common.PlayerStrip
import app.luna.chess.ui.common.Selector
import app.luna.chess.ui.common.ToolSection
import app.luna.chess.ui.common.ToolSections
import app.luna.chess.ui.common.treeStrip
import app.luna.chess.ui.luna.LunaChatSheet
import app.luna.chess.ui.luna.PgnToolsSheet
import app.luna.chess.ui.theme.ArrowColors
import app.luna.chess.ui.theme.LunaTheme

@Composable
fun PlayScreen(vm: PlayViewModel, nav: LunaNavigator) {
    val s by vm.state.collectAsStateWithLifecycle()
    var pgnOpen by remember { mutableStateOf(false) }
    val engineSide = s.userSide.opposite
    fun name(side: Side) = if (s.setup && s.randomSide) side.label else if (side == s.userSide) "You · ${side.label}" else s.strength.opponent

    BoardScreenLayout(
        top = { PlayerStrip(s.orientation.opposite, name(s.orientation.opposite), detail = if (s.thinking && engineSide == s.orientation.opposite) "thinking…" else "", toMove = s.view.turn == s.orientation.opposite, board = s.view.board) },
        board = { ChessBoard(s.view, s.orientation, interactive = s.canMove, onMove = vm::playMove, highlights = s.helpSquares,
            arrows = listOfNotNull(s.help.move?.move?.takeIf { s.canMove }?.let { BoardArrow(it.from, it.to, ArrowKind.BEST) }), prefs = s.board) },
        bottom = { PlayerStrip(s.orientation, name(s.orientation), detail = if (s.thinking && engineSide == s.orientation) "thinking…" else s.result?.let { "Result $it" } ?: "", toMove = s.view.turn == s.orientation, board = s.view.board) },
        moveStrip = {
            MoveStrip(treeStrip(s.tree, s.current), onSelect = vm::goTo, empty = if (s.setup) "Set up a game below." else "Your game’s moves appear here.", leading = {
                TextButton(onClick = vm::toStart) { Text(if (s.current == MoveTree.ROOT) "• Start" else "Start") }
            })
        },
        controls = {
            ControlBar(
                canPrev = s.current != MoveTree.ROOT, canNext = !s.atLatest,
                onFirst = vm::toStart, onPrev = { vm.step(-1) }, onNext = { vm.step(1) }, onLast = vm::toEnd,
                onFlip = vm::flip, onExplain = if (s.result != null) vm::openLuna else null,
                menu = listOf(
                    MenuAction("New game…") { vm.backToSetup() },
                    MenuAction("Hint (${s.hintsLeft} left)", enabled = s.canHint) { vm.hint() },
                    MenuAction("Show the best move (${s.movesLeft} left)", enabled = s.canShowMove) { vm.showMove() },
                    MenuAction("Take back", enabled = !s.setup && !s.thinking && s.atLatest) { vm.takeBack() },
                    MenuAction("Resign", enabled = !s.setup && s.result == null) { vm.resign() },
                    MenuAction("Review this game", enabled = !s.setup && s.tree.mainline.isNotEmpty() && !s.reviewing) { vm.reviewGame(nav::review) },
                    MenuAction("Analyze this position") { nav.analyze(s.view.fen, vm.gameAt()) },
                    MenuAction("Game PGN…") { pgnOpen = true },
                ),
            )
        },
        tools = {
            if (s.setup) SetupSection(s, vm) else ToolSections(
                sections = listOfNotNull(
                    ToolSection("game", "Game") { GameSection(s, vm, nav) },
                    if (!vm.humanMoves) null else ToolSection("human", "Human move") {
                        Muted("Maia’s most likely moves for a ${s.humanRating} player in this position.")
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
                        }
                    },
                ),
                openId = s.openSection, onToggle = vm::toggleSection,
            )
        },
    )

    if (s.explainOpen) {
        LunaChatSheet(vm.chat, s.orientation, s.board, onModel = { vm.closeExplain(); nav.lunaModel() }, vm::closeExplain, topic = vm.topic())
    }
    if (pgnOpen) PgnToolsSheet(s.view.fen, vm.pgn(), onDismiss = { pgnOpen = false })
}

@Composable
private fun ColumnScope.SetupSection(s: PlayState, vm: PlayViewModel) {
    Column(
        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("You play", style = MaterialTheme.typography.labelLarge)
        ChoiceChips(listOf(Side.WHITE, Side.BLACK, null), s.userSide.takeIf { !s.randomSide }, { it?.label ?: "Random" }, vm::setSide)
        Selector("Opponent", PlayStrength.GROUPS, s.strengthLevel, { PlayStrength.LADDER[it].label }, vm::setStrength)
        Muted(s.strength.let { st ->
            st.elo?.let { "Stockfish at about Elo $it." } ?: st.skill?.let { "Stockfish at skill $it of 20." }
                ?: st.maia?.let { "Plays like a Lichess player rated about $it." } ?: "Stockfish at full strength. Good luck."
        })
        Button(onClick = vm::newGame) { Text("Start game") }
    }
}

@Composable
private fun GameSection(s: PlayState, vm: PlayViewModel, nav: LunaNavigator) {
    Text(
        when {
            s.result != null -> "Game over · ${s.result}${s.resultReason?.let { " · $it" } ?: ""}"
            s.thinking -> if (s.strength.maia != null) "${s.strength.label} is thinking…" else "Luna is thinking…"
            !s.atLatest -> "Browsing earlier moves · go to the last move to play."
            s.userToMove -> "Your move."
            else -> "Waiting for ${if (s.strength.maia != null) s.strength.label else "Luna"}…"
        },
        fontWeight = FontWeight.SemiBold,
    )
    if (s.canMove) Help(s.help)
    s.error?.let { ErrorText(it) }
    if (s.result != null) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(onClick = { vm.reviewGame(nav::review) }, enabled = !s.reviewing && s.tree.mainline.isNotEmpty()) {
                Text(if (s.reviewing) "Saving…" else "Review this game")
            }
            OutlinedButton(onClick = vm::openLuna) { Text("Ask Luna") }
            TextButton(onClick = vm::backToSetup) { Text("New game") }
        }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val slim = PaddingValues(horizontal = 12.dp)
            OutlinedButton(onClick = vm::hint, enabled = s.canHint, contentPadding = slim) { Text(if (s.asking == Ask.HINT) "Looking…" else "Hint · ${s.hintsLeft}", maxLines = 1) }
            OutlinedButton(onClick = vm::showMove, enabled = s.canShowMove, contentPadding = slim) { Text(if (s.asking == Ask.MOVE) "Looking…" else "Move · ${s.movesLeft}", maxLines = 1) }
            OutlinedButton(onClick = vm::takeBack, enabled = !s.thinking && s.atLatest && s.current != MoveTree.ROOT, contentPadding = slim) { Text("Take back", maxLines = 1) }
            OutlinedButton(onClick = vm::resign, contentPadding = slim) { Text("Resign", maxLines = 1) }
        }
    }
}

@Composable
private fun Help(help: GivenHelp) {
    val move = help.move
    if (move == null) help.hints.forEach { Text(it.text, style = MaterialTheme.typography.bodyMedium) }
    else {
        Text("Play ${move.move.san}", color = ArrowColors.Best, fontWeight = FontWeight.SemiBold)
        Text(if (help.explaining) "Luna is explaining…" else help.why?.let { "Luna: $it" } ?: move.reason, style = MaterialTheme.typography.bodyMedium)
    }
}

@Preview(showBackground = true, widthDp = 400, heightDp = 860)
@Composable
private fun PlayScreenPreview() {
    val vm = remember { PlayViewModel(FakeAppContainer()) }
    LunaTheme { PlayScreen(vm, LunaNavigator({ _, _ -> }, {})) }
}
