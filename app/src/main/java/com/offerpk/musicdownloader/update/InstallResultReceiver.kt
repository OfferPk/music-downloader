package com.offerpk.musicdownloader.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import com.offerpk.musicdownloader.data.SettingsStore
import java.io.File

/**
 * Pure install-handoff decisions (v3.53 hotfix), kept
 * separate from Android so unit tests pin them for
 * API 31-35 without a device.
 */
internal object InstallHotfixPolicy {

    /**
     * PendingIntent flags for the PackageInstaller commit:
     * FLAG_MUTABLE on API 31+ so Android can fill in the
     * status extras (an immutable intent silently loses
     * the result and the UI sticks on "Installing").
     */
    fun pendingIntentFlags(sdkInt: Int): Int =
        PendingIntent.FLAG_UPDATE_CURRENT or
            if (sdkInt >= 31) PendingIntent.FLAG_MUTABLE else 0

    /**
     * Default install route (Chief order, v3.53): the
     * route that actually installed v3.50 on his phone —
     * the downloaded APK handed to the system installer
     * (ACTION_VIEW + FileProvider), exactly like tapping
     * the arm64 file he installed by link. The
     * PackageInstaller session is fallback only, when
     * that default launch itself fails; a successful
     * route is never replaced as default.
     */
    enum class InstallRoute { VIEW_INTENT, SESSION }

    fun defaultRoute(): InstallRoute = InstallRoute.VIEW_INTENT

    fun shouldFallbackToSession(
        viewLaunchFailed: Boolean,
        keptFileExists: Boolean,
    ): Boolean = viewLaunchFailed && keptFileExists

    /**
     * Installing watchdog (v3.55, single-flight v3.57).
     *
     * v3.55 flaw (Chief phone, v3.56 update): the
     * watchdog looked only at CURRENT foreground and
     * ignored that the installer had already appeared.
     * A brief resume between installer stages, more
     * than the bound after launch, auto-committed a
     * PackageInstaller session while the ACTION_VIEW
     * installer was still live — two installs of the
     * same package at once, two "Installing" dialogs
     * stacked, install stuck. The resume handler and
     * the receiver had the same auto-launch flaw.
     *
     * Single-flight rule (v3.57): a second installer
     * is auto-launched ONLY when the first provably
     * never appeared (app never backgrounded since
     * launch + foreground silence past the bound —
     * the v3.54 dead handoff). Once an installer has
     * appeared, nothing auto-launches ever again for
     * that attempt: the result receiver or the return
     * handler settles it honestly to Failed + Retry,
     * and Retry is the user's tap on the one default
     * v3.50 route, from the kept file.
     */
    const val VIEW_WATCHDOG_MS = 12_000L
    const val SESSION_WATCHDOG_MS = 45_000L

    /**
     * Installer appeared, then our app stayed in the
     * foreground this long with no result (v3.77,
     * Chief phone: full install then update stuck on
     * Installing): the installer is provably not on
     * top any more, so settle honestly to Failed +
     * Retry instead of waiting forever. Still never
     * auto-launch a second installer.
     */
    const val APPEARED_FOREGROUND_FAIL_MS = 180_000L

    /**
     * Absolute bound even under the installer (v3.92:
     * 10 -> 15 minutes; a 45 MB update on a slow phone
     * with dexopt can legitimately pass 10 minutes,
     * and declaring failure while Android is still
     * installing invites a stacked second installer).
     */
    const val APPEARED_ABSOLUTE_FAIL_MS = 900_000L

    /**
     * Retry stacking guard (v3.92, Chief v3.80 phone):
     * after a watchdog/resume failure the system
     * install may STILL be running. Retry inside the
     * absolute bound, with no definitive receiver
     * failure, must wait — never launch a second
     * installer over the live one.
     */
    fun retryMustWait(
        launchedAtMs: Long,
        nowMs: Long,
        installerAppeared: Boolean,
        definitiveFailure: Boolean,
    ): Boolean = installerAppeared && !definitiveFailure &&
        launchedAtMs > 0L && nowMs >= launchedAtMs &&
        nowMs - launchedAtMs < APPEARED_ABSOLUTE_FAIL_MS

    /**
     * Pre-install storage truth (v3.92): Android needs
     * room for its own install copy beside the kept
     * APK. Below one APK size free, installing fails
     * mid-way on the Installing screen; say so first,
     * keep the file, delete nothing.
     */
    fun installSpaceOk(
        freeBytes: Long,
        apkBytes: Long,
    ): Boolean = apkBytes <= 0L || freeBytes >= apkBytes

    /**
     * Reconcile age (v3.77): a persisted attempt younger
     * than the absolute bound may still be installing
     * in Android — show Installing and wait, never
     * offer Retry that stacks a second installer.
     */
    fun attemptStillInstalling(
        attemptAtMs: Long,
        nowMs: Long,
    ): Boolean = attemptAtMs > 0L && nowMs >= attemptAtMs &&
        nowMs - attemptAtMs < APPEARED_ABSOLUTE_FAIL_MS

    /** One of our own PackageInstaller sessions. */
    data class OwnSession(
        val sessionId: Int,
        val appPackageName: String?,
        val isActive: Boolean,
    )

    /**
     * Stale own sessions to abandon before a new
     * install launch (v3.77): a leftover session from
     * an earlier full install / update attempt queues
     * in Android's PackageInstaller ahead of the new
     * one, and the new install sits on "Installing"
     * behind it. Only our own package's inactive
     * sessions are abandoned; an active install is
     * never interrupted.
     */
    fun staleSessionsToAbandon(
        sessions: List<OwnSession>,
        ownPackageName: String,
    ): List<Int> = sessions
        .filter {
            it.appPackageName == ownPackageName && !it.isActive
        }
        .map { it.sessionId }

    enum class WatchdogAction {
        WAIT, FALLBACK_TO_SESSION, FAIL,
    }

    fun watchdogAction(
        route: InstallRoute,
        elapsedMs: Long,
        appForeground: Boolean,
        fallbackUsed: Boolean,
        installerAppeared: Boolean,
        foregroundContinuousMs: Long = elapsedMs,
    ): WatchdogAction {
        // Installer already had the screen: it may
        // still be live. Never stack a second one.
        // While it is on top (we are background) wait;
        // if we have been foreground for minutes with
        // no result it is gone — fail honestly to
        // Retry, still launching nothing (v3.77).
        if (installerAppeared) {
            // v3.92: foreground bound is CONTINUOUS
            // foreground, not elapsed since launch.
            // Installer on top for 4 minutes, then a
            // brief return to our app, used to fail
            // instantly while Android still installed.
            return if (elapsedMs >=
                APPEARED_ABSOLUTE_FAIL_MS ||
                (appForeground &&
                    foregroundContinuousMs >=
                    APPEARED_FOREGROUND_FAIL_MS)
            ) {
                WatchdogAction.FAIL
            } else {
                WatchdogAction.WAIT
            }
        }
        if (!appForeground) return WatchdogAction.WAIT
        val bound = when (route) {
            InstallRoute.VIEW_INTENT -> VIEW_WATCHDOG_MS
            InstallRoute.SESSION -> SESSION_WATCHDOG_MS
        }
        if (elapsedMs < bound) return WatchdogAction.WAIT
        return if (
            route == InstallRoute.VIEW_INTENT &&
            !fallbackUsed
        ) {
            WatchdogAction.FALLBACK_TO_SESSION
        } else {
            WatchdogAction.FAIL
        }
    }

    /**
     * Returned to our app after the installer had the
     * screen, version unchanged (v3.57): NEVER
     * auto-launch another installer — the first may
     * still be finishing, and stacking two installs
     * of the same package is exactly what stuck
     * Chief's v3.56 update. Settle honestly to
     * Failed + Retry from the kept file instead.
     */
    fun returnAction(
        route: InstallRoute,
        fallbackUsed: Boolean,
    ): WatchdogAction = WatchdogAction.FAIL

    /**
     * The result receiver never auto-launches an
     * installer (v3.57): a session failure is recorded
     * and shown as Failed + Retry. Auto-launching the
     * view route from here stacked a second installer
     * over a still-pending confirmation.
     */
    fun receiverAutoLaunchesInstaller(): Boolean = false
}

/**
 * Explicit PackageInstaller result receiver (v3.53).
 *
 * The old dynamic receiver was registered lazily by the
 * ViewModel; if that registration or the process died,
 * the confirmation dialog and the result were lost and
 * the screen stuck on "Installing update... Android
 * will ask you to confirm" (Chief's v3.52 report). This
 * manifest-declared component receives the commit
 * PendingIntent directly, launches the confirmation
 * dialog and records the exact outcome for
 * Diagnostics. It is the FALLBACK route only: the
 * default is the v3.50-proven ACTION_VIEW handoff.
 * Nothing here uninstalls anything or touches the
 * library; the update installs over the same package
 * with the same signing identity.
 */
class InstallResultReceiver : BroadcastReceiver() {

    interface Listener {
        fun onInstallSuccess()
        fun onInstallFailure(systemMessage: String)
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_INSTALL_STATUS) return
        val status = intent.getIntExtra(
            PackageInstaller.EXTRA_STATUS,
            PackageInstaller.STATUS_FAILURE,
        )
        val message = UpdateLogic.cleanInstallMessage(
            intent.getStringExtra(
                PackageInstaller.EXTRA_STATUS_MESSAGE,
            ),
        )
        val settings = SettingsStore(context)
        when (val kind = UpdateLogic.installStatusKind(status)) {
            UpdateLogic.InstallStatusKind.NEEDS_CONFIRMATION -> {
                val confirm = confirmationIntent(intent)
                val launched = confirm != null && try {
                    context.startActivity(
                        confirm.addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK,
                        ),
                    )
                    true
                } catch (_: Exception) {
                    false
                }
                if (!launched) {
                    // Confirmation never opened. Record
                    // honestly and let the UI show
                    // Failed + Retry — never auto-launch
                    // a second installer from here
                    // (v3.57 single-flight).
                    val reason = message.ifEmpty {
                        "status $status"
                    }
                    settings.lastInstallResult =
                        "failed: confirmation did not open: $reason"
                    settings.clearInstallAttempt()
                    listener?.onInstallFailure(reason)
                }
            }
            UpdateLogic.InstallStatusKind.SUCCESS -> {
                settings.lastInstallResult = "installed"
                settings.clearInstallAttempt()
                listener?.onInstallSuccess()
            }
            else -> {
                // Session failed definitively. Record the
                // exact reason; Retry is the user's tap
                // on the default v3.50 route. No
                // auto-launch from the receiver (v3.57).
                val reason = message.ifEmpty { "status $status" }
                settings.lastInstallResult = "failed: $reason"
                settings.clearInstallAttempt()
                listener?.onInstallFailure(reason)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun confirmationIntent(intent: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(
                Intent.EXTRA_INTENT, Intent::class.java,
            )
        } else {
            intent.getParcelableExtra(Intent.EXTRA_INTENT)
        }

    companion object {
        const val ACTION_INSTALL_STATUS =
            "com.offerpk.musicdownloader.INSTALL_STATUS"

        @Volatile
        var listener: Listener? = null

        /** Kept verified APK: filesDir updates first
         *  (v3.92, cache can be purged mid-install),
         *  legacy cache updates second. */
        fun keptUpdateFile(context: Context): File? {
            val name = SettingsStore(context)
                .installAttemptFileName
            if (name.isBlank()) return null
            return listOf(
                File(File(context.filesDir, "updates"), name),
                File(File(context.cacheDir, "updates"), name),
            ).firstOrNull { it.exists() }
        }

    }
}
