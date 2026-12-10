@file:OptIn(ExperimentalMaterial3Api::class)

package app.luna.chess.ui.narration

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.luna.chess.core.Claim
import app.luna.chess.core.QuestionType
import app.luna.chess.core.model.Level
import app.luna.chess.core.model.Side
import app.luna.chess.ui.common.ErrorText
import app.luna.chess.ui.common.LevelChips
import app.luna.chess.ui.common.Muted
import app.luna.chess.ui.theme.LunaTheme

/** Modal bottom sheet wrapper with Luna's padding and a title row. */
@Composable
fun LunaSheet(title: String, onDismiss: () -> Unit, trailing: @Composable () -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 560.dp).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                trailing()
            }
            content()
            Spacer(Modifier.padding(4.dp))
        }
    }
}

/** Explanation content, usable inside a sheet or a preview. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExplanationBody(
    state: NarrationUi,
    level: Level,
    onLevel: (Level) -> Unit,
    onExplain: (QuestionType) -> Unit,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onClaim: (Claim) -> Unit,
    primary: QuestionType = QuestionType.WHY_BEST,
    primaryLabel: String = "Explain this position",
    extra: List<Pair<String, QuestionType>> = emptyList(),
) {
    var view by remember { mutableStateOf("summary") }
    LevelChips(level, onLevel, enabled = !state.streaming)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (state.streaming) OutlinedButton(onClick = onStop) { Text("Stop") } else Button(onClick = { onExplain(primary) }) { Text(primaryLabel) }
        state.status?.let { Muted(it) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("summary" to "Summary", "claims" to "Verified details", "actions" to "More actions", "status" to if (state.error != null || state.notice != null) "Fallback / errors" else "Status")
            .filter { it.first != "actions" || extra.isNotEmpty() }
            .forEach { (id, label) -> FilterChip(selected = view == id, onClick = { view = id }, label = { Text(label) }) }
    }
    when (view) {
        "summary" -> Text(
            state.text.ifEmpty { if (state.streaming) "Working on your explanation…" else "Choose Explain to hear the verified ideas." } + if (state.streaming && state.text.isNotEmpty()) " ▍" else "",
            style = MaterialTheme.typography.bodyLarge,
        )
        "claims" -> FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (state.claims.isEmpty()) Muted("No verified details yet.")
            state.claims.forEach { c -> AssistChip(onClick = { onClaim(c) }, label = { Text("${if (c.principle) "Principle" else "Verified"}: ${c.text}") }) }
        }
        "actions" -> Column { extra.forEach { (label, type) -> TextButton(onClick = { onExplain(type) }, enabled = !state.streaming) { Text(label) } } }
        else -> {
            Muted(listOfNotNull(state.notice, state.error).joinToString(" ").ifEmpty { state.status ?: "No runtime warnings." })
            if (state.error != null) TextButton(onClick = onRetry) { Text("Retry explanation") }
        }
    }
    state.mode?.let { Muted("Source: ${it.name.lowercase()} narration · runs on this phone${state.reason?.let { r -> " · $r" } ?: ""}") }
    state.postCheck?.let { pc ->
        if (!pc.passed) ErrorText("Some sentences failed the final check and were left out.")
        else pc.coverage?.let { Muted("Checked against the engine evidence · ${(it * 100).toInt()}% of claims covered") }
    }
    state.error?.let { ErrorText(it) }
}

@Composable
fun ExplanationSheet(
    state: NarrationUi,
    level: Level,
    onLevel: (Level) -> Unit,
    onExplain: (QuestionType) -> Unit,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onClaim: (Claim) -> Unit,
    onDismiss: () -> Unit,
    title: String = "Explanation",
    primary: QuestionType = QuestionType.WHY_BEST,
    primaryLabel: String = "Explain this position",
    extra: List<Pair<String, QuestionType>> = emptyList(),
) {
    LunaSheet(title, onDismiss) {
        ExplanationBody(state, level, onLevel, onExplain, onStop, onRetry, onClaim, primary, primaryLabel, extra)
    }
}

@Composable
fun EvidenceSheet(state: EvidenceUi, onRetry: () -> Unit, onDismiss: () -> Unit) {
    var raw by remember { mutableStateOf(false) }
    LunaSheet("Position evidence", onDismiss) {
        if (state.loading) Muted("Computing facts and threat probes…")
        state.error?.let { ErrorText(it); TextButton(onClick = onRetry) { Text("Retry evidence") } }
        state.packet?.let { p ->
            Muted("${p.phase} · Depth ${p.depth} · ${p.engine}")
            Text(p.threatBefore.summary, style = MaterialTheme.typography.bodyMedium)
            Text(p.threatAfter.summary, style = MaterialTheme.typography.bodyMedium)
            Side.entries.forEach { side ->
                Text("${side.label} facts", style = MaterialTheme.typography.titleSmall)
                p.facts[side].orEmpty().forEach { f ->
                    Text("• ${f.type.replace('_', ' ')} — ${f.text}", style = MaterialTheme.typography.bodySmall)
                    Muted("   ${f.id} · salience ${f.salience}")
                }
            }
            TextButton(onClick = { raw = !raw }) { Text(if (raw) "Hide raw evidence packet" else "Raw evidence packet") }
            if (raw) SelectionContainer { Text(p.raw, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

/** FEN & PGN tools: copy/share PGN and FEN, and (on Analyze) load a PGN with side lines into the tree. */
@Composable
fun PgnToolsSheet(fen: String, pgn: String, onDismiss: () -> Unit, onLoadPgn: ((String) -> String?)? = null) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var input by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LunaSheet("FEN & PGN", onDismiss) {
        Text("FEN", style = MaterialTheme.typography.titleSmall)
        SelectionContainer { Text(fen, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
        Text("PGN", style = MaterialTheme.typography.titleSmall)
        SelectionContainer { Text(pgn, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { clipboard.setText(AnnotatedString(pgn)); message = "PGN copied." }) { Text("Copy PGN") }
            OutlinedButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).setType("application/x-chess-pgn").putExtra(Intent.EXTRA_TEXT, pgn)
                context.startActivity(Intent.createChooser(send, "Share PGN"))
            }) { Text("Share PGN") }
            OutlinedButton(onClick = { clipboard.setText(AnnotatedString(fen)); message = "FEN copied." }) { Text("Copy FEN") }
        }
        if (onLoadPgn != null) {
            OutlinedTextField(
                value = input, onValueChange = { input = it }, label = { Text("Load PGN into analysis") },
                placeholder = { Text("1. e4 e5 (1... c5 2. Nf3) 2. Nf3 {A comment} Nc6 $1 *") },
                modifier = Modifier.fillMaxWidth(), minLines = 3,
            )
            Button(enabled = input.isNotBlank(), onClick = {
                val failure = onLoadPgn(input)
                error = failure
                if (failure == null) { input = ""; message = "PGN loaded with its side lines and comments." }
            }) { Text("Load PGN") }
        }
        error?.let { ErrorText(it) }
        message?.let { Muted(it) }
        Muted("Positions stay on this phone. Engine lines are computed locally.")
    }
}

@Preview(showBackground = true, widthDp = 380)
@Composable
private fun ExplanationBodyPreview() {
    LunaTheme {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ExplanationBody(
                NarrationUi(text = "White to move. The engine's first choice is Nf3 (+0.31). It develops a piece and controls e5.", claims = listOf(Claim("c1", "Nf3 is the engine's first choice."))),
                Level.INTERMEDIATE, {}, {}, {}, {}, {}, extra = listOf("What is threatened?" to QuestionType.THREAT),
            )
            Spacer(Modifier.width(1.dp))
        }
    }
}
