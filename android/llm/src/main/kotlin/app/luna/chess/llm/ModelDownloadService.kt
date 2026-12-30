package app.luna.chess.llm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import app.luna.chess.core.LunaModelState
import app.luna.chess.core.ModelState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Keeps the model download running, with a progress notification, while the app is in the background. */
class ModelDownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var running: Job? = null
    private val store get() = (application as ModelStoreOwner).lunaModelStore
    private val notifications get() = getSystemService(NotificationManager::class.java)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "Luna model download", NotificationManager.IMPORTANCE_LOW))
        try {
            startForeground(ID, notification(store.model.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (_: RuntimeException) {
            // Android may refuse after a restart in the background; the app goes on with the download when it is opened.
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == PAUSE) {
            scope.launch { store.pause(); finish() }
            return START_NOT_STICKY
        }
        if (running?.isActive != true) running = scope.launch {
            val wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "luna:model-download")
            wake.acquire(6 * 60 * 60 * 1000L)
            val progress = launch { store.model.collect { notifications.notify(ID, notification(it)); delay(1_000) } }
            try {
                store.runDownload()
            } finally {
                progress.cancel()
                if (wake.isHeld) wake.release()
            }
            finish()
        }
        return START_STICKY
    }

    /** Leaves a last notification when the model is ready or the download failed. */
    private fun finish() {
        val state = store.model.value
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (state.state == ModelState.READY || state.state == ModelState.FAILED) notifications.notify(ID + 1, notification(state))
        stopSelf()
    }

    /** Android limits this kind of work to a few hours a day. What arrived is kept; opening the app continues. */
    override fun onTimeout(startId: Int, fgsType: Int) { stopSelf() }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private fun notification(m: LunaModelState): Notification {
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let { PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE) }
        val gb = { bytes: Long -> "%.1f".format(bytes / 1e9) }
        val (title, text) = when (m.state) {
            ModelState.READY -> "Luna is ready" to "The model is on this phone. Ask about any position."
            ModelState.FAILED -> "Luna's download stopped" to (m.message ?: "Open the app to continue.")
            ModelState.CHECKING, ModelState.VERIFYING -> "Checking Luna's model" to "Making sure the file is complete"
            ModelState.WAITING -> "Luna's download is waiting" to (m.message ?: "Waiting for a connection")
            else -> "Downloading Luna" to "${gb(m.bytes)} of ${gb(m.info.sizeBytes)} GB"
        }
        val busy = m.busy || m.state == ModelState.PAUSED || m.state == ModelState.MISSING
        return Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle(title).setContentText(text)
            .setContentIntent(open).setOnlyAlertOnce(true).setOngoing(busy).setAutoCancel(!busy)
            .apply {
                if (busy) {
                    setProgress(1000, (m.fraction * 1000).toInt(), m.state == ModelState.CHECKING)
                    val pause = PendingIntent.getService(this@ModelDownloadService, 1, Intent(this@ModelDownloadService, ModelDownloadService::class.java).setAction(PAUSE), PendingIntent.FLAG_IMMUTABLE)
                    addAction(Notification.Action.Builder(null, "Pause", pause).build())
                }
            }.build()
    }

    companion object {
        private const val CHANNEL = "luna-model"
        private const val ID = 41
        private const val PAUSE = "app.luna.chess.PAUSE_DOWNLOAD"

        fun start(context: Context) { context.startForegroundService(Intent(context, ModelDownloadService::class.java)) }
    }
}
