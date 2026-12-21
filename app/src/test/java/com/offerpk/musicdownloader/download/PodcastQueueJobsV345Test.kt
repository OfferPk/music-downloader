package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.diagnostics.DiagnosticsReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PodcastQueueJobsV345Test {

    private fun episode(
        id: String,
        status: PodcastDownloadStatus,
        title: String = "Episode $id",
        show: String = "Show $id",
        progress: Int = -1,
        autoWifiOnly: Boolean = false,
    ) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = title,
        show = show,
        status = status,
        progressPercent = progress,
        autoWifiOnly = autoWifiOnly,
    )

    @Test
    fun queuedAndEveryHeldGateShowInSavedOrderWithPosition() {
        val jobs = PodcastQueueJobs.fromEpisodes(
            listOf(
                episode("a", PodcastDownloadStatus.QUEUED),
                episode("b", PodcastDownloadStatus.WAITING_WIFI),
                episode("c", PodcastDownloadStatus.WAITING_BUDGET),
                episode("d", PodcastDownloadStatus.WAITING_SCHEDULE),
            ),
        )
        assertEquals(listOf("a", "b", "c", "d"), jobs.map { it.id })
        assertEquals(
            listOf(
                PodcastQueueJobs.Kind.QUEUED,
                PodcastQueueJobs.Kind.WAITING_WIFI,
                PodcastQueueJobs.Kind.WAITING_BUDGET,
                PodcastQueueJobs.Kind.WAITING_SCHEDULE,
            ),
            jobs.map { it.kind },
        )
        assertEquals(listOf(1, 2, 3, 4), jobs.map { it.position })
        val counts = PodcastQueueJobs.counts(jobs)
        assertEquals(1, counts.queued)
        assertEquals(3, counts.waiting)
        assertEquals(4, counts.total)
        assertEquals(4, counts.unknownSize)
    }

    @Test
    fun anywayOnlyForScheduleHeldNeverWifiOrBudget() {
        val jobs = PodcastQueueJobs.fromEpisodes(
            listOf(
                episode("w", PodcastDownloadStatus.WAITING_WIFI),
                episode("b", PodcastDownloadStatus.WAITING_BUDGET),
                episode("s", PodcastDownloadStatus.WAITING_SCHEDULE),
                episode("q", PodcastDownloadStatus.QUEUED),
            ),
        )
        assertEquals(
            listOf(false, false, true, false),
            jobs.map { it.canDownloadNowAnyway },
        )
        assertTrue(jobs.all { it.canCancel })
        assertTrue(jobs.none { it.canRetry })
    }

    @Test
    fun downloadingProgressClampedAndFailedRetryable() {
        val jobs = PodcastQueueJobs.fromEpisodes(
            listOf(
                episode(
                    "a", PodcastDownloadStatus.DOWNLOADING,
                    progress = 140,
                ),
                episode("f", PodcastDownloadStatus.FAILED),
            ),
        )
        assertEquals(100, jobs[0].progressPercent)
        assertNull(jobs[0].position)
        assertTrue(jobs[0].canCancel)
        assertFalse(jobs[0].canRetry)
        assertEquals(-1, jobs[1].progressPercent)
        assertTrue(jobs[1].canRetry)
        assertFalse(jobs[1].canCancel)
        val counts = PodcastQueueJobs.counts(jobs)
        assertEquals(1, counts.downloading)
        assertEquals(1, counts.failed)
        // A failed episode is not about to use data.
        assertEquals(1, counts.unknownSize)
    }

    @Test
    fun nonWorkDuplicateAndBlankRowsGetNoCard() {
        val jobs = PodcastQueueJobs.fromEpisodes(
            listOf(
                episode("a", PodcastDownloadStatus.DOWNLOADED),
                episode("b", PodcastDownloadStatus.NOT_DOWNLOADED),
                episode("c", PodcastDownloadStatus.QUEUED),
                episode("c", PodcastDownloadStatus.WAITING_WIFI),
                episode("", PodcastDownloadStatus.QUEUED),
                episode(
                    "d", PodcastDownloadStatus.QUEUED,
                    title = "", show = "  ",
                ),
            ),
        )
        assertEquals(listOf("c", "d"), jobs.map { it.id })
        assertEquals(
            PodcastQueueJobs.Kind.QUEUED, jobs[0].kind,
        )
        // Blank title falls back to the link, never blank.
        assertEquals(
            "https://www.youtube.com/watch?v=d", jobs[1].title,
        )
        assertEquals("", jobs[1].show)
        assertEquals(0, PodcastQueueJobs.counts(emptyList()).total)
    }

    @Test
    fun positionCountsQueuedAndWaitingAroundDownloading() {
        val jobs = PodcastQueueJobs.fromEpisodes(
            listOf(
                episode("a", PodcastDownloadStatus.QUEUED),
                episode("b", PodcastDownloadStatus.DOWNLOADING),
                episode("c", PodcastDownloadStatus.WAITING_WIFI),
            ),
        )
        assertEquals(listOf("a", "b", "c"), jobs.map { it.id })
        assertEquals(listOf(1, null, 2), jobs.map { it.position })
    }

    @Test
    fun scheduleOverrideKeepsSubscriptionWifiRule() {
        val held = listOf(
            episode(
                "a", PodcastDownloadStatus.WAITING_SCHEDULE,
                autoWifiOnly = true,
            ),
        )
        // Download Now Anyway on metered data: the scheduler
        // is beaten, the Wi-Fi rule is not — it waits honestly.
        val anyway = PodcastEpisodePlanner.enqueue(
            held, "a",
            wifiOnly = false, metered = true,
            scheduleBlocked = false,
            keepAutoWifiOnly = true,
        )
        assertEquals(
            PodcastDownloadStatus.WAITING_WIFI, anyway[0].status,
        )
        assertTrue(anyway[0].autoWifiOnly)
        // And the starter still refuses it on metered data.
        assertNull(
            PodcastEpisodePlanner.nextToDownload(
                anyway,
                wifiOnly = false, metered = true,
                onlyId = "a",
            ),
        )
        // On Wi-Fi the same override queues and may start.
        val onWifi = PodcastEpisodePlanner.enqueue(
            held, "a",
            wifiOnly = false, metered = false,
            scheduleBlocked = false,
            keepAutoWifiOnly = true,
        )
        assertEquals(
            PodcastDownloadStatus.QUEUED, onWifi[0].status,
        )
        assertNotNull(
            PodcastEpisodePlanner.nextToDownload(
                onWifi,
                wifiOnly = false, metered = false,
                onlyId = "a",
            ),
        )
    }

    @Test
    fun plainManualDownloadStillClearsWifiRule() {
        val failed = listOf(
            episode(
                "a", PodcastDownloadStatus.FAILED,
                autoWifiOnly = true,
            ),
        )
        val retried = PodcastEpisodePlanner.enqueue(
            failed, "a", wifiOnly = false, metered = true,
        )
        assertEquals(
            PodcastDownloadStatus.QUEUED, retried[0].status,
        )
        assertFalse(retried[0].autoWifiOnly)
    }

    @Test
    fun retryRespectsWifiGateInsteadOfQueueing() {
        val failed = listOf(
            episode("a", PodcastDownloadStatus.FAILED),
        )
        val retried = PodcastEpisodePlanner.enqueue(
            failed, "a", wifiOnly = true, metered = true,
        )
        assertEquals(
            PodcastDownloadStatus.WAITING_WIFI, retried[0].status,
        )
    }

    @Test
    fun cancelRemovesExactlyOneEpisodeAndIsIdempotent() {
        val episodes = listOf(
            episode("a", PodcastDownloadStatus.DOWNLOADING),
            episode("b", PodcastDownloadStatus.QUEUED),
            episode("c", PodcastDownloadStatus.WAITING_WIFI),
        )
        val cancelled = PodcastEpisodePlanner.dequeue(episodes, "a")
        assertEquals(
            PodcastDownloadStatus.NOT_DOWNLOADED,
            cancelled[0].status,
        )
        assertEquals(PodcastDownloadStatus.QUEUED, cancelled[1].status)
        assertEquals(
            PodcastDownloadStatus.WAITING_WIFI, cancelled[2].status,
        )
        // Double-tap: cancelling again changes nothing.
        assertEquals(
            cancelled,
            PodcastEpisodePlanner.dequeue(cancelled, "a"),
        )
        // Clearing a failed row leaves the rest of the queue.
        val withFailed = listOf(
            episode("f", PodcastDownloadStatus.FAILED),
            episode("b", PodcastDownloadStatus.QUEUED),
        )
        val cleared = PodcastEpisodePlanner.dequeue(withFailed, "f")
        assertEquals(
            PodcastDownloadStatus.NOT_DOWNLOADED, cleared[0].status,
        )
        assertEquals(PodcastDownloadStatus.QUEUED, cleared[1].status)
    }

    @Test
    fun foregroundServiceNotHeldByWifiRuleEpisodeAlone() {
        val heldOnly = listOf(
            episode(
                "a", PodcastDownloadStatus.WAITING_WIFI,
                autoWifiOnly = true,
            ),
        )
        // Global Wi-Fi-only off, metered data: nothing can
        // start, so no foreground service may stay alive.
        assertNull(
            PodcastForegroundPolicy.from(
                heldOnly, wifiBlocked = false, metered = true,
            ),
        )
        // On Wi-Fi it can start, so the service is needed.
        assertNotNull(
            PodcastForegroundPolicy.from(
                heldOnly, wifiBlocked = false, metered = false,
            ),
        )
        // A normal queued episode behind it keeps the service,
        // and is the named next episode.
        val mixed = heldOnly + episode(
            "b", PodcastDownloadStatus.QUEUED, title = "Next one",
        )
        val status = PodcastForegroundPolicy.from(
            mixed, wifiBlocked = false, metered = true,
        )
        assertNotNull(status)
        assertEquals("Next one", status?.title)
        assertEquals(1, status?.waitingWifiCount)
    }

    @Test
    fun diagnosticsCountsIncludePodcastWorkOnlyAsCounts() {
        val counts = DiagnosticsReport.queueCounts(
            listOf("ACTIVE", "QUEUED"),
            heldSaved = 2,
            podcastDownloading = 1,
            podcastQueued = 2,
            podcastWaiting = 3,
            podcastFailed = 4,
        )
        assertEquals(1, counts.podcastDownloading)
        assertEquals(2, counts.podcastQueued)
        assertEquals(3, counts.podcastWaiting)
        assertEquals(4, counts.podcastFailed)
        val clamped = DiagnosticsReport.queueCounts(
            emptyList(), podcastQueued = -5,
        )
        assertEquals(0, clamped.podcastQueued)
    }
}
