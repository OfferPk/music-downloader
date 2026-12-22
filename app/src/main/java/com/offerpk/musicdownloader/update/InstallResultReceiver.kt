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
                    // Session was already the fallback (the
                    // v3.50 ACTION_VIEW route is default);
                    // report the exact reason, kept APK
                    // stays for Retry. No route loop.
                    settings.lastInstallResult =
                        "failed: " + message.ifEmpty {
                            "status $status"
                        }
                    settings.clearInstallAttempt()
                    listener?.onInstallFailure(
                        message.ifEmpty { "status $status" },
                        false,
                    )
                }
            }
            UpdateLogic.InstallStatusKind.SUCCESS -> {
                settings.lastInstallResult = "installed"
                settings.clearInstallAttempt()
                listener?.onInstallSuccess()
            }
            else -> {
                // Session fallback failed too: exact reason
                // recorded, kept APK stays for Retry, no
                // route loop back to ACTION_VIEW.
                val reason = message.ifEmpty { "status $status" }
                settings.lastInstallResult = "failed: $reason"
                settings.clearInstallAttempt()
                listener?.onInstallFailure(reason, false)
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
