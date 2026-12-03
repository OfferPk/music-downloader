package com.offerpk.musicdownloader.update

import android.app.Application
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.offerpk.musicdownloader.data.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

/** Where the update flow is. The dialog reads this. */
sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val release: LatestRelease) : UpdateState
    data class Downloading(val percent: Int) : UpdateState
    data class ReadyToInstall(val file: File) : UpdateState
    data class NeedsPermission(val file: File) : UpdateState
    data class Failed(val message: String) : UpdateState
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
 */
class UpdateViewModel(
    application: Application,
    private val settings: SettingsStore,
) : AndroidViewModel(application) {

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    /** Shown in the Settings row ("Version 2.1"). */
    val installedVersionName: String =
        UpdateChecker.installedVersionName(application)

    private var downloadId: Long = -1L

    /**
     * Silent launch check: at most once every 6 hours. A failure stays
     * silent — no error popup for a failed background check, ever.
     */
    fun checkOnLaunch() {
        if (System.currentTimeMillis() - settings.lastUpdateCheck < AUTO_CHECK_INTERVAL_MS) {
            return
        }
        check(manual = false)
    }

    /** The visible refresh button: shows Checking / Up to date / Failed. */
    fun checkManually() {
        check(manual = true)
    }

    private fun check(manual: Boolean) {
        if (_state.value is UpdateState.Checking) return
        if (manual) _state.value = UpdateState.Checking
        viewModelScope.launch(Dispatchers.IO) {
            val result = UpdateChecker.checkForUpdate(getApplication())
            settings.lastUpdateCheck = System.currentTimeMillis()
            _state.value = when (result) {
                is CheckResult.Newer -> UpdateState.Available(result.release)
                CheckResult.UpToDate -> if (manual) UpdateState.UpToDate else UpdateState.Idle
                CheckResult.Unreachable -> if (manual) {
                    UpdateState.Failed("Couldn't check for updates — no internet. Try again.")
                } else {
                    UpdateState.Idle
                }
            }
        }
    }

    /** Download the APK in the background, with progress. */
    fun downloadUpdate(release: LatestRelease) {
        if (_state.value is UpdateState.Downloading) return
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val file = File(
                context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
                UPDATE_APK_NAME,
            )
            if (file.exists()) file.delete()
            val manager =
                context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val request = DownloadManager.Request(Uri.parse(release.apkUrl))
                .setTitle("Music Downloader ${release.versionName}")
                .setDescription("Downloading update…")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                .setDestinationInExternalFilesDir(
                    context,
                    Environment.DIRECTORY_DOWNLOADS,
                    UPDATE_APK_NAME,
                )
                .setAllowedOverMetered(true)
                .setAllowedOverRoaming(false)
            downloadId = manager.enqueue(request)
            _state.value = UpdateState.Downloading(0)
            // Poll the download until it finishes or fails.
            while (true) {
                val finished = pollDownload(manager, file)
                if (finished != null) {
                    _state.value = finished
                    return@launch
                }
                delay(POLL_MS)
            }
        }
    }

    /** One poll of the DownloadManager queue. Null = still running. */
    private fun pollDownload(manager: DownloadManager, file: File): UpdateState? {
        val cursor = manager.query(
            DownloadManager.Query().setFilterById(downloadId),
        ) ?: return UpdateState.Failed("Download failed — try again.")
        cursor.use {
            if (!it.moveToFirst()) return UpdateState.Failed("Download failed — try again.")
            val status = it.getInt(
                it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS),
            )
            return when (status) {
                DownloadManager.STATUS_SUCCESSFUL -> UpdateState.ReadyToInstall(file)
                DownloadManager.STATUS_FAILED -> UpdateState.Failed("Download failed — try again.")
                DownloadManager.STATUS_RUNNING,
                DownloadManager.STATUS_PAUSED,
                DownloadManager.STATUS_PENDING -> {
                    val total = it.getLong(
                        it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES),
                    )
                    val done = it.getLong(
                        it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR),
                    )
                    val percent = if (total > 0) {
                        ((done * 100) / total).toInt().coerceIn(0, 100)
                    } else {
                        -1
                    }
                    if (percent >= 0) _state.value = UpdateState.Downloading(percent)
                    null
                }
                else -> null
            }
        }
    }

    /** Stop a running APK download. */
    fun cancelDownload() {
        if (downloadId != -1L) {
            val context = getApplication<Application>()
            val manager =
                context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            manager.remove(downloadId)
            downloadId = -1L
        }
        _state.value = UpdateState.Idle
    }

    /**
     * Hand the downloaded APK to the system installer. Android always
     * asks the user to tap "Install" once — that tap cannot be skipped.
     *
     * The permission is read LIVE from the PackageManager on every call
     * — never a cached flag — so a grant made in system Settings takes
     * effect the next time this runs.
     */
    fun installUpdate(file: File) {
        val context = getApplication<Application>()
        if (!context.packageManager.canRequestPackageInstalls()) {
            _state.value = UpdateState.NeedsPermission(file)
            return
        }
        launchInstaller(context, file)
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
        if (!pending.file.exists()) {
            _state.value = UpdateState.Failed(
                "The downloaded update is gone — check for updates again.",
            )
            return
        }
        _state.value = UpdateState.ReadyToInstall(pending.file)
        try {
            launchInstaller(context, pending.file)
        } catch (_: Exception) {
            _state.value = UpdateState.Failed(
                "Couldn't open the installer — try again.",
            )
        }
    }

    /** Opens Android's "Allow from this source" screen for this app. */
    fun openUnknownSourcesSettings(context: Context) {
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    private fun launchInstaller(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_ACTIVITY_NEW_TASK,
            )
        }
        context.startActivity(intent)
    }

    /**
     * "Later" — back to nothing. The check runs again on the next launch.
     *
     * No re-loop: tapping "Check for updates" again re-runs the check
     * (Available → Download → ReadyToInstall), and installUpdate()
     * re-reads the LIVE permission — so with the toggle now ON the flow
     * goes straight to the installer and never shows the permission
     * dialog again. The downloaded APK is kept on disk until the next
     * download replaces it.
     */
    fun dismiss() {
        _state.value = UpdateState.Idle
    }

    companion object {
        const val UPDATE_APK_NAME = "music-downloader-update.apk"
        private const val AUTO_CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L
        private const val POLL_MS = 500L
    }
}
