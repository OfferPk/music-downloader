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
    // v4.35 metadata sorts; unknown album/year last.
    ALBUM, YEAR, FAVOURITES_FIRST,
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
    /**
     * The badge number a query asks for (v4.35), or null.
     * Only a single numeric token counts — "5" (or ۵, folded
     * by normalization) finds the song wearing badge 5,
     * while "dil 5" stays a text search and never pulls a
     * badge in. Leading zeros read as the number itself.
     */
    fun badgeNumberQuery(queryTokens: List<String>): Int? {
        val token = queryTokens.singleOrNull() ?: return null
        if (token.isEmpty() || !token.all { it.isDigit() }) {
            return null
        }
        return token.toIntOrNull()
    }

    /**
     * Query filter preserving the incoming order (v4.35):
     * text match union badge-number match, over an already
     * category-scoped [base] — the badge is per category,
     * so the same number in another section can never leak
     * in. Smart collections use this so their own order
     * (most played, recently added, …) stays exactly as
     * the collection built it; [searchAndSort] layers its
     * ordering on top. A blank query keeps [base] as-is.
     */
    fun filterByQuery(
        base: List<Song>,
        query: String,
        numbersById: Map<Long, Int> = emptyMap(),
    ): List<Song> {
        val queryTokens = LibrarySearchText.tokens(query)
        if (queryTokens.isEmpty()) return base
        val badge = badgeNumberQuery(queryTokens)
        return base.filter { song ->
            LibrarySearchText.matches(song, queryTokens) ||
                (badge != null && numbersById[song.id] == badge)
        }
    }

    /**
     * Name filter for non-song lists (v4.35, Libraries tab):
     * the same Urdu-aware [LibrarySearchText.matchesText]
     * the song search uses, order preserved, blank query
     * keeps everything.
     */
    fun <T> filterByName(
        items: List<T>,
        query: String,
        name: (T) -> String,
    ): List<T> = if (query.isBlank()) {
        items
    } else {
        items.filter { LibrarySearchText.matchesText(name(it), query) }
    }

    fun searchAndSort(
        base: List<Song>,
        query: String,
        sort: LibrarySort,
        numbersById: Map<Long, Int> = emptyMap(),
    ): List<Song> {
        val queryTokens = LibrarySearchText.tokens(query)
        // v4.35: a single numeric token also matches the
        // badge number, unioned with the text matches over
        // this category-scoped base only.
        val badge = badgeNumberQuery(queryTokens)
        val exact = if (queryTokens.isEmpty()) {
            base
        } else {
            base.filter { song ->
                LibrarySearchText.matches(song, queryTokens) ||
                    (badge != null &&
                        numbersById[song.id] == badge)
            }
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
                // v4.35: the badge-number song the user
                // typed sits above text relevance; every
                // explicit sort below keeps its own order
                // and merely includes the badge song.
                matched.sortedWith(
                    compareByDescending<Song> {
                        badge != null &&
                            numbersById[it.id] == badge
                    }.thenByDescending {
                        LibrarySearchText.relevance(it, queryTokens)
                    },
                )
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
            // v4.35: album A–Z (Urdu/natural order like
            // title); a missing or punctuation-only album
            // is unknown and always last, never first.
            LibrarySort.ALBUM -> matched.sortedWith(
                compareBy<Song> {
                    if (LibrarySearchText.normalize(
                            it.album.orEmpty(),
                        ).isEmpty()
                    ) {
                        1
                    } else {
                        0
                    }
                }.thenBy { naturalSortKey(it.album.orEmpty()) }
                    .thenBy { naturalSortKey(it.title) }
                    .thenByDescending { it.dateAdded },
            )
            // v4.35: newest year first, like Year browse;
            // unset/invalid year is unknown, always last.
            LibrarySort.YEAR -> matched.sortedWith(
                compareBy<Song> {
                    if ((it.releaseYear ?: 0) > 0) 0 else 1
                }.thenByDescending { it.releaseYear ?: 0 }
                    .thenBy { naturalSortKey(it.title) }
                    .thenByDescending { it.dateAdded },
            )
            // v4.35: favourites first, newest inside each
            // half — the incoming order's promise kept.
            LibrarySort.FAVOURITES_FIRST -> matched.sortedWith(
                compareByDescending<Song> { it.isFavourite }
                    .thenByDescending { it.dateAdded }
                    .thenByDescending { it.id },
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
    /**
     * Cross-section hint counts (v4.51 Enh5); see
     * [LibraryCrossHints]. [source] is the list the
     * shown section was scoped from (all songs, or
     * favourites under that filter); [allSongs] is
     * the full library for the favourites-All count.
     */
    fun crossSectionHints(
        source: List<Song>,
        allSongs: List<Song>,
        current: com.offerpk.musicdownloader.data
            .ContentCategory,
        query: String,
        numbersById: Map<Long, Int> = emptyMap(),
        favouritesOnly: Boolean = false,
    ): LibraryCrossHints {
        if (query.isBlank()) {
            return LibraryCrossHints(emptyList(), 0, 0)
        }
        fun countIn(list: List<Song>): Int = searchAndSort(
            list, query, LibrarySort.NEWEST, numbersById,
        ).size
        val other = com.offerpk.musicdownloader.data
            .ContentCategory.entries
            .filter { it != current }
            .map { section ->
                CrossSectionHint(
                    section,
                    countIn(inCategory(source, section.name)),
                )
            }
            .filter { it.count > 0 }
        val unknown = countIn(
            source.filter { song ->
                com.offerpk.musicdownloader.data
                    .ContentCategory
                    .parseStrict(song.category) == null
            },
        )
        val sameAll = if (favouritesOnly) {
            countIn(inCategory(allSongs, current.name))
        } else {
            0
        }
        return LibraryCrossHints(other, unknown, sameAll)
    }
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
    // v4.35: each tab owns its search, so Back clears the
    // visible tab's query and no other tab's.
    CLEAR_SMART_SEARCH, CLEAR_LIBRARIES_SEARCH,
}

/** Which tab's search box is on screen (v4.35). */
enum class LibrarySearchTab { SONGS, SMART, LIBRARIES, NONE }

/** Back only consumes a visible sub-state (v4.09). */
object LibraryBackPolicy {
    fun resolve(
        selectionMode: Boolean,
        selectionVisible: Boolean,
        browseGroupOpen: Boolean,
        browseVisible: Boolean,
        searchQuery: String = "",
        searchVisible: Boolean = true,
        searchTab: LibrarySearchTab = LibrarySearchTab.SONGS,
        smartQuery: String = "",
        librariesQuery: String = "",
    ): LibraryBackAction = when {
        selectionMode && selectionVisible ->
            LibraryBackAction.CLEAR_SELECTION
        browseGroupOpen && browseVisible ->
            LibraryBackAction.CLOSE_BROWSE_GROUP
        // v4.26: Back clears a visible Library search
        // before leaving, like Search/Queue already do.
        // v4.35: only the visible tab's own query — a
        // Smart/Libraries query never clears from the
        // song tabs, and vice versa.
        searchTab == LibrarySearchTab.SMART &&
            smartQuery.isNotBlank() ->
            LibraryBackAction.CLEAR_SMART_SEARCH
        searchTab == LibrarySearchTab.LIBRARIES &&
            librariesQuery.isNotBlank() ->
            LibraryBackAction.CLEAR_LIBRARIES_SEARCH
        searchTab == LibrarySearchTab.SONGS &&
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

/** One other section's match count for the hint below. */
internal data class CrossSectionHint(
    val section: com.offerpk.musicdownloader.data.ContentCategory,
    val count: Int,
)

/**
 * No-match cross-section hint (v4.51 Enh5): when a
 * search matches nothing in the shown section, the
 * counts in the OTHER sections — so the user learns
 * the track lives in Naat without the lists ever
 * mixing. Counts use the exact shown-list matching
 * (text, badge number, fuzzy fallback) over each
 * section separately, strict-parsed: an unknown-
 * category match is counted apart in [unknownCount]
 * and offered no switch button, because there is no
 * section to open for it and guessing Songs would
 * mix. Under the Favourites filter the other counts
 * are favourites there, and [sameSectionAllCount]
 * adds the same section's All matches so "not a
 * favourite yet" is answered too. A blank query
 * hints nothing.
 */
internal data class LibraryCrossHints(
    val other: List<CrossSectionHint>,
    val unknownCount: Int,
    val sameSectionAllCount: Int,
) {
    val isEmpty: Boolean
        get() = other.isEmpty() && unknownCount == 0 &&
            sameSectionAllCount == 0
}
