package com.offerpk.musicdownloader.download

import android.content.Context
import android.os.Environment
import com.farimarwat.commons.VideoInfo
import com.farimarwat.commons.YoutubeDLRequest
import com.farimarwat.library.YoutubeDL
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
 * app's own MusicDownloader/TikTok folder, and the TikTok tab lists it.
 * The sub-folder matters: YouTube downloads live directly in
 * MusicDownloader, so listing that shared folder by ".mp3" alone put
 * YouTube songs in the TikTok list. Tapping a song opens it in the
 * phone's audio player. The video itself is never downloaded.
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
    @Synchronized
    fun refreshSongs() {
        migrateLegacySongs()
        val files = musicDir.listFiles()
            ?.filter { it.isFile && it.extension.lowercase() == "mp3" }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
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
        _state.value = DownloadState.Idle
    }

    fun cancelCurrent() {
        currentJob?.cancel()
        currentJob = null
        _state.value = DownloadState.Idle
    }

    fun download(rawUrl: String) {
        if (!downloadEngine.engineReady.value) {
            _state.value = DownloadState.Error(
                "Downloader is still starting — try again in a few seconds.",
            )
            return
        }
        val url = extractTikTokUrl(rawUrl.trim())
        if (url == null) {
            _state.value = DownloadState.Error(
                "That does not look like a TikTok link. Paste a link " +
                    "from a TikTok video — tiktok.com, vt.tiktok.com " +
                    "or vm.tiktok.com.",
            )
            return
        }
        _state.value = DownloadState.FetchingInfo(url)
        val infoRequest = YoutubeDLRequest(url).addOption("--no-playlist")
        YoutubeDL.getInfo(
            request = infoRequest,
            onSuccess = { info -> startDownload(url, info) },
            onError = { error ->
                _state.value = DownloadState.Error(
                    message = friendlyError(error),
                    details = (error.message ?: "")
                        .take(DETAILS_MAX_CHARS).takeIf { it.isNotBlank() },
                )
            },
        )
    }

    private fun startDownload(url: String, info: VideoInfo) {
        val title = info.fulltitle ?: info.title ?: "TikTok song"
        val request = YoutubeDLRequest(url)
            .addOption("--no-playlist")
            // Best audio only (no video downloaded): TikTok's native
            // audio format is already mp3, so this is a direct download
            // with no re-encode. Without a native audio format, -x
            // extracts the audio and converts it to mp3 at 128K.
            .addOption("-f", "bestaudio/best")
            .addOption("-x")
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
            .addOption("-o", File(musicDir, "%(title).80B-%(id)s.%(ext)s").absolutePath)
        currentJob = YoutubeDL.download(
            request = request,
            progressCallBack = { percent, bytes, status ->
                // Called on a background thread; StateFlow is thread-safe.
                _state.value = DownloadState.Downloading(title, percent, bytes, status)
            },
            onStartProcess = { },
            onEndProcess = { response ->
                if (response.exitCode == 0) {
                    refreshSongs()
                    _state.value = DownloadState.Done(title)
                } else {
                    val raw = response.err ?: ""
                    _state.value = DownloadState.Error(
                        message = friendlyErrorMessage(raw),
                        details = raw.take(DETAILS_MAX_CHARS).takeIf { it.isNotBlank() },
                    )
                }
            },
            onError = { error ->
                val raw = error.message ?: ""
                _state.value = DownloadState.Error(
                    message = friendlyError(error),
                    details = raw.take(DETAILS_MAX_CHARS).takeIf { it.isNotBlank() },
                )
            },
        )
    }

    private fun friendlyError(error: Throwable): String =
        friendlyErrorMessage(error.message ?: "")

    private fun friendlyErrorMessage(raw: String): String {
        val lower = raw.lowercase()
        return when {
            "login" in lower || "cookies" in lower || "log in" in lower ||
                "sign in" in lower || "private" in lower ||
                "only available" in lower ->
                "This TikTok needs login — only public TikTok videos download in this version."
            "unsupported url" in lower ->
                "That link is not a TikTok video. Paste a link from a " +
                    "TikTok video — tiktok.com, vt.tiktok.com or vm.tiktok.com."
            "video unavailable" in lower || "not found" in lower ->
                "TikTok unavailable — check the link and try again."
            "429" in raw ->
                "TikTok is rate-limiting downloads right now. Wait a few minutes and try again."
            "unable to download" in lower ->
                "Could not download this song. Check your connection and try again."
            raw.isBlank() ->
                "Download failed. Check your connection and try again."
            // Generic failure: one short line in the user's own words.
            // The raw yt-dlp log rides in Error.details, behind a
            // "Details" toggle — never as the main message.
            else -> "Download nahi ho saka — dobara try karein"
        }
    }

    companion object {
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
