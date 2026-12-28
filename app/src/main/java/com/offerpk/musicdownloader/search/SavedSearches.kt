package com.offerpk.musicdownloader.search

import com.offerpk.musicdownloader.data.ContentCategory

/**
 * Saved searches + favourite channels/artists (v2.68), stored only
 * on this phone (SettingsStore/SharedPreferences). There is no
 * backend, no account and no push: a saved search never runs by
 * itself and never notifies — it only re-runs when the user taps it.
 *
 * Pure planning rules, free of Android/UI types, so every rule is
 * unit-testable. The ViewModel only wires these into state/storage
 * and the screens only render them.
 *
 * Category separation is part of a saved search's identity: the
 * same words saved for Songs and for Naat are two different saved
 * searches, re-running one restores its own category filter, and
 * its cached results are filtered to that category — Songs, Naat
 * and Qawwali never mix through a saved search.
 */
enum class SavedSearchKind { SEARCH, ARTIST }

data class SavedSearch(
    val id: String,
    /** Display name; defaults to the query, renameable. */
    val name: String,
    /** Words re-run on tap (for ARTIST: the channel/artist name). */
    val query: String,
    /** Category filter restored on re-run; null = all categories. */
    val category: ContentCategory?,
    val kind: SavedSearchKind,
    val createdAtMs: Long,
    /** Last time the user re-ran it; null = never re-run. */
    val lastRunAtMs: Long? = null,
    /** When [cachedResults] were fetched; null = no cache. */
    val cachedAtMs: Long? = null,
    /** Most recent results (capped), for the offline state. */
    val cachedResults: List<SearchResult> = emptyList(),
)

/** What one tap on a saved search must do. */
data class SavedSearchRerunPlan(
    val savedId: String,
    val query: String,
    val filters: SearchFilters,
)

/** How old a saved-results cache is, for its timestamp label. */
enum class SavedCacheFreshness { NONE, JUST_NOW, MINUTES, HOURS, DAYS }

data class SavedCacheAge(
    val freshness: SavedCacheFreshness,
    /** Whole minutes/hours/days old (0 for NONE/JUST_NOW). */
    val amount: Long,
)

object SavedSearchPlanner {
    const val MAX_SAVED = 30
    const val MAX_CACHED_RESULTS = 10
    private const val MAX_NAME_CHARS = 60

    fun normalizeName(name: String): String =
        RecentSearches.normalize(name).take(MAX_NAME_CHARS).trim()

    private fun identity(
        query: String,
        category: ContentCategory?,
        kind: SavedSearchKind,
    ): String = "${kind.name}|${category?.name ?: ""}|" +
        // v4.31: same Urdu fold as recents — ي/ی and
        // airaab variants are one saved search.
        com.offerpk.musicdownloader.ui.LibrarySearchText
            .normalize(RecentSearches.normalize(query))

    private fun identity(saved: SavedSearch): String =
        identity(saved.query, saved.category, saved.kind)

    /**
     * Results that may be cached for [category]: de-duplicated,
     * narrowed to the category (stored category of a downloaded
     * song wins, via [SearchResultsPolicy.filter]), capped.
     */
    fun cacheableResults(
        results: List<SearchResult>,
        category: ContentCategory?,
        downloadedCategoriesByVideoId: Map<String, Set<ContentCategory>> =
            emptyMap(),
    ): List<SearchResult> = SearchResultsPolicy.filter(
        SearchResultsPolicy.dedupe(results),
        SearchFilters(category = category),
        downloadedCategoriesByVideoId,
    ).take(MAX_CACHED_RESULTS)

    /**
     * Save [query] under [category]. Saving the same words for the
     * same category/kind again updates that entry in place (same
     * id and cache, moved to the front, renamed when [name] is
     * given) instead of creating a duplicate. Blank query/name
     * fall back safely; a blank query saves nothing. [results],
     * when the user saves from a results list, seed the offline
     * cache with its timestamp.
     */
    fun save(
        existing: List<SavedSearch>,
        query: String,
        category: ContentCategory?,
        kind: SavedSearchKind = SavedSearchKind.SEARCH,
        name: String? = null,
        nowMs: Long,
        results: List<SearchResult> = emptyList(),
        downloadedCategoriesByVideoId: Map<String, Set<ContentCategory>> =
            emptyMap(),
    ): List<SavedSearch> {
        val cleanQuery = RecentSearches.normalize(query)
        if (cleanQuery.isEmpty()) return sanitize(existing)
        val cleanName = normalizeName(name ?: "").ifEmpty {
            normalizeName(cleanQuery)
        }
        val current = sanitize(existing)
        val match = current.firstOrNull {
            identity(it) == identity(cleanQuery, category, kind)
        }
        val seeded = cacheableResults(
            results, category, downloadedCategoriesByVideoId,
        )
        val entry = if (match != null) {
            match.copy(
                name = cleanName,
                query = cleanQuery,
                cachedAtMs = if (seeded.isNotEmpty()) {
                    nowMs
                } else {
                    match.cachedAtMs
                },
                cachedResults = seeded.ifEmpty { match.cachedResults },
            )
        } else {
            SavedSearch(
                id = newId(cleanQuery, category, kind, nowMs),
                name = cleanName,
                query = cleanQuery,
                category = category,
                kind = kind,
                createdAtMs = nowMs,
                cachedAtMs = if (seeded.isNotEmpty()) nowMs else null,
                cachedResults = seeded,
            )
        }
        return sanitize(
            listOf(entry) + current.filterNot { it.id == entry.id },
        )
    }

    /** Favourite a channel/artist (its name becomes the query). */
    fun saveFavouriteArtist(
        existing: List<SavedSearch>,
        artist: String,
        category: ContentCategory?,
        nowMs: Long,
    ): List<SavedSearch> = save(
        existing = existing,
        query = artist,
        category = category,
        kind = SavedSearchKind.ARTIST,
        name = artist,
        nowMs = nowMs,
    )

    fun isFavouriteArtist(
        existing: List<SavedSearch>,
        artist: String,
        category: ContentCategory?,
    ): Boolean {
        val wanted = identity(artist, category, SavedSearchKind.ARTIST)
        return sanitize(existing).any { identity(it) == wanted }
    }

    /** Rename one saved search; blank names change nothing. */
    fun rename(
        existing: List<SavedSearch>,
        id: String,
        newName: String,
    ): List<SavedSearch> {
        val clean = normalizeName(newName)
        if (clean.isEmpty()) return sanitize(existing)
        return sanitize(existing).map {
            if (it.id == id) it.copy(name = clean) else it
        }
    }

    /**
     * Delete one saved search — and only that saved search. This
     * never touches downloaded songs, files or the library; the
     * planner has no access to them at all.
     */
    fun delete(
        existing: List<SavedSearch>,
        id: String,
    ): List<SavedSearch> =
        sanitize(existing).filterNot { it.id == id }

    /** One-tap re-run: same words, same category filter restored. */
    fun rerunPlan(saved: SavedSearch): SavedSearchRerunPlan =
        SavedSearchRerunPlan(
            savedId = saved.id,
            query = saved.query,
            filters = SearchFilters(category = saved.category),
        )

    /**
     * Record a finished re-run: stamp it and replace the offline
     * cache with the fresh (category-filtered) results. A run
     * that returns nothing for the category clears the old cache
     * rather than leaving stale results dressed as recent.
     */
    fun recordRun(
        existing: List<SavedSearch>,
        id: String,
        nowMs: Long,
        results: List<SearchResult>,
        downloadedCategoriesByVideoId: Map<String, Set<ContentCategory>> =
            emptyMap(),
    ): List<SavedSearch> = sanitize(existing).map { saved ->
        if (saved.id != id) {
            saved
        } else {
            val fresh = cacheableResults(
                results, saved.category, downloadedCategoriesByVideoId,
            )
            saved.copy(
                lastRunAtMs = nowMs,
                cachedAtMs = if (fresh.isNotEmpty()) nowMs else null,
                cachedResults = fresh,
            )
        }
    }

    /**
     * The saved entry whose cache may be shown when [query] fails
     * (offline): exact words, and either the same category or an
     * all-categories entry (whose cache the caller still filters
     * to [category]). Another category's cache is never borrowed,
     * so Naat results cannot appear under a Songs search.
     */
    fun cachedFor(
        existing: List<SavedSearch>,
        query: String,
        category: ContentCategory?,
    ): SavedSearch? {
        val clean = com.offerpk.musicdownloader.ui
            .LibrarySearchText.normalize(
                RecentSearches.normalize(query),
            )
        if (clean.isEmpty()) return null
        val candidates = sanitize(existing).filter {
            com.offerpk.musicdownloader.ui
                .LibrarySearchText.normalize(it.query) ==
                clean &&
                it.cachedResults.isNotEmpty() &&
                (category == null || it.category == category ||
                    it.category == null)
        }
        return candidates.firstOrNull { it.category == category }
            ?: candidates.firstOrNull()
    }

    /** Cache rows to show offline, narrowed to [category]. */
    fun offlineResults(
        saved: SavedSearch,
        category: ContentCategory?,
        downloadedCategoriesByVideoId: Map<String, Set<ContentCategory>> =
            emptyMap(),
    ): List<SearchResult> = cacheableResults(
        saved.cachedResults,
        category ?: saved.category,
        downloadedCategoriesByVideoId,
    )

    fun cacheAge(saved: SavedSearch, nowMs: Long): SavedCacheAge {
        val cachedAt = saved.cachedAtMs
        if (cachedAt == null || saved.cachedResults.isEmpty()) {
            return SavedCacheAge(SavedCacheFreshness.NONE, 0L)
        }
        val ageMs = (nowMs - cachedAt).coerceAtLeast(0L)
        val minutes = ageMs / 60_000L
        return when {
            minutes < 1L ->
                SavedCacheAge(SavedCacheFreshness.JUST_NOW, 0L)
            minutes < 60L ->
                SavedCacheAge(SavedCacheFreshness.MINUTES, minutes)
            minutes < 60L * 24L ->
                SavedCacheAge(SavedCacheFreshness.HOURS, minutes / 60L)
            else ->
                SavedCacheAge(SavedCacheFreshness.DAYS, minutes / (60L * 24L))
        }
    }

    /** Clean a stored/decoded list: normalize, de-dupe, cap. */
    fun sanitize(list: List<SavedSearch>): List<SavedSearch> {
        val seenIds = mutableSetOf<String>()
        val seenIdentities = mutableSetOf<String>()
        return list.mapNotNull { saved ->
            val query = RecentSearches.normalize(saved.query)
            val name = normalizeName(saved.name)
                .ifEmpty { normalizeName(query) }
            if (saved.id.isBlank() || query.isEmpty() ||
                saved.createdAtMs < 0L
            ) {
                null
            } else {
                val cache = cacheableResults(
                    saved.cachedResults, saved.category,
                )
                saved.copy(
                    name = name,
                    query = query,
                    lastRunAtMs = saved.lastRunAtMs
                        ?.takeIf { it >= 0L },
                    cachedAtMs = if (cache.isEmpty()) {
                        null
                    } else {
                        saved.cachedAtMs?.takeIf { it >= 0L }
                    },
                    cachedResults = cache,
                ).takeIf {
                    seenIds.add(it.id) &&
                        seenIdentities.add(identity(it))
                }
            }
        }.take(MAX_SAVED)
    }

    private fun newId(
        query: String,
        category: ContentCategory?,
        kind: SavedSearchKind,
        nowMs: Long,
    ): String {
        // Deterministic per identity + save time; sanitize() drops
        // an id collision rather than merging two entries.
        val base = identity(query, category, kind).hashCode()
            .toUInt().toString(16)
        return "saved-$nowMs-$base"
    }

    // ---- Storage encoding (one saved search per line) ----
    // Tab-separated escaped fields; cached results ride in the
    // last field with unit/record separators inside the escaping,
    // so titles containing tabs or newlines can never break a row.
    // A corrupt line is skipped, never guessed at: an unknown
    // category drops the entry instead of broadening it to "all".

    fun encode(list: List<SavedSearch>): String =
        sanitize(list).joinToString("\n") { saved ->
            listOf(
                saved.id,
                saved.name,
                saved.query,
                saved.category?.name ?: "",
                saved.kind.name,
                saved.createdAtMs.toString(),
                (saved.lastRunAtMs ?: 0L).toString(),
                (saved.cachedAtMs ?: 0L).toString(),
                encodeResults(saved.cachedResults),
            ).joinToString("\t") { escape(it) }
        }

    fun decode(stored: String?): List<SavedSearch> {
        if (stored.isNullOrBlank()) return emptyList()
        return sanitize(stored.split("\n").mapNotNull { line ->
            val fields = line.split("\t").map { unescape(it) }
            if (fields.size != 9) return@mapNotNull null
            val category = if (fields[3].isEmpty()) {
                null
            } else {
                ContentCategory.entries
                    .firstOrNull { it.name == fields[3] }
                    ?: return@mapNotNull null
            }
            val kind = SavedSearchKind.entries
                .firstOrNull { it.name == fields[4] }
                ?: return@mapNotNull null
            val created = fields[5].toLongOrNull()
                ?: return@mapNotNull null
            SavedSearch(
                id = fields[0],
                name = fields[1],
                query = fields[2],
                category = category,
                kind = kind,
                createdAtMs = created,
                lastRunAtMs = fields[6].toLongOrNull()
                    ?.takeIf { it > 0L },
                cachedAtMs = fields[7].toLongOrNull()
                    ?.takeIf { it > 0L },
                cachedResults = decodeResults(fields[8]),
            )
        })
    }

    private fun encodeResults(results: List<SearchResult>): String =
        results.joinToString(RECORD_SEP) { result ->
            listOf(
                result.videoId,
                result.title,
                result.artist,
                result.durationSec.toString(),
                result.thumbnailUrl ?: "",
                (result.viewCount ?: -1L).toString(),
                (result.likeCount ?: -1L).toString(),
                (result.uploadDateMs ?: -1L).toString(),
                result.originalIndex.toString(),
            ).joinToString(UNIT_SEP)
        }

    private fun decodeResults(raw: String): List<SearchResult> {
        if (raw.isEmpty()) return emptyList()
        return raw.split(RECORD_SEP).mapNotNull { record ->
            val f = record.split(UNIT_SEP)
            // 6 = pre-v2.90, 8 = pre-v4.32, 9 = current
            // (original order). All read back honestly.
            if ((f.size != 6 && f.size != 8 && f.size != 9) ||
                f[0].isBlank()
            ) {
                null
            } else {
                SearchResult(
                    videoId = f[0],
                    title = f[1],
                    artist = f[2],
                    durationSec = f[3].toLongOrNull() ?: 0L,
                    thumbnailUrl = f[4].ifEmpty { null },
                    viewCount = f[5].toLongOrNull()
                        ?.takeIf { it >= 0L },
                    likeCount = f.getOrNull(6)?.toLongOrNull()
                        ?.takeIf { it >= 0L },
                    uploadDateMs = f.getOrNull(7)?.toLongOrNull()
                        ?.takeIf { it > 0L },
                    originalIndex = f.getOrNull(8)
                        ?.toIntOrNull()
                        ?.takeIf { it >= 0 } ?: -1,
                )
            }
        }
    }

    private const val UNIT_SEP = "\u001F"
    private const val RECORD_SEP = "\u001E"

    private fun escape(value: String): String = value
        .replace("%", "%25")
        .replace("\t", "%09")
        .replace("\n", "%0A")
        .replace("\r", "%0D")
        .replace(UNIT_SEP, "%1F")
        .replace(RECORD_SEP, "%1E")

    private fun unescape(value: String): String = value
        .replace("%1E", RECORD_SEP)
        .replace("%1F", UNIT_SEP)
        .replace("%0D", "\r")
        .replace("%0A", "\n")
        .replace("%09", "\t")
        .replace("%25", "%")
}
