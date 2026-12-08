package com.offerpk.musicdownloader.download

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.PlaybackException
import com.offerpk.musicdownloader.playback.PreviewTrack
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
 * Podcast: stream a YouTube video's audio in the background, without
 * downloading anything. The user pastes a link, the stream URL is
 * resolved on the device with yt-dlp (the same downloader the rest of
 * the app uses), and the audio plays through the existing foreground
 * playback service — it keeps playing with the screen off, in the
 * background, and across tab switches, until the user stops it.
 *
 * Stream URLs expire after a few hours (YouTube time-limits them), so
 * a long podcast can die mid-play with an HTTP 403. When that
 * happens, the stream is re-resolved ONCE and playback resumes where
 * it stopped; if that fails too, the user gets a plain error and a
 * Play button — never a silent stop, never a retry loop.
 *
 * A new link while one plays stops the old stream and starts the new
 * one (the player holds one item; handing it a new track replaces
 * the old one). Nothing is ever saved to a file and nothing is added
 * to the Library — a podcast is streaming only, and the UI must never
 * claim download or offline play for it.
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

    /** True once the current stream URL has already been re-resolved. */
    private var retryUsed: Boolean = false

    /** Resolve the link and ask the player to stream it. */
    fun play(rawUrl: String) {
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
        retryUsed = false
        _state.value = PodcastState.Resolving(url)
        resolveJob = viewModelScope.launch {
            searchEngine.resolveTrack(videoId)
                .onSuccess { track ->
                    currentTrack = track
                    _state.value = PodcastState.Playing(track)
                    _playRequest.value = PodcastPlayRequest(track, 0L)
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
     * invalid stream URL is retried, and only once — any other error
     * (no internet, a removed video) fails plainly instead of
     * looping. Called from MainActivity, which watches the player's
     * error flow.
     */
    fun onPlayerError(error: PlaybackException, positionMs: Long) {
        val track = currentTrack ?: return
        if (_state.value !is PodcastState.Playing) return
        if (error.errorCode != PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) return
        if (retryUsed) {
            _state.value = PodcastState.Error(
                "The stream stopped and could not be restarted. " +
                    "Press Play to try again.",
            )
            return
        }
        val videoId = currentVideoId ?: return
        retryUsed = true
        _state.value = PodcastState.Resolving(track.watchUrl)
        resolveJob?.cancel()
        resolveJob = viewModelScope.launch {
            searchEngine.resolveTrack(videoId)
                .onSuccess { newTrack ->
                    currentTrack = newTrack
                    _state.value = PodcastState.Playing(newTrack)
                    _playRequest.value = PodcastPlayRequest(newTrack, positionMs)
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
     * was playing. Back to idle — the link field still holds the URL,
     * so Play starts it again.
     */
    fun onStoppedExternally() {
        resolveJob?.cancel()
        currentVideoId = null
        currentTrack = null
        retryUsed = false
        _state.value = PodcastState.Idle
    }

    /** Stop: back to idle, nothing left behind. */
    fun clear() {
        resolveJob?.cancel()
        currentVideoId = null
        currentTrack = null
        retryUsed = false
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
