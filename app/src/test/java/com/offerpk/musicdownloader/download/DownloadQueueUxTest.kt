package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.download.DownloadQueue.JobStatus
import com.offerpk.musicdownloader.download.DownloadQueueUx.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadQueueUxTest {

    private fun job(
        owner: String = "youtube",
        url: String,
        status: JobStatus,
        percent: Float = -1f,
        bytes: Long = 0L,
    ) = Job(owner, url, status, percent = percent, downloadedBytes = bytes)

    @Test
    fun estimateNeedsRealProgress() {
        assertNull(DownloadQueueUx.estimateTotalBytes(0L, 50f))
        assertNull(DownloadQueueUx.estimateTotalBytes(1_000L, -1f))
        assertNull(DownloadQueueUx.estimateTotalBytes(1_000L, 0f))
        // First-tick noise must not become a wild estimate.
        assertNull(DownloadQueueUx.estimateTotalBytes(1_000L, 0.1f))
        assertNull(DownloadQueueUx.estimateTotalBytes(1_000L, Float.NaN))
        assertEquals(2_000L, DownloadQueueUx.estimateTotalBytes(1_000L, 50f))
        assertEquals(4_000L, DownloadQueueUx.estimateTotalBytes(1_000L, 25f))
        assertEquals(1_000L, DownloadQueueUx.estimateTotalBytes(1_000L, 100f))
        assertEquals(1_000L, DownloadQueueUx.estimateTotalBytes(1_000L, 140f))
    }

    @Test
    fun summaryCountsOnlyActiveBytesAndMarksQueuedUnknown() {
        val summary = DownloadQueueUx.summarize(
            listOf(
                job(url = "a", status = JobStatus.ACTIVE, percent = 50f, bytes = 1_000L),
                // Queued rows share the engine state; their bytes
                // would double-count the active job, so they are
                // unknown-size only.
                job(url = "b", status = JobStatus.QUEUED, percent = 50f, bytes = 1_000L),
                job(url = "c", status = JobStatus.ACTIVE, percent = -1f, bytes = 0L),
                job(url = "d", status = JobStatus.FAILED),
                job(url = "e", status = JobStatus.DONE, percent = 100f, bytes = 9_999L),
            ),
        )
        assertEquals(2, summary.activeCount)
        assertEquals(1, summary.queuedCount)
        assertEquals(1, summary.failedCount)
        assertEquals(1_000L, summary.downloadedBytes)
        assertEquals(2_000L, summary.estimatedTotalBytes)
        assertEquals(1_000L, summary.estimatedRemainingBytes)
        // 1 queued + 1 active without a percent yet.
        assertEquals(2, summary.unknownSizeCount)
    }

    @Test
    fun summaryEstimateIsNullUntilPercentKnown() {
        val summary = DownloadQueueUx.summarize(
            listOf(job(url = "a", status = JobStatus.QUEUED)),
        )
        assertNull(summary.estimatedTotalBytes)
        assertNull(summary.estimatedRemainingBytes)
        assertEquals(1, summary.unknownSizeCount)
    }

    @Test
    fun failedGroupsDedupeAndSkipBusyOrBlank() {
        val jobs = listOf(
            job(url = "y1", status = JobStatus.FAILED),
            job(url = "y1", status = JobStatus.FAILED),
            job(owner = "tiktok", url = "t1", status = JobStatus.FAILED),
            job(url = "y2", status = JobStatus.FAILED),
            job(url = "y2", status = JobStatus.QUEUED),
            job(url = "", status = JobStatus.FAILED),
            job(owner = "facebook", url = "f1", status = JobStatus.CANCELLED),
            job(url = "y3", status = JobStatus.DONE),
        )
        val groups = DownloadQueueUx.failedGroups(jobs)
        assertEquals(listOf("youtube", "tiktok"), groups.keys.toList())
        assertEquals(listOf("y1"), groups.getValue("youtube").map { it.url })
        assertEquals(listOf("t1"), groups.getValue("tiktok").map { it.url })
        assertEquals(
            listOf("y1", "t1"),
            DownloadQueueUx.retryableFailed(jobs).map { it.url },
        )
    }

    @Test
    fun failedGroupsKeepSameLinkPairVariants() {
        // v3.39: one link failed as Naat/Audio and as
        // Songs/Video-480 is two jobs; exact duplicates of
        // one pair still collapse to one.
        val naatAudio = Job(
            "facebook", "f1", JobStatus.FAILED,
            category = ContentCategory.NAAT,
            options = "AUDIO:P480",
        )
        val songsVideo = Job(
            "facebook", "f1", JobStatus.FAILED,
            category = ContentCategory.SONGS,
            options = "VIDEO:P480",
        )
        val groups = DownloadQueueUx.failedGroups(
            listOf(naatAudio, songsVideo, naatAudio.copy()),
        )
        assertEquals(
            listOf(naatAudio, songsVideo),
            groups.getValue("facebook"),
        )
        // v4.28: a live null-category copy is a different
        // pair; both failed pair variants stay retryable.
        val busy = DownloadQueueUx.failedGroups(
            listOf(
                naatAudio, songsVideo,
                Job("facebook", "f1", JobStatus.QUEUED),
            ),
        )
        assertEquals(
            listOf(naatAudio, songsVideo),
            busy.getValue("facebook"),
        )
    }

    @Test
    fun pendingRoundTripKeepsCategoryAndDedupes() {
        val encoded = DownloadQueueUx.encodePending(
            listOf(
                DownloadQueueUx.PendingJob("youtube", "https://y/1", ContentCategory.NAAT),
                DownloadQueueUx.PendingJob("youtube", "https://y/1", ContentCategory.NAAT),
                DownloadQueueUx.PendingJob("tiktok", "https://t/1"),
                DownloadQueueUx.PendingJob("facebook", ""),
            ),
        )
        assertEquals(
            "youtube|NAAT|https://y/1\ntiktok||https://t/1",
            encoded,
        )
        val decoded = DownloadQueueUx.decodePending(encoded)
        assertEquals(2, decoded.size)
        assertEquals(ContentCategory.NAAT, decoded[0].category)
        assertNull(decoded[1].category)
    }

    @Test
    fun pendingDecodeStillReadsLegacyLines() {
        // Pre-category format and a URL containing a pipe both
        // survive an upgrade exactly as before.
        val decoded = DownloadQueueUx.decodePending(
            "youtube|https://y/1\nfacebook|https://f/1|x\n\nbrokenline",
        )
        assertEquals(2, decoded.size)
        assertEquals("https://y/1", decoded[0].url)
        assertNull(decoded[0].category)
        assertEquals("https://f/1|x", decoded[1].url)
    }

    @Test
    fun pendingDuplicateKeepsExplicitCategory() {
        // Same link queued twice, once auto-classify and once
        // with a chip choice: the category must not be the copy
        // that dedupe drops (v2.95), in either order.
        val autoFirst = DownloadQueueUx.encodePending(
            listOf(
                DownloadQueueUx.PendingJob("youtube", "https://y/1"),
                DownloadQueueUx.PendingJob(
                    "youtube", "https://y/1", ContentCategory.QAWWALI,
                ),
            ),
        )
        assertEquals("youtube|QAWWALI|https://y/1", autoFirst)
        val chipFirst = DownloadQueueUx.encodePending(
            listOf(
                DownloadQueueUx.PendingJob(
                    "youtube", "https://y/1", ContentCategory.QAWWALI,
                ),
                DownloadQueueUx.PendingJob("youtube", "https://y/1"),
            ),
        )
        assertEquals("youtube|QAWWALI|https://y/1", chipFirst)
    }

    @Test
    fun pendingDecodeDropsBlankOwnerLinesOnly() {
        val decoded = DownloadQueueUx.decodePending(
            "|NAAT|https://y/orphan\nyoutube|SONGS|https://y/1",
        )
        assertEquals(1, decoded.size)
        assertEquals("https://y/1", decoded[0].url)
    }

    @Test
    fun heldOverflowAccumulatesAndDedupes() {
        var saved = ""
        saved = DownloadQueueUx.addHeld(
            saved,
            DownloadQueueUx.PendingJob(
                "youtube", "https://y/1", ContentCategory.NAAT,
            ),
        )
        saved = DownloadQueueUx.addHeld(
            saved,
            DownloadQueueUx.PendingJob("youtube", "https://y/2"),
        )
        // Same link again: still one line, category kept.
        saved = DownloadQueueUx.addHeld(
            saved,
            DownloadQueueUx.PendingJob("youtube", "https://y/1"),
        )
        val decoded = DownloadQueueUx.decodePending(saved)
        assertEquals(2, decoded.size)
        assertEquals(ContentCategory.NAAT, decoded[0].category)
    }

    @Test
    fun takeHeldSplitsByOwnerAndKeepsTheRest() {
        val saved = DownloadQueueUx.encodePending(
            listOf(
                DownloadQueueUx.PendingJob("youtube", "https://y/1"),
                DownloadQueueUx.PendingJob(
                    "tiktok", "https://t/1", ContentCategory.SONGS,
                ),
                DownloadQueueUx.PendingJob("youtube", "https://y/2"),
            ),
        )
        val (mine, rest) = DownloadQueueUx.takeHeld(saved, "youtube")
        assertEquals(
            listOf("https://y/1", "https://y/2"),
            mine.map { it.url },
        )
        val remaining = DownloadQueueUx.decodePending(rest)
        assertEquals(1, remaining.size)
        assertEquals("tiktok", remaining[0].owner)
        assertEquals(ContentCategory.SONGS, remaining[0].category)
        // Taking an owner with nothing saved changes nothing.
        val (none, unchanged) =
            DownloadQueueUx.takeHeld(saved, "facebook")
        assertEquals(0, none.size)
        assertEquals(saved, unchanged)
    }

    @Test
    fun failedRoundTripKeepsOwnerCategoryUrlAndMessage() {
        val encoded = DownloadQueueUx.encodeFailed(
            listOf(
                DownloadQueueUx.FailedJob(
                    "youtube", "https://y/1|pipe",
                    ContentCategory.NAAT, "Net band | dobara try\nkaro",
                ),
                DownloadQueueUx.FailedJob("tiktok", "https://t/1"),
                // Duplicate and blank rows never persist twice.
                DownloadQueueUx.FailedJob("tiktok", "https://t/1"),
                DownloadQueueUx.FailedJob("facebook", ""),
            ),
        )
        val decoded = DownloadQueueUx.decodeFailed(encoded)
        assertEquals(2, decoded.size)
        assertEquals("youtube", decoded[0].owner)
        assertEquals("https://y/1|pipe", decoded[0].url)
        assertEquals(ContentCategory.NAAT, decoded[0].category)
        assertEquals("Net band / dobara try karo", decoded[0].message)
        assertNull(decoded[1].category)
        assertEquals("", decoded[1].message)
    }

    @Test
    fun pendingOptionsSnapshotRoundTripsAndLegacyUnchanged() {
        val encoded = DownloadQueueUx.encodePending(
            listOf(
                DownloadQueueUx.PendingJob(
                    "facebook", "https://fb/1|pipe",
                    ContentCategory.NAAT, "AUDIO:P480",
                ),
                DownloadQueueUx.PendingJob(
                    "youtube", "https://y/1",
                    ContentCategory.SONGS,
                ),
            ),
        )
        // Plain lines stay byte-identical to the old format.
        assertTrue(
            encoded.lines().contains(
                "youtube|SONGS|https://y/1",
            ),
        )
        val decoded = DownloadQueueUx.decodePending(encoded)
        assertEquals(2, decoded.size)
        assertEquals("https://fb/1|pipe", decoded[0].url)
        assertEquals(ContentCategory.NAAT, decoded[0].category)
        assertEquals("AUDIO:P480", decoded[0].options)
        assertNull(decoded[1].options)
        // A line saved by an older version still restores.
        val legacy = DownloadQueueUx.decodePending(
            "facebook|QAWWALI|https://fb/old",
        )
        assertEquals(1, legacy.size)
        assertNull(legacy[0].options)
    }

    @Test
    fun pendingDuplicateKeepsCategoryOptionsPairWhole() {
        // v4.02: different explicit sections are two asks;
        // each pair stays whole, neither overwrites other.
        for (jobs in listOf(
            listOf(
                DownloadQueueUx.PendingJob(
                    "facebook", "https://fb/1",
                    ContentCategory.NAAT,
                ),
                DownloadQueueUx.PendingJob(
                    "facebook", "https://fb/1",
                    ContentCategory.QAWWALI, "VIDEO:P720",
                ),
            ),
            listOf(
                DownloadQueueUx.PendingJob(
                    "facebook", "https://fb/1",
                    ContentCategory.QAWWALI, "VIDEO:P720",
                ),
                DownloadQueueUx.PendingJob(
                    "facebook", "https://fb/1",
                    ContentCategory.NAAT,
                ),
            ),
        )) {
            val decoded = DownloadQueueUx.decodePending(
                DownloadQueueUx.encodePending(jobs),
            )
            assertEquals(2, decoded.size)
            assertEquals(
                setOf(
                    ContentCategory.NAAT to null,
                    ContentCategory.QAWWALI to "VIDEO:P720",
                ),
                decoded.map { it.category to it.options }.toSet(),
            )
        }
        // Equal halves never cross-pair: both whole copies stay.
        val tied = DownloadQueueUx.decodePending(
            DownloadQueueUx.encodePending(
                listOf(
                    DownloadQueueUx.PendingJob(
                        "facebook", "https://fb/1",
                        ContentCategory.NAAT,
                    ),
                    DownloadQueueUx.PendingJob(
                        "facebook", "https://fb/1",
                        null, "VIDEO:P720",
                    ),
                ),
            ),
        )
        assertEquals(2, tied.size)
        assertEquals(
            setOf(
                ContentCategory.NAAT to null,
                null to "VIDEO:P720",
            ),
            tied.map { it.category to it.options }.toSet(),
        )
    }

    @Test
    fun heldOptionsSurviveTakeHeld() {
        val saved = DownloadQueueUx.addHeld(
            "",
            DownloadQueueUx.PendingJob(
                "facebook", "https://fb/1",
                ContentCategory.SONGS, "AUDIO:BEST",
            ),
        )
        val (mine, rest) =
            DownloadQueueUx.takeHeld(saved, "facebook")
        assertEquals("", rest)
        assertEquals(1, mine.size)
        assertEquals("AUDIO:BEST", mine[0].options)
        assertEquals(ContentCategory.SONGS, mine[0].category)
    }

    @Test
    fun failedOptionsSnapshotRoundTrips() {
        val encoded = DownloadQueueUx.encodeFailed(
            listOf(
                DownloadQueueUx.FailedJob(
                    "facebook", "https://fb/1|pipe",
                    ContentCategory.QAWWALI, "Net band",
                    "VIDEO:P480",
                ),
                DownloadQueueUx.FailedJob(
                    "youtube", "https://y/1",
                ),
            ),
        )
        val decoded = DownloadQueueUx.decodeFailed(encoded)
        assertEquals(2, decoded.size)
        assertEquals("https://fb/1|pipe", decoded[0].url)
        assertEquals("VIDEO:P480", decoded[0].options)
        assertEquals(
            ContentCategory.QAWWALI, decoded[0].category,
        )
        assertNull(decoded[1].options)
        // Corrupt v2 lines drop, good lines survive.
        val mixed = DownloadQueueUx.decodeFailed(
            "v2|facebook|SONGS\n" + encoded,
        )
        assertEquals(2, mixed.size)
    }

    @Test
    fun failedDecodeDropsCorruptLinesOnly() {
        val decoded = DownloadQueueUx.decodeFailed(
            "broken\n|SONGS|msg|https://y/orphan\n" +
                "youtube|SONGS|msg|https://y/1",
        )
        assertEquals(1, decoded.size)
        assertEquals("https://y/1", decoded[0].url)
    }

    @Test
    fun categoryFilterIsDisplayOnlyAndCountsAddUp() {
        // v4.38: filter hides cards only; podcast never
        // folds into a song category, Auto is its own.
        val cats = listOf(
            ContentCategory.SONGS, ContentCategory.SONGS,
            ContentCategory.NAAT, null,
        )
        val counts = DownloadQueueUx.filterCounts(cats, 3)
        assertEquals(7, counts[DownloadQueueUx.CategoryFilter.ALL])
        assertEquals(2, counts[DownloadQueueUx.CategoryFilter.SONGS])
        assertEquals(1, counts[DownloadQueueUx.CategoryFilter.NAAT])
        assertEquals(0, counts[DownloadQueueUx.CategoryFilter.QAWWALI])
        assertEquals(1, counts[DownloadQueueUx.CategoryFilter.AUTO])
        assertEquals(3, counts[DownloadQueueUx.CategoryFilter.PODCAST])
        assertTrue(
            DownloadQueueUx.matchesFilter(
                DownloadQueueUx.CategoryFilter.ALL, null,
            ),
        )
        assertTrue(
            !DownloadQueueUx.matchesFilter(
                DownloadQueueUx.CategoryFilter.PODCAST,
                ContentCategory.SONGS,
            ),
        )
        assertTrue(
            !DownloadQueueUx.matchesFilter(
                DownloadQueueUx.CategoryFilter.SONGS, null,
            ),
        )
        assertTrue(
            DownloadQueueUx.matchesFilter(
                DownloadQueueUx.CategoryFilter.AUTO, null,
            ),
        )
        assertTrue(
            DownloadQueueUx.matchesPodcastFilter(
                DownloadQueueUx.CategoryFilter.PODCAST,
            ),
        )
        assertTrue(
            !DownloadQueueUx.matchesPodcastFilter(
                DownloadQueueUx.CategoryFilter.NAAT,
            ),
        )
    }

    @Test
    fun moveToFrontHidesAtPositionOne() {
        val queued = Job(
            "youtube", "u", JobStatus.QUEUED,
            ContentCategory.NAAT,
        )
        assertTrue(!DownloadQueueUx.showMoveToFront(queued, 1))
        assertTrue(DownloadQueueUx.showMoveToFront(queued, 2))
        // Unnumbered keeps the old behaviour.
        assertTrue(DownloadQueueUx.showMoveToFront(queued, null))
        val backoff = queued.copy(retryWaiting = true)
        assertTrue(!DownloadQueueUx.showMoveToFront(backoff, 3))
        val active = queued.copy(status = JobStatus.ACTIVE)
        assertTrue(!DownloadQueueUx.showMoveToFront(active, 3))
        // Podcast: first queued hides, later queued shows,
        // waiting/failed never show.
        assertTrue(!DownloadQueueUx.showPodcastMoveToFront(true, 0))
        assertTrue(DownloadQueueUx.showPodcastMoveToFront(true, 1))
        assertTrue(!DownloadQueueUx.showPodcastMoveToFront(false, 2))
    }

    @Test
    fun unknownPercentIsIndeterminateNeverFakeZero() {
        assertEquals(
            DownloadQueueUx.ActiveProgress.INDETERMINATE,
            DownloadQueueUx.activeProgress(-1f),
        )
        assertEquals(
            DownloadQueueUx.ActiveProgress.INDETERMINATE,
            DownloadQueueUx.activeProgress(Float.NaN),
        )
        assertEquals(
            DownloadQueueUx.ActiveProgress.DETERMINATE,
            DownloadQueueUx.activeProgress(0f),
        )
        assertEquals(
            DownloadQueueUx.ActiveProgress.DETERMINATE,
            DownloadQueueUx.activeProgress(140f),
        )
    }
}
