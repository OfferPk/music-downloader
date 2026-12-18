package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.Song

/** How the song list is ordered. Applied in the UI — the database
 *  keeps returning newest first and never changes for a sort choice. */
internal enum class LibrarySort { NEWEST, TITLE, ARTIST }

/**
 * Pure list work behind the Library screen, kept out of composition
 * so it runs once per real input change (memoised by the caller)
 * instead of on every recomposition, and so it can be unit-tested
 * with a large fake library.
 *
 * Behaviour is unchanged from the in-screen version: the source list
 * (all songs, or favourites only) is scoped to one content category
 * — Songs / Naat / Qawwali never mix — then matched by a
 * case-insensitive title/artist/album/genre substring (album and
 * genre joined the search with the v2.69 metadata editor), then
 * ordered.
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
        val trimmed = query.trim()
        val matched = if (trimmed.isEmpty()) {
            base
        } else {
            base.filter { song ->
                song.title.contains(trimmed, ignoreCase = true) ||
                    song.uploader.contains(trimmed, ignoreCase = true) ||
                    song.album?.contains(trimmed, ignoreCase = true) == true ||
                    song.genre?.contains(trimmed, ignoreCase = true) == true
            }
        }
        return when (sort) {
            LibrarySort.NEWEST -> matched
            LibrarySort.TITLE -> matched.sortedWith(
                compareBy<Song, String>(String.CASE_INSENSITIVE_ORDER) { it.title }
                    .thenByDescending { it.dateAdded },
            )
            LibrarySort.ARTIST -> matched.sortedWith(
                compareBy<Song, String>(String.CASE_INSENSITIVE_ORDER) { it.uploader }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title },
            )
        }
    }

    /** Next paging window size, never past [total]. */
    fun nextVisibleCount(current: Int, total: Int): Int =
        minOf(total, current + PAGE_SIZE)

    /** The slice of [shown] the lazy list should render now. */
    fun visiblePage(shown: List<Song>, visibleCount: Int): List<Song> =
        if (visibleCount >= shown.size) shown else shown.take(visibleCount)
}
