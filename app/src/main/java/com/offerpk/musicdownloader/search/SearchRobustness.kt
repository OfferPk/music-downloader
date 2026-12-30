package com.offerpk.musicdownloader.search

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ContentCategoryClassifier
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.ui.LibraryListLogic
import com.offerpk.musicdownloader.ui.LibrarySearchText

/**
 * Pure search-robustness rules (v2.43): recent searches, result
 * de-duplication, category/downloaded filters, and offline matches
 * from the downloaded library. Kept free of Android/UI types so
 * every rule is unit-testable; the screen and ViewModel only wire
 * these into state and storage.
 */
data class RecentSearchEntry(
    val query: String,
    val category: ContentCategory? = null,
)

/**
 * The one query normalization (v4.41): trim, collapse
 * whitespace runs (incl. newlines), cap at
 * [MAX_QUERY_CHARS]. Engine input, the results label,
 * the no-results error, recents and saved searches
 * all carry this exact string, so what was searched
 * is what is shown and remembered — never a raw
 * 500-char paste in one place and a capped chip in
 * another.
 */
object SearchQuery {
    const val MAX_QUERY_CHARS = 120

    fun normalize(query: String): String =
        query.trim()
            .replace(Regex("\\s+"), " ")
            .take(MAX_QUERY_CHARS)
            .trim()

    /** True when [query] has nothing searchable in it. */
    fun isBlank(query: String): Boolean =
        normalize(query).isEmpty()
}

object RecentSearches {
    const val MAX_RECENT = 10

    /** Delegates to [SearchQuery] — one normalization. */
    fun normalize(query: String): String =
        SearchQuery.normalize(query)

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

    /**
     * v4.25: a recent search remembers the section it was
     * run under, so re-running it never re-guesses the
     * category from the query words (a singer named
     * Mustafa is not a Naat filter; a Naat search must
     * not come back unfiltered and mixed). Stored as
     * query + tab + category name; legacy plain lines
     * decode with no category and are never dropped.
     */
    // v4.26: identity is query + category. The same
    // words searched in Songs and Naat are two recents;
    // one must never flip or evict the other.
    private fun entryKey(entry: RecentSearchEntry): String =
        LibrarySearchText.normalize(entry.query) + "|" +
            (entry.category?.name ?: "")

    fun addEntry(
        existing: List<RecentSearchEntry>,
        query: String,
        category: ContentCategory?,
    ): List<RecentSearchEntry> {
        val clean = normalize(query)
        if (clean.isEmpty()) return sanitizeEntries(existing)
        val entry = RecentSearchEntry(clean, category)
        return (listOf(entry) +
            sanitizeEntries(existing).filterNot {
                entryKey(it) == entryKey(entry)
            }).take(MAX_RECENT)
    }

    fun removeEntry(
        existing: List<RecentSearchEntry>,
        query: String,
        category: ContentCategory? = null,
    ): List<RecentSearchEntry> {
        val key = entryKey(
            RecentSearchEntry(normalize(query), category),
        )
        return sanitizeEntries(existing).filterNot {
            entryKey(it) == key
        }
    }

    fun sanitizeEntries(
        list: List<RecentSearchEntry>,
    ): List<RecentSearchEntry> {
        val seen = mutableSetOf<String>()
        return list.map {
            RecentSearchEntry(normalize(it.query), it.category)
        }.filter {
            it.query.isNotEmpty() && seen.add(entryKey(it))
        }.take(MAX_RECENT)
    }

    fun encodeEntries(list: List<RecentSearchEntry>): String =
        sanitizeEntries(list).joinToString("\n") { entry ->
            entry.category?.let { entry.query + "\t" + it.name }
                ?: entry.query
        }

    fun decodeEntries(stored: String?): List<RecentSearchEntry> {
        if (stored.isNullOrBlank()) return emptyList()
        return sanitizeEntries(stored.split("\n").map { line ->
            val tab = line.lastIndexOf('\t')
            val category = if (tab > 0) {
                ContentCategory.entries.firstOrNull {
                    it.name == line.substring(tab + 1).trim()
                }
            } else {
                null
            }
            RecentSearchEntry(
                if (category != null) line.substring(0, tab) else line,
                category,
            )
        })
    }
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
     * Stale-results truth (v4.30): results belong to the
     * query that produced them. Editing the field after
     * a search must label the list as the OLD query's,
     * never silently present it as the new words' answer.
     */
    fun isStaleResults(
        resultsQuery: String,
        typedQuery: String,
    ): Boolean {
        // Same normalization both sides (v4.41): extra
        // spaces or a pasted tail past the cap do not
        // make the shown results "stale".
        val shown = SearchQuery.normalize(resultsQuery)
        if (shown.isEmpty()) return false
        return !shown.equals(
            SearchQuery.normalize(typedQuery),
            ignoreCase = true,
        )
    }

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
            // v4.29: an unknown/corrupt stored category is
            // not Songs. It earns no downloaded badge, no
            // category-filter pass and no exact-copy tap.
            copies.mapNotNull {
                ContentCategory.parseStrict(it.category)
            }.toSet()
        }
        .filterValues { it.isNotEmpty() }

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
     * video id (one tap plays one stored row), capped.
     * Blank query matches nothing. Ranking (v4.53
     * Enh3): a badge-number match first, then
     * [LibrarySearchText.relevance], then newest.
     * [numbersBySongId] is the caller's per-section
     * library numbering over the full library
     * ([LibraryListLogic.numbersBySongId]); empty
     * keeps the old text-only matching.
     */
    fun offlineDownloadedMatches(
        songs: List<Song>,
        query: String,
        maxResults: Int = 20,
        category: ContentCategory? = null,
        numbersBySongId: Map<Long, Int> = emptyMap(),
    ): List<Song> = offlineDownloadedMatches(
        LibrarySearchText.indexSongs(songs),
        query, maxResults, category, numbersBySongId,
    )

    /**
     * Same matches over a pre-folded index (v4.41):
     * the screen builds the index once per library
     * change and re-runs only this filter per
     * debounced query.
     *
     * Badge + relevance ranking (v4.53 Enh3): a
     * single numeric query also matches the row
     * wearing that library badge number — the same
     * union Library search makes — and that row
     * sits on top, above text relevance. The
     * badge is per section, so with no section
     * filter the same number can match once per
     * section; each such row keeps its own stored
     * section label on screen, never a guessed
     * one, and the active filter still scopes
     * every match. Below the badge row(s),
     * [LibrarySearchText.relevance] ranks exact
     * title over prefix over word-prefix over
     * artist, then newest wins. Unknown-category
     * rows are excluded throughout, badge or not.
     */
    internal fun offlineDownloadedMatches(
        index: List<LibrarySearchText.IndexedSong>,
        query: String,
        maxResults: Int = 20,
        category: ContentCategory? = null,
        numbersBySongId: Map<Long, Int> = emptyMap(),
    ): List<Song> {
        val cleanQuery = SearchQuery.normalize(query)
        val words = LibrarySearchText.tokens(cleanQuery)
        if (words.isEmpty()) return emptyList()
        val seen = mutableSetOf<String>()
        val badge = LibraryListLogic.badgeNumberQuery(words)
        fun isBadgeMatch(song: Song): Boolean =
            badge != null && numbersBySongId[song.id] == badge
        return index
            .filter { indexed ->
                val song = indexed.song
                // v4.25: the active section filter applies
                // offline too — a Naat search must not list
                // downloaded Songs/Qawwali mixed in.
                // v4.29: unknown category never lists
                // offline as Songs, filter or no filter.
                ContentCategory.parseStrict(song.category) !=
                    null &&
                (category == null ||
                    song.category == category.name) &&
                    (LibrarySearchText.matches(indexed, words) ||
                        isBadgeMatch(song))
            }
            .sortedWith(
                compareByDescending<LibrarySearchText.IndexedSong> {
                    isBadgeMatch(it.song)
                }.thenByDescending {
                    LibrarySearchText.relevance(it, words)
                }.thenByDescending { it.song.dateAdded }
                    .thenByDescending { it.song.id },
            )
            .map { it.song }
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
        category: ContentCategory? = null,
        numbersBySongId: Map<Long, Int> = emptyMap(),
    ): Pair<List<Song>, Int> =
        offlineDownloadedMatchesPage(
            LibrarySearchText.indexSongs(songs),
            query, maxResults, category, numbersBySongId,
        )

    /** Page over a pre-folded index (v4.41). */
    internal fun offlineDownloadedMatchesPage(
        index: List<LibrarySearchText.IndexedSong>,
        query: String,
        maxResults: Int = 20,
        category: ContentCategory? = null,
        numbersBySongId: Map<Long, Int> = emptyMap(),
    ): Pair<List<Song>, Int> {
        val all = offlineDownloadedMatches(
            index, query, Int.MAX_VALUE, category,
            numbersBySongId,
        )
        return all.take(maxResults.coerceAtLeast(0)) to all.size
    }
}
