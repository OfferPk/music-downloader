package com.offerpk.musicdownloader.update

import android.app.Application
import android.app.PendingIntent
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.offerpk.musicdownloader.LocalizedMessage
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.download.ChargingPolicy
import com.offerpk.musicdownloader.download.DownloadScheduleWork
import com.offerpk.musicdownloader.download.DownloadService
import com.offerpk.musicdownloader.download.GateWakePolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Where the update flow is. The dialog reads this. */
sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(
        val release: LatestRelease,
        /** Size/data/space warning shown before download
         *  (v3.22); defaults to size-only when live values
         *  were not measured. */
        val warning: UpdateLogic.UpdateSizeWarning =
            UpdateLogic.sizeWarning(
                release.apkSizeBytes, 0L, Long.MAX_VALUE,
                metered = false, wifiOnlyDownloads = false,
            ),
    ) : UpdateState

    /**
     * [percent] is null while the total size is still unknown (the
     * dialog shows an indeterminate bar then, never a stuck 0%).
     * [pausedMessage] explains a DownloadManager pause (waiting for
     * internet/Wi-Fi/retry) instead of a frozen percentage.
     */
    data class Downloading(
        val percent: Int?,
        val doneBytes: Long = 0L,
        val totalBytes: Long = -1L,
        val pausedMessage: String? = null,
        val versionName: String = "",
    ) : UpdateState

    data class ReadyToInstall(val file: File, val versionName: String = "") : UpdateState
    data class NeedsPermission(val file: File, val versionName: String = "") : UpdateState

    /**
     * Handed to Android's installer (v3.49): waiting for the
     * confirmation tap and then the session result. The old
     * flow had no such state — it stayed ReadyToInstall
     * forever, so a refused install looked exactly like a
     * ready one and the version silently never changed.
     */
    data class Installing(val file: File, val versionName: String = "") : UpdateState

    /** [canRetry] shows a Retry button (re-download or re-check). */
    data class Failed(val message: String, val canRetry: Boolean = false) : UpdateState
}

/**
 * What the manual button on the failed dialog will
 * really do (v4.36 truth): the one label "Install
 * from the downloaded file" used to cover three
 * different actions. The enum names the exact one
 * so the label can match it, and a manual action
 * that duplicates Retry is hidden instead of
 * offering the same tap twice.
 */
enum class UpdateManualAction {
    /** Kept verified APK handed to Android again. */
    INSTALL_KEPT_FILE,

    /** No kept file: browser opens the download link. */
    OPEN_DOWNLOAD_LINK,

    /** Nothing trusted: the check runs again. */
    RECHECK,
}

/** Last update check, for the Settings subline. */
enum class UpdateCheckResult {
    UP_TO_DATE,
    UPDATE_AVAILABLE,
    UNREACHABLE_OFFLINE,
    UNREACHABLE_SERVER,
}

/**
 * Settings subline truth (v4.36): when the last
 * check ran and how it ended. [versionName] is the
 * scrubbed available version only — never a file
 * path, URL or raw message.
 */
data class UpdateLastCheck(
    val checkedAtMs: Long = 0L,
    val result: UpdateCheckResult? = null,
    val versionName: String = "",
)

/**
 * A live Later snooze for the Settings row
 * (v4.53 Core 2): which version Chief put off and
 * when automatic starts may resume. Null when no
 * snooze binds — the row then says nothing extra,
 * exactly as before.
 */
data class UpdateLaterSnooze(
    val versionCode: Long,
    val versionName: String,
    val untilMs: Long,
)

object UpdateTruthPolicy {

    /** Mirrors manualInstall()'s own branching. */
    fun manualAction(
        keptFileExists: Boolean,
        hasTrustedRelease: Boolean,
    ): UpdateManualAction = when {
        keptFileExists ->
            UpdateManualAction.INSTALL_KEPT_FILE
        hasTrustedRelease ->
            UpdateManualAction.OPEN_DOWNLOAD_LINK
        else -> UpdateManualAction.RECHECK
    }

    /**
     * True when Retry already does exactly this:
     * kept-file install duplicates retry's
     * INSTALL_KEPT, recheck duplicates retry's
     * CHECK. Opening the browser link is a genuinely
     * different route from retry's in-app download,
     * so that one stays visible.
     */
    fun manualDuplicatesRetry(
        action: UpdateManualAction,
        retryAction: UpdateDownloadPolicy.RetryAction,
    ): Boolean = when (action) {
        UpdateManualAction.INSTALL_KEPT_FILE ->
            retryAction ==
                UpdateDownloadPolicy.RetryAction.INSTALL_KEPT
        UpdateManualAction.RECHECK ->
            retryAction ==
                UpdateDownloadPolicy.RetryAction.CHECK
        UpdateManualAction.OPEN_DOWNLOAD_LINK -> false
    }

    /** Show the manual button only when it adds a route. */
    fun showManualButton(
        keptFileExists: Boolean,
        hasTrustedRelease: Boolean,
    ): Boolean = !manualDuplicatesRetry(
        manualAction(keptFileExists, hasTrustedRelease),
        UpdateDownloadPolicy.retryAction(
            keptInstallFileExists = keptFileExists,
            hasTrustedRelease = hasTrustedRelease,
        ),
    )

    /**
     * Scrubbed version for display: version-shaped
     * characters only, capped. A path, URL or raw
     * message can never survive this into the
     * Settings subline.
     */
    fun scrubVersion(raw: String): String =
        raw.filter {
            it.isLetterOrDigit() || it == '.' ||
                it == '-' || it == '_'
        }.take(24)
}

/**
 * Updater transfer speed cap (v4.48 Enh 5): the APK
 * transfer used to ignore the data-saver speed cap
 * entirely — songs obeyed the global limit while a
 * ~48 MB update ran unthrottled beside them, manual
 * taps included, so the cap's promise was false
 * exactly on the biggest transfer. The transfer now
 * paces itself to the same effective per-download
 * cap the songs get (global share counting this
 * transfer, per-download cap, Wi-Fi-unlimited rule),
 * recomputed as gates recheck. Pure pacing math:
 * [delayMs] is how long to wait after writing
 * [doneBytes] so the average rate since the baseline
 * never exceeds the cap; a cap change re-baselines
 * instead of bursting or stalling to catch up. The
 * slowest cap (16 KB/s) still clears the slow-drip
 * floor (128 KB per 60 s window), so throttling
 * never aborts its own transfer.
 */
class UpdateTransferThrottle(
    capKbPerSec: Int,
    startMs: Long,
    startBytes: Long,
) {
    var capKbPerSec: Int = capKbPerSec.coerceAtLeast(0)
        private set
    private var baselineMs: Long = startMs
    private var baselineBytes: Long = startBytes

    /** Adopt a recomputed cap from this point on. */
    fun rebase(capKbPerSec: Int, nowMs: Long, doneBytes: Long) {
        this.capKbPerSec = capKbPerSec.coerceAtLeast(0)
        baselineMs = nowMs
        baselineBytes = doneBytes
    }

    /**
     * Wait needed at [nowMs] after [doneBytes] total
     * written, 0 when unlimited, already slow enough,
     * or the clock moved backwards (never punish a
     * wrong clock with a stall).
     */
    fun delayMs(nowMs: Long, doneBytes: Long): Long {
        val capBytesPerSec = capKbPerSec.toLong() * 1024L
        if (capBytesPerSec <= 0L) return 0L
        val movedBytes = doneBytes - baselineBytes
        if (movedBytes <= 0L) return 0L
        val elapsedMs = nowMs - baselineMs
        if (elapsedMs < 0L) return 0L
        // Saturating: extreme byte counts must not
        // wrap into a negative (no-wait) answer.
        val expectedMs = if (
            movedBytes > Long.MAX_VALUE / 1000L
        ) {
            Long.MAX_VALUE
        } else {
            movedBytes * 1000L / capBytesPerSec
        }
        return (expectedMs - elapsedMs).coerceAtLeast(0L)
    }
}

/**
 * What the updater foreground lane shows (v4.38):
 * one transfer's identity + progress, published by
 * [UpdateViewModel] and read by DownloadService,
 * which already keeps song/podcast downloads alive.
 * The transfer itself, its .part resume, verification
 * and install routes are untouched — the lane only
 * keeps the process foreground and tells the truth
 * in the notification, with a generation-safe cancel.
 */
data class UpdaterLaneStatus(
    /** Transfer generation; a stale cancel never applies. */
    val generation: Int,
    val versionName: String,
    /** Null = total unknown yet; never a fake 0%. */
    val percent: Int?,
    val doneBytes: Long = 0L,
    val totalBytes: Long = -1L,
    /** Gate/retry pause wording, when paused. */
    val pausedMessage: String? = null,
)

/** Pure updater-lane decisions (v4.38). */
object UpdaterLanePolicy {

    /** Lane status for a UI state, null when not transferring. */
    fun statusFor(
        state: UpdateState,
        generation: Int,
    ): UpdaterLaneStatus? =
        (state as? UpdateState.Downloading)?.let {
            UpdaterLaneStatus(
                generation = generation,
                versionName = it.versionName,
                percent = it.percent,
                doneBytes = it.doneBytes,
                totalBytes = it.totalBytes,
                pausedMessage = it.pausedMessage,
            )
        }

    enum class StartDecision {
        /** App foreground: bring the lane up, transfer. */
        START_LANE_AND_TRANSFER,

        /**
         * App background: never start a foreground
         * service from here and never transfer
         * unprotected — park the .part exactly as it
         * is and resume when the app returns.
         */
        PARK_UNTIL_FOREGROUND,
    }

    fun startDecision(
        appForeground: Boolean,
    ): StartDecision =
        if (appForeground) {
            StartDecision.START_LANE_AND_TRANSFER
        } else {
            StartDecision.PARK_UNTIL_FOREGROUND
        }

    enum class ParkAction {
        /**
         * The user just tapped Download and Android
         * refused the lane: say so plainly with Retry;
         * kept .part bytes stay for the retry.
         */
        FAIL_WITH_RETRY,

        /**
         * An automatic resume/gate wake could not get
         * the lane: park quietly as Available, resume
         * on return to foreground. Never a failure,
         * never a delete.
         */
        PARK_QUIETLY,
    }

    fun parkAction(manualOverride: Boolean): ParkAction =
        if (manualOverride) {
            ParkAction.FAIL_WITH_RETRY
        } else {
            ParkAction.PARK_QUIETLY
        }

    /**
     * A notification cancel applies only to the exact
     * transfer generation it was posted for, and only
     * while that transfer is really downloading — a
     * stale notification can never kill a newer
     * transfer, an install, or a finished download.
     */
    fun cancelApplies(
        requestGeneration: Int,
        currentGeneration: Int,
        state: UpdateState,
    ): Boolean =
        requestGeneration == currentGeneration &&
            state is UpdateState.Downloading
}

/**
 * In-app updates: check GitHub for a newer version, download the APK
 * inside the app, and hand it to the system installer.
 *
 * Honest limit: a sideloaded app can never install silently — Android
 * always asks the user to tap "Install" once in the system installer.
 * This is the next best thing: check + download + one tap, no browser,
 * no link. Updating over the same package keeps the user's songs,
 * libraries and favourites (same package, same signature, no database
 * change in this release).
 *
 * v2.35 hardening — nothing here ever forces an update:
 *  - every dialog can be left with "Later"/"Hide"; a hidden download
 *    keeps running in DownloadManager and only reappears when it is
 *    ready or has failed;
 *  - the download id is persisted, so if the app is killed mid-download
 *    the next launch resumes tracking the same DownloadManager job
 *    (which itself resumes the transfer) instead of starting over;
 *  - an already-downloaded, still-valid APK is reused, not re-fetched;
 *  - before install, the file is verified: same package, strictly
 *    newer, signed with the same key as the installed app (the
 *    signature is only read/compared — signing setup is never
 *    changed, so updates keep installing over the installed app),
 *    and (v2.56) exactly the published size and SHA-256 checksum;
 *  - the APK may only come from the pinned GitHub release URL with
 *    published checksum metadata — anything else is refused before
 *    a single byte is downloaded;
 *  - failures say what actually went wrong (offline vs server, no
 *    space, paused waiting for network…) and offer Retry.
 */
class UpdateViewModel(
    application: Application,
    private val settings: SettingsStore,
) : AndroidViewModel(application) {

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    /**
     * Last check time + result for the Settings
     * subline (v4.36). Seeded with the persisted
     * last-reached-server time (result unknown for
     * checks before this version — shown as time
     * only, never an invented result); every check
     * that completes records its own outcome here,
     * including unreachable attempts the quiet
     * period deliberately does not persist.
     */
    private val _lastCheck = MutableStateFlow(
        UpdateLastCheck(checkedAtMs = settings.lastUpdateCheck),
    )
    val lastCheck: StateFlow<UpdateLastCheck> =
        _lastCheck.asStateFlow()

    /**
     * Live Later snooze (v4.53 Core 2), seeded from
     * the persisted record so the Settings row tells
     * the truth on the first frame after a relaunch:
     * this version is paused until then, and no
     * automatic start will touch it meanwhile.
     */
    private val _laterSnooze =
        MutableStateFlow(currentSnooze())
    val laterSnooze: StateFlow<UpdateLaterSnooze?> =
        _laterSnooze.asStateFlow()

    /** The persisted snooze if it still binds now. */
    private fun currentSnooze(): UpdateLaterSnooze? {
        val code = settings.updateLaterSnoozeVersionCode
        val until = settings.updateLaterSnoozeUntilMs
        return if (UpdateDownloadPolicy.laterSnoozeActive(
                code, until, code,
                System.currentTimeMillis(),
            )
        ) {
            UpdateLaterSnooze(
                versionCode = code,
                versionName = UpdateTruthPolicy.scrubVersion(
                    settings.updateLaterSnoozeVersionName,
                ),
                untilMs = until,
            )
        } else {
            null
        }
    }

    /** True while Later still binds [versionCode]. */
    private fun snoozed(versionCode: Long): Boolean =
        settings.updateLaterSnoozed(
            versionCode, System.currentTimeMillis(),
        )

    /**
     * End the snooze (manual tap, newer version,
     * expiry, pending record gone) and disarm any
     * wake state that was suppressed by it, so the
     * next sync arms from the live gate truths.
     */
    private fun clearSnooze() {
        if (settings.updateLaterSnoozeVersionCode <= 0L &&
            _laterSnooze.value == null
        ) {
            return
        }
        settings.clearUpdateLaterSnooze()
        _laterSnooze.value = null
        runCatching {
            DownloadScheduleWork.sync(
                getApplication<Application>(),
            )
        }
    }

    /** Later tapped: pause this version for 24 hours. */
    private fun setSnooze(
        versionCode: Long,
        versionName: String,
    ) {
        if (versionCode <= 0L) return
        val until = UpdateDownloadPolicy
            .laterSnoozeUntilMs(System.currentTimeMillis())
        settings.saveUpdateLaterSnooze(
            versionCode,
            UpdateTruthPolicy.scrubVersion(versionName),
            until,
        )
        _laterSnooze.value = UpdateLaterSnooze(
            versionCode = versionCode,
            versionName =
                UpdateTruthPolicy.scrubVersion(versionName),
            untilMs = until,
        )
    }

    /** Exact action the manual button would take now. */
    fun currentManualAction(): UpdateManualAction =
        UpdateTruthPolicy.manualAction(
            keptFileExists =
                keptInstallFile?.exists() == true,
            hasTrustedRelease =
                lastRelease?.let { isTrusted(it) } == true,
        )

    /** False when Retry already does the same thing. */
    fun showManualButton(): Boolean =
        UpdateTruthPolicy.showManualButton(
            keptFileExists =
                keptInstallFile?.exists() == true,
            hasTrustedRelease =
                lastRelease?.let { isTrusted(it) } == true,
        )

    /**
     * True after the user hides the downloading dialog. The download
     * itself continues; Settings still shows its progress, and the
     * dialog returns by itself only for Ready/Failed.
     */
    private val _downloadDialogHidden = MutableStateFlow(false)
    val downloadDialogHidden: StateFlow<Boolean> = _downloadDialogHidden.asStateFlow()

    /** Shown in the Settings row ("Version 2.1"). */
    val installedVersionName: String =
        UpdateChecker.installedVersionName(application)

    /** Localized user wording (EN/UR strings.xml) for this ViewModel. */
    private fun text(resId: Int): String =
        getApplication<Application>().getString(resId)

    private var downloadJob: Job? = null
    // v4.32 WAIT_WIFI wake: one network callback that
    // rechecks the gate once suitable network appears.
    private var gateWakeCallback:
        ConnectivityManager.NetworkCallback? = null
    private var gateWakeRelease: LatestRelease? = null
    // v4.41: every arm/disarm bumps the generation;
    // a callback from a superseded arm (dismiss,
    // release change, re-arm) can never wake.
    private val gateWakeGeneration =
        java.util.concurrent.atomic.AtomicInteger(0)

    /**
     * Transfer parked because the updater foreground
     * lane could not start from the background
     * (v4.38): the .part and pending record stay
     * exactly as they are, and onAppResumed resumes
     * this exact release. Cleared by a manual
     * download, cancel, or dismiss — the user's own
     * choice always wins over the park.
     */
    private var foregroundParkedRelease: LatestRelease? =
        null

    private fun unregisterGateWake(
        clearPark: Boolean = false,
    ) {
        // v4.45: the persisted gate-park flag survives
        // process/activity death (onCleared) so the
        // UNMETERED wake stays armed; only a user
        // choice (Later, manual download, superseded
        // release) clears it, and then no wake re-arms.
        if (clearPark) {
            settings.updateGateParked = false
            runCatching {
                DownloadScheduleWork.sync(
                    getApplication<Application>(),
                )
            }
        }
        gateWakeGeneration.incrementAndGet()
        val callback = gateWakeCallback ?: run {
            gateWakeRelease = null
            return
        }
        gateWakeCallback = null
        gateWakeRelease = null
        runCatching {
            val manager = getApplication<Application>()
                .getSystemService(
                    Context.CONNECTIVITY_SERVICE,
                ) as? ConnectivityManager
            manager?.unregisterNetworkCallback(callback)
        }
    }

    /**
     * Park an auto transfer at the gate (v4.32): the
     * .part and the saved pending download stay exactly
     * as they are, state returns to Available, and one
     * network callback wakes the resume when a suitable
     * network appears. Never a failure, never a delete.
     */
    private fun pauseForGate(
        release: LatestRelease,
        generation: Int,
    ) {
        if (!setStateIfCurrent(
                generation,
                UpdateState.Available(
                    release, sizeWarningFor(release),
                ),
            )
        ) {
            return
        }
        // v4.41: parked bytes land in the ledger
        // now, so budget truth includes them.
        flushUpdateUsage()
        registerGateWake(release)
    }

    private fun registerGateWake(release: LatestRelease) {
        unregisterGateWake()
        // v4.45: persist the park + arm the WorkManager
        // wake, so the gate opening after process death
        // resumes this exact transfer (every gate
        // re-checked on the wake). v4.50: persist WHY
        // it parked too — a budget-only park arms the
        // daily/monthly boundary wake and not the
        // UNMETERED 60-second backstop, which looped
        // into a still-PAUSE budget on validated Wi-Fi.
        // Reason first, then the flag, so a sync racing
        // between the two writes never arms from a
        // stale reason.
        settings.updateGateParkReason =
            GateWakePolicy.updaterParkReason(
                wifiBlocked = settings.wifiOnlyDownloads &&
                    isMetered(getApplication()),
                budgetPaused = budgetPaused(),
                // v4.53 Core 1: name the schedule
                // blocker too, so its wake arms and
                // the Wi-Fi wake suppresses on
                // validated Wi-Fi instead of looping.
                scheduleBlocked = maintenanceScheduleWait(),
            )
        settings.updateGateParked = true
        runCatching {
            DownloadScheduleWork.sync(
                getApplication<Application>(),
            )
        }
        gateWakeRelease = release
        val generation = gateWakeGeneration.get()
        val callback = object :
            ConnectivityManager.NetworkCallback() {
            override fun onAvailable(
                network: android.net.Network,
            ) = recheckGateWake(generation)

            override fun onCapabilitiesChanged(
                network: android.net.Network,
                caps: android.net.NetworkCapabilities,
            ) = recheckGateWake(generation)
        }
        gateWakeCallback = callback
        runCatching {
            val manager = getApplication<Application>()
                .getSystemService(
                    Context.CONNECTIVITY_SERVICE,
                ) as? ConnectivityManager
            manager?.registerDefaultNetworkCallback(callback)
        }
    }

    /**
     * Re-derive the persisted park reason from the
     * live gate truths (v4.50) and re-arm the wakes
     * only when it actually changed, so repeated
     * network callbacks never churn WorkManager.
     * No park (Later/Cancel/start cleared it) = no
     * write, no wake: the user's choice stands.
     */
    private fun refreshGateParkReason() {
        if (!settings.updateGateParked) return
        val reason = GateWakePolicy.updaterParkReason(
            wifiBlocked = settings.wifiOnlyDownloads &&
                isMetered(getApplication()),
            budgetPaused = budgetPaused(),
            scheduleBlocked = maintenanceScheduleWait(),
        )
        if (reason == settings.updateGateParkReason) {
            return
        }
        settings.updateGateParkReason = reason
        runCatching {
            DownloadScheduleWork.sync(
                getApplication<Application>(),
            )
        }
    }

    private fun recheckGateWake(generation: Int) {
        val release = gateWakeRelease ?: return
        viewModelScope.launch {
            // Wake once, only while still parked on this
            // exact release and the gate is truly open.
            // v4.41: a superseded arm never wakes.
            if (generation != gateWakeGeneration.get()) {
                return@launch
            }
            if (gateWakeRelease != release) return@launch
            val parked = _state.value as?
                UpdateState.Available ?: return@launch
            if (parked.release != release) return@launch
            // v4.53 Core 2: Later outranks the wake.
            if (snoozed(release.versionCode)) return@launch
            val gate = UpdateDownloadPolicy.launchResumeGate(
                installing = false,
                wifiOnlyDownloads =
                    settings.wifiOnlyDownloads,
                metered = isMetered(getApplication()),
                budgetPaused = budgetPaused(),
                scheduleWait = maintenanceScheduleWait(),
            )
            if (gate !=
                UpdateDownloadPolicy.LaunchResumeGate.RESUME
            ) {
                // v4.50: still parked, but WHY may have
                // changed since the park (Wi-Fi arrived,
                // budget filled meanwhile — or the
                // reverse). Refresh the persisted reason
                // so the armed wake matches the real
                // blocker: a park that is budget-only
                // now must drop the UNMETERED backstop
                // loop and arm the boundary wake.
                refreshGateParkReason()
                return@launch
            }
            unregisterGateWake()
            _downloadDialogHidden.value = true
            startDownload(release, manualOverride = false)
        }
    }

    /**
     * WorkManager gate wake (v4.45): Wi-Fi arrived
     * after process death (or while parked). A live
     * park re-checks every gate exactly like the
     * network callback; a fresh process already ran
     * resumePendingDownload in init, which either
     * resumed or re-parked with the callback armed.
     * Nothing here bypasses a gate or overrides a
     * Later dismiss (the park flag is cleared there
     * and MusicApp does not poke this at all then).
     */
    fun onGateWake() {
        // A live/finished transfer is never restarted
        // by a wake that raced its start.
        when (_state.value) {
            is UpdateState.Downloading,
            is UpdateState.Installing,
            is UpdateState.ReadyToInstall,
            is UpdateState.NeedsPermission -> return
            else -> Unit
        }
        // v4.53 Core 2: a snoozed version never
        // auto-starts from a wake, whatever armed it.
        val snoozeTarget = gateWakeRelease?.versionCode
            ?: settings.updateDownloadVersionCode
        if (snoozeTarget > 0L && snoozed(snoozeTarget)) {
            return
        }
        val release = gateWakeRelease
        if (release != null) {
            recheckGateWake(gateWakeGeneration.get())
        } else if (settings.updateGateParked) {
            resumePendingDownload()
        }
    }

    /**
     * Live transfer gate check (v4.32; schedule
     * v4.53 Core 1). AUTO transfers obey Wi-Fi,
     * budget and the download schedule at every
     * attempt and mid-transfer recheck; a manual
     * tap is exempt from the schedule only, its
     * Wi-Fi/budget override still earned at tap
     * time as v4.40 decided.
     */
    private fun autoGateBlocked(
        manualOverride: Boolean,
        origin: UpdateDownloadPolicy.TransferOrigin =
            UpdateDownloadPolicy.TransferOrigin.AUTO,
    ): Boolean =
        UpdateDownloadPolicy.autoTransferGate(
            manualOverride = manualOverride,
            wifiOnlyDownloads = settings.wifiOnlyDownloads,
            metered = isMetered(getApplication()),
            budgetPaused = budgetPaused(),
            scheduleWait = origin ==
                UpdateDownloadPolicy.TransferOrigin.AUTO &&
                maintenanceScheduleWait(),
            origin = origin,
        ) == UpdateDownloadPolicy.AutoTransferGate.PAUSE_WAIT

    /** Internal control flow: gate paused the transfer. */
    private class GatePaused : Exception()
    // v4.30: dismissing Checking cancels the IO job too,
    // not only its right to publish.
    private var checkJob: Job? = null
    // v4.18: cancel/supersede generation; a stale transfer
    // finishing late must not resurrect state or files.
    private val downloadGeneration =
        java.util.concurrent.atomic.AtomicInteger(0)
    private val checkGeneration =
        java.util.concurrent.atomic.AtomicInteger(0)

    /**
     * v4.25: every transfer state write goes through the
     * generation gate — a cancelled/superseded transfer
     * must not resurrect Failed/Downloading over Idle or
     * over the newer download.
     */
    // v4.28: generation check + assignment atomic, so a
    // cancel in between cannot be overwritten stale.
    private val stateGate = Any()
    private fun setStateIfCurrent(
        generation: Int,
        state: UpdateState,
    ): Boolean = synchronized(stateGate) {
        if (generation != downloadGeneration.get()) {
            false
        } else {
            _state.value = state
            true
        }
    }

    /**
     * v4.40: run a generation-scoped mutation
     * (pending record, kept file, remembered
     * release, state) only while [generation] is
     * still the live transfer, atomically under
     * the same gate — a stale generation finishing
     * late can never clear the newer transfer's
     * pending record or state. Returns false when
     * stale and nothing ran.
     */
    private fun runIfCurrent(
        generation: Int,
        block: () -> Unit,
    ): Boolean = synchronized(stateGate) {
        if (generation != downloadGeneration.get()) {
            false
        } else {
            block()
            true
        }
    }

    // v3.98 single-flight: downloadUpdate used to guard only on
    // the Downloading state, which is set asynchronously inside
    // the transfer — a fast double-tap started two transfers
    // writing the same .part. This flag flips synchronously.
    private val downloadStarting =
        java.util.concurrent.atomic.AtomicBoolean(false)

    /** Verified APK kept after an installer-launch failure, so
     *  Retry re-opens the installer instead of re-downloading
     *  the whole update (v3.37). Cleared whenever the file is
     *  deleted, replaced by a new download, or cancelled. */
    @Volatile private var keptInstallFile: File? = null
    @Volatile private var activeConnection: HttpURLConnection? = null
    private var lastRelease: LatestRelease? = null

    // Installing watchdog (v3.55, single-flight v3.57):
    // which route is live, when it launched, whether
    // the one fallback is spent, whether our app is in
    // the foreground, and whether an installer has
    // EVER had the screen for this attempt. That last
    // flag is sticky per attempt: once an installer
    // appeared, no second installer is ever
    // auto-launched (stacking two installs of the same
    // package stuck Chief's v3.56 update).
    @Volatile private var appForeground = true
    @Volatile private var installerAppeared = false
    @Volatile private var installRoute =
        InstallHotfixPolicy.defaultRoute()
    @Volatile private var installFallbackUsed = false
    @Volatile private var installLaunchedAtMs = 0L
    @Volatile private var foregroundSinceMs =
        System.currentTimeMillis()
    @Volatile private var installDefinitiveFailure = false
    private var installWatchdogJob: Job? = null

    private val installListener =
        object : InstallResultReceiver.Listener {
            override fun onInstallSuccess() {
                installWatchdogJob?.cancel()
                keptInstallFile = null
                _state.value = UpdateState.UpToDate
            }

            override fun onInstallFailure(
                systemMessage: String,
            ) {
                installDefinitiveFailure = true
                // Receiver never auto-launches a second
                // installer (v3.57 single-flight): honest
                // Failed + Retry from the kept file.
                installFailed(systemMessage)
            }
        }

    init {
        // Explicit manifest receiver (v3.53) reports the
        // session result here while this ViewModel lives;
        // the persisted attempt covers process death.
        InstallResultReceiver.listener = installListener
        // Updater lane (v4.38): publish every Downloading
        // state to DownloadService and own its cancel.
        // Registered before resumePendingDownload so a
        // resumed transfer is in the lane from its
        // first byte.
        laneCancelHandler = { generation ->
            cancelFromNotification(generation)
        }
        viewModelScope.launch {
            _state.collect { state ->
                _laneStatus.value = UpdaterLanePolicy
                    .statusFor(state, downloadGeneration.get())
            }
        }
        reconcileInstallAttempt()
        resumePendingDownload()
    }

    override fun onCleared() {
        flushUpdateUsage()
        // v4.51: flushed above, so nothing buffered
        // leaves the registry with this ViewModel.
        com.offerpk.musicdownloader.download
            .PendingUsageRegistry
            .unregister(updateUsageAccumulator)
        // Park flag stays: the wake remains armed.
        unregisterGateWake()
        synchronized(sharedLock) {
            if (sharedInstance === this) {
                sharedInstance = null
            }
        }
        if (InstallResultReceiver.listener === installListener) {
            InstallResultReceiver.listener = null
        }
        // The transfer dies with viewModelScope; the
        // lane must not claim it is still downloading.
        // The kept .part + pending record resume it on
        // the next launch, exactly as before.
        _laneStatus.value = null
        laneCancelHandler = null
        super.onCleared()
    }


    /**
     * On a fresh process, settle a persisted install attempt
     * (v3.49): if the installed version reached the attempt,
     * it landed; if not, it never completed — say so plainly
     * and offer Retry from the kept, already-verified APK
     * instead of silently forgetting (Chief's update died
     * exactly this silent death). The release identity is
     * restored from the attempt so Retry re-validates against
     * the same published size/SHA-256, never a guess.
     */
    private fun reconcileInstallAttempt() {
        val attemptCode = settings.installAttemptVersionCode
        val context = getApplication<Application>()
        when (UpdateLogic.installAttemptAction(
            installedVersionCode =
                UpdateChecker.installedVersionCode(context),
            attemptVersionCode = attemptCode,
        )) {
            UpdateLogic.InstallAttemptAction.NONE -> Unit
            UpdateLogic.InstallAttemptAction.LANDED -> {
                settings.lastInstallResult =
                    "v" + settings.installAttemptVersionName +
                        " installed"
                settings.clearInstallAttempt()
            }
            UpdateLogic.InstallAttemptAction.NOT_COMPLETED -> {
                val release = LatestRelease(
                    versionCode = attemptCode,
                    versionName =
                        settings.installAttemptVersionName,
                    apkUrl = settings.installAttemptUrl,
                    apkSha256 = settings.installAttemptSha256,
                    apkSizeBytes =
                        settings.installAttemptSizeBytes,
                    abi = UpdateLogic.abiForApkUrl(
                        settings.installAttemptUrl,
                    ) ?: UpdateLogic.ABI_UNIVERSAL,
                )
                val kept = listOf(
                    File(
                        updatesDir(context),
                        settings.installAttemptFileName,
                    ),
                    File(
                        legacyUpdatesDir(context),
                        settings.installAttemptFileName,
                    ),
                ).firstOrNull {
                    settings.installAttemptFileName.isNotBlank() &&
                        it.exists()
                }
                if (kept != null &&
                    InstallHotfixPolicy.attemptStillInstalling(
                        settings.installAttemptAtMs,
                        System.currentTimeMillis(),
                    )
                ) {
                    // Android may still be installing
                    // (v3.77): wait honestly, no Retry
                    // stacking a second installer.
                    lastRelease = release
                    keptInstallFile = kept
                    installerAppeared = true
                    installLaunchedAtMs =
                        settings.installAttemptAtMs
                    _state.value = UpdateState.Installing(
                        kept, release.versionName,
                    )
                    startInstallWatchdog()
                    return
                }
                settings.clearInstallAttempt()
                if (isTrusted(release)) {
                    lastRelease = release
                    keptInstallFile = kept
                    _state.value = UpdateState.Failed(
                        text(
                            R.string.err_update_install_not_completed,
                        ),
                        canRetry = true,
                    )
                }
            }
        }
    }

    /** A refused/cancelled install: exact reason, kept file. */
    private fun installFailed(systemMessage: String) {
        installWatchdogJob?.cancel()
        val kept = keptInstallFile?.takeIf { it.exists() }
        settings.lastInstallResult =
            "failed: " + systemMessage
        settings.clearInstallAttempt()
        keptInstallFile = kept
        _state.value = UpdateState.Failed(
            getApplication<Application>().getString(
                R.string.err_update_install_failed_reason,
                systemMessage,
            ),
            canRetry = true,
        )
    }

    /**
     * Silent launch check: at most once every 6 hours. A failure stays
     * silent — no error popup for a failed background check, ever.
     *
     * v4.51 Enh 2 + maintenance schedule: the silent
     * check defers while Wi-Fi-only blocks a metered
     * connection, the data budget pauses, or the
     * download schedule window is closed. Deferring
     * consumes no stamp (lastUpdateCheck is only set
     * by a check that actually ran), so the next
     * gate-open launch still checks. The manual
     * refresh tap below is exempt from all three.
     */
    fun checkOnLaunch() {
        if (!UpdateDownloadPolicy.autoCheckDue(
                System.currentTimeMillis(),
                settings.lastUpdateCheck,
                AUTO_CHECK_INTERVAL_MS,
            )
        ) {
            return
        }
        if (UpdateDownloadPolicy.autoCheckGate(
                wifiOnlyDownloads =
                    settings.wifiOnlyDownloads,
                metered = isMetered(getApplication()),
                budgetPaused = budgetPaused(),
            ) != UpdateDownloadPolicy.AutoCheckGate.RUN
        ) {
            return
        }
        if (maintenanceScheduleWait()) return
        check(manual = false)
    }

    /**
     * Download-schedule wait for automatic maintenance
     * (v4.51), read fresh exactly as the download
     * engines read it: local minute, validated
     * unmetered internet, charging. Fail-closed on
     * the network reading (captive/unknown is not
     * unmetered internet).
     */
    private fun maintenanceScheduleWait(): Boolean {
        val context = getApplication<Application>()
        val now = java.util.Calendar.getInstance()
        val caps = try {
            val manager = context.getSystemService(
                Context.CONNECTIVITY_SERVICE,
            ) as? ConnectivityManager
            manager?.activeNetwork?.let {
                manager.getNetworkCapabilities(it)
            }
        } catch (_: Exception) {
            null
        }
        val unmeteredInternet = caps != null &&
            caps.hasCapability(
                android.net.NetworkCapabilities
                    .NET_CAPABILITY_INTERNET,
            ) && caps.hasCapability(
                android.net.NetworkCapabilities
                    .NET_CAPABILITY_NOT_METERED,
            ) && caps.hasCapability(
                android.net.NetworkCapabilities
                    .NET_CAPABILITY_VALIDATED,
            )
        val charging = try {
            val intent = context.registerReceiver(
                null,
                android.content.IntentFilter(
                    Intent.ACTION_BATTERY_CHANGED,
                ),
            )
            // v4.52 Core 9: shared truth — FULL
            // unplugged is not charging.
            ChargingPolicy.isCharging(
                plugged = intent?.getIntExtra(
                    android.os.BatteryManager
                        .EXTRA_PLUGGED, 0,
                ) ?: 0,
                status = intent?.getIntExtra(
                    android.os.BatteryManager.EXTRA_STATUS,
                    -1,
                ) ?: -1,
            )
        } catch (_: Exception) {
            false
        }
        return com.offerpk.musicdownloader.download
            .DownloadScheduler.maintenanceScheduleWait(
                config = settings.downloadScheduleConfig(),
                minuteOfDay = now.get(
                    java.util.Calendar.HOUR_OF_DAY,
                ) * 60 + now.get(java.util.Calendar.MINUTE),
                unmeteredInternet = unmeteredInternet,
                charging = charging,
            )
    }

    /** The visible refresh button: shows Checking / Up to date / Failed. */
    fun checkManually() {
        check(manual = true)
    }

    private fun check(manual: Boolean) {
        // Never clobber a download/install already in progress.
        when (_state.value) {
            is UpdateState.Checking,
            is UpdateState.Downloading,
            is UpdateState.ReadyToInstall,
            is UpdateState.NeedsPermission,
            is UpdateState.Installing -> return
            else -> Unit
        }
        // v4.44: a proceeding check supersedes an
        // install claim (a refused check must not).
        invalidateInstallClaim()
        if (manual) _state.value = UpdateState.Checking
        val generation = checkGeneration.incrementAndGet()
        checkJob?.cancel()
        // v4.48 Core 6: superseding closes the old
        // check's sockets too, not only its job — the
        // blocking reads unblock instead of stacking
        // a second pair of requests on the first.
        UpdateChecker.cancelActiveCheck()
        checkJob = viewModelScope.launch(Dispatchers.IO) {
            val result = UpdateChecker.checkForUpdate(getApplication())
            if (!UpdateDownloadPolicy.checkMayPublish(
                    generation, checkGeneration.get(),
                )
            ) return@launch
            // Only a check that actually reached the server starts the
            // 6-hour quiet period; a failed one may retry next launch.
            if (result !is CheckResult.Unreachable) {
                settings.lastUpdateCheck = System.currentTimeMillis()
            }
            // Settings subline truth (v4.36): record
            // when this check ran and how it ended —
            // enum + scrubbed version only, never a
            // path or raw message. State only; the
            // check itself is unchanged.
            _lastCheck.value = UpdateLastCheck(
                checkedAtMs = System.currentTimeMillis(),
                result = when (result) {
                    is CheckResult.Newer ->
                        UpdateCheckResult.UPDATE_AVAILABLE
                    CheckResult.UpToDate ->
                        UpdateCheckResult.UP_TO_DATE
                    is CheckResult.Unreachable ->
                        if (result.offline) {
                            UpdateCheckResult
                                .UNREACHABLE_OFFLINE
                        } else {
                            UpdateCheckResult
                                .UNREACHABLE_SERVER
                        }
                },
                versionName = (result as? CheckResult.Newer)
                    ?.let {
                        UpdateTruthPolicy
                            .scrubVersion(it.release.versionName)
                    }.orEmpty(),
            )
            // v3.98: a download/install may have started while
            // this check was on the network — never clobber it.
            when (_state.value) {
                is UpdateState.Downloading,
                is UpdateState.ReadyToInstall,
                is UpdateState.NeedsPermission,
                is UpdateState.Installing -> return@launch
                else -> Unit
            }
            // v4.53 Core 2: a newer version ends an
            // older version's snooze at once; the
            // snoozed version itself stays quiet on a
            // silent check (Later means not now — the
            // Settings row names the pause, and a
            // manual check tap still shows it).
            val newerRelease =
                (result as? CheckResult.Newer)?.release
            if (newerRelease != null &&
                settings.updateLaterSnoozeVersionCode > 0L &&
                newerRelease.versionCode !=
                settings.updateLaterSnoozeVersionCode
            ) {
                clearSnooze()
            }
            if (result is CheckResult.UpToDate) {
                // Nothing to put off any more.
                clearSnooze()
            }
            _state.value = when (result) {
                is CheckResult.Newer -> {
                    lastRelease = result.release
                    if (!manual &&
                        snoozed(result.release.versionCode)
                    ) {
                        UpdateState.Idle
                    } else {
                        UpdateState.Available(
                            result.release,
                            sizeWarningFor(result.release),
                        )
                    }
                }
                CheckResult.UpToDate ->
                    if (manual) UpdateState.UpToDate else UpdateState.Idle
                is CheckResult.Unreachable -> if (manual) {
                    UpdateState.Failed(
                        message = text(
                            if (result.offline) {
                                R.string.err_update_check_offline
                            } else {
                                R.string.err_update_check_server
                            },
                        ),
                        canRetry = true,
                    )
                } else {
                    UpdateState.Idle
                }
            }
            // v4.41: a gate wake armed for an older
            // release must not survive a check that
            // changed (or removed) the release; the
            // same release re-arms fresh so its wake
            // generation is current. A foreground
            // park for a superseded release drops
            // the same way. No wake was armed (the
            // user said Later) = nothing re-arms.
            val checkedRelease =
                (result as? CheckResult.Newer)?.release
            if (gateWakeRelease != null) {
                if (checkedRelease != null &&
                    checkedRelease == gateWakeRelease &&
                    !snoozed(checkedRelease.versionCode)
                ) {
                    registerGateWake(checkedRelease)
                } else {
                    unregisterGateWake(clearPark = true)
                }
            }
            if (foregroundParkedRelease != null &&
                foregroundParkedRelease != checkedRelease
            ) {
                foregroundParkedRelease = null
            }
        }
    }

    /** Retry after a failure: re-download if a trusted release is
     * known, else re-check (an untrusted release is never retried
     * as-is — the check must produce a verified one first). */
    fun retry() {
        // v4.53 Core 2: Retry is a manual tap; it
        // ends any Later snooze at once.
        clearSnooze()
        val release = lastRelease
        val kept = keptInstallFile?.takeIf { it.exists() }
        // Stacking guard (v3.92): a young attempt with
        // no definitive failure may still be installing
        // in Android — wait honestly, launch nothing.
        if (kept != null &&
            InstallHotfixPolicy.retryMustWait(
                launchedAtMs = installLaunchedAtMs,
                nowMs = System.currentTimeMillis(),
                installerAppeared = installerAppeared,
                definitiveFailure =
                    installDefinitiveFailure,
            )
        ) {
            _state.value = UpdateState.Installing(
                kept,
                release?.versionName.orEmpty(),
            )
            startInstallWatchdog()
            return
        }
        if (kept == null) keptInstallFile = null
        when (UpdateDownloadPolicy.retryAction(
            keptInstallFileExists = kept != null,
            hasTrustedRelease =
                release != null && isTrusted(release),
        )) {
            UpdateDownloadPolicy.RetryAction.INSTALL_KEPT ->
                installUpdate(kept!!)
            UpdateDownloadPolicy.RetryAction.DOWNLOAD ->
                downloadUpdate(release!!)
            UpdateDownloadPolicy.RetryAction.CHECK ->
                checkManually()
        }
    }

    private fun isTrusted(release: LatestRelease): Boolean =
        UpdateLogic.isTrustedRelease(
            release.apkUrl, release.apkSha256, release.apkSizeBytes,
        )

    /**
     * Download the APK with progress (v3.21: our own resumable
     * transfer, not DownloadManager). A .part file in internal
     * storage keeps every byte already fetched — a drop at
     * 56% resumes from 56% with a Range request instead of
     * starting over or dying on a fixed destination name in
     * external storage. Free space is checked before the
     * first byte, storage failures are named as storage, and
     * the file is renamed to the installable APK only when
     * it is complete (size + SHA-256 verified after).
     */
    fun downloadUpdate(release: LatestRelease) {
        if (_state.value is UpdateState.Downloading ||
            _state.value is UpdateState.Installing ||
            _state.value is UpdateState.ReadyToInstall
        ) return
        if (!downloadStarting.compareAndSet(false, true)) return
        // v4.53 Core 2: the Download tap ends any
        // Later snooze; the schedule gate is exempt
        // for this tap (origin MANUAL_TAP below).
        clearSnooze()
        // v4.44: a proceeding download supersedes an
        // install claim (a refused one must not).
        invalidateInstallClaim()
        keptInstallFile = null
        foregroundParkedRelease = null
        lastRelease = release
        _downloadDialogHidden.value = false
        // Synchronous state too, so a check finishing in the
        // same breath cannot clobber the download (v3.98).
        _state.value = UpdateState.Downloading(
            percent = null,
            totalBytes = release.apkSizeBytes,
            versionName = release.versionName,
        )
        unregisterGateWake(clearPark = true)
        // v4.40: override only when a gate was
        // blocked or a data warning showed at tap
        // time; a clean-Wi-Fi tap parks on a later
        // drop instead of spending mobile data.
        val warning = sizeWarningFor(release)
        val override = UpdateDownloadPolicy
            .manualOverrideEarned(
                gateBlocked =
                    (settings.wifiOnlyDownloads &&
                        isMetered(getApplication())) ||
                        budgetPaused(),
                warned = warning.meteredWarning ||
                    warning.wifiOnlyConflict,
            )
        startDownload(
            release, manualOverride = override,
            manualTap = true,
        )
    }

    /**
     * Park a transfer that could not get the updater
     * foreground lane (v4.38): .part bytes and the
     * pending record stay exactly as they are. A
     * manual tap that Android refused fails honestly
     * with Retry; an automatic resume/gate wake parks
     * quietly as Available and resumes on return to
     * the foreground. Nothing is deleted either way.
     */
    private fun parkTransfer(
        release: LatestRelease,
        // v4.40: the tap, not the gate override —
        // a manual tap refused the lane still
        // fails honestly with Retry even when no
        // gate override was earned.
        manualTap: Boolean,
    ) {
        downloadStarting.set(false)
        _laneStatus.value = null
        // v4.41: buffered usage flushes on park.
        flushUpdateUsage()
        when (UpdaterLanePolicy.parkAction(manualTap)) {
            UpdaterLanePolicy.ParkAction.FAIL_WITH_RETRY -> {
                foregroundParkedRelease = null
                _state.value = UpdateState.Failed(
                    text(R.string.err_update_foreground_parked),
                    canRetry = true,
                )
            }
            UpdaterLanePolicy.ParkAction.PARK_QUIETLY -> {
                foregroundParkedRelease = release
                _downloadDialogHidden.value = true
                _state.value = UpdateState.Available(
                    release, sizeWarningFor(release),
                )
            }
        }
    }

    /**
     * Notification Cancel for the updater lane
     * (v4.38), generation-safe: only the exact
     * transfer the notification was posted for can be
     * cancelled by it. Parks through the shared
     * [parkCancelledTransfer] — the same meaning as
     * dialog Cancel (v4.39).
     */
    private fun cancelFromNotification(generation: Int) {
        if (!UpdaterLanePolicy.cancelApplies(
                generation,
                downloadGeneration.get(),
                _state.value,
            )
        ) {
            return
        }
        // Notification tap while away: park quietly,
        // no dialog pops on return (v4.38/v4.39).
        parkCancelledTransfer(dialogHidden = true)
    }

    /**
     * The ONE updater Cancel meaning (v4.39): dialog
     * Cancel and notification Cancel both park here.
     * The dialog path used to delete every kept
     * variant (.part AND kept APK) and go Idle, while
     * the notification path parked — same tap, two
     * truths, and the dialog one threw away resume
     * bytes the user had already paid data for. Now:
     * stop the transfer, keep .part and kept APK
     * exactly as they are (zero deletion — a later
     * manual Download resumes/reuses them), clear the
     * pending record so nothing auto-resumes itself,
     * drop the lane, and return to Available. Only
     * dialog visibility differs by where the tap was.
     */
    private fun parkCancelledTransfer(dialogHidden: Boolean) {
        flushUpdateUsage()
        // v4.50: Cancel disarms BOTH wakes at once
        // (Wi-Fi and budget boundary), exactly like
        // Later — clearing the park also clears its
        // reason, and the sync cancels both unique
        // works. clearPendingDownload below repeats
        // it harmlessly.
        unregisterGateWake(clearPark = true)
        foregroundParkedRelease = null
        downloadGeneration.incrementAndGet()
        downloadStarting.set(false)
        downloadJob?.cancel()
        downloadJob = null
        try {
            activeConnection?.disconnect()
        } catch (_: Exception) {
            // Already gone — cancelling is still complete.
        }
        activeConnection = null
        clearPendingDownload()
        _laneStatus.value = null
        _downloadDialogHidden.value = dialogHidden
        val release = lastRelease
        synchronized(stateGate) {
            _state.value = if (release != null) {
                UpdateState.Available(
                    release, sizeWarningFor(release),
                )
            } else {
                UpdateState.Idle
            }
        }
    }

    private fun startDownload(
        release: LatestRelease,
        manualOverride: Boolean,
        manualTap: Boolean = false,
    ) {
        // v4.53 Core 1+2: origin decides the
        // schedule gate for the whole transfer, and
        // an automatic start never runs inside a
        // Later snooze (callers guard too; this is
        // the last line). The .part and pending
        // record stay exactly as they are.
        val origin = if (manualTap) {
            UpdateDownloadPolicy.TransferOrigin.MANUAL_TAP
        } else {
            UpdateDownloadPolicy.TransferOrigin.AUTO
        }
        if (!manualTap && snoozed(release.versionCode)) {
            _downloadDialogHidden.value = true
            if (_state.value !is UpdateState.Installing) {
                _state.value = UpdateState.Idle
            }
            return
        }
        // v4.45: the transfer is leaving the gate park
        // (starting, or parking for foreground) — the
        // Wi-Fi wake disarms so it cannot refire into
        // a live/background-parked transfer. A gate
        // closing mid-transfer re-parks and re-arms.
        if (settings.updateGateParked) {
            settings.updateGateParked = false
            runCatching {
                DownloadScheduleWork.sync(
                    getApplication<Application>(),
                )
            }
        }
        // Superseding a transfer must also drop its socket:
        // cancellation alone is cooperative and the old job
        // could keep writing the .part under the new one.
        activeConnection?.disconnect()
        activeConnection = null
        downloadJob?.cancel()
        val generation = downloadGeneration.incrementAndGet()
        // Updater foreground lane (v4.38): the transfer
        // runs under DownloadService's foreground
        // protection, started ONLY from the foreground.
        // From the background (gate wake) or on an
        // Android refusal, the .part parks exactly as
        // it is — never an unprotected background
        // transfer, never a delete, never a failure
        // the user did not cause. Lane status is
        // published before the service starts so the
        // service never sees an idle lane and stops
        // under the transfer it was started for.
        if (UpdaterLanePolicy.startDecision(appForeground) ==
            UpdaterLanePolicy.StartDecision
                .PARK_UNTIL_FOREGROUND
        ) {
            parkTransfer(release, manualTap)
            return
        }
        _laneStatus.value = UpdaterLaneStatus(
            generation = generation,
            versionName = release.versionName,
            percent = null,
            totalBytes = release.apkSizeBytes,
        )
        try {
            ContextCompat.startForegroundService(
                getApplication(),
                Intent(
                    getApplication(),
                    DownloadService::class.java,
                ),
            )
        } catch (_: Exception) {
            // Android refused the foreground start:
            // park the .part, resume/retry honestly.
            parkTransfer(release, manualTap)
            return
        }
        downloadJob = viewModelScope.launch(Dispatchers.IO) {
            // Transfer is live and state is Downloading, which
            // guards re-entry from here (v3.98).
            downloadStarting.set(false)
            val context = getApplication<Application>()
            val file = updateFile(context, release)
            val part = partFile(context, release)
            // v3.29 resume identity: the .part is keyed by ABI +
            // checksum, so universal bytes can never resume as
            // a split (or the reverse). A pre-v3.29 single-name
            // .part is adopted ONLY when the saved pending
            // download is this exact release (same version, URL,
            // checksum and size) — kept progress is never
            // thrown away, and never mixed across variants.
            if (!part.exists()) {
                // Adopt a kept .part from the legacy
                // filesDir updates folder (v3.53 moved the
                // APK home to cacheDir/updates) or the
                // pre-v3.29 single name, exact release only.
                val legacyDirPart = File(
                    legacyUpdatesDir(context), part.name,
                )
                if (legacyDirPart.exists() &&
                    settings.updateDownloadVersionCode ==
                    release.versionCode &&
                    settings.updateDownloadUrl == release.apkUrl &&
                    settings.updateDownloadSha256 ==
                    release.apkSha256 &&
                    settings.updateDownloadSizeBytes ==
                    release.apkSizeBytes
                ) {
                    if (!legacyDirPart.renameTo(part)) {
                        runCatching {
                            legacyDirPart.copyTo(
                                part, overwrite = false,
                            )
                            legacyDirPart.delete()
                        }
                    }
                }
            }
            if (!part.exists()) {
                val legacyPart = legacyPartFile(context)
                if (legacyPart.exists() &&
                    settings.updateDownloadVersionCode ==
                    release.versionCode &&
                    settings.updateDownloadUrl == release.apkUrl &&
                    settings.updateDownloadSha256 ==
                    release.apkSha256 &&
                    settings.updateDownloadSizeBytes ==
                    release.apkSizeBytes
                ) {
                    if (!legacyPart.renameTo(part)) {
                        runCatching {
                            legacyPart.copyTo(part, overwrite = false)
                            legacyPart.delete()
                        }
                    }
                }
            }

            // Fail closed: only the pinned GitHub release URL with a
            // published SHA-256 + size may ever be downloaded.
            // v4.20: cancel during pre-transfer validation
            // must not resurrect a dialog afterwards.
            if (generation != downloadGeneration.get()) {
                return@launch
            }
            if (!isTrusted(release)) {
                setStateIfCurrent(
                    generation,
                    UpdateState.Failed(
                        text(
                            R.string
                                .err_update_untrusted_source,
                        ),
                        canRetry = true,
                    ),
                )
                return@launch
            }

            // Already have a valid, newer APK on disk (downloaded
            // earlier, user tapped Later)? Reuse it — no
            // re-download. The pre-v3.29 single-name file counts
            // too, but only after the same full validation
            // (package, newer, signer, exact size + SHA-256 of
            // THIS variant), so a different variant's APK can
            // never be installed by mistake.
            for (candidate in listOf(
                file,
                File(legacyUpdatesDir(context), file.name),
                legacyUpdateApkFile(context),
                File(
                    legacyUpdatesDir(context), UPDATE_APK_NAME,
                ),
            )) {
                if (!candidate.exists()) continue
                val check = validateApk(context, candidate, release)
                if (generation != downloadGeneration.get()) {
                    return@launch
                }
                if (check.verdict is UpdateLogic.ApkVerdict.Ok) {
                    runIfCurrent(generation) {
                        clearPendingDownload()
                        keptInstallFile = candidate
                        _state.value =
                            UpdateState.ReadyToInstall(
                                candidate,
                                check.versionName.ifEmpty {
                                    release.versionName
                                },
                            )
                    }
                    return@launch
                }
                // v4.14: unverifiable (transient read failure)
                // keeps the file for a retry; only a proven
                // bad candidate is deleted. v4.15: stop here
                // — falling through re-downloaded the whole
                // APK on metered data for a verify retry.
                if (check.verdict is
                    UpdateLogic.ApkVerdict.Unverifiable
                ) {
                    runIfCurrent(generation) {
                        keptInstallFile = candidate
                        _downloadDialogHidden.value = false
                        _state.value = UpdateState.Failed(
                            check.verdict.message
                                .resolve(context),
                            canRetry = true,
                        )
                    }
                    return@launch
                }
                if (check.verdict is UpdateLogic.ApkVerdict.Bad) {
                    // v4.17: only abi+sha-keyed candidate may
                    // be deleted; legacy single-name APK can
                    // be another variant's valid kept bytes.
                    if (candidate.name == file.name) {
                        runIfCurrent(generation) {
                            candidate.delete()
                        }
                    }
                }
            }

            // A .part longer than the published APK is a
            // different asset (a newer release replaced it):
            // never append to it.
            if (part.exists() && part.length() > release.apkSizeBytes) {
                if (!runIfCurrent(generation) {
                        part.delete()
                    }
                ) {
                    return@launch
                }
            }
            val alreadyHave = if (part.exists()) part.length() else 0L
            val remaining = release.apkSizeBytes - alreadyHave

            // Space first, honestly: the old flow discovered a
            // full disk at 56% and called it "could not save".
            // v4.51 Core 2: the check counts the remainder
            // PLUS Android's install copy of the whole APK.
            // An automatic start parks quietly as Available
            // (warning showing, .part + pending kept, no
            // data spent on an install that cannot fit);
            // a manual tap saw that warning and is not
            // blocked — it proceeds, and any real ENOSPC
            // or install-copy shortage fails honestly with
            // the kept bytes safe. A complete .part
            // (remaining 0) always starts: finishing is a
            // rename.
            if (generation != downloadGeneration.get()) {
                return@launch
            }
            val available = availableBytes(context)
            if (UpdateDownloadPolicy.spaceStartDecision(
                    availableBytes = available,
                    remainingBytes = remaining,
                    apkBytes = release.apkSizeBytes,
                    manualTap = manualTap,
                ) == UpdateDownloadPolicy
                    .SpaceStartDecision.PARK_AUTO
            ) {
                if (setStateIfCurrent(
                        generation,
                        UpdateState.Available(
                            release,
                            sizeWarningFor(release),
                        ),
                    )
                ) {
                    flushUpdateUsage()
                }
                return@launch
            }

            // v4.40: pending record + state land
            // atomically, current generation only —
            // a stale start cannot overwrite the
            // newer transfer's pending record.
            if (!runIfCurrent(generation) {
                    settings.saveUpdateDownload(
                        OWN_DOWNLOAD_ID,
                        release.versionCode,
                        release.versionName,
                        release.apkUrl,
                        release.apkSha256,
                        release.apkSizeBytes,
                    )
                    _state.value = UpdateState.Downloading(
                        percent = UpdateLogic.percent(
                            alreadyHave,
                            release.apkSizeBytes,
                        ),
                        doneBytes = alreadyHave,
                        totalBytes = release.apkSizeBytes,
                        versionName = release.versionName,
                    )
                }
            ) {
                return@launch
            }
            try {
                runResumableDownload(
                    release, file, part, generation,
                    manualOverride, origin,
                )
            } finally {
                // v4.41: finish, fail, gate park and
                // cancel all flush buffered usage
                // exactly once (accumulator drain).
                flushUpdateUsage()
            }
        }
    }

    /**
     * Measure the v3.22 pre-download warning for [release]:
     * bytes already kept in the .part, free space, and
     * whether the connection is metered mobile data
     * right now. v4.49 Core 9: the sha-keyed .part
     * counts even with no pending record (Cancel parks
     * by clearing the record and keeping the bytes, so
     * the warning — and the manual override earned
     * from it in downloadUpdate — must quote the true
     * remainder); the legacy single-name part still
     * needs the exact same pending record. See
     * [UpdateLogic.keptPartBytes].
     */
    private fun sizeWarningFor(
        release: LatestRelease,
    ): UpdateLogic.UpdateSizeWarning {
        val context = getApplication<Application>()
        val part = partFile(context, release)
        val legacyPart = legacyPartFile(context)
        val samePending =
            settings.updateDownloadVersionCode ==
                release.versionCode &&
                settings.updateDownloadUrl == release.apkUrl &&
                settings.updateDownloadSha256 ==
                release.apkSha256 &&
                settings.updateDownloadSizeBytes ==
                release.apkSizeBytes
        val alreadyHave = UpdateLogic.keptPartBytes(
            totalBytes = release.apkSizeBytes,
            shaKeyedPartBytes =
                if (part.exists()) part.length() else null,
            // Pre-v3.29 kept bytes for this exact release
            // will be adopted on download, so quote them
            // honestly — same pending record only.
            legacyPartBytes = if (legacyPart.exists()) {
                legacyPart.length()
            } else {
                null
            },
            samePending = samePending,
        )
        return UpdateLogic.sizeWarning(
            apkSizeBytes = release.apkSizeBytes,
            alreadyHaveBytes = alreadyHave,
            freeBytes = availableBytes(context),
            metered = isMetered(context),
            wifiOnlyDownloads = settings.wifiOnlyDownloads,
        )
    }

    /**
     * Data-saver budget standing (v4.31): the ~48MB APK
     * auto-resume used to ignore the budget pause and
     * its bytes never reached the usage ledger.
     */
    private fun budgetPaused(): Boolean {
        // v4.51 Core 3: buffered measured bytes (the
        // songs' and this updater's) count already.
        val usage = settings.dataUsageLedgerWithPending()
        return com.offerpk.musicdownloader.download
            .DownloadDataSaver.evaluateBudget(
                metered = isMetered(getApplication()),
                wifiUnlimited = settings.wifiUnlimitedDataSaver,
                dailyUsedBytes = usage.dayBytes,
                monthlyUsedBytes = usage.monthBytes,
                dailyBudgetMb = settings.mobileDailyBudgetMb,
                monthlyBudgetMb =
                    settings.mobileMonthlyBudgetMb,
                action = com.offerpk.musicdownloader.download
                    .DownloadDataSaver.parseBudgetAction(
                        settings.budgetAction,
                    ),
            ).decision ==
            com.offerpk.musicdownloader.download
                .BudgetDecision.PAUSE
    }

    /**
     * Effective speed cap for the APK transfer
     * (v4.48 Enh 5): the same data-saver math the
     * songs get — global share counting this transfer
     * as one active download beside the queue's,
     * per-download cap, unmetered Wi-Fi-unlimited
     * exempt. Manual and auto transfers alike: the
     * cap is a data promise, not a gate a tap waives.
     */
    private fun updateSpeedCapKbPerSec(): Int =
        com.offerpk.musicdownloader.download
            .DownloadDataSaver.effectivePerDownloadKbPerSec(
                globalKbPerSec = settings
                    .downloadGlobalSpeedLimitKbPerSec,
                perDownloadKbPerSec = settings
                    .downloadPerDownloadSpeedLimitKbPerSec,
                // v4.53 Enh 1: shared count — queue +
                // podcast + this updater transfer, so
                // no two denominators can each pretend
                // the other transfer does not exist.
                activeDownloads = com.offerpk
                    .musicdownloader.download
                    .DownloadDataSaver
                    .sharedActiveTransferCount(
                        queueActive = com.offerpk
                            .musicdownloader.download
                            .DownloadQueue.activeCount(),
                        podcastActive = com.offerpk
                            .musicdownloader.download
                            .PodcastDownloadManager
                            .hasActiveTransfer(),
                        updaterActive = true,
                    ),
                metered = isMetered(getApplication()),
                wifiUnlimited =
                    settings.wifiUnlimitedDataSaver,
            )

    /**
     * Ledger write batching (v4.41): the updater
     * reuses the songs' [com.offerpk.musicdownloader
     * .download.UsageAccumulator] (256 KB / 2 s)
     * instead of a prefs write per 64 KB chunk.
     * The recordable decision is still made per
     * chunk on this connection; terminal paths
     * (park / finish / fail / cancel) flush whole.
     */
    // v4.51 Core 3: registered so every budget gate
    // sees the updater's buffered bytes before they
    // are written; unregistered in onCleared after
    // the terminal flush.
    private val updateUsageAccumulator =
        com.offerpk.musicdownloader.download
            .UsageAccumulator().also {
                com.offerpk.musicdownloader.download
                    .PendingUsageRegistry.register(it)
            }
    private val updateUsageLock = Any()

    /** Record transferred APK bytes in the usage ledger. */
    private fun recordUpdateUsage(bytes: Long) {
        if (bytes <= 0L) return
        if (!com.offerpk.musicdownloader.download
                .DownloadDataSaver.shouldRecordUsage(
                    metered = isMetered(getApplication()),
                    wifiUnlimited =
                        settings.wifiUnlimitedDataSaver,
                )
        ) {
            return
        }
        val toWrite = synchronized(updateUsageLock) {
            // v4.51: bytes keep their spend day, so a
            // flush after midnight charges correctly.
            val (dayKey, monthKey) =
                settings.usageKeysNow()
            updateUsageAccumulator.add(
                bytes, System.currentTimeMillis(),
                dayKey, monthKey,
            )
        }
        for (bucket in toWrite) {
            settings.recordDownloadUsage(bucket)
        }
    }

    /**
     * Write whatever usage is buffered right now
     * (v4.41 terminal flush). Empty writes
     * nothing; a second flush never double-counts.
     * v4.51: the terminal write commits, so process
     * death right after park/cancel/finish cannot
     * lose the tail behind an unflushed apply().
     */
    private fun flushUpdateUsage() {
        val buckets = synchronized(updateUsageLock) {
            updateUsageAccumulator.flush()
        }
        for (bucket in buckets) {
            settings.recordDownloadUsage(
                bucket, commit = true,
            )
        }
    }

    /** True on a metered (mobile data) connection. */
    private fun isMetered(context: Context): Boolean = try {
        val manager = context.getSystemService(
            Context.CONNECTIVITY_SERVICE,
        ) as? ConnectivityManager
        // Unknown/offline/captive counts metered (v4.20):
        // Wi-Fi-only update waits instead of burning attempts.
        val caps = manager?.activeNetwork?.let {
            manager.getNetworkCapabilities(it)
        }
        val validated = caps?.hasCapability(
            android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET,
        ) == true && caps.hasCapability(
            android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED,
        )
        com.offerpk.musicdownloader.download.WifiOnlyGate
            .meteredOrUnknown(
                validated,
                manager?.isActiveNetworkMetered ?: true,
            )
    } catch (_: Exception) {
        true
    }

    /**
     * Free bytes for the update APK (v3.53): updates
     * folder created first, then StatFs on cacheDir —
     * never a nonexistent directory, which Android
     * answers with 0/throw and reads as a full disk.
     */
    private fun availableBytes(context: Context): Long = try {
        updatesDir(context)
        StatFs(context.filesDir.absolutePath).availableBytes
    } catch (_: Exception) {
        Long.MAX_VALUE // unknown: let the write itself decide
    }

    /**
     * The transfer loop: resume, retry transient failures
     * with backoff (progress kept, dialog says it is
     * retrying from where it stopped), and stop at once with
     * the real cause on storage or server refusal. The .part
     * survives every failure except a checksum mismatch, so
     * Retry — or the next app launch — continues, not restarts.
     */
    private suspend fun runResumableDownload(
        release: LatestRelease,
        file: File,
        part: File,
        generation: Int,
        manualOverride: Boolean,
        origin: UpdateDownloadPolicy.TransferOrigin =
            UpdateDownloadPolicy.TransferOrigin.AUTO,
    ) {
        val context = getApplication<Application>()
        var attempt = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val existing = if (part.exists()) part.length() else 0L
            if (existing == release.apkSizeBytes && existing > 0L) {
                finishDownloaded(release, file, part, generation)
                return
            }
            // v4.32: gate recheck before EVERY attempt
            // (first and each retry) for auto transfers.
            // A complete .part above never parks.
            // v4.53 Core 1: the schedule gate is part
            // of this recheck for AUTO origin, so a
            // retry after backoff cannot slip outside
            // the window either.
            if (autoGateBlocked(manualOverride, origin)) {
                pauseForGate(release, generation)
                return
            }
            attempt++
            try {
                val (status, retryAfterMs) =
                    transferOnce(
                        release, part, existing, generation,
                        manualOverride, origin,
                    )
                val nowHave = if (part.exists()) part.length() else 0L
                if (nowHave == release.apkSizeBytes) {
                    finishDownloaded(release, file, part, generation)
                    return
                }
                // A permanent refusal (v3.36) will not change
                // by asking again: stop now with the real
                // cause, .part kept for a later manual retry,
                // instead of burning every attempt first.
                if (status != null &&
                    UpdateDownloadPolicy
                        .isPermanentServerRefusal(status)
                ) {
                    setStateIfCurrent(generation, UpdateState.Failed(
                        context.getString(
                            R.string.err_update_server_refused,
                            status,
                        ),
                        canRetry = true,
                    ))
                    return
                }
                // Stream ended early or a retryable status:
                // resume after a pause, bytes kept.
                if (attempt >= UpdateDownloadPolicy.MAX_ATTEMPTS) {
                    setStateIfCurrent(generation, UpdateState.Failed(
                        if (status != null && status in 400..599) {
                            context.getString(
                                R.string.err_update_server_refused,
                                status,
                            )
                        } else {
                            text(R.string.err_update_download_interrupted)
                        },
                        canRetry = true,
                    ))
                    return
                }
                // v4.11: server asked for a long wait —
                // honest fail now, .part kept, attempts not
                // burned against a 429/503 wall.
                if (UpdateDownloadPolicy
                        .retryAfterTooLong(retryAfterMs)
                ) {
                    setStateIfCurrent(generation, UpdateState.Failed(
                        context.getString(
                            R.string.err_update_server_refused,
                            status ?: 429,
                        ),
                        canRetry = true,
                    ))
                    return
                }
                showRetrying(release, nowHave, generation)
                delay(
                    UpdateDownloadPolicy.retryDelayMs(
                        attempt, retryAfterMs,
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: GatePaused) {
                // v4.32 mid-transfer gate pause: .part
                // kept, wake armed, not a failure.
                pauseForGate(release, generation)
                return
            } catch (e: WrongAssetBody) {
                // The server sent a different file (v3.36):
                // nothing was written and the kept .part is
                // untouched. v4.10: the remembered release
                // is stale — forget it so Retry re-checks
                // instead of fetching the wrong asset again.
                runIfCurrent(generation) {
                    lastRelease = null
                }
                setStateIfCurrent(generation, UpdateState.Failed(
                    context.getString(
                        R.string.err_update_server_refused,
                        e.status,
                    ),
                    canRetry = true,
                ))
                return
            } catch (e: IOException) {
                val kind = UpdateDownloadPolicy.classifyFailure(
                    null, e.message,
                )
                if (kind ==
                    UpdateDownloadPolicy.FailureKind.SAVE_PATH
                ) {
                    settings.lastInstallResult =
                        "update-save-failed: " +
                            e.javaClass.simpleName + " " +
                            (e.message ?: "") + " path=" +
                            part.absolutePath
                    setStateIfCurrent(generation, UpdateState.Failed(
                        text(R.string.err_download_save_path),
                        canRetry = true,
                    ))
                    return
                }
                if (kind == UpdateDownloadPolicy.FailureKind.STORAGE) {
                    val remaining = release.apkSizeBytes -
                        (if (part.exists()) part.length() else 0L)
                    setStateIfCurrent(generation, UpdateState.Failed(
                        context.getString(
                            R.string.err_update_no_space_detail,
                            UpdateLogic.formatBytes(remaining),
                            UpdateLogic.formatBytes(
                                availableBytes(context),
                            ),
                        ),
                        canRetry = true,
                    ))
                    return
                }
                if (attempt >= UpdateDownloadPolicy.MAX_ATTEMPTS) {
                    setStateIfCurrent(generation, UpdateState.Failed(
                        text(
                            if (e.message?.contains(
                                    UpdateDownloadPolicy
                                        .SLOW_DRIP_MARKER,
                                ) == true
                            ) {
                                R.string.err_update_slow_connection
                            } else {
                                R.string
                                    .err_update_download_interrupted
                            },
                        ),
                        canRetry = true,
                    ))
                    return
                }
                showRetrying(
                    release,
                    if (part.exists()) part.length() else 0L,
                    generation,
                )
                delay(UpdateDownloadPolicy.backoffMs(attempt))
            }
        }
    }

    private fun showRetrying(
        release: LatestRelease,
        done: Long,
        generation: Int,
    ) {
        setStateIfCurrent(generation, UpdateState.Downloading(
            percent = UpdateLogic.percent(done, release.apkSizeBytes),
            doneBytes = done,
            totalBytes = release.apkSizeBytes,
            pausedMessage = getApplication<Application>().getString(
                R.string.err_update_retrying_from,
                UpdateLogic.formatBytes(done),
                UpdateLogic.formatBytes(release.apkSizeBytes),
            ),
            versionName = release.versionName,
        ))
    }

    /**
     * One HTTP attempt. Follows https redirects by hand (the
     * pinned github.com URL redirects to a signed asset URL;
     * each retry re-follows it, so an expired signature can
     * never strand a resume), sends Range when a .part
     * exists, and appends or restarts exactly as
     * [UpdateDownloadPolicy] decides. Returns the HTTP
     * status when no body was transferred, else null.
     */
    private suspend fun transferOnce(
        release: LatestRelease,
        part: File,
        existing: Long,
        generation: Int,
        manualOverride: Boolean,
        origin: UpdateDownloadPolicy.TransferOrigin =
            UpdateDownloadPolicy.TransferOrigin.AUTO,
    ): Pair<Int?, Long?> {
        var url = release.apkUrl
        var redirects = 0
        // v3.24: a wrong-range 206 or a 416 cannot be written
        // from the body in hand (see restartNeedsFreshRequest):
        // truncate the poisoned .part and re-request fresh
        // without Range, a bounded number of times.
        var existingBytes = existing
        var freshRestarts = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val connection = URL(url).openConnection()
                as HttpURLConnection
            activeConnection = connection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 20_000
                connection.readTimeout = 30_000
                connection.setRequestProperty(
                    "User-Agent", "MusicDownloader-Update",
                )
                if (existingBytes > 0L) {
                    connection.setRequestProperty(
                        "Range", "bytes=$existingBytes-",
                    )
                }
                val status = connection.responseCode
                if (status in 301..308) {
                    val location = connection
                        .getHeaderField("Location")
                    if (location.isNullOrBlank() ||
                        !UpdateLogic.isAllowedApkRedirectUrl(
                            location,
                        ) || ++redirects > 5
                    ) {
                        return status to retryAfter(connection)
                    }
                    url = location
                    continue
                }
                val action = UpdateDownloadPolicy.resumeAction(
                    existingBytes = existingBytes,
                    expectedBytes = release.apkSizeBytes,
                    httpStatus = status,
                    contentRangeStart = UpdateDownloadPolicy
                        .contentRangeStart(
                            connection.getHeaderField("Content-Range"),
                        ),
                )
                when (action) {
                    UpdateDownloadPolicy.ResumeAction.COMPLETE ->
                        return null to null
                    UpdateDownloadPolicy.ResumeAction.RETRY,
                    UpdateDownloadPolicy.ResumeAction.FAIL_SERVER ->
                        return status to retryAfter(connection)
                    UpdateDownloadPolicy.ResumeAction.APPEND,
                    UpdateDownloadPolicy.ResumeAction.RESTART -> {
                        // Wrong-asset guard (v3.36): a body
                        // that is not the published APK must
                        // never truncate or append to the
                        // kept .part.
                        // v4.16: wrong-range 206 / 416 goes
                        // to fresh restart below, never the
                        // WrongAsset dead end.
                        if (!UpdateDownloadPolicy
                                .restartNeedsFreshRequest(
                                    action, status,
                                ) &&
                            !UpdateDownloadPolicy
                                .unknownLengthNeedsFreshRequest(
                                    status,
                                    connection.contentLengthLong,
                                    existingBytes,
                                ) &&
                            !UpdateDownloadPolicy.bodyMatchesAsset(
                                httpStatus = status,
                                contentLength =
                                    connection.contentLengthLong,
                                existingBytes = existingBytes,
                                expectedBytes =
                                    release.apkSizeBytes,
                                contentRangeHeader = connection
                                    .getHeaderField("Content-Range"),
                            )
                        ) {
                            throw WrongAssetBody(status)
                        }
                        if (UpdateDownloadPolicy
                                .restartNeedsFreshRequest(
                                    action, status,
                                ) ||
                            UpdateDownloadPolicy
                                .unknownLengthNeedsFreshRequest(
                                    status,
                                    connection.contentLengthLong,
                                    existingBytes,
                                )
                        ) {
                            // Discard this body unread: it is
                            // a suffix (wrong-range 206) or
                            // nothing usable (416). The .part
                            // it answered can never resume
                            // into this asset, so truncate it
                            // and ask again from zero.
                            if (++freshRestarts > 2) {
                                return status to
                                    retryAfter(connection)
                            }
                            part.parentFile?.mkdirs()
                            FileOutputStream(part, false).use {
                                it.flush()
                                it.fd.sync()
                            }
                            existingBytes = 0L
                            url = release.apkUrl
                            redirects = 0
                            continue
                        }
                        val append = action ==
                            UpdateDownloadPolicy.ResumeAction.APPEND
                        var done = if (append) existingBytes else 0L
                        part.parentFile?.mkdirs()
                        connection.inputStream.use { input ->
                            FileOutputStream(part, append).use { out ->
                                val buffer = ByteArray(64 * 1024)
                                var lastShown = done
                                // v4.24: slow-drip deadline +
                                // periodic fsync, so kept
                                // resume bytes survive a kill
                                // and a drip cannot hold the
                                // update forever.
                                val throughput =
                                    UpdateDownloadPolicy
                                        .ThroughputWindow(
                                            android.os.SystemClock
                                                .elapsedRealtime(),
                                            done,
                                        )
                                // v4.48 Enh 5: pace to the
                                // data-saver speed cap,
                                // manual transfers too.
                                val throttle =
                                    UpdateTransferThrottle(
                                        updateSpeedCapKbPerSec(),
                                        android.os.SystemClock
                                            .elapsedRealtime(),
                                        done,
                                    )
                                var lastSynced = done
                                // v4.41: gate recheck is
                                // byte- AND time-bound.
                                var lastGateCheckDone = done
                                var lastGateCheckAtMs =
                                    android.os.SystemClock
                                        .elapsedRealtime()
                                while (true) {
                                    currentCoroutineContext()
                                        .ensureActive()
                                    val read = input.read(buffer)
                                    if (read < 0) break
                                    // v3.24: never write past the
                                    // published size, however much
                                    // the server sends.
                                    val allowed =
                                        UpdateDownloadPolicy
                                            .bytesToWrite(
                                                done,
                                                release.apkSizeBytes,
                                                read,
                                            )
                                    if (allowed <= 0) break
                                    out.write(buffer, 0, allowed)
                                    done += allowed
                                    // v4.31: APK bytes count
                                    // in the same ledger as
                                    // song downloads.
                                    recordUpdateUsage(
                                        allowed.toLong(),
                                    )
                                    if (done - lastSynced >=
                                        4L * 1024L * 1024L
                                    ) {
                                        out.flush()
                                        out.fd.sync()
                                        lastSynced = done
                                    }
                                    if (throughput.shouldAbort(
                                            android.os.SystemClock
                                                .elapsedRealtime(),
                                            done,
                                        )
                                    ) {
                                        out.flush()
                                        out.fd.sync()
                                        throw IOException(
                                            "update download " +
                                                "too slow; " +
                                                "resume kept",
                                        )
                                    }
                                    if (allowed < read) break
                                    // v4.32 mid-transfer
                                    // gate recheck: an auto
                                    // transfer parks with
                                    // .part kept when Wi-Fi
                                    // drops / budget fills;
                                    // manual never. v4.41:
                                    // recheck every 256 KB
                                    // OR 5 s of moving
                                    // bytes, so a slow drip
                                    // cannot spend metered
                                    // data unchecked.
                                    val gateNowMs =
                                        android.os.SystemClock
                                            .elapsedRealtime()
                                    if (UpdateDownloadPolicy
                                            .gateRecheckDue(
                                                done -
                                                    lastGateCheckDone,
                                                gateNowMs -
                                                    lastGateCheckAtMs,
                                            )
                                    ) {
                                        lastGateCheckDone = done
                                        lastGateCheckAtMs =
                                            gateNowMs
                                        // v4.48 Enh 5: the cap
                                        // follows the live
                                        // connection/queue —
                                        // a changed cap
                                        // re-baselines pacing
                                        // from here, an
                                        // unchanged one keeps
                                        // its average honest.
                                        val liveCap =
                                            updateSpeedCapKbPerSec()
                                        if (liveCap !=
                                            throttle.capKbPerSec
                                        ) {
                                            throttle.rebase(
                                                liveCap,
                                                gateNowMs,
                                                done,
                                            )
                                        }
                                        // v4.53 Core 1:
                                        // mid-transfer
                                        // recheck includes
                                        // the schedule for
                                        // AUTO origin — the
                                        // window closing
                                        // mid-APK parks
                                        // with .part kept.
                                        if (autoGateBlocked(
                                                manualOverride,
                                                origin,
                                            )
                                        ) {
                                            out.flush()
                                            out.fd.sync()
                                            throw GatePaused()
                                        }
                                    }
                                    if (done - lastShown >=
                                        256 * 1024L
                                    ) {
                                        lastShown = done
                                        setStateIfCurrent(
                                            generation,
                                            UpdateState.Downloading(
                                                percent = UpdateLogic
                                                    .percent(
                                                        done,
                                                        release
                                                            .apkSizeBytes,
                                                    ),
                                                doneBytes = done,
                                                totalBytes = release
                                                    .apkSizeBytes,
                                                versionName = release
                                                    .versionName,
                                            ),
                                        )
                                    }
                                    // v4.48 Enh 5 pacing:
                                    // wait out the cap
                                    // after publishing
                                    // progress, so the
                                    // screen never lags
                                    // the bytes. delay is
                                    // cancellable — cancel
                                    // lands at once, .part
                                    // and ledger kept by
                                    // the cancel path.
                                    val paceMs = throttle
                                        .delayMs(
                                            android.os.SystemClock
                                                .elapsedRealtime(),
                                            done,
                                        )
                                    if (paceMs > 0L) {
                                        delay(paceMs)
                                    }
                                }
                                out.flush()
                                out.fd.sync()
                            }
                        }
                        return null to null
                    }
                }
            } finally {
                connection.disconnect()
                if (activeConnection === connection) {
                    activeConnection = null
                }
            }
        }
    }

    /** Server-asked wait from this response, if any (v4.11). */
    private fun retryAfter(
        connection: HttpURLConnection,
    ): Long? = UpdateDownloadPolicy.parseRetryAfterMs(
        connection.getHeaderField("Retry-After"),
        System.currentTimeMillis(),
    )

    /** Complete .part -> verified installable APK (or honest fail). */
    private fun finishDownloaded(
        release: LatestRelease,
        file: File,
        part: File,
        generation: Int,
    ) {
        // v4.18: cancelled/superseded transfer finishing
        // late must not rename or publish state.
        if (generation != downloadGeneration.get()) return
        val context = getApplication<Application>()
        // v4.24: a complete old .part is durable before
        // rename; copy fallback syncs the destination
        // before the .part is removed.
        runCatching {
            java.io.FileOutputStream(part, true).use {
                it.flush()
                it.fd.sync()
            }
        }.onFailure { e ->
            if (e is IOException) {
                setStateIfCurrent(generation, UpdateState.Failed(
                    if (UpdateDownloadPolicy
                            .isStorageError(e.message)
                    ) {
                        context.getString(
                            R.string.err_update_no_space_detail,
                            UpdateLogic.formatBytes(
                                release.apkSizeBytes,
                            ),
                            UpdateLogic.formatBytes(
                                availableBytes(context),
                            ),
                        )
                    } else {
                        text(R.string.err_update_could_not_save)
                    },
                    canRetry = true,
                ))
                return
            }
        }
        // v4.40: re-check after the sync — a stale
        // generation must not delete/rename over
        // the newer transfer's files.
        if (generation != downloadGeneration.get()) return
        file.delete()
        if (!part.renameTo(file)) {
            // Same-volume rename should not fail; copy as the
            // fallback so a complete download is never lost.
            try {
                part.inputStream().use { input ->
                    java.io.FileOutputStream(file).use { out ->
                        input.copyTo(out)
                        out.flush()
                        out.fd.sync()
                    }
                }
                part.delete()
            } catch (e: IOException) {
                setStateIfCurrent(generation, UpdateState.Failed(
                    if (UpdateDownloadPolicy.isStorageError(e.message)) {
                        context.getString(
                            R.string.err_update_no_space_detail,
                            UpdateLogic.formatBytes(release.apkSizeBytes),
                            UpdateLogic.formatBytes(
                                availableBytes(context),
                            ),
                        )
                    } else {
                        text(R.string.err_update_could_not_save)
                    },
                    canRetry = true,
                ))
                return
            }
        }
        // v3.37: the pending record is cleared only AFTER
        // validation passes. Clearing it first meant a process
        // death between the rename and ReadyToInstall orphaned
        // the finished APK — next launch forgot it and the
        // whole update downloaded again. With the record kept,
        // resumePendingDownload finds the final file and the
        // reuse path above offers it with no transfer.
        val check = validateApk(context, file, release)
        // v4.40: every mutation below — remembered
        // release, pending record, kept file, state,
        // proven-bad delete — runs only while this
        // generation is still current, atomically.
        // A stale finish clears nothing of the
        // newer transfer's.
        runIfCurrent(generation) {
            // v4.10: size/checksum/version mismatch
            // = stale release metadata; Retry must
            // re-check fresh.
            if (UpdateLogic.verdictMeansStaleRelease(
                    check.verdict,
                )
            ) {
                lastRelease = null
            }
            // v4.15: unverifiable keeps the pending
            // record too, so process death cannot
            // orphan the kept APK and force a full
            // re-download on next launch.
            if (check.verdict !is
                UpdateLogic.ApkVerdict.Unverifiable
            ) {
                clearPendingDownload()
            }
            _downloadDialogHidden.value = false
            _state.value = when (val verdict = check.verdict) {
                is UpdateLogic.ApkVerdict.Ok -> {
                    keptInstallFile = file
                    UpdateState.ReadyToInstall(
                        file,
                        check.versionName.ifEmpty {
                            release.versionName
                        },
                    )
                }
                is UpdateLogic.ApkVerdict.Bad -> {
                    keptInstallFile = null
                    file.delete()
                    UpdateState.Failed(
                        verdict.message.resolve(context),
                        canRetry = true,
                    )
                }
                // v4.14: keep the downloaded file;
                // retrying the verification must not
                // cost a re-download.
                is UpdateLogic.ApkVerdict.Unverifiable -> {
                    keptInstallFile = file
                    UpdateState.Failed(
                        verdict.message.resolve(context),
                        canRetry = true,
                    )
                }
            }
        }
    }
    /**
     * On launch, pick up an update download that was running
     * when the app was last killed: the .part kept its bytes,
     * so the transfer resumes from there quietly (Settings
     * shows progress; Ready/Failed surface the dialog). A
     * legacy DownloadManager job from an older version is
     * removed and its external partial discarded — its bytes
     * were never verifiable mid-transfer.
     */
    private fun resumePendingDownload() {
        val pendingId = settings.updateDownloadId
        if (pendingId == 0L) return
        val release = LatestRelease(
            versionCode = settings.updateDownloadVersionCode,
            versionName = settings.updateDownloadVersionName,
            apkUrl = settings.updateDownloadUrl,
            apkSha256 = settings.updateDownloadSha256,
            apkSizeBytes = settings.updateDownloadSizeBytes,
            // The pinned URL itself names the variant (v3.29),
            // so a resumed split stays a split across restarts.
            abi = UpdateLogic.abiForApkUrl(settings.updateDownloadUrl)
                ?: UpdateLogic.ABI_UNIVERSAL,
        )
        if (release.versionCode <= 0L || !isTrusted(release)) {
            clearPendingDownload()
            return
        }
        if (UpdateDownloadPolicy.pendingResumeAction(
                installedVersionCode =
                    UpdateChecker.installedVersionCode(
                        getApplication(),
                    ),
                pendingVersionCode = release.versionCode,
                finalFileExists =
                    updateFile(getApplication(), release).exists(),
            ) ==
            UpdateDownloadPolicy.PendingResumeAction.DROP_INSTALLED
        ) {
            // Already installed (or older): drop only THIS
            // variant's kept bytes — .part and final APK alike
            // (v3.37: the final file used to linger forever).
            partFile(getApplication(), release).delete()
            updateFile(getApplication(), release).delete()
            clearPendingDownload()
            return
        }
        if (pendingId != OWN_DOWNLOAD_ID) {
            // Pre-v3.21 DownloadManager job: stop it; the
            // resumable download below starts from its own
            // .part (usually empty the first time).
            try {
                val manager = getApplication<Application>()
                    .getSystemService(Context.DOWNLOAD_SERVICE)
                        as android.app.DownloadManager
                manager.remove(pendingId)
            } catch (_: Exception) {
                // Already gone — migration is still complete.
            }
            legacyUpdateFile(getApplication()).delete()
        }
        lastRelease = release
        // v4.53 Core 2: Later snooze — relaunch
        // never auto-starts the version Chief put
        // off. Pending record and kept .part stay
        // exactly as they are; the Settings row
        // names the pause, and a manual tap (or the
        // snooze expiring, or a newer version) ends
        // it. An expired/other-version snooze is
        // cleared so it cannot bind by accident.
        if (snoozed(release.versionCode)) {
            _downloadDialogHidden.value = true
            // Never clobber a live Installing state
            // reconcile just published.
            if (_state.value !is UpdateState.Installing) {
                _state.value = UpdateState.Idle
            }
            return
        }
        if (settings.updateLaterSnoozeVersionCode > 0L) {
            clearSnooze()
        }
        when (UpdateDownloadPolicy.launchResumeGate(
            installing = _state.value is UpdateState.Installing,
            wifiOnlyDownloads = settings.wifiOnlyDownloads,
            metered = isMetered(getApplication()),
            budgetPaused = budgetPaused(),
            // v4.53 Core 1: the launch resume obeys
            // the download schedule like every other
            // automatic start.
            scheduleWait = maintenanceScheduleWait(),
        )) {
            UpdateDownloadPolicy.LaunchResumeGate.WAIT_INSTALLING ->
                return
            UpdateDownloadPolicy.LaunchResumeGate.WAIT_WIFI,
            UpdateDownloadPolicy.LaunchResumeGate
                .WAIT_SCHEDULE -> {
                _downloadDialogHidden.value = false
                _state.value = UpdateState.Available(
                    release, sizeWarningFor(release),
                )
                // v4.32: wake once when suitable
                // network appears instead of waiting
                // for the next launch.
                registerGateWake(release)
                return
            }
            UpdateDownloadPolicy.LaunchResumeGate.RESUME -> Unit
        }
        _downloadDialogHidden.value = true
        startDownload(release, manualOverride = false)
    }

    /**
     * Dialog Cancel (v4.39): parks through the shared
     * [parkCancelledTransfer], exactly like the
     * notification Cancel — .part/kept APK are never
     * deleted, the pending record clears so nothing
     * auto-resumes, and the state returns to
     * Available with the kept bytes ready to resume.
     * The dialog stays visible showing that truth.
     */
    fun cancelDownload() {
        parkCancelledTransfer(dialogHidden = false)
    }

    /**
     * Hand the downloaded APK to the system installer. Android always
     * asks the user to tap "Install" once — that tap cannot be skipped.
     *
     * The file is re-verified here (it may have been replaced or
     * damaged since the download finished), and the permission is read
     * LIVE from the PackageManager on every call — never a cached flag
     * — so a grant made in system Settings takes effect immediately.
     */
    fun installUpdate(file: File) {
        // Single-flight (v3.57): an install already in
        // flight is never joined by a second launch.
        if (_state.value is UpdateState.Installing) return
        // Verification hashes the whole APK — never on the UI thread.
        if (!validating.compareAndSet(false, true)) return
        // v4.44 claim token: generation + exact state /
        // file / release. Every publish, delete,
        // permission step and the installer launch
        // below rechecks it under the claim lock;
        // dismiss (Later) invalidates it.
        val claimedState = _state.value
        val claimedRelease = lastRelease
        val claim = newInstallClaim(claimedState, file)
        val versionName = when (claimedState) {
            is UpdateState.ReadyToInstall ->
                claimedState.versionName
            is UpdateState.NeedsPermission ->
                claimedState.versionName
            else -> claimedRelease?.versionName.orEmpty()
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val context = getApplication<Application>()
                if (!file.exists()) {
                    publishIfClaimLive(
                        claim,
                        UpdateState.Failed(
                            text(R.string.err_update_gone),
                            canRetry = true,
                        ),
                    ) { keptInstallFile = null }
                    return@launch
                }
                // Signing validation unchanged, against
                // the claimed release exactly.
                val check = validateApk(
                    context, file, claimedRelease,
                )
                if (check.verdict is UpdateLogic.ApkVerdict.Bad) {
                    // Delete only while the claim lives:
                    // after Later the kept APK stays.
                    publishIfClaimLive(
                        claim,
                        UpdateState.Failed(
                            check.verdict.message
                                .resolve(context),
                            canRetry = true,
                        ),
                    ) {
                        keptInstallFile = null
                        if (InstallClaimPolicy
                                .fileMatches(claim, file)
                        ) {
                            file.delete()
                        }
                    }
                    return@launch
                }
                if (check.verdict is
                    UpdateLogic.ApkVerdict.Unverifiable
                ) {
                    // v4.14: transient verify failure keeps
                    // the kept APK; never install unverified.
                    publishIfClaimLive(
                        claim,
                        UpdateState.Failed(
                            check.verdict.message
                                .resolve(context),
                            canRetry = true,
                        ),
                    ) { keptInstallFile = file }
                    return@launch
                }
                if (!InstallHotfixPolicy.installSpaceOk(
                        availableBytes(context), file.length(),
                    )
                ) {
                    publishIfClaimLive(
                        claim,
                        UpdateState.Failed(
                            context.getString(
                                R.string
                                    .err_update_install_no_space,
                                UpdateLogic.formatBytes(
                                    file.length(),
                                ),
                                UpdateLogic.formatBytes(
                                    availableBytes(context),
                                ),
                            ),
                            canRetry = true,
                        ),
                    ) { keptInstallFile = file }
                    return@launch
                }
                if (!context.packageManager
                        .canRequestPackageInstalls()
                ) {
                    publishIfClaimLive(
                        claim,
                        UpdateState.NeedsPermission(
                            file, versionName,
                        ),
                    ) { keptInstallFile = file }
                    return@launch
                }
                // Commit point: Installing publishes only
                // while the claim lives. After this, a
                // dismiss only hides the dialog (the
                // installer launch below is committed).
                val installing = UpdateState.Installing(
                    file, versionName,
                )
                if (!publishIfClaimLive(claim, installing) {
                        keptInstallFile = file
                    }
                ) {
                    return@launch
                }
                try {
                    // Default: v3.50-proven ACTION_VIEW
                    // route; session only as fallback.
                    installDefaultRoute(context, file, versionName)
                } catch (_: Exception) {
                    publishIfState(
                        installing,
                        UpdateState.Failed(
                            text(
                                R.string
                                    .err_update_installer_failed,
                            ),
                            canRetry = true,
                        ),
                    ) {
                        settings.clearInstallAttempt()
                        keptInstallFile = file
                    }
                }
            } finally {
                validating.set(false)
            }
        }
    }

    /**
     * Default install route (Chief order, v3.53): the
     * route that installed v3.50 on his phone — the
     * verified APK handed to the system installer with
     * ACTION_VIEW + FileProvider, exactly like tapping
     * the downloaded arm64 file. The attempt is persisted
     * first so the next launch reconciles the outcome.
     * Only if that launch itself fails does the
     * PackageInstaller session run, as fallback.
     */
    private fun installDefaultRoute(
        context: Context,
        file: File,
        versionName: String,
    ) {
        val release = lastRelease
        settings.saveInstallAttempt(
            versionCode = release?.versionCode ?: -1L,
            versionName = versionName.ifEmpty {
                release?.versionName.orEmpty()
            },
            apkUrl = release?.apkUrl.orEmpty(),
            apkSha256 = release?.apkSha256.orEmpty(),
            apkSizeBytes = release?.apkSizeBytes ?: -1L,
            fileName = file.name,
            atMs = System.currentTimeMillis(),
        )
        abandonStaleOwnSessions(context)
        installRoute =
            InstallHotfixPolicy.InstallRoute.VIEW_INTENT
        installDefinitiveFailure = false
        installFallbackUsed = false
        installerAppeared = false
        installLaunchedAtMs = System.currentTimeMillis()
        settings.lastInstallResult =
            "view-launched v$versionName"
        try {
            launchInstaller(context, file)
            startInstallWatchdog()
        } catch (e: Exception) {
            if (!InstallHotfixPolicy.shouldFallbackToSession(
                    viewLaunchFailed = true,
                    keptFileExists = file.exists(),
                )
            ) {
                throw e
            }
            settings.lastInstallResult =
                "fallback-session: " +
                    (e.javaClass.simpleName + " " + (e.message ?: ""))
            installFallbackUsed = true
            installViaSession(context, file, versionName)
        }
    }

    /**
     * Installing watchdog (v3.55, single-flight
     * v3.57): never sit on "Installing" forever, and
     * never stack a second installer over a live one.
     * Foreground silence past the bound with the
     * installer NEVER having appeared = the handoff
     * died silently (Chief's v3.54 phone bug): fall
     * back once to the session, then fail honestly
     * with Retry from the kept APK. Once an installer
     * has appeared, always wait here — the receiver
     * or the return handler settles the attempt.
     */
    private fun startInstallWatchdog() {
        installWatchdogJob?.cancel()
        installWatchdogJob = viewModelScope.launch(
            Dispatchers.IO,
        ) {
            while (_state.value is UpdateState.Installing) {
                delay(2_000L)
                val state = _state.value
                    as? UpdateState.Installing ?: break
                // Landed while we waited (v3.92): the
                // version on the phone is the truth.
                val target = lastRelease?.versionCode ?: -1L
                if (target > 0L &&
                    UpdateChecker.installedVersionCode(
                        getApplication(),
                    ) >= target
                ) {
                    settings.lastInstallResult =
                        "installed v" + state.versionName
                    settings.clearInstallAttempt()
                    keptInstallFile = null
                    _state.value = UpdateState.UpToDate
                    break
                }
                when (InstallHotfixPolicy.watchdogAction(
                    route = installRoute,
                    elapsedMs = System.currentTimeMillis() -
                        installLaunchedAtMs,
                    appForeground = appForeground,
                    fallbackUsed = installFallbackUsed,
                    installerAppeared = installerAppeared,
                    foregroundContinuousMs =
                        if (appForeground) {
                            System.currentTimeMillis() -
                                foregroundSinceMs
                        } else {
                            0L
                        },
                )) {
                    InstallHotfixPolicy.WatchdogAction.WAIT ->
                        Unit
                    InstallHotfixPolicy.WatchdogAction
                        .FALLBACK_TO_SESSION -> {
                        val context =
                            getApplication<Application>()
                        settings.lastInstallResult =
                            "fallback-session: view installer " +
                                "never appeared (single-flight)"
                        installFallbackUsed = true
                        try {
                            installViaSession(
                                context, state.file,
                                state.versionName,
                            )
                        } catch (_: Exception) {
                            installFailed(
                                "installer did not open",
                            )
                            break
                        }
                    }
                    InstallHotfixPolicy.WatchdogAction.FAIL -> {
                        installFailed(
                            "installer did not finish",
                        )
                        break
                    }
                }
            }
        }
    }

    /** MainActivity lifecycle: installer on top = paused. */
    fun onAppPaused() {
        appForeground = false
        foregroundSinceMs = 0L
        // v4.52 Enh 1: flush buffered updater usage on
        // ON_PAUSE with the terminal commit, so a
        // process kill while backgrounded cannot lose
        // measured bytes behind the batching buffer.
        // Exactly-once: the accumulator drains, a
        // second flush (or the terminal one) writes
        // nothing for the same bytes.
        flushUpdateUsage()
        if (_state.value is UpdateState.Installing) {
            // Sticky per attempt (v3.57): an installer
            // has had the screen, so no second installer
            // may ever be auto-launched for this attempt.
            installerAppeared = true
        }
    }

    fun onAppResumed() {
        appForeground = true
        foregroundSinceMs = System.currentTimeMillis()
        onReturnedFromSettings()
        // Updater lane park (v4.38): a transfer that
        // could not start its foreground lane from the
        // background resumes now that the app is in
        // front — same release, same kept .part, same
        // Wi-Fi/budget gates (a blocked gate re-parks
        // on the network wake instead of forcing data).
        val parked = foregroundParkedRelease
        if (parked != null) {
            foregroundParkedRelease = null
            val available = _state.value as?
                UpdateState.Available
            // v4.53 Core 2: Later outranks the
            // foreground resume too. Core 1: the
            // autoGateBlocked recheck below includes
            // the schedule for this AUTO resume.
            if (available?.release == parked &&
                !snoozed(parked.versionCode)
            ) {
                if (autoGateBlocked(manualOverride = false)) {
                    registerGateWake(parked)
                } else {
                    _downloadDialogHidden.value = true
                    startDownload(
                        parked, manualOverride = false,
                    )
                }
            }
        }
        // v3.92: returning to our app does NOT prove
        // the install died — Android keeps installing
        // in the background (Chief v3.80: Installing,
        // then our false Failed + Retry stacked a
        // second installer). The watchdog settles
        // only on continuous-foreground bound,
        // absolute bound, receiver result, or the
        // landed-version poll. Nothing launches here.
    }
    /**
     * Fallback only (v3.53): PackageInstaller session.
     * The v3.50-proven ACTION_VIEW route above is the
     * default; this runs only when that launch fails.
     * Install through a PackageInstaller session (v3.49) —
     * the fix for the silent handoff death. The verified APK
     * is streamed into the session (no FileProvider URI for
     * an OEM installer to refuse), the attempt is persisted
     * BEFORE commit, and Android reports the real outcome to
     * [InstallResultReceiver]: confirmation needed, success, or the
     * exact failure reason. Same package/signer/version were
     * already proven by validateApk; nothing here changes
     * signing, data, library or categories.
     */
    /**
     * Abandon our own stale PackageInstaller sessions
     * before launching (v3.77): a leftover session
     * from an earlier install queues ahead of the
     * new one in Android and the update sticks on
     * "Installing" behind it. Active installs and
     * other packages are never touched.
     */
    private fun abandonStaleOwnSessions(context: Context) {
        runCatching {
            val installer =
                context.packageManager.packageInstaller
            val own = installer.mySessions.map { info ->
                InstallHotfixPolicy.OwnSession(
                    sessionId = info.sessionId,
                    appPackageName = info.appPackageName,
                    isActive = info.isActive,
                )
            }
            InstallHotfixPolicy.staleSessionsToAbandon(
                own, context.packageName,
            ).forEach { id ->
                runCatching { installer.abandonSession(id) }
            }
        }
    }

    private fun installViaSession(
        context: Context,
        file: File,
        versionName: String,
    ) {
        val release = lastRelease
        settings.saveInstallAttempt(
            versionCode = release?.versionCode ?: -1L,
            versionName = versionName.ifEmpty {
                release?.versionName.orEmpty()
            },
            apkUrl = release?.apkUrl.orEmpty(),
            apkSha256 = release?.apkSha256.orEmpty(),
            apkSizeBytes = release?.apkSizeBytes ?: -1L,
            fileName = file.name,
            atMs = System.currentTimeMillis(),
        )
        abandonStaleOwnSessions(context)
        installWatchdogJob?.cancel()
        installRoute =
            InstallHotfixPolicy.InstallRoute.SESSION
        installerAppeared = false
        installLaunchedAtMs = System.currentTimeMillis()
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(
            PackageInstaller.SessionParams.MODE_FULL_INSTALL,
        ).apply {
            setAppPackageName(context.packageName)
            setSize(file.length())
            // Scanner audit (v3.99): the user ALWAYS
            // confirms the install. No silent-update
            // permission, no silent-install flag —
            // the receiver launches Android's confirmation
            // exactly as before.
            if (Build.VERSION.SDK_INT >= 31) {
                setRequireUserAction(
                    PackageInstaller.SessionParams
                        .USER_ACTION_REQUIRED,
                )
            }
        }
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                session.openWrite(
                    "base.apk", 0L, file.length(),
                ).use { out ->
                    file.inputStream().use { input ->
                        input.copyTo(out)
                    }
                    session.fsync(out)
                }
                // Explicit InstallResultReceiver component
                // (v3.53): the result reaches a manifest
                // receiver even if this process/ViewModel
                // is gone, and FLAG_MUTABLE on API 31+ lets
                // Android fill in the status extras.
                val statusIntent = Intent(
                    context, InstallResultReceiver::class.java,
                ).setAction(
                    InstallResultReceiver.ACTION_INSTALL_STATUS,
                ).setPackage(context.packageName)
                val pending = PendingIntent.getBroadcast(
                    context,
                    sessionId,
                    statusIntent,
                    InstallHotfixPolicy.pendingIntentFlags(
                        Build.VERSION.SDK_INT,
                    ),
                )
                session.commit(pending.intentSender)
            }
            settings.lastInstallResult =
                "session-committed v$versionName"
            startInstallWatchdog()
        } catch (e: Exception) {
            try {
                installer.abandonSession(sessionId)
            } catch (_: Exception) {
                // Already gone — the fallback still runs.
            }
            throw e
        }
    }

    /** True while an install-time verification is running (double-tap guard). */
    private val validating = java.util.concurrent.atomic.AtomicBoolean(false)

    // v4.44 install-claim token: generation + exact
    // state/file/release, rechecked under this lock
    // before every publish/delete/permission/installer
    // launch. Dismiss (Later) invalidates it, so a
    // validation finishing after Later acts on
    // nothing — no dialog pop-back, no kept-APK
    // delete, no installer launch.
    private val installClaimGeneration =
        java.util.concurrent.atomic.AtomicLong(0L)
    private val installClaimLock = Any()

    private fun newInstallClaim(
        state: UpdateState,
        file: File,
    ): InstallClaimPolicy.Claim = synchronized(installClaimLock) {
        InstallClaimPolicy.claim(
            installClaimGeneration.incrementAndGet(),
            state, file, lastRelease,
        )
    }

    private fun invalidateInstallClaim() {
        synchronized(installClaimLock) {
            installClaimGeneration.incrementAndGet()
        }
    }

    /**
     * Publish [next] only while [claim] is still live
     * (checked + written under the claim lock, so a
     * dismiss in the race window wins). [beforePublish]
     * runs inside the same locked step (kept-file
     * bookkeeping / the Bad-verdict delete).
     */
    private fun publishIfClaimLive(
        claim: InstallClaimPolicy.Claim,
        next: UpdateState,
        beforePublish: () -> Unit = {},
    ): Boolean = synchronized(installClaimLock) {
        if (!InstallClaimPolicy.isLive(
                claim, installClaimGeneration.get(),
                _state.value, lastRelease,
            )
        ) {
            false
        } else {
            beforePublish()
            _state.value = next
            true
        }
    }

    /**
     * Post-commit publish: after Installing is
     * committed the claim state no longer matches, so
     * a launch-failure Failed may publish only over
     * that exact Installing state.
     */
    private fun publishIfState(
        expected: UpdateState,
        next: UpdateState,
        beforePublish: () -> Unit = {},
    ): Boolean = synchronized(installClaimLock) {
        if (_state.value != expected) {
            false
        } else {
            beforePublish()
            _state.value = next
            true
        }
    }

    /**
     * Called every time the app comes back to the foreground
     * (MainActivity observes ON_RESUME). This is the fix for the stuck
     * "Allow installs from this app" dialog (v2.3):
     *
     * Before v2.3 nothing ever ran when the user returned from Android's
     * "Install unknown apps" screen, so the state stayed NeedsPermission
     * forever — the dialog sat on screen even though the toggle was ON,
     * and the Settings status line kept saying "Allow installs from this
     * app to finish the update".
     *
     * Now the live permission is re-checked on every return:
     *  - Still off: do nothing — the dialog correctly stays.
     *  - Now on: leave NeedsPermission (so the permission dialog goes
     *    away and the status line refreshes), move to ReadyToInstall,
     *    and open the system installer with the ALREADY-downloaded APK
     *    — no re-download, no extra tap. The state change itself is the
     *    guard: a second resume sees ReadyToInstall, not
     *    NeedsPermission, so the installer can never launch twice.
     *    If the user cancels the installer and comes back, the
     *    Ready-to-install dialog is there with Install to retry.
     *  - APK file gone (e.g. cleared while in Settings): Failed, so
     *    the user can check for updates again and re-download.
     *
     * Harmless in every other state: only NeedsPermission does anything.
     */
    fun onReturnedFromSettings() {
        val pending = _state.value as? UpdateState.NeedsPermission ?: return
        val context = getApplication<Application>()
        if (!context.packageManager.canRequestPackageInstalls()) return
        if (!validating.compareAndSet(false, true)) return
        // v4.44: settings-return gets the same claim
        // token + space check as installUpdate. A
        // Later during validation invalidates the
        // claim: no publish, no delete, no launch.
        val claimedRelease = lastRelease
        val claim = newInstallClaim(pending, pending.file)
        // Verification hashes the whole APK — never on the UI thread.
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (!pending.file.exists()) {
                    publishIfClaimLive(
                        claim,
                        UpdateState.Failed(
                            text(R.string.err_update_gone),
                            canRetry = true,
                        ),
                    ) { keptInstallFile = null }
                    return@launch
                }
                val check = validateApk(
                    context, pending.file, claimedRelease,
                )
                if (check.verdict is UpdateLogic.ApkVerdict.Bad) {
                    publishIfClaimLive(
                        claim,
                        UpdateState.Failed(
                            check.verdict.message
                                .resolve(context),
                            canRetry = true,
                        ),
                    ) {
                        keptInstallFile = null
                        if (InstallClaimPolicy.fileMatches(
                                claim, pending.file,
                            )
                        ) {
                            pending.file.delete()
                        }
                    }
                    return@launch
                }
                if (check.verdict is
                    UpdateLogic.ApkVerdict.Unverifiable
                ) {
                    publishIfClaimLive(
                        claim,
                        UpdateState.Failed(
                            check.verdict.message
                                .resolve(context),
                            canRetry = true,
                        ),
                    ) { keptInstallFile = pending.file }
                    return@launch
                }
                // v4.44 space check (was missing here):
                // same floor as installUpdate.
                if (!InstallHotfixPolicy.installSpaceOk(
                        availableBytes(context),
                        pending.file.length(),
                    )
                ) {
                    publishIfClaimLive(
                        claim,
                        UpdateState.Failed(
                            context.getString(
                                R.string
                                    .err_update_install_no_space,
                                UpdateLogic.formatBytes(
                                    pending.file.length(),
                                ),
                                UpdateLogic.formatBytes(
                                    availableBytes(context),
                                ),
                            ),
                            canRetry = true,
                        ),
                    ) { keptInstallFile = pending.file }
                    return@launch
                }
                // Permission re-read live at commit: if it
                // was revoked during validation, stay in
                // NeedsPermission, launch nothing.
                if (!context.packageManager
                        .canRequestPackageInstalls()
                ) {
                    return@launch
                }
                val installing = UpdateState.Installing(
                    pending.file, pending.versionName,
                )
                if (!publishIfClaimLive(claim, installing) {
                        keptInstallFile = pending.file
                    }
                ) {
                    return@launch
                }
                try {
                    installDefaultRoute(
                        context, pending.file,
                        pending.versionName,
                    )
                } catch (_: Exception) {
                    publishIfState(
                        installing,
                        UpdateState.Failed(
                            text(
                                R.string
                                    .err_update_installer_failed,
                            ),
                            canRetry = true,
                        ),
                    ) {
                        settings.clearInstallAttempt()
                        keptInstallFile = pending.file
                    }
                }
            } finally {
                validating.set(false)
            }
        }
    }

    /**
     * Opens Android's "Allow from this source" screen for this app,
     * falling back to the app's system Settings page on devices where
     * that screen is unavailable.
     */
    /**
     * Manual one-tap route (v3.92): the kept, verified
     * APK handed to Android again via the proven
     * ACTION_VIEW route — no re-download. Only when
     * no kept file exists does the browser open the
     * published arm64 link.
     */
    fun manualInstall() {
        // v4.53 Core 2: a manual install tap ends
        // any Later snooze at once.
        clearSnooze()
        val kept = keptInstallFile?.takeIf { it.exists() }
        if (kept != null) {
            // Stacking guard (v3.94): manual route must not
            // bypass retry()'s wait — a young attempt with no
            // definitive failure may still be installing in
            // Android; launching again stacks two installers.
            if (InstallHotfixPolicy.retryMustWait(
                    launchedAtMs = installLaunchedAtMs,
                    nowMs = System.currentTimeMillis(),
                    installerAppeared = installerAppeared,
                    definitiveFailure = installDefinitiveFailure,
                )
            ) {
                _state.value = UpdateState.Installing(
                    kept,
                    lastRelease?.versionName.orEmpty(),
                )
                startInstallWatchdog()
                return
            }
            installDefinitiveFailure = true
            installUpdate(kept)
            return
        }
        // v4.12: browser fallback only for a trusted
        // pinned release; anything else re-checks instead
        // of opening an unguarded URL.
        val release = lastRelease
        if (release == null || !isTrusted(release)) {
            checkManually()
            return
        }
        val url = release.apkUrl
        runCatching {
            getApplication<Application>().startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    fun openUnknownSourcesSettings(context: Context) {
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            try {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:${context.packageName}")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    },
                )
            } catch (_: Exception) {
                // Nothing sensible left to open; the dialog's steps
                // still tell the user where to go manually.
            }
        }
    }

    private fun launchInstaller(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
        // Explicit grants (v3.49): the intent flag alone did
        // not survive every OEM installer's trampoline, which
        // is one way the old handoff died silently. Grant the
        // installer packages directly and carry the URI in
        // ClipData so the grant travels with the intent.
        for (installerPackage in listOf(
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
        )) {
            try {
                context.grantUriPermission(
                    installerPackage, uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            } catch (_: Exception) {
                // Package absent on this phone — fine.
            }
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            clipData = ClipData.newUri(
                context.contentResolver, "update", uri,
            )
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_ACTIVITY_NEW_TASK,
            )
        }
        context.startActivity(intent)
    }

    /**
     * "Later"/"Hide" — never forced. While downloading
     * or installing this only hides the dialog (Hide:
     * the transfer/install continues, Settings shows
     * progress, and no snooze is set). In every other
     * state it is Later (v4.53 Core 2): the gate wake
     * disarms AND the version snoozes for 24 hours, so
     * neither a relaunch nor a wake auto-starts what
     * Chief just put off — before, dismiss cleared the
     * park but the pending record remained and the
     * next launch resumed it anyway. The pending
     * record, kept .part and downloaded APK stay
     * exactly as they are; a manual Download tap or a
     * newer version ends the snooze at once.
     */
    fun dismiss() {
        // v4.44: Later invalidates any install claim
        // atomically with the state write — a
        // validation finishing after this publishes
        // nothing, deletes nothing, launches nothing.
        synchronized(installClaimLock) {
            installClaimGeneration.incrementAndGet()
            // v4.53 Core 2: Hide vs Later decided by
            // the one pure policy — Downloading and
            // Installing dismiss is Hide and never
            // snoozes a transfer already running.
            val stateKind = when (_state.value) {
                is UpdateState.Downloading -> "Downloading"
                is UpdateState.Installing -> "Installing"
                is UpdateState.Available -> "Available"
                is UpdateState.ReadyToInstall ->
                    "ReadyToInstall"
                is UpdateState.NeedsPermission ->
                    "NeedsPermission"
                is UpdateState.Failed -> "Failed"
                UpdateState.Checking -> "Checking"
                UpdateState.UpToDate -> "UpToDate"
                UpdateState.Idle -> "Idle"
            }
            val snoozeTarget =
                (_state.value as? UpdateState.Available)
                    ?.release?.let {
                        it.versionCode to it.versionName
                    } ?: lastRelease?.let {
                        it.versionCode to it.versionName
                    } ?: settings.updateDownloadVersionCode
                        .takeIf { it > 0L }?.let {
                            it to
                                settings
                                    .updateDownloadVersionName
                        }
            val action = UpdateDownloadPolicy
                .dismissAction(
                    stateKind = stateKind,
                    hasSnoozeTarget =
                        snoozeTarget != null &&
                            snoozeTarget.first > 0L,
                )
            if (action ==
                UpdateDownloadPolicy.DismissAction
                    .HIDE_INSTALLING ||
                action ==
                UpdateDownloadPolicy.DismissAction
                    .HIDE_DOWNLOADING
            ) {
                // Android's confirmation/result or the
                // transfer is still coming; hiding must
                // not pretend it is over, and must not
                // snooze it either.
                _downloadDialogHidden.value = true
            } else {
                // v4.20: dismissing Checking cancels its result;
                // the dialog must not pop back on its own.
                // v4.30: and cancels the job itself; the
                // overall deadline bounds the blocking read.
                if (_state.value is UpdateState.Checking) {
                    checkGeneration.incrementAndGet()
                    checkJob?.cancel()
                    checkJob = null
                    // v4.48 Core 6: dismiss closes the
                    // check's connections at once; the
                    // sockets do not linger to the
                    // deadline behind an Idle screen.
                    UpdateChecker.cancelActiveCheck()
                }
                // "Later" also drops a foreground park: the
                // parked transfer must not resume itself
                // after the user said not now (v4.38). The
                // kept .part stays for a manual Download.
                foregroundParkedRelease = null
                // v4.41: "Later" also unregisters the
                // gate wake — a network change must not
                // auto-start a transfer the user just
                // put off (the kept .part/pending stay
                // for a manual Download).
                unregisterGateWake(clearPark = true)
                // v4.53 Core 2: persist the snooze so
                // the next launch does not resume the
                // pending transfer anyway. Set after
                // the park clears; the sync inside
                // unregister already disarmed the
                // wakes, and wake arming also checks
                // the snooze itself.
                if (action ==
                    UpdateDownloadPolicy.DismissAction
                        .LATER_SNOOZE &&
                    snoozeTarget != null
                ) {
                    setSnooze(
                        snoozeTarget.first,
                        snoozeTarget.second,
                    )
                }
                _state.value = UpdateState.Idle
            }
        }
    }

    /**
     * Update APK home (v3.53): cacheDir/updates, created
     * before any StatFs/write. FileProvider serves it via
     * the updates_cache cache-path; the legacy filesDir
     * folder is only read for a kept APK/.part.
     */
    // v3.92: kept APK lives in filesDir, never cache
    // (Android may purge cache under storage pressure
    // while the installer is reading it — one way the
    // Installing screen died). Legacy cache folder is
    // read-only fallback for already-kept files.
    private fun updatesDir(context: Context): File =
        File(context.filesDir, "updates").apply { mkdirs() }

    private fun legacyUpdatesDir(context: Context): File =
        File(context.cacheDir, "updates").apply { mkdirs() }

    /** This variant's APK file, keyed by ABI + checksum. */
    private fun updateFile(
        context: Context,
        release: LatestRelease,
    ): File = File(
        updatesDir(context),
        UpdateLogic.updateApkFileName(release.abi, release.apkSha256),
    )

    /** This variant's resume file, keyed by ABI + checksum. */
    private fun partFile(
        context: Context,
        release: LatestRelease,
    ): File = File(
        updatesDir(context),
        UpdateLogic.updatePartFileName(release.abi, release.apkSha256),
    )

    /** Pre-v3.29 single-name files (adopted only on exact match). */
    private fun legacyUpdateApkFile(context: Context): File = File(
        updatesDir(context),
        UPDATE_APK_NAME,
    )

    private fun legacyPartFile(context: Context): File = File(
        updatesDir(context),
        "$UPDATE_APK_NAME.part",
    )

    /** Where pre-v3.21 versions put the DownloadManager file. */
    private fun legacyUpdateFile(context: Context): File = File(
        context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
        UPDATE_APK_NAME,
    )

    private fun clearPendingDownload() {
        // v4.53 Core 2: no pending record, no snooze
        // left naming a pause that no longer exists
        // (finished, cancelled or already installed).
        // Later never calls this — it keeps the
        // record and sets the snooze instead.
        settings.clearUpdateLaterSnooze()
        _laterSnooze.value = null
        settings.clearUpdateDownload()
        // v4.45: park flag cleared with the record;
        // disarm its Wi-Fi wake at once.
        runCatching {
            DownloadScheduleWork.sync(
                getApplication<Application>(),
            )
        }
    }

    /** The server body is not the published asset (v3.36). */
    private class WrongAssetBody(val status: Int) :
        IOException("wrong asset body, http $status")

    private class ApkCheck(
        val verdict: UpdateLogic.ApkVerdict,
        val versionName: String,
    )

    /**
     * Verify a downloaded file really is a newer build of this app
     * signed with the same key as the installed one, and (v2.56)
     * exactly the size and SHA-256 the release metadata published.
     * Read-only: the signing setup itself is never touched here.
     * A missing/untrusted [release] fails closed — without published
     * checksum metadata there is nothing safe to install.
     * Must be called off the UI thread (it hashes the whole file).
     */
    private fun validateApk(
        context: Context,
        file: File,
        release: LatestRelease?,
    ): ApkCheck {
        if (release == null || !isTrusted(release)) {
            return ApkCheck(
                UpdateLogic.ApkVerdict.Bad(
                    LocalizedMessage(R.string.err_update_untrusted_source),
                ),
                versionName = "",
            )
        }
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        val archive = try {
            pm.getPackageArchiveInfo(file.absolutePath, flags)
        } catch (_: Exception) {
            null
        } ?: return ApkCheck(
            UpdateLogic.apkVerdict(
                archivePackage = null,
                archiveVersionCode = null,
                expectedPackage = context.packageName,
                installedVersionCode = UpdateChecker.installedVersionCode(context),
                signerMatches = null,
                expectedSizeBytes = release.apkSizeBytes,
                actualSizeBytes = file.length(),
                expectedSha256 = release.apkSha256,
                actualSha256 = sha256Of(file),
                expectedVersionCode = release.versionCode,
            ),
            versionName = "",
        )
        val installed = try {
            pm.getPackageInfo(context.packageName, flags)
        } catch (_: Exception) {
            null
        }
        // v3.42: read the signer through BOTH PackageManager
        // paths. Some phones return no signingInfo for an
        // archive APK (v2-only builds especially), which used
        // to surface as a false "signed differently". The
        // legacy GET_SIGNATURES read (v1 signing is on again
        // from this version, same certificate) is the fallback
        // for both the archive and the installed package.
        val archiveSigners = signerDigests(archive).ifEmpty {
            signerDigests(
                try {
                    @Suppress("DEPRECATION")
                    pm.getPackageArchiveInfo(
                        file.absolutePath,
                        PackageManager.GET_SIGNATURES,
                    )
                } catch (_: Exception) {
                    null
                },
            )
        }
        val installedSigners = if (installed == null) {
            emptySet()
        } else {
            signerDigests(installed).ifEmpty {
                signerDigests(
                    try {
                        @Suppress("DEPRECATION")
                        pm.getPackageInfo(
                            context.packageName,
                            PackageManager.GET_SIGNATURES,
                        )
                    } catch (_: Exception) {
                        null
                    },
                )
            }
        }
        val signerMatches = if (
            archiveSigners.isEmpty() || installedSigners.isEmpty()
        ) {
            null
        } else {
            archiveSigners == installedSigners
        }
        return ApkCheck(
            UpdateLogic.apkVerdict(
                archivePackage = archive.packageName,
                archiveVersionCode = PackageInfoCompat.getLongVersionCode(archive),
                expectedPackage = context.packageName,
                installedVersionCode = UpdateChecker.installedVersionCode(context),
                signerMatches = signerMatches,
                expectedSizeBytes = release.apkSizeBytes,
                actualSizeBytes = file.length(),
                expectedSha256 = release.apkSha256,
                actualSha256 = sha256Of(file),
                installedSignerShort = UpdateLogic.shortSignerDigest(
                    installedSigners.firstOrNull(),
                ),
                archiveSignerShort = UpdateLogic.shortSignerDigest(
                    archiveSigners.firstOrNull(),
                ),
                expectedVersionCode = release.versionCode,
            ),
            versionName = archive.versionName.orEmpty(),
        )
    }

    /** SHA-256 of a file's bytes as lowercase hex, or null if unreadable. */
    private fun sha256Of(file: File): String? = try {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    } catch (_: Exception) {
        null
    }

    /** Hex digests of a package's signing certificates (compare-only). */
    private fun signerDigests(info: PackageInfo?): Set<String> {
        if (info == null) return emptySet()
        @Suppress("DEPRECATION")
        val legacySignatures = info.signatures
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners ?: legacySignatures
        } else {
            legacySignatures
        } ?: return emptySet()
        return signatures.map { signature ->
            java.security.MessageDigest.getInstance("SHA-256")
                .digest(signature.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    companion object {
        const val UPDATE_APK_NAME = "music-downloader-update.apk"
        private const val AUTO_CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L
        /** settings.updateDownloadId value for our own transfer. */
        private const val OWN_DOWNLOAD_ID = 1L

        /**
         * Updater foreground-lane status (v4.38), read
         * by DownloadService. Static because the
         * service must observe it without owning a
         * ViewModel; the live ViewModel publishes and
         * clears it, and a cleared ViewModel leaves it
         * null — never a stale "downloading" lane.
         */
        private val _laneStatus =
            MutableStateFlow<UpdaterLaneStatus?>(null)
        val laneStatus: StateFlow<UpdaterLaneStatus?> =
            _laneStatus.asStateFlow()

        /** Live ViewModel's generation-safe cancel. */
        @Volatile
        internal var laneCancelHandler: ((Int) -> Unit)? =
            null

        /** Notification cancel tap (generation-bound). */
        fun requestLaneCancel(generation: Int) {
            laneCancelHandler?.invoke(generation)
        }

        /**
         * One updater per process (v4.45): the
         * WorkManager gate wake may create it before
         * any activity exists, and the activity then
         * adopts the SAME instance through the
         * factory — never two transfers writing one
         * .part. Cleared in onCleared, so a later
         * activity builds a fresh one as before.
         */
        private val sharedLock = Any()

        @Volatile
        private var sharedInstance: UpdateViewModel? = null

        fun shared(
            application: Application,
            settings: SettingsStore,
        ): UpdateViewModel = synchronized(sharedLock) {
            sharedInstance ?: UpdateViewModel(
                application, settings,
            ).also { sharedInstance = it }
        }
    }
}
