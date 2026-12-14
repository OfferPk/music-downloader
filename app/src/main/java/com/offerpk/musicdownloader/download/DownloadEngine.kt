package com.offerpk.musicdownloader.download

import android.content.Context
import android.os.Environment
import com.farimarwat.commons.UpdateChannel
import com.farimarwat.commons.YoutubeDLRequest
import com.farimarwat.commons.VideoInfo
import com.farimarwat.library.YoutubeDL
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.SongRepository
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface DownloadState {
    data object Idle : DownloadState
    data object Preparing : DownloadState
    data class FetchingInfo(val url: String) : DownloadState
    data class Downloading(
        val title: String,
        /** 0..100, or -1 while unknown. */
        val percent: Float,
        val downloadedBytes: Long,
        val status: String,
    ) : DownloadState
    data class Done(val title: String) : DownloadState
    /**
     * Short plain-language [message] for the user; the raw yt-dlp log
     * (if any) rides in [details] and is shown only behind a
     * "Details" toggle — never dumped as the main message.
     */
    data class Error(val message: String, val details: String? = null) : DownloadState
}

/**
 * Downloads YouTube audio on the device with yt-dlp (youtubedl-boom-lite).
 * No server, no account: the phone does the work, the files land in the
 * app's own music folder, and the song is added to the local library.
 *
 * Best quality = YouTube's best audio stream (up to about 160 kbps). There
 * is no lossless audio on YouTube — the UI must never promise it.
 */
class DownloadEngine(
    private val context: Context,
    private val settings: SettingsStore,
    private val repository: SongRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val _state = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val state: StateFlow<DownloadState> = _state.asStateFlow()

    private val _engineReady = MutableStateFlow(false)
    val engineReady: StateFlow<Boolean> = _engineReady.asStateFlow()

    private val _ytdlpVersion = MutableStateFlow<String?>(null)
    val ytdlpVersion: StateFlow<String?> = _ytdlpVersion.asStateFlow()

    @Volatile
    private var currentJob: Job? = null

    /** App-owned music folder — no storage permission needed on Android 10+. */
    val musicDir: File
        get() = File(
            context.getExternalFilesDir(Environment.DIRECTORY_MUSIC),
            "MusicDownloader",
        ).apply { if (!exists()) mkdirs() }

    /** First start unpacks Python + yt-dlp (a few seconds); later starts are fast. */
    fun init() {
        _state.value = DownloadState.Preparing
        YoutubeDL.init(
            appContext = context.applicationContext,
            withFfmpeg = true,
            withAria2c = false,
            onSuccess = {
                _engineReady.value = true
                _state.value = DownloadState.Idle
                _ytdlpVersion.value = YoutubeDL.version(context.applicationContext)
                maybeUpdateYtdlp()
            },
            onError = { error ->
                _engineReady.value = false
                _state.value = DownloadState.Error(
                    "Downloader could not start: ${error.message ?: "unknown error"}. " +
                        "This app needs an ARM phone — it will not start on an x86 emulator.",
                )
            },
        )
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
        if (!_engineReady.value) {
            _state.value = DownloadState.Error(
                "Downloader is still starting — try again in a few seconds.",
            )
            return
        }
        val url = rawUrl.trim()
        if (url.isEmpty() || !isYouTubeUrl(url)) {
            _state.value = DownloadState.Error(
                "That does not look like a YouTube link. Paste a full YouTube video link.",
            )
            return
        }
        _state.value = DownloadState.FetchingInfo(url)
        tryClient(url, clientIndex = 0)
    }

    /**
     * One download attempt with one player client. If the client
     * fails with a player-client / format error (YouTube's SABR-only
     * experiment — formats with no URL), retry with the next client
     * instead of failing the download. Any other error (private
     * video, age-restricted, rate-limit, no internet) fails at once.
     */
    private fun tryClient(url: String, clientIndex: Int) {
        val client = YoutubeClients.ORDERED[clientIndex]
        val infoRequest = YoutubeDLRequest(url)
            .addOption("--no-playlist")
            .apply {
                YoutubeClients.extractorArgs(client)?.let { args ->
                    addOption("--extractor-args", args)
                }
            }
        YoutubeDL.getInfo(
            request = infoRequest,
            onSuccess = { info -> startDownload(url, info, clientIndex) },
            onError = { error ->
                val raw = error.message ?: ""
                if (clientIndex + 1 < YoutubeClients.ORDERED.size &&
                    YoutubeClients.isClientRelatedError(raw)
                ) {
                    tryClient(url, clientIndex + 1)
                } else {
                    _state.value = DownloadState.Error(
                        message = friendlyError(error),
                        details = raw.take(DETAILS_MAX_CHARS).takeIf { it.isNotBlank() },
                    )
                }
            },
        )
    }

    private fun startDownload(url: String, info: VideoInfo, clientIndex: Int) {
        val videoId = info.id
        if (videoId.isNullOrBlank()) {
            _state.value = DownloadState.Error("Could not read this video. Try another link.")
            return
        }
        val title = info.fulltitle ?: info.title ?: "Unknown song"
        val format = settings.audioFormat
        val request = YoutubeDLRequest(url)
            .addOption("--no-playlist")
            .apply {
                YoutubeClients.extractorArgs(YoutubeClients.ORDERED[clientIndex])?.let { args ->
                    addOption("--extractor-args", args)
                }
            }
            .addOption("-x")
            .addOption("--audio-format", format)
            .addOption("--audio-quality", "0")
            .addOption("--write-thumbnail")
            .addOption("--convert-thumbnails", "jpg")
            .apply {
                // Naam/artist aur tasveer file ke ANDAR bhi embed karo,
                // taake doosre player mein khulay to wahan bhi dikhay —
                // sirf app ki library tak mehdood na rahay. Upar wala
                // --write-thumbnail phir bhi rehne do: write+embed dono
                // hon to alag .jpg disk par rehti hai, jo finishDownload
                // library ke liye dhoondta hai; aur jpg mein convert
                // shuda thumbnail hi mp3/m4a cover art ban sakta hai.
                // Guard: thumbnail embed sirf kuch formats mein hota
                // hai (mp3, m4a/mp4, ogg/opus/flac, mkv/mka) — kisi
                // aur format par yt-dlp postprocessing error de kar
                // poora download fail kar deta hai. Settings mein sirf
                // mp3/m4a hain (dono supported), lekin agar kabhi koi
                // aur format aa jaye to bina tag ke download ho jaye,
                // fail na ho.
                if (format.lowercase() in setOf("mp3", "m4a")) {
                    addOption("--embed-metadata")
                    addOption("--embed-thumbnail")
                }
            }
            // Deterministic name: <videoId>.mp3 / <videoId>.jpg — easy to find again.
            .addOption("-o", File(musicDir, "%(id)s.%(ext)s").absolutePath)
        currentJob = YoutubeDL.download(
            request = request,
            progressCallBack = { percent, bytes, status ->
                // Called on a background thread; StateFlow is thread-safe.
                _state.value = DownloadState.Downloading(title, percent, bytes, status)
            },
            onStartProcess = { },
            onEndProcess = { response ->
                if (response.exitCode == 0) {
                    scope.launch { finishDownload(videoId, info, format) }
                } else {
                    val raw = response.err ?: ""
                    if (clientIndex + 1 < YoutubeClients.ORDERED.size &&
                        YoutubeClients.isClientRelatedError(raw)
                    ) {
                        tryClient(url, clientIndex + 1)
                    } else {
                        _state.value = DownloadState.Error(
                            message = friendlyErrorMessage(raw),
                            details = raw.take(DETAILS_MAX_CHARS).takeIf { it.isNotBlank() },
                        )
                    }
                }
            },
            onError = { error ->
                val raw = error.message ?: ""
                if (clientIndex + 1 < YoutubeClients.ORDERED.size &&
                    YoutubeClients.isClientRelatedError(raw)
                ) {
                    tryClient(url, clientIndex + 1)
                } else {
                    _state.value = DownloadState.Error(
                        message = friendlyError(error),
                        details = raw.take(DETAILS_MAX_CHARS).takeIf { it.isNotBlank() },
                    )
                }
            },
        )
    }

    private suspend fun finishDownload(videoId: String, info: VideoInfo, format: String) {
        val audioFile = findAudioFile(videoId, format)
        if (audioFile == null) {
            _state.value = DownloadState.Error(
                "Download finished but the audio file was not found.",
            )
            return
        }
        // Newest thumbnail wins (jpg breaks ties): on a re-download the
        // old .webp can still be sitting next to the fresh .jpg.
        val thumb = THUMBNAIL_EXTENSIONS
            .map { File(musicDir, "$videoId.$it") }
            .filter { it.exists() }
            .maxWithOrNull(
                compareBy<File> { it.lastModified() }
                    .thenBy { it.extension.lowercase() == "jpg" },
            )
        val existing = repository.getSongByVideoId(videoId)
        val song = Song(
            id = existing?.id ?: 0,
            videoId = videoId,
            title = info.fulltitle ?: info.title ?: audioFile.nameWithoutExtension,
            uploader = info.uploader?.takeIf { it.isNotBlank() } ?: "Unknown artist",
            durationSec = info.duration.toLong().coerceAtLeast(0L),
            filePath = audioFile.absolutePath,
            thumbnailPath = thumb?.absolutePath,
            isFavourite = existing?.isFavourite ?: false,
            dateAdded = existing?.dateAdded ?: System.currentTimeMillis(),
            // Re-download must not lose the resume point.
            lastPositionMs = existing?.lastPositionMs ?: 0L,
        )
        repository.addSong(song)
        // Only now — new file found and the row points at it — remove
        // leftovers from a previous download in another format. A
        // failed download never reaches here, so the old file stays.
        deleteStaleFiles(videoId, keepAudio = audioFile, keepThumb = thumb)
        _state.value = DownloadState.Done(song.title)
    }

    private fun findAudioFile(videoId: String, format: String): File? {
        // Newest match wins, exact format breaks ties. On a format
        // change (mp3 -> m4a) the old file is still in the folder
        // until cleanup, so "first match" could hand back the old
        // file — and cleanup would then delete the new one. yt-dlp
        // may also keep a different container than requested, hence
        // the wider extension set.
        return musicDir.listFiles()
            ?.filter {
                it.nameWithoutExtension == videoId &&
                    it.extension.lowercase() in AUDIO_EXTENSIONS
            }
            ?.maxWithOrNull(
                compareBy<File> { it.lastModified() }
                    .thenBy { it.extension.equals(format, ignoreCase = true) },
            )
    }

    /**
     * Deletes this song's audio/thumbnail files in other formats
     * (e.g. the old .mp3 and .webp after an .m4a re-download).
     * [keepAudio] and [keepThumb] — the files just downloaded and
     * now referenced by the library row — are never deleted.
     * Best effort: a file that cannot be deleted is just a leftover.
     */
    private fun deleteStaleFiles(videoId: String, keepAudio: File, keepThumb: File?) {
        val keepNames = setOfNotNull(keepAudio.name, keepThumb?.name)
        musicDir.listFiles()?.forEach { file ->
            if (file.name in keepNames || file.nameWithoutExtension != videoId) {
                return@forEach
            }
            val extension = file.extension.lowercase()
            val staleAudio = extension in AUDIO_EXTENSIONS
            // Only prune thumbnails when a fresh one is in hand; if
            // none was saved, whatever is there stays untouched.
            val staleThumb = keepThumb != null && extension in THUMBNAIL_EXTENSIONS
            if (staleAudio || staleThumb) file.delete()
        }
    }

    /** YouTube changes its player often — check for a newer yt-dlp once a day. */
    private fun maybeUpdateYtdlp() {
        val now = System.currentTimeMillis()
        if (now - settings.lastYtdlpUpdateCheck < 24L * 60 * 60 * 1000) return
        settings.lastYtdlpUpdateCheck = now
        scope.launch {
            try {
                YoutubeDL.updateYoutubeDL(
                    context.applicationContext,
                    UpdateChannel.STABLE,
                    onSuccess = {
                        _ytdlpVersion.value = YoutubeDL.version(context.applicationContext)
                    },
                    onError = { /* silent — the bundled version keeps working */ },
                )
            } catch (_: Exception) {
                /* silent */
            }
        }
    }

    private fun isYouTubeUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("youtube.com") || lower.contains("youtu.be")
    }

    private fun friendlyError(error: Throwable): String =
        friendlyErrorMessage(error.message ?: "")

    private fun friendlyErrorMessage(raw: String): String {
        val lower = raw.lowercase()
        return when {
            "age" in lower && ("confirm" in lower || "sign in" in lower) ->
                "This video is age-restricted and needs a YouTube sign-in, so it cannot be downloaded. Try another song."
            "private video" in lower ->
                "This video is private."
            "video unavailable" in lower ->
                "Video unavailable — check the link and try again."
            "429" in raw ->
                "YouTube is rate-limiting downloads right now. Wait a few minutes and try again."
            "unable to download" in lower ->
                "Could not download this video. Check your connection and try again."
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

        /** Containers yt-dlp may leave for a song's audio file. */
        private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "opus", "ogg")

        /** Thumbnail files yt-dlp may leave (converted jpg, or raw webp). */
        private val THUMBNAIL_EXTENSIONS = listOf("jpg", "webp")
    }
}
