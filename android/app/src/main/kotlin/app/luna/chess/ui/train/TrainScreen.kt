@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.luna.chess.ui.train

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.luna.chess.core.QuestionType
import app.luna.chess.di.FakeAppContainer
import app.luna.chess.nav.LunaNavigator
import app.luna.chess.ui.board.ArrowKind
import app.luna.chess.ui.board.BoardArrow
import app.luna.chess.ui.board.ChessBoard
import app.luna.chess.ui.board.EvalBar
import app.luna.chess.ui.common.BoardScreenLayout
import app.luna.chess.ui.common.ControlBar
import app.luna.chess.ui.common.EngineHeader
import app.luna.chess.ui.common.ErrorText
import app.luna.chess.ui.common.LevelChips
import app.luna.chess.ui.common.MenuAction
import app.luna.chess.ui.common.MoveStrip
import app.luna.chess.ui.common.Muted
import app.luna.chess.ui.common.PlayerStrip
import app.luna.chess.ui.common.PvLines
import app.luna.chess.ui.common.SectionTitle
import app.luna.chess.ui.common.StripMove
import app.luna.chess.ui.common.ToolSection
import app.luna.chess.ui.common.ToolSections
import app.luna.chess.ui.narration.ExplanationSheet
import app.luna.chess.ui.theme.LunaTheme
import java.text.DateFormat
import java.util.Date

@Composable
fun TrainScreen(vm: TrainViewModel, nav: LunaNavigator) {
    val s by vm.state.collectAsStateWithLifecycle()
    val narration by vm.narration.state.collectAsStateWithLifecycle()
    val view = s.view
    val card = s.current
    val result = s.result
    val guess = view?.legalMoves?.firstOrNull { it.uci == s.guess }
    val arrows = when {
        result != null -> listOf((s.previewLine?.move ?: result.bestMove).let { BoardArrow(it.from, it.to, ArrowKind.BEST) })
        guess != null -> listOf(BoardArrow(guess.from, guess.to, ArrowKind.GUESS))
        else -> emptyList()
    }
    val turn = view?.turn

    BoardScreenLayout(
        top = { PlayerStrip(s.orientation.opposite, s.orientation.opposite.label, toMove = turn == s.orientation.opposite) },
        evalBar = { EvalBar(if (result != null) s.lines.firstOrNull()?.score else null, s.orientation) },
        board = {
            ChessBoard(
                view, s.orientation, interactive = !s.loading && !s.grading && result == null, onMove = vm::choose, arrows = arrows,
                highlights = if (result != null) setOf(result.bestMove.from) else emptySet(), prefs = s.board,
                badgeSquare = if (result != null) result.bestMove.from else null, onBadgeTap = vm::explain,
            )
        },
        bottom = {
            PlayerStrip(
                s.orientation, if (turn == s.orientation) "You · ${s.orientation.label}" else s.orientation.label,
                detail = when {
                    result != null -> "${if (result.correct) "Correct" else "Missed"} · theme ${card?.tags?.joinToString { it.label }}"
                    guess != null -> "Your move: ${guess.san}"
                    view != null -> "Choose your move"
                    else -> ""
                },
                toMove = turn == s.orientation,
            )
        },
        moveStrip = {
            MoveStrip(
                listOfNotNull(guess?.let { StripMove(1, "Your move", it.san, selected = result == null) }, result?.let { StripMove(2, "Best", it.bestMove.san, selected = true) }),
                onSelect = {}, empty = if (s.loading) "Loading position…" else if (card == null) "No cards due." else "Choose a move on the board.",
            )
        },
        controls = {
            ControlBar(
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
                    ToolSection(TrainSections.CARD, if (result == null) "Find the best move" else if (result.correct) "Correct" else "Try this idea") { CardSection(s, vm) },
                    ToolSection(TrainSections.DUE, "Due · ${s.stats.due}") { DueSection(s, vm) },
                    ToolSection(TrainSections.PATTERNS, "Your patterns") { PatternsSection(s) },
                    ToolSection(TrainSections.FEN, "Position FEN") { Text(view?.fen ?: "—", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) },
                ),
                openId = s.openSection, onToggle = vm::toggleSection,
            )
        },
    )

    if (s.explainOpen) {
        ExplanationSheet(
            narration, s.level, vm::setLevel, { vm.explain() }, vm.narration::stop, vm.narration::retry, {}, vm::closeExplain,
            primary = QuestionType.WHY_MISTAKE, primaryLabel = "Explain this card",
        )
    }
}

@Composable
private fun CardSection(s: TrainState, vm: TrainViewModel) {
    val card = s.current
    val result = s.result
    if (result == null) LevelChips(s.level, vm::setLevel)
    when {
        s.loading -> Muted("Loading cards…")
        card == null -> Muted("No cards due. Make cards from a completed game review, or return when your next review is due.")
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
            EngineHeader(s.lines.firstOrNull()?.score, s.lines.firstOrNull()?.depth, if (s.linesLoading) "evaluating…" else "after grading")
            PvLines(s.lines, loading = s.linesLoading, onTap = vm::togglePreview, selectedRank = s.previewLine?.rank)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = vm::next) { Text("Next card") }
                TextButton(onClick = vm::explain) { Text("Read the explanation") }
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
            Text("${if (c.id == s.current?.id) "▶ " else ""}${c.source} · ${c.tags.joinToString { it.label }} · ${c.state.name.lowercase()}")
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
