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

/** One downloaded TikTok song: the mp3 in the app's TikTok folder. */
data class DownloadedSong(
    val file: File,
    val displayName: String,
    val sizeBytes: Long,
    val modifiedAt: Long,
)

/**
 * Downloads the SONG in a TikTok as an mp3 on the device with yt-dlp
 * (youtubedl-boom-lite) — the same downloader the YouTube tab uses.
 * No server, no account: the phone does the work, the mp3 lands in the
 * app's own MusicDownloader/TikTok folder, a copy is published to the
 * public Music/MusicDownloader folder (see [MediaStorePublisher]), and
 * the TikTok tab lists the private file. The sub-folder matters:
 * YouTube downloads live directly in MusicDownloader, so listing that
 * shared folder by ".mp3" alone put YouTube songs in the TikTok list.
 * Tapping a song opens it in the phone's audio player. The video itself
 * is never downloaded.
 *
 * Quality, honestly: TikTok serves a native audio format that is
 * already mp3 at 128 kbps / 44.1 kHz / stereo, so `-x --audio-format
 * mp3` downloads it directly with NO re-encode — the mp3 is TikTok's
 * own audio quality, and the UI must never claim more (no 192 kbps).
 * A TikTok with no native audio format falls back to extracting the
 * audio from the best video's audio track and converting it to mp3 at
 * 128K with the lite ffmpeg (matching source quality, not upconverted).
 * Verified on desktop yt-dlp 2026.12.06 against a real TikTok:
 * "Not converting audio; file is already in target format mp3".
 *
 * yt-dlp prints an impersonation warning for TikTok ("no impersonate
 * target is available") — the download still succeeds. If the bundled
 * yt-dlp version ever behaves differently on-device, the exact error
 * surfaces in Error.details; do not silently switch libraries.
 *
 * Public TikToks only: a video that needs login fails with a plain
 * message — there is no cookie import in v2.7.
 *
 * Display name: the video title. yt-dlp's `track` field is not a
 * music title on TikTok (it is often just "original music" in another
 * language), so it is not used.
 */
class TikTokAudioEngine(
    private val context: Context,
    private val downloadEngine: DownloadEngine,
) {
    private val _state = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val state: StateFlow<DownloadState> = _state.asStateFlow()

    /** Engine readiness lives on the YouTube engine — YoutubeDL.init runs once. */
    val engineReady: StateFlow<Boolean> = downloadEngine.engineReady
    val ytdlpVersion: StateFlow<String?> = downloadEngine.ytdlpVersion

    private val _songs = MutableStateFlow<List<DownloadedSong>>(emptyList())
    val songs: StateFlow<List<DownloadedSong>> = _songs.asStateFlow()

    @Volatile
    private var currentJob: Job? = null

    /** See DownloadEngine: stale yt-dlp callbacks after a cancel are ignored. */
    @Volatile
    private var generation = 0

    /** For the MediaStore publish copy after a download (IO work). */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * The shared MusicDownloader folder. YouTube downloads still live
     * here directly; TikTok downloads used to as well (see
     * [migrateLegacySongs]).
     */
    private val legacyMusicDir: File
        get() = File(
            context.getExternalFilesDir(Environment.DIRECTORY_MUSIC),
            "MusicDownloader",
        ).apply { if (!exists()) mkdirs() }

    /**
     * TikTok's own sub-folder — no storage permission needed on
     * Android 10+. Downloads land here and the list is built from here
     * only, so YouTube mp3s in the parent folder never show up.
     */
    val musicDir: File
        get() = File(legacyMusicDir, "TikTok")
            .apply { if (!exists()) mkdirs() }

    /**
     * Move TikTok songs downloaded before the sub-folder existed out of
     * the shared folder. Identification is by the file name this engine
     * has always written, "<title>-<videoId>.mp3", where a TikTok video
     * id is a long run of digits (19 today). A YouTube download can
     * never match: DownloadEngine names it "<videoId>.<ext>" with an
     * 11-character id, far shorter than a hyphen plus 15+ digits. So
     * only files this engine wrote are moved; everything else in the
     * shared folder is left exactly as it is.
     *
     * Safe by construction: a file is moved only if no file of that
     * name is already in the TikTok folder (never overwritten, never
     * deleted), and renameTo within the same folder tree either moves
     * it whole or leaves it in place to be retried on the next refresh.
     */
    private fun migrateLegacySongs() {
        val targetDir = musicDir
        legacyMusicDir.listFiles()
            ?.filter { it.isFile && LEGACY_TIKTOK_FILE.matches(it.name) }
            ?.forEach { legacy ->
                val target = File(targetDir, legacy.name)
                if (!target.exists()) {
                    legacy.renameTo(target)
                }
            }
    }

    /** Re-scan the TikTok folder — the list is the folder, no new table. */
    /** TikTok folder plus its Songs/Naat/Qawwali subfolders. */
    private fun songDirs(): List<File> =
        listOf(musicDir) + ContentCategory.entries.map {
            File(musicDir, it.folder)
        }

    @Synchronized
    fun refreshSongs() {
        migrateLegacySongs()
        val files = songDirs()
            .flatMap { dir -> dir.listFiles()?.toList().orEmpty() }
            .filter { it.isFile && it.extension.lowercase() == "mp3" }
            .sortedByDescending { it.lastModified() }
        _songs.value = files.map {
            DownloadedSong(
                file = it,
                displayName = displayNameFor(it),
                sizeBytes = it.length(),
                modifiedAt = it.lastModified(),
            )
        }
    }

    /**
     * Delete one downloaded song's file and refresh the list. The
     * file is deleted by its own path, whatever folder it sits in —
     * the path is never rebuilt from [musicDir], so this keeps
     * working if the download folder ever moves. A file that is
     * already gone counts as deleted; the refresh drops it from the
     * list either way.
     */
    fun deleteSong(song: DownloadedSong): Boolean {
        val deleted = deleteDownloadedFile(song.file)
        refreshSongs()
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
            DownloadQueue.cleanStalePartFiles(songDirs(), maxAgeMs = 0L)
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
     * [category] (share-sheet chip) routes the mp3 into
     * TikTok/<Category> privately and Music/MusicDownloader/<Category>
     * publicly, so Naat/Qawwali never mix into Songs in external
     * players or the car. Null keeps the legacy TikTok folder/root.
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
        val url = extractTikTokUrl(rawUrl.trim())
        if (url == null) {
            if (!DownloadQueue.isBusy(OWNER)) {
                _state.value = DownloadState.Error(
                    "That does not look like a TikTok link. Paste a link " +
                        "from a TikTok video — tiktok.com, vt.tiktok.com " +
                        "or vm.tiktok.com.",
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
                label = "TikTok download",
                state = _state,
                cleanupDirs = songDirs(),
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
                if (gen == generation) startDownload(url, info, gen, category)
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
        gen: Int,
        category: ContentCategory?,
    ) {
        val targetDir = category
            ?.let { File(musicDir, it.folder).apply { mkdirs() } }
            ?: musicDir
        val title = info.fulltitle ?: info.title ?: "TikTok song"
        val request = YoutubeDLRequest(url)
            .addOption("--no-playlist")
            // Best audio only (no video downloaded): TikTok's native
            // audio format is already mp3, so this is a direct download
            // with no re-encode. Without a native audio format, -x
            // extracts the audio and converts it to mp3 at 128K.
            .addOption("-f", "bestaudio/best")
            .addOption("-x")
            // Resume a kept .part from a failed/crashed attempt
            // instead of restarting from zero (see DownloadQueue).
            .addOption("--continue")
            .addOption("--audio-format", "mp3")
            .addOption("--audio-quality", "128K")
            // Naam/artist aur tasveer mp3 ke ANDAR embed karo, taake
            // phone ke doosre player mein bhi dikhay. Format yahan
            // hamesha mp3 hai, jo thumbnail embed support karta hai,
            // is liye koi guard nahi chahiye. Thumbnail jpg mein
            // convert karo — webp cover mp3 mein embed nahi hota.
            // --write-thumbnail jaan boojh kar nahi: alag .jpg folder
            // mein nahi chhorni, tasveer sirf file ke andar jaye.
            // Audio stream copy rehta hai (re-encode nahi); sirf
            // tags/cover likhne ke liye file dobara likhi jati hai.
            .addOption("--embed-metadata")
            .addOption("--embed-thumbnail")
            .addOption("--convert-thumbnails", "jpg")
            // Deterministic name: <title>-<videoId>.mp3 — the list shows the title.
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
                        // code 0 does not prove the mp3 is whole.
                        // Missing or corrupt is an Error (retry
                        // downloads fresh; the corrupt file is
                        // quarantined, never deleted), never a Done
                        // over a broken song in the list.
                        val file = findDownloaded(info.id)
                        val integrity = file?.let {
                            DownloadIntegrity.verify(
                                it,
                                expectedDurationSec = info.duration.toLong(),
                                isVideo = false,
                            )
                        }
                        when {
                            file == null || integrity == null -> {
                                refreshSongs()
                                if (gen == generation) {
                                    _state.value = DownloadState.Error(
                                        message = "Download finished but the " +
                                            "song file was not found. Tap " +
                                            "retry to download it again.",
                                        details = "integrity=MISSING",
                                    )
                                }
                            }
                            !integrity.ok -> {
                                DownloadIntegrity.quarantine(file)
                                refreshSongs()
                                if (gen == generation) {
                                    _state.value = DownloadState.Error(
                                        message = integrity.userMessage("song"),
                                        details = integrity.details(),
                                    )
                                }
                            }
                            else -> {
                                // Publish a copy to public
                                // Music/MusicDownloader so other
                                // players see the song and uninstalling
                                // does not delete it. The private file
                                // stays: this tab's tap-to-play opens
                                // it through the FileProvider, whose
                                // configured roots cover only the app
                                // folder (res/xml/file_paths.xml) —
                                // moving the file would crash that
                                // tap. Publish failure changes nothing:
                                // the private song is listed and plays
                                // as before.
                                publishDownloaded(file, title, category)
                                refreshSongs()
                                if (gen == generation) {
                                    _state.value = DownloadState.Done(title)
                                }
                            }
                        }
                    }
                } else {
                    val raw = response.err ?: ""
                    _state.value = DownloadState.Error(
                        message = friendlyErrorMessage(raw),
                        details = raw.take(DETAILS_MAX_CHARS).takeIf { it.isNotBlank() },
                    )
                }
            },
            onError = { error ->
                if (gen != generation) return@download
                val raw = error.message ?: ""
                _state.value = DownloadState.Error(
                    message = friendlyError(error),
                    details = raw.take(DETAILS_MAX_CHARS).takeIf { it.isNotBlank() },
                )
            },
        )
    }

    /**
     * Copy the just-downloaded mp3 (named <title>-<videoId>.mp3) into
     * the public music library. Best-effort only: any failure leaves
     * the private file as the one this tab lists and plays.
     */
    /** The just-downloaded mp3, named <title>-<videoId>.mp3. */
    private fun findDownloaded(videoId: String?): File? {
        if (videoId.isNullOrBlank()) return null
        return songDirs()
            .flatMap { dir -> dir.listFiles()?.toList().orEmpty() }
            .filter {
                it.isFile && it.extension.lowercase() == "mp3" &&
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
            context, file, isVideo = false, title = title,
            subfolder = category?.folder,
        )
    }

    private fun friendlyError(error: Throwable): String =
        friendlyErrorMessage(error.message ?: "")

    private fun friendlyErrorMessage(raw: String): String =
        friendlyDownloadErrorMessage(
            raw = raw,
            privateNeedle = "private",
            loginMessage = "This TikTok needs login — only public TikTok videos download in this version.",
            unsupportedUrlMessage = "That link is not a TikTok video. Paste a link from a " +
                "TikTok video — tiktok.com, vt.tiktok.com or vm.tiktok.com.",
            unavailableMessage = "TikTok unavailable — check the link and try again.",
            rateLimitMessage = "TikTok is rate-limiting downloads right now. Wait a few minutes and try again.",
            unableToDownloadMessage = "Could not download this song. Check your connection and try again.",
        )

    companion object {
        private const val OWNER = "tiktok"

        /** Raw-log cap for Error.details (the "Details" view). */
        private const val DETAILS_MAX_CHARS = 1000

        /** "<title>-<15-to-20-digit TikTok video id>.mp3" — see migrateLegacySongs. */
        private val LEGACY_TIKTOK_FILE =
            Regex(""".*-\d{15,20}\.mp3""", RegexOption.IGNORE_CASE)
    }
}

/** "30km WiFi+ 2km WiFi-7711652147909250318.mp3" -> "30km WiFi+ 2km WiFi". */
private fun displayNameFor(file: File): String =
    file.nameWithoutExtension.replace(Regex("-\\d+$"), "")

/** Delete [file] by its own path; already-gone counts as deleted. */
private fun deleteDownloadedFile(file: File): Boolean =
    !file.exists() || file.delete()

/**
 * Delete one downloaded song and refresh the list, for the TikTok
 * tab. TikTokViewModel does not expose the engine's delete yet, so
 * this bridge lives with the engine and uses only the ViewModel's
 * public refresh — the file is removed by its own path, whatever
 * folder it is in, so a future folder move cannot break delete.
 */
fun TikTokViewModel.deleteSong(song: DownloadedSong): Boolean {
    val deleted = deleteDownloadedFile(song.file)
    refreshSongs()
    return deleted
}
