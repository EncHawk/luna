package app.luna.chess.ui.daily

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.luna.chess.core.CardGrade
import app.luna.chess.core.DailyPhase
import app.luna.chess.core.DailyPuzzle
import app.luna.chess.core.model.Classification
import app.luna.chess.di.FakeAppContainer
import app.luna.chess.nav.DestId
import app.luna.chess.nav.LunaNavigator
import app.luna.chess.ui.board.ArrowKind
import app.luna.chess.ui.board.BoardArrow
import app.luna.chess.ui.board.ChessBoard
import app.luna.chess.ui.board.rememberShadows
import app.luna.chess.ui.common.BoardScreenLayout
import app.luna.chess.ui.common.Button
import app.luna.chess.ui.common.ButtonRow
import app.luna.chess.ui.common.ControlBar
import app.luna.chess.ui.common.EngineWalkState
import app.luna.chess.ui.common.EngineWalkStrip
import app.luna.chess.ui.common.ErrorText
import app.luna.chess.ui.common.LunaIcons
import app.luna.chess.ui.common.MenuAction
import app.luna.chess.ui.common.Muted
import app.luna.chess.ui.common.OutlinedButton
import app.luna.chess.ui.common.SectionTitle
import app.luna.chess.ui.common.TextButton
import app.luna.chess.ui.common.TrainSwitch
import app.luna.chess.ui.luna.LunaChatSheet
import app.luna.chess.ui.theme.LunaTheme
import app.luna.chess.ui.theme.classificationColor

private val Right = classificationColor(Classification.BEST)
private val Wrong = classificationColor(Classification.BLUNDER)

@Composable
fun DailyScreen(vm: DailyViewModel, nav: LunaNavigator) {
    val s by vm.state.collectAsStateWithLifecycle()
    LifecycleStartEffect(vm) { vm.visible(true); onStopOrDispose { vm.visible(false) } }
    val context = LocalContext.current
    // Also on leaving: the reminder may have come while the puzzles were on the screen.
    LifecycleStartEffect(Unit) { Reminders.clear(context); onStopOrDispose { Reminders.clear(context) } }

    if (s.page == DailyPage.PUZZLE) PuzzlePage(s, vm, nav) else Column {
        TrainSwitch(DestId.DAILY, nav)
        if (s.page == DailyPage.DONE || s.page == DailyPage.EMPTY) DayHeader(s, vm)
        Column(Modifier.verticalScroll(rememberScrollState()).imePadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (s.page) {
                DailyPage.LOADING -> LoadingPage(s, vm)
                DailyPage.FOLLOW -> FollowPage(s, vm)
                DailyPage.DONE -> DonePage(s, vm, nav)
                else -> EmptyPage(s, vm, nav)
            }
        }
    }

    when (s.sheet) {
        DailySheet.PLAYERS -> PlayersSheet(s, vm)
        DailySheet.MEMORY -> MemorySheet(s, vm)
        DailySheet.LUNA -> LunaChatSheet(vm.chat, s.orientation, s.board, onModel = { vm.open(null); nav.lunaModel() }, onDismiss = { vm.open(null) }, topic = vm.topic())
        null -> Unit
    }
}

/** Progress, streak and what the fetching does, in one low line: the board needs the height. */
@Composable
private fun DayHeader(s: DailyUi, vm: DailyViewModel) {
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            val streak = DailyText.streak(s.daily.streakDays)
            Text(
                listOfNotNull(if (s.set.puzzles.isEmpty()) "Today" else "${s.set.answered} of ${s.set.puzzles.size}", streak).joinToString(" · "),
                style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                DailyText.sync(s.daily, System.currentTimeMillis()), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (s.daily.phase == DailyPhase.IDLE && s.daily.players.any { it.error != null }) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = { vm.open(DailySheet.MEMORY) }) { Icon(LunaIcons.Memory, "What Luna remembers") }
        IconButton(onClick = { vm.open(DailySheet.PLAYERS) }) { Icon(LunaIcons.Human, "Players and new games") }
    }
    if (s.set.puzzles.isNotEmpty()) Marks(s.set.puzzles, s.current?.card?.id)
}

/** One mark per puzzle of the day; the header says the same in numbers. */
@Composable
private fun Marks(puzzles: List<DailyPuzzle>, current: String?) {
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        puzzles.forEach { p ->
            val color = when {
                p.solved == true -> Right
                p.solved == false -> Wrong
                p.card.id == current -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.outlineVariant
            }
            Box(Modifier.weight(1f).height(4.dp).background(color, CircleShape))
        }
    }
}

@Composable
private fun PuzzlePage(s: DailyUi, vm: DailyViewModel, nav: LunaNavigator) {
    val walk by vm.walk.state.collectAsStateWithLifecycle()
    val result = s.result
    val guess = s.guess
    val arrows = if (walk.away) emptyList() else listOfNotNull(
        guess?.takeIf { it.uci != result?.bestMove?.uci }?.let { BoardArrow(it.from, it.to, if (result?.correct == false) ArrowKind.THREAT else ArrowKind.GUESS) },
        result?.bestMove?.let { BoardArrow(it.from, it.to, ArrowKind.BEST) },
    )
    val shadows = rememberShadows(s.view?.fen, result?.takeIf { !it.correct && !walk.away }?.bestMove)
    BoardScreenLayout(
        notice = { TrainSwitch(DestId.DAILY, nav) },
        top = { Column { DayHeader(s, vm) } },
        board = {
            ChessBoard(
                walk.view ?: s.view, s.orientation, interactive = s.open, onMove = vm::answer, arrows = arrows,
                highlights = if (s.open) s.hints.lastOrNull()?.highlight.orEmpty().toSet() else emptySet(), shadows = shadows, prefs = s.board,
            )
        },
        controls = {
            // Before the answer there is nothing to step through, so its row goes to the hint.
            if (result == null) ControlBar(onFlip = vm::flip, extra = { QuestionButtons(s, vm) })
            else ControlBar(
                canPrev = walk.away, canNext = walk.canNext, canLast = walk.canLast,
                onFirst = vm.walk::toStart, onPrev = { vm.walk.step(-1) }, onNext = { vm.walk.step(1) }, onLast = vm.walk::toEnd, onFlip = vm::flip, onExplain = vm::askLuna,
                menu = listOfNotNull(s.reviewId?.let { MenuAction("Open the game") { nav.review(it) } }),
            )
        },
        tools = {
            if (result != null) Verdict(s, result, vm::next)
            if (walk.away) EngineWalkStrip(walk, vm.walk)
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (walk.away) WalkText(walk) else if (result == null) Question(s) else Answer(s, vm, nav)
            }
        },
    )
}

@Composable
private fun QuestionButtons(s: DailyUi, vm: DailyViewModel) {
    val max = DailyViewModel.MAX_HINTS
    TextButton(onClick = vm::hint, enabled = s.open && !s.hinting && s.hints.size < max) {
        Text(if (s.hinting) "Looking…" else if (s.hints.isEmpty()) "Hint" else if (s.hints.size < max) "Another hint" else "No more hints")
    }
    TextButton(onClick = vm::next, enabled = s.open) { Text("Later") }
}

/** Always in view, also while stepping through Stockfish's line. */
@Composable
private fun Verdict(s: DailyUi, g: CardGrade, onNext: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(if (g.correct) LunaIcons.Check else LunaIcons.Close, if (g.correct) "Right" else "Wrong", Modifier.size(22.dp), tint = if (g.correct) Right else Wrong)
        Text(s.guess?.let { DailyText.verdict(it, g) }.orEmpty(), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        Button(onClick = onNext) { Text(if (s.set.next == null) "Finish" else "Next") }
    }
}

/** Never names the theme or the phase: "missed mate" would be half the answer. */
@Composable
private fun Question(s: DailyUi) {
    val puzzle = s.current ?: return
    Text(if (s.grading) "Checking ${s.guess?.san}…" else "Find the best move for ${s.view?.turn?.label}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
    s.error?.let { ErrorText(it) }
    s.hints.lastOrNull()?.let { Text(it.text, style = MaterialTheme.typography.bodyMedium) }
    Text(puzzle.reason.label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    Muted(puzzle.card.source)
}

@Composable
private fun Answer(s: DailyUi, vm: DailyViewModel, nav: LunaNavigator) {
    val g = s.result ?: return
    val guess = s.guess ?: return
    val card = s.current?.card ?: return
    Text("${DailyText.inTheGame(guess, g)} ${DailyText.comesBack(g.nextDueMillis, System.currentTimeMillis())}.", style = MaterialTheme.typography.bodyMedium)
    Muted((listOf(card.source) + card.tags.map { it.label }).joinToString(" · "))
    ButtonRow {
        TextButton(onClick = vm::askLuna) { Text("Ask Luna why") }
        s.reviewId?.let { id -> TextButton(onClick = { nav.review(id) }) { Text("Open the game") } }
    }
}

@Composable
private fun WalkText(walk: EngineWalkState) {
    val line = walk.lines.firstOrNull()
    Muted(if (walk.searching) "Stockfish is looking for the next move…" else "Stockfish's best line" + (line?.let { " · ${it.score.label} · depth ${it.depth}" } ?: ""))
    walk.error?.let { ErrorText(it) }
}

@Composable
private fun LoadingPage(s: DailyUi, vm: DailyViewModel) {
    if (s.loadError == null) Muted("Loading today's puzzles…")
    else { ErrorText(s.loadError); OutlinedButton(onClick = vm::refresh) { Text("Try again") } }
}

@Composable
private fun FollowPage(s: DailyUi, vm: DailyViewModel) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Puzzles from your own games", style = MaterialTheme.typography.titleLarge)
            Text("All day, even when the app is closed, Luna gets your new public games, analyses them and turns your mistakes into puzzles.", style = MaterialTheme.typography.bodyMedium)
            FollowForm(s, vm)
        }
    }
    val left = s.set.puzzles.size - s.set.answered
    if (left > 0) TextButton(onClick = vm::playAnyway) { Text("Play today's puzzles ($left left)") }
    if (s.memory.isNotEmpty()) TextButton(onClick = { vm.open(DailySheet.MEMORY) }) { Text("What Luna remembers") }
}

@Composable
private fun DonePage(s: DailyUi, vm: DailyViewModel, nav: LunaNavigator) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Done for today", style = MaterialTheme.typography.titleLarge)
            Text("${s.set.correct} of ${s.set.puzzles.size} right", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            DailyText.streak(s.daily.streakDays)?.let { Text(if (s.daily.streakDays == 1) "First day of a streak" else it, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold) }
            Muted(if (s.set.correct == s.set.puzzles.size) "Luna asks again later, to see if it stuck." else "What you missed comes back.")
            Button(onClick = nav::train, modifier = Modifier.fillMaxWidth()) { Text("Open the full deck") }
        }
    }
    SectionTitle("What Luna remembers")
    MemoryList(s.memory)
}

/** Followed, but nothing to play: says which of the reasons it is. */
@Composable
private fun EmptyPage(s: DailyUi, vm: DailyViewModel, nav: LunaNavigator) {
    val d = s.daily
    val failed = d.players.firstOrNull { it.error != null }
    if (d.phase != DailyPhase.IDLE) {
        Text(DailyText.sync(d, System.currentTimeMillis()), style = MaterialTheme.typography.titleLarge)
        if (d.gamesTotal > 0) LinearProgressIndicator(progress = { d.gamesDone.toFloat() / d.gamesTotal }, modifier = Modifier.fillMaxWidth()) else LinearProgressIndicator(Modifier.fillMaxWidth())
        Text("The first puzzles appear here as soon as a game with a mistake is analysed. You can use the rest of the app meanwhile.")
        return
    }
    Text("No puzzles yet", style = MaterialTheme.typography.titleLarge)
    if (failed != null) ErrorText("${failed.username}: ${failed.error}")
    else Text(
        when {
            d.lastSyncMillis == null -> "No games have been fetched yet."
            d.newGames == 0 -> "There were no new games to analyse. Play some, and Luna looks again about every hour."
            d.newPuzzles > 0 -> "Your new puzzles are in the deck, but none is due today."
            else -> "${DailyText.count(d.newGames, "new game")} analysed, and no mistake worth a puzzle was found."
        },
    )
    Button(onClick = vm::sync) { Text("Get new games now") }
    TextButton(onClick = nav::train) { Text("Open the full deck") }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 640)
@Composable
private fun DailyScreenPreview() {
    val container = remember { FakeAppContainer() }
    val vm = remember { DailyViewModel(container) }
    LaunchedEffect(vm) { vm.setUsername("luna-learner"); vm.follow() }
    LunaTheme { DailyScreen(vm, LunaNavigator({ _, _ -> }, {})) }
}
