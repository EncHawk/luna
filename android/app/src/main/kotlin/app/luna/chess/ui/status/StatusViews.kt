package app.luna.chess.ui.status

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.luna.chess.core.EngineState
import app.luna.chess.core.EngineStatus
import app.luna.chess.core.NarratorState
import app.luna.chess.core.NarratorStatus
import app.luna.chess.ui.narration.LunaSheet
import app.luna.chess.ui.common.Muted
import app.luna.chess.ui.theme.LunaTheme

private fun dotColor(e: EngineStatus) = when (e.state) {
    EngineState.READY -> Color(0xFF3BA55C)
    EngineState.SEARCHING -> Color(0xFFE0B43A)
    EngineState.OFFLINE -> Color(0xFFD64545)
}

/** The web StatusBar condensed into a top-bar chip: engine dot, state and depth. */
@Composable
fun StatusChip(engine: EngineStatus, narrator: NarratorStatus, onClick: () -> Unit) {
    Surface(
        onClick = onClick, shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.semantics { contentDescription = "Engine ${engine.state.name.lowercase()}, narrator ${narrator.state.name.lowercase()}. Show status." },
    ) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(dotColor(engine)))
            Spacer(Modifier.width(5.dp))
            Text(
                when (engine.state) {
                    EngineState.SEARCHING -> "SF d${engine.depth}"
                    EngineState.READY -> "SF ready"
                    EngineState.OFFLINE -> "SF offline"
                } + if (narrator.state == NarratorState.LOADING) " · AI…" else "",
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

@Composable
fun StatusSheet(engine: EngineStatus, narrator: NarratorStatus, onModels: () -> Unit, onHelp: () -> Unit, onDismiss: () -> Unit) {
    LunaSheet("Local services", onDismiss) {
        Text("${engine.name} ${engine.state.name.lowercase()} · ${engine.busy}/${engine.poolSize} engines busy · depth ${engine.depth}")
        engine.version?.let { Muted(it) }
        engine.error?.let { Muted(it) }
        Text("Narrator ${narrator.mode.name.lowercase()} / ${narrator.state.name.lowercase()}${narrator.modelFile?.let { " · $it" } ?: ""}")
        narrator.reason?.let { Muted(it) }
        if (engine.maiaAvailable) Text("Maia ready (${engine.maiaRatings.joinToString()})")
        Muted("Everything runs on this phone. Stockfish and the narrator model are local; nothing is sent to a server.")
        Row {
            TextButton(onClick = onModels) { Text("Narrator models") }
            TextButton(onClick = onHelp) { Text("Help & gestures") }
        }
    }
}

@Preview
@Composable
private fun StatusChipPreview() {
    LunaTheme { StatusChip(EngineStatus(state = EngineState.SEARCHING, depth = 14), NarratorStatus(), {}) }
}
