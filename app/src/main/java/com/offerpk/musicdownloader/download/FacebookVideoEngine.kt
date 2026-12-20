package com.offerpk.musicdownloader.download

import android.content.Context
import android.os.Environment
import com.farimarwat.commons.VideoInfo
import com.farimarwat.commons.YoutubeDLRequest
import com.farimarwat.library.YoutubeDL
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.ContentCategory
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** One downloaded Facebook video: the mp4 in the app's Movies folder. */
data class DownloadedVideo(
    val file: File,
    val displayName: String,
    val sizeBytes: Long,
    val modifiedAt: Long,
)

/**
 * Downloads PUBLIC Facebook videos on the device with yt-dlp
 * (youtubedl-boom-lite) — the same downloader the YouTube tab uses.
 * No server, no account: the phone does the work, the mp4 lands in the
 * app's own Movies folder, a copy is published to the public
 * Movies/MusicDownloader folder (see [MediaStorePublisher]), and the
 * Facebook tab lists the private file. Tapping a
 * video opens it in the phone's video player.
 *
 * Playable everywhere, not just "best": Facebook's best mp4 is often
 * AV1, which many Android phones cannot decode at all (the system
 * player just says "Can't play video"). So the format strings prefer
 * H.264 (avc1) mp4 first and only fall back to best mp4 last — an
 * H.264 + AAC mp4 plays on every phone. Verified on desktop yt-dlp
 * 2026.12.06 against a real reel: the H.264 selector downloads an
 * H.264 video + AAC audio mp4. A file downloaded by v2.6 in AV1 stays
 * unplayable; re-downloading it after v2.7 overwrites it with the
 * H.264 file (same output name).
 *
 * The lite ffmpeg merges and remuxes (the library README's "Full or
 * lite?" table lists merge/remux as supported in lite). If merging
 * ever fails, one retry downloads the best single-file mp4 instead,
 * which needs no merging.
 *
 * Public videos only: a video that needs login (private, friends-only,
 * or a short share link that hits Facebook's login wall) fails with a
 * plain message — there is no cookie import in v2.6. A short fb.watch
 * or /share/ link sometimes needs opening in a browser first, which
 * expands it to the full watch or reel link; the error message says so.
 */
class FacebookVideoEngine(
    private val context: Context,
    private val downloadEngine: DownloadEngine,
) {
    private val _state = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val state: StateFlow<DownloadState> = _state.asStateFlow()

    /** Engine readiness lives on the YouTube engine — YoutubeDL.init runs once. */
    val engineReady: StateFlow<Boolean> = downloadEngine.engineReady
    val ytdlpVersion: StateFlow<String?> = downloadEngine.ytdlpVersion

    private val _videos = MutableStateFlow<List<DownloadedVideo>>(emptyList())
    val videos: StateFlow<List<DownloadedVideo>> = _videos.asStateFlow()

    @Volatile
    private var currentJob: Job? = null

    /**
     * Stale yt-dlp callbacks after a cancel are ignored, and
     * job registration is atomic against cancel (v2.98): a
     * cancel landing between the getInfo callback and the
     * job being stored used to orphan the download.
     */
    private val gate = DownloadQueueGuard.CancelGate()

    /** For the MediaStore publish copy after a download (IO work). */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** App-owned Movies folder — no storage permission needed on Android 10+. */
    val videoDir: File
        get() = File(
            context.getExternalFilesDir(Environment.DIRECTORY_MOVIES),
            "MusicDownloader",
        ).apply { if (!exists()) mkdirs() }

    /** Movies folder plus its Songs/Naat/Qawwali subfolders. */
    private fun videoDirs(): List<File> =
        listOf(videoDir) + ContentCategory.entries.map {
            File(videoDir, it.folder)
        }

    /** Re-scan the Movies folder — the list is the folder, no new table. */
    fun refreshVideos() {
        val files = videoDirs()
            .flatMap { dir -> dir.listFiles()?.toList().orEmpty() }
            .filter { it.isFile && it.extension.lowercase() == "mp4" }
            .sortedByDescending { it.lastModified() }
        _videos.value = files.map {
            DownloadedVideo(
                file = it,
                displayName = displayNameFor(it),
                sizeBytes = it.length(),
                modifiedAt = it.lastModified(),
            )
        }
    }

    /**
     * Delete one downloaded video's file and refresh the list. The
     * file is deleted by its own path, whatever folder it sits in —
     * the path is never rebuilt from [videoDir]. A file that is
     * already gone counts as deleted; the refresh drops it from the
     * list either way.
     */
    fun deleteVideo(video: DownloadedVideo): Boolean {
        val deleted = deleteDownloadedFile(video.file)
        refreshVideos()
        return deleted
    }

    fun reset() {
        // Clear only the exact state the user dismissed
        // (v2.98): never a running download (the queue reads
        // Idle as "finished"), and never a newer state another
        // thread just set — the old check-then-write could
        // Idle a brand-new download and orphan its process.
        DownloadQueueGuard.resetStateIfUnchanged(_state)
    }

    fun cancelCurrent() {
        if (!DownloadQueue.cancel(OWNER)) {
            // Invalidate + take the job atomically (v2.98),
            // then cancel it outside the gate lock.
            val job = gate.invalidateAndTake {
                val taken = currentJob
                currentJob = null
                taken
            }
            job?.cancel()
            _state.value = DownloadState.Idle
            // Explicit cancel: partials go at once (a failure would
            // keep them for resume — see DownloadQueue).
            DownloadQueue.cleanStalePartFiles(videoDirs(), maxAgeMs = 0L)
        }
    }

    /** Queue callback: cancel the download that is actually running. */
    private fun cancelActiveDownload() {
        val job = gate.invalidateAndTake {
            val taken = currentJob
            currentJob = null
            taken
        }
        job?.cancel()
        _state.value = DownloadState.Idle
    }

    /**
     * [category] (share-sheet chip) routes the mp4 into
     * MusicDownloader/<Category> privately and
     * Movies/MusicDownloader/<Category> publicly. Null keeps the
     * legacy folder/root.
     */
    /** True while this engine already holds a different link. */
    private fun holdsOtherLink(url: String): Boolean =
        when (val state = _state.value) {
            is DownloadState.QueuedForWifi -> state.url != url
            is DownloadState.QueuedForBudget -> state.url != url
            is DownloadState.QueuedForSchedule -> state.url != url
            else -> false
        }

    fun download(
        rawUrl: String,
        category: ContentCategory? = null,
        ignoreBudgetGate: Boolean = false,
        ignoreScheduleGate: Boolean = false,
        ignoreWifiGate: Boolean = false,
    ) {
        if (!downloadEngine.engineReady.value) {
            if (!DownloadQueue.isBusy(OWNER)) {
                _state.value = DownloadState.Error(
                    context.getString(R.string.err_downloader_starting),
                )
            }
            return
        }
        val url = extractFacebookUrl(rawUrl.trim())
        if (url == null) {
            if (!DownloadQueue.isBusy(OWNER)) {
                _state.value = DownloadState.Error(
context.getString(R.string.err_not_facebook_link),
                )
            }
            return
        }
        // Download scheduler (v2.74): same window/quiet/Wi-Fi/
        // charging rules as the YouTube engine, category kept.
        // Download Now Anyway is the manual override.
        if (!ignoreScheduleGate) {
            val schedule =
                downloadEngine.scheduleStatus(ScheduleKind.SONG)
            if (schedule.decision == ScheduleDecision.WAIT) {
                if (!DownloadQueue.isBusy(OWNER) &&
                    !holdsOtherLink(url)
                ) {
                    _state.value = DownloadState.QueuedForSchedule(
                        url, category,
                        schedule.reason
                            ?: ScheduleWaitReason.OUTSIDE_WINDOW,
                    )
                } else {
                    // Never drop the link (v2.95): another job
                    // holds the waiting slot or is running.
                    downloadEngine.saveHeldLink(OWNER, url, category)
                }
                watchForBudgetRelease()
                runCatching {
                    DownloadScheduleWork.sync(context)
                }
                return
            }
        }
        // Wi-Fi Only (v2.97): this source used to spend mobile
        // data even with Wi-Fi Only on — only YouTube was gated.
        // Hold like the budget gate: not queued, no data spent,
        // auto-start on unmetered Wi-Fi, Download Now Anyway is
        // the manual override, overflow links saved (v2.95).
        if (WifiOnlyGate.shouldHold(
                wifiOnlyEnabled = downloadEngine.wifiOnlyEnabled(),
                metered = downloadEngine.isMetered(),
                ignoreGate = ignoreWifiGate,
            )
        ) {
            if (!DownloadQueue.isBusy(OWNER) &&
                !holdsOtherLink(url)
            ) {
                _state.value = DownloadState.QueuedForWifi(url, category)
            } else {
                downloadEngine.saveHeldLink(OWNER, url, category)
            }
            watchForBudgetRelease()
            return
        }
        // Data saver (v2.67): budget used up + pause action holds
        // the job like the YouTube Wi-Fi gate — not queued, no data
        // spent — until unmetered Wi-Fi releases it or the user
        // taps Download Now Anyway. WARN starts with a warning.
        if (!ignoreBudgetGate &&
            downloadEngine.budgetDecisionOrWarn() ==
            BudgetDecision.PAUSE
        ) {
            if (!DownloadQueue.isBusy(OWNER) &&
                !holdsOtherLink(url)
            ) {
                _state.value = DownloadState.QueuedForBudget(url, category)
            } else {
                downloadEngine.saveHeldLink(OWNER, url, category)
            }
            watchForBudgetRelease()
            return
        }
        downloadEngine.resetUsageTracker(OWNER)
        _state.value = DownloadState.Downloading(
            title = context.getString(R.string.download_queued_title),
            percent = -1f,
            downloadedBytes = 0L,
            status = context.getString(R.string.download_queued_status),
        )
        DownloadQueue.enqueue(
            context,
            DownloadQueue.Task(
                owner = OWNER,
                label = "Facebook download",
                state = _state,
                cleanupDirs = videoDirs(),
                start = { beginDownload(url, category) },
                cancelActive = { cancelActiveDownload() },
                onRemovedFromQueue = {
                    // Queued-cancel isolation (v2.96): only
                    // reset the shared engine state when no
                    // other job of this engine is running or
                    // queued — an unconditional Idle here was
                    // read by the queue as the RUNNING download
                    // being cancelled.
                    if (DownloadQueueGuard.shouldResetEngineState(
                            DownloadQueue.isBusy(OWNER),
                        )
                    ) {
                        _state.value = DownloadState.Idle
                    }
                },
                url = url,
                category = category,
            ),
        )
    }

    /** Explicit override from the Wi-Fi/budget/schedule card. */
    fun downloadNowAnyway(url: String, category: ContentCategory? = null) {
        synchronized(this) {
            val waitingUrl = when (val s = _state.value) {
                is DownloadState.QueuedForWifi -> s.url
                is DownloadState.QueuedForBudget -> s.url
                is DownloadState.QueuedForSchedule -> s.url
                else -> null
            }
            if (waitingUrl != null && waitingUrl != url) return
            if (waitingUrl == null && DownloadQueue.isBusy(OWNER)) return
            if (waitingUrl != null) _state.value = DownloadState.Idle
            download(
                url, category,
                ignoreBudgetGate = true,
                // Manual override beats the scheduler too.
                ignoreScheduleGate = true,
                ignoreWifiGate = true,
            )
        }
    }

    /** Scheduler wake (v2.74): re-check a held job's gates. */
    fun onScheduleWake() = maybeStartBudgetWaiting()

    @Volatile
    private var budgetWatcherRegistered = false

    private fun watchForBudgetRelease() {
        if (budgetWatcherRegistered) return
        budgetWatcherRegistered = true
        downloadEngine.watchForNetworkChange {
            maybeStartBudgetWaiting()
        }
    }

    private fun maybeStartBudgetWaiting() {
        val waitingUrl: String
        val waitingCategory: ContentCategory?
        when (val s = _state.value) {
            is DownloadState.QueuedForWifi -> {
                waitingUrl = s.url
                waitingCategory = s.category
            }
            is DownloadState.QueuedForBudget -> {
                waitingUrl = s.url
                waitingCategory = s.category
            }
            is DownloadState.QueuedForSchedule -> {
                waitingUrl = s.url
                waitingCategory = s.category
            }
            else -> {
                drainHeldLinks()
                return
            }
        }
        // Scheduler first (v2.74): no held job starts while the
        // window/quiet/Wi-Fi/charging rules say wait.
        val schedule =
            downloadEngine.scheduleStatus(ScheduleKind.SONG)
        if (schedule.decision == ScheduleDecision.WAIT) {
            _state.value = DownloadState.QueuedForSchedule(
                waitingUrl, waitingCategory,
                schedule.reason
                    ?: ScheduleWaitReason.OUTSIDE_WINDOW,
            )
            runCatching { DownloadScheduleWork.sync(context) }
            return
        }
        // Wi-Fi Only (v2.97): still metered, keep waiting —
        // the network watcher calls back when Wi-Fi arrives.
        if (downloadEngine.wifiOnlyBlocked()) return
        if (downloadEngine.budgetStatus().decision ==
            BudgetDecision.PAUSE
        ) {
            if (_state.value is DownloadState.QueuedForSchedule ||
                _state.value is DownloadState.QueuedForWifi
            ) {
                _state.value = DownloadState.QueuedForBudget(
                    waitingUrl, waitingCategory,
                )
            }
            return
        }
        val waiting = _state.value
        synchronized(this) {
            if (_state.value != waiting) return
            _state.value = DownloadState.Idle
            download(
                waitingUrl, waitingCategory,
                ignoreBudgetGate = true,
                // Scheduler rules were checked just above.
                ignoreScheduleGate = true,
                ignoreWifiGate = true,
            )
        }
        // Release overflow links saved behind this job (v2.95).
        drainHeldLinks()
    }

    /**
     * Submit saved overflow links (v2.95) once the scheduler
     * and budget gates allow it; while either still waits, the
     * links stay saved for the next wake.
     */
    private fun drainHeldLinks() {
        if (downloadEngine.scheduleStatus(ScheduleKind.SONG)
                .decision == ScheduleDecision.WAIT
        ) {
            return
        }
        if (downloadEngine.wifiOnlyBlocked()) return
        if (downloadEngine.budgetStatus().decision ==
            BudgetDecision.PAUSE
        ) {
            return
        }
        downloadEngine.takeHeldLinks(OWNER).forEach { held ->
            download(
                held.url, held.category,
                ignoreBudgetGate = true,
                ignoreScheduleGate = true,
                ignoreWifiGate = true,
            )
        }
    }

    private fun beginDownload(url: String, category: ContentCategory?) {
        val gen = gate.begin()
        _state.value = DownloadState.FetchingInfo(url)
        val infoRequest = YoutubeDLRequest(url)
            .addOption("--no-playlist")
            .withNetworkTimeouts(NetworkTimeouts.Kind.METADATA)
        YoutubeDL.getInfo(
            request = infoRequest,
            onSuccess = { info ->
                if (gate.isCurrent(gen)) {
                    startDownload(url, info, merged = true, gen = gen, category = category)
                }
            },
            onError = { error ->
                if (!gate.isCurrent(gen)) return@getInfo
                _state.value = DownloadState.Error(
                    message = friendlyError(error),
                    details = (error.message ?: "")
                        .take(DETAILS_MAX_CHARS).takeIf { it.isNotBlank() },
                )
            },
        )
    }

    private fun startDownload(
        url: String,
        info: VideoInfo,
        merged: Boolean,
        gen: Int,
        category: ContentCategory?,
    ) {
        val targetDir = category
            ?.let { File(videoDir, it.folder).apply { mkdirs() } }
            ?: videoDir
        val title = info.fulltitle ?: info.title ?: "Facebook video"
        val request = YoutubeDLRequest(url)
            .addOption("--no-playlist")
            // Resume a kept .part from a failed/crashed attempt
            // instead of restarting from zero (see DownloadQueue).
            .addOption("--continue")
            .addOption("-f", if (merged) MERGED_FORMAT else PROGRESSIVE_FORMAT)
            .apply {
                if (merged) addOption("--merge-output-format", "mp4")
            }
            // Deterministic name: <title>-<videoId>.mp4 — the list shows the title.
            .addOption("-o", File(targetDir, "%(title).80B-%(id)s.%(ext)s").absolutePath)
        request.withNetworkTimeouts(NetworkTimeouts.Kind.DOWNLOAD)
        downloadEngine.applyDataSaverSpeedLimit(request)
        val job = YoutubeDL.download(
            request = request,
            progressCallBack = { percent, bytes, status ->
                // Called on a background thread; StateFlow is thread-safe.
                if (gate.isCurrent(gen)) {
                    downloadEngine.recordProgressUsage(OWNER, bytes)
                    _state.value = DownloadState.Downloading(title, percent, bytes, status)
                }
            },
            onStartProcess = { },
            onEndProcess = { response ->
                if (!gate.isCurrent(gen)) return@download
                if (response.exitCode == 0) {
                    scope.launch {
                        // Integrity gate before publish/Done: exit
                        // code 0 does not prove the mp4 is whole (a
                        // bad merge can leave an unreadable file).
                        // Missing or corrupt is an Error (retry
                        // downloads fresh; the corrupt file is
                        // quarantined, never deleted), never a Done
                        // over a broken video in the list.
                        val file = findDownloaded(info.id)
                        val integrity = file?.let {
                            DownloadIntegrity.verify(
                                it,
                                expectedDurationSec = info.duration.toLong(),
                                isVideo = true,
                            )
                        }
                        when {
                            file == null || integrity == null -> {
                                refreshVideos()
                                if (gate.isCurrent(gen)) {
                                    _state.value = DownloadState.Error(
message = context.getString(
                                            R.string.err_file_missing_video,
                                        ),
                                        details = "integrity=MISSING",
                                    )
                                }
                            }
                            !integrity.ok -> {
                                DownloadIntegrity.quarantine(file)
                                refreshVideos()
                                if (gate.isCurrent(gen)) {
                                    _state.value = DownloadState.Error(
                                        message = context.getString(
                                            integrity.userMessageRes(isVideo = true),
                                        ),
                                        details = integrity.details(),
                                    )
                                }
                            }
                            else -> {
                                // Publish a copy to public
                                // Movies/MusicDownloader so other
                                // players see the video and
                                // uninstalling does not delete it. The
                                // private file stays: this tab's
                                // tap-to-play opens it through the
                                // FileProvider, whose configured roots
                                // cover only the app folder
                                // (res/xml/file_paths.xml) — moving
                                // the file would crash that tap.
                                // Publish failure changes nothing: the
                                // private video is listed and plays
                                // as before.
                                publishDownloaded(file, title, category)
                                // Stale wrong-category copies
                                // (v2.99): move (never delete) an
                                // earlier copy from another
                                // category folder to
                                // MovedDuplicates so section
                                // folders never mix. Only when
                                // this download had a category.
                                if (category != null) {
                                    CategoryCopyGuard
                                        .relocatePrivateCopies(
                                            categoryDirs =
                                                ContentCategory.entries
                                                    .map {
                                                        File(
                                                            videoDir,
                                                            it.folder,
                                                        )
                                                    },
                                            correctDir = File(
                                                videoDir,
                                                category.folder,
                                            ),
                                            quarantineDir = File(
                                                videoDir,
                                                CategoryCopyGuard
                                                    .QUARANTINE_FOLDER,
                                            ),
                                            idToken = info.id ?: "",
                                            keepPath = file.absolutePath,
                                        )
                                    MediaStorePublisher
                                        .relocateStaleCategoryCopies(
                                            context = context,
                                            isVideo = true,
                                            idToken = info.id ?: "",
                                            correctSubfolder =
                                                category.folder,
                                            categoryFolders =
                                                ContentCategory.entries
                                                    .map { it.folder },
                                            keepPath = null,
                                        )
                                }
                                refreshVideos()
                                if (gate.isCurrent(gen)) {
                                    _state.value = DownloadState.Done(title)
                                }
                            }
                        }
                    }
                } else {
                    val raw = response.err ?: ""
                    if (merged && isMergeRelatedError(raw)) {
                        // The merge step failed — one retry with the best
                        // single-file mp4, which needs no merging.
                        startDownload(url, info, merged = false, gen = gen, category = category)
                    } else {
                        _state.value = DownloadState.Error(
                            message = friendlyErrorMessage(raw),
                            details = raw.take(DETAILS_MAX_CHARS).takeIf { it.isNotBlank() },
                        )
                    }
                }
            },
            onError = { error ->
                if (!gate.isCurrent(gen)) return@download
                val raw = error.message ?: ""
                if (merged && isMergeRelatedError(raw)) {
                    startDownload(url, info, merged = false, gen = gen, category = category)
                } else {
                    _state.value = DownloadState.Error(
                        message = friendlyError(error),
                        details = raw.take(DETAILS_MAX_CHARS).takeIf { it.isNotBlank() },
                    )
                }
            },
        )
        // Register atomically against cancel (v2.98): if a
        // cancel landed while yt-dlp was starting, this job
        // is refused and cancelled here instead of running
        // orphaned past its own cancellation.
        if (!gate.registerIfCurrent(gen, job) { currentJob = it }) {
            job.cancel()
        }
    }

    /**
     * Copy the just-downloaded mp4 (named <title>-<videoId>.mp4) into
     * the public video library. Best-effort only: any failure leaves
     * the private file as the one this tab lists and plays.
     */
    /** The just-downloaded mp4, named <title>-<videoId>.mp4. */
    private fun findDownloaded(videoId: String?): File? {
        if (videoId.isNullOrBlank()) return null
        return videoDirs()
            .flatMap { dir -> dir.listFiles()?.toList().orEmpty() }
            .filter {
                it.isFile && it.extension.lowercase() == "mp4" &&
                    it.nameWithoutExtension.endsWith("-$videoId")
            }
            // Newest wins: a re-download in another category folder
            // must not hand back the older copy.
            .maxByOrNull { it.lastModified() }
    }

    private fun publishDownloaded(
        file: File,
        title: String,
        category: ContentCategory?,
    ) {
        MediaStorePublisher.publish(
            context, file, isVideo = true, title = title,
            subfolder = category?.folder,
        )
    }

    private fun isMergeRelatedError(raw: String): Boolean {
        val lower = raw.lowercase()
        return listOf("ffmpeg", "merge", "remux", "postprocessing", "merger")
            .any { it in lower }
    }

    private fun friendlyError(error: Throwable): String =
        friendlyErrorMessage(error.message ?: "")

    private fun friendlyErrorMessage(raw: String): String =
        friendlyDownloadErrorMessage(
            raw = raw,
            privateNeedle = "private video",
            loginMessage = context.getString(R.string.err_fb_login),
unsupportedUrlMessage = context.getString(R.string.err_fb_unsupported),
            unavailableMessage = context.getString(R.string.err_video_unavailable),
            rateLimitMessage = context.getString(R.string.err_fb_rate_limit),
            unableToDownloadMessage = context.getString(R.string.err_could_not_download_video),
            blankMessage = context.getString(R.string.err_download_failed_connection),
            fallbackMessage = context.getString(R.string.err_download_generic),
        )

    companion object {
        private const val OWNER = "facebook"

        /** Raw-log cap for Error.details (the "Details" view). */
        private const val DETAILS_MAX_CHARS = 1000

        /** H.264 video + AAC audio, merged to one mp4 — H.264 first so
         * the file plays on every phone (Facebook's best mp4 is often
         * AV1, which many phones cannot decode). Best mp4 only as the
         * last fallback. */
        private const val MERGED_FORMAT =
            "bv*[vcodec^=avc1][ext=mp4]+ba[ext=m4a]/b[vcodec^=avc1][ext=mp4]/b[ext=mp4]/best"

        /** Best single-file H.264 mp4 — no merging needed. */
        private const val PROGRESSIVE_FORMAT = "b[vcodec^=avc1][ext=mp4]/b[ext=mp4]/best"
    }
}

/** "What to do during the haze-10154383743583686.mp4" -> "What to do during the haze". */
private fun displayNameFor(file: File): String =
    file.nameWithoutExtension.replace(Regex("-\\d+$"), "")

/** Delete [file] by its own path; already-gone counts as deleted. */
private fun deleteDownloadedFile(file: File): Boolean =
    !file.exists() || file.delete()

/**
 * Delete one downloaded video and refresh the list, for the Facebook
 * tab. FacebookViewModel does not expose the engine's delete yet, so
 * this bridge lives with the engine and uses only the ViewModel's
 * public refresh — the file is removed by its own path, whatever
 * folder it is in.
 */
fun FacebookViewModel.deleteVideo(video: DownloadedVideo): Boolean {
    val deleted = deleteDownloadedFile(video.file)
    refreshVideos()
    return deleted
}
