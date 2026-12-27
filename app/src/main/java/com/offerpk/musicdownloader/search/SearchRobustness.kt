package com.offerpk.musicdownloader.search

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ContentCategoryClassifier
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.ui.LibrarySearchText

/**
 * Pure search-robustness rules (v2.43): recent searches, result
 * de-duplication, category/downloaded filters, and offline matches
 * from the downloaded library. Kept free of Android/UI types so
 * every rule is unit-testable; the screen and ViewModel only wire
 * these into state and storage.
 */
object RecentSearches {
    const val MAX_RECENT = 10
    private const val MAX_QUERY_CHARS = 120

    /** Trim, collapse runs of whitespace (incl. newlines), cap length. */
    fun normalize(query: String): String =
        query.trim().replace(Regex("\\s+"), " ").take(MAX_QUERY_CHARS).trim()

    /**
     * Most-recent-first list with [query] moved to the front.
     * Case-insensitive duplicates collapse to the newest spelling,
     * blank queries change nothing, and the list is capped.
     */
    fun add(existing: List<String>, query: String): List<String> {
        val clean = normalize(query)
        if (clean.isEmpty()) return sanitize(existing)
        // v4.07: Urdu ي/ی and airaab variants are one chip.
        val key = LibrarySearchText.normalize(clean)
        return (listOf(clean) + sanitize(existing).filterNot {
            LibrarySearchText.normalize(it) == key
        }).take(MAX_RECENT)
    }

    fun remove(existing: List<String>, query: String): List<String> {
        val key = LibrarySearchText.normalize(normalize(query))
        return sanitize(existing).filterNot {
            LibrarySearchText.normalize(it) == key
        }
    }

    /** Clean a stored/decoded list: normalize, drop blanks/dupes, cap. */
    fun sanitize(list: List<String>): List<String> {
        val seen = mutableSetOf<String>()
        return list.map { normalize(it) }
            .filter {
                it.isNotEmpty() &&
                    seen.add(LibrarySearchText.normalize(it))
            }
            .take(MAX_RECENT)
    }

    // One query per line: normalize() removes newlines, so a stored
    // query can never break the encoding.
    fun encode(list: List<String>): String = sanitize(list).joinToString("\n")

    fun decode(stored: String?): List<String> =
        if (stored.isNullOrBlank()) emptyList()
        else sanitize(stored.split("\n"))
}

/** The Search tab's result filters. All-default = show everything. */
data class SearchFilters(
    val category: ContentCategory? = null,
    val downloadedOnly: Boolean = false,
) {
    val isActive: Boolean get() = category != null || downloadedOnly

    companion object {
        val NONE = SearchFilters()
    }
}

object SearchResultsPolicy {

    /**
     * Drop duplicate results. A result is a duplicate when its
     * video id repeats, or when title + artist + duration all match
     * an earlier result (the same upload re-listed under a new id).
     * Blank video ids are unusable (no preview/download target)
     * and are dropped.
     */
    fun dedupe(results: List<SearchResult>): List<SearchResult> {
        val kept = mutableListOf<SearchResult>()
        val indexById = mutableMapOf<String, Int>()
        val indexBySong = mutableMapOf<String, Int>()
        for (result in results) {
            val id = result.videoId.trim()
            if (id.isEmpty()) continue
            // v4.04: Urdu/Arabic variants and digits fold
            // before duplicate comparison.
            val songKey = listOf(
                LibrarySearchText.normalize(result.title),
                LibrarySearchText.normalize(result.artist),
                result.durationSec.toString(),
            ).joinToString("|")
            // Unknown duration (0) is too weak a signal to call
            // two same-titled results duplicates.
            val songIndex = if (result.durationSec > 0) {
                indexBySong[songKey]
            } else {
                null
            }
            val existingIndex = indexById[id] ?: songIndex
            if (existingIndex == null) {
                indexById[id] = kept.size
                if (result.durationSec > 0) {
                    indexBySong[songKey] = kept.size
                }
                kept.add(result)
            } else {
                // The same song listed twice: keep the listing
                // with more views (unknown counts as least), so
                // the top-views copy is the one shown. Ties keep
                // the first occurrence.
                val existing = kept[existingIndex]
                if ((result.viewCount ?: -1L) >
                    (existing.viewCount ?: -1L)
                ) {
                    kept[existingIndex] = result
                    indexById.remove(existing.videoId.trim())
                    indexById[id] = existingIndex
                    if (result.durationSec > 0) {
                        indexBySong[songKey] = existingIndex
                    }
                }
            }
        }
        return kept
    }

    /** Category a result belongs to, for its badge and the filter. */
    fun categoryOf(result: SearchResult): ContentCategory =
        ContentCategoryClassifier.classify(result.title, result.artist)

    /** Every stored section for each videoId (v4.08 exact copy). */
    fun downloadedCategories(
        songs: List<Song>,
    ): Map<String, Set<ContentCategory>> = songs
        .filter { it.videoId.isNotBlank() }
        .groupBy { it.videoId }
        .mapValues { (_, copies) ->
            copies.map {
                ContentCategory.fromName(it.category)
            }.toSet()
        }

    /**
     * Exact section for a downloaded result: the caller's
     * preferred section (filter/Discover section) when that
     * copy exists, else the classified section when that copy
     * exists, else the only stored copy. Never another
     * section's copy by accident.
     */
    enum class DownloadedCopyKind { NOT_DOWNLOADED, EXACT, OTHER_CATEGORY }

    data class DownloadedCopyState(
        val kind: DownloadedCopyKind,
        /** Category to play when EXACT, download into otherwise. */
        val actionCategory: ContentCategory,
        val ownedCategories: Set<ContentCategory>,
    ) {
        val isExactDownloaded: Boolean
            get() = kind == DownloadedCopyKind.EXACT
    }

    /**
     * v4.09: a copy in another section is not this section's
     * downloaded copy. It must not invent a badge, dead-end a
     * tap, or block downloading into the shown section.
     */
    fun downloadedCopyState(
        result: SearchResult,
        downloadedCategoriesByVideoId:
            Map<String, Set<ContentCategory>>,
        preferred: ContentCategory? = null,
    ): DownloadedCopyState {
        val owned = downloadedCategoriesByVideoId[result.videoId]
            .orEmpty()
        val classified = categoryOf(result)
        val action = preferred ?: classified
        return when {
            owned.isEmpty() -> DownloadedCopyState(
                DownloadedCopyKind.NOT_DOWNLOADED, action, owned,
            )
            action in owned -> DownloadedCopyState(
                DownloadedCopyKind.EXACT, action, owned,
            )
            preferred == null && classified in owned ->
                DownloadedCopyState(
                    DownloadedCopyKind.EXACT, classified, owned,
                )
            else -> DownloadedCopyState(
                DownloadedCopyKind.OTHER_CATEGORY, action, owned,
            )
        }
    }

    fun exactCategory(
        result: SearchResult,
        downloadedCategoriesByVideoId:
            Map<String, Set<ContentCategory>>,
        preferred: ContentCategory? = null,
    ): ContentCategory {
        val owned = downloadedCategoriesByVideoId[result.videoId]
            .orEmpty()
        if (preferred != null && preferred in owned) {
            return preferred
        }
        val classified = categoryOf(result)
        if (classified in owned) return classified
        return owned.singleOrNull() ?: classified
    }

    /**
     * Apply [filters] to already de-duplicated [results].
     * [downloadedCategoriesByVideoId] carries the stored category of
     * downloaded songs, which wins over the title classifier: the
     * user may have moved a song to another section by hand.
     */
    fun filter(
        results: List<SearchResult>,
        filters: SearchFilters,
        downloadedCategoriesByVideoId: Map<String, Set<ContentCategory>>,
    ): List<SearchResult> {
        if (!filters.isActive) return results
        return results.filter { result ->
            val owned = downloadedCategoriesByVideoId[result.videoId]
                .orEmpty()
            if (filters.downloadedOnly && owned.isEmpty()) {
                return@filter false
            }
            val wanted = filters.category ?: return@filter true
            if (owned.isNotEmpty()) {
                wanted in owned
            } else {
                categoryOf(result) == wanted
            }
        }
    }

    /**
     * Downloaded songs matching [query], for when there is no
     * connection (or no online result). Urdu-aware matching
     * (v4.04) across title/uploader/album/genre/year, the
     * same folding Library search uses. De-duplicated by
     * video id (one tap plays one stored row), newest first,
     * capped. Blank query matches nothing.
     */
    fun offlineDownloadedMatches(
        songs: List<Song>,
        query: String,
        maxResults: Int = 20,
    ): List<Song> {
        val words = LibrarySearchText.tokens(
            RecentSearches.normalize(query),
        )
        if (words.isEmpty()) return emptyList()
        val seen = mutableSetOf<String>()
        return songs
            .filter { song -> LibrarySearchText.matches(song, words) }
            .sortedByDescending { it.dateAdded }
            .filter {
                it.videoId.isNotBlank() &&
                    seen.add(it.videoId + "|" + it.category)
            }
            .take(maxResults.coerceAtLeast(0))
    }

    /** v4.09: offline matches with honest total for paging. */
    fun offlineDownloadedMatchesPage(
        songs: List<Song>,
        query: String,
        maxResults: Int = 20,
    ): Pair<List<Song>, Int> {
        val all = offlineDownloadedMatches(
            songs, query, Int.MAX_VALUE,
        )
        return all.take(maxResults.coerceAtLeast(0)) to all.size
    }
}
