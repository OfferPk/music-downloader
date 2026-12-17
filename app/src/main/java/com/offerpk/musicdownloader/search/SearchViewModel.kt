package com.offerpk.musicdownloader.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.download.DownloadEngine
import androidx.media3.common.PlaybackException
import com.offerpk.musicdownloader.playback.PreviewTrack
import com.offerpk.musicdownloader.playback.StreamKind
import com.offerpk.musicdownloader.playback.StreamRecoveryPolicy
import com.offerpk.musicdownloader.playback.StreamRecoveryTracker
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

sealed interface SearchUiState {
    data object Idle : SearchUiState
    data object Loading : SearchUiState
    data class Results(val results: List<SearchResult>) : SearchUiState
    data class Error(val message: String) : SearchUiState
}

/** A resolved preview, waiting for MainActivity to hand it to the player. */
data class PreviewPlayRequest(val track: PreviewTrack, val startPositionMs: Long)

/**
 * YouTube search + preview. The Download tab (paste a link) is a
 * SEPARATE route and stays exactly as it is — this screen is the
 * second route: search by song name, listen first, then download.
 */
class SearchViewModel(
    private val engine: SearchEngine,
    private val downloadEngine: DownloadEngine,
    private val settings: SettingsStore? = null,
) : ViewModel() {
    private val _state = MutableStateFlow<SearchUiState>(SearchUiState.Idle)
    val state: StateFlow<SearchUiState> = _state.asStateFlow()

    /**
     * A resolved preview, waiting for MainActivity to hand it to the
     * player. Cleared as soon as it is consumed.
     */
    private val _previewRequest = MutableStateFlow<PreviewPlayRequest?>(null)
    val previewRequest: StateFlow<PreviewPlayRequest?> =
        _previewRequest.asStateFlow()

    /** True while an expired preview URL is being re-resolved. */
    private val _previewRecovering = MutableStateFlow(false)
    val previewRecovering: StateFlow<Boolean> =
        _previewRecovering.asStateFlow()

    /** The preview session's result/track, for expiry recovery. */
    private var currentResult: SearchResult? = null
    private var currentTrack: PreviewTrack? = null
    private val recovery = StreamRecoveryTracker()

    /** The video id whose stream URL is being resolved right now. */
    private val _previewLoadingId = MutableStateFlow<String?>(null)
    val previewLoadingId: StateFlow<String?> = _previewLoadingId.asStateFlow()

    private val _previewError = MutableStateFlow<String?>(null)
    val previewError: StateFlow<String?> = _previewError.asStateFlow()

    private var searchJob: Job? = null

    /**
     * Recent Search-tab queries, most recent first, persisted
     * on-device in settings. Tapping one re-runs it; the list can
     * be cleared from the Search tab.
     */
    private val _recentSearches = MutableStateFlow(
        RecentSearches.decode(settings?.recentSearches),
    )
    val recentSearches: StateFlow<List<String>> = _recentSearches.asStateFlow()

    fun clearRecentSearches() {
        _recentSearches.value = emptyList()
        settings?.recentSearches = ""
    }

    fun removeRecentSearch(query: String) {
        _recentSearches.value =
            RecentSearches.remove(_recentSearches.value, query)
        settings?.recentSearches = RecentSearches.encode(_recentSearches.value)
    }

    private fun recordRecentSearch(query: String) {
        _recentSearches.value =
            RecentSearches.add(_recentSearches.value, query)
        settings?.recentSearches = RecentSearches.encode(_recentSearches.value)
    }

    /**
     * The stream resolve for the latest preview tap. A new tap cancels
     * the previous one, so a slow resolve for an earlier song can never
     * finish after a newer tap and play the wrong song.
     */
    private var previewJob: Job? = null

    fun search(query: String) {
        if (query.isBlank()) return
        // Remember the query even if this attempt then fails
        // (offline, engine still starting): it is still what the
        // user searched for, and one tap retries it.
        recordRecentSearch(query)
        if (!downloadEngine.engineReady.value) {
            _state.value = SearchUiState.Error(
                "Downloader is still starting — try again in a few seconds.",
            )
            return
        }
        searchJob?.cancel()
        _state.value = SearchUiState.Loading
        searchJob = viewModelScope.launch {
            engine.search(query, MAX_RESULTS)
                .onSuccess { rawResults ->
                    // The same song can come back twice (repeated
                    // id, or re-listed under a new id); show it once.
                    val results = SearchResultsPolicy.dedupe(rawResults)
                    _state.value = if (results.isEmpty()) {
                        SearchUiState.Error(
                            "No results for \"$query\". Try different words.",
                        )
                    } else {
                        SearchUiState.Results(results)
                    }
                }
                .onFailure { error ->
                    _state.value = SearchUiState.Error(SearchEngine.friendlyError(error))
                }
        }
    }

    fun clearSearch() {
        searchJob?.cancel()
        previewJob?.cancel()
        _previewLoadingId.value = null
        _previewRecovering.value = false
        _state.value = SearchUiState.Idle
    }

    /**
     * The preview screen closed: forget the session so a late player
     * error cannot resurrect a preview the user already left, and
     * nothing about it lingers (it was never in the Library).
     */
    fun clearPreviewSession() {
        previewJob?.cancel()
        currentResult = null
        currentTrack = null
        recovery.reset()
        _previewRecovering.value = false
        _previewError.value = null
        _previewRequest.value = null
    }

    /** Resolve the stream URL for one result and ask the player to preview it. */
    fun preview(result: SearchResult) = previewAt(result, 0L, manual = true)

    private fun previewAt(
        result: SearchResult,
        startPositionMs: Long,
        manual: Boolean = false,
    ) {
        // Only the latest tap counts: cancel any resolve still running
        // for an earlier tap before starting this one.
        previewJob?.cancel()
        _previewError.value = null
        // A manual tap is a fresh start; an automatic recovery
        // (manual = false) must keep its incident history.
        if (manual || currentResult?.videoId != result.videoId) {
            recovery.reset()
        }
        currentResult = result
        _previewLoadingId.value = result.videoId
        previewJob = viewModelScope.launch {
            engine.resolveStreamUrl(result.videoId)
                .onSuccess { streamUrl ->
                    // A newer tap may have superseded this resolve while
                    // it was finishing — its result must not play.
                    if (!isActive) return@onSuccess
                    if (_previewLoadingId.value == result.videoId) {
                        _previewLoadingId.value = null
                    }
                    val track = PreviewTrack(
                        videoId = result.videoId,
                        title = result.title,
                        artist = result.artist,
                        thumbnailUrl = result.thumbnailUrl,
                        durationSec = result.durationSec,
                        streamUrl = streamUrl,
                    )
                    currentTrack = track
                    _previewRecovering.value = false
                    _previewRequest.value = PreviewPlayRequest(
                        track,
                        StreamRecoveryPolicy.clampSeek(
                            startPositionMs, result.durationSec * 1000L,
                        ),
                    )
                }
                .onFailure { error ->
                    // Cancelled because a newer tap took over: not an
                    // error, and it must not clear the new tap's spinner.
                    if (!isActive) return@onFailure
                    if (_previewLoadingId.value == result.videoId) {
                        _previewLoadingId.value = null
                    }
                    _previewRecovering.value = false
                    _previewError.value = previewErrorMessage(error)
                }
        }
    }

    /**
     * Plain words for a failed preview. Deliberately NOT the search
     * wording ("Search failed…") — the search worked, only playing
     * this song's preview did not.
     */
    private fun previewErrorMessage(error: Throwable): String {
        val raw = (error.message ?: "").lowercase()
        return when {
            "403" in raw || "410" in raw ->
                "The preview stream link expired. Tap play to try again."
            "timed out" in raw || "timeout" in raw ->
                "The connection timed out. Check your connection and tap play again."
            "unknownhost" in raw || "unable to resolve host" in raw ||
                "network is unreachable" in raw ->
                "No internet connection. Check your connection and tap play again."
            "429" in raw ->
                "YouTube is rate-limiting right now. " +
                    "Wait a few minutes and tap play again."
            "sign in" in raw && "bot" in raw ->
                "YouTube asked to confirm you are not a bot. " +
                    "Wait a few minutes and tap play again."
            else ->
                "Couldn't play this preview. " +
                    "Check your connection and tap play again."
        }
    }

    /**
     * The player errored while a preview streamed. An expired URL
     * is re-resolved once per incident and resumes where it stopped
     * (a preview paused for hours, then played, is the usual case);
     * anything else becomes a plain error on the preview screen
     * instead of a silently stuck player. Returns true when the
     * error belonged to the preview session.
     */
    fun onPlayerError(error: PlaybackException, positionMs: Long): Boolean {
        val result = currentResult ?: return false
        if (currentTrack == null) return false
        if (!recovery.shouldRetry(
                error.errorCode, positionMs, System.currentTimeMillis(),
            )
        ) {
            _previewRecovering.value = false
            _previewError.value = StreamRecoveryPolicy.errorMessage(
                error.errorCode, StreamKind.PREVIEW,
            )
            return true
        }
        _previewRecovering.value = true
        _previewError.value = null
        previewAt(result, positionMs)
        return true
    }

    /** Retry button on the preview screen after a plain error. */
    fun retryPreview() {
        val result = currentResult ?: return
        previewAt(result, 0L, manual = true)
    }

    fun clearPreviewRequest() {
        _previewRequest.value = null
    }

    fun clearPreviewError() {
        _previewError.value = null
    }

    companion object {
        private const val MAX_RESULTS = 20
    }
}
