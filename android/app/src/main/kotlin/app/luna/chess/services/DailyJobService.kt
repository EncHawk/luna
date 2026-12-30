package app.luna.chess.services

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.PowerManager
import app.luna.chess.LunaApplication
import app.luna.chess.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Android's hourly wake-up for [LocalDaily]. It has about ten minutes; what is left waits for the next run or the app. */
class DailyJobService : JobService() {
    private var work: Job? = null
    private val luna get() = application as LunaApplication

    override fun onStartJob(params: JobParameters): Boolean {
        val daily = luna.daily
        work = luna.appScope.launch { jobFinished(params, daily.syncInBackground()) }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        luna.daily.stopBackground()
        return true // run again soon: finished moves and games are kept
    }
}

class AndroidDailyHost(private val context: Context) : DailyHost {
    override fun keepScheduled(on: Boolean) {
        val jobs = context.getSystemService(JobScheduler::class.java)
        val scheduled = jobs.getPendingJob(JOB)
        if (!on) { if (scheduled != null) jobs.cancel(JOB); return }
        // Scheduling again would start its hour over each time the app opens; only a job from an older version is replaced.
        if (scheduled?.intervalMillis == EVERY) return
        jobs.schedule(
            JobInfo.Builder(JOB, ComponentName(context, DailyJobService::class.java))
                .setPeriodic(EVERY, FLEX).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setRequiresBatteryNotLow(true).setPersisted(true)
                .setBackoffCriteria(RETRY, JobInfo.BACKOFF_POLICY_LINEAR).build(),
        )
    }

    /** Only when allowed already and nobody is looking at the app; the lock screen learns no names. */
    override fun puzzlesReady(count: Int) {
        val notifications = context.getSystemService(NotificationManager::class.java)
        if (!notifications.areNotificationsEnabled() || inFront()) return
        // Runs through the day add up until the app is opened, which takes the note away.
        val all = count + (notifications.activeNotifications.firstOrNull { it.id == NOTE }?.notification?.extras?.getInt(COUNT) ?: 0)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "New puzzles", NotificationManager.IMPORTANCE_LOW))
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE) }
        notifications.notify(NOTE, Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.luna_mark)
            .setContentTitle(if (all == 1) "1 new puzzle" else "$all new puzzles").setContentText("From your latest games")
            .addExtras(Bundle().apply { putInt(COUNT, all) }).setContentIntent(open).setAutoCancel(true).build())
    }

    private fun inFront(): Boolean = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState).importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND

    override val tooHot: Boolean get() = context.getSystemService(PowerManager::class.java).currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE

    companion object {
        const val JOB = 42
        const val NOTE = 43
        private const val CHANNEL = "luna-daily"
        private const val COUNT = "luna.count"
        /** A run falls in the last [FLEX] of each period, so two are 45 to 75 minutes apart. */
        private const val EVERY = 60 * 60 * 1000L
        private const val FLEX = 15 * 60 * 1000L
        private const val RETRY = 10 * 60 * 1000L
    }
}
