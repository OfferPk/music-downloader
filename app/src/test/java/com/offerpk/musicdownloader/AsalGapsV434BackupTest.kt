package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.BackupMissingDownloadOutcomes
import com.offerpk.musicdownloader.data.BackupMissingDownloadPlanner
import com.offerpk.musicdownloader.data.BackupSong
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.PendingAiTagMark
import com.offerpk.musicdownloader.data.PendingAiTagMarksPolicy
import com.offerpk.musicdownloader.download.ShareDownloadOutcome
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.34 asal gaps (backup worker): missing-songs
 * download offer — pure eligibility planner, outcome
 * counting, pending AI-tag marks, and the source guard
 * that no gate is ignored and BatchLinkIntake (which
 * would mix categories and break pair dedupe) is never
 * used for this offer.
 */
class AsalGapsV434BackupTest {

    private fun source(path: String): String {
        val candidates = listOf(
            File(path),
            File("app/$path"),
            File("../app/$path"),
        )
        return candidates.firstOrNull { it.exists() }
            ?.readText()
            ?: error("missing source $path")
    }

    private fun mainSource(rel: String): String = source(
        "src/main/java/com/offerpk/musicdownloader/$rel",
    )

    private fun song(
        videoId: String,
        category: String? = "SONGS",
        title: String = "Title $videoId",
        uploader: String = "Uploader",
        durationSec: Long = 200L,
        isAiDownload: Boolean = false,
    ) = BackupSong(
        videoId = videoId,
        title = title,
        uploader = uploader,
        isFavourite = false,
        category = category,
        durationSec = durationSec,
        isAiDownload = isAiDownload,
    )

    @Test
    fun cleanYouTubeIdsPlanPerSectionWithWatchUrl() {
        val plan = BackupMissingDownloadPlanner.plan(
            listOf(
                song("abc123XYZ_-", "SONGS"),
                song("def456UVW_1", "NAAT"),
                song("ghi789RST_2", "QAWWALI"),
                song("jkl012OPQ_3", "NAAT"),
            ),
        )
        assertEquals(4, plan.total)
        assertEquals(1, plan.countFor(ContentCategory.SONGS))
        assertEquals(2, plan.countFor(ContentCategory.NAAT))
        assertEquals(
            1, plan.countFor(ContentCategory.QAWWALI),
        )
        assertEquals(0, plan.excludedCount)
        assertEquals(
            "https://www.youtube.com/watch?v=def456UVW_1",
            plan.items[1].watchUrl,
        )
        assertEquals(
            ContentCategory.NAAT, plan.items[1].category,
        )
    }

    @Test
    fun foreignPrefixedIdsAreCountedNeverGuessed() {
        // Each of these is 11 chars in the YouTube
        // charset; the prefix alone must refuse it.
        val plan = BackupMissingDownloadPlanner.plan(
            listOf(
                song("ig-abcdefgh"),
                song("web-abcdefg"),
                song("fb-abcdefgh"),
                song("IG-abcdefgh"),
            ),
        )
        assertEquals(0, plan.total)
        assertEquals(4, plan.notDownloadableCount)
    }

    @Test
    fun tiktokNumericIdsAreCountedNeverGuessed() {
        val plan = BackupMissingDownloadPlanner.plan(
            listOf(
                song("7234567890123456789"),
                song("12345678901"),
            ),
        )
        assertEquals(0, plan.total)
        assertEquals(2, plan.notDownloadableCount)
    }

    @Test
    fun malformedIdsAreCountedNeverGuessed() {
        val plan = BackupMissingDownloadPlanner.plan(
            listOf(
                song("short"),
                song("waytoolongvideoid"),
                song("has space11"),
                song(""),
                song("abc123XYZ_-."),
            ),
        )
        assertEquals(0, plan.total)
        assertEquals(5, plan.notDownloadableCount)
        assertFalse(
            BackupMissingDownloadPlanner
                .isCleanYouTubeVideoId("abc123XYZ_-x"),
        )
        assertTrue(
            BackupMissingDownloadPlanner
                .isCleanYouTubeVideoId("abc123XYZ_-"),
        )
    }

    @Test
    fun unknownCategoryIsCountedNeverReadAsSongs() {
        val plan = BackupMissingDownloadPlanner.plan(
            listOf(
                song("abc123XYZ_-", category = null),
                song("def456UVW_1", category = "PODCAST"),
                song("ghi789RST_2", category = ""),
            ),
        )
        assertEquals(0, plan.total)
        assertEquals(3, plan.unknownCategoryCount)
        assertEquals(0, plan.countFor(ContentCategory.SONGS))
    }

    @Test
    fun tombstoneExcludesOnlyTheScopedPair() {
        val plan = BackupMissingDownloadPlanner.plan(
            listOf(
                song("abc123XYZ_-", "NAAT"),
                song("abc123XYZ_-", "SONGS"),
                song("def456UVW_1", "NAAT"),
            ),
        ) { _, category ->
            category == ContentCategory.NAAT
        }
        // Both NAAT rows excluded; the same videoId as
        // Songs is a different pair and stays offered.
        assertEquals(2, plan.tombstonedCount)
        assertEquals(1, plan.total)
        assertEquals(
            ContentCategory.SONGS, plan.items[0].category,
        )
    }

    @Test
    fun duplicatePairCollapsesAndAiTagMergesUp() {
        val plan = BackupMissingDownloadPlanner.plan(
            listOf(
                song("abc123XYZ_-", "SONGS"),
                song(
                    "abc123XYZ_-", "SONGS",
                    isAiDownload = true,
                ),
                song("abc123XYZ_-", "NAAT"),
            ),
        )
        assertEquals(2, plan.total)
        assertEquals(1, plan.aiTagCount)
        assertTrue(
            plan.items.first {
                it.category == ContentCategory.SONGS
            }.isAiDownload,
        )
        assertFalse(
            plan.items.first {
                it.category == ContentCategory.NAAT
            }.isAiDownload,
        )
    }

    @Test
    fun bucketsAddUpToUniqueMissingCount() {
        val plan = BackupMissingDownloadPlanner.plan(
            listOf(
                song("abc123XYZ_-", "SONGS"),
                song("abc123XYZ_-", "SONGS"),
                song("ig-abcdefgh", "SONGS"),
                song("12345678901", "NAAT"),
                song("def456UVW_1", null),
                song("ghi789RST_2", "QAWWALI"),
            ),
        ) { candidate, _ ->
            candidate.videoId == "ghi789RST_2"
        }
        assertEquals(1, plan.total)
        assertEquals(2, plan.notDownloadableCount)
        assertEquals(1, plan.unknownCategoryCount)
        assertEquals(1, plan.tombstonedCount)
        assertEquals(
            5, plan.total + plan.excludedCount,
        )
    }

    @Test
    fun outcomeCountingCoversEveryEngineAnswer() {
        val outcomes = BackupMissingDownloadOutcomes.count(
            ShareDownloadOutcome.entries.toList(),
        )
        assertEquals(2, outcomes.queued)
        assertEquals(4, outcomes.held)
        assertEquals(1, outcomes.already)
        // v4.37: HELD_REFUSED_FULL is also not-started.
        assertEquals(3, outcomes.notStarted)
        assertEquals(
            ShareDownloadOutcome.entries.size,
            outcomes.total,
        )
        val empty = BackupMissingDownloadOutcomes.count(
            emptyList(),
        )
        assertEquals(0, empty.total)
    }

    @Test
    fun acceptedMeansPipelineTookIt() {
        assertTrue(
            BackupMissingDownloadOutcomes.accepted(
                ShareDownloadOutcome.QUEUED,
            ),
        )
        assertTrue(
            BackupMissingDownloadOutcomes.accepted(
                ShareDownloadOutcome.WAITING_WIFI,
            ),
        )
        assertTrue(
            BackupMissingDownloadOutcomes.accepted(
                ShareDownloadOutcome.HELD_SAVED,
            ),
        )
        assertTrue(
            BackupMissingDownloadOutcomes.accepted(
                ShareDownloadOutcome.ALREADY_QUEUED,
            ),
        )
        assertTrue(
            BackupMissingDownloadOutcomes.accepted(
                ShareDownloadOutcome.CHECKING_DUPLICATE,
            ),
        )
        assertFalse(
            BackupMissingDownloadOutcomes.accepted(
                ShareDownloadOutcome.NOT_STARTED,
            ),
        )
        assertFalse(
            BackupMissingDownloadOutcomes.accepted(
                ShareDownloadOutcome.PAUSED_NOT_SAVED,
            ),
        )
        assertFalse(
            BackupMissingDownloadOutcomes.accepted(
                ShareDownloadOutcome.HELD_REFUSED_FULL,
            ),
        )
    }

    @Test
    fun pendingMarksMergeDedupeByExactPair() {
        val merged = PendingAiTagMarksPolicy.merge(
            existing = listOf(
                PendingAiTagMark(
                    "abc123XYZ_-", "SONGS", 100L,
                ),
                PendingAiTagMark(
                    "abc123XYZ_-", "NAAT", 100L,
                ),
            ),
            added = listOf(
                PendingAiTagMark(
                    "abc123XYZ_-", "SONGS", 200L,
                ),
            ),
        )
        assertEquals(2, merged.size)
        assertEquals(
            200L,
            merged.first { it.category == "SONGS" }
                .markedAtMs,
        )
    }

    @Test
    fun pendingMarksRefuseForeignIdsAndBadCategory() {
        val merged = PendingAiTagMarksPolicy.merge(
            existing = emptyList(),
            added = listOf(
                PendingAiTagMark(
                    "ig-abcdefgh", "SONGS", 1L,
                ),
                PendingAiTagMark(
                    "12345678901", "SONGS", 1L,
                ),
                PendingAiTagMark(
                    "abc123XYZ_-", "PODCAST", 1L,
                ),
                PendingAiTagMark(
                    "abc123XYZ_-", "QAWWALI", 1L,
                ),
            ),
        )
        assertEquals(1, merged.size)
        assertEquals("QAWWALI", merged[0].category)
    }

    @Test
    fun pendingMarksAreBoundedNewestKept() {
        val many = (0 until
            PendingAiTagMarksPolicy.MAX_MARKS + 25)
            .map { index ->
                PendingAiTagMark(
                    videoId = "vid" +
                        index.toString().padStart(8, '0'),
                    category = "SONGS",
                    markedAtMs = index.toLong(),
                )
            }
        val merged = PendingAiTagMarksPolicy.merge(
            emptyList(), many,
        )
        assertEquals(
            PendingAiTagMarksPolicy.MAX_MARKS,
            merged.size,
        )
        assertEquals(
            (PendingAiTagMarksPolicy.MAX_MARKS + 24)
                .toLong(),
            merged.maxOf { it.markedAtMs },
        )
        assertEquals(
            25L, merged.minOf { it.markedAtMs },
        )
    }

    @Test
    fun pendingMarksCodecRoundTripsAndDropsJunk() {
        val marks = listOf(
            PendingAiTagMark("abc123XYZ_-", "SONGS", 42L),
            PendingAiTagMark("def456UVW_1", "NAAT", 43L),
        )
        assertEquals(
            marks,
            PendingAiTagMarksPolicy.decode(
                PendingAiTagMarksPolicy.encode(marks),
            ),
        )
        val junk = PendingAiTagMarksPolicy.decode(
            "nonsense\n" +
                "ig-abcdefgh\tSONGS\t1\n" +
                "abc123XYZ_-\tSONGS\tnotanumber\n" +
                "abc123XYZ_-\tSONGS\t7\n",
        )
        assertEquals(1, junk.size)
        assertEquals(7L, junk[0].markedAtMs)
        assertTrue(
            PendingAiTagMarksPolicy.decode("").isEmpty(),
        )
    }

    @Test
    fun landedMarkNeedsTheExactPair() {
        val marks = listOf(
            PendingAiTagMark("abc123XYZ_-", "NAAT", 1L),
            PendingAiTagMark("def456UVW_1", "SONGS", 1L),
        )
        // The Songs copy of the first id landing must
        // not spend the Naat mark.
        val landed = PendingAiTagMarksPolicy.landed(
            marks,
            setOf(
                "abc123XYZ_-" to "SONGS",
                "def456UVW_1" to "SONGS",
            ),
        )
        assertEquals(1, landed.size)
        assertEquals("def456UVW_1", landed[0].videoId)
        val remaining = PendingAiTagMarksPolicy.remaining(
            marks,
            landed.map { it.pair }.toSet(),
        )
        assertEquals(1, remaining.size)
        assertEquals("NAAT", remaining[0].category)
    }

    @Test
    fun handlerIgnoresNoGateAndSkipsBatchIntake() {
        val main = mainSource("MainActivity.kt")
        val start = main.indexOf(
            "Missing backup songs download offer",
        )
        val end = main.indexOf(
            "One routing for batch", start,
        )
        assertTrue(start >= 0 && end > start)
        val block = main.substring(start, end)
        assertTrue(
            block.contains("category = item.category"),
        )
        assertTrue(block.contains("downloadEngine.download"))
        assertFalse(block.contains("ignore"))
        assertFalse(block.contains("Override"))
        assertFalse(block.contains("BatchLinkIntake"))
        assertFalse(block.contains("downloadNowAnyway"))
        assertFalse(block.contains("downloadAnyway"))
        // Landing applies the exact pair, then spends it.
        assertTrue(block.contains("markAiDownloads"))
        assertTrue(block.contains("PendingAiTagMarksStore"))
    }

    @Test
    fun offerNeverUsesBatchLinkIntake() {
        val section = mainSource("ui/NetworkBackupSection.kt")
        assertFalse(section.contains("BatchLinkIntake"))
        assertTrue(
            section.contains("LocalBackupMissingDownload"),
        )
        assertTrue(
            section.contains("isTombstoned"),
        )
        val planner = mainSource("data/BackupExport.kt")
        assertFalse(planner.contains("BatchLinkIntake"))
    }

    @Test
    fun pendingMarksStayOutOfBackup() {
        val store = mainSource(
            "data/PendingAiTagMarks.kt",
        )
        assertTrue(store.contains("noBackupFilesDir"))
        val backup = mainSource("data/BackupExport.kt")
        assertFalse(backup.contains("PendingAiTag"))
    }
}
