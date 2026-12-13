package com.offerpk.musicdownloader.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offerpk.musicdownloader.download.DownloadEngine
import com.offerpk.musicdownloader.playback.PreviewTrack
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

/**
 * YouTube search + preview. The Download tab (paste a link) is a
 * SEPARATE route and stays exactly as it is — this screen is the
 * second route: search by song name, listen first, then download.
 */
class SearchViewModel(
    private val engine: SearchEngine,
    private val downloadEngine: DownloadEngine,
) : ViewModel() {
    private val _state = MutableStateFlow<SearchUiState>(SearchUiState.Idle)
    val state: StateFlow<SearchUiState> = _state.asStateFlow()

    /**
     * A resolved preview, waiting for MainActivity to hand it to the
     * player. Cleared as soon as it is consumed.
     */
    private val _previewRequest = MutableStateFlow<PreviewTrack?>(null)
    val previewRequest: StateFlow<PreviewTrack?> = _previewRequest.asStateFlow()

    /** The video id whose stream URL is being resolved right now. */
    private val _previewLoadingId = MutableStateFlow<String?>(null)
    val previewLoadingId: StateFlow<String?> = _previewLoadingId.asStateFlow()

    private val _previewError = MutableStateFlow<String?>(null)
    val previewError: StateFlow<String?> = _previewError.asStateFlow()

    private var searchJob: Job? = null

    /**
     * The stream resolve for the latest preview tap. A new tap cancels
     * the previous one, so a slow resolve for an earlier song can never
     * finish after a newer tap and play the wrong song.
     */
    private var previewJob: Job? = null

    fun search(query: String) {
        if (query.isBlank()) return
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
                .onSuccess { results ->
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
        _state.value = SearchUiState.Idle
    }

    /** Resolve the stream URL for one result and ask the player to preview it. */
    fun preview(result: SearchResult) {
        // Only the latest tap counts: cancel any resolve still running
        // for an earlier tap before starting this one.
        previewJob?.cancel()
        _previewError.value = null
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
                    _previewRequest.value = PreviewTrack(
                        videoId = result.videoId,
                        title = result.title,
                        artist = result.artist,
                        thumbnailUrl = result.thumbnailUrl,
                        durationSec = result.durationSec,
                        streamUrl = streamUrl,
                    )
                }
                .onFailure { error ->
                    // Cancelled because a newer tap took over: not an
                    // error, and it must not clear the new tap's spinner.
                    if (!isActive) return@onFailure
                    if (_previewLoadingId.value == result.videoId) {
                        _previewLoadingId.value = null
                    }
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
