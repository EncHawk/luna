@file:OptIn(ExperimentalLayoutApi::class)

package app.luna.chess.ui.openings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.luna.chess.core.PrepSource
import app.luna.chess.core.PrepVariation
import app.luna.chess.core.SharedPosition
import app.luna.chess.core.VariationGroup
import app.luna.chess.core.model.GameStatus
import app.luna.chess.core.model.Nag
import app.luna.chess.ui.analyze.AnalysisUi
import app.luna.chess.ui.common.ChoiceChips
import app.luna.chess.ui.common.EngineHeader
import app.luna.chess.ui.common.EngineWalkState
import app.luna.chess.ui.common.ErrorText
import app.luna.chess.ui.common.Muted
import app.luna.chess.ui.common.PvLines
import app.luna.chess.ui.common.SectionTitle
import app.luna.chess.ui.common.TreeMoves
import app.luna.chess.ui.openings.OpeningsViewModel.Companion.count

/** One tappable move: the SAN, what it is, and where it comes from. */
@Composable
private fun MoveRow(san: String, name: String, tag: String?, enabled: Boolean = true, onClick: () -> Unit) {
    Surface(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(san, Modifier.widthIn(min = 52.dp), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                Text(name, style = MaterialTheme.typography.bodySmall)
                tag?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) }
            }
        }
    }
}

/** What can be played from here: the chapter's own moves first, then the rest of the book. */
@Composable
fun BookSection(ch: ChapterUi, away: Boolean, vm: OpeningsViewModel) {
    val book = ch.book
    val own = if (away) emptyList() else ch.next
    book?.names?.firstOrNull()?.let { SectionTitle(it) }
    own.forEachIndexed { i, n ->
        val named = book?.moves?.firstOrNull { it.uci == n.uci }
        MoveRow(n.san, named?.names?.firstOrNull() ?: "Not a named book move", if (i == 0) "In your chapter · main line" else "In your chapter") { vm.goTo(n.id) }
    }
    book?.moves?.filter { m -> own.none { it.uci == m.uci } }?.forEach { m ->
        MoveRow(m.san, m.names.firstOrNull() ?: "Book move", null, enabled = !away) { vm.play(m.uci) }
    }
    when {
        ch.bookError != null -> { ErrorText(ch.bookError); TextButton(onClick = vm::retryBook) { Text("Try again") } }
        book == null -> Muted("Looking in the book…")
        !book.known -> Muted("The book does not know this position. → shows what Stockfish plays; Explore searches further.")
        book.moves.isEmpty() -> Muted("The book ends here. → shows what Stockfish plays; Explore searches further.")
        away -> Muted("Go back to your chapter to play a move.")
    }
}

@Composable
fun EngineSection(live: AnalysisUi, walk: EngineWalkState, vm: OpeningsViewModel) {
    val lines = if (walk.away) walk.lines else live.lines
    EngineHeader(lines.firstOrNull()?.score, lines.firstOrNull()?.depth, when {
        !live.enabled && !walk.away -> "Engine off"
        walk.searching -> "playing best move…"
        live.searching -> "searching"
        live.nps > 0 -> "${live.nps / 1000}k nodes/s"
        else -> ""
    }, enabled = live.enabled, onToggle = vm.live::toggle)
    PvLines(lines, loading = if (walk.away) walk.searching else live.searching, onTap = { if (!walk.away) vm.play(it.move.uci) })
    live.terminal?.let { Muted("${if (it == GameStatus.CHECKMATE) "Checkmate" else "Stalemate"} · no engine search needed.") }
    if (lines.isNotEmpty() && !walk.away) Muted("Tap a line to add its first move to your chapter.")
    (walk.error ?: live.error)?.let { ErrorText(it); TextButton(onClick = { if (walk.error != null) vm.step(1) else vm.live.restart() }) { Text("Try again") } }
}

@Composable
fun MovesSection(ch: ChapterUi, away: Boolean, vm: OpeningsViewModel) {
    TreeMoves(ch.tree, ch.current, vm::goTo)
    if (ch.atRoot) { if (ch.next.isNotEmpty()) Muted("Pick a move to write a note about it."); return }
    if (away) { Muted("Notes and changes belong to your chapter. Go back to it to edit."); return }
    val node = ch.node
    var draft by rememberSaveable(ch.path, node.comment) { mutableStateOf(node.comment ?: "") }
    ChoiceChips(Nag.entries, node.nags.firstOrNull(), { it?.glyph.orEmpty() }, { it?.let(vm::toggleNag) })
    OutlinedTextField(draft, { draft = it }, label = { Text("Note on ${node.san}") }, modifier = Modifier.fillMaxWidth())
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (draft.trim() != node.comment.orEmpty()) Button(onClick = { vm.setComment(draft) }) { Text("Save note") }
        if (!ch.tree.isMainline(ch.current)) OutlinedButton(onClick = vm::promote) { Text("Make main line") }
        OutlinedButton(onClick = vm::sharePgn) { Text("Share PGN") }
        OutlinedButton(onClick = { vm.openChapterSheet(ChapterSheet.DELETE_MOVES) }) { Text("Delete from here…") }
    }
}

@Composable
fun ExploreSection(ch: ChapterUi, vm: OpeningsViewModel) {
    val x = ch.explore
    SectionTitle("Search past the book")
    if (x.running) {
        LinearProgressIndicator(progress = { if (x.total == 0) 0f else x.done.toFloat() / x.total }, modifier = Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${x.done} of ${x.total} positions" + if (x.depth > 0) " · depth ${x.depth}" else "", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = vm::stopExploring) { Text("Stop") }
        }
    } else {
        Muted("Stockfish looks for good continuations from this position and adds them to the chapter.")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.Center) {
            listOf(4, 8, 16).forEach { n -> FilterChip(ch.positions == n, { vm.setPositions(n) }, { Text("$n positions") }) }
            Button(onClick = vm::explore) { Text("Search from here") }
        }
    }
    x.note?.let { Muted(it) }
    x.error?.let { ErrorText(it) }
    x.found.forEach { f -> MoveRow(f.sans.lastOrNull().orEmpty(), f.insights.joinToString(" · ").ifEmpty { "New position" }, "…" + numbered(f.sans, ch.tree.rootFen).split(' ').takeLast(4).joinToString(" ")) { vm.goToPath(f.path) } }

    val l = ch.lookups
    SectionTitle("Where the moves lead")
    l.variations.forEach { g -> Variations(g, ch, vm) }
    if (l.variations.isEmpty()) Muted(if (l.loading) "Looking…" else "No other lines from here yet.")
    SectionTitle("Same position, other openings")
    l.shared.forEach { SharedCard(it, vm) }
    if (l.shared.isEmpty()) Muted(if (l.loading) "Looking…" else "No other opening or chapter on this phone reaches these positions.")
    l.error?.let { ErrorText(it); TextButton(onClick = vm::retryLookups) { Text("Try again") } }
}

@Composable
private fun Variations(g: VariationGroup, ch: ChapterUi, vm: OpeningsViewModel) {
    Muted("Choices ${g.after}")
    val fen = ch.tree.find(g.path)?.let(ch.tree::fenAt) ?: ch.tree.rootFen
    g.variations.forEach { v -> VariationCard(v, fen, onShow = { vm.goToPath(g.path + v.uci.take(1)) }, onAdd = { vm.addVariation(g.path, v) }) }
}

@Composable
private fun VariationCard(v: PrepVariation, fen: String, onShow: () -> Unit, onAdd: () -> Unit) {
    val own = v.source == PrepSource.STUDY
    val source = when (v.source) { PrepSource.STUDY -> "Your chapter"; PrepSource.BOOK -> "Book"; PrepSource.ENGINE -> "Stockfish" }
    Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(numbered(v.sans, fen), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Muted(listOfNotNull(source, v.score?.label, v.summary.ifEmpty { v.name }).joinToString(" · "))
            }
            TextButton(onClick = if (own) onShow else onAdd) { Text(if (own) "Show" else "Add") }
        }
    }
}

@Composable
private fun SharedCard(p: SharedPosition, vm: OpeningsViewModel) {
    val open = p.open
    Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = if (open == null) 12.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(p.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Muted("by ${numbered(p.sans)}")
                if (p.newMoves.isNotEmpty()) Muted("Not in your chapter: ${p.newMoves.joinToString(", ") { it.san }}")
            }
            if (open != null) TextButton(onClick = { vm.openAt(open) }) { Text("Open") }
        }
    }
}

@Composable
fun SpotsSection(s: OpeningsState, ch: ChapterUi, vm: OpeningsViewModel) {
    val here = s.weakSpots.filter { it.at?.chapterId == ch.chapter.id }
    if (here.isEmpty()) Muted("No weak spots in this chapter. Moves you play here are judged and remembered.")
    here.forEach { WeakSpotCard(it, s.board, "Show it") { vm.openSpot(it) } }
    val others = s.weakSpots.size - here.size
    if (others > 0) TextButton(onClick = { vm.closeChapter(HomeTab.WEAK_SPOTS) }) { Text("${count(others, "weak spot")} in other places") }
}
