package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.37 asal gaps, slice A: held store batch + honest
 * cap + corrupt-line notice, notification cancel =
 * current only, drain summary policy, playlist failed
 * rows, queue position + retry countdown, held bulk
 * cancel. Pure rules plus source wiring scans — no
 * engine, no file system writes.
 */
class AsalGapsV437DownloadTest {

    private fun mainSource(rel: String): String {
        val path =
            "src/main/java/com/offerpk/musicdownloader/$rel"
        val candidates = listOf(
            File(path),
            File("app/$path"),
            File("../app/$path"),
        )
        return candidates.firstOrNull { it.exists() }
            ?.readText() ?: error("missing source $path")
    }

    private fun held(
        url: String,
        category: ContentCategory? = ContentCategory.SONGS,
        options: String? = "yt:mp3:320",
        owner: String = "youtube",
    ) = DownloadQueueUx.PendingJob(
        owner = owner,
        url = url,
        category = category,
        options = options,
    )

    // ---- Core 4: held batch + cap ----

    @Test
    fun batchSaveKeepsPairVariantsAndStampsGate() {
        val result = DownloadQueueUx.addHeldBatch(
            "",
            listOf(
                held("https://youtu.be/aaa", ContentCategory.SONGS)
                    .copy(
                        heldGate =
                            DownloadQueueUx.HeldGate.WIFI,
                    ),
                held("https://youtu.be/aaa", ContentCategory.NAAT),
                held("https://youtu.be/bbb", ContentCategory.QAWWALI),
            ),
            nowMs = 5_000L,
        )
        assertEquals(3, result.saved)
        assertEquals(0, result.refused)
        assertEquals(3, result.totalHeld)
        val jobs = DownloadQueueUx.decodePending(result.text)
        assertEquals(3, jobs.size)
        assertEquals(
            DownloadQueueUx.HeldGate.WIFI,
            jobs.first { it.url.endsWith("aaa") &&
                it.category == ContentCategory.SONGS }.heldGate,
        )
        assertTrue(jobs.all { it.heldAtMs == 5_000L })
    }

    @Test
    fun capRefusesNewAsksAndNeverEvictsOld() {
        val saved = DownloadQueueUx.addHeldBatch(
            "",
            listOf(held("https://youtu.be/1"), held("https://youtu.be/2")),
            nowMs = 1_000L,
            cap = 2,
        ).text
        val result = DownloadQueueUx.addHeldBatch(
            saved,
            listOf(held("https://youtu.be/3"), held("https://youtu.be/4")),
            nowMs = 2_000L,
            cap = 2,
        )
        assertEquals(0, result.saved)
        assertEquals(2, result.refused)
        assertEquals(2, result.totalHeld)
        // Old links untouched, refused ones absent.
        val urls = DownloadQueueUx.decodePending(result.text)
            .map { it.url }
        assertEquals(
            listOf("https://youtu.be/1", "https://youtu.be/2"),
            urls,
        )
        assertEquals(
            ShareDownloadOutcome.HELD_REFUSED_FULL,
            result.outcome,
        )
    }

    @Test
    fun capStillMergesAlreadySavedAsk() {
        val saved = DownloadQueueUx.addHeldBatch(
            "",
            listOf(held("https://youtu.be/1")),
            nowMs = 1_000L,
            cap = 1,
        ).text
        // Same pair again at the cap: merges, not refused.
        val again = DownloadQueueUx.addHeldBatch(
            saved,
            listOf(held("https://youtu.be/1")),
            nowMs = 9_000L,
            cap = 1,
        )
        assertEquals(1, again.saved)
        assertEquals(0, again.refused)
        assertEquals(1, again.totalHeld)
        // First held-since kept through the merge.
        assertEquals(
            1_000L,
            DownloadQueueUx.decodePending(again.text)
                .single().heldAtMs,
        )
        // A different category of the same link is a
        // new ask and is refused at the cap.
        val variant = DownloadQueueUx.addHeldBatch(
            saved,
            listOf(
                held(
                    "https://youtu.be/1",
                    ContentCategory.NAAT,
                ),
            ),
            nowMs = 9_000L,
            cap = 1,
        )
        assertEquals(1, variant.refused)
    }

    @Test
    fun overCapLegacyStoreKeepsEverything() {
        // Store already over the cap (saved before it
        // existed): nothing evicted, new asks refused
        // until it drains below the cap.
        val saved = DownloadQueueUx.encodeHeld(
            listOf(
                held("https://youtu.be/1"),
                held("https://youtu.be/2"),
                held("https://youtu.be/3"),
            ),
        )
        val result = DownloadQueueUx.addHeldBatch(
            saved,
            listOf(held("https://youtu.be/4")),
            nowMs = 1_000L,
            cap = 2,
        )
        assertEquals(1, result.refused)
        assertEquals(3, result.totalHeld)
    }

    @Test
    fun batchTakesAsksInOrderUntilCap() {
        val result = DownloadQueueUx.addHeldBatch(
            "",
            (1..5).map { held("https://youtu.be/$it") },
            nowMs = 1_000L,
            cap = 3,
        )
        assertEquals(3, result.saved)
        assertEquals(2, result.refused)
        assertEquals(
            listOf(1, 2, 3).map { "https://youtu.be/$it" },
            DownloadQueueUx.decodePending(result.text)
                .map { it.url },
        )
    }

    @Test
    fun unpersistableAskCountsRefusedNotSaved() {
        val result = DownloadQueueUx.addHeldBatch(
            "",
            listOf(held(""), held("https://youtu.be/ok")),
            nowMs = 1_000L,
        )
        assertEquals(1, result.saved)
        assertEquals(1, result.refused)
    }

    @Test
    fun heldCapIsOneThousand() {
        assertEquals(1000, DownloadQueueUx.MAX_HELD)
    }

    // ---- Core 4: corrupt lines ----

    @Test
    fun corruptLinesNamedValidLinesKept() {
        val saved = listOf(
            "youtube|SONGS|https://youtu.be/good",
            "spotify|SONGS|https://example.com/x",
            "youtube|BOGUS|https://youtu.be/badcat",
            "youtube|SONGS|",
            "",
            "   ",
            "v2|youtube|NAAT|yt:mp3:320|https://youtu.be/good2",
            // Exact duplicate: valid, collapses, not corrupt.
            "youtube|SONGS|https://youtu.be/good",
        ).joinToString("\n")
        val decoded =
            DownloadQueueUx.decodePendingWithReport(saved)
        assertEquals(2, decoded.jobs.size)
        assertEquals(3, decoded.corruptLines.size)
        assertTrue(
            decoded.corruptLines.any { it.startsWith("spotify|") },
        )
    }

    @Test
    fun corruptNoticeNeverDoubleCountsSameText() {
        val lines = listOf("bad|line|one", "bad|line|two")
        var notice = DownloadQueueUx.mergeCorruptNotice(
            DownloadQueueUx.CorruptNotice(), lines,
        )
        assertEquals(2, notice.count)
        // Decoding the same saved text again: no recount.
        notice = DownloadQueueUx.mergeCorruptNotice(notice, lines)
        assertEquals(2, notice.count)
        // Dismiss keeps seen keys: same lines stay quiet,
        // a new corrupt line counts fresh.
        notice = notice.copy(count = 0)
        notice = DownloadQueueUx.mergeCorruptNotice(notice, lines)
        assertEquals(0, notice.count)
        notice = DownloadQueueUx.mergeCorruptNotice(
            notice, listOf("bad|line|three"),
        )
        assertEquals(1, notice.count)
    }

    @Test
    fun corruptKeyStableAndLineFree() {
        val key = DownloadQueueUx.corruptLineKey("x|y|https://a.b/c")
        assertEquals(
            key,
            DownloadQueueUx.corruptLineKey("x|y|https://a.b/c"),
        )
        assertFalse(key.contains("https"))
        assertEquals(16, key.length)
    }

    // ---- Core 5: cancel current only (wiring) ----

    @Test
    fun notificationCancelIsCurrentOnly() {
        val service = mainSource("download/DownloadService.kt")
        // v4.43 Core 4 supersedes cancelActiveAll:
        // the notification names the exact job.
        assertTrue(service.contains("DownloadQueue.cancelActiveExact(identity)"))
        assertFalse(service.contains("DownloadQueue.cancelAll()"))
        assertFalse(
            service.contains("cancelAllPodcastDownloads()"),
        )
        assertTrue(service.contains("cancelActiveEpisodeExact(namedId!!)"))
        assertTrue(service.contains("R.string.notif_cancel_current"))
        assertTrue(
            service.contains(
                "R.string.notif_cancel_podcast_current",
            ),
        )
        val queue = mainSource("download/DownloadQueue.kt")
        // cancelActiveAll touches active tasks only.
        val body = queue.substringAfter("fun cancelActiveAll()")
            .substringBefore("    // ---- Session summary")
        assertTrue(body.contains("activeTasks.toList()"))
        assertFalse(body.contains("pending"))
        assertFalse(body.contains("retryWaiting"))
    }

    @Test
    fun heldRefusedDrainKeepsLine() {
        assertEquals(
            DownloadQueueUx.HeldDrainAction.KEEP_HELD,
            DownloadQueueUx.heldDrainAction(
                ShareDownloadOutcome.HELD_REFUSED_FULL,
            ),
        )
    }

    // ---- Core 6: summary policy ----

    @Test
    fun summaryPostsOnlyWhenAwayAndSomethingFinished() {
        val policy = DownloadSummaryPolicy
        assertTrue(
            policy.shouldPost(
                DownloadSummaryPolicy.SessionCounts(done = 3, failed = 1),
                appForeground = false,
            ),
        )
        assertTrue(
            policy.shouldPost(
                DownloadSummaryPolicy.SessionCounts(failed = 2),
                appForeground = false,
            ),
        )
        // Foreground: user already sees the truth.
        assertFalse(
            policy.shouldPost(
                DownloadSummaryPolicy.SessionCounts(done = 3),
                appForeground = true,
            ),
        )
        // Cancelled everything: no nag.
        assertFalse(
            policy.shouldPost(
                DownloadSummaryPolicy.SessionCounts(cancelled = 5),
                appForeground = false,
            ),
        )
        assertFalse(
            policy.shouldPost(
                DownloadSummaryPolicy.SessionCounts(),
                appForeground = false,
            ),
        )
        // Finished some, then cancelled the rest: posts
        // with truthful counts.
        assertTrue(
            policy.shouldPost(
                DownloadSummaryPolicy.SessionCounts(done = 2, cancelled = 4),
                appForeground = false,
            ),
        )
    }

    @Test
    fun summaryWiringCoalescedAndConsumed() {
        val service = mainSource("download/DownloadService.kt")
        assertTrue(service.contains("SUMMARY_NOTIFICATION_ID = 2002"))
        assertTrue(service.contains("consumeSessionCounts()"))
        assertTrue(service.contains("AppForeground.isForeground"))
        val queue = mainSource("download/DownloadQueue.kt")
        assertTrue(queue.contains("fun consumeSessionCounts()"))
        assertTrue(queue.contains("sessionFailedPairs"))
    }

    // ---- Core 7: playlist failed rows (wiring) ----

    @Test
    fun playlistFailuresBecomeHistoryRows() {
        val engine = mainSource("download/DownloadEngine.kt")
        assertTrue(engine.contains("recordEntryFailure("))
        assertTrue(
            engine.contains("DownloadQueue.addFailedHistoryRows("),
        )
        // Own category/options/label ride the row.
        val recorder = engine
            .substringAfter("fun recordEntryFailure(")
            .substringBefore("entries.forEachIndexed")
        assertTrue(recorder.contains("category = category"))
        assertTrue(recorder.contains("options = snapshot.encode()"))
        assertTrue(recorder.contains("entry.title.ifBlank"))
        // Gate-held remainder is one batch save with the
        // gate reason; refused count reaches the summary.
        assertTrue(engine.contains("saveHeldLinks("))
        assertTrue(engine.contains("entries.drop(index + 1)"))
        assertTrue(
            engine.contains(
                "R.string.playlist_summary_held_refused",
            ),
        )
        val queue = mainSource("download/DownloadQueue.kt")
        val rows = queue.substringAfter("fun addFailedHistoryRows(")
            .substringBefore("    /**\n     * Drop the history rows")
        assertTrue(rows.contains("trimHistoryLocked()"))
        assertTrue(rows.contains("recordFailedDroppedLocked"))
        assertTrue(rows.contains("publishStatus()"))
    }

    // ---- Enh 1: position + countdown ----

    private fun job(
        status: DownloadQueue.JobStatus,
        retryWaiting: Boolean = false,
        url: String = "https://youtu.be/x",
    ) = DownloadQueueUx.Job(
        owner = "youtube",
        url = url,
        status = status,
        retryWaiting = retryWaiting,
    )

    @Test
    fun queuePositionsNumberOnlyJobsInLine() {
        val positions = DownloadQueueUx.queuePositions(
            listOf(
                job(DownloadQueue.JobStatus.ACTIVE),
                job(DownloadQueue.JobStatus.QUEUED, url = "a"),
                job(
                    DownloadQueue.JobStatus.QUEUED,
                    retryWaiting = true,
                    url = "b",
                ),
                job(DownloadQueue.JobStatus.QUEUED, url = "c"),
                job(DownloadQueue.JobStatus.FAILED, url = "d"),
                job(DownloadQueue.JobStatus.DONE, url = "e"),
            ),
        )
        assertEquals(
            listOf(null, 1, null, 2, null, null),
            positions,
        )
    }

    @Test
    fun retryCountdownTruth() {
        val ux = DownloadQueueUx
        // Unknown retry time: nothing invented.
        assertNull(ux.retryCountdown(nowMs = 1_000L, retryAtMs = 0L))
        assertEquals(
            DownloadQueueUx.RetryCountdown.DueNow,
            ux.retryCountdown(nowMs = 5_000L, retryAtMs = 5_000L),
        )
        assertEquals(
            DownloadQueueUx.RetryCountdown.DueNow,
            ux.retryCountdown(nowMs = 6_000L, retryAtMs = 5_000L),
        )
        // Rounds up: 1ms left still says 1 second.
        assertEquals(
            DownloadQueueUx.RetryCountdown.Seconds(1L),
            ux.retryCountdown(nowMs = 4_999L, retryAtMs = 5_000L),
        )
        assertEquals(
            DownloadQueueUx.RetryCountdown.Seconds(45L),
            ux.retryCountdown(nowMs = 0L, retryAtMs = 45_000L),
        )
        assertEquals(
            DownloadQueueUx.RetryCountdown.MinutesSeconds(2L, 5L),
            ux.retryCountdown(nowMs = 0L, retryAtMs = 125_000L),
        )
    }

    @Test
    fun retryAtMsWiring() {
        val queue = mainSource("download/DownloadQueue.kt")
        assertTrue(queue.contains("task.retryAtMs ="))
        assertTrue(queue.contains("retryAtMs = it.retryAtMs"))
        val screen = mainSource("ui/DownloadsQueueScreen.kt")
        assertTrue(screen.contains("downloads_queue_position"))
        assertTrue(screen.contains("retryCountdown("))
    }

    // ---- Enh 2: held bulk cancel (wiring) ----

    @Test
    fun heldBulkCancelHeldOnlyWithConfirm() {
        val engine = mainSource("download/DownloadEngine.kt")
        val body = engine.substringAfter("fun cancelAllHeldLinks()")
            .substringBefore("    /**\n     * Eject-to-held")
        assertTrue(body.contains("settings.heldDownloads = \"\""))
        assertFalse(body.contains("DownloadQueue.cancel"))
        assertFalse(body.contains("_state.value"))
        val screen = mainSource("ui/DownloadsQueueScreen.kt")
        assertTrue(screen.contains("showCancelHeldConfirm"))
        assertTrue(
            screen.contains("downloads_cancel_all_held_body"),
        )
        assertTrue(screen.contains("onCancelAllHeld()"))
    }

    // ---- Notices wiring ----

    @Test
    fun noticesCountedAtLoadAndDismissible() {
        val engine = mainSource("download/DownloadEngine.kt")
        assertTrue(engine.contains("HeldStoreNotices.init(context)"))
        assertTrue(
            engine.contains("settings.pendingDownloads"),
        )
        assertTrue(engine.contains("recordHeldRefused(result.refused)"))
        val screen = mainSource("ui/DownloadsQueueScreen.kt")
        assertTrue(screen.contains("downloads_corrupt_notice"))
        assertTrue(screen.contains("downloads_held_refused_notice"))
        assertTrue(screen.contains("dismissCorruptNotice()"))
        assertTrue(screen.contains("dismissHeldRefusedNotice()"))
    }
}
