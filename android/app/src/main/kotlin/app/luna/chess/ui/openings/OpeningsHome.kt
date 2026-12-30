@file:OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)

package app.luna.chess.ui.openings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.luna.chess.core.BoardPrefs
import app.luna.chess.core.OpeningLine
import app.luna.chess.core.OpeningStarter
import app.luna.chess.core.PrepChapterInfo
import app.luna.chess.core.PrepFlag
import app.luna.chess.core.PrepMemory
import app.luna.chess.core.PrepStudy
import app.luna.chess.core.PrepTrend
import app.luna.chess.core.model.Side
import app.luna.chess.core.model.Squares
import app.luna.chess.nav.LunaNavigator
import app.luna.chess.ui.common.ErrorText
import app.luna.chess.ui.common.LunaIcons
import app.luna.chess.ui.common.Muted
import app.luna.chess.ui.common.SectionTitle
import app.luna.chess.ui.openings.OpeningsViewModel.Companion.count

@Composable
fun OpeningsHome(s: OpeningsState, vm: OpeningsViewModel, nav: LunaNavigator) {
    Column(Modifier.fillMaxSize()) {
        PrimaryScrollableTabRow(s.tab.ordinal, edgePadding = 4.dp, containerColor = Color.Transparent, divider = {}) {
            HomeTab.entries.forEach { tab ->
                val label = when (tab) {
                    HomeTab.OPENINGS -> "Openings"
                    HomeTab.CHAPTERS -> "Your chapters" + badge(s.studies.sumOf { it.chapters.size })
                    HomeTab.WEAK_SPOTS -> "Weak spots" + badge(s.weakSpots.size)
                }
                Tab(selected = s.tab == tab, onClick = { vm.showTab(tab) }, unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant, text = { Text(label, maxLines = 1) })
            }
        }
        s.error?.let {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { ErrorText(it) }
                IconButton(onClick = vm::clearError) { Icon(LunaIcons.Close, "Dismiss", Modifier.size(18.dp)) }
            }
        }
        when (s.tab) {
            HomeTab.OPENINGS -> Picker(s, vm)
            HomeTab.CHAPTERS -> Chapters(s, vm)
            HomeTab.WEAK_SPOTS -> WeakSpots(s, vm, nav)
        }
    }
    HomeSheets(s, vm)
}

private fun badge(n: Int) = if (n == 0) "" else " · $n"

// ---- Openings ------------------------------------------------------------------------------

private fun LazyGridScope.wide(content: @Composable () -> Unit) = item(span = { GridItemSpan(maxLineSpan) }) { content() }

@Composable
private fun Picker(s: OpeningsState, vm: OpeningsViewModel) {
    val saved = s.studies.flatMap { it.chapters }
    LazyVerticalGrid(
        GridCells.Adaptive(150.dp), contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        wide {
            OutlinedTextField(
                s.query, vm::setQuery, placeholder = { Text("Search by name or ECO code") }, singleLine = true, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                trailingIcon = if (s.query.isEmpty()) null else { { IconButton(onClick = { vm.setQuery("") }) { Icon(LunaIcons.Close, "Clear search", Modifier.size(18.dp)) } } },
            )
        }
        wide {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                Side.entries.forEachIndexed { i, side ->
                    SegmentedButton(s.side == side, { vm.setSide(side) }, SegmentedButtonDefaults.itemShape(i, 2), icon = {}) { Text("You play ${side.label}") }
                }
            }
        }
        if (s.query.isNotBlank()) {
            val results = s.results
            when {
                results == null -> wide { Muted("Searching…") }
                results.isEmpty() -> wide { Muted("No opening called “${s.query.trim()}”. Try a shorter name, or an ECO code like B90.") }
                else -> items(results, key = { it.id }, span = { GridItemSpan(maxLineSpan) }) { ResultRow(it, s.busy == it.name) { vm.addOpening(it.id, it.name) } }
            }
            return@LazyVerticalGrid
        }
        if (saved.isEmpty()) wide { Muted("Tap an opening to start. Play its moves on the board, add your own, and Luna remembers where they go wrong.") }
        when {
            s.startersError != null -> wide { Column { ErrorText(s.startersError); TextButton(onClick = vm::loadStarters) { Text("Try again") } } }
            s.starters == null -> wide { Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
            else -> items(s.starters.filter { it.side == s.side }, key = { it.label }) { st ->
                val mine = saved.firstOrNull { it.title == st.label && it.side == st.side }
                StarterCard(st, mine, s.busy == st.label, s.board) { vm.openStarter(st.label) }
            }
        }
        wide { Muted("Names and lines come from the free lichess-org opening book.") }
    }
}

@Composable
private fun StarterCard(st: OpeningStarter, mine: PrepChapterInfo?, busy: Boolean, board: BoardPrefs, onClick: () -> Unit) {
    Card(onClick = onClick) {
        MiniBoard(st.fen, st.side, board.theme, Modifier.fillMaxWidth())
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(st.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Muted(if (busy) "Opening…" else numbered(st.sans))
            if (mine != null) Text("Yours · ${count(mine.moves, "move")}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun ResultRow(line: OpeningLine, busy: Boolean, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.heightIn(min = 52.dp).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(line.eco, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                Text(line.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Muted(if (busy) "Opening…" else numbered(line.sans))
            }
        }
    }
}

// ---- Your chapters -------------------------------------------------------------------------

@Composable
private fun Chapters(s: OpeningsState, vm: OpeningsViewModel) {
    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.openSheet(HomeSheet.NewChapter(null)) }) { Text("New chapter") }
                OutlinedButton(onClick = { vm.openSheet(HomeSheet.Import(null)) }) { Text("Import PGN") }
                TextButton(onClick = { vm.openSheet(HomeSheet.NewStudy) }) { Text("New study") }
            }
        }
        if (s.studies.isEmpty()) item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Muted("Nothing here yet. A chapter is one opening with your moves and notes; a study keeps chapters together.")
                OutlinedButton(onClick = { vm.showTab(HomeTab.OPENINGS) }) { Text("Pick an opening") }
            }
        }
        s.studies.forEach { study ->
            item(key = "s-${study.id}") { StudyHeader(study, vm) }
            if (study.chapters.isEmpty()) item(key = "e-${study.id}") { Muted("No chapters in this study yet.") }
            items(study.chapters, key = { it.id }) { ch -> ChapterRow(ch, s.busy == ch.id) { vm.openChapter(ch.id) } }
        }
    }
}

@Composable
private fun StudyHeader(study: PrepStudy, vm: OpeningsViewModel) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { SectionTitle(study.title) }
        Box {
            IconButton(onClick = { open = true }) { Icon(LunaIcons.More, "Actions for ${study.title}") }
            DropdownMenu(open, { open = false }) {
                @Composable fun action(label: String, sheet: HomeSheet) = DropdownMenuItem({ Text(label) }, onClick = { open = false; vm.openSheet(sheet) })
                action("New chapter…", HomeSheet.NewChapter(study.id))
                action("Import PGN here…", HomeSheet.Import(study.id))
                action("Rename study…", HomeSheet.RenameStudy(study))
                action("Delete study…", HomeSheet.DeleteStudy(study))
            }
        }
    }
}

@Composable
fun SideDot(side: Side?) {
    val color = when (side) { Side.WHITE -> Color(0xFFF2F0EA); Side.BLACK -> Color(0xFF2B2B33); null -> MaterialTheme.colorScheme.outlineVariant }
    Surface(Modifier.size(14.dp).clip(CircleShape), shape = CircleShape, color = color, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) {}
}

@Composable
fun ChapterRow(ch: PrepChapterInfo, busy: Boolean, selected: Boolean = false, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            SideDot(ch.side)
            Column(Modifier.padding(horizontal = 12.dp).weight(1f)) {
                Text(ch.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Muted(if (busy) "Opening…" else listOf(ch.side?.let { "You play ${it.label}" } ?: "Study only", count(ch.moves, "move")).joinToString(" · "))
            }
            Icon(if (selected) LunaIcons.Check else LunaIcons.Next, if (selected) "Open now" else null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ---- Weak spots ----------------------------------------------------------------------------

@Composable
private fun WeakSpots(s: OpeningsState, vm: OpeningsViewModel, nav: LunaNavigator) {
    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionTitle("Where it goes wrong")
                Muted("Positions from your practice and your games where the opening went wrong, worst first.")
                OutlinedButton(onClick = vm::scanGames, enabled = !s.scanning) { Text(if (s.scanning) "Checking your games…" else "Check my games") }
                s.scanNote?.let { Muted(it) }
            }
        }
        if (s.weakSpots.isEmpty()) item { Muted("No weak spots yet. Play moves in a chapter, or let Luna compare your games with your chapters.") }
        items(s.weakSpots, key = { it.fen }) { spot ->
            WeakSpotCard(spot, s.board, if (spot.at == null) "Look at it in Analyze" else "Practise it") { if (spot.at == null) nav.analyze(spot.fen) else vm.openSpot(spot) }
        }
    }
}

@Composable
fun WeakSpotCard(spot: PrepMemory, board: BoardPrefs, action: String, onClick: () -> Unit) {
    val o = spot.last
    val turn = if (spot.fen.split(' ').getOrNull(1) == "b") Side.BLACK else Side.WHITE
    val surprise = PrepFlag.UNPREPARED_SURPRISE in o.flags
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MiniBoard(
                spot.fen, if (surprise) turn.opposite else turn, board.theme, Modifier.width(104.dp).clip(RoundedCornerShape(8.dp)),
                marks = setOfNotNull(Squares.parse(o.uci.take(2)), Squares.parse(o.uci.drop(2).take(2))),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text((if (surprise) "They played " else "You played ") + o.san + (o.classification?.glyph ?: ""), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Muted((spot.flags - PrepFlag.LEFT_THEORY).joinToString(" · ") { it.label })
                val others = o.preparedMoves.filter { it != o.san }
                if (!surprise && others.isNotEmpty()) Text("You prepared ${others.joinToString(" or ")}", style = MaterialTheme.typography.bodySmall)
                if (o.classification == null) Muted("Stockfish has not judged it yet")
                else o.bestSan?.takeIf { it != o.san }?.let { Text("Stockfish prefers $it", style = MaterialTheme.typography.bodySmall) }
                Muted("Went wrong ${spot.errors} of ${count(spot.seen, "time")}" + when (spot.trend) { PrepTrend.IMPROVING -> " · getting better"; PrepTrend.WORSENING -> " · getting worse"; else -> "" })
                Text(action, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}
