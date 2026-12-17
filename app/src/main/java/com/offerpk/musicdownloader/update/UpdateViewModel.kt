package com.offerpk.musicdownloader.update

import android.app.Application
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.offerpk.musicdownloader.LocalizedMessage
import com.offerpk.musicdownloader.R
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

    /** [canRetry] shows a Retry button (re-download or re-check). */
    data class Failed(val message: String, val canRetry: Boolean = false) : UpdateState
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

    private var downloadId: Long = -1L
    private var lastRelease: LatestRelease? = null

    init {
        resumePendingDownload()
    }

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
        // Never clobber a download/install already in progress.
        when (_state.value) {
            is UpdateState.Checking,
            is UpdateState.Downloading,
            is UpdateState.ReadyToInstall,
            is UpdateState.NeedsPermission -> return
            else -> Unit
        }
        if (manual) _state.value = UpdateState.Checking
        viewModelScope.launch(Dispatchers.IO) {
            val result = UpdateChecker.checkForUpdate(getApplication())
            // Only a check that actually reached the server starts the
            // 6-hour quiet period; a failed one may retry next launch.
            if (result !is CheckResult.Unreachable) {
                settings.lastUpdateCheck = System.currentTimeMillis()
            }
            _state.value = when (result) {
                is CheckResult.Newer -> {
                    lastRelease = result.release
                    UpdateState.Available(result.release)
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
        }
    }

    /** Retry after a failure: re-download if a trusted release is
     * known, else re-check (an untrusted release is never retried
     * as-is — the check must produce a verified one first). */
    fun retry() {
        val release = lastRelease
        if (release != null && isTrusted(release)) {
            downloadUpdate(release)
        } else {
            checkManually()
        }
    }

    private fun isTrusted(release: LatestRelease): Boolean =
        UpdateLogic.isTrustedRelease(
            release.apkUrl, release.apkSha256, release.apkSizeBytes,
        )

    /** Download the APK in the background, with progress. */
    fun downloadUpdate(release: LatestRelease) {
        if (_state.value is UpdateState.Downloading) return
        lastRelease = release
        _downloadDialogHidden.value = false
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val file = updateFile(context)

            // Fail closed: only the pinned GitHub release URL with a
            // published SHA-256 + size may ever be downloaded.
            if (!isTrusted(release)) {
                _state.value = UpdateState.Failed(
                    text(R.string.err_update_untrusted_source),
                    canRetry = true,
                )
                return@launch
            }

            // Already have a valid, newer APK on disk (downloaded
            // earlier, user tapped Later)? Reuse it — no re-download.
            // It must still match this release's size + checksum.
            if (file.exists()) {
                val check = validateApk(context, file, release)
                if (check.verdict is UpdateLogic.ApkVerdict.Ok) {
                    _state.value = UpdateState.ReadyToInstall(
                        file,
                        check.versionName.ifEmpty { release.versionName },
                    )
                    return@launch
                }
                file.delete()
            }

            val manager =
                context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

            // Same version already downloading (e.g. resumed after the
            // app was killed)? Track that job instead of a duplicate.
            val pendingId = settings.updateDownloadId
            if (pendingId > 0L &&
                settings.updateDownloadVersionCode == release.versionCode &&
                isDownloadActive(manager, pendingId)
            ) {
                downloadId = pendingId
                _state.value = UpdateState.Downloading(
                    percent = null,
                    versionName = release.versionName,
                )
                pollLoop(manager, pendingId, file, release)
                return@launch
            }
            clearPendingDownload()

            val request = DownloadManager.Request(Uri.parse(release.apkUrl))
                .setTitle("Music Downloader ${release.versionName}")
                .setDescription(text(R.string.update_downloading_desc))
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                .setDestinationInExternalFilesDir(
                    context,
                    Environment.DIRECTORY_DOWNLOADS,
                    UPDATE_APK_NAME,
                )
                .setAllowedOverMetered(true)
                .setAllowedOverRoaming(false)
            val id = try {
                manager.enqueue(request)
            } catch (_: Exception) {
                _state.value = UpdateState.Failed(
                    text(R.string.err_update_could_not_start_download),
                    canRetry = true,
                )
                return@launch
            }
            downloadId = id
            settings.updateDownloadId = id
            settings.updateDownloadVersionCode = release.versionCode
            settings.updateDownloadVersionName = release.versionName
            settings.updateDownloadUrl = release.apkUrl
            settings.updateDownloadSha256 = release.apkSha256
            settings.updateDownloadSizeBytes = release.apkSizeBytes
            _state.value = UpdateState.Downloading(
                percent = null,
                versionName = release.versionName,
            )
            pollLoop(manager, id, file, release)
        }
    }

    /**
     * On launch, pick up a download that was running when the app was
     * last killed. DownloadManager kept transferring (and resumes
     * after network loss) while we were gone; we only re-attach.
     */
    private fun resumePendingDownload() {
        val pendingId = settings.updateDownloadId
        if (pendingId <= 0L) return
        val release = LatestRelease(
            versionCode = settings.updateDownloadVersionCode,
            versionName = settings.updateDownloadVersionName,
            apkUrl = settings.updateDownloadUrl,
            apkSha256 = settings.updateDownloadSha256,
            apkSizeBytes = settings.updateDownloadSizeBytes,
        )
        if (release.versionCode <= 0L || !isTrusted(release)) {
            // No published checksum to verify against (e.g. the
            // download was started by an older app version): never
            // install it. Drop the job and the file; the next check
            // offers a verified download instead.
            try {
                val manager = getApplication<Application>()
                    .getSystemService(Context.DOWNLOAD_SERVICE)
                        as DownloadManager
                manager.remove(pendingId)
            } catch (_: Exception) {
                // Already gone — dropping it is still complete.
            }
            clearPendingDownload()
            updateFile(getApplication()).delete()
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val manager =
                context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val file = updateFile(context)
            when (downloadStatus(manager, pendingId)) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    clearPendingDownload()
                    lastRelease = release
                    val check = validateApk(context, file, release)
                    _state.value = if (check.verdict is UpdateLogic.ApkVerdict.Ok) {
                        UpdateState.ReadyToInstall(
                            file,
                            check.versionName.ifEmpty { release.versionName },
                        )
                    } else {
                        file.delete()
                        UpdateState.Available(release)
                    }
                }
                DownloadManager.STATUS_RUNNING,
                DownloadManager.STATUS_PAUSED,
                DownloadManager.STATUS_PENDING -> {
                    lastRelease = release
                    downloadId = pendingId
                    // Resume quietly: no dialog ambush on launch, the
                    // Settings row shows progress; Ready/Failed will
                    // surface the dialog when they happen.
                    _downloadDialogHidden.value = true
                    _state.value = UpdateState.Downloading(
                        percent = null,
                        versionName = release.versionName,
                    )
                    pollLoop(manager, pendingId, file, release)
                }
                else -> {
                    // Failed or gone while we were away: quietly offer
                    // the update again instead of an error popup.
                    clearPendingDownload()
                    if (release.versionCode >
                        UpdateChecker.installedVersionCode(context)
                    ) {
                        lastRelease = release
                        _state.value = UpdateState.Available(release)
                    }
                }
            }
        }
    }

    private fun downloadStatus(manager: DownloadManager, id: Long): Int? {
        val cursor = try {
            manager.query(DownloadManager.Query().setFilterById(id))
        } catch (_: Exception) {
            null
        } ?: return null
        cursor.use {
            if (!it.moveToFirst()) return null
            return it.getInt(
                it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS),
            )
        }
    }

    private fun isDownloadActive(manager: DownloadManager, id: Long): Boolean =
        when (downloadStatus(manager, id)) {
            DownloadManager.STATUS_RUNNING,
            DownloadManager.STATUS_PAUSED,
            DownloadManager.STATUS_PENDING -> true
            else -> false
        }

    /** Poll one download job until it finishes, fails, or is cancelled. */
    private suspend fun pollLoop(
        manager: DownloadManager,
        id: Long,
        file: File,
        release: LatestRelease,
    ) {
        while (downloadId == id) {
            val cursor = try {
                manager.query(DownloadManager.Query().setFilterById(id))
            } catch (_: Exception) {
                null
            }
            if (cursor == null || !cursor.moveToFirst()) {
                cursor?.close()
                if (downloadId == id) {
                    clearPendingDownload()
                    downloadId = -1L
                    _downloadDialogHidden.value = false
                    _state.value = UpdateState.Failed(
                        text(R.string.err_update_download_interrupted),
                        canRetry = true,
                    )
                }
                return
            }
            var finished: UpdateState? = null
            cursor.use {
                val status = it.getInt(
                    it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS),
                )
                when (status) {
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        clearPendingDownload()
                        val check = validateApk(getApplication(), file, release)
                        finished = if (check.verdict is UpdateLogic.ApkVerdict.Ok) {
                            UpdateState.ReadyToInstall(
                                file,
                                check.versionName.ifEmpty { release.versionName },
                            )
                        } else {
                            file.delete()
                            UpdateState.Failed(
                                (check.verdict as UpdateLogic.ApkVerdict.Bad).message
                                    .resolve(getApplication()),
                                canRetry = true,
                            )
                        }
                    }
                    DownloadManager.STATUS_FAILED -> {
                        val reason = it.getInt(
                            it.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON),
                        )
                        clearPendingDownload()
                        finished = UpdateState.Failed(
                            UpdateLogic.downloadErrorMessage(reason)
                                .resolve(getApplication()),
                            canRetry = true,
                        )
                    }
                    DownloadManager.STATUS_RUNNING,
                    DownloadManager.STATUS_PAUSED,
                    DownloadManager.STATUS_PENDING -> {
                        val total = it.getLong(
                            it.getColumnIndexOrThrow(
                                DownloadManager.COLUMN_TOTAL_SIZE_BYTES,
                            ),
                        )
                        val done = it.getLong(
                            it.getColumnIndexOrThrow(
                                DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR,
                            ),
                        )
                        val paused = if (status == DownloadManager.STATUS_PAUSED) {
                            UpdateLogic.pausedMessage(
                                it.getInt(
                                    it.getColumnIndexOrThrow(
                                        DownloadManager.COLUMN_REASON,
                                    ),
                                ),
                            )?.resolve(getApplication())
                        } else {
                            null
                        }
                        if (downloadId == id) {
                            _state.value = UpdateState.Downloading(
                                percent = UpdateLogic.percent(done, total),
                                doneBytes = done,
                                totalBytes = total,
                                pausedMessage = paused,
                                versionName = release.versionName,
                            )
                        }
                    }
                    else -> Unit
                }
            }
            if (finished != null) {
                if (downloadId == id) {
                    downloadId = -1L
                    _downloadDialogHidden.value = false
                    _state.value = finished
                }
                return
            }
            delay(POLL_MS)
        }
    }

    /** Stop a running APK download and forget it completely. */
    fun cancelDownload() {
        val context = getApplication<Application>()
        if (downloadId != -1L) {
            val manager =
                context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            try {
                manager.remove(downloadId)
            } catch (_: Exception) {
                // Already gone — cancelling is still complete.
            }
            downloadId = -1L
        }
        clearPendingDownload()
        updateFile(context).delete()
        _downloadDialogHidden.value = false
        _state.value = UpdateState.Idle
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
        // Verification hashes the whole APK — never on the UI thread.
        if (!validating.compareAndSet(false, true)) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val context = getApplication<Application>()
                val versionName = when (val s = _state.value) {
                    is UpdateState.ReadyToInstall -> s.versionName
                    is UpdateState.NeedsPermission -> s.versionName
                    else -> lastRelease?.versionName.orEmpty()
                }
                if (!file.exists()) {
                    _state.value = UpdateState.Failed(
                        text(R.string.err_update_gone),
                        canRetry = true,
                    )
                    return@launch
                }
                val check = validateApk(context, file, lastRelease)
                if (check.verdict is UpdateLogic.ApkVerdict.Bad) {
                    file.delete()
                    _state.value = UpdateState.Failed(
                        check.verdict.message.resolve(context),
                        canRetry = true,
                    )
                    return@launch
                }
                if (!context.packageManager.canRequestPackageInstalls()) {
                    _state.value =
                        UpdateState.NeedsPermission(file, versionName)
                    return@launch
                }
                try {
                    launchInstaller(context, file)
                } catch (_: Exception) {
                    _state.value = UpdateState.Failed(
                        text(R.string.err_update_installer_failed),
                        canRetry = true,
                    )
                }
            } finally {
                validating.set(false)
            }
        }
    }

    /** True while an install-time verification is running (double-tap guard). */
    private val validating = java.util.concurrent.atomic.AtomicBoolean(false)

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
        // Verification hashes the whole APK — never on the UI thread.
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (!pending.file.exists()) {
                    _state.value = UpdateState.Failed(
                        text(R.string.err_update_gone),
                        canRetry = true,
                    )
                    return@launch
                }
                val check = validateApk(context, pending.file, lastRelease)
                if (check.verdict is UpdateLogic.ApkVerdict.Bad) {
                    pending.file.delete()
                    _state.value = UpdateState.Failed(
                        check.verdict.message.resolve(context),
                        canRetry = true,
                    )
                    return@launch
                }
                _state.value = UpdateState.ReadyToInstall(
                    pending.file, pending.versionName,
                )
                try {
                    launchInstaller(context, pending.file)
                } catch (_: Exception) {
                    _state.value = UpdateState.Failed(
                        text(R.string.err_update_installer_failed),
                        canRetry = true,
                    )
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
     * "Later"/"Hide" — never forced. While downloading this only hides
     * the dialog (the transfer continues and Settings shows progress);
     * in every other state it returns to nothing and the check runs
     * again on a later launch. The downloaded APK is kept on disk
     * until the next download replaces it, and re-validated before use.
     */
    fun dismiss() {
        if (_state.value is UpdateState.Downloading) {
            _downloadDialogHidden.value = true
        } else {
            _state.value = UpdateState.Idle
        }
    }

    private fun updateFile(context: Context): File = File(
        context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
        UPDATE_APK_NAME,
    )

    private fun clearPendingDownload() {
        settings.updateDownloadId = -1L
        settings.updateDownloadVersionCode = -1L
        settings.updateDownloadVersionName = ""
        settings.updateDownloadUrl = ""
        settings.updateDownloadSha256 = ""
        settings.updateDownloadSizeBytes = -1L
    }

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
            ),
            versionName = "",
        )
        val installed = try {
            pm.getPackageInfo(context.packageName, flags)
        } catch (_: Exception) {
            null
        }
        val signerMatches = if (installed == null) {
            null
        } else {
            val archiveSigners = signerDigests(archive)
            val installedSigners = signerDigests(installed)
            if (archiveSigners.isEmpty() || installedSigners.isEmpty()) {
                null
            } else {
                archiveSigners == installedSigners
            }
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
    private fun signerDigests(info: PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners
        } else {
            @Suppress("DEPRECATION")
            info.signatures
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
        private const val POLL_MS = 700L
    }
}
