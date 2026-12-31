package app.luna.chess.ui.daily

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.luna.chess.Store
import app.luna.chess.services.AndroidDailyHost
import app.luna.chess.ui.common.Muted
import java.io.File

/** Android's permission to work in the background without delays, which the hourly look for new games needs. */
internal object BackgroundWork {
    fun allowed(context: Context): Boolean = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

    /** Opens Android's own question. */
    @SuppressLint("BatteryLife") // Checking for games all day is what the player asked for. Google Play does not allow the question for that, so its build never gets here.
    fun ask(context: Context) {
        val question = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.fromParts("package", context.packageName, null))
        // Some phones have only the list of all apps.
        try { context.startActivity(question) } catch (_: ActivityNotFoundException) {
            runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
    }

    /** Not backed up: the permission does not move to a new phone either, so there the question comes again. */
    private fun mark(context: Context) = File(context.noBackupFilesDir, "background-asked")
    fun shouldAsk(context: Context): Boolean = (canAsk(context) || !Reminders.allowed(context)) && !mark(context).exists()
    /** There is something to ask: not on Google Play, and not when Android already agreed. */
    fun canAsk(context: Context): Boolean = !Store.play && !allowed(context)
    fun answered(context: Context) { runCatching { mark(context).createNewFile() } }
}

/** The notification that new puzzles are ready. */
internal object Reminders {
    private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)
    fun allowed(context: Context): Boolean = manager(context).areNotificationsEnabled()
    fun clear(context: Context) = manager(context).cancel(AndroidDailyHost.NOTE)

    /** Android shows its own question only twice, so later this is the way that always works. */
    fun openSettings(context: Context) {
        runCatching { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) }
    }
}

/** Android's questions one after the other, each only when it is still open: notifications, then the background. Then [done]. */
@Composable
internal fun rememberAskAndroid(done: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val latest by rememberUpdatedState(done)
    fun background() { if (BackgroundWork.canAsk(context)) BackgroundWork.ask(context); latest() }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { background() }
    return {
        if (Build.VERSION.SDK_INT >= 33 && !Reminders.allowed(context)) notifications.launch(Manifest.permission.POST_NOTIFICATIONS) else background()
    }
}

/** Asked once, when the app opens for somebody who does not see the welcome cards, which ask it too; later the Players sheet has the same button. */
@Composable
fun BackgroundQuestion() {
    val context = LocalContext.current
    var open by remember { mutableStateOf(BackgroundWork.shouldAsk(context)) }
    val ask = rememberAskAndroid {} // before the return: the answer comes when the dialog is gone
    if (!open) return
    fun close() { BackgroundWork.answered(context); open = false }
    AlertDialog(
        onDismissRequest = ::close,
        title = { Text(if (Store.play) "Hear about new puzzles?" else "Let Knightly work in the background?") },
        text = { Text("Follow your Lichess or Chess.com name, and Luna gets your new games all day and turns your mistakes into puzzles, even when the app is closed. A notification reminds you to solve them. Android asks you to confirm.") },
        confirmButton = { TextButton(onClick = { close(); ask() }) { Text("Allow") } },
        dismissButton = { TextButton(onClick = ::close) { Text("Not now") } },
    )
}

/** Shown with the followed players; the button stays until Android lets Luna work without delays. */
@Composable
internal fun BackgroundNote() {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(BackgroundWork.allowed(context)) }
    var reminds by remember { mutableStateOf(Reminders.allowed(context)) }
    LifecycleResumeEffect(Unit) { allowed = BackgroundWork.allowed(context); reminds = Reminders.allowed(context); onPauseOrDispose { } } // back from Android's question
    if (!reminds) {
        Muted("Notifications are off, so nothing reminds you of new puzzles.")
        OutlinedButton(onClick = { Reminders.openSettings(context) }, modifier = Modifier.fillMaxWidth()) { Text("Turn on notifications") }
    }
    if (Store.play && !allowed) { Muted("Luna looks for new games about every hour. While the app is closed, Android may delay that to save battery."); return }
    if (allowed) { Muted("Luna looks for new games about every hour, even when the app is closed."); return }
    Muted("Luna looks for new games about every hour. To save battery, Android may delay that while the app is closed.")
    OutlinedButton(onClick = { BackgroundWork.ask(context) }, modifier = Modifier.fillMaxWidth()) { Text("Allow all day in the background") }
}
