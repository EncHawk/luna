@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.luna.chess.ui.train

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.luna.chess.di.FakeAppContainer
import app.luna.chess.nav.DestId
import app.luna.chess.nav.LunaNavigator
import app.luna.chess.ui.board.ArrowKind
import app.luna.chess.ui.board.BoardArrow
import app.luna.chess.ui.board.ChessBoard
import app.luna.chess.ui.board.EvalBar
import app.luna.chess.ui.board.rememberShadows
import app.luna.chess.ui.common.BoardScreenLayout
import app.luna.chess.ui.common.Button
import app.luna.chess.ui.common.ButtonRow
import app.luna.chess.ui.common.ControlBar
import app.luna.chess.ui.common.EngineHeader
import app.luna.chess.ui.common.EngineWalkState
import app.luna.chess.ui.common.EngineWalkStrip
import app.luna.chess.ui.common.ErrorText
import app.luna.chess.ui.common.MenuAction
import app.luna.chess.ui.common.MoveStrip
import app.luna.chess.ui.common.Muted
import app.luna.chess.ui.common.PlayerStrip
import app.luna.chess.ui.common.PvLines
import app.luna.chess.ui.common.SectionTitle
import app.luna.chess.ui.common.StripMove
import app.luna.chess.ui.common.TextButton
import app.luna.chess.ui.common.ToolSection
import app.luna.chess.ui.common.ToolSections
import app.luna.chess.ui.common.TrainSwitch
import app.luna.chess.ui.luna.LunaChatSheet
import app.luna.chess.ui.theme.LunaTheme
import java.text.DateFormat
import java.util.Date

@Composable
fun TrainScreen(vm: TrainViewModel, nav: LunaNavigator) {
    val s by vm.state.collectAsStateWithLifecycle()
    val walk by vm.walk.state.collectAsStateWithLifecycle()
    val view = s.view
    val shown = walk.view ?: view
    val lines = if (walk.away) walk.lines else s.lines
    val picked = s.previewLine?.takeIf { it in lines }
    val card = s.current
    val result = s.result
    val guess = view?.legalMoves?.firstOrNull { it.uci == s.guess }
    val arrows = when {
        walk.away -> listOfNotNull(picked?.move).map { BoardArrow(it.from, it.to, ArrowKind.BEST) }
        result != null -> listOf((picked?.move ?: result.bestMove).let { BoardArrow(it.from, it.to, ArrowKind.BEST) })
        guess != null -> listOf(BoardArrow(guess.from, guess.to, ArrowKind.GUESS))
        else -> emptyList()
    }
    val shadows = rememberShadows(view?.fen, result?.takeIf { !it.correct && !walk.away }?.let { picked?.move ?: it.bestMove })
    val turn = shown?.turn

    BoardScreenLayout(
        notice = { TrainSwitch(DestId.TRAIN, nav) },
        top = { PlayerStrip(s.orientation.opposite, s.orientation.opposite.label, toMove = turn == s.orientation.opposite, board = shown?.board.orEmpty()) },
        evalBar = { EvalBar(if (result != null) lines.firstOrNull()?.score else null, s.orientation) },
        board = {
            ChessBoard(
                shown, s.orientation, interactive = !s.loading && !s.grading && result == null, onMove = vm::choose, arrows = arrows,
                highlights = if (result != null && !walk.away) setOf(result.bestMove.from) else emptySet(), shadows = shadows, prefs = s.board,
                badgeSquare = if (result != null && !walk.away) result.bestMove.from else null, onBadgeTap = vm::explain,
            )
        },
        bottom = {
            PlayerStrip(
                s.orientation, if (view?.turn == s.orientation) "You · ${s.orientation.label}" else s.orientation.label,
                detail = when {
                    result != null -> "${if (result.correct) "Correct" else "Missed"} · theme ${card?.tags?.joinToString { it.label }}"
                    guess != null -> "Your move: ${guess.san}"
                    view != null -> "Choose your move"
                    else -> ""
                },
                toMove = turn == s.orientation, board = shown?.board.orEmpty(),
            )
        },
        moveStrip = {
            if (walk.away) EngineWalkStrip(walk, vm.walk) else MoveStrip(
                listOfNotNull(guess?.let { StripMove(1, "Your move", it.san, selected = result == null) }, result?.let { StripMove(2, "Best", it.bestMove.san, selected = true) }),
                onSelect = {}, empty = if (s.loading) "Loading position…" else if (card == null) "No cards due." else "Choose a move on the board.",
            )
        },
        controls = {
            ControlBar(
                canPrev = walk.away, canNext = walk.canNext, canLast = walk.canLast,
                onFirst = vm.walk::toStart, onPrev = { vm.walk.step(-1) }, onNext = { vm.walk.step(1) }, onLast = vm.walk::toEnd,
                onFlip = vm::flip, onExplain = if (result != null) vm::explain else null,
                menu = buildList {
                    card?.let { add(MenuAction("Practise this card with hints") { nav.learn(cardId = it.id) }) }
                    add(MenuAction(if (result != null) "Next card" else "Skip to next card") { vm.next() })
                    add(MenuAction("Your patterns") { vm.toggleSection(TrainSections.PATTERNS) })
                },
            )
        },
        tools = {
            ToolSections(
                sections = listOf(
                    ToolSection(TrainSections.CARD, if (result == null) "Find the best move" else if (result.correct) "Correct" else "Try this idea") { CardSection(s, walk, vm) },
                    ToolSection(TrainSections.DUE, "Due · ${s.stats.due}") { DueSection(s, vm) },
                    ToolSection(TrainSections.PATTERNS, "Your patterns") { PatternsSection(s) },
                    ToolSection(TrainSections.FEN, "Position FEN") { Text(view?.fen ?: "—", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) },
                ),
                openId = s.openSection, onToggle = vm::toggleSection,
            )
        },
    )

    if (s.explainOpen) {
        LunaChatSheet(vm.chat, s.orientation, s.board, onModel = { vm.closeExplain(); nav.lunaModel() }, vm::closeExplain, topic = vm.topic())
    }
}

@Composable
private fun CardSection(s: TrainState, walk: EngineWalkState, vm: TrainViewModel) {
    val card = s.current
    val result = s.result
    when {
        s.loading -> Muted("Loading cards…")
        card == null -> Muted("No cards due. Create puzzles from a reviewed game, or return when your next review is due.")
        result == null -> {
            Text("${s.view?.turn?.label ?: "White"} to move. Choose on the board, then grade your answer.")
            Muted(card.source)
            Button(onClick = vm::grade, enabled = s.guess != null && !s.grading) { Text(if (s.grading) "Grading…" else "Grade answer") }
        }
        else -> {
            Text("Best move: ${result.bestMove.san} · Accepted: ${result.accepted.joinToString { it.san }}", fontWeight = FontWeight.SemiBold)
            Text(
                "In your game: ${result.playedMove.san}. " + if (result.correct) "You recalled an accepted move." else "Compare your move with ${result.bestMove.san} and replay the position before the next attempt.",
            )
            Muted("Theme: ${card.tags.joinToString { it.label }} · ${card.phase.name.lowercase()}")
            Muted("Next due: ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(result.nextDueMillis))} · ${result.intervalDays} day(s)")
            val lines = if (walk.away) walk.lines else s.lines
            EngineHeader(lines.firstOrNull()?.score, lines.firstOrNull()?.depth, if (walk.searching) "playing best move…" else if (s.linesLoading) "evaluating…" else "after grading")
            PvLines(lines, loading = if (walk.away) walk.searching else s.linesLoading, onTap = vm::togglePreview, selectedRank = s.previewLine?.takeIf { it in lines }?.rank)
            walk.error?.let { ErrorText(it) }
            ButtonRow {
                Button(onClick = vm::next) { Text("Next card") }
                TextButton(onClick = vm::explain) { Text("Ask Luna why") }
            }
        }
    }
    s.error?.let { ErrorText(it); TextButton(onClick = { vm.load() }) { Text("Refresh deck") } }
}

@Composable
private fun DueSection(s: TrainState, vm: TrainViewModel) {
    if (s.due.isEmpty()) Muted("Nothing due right now.")
    s.due.forEach { c ->
        TextButton(onClick = { vm.selectCard(c.id) }) {
            Text("${if (c.id == s.current?.id) "▶ " else ""}${c.source} · ${c.tags.joinToString { it.label }} · ${c.state.name.lowercase()}", maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun PatternsSection(s: TrainState) {
    val st = s.stats
    SectionTitle("Your recurring pattern")
    Text(st.recurringPattern?.label ?: "No patterns yet")
    Muted("${st.total} cards · ${st.newRemaining} new cards remaining")
    SectionTitle("Mistakes by theme")
    st.byTag.forEach { (tag, n) -> Bar(tag.label, n, st.total) }
    SectionTitle("Mistakes by phase")
    st.byPhase.forEach { (phase, n) -> Bar(phase.name.lowercase(), n, st.total) }
}

@Composable
private fun Bar(label: String, n: Int, total: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(120.dp))
        LinearProgressIndicator(progress = { n.toFloat() / maxOf(1, total) }, modifier = Modifier.weight(1f))
        Text(" $n", style = MaterialTheme.typography.labelMedium)
    }
}

@Preview(showBackground = true, widthDp = 400, heightDp = 860)
@Composable
private fun TrainScreenPreview() {
    val vm = remember { TrainViewModel(FakeAppContainer()) }
    LunaTheme { TrainScreen(vm, LunaNavigator({ _, _ -> }, {})) }
}
