@file:OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)

package app.luna.chess.ui.openings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.luna.chess.core.PrepStudy
import app.luna.chess.core.model.Side
import app.luna.chess.ui.common.Button
import app.luna.chess.ui.common.ButtonRow
import app.luna.chess.ui.common.ErrorText
import app.luna.chess.ui.common.FilterChip
import app.luna.chess.ui.common.Muted
import app.luna.chess.ui.common.OutlinedButton
import app.luna.chess.ui.common.TextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream

private const val MAX_PGN_BYTES = 1024 * 1024
/** Where chapters go when no study was picked. */
const val NEW_STUDY = "My openings"
const val IMPORT_STUDY = "Imported openings"
private const val MAX_TITLE = 180

@Composable
fun HomeSheets(s: OpeningsState, vm: OpeningsViewModel) {
    val close = { vm.openSheet(null) }
    val busy = s.busy != null
    when (val sheet = s.sheet) {
        null -> Unit
        is HomeSheet.NewChapter -> FormSheet("New chapter", close) { NewChapterForm(s, sheet.studyId, busy, vm) }
        is HomeSheet.Import -> FormSheet("Import PGN", close) { ImportForm(s, sheet.studyId, busy, vm) }
        HomeSheet.NewStudy -> NameSheet("New study", "", "Create", busy, s.sheetError, vm::createStudy, close)
        is HomeSheet.RenameStudy -> NameSheet("Rename study", sheet.study.title, "Rename", busy, s.sheetError, { vm.renameStudy(sheet.study.id, it) }, close)
        is HomeSheet.DeleteStudy -> ConfirmDialog(
            "Delete “${sheet.study.title}”?", "This deletes the study and its ${OpeningsViewModel.count(sheet.study.chapters.size, "chapter")} with all moves and notes. It cannot be undone.",
            "Delete", busy, s.sheetError, { vm.deleteStudy(sheet.study.id) }, close,
        )
    }
}

@Composable
private fun FormSheet(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().imePadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
fun SideChips(side: Side?, onSide: (Side?) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(Side.WHITE, Side.BLACK, null).forEach { o -> FilterChip(side == o, { onSide(o) }, { Text(o?.let { "I play ${it.label}" } ?: "Study only") }) }
    }
}

@Composable
private fun StudyChips(studies: List<PrepStudy>, selected: String?, fresh: String, onSelect: (String?) -> Unit) {
    if (studies.isEmpty()) return
    Text("Study", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        studies.forEach { st -> FilterChip(selected == st.id, { onSelect(st.id) }, { Text(st.title, maxLines = 1, overflow = TextOverflow.Ellipsis) }) }
        if (studies.none { it.title == fresh }) FilterChip(selected == null, { onSelect(null) }, { Text(fresh) })
    }
}

@Composable
private fun NewChapterForm(s: OpeningsState, studyId: String?, busy: Boolean, vm: OpeningsViewModel) {
    var title by rememberSaveable { mutableStateOf("") }
    var side by rememberSaveable { mutableStateOf<Side?>(s.side) }
    var study by rememberSaveable { mutableStateOf(studyId ?: s.studies.firstOrNull { it.title == NEW_STUDY }?.id) }
    OutlinedTextField(title, { title = it.take(MAX_TITLE) }, label = { Text("Name") }, placeholder = { Text("My Italian") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    SideChips(side) { side = it }
    StudyChips(s.studies, study, NEW_STUDY) { study = it }
    s.sheetError?.let { ErrorText(it) }
    Button(onClick = { vm.createChapter(study, title, side) }, enabled = title.isNotBlank() && !busy) { Text("Create") }
    Muted("It starts from the first move. Everything you play on the board is saved.")
}

@Composable
private fun ImportForm(s: OpeningsState, studyId: String?, busy: Boolean, vm: OpeningsViewModel) {
    // Not saveable: a megabyte of PGN is too much for the saved state of an activity.
    var pgn by remember { mutableStateOf("") }
    var side by rememberSaveable { mutableStateOf<Side?>(s.side) }
    var study by rememberSaveable { mutableStateOf(studyId ?: s.studies.firstOrNull { it.title == IMPORT_STUDY }?.id) }
    var fileError by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openInputStream(uri)?.use(::readLimited) }.getOrNull()
            }
            fileError = when {
                text == null -> "That file could not be read."
                text.size > MAX_PGN_BYTES -> "That file is over 1 MB. Split it first."
                else -> { pgn = text.decodeToString(); null }
            }
        }
    }
    Muted("Every game in the PGN becomes a chapter, with its side lines and comments.")
    OutlinedTextField(pgn, { pgn = it }, label = { Text("Paste PGN") }, minLines = 4, maxLines = 8, modifier = Modifier.fillMaxWidth())
    OutlinedButton(onClick = { picker.launch("*/*") }) { Text("Choose a file") }
    SideChips(side) { side = it }
    StudyChips(s.studies, study, IMPORT_STUDY) { study = it }
    (fileError ?: s.sheetError)?.let { ErrorText(it) }
    Button(onClick = { vm.importPgn(study, pgn, side) }, enabled = pgn.isNotBlank() && !busy) { Text(if (busy) "Importing…" else "Import") }
}

/** Up to one byte more than allowed, so a huge file is recognised without being loaded (`readNBytes` needs API 33). */
private fun readLimited(input: InputStream): ByteArray {
    val out = ByteArray(MAX_PGN_BYTES + 1)
    var size = 0
    while (size < out.size) { val n = input.read(out, size, out.size - size); if (n < 0) break; size += n }
    return out.copyOf(size)
}

/** One name to fill in, in a sheet like the other forms so the keyboard never covers it. */
@Composable
fun NameSheet(title: String, value: String, action: String, busy: Boolean, error: String?, onDone: (String) -> Unit, onDismiss: () -> Unit) = FormSheet(title, onDismiss) {
    var text by rememberSaveable { mutableStateOf(value) }
    OutlinedTextField(text, { text = it.take(MAX_TITLE) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    error?.let { ErrorText(it) }
    ButtonRow {
        Button(onClick = { onDone(text) }, enabled = text.isNotBlank() && !busy) { Text(action) }
        TextButton(onClick = onDismiss) { Text("Cancel") }
    }
}

@Composable
fun ConfirmDialog(title: String, body: String, action: String, busy: Boolean, error: String?, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { Text(body); error?.let { ErrorText(it) } } },
        confirmButton = { TextButton(onClick = onConfirm, enabled = !busy) { Text(action, color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
