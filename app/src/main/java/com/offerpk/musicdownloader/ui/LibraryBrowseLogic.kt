package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.Song

/** What the Browse tab groups the section's songs by (v3.18). */
internal enum class LibraryBrowseDimension { ARTIST, ALBUM, GENRE, YEAR }

/**
 * One artist / album / genre group inside one section.
 * [key] is the normalised grouping key ("" for the unknown
 * group); [label] is the spelling shown to the user — the
 * most common original spelling in the group, so merged
 * variants ("Atif Aslam" / "atif aslam", علی / علي) display
 * once, the way most of the songs spell it. Empty for the
 * unknown group; the UI supplies its localised label.
 */
internal data class LibraryBrowseGroup(
    val key: String,
    val label: String,
    val songCount: Int,
    val favouriteCount: Int,
    val totalDurationSec: Long,
) {
    val isUnknown: Boolean get() = key.isEmpty()
}

/**
 * Pure grouping behind artist/album/genre browsing. Always
 * fed an already section-scoped list, so a group can never
 * mix Songs with Naat or Qawwali, and its songs are exactly
 * the queue Play All / a tap receives.
 */
internal object LibraryBrowseLogic {

    /** Raw field a dimension groups by; null/blank = unknown. */
    fun fieldOf(song: Song, dimension: LibraryBrowseDimension): String? =
        when (dimension) {
            LibraryBrowseDimension.ARTIST -> song.uploader
            LibraryBrowseDimension.ALBUM -> song.album
            LibraryBrowseDimension.GENRE -> song.genre
            // v4.32 year browse; unset/invalid = unknown.
            LibraryBrowseDimension.YEAR -> song.releaseYear
                ?.takeIf { it > 0 }?.toString()
        }

    /** Normalised grouping key; "" when the field is unset. */
    fun keyOf(song: Song, dimension: LibraryBrowseDimension): String =
        LibrarySearchText.normalize(fieldOf(song, dimension).orEmpty())

    /**
     * Groups of [base] for [dimension], A–Z by normalised
     * label with the unknown group last. Spelling variants
     * that normalise alike (case, airaab, Arabic/Urdu letter
     * forms) merge into one group instead of splitting the
     * same artist across rows.
     */
    fun groups(
        base: List<Song>,
        dimension: LibraryBrowseDimension,
    ): List<LibraryBrowseGroup> {
        val byKey = LinkedHashMap<String, MutableList<Song>>()
        for (song in base) {
            byKey.getOrPut(keyOf(song, dimension)) { mutableListOf() } += song
        }
        return byKey.entries
            .map { (key, songs) ->
                LibraryBrowseGroup(
                    key = key,
                    label = displayLabel(songs, dimension),
                    songCount = songs.size,
                    favouriteCount = songs.count { it.isFavourite },
                    totalDurationSec = songs.sumOf { it.durationSec },
                )
            }
            .sortedWith(
                if (dimension == LibraryBrowseDimension.YEAR) {
                    // Newest year first, unknown last.
                    compareBy<LibraryBrowseGroup> { it.isUnknown }
                        .thenByDescending {
                            it.key.toIntOrNull() ?: 0
                        }
                } else {
                    compareBy<LibraryBrowseGroup> { it.isUnknown }
                        .thenBy { naturalSortKey(it.key) }
                },
            )
    }

    /** Most common original spelling; newest song breaks ties. */
    private fun displayLabel(
        songs: List<Song>,
        dimension: LibraryBrowseDimension,
    ): String {
        val spellings = songs.mapNotNull {
            fieldOf(it, dimension)?.trim()?.takeIf { s -> s.isNotEmpty() }
        }
        if (spellings.isEmpty()) return ""
        val counts = spellings.groupingBy { it }.eachCount()
        val best = counts.values.max()
        // Among equally common spellings prefer the newest
        // song's, which is the spelling the user saw last.
        return songs
            .sortedByDescending { it.dateAdded }
            .firstNotNullOf { song ->
                fieldOf(song, dimension)?.trim()
                    ?.takeIf { it.isNotEmpty() && counts[it] == best }
            }
    }

    /**
     * Groups whose label matches the search box (same
     * Urdu-aware matching as song search), so typing an
     * artist in either script narrows the browse list.
     * A blank query keeps every group.
     */
    fun filterGroups(
        groups: List<LibraryBrowseGroup>,
        query: String,
    ): List<LibraryBrowseGroup> {
        val tokens = LibrarySearchText.tokens(query)
        if (tokens.isEmpty()) return groups
        return groups.filter { group ->
            // v4.28: unknown group searchable EN/UR.
            val label = if (group.isUnknown) {
                "unknown نامعلوم"
            } else {
                group.label
            }
            val words = LibrarySearchText.normalize(label)
                .split(' ').filter { it.isNotEmpty() }
            tokens.all { token ->
                LibrarySearchText.matchesToken(token, words)
            } || LibrarySearchText.compactMatches(tokens, words)
        }
    }

    /**
     * Songs of one group, searched and ordered exactly like
     * the All list. [base] stays section-scoped, so the
     * returned queue never leaves the section.
     */
    fun songsInGroup(
        base: List<Song>,
        dimension: LibraryBrowseDimension,
        key: String,
        query: String,
        sort: LibrarySort,
    ): List<Song> = LibraryListLogic.searchAndSort(
        base.filter { keyOf(it, dimension) == key },
        query,
        sort,
    )
}
