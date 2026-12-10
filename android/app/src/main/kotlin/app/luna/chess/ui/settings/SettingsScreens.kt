@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.luna.chess.ui.settings

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.luna.chess.core.BoardTheme
import app.luna.chess.core.Coordinates
import app.luna.chess.core.DownloadState
import app.luna.chess.core.ModelLibrary
import app.luna.chess.core.NarratorModel
import app.luna.chess.core.NarratorMode
import app.luna.chess.core.OrientationPref
import app.luna.chess.core.PieceSize
import app.luna.chess.core.Settings
import app.luna.chess.core.ThemeMode
import app.luna.chess.core.model.Level
import app.luna.chess.di.FakeAppContainer
import app.luna.chess.nav.LunaNavigator
import app.luna.chess.ui.common.ChoiceChips
import app.luna.chess.ui.common.ErrorText
import app.luna.chess.ui.common.Muted
import app.luna.chess.ui.common.ScrollPage
import app.luna.chess.ui.common.SectionTitle
import app.luna.chess.ui.theme.LunaTheme
import java.util.Locale
import kotlin.math.roundToInt

private fun gib(n: Long) = String.format(Locale.ROOT, "%.2f GiB", n / 1024.0 / 1024 / 1024)
private fun mb(n: Long) = "${n / 1_000_000} MB"
private val HASH_CHOICES = listOf(16, 32, 64, 128)
private val IDLE_CHOICES = listOf(1, 5, 10, 30)

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked, onChange)
    }
}

@Composable
private fun SliderRow(label: String, value: Int, range: IntRange, onChange: (Int) -> Unit) {
    Column {
        Text("$label · $value", style = MaterialTheme.typography.bodyMedium)
        Slider(
            value = value.toFloat(), onValueChange = { onChange(it.roundToInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(), steps = range.last - range.first - 1,
        )
    }
}

@Composable
private fun LinkRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title, style = MaterialTheme.typography.titleSmall); Muted(subtitle) }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
    }
}

@Composable
fun SettingsScreen(vm: SettingsViewModel, nav: LunaNavigator) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val lib by vm.models.collectAsStateWithLifecycle()
    val engine by vm.engine.collectAsStateWithLifecycle()
    ScrollPage {
        Muted("Preferences are saved on this phone and apply immediately.")
        SectionTitle("Analysis and learning")
        Text("Default explanation level", style = MaterialTheme.typography.bodyMedium)
        ChoiceChips(Level.entries, s.defaultLevel, { it.label }, { l -> vm.update { it.copy(defaultLevel = l) } })
        SliderRow("Analysis depth", s.depth, Settings.DEPTH_RANGE) { d -> vm.update { it.copy(depth = d) } }
        SliderRow("Candidate lines", s.multiPv, Settings.MULTIPV_RANGE) { d -> vm.update { it.copy(multiPv = d) } }
        SliderRow("Review depth", s.reviewDepth, vm.reviewDepthRange) { d -> vm.update { it.copy(reviewDepth = d) } }
        SwitchRow("Quick review (lower depth, one line; cooler and faster)", s.quickReview) { v -> vm.update { it.copy(quickReview = v) } }
        SwitchRow("Show opponent threat arrows by default", s.showThreats) { v -> vm.update { it.copy(showThreats = v) } }
        HorizontalDivider()

        SectionTitle("Engine")
        Muted("${engine.version ?: engine.name} · ${engine.state.name.lowercase()}")
        SliderRow("Threads for analysis", s.engineThreads, Settings.ENGINE_THREADS_RANGE) { n -> vm.update { it.copy(engineThreads = n) } }
        Text("Hash memory", style = MaterialTheme.typography.bodyMedium)
        ChoiceChips(HASH_CHOICES, s.engineHashMb.takeIf { it in HASH_CHOICES } ?: 32, { "$it MB" }, { mb -> vm.update { it.copy(engineHashMb = mb) } })
        Muted("Evidence, review, guessing and Play always use one thread so explanations stay repeatable and the phone stays cool.")
        HorizontalDivider()

        SectionTitle("Local narration")
        NarratorMode.entries.forEach { m ->
            val allowed = m == NarratorMode.TEMPLATE || vm.modelNarration
            Row(Modifier.fillMaxWidth().clickable(enabled = allowed) { vm.update { it.copy(narratorMode = m) } }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = s.narratorMode == m, onClick = { vm.update { it.copy(narratorMode = m) } }, enabled = allowed)
                Text(m.label, style = MaterialTheme.typography.bodyMedium)
            }
        }
        Text("Local model file", style = MaterialTheme.typography.bodyMedium)
        ChoiceChips(
            listOf<String?>(null) + lib.installed.map { it.file }, s.narratorModelFile,
            { f -> f?.let { file -> lib.installed.firstOrNull { it.file == file }?.let { "${it.name} · ${gib(it.sizeBytes)}" } ?: file } ?: "Bundled default" },
            { f -> vm.update { it.copy(narratorModelFile = f) } },
        )
        Muted("Missing or unusable weights fall back to template narration. Changing mode or file cancels active explanations.")
        Text("Unload the model after", style = MaterialTheme.typography.bodyMedium)
        ChoiceChips(IDLE_CHOICES, s.narratorIdleMinutes.takeIf { it in IDLE_CHOICES } ?: 5, { "$it min" }, { m -> vm.update { it.copy(narratorIdleMinutes = m) } })
        LinkRow("Narrator models", "Install, import, activate or delete local GGUF models", nav::narratorModels)
        HorizontalDivider()

        SectionTitle("Board and appearance")
        Text("Board orientation", style = MaterialTheme.typography.bodyMedium)
        ChoiceChips(OrientationPref.entries, s.orientation, { it.label }, { o -> vm.update { it.copy(orientation = o) } })
        Muted("The board never flips by itself after a move; use Flip on any board.")
        Text("Theme", style = MaterialTheme.typography.bodyMedium)
        ChoiceChips(ThemeMode.entries, s.theme, { it.label }, { t -> vm.update { it.copy(theme = t) } })
        HorizontalDivider()

        SectionTitle("Board display")
        Text("Board colours", style = MaterialTheme.typography.bodyMedium)
        ChoiceChips(BoardTheme.entries, s.board.theme, { it.label }, { t -> vm.updateBoard { it.copy(theme = t) } })
        Text("Piece size", style = MaterialTheme.typography.bodyMedium)
        ChoiceChips(PieceSize.entries, s.board.pieceSize, { it.label }, { p -> vm.updateBoard { it.copy(pieceSize = p) } })
        Text("Coordinates", style = MaterialTheme.typography.bodyMedium)
        ChoiceChips(Coordinates.entries, s.board.coordinates, { it.label }, { c -> vm.updateBoard { it.copy(coordinates = c) } })
        SwitchRow("Show the engine's best-move arrow on Analyze", s.board.bestMoveArrow) { v -> vm.updateBoard { it.copy(bestMoveArrow = v) } }
        SwitchRow("Animate piece moves", s.board.animation) { v -> vm.updateBoard { it.copy(animation = v) } }
        SwitchRow("Move and capture sounds", s.board.sounds) { v -> vm.updateBoard { it.copy(sounds = v) } }
        HorizontalDivider()

        if (vm.humanMoves) {
            SectionTitle("Human play · Maia")
            ChoiceChips(Settings.HUMAN_RATINGS, s.humanRating, { it.toString() }, { r -> vm.update { it.copy(humanRating = r) } })
            Muted("Used by Human move on Analyze. Maia weights are optional; without them the comparison is hidden.")
            HorizontalDivider()
        }

        LinkRow("Help & gestures", "Swipes, taps and what every control does", nav::help)
        TextButton(onClick = vm::resetDefaults) { Text("Restore defaults") }
    }
}

@Composable
fun NarratorModelsScreen(vm: ModelsViewModel) {
    val lib by vm.library.collectAsStateWithLifecycle()
    val ui by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { picked ->
        picked?.let { vm.importLocal(it.toString(), displayNameOf(context, it)) }
    }
    val d = lib.download
    val downloading = d.state == DownloadState.DOWNLOADING || d.state == DownloadState.VERIFYING
    val pending = downloading || d.state == DownloadState.PAUSED || d.state == DownloadState.FAILED
    ScrollPage {
        Muted("Models run on this phone and chess positions never leave it.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = vm::refresh, enabled = !ui.busy) { Text("Refresh") }
            OutlinedButton(onClick = vm::runActive, enabled = !ui.busy) { Text("Load active model now") }
        }
        if (ui.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        ui.error?.let { ErrorText(it) }
        ui.message?.let { Muted(it) }

        SectionTitle("Installed")
        if (lib.installed.isEmpty()) Muted("No models installed. Narration uses templates until you import a GGUF file.")
        lib.installed.forEach { m ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${m.name}${if (m.active) " · Active" else ""}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Muted("${m.file} · ${gib(m.sizeBytes)} · ${m.quantization} · ${m.architecture}${m.contextLength?.let { " · context $it" } ?: ""}")
                    Muted("Licence: ${m.license} · ${m.verification.label}")
                    ramLine(lib, m)?.let { (text, ok) -> if (ok) Muted(text) else ErrorText(text) }
                    m.error?.let { ErrorText(it) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!m.licenseAccepted) {
                            Button(onClick = { vm.acceptLicense(m.file) }, enabled = !ui.busy) { Text("Accept licence") }
                        } else {
                            Button(onClick = { vm.activate(m.file) }, enabled = !ui.busy && m.error == null && !m.active) { Text(if (m.active) "Active" else "Activate") }
                        }
                        OutlinedButton(onClick = { vm.verify(m.file) }, enabled = !ui.busy) { Text("Verify") }
                        OutlinedButton(onClick = { vm.askDelete(m.file) }, enabled = !ui.busy && !m.active && !pending) { Text("Delete") }
                    }
                    if (!m.licenseAccepted) Muted("${m.license} must be accepted before this model can be used.")
                }
            }
        }

        SectionTitle("Import a GGUF file")
        Muted("Copy a .gguf file to the phone (USB, Files or a cloud app), then pick it here. It is copied into app storage and checked with SHA-256.")
        Button(onClick = { picker.launch(arrayOf("application/octet-stream", "*/*")) }, enabled = !ui.busy && !downloading) { Text("Import GGUF…") }

        if (vm.downloads) {
            SectionTitle("Download")
            if (d.state != DownloadState.IDLE) {
                Text("${d.file} · ${d.state.name.lowercase()} · ${gib(d.bytes)} / ${gib(d.total)} · ETA ${d.etaSeconds?.let { "$it s" } ?: "unknown"}", style = MaterialTheme.typography.bodySmall)
                LinearProgressIndicator(progress = { if (d.total == 0L) 0f else d.bytes.toFloat() / d.total }, modifier = Modifier.fillMaxWidth())
                d.error?.let { ErrorText(it) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = vm::pause, enabled = !ui.busy && downloading) { Text("Pause") }
                    OutlinedButton(onClick = vm::resume, enabled = !ui.busy && (d.state == DownloadState.PAUSED || d.state == DownloadState.FAILED)) { Text("Resume") }
                    OutlinedButton(onClick = vm::cancelDownload, enabled = !ui.busy && pending) { Text("Cancel") }
                }
            }
            Muted("One download at a time. Pause keeps the partial file; cancel removes it.")
            CatalogAndHub(vm, ui, lib, pending)
        } else {
            Muted("This version has no internet access, so models are not downloaded in the app.")
        }
    }

    ui.confirmDelete?.let { file ->
        val m = lib.installed.firstOrNull { it.file == file }
        AlertDialog(
            onDismissRequest = { vm.askDelete(null) },
            title = { Text("Delete model?") },
            text = { Text("Permanently delete $file? This frees ${m?.let { gib(it.sizeBytes) } ?: "its space"}.") },
            confirmButton = { TextButton(onClick = { vm.delete(file) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { vm.askDelete(null) }) { Text("Cancel") } },
        )
    }
}

/** "Needs 298 MB, 1.9 GB available → OK", as SPEC-ANDROID 4.2 describes; null when unknown. */
private fun ramLine(lib: ModelLibrary, m: NarratorModel): Pair<String, Boolean>? {
    val fits = lib.fits(m) ?: return null
    val text = "Needs ${mb(m.ramNeededBytes ?: 0)}, ${mb(lib.ramAvailableBytes ?: 0)} available → ${if (fits) "OK" else "too large for this phone now"}"
    return text to fits
}

private fun displayNameOf(context: Context, uri: Uri): String? =
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

/** Desktop-parity download sources, only shown when [app.luna.chess.core.Feature.NETWORK] is on. */
@Composable
private fun CatalogAndHub(vm: ModelsViewModel, ui: ModelsUi, lib: ModelLibrary, pending: Boolean) {
    val uri = LocalUriHandler.current
    SectionTitle("Curated catalog")
    lib.catalog.forEach { m ->
        val installed = lib.installed.any { it.file == m.file }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(m.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Muted("${m.file} · ${gib(m.sizeBytes)} · ${m.quantization} · Licence: ${m.license} · pinned SHA-256")
                TextButton(onClick = { uri.openUri(m.url.substringBefore("/resolve/")) }) { Text("Review model and licence") }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = m.file in ui.catalogAccepted, onCheckedChange = { vm.acceptCatalog(m.file, it) }, enabled = !installed)
                    Text("I accept the licence for ${m.name}", style = MaterialTheme.typography.bodySmall)
                }
                Button(onClick = { vm.installCatalog(m.file) }, enabled = !ui.busy && !pending && !installed && m.file in ui.catalogAccepted) {
                    Text(if (installed) "Installed" else "Install ${m.name}")
                }
            }
        }
    }

    SectionTitle("Install from Hugging Face")
    OutlinedTextField(ui.repo, vm::setRepo, label = { Text("Repository id or URL") }, placeholder = { Text("owner/repository") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedButton(onClick = vm::listRepo, enabled = !ui.busy && ui.repo.isNotBlank()) { Text("List GGUF files") }
    ui.listing?.let { l ->
        Muted("${l.repo} · ${l.license} · pinned revision ${l.revision}")
        if (l.files.isEmpty()) Muted("No sized GGUF files found in this repository.")
        l.files.forEach { f ->
            Row(Modifier.fillMaxWidth().clickable { vm.selectHubFile(f.path) }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = ui.selectedFile == f.path, onClick = { vm.selectHubFile(f.path) })
                Text("${f.path} · ${gib(f.sizeBytes)} · ${if (f.sha256 != null) "HF LFS SHA-256" else "unverified source"}", style = MaterialTheme.typography.bodySmall)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = ui.hubAccepted, onCheckedChange = vm::acceptHub, enabled = ui.selectedFile != null)
            Text("I accept ${l.license} for ${ui.selectedFile ?: "the selected model"}", style = MaterialTheme.typography.bodySmall)
        }
        Button(onClick = vm::installHub, enabled = !ui.busy && !pending && ui.selectedFile != null && ui.hubAccepted) { Text("Install selected GGUF") }
    }
}

/** The web StatusBar's keyboard-shortcut help, translated to touch. */
@Composable
fun HelpScreen() {
    ScrollPage {
        SectionTitle("Moving through a game")
        Text("• ◀ and ▶ step exactly one ply. ⏮ and ⏭ jump to the start or end of the line.")
        Text("• Swipe left on the board for the next ply and right for the previous one: one ply per swipe.")
        Text("• Tap any move in the strip under the board to jump to it. Moves with a ⌥ mark have side lines; open Moves to see them all.")
        SectionTitle("Playing moves")
        Text("• Tap a piece, then tap its destination. Promotions ask which piece you want.")
        Text("• Playing a different move from an earlier position starts a side line; nothing is ever deleted unless you choose Delete from here.")
        Text("• The board never flips after a move. Use ⇅ Flip whenever you want the other side at the bottom.")
        SectionTitle("Engine and explanations")
        Text("• The switch in Engine turns analysis on or off. Tap an engine line on Analyze to play its first move; use Step through to preview it.")
        Text("• The round badge on the last-moved piece opens the explanation for that move. The ⓘ button does the same.")
        Text("• Evidence, explanations and FEN & PGN tools open as sheets from the ⋮ menu. In unrevealed guessing or training nothing exposes the answer.")
        SectionTitle("Status")
        Text("• The chip in the top bar shows the engine and narrator state. Tap it for details and a link to Narrator models.")
        SectionTitle("Keyboard (Chromebooks and hardware keyboards)")
        Muted("←/→ one ply · Home/End start/end · F flip · E engine · X explain · T threat · Esc close. Keyboard shortcuts arrive with a later build.")
    }
}

@Preview(showBackground = true, widthDp = 400, heightDp = 1600)
@Composable
private fun SettingsScreenPreview() {
    val vm = remember { SettingsViewModel(FakeAppContainer()) }
    LunaTheme { SettingsScreen(vm, LunaNavigator({ _, _ -> }, {})) }
}

@Preview(showBackground = true, widthDp = 400, heightDp = 1600)
@Composable
private fun NarratorModelsPreview() {
    val vm = remember { ModelsViewModel(FakeAppContainer(features = app.luna.chess.core.AllEnabled)) }
    LunaTheme { NarratorModelsScreen(vm) }
}

@Preview(showBackground = true, widthDp = 400, heightDp = 900)
@Composable
private fun HelpScreenPreview() { LunaTheme { HelpScreen() } }
