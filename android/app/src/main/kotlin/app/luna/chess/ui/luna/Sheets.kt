@file:OptIn(ExperimentalMaterial3Api::class)

package app.luna.chess.ui.luna

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.unit.dp
import app.luna.chess.core.model.Side
import app.luna.chess.di.LocalAppContainer
import app.luna.chess.ui.common.ErrorText
import app.luna.chess.ui.common.Muted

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
        Muted(if (LocalAppContainer.current.cloud) "With internet, positions you analyse are sent to Luna's cloud, which computes the engine lines." else "Positions stay on this phone. Engine lines are computed locally.")
    }
}
