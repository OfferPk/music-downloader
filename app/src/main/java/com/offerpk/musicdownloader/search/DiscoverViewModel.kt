package com.offerpk.musicdownloader.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.SongRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** One row of suggestions on the Discover tab. */
data class DiscoverSection(
    val title: String,
    val subtitle: String? = null,
    val loading: Boolean,
    val items: List<SearchResult> = emptyList(),
    /** True for "New & trending": it keeps its header (and its own
     *  empty state) even when the filter leaves it with no items,
     *  and its rows show view counts. */
    val isTrending: Boolean = false,
)

/**
 * Recommendations built ONLY from the user's own library + YouTube
 * search. No server, no account, nothing about the music ever leaves
 * the phone — the suggestions are plain YouTube searches for the
 * artists and songs the user already has, plus what is new and
 * trending. With an empty library, only the trending section shows.
 *
 * "New & trending" shows songs people actually like: only videos with
 * more than a million views, real songs (1–10 min) first, sorted by
 * views. The Hindi/Urdu filter (on by default) limits it to Hindi
 * and Urdu songs; turning it off shows trending songs in any language
 * — still over 1M views.
 */
class DiscoverViewModel(
    private val engine: SearchEngine,
    private val repository: SongRepository,
    private val settings: SettingsStore,
) : ViewModel() {
    private val _sections = MutableStateFlow<List<DiscoverSection>>(emptyList())
    val sections: StateFlow<List<DiscoverSection>> = _sections.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _hindiUrduOnly = MutableStateFlow(settings.hindiUrduOnly)
    val hindiUrduOnly: StateFlow<Boolean> = _hindiUrduOnly.asStateFlow()

    private var loaded = false

    /** The in-flight [refresh], so a new one can cancel the old. */
    private var refreshJob: Job? = null

    /** One cached search: when it ran, and the raw results it got. */
    private data class CachedSearch(val fetchedAtMs: Long, val items: List<SearchResult>)

    /**
     * In-memory cache of raw search results, keyed by query + limit,
     * kept for [CACHE_TTL_MS]. A refresh inside that window reuses
     * these instead of re-running every yt-dlp search; the owned-song
     * and trending filters still run on top, so library or filter
     * changes apply immediately even on cached results. Only
     * successful searches are cached — a failed section is retried on
     * the next refresh while the sections that worked stay cached.
     * Guarded by [cacheLock]: sections fill in parallel.
     */
    private val searchCache = mutableMapOf<Pair<String, Int>, CachedSearch>()
    private val cacheLock = Any()

    /**
     * Caps how many yt-dlp searches run at once. A full Discover
     * refresh needs up to 7 (3 artists + 2 liked + 2 trending);
     * running them all together spawns 7 processes on the phone.
     */
    private val searchSemaphore = Semaphore(MAX_CONCURRENT_SEARCHES)

    fun loadIfNeeded() {
        if (!loaded) {
            loaded = true
            refresh()
        }
    }

    /** Save the Hindi/Urdu filter and reload everything with it. */
    fun setHindiUrduOnly(value: Boolean) {
        settings.hindiUrduOnly = value
        _hindiUrduOnly.value = value
        refresh()
    }

    fun refresh() {
        // A new refresh supersedes the old one: cancel it so its
        // results can never land on top of the newer sections.
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _isRefreshing.value = true
            try {
                val songs = repository.getAllSongsOnce()
                // Never suggest a song the user already has — every
                // downloaded song counts, not just the favourites.
                val ownedVideoIds = songs.map { it.videoId }.toSet()
                val topArtists = songs.map { it.uploader }
                    .filter { it.isNotBlank() && it != UNKNOWN_ARTIST }
                    .groupingBy { it }.eachCount()
                    .entries.sortedByDescending { it.value }
                    .take(MAX_ARTIST_SECTIONS)
                    .map { it.key }
                val topFavourites: List<Song> = songs.filter { it.isFavourite }
                    .sortedByDescending { it.dateAdded }
                    .take(MAX_LIKED_SECTIONS)

                val shells = mutableListOf<DiscoverSection>()
                topArtists.forEach { artist ->
                    shells.add(DiscoverSection(title = "More from $artist", loading = true))
                }
                topFavourites.forEach { song ->
                    shells.add(
                        DiscoverSection(
                            title = "Because you liked ${song.title}",
                            subtitle = song.uploader,
                            loading = true,
                        ),
                    )
                }
                shells.add(
                    DiscoverSection(
                        title = "New & trending",
                        loading = true,
                        isTrending = true,
                    ),
                )
                _sections.value = shells

                // Fill every section in parallel; each one lands when ready.
                shells.indices.map { index ->
                    async {
                        val items = if (index == shells.size - 1) {
                            loadTrending(ownedVideoIds)
                        } else {
                            val query = when {
                                index < topArtists.size -> "${topArtists[index]} songs"
                                else -> {
                                    val song = topFavourites[index - topArtists.size]
                                    "${song.title} ${song.uploader}"
                                }
                            }
                            val limit = SECTION_LIMIT
                            searchCached(query, limit)
                                .filter { item -> item.videoId !in ownedVideoIds }
                        }
                        // Superseded by a newer refresh while searching:
                        // drop these results instead of overwriting its
                        // sections.
                        if (!isActive) return@async
                        _sections.value = _sections.value.mapIndexed { i, section ->
                            if (i == index) section.copy(loading = false, items = items) else section
                        }
                    }
                }.awaitAll()
            } catch (e: CancellationException) {
                // Superseded by a newer refresh (or the ViewModel is
                // going away) — not an error.
                throw e
            } finally {
                // Only the current refresh clears the spinner: a
                // cancelled older one must not switch it off while
                // its replacement is still running.
                if (refreshJob === coroutineContext[Job]) {
                    _isRefreshing.value = false
                }
            }
        }
    }

    /**
     * Search through the cache and the concurrency cap. A fresh
     * cached result returns at once without touching the semaphore;
     * otherwise the search waits for a free slot, re-checks the cache
     * (a twin query may have filled it while waiting), and caches
     * only on success — failures stay uncached so the next refresh
     * retries just the sections that failed.
     */
    private suspend fun searchCached(query: String, limit: Int): List<SearchResult> {
        val key = query to limit
        freshCached(key)?.let { return it }
        return searchSemaphore.withPermit {
            freshCached(key)?.let { return@withPermit it }
            val result = engine.search(query, limit)
            result.getOrNull()?.let { items ->
                synchronized(cacheLock) {
                    searchCache[key] = CachedSearch(System.currentTimeMillis(), items)
                }
            }
            result.getOrNull().orEmpty()
        }
    }

    /** Cached items for [key] if still inside the TTL, else null
     *  (dropping the stale entry so it cannot be served later). */
    private fun freshCached(key: Pair<String, Int>): List<SearchResult>? =
        synchronized(cacheLock) {
            val cached = searchCache[key] ?: return null
            if (System.currentTimeMillis() - cached.fetchedAtMs < CACHE_TTL_MS) {
                cached.items
            } else {
                searchCache.remove(key)
                null
            }
        }

    /**
     * Trending candidates: fetch more than we show, then keep only
     * songs over 1M views (see [filterTrendingResults]). Filter ON
     * searches Hindi + Pakistani songs in parallel and merges them;
     * filter OFF searches trending songs in general. The artist/liked
     * sections are never filtered — they come from the user's own
     * library.
     */
    private suspend fun loadTrending(ownedVideoIds: Set<String>): List<SearchResult> {
        val hindiUrduOnly = _hindiUrduOnly.value
        val candidates = if (hindiUrduOnly) {
            coroutineScope {
                val hindi = async {
                    searchCached(TRENDING_HINDI_QUERY, TRENDING_FETCH)
                }
                val pakistani = async {
                    searchCached(TRENDING_PAKISTANI_QUERY, TRENDING_FETCH)
                }
                (hindi.await() + pakistani.await()).distinctBy { it.videoId }
            }
        } else {
            searchCached(TRENDING_QUERY, TRENDING_FETCH)
        }
        // Never suggest a song the user already has.
        val notOwned = candidates.filter { item -> item.videoId !in ownedVideoIds }
        return filterTrendingResults(notOwned, hindiUrduOnly)
    }

    companion object {
        private const val MAX_ARTIST_SECTIONS = 3
        private const val MAX_LIKED_SECTIONS = 2
        private const val SECTION_LIMIT = 6
        internal const val TRENDING_LIMIT = 8
        private const val TRENDING_FETCH = 30
        private const val TRENDING_QUERY = "trending songs"
        private const val TRENDING_HINDI_QUERY = "trending hindi songs"
        private const val TRENDING_PAKISTANI_QUERY = "pakistani songs"
        private const val UNKNOWN_ARTIST = "Unknown artist"
        /** How long a search result is reused before re-searching. */
        private const val CACHE_TTL_MS = 3L * 60 * 60 * 1000
        /** At most this many yt-dlp searches run at the same time. */
        private const val MAX_CONCURRENT_SEARCHES = 3

        /** A song only counts as loved when it passed a million views. */
        internal const val TRENDING_MIN_VIEWS = 1_000_000L
        /** Tier 1 (real songs): 1–10 minutes. Shorter is a clip,
         *  longer is usually a compilation or jukebox. */
        internal const val SONG_MIN_SECONDS = 60L
        internal const val SONG_MAX_SECONDS = 600L
    }
}

/**
 * Pure trending filter: drop unknown/too-few views, put real songs
 * (1–10 min) first sorted by views, then everything else over 1M
 * views (long qawwali / jukebox only fills leftover slots), apply
 * the Hindi/Urdu detector when the filter is on, take 8.
 */
internal fun filterTrendingResults(
    items: List<SearchResult>,
    hindiUrduOnly: Boolean,
): List<SearchResult> {
    val loved = items.filter { (it.viewCount ?: 0L) > DiscoverViewModel.TRENDING_MIN_VIEWS }
    val tier1 = loved.filter { it.durationSec in DiscoverViewModel.SONG_MIN_SECONDS..DiscoverViewModel.SONG_MAX_SECONDS }
        .sortedByDescending { it.viewCount ?: 0L }
    val tier2 = loved.filter { it.durationSec !in DiscoverViewModel.SONG_MIN_SECONDS..DiscoverViewModel.SONG_MAX_SECONDS }
        .sortedByDescending { it.viewCount ?: 0L }
    val ordered = tier1 + tier2
    val languageFiltered = if (hindiUrduOnly) {
        ordered.filter { isHindiUrdu(it.title, it.artist) }
    } else {
        ordered
    }
    return languageFiltered.take(DiscoverViewModel.TRENDING_LIMIT)
}

/** Devanagari U+0900–U+097F, Urdu/Arabic U+0600–U+06FF. */
internal fun isHindiUrdu(title: String, uploader: String): Boolean {
    val text = "$title $uploader"
    if (text.any { it in '\u0900'..'\u097F' || it in '\u0600'..'\u06FF' }) return true
    val lower = text.lowercase()
    return HINDI_URDU_KEYWORDS.any { it in lower }
}

/**
 * Lowercase substring match on title + uploader. "India" is
 * deliberately NOT a keyword — it would pass English songs from
 * Indian channels; "Sony Music India" passes via the title keywords
 * ("Hindi Songs") instead.
 */
private val HINDI_URDU_KEYWORDS = listOf(
    "hindi",
    "urdu",
    "bollywood",
    "pakistani",
    "punjabi",
    "coke studio",
    "lollywood",
    "desi",
    "ghazal",
    "qawwali",
    "naat",
    "sufi",
    "bhojpuri",
    "haryanvi",
)
