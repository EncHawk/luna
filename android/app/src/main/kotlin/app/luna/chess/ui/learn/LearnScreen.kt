@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.luna.chess.ui.learn

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.luna.chess.core.SocraticCoach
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
import app.luna.chess.ui.common.ChoiceChips
import app.luna.chess.ui.common.ControlBar
import app.luna.chess.ui.common.EngineHeader
import app.luna.chess.ui.common.EngineWalkStrip
import app.luna.chess.ui.common.ErrorText
import app.luna.chess.ui.common.FilterChip
import app.luna.chess.ui.common.LevelChips
import app.luna.chess.ui.common.MenuAction
import app.luna.chess.ui.common.MoveStrip
import app.luna.chess.ui.common.Muted
import app.luna.chess.ui.common.OutlinedButton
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

@Composable
fun LearnScreen(vm: LearnViewModel, nav: LunaNavigator) {
    val s by vm.state.collectAsStateWithLifecycle()
    val walk by vm.walk.state.collectAsStateWithLifecycle()
    val view = s.view
    val shown = walk.view ?: view
    val lines = if (walk.away) walk.lines else s.result?.lines.orEmpty()
    val result = s.result
    val ownMove = view?.legalMoves?.firstOrNull { it.uci == s.guess }
    val picked = s.previewLine?.takeIf { it in lines }
    val bestLine = picked ?: result?.lines?.firstOrNull()

    val shadows = rememberShadows(view?.fen, result?.takeIf { s.revealed && !it.accepted && !walk.away }?.let { bestLine?.move ?: it.bestMove })
    val arrows = buildList {
        if (walk.away) picked?.move?.let { add(BoardArrow(it.from, it.to, ArrowKind.BEST)) }
        else if (s.revealed) (bestLine?.move ?: result?.bestMove)?.let { add(BoardArrow(it.from, it.to, ArrowKind.BEST)) }
        if (ownMove != null && !walk.away) add(BoardArrow(ownMove.from, ownMove.to, ArrowKind.GUESS))
    }
    val hintSquares = if (s.status == LearnStatus.ASKING) s.hints.flatMap { it.highlight }.toSet() else emptySet()
    val you = view?.turn

    BoardScreenLayout(
        notice = { TrainSwitch(DestId.LEARN, nav) },
        top = { PlayerStrip(s.orientation.opposite, s.orientation.opposite.label, toMove = shown?.turn == s.orientation.opposite, board = shown?.board.orEmpty()) },
        evalBar = { EvalBar(if (s.revealed) lines.firstOrNull()?.score else null, s.orientation) },
        board = {
            ChessBoard(
                shown, s.orientation, interactive = s.interactive, onMove = vm::choose, arrows = arrows,
                highlights = hintSquares + listOfNotNull(if (s.revealed && !walk.away) result?.bestMove?.from else null),
                shadows = shadows, prefs = s.board,
                badgeSquare = if (s.revealed && !walk.away) result?.bestMove?.from else null, onBadgeTap = vm::explain,
            )
        },
        bottom = {
            PlayerStrip(
                s.orientation, if (you == s.orientation) "You · ${s.orientation.label}" else s.orientation.label,
                detail = when {
                    view == null -> ""
                    s.revealed && result != null -> "${result.score}/100 · ${if (result.accepted) "accepted" else "keep practising"}"
                    s.confirmed -> "Guess locked"
                    else -> "Score cap ${s.scoreCap}"
                },
                toMove = shown?.turn == s.orientation, board = shown?.board.orEmpty(),
            )
        },
        moveStrip = {
            if (walk.away) EngineWalkStrip(walk, vm.walk) else MoveStrip(
                listOfNotNull(ownMove?.let { StripMove(1, "Your move", it.san, selected = true) }, result?.let { StripMove(2, "Best", it.bestMove.san) }),
                onSelect = {}, empty = if (view == null) "Start a round to see your position." else "Choose a move on the board.",
            )
        },
        controls = {
            ControlBar(
                canPrev = walk.away, canNext = walk.canNext, canLast = walk.canLast,
                onFirst = vm.walk::toStart, onPrev = { vm.walk.step(-1) }, onNext = { vm.walk.step(1) }, onLast = vm.walk::toEnd,
                onFlip = vm::flip, onExplain = if (s.revealed) vm::explain else null,
                menu = buildList {
                    if (s.round != null) add(MenuAction("New round") { vm.newRound() })
                    add(MenuAction("Blunder deck") { nav.train() })
                },
            )
        },
        tools = {
            ToolSections(
                sections = buildList {
                    add(ToolSection("round", if (s.revealed) "Your result" else "Find your move") { RoundSection(s, vm) })
                    if (s.revealed) add(ToolSection("lines", "Engine lines") {
                        EngineHeader(lines.firstOrNull()?.score, lines.firstOrNull()?.depth, if (walk.searching) "playing best move…" else "revealed")
                        PvLines(lines, loading = walk.searching, onTap = vm::togglePreview, selectedRank = picked?.rank)
                        walk.error?.let { ErrorText(it) }
                    })
                    add(ToolSection("fen", "Position FEN") { Text(view?.fen ?: "Start a round to see its FEN.", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) })
                },
                openId = s.openSection, onToggle = vm::toggleSection,
            )
        },
    )

    if (s.explainOpen) {
        LunaChatSheet(vm.chat, s.orientation, s.board, onModel = { vm.closeExplain(); nav.lunaModel() }, vm::closeExplain, topic = vm.topic())
    }
}

@Composable
private fun RoundSection(s: LearnState, vm: LearnViewModel) {
    if (s.status != LearnStatus.REVEALED) LevelChips(s.level, vm::setLevel)
    when (s.status) {
        LearnStatus.IDLE -> {
            Muted("Start a round. The engine's answer stays hidden until you confirm a legal move.")
            SectionTitle("Choose a position")
            ChoiceChips(SourceKind.entries, s.source, { it.label }, vm::setSource)
            when (s.source) {
                SourceKind.BOARD -> OutlinedTextField(s.fen, vm::setFen, label = { Text("FEN") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                SourceKind.REVIEW -> {
                    OutlinedTextField(s.reviewId, vm::setReviewId, label = { Text("Review ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(s.ply, vm::setPly, label = { Text("Ply (optional)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    Muted("Without a ply, practise the reviewed mistake with the largest loss.")
                }
                SourceKind.CARD -> {
                    OutlinedTextField(s.cardId, vm::setCardId, label = { Text("Due card ID (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Muted("Practice leaves the card's deck schedule unchanged.")
                }
            }
            Button(onClick = vm::start) { Text("Start round") }
        }
        LearnStatus.LOADING -> Muted("Preparing your position…")
        LearnStatus.ASKING -> {
            s.round?.let { Muted(it.sourceLabel) }
            Text("Choose a move on the board, then confirm it. Your confirmed guess is locked.", style = MaterialTheme.typography.bodyMedium)
            androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                listOf("Theme", "Piece", "Destination file").forEachIndexed { i, label ->
                    OutlinedButton(onClick = vm::hint, enabled = !s.confirmed && s.busy == null && s.hints.size == i) {
                        Text("Hint ${i + 1}: $label · cap ${SocraticCoach.SCORE_CAPS[i + 1]}", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            if (s.hints.isNotEmpty()) {
                val page = (s.hintPage ?: (s.hints.size - 1)).coerceIn(0, s.hints.size - 1)
                ButtonRow {
                    s.hints.forEachIndexed { i, h -> FilterChip(selected = i == page, onClick = { vm.readHint(i) }, label = { Text("Read hint ${h.level}") }) }
                }
                Text(s.hints[page].text, style = MaterialTheme.typography.bodyLarge)
            }
            val move = s.view?.legalMoves?.firstOrNull { it.uci == s.guess }
            Muted(move?.let { "Your choice: ${it.san}" } ?: "No move selected.")
            Button(onClick = vm::confirm, enabled = s.guess != null && s.busy == null) { Text("${if (s.confirmed) "Retry scoring" else "Confirm"} ${move?.san ?: "guess"}") }
            when (s.busy) {
                Busy.HINT -> Muted("Checking your next hint…")
                Busy.GUESS -> Muted("Scoring your confirmed move…")
                null -> Unit
            }
        }
        LearnStatus.REVEALED -> s.result?.let { r ->
            Text("${if (r.accepted) "Accepted" else "Keep practising"} · ${r.score}/100", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("${r.move.san} · ${r.rank?.let { "Rank $it" } ?: "Outside the top 5"} · ${r.classification.label}")
            Muted("${"%.1f".format(r.loss)} expected-score points lost · ${r.hintsUsed} hints · cap ${r.scoreCap}")
            Text("Best move: ${r.bestMove.san}", fontWeight = FontWeight.SemiBold)
            Muted("Best line: ${r.lines.firstOrNull()?.pvSan?.take(8)?.joinToString(" ") ?: "—"}")
            ButtonRow {
                Button(onClick = vm::explain) { Text("Ask Luna why") }
                TextButton(onClick = vm::newRound) { Text("New round") }
            }
        }
    }
    s.error?.let { ErrorText(it) }
}

@Preview(showBackground = true, widthDp = 400, heightDp = 860)
@Composable
private fun LearnScreenPreview() {
    val vm = remember { LearnViewModel(FakeAppContainer(), SavedStateHandle(mapOf("fen" to "6k1/5ppp/8/8/8/8/5PPP/3R2K1 w - - 0 1"))) }
    LunaTheme { LearnScreen(vm, LunaNavigator({ _, _ -> }, {})) }
}
