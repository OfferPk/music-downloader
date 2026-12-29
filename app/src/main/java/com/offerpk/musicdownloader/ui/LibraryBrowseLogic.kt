package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.Song

/** What the Browse tab groups the section's songs by (v3.18). */
internal enum class LibraryBrowseDimension { ARTIST, ALBUM, GENRE, YEAR }

/**
 * How the Browse group list itself is ordered (v4.35).
 * NAME is the default — A–Z, except Year groups which
 * read newest-first, as they always have. The unknown
 * group is last under every choice.
 */
internal enum class LibraryBrowseGroupSort {
    NAME, MOST_SONGS, LONGEST_TOTAL, MOST_FAVOURITES,
}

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
    fun keyOf(song: Song, dimension: LibraryBrowseDimension): String {
        val normalized =
            LibrarySearchText.normalize(fieldOf(song, dimension).orEmpty())
        // v4.33: channel suffixes are not part of the artist
        // ("X", "X Official", "X - Topic", "X VEVO" are one
        // group). Artist dimension only — album / genre / year
        // keys keep every word, and the stored uploader name
        // is never rewritten; the group label stays the most
        // common original spelling.
        return when (dimension) {
            LibraryBrowseDimension.ARTIST ->
                canonicalArtistKey(normalized)
            // v4.33: genre separators / joined aliases /
            // ID3 numeric names share one group (genreKey).
            LibraryBrowseDimension.GENRE ->
                genreKey(fieldOf(song, dimension))
            else -> normalized
        }
    }

    /**
     * Genre grouping key (v4.33). Grouping/matching only —
     * the stored genre is never rewritten and genre never
     * moves a song between Songs/Naat/Qawwali.
     *
     * On top of [LibrarySearchText.normalize] (which
     * already turns separators ; , / - & into spaces, so
     * "Sufi; Rock", "Sufi/Rock" and "Sufi-Rock" share one
     * group):
     *  - a small joined-alias map folds spellings written
     *    without the space ("SufiRock", "HipHop", "RnB")
     *    into the spaced group;
     *  - an ID3v1 numeric genre ("17" or "(17)") groups
     *    with its decoded name ("Rock"), and an ID3
     *    refinement ("(17)Rock") groups by the refinement.
     */
    fun genreKey(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        val normalized = LibrarySearchText.normalize(
            genreDisplayLabel(trimmed) ?: trimmed,
        )
        val compact = normalized.replace(" ", "")
        return JOINED_GENRE_ALIASES[compact] ?: normalized
    }

    /**
     * Display decode for an ID3 numeric/refined genre, or
     * null when [raw] is an ordinary genre name (shown
     * exactly as stored). "17"/"(17)" -> "Rock",
     * "(17)Rock" -> "Rock", "(RX)" -> "Remix",
     * "(CR)" -> "Cover". An out-of-range number is not an
     * ID3 genre and stays as written.
     */
    fun genreDisplayLabel(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (trimmed.equals("(RX)", ignoreCase = true)) {
            return "Remix"
        }
        if (trimmed.equals("(CR)", ignoreCase = true)) {
            return "Cover"
        }
        ID3_REFINEMENT.matchEntire(trimmed)?.let { match ->
            val refinement = match.groupValues[2].trim()
            // "(17)17" is just the number again, not a name.
            if (refinement.isNotEmpty() &&
                !refinement.all { it.isDigit() }
            ) {
                return refinement
            }
            return ID3V1_GENRES.getOrNull(
                match.groupValues[1].toIntOrNull() ?: -1,
            )
        }
        val number = ID3_NUMERIC.matchEntire(trimmed)
            ?.groupValues?.get(1)?.toIntOrNull()
            ?: return null
        return ID3V1_GENRES.getOrNull(number)
    }

    private val ID3_NUMERIC = Regex("""\(?(\d{1,3})\)?""")
    private val ID3_REFINEMENT = Regex("""\((\d{1,3})\)(.+)""")

    /** Joined spelling (spaces removed) -> grouping key. */
    private val JOINED_GENRE_ALIASES = mapOf(
        "sufirock" to "sufi rock",
        "sufimusic" to "sufi music",
        "hiphop" to "hip hop",
        "rnb" to "r b",
        "rocknroll" to "rock n roll",
        "poprock" to "pop rock",
        "drumandbass" to "drum bass",
        "dnb" to "drum bass",
    )

    /** Standard ID3v1 genre table, index = stored number. */
    private val ID3V1_GENRES = listOf(
        "Blues", "Classic Rock", "Country", "Dance", "Disco",
        "Funk", "Grunge", "Hip-Hop", "Jazz", "Metal",
        "New Age", "Oldies", "Other", "Pop", "R&B",
        "Rap", "Reggae", "Rock", "Techno", "Industrial",
        "Alternative", "Ska", "Death Metal", "Pranks",
        "Soundtrack", "Euro-Techno", "Ambient", "Trip-Hop",
        "Vocal", "Jazz+Funk", "Fusion", "Trance", "Classical",
        "Instrumental", "Acid", "House", "Game", "Sound Clip",
        "Gospel", "Noise", "AlternRock", "Bass", "Soul",
        "Punk", "Space", "Meditative", "Instrumental Pop",
        "Instrumental Rock", "Ethnic", "Gothic", "Darkwave",
        "Techno-Industrial", "Electronic", "Pop-Folk",
        "Eurodance", "Dream", "Southern Rock", "Comedy",
        "Cult", "Gangsta", "Top 40", "Christian Rap",
        "Pop/Funk", "Jungle", "Native American", "Cabaret",
        "New Wave", "Psychadelic", "Rave", "Showtunes",
        "Trailer", "Lo-Fi", "Tribal", "Acid Punk", "Acid Jazz",
        "Polka", "Retro", "Musical", "Rock & Roll", "Hard Rock",
        "Folk", "Folk-Rock", "National Folk", "Swing",
        "Fast Fusion", "Bebob", "Latin", "Revival", "Celtic",
        "Bluegrass", "Avantgarde", "Gothic Rock",
        "Progressive Rock", "Psychedelic Rock",
        "Symphonic Rock", "Slow Rock", "Big Band", "Chorus",
        "Easy Listening", "Acoustic", "Humour", "Speech",
        "Chanson", "Opera", "Chamber Music", "Sonata",
        "Symphony", "Booty Bass", "Primus", "Porn Groove",
        "Satire", "Slow Jam", "Club", "Tango", "Samba",
        "Folklore", "Ballad", "Power Ballad", "Rhythmic Soul",
        "Freestyle", "Duet", "Punk Rock", "Drum Solo",
        "A capella", "Euro-House", "Dance Hall",
    )

    /**
     * Artist key with trailing channel tokens dropped
     * (v4.33). A sole "Official" / "VEVO" / "Topic" is a
     * name, not a suffix, so it is kept rather than filed
     * under unknown.
     */
    fun canonicalArtistKey(normalizedArtist: String): String {
        val words = normalizedArtist.split(' ')
            .filter { it.isNotEmpty() }
            .toMutableList()
        while (words.size > 1 &&
            words.last() in ARTIST_CHANNEL_SUFFIXES
        ) {
            words.removeAt(words.lastIndex)
        }
        return words.joinToString(" ")
    }

    private val ARTIST_CHANNEL_SUFFIXES =
        setOf("official", "vevo", "topic")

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
        sort: LibraryBrowseGroupSort =
            LibraryBrowseGroupSort.NAME,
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
                    // v4.35: a bad/negative row counts as 0,
                    // like PlaylistPolish — it must not drag
                    // the group's honest total down.
                    totalDurationSec = songs.sumOf {
                        it.durationSec.coerceAtLeast(0L)
                    },
                )
            }
            .sortedWith(groupComparator(dimension, sort))
    }

    /**
     * Group-list order (v4.35): unknown last always;
     * NAME keeps the old order (A–Z, Year newest-first);
     * the rest rank by their count with name as the
     * tiebreak, so equal groups never shuffle between
     * recompositions.
     */
    private fun groupComparator(
        dimension: LibraryBrowseDimension,
        sort: LibraryBrowseGroupSort,
    ): Comparator<LibraryBrowseGroup> = when (sort) {
        LibraryBrowseGroupSort.NAME ->
            if (dimension == LibraryBrowseDimension.YEAR) {
                // Newest year first, unknown last.
                compareBy<LibraryBrowseGroup> { it.isUnknown }
                    .thenByDescending {
                        it.key.toIntOrNull() ?: 0
                    }
            } else {
                compareBy<LibraryBrowseGroup> { it.isUnknown }
                    .thenBy { naturalSortKey(it.key) }
            }
        LibraryBrowseGroupSort.MOST_SONGS ->
            compareBy<LibraryBrowseGroup> { it.isUnknown }
                .thenByDescending { it.songCount }
                .thenBy { naturalSortKey(it.key) }
        LibraryBrowseGroupSort.LONGEST_TOTAL ->
            compareBy<LibraryBrowseGroup> { it.isUnknown }
                .thenByDescending { it.totalDurationSec }
                .thenByDescending { it.songCount }
                .thenBy { naturalSortKey(it.key) }
        LibraryBrowseGroupSort.MOST_FAVOURITES ->
            compareBy<LibraryBrowseGroup> { it.isUnknown }
                .thenByDescending { it.favouriteCount }
                .thenByDescending { it.songCount }
                .thenBy { naturalSortKey(it.key) }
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
        val chosen = songs
            .sortedByDescending { it.dateAdded }
            .firstNotNullOf { song ->
                fieldOf(song, dimension)?.trim()
                    ?.takeIf { it.isNotEmpty() && counts[it] == best }
            }
        // v4.33: an ID3 numeric genre displays decoded
        // ("17" -> "Rock"); every other spelling shows
        // exactly as stored — display only, never a rewrite.
        return if (dimension == LibraryBrowseDimension.GENRE) {
            genreDisplayLabel(chosen) ?: chosen
        } else {
            chosen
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
    ): List<LibraryBrowseGroup> = filterGroups(
        groups, query, emptyList(),
        LibraryBrowseDimension.ARTIST,
    )

    /**
     * As above, plus (v4.34) a group also stays when a song
     * inside it matches the search box — typing a song's
     * name in Browse finds the artist / album / genre /
     * year group that holds it, instead of an empty list
     * because no group label carries the song's name.
     *
     * [base] is the same section-scoped list the groups
     * were built from, so a match can never pull in a
     * group through another section's song. Groups return
     * unchanged: [LibraryBrowseGroup.songCount] stays the
     * group's real count, never the number of matching
     * songs, so the card never lies about its size.
     */
    fun filterGroups(
        groups: List<LibraryBrowseGroup>,
        query: String,
        base: List<Song>,
        dimension: LibraryBrowseDimension,
        numbersById: Map<Long, Int> = emptyMap(),
    ): List<LibraryBrowseGroup> {
        val tokens = LibrarySearchText.tokens(query)
        if (tokens.isEmpty()) return groups
        // v4.35: a single numeric token keeps the group
        // holding that badge number, same union rule as
        // the song list, over this section's base only.
        val badge = LibraryListLogic.badgeNumberQuery(tokens)
        // One pass over the section: keys of groups holding
        // at least one matching song.
        val songMatchKeys = HashSet<String>()
        for (song in base) {
            if (LibrarySearchText.matches(song, tokens) ||
                (badge != null && numbersById[song.id] == badge)
            ) {
                songMatchKeys += keyOf(song, dimension)
            }
        }
        return groups.filter { group ->
            if (group.key in songMatchKeys) return@filter true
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
        numbersById: Map<Long, Int> = emptyMap(),
    ): List<Song> = LibraryListLogic.searchAndSort(
        base.filter { keyOf(it, dimension) == key },
        query,
        sort,
        numbersById,
    )
}
