package com.offerpk.musicdownloader.download

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.offerpk.musicdownloader.MusicApp
import com.offerpk.musicdownloader.data.SettingsStore
import java.util.Calendar
import java.util.concurrent.TimeUnit

/**
 * Wakes the app when a scheduled download may start (v2.74).
 *
 * Held jobs themselves survive process death and reboot through
 * the existing persistence (pending-downloads prefs for songs,
 * with their category; the episode store for podcasts). This
 * worker is only the alarm clock: WorkManager keeps it across
 * reboot, and when it fires the app process exists again, so
 * MusicApp's restore path re-checks every gate and starts what
 * is now allowed. If the process was already alive, the worker
 * pokes the engines directly.
 *
 * Honest limit: Android may refuse a background foreground
 * service start, in which case a woken download still runs in
 * the app process (the same fallback the Wi-Fi gate uses), and
 * if the system defers the work (battery saver, app standby)
 * the job starts at the next wake or when the app is opened —
 * it is never lost.
 */
class DownloadScheduleWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? MusicApp
        // Poke every queue; each re-checks its own gates, so a
        // wake that arrives early (clock change, conditions not
        // really met) simply keeps the job waiting.
        runCatching { app?.onScheduleWake() }
        // Re-arm for the next window if jobs are still held.
        runCatching { DownloadScheduleWork.sync(applicationContext) }
        return Result.success()
    }
}

/** Keeps the one wake-up in step with settings + held jobs. */
object DownloadScheduleWork {

    private const val UNIQUE_WORK = "download-scheduler-wake"

    /**
     * (Re)schedule the wake-up. Called on app start, when the
     * scheduler settings change, and whenever a job is held.
     * Nothing is scheduled while the scheduler is off or no job
     * is waiting, so an unused feature costs no wake-ups.
     */
    fun sync(context: Context) {
        val settings = SettingsStore(context)
        val config = settings.downloadScheduleConfig()
        val workManager = WorkManager.getInstance(context)
        if (!config.enabled || !hasHeldJobs(settings)) {
            workManager.cancelUniqueWork(UNIQUE_WORK)
            return
        }
        val now = Calendar.getInstance()
        val minute = now.get(Calendar.HOUR_OF_DAY) * 60 +
            now.get(Calendar.MINUTE)
        val until = DownloadScheduler.minutesUntilTimeWindow(
            config, minute,
        )
        // Quiet hours cover the whole window: no wake can help.
        // The job stays saved and starts on manual override or
        // when the settings change (sync runs again then).
        val wakeDelay = DownloadScheduler.wakeDelaySeconds(
            until, config.requireWifi, config.requireCharging,
        )
        if (wakeDelay == null) {
            workManager.cancelUniqueWork(UNIQUE_WORK)
            return
        }
        // Fire a few seconds into the first allowed minute, not
        // on its edge, so the gate sees the new minute. When the
        // time rules already allow a start, only the Wi-Fi /
        // charging constraints below are holding the job, and
        // WorkManager itself waits for them.
        val delaySeconds = wakeDelay
        val constraints = Constraints.Builder()
            .apply {
                if (config.requireWifi) {
                    setRequiredNetworkType(NetworkType.UNMETERED)
                }
                if (config.requireCharging) {
                    setRequiresCharging(true)
                }
            }
            .build()
        val request = OneTimeWorkRequestBuilder<DownloadScheduleWorker>()
            .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
            .setConstraints(constraints)
            .build()
        workManager.enqueueUniqueWork(
            UNIQUE_WORK,
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    /**
     * A song job is held when its pending line is saved; a
     * podcast job when an episode waits for the schedule. The
     * episode store is read directly so this also works before
     * the podcast manager has initialised.
     */
    private fun hasHeldJobs(settings: SettingsStore): Boolean {
        if (settings.pendingDownloads.isNotBlank()) return true
        return PodcastDownloadManager.hasScheduleWaitingEpisode()
    }
}
