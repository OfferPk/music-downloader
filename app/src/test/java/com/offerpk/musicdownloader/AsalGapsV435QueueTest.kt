package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiIndexPolicy
import com.offerpk.musicdownloader.ai.AiRemovedVideoPolicy
import com.offerpk.musicdownloader.ai.AiTombstone
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.download.LowStoragePolicy
import com.offerpk.musicdownloader.playback.QueueDuplicatePlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.35 asal gaps: Up Next duplicate badge/prune planner,
 * orphan deleted-key backfill (never purge), manual
 * low-storage warning, and missing-offer exclusion by
 * videoId for blank-title rows. Pure policy only.
 */
class AsalGapsV435QueueTest {

    // ---- Queue duplicates: upcoming only ----

    @Test
    fun badgeCountsUpcomingCopiesOnly() {
        // History 7, current 7, upcoming 7,7,8: badge x2,
        // never x4 — history/current never count.
        val counts = QueueDuplicatePlanner.duplicateCounts(
            listOf(7L, 7L, 7L, 7L, 8L), currentIndex = 1,
        )
        assertEquals(mapOf(7L to 2), counts)
    }

    @Test
    fun pruneKeepsFirstUpcomingCopyDescending() {
        val removals = QueueDuplicatePlanner.removalIndices(
            listOf(1L, 2L, 2L, 3L, 2L, 3L), currentIndex = 0,
        )
        // Keep index1 (first 2) and index3 (first 3).
        assertEquals(listOf(5, 4, 2), removals)
    }

    @Test
    fun pruneNeverTouchesCurrentOrHistory() {
        // Intentional repeat: current 5, history 5s, one
        // upcoming 5 stays; nothing prunes.
        val removals = QueueDuplicatePlanner.removalIndices(
            listOf(5L, 5L, 5L, 5L), currentIndex = 2,
        )
        assertEquals(emptyList<Int>(), removals)
        assertEquals(
            0,
            QueueDuplicatePlanner.pruneCount(
                listOf(5L, 5L, 5L, 5L), currentIndex = 2,
            ),
        )
    }

    @Test
    fun pruneOrderOfSurvivorsIsUnchanged() {
        val queue = listOf(9L, 1L, 2L, 1L, 3L, 2L)
        val removals = QueueDuplicatePlanner.removalIndices(
            queue, currentIndex = 0,
        ).toSet()
        val survivors = queue.filterIndexed { index, _ ->
            index !in removals
        }
        assertEquals(listOf(9L, 1L, 2L, 3L), survivors)
    }

    @Test
    fun noDuplicatesNoBadgeNoPrune() {
        val queue = listOf(1L, 2L, 3L)
        assertTrue(
            QueueDuplicatePlanner.duplicateCounts(
                queue, currentIndex = 0,
            ).isEmpty(),
        )
        assertEquals(
            0,
            QueueDuplicatePlanner.pruneCount(
                queue, currentIndex = 0,
            ),
        )
    }

    @Test
    fun currentAtEndOrEmptyQueueIsSafe() {
        assertEquals(
            emptyList<Int>(),
            QueueDuplicatePlanner.removalIndices(
                listOf(1L, 1L), currentIndex = 1,
            ),
        )
        assertEquals(
            emptyList<Int>(),
            QueueDuplicatePlanner.removalIndices(
                emptyList(), currentIndex = 0,
            ),
        )
        assertTrue(
            QueueDuplicatePlanner.upcomingCounts(
                listOf(1L, 1L), currentIndex = 5,
            ).isEmpty(),
        )
    }

    // ---- Orphan deleted keys: backfill, never purge ----

    private fun stone(
        title: String,
        artist: String = "ali",
        category: ContentCategory? = ContentCategory.SONGS,
    ): AiTombstone = AiTombstone(
        titleKey = title,
        artistKey = artist,
        durationSec = 0L,
        atMs = 1_000L,
        category = category,
    )

    @Test
    fun orphanKeyIsOneNoTombstoneClaims() {
        val keys = setOf(
            "SONGS|dil|ali",
            "SONGS|geet|ali",
        )
        val orphans = AiIndexPolicy.orphanDeletedKeys(
            keys, listOf(stone("dil")),
        )
        assertEquals(setOf("SONGS|geet|ali"), orphans)
    }

    @Test
    fun backfillCreatesScopedStoneAndIsIdempotent() {
        val keys = setOf("NAAT|hamd|ali")
        val stones = AiIndexPolicy.backfillTombstones(
            keys, emptyList(), nowMs = 5_000L,
        )
        assertEquals(1, stones.size)
        assertEquals(ContentCategory.NAAT, stones[0].category)
        assertEquals(5_000L, stones[0].atMs)
        // Second run: the backfilled stone claims the key,
        // so nothing more is created and no key is purged.
        assertTrue(
            AiIndexPolicy.backfillTombstones(
                keys, stones, nowMs = 6_000L,
            ).isEmpty(),
        )
        assertTrue(
            AiIndexPolicy.deletedKeyMatchesTombstone(
                "NAAT|hamd|ali", stones[0],
            ),
        )
    }

    @Test
    fun backfillCollapsesKeyFormsIntoOneStone() {
        // The several key forms one delete writes for the
        // same song become one tombstone, not four.
        val keys = setOf(
            "SONGS|dil|ali",
            "SONGS|Dil|Ali",
        )
        val stones = AiIndexPolicy.backfillTombstones(
            keys, emptyList(), nowMs = 5_000L,
        )
        assertEquals(1, stones.size)
    }

    @Test
    fun backfillBlankTitleUsesSymbolBucket() {
        val stones = AiIndexPolicy.backfillTombstones(
            setOf("SONGS||ali"), emptyList(), nowMs = 5_000L,
        )
        assertEquals(1, stones.size)
        assertEquals("__symbol__", stones[0].titleKey)
        assertTrue(
            AiIndexPolicy.deletedKeyMatchesTombstone(
                "SONGS||ali", stones[0],
            ),
        )
    }

    @Test
    fun backfillRespectsCategoryScope() {
        val keys = setOf(
            "SONGS|dil|ali",
            "NAAT|hamd|ali",
        )
        val stones = AiIndexPolicy.backfillTombstones(
            keys, emptyList(),
            category = ContentCategory.NAAT,
            nowMs = 5_000L,
        )
        assertEquals(1, stones.size)
        assertEquals(ContentCategory.NAAT, stones[0].category)
    }

    @Test
    fun unparseableKeyIsLeftAlone() {
        val keys = setOf("BOGUS|dil|ali", "no-separators")
        assertTrue(
            AiIndexPolicy.orphanDeletedKeys(
                keys, emptyList(),
            ).isEmpty(),
        )
        assertTrue(
            AiIndexPolicy.backfillTombstones(
                keys, emptyList(), nowMs = 5_000L,
            ).isEmpty(),
        )
    }

    @Test
    fun legacyStoneClaimsKeyInEveryCategory() {
        val keys = setOf("QAWWALI|dil|ali")
        val orphans = AiIndexPolicy.orphanDeletedKeys(
            keys, listOf(stone("dil", category = null)),
        )
        assertTrue(orphans.isEmpty())
    }

    // ---- Manual low-storage warning ----

    @Test
    fun manualWarnBelow200MbOnly() {
        val mb = 1024L * 1024L
        assertTrue(
            LowStoragePolicy.shouldWarnManual(
                199L * mb, 0L, 1_000L,
            ),
        )
        assertFalse(
            LowStoragePolicy.shouldWarnManual(
                200L * mb, 0L, 1_000L,
            ),
        )
        assertFalse(
            LowStoragePolicy.shouldWarnManual(
                900L * mb, 0L, 1_000L,
            ),
        )
    }

    @Test
    fun manualWarnUnknownSpaceStaysSilent() {
        assertFalse(
            LowStoragePolicy.shouldWarnManual(
                -1L, 0L, 1_000L,
            ),
        )
    }

    @Test
    fun manualWarnBatchWarnsOncePerCooldown() {
        val mb = 1024L * 1024L
        val first = 1_000_000L
        // Same batch, seconds later: no second toast.
        assertFalse(
            LowStoragePolicy.shouldWarnManual(
                100L * mb, first, first + 5_000L,
            ),
        )
        // After the cooldown a fresh manual tap warns.
        assertTrue(
            LowStoragePolicy.shouldWarnManual(
                100L * mb,
                first,
                first +
                    LowStoragePolicy
                        .MANUAL_WARN_COOLDOWN_MS,
            ),
        )
        // Clock before the last warning never re-warns.
        assertFalse(
            LowStoragePolicy.shouldWarnManual(
                100L * mb, first, first - 5_000L,
            ),
        )
    }

    // ---- Missing offer: videoId exclusion + label ----

    @Test
    fun userRemovedVideoExcludedInItsSectionOnly() {
        val removed = setOf(
            "abc123XYZ_-" to ContentCategory.NAAT,
        )
        assertTrue(
            AiRemovedVideoPolicy.isUserRemoved(
                "abc123XYZ_-",
                ContentCategory.NAAT,
                removed,
                emptyList(),
            ),
        )
        assertFalse(
            AiRemovedVideoPolicy.isUserRemoved(
                "abc123XYZ_-",
                ContentCategory.SONGS,
                removed,
                emptyList(),
            ),
        )
    }

    @Test
    fun dismissedReviewVideoExcludedScopedAndUnscoped() {
        assertTrue(
            AiRemovedVideoPolicy.isUserRemoved(
                "vid12345678",
                ContentCategory.SONGS,
                emptySet(),
                listOf("vid12345678|SONGS"),
            ),
        )
        assertFalse(
            AiRemovedVideoPolicy.isUserRemoved(
                "vid12345678",
                ContentCategory.NAAT,
                emptySet(),
                listOf("vid12345678|SONGS"),
            ),
        )
        assertTrue(
            AiRemovedVideoPolicy.isUserRemoved(
                "vid12345678",
                ContentCategory.NAAT,
                emptySet(),
                listOf("vid12345678"),
            ),
        )
    }

    @Test
    fun blankVideoIdNeverExcluded() {
        assertFalse(
            AiRemovedVideoPolicy.isUserRemoved(
                "  ",
                ContentCategory.SONGS,
                setOf("" to ContentCategory.SONGS),
                listOf(""),
            ),
        )
    }

    @Test
    fun labelFallsBackTitleUploaderVideoId() {
        assertEquals(
            "Dil",
            AiRemovedVideoPolicy.label(
                " Dil ", "Ali", "vid12345678",
            ),
        )
        assertEquals(
            "Ali",
            AiRemovedVideoPolicy.label(
                "", " Ali ", "vid12345678",
            ),
        )
        assertEquals(
            "vid12345678",
            AiRemovedVideoPolicy.label(
                " ", "", "vid12345678",
            ),
        )
    }
}
