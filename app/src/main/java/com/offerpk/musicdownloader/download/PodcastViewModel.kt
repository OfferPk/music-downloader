package com.offerpk.musicdownloader.download

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.PlaybackException
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.playback.PreviewTrack
import com.offerpk.musicdownloader.playback.StreamKind
import com.offerpk.musicdownloader.playback.StreamRecoveryPolicy
import com.offerpk.musicdownloader.playback.StreamRecoveryTracker
import com.offerpk.musicdownloader.search.SearchEngine
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import kotlinx.coroutines.launch

sealed interface PodcastState {
    data object Idle : PodcastState
    data class Resolving(val url: String) : PodcastState
    data class Playing(val track: PreviewTrack) : PodcastState
    /**
     * Short plain-language [message] for the user; the raw yt-dlp log
     * (if any) rides in [details] and is shown only behind a
     * "Details" toggle — never dumped as the main message.
     */
    data class Error(val message: String, val details: String? = null) : PodcastState
}

/** A resolved podcast, waiting for MainActivity to hand it to the player. */
data class PodcastPlayRequest(val track: PreviewTrack, val startPositionMs: Long)

/**
 * The last podcast the user was listening to, saved on the phone
 * (SharedPreferences, written by PodcastScreen) so reopening the
 * tab can offer to resume where they left off. Only the link,
 * title, position and speed are kept — never any audio.
 */
data class SavedPodcast(
    val url: String,
    val title: String,
    val positionMs: Long,
    val durationMs: Long,
    val speed: Float,
) {
    /**
     * Worth offering a resume for: far enough in that starting
     * over would lose something, and not so close to the end that
     * it is effectively finished.
     */
    fun isResumable(): Boolean =
        url.isNotBlank() &&
            positionMs >= RESUME_MIN_POSITION_MS &&
            (durationMs <= 0 || positionMs < durationMs - RESUME_END_MARGIN_MS)

    companion object {
        /** Speeds offered on the podcast tab. */
        val SPEEDS = listOf(1f, 1.25f, 1.5f, 2f)

        /** Below this, a resume offer is pointless — just start over. */
        const val RESUME_MIN_POSITION_MS = 10_000L

        /** This close to the end counts as finished. */
        const val RESUME_END_MARGIN_MS = 10_000L
    }
}

/**
 * Podcast: stream a YouTube video's audio in the background, without
 * downloading anything. The user pastes a link, the stream URL is
 * resolved on the device with yt-dlp (the same downloader the rest of
 * the app uses), and the audio plays through the existing foreground
 * playback service — it keeps playing with the screen off, in the
 * background, and across tab switches, until the user stops it.
 *
 * Stream URLs expire after a few hours (YouTube time-limits them), so
 * a long podcast can die mid-play with an HTTP 403 — possibly more
 * than once in one sitting. Each expiry incident is re-resolved and
 * playback resumes where it stopped (see StreamRecoveryTracker: a
 * new recovery needs real progress or time since the last, so a
 * dead stream can never spin a retry loop); anything else fails
 * with a plain error and a Play button — never a silent stop.
 *
 * A new link while one plays stops the old stream and starts the new
 * one (the player holds one item; handing it a new track replaces
 * the old one). Nothing is ever added to the Library and no episode
 * ever enters a Songs/Naat/Qawwali queue.
 *
 * Episode manager (v2.61): episodes the user adds are kept in
 * [episodes] with per-episode resume position and played/unplayed
 * state. Downloading is explicit, runs in this ViewModel's own
 * one-at-a-time podcast queue (separate from the song download
 * queue), respects Download-only-on-Wi-Fi, and saves only into the
 * podcast-only folder — never the library. A downloaded episode
 * plays from its local file; anything else streams as before.
 */
class PodcastViewModel(
    private val context: Context,
    private val searchEngine: SearchEngine,
    private val downloadEngine: DownloadEngine,
) : ViewModel() {
    private val _state = MutableStateFlow<PodcastState>(PodcastState.Idle)
    val state: StateFlow<PodcastState> = _state.asStateFlow()

    private val _playRequest = MutableStateFlow<PodcastPlayRequest?>(null)
    val playRequest: StateFlow<PodcastPlayRequest?> = _playRequest.asStateFlow()

    /** Engine readiness lives on the YouTube engine — YoutubeDL.init runs once. */
    val engineReady: StateFlow<Boolean> = downloadEngine.engineReady
    val ytdlpVersion: StateFlow<String?> = downloadEngine.ytdlpVersion

    private var resolveJob: Job? = null
    private var currentVideoId: String? = null
    private var currentTrack: PreviewTrack? = null

    // ---- Episode manager (v2.61) ----

    private val episodePrefs = context.getSharedPreferences(
        EPISODE_PREFS, Context.MODE_PRIVATE,
    )

    private val _episodes = MutableStateFlow(
        PodcastEpisodePlanner.restoreAfterRestart(
            PodcastEpisodeStoreCodec.decode(
                episodePrefs.getString(KEY_EPISODES, null),
            ),
        ),
    )
    val episodes: StateFlow<List<PodcastEpisode>> =
        _episodes.asStateFlow()

    private val _episodeError = MutableStateFlow<String?>(null)
    val episodeError: StateFlow<String?> = _episodeError.asStateFlow()

    /** Id of the episode downloading right now, if any. */
    private var activeDownloadId: String? = null
    private var lastPositionSavedMs: Long = -1L

    private fun saveEpisodes(list: List<PodcastEpisode>) {
        _episodes.value = list
        episodePrefs.edit()
            .putString(KEY_EPISODES, PodcastEpisodeStoreCodec.encode(list))
            .apply()
    }

    fun clearEpisodeError() {
        _episodeError.value = null
    }

    /**
     * Add the pasted link as an episode (title/show fill in when it
     * streams or downloads). Returns the episode id, or null with
     * [episodeError] set when the link is not a YouTube podcast link.
     */
    fun addEpisode(rawUrl: String): String? {
        val url = rawUrl.trim()
        val videoId = extractYouTubeVideoId(url)
        if (videoId == null) {
            _episodeError.value = context.getString(
                R.string.err_not_youtube_podcast_link,
            )
            return null
        }
        saveEpisodes(
            PodcastEpisodePlanner.upsert(
                _episodes.value,
                PodcastEpisode(
                    id = videoId,
                    url = url,
                    title = "",
                    addedAtMs = System.currentTimeMillis(),
                ),
            ),
        )
        return videoId
    }

    /** Add (if needed) and queue this link for episode download. */
    fun addAndDownloadEpisode(rawUrl: String) {
        val id = addEpisode(rawUrl) ?: return
        queueEpisodeDownload(id)
    }

    /**
     * Queue an episode download, respecting Download-only-on-Wi-Fi:
     * on metered data with the setting on it waits instead of
     * starting. [refreshEpisodeQueue] (tab opened / network back)
     * starts waiting episodes once Wi-Fi is available.
     */
    fun queueEpisodeDownload(id: String) {
        saveEpisodes(
            PodcastEpisodePlanner.enqueue(
                _episodes.value, id,
                wifiOnly = downloadEngine.wifiOnlyEnabled(),
                metered = downloadEngine.isMetered(),
            ),
        )
        startNextEpisodeDownload()
    }

    /** Re-check Wi-Fi gating and start the next queued episode. */
    fun refreshEpisodeQueue() {
        startNextEpisodeDownload()
    }

    private fun startNextEpisodeDownload() {
        if (activeDownloadId != null) return
        if (!downloadEngine.engineReady.value) return
        val next = PodcastEpisodePlanner.nextToDownload(
            _episodes.value,
            wifiOnly = downloadEngine.wifiOnlyEnabled(),
            metered = downloadEngine.isMetered(),
        ) ?: return
        activeDownloadId = next.id
        saveEpisodes(
            PodcastEpisodePlanner.markDownloading(
                _episodes.value, next.id,
            ),
        )
        downloadEngine.downloadPodcastEpisode(
            url = next.url,
            onProgress = { percent ->
                if (activeDownloadId == next.id) {
                    // Progress is display-only: update state without
                    // rewriting prefs on every tick.
                    _episodes.value = PodcastEpisodePlanner.markProgress(
                        _episodes.value, next.id,
                        percent.toInt(),
                    )
                }
            },
            onDone = { result ->
                if (activeDownloadId == next.id) {
                    activeDownloadId = null
                    saveEpisodes(
                        PodcastEpisodePlanner.markDownloaded(
                            _episodes.value, next.id,
                            fileName = result.file.name,
                            sizeBytes = result.file.length(),
                            title = result.title,
                            show = result.show,
                            durationMs = result.durationMs,
                        ),
                    )
                    startNextEpisodeDownload()
                }
            },
            onError = { message ->
                if (activeDownloadId == next.id) {
                    activeDownloadId = null
                    _episodeError.value = message
                    saveEpisodes(
                        PodcastEpisodePlanner.markFailed(
                            _episodes.value, next.id,
                        ),
                    )
                    startNextEpisodeDownload()
                }
            },
        )
    }

    /** Cancel/remove an episode from the podcast download queue. */
    fun cancelEpisodeDownload(id: String) {
        if (activeDownloadId == id) {
            activeDownloadId = null
            downloadEngine.cancelPodcastDownload()
        }
        saveEpisodes(
            PodcastEpisodePlanner.dequeue(_episodes.value, id),
        )
        startNextEpisodeDownload()
    }

    /**
     * Delete a downloaded episode file. Only with explicit
     * confirmation from the UI, and only the podcast-folder file
     * the planner names — a library song can never be deleted here.
     * The episode entry, resume point and played state stay.
     */
    fun deleteDownloadedEpisode(id: String, confirmed: Boolean) {
        val episode = _episodes.value.firstOrNull { it.id == id }
            ?: return
        val fileName = PodcastEpisodePlanner.deletableFileName(
            episode, confirmed,
        ) ?: return
        val file = File(downloadEngine.podcastDir, fileName)
        // Belt and braces: the file must sit directly inside the
        // podcast folder, whatever the stored name says.
        if (file.parentFile?.canonicalPath !=
            downloadEngine.podcastDir.canonicalPath
        ) {
            return
        }
        if (file.exists() && !file.delete()) {
            _episodeError.value = context.getString(
                R.string.pc_episode_delete_failed,
            )
            return
        }
        saveEpisodes(
            PodcastEpisodePlanner.markDownloadDeleted(
                _episodes.value, id,
            ),
        )
    }

    fun setEpisodePlayed(id: String, played: Boolean) {
        saveEpisodes(
            PodcastEpisodePlanner.setPlayed(_episodes.value, id, played),
        )
    }

    /**
     * Save the per-episode resume point while listening (throttled:
     * prefs are rewritten at most every few seconds of movement,
     * plus immediately when the episode finishes).
     */
    fun updateEpisodePosition(
        id: String,
        positionMs: Long,
        durationMs: Long,
    ) {
        val episode = _episodes.value.firstOrNull { it.id == id }
            ?: return
        val finished = durationMs > 0 &&
            positionMs >= durationMs -
            PodcastEpisodePlanner.FINISHED_MARGIN_MS
        if (!finished &&
            kotlin.math.abs(positionMs - lastPositionSavedMs) < 5_000L &&
            episode.positionMs != 0L
        ) {
            return
        }
        lastPositionSavedMs = positionMs
        saveEpisodes(
            PodcastEpisodePlanner.updatePosition(
                _episodes.value, id, positionMs, durationMs,
            ),
        )
    }

    /**
     * Play an episode from its resume point: the downloaded file
     * when there is one (offline), otherwise the usual stream.
     * Either way it is a single podcast item — never a library
     * queue, so Songs/Naat/Qawwali stay untouched.
     */
    fun playEpisode(episode: PodcastEpisode) {
        val resumeMs = PodcastEpisodePlanner.resumePositionMs(episode)
        val file = episode.fileName
            ?.takeIf {
                episode.status == PodcastDownloadStatus.DOWNLOADED &&
                    PodcastEpisodePlanner.isSafePodcastFileName(it)
            }
            ?.let { File(downloadEngine.podcastDir, it) }
            ?.takeIf { it.isFile }
        if (file == null) {
            play(episode.url, resumeMs)
            return
        }
        resolveJob?.cancel()
        currentVideoId = episode.id
        val track = PreviewTrack(
            videoId = episode.id,
            title = episode.title.ifBlank { episode.id },
            artist = episode.show,
            thumbnailUrl = null,
            durationSec = episode.durationMs / 1000L,
            streamUrl = Uri.fromFile(file).toString(),
        )
        currentTrack = track
        recovery.reset()
        _state.value = PodcastState.Playing(track)
        _playRequest.value = PodcastPlayRequest(track, resumeMs)
    }

    /** Expired-URL recoveries for the current stream, once per incident. */
    private val recovery = StreamRecoveryTracker()

    /**
     * Resolve the link and ask the player to stream it.
     * [startPositionMs] resumes a saved podcast where the user
     * left off; 0 starts from the beginning.
     */
    fun play(rawUrl: String, startPositionMs: Long = 0L) {
        val url = rawUrl.trim()
        val videoId = extractYouTubeVideoId(url)
        if (videoId == null) {
            _state.value = PodcastState.Error(
context.getString(R.string.err_not_youtube_podcast_link),
            )
            return
        }
        if (!downloadEngine.engineReady.value) {
            _state.value = PodcastState.Error(
                context.getString(R.string.err_downloader_starting),
            )
            return
        }
        resolveJob?.cancel()
        currentVideoId = videoId
        currentTrack = null
        recovery.reset()
        _state.value = PodcastState.Resolving(url)
        resolveJob = viewModelScope.launch {
            searchEngine.resolveTrack(videoId)
                .onSuccess { track ->
                    currentTrack = track
                    saveEpisodes(
                        PodcastEpisodePlanner.upsert(
                            _episodes.value,
                            PodcastEpisode(
                                id = track.videoId,
                                url = track.watchUrl,
                                title = track.title,
                                show = track.artist,
                                durationMs = track.durationSec * 1000L,
                                addedAtMs = System.currentTimeMillis(),
                            ),
                        ),
                    )
                    _state.value = PodcastState.Playing(track)
                    _playRequest.value = PodcastPlayRequest(
                        track,
                        StreamRecoveryPolicy.clampSeek(
                            startPositionMs,
                            track.durationSec * 1000L,
                        ),
                    )
                }
                .onFailure { error ->
                    _state.value = PodcastState.Error(
                        message = friendlyError(error),
                        details = (error.message ?: "")
                            .take(DETAILS_MAX_CHARS).takeIf { it.isNotBlank() },
                    )
                }
        }
    }

    fun clearPlayRequest() {
        _playRequest.value = null
    }

    /**
     * The player reported an error while a podcast was playing.
     * [positionMs] is where playback stopped. Only an expired /
     * invalid stream URL is retried, once per incident — any other
     * error (no internet, a removed video) fails plainly instead of
     * looping or silently pretending to still play. Called from
     * MainActivity, which watches the player's error flow.
     */
    fun onPlayerError(error: PlaybackException, positionMs: Long) {
        val track = currentTrack ?: return
        if (_state.value !is PodcastState.Playing) return
        // Any player error ends the "Playing" claim: recover an
        // expired URL, otherwise say plainly what happened. (Before,
        // a non-403 error returned silently and the tab kept showing
        // a playing podcast that had actually stopped.)
        if (!recovery.shouldRetry(
                error.errorCode, positionMs, System.currentTimeMillis(),
            )
        ) {
            _state.value = PodcastState.Error(
                StreamRecoveryPolicy.errorMessage(
                    error.errorCode, StreamKind.PODCAST,
                ).resolve(context),
            )
            return
        }
        val videoId = currentVideoId ?: return
        val resumeMs = StreamRecoveryPolicy.clampSeek(
            positionMs, track.durationSec * 1000L,
        )
        _state.value = PodcastState.Resolving(track.watchUrl)
        resolveJob?.cancel()
        resolveJob = viewModelScope.launch {
            searchEngine.resolveTrack(videoId)
                .onSuccess { newTrack ->
                    currentTrack = newTrack
                    _state.value = PodcastState.Playing(newTrack)
                    _playRequest.value = PodcastPlayRequest(
                        newTrack,
                        StreamRecoveryPolicy.clampSeek(
                            resumeMs, newTrack.durationSec * 1000L,
                        ),
                    )
                }
                .onFailure { err ->
                    _state.value = PodcastState.Error(
                        message = friendlyError(err),
                        details = (err.message ?: "")
                            .take(DETAILS_MAX_CHARS).takeIf { it.isNotBlank() },
                    )
                }
        }
    }

    /**
     * The stream stopped outside the app (Stop from the notification,
     * or the service going away) while this screen still thought it
     * was playing. Back to idle — the saved link + position stay, so
     * the tab can offer to resume instead of starting over.
     */
    fun onStoppedExternally() {
        resolveJob?.cancel()
        currentVideoId = null
        currentTrack = null
        recovery.reset()
        _state.value = PodcastState.Idle
    }

    /** Stop: back to idle. The saved resume point stays for next time. */
    fun clear() {
        resolveJob?.cancel()
        currentVideoId = null
        currentTrack = null
        recovery.reset()
        _playRequest.value = null
        _state.value = PodcastState.Idle
    }

    fun clearError() {
        if (_state.value is PodcastState.Error) _state.value = PodcastState.Idle
    }

    private fun friendlyError(error: Throwable): String {
        val raw = error.message ?: ""
        val lower = raw.lowercase()
        return context.getString(
            when {
                "age" in lower && ("confirm" in lower || "sign in" in lower) ->
                    R.string.err_age_restricted_play
                "private video" in lower -> R.string.err_video_private
                "video unavailable" in lower -> R.string.err_video_unavailable
                SearchEngine.NO_AUDIO_STREAM in lower ||
                    "no audio stream found" in lower ->
                    R.string.err_no_audio_stream_video
                "403" in raw || "410" in raw -> R.string.err_stream_link_expired
                "timed out" in lower || "timeout" in lower ->
                    R.string.err_timed_out_try_again
                "unknownhost" in lower || "unable to resolve host" in lower ||
                    "network is unreachable" in lower ->
                    R.string.err_no_internet_try_again
                "429" in raw -> R.string.err_yt_rate_limit
                "unable to download" in lower -> R.string.err_could_not_play_video
                raw.isBlank() -> R.string.err_could_not_play_video
                // Generic failure: one short line in the user's own
                // words. The raw yt-dlp log rides in Error.details,
                // behind a "Details" toggle — never as the message.
                else -> R.string.err_play_generic
            },
        )
    }

    companion object {
        /** Raw-log cap for Error.details (the "Details" view). */
        private const val DETAILS_MAX_CHARS = 1000

        private const val EPISODE_PREFS = "podcast-episodes"
        private const val KEY_EPISODES = "episodes"
    }
}
