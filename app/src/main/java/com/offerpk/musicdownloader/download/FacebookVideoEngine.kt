package com.offerpk.musicdownloader.download

import android.content.Context
import android.os.Environment
import com.farimarwat.commons.VideoInfo
import com.farimarwat.commons.YoutubeDLRequest
import com.farimarwat.library.YoutubeDL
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

    /** See DownloadEngine: stale yt-dlp callbacks after a cancel are ignored. */
    @Volatile
    private var generation = 0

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
        // Never reset out from under a running or queued download:
        // the queue reads Idle as "finished".
        if (_state.value is DownloadState.Downloading ||
            _state.value is DownloadState.FetchingInfo
        ) return
        _state.value = DownloadState.Idle
    }

    fun cancelCurrent() {
        if (!DownloadQueue.cancel(OWNER)) {
            generation++
            currentJob?.cancel()
            currentJob = null
            _state.value = DownloadState.Idle
            // Explicit cancel: partials go at once (a failure would
            // keep them for resume — see DownloadQueue).
            DownloadQueue.cleanStalePartFiles(videoDirs(), maxAgeMs = 0L)
        }
    }

    /** Queue callback: cancel the download that is actually running. */
    private fun cancelActiveDownload() {
        generation++
        currentJob?.cancel()
        currentJob = null
        _state.value = DownloadState.Idle
    }

    /**
     * [category] (share-sheet chip) routes the mp4 into
     * MusicDownloader/<Category> privately and
     * Movies/MusicDownloader/<Category> publicly. Null keeps the
     * legacy folder/root.
     */
    fun download(rawUrl: String, category: ContentCategory? = null) {
        if (!downloadEngine.engineReady.value) {
            if (!DownloadQueue.isBusy(OWNER)) {
                _state.value = DownloadState.Error(
                    "Downloader is still starting — try again in a few seconds.",
                )
            }
            return
        }
        val url = extractFacebookUrl(rawUrl.trim())
        if (url == null) {
            if (!DownloadQueue.isBusy(OWNER)) {
                _state.value = DownloadState.Error(
                    "That does not look like a Facebook video link. Paste a link " +
                        "from a public Facebook video or Reel — watch, reel, videos " +
                        "or fb.watch.",
                )
            }
            return
        }
        _state.value = DownloadState.Downloading(
            title = "Queued — waiting to download",
            percent = -1f,
            downloadedBytes = 0L,
            status = "Queued",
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
                onRemovedFromQueue = { _state.value = DownloadState.Idle },
                url = url,
                category = category,
            ),
        )
    }

    private fun beginDownload(url: String, category: ContentCategory?) {
        val gen = ++generation
        _state.value = DownloadState.FetchingInfo(url)
        val infoRequest = YoutubeDLRequest(url).addOption("--no-playlist")
        YoutubeDL.getInfo(
            request = infoRequest,
            onSuccess = { info ->
                if (gen == generation) {
                    startDownload(url, info, merged = true, gen = gen, category = category)
                }
            },
            onError = { error ->
                if (gen != generation) return@getInfo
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
        currentJob = YoutubeDL.download(
            request = request,
            progressCallBack = { percent, bytes, status ->
                // Called on a background thread; StateFlow is thread-safe.
                if (gen == generation) {
                    _state.value = DownloadState.Downloading(title, percent, bytes, status)
                }
            },
            onStartProcess = { },
            onEndProcess = { response ->
                if (gen != generation) return@download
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
                                if (gen == generation) {
                                    _state.value = DownloadState.Error(
                                        message = "Download finished but the " +
                                            "video file was not found. Tap " +
                                            "retry to download it again.",
                                        details = "integrity=MISSING",
                                    )
                                }
                            }
                            !integrity.ok -> {
                                DownloadIntegrity.quarantine(file)
                                refreshVideos()
                                if (gen == generation) {
                                    _state.value = DownloadState.Error(
                                        message = integrity.userMessage("video"),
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
                                refreshVideos()
                                if (gen == generation) {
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
                if (gen != generation) return@download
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
            loginMessage = "This video needs login — only public Facebook videos download in this version.",
            unsupportedUrlMessage = "That link is not a Facebook video. Paste a link from a public " +
                "video or Reel — if it is a short fb.watch or share link, " +
                "open it in a browser first and paste the full watch or reel link.",
            unavailableMessage = "Video unavailable — check the link and try again.",
            rateLimitMessage = "Facebook is rate-limiting downloads right now. Wait a few minutes and try again.",
            unableToDownloadMessage = "Could not download this video. Check your connection and try again.",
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
