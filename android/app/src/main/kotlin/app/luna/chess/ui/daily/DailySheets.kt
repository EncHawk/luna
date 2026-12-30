@file:OptIn(ExperimentalMaterial3Api::class)

package app.luna.chess.ui.daily

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.luna.chess.core.DailyPhase
import app.luna.chess.core.FollowedPlayer
import app.luna.chess.core.GameSite
import app.luna.chess.core.ThemeMemory
import app.luna.chess.ui.common.ChoiceChips
import app.luna.chess.ui.common.ErrorText
import app.luna.chess.ui.common.Muted
import app.luna.chess.ui.common.SectionTitle
import app.luna.chess.ui.luna.LunaSheet

/** Site, name and Follow; used by the first card and by the players sheet. */
@Composable
internal fun FollowForm(s: DailyUi, vm: DailyViewModel) {
    val focus = LocalFocusManager.current
    val busy = s.checking != null
    fun submit() { focus.clearFocus(); vm.follow() }
    ChoiceChips(GameSite.entries, s.site, { it.label }, vm::setSite, enabled = !busy)
    OutlinedTextField(
        s.username, vm::setUsername, label = { Text("${s.site.label} username") }, singleLine = true, enabled = !busy, isError = s.followError != null, modifier = Modifier.fillMaxWidth(),
        supportingText = s.followError?.let { { ErrorText(it) } },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { submit() }),
    )
    Button(onClick = ::submit, enabled = !busy && s.username.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text(if (busy) "Checking the name…" else "Follow") }
}

@Composable
internal fun PlayersSheet(s: DailyUi, vm: DailyViewModel) {
    var removing by remember { mutableStateOf<FollowedPlayer?>(null) }
    val d = s.daily
    // Not LunaSheet: this one has a field, and needs its full height and the room above the keyboard.
    ModalBottomSheet(onDismissRequest = { vm.open(null) }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Players", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            d.players.forEach { p ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.username, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Muted("${p.site.label} · ${DailyText.fetched(p.lastSyncMillis, System.currentTimeMillis())}")
                        p.error?.let { ErrorText(it) }
                    }
                    IconButton(onClick = { removing = p }) { Icon(Icons.Filled.Delete, "Stop following ${p.username}") }
                }
            }
            if (d.players.isNotEmpty()) {
                val busy = d.phase != DailyPhase.IDLE
                OutlinedButton(onClick = vm::sync, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(if (busy) DailyText.sync(d, System.currentTimeMillis()) else "Get new games now") }
                BackgroundNote()
                HorizontalDivider()
            }
            SectionTitle("Follow a player")
            FollowForm(s, vm)
        }
    }
    removing?.let { p ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Stop following ${p.username}?") },
            text = { Text("Luna gets no more games from ${p.site.label} for this player. The games and puzzles already made stay.") },
            confirmButton = { TextButton(onClick = { vm.unfollow(p); removing = null }) { Text("Stop following") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
}

/** Shown until Android lets Luna work in the background without delays. */
@SuppressLint("BatteryLife") // Checking for games all day is what the player asked for, and the APK is not on Google Play.
@Composable
private fun BackgroundNote() {
    val context = LocalContext.current
    fun free() = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
    var allowed by remember { mutableStateOf(free()) }
    LifecycleResumeEffect(Unit) { allowed = free(); onPauseOrDispose { } } // back from Android's question
    if (allowed) { Muted("Luna looks for new games about every hour, even when the app is closed."); return }
    Muted("Luna looks for new games about every hour. To save battery, Android may delay that while the app is closed.")
    OutlinedButton(
        onClick = {
            val ask = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.fromParts("package", context.packageName, null))
            // Some phones have only the list of all apps.
            try { context.startActivity(ask) } catch (_: ActivityNotFoundException) {
                runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            }
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Allow all day in the background") }
}

@Composable
internal fun MemorySheet(s: DailyUi, vm: DailyViewModel) = LunaSheet("What Luna remembers", onDismiss = { vm.open(null) }) { MemoryList(s.memory) }

/** Themes, weakest first, as the service sorts them. */
@Composable
internal fun MemoryList(memory: List<ThemeMemory>) {
    if (memory.isEmpty()) { Muted("Nothing yet. Luna learns your weak themes from the mistakes in your games and from your answers."); return }
    Muted("Weakest theme first.")
    memory.forEach { m ->
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(m.tag.label.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            if (m.attempts > 0) LinearProgressIndicator(progress = { m.correct.toFloat() / m.attempts }, modifier = Modifier.fillMaxWidth(), drawStopIndicator = {})
            Muted(DailyText.answers(m))
            Muted(DailyText.mistakes(m))
        }
    }
}
