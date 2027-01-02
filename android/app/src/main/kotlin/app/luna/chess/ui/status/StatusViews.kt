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
import app.luna.chess.core.LunaModelState
import app.luna.chess.core.LunaState
import app.luna.chess.core.LunaStatus
import app.luna.chess.core.ModelState
import app.luna.chess.ui.common.ButtonRow
import app.luna.chess.ui.luna.LunaSheet
import app.luna.chess.ui.common.Muted
import app.luna.chess.ui.common.TextButton
import app.luna.chess.ui.theme.LunaTheme

private fun dotColor(e: EngineStatus) = when (e.state) {
    EngineState.READY -> Color(0xFF3BA55C)
    EngineState.SEARCHING -> Color(0xFFE0B43A)
    EngineState.OFFLINE -> Color(0xFFD64545)
}

/** What Luna is doing, in a few words for the player. [model] is null when Luna runs in the cloud. */
fun lunaLabel(luna: LunaStatus, model: LunaModelState?): String = when {
    model == null -> stateLabel(luna)
    model.state == ModelState.DOWNLOADING || model.state == ModelState.WAITING -> "downloading ${(model.fraction * 100).toInt()}%"
    model.state == ModelState.CHECKING || model.state == ModelState.VERIFYING -> "checking the model"
    model.state != ModelState.READY -> "model not installed"
    else -> stateLabel(luna)
}

private fun stateLabel(luna: LunaStatus) = when (luna.state) {
    LunaState.ASLEEP -> "asleep, wakes with your next question"
    LunaState.LOADING -> "waking up"
    LunaState.READY -> "awake"
    LunaState.UNAVAILABLE -> "unavailable"
    LunaState.ERROR -> "stopped"
}

/** The web StatusBar condensed into a top-bar chip: engine dot, state and depth, plus Luna when something is going on. */
@Composable
fun StatusChip(engine: EngineStatus, luna: LunaStatus, model: LunaModelState?, onClick: () -> Unit) {
    val lunaNote = when {
        model?.state == ModelState.DOWNLOADING || model?.state == ModelState.WAITING -> " · Luna ${(model.fraction * 100).toInt()}%"
        luna.state == LunaState.LOADING -> " · Luna…"
        else -> ""
    }
    Surface(
        onClick = onClick, shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.semantics { contentDescription = "Engine ${engine.state.name.lowercase()}, Luna ${lunaLabel(luna, model)}. Show status." },
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(dotColor(engine)))
            Spacer(Modifier.width(5.dp))
            Text(
                when (engine.state) {
                    EngineState.SEARCHING -> if (engine.depth > 0) "SF d${engine.depth}" else "SF…"
                    EngineState.READY -> "SF ready"
                    EngineState.OFFLINE -> "SF offline"
                } + lunaNote,
                style = MaterialTheme.typography.labelSmall, maxLines = 1,
            )
        }
    }
}

@Composable
fun StatusSheet(engine: EngineStatus, luna: LunaStatus, model: LunaModelState?, onModel: () -> Unit, onHelp: () -> Unit, onDismiss: () -> Unit) {
    LunaSheet(if (model == null) "Stockfish and Luna" else "On this phone", onDismiss) {
        Text("${engine.name} ${engine.state.name.lowercase()} · depth ${engine.depth}")
        engine.version?.let { Muted(it) }
        engine.error?.let { Muted(it) }
        Text("Luna · ${lunaLabel(luna, model)}")
        (luna.reason ?: model?.message)?.let { Muted(it) }
        Muted(
            if (model == null) "With internet, game reviews, the Analyze tab and Luna run in the cloud; positions are sent there to be analysed. Without it, the Stockfish on this phone does quick reviews and analysis, and Luna answers only if its model is on this phone. Play, puzzles, training and openings always use the Stockfish on this phone."
            else "Stockfish and Luna run on this phone. The internet is used only to download Luna's model and to import games from Lichess or chess.com.",
        )
        ButtonRow {
            TextButton(onClick = onModel) { Text("Luna model") }
            TextButton(onClick = onHelp) { Text("Help & gestures") }
        }
    }
}

@Preview
@Composable
private fun StatusChipPreview() {
    LunaTheme { StatusChip(EngineStatus(state = EngineState.SEARCHING, depth = 14), LunaStatus(), LunaModelState(app.luna.chess.core.fake.FakeModelStore.INFO), {}) }
}
