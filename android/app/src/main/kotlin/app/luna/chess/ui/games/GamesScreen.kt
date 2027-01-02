@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.luna.chess.ui.games

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.luna.chess.core.GameSource
import app.luna.chess.core.GameSummary
import app.luna.chess.core.ReviewStatus
import app.luna.chess.core.model.Side
import app.luna.chess.di.FakeAppContainer
import app.luna.chess.nav.LunaNavigator
import app.luna.chess.ui.common.Button
import app.luna.chess.ui.common.ButtonRow
import app.luna.chess.ui.common.ChoiceChips
import app.luna.chess.ui.common.ErrorText
import app.luna.chess.ui.common.ExtendedFloatingActionButton
import app.luna.chess.ui.common.LunaIcons
import app.luna.chess.ui.common.Muted
import app.luna.chess.ui.common.OutlinedButton
import app.luna.chess.ui.common.SectionTitle
import app.luna.chess.ui.common.SegmentedButton
import app.luna.chess.ui.common.TextButton
import app.luna.chess.ui.theme.LunaTheme

@Composable
fun GamesScreen(vm: GamesViewModel, nav: LunaNavigator) {
    val s by vm.state.collectAsStateWithLifecycle()
    var confirmDelete by remember { mutableStateOf<GameSummary?>(null) }
    val local = s.tab == GamesTab.LOCAL
    val lists = GamesTab.entries.associateWith { key(it) { rememberLazyListState() } }
    Box(Modifier.fillMaxSize()) {
        Column {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                GamesTab.entries.forEachIndexed { i, tab ->
                    SegmentedButton(s.tab == tab, { vm.show(tab) }, SegmentedButtonDefaults.itemShape(i, GamesTab.entries.size), icon = {}) { Text(tab.label) }
                }
            }
            LazyColumn(state = lists.getValue(s.tab), contentPadding = PaddingValues(12.dp, 8.dp, 12.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Muted(if (local) "Games you played in Knightly. Tap a game to review it with the engine." else "Imported games stay on this phone. Tap a game to review it with the engine.") }
                s.error?.let { item { ErrorText(it) } }
                if (s.shown.isEmpty()) item { Muted(if (local) "No local games yet. Every game you start in Play is kept here." else "No imported games yet. Tap Import to add one.") }
                items(s.shown, key = { it.id }) { g -> GameCard(g, onDelete = { confirmDelete = g }) { vm.open(g.id, nav::review) } }
            }
        }
        if (!local) ExtendedFloatingActionButton(
            onClick = nav::importGame,
            icon = { Icon(LunaIcons.Import, null) },
            text = { Text("Import") },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        )
    }
    confirmDelete?.let { g ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete game?") },
            text = { Text("Delete ${g.white} · ${g.black} and its review from this phone? Puzzles made from it stay.") },
            confirmButton = { TextButton(onClick = { vm.delete(g.id); confirmDelete = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}

/** "Reviewed" is a promise that the review can be read at once. */
internal fun reviewLabel(status: ReviewStatus?): String? = when (status) {
    ReviewStatus.DONE -> "reviewed"
    ReviewStatus.QUEUED, ReviewStatus.RUNNING -> "review not finished"
    ReviewStatus.FAILED, ReviewStatus.CANCELLED, null -> null
}

@Composable
private fun GameCard(g: GameSummary, onDelete: () -> Unit, onClick: () -> Unit) {
    val local = g.source == GameSource.LOCAL
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (local) "${g.white} – ${g.black}" else "${g.white} · ${g.black}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text(if (local && g.result == "*") "not finished" else g.result, style = MaterialTheme.typography.labelLarge)
                IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, contentDescription = "Delete game") }
            }
            Muted(listOfNotNull(if (local) null else g.source.name.lowercase().replaceFirstChar { it.uppercase() }, g.playedAt, "${g.plyCount} plies", g.side?.let { "you: ${it.label}" }, reviewLabel(g.reviewStatus)).joinToString(" · "))
            g.warnings.forEach { Muted(it) }
        }
    }
}

/** The Import dialog (a Navigation dialog destination over Games). */
@Composable
fun ImportDialogContent(vm: ImportViewModel, nav: LunaNavigator) {
    val s by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) vm.loadFile(runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull())
    }
    Surface(shape = MaterialTheme.shapes.large, tonalElevation = 6.dp, modifier = Modifier.fillMaxWidth().heightIn(max = 640.dp)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Import a game", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                IconButton(onClick = nav::up) { Icon(LunaIcons.Close, "Close import dialog") }
            }
            if (vm.sources.size > 1) ChoiceChips(vm.sources, s.source, { it.label }, vm::setSource)
            else Muted("Paste PGN, choose a .pgn file, or share a game to Knightly from another chess app.")
            when (s.source) {
                ImportSource.PGN -> {
                    OutlinedTextField(s.pgn, vm::setPgn, label = { Text("Paste PGN") }, minLines = 5, modifier = Modifier.fillMaxWidth())
                    OutlinedButton(onClick = { picker.launch("*/*") }) { Text("Choose a PGN file (up to 1 MB)") }
                }
                ImportSource.LICHESS -> {
                    OutlinedTextField(s.username, vm::setUsername, label = { Text("Public username or game URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(s.max.toString(), { t -> t.toIntOrNull()?.let(vm::setMax) }, label = { Text("Max games") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                ImportSource.CHESSCOM -> {
                    OutlinedTextField(s.username, vm::setUsername, label = { Text("Public username") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(s.month, vm::setMonth, label = { Text("Month (YYYY-MM)") }, singleLine = true)
                    Muted("Independent app; not affiliated with chess.com. Archives over 50 games must be split as PGN.")
                }
            }
            SectionTitle("Learner’s side")
            ChoiceChips(listOf(null, Side.WHITE, Side.BLACK), s.side, { it?.label ?: if (s.source == ImportSource.PGN) "Both sides" else "Detect from username" }, vm::setSide)
            Button(onClick = vm::import, enabled = !s.busy) { Text(if (s.busy) "Importing…" else "Import games") }
            s.error?.let { ErrorText(it) }
            SectionTitle("Choose a game")
            if (s.games.isEmpty()) Muted("No imported games yet.")
            s.games.forEach { g ->
                Row(
                    Modifier.fillMaxWidth().selectable(selected = s.picked == g.id, onClick = { vm.pick(g.id) }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = s.picked == g.id, onClick = { vm.pick(g.id) })
                    Column {
                        Text("${g.white} · ${g.black} · ${g.result} · ${g.plyCount} plies", style = MaterialTheme.typography.bodyMedium)
                        g.warnings.forEach { Muted(it) }
                    }
                }
            }
            Button(onClick = { vm.reviewPicked { id -> nav.up(); nav.review(id) } }, enabled = s.picked != null && !s.busy) { Text("Review selected game") }
        }
    }
}

@Preview(showBackground = true, widthDp = 400, heightDp = 800)
@Composable
private fun GamesScreenPreview() {
    val vm = remember { GamesViewModel(FakeAppContainer()) }
    LunaTheme { GamesScreen(vm, LunaNavigator({ _, _ -> }, {})) }
}

@Preview(showBackground = true, widthDp = 400, heightDp = 800)
@Composable
private fun ImportDialogPreview() {
    val vm = remember { ImportViewModel(FakeAppContainer()) }
    LunaTheme { ImportDialogContent(vm, LunaNavigator({ _, _ -> }, {})) }
}
