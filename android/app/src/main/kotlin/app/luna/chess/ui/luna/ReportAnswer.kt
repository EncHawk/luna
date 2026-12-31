package app.luna.chess.ui.luna

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.luna.chess.di.LunaReport
import app.luna.chess.di.LunaReports
import app.luna.chess.ui.common.ErrorText
import app.luna.chess.ui.common.Muted
import java.io.IOException
import kotlinx.coroutines.launch

/** What can be wrong with an answer. The server knows the same words (cloud/engine_server.py). */
internal enum class ReportReason(val label: String) { OFFENSIVE("It is offensive or hurtful"), DANGEROUS("It is dangerous or not about chess"), WRONG("The chess is wrong") }

/** "Report" under an answer: Google Play asks for it in every app with a talking AI. */
@Composable
internal fun ReportAnswer(reports: LunaReports, answer: String, question: String?, fen: String?) {
    var open by remember(answer) { mutableStateOf(false) }
    var sent by remember(answer) { mutableStateOf(false) }
    if (sent) { Muted("Reported. Thank you."); return }
    TextButton(onClick = { open = true }) { Text("Report", style = MaterialTheme.typography.labelSmall) }
    if (!open) return

    val scope = rememberCoroutineScope()
    var reason by remember { mutableStateOf<ReportReason?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) open = false },
        title = { Text("Report this answer?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ReportReason.entries.forEach { r ->
                    Row(Modifier.fillMaxWidth().clickable(enabled = !busy) { reason = r }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = reason == r, onClick = { reason = r }, enabled = !busy)
                        Text(r.label)
                    }
                }
                Muted("Sends this answer, your question before it and the position to Knightly's developer. Your name is not sent.")
                error?.let { ErrorText(it) }
            }
        },
        confirmButton = {
            TextButton(enabled = reason != null && !busy, onClick = {
                val why = reason ?: return@TextButton
                busy = true; error = null
                scope.launch {
                    try { reports.send(LunaReport(why.name.lowercase(), answer, question, fen)); sent = true; open = false }
                    catch (e: IOException) { error = e.message ?: "The report could not be sent" }
                    finally { busy = false }
                }
            }) { Text(if (busy) "Sending…" else "Send") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = { open = false }) { Text("Cancel") } },
    )
}
