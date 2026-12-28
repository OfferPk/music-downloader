package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.diagnostics.DiagnosticsReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.44: held-overflow visibility/control and pair-identity
 * persistence. The same link with two category/snapshot
 * pairs is two jobs everywhere it is saved or retried.
 */
class HeldOverflowV344Test {

    private fun pending(
        owner: String = "facebook",
        url: String = "https://fb/1",
        category: ContentCategory? = null,
        options: String? = null,
    ) = DownloadQueueUx.PendingJob(owner, url, category, options)

    @Test
    fun heldPairVariantsBothPersist() {
        var saved = ""
        saved = DownloadQueueUx.addHeld(
            saved,
            pending(category = ContentCategory.NAAT, options = "AUDIO:BEST"),
        )
        saved = DownloadQueueUx.addHeld(
            saved,
            pending(category = ContentCategory.SONGS, options = "VIDEO:P480"),
        )
        val decoded = DownloadQueueUx.decodePending(saved)
        assertEquals(2, decoded.size)
        assertEquals(ContentCategory.NAAT, decoded[0].category)
        assertEquals("AUDIO:BEST", decoded[0].options)
        assertEquals(ContentCategory.SONGS, decoded[1].category)
        assertEquals("VIDEO:P480", decoded[1].options)
    }

    @Test
    fun heldCompatibleCopiesCollapseToKnownPair() {
        // One ask knows the category, the other knows the
        // snapshot: one download satisfies both.
        var saved = DownloadQueueUx.addHeld(
            "",
            pending(category = ContentCategory.QAWWALI),
        )
        saved = DownloadQueueUx.addHeld(
            saved,
            pending(options = "VIDEO:P720"),
        )
        // Exact repeat and auto copy add nothing.
        saved = DownloadQueueUx.addHeld(
            saved,
            pending(
                category = ContentCategory.QAWWALI,
                options = "VIDEO:P720",
            ),
        )
        saved = DownloadQueueUx.addHeld(saved, pending())
        val decoded = DownloadQueueUx.decodePending(saved)
        assertEquals(1, decoded.size)
        assertEquals(ContentCategory.QAWWALI, decoded[0].category)
        assertEquals("VIDEO:P720", decoded[0].options)
    }

    @Test
    fun removeHeldRemovesOnlyExactPair() {
        var saved = DownloadQueueUx.addHeld(
            "",
            pending(category = ContentCategory.NAAT, options = "AUDIO:BEST"),
        )
        saved = DownloadQueueUx.addHeld(
            saved,
            pending(category = ContentCategory.SONGS, options = "VIDEO:P480"),
        )
        saved = DownloadQueueUx.removeHeld(
            saved,
            pending(category = ContentCategory.NAAT, options = "AUDIO:BEST"),
        )
        val decoded = DownloadQueueUx.decodePending(saved)
        assertEquals(1, decoded.size)
        assertEquals(ContentCategory.SONGS, decoded[0].category)
        // Removing a pair that is not saved changes nothing.
        val unchanged = DownloadQueueUx.removeHeld(
            saved,
            pending(category = ContentCategory.NAAT, options = "AUDIO:BEST"),
        )
        assertEquals(saved, unchanged)
    }

    @Test
    fun takeHeldKeepsOtherOwnersPairVariants() {
        var saved = DownloadQueueUx.addHeld(
            "",
            pending(
                owner = "youtube", url = "https://y/1",
                category = ContentCategory.SONGS,
            ),
        )
        saved = DownloadQueueUx.addHeld(
            saved,
            pending(category = ContentCategory.NAAT, options = "AUDIO:BEST"),
        )
        saved = DownloadQueueUx.addHeld(
            saved,
            pending(category = ContentCategory.SONGS, options = "VIDEO:P480"),
        )
        val (mine, rest) = DownloadQueueUx.takeHeld(saved, "youtube")
        assertEquals(1, mine.size)
        val remaining = DownloadQueueUx.decodePending(rest)
        assertEquals(2, remaining.size)
        assertTrue(remaining.all { it.owner == "facebook" })
    }

    @Test
    fun failedPairVariantsBothPersist() {
        val encoded = DownloadQueueUx.encodeFailed(
            listOf(
                DownloadQueueUx.FailedJob(
                    "facebook", "https://fb/1",
                    ContentCategory.NAAT, "net", "AUDIO:BEST",
                ),
                DownloadQueueUx.FailedJob(
                    "facebook", "https://fb/1",
                    ContentCategory.SONGS, "net", "VIDEO:P480",
                ),
                // Exact duplicate still collapses.
                DownloadQueueUx.FailedJob(
                    "facebook", "https://fb/1",
                    ContentCategory.NAAT, "net", "AUDIO:BEST",
                ),
            ),
        )
        val decoded = DownloadQueueUx.decodeFailed(encoded)
        assertEquals(2, decoded.size)
        assertEquals(ContentCategory.NAAT, decoded[0].category)
        assertEquals(ContentCategory.SONGS, decoded[1].category)
    }

    @Test
    fun retryNowSelectionKeepsBothPairVariants() {
        val naat = DownloadQueueUx.Job(
            "facebook", "https://fb/1",
            DownloadQueue.JobStatus.FAILED,
            ContentCategory.NAAT, "AUDIO:BEST",
        )
        val songs = DownloadQueueUx.Job(
            "facebook", "https://fb/1",
            DownloadQueue.JobStatus.FAILED,
            ContentCategory.SONGS, "VIDEO:P480",
        )
        val other = DownloadQueueUx.Job(
            "tiktok", "https://fb/1",
            DownloadQueue.JobStatus.FAILED,
            ContentCategory.SONGS, "MP3:128",
        )
        val selected = DownloadQueueUx.retryNowSelection(
            listOf(naat, songs, other),
            emptySet(),
        )
        // v4.28: enqueue dedupes by pair, so both pair
        // variants retry now; categories never mix.
        assertEquals(listOf(naat, songs, other), selected)
    }

    @Test
    fun retryNowSelectionSkipsBusyAndBlank() {
        val busyJob = DownloadQueueUx.Job(
            "youtube", "https://y/1",
            DownloadQueue.JobStatus.CANCELLED,
            ContentCategory.SONGS, "MP3:320",
        )
        val blank = DownloadQueueUx.Job(
            "youtube", "",
            DownloadQueue.JobStatus.FAILED,
        )
        val free = DownloadQueueUx.Job(
            "youtube", "https://y/2",
            DownloadQueue.JobStatus.FAILED,
        )
        val selected = DownloadQueueUx.retryNowSelection(
            listOf(busyJob, blank, free),
            setOf("youtube" to "https://y/1"),
        )
        // v4.28: busy filtering is exact-pair at caller;
        // selection itself only drops blanks/dup pairs.
        assertEquals(listOf(busyJob, free), selected)
    }

    @Test
    fun diagnosticsQueueCountsIncludeHeldSaved() {
        val counts = DiagnosticsReport.queueCounts(
            listOf("ACTIVE", "QUEUED", "FAILED"),
            heldSaved = 3,
        )
        assertEquals(1, counts.active)
        assertEquals(1, counts.queued)
        assertEquals(1, counts.failed)
        assertEquals(3, counts.heldSaved)
        // Negative input can never print a negative count.
        assertEquals(
            0,
            DiagnosticsReport.queueCounts(emptyList(), -2).heldSaved,
        )
    }
}
