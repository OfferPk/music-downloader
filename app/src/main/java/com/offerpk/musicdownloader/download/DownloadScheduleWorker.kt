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
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.content.Intent
import android.content.IntentFilter
import java.util.Calendar
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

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
        // Cancellation rethrows (v4.41): a stopped
        // worker must not report success or re-arm
        // itself; ordinary failures stay swallowed so
        // one bad poke never sinks the wake.
        try {
            app?.onScheduleWake()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Next wake / app open re-checks every gate.
        }
        // Re-arm for the next window if jobs are still held.
        try {
            DownloadScheduleWork.sync(applicationContext)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Settings change / app open re-arms.
        }
        return Result.success()
    }
}

/**
 * Keeps the gate wake-ups in step with settings + held
 * jobs (v2.74 scheduler; v4.45 Wi-Fi + budget wakes).
 *
 * Three independent one-time wakes share the worker:
 * - scheduler window (only while the scheduler is on),
 * - UNMETERED Wi-Fi wake for a WIFI-stamp held/waiting
 *   song/Facebook/TikTok job, a WAITING_WIFI podcast
 *   episode (v4.51), or a Wi-Fi/both/legacy
 *   gate-parked updater transfer, scheduler on or
 *   off — process death used to strand all three until
 *   the app was opened by hand. A proven budget-only
 *   updater park never arms it (v4.50): on validated
 *   Wi-Fi its 60-second backstop looped into a
 *   still-PAUSE budget; a WAITING_WIFI episode on
 *   validated Wi-Fi with the budget still paused is
 *   suppressed the same way and arms the boundary
 *   wake below instead (v4.51),
 * - budget-boundary wake (next releasing midnight /
 *   month-start + 5s) for a BUDGET-stamp held/waiting
 *   or podcast job, or a budget/both/legacy
 *   gate-parked updater transfer (v4.50), scheduler
 *   on or off.
 * A live Download Now Anyway grant exempts its job from
 * every wake. The wake only pokes: each engine re-checks
 * every gate, so captive Wi-Fi or a still-full budget
 * simply stays held and re-arms bounded (GateWakePolicy),
 * never loops and never spends metered data.
 */
object DownloadScheduleWork {

    private const val UNIQUE_WORK = "download-scheduler-wake"
    private const val WIFI_WORK = "download-wifi-wake"
    private const val BUDGET_WORK = "download-budget-wake"

    /**
     * (Re)schedule every wake-up. Called on app start,
     * when gate settings change, whenever a job is held
     * or released, and by the worker itself after a wake
     * (re-arm). A wake with nothing waiting is cancelled,
     * so an unused gate costs no wake-ups.
     */
    fun sync(context: Context) {
        val settings = SettingsStore(context)
        val workManager = WorkManager.getInstance(context)
        val nowMs = System.currentTimeMillis()
        val savedJobs = DownloadQueueUx.decodePending(
            settings.pendingDownloads,
        ) + DownloadQueueUx.decodePending(
            settings.heldDownloads,
        )
        // One budget evaluation for both gate wakes
        // (v4.50): the Wi-Fi wake needs to know whether
        // a budget park still pauses, the boundary
        // wake which budgets are full.
        val budgetStatus = budgetStatus(context, settings)
        syncScheduleWake(context, settings, workManager)
        syncWifiWake(
            context, settings, workManager, savedJobs, nowMs,
            budgetPausedNow = budgetStatus.decision ==
                BudgetDecision.PAUSE,
        )
        syncBudgetWake(
            settings, workManager, savedJobs, nowMs,
            budgetStatus,
        )
    }

    /** Live budget standing, exactly as the engines see it. */
    private fun budgetStatus(
        context: Context,
        settings: SettingsStore,
    ): BudgetStatus {
        // v4.51 Core 3: buffered measured bytes count
        // here too, so wake arming matches the gate.
        val usage = settings.dataUsageLedgerWithPending()
        return DownloadDataSaver.evaluateBudget(
            metered = isMetered(context),
            wifiUnlimited = settings.wifiUnlimitedDataSaver,
            dailyUsedBytes = usage.dayBytes,
            monthlyUsedBytes = usage.monthBytes,
            dailyBudgetMb = settings.mobileDailyBudgetMb,
            monthlyBudgetMb = settings.mobileMonthlyBudgetMb,
            action = DownloadDataSaver.parseBudgetAction(
                settings.budgetAction,
            ),
        )
    }

    /** Scheduler-window wake (v2.74), unchanged rules. */
    private fun syncScheduleWake(
        context: Context,
        settings: SettingsStore,
        workManager: WorkManager,
    ) {
        val config = settings.downloadScheduleConfig()
        if (!config.enabled || !hasHeldJobs(settings, config)) {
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
            wifiPresent = hasUnmeteredInternet(context),
            chargingPresent = isCharging(context),
            secondOfMinute = now.get(Calendar.SECOND),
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
            .setInitialDelay(wakeDelay, TimeUnit.SECONDS)
            .setConstraints(constraints)
            .build()
        workManager.enqueueUniqueWork(
            UNIQUE_WORK,
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    /**
     * Wi-Fi wake (v4.45 Core 1): UNMETERED one-time work
     * while a WIFI-stamp job waits or the updater is
     * gate-parked for Wi-Fi (v4.50: a proven budget-only
     * park does not arm it — its release is the budget
     * boundary, and the 60-second validated backstop
     * must not loop into a still-PAUSE budget) — also
     * when the Wi-Fi gate blocks a held job saved under
     * another stamp. No arm after an updater Later
     * dismiss or Cancel: the park flag and reason are
     * cleared there, so the updater term is false.
     * Captive Wi-Fi re-arms bounded, no loop.
     */
    private fun syncWifiWake(
        context: Context,
        settings: SettingsStore,
        workManager: WorkManager,
        savedJobs: List<DownloadQueueUx.PendingJob>,
        nowMs: Long,
        budgetPausedNow: Boolean,
    ) {
        val wifiBlockedNow = settings.wifiOnlyDownloads &&
            isMetered(context)
        val needed = GateWakePolicy.needsWifiWake(
            savedJobs, nowMs,
        ) || (wifiBlockedNow &&
            GateWakePolicy.anyUngrantedHeldJob(
                savedJobs, nowMs,
            )) || GateWakePolicy.podcastWifiWakeNeeded(
            // v4.51 Core 1: a WAITING_WIFI episode wakes
            // on Wi-Fi after process death, gates
            // re-checked by the podcast queue on the
            // poke. On validated Wi-Fi with the budget
            // still paused the policy suppresses this
            // wake (no 60-second loop); the boundary
            // wake below carries that episode.
            statuses = PodcastDownloadManager
                .episodeStatuses(),
            budgetPausedNow = budgetPausedNow,
            meteredNow = isMetered(context),
        ) || GateWakePolicy.updaterWifiWakeNeeded(
            gateParked = settings.updateGateParked,
            hasPendingRecord =
                settings.updateDownloadId != -1L &&
                    settings.updateDownloadId != 0L,
            reason = settings.updateGateParkReason,
            wifiBlockedNow = wifiBlockedNow,
            budgetPausedNow = budgetPausedNow,
        )
        if (!needed) {
            workManager.cancelUniqueWork(WIFI_WORK)
            return
        }
        val caps = activeCaps(context)
        val unmeteredPresent = caps != null &&
            caps.hasCapability(
                NetworkCapabilities.NET_CAPABILITY_INTERNET,
            ) && caps.hasCapability(
                NetworkCapabilities.NET_CAPABILITY_NOT_METERED,
            )
        val validated = caps?.hasCapability(
            NetworkCapabilities.NET_CAPABILITY_VALIDATED,
        ) == true
        val delaySeconds = GateWakePolicy.wifiWakeDelaySeconds(
            unmeteredPresent = unmeteredPresent,
            validated = validated,
        )
        val request = OneTimeWorkRequestBuilder<DownloadScheduleWorker>()
            .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(
                        NetworkType.UNMETERED,
                    )
                    .build(),
            )
            .build()
        workManager.enqueueUniqueWork(
            WIFI_WORK,
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    /**
     * Budget-boundary wake (v4.45 Core 2): fires 5s
     * after the boundary that actually releases the
     * pause (daily midnight, or month-start when the
     * monthly budget is full). Still PAUSE at the wake
     * re-arms for the next correct boundary from the
     * then-current full flags — never a daily loop
     * against a monthly pause. v4.50: a budget/both/
     * legacy gate-parked updater transfer arms it too
     * (it used to arm only the Wi-Fi wake, so a
     * budget-parked update waited for a manual open);
     * Later/Cancel clear the park + reason and disarm
     * both wakes.
     */
    private fun syncBudgetWake(
        settings: SettingsStore,
        workManager: WorkManager,
        savedJobs: List<DownloadQueueUx.PendingJob>,
        nowMs: Long,
        status: BudgetStatus,
    ) {
        val (dailyFull, monthlyFull) =
            GateWakePolicy.fullBudgets(status)
        val needed = (dailyFull || monthlyFull) &&
            (GateWakePolicy.needsBudgetWake(
                savedJobs, nowMs,
            ) || PodcastDownloadManager
                .hasBudgetWaitingEpisode() ||
                // v4.51: a WAITING_WIFI episode whose
                // budget is full (Wi-Fi already here,
                // Wi-Fi-unlimited off) releases at the
                // boundary, not on a Wi-Fi wake loop.
                PodcastDownloadManager
                    .hasWifiWaitingEpisode() ||
                GateWakePolicy.anyUngrantedHeldJob(
                    savedJobs, nowMs,
                ) || GateWakePolicy
                .updaterBudgetWakeNeeded(
                    gateParked = settings.updateGateParked,
                    hasPendingRecord =
                        settings.updateDownloadId != -1L &&
                            settings.updateDownloadId != 0L,
                    reason = settings.updateGateParkReason,
                ))
        val delayMs = if (needed) {
            GateWakePolicy.budgetBoundaryDelayMs(
                nowMs = nowMs,
                timeZone = java.util.TimeZone.getDefault(),
                dailyFull = dailyFull,
                monthlyFull = monthlyFull,
            )
        } else {
            null
        }
        if (delayMs == null) {
            workManager.cancelUniqueWork(BUDGET_WORK)
            return
        }
        val request = OneTimeWorkRequestBuilder<DownloadScheduleWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .build()
        workManager.enqueueUniqueWork(
            BUDGET_WORK,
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
    private fun hasHeldJobs(
        settings: SettingsStore,
        config: ScheduleConfig,
    ): Boolean {
        // v4.18: overflow schedule-held links live in
        // heldDownloads, not pendingDownloads; missing them
        // cancelled the wake and stranded the download.
        // v4.42: only a job actually stamped SCHEDULE
        // counts — any non-blank mirror (Wi-Fi/budget
        // held, active, queued) used to keep the wake
        // loop firing for a window not holding it.
        val songHeld = DownloadQueueUx.hasScheduleHeldJob(
            settings.pendingDownloads,
            settings.heldDownloads,
        )
        return DownloadScheduler.heldInScope(
            config, songHeld,
            PodcastDownloadManager.hasScheduleWaitingEpisode(),
        )
    }

    private fun activeCaps(
        context: Context,
    ): NetworkCapabilities? = try {
        val manager = context.getSystemService(
            ConnectivityManager::class.java,
        )
        manager?.activeNetwork?.let {
            manager.getNetworkCapabilities(it)
        }
    } catch (_: Exception) {
        null
    }

    private fun hasUnmeteredInternet(context: Context): Boolean {
        val caps = activeCaps(context)
        return caps != null && caps.hasCapability(
            NetworkCapabilities.NET_CAPABILITY_INTERNET,
        ) && caps.hasCapability(
            NetworkCapabilities.NET_CAPABILITY_NOT_METERED,
        ) && caps.hasCapability(
            NetworkCapabilities.NET_CAPABILITY_VALIDATED,
        )
    }

    /**
     * Metered truth, fail-closed exactly like the
     * engines: unknown, offline or captive-portal state
     * counts as metered, so no wake decision ever
     * treats it as free Wi-Fi.
     */
    private fun isMetered(context: Context): Boolean = try {
        val manager = context.getSystemService(
            ConnectivityManager::class.java,
        )
        val caps = activeCaps(context)
        val validated = caps?.hasCapability(
            NetworkCapabilities.NET_CAPABILITY_INTERNET,
        ) == true && caps.hasCapability(
            NetworkCapabilities.NET_CAPABILITY_VALIDATED,
        )
        WifiOnlyGate.meteredOrUnknown(
            validated,
            manager?.isActiveNetworkMetered ?: true,
        )
    } catch (_: Exception) {
        true
    }

    private fun isCharging(context: Context): Boolean = try {
        val intent = context.registerReceiver(
            null, IntentFilter(Intent.ACTION_BATTERY_CHANGED),
        )
        val status = intent?.getIntExtra(
            BatteryManager.EXTRA_STATUS, -1,
        ) ?: -1
        status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
    } catch (_: Exception) { false }
}
