package com.offerpk.musicdownloader.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.data.SongRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** One row of suggestions on the Discover tab. */
data class DiscoverSection(
    val title: String,
    val subtitle: String? = null,
    /** v3.98 localized heading: kind + arg, rendered by UI
     *  from string resources; title stays the stable key. */
    val kind: DiscoverSeedKind? = null,
    val titleArg: String? = null,
    val loading: Boolean,
    val items: List<SearchResult> = emptyList(),
    /** True for "New & trending": it keeps its header (and its own
     *  empty state) even when the filter leaves it with no items,
     *  and its rows show view counts. */
    val isTrending: Boolean = false,
    /** When these results were fetched (epoch ms), for the
     *  freshness indicator; null while loading or after a failure. */
    val fetchedAtMs: Long? = null,
    /** True when [items] came from the in-memory cache rather than
     *  a fresh search — the header says "Saved" instead of hiding it. */
    val fromCache: Boolean = false,
    /** True when the search failed (after retries). A failed empty
     *  section stays visible with its own Retry instead of silently
     *  disappearing or looking like a filter-empty result. */
    val failed: Boolean = false,
    /** The one category this section suggests from (v3.14: live
     *  sections too, not only offline packs). With [offlinePack]
     *  the header names the saved pack; a live section keeps its
     *  own title and downloads into this category. */
    val category: ContentCategory? = null,
    /** True when saved results are a day old or more: the header
     *  carries a plain stale label instead of implying freshness. */
    val stale: Boolean = false,
    /** True when [items] came from the saved offline pack on disk
     *  (v2.78) rather than a search in this session. Always paired
     *  with [fromCache] and the pack's real saved time. */
    val offlinePack: Boolean = false,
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
    /** Saved offline packs (v2.78); null only in tests that do not
     *  exercise the cache. The app always passes the real store. */
    private val offlineCache: DiscoverOfflineCacheStore? = null,
) : ViewModel() {
    private val _sections = MutableStateFlow<List<DiscoverSection>>(emptyList())
    val sections: StateFlow<List<DiscoverSection>> = _sections.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _hindiUrduOnly = MutableStateFlow(settings.hindiUrduOnly)
    val hindiUrduOnly: StateFlow<Boolean> = _hindiUrduOnly.asStateFlow()

    /** Refresh Discover only on Wi-Fi (v2.78 option, default off).
     *  While on, a refresh on mobile data runs no search at all:
     *  the saved offline packs are shown, labelled as saved. */
    private val _wifiOnlyRefresh =
        MutableStateFlow(settings.discoverWifiOnlyRefresh)
    val wifiOnlyRefresh: StateFlow<Boolean> =
        _wifiOnlyRefresh.asStateFlow()

    /** One row per category pack: count, size and freshness. */
    private val _cachePacks =
        MutableStateFlow<List<DiscoverCachePackInfo>>(emptyList())
    val cachePacks: StateFlow<List<DiscoverCachePackInfo>> =
        _cachePacks.asStateFlow()

    /** Why the last refresh did not run (offline / Wi-Fi only), or
     *  null when it ran. The screen explains it in plain words;
     *  saved packs are never passed off as live results. */
    private val _refreshGate =
        MutableStateFlow<DiscoverRefreshGate?>(null)
    val refreshGate: StateFlow<DiscoverRefreshGate?> =
        _refreshGate.asStateFlow()

    /** Last network state the screen reported; a filter change
     *  re-refreshes through the same gate as a manual refresh. */
    private var lastNetwork: DiscoverNetworkState =
        DiscoverNetworkState.MOBILE_OR_OTHER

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

    fun loadIfNeeded(
        network: DiscoverNetworkState =
            DiscoverNetworkState.MOBILE_OR_OTHER,
    ) {
        if (!loaded) {
            loaded = true
            refresh(network)
        }
    }

    /** Save the Wi-Fi-only refresh option. Turning it on never
     *  starts a search by itself; the next refresh obeys it. */
    fun setWifiOnlyRefresh(value: Boolean) {
        if (value == _wifiOnlyRefresh.value) return
        settings.discoverWifiOnlyRefresh = value
        _wifiOnlyRefresh.value = value
    }

    /** Re-read the saved packs' facts (count / size / freshness)
     *  for the offline-pack card. Cheap file stats only. */
    private suspend fun publishCachePackInfos(nowMs: Long) {
        val store = offlineCache ?: return
        _cachePacks.value = withContext(Dispatchers.IO) {
            discoverCachePackInfos(
                packs = store.loadPacks(),
                sizeBytesByCategory = store.packSizes(),
                nowMs = nowMs,
            )
        }
    }

    /**
     * Save the Hindi/Urdu filter and reload everything with it.
     * The value is persisted in settings and read back on start, so
     * the filter survives restarts and refreshes; re-setting the
     * same value is a no-op instead of a pointless full reload.
     */
    fun setHindiUrduOnly(value: Boolean) {
        if (value == _hindiUrduOnly.value) return
        settings.hindiUrduOnly = value
        _hindiUrduOnly.value = value
        refresh(lastNetwork)
    }

    /**
     * Manual refresh (and the first load). The gate runs first:
     * offline, or mobile data with the Wi-Fi-only option on, runs
     * NO search — the saved category packs are shown instead,
     * marked as saved with their real age and stale label. Only a
     * gate-passing refresh touches the network, and its real
     * results are what refills the packs.
     */
    fun refresh(
        network: DiscoverNetworkState =
            DiscoverNetworkState.MOBILE_OR_OTHER,
    ) {
        lastNetwork = network
        // A new refresh supersedes the old one: cancel it so its
        // results can never land on top of the newer sections.
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _isRefreshing.value = true
            try {
                val gate = discoverRefreshGate(
                    wifiOnly = _wifiOnlyRefresh.value,
                    network = network,
                )
                if (gate != DiscoverRefreshGate.ALLOWED) {
                    _refreshGate.value = gate
                    showOfflinePacks()
                    return@launch
                }
                _refreshGate.value = null
                val songs = repository.getAllSongsOnce()
                // Never suggest a song the user already has — every
                // downloaded song counts, not just the favourites.
                val ownedVideoIds = songs.map { it.videoId }.toSet()
                // v3.14: every section belongs to one category.
                // Top artist / newest favourite are picked inside
                // Songs, Naat and Qawwali separately, searched
                // with that category's own word, and trending is
                // one row per category — suggestions never mix
                // the three isolated libraries (see
                // planDiscoverSuggestionSeeds).
                val seeds = planDiscoverSuggestionSeeds(songs)
                val shells = seeds.map { seed ->
                    DiscoverSection(
                        title = seed.kind.name + "-" +
                            seed.category.name + "-" +
                            (seed.titleArg ?: ""),
                        subtitle = seed.subtitle,
                        kind = seed.kind,
                        titleArg = seed.titleArg,
                        loading = true,
                        isTrending =
                            seed.kind == DiscoverSeedKind.TRENDING,
                        category = seed.category,
                    )
                }
                _sections.value = shells

                // Fill every section in parallel; each one lands when ready.
                shells.indices.map { index ->
                    async {
                        val seed = seeds[index]
                        val outcome =
                            if (seed.kind == DiscoverSeedKind.TRENDING) {
                                loadTrending(ownedVideoIds, seed)
                            } else {
                                val raw =
                                    searchCached(seed.query, SECTION_LIMIT)
                                raw.copy(
                                    items = filterDiscoverItemsForCategory(
                                        raw.items.filter { item ->
                                            item.videoId !in ownedVideoIds
                                        }.distinctBy { it.videoId },
                                        seed.category,
                                    ),
                                )
                            }
                        // Superseded by a newer refresh while searching:
                        // drop these results instead of overwriting its
                        // sections.
                        if (!isActive) return@async
                        _sections.value = _sections.value.mapIndexed { i, section ->
                            if (i == index) {
                                section.copy(
                                    loading = false,
                                    items = outcome.items,
                                    fetchedAtMs = outcome.fetchedAtMs,
                                    fromCache = outcome.fromCache,
                                    failed = outcome.failed,
                                )
                            } else {
                                section
                            }
                        }
                    }
                }.awaitAll()
                // The same song can be suggested by two sections
                // (artist + liked, or either + trending): keep only
                // the first offer so Discover never repeats itself.
                if (isActive) {
                    _sections.value = dedupeDiscoverSections(_sections.value)
                    val liveItems = _sections.value.flatMap { it.items }
                    if (liveItems.isNotEmpty()) {
                        saveOfflinePacks(liveItems)
                    } else {
                        // The live refresh produced nothing (every
                        // section failed or filtered empty). Fall
                        // back to the saved packs, labelled as
                        // saved — never an empty screen pretending
                        // there is nothing, and never saved results
                        // dressed up as live ones.
                        showOfflinePacks(onlyIfSaved = true)
                    }
                    publishCachePackInfos(System.currentTimeMillis())
                }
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
     * Refill the offline packs from real live [items]: group by
     * category (Songs / Naat / Qawwali apart), merge over the saved
     * packs so a category this fetch did not fill keeps its old
     * pack and timestamp, and write the result to disk. A failed
     * write leaves the previous packs in place.
     */
    private suspend fun saveOfflinePacks(items: List<SearchResult>) {
        val store = offlineCache ?: return
        val fresh = buildDiscoverCachePacks(
            items = items,
            savedAtMs = System.currentTimeMillis(),
        )
        if (fresh.isEmpty()) return
        withContext(Dispatchers.IO) {
            store.savePacks(
                mergeDiscoverCachePacks(store.loadPacks(), fresh),
            )
        }
    }

    /**
     * Show the saved category packs as Discover sections, owned
     * songs filtered out, each marked cached with its real saved
     * time and stale flag. With [onlyIfSaved], sections stay
     * untouched when nothing is saved (a failed live refresh keeps
     * its own failed/empty states); otherwise an empty save clears
     * the sections so no stale live results linger either.
     */
    private suspend fun showOfflinePacks(onlyIfSaved: Boolean = false) {
        val store = offlineCache
        val packs = if (store == null) {
            emptyList()
        } else {
            withContext(Dispatchers.IO) { store.loadPacks() }
        }
        publishCachePackInfos(System.currentTimeMillis())
        if (packs.isEmpty()) {
            if (!onlyIfSaved) _sections.value = emptyList()
            return
        }
        val ownedVideoIds = repository.getAllSongsOnce()
            .map { it.videoId }
            .toSet()
        val sections = discoverSectionsFromPacks(
            packs = packs,
            ownedVideoIds = ownedVideoIds,
            nowMs = System.currentTimeMillis(),
        )
        if (sections.isNotEmpty() || !onlyIfSaved) {
            _sections.value = sections
        }
    }

    /** One search's result plus the reliability facts the UI shows:
     *  when it was fetched, whether it came from cache, and whether
     *  it failed after retries. */
    private data class SearchOutcome(
        val items: List<SearchResult>,
        val fetchedAtMs: Long?,
        val fromCache: Boolean,
        val failed: Boolean,
    )

    /**
     * Search through the cache and the concurrency cap, retrying
     * transient network failures with backoff (see
     * [discoverBackoffMs] / [isRetryableDiscoverError]). A fresh
     * cached result returns at once without touching the semaphore;
     * otherwise the search waits for a free slot, re-checks the cache
     * (a twin query may have filled it while waiting), and caches
     * only on success — failures stay uncached so the next refresh
     * retries just the sections that failed. The backoff delay runs
     * outside the semaphore so a retrying section never blocks the
     * sections behind it.
     */
    private suspend fun searchCached(query: String, limit: Int): SearchOutcome {
        val key = query to limit
        freshCached(key)?.let { return it }
        var attempt = 0
        while (true) {
            attempt++
            val outcome = searchSemaphore.withPermit {
                freshCached(key)?.let { return@withPermit it }
                val result = engine.search(query, limit)
                val items = result.getOrNull()
                if (items != null) {
                    val now = System.currentTimeMillis()
                    synchronized(cacheLock) {
                        searchCache[key] = CachedSearch(now, items)
                    }
                    SearchOutcome(items, fetchedAtMs = now, fromCache = false, failed = false)
                } else {
                    val error = result.exceptionOrNull()
                    val retryable = attempt < DISCOVER_MAX_ATTEMPTS &&
                        isRetryableDiscoverError(error?.message)
                    // Signal "retry" via failed+null timestamp; the
                    // loop below turns it into a backoff + new try.
                    SearchOutcome(
                        items = emptyList(),
                        fetchedAtMs = null,
                        fromCache = false,
                        failed = !retryable,
                    )
                }
            }
            if (outcome.fetchedAtMs != null || outcome.failed) return outcome
            delay(discoverBackoffMs(attempt))
        }
    }

    /** Cached outcome for [key] if still inside the TTL, else null
     *  (dropping the stale entry so it cannot be served later). */
    private fun freshCached(key: Pair<String, Int>): SearchOutcome? =
        synchronized(cacheLock) {
            val cached = searchCache[key] ?: return null
            if (System.currentTimeMillis() - cached.fetchedAtMs < CACHE_TTL_MS) {
                SearchOutcome(
                    items = cached.items,
                    fetchedAtMs = cached.fetchedAtMs,
                    fromCache = true,
                    failed = false,
                )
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
    private suspend fun loadTrending(
        ownedVideoIds: Set<String>,
        seed: DiscoverSuggestionSeed,
    ): SearchOutcome {
        val hindiUrduOnly = _hindiUrduOnly.value
        // The Hindi/Urdu pair of searches is the Songs row only;
        // Naat and Qawwali trending run their own single query.
        val outcome = if (
            seed.category == ContentCategory.SONGS && hindiUrduOnly
        ) {
            coroutineScope {
                val hindi = async {
                    searchCached(TRENDING_HINDI_QUERY, TRENDING_FETCH)
                }
                val pakistani = async {
                    searchCached(TRENDING_PAKISTANI_QUERY, TRENDING_FETCH)
                }
                val h = hindi.await()
                val p = pakistani.await()
                SearchOutcome(
                    items = (h.items + p.items).distinctBy { it.videoId },
                    // Oldest fetch wins: the freshness label must
                    // never claim the merged list is newer than
                    // its stalest half.
                    fetchedAtMs = listOfNotNull(h.fetchedAtMs, p.fetchedAtMs).minOrNull(),
                    fromCache = h.fromCache && p.fromCache,
                    // One half succeeding still gives real trending
                    // songs; only both failing is a failed section.
                    failed = h.failed && p.failed,
                )
            }
        } else {
            searchCached(
                if (seed.category == ContentCategory.SONGS) {
                    TRENDING_QUERY
                } else {
                    seed.query
                },
                TRENDING_FETCH,
            )
        }
        // Never suggest a song the user already has.
        val notOwned = outcome.items.filter { item -> item.videoId !in ownedVideoIds }
        return outcome.copy(
            items = filterTrendingResults(
                notOwned, hindiUrduOnly, seed.category,
            ),
        )
    }

    companion object {
        private const val SECTION_LIMIT = 6
        internal const val TRENDING_LIMIT = 8
        private const val TRENDING_FETCH = 30
        private const val TRENDING_QUERY = "trending songs"
        private const val TRENDING_HINDI_QUERY = "trending hindi songs"
        private const val TRENDING_PAKISTANI_QUERY = "pakistani songs"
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
    category: ContentCategory = ContentCategory.SONGS,
): List<SearchResult> {
    // Category wall first (v3.14): a naat/qawwali never rides in
    // the Songs trending row, and a plain song never fills the
    // Naat/Qawwali row, whatever the search returned.
    val inCategory = filterDiscoverItemsForCategory(items, category)
    val loved = inCategory.filter { (it.viewCount ?: 0L) > DiscoverViewModel.TRENDING_MIN_VIEWS }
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
