package com.offerpk.musicdownloader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StorageAnalyzerTest {

    private val now = 1_800_000_000_000L
    private val mb = StorageAnalyzer.MB_BYTES
    private val day = StorageAnalyzer.DAY_MS

    private fun track(
        id: Long,
        title: String = "Track $id",
        category: ContentCategory = ContentCategory.SONGS,
        path: String = "/music/$id.mp3",
        size: Long? = 10L * mb,
        addedDaysAgo: Long = 1L,
        favourite: Boolean = false,
        reference: Boolean = false,
    ) = StorageTrackInput(
        songId = id,
        title = title,
        category = category,
        filePath = path,
        sizeBytes = size,
        dateAddedMs = now - addedDaysAgo * day,
        isFavourite = favourite,
        isReference = reference,
    )

    @Test
    fun emptyLibraryIsZeroEverywhere() {
        val report = StorageAnalyzer.analyze(emptyList(), now)
        assertEquals(0, report.totalTracks)
        assertEquals(0, report.knownSizeCount)
        assertEquals(0, report.unknownSizeCount)
        assertEquals(0L, report.totalKnownBytes)
        assertEquals(
            ContentCategory.entries.toSet(),
            report.categoryTotals.keys,
        )
        assertEquals(
            StorageAgeBucket.entries.toSet(),
            report.ageTotals.keys,
        )
        assertEquals(
            StorageSizeBucket.entries.toSet(),
            report.sizeTotals.keys,
        )
        assertTrue(report.formatTotals.isEmpty())
        assertTrue(report.largest.isEmpty())
        assertEquals(0, report.sharePercent(100L))
    }

    @Test
    fun categoryFormatAgeAndSizeBreakdowns() {
        val report = StorageAnalyzer.analyze(
            listOf(
                track(
                    1, category = ContentCategory.SONGS,
                    path = "/music/Songs/a.mp3", size = 4L * mb,
                    addedDaysAgo = 2,
                ),
                track(
                    2, category = ContentCategory.NAAT,
                    path = "/music/Naat/b.m4a", size = 12L * mb,
                    addedDaysAgo = 20,
                ),
                track(
                    3, category = ContentCategory.QAWWALI,
                    path = "/music/Qawwali/c.MP3", size = 60L * mb,
                    addedDaysAgo = 400,
                ),
                track(
                    4, category = ContentCategory.SONGS,
                    path = "/music/Songs/d.opus", size = 7L * mb,
                    addedDaysAgo = 60,
                ),
            ),
            now,
        )
        assertEquals(4, report.totalTracks)
        assertEquals(83L * mb, report.totalKnownBytes)
        // Sections stay apart, exactly like playback isolation.
        assertEquals(
            StorageTotal(2, 11L * mb),
            report.categoryTotals[ContentCategory.SONGS],
        )
        assertEquals(
            StorageTotal(1, 12L * mb),
            report.categoryTotals[ContentCategory.NAAT],
        )
        assertEquals(
            StorageTotal(1, 60L * mb),
            report.categoryTotals[ContentCategory.QAWWALI],
        )
        // MP3 merges across case, biggest format first.
        assertEquals(
            listOf("MP3", "M4A", "OPUS"),
            report.formatTotals.map { it.format },
        )
        assertEquals(2, report.formatTotals.first().count)
        assertEquals(64L * mb, report.formatTotals.first().bytes)
        assertEquals(
            1,
            report.ageTotals[StorageAgeBucket.LAST_7_DAYS]?.count,
        )
        assertEquals(
            1,
            report.ageTotals[StorageAgeBucket.LAST_30_DAYS]?.count,
        )
        assertEquals(
            1,
            report.ageTotals[StorageAgeBucket.LAST_90_DAYS]?.count,
        )
        assertEquals(
            1, report.ageTotals[StorageAgeBucket.OLDER]?.count,
        )
        assertEquals(
            1,
            report.sizeTotals[StorageSizeBucket.UNDER_5_MB]?.count,
        )
        assertEquals(
            1,
            report.sizeTotals[
                StorageSizeBucket.FROM_5_TO_10_MB,
            ]?.count,
        )
        assertEquals(
            1,
            report.sizeTotals[
                StorageSizeBucket.FROM_10_TO_25_MB,
            ]?.count,
        )
        assertEquals(
            1,
            report.sizeTotals[StorageSizeBucket.OVER_50_MB]?.count,
        )
        assertEquals(
            listOf(3L, 2L, 4L, 1L),
            report.largest.map { it.songId },
        )
        assertEquals(72, report.sharePercent(60L * mb))
    }

    @Test
    fun unknownSizesAreCountedButNeverFoldedIntoBytes() {
        val report = StorageAnalyzer.analyze(
            listOf(
                track(1, size = 10L * mb),
                track(2, size = null, path = "content://media/2"),
                track(3, size = -5L),
                track(4, size = 0L),
            ),
            now,
        )
        assertEquals(4, report.totalTracks)
        assertEquals(2, report.knownSizeCount)
        assertEquals(2, report.unknownSizeCount)
        assertEquals(10L * mb, report.totalKnownBytes)
        assertEquals(
            2,
            report.sizeTotals[StorageSizeBucket.UNKNOWN_SIZE]?.count,
        )
        // A zero-byte file is measured but is never a "large file".
        assertEquals(listOf(1L), report.largest.map { it.songId })
        // Reference URI has no honest format.
        assertEquals(
            "UNKNOWN",
            report.formatTotals.firstOrNull {
                it.format == "UNKNOWN"
            }?.format,
        )
    }

    @Test
    fun duplicateSongIdsCountOnce() {
        val report = StorageAnalyzer.analyze(
            listOf(track(1, size = 10L * mb), track(1, size = 99L * mb)),
            now,
        )
        assertEquals(1, report.totalTracks)
        assertEquals(10L * mb, report.totalKnownBytes)
    }

    @Test
    fun largestIsCappedAndTieBreakIsDeterministic() {
        val tracks = (1L..30L).map {
            track(it, title = "T%02d".format(it), size = it * mb)
        } + track(99, title = "AAA tie", size = 30L * mb)
        val report = StorageAnalyzer.analyze(tracks, now)
        assertEquals(20, report.largest.size)
        // Same size: title order wins, so the tie track leads.
        assertEquals(99L, report.largest.first().songId)
        assertEquals(30L, report.largest[1].songId)
        val capped = StorageAnalyzer.analyze(
            tracks, now, largestLimit = 3,
        )
        assertEquals(3, capped.largest.size)
        assertTrue(
            StorageAnalyzer.analyze(tracks, now, largestLimit = 0)
                .largest.isEmpty(),
        )
    }

    @Test
    fun formatParsingIsHonest() {
        assertEquals(
            "MP3", StorageAnalyzer.formatOf("/music/a.Mp3"),
        )
        assertEquals(
            "M4A", StorageAnalyzer.formatOf("/music/a.m4a?x=1"),
        )
        assertEquals(
            "UNKNOWN", StorageAnalyzer.formatOf("content://media/42"),
        )
        assertEquals(
            "UNKNOWN", StorageAnalyzer.formatOf("/music/noext"),
        )
        assertEquals(
            "UNKNOWN", StorageAnalyzer.formatOf("/music/.hidden"),
        )
        assertEquals(
            "UNKNOWN",
            StorageAnalyzer.formatOf("/music/a.verylongext"),
        )
        assertEquals("UNKNOWN", StorageAnalyzer.formatOf(""))
        assertEquals(
            "OPUS", StorageAnalyzer.formatOf("/music/a.opus#frag"),
        )
    }

    @Test
    fun ageBucketsAtBoundariesAndBadDates() {
        assertEquals(
            StorageAgeBucket.LAST_7_DAYS,
            StorageAnalyzer.ageBucket(now - 7L * day, now),
        )
        assertEquals(
            StorageAgeBucket.LAST_30_DAYS,
            StorageAnalyzer.ageBucket(now - 8L * day, now),
        )
        assertEquals(
            StorageAgeBucket.LAST_YEAR,
            StorageAnalyzer.ageBucket(now - 365L * day, now),
        )
        assertEquals(
            StorageAgeBucket.OLDER,
            StorageAnalyzer.ageBucket(now - 366L * day, now),
        )
        assertEquals(
            StorageAgeBucket.UNKNOWN_DATE,
            StorageAnalyzer.ageBucket(0L, now),
        )
        assertEquals(
            StorageAgeBucket.UNKNOWN_DATE,
            StorageAnalyzer.ageBucket(now + day, now),
        )
    }

    @Test
    fun sizeBucketsAtBoundaries() {
        assertEquals(
            StorageSizeBucket.UNDER_5_MB,
            StorageAnalyzer.sizeBucket(5L * mb - 1L),
        )
        assertEquals(
            StorageSizeBucket.FROM_5_TO_10_MB,
            StorageAnalyzer.sizeBucket(5L * mb),
        )
        assertEquals(
            StorageSizeBucket.FROM_25_TO_50_MB,
            StorageAnalyzer.sizeBucket(25L * mb),
        )
        assertEquals(
            StorageSizeBucket.OVER_50_MB,
            StorageAnalyzer.sizeBucket(50L * mb),
        )
        assertEquals(
            StorageSizeBucket.UNKNOWN_SIZE,
            StorageAnalyzer.sizeBucket(null),
        )
        assertEquals(
            StorageSizeBucket.UNKNOWN_SIZE,
            StorageAnalyzer.sizeBucket(-1L),
        )
    }

    @Test
    fun cachePreviewCountsOnlyWhatWasScanned() {
        val preview = StorageAnalyzer.cachePreview(
            listOf(
                CacheFileInput("a.jpg", 100L, now - 2L * day),
                CacheFileInput("b.tmp", 300L, now - day),
                CacheFileInput("c.bin", -50L, 0L),
            ),
        )
        assertEquals(3, preview.count)
        assertEquals(400L, preview.bytes)
        assertEquals(now - 2L * day, preview.oldestModifiedMs)
        assertEquals(now - day, preview.newestModifiedMs)
        assertEquals("b.tmp", preview.largest.first().name)
        assertFalse(preview.isEmpty)

        val empty = StorageAnalyzer.cachePreview(emptyList())
        assertTrue(empty.isEmpty)
        assertEquals(0L, empty.bytes)
        assertNull(empty.oldestModifiedMs)
        assertNull(empty.newestModifiedMs)
    }

    @Test
    fun deletePlanContainsExactlyTheTickedTracks() {
        val tracks = listOf(
            track(1, size = 80L * mb),
            track(2, size = 90L * mb, favourite = true),
            track(
                3, size = null, path = "content://media/3",
                reference = true,
            ),
            track(4, size = 70L * mb),
        )
        // Track 2 is the biggest but unticked: it must not enter
        // the plan however large it is.
        val plan = StorageAnalyzer.planSelectedDelete(
            tracks, selectedIds = setOf(1L, 3L, 999L),
        )
        assertTrue(plan.canDelete)
        assertEquals(listOf(1L, 3L), plan.tracks.map { it.songId })
        // Only the measured non-reference audio is freed; the
        // reference original stays on the phone.
        assertEquals(80L * mb, plan.audioBytesToFree)
        assertEquals(1, plan.referenceCount)
        assertEquals(0, plan.favouriteCount)
        assertEquals(1, plan.unknownSizeCount)

        val favouritePlan = StorageAnalyzer.planSelectedDelete(
            tracks, selectedIds = setOf(2L, 2L),
        )
        assertEquals(1, favouritePlan.count)
        assertEquals(1, favouritePlan.favouriteCount)
        assertEquals(90L * mb, favouritePlan.audioBytesToFree)
    }

    @Test
    fun emptySelectionDeletesNothing() {
        val plan = StorageAnalyzer.planSelectedDelete(
            listOf(track(1)), selectedIds = emptySet(),
        )
        assertFalse(plan.canDelete)
        assertEquals(0, plan.count)
        assertEquals(0L, plan.audioBytesToFree)
    }

    @Test
    fun sharePercentClampsAndHandlesZero() {
        val report = StorageAnalyzer.analyze(
            listOf(track(1, size = 10L * mb)), now,
        )
        assertEquals(100, report.sharePercent(10L * mb))
        assertEquals(100, report.sharePercent(999L * mb))
        assertEquals(0, report.sharePercent(0L))
        assertEquals(0, report.sharePercent(-5L))
    }
}
