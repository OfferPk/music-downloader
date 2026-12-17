package com.offerpk.musicdownloader.download

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.PlaybackException
import com.offerpk.musicdownloader.playback.PreviewTrack
import com.offerpk.musicdownloader.playback.StreamKind
import com.offerpk.musicdownloader.playback.StreamRecoveryPolicy
import com.offerpk.musicdownloader.playback.StreamRecoveryTracker
import com.offerpk.musicdownloader.search.SearchEngine
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
 * the old one). No audio is ever saved to a file and nothing is added
 * to the Library — a podcast is streaming only, and the UI must never
 * claim download or offline play for it. The one thing kept on the
 * phone is the last link + position + speed ([SavedPodcast], saved
 * by the screen), purely so the tab can offer to resume.
 */
class PodcastViewModel(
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
                "That does not look like a YouTube link. Paste a full " +
                    "YouTube video link — watch, youtu.be, shorts or live.",
            )
            return
        }
        if (!downloadEngine.engineReady.value) {
            _state.value = PodcastState.Error(
                "Downloader is still starting — try again in a few seconds.",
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
                ),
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
        return when {
            "age" in lower && ("confirm" in lower || "sign in" in lower) ->
                "This video is age-restricted and needs a YouTube sign-in, so it cannot be played. Try another link."
            "private video" in lower ->
                "This video is private."
            "video unavailable" in lower ->
                "Video unavailable — check the link and try again."
            "no audio stream found" in lower ->
                "No audio stream found for this video."
            "403" in raw || "410" in raw ->
                "The stream link expired. Press Play to try again."
            "timed out" in lower || "timeout" in lower ->
                "The connection timed out. Check your connection and try again."
            "unknownhost" in lower || "unable to resolve host" in lower ||
                "network is unreachable" in lower ->
                "No internet connection. Check your connection and try again."
            "429" in raw ->
                "YouTube is rate-limiting right now. Wait a few minutes and try again."
            "unable to download" in lower ->
                "Could not play this video. Check your connection and try again."
            raw.isBlank() ->
                "Could not play this video. Check your connection and try again."
            // Generic failure: one short line in the user's own words.
            // The raw yt-dlp log rides in Error.details, behind a
            // "Details" toggle — never as the main message.
            else -> "Play nahi ho saka — dobara try karein"
        }
    }

    companion object {
        /** Raw-log cap for Error.details (the "Details" view). */
        private const val DETAILS_MAX_CHARS = 1000
    }
}
