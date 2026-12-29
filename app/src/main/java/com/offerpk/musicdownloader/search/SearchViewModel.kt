package com.offerpk.musicdownloader.search

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.ContentCategory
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
    data class Results(
        val results: List<SearchResult>,
        /** v4.05: query these results actually belong to. */
        val query: String = "",
        /**
         * v4.44: which search run these results belong
         * to. A stats merge keeps the generation (same
         * list, frozen order); every new search — even
         * the same query again — gets a fresh one, so
         * the screen re-sorts exactly then and on a
         * sort-chip tap, never under the user's thumb.
         */
        val generation: Long = 0L,
    ) : SearchUiState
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
    private val context: Context,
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

    /** Search-run counter for the frozen-order key. */
    private var searchGeneration = 0L

    /**
     * Recent Search-tab queries, most recent first, persisted
     * on-device in settings. Tapping one re-runs it; the list can
     * be cleared from the Search tab.
     */
    private val _recentSearches = MutableStateFlow(
        RecentSearches.decodeEntries(settings?.recentSearches),
    )
    val recentSearches: StateFlow<List<RecentSearchEntry>> =
        _recentSearches.asStateFlow()

    fun clearRecentSearches() {
        _recentSearches.value = emptyList()
        settings?.recentSearches = ""
    }

    fun removeRecentSearch(
        query: String,
        category: ContentCategory? = null,
    ) {
        _recentSearches.value = RecentSearches.removeEntry(
            _recentSearches.value, query, category,
        )
        settings?.recentSearches =
            RecentSearches.encodeEntries(_recentSearches.value)
    }

    /**
     * Saved searches + favourite channels/artists (v2.68), most
     * recently saved first, persisted on-device in settings.
     * Local only: nothing runs or notifies by itself — one tap
     * re-runs, rename/delete touch only the saved entry.
     */
    private val _savedSearches = MutableStateFlow(
        SavedSearchPlanner.decode(settings?.savedSearches),
    )
    val savedSearches: StateFlow<List<SavedSearch>> =
        _savedSearches.asStateFlow()

    /** Saved entry the in-flight search belongs to, if any. */
    private var pendingSavedId: String? = null

    private fun persistSavedSearches() {
        settings?.savedSearches =
            SavedSearchPlanner.encode(_savedSearches.value)
    }

    fun saveSearch(
        query: String,
        category: ContentCategory?,
        name: String? = null,
    ) {
        // One normalization (v4.41) for the saved
        // query and its cache-seeding comparison.
        val query = SearchQuery.normalize(query)
        // Saving from a results list seeds the offline cache with
        // those results and their timestamp.
        val current = SearchSavePolicy.resultsForSave(
            _state.value, query,
        )
        _savedSearches.value = SavedSearchPlanner.save(
            existing = _savedSearches.value,
            query = query,
            category = category,
            name = name,
            nowMs = System.currentTimeMillis(),
            results = current,
        )
        persistSavedSearches()
    }

    fun saveFavouriteArtist(artist: String, category: ContentCategory?) {
        _savedSearches.value = SavedSearchPlanner.saveFavouriteArtist(
            existing = _savedSearches.value,
            artist = artist,
            category = category,
            nowMs = System.currentTimeMillis(),
        )
        persistSavedSearches()
    }

    fun renameSavedSearch(id: String, newName: String) {
        _savedSearches.value =
            SavedSearchPlanner.rename(_savedSearches.value, id, newName)
        persistSavedSearches()
    }

    /** Deletes only the saved entry — never songs or files. */
    fun deleteSavedSearch(id: String) {
        _savedSearches.value =
            SavedSearchPlanner.delete(_savedSearches.value, id)
        if (pendingSavedId == id) pendingSavedId = null
        persistSavedSearches()
    }

    private fun recordRecentSearch(
        query: String,
        category: ContentCategory?,
    ) {
        _recentSearches.value = RecentSearches.addEntry(
            _recentSearches.value, query, category,
        )
        settings?.recentSearches =
            RecentSearches.encodeEntries(_recentSearches.value)
    }

    /**
     * The stream resolve for the latest preview tap. A new tap cancels
     * the previous one, so a slow resolve for an earlier song can never
     * finish after a newer tap and play the wrong song.
     */
    private var previewJob: Job? = null

    /**
     * Run a search, or refuse re-entry (v4.41): while
     * one search is loading, keyboard Search, a second
     * button tap, a recent/saved chip — none may start
     * another, cancel the running one, or record a
     * second recent. Returns true when accepted. The
     * query is normalized once here ([SearchQuery])
     * and that exact string reaches the engine, the
     * results label, the error and the recents.
     */
    fun search(
        query: String,
        savedId: String? = null,
        category: ContentCategory? = null,
    ): Boolean {
        if (_state.value is SearchUiState.Loading) return false
        val query = SearchQuery.normalize(query)
        if (query.isEmpty()) return false
        // Remember the query even if this attempt then fails
        // (offline, engine still starting): it is still what the
        // user searched for, and one tap retries it. v4.25:
        // the section it ran under is remembered with it.
        recordRecentSearch(query, category)
        pendingSavedId = savedId
        if (!downloadEngine.engineReady.value) {
            _state.value = SearchUiState.Error(
                downloadEngine.engineNotReadyMessage(),
            )
            return true
        }
        searchJob?.cancel()
        _state.value = SearchUiState.Loading
        searchJob = viewModelScope.launch {
            engine.search(query, MAX_RESULTS)
                .onSuccess { rawResults ->
                    // The same song can come back twice (repeated
                    // id, or re-listed under a new id); show it
                    // once, most-viewed first (unknown views last).
                    // v4.32: stamp YouTube's own order
                    // before the views sort loses it.
                    val deduped = SearchResultsPolicy
                        .dedupe(rawResults)
                        .mapIndexed { index, result ->
                            result.copy(originalIndex = index)
                        }
                    val results = SearchResultStats
                        .sortedByViews(deduped)
                    // A saved-search re-run refreshes its offline
                    // cache + timestamp with these fresh results.
                    val savedId = pendingSavedId
                    savedId?.let { id ->
                        _savedSearches.value =
                            SavedSearchPlanner.recordRun(
                                _savedSearches.value, id,
                                System.currentTimeMillis(), results,
                            )
                        persistSavedSearches()
                    }
                    pendingSavedId = null
                    _state.value = if (results.isEmpty()) {
                        SearchUiState.Error(
                            context.getString(
                                R.string.err_search_no_results, query,
                            ),
                        )
                    } else {
                        SearchUiState.Results(results, query)
                            .copy(
                                generation = ++searchGeneration,
                            )
                    }
                    if (results.isNotEmpty()) {
                        enrichStats(results, savedId)
                    }
                }
                .onFailure { error ->
                    // Keep the old cache untouched: the screen
                    // shows it, clearly labelled with its
                    // timestamp, instead of pretending it is fresh.
                    pendingSavedId = null
                    _state.value = SearchUiState.Error(engine.friendlyError(error))
                }
        }
        return true
    }

    /**
     * Fetch likes + upload date (and fresher views) for the
     * results already on screen, batch by batch. Runs inside
     * the search job, so a new search or clearing cancels it;
     * each batch merges in place (v4.44) — the first-paint
     * order is frozen and no row moves while numbers fill
     * in. A failed batch changes nothing — unknown stays
     * unknown.
     */
    private suspend fun enrichStats(
        initial: List<SearchResult>,
        savedId: String?,
    ) {
        var current = initial
        engine.fetchStats(initial.map { it.videoId }) { stats ->
            current = SearchResultStats.merge(current, stats)
            val shown = _state.value as? SearchUiState.Results
            if (shown != null) {
                // Same generation: same list, frozen order.
                _state.value = shown.copy(results = current)
            }
        }
        // Keep a saved search's offline cache as fresh as the
        // screen: same enriched results, in shown order.
        if (savedId != null && current != initial) {
            _savedSearches.value = SavedSearchPlanner.recordRun(
                _savedSearches.value, savedId,
                System.currentTimeMillis(), current,
            )
            persistSavedSearches()
        }
    }

    fun clearSearch() {
        pendingSavedId = null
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
        return context.getString(
            when {
                SearchEngine.NO_AUDIO_STREAM in raw ->
                    R.string.err_no_audio_stream_song
                "403" in raw || "410" in raw -> R.string.err_preview_expired
                "timed out" in raw || "timeout" in raw ->
                    R.string.err_timed_out_tap_play
                "unknownhost" in raw || "unable to resolve host" in raw ||
                    "network is unreachable" in raw ->
                    R.string.err_no_internet_tap_play
                "429" in raw -> R.string.err_yt_rate_limit_preview
                "sign in" in raw && "bot" in raw -> R.string.err_yt_bot_preview
                else -> R.string.err_preview_failed
            },
        )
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
            ).resolve(context)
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


object SearchSavePolicy {
    /**
     * v4.05: edited query + Save must not seed the new
     * saved search with the old query's results.
     */
    fun resultsForSave(
        state: SearchUiState,
        query: String,
    ): List<SearchResult> {
        val results = state as? SearchUiState.Results
            ?: return emptyList()
        return if (SearchQuery.normalize(results.query)
                .equals(
                    SearchQuery.normalize(query),
                    ignoreCase = true,
                )
        ) {
            results.results
        } else {
            emptyList()
        }
    }
}
