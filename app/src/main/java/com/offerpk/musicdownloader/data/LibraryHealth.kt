package com.offerpk.musicdownloader.data

/**
 * Library health (v2.50): one read-only pass over the library that
 * reports missing audio files, duplicate titles, per-category
 * counts and lyrics coverage. Building a report changes nothing —
 * no row is removed and no file is touched. The screen's cleanup
 * actions run only after the user confirms, and they reuse the
 * existing safe paths (row-only removal for missing files, whose
 * existence is re-checked at removal time).
 */
data class DuplicateTitleGroup(
    val category: ContentCategory,
    /** All copies, keep-first order: [keep] then [extras]. */
    val songs: List<Song>,
) {
    /** The copy a cleanup would keep. */
    val keep: Song get() = songs.first()

    /** Copies beyond the kept one. */
    val extras: List<Song> get() = songs.drop(1)
}

data class LibraryHealthReport(
    val totalSongs: Int,
    /** Songs whose audio file is gone, title order. */
    val missingSongs: List<Song>,
    /** Same normalised title within one category, largest first. */
    val duplicateGroups: List<DuplicateTitleGroup>,
    /** Count per category; every category present, zero included. */
    val categoryCounts: Map<ContentCategory, Int>,
    /** Rows whose stored category is not a known category name. */
    val unknownCategoryCount: Int,
    /** Songs with usable cached lyrics (synced or plain). */
    val lyricsWithCount: Int,
    /** Songs with synced (timed) lyrics. */
    val lyricsSyncedCount: Int,
    /** Songs with plain lyrics but no synced lyrics. */
    val lyricsPlainOnlyCount: Int,
    /** Songs whose lyrics the user pasted/edited themselves. */
    val lyricsCustomCount: Int,
    /** Songs with no usable cached lyrics. */
    val lyricsMissingCount: Int,
    /** Cached lyric rows pointing at songs no longer in the library. */
    val orphanLyricsCount: Int,
) {
    val duplicateExtraCount: Int
        get() = duplicateGroups.sumOf { it.extras.size }

    /** 0..100, rounded down; 0 for an empty library. */
    val lyricsCoveragePercent: Int
        get() = if (totalSongs == 0) {
            0
        } else {
            lyricsWithCount * 100 / totalSongs
        }

    /** No missing files, duplicate titles or unknown categories. */
    val isHealthy: Boolean
        get() = missingSongs.isEmpty() && duplicateGroups.isEmpty() &&
            unknownCategoryCount == 0
}

object LibraryHealthAnalyzer {

    /**
     * [missingSongIds] comes from the repository's file check;
     * [lyrics] is every cached lyric row. Pure and side-effect
     * free so the screen can show exact counts before any action.
     */
    fun analyze(
        songs: List<Song>,
        missingSongIds: Set<Long>,
        lyrics: List<TrackLyrics>,
    ): LibraryHealthReport {
        val missing = songs
            .filter { it.id in missingSongIds }
            .sortedBy { it.title.lowercase() }

        // Duplicate titles are grouped inside one category only:
        // the same title in Songs and Naat is two sections' tracks,
        // never a cleanup candidate across the isolation boundary.
        // v4.05: unknown rows are not Songs. They are
        // counted separately and never grouped for cleanup
        // with a real section.
        val groups = songs
            .mapNotNull { song ->
                ContentCategory.parseStrict(song.category)
                    ?.let { cat ->
                        (cat to LyricsMatch.normalize(song.title)) to song
                    }
            }
            .groupBy({ it.first }, { it.second })
            .filterKeys { (_, normalised) -> normalised.isNotEmpty() }
            .filterValues { it.size > 1 }
            .map { (key, copies) ->
                DuplicateTitleGroup(
                    category = key.first,
                    songs = copies.sortedWith(
                        compareBy<Song>(
                            // Keep a copy whose file is really there
                            // first, then a favourite, then the
                            // oldest copy (stable: lowest id last).
                            { it.id in missingSongIds },
                            { !it.isFavourite },
                            { it.dateAdded },
                            { it.id },
                        ),
                    ),
                )
            }
            .sortedWith(
                compareByDescending<DuplicateTitleGroup> { it.songs.size }
                    .thenBy { it.keep.title.lowercase() },
            )

        val categoryCounts = ContentCategory.entries.associateWith { cat ->
            songs.count {
                ContentCategory.parseStrict(it.category) == cat
            }
        }
        val knownNames = ContentCategory.entries.map { it.name }.toSet()
        val unknown = songs.count { it.category !in knownNames }

        val songIds = songs.map { it.id }.toSet()
        val lyricsBySong = lyrics
            .filter { it.songId in songIds }
            .associateBy { it.songId }
        var withLyrics = 0
        var synced = 0
        var plainOnly = 0
        var custom = 0
        for (song in songs) {
            val row = lyricsBySong[song.id] ?: continue
            val hasSynced = !row.syncedLrc.isNullOrBlank()
            val hasPlain = !row.plainLyrics.isNullOrBlank()
            if (!hasSynced && !hasPlain) continue
            withLyrics++
            if (hasSynced) synced++ else plainOnly++
            if (row.isCustom) custom++
        }

        return LibraryHealthReport(
            totalSongs = songs.size,
            missingSongs = missing,
            duplicateGroups = groups,
            categoryCounts = categoryCounts,
            unknownCategoryCount = unknown,
            lyricsWithCount = withLyrics,
            lyricsSyncedCount = synced,
            lyricsPlainOnlyCount = plainOnly,
            lyricsCustomCount = custom,
            lyricsMissingCount = songs.size - withLyrics,
            orphanLyricsCount = lyrics.count { it.songId !in songIds },
        )
    }

    /**
     * Counts-only summary for copying/sharing: no titles, file
     * paths or other personal details ever leave through here.
     */
    fun summary(report: LibraryHealthReport): String = buildString {
        appendLine("Library health")
        appendLine("Songs: ${report.totalSongs}")
        for (cat in ContentCategory.entries) {
            appendLine(
                "${cat.label}: ${report.categoryCounts[cat] ?: 0}",
            )
        }
        appendLine("Missing files: ${report.missingSongs.size}")
        appendLine(
            "Duplicate titles: ${report.duplicateGroups.size} " +
                "(${report.duplicateExtraCount} extra copies)",
        )
        appendLine(
            "Lyrics: ${report.lyricsWithCount}/${report.totalSongs} " +
                "(${report.lyricsCoveragePercent}%), " +
                "synced ${report.lyricsSyncedCount}, " +
                "plain ${report.lyricsPlainOnlyCount}, " +
                "custom ${report.lyricsCustomCount}",
        )
        if (report.unknownCategoryCount > 0) {
            appendLine(
                "Unknown category rows: ${report.unknownCategoryCount}",
            )
        }
        if (report.orphanLyricsCount > 0) {
            appendLine(
                "Orphan lyrics rows: ${report.orphanLyricsCount}",
            )
        }
    }.trimEnd()
}
