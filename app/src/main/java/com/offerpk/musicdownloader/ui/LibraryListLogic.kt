package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.Song

/** How the song list is ordered. Applied in the UI — the database
 *  keeps returning newest first and never changes for a sort choice. */
enum class LibrarySort {
    NEWEST, TITLE, ARTIST,
    // v4.32 listening sorts.
    MOST_PLAYED, RECENTLY_PLAYED, DURATION,
    // v4.33 additive sorts; unknown values sort last.
    OLDEST, LONGEST,
    ;

    companion object {
        /** Persisted name; unknown falls back to NEWEST. */
        fun parse(stored: String?): LibrarySort =
            entries.firstOrNull { it.name == stored } ?: NEWEST
    }
}

/**
 * Pure list work behind the Library screen, kept out of composition
 * so it runs once per real input change (memoised by the caller)
 * instead of on every recomposition, and so it can be unit-tested
 * with a large fake library.
 *
 * The source list (all songs, or favourites only) is scoped to
 * one content category — Songs / Naat / Qawwali never mix — then
 * matched by [LibrarySearchText]: Urdu-script aware, every query
 * word in title/artist/album/genre/year in any order (v3.17;
 * album and genre joined the search with the v2.69 metadata
 * editor), then ordered.
 */
internal object LibraryListLogic {
    /** Rows handed to the lazy list at a time; grows near the end. */
    const val PAGE_SIZE = 60

    /** Typing pause before a search re-filters a large library. */
    const val SEARCH_DEBOUNCE_MS = 250L

    /** Category name -> track count, in one pass over [songs]. */
    fun countsByCategory(songs: List<Song>): Map<String, Int> {
        val counts = HashMap<String, Int>()
        for (song in songs) {
            counts[song.category] = (counts[song.category] ?: 0) + 1
        }
        return counts
    }

    /** Only [categoryName] tracks from [source], order preserved. */
    fun inCategory(source: List<Song>, categoryName: String): List<Song> =
        source.filter { it.category == categoryName }

    /**
     * The small library number on each row (v3.61, Chief's ask):
     * inside its own category every song carries a unique number
     * 1, 2, 3, … in the order it was downloaded — the first song
     * that arrived is 1 and the newest carries the category total,
     * so the highest number always says how many songs there are.
     * Numbering is per category because Songs / Naat / Qawwali
     * never mix; each section counts its own. It is computed from
     * the full library, never from a search/filter slice, so a
     * song keeps the same number in All, Favourites, Browse and
     * Smart lists and under any sort. A new download joins the
     * end and takes the next number by itself; nothing is stored,
     * so no migration and no stale number can survive a delete —
     * the remaining songs renumber 1..N with no gaps. Equal
     * download times fall back to the row id, which is unique,
     * so two songs can never share a number.
     */
    fun numbersBySongId(songs: List<Song>): Map<Long, Int> {
        val numbers = HashMap<Long, Int>(songs.size)
        val nextByCategory = HashMap<String, Int>()
        val oldestFirst = songs.sortedWith(
            compareBy<Song> { it.dateAdded }.thenBy { it.id },
        )
        for (song in oldestFirst) {
            val next = (nextByCategory[song.category] ?: 0) + 1
            nextByCategory[song.category] = next
            numbers[song.id] = next
        }
        return numbers
    }

    /**
     * Search + order for one already category-scoped [base] list.
     *
     * NEWEST keeps the incoming order: both DAO queries already
     * return `ORDER BY dateAdded DESC` and category/search filtering
     * preserves order, so re-sorting here was an O(n log n) no-op on
     * every keystroke for large libraries.
     */
    fun searchAndSort(
        base: List<Song>,
        query: String,
        sort: LibrarySort,
    ): List<Song> {
        val queryTokens = LibrarySearchText.tokens(query)
        val exact = if (queryTokens.isEmpty()) {
            base
        } else {
            base.filter { song -> LibrarySearchText.matches(song, queryTokens) }
        }
        // v4.33 fuzzy fallback, library/browse search only:
        // exact/alias found nothing, so Roman-Urdu q/k and
        // s/z spellings get one chance. An exact hit never
        // widens, and no other surface (smart playlist,
        // radio, queue, online) sees this fold.
        val matched = if (exact.isEmpty() &&
            queryTokens.isNotEmpty()
        ) {
            base.filter { song ->
                LibrarySearchText.matchesPhonetic(song, queryTokens)
            }
        } else {
            exact
        }
        return when (sort) {
            // v4.21: with a query, exact title first (stable
            // newest order inside each relevance rank).
            LibrarySort.NEWEST -> if (queryTokens.isEmpty()) {
                matched
            } else {
                matched.sortedByDescending {
                    LibrarySearchText.relevance(it, queryTokens)
                }
            }
            // v4.07: Urdu-normalized + natural numeric order
            // (Track 2 before Track 10, ي/ی together).
            LibrarySort.TITLE -> matched.sortedWith(
                compareBy<Song> { naturalSortKey(it.title) }
                    .thenByDescending { it.dateAdded },
            )
            LibrarySort.ARTIST -> matched.sortedWith(
                compareBy<Song> { naturalSortKey(it.uploader) }
                    .thenBy { naturalSortKey(it.title) },
            )
            // v4.32: explicit sort wins over relevance;
            // never-played / unknown values always last.
            LibrarySort.MOST_PLAYED -> matched.sortedWith(
                compareByDescending<Song> { it.playCount }
                    .thenByDescending { it.lastPlayedAt ?: 0L }
                    .thenByDescending { it.dateAdded },
            )
            LibrarySort.RECENTLY_PLAYED -> matched.sortedWith(
                compareByDescending<Song> {
                    it.lastPlayedAt ?: 0L
                }.thenByDescending { it.dateAdded },
            )
            LibrarySort.DURATION -> matched.sortedWith(
                compareBy<Song> {
                    if (it.durationSec > 0L) 0 else 1
                }.thenBy { it.durationSec }
                    .thenBy { naturalSortKey(it.title) },
            )
            // v4.33: oldest download first; a row with no
            // real date (<= 0) is unknown, never "oldest".
            LibrarySort.OLDEST -> matched.sortedWith(
                compareBy<Song> {
                    if (it.dateAdded > 0L) 0 else 1
                }.thenBy { it.dateAdded }
                    .thenBy { it.id },
            )
            // v4.33: longest first; unknown duration last,
            // never treated as the longest or shortest.
            LibrarySort.LONGEST -> matched.sortedWith(
                compareBy<Song> {
                    if (it.durationSec > 0L) 0 else 1
                }.thenByDescending { it.durationSec }
                    .thenBy { naturalSortKey(it.title) }
                    .thenByDescending { it.dateAdded },
            )
        }
    }

    /** Next paging window size, never past [total]. */
    fun nextVisibleCount(current: Int, total: Int): Int =
        minOf(total, current + PAGE_SIZE)

    /** Row-index paging (v4.09): grid rows, not song count. */
    fun shouldLoadMore(
        lastVisibleRow: Int,
        totalRows: Int,
        visibleCount: Int,
        totalCount: Int,
    ): Boolean = visibleCount < totalCount && totalRows > 0 &&
        lastVisibleRow >= totalRows - 8

    /** The slice of [shown] the lazy list should render now. */
    fun visiblePage(shown: List<Song>, visibleCount: Int): List<Song> =
        if (visibleCount >= shown.size) shown else shown.take(visibleCount)
}

/** Normalized key with digit runs zero-padded (v4.07). Pure. */
internal fun naturalSortKey(text: String): String {
    // v4.25: search folding maps bari ye to choti ye,
    // but sort must keep them apart (بڑی before بڑے) —
    // park it on a private-use marker through folding.
    val normalized = LibrarySearchText.normalize(
        text.replace('ے', '\u06EF'),
    )
    val padded = Regex("\\d+").replace(normalized) {
        it.value.padStart(12, '0')
    }
    // v4.23: Urdu haroof-e-tahajji order — codepoint
    // order put پ/ٹ/چ/ڈ/ڑ/گ/ے after ی, breaking the
    // "نام الف تا یے" promise. Rank each Urdu letter.
    return buildString(padded.length * 2) {
        for (ch in padded) {
            val rank = if (ch == '\u06EF') {
                URDU_RANK['ے']
            } else {
                URDU_RANK[ch]
            }
            if (rank != null) {
                append('~')
                append(rank.toString().padStart(2, '0'))
            } else {
                append(ch)
            }
        }
    }
}

private val URDU_RANK: Map<Char, Int> =
    "ابپتٹثجچحخدڈذرڑزژسشصضطظعغفقکگلمنںوہیے"
        .withIndex().associate { it.value to it.index }

enum class LibraryBackAction {
    NONE, CLEAR_SELECTION, CLOSE_BROWSE_GROUP, CLEAR_SEARCH,
}

/** Back only consumes a visible sub-state (v4.09). */
object LibraryBackPolicy {
    fun resolve(
        selectionMode: Boolean,
        selectionVisible: Boolean,
        browseGroupOpen: Boolean,
        browseVisible: Boolean,
        searchQuery: String = "",
        searchVisible: Boolean = true,
    ): LibraryBackAction = when {
        selectionMode && selectionVisible ->
            LibraryBackAction.CLEAR_SELECTION
        browseGroupOpen && browseVisible ->
            LibraryBackAction.CLOSE_BROWSE_GROUP
        // v4.26: Back clears a visible Library search
        // before leaving, like Search/Queue already do.
        searchVisible && searchQuery.isNotBlank() ->
            LibraryBackAction.CLEAR_SEARCH
        else -> LibraryBackAction.NONE
    }
}

/** Add Songs picker display filter/search (v4.09). */
object AddSongsPickerLogic {
    fun filter(
        songs: List<Song>,
        query: String,
        categoryName: String?,
    ): List<Song> {
        val tokens = LibrarySearchText.tokens(query)
        return songs.filter { song ->
            (categoryName == null || song.category == categoryName) &&
                (tokens.isEmpty() ||
                    LibrarySearchText.matches(song, tokens))
        }
    }
}

/** Custom sleep minutes: 1..1440 only (v4.09). */
object SleepTimerPolicy {
    fun validCustomMinutes(text: String): Int? =
        LibrarySearchText.parseLocalizedInt(text.trim())
            ?.takeIf { it in 1..1440 }
}
