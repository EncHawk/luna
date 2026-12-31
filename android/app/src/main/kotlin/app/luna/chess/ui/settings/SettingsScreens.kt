@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.luna.chess.ui.settings

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.luna.chess.core.BoardTheme
import app.luna.chess.core.Coordinates
import app.luna.chess.core.LunaModelState
import app.luna.chess.core.LunaState
import app.luna.chess.core.ModelState
import app.luna.chess.core.OrientationPref
import app.luna.chess.core.PieceSize
import app.luna.chess.core.Settings
import app.luna.chess.core.SoundSet
import app.luna.chess.core.ThemeMode
import app.luna.chess.core.model.Level
import app.luna.chess.Store
import app.luna.chess.di.FakeAppContainer
import app.luna.chess.llm.LunaModelStore
import app.luna.chess.nav.LunaNavigator
import app.luna.chess.ui.board.BoardSound
import app.luna.chess.ui.board.BoardSounds
import app.luna.chess.ui.common.ChoiceChips
import app.luna.chess.ui.common.ErrorText
import app.luna.chess.ui.common.LunaIcons
import app.luna.chess.ui.common.Muted
import app.luna.chess.ui.common.ScrollPage
import app.luna.chess.ui.common.SectionTitle
import app.luna.chess.ui.theme.LunaTheme
import app.luna.chess.ui.theme.boardColors
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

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
private fun SliderRow(label: String, value: Int, range: IntRange, recommended: IntRange? = null, onChange: (Int) -> Unit) {
    Column {
        Text("$label · $value", style = MaterialTheme.typography.bodyMedium)
        Slider(
            value = value.toFloat(), onValueChange = { onChange(it.roundToInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(), steps = range.last - range.first - 1,
        )
        if (recommended != null) RecommendedSpan(recommended, range, value in recommended)
    }
}

/** A bracket under a slider's bar, from the first recommended value to the last, with its label centred below. */
@Composable
private fun RecommendedSpan(span: IntRange, range: IntRange, chosen: Boolean) {
    val color = if (chosen) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
    fun at(value: Int) = (value - range.first).toFloat() / (range.last - range.first)
    Layout(
        content = {
            Canvas(Modifier) {
                val w = 2.dp.toPx(); val y = size.height - w / 2
                drawLine(color, Offset(0f, y), Offset(size.width, y), w)
                drawLine(color, Offset(w / 2, 0f), Offset(w / 2, size.height), w)
                drawLine(color, Offset(size.width - w / 2, 0f), Offset(size.width - w / 2, size.height), w)
            }
            Text("Recommended ${span.first}–${span.last}", style = MaterialTheme.typography.labelSmall, color = color)
        },
        modifier = Modifier.fillMaxWidth(),
    ) { (bracket, label), limits ->
        // The slider's first and last values sit half a thumb inside its edges.
        val inset = SLIDER_INSET.toPx(); val track = limits.maxWidth - 2 * inset
        val from = inset + track * at(span.first); val to = inset + track * at(span.last)
        val line = bracket.measure(Constraints.fixed((to - from).roundToInt(), 6.dp.roundToPx()))
        val text = label.measure(limits.copy(minWidth = 0))
        layout(limits.maxWidth, line.height + 2.dp.roundToPx() + text.height) {
            line.place(from.roundToInt(), 0)
            text.place(((from + to - text.width) / 2).roundToInt().coerceIn(0, limits.maxWidth - text.width), line.height + 2.dp.roundToPx())
        }
    }
}

/** Half of Material's 4 dp slider thumb. */
private val SLIDER_INSET = 2.dp

@Composable
private fun LinkRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title, style = MaterialTheme.typography.titleSmall); Muted(subtitle) }
        Icon(LunaIcons.Next, null, Modifier.size(18.dp))
    }
}

@Composable
fun SettingsScreen(vm: SettingsViewModel, nav: LunaNavigator) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val model by vm.model.collectAsStateWithLifecycle()
    val engine by vm.engine.collectAsStateWithLifecycle()
    ScrollPage {
        Muted("Preferences are saved on this phone and apply immediately.")
        SectionTitle("Analysis and learning")
        Text("How much hints explain", style = MaterialTheme.typography.bodyMedium)
        ChoiceChips(Level.entries, s.defaultLevel, { it.label }, { l -> vm.update { it.copy(defaultLevel = l) } })
        SliderRow("Analysis depth", s.depth, Settings.DEPTH_RANGE, vm.recommendedDepth) { d -> vm.update { it.copy(depth = d) } }
        SliderRow("Candidate lines", s.multiPv, Settings.MULTIPV_RANGE) { d -> vm.update { it.copy(multiPv = d) } }
        SliderRow("Review depth", s.reviewDepth, vm.reviewDepthRange, vm.recommendedDepth) { d -> vm.update { it.copy(reviewDepth = d) } }
        if (vm.cloud) Muted("Your depths and lines are used for your reviews and analysis in the cloud. Deeper takes longer. At depth 18 to 22, positions that were looked at before come back at once.")
        SwitchRow("Quick review (lower depth, one line; cooler and faster)", s.quickReview) { v -> vm.update { it.copy(quickReview = v) } }
        SwitchRow("Show opponent threat arrows by default", s.showThreats) { v -> vm.update { it.copy(showThreats = v) } }
        HorizontalDivider()

        SectionTitle(if (vm.cloud) "Engine on this phone" else "Engine")
        if (vm.cloud) Muted("For play, puzzles, training and openings. Reviews and the Analyze tab use the Stockfish in the cloud, and this one when there is no internet.")
        Muted("${engine.version ?: engine.name} · ${engine.state.name.lowercase()}")
        Text("Hash memory", style = MaterialTheme.typography.bodyMedium)
        ChoiceChips(HASH_CHOICES, s.engineHashMb.takeIf { it in HASH_CHOICES } ?: 32, { "$it MB" }, { mb -> vm.update { it.copy(engineHashMb = mb) } })
        Muted("Takes effect when the app starts again. Stockfish uses one thread, so results stay repeatable and the phone stays cool.")
        HorizontalDivider()

        SectionTitle("Luna")
        if (vm.cloud) Muted("Luna answers from the cloud. Without internet it answers on this phone, if you downloaded its model.")
        LinkRow("Luna model", "${if (vm.cloud) "For Luna offline" else model.info.name} · ${modelSummary(model)}", nav::lunaModel)
        Text("Your rating, so Luna knows who it talks to", style = MaterialTheme.typography.bodyMedium)
        ChoiceChips(Settings.HUMAN_RATINGS, s.humanRating, { it.toString() }, { r -> vm.update { it.copy(humanRating = r) } })
        if (!vm.cloud || model.state == ModelState.READY) {
            Text("Free Luna's memory after", style = MaterialTheme.typography.bodyMedium)
            ChoiceChips(IDLE_CHOICES, s.narratorIdleMinutes.takeIf { it in IDLE_CHOICES } ?: 5, { "$it min" }, { m -> vm.update { it.copy(narratorIdleMinutes = m) } })
        }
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
        BoardThemes(s.board.theme) { t -> vm.updateBoard { it.copy(theme = t) } }
        Text("Piece size", style = MaterialTheme.typography.bodyMedium)
        ChoiceChips(PieceSize.entries, s.board.pieceSize, { it.label }, { p -> vm.updateBoard { it.copy(pieceSize = p) } })
        Text("Coordinates", style = MaterialTheme.typography.bodyMedium)
        ChoiceChips(Coordinates.entries, s.board.coordinates, { it.label }, { c -> vm.updateBoard { it.copy(coordinates = c) } })
        SwitchRow("Show the engine's best-move arrow on Analyze", s.board.bestMoveArrow) { v -> vm.updateBoard { it.copy(bestMoveArrow = v) } }
        SwitchRow("Animate piece moves", s.board.animation) { v -> vm.updateBoard { it.copy(animation = v) } }
        SwitchRow("Move sounds", s.board.sounds) { v -> vm.updateBoard { it.copy(sounds = v) } }
        if (s.board.sounds) {
            val scope = rememberCoroutineScope()
            ChoiceChips(SoundSet.entries, s.board.soundSet, { it.label }, { set -> vm.updateBoard { it.copy(soundSet = set) }; scope.launch { BoardSounds.play(set, BoardSound.MOVE) } })
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(BoardSound.CAPTURE to "Capture", BoardSound.CHECK to "Check", BoardSound.MATE to "Mate").forEach { (sound, label) ->
                    TextButton(onClick = { scope.launch { BoardSounds.play(s.board.soundSet, sound) } }) { Text(label) }
                }
            }
        }
        HorizontalDivider()

        LinkRow("Help & gestures", "Playing moves, and what every control does", nav::help)
        val context = LocalContext.current
        LinkRow("About & licences", "Version, privacy, and the free software inside", nav::about)
        if (Store.play) LinkRow("Share Knightly", "Send a friend the link to Google Play") { context.startActivity(shareLinkIntent()) }
        else if (canShareApp(context)) LinkRow("Share Knightly", "Send the app to a friend with WhatsApp, Telegram or any other app") { context.startActivity(shareAppIntent(context)) }
        TextButton(onClick = vm::resetDefaults) { Text("Restore defaults") }
    }
}

/** Every board colour set as a small checker; tap to use it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BoardThemes(selected: BoardTheme, onSelect: (BoardTheme) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        BoardTheme.entries.forEach { theme ->
            val colors = boardColors(theme)
            Column(Modifier.clickable(onClickLabel = "Use ${theme.label}") { onSelect(theme) }, horizontalAlignment = Alignment.CenterHorizontally) {
                val ring = if (theme == selected) MaterialTheme.colorScheme.primary else Color.Transparent
                Canvas(Modifier.size(56.dp).border(3.dp, ring, RoundedCornerShape(14.dp)).padding(5.dp).clip(RoundedCornerShape(10.dp))) {
                    val sq = size.width / 2
                    drawRect(colors.light)
                    drawRect(colors.dark, Offset(sq, 0f), Size(sq, sq)); drawRect(colors.dark, Offset(0f, sq), Size(sq, sq))
                    drawRect(colors.lastMove, Offset(0f, sq), Size(sq, sq))
                }
                Text(theme.label, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

private fun gb(n: Long) = String.format(Locale.ROOT, "%.2f GB", n / 1e9)

private fun modelSummary(m: LunaModelState): String = when (m.state) {
    ModelState.CHECKING -> "checking what is on this phone"
    ModelState.MISSING -> "not installed · ${gb(m.info.sizeBytes)}"
    ModelState.DOWNLOADING -> "downloading ${(m.fraction * 100).toInt()}%"
    ModelState.WAITING -> "waiting at ${(m.fraction * 100).toInt()}%"
    ModelState.PAUSED -> "paused at ${(m.fraction * 100).toInt()}%"
    ModelState.VERIFYING -> "checking the file"
    ModelState.FAILED -> "the download stopped"
    ModelState.READY -> "installed"
}

private fun eta(seconds: Long): String = when {
    seconds < 90 -> "about a minute left"
    seconds < 5400 -> "about ${(seconds + 30) / 60} min left"
    else -> "about ${"%.1f".format(Locale.ROOT, seconds / 3600.0)} h left"
}

/** Android's switch for this app; some phones only have the list of all apps. */
private fun openFileAccess(context: Context) {
    try {
        context.startActivity(Intent(AndroidSettings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")))
    } catch (_: ActivityNotFoundException) {
        context.startActivity(Intent(AndroidSettings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
    }
}

@Composable
fun LunaModelScreen(vm: LunaModelViewModel) {
    val m by vm.model.collectAsStateWithLifecycle()
    val ui by vm.ui.collectAsStateWithLifecycle()
    val luna by vm.luna.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val browser = LocalUriHandler.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { picked -> picked?.let { vm.importLocal(it.toString()) } }
    var metered by remember { mutableStateOf(false) }
    // The download runs either way; without the permission Android only hides its progress notification.
    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.download(metered) }
    fun download(allowMetered: Boolean) {
        metered = allowMetered
        val ask = Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (ask) notify.launch(Manifest.permission.POST_NOTIFICATIONS) else vm.download(allowMetered)
    }

    // Back from Android's settings, where the file access may have been switched.
    LifecycleResumeEffect(Unit) {
        if (LunaModelStore.fileAccess() != m.shared) vm.fileAccessChanged()
        onPauseOrDispose { }
    }

    ScrollPage {
        Text(m.info.name, style = MaterialTheme.typography.titleLarge)
        Muted("${gb(m.info.sizeBytes)} · ${m.info.quantization} · ${m.info.license}. ${if (vm.cloud) "You only need this file to talk to Luna without internet: online it answers from the cloud, which is faster. The phone needs at least 6 GB of memory." else "Luna runs on this phone; your positions never leave it."}")
        Text(modelSummary(m).replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleMedium)
        if (m.state != ModelState.READY && (m.bytes > 0 || m.busy)) {
            LinearProgressIndicator(progress = { m.fraction }, modifier = Modifier.fillMaxWidth())
            Muted(listOfNotNull("${gb(m.bytes)} of ${gb(m.info.sizeBytes)}", m.bytesPerSecond.takeIf { it > 0 }?.let { "%.1f MB/s".format(Locale.ROOT, it / 1e6) },
                m.etaSeconds?.takeIf { m.state == ModelState.DOWNLOADING }?.let(::eta)).joinToString(" · "))
        }
        m.message?.let { if (m.state == ModelState.FAILED) ErrorText(it) else Muted(it) }

        if (!Store.play && !m.shared && !m.busy) {
            SectionTitle("Keep the model if you delete Knightly")
            Muted("With file access the model is kept in Documents/Luna and stays there when the app is deleted. After installing Knightly again, allow it once more and Luna finds the model without a download.")
            Muted("Android's switch covers all files. Luna uses only that folder.")
            OutlinedButton(onClick = { openFileAccess(context) }) { Text("Allow file access") }
        }

        when (m.state) {
            ModelState.MISSING, ModelState.PAUSED, ModelState.FAILED -> {
                Button(onClick = { download(false) }) { Text(if (m.bytes > 0) "Continue the download" else "Download") }
                Muted("Goes on in the background, also with the app closed, over Wi-Fi. A stopped download continues where it was.")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { vm.confirm(LunaModelUi.Confirm.METERED) }) { Text("Use mobile data") }
                    if (m.bytes > 0) TextButton(onClick = { vm.confirm(LunaModelUi.Confirm.DISCARD) }) { Text("Delete the partial file") }
                }
            }
            ModelState.DOWNLOADING, ModelState.WAITING -> {
                OutlinedButton(onClick = vm::pause) { Text("Pause") }
                if (m.state == ModelState.WAITING && !m.allowMetered) TextButton(onClick = { vm.confirm(LunaModelUi.Confirm.METERED) }) { Text("Use mobile data") }
            }
            ModelState.CHECKING, ModelState.VERIFYING -> Muted("This reads the whole file once.")
            ModelState.READY -> {
                Muted(if (m.shared) "Kept in Documents/Luna. It stays there when you update or delete the app." else "Updating the app keeps the model; deleting the app deletes it.")
                luna.reason?.let { ErrorText(it) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = vm::verify) { Text("Check the file") }
                    if (luna.state == LunaState.READY) OutlinedButton(onClick = vm::sleep) { Text("Free memory") }
                    OutlinedButton(onClick = { vm.confirm(LunaModelUi.Confirm.DELETE) }) { Text("Delete") }
                }
            }
        }
        ui.error?.let { ErrorText(it) }
        ui.message?.let { Muted(it) }

        if (m.state != ModelState.READY) {
            HorizontalDivider()
            SectionTitle("Already have the file?")
            Muted("Pick it here, or copy it over USB to the folder below and tap Look again. Luna checks it and skips the download.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = !m.busy) { Text("Pick a file…") }
                OutlinedButton(onClick = vm::refresh, enabled = !m.busy) { Text("Look again") }
            }
            SelectionContainer { Text("${m.directory}/${m.info.file}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
            TextButton(onClick = { browser.openUri(m.info.url) }) { Text("Open the download link in the browser") }
        }
    }

    ui.confirm?.let { what ->
        val (title, text, action) = when (what) {
            LunaModelUi.Confirm.DELETE -> Triple("Delete Luna's model?", "This frees ${gb(m.info.sizeBytes)}. " + if (vm.cloud) "Luna then needs the internet." else "Luna cannot talk until it is downloaded again.", "Delete")
            LunaModelUi.Confirm.DISCARD -> Triple("Delete the partial file?", "The ${gb(m.bytes)} already downloaded will have to be downloaded again.", "Delete")
            LunaModelUi.Confirm.METERED -> Triple("Use mobile data?", "${gb(m.info.sizeBytes - m.bytes)} are left to download and may count against your plan.", "Use mobile data")
        }
        AlertDialog(
            onDismissRequest = { vm.confirm(null) }, title = { Text(title) }, text = { Text(text) },
            confirmButton = { TextButton(onClick = {
                when (what) {
                    LunaModelUi.Confirm.DELETE -> vm.delete()
                    LunaModelUi.Confirm.DISCARD -> vm.discard()
                    LunaModelUi.Confirm.METERED -> { vm.confirm(null); download(true) }
                }
            }) { Text(action) } },
            dismissButton = { TextButton(onClick = { vm.confirm(null) }) { Text("Cancel") } },
        )
    }
}

/** The web StatusBar's keyboard-shortcut help, translated to touch. */
@Composable
fun HelpScreen() {
    ScrollPage {
        SectionTitle("Moving through a game")
        Text("• The arrows step exactly one ply. The barred arrows jump to the start or end of the line.")
        Text("• Forward at the end of a line plays Stockfish's best move for the side to move: on Analyze, in Review and Openings, and in Train once the answer is shown.")
        Text("• Tap any move in the strip under the board to jump to it. Moves with a ⌥ mark have side lines; open Moves to see them all.")
        SectionTitle("Playing moves")
        Text("• Drag a piece to its square, or tap it and then tap the square. Promotions ask which piece you want.")
        Text("• Playing a different move from an earlier position starts a side line; nothing is ever deleted unless you choose Delete from here.")
        Text("• The board never flips after a move. Use Flip whenever you want the other side at the bottom.")
        Text("• The small pieces next to a player are what that side has more of, and the number is how many points it is ahead: pawn 1, knight and bishop 3, rook 5, queen 9.")
        Text("• Every game from Play is kept in Games, under Local games, also when you leave it unfinished.")
        SectionTitle("Openings")
        Text("• Pick an opening and play its moves on the board. Every move you add is saved, and Luna tells you if it is a book move, off your repertoire or a mistake.")
        Text("• At the end of your chapter, forward shows how Stockfish would go on; those moves are not saved unless you tap Add to chapter.")
        Text("• Weak spots collects the positions where your openings go wrong, in practice and in your own games.")
        SectionTitle("Daily puzzles")
        Text("• Train opens on Daily puzzles. Follow a Lichess or Chess.com name, and about every hour, even when the app is closed, Luna gets its new public games, analyses them and turns the mistakes into puzzles.")
        Text("• Your move on the board is the answer. What you miss comes back soon, what you solve comes back later, and the clock button shows your weakest themes.")
        SectionTitle("Without internet")
        Text("• Stockfish on this phone makes a quick review. Run the full review from the review's Summary while you read; when it is done, Show it switches over at the same move.")
        Text("• Playing, puzzles, training and openings work as usual. Luna answers offline once its model is on this phone (Settings → Luna model); otherwise it needs the internet.")
        SectionTitle("Engine and Luna")
        Text("• The switch in Engine turns analysis on or off. Tap an engine line on Analyze to play its first move; use Step through to preview it.")
        Text("• The round badge with two sparkles on the last-moved piece asks Luna about that move. The moon button opens the chat without a question.")
        Text("• Tap a move Luna names to see it on a small board and step through its line.")
        Text("• Evidence and the FEN & PGN tools open as sheets from the ⋮ menu. In unrevealed guessing or training nothing exposes the answer.")
        SectionTitle("Status")
        Text("• The chip in the top bar shows the state of Stockfish and Luna. Tap it for details.")
    }
}

@Preview(showBackground = true, widthDp = 400, heightDp = 1600)
@Composable
private fun SettingsScreenPreview() {
    val vm = remember { SettingsViewModel(FakeAppContainer()) }
    LunaTheme { SettingsScreen(vm, LunaNavigator({ _, _ -> }, {})) }
}

@Preview(showBackground = true, widthDp = 400, heightDp = 900)
@Composable
private fun LunaModelPreview() {
    val vm = remember { LunaModelViewModel(FakeAppContainer()) }
    LunaTheme { LunaModelScreen(vm) }
}

@Preview(showBackground = true, widthDp = 400, heightDp = 900)
@Composable
private fun HelpScreenPreview() { LunaTheme { HelpScreen() } }
