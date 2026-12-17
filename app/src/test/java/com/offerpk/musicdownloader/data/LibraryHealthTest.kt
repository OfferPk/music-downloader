package com.offerpk.musicdownloader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryHealthTest {

    private fun song(
        id: Long,
        title: String,
        category: String = "SONGS",
        favourite: Boolean = false,
        dateAdded: Long = id * 1_000L,
    ) = Song(
        id = id,
        videoId = "video$id",
        title = title,
        uploader = "Uploader",
        durationSec = 180,
        filePath = "/music/$id.mp3",
        thumbnailPath = null,
        isFavourite = favourite,
        dateAdded = dateAdded,
        category = category,
    )

    @Test
    fun emptyLibraryIsZeroEverywhere() {
        val report = LibraryHealthAnalyzer.analyze(
            emptyList(), emptySet(), emptyList(),
        )
        assertEquals(0, report.totalSongs)
        assertEquals(0, report.lyricsCoveragePercent)
        assertTrue(report.duplicateGroups.isEmpty())
        assertEquals(
            ContentCategory.entries.toSet(),
            report.categoryCounts.keys,
        )
        assertTrue(report.categoryCounts.values.all { it == 0 })
    }

    @Test
    fun missingAndCategoryCountsIncludingUnknown() {
        val songs = listOf(
            song(1, "Alpha"),
            song(2, "Beta", category = "NAAT"),
            song(3, "Gamma", category = "QAWWALI"),
            song(4, "Delta", category = "PODCAST"),
        )
        val report = LibraryHealthAnalyzer.analyze(
            songs, missingSongIds = setOf(2L, 99L), lyrics = emptyList(),
        )
        assertEquals(listOf(2L), report.missingSongs.map { it.id })
        // Unknown category falls back to Songs for counting, and is
        // also reported on its own so it is never hidden.
        assertEquals(2, report.categoryCounts[ContentCategory.SONGS])
        assertEquals(1, report.categoryCounts[ContentCategory.NAAT])
        assertEquals(1, report.categoryCounts[ContentCategory.QAWWALI])
        assertEquals(1, report.unknownCategoryCount)
        assertFalse(report.isHealthy)
    }

    @Test
    fun duplicateTitlesNormalisedWithinCategoryOnly() {
        val songs = listOf(
            song(1, "My Song (Official Video)"),
            song(2, "my song"),
            song(3, "My Song", category = "NAAT"),
            song(4, "Other Song"),
        )
        val report = LibraryHealthAnalyzer.analyze(
            songs, emptySet(), emptyList(),
        )
        // Songs pair groups; the Naat track is a different section
        // and must never be a duplicate-cleanup candidate with it.
        assertEquals(1, report.duplicateGroups.size)
        val group = report.duplicateGroups.single()
        assertEquals(ContentCategory.SONGS, group.category)
        assertEquals(setOf(1L, 2L), group.songs.map { it.id }.toSet())
        assertEquals(1, report.duplicateExtraCount)
    }

    @Test
    fun keepCopyPrefersPresentFileThenFavouriteThenOldest() {
        val songs = listOf(
            // Oldest and favourite, but its file is gone.
            song(1, "Same", favourite = true, dateAdded = 100),
            song(2, "Same", dateAdded = 300),
            song(3, "Same", favourite = true, dateAdded = 200),
        )
        val report = LibraryHealthAnalyzer.analyze(
            songs, missingSongIds = setOf(1L), lyrics = emptyList(),
        )
        val group = report.duplicateGroups.single()
        assertEquals(3L, group.keep.id)
        assertEquals(listOf(2L, 1L), group.extras.map { it.id })
    }

    @Test
    fun blankNormalisedTitlesNeverGroup() {
        val songs = listOf(song(1, "(Official Video)"), song(2, "!!!"))
        val report = LibraryHealthAnalyzer.analyze(
            songs, emptySet(), emptyList(),
        )
        assertTrue(report.duplicateGroups.isEmpty())
    }

    @Test
    fun lyricsCoverageSyncedPlainCustomAndOrphans() {
        val songs = listOf(
            song(1, "Alpha"),
            song(2, "Beta"),
            song(3, "Gamma"),
            song(4, "Delta"),
        )
        val lyrics = listOf(
            TrackLyrics(1, syncedLrc = "[00:01] line", plainLyrics = "line"),
            TrackLyrics(2, syncedLrc = null, plainLyrics = "words"),
            TrackLyrics(
                3,
                syncedLrc = "  ",
                plainLyrics = "mine",
                isCustom = true,
            ),
            // Blank row: cached but not usable, counts as missing.
            TrackLyrics(4, syncedLrc = null, plainLyrics = " "),
            // Orphan: song no longer in the library.
            TrackLyrics(99, syncedLrc = null, plainLyrics = "gone"),
        )
        val report = LibraryHealthAnalyzer.analyze(
            songs, emptySet(), lyrics,
        )
        assertEquals(3, report.lyricsWithCount)
        assertEquals(1, report.lyricsSyncedCount)
        assertEquals(2, report.lyricsPlainOnlyCount)
        assertEquals(1, report.lyricsCustomCount)
        assertEquals(1, report.lyricsMissingCount)
        assertEquals(75, report.lyricsCoveragePercent)
        assertEquals(1, report.orphanLyricsCount)
    }

    @Test
    fun summaryHasCountsOnlyNoTitlesOrPaths() {
        val songs = listOf(
            song(1, "Secret Title One"),
            song(2, "Secret Title One"),
        )
        val report = LibraryHealthAnalyzer.analyze(
            songs, missingSongIds = setOf(2L), lyrics = emptyList(),
        )
        val summary = LibraryHealthAnalyzer.summary(report)
        assertTrue(summary.contains("Songs: 2"))
        assertTrue(summary.contains("Missing files: 1"))
        assertTrue(summary.contains("Duplicate titles: 1"))
        assertFalse(summary.contains("Secret Title"))
        assertFalse(summary.contains("/music/"))
    }
}
