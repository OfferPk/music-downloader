package com.offerpk.musicdownloader.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.content.FileProvider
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
     * Installing watchdog (v3.55, Chief phone bug):
     * startActivity() succeeding is NOT proof the system
     * installer appeared — on his phone the ACTION_VIEW
     * handoff died silently and the dialog sat on
     * "Installing" forever, because nothing ever timed
     * out and the FileProvider fallback in the receiver
     * was never called. While our app is still in the
     * foreground, a live installer cannot be waiting for
     * the user, so silence past the bound means the
     * handoff died: fall back once, then fail honestly
     * with Retry. While backgrounded (installer on top)
     * always wait — the user may be reading its dialog.
     */
    const val VIEW_WATCHDOG_MS = 12_000L
    const val SESSION_WATCHDOG_MS = 45_000L

    enum class WatchdogAction {
        WAIT, FALLBACK_TO_SESSION, FAIL,
    }

    fun watchdogAction(
        route: InstallRoute,
        elapsedMs: Long,
        appForeground: Boolean,
        fallbackUsed: Boolean,
    ): WatchdogAction {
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
     * screen, version unchanged: it was cancelled or
     * died. Same one-fallback rule, no loop.
     */
    fun returnAction(
        route: InstallRoute,
        fallbackUsed: Boolean,
    ): WatchdogAction =
        if (
            route == InstallRoute.VIEW_INTENT &&
            !fallbackUsed
        ) {
            WatchdogAction.FALLBACK_TO_SESSION
        } else {
            WatchdogAction.FAIL
        }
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
        fun onInstallFailure(
            systemMessage: String,
            fallbackLaunched: Boolean,
        )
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
                    // Confirmation dialog never opened:
                    // fall back to the v3.50 ACTION_VIEW
                    // route by itself (v3.55 — this
                    // fallback existed but was never
                    // called, so Installing stuck).
                    val reason = message.ifEmpty {
                        "status $status"
                    }
                    val fallback = launchViewInstaller(context)
                    settings.lastInstallResult =
                        if (fallback) {
                            "fallback-view: $reason"
                        } else {
                            "failed: $reason"
                        }
                    if (!fallback) {
                        settings.clearInstallAttempt()
                    }
                    listener?.onInstallFailure(reason, fallback)
                }
            }
            UpdateLogic.InstallStatusKind.SUCCESS -> {
                settings.lastInstallResult = "installed"
                settings.clearInstallAttempt()
                listener?.onInstallSuccess()
            }
            else -> {
                // Session failed: fall back to the v3.50
                // ACTION_VIEW route by itself, once
                // (v3.55). The ViewModel watchdog bounds
                // that last route, so there is no loop.
                val reason = message.ifEmpty { "status $status" }
                val fallback = launchViewInstaller(context)
                settings.lastInstallResult =
                    if (fallback) {
                        "fallback-view: $reason"
                    } else {
                        "failed: $reason"
                    }
                if (!fallback) {
                    settings.clearInstallAttempt()
                }
                listener?.onInstallFailure(reason, fallback)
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

        /** Kept verified APK: cache updates first (v3.53),
         *  legacy filesDir updates second. */
        fun keptUpdateFile(context: Context): File? {
            val name = SettingsStore(context)
                .installAttemptFileName
            if (name.isBlank()) return null
            return listOf(
                File(File(context.cacheDir, "updates"), name),
                File(File(context.filesDir, "updates"), name),
            ).firstOrNull { it.exists() }
        }

        /**
         * ACTION_VIEW + FileProvider fallback installer.
         * Explicit URI grants + ClipData so OEM installer
         * trampolines can actually read the APK.
         */
        fun launchViewInstaller(context: Context): Boolean {
            val file = keptUpdateFile(context) ?: return false
            return try {
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file,
                )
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
                        // Package absent on this phone.
                    }
                }
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(
                        uri,
                        "application/vnd.android.package-archive",
                    )
                    clipData = ClipData.newUri(
                        context.contentResolver, "update", uri,
                    )
                    addFlags(
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_ACTIVITY_NEW_TASK,
                    )
                }
                context.startActivity(intent)
                true
            } catch (_: Exception) {
                false
            }
        }
    }
}
