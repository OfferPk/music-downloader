package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.download.DownloadQueue.JobStatus
import com.offerpk.musicdownloader.download.DownloadQueueUx.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
