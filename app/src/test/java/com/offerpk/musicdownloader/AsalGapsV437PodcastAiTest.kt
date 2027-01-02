package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiSongEntry
import com.offerpk.musicdownloader.ai.AiSongStatus
import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.ai.GeminiCallGate
import com.offerpk.musicdownloader.ai.GeminiGeneratePolicy
import com.offerpk.musicdownloader.data.AutoBackupPlan
import com.offerpk.musicdownloader.data.AutoBackupStatus
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.PendingAiTagMarksPolicy
import com.offerpk.musicdownloader.download.PodcastDownloadStatus
import com.offerpk.musicdownloader.download.PodcastEpisode
import com.offerpk.musicdownloader.download.PodcastSubscription
import com.offerpk.musicdownloader.download.PodcastSubscriptionPlanner
import com.offerpk.musicdownloader.podcast.PodcastUrduPolicy
import com.offerpk.musicdownloader.ui.AiFailedRetryPolicy
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.37 slice B asal gaps: podcast backlog prefetch,
 * AI FAILED truth, caption-cache LRU, Gemini
 * single-flight/backoff, backup prune + tag-mark truth.
 */
class AsalGapsV437PodcastAiTest {

    private val showA = "https://www.youtube.com/@showA/videos"
    private val showB = "https://www.youtube.com/@showB/videos"

    private fun ep(
        id: String,
        source: String = showA,
        status: PodcastDownloadStatus =
            PodcastDownloadStatus.NOT_DOWNLOADED,
        played: Boolean = false,
        addedAtMs: Long = 0L,
        autoQueued: Boolean = false,
        capHeld: Boolean = false,
    ) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = id,
        status = status,
        played = played,
        addedAtMs = addedAtMs,
        sourceSubscriptionUrl = source,
        autoQueued = autoQueued,
        capHeld = capHeld,
    )

    private fun subs(vararg urls: String) =
        urls.map { PodcastSubscription(url = it) }

    // ---- Core 1: backlog prefetch planner ----

    @Test fun prefetchToggleOffQueuesNothing() {
        val episodes = listOf(ep("a1", addedAtMs = 1))
        assertTrue(
            PodcastSubscriptionPlanner.backlogPrefetchIds(
                episodes, subs(showA),
                enabled = false, existingAutoActive = 0,
            ).isEmpty(),
        )
    }

    @Test fun prefetchPicksOldestUnplayedOnePerShow() {
        val episodes = listOf(
            ep("a-new", addedAtMs = 30),
            ep("a-old", addedAtMs = 10),
            ep("a-mid", addedAtMs = 20),
            ep("b-old", source = showB, addedAtMs = 5),
            ep("b-new", source = showB, addedAtMs = 50),
        )
        assertEquals(
            listOf("b-old", "a-old"),
            PodcastSubscriptionPlanner.backlogPrefetchIds(
                episodes, subs(showA, showB),
                enabled = true, existingAutoActive = 0,
            ),
        )
    }

    @Test fun prefetchSkipsPlayedDownloadedQueuedFailedHeldManual() {
        val episodes = listOf(
            ep("played", played = true, addedAtMs = 1),
            ep(
                "downloaded", addedAtMs = 2,
                status = PodcastDownloadStatus.DOWNLOADED,
            ),
            ep(
                "queued", addedAtMs = 3,
                status = PodcastDownloadStatus.QUEUED,
            ),
            ep(
                "failed", addedAtMs = 4,
                status = PodcastDownloadStatus.FAILED,
            ),
            ep("held", addedAtMs = 5, capHeld = true),
            ep("manual", source = "", addedAtMs = 6),
            ep("unfollowed", source = "other", addedAtMs = 7),
            ep("eligible", addedAtMs = 8),
        )
        assertEquals(
            listOf("eligible"),
            PodcastSubscriptionPlanner.backlogPrefetchIds(
                episodes, subs(showA),
                enabled = true, existingAutoActive = 0,
            ),
        )
    }

    @Test fun prefetchSkipsShowWithAutoAlreadyActive() {
        // v4.58 slice C: the per-show autoMaxQueue
        // choice bounds prefetch — a show at its
        // choice (here 1, one already active) is
        // skipped; the shipped default of 3 would
        // still have room for one more.
        val episodes = listOf(
            ep(
                "a-active", addedAtMs = 1, autoQueued = true,
                status = PodcastDownloadStatus.WAITING_WIFI,
            ),
            ep("a-next", addedAtMs = 2),
            ep("b-next", source = showB, addedAtMs = 3),
        )
        val capped = listOf(
            PodcastSubscription(url = showA, autoMaxQueue = 1),
            PodcastSubscription(url = showB),
        )
        assertEquals(
            listOf("b-next"),
            PodcastSubscriptionPlanner.backlogPrefetchIds(
                episodes, capped,
                enabled = true, existingAutoActive = 1,
            ),
        )
        assertEquals(
            listOf("a-next", "b-next"),
            PodcastSubscriptionPlanner.backlogPrefetchIds(
                episodes, subs(showA, showB),
                enabled = true, existingAutoActive = 1,
            ),
        )
    }

    @Test fun prefetchRespectsFloodCaps() {
        val many = (1..6).map { i ->
            ep(
                "e$i", source = "show$i",
                addedAtMs = i.toLong(),
            )
        }
        val manySubs = (1..6).map {
            PodcastSubscription(url = "show$it")
        }
        // Per-trigger cap 3.
        assertEquals(
            3,
            PodcastSubscriptionPlanner.backlogPrefetchIds(
                many, manySubs,
                enabled = true, existingAutoActive = 0,
            ).size,
        )
        // Global cap room: 9 active -> 1 more.
        assertEquals(
            1,
            PodcastSubscriptionPlanner.backlogPrefetchIds(
                many, manySubs,
                enabled = true, existingAutoActive = 9,
            ).size,
        )
        // Global cap full -> nothing.
        assertTrue(
            PodcastSubscriptionPlanner.backlogPrefetchIds(
                many, manySubs,
                enabled = true, existingAutoActive = 10,
            ).isEmpty(),
        )
    }

    @Test fun capHeldStaleRecognisesPrefetchToggle() {
        val autoOff = PodcastSubscription(
            url = showA, autoDownload = false,
        )
        val autoOn = PodcastSubscription(
            url = showA, autoDownload = true,
        )
        // Prefetch-only show is not stale-cleared.
        assertFalse(
            PodcastSubscriptionPlanner.capHeldStale(
                autoOff, backlogPrefetchEnabled = true,
            ),
        )
        assertTrue(
            PodcastSubscriptionPlanner.capHeldStale(
                autoOff, backlogPrefetchEnabled = false,
            ),
        )
        assertFalse(
            PodcastSubscriptionPlanner.capHeldStale(
                autoOn, backlogPrefetchEnabled = false,
            ),
        )
        assertTrue(
            PodcastSubscriptionPlanner.capHeldStale(
                null, backlogPrefetchEnabled = true,
            ),
        )
    }

    // ---- Core 8: AI FAILED truth ----

    private fun aiEntry(
        status: AiSongStatus = AiSongStatus.FAILED,
        failedReason: String = "",
        reason: String = "chosen because style",
    ) = AiSongEntry(
        videoId = "vid12345678",
        title = "Song",
        artist = "Artist",
        category = ContentCategory.SONGS,
        day = "2026-12-29",
        status = status,
        reason = reason,
        failedReason = failedReason,
    )

    @Test fun legacyFailedJsonLoadsAsUnknown() {
        val legacy = JSONObject()
            .put("videoId", "vid12345678")
            .put("title", "Song")
            .put("artist", "Artist")
            .put("category", ContentCategory.SONGS.name)
            .put("day", "2026-12-20")
            .put("status", "FAILED")
            .put("reason", "chosen because style")
        val entry = AiSongEntry.fromJson(legacy)!!
        assertEquals(
            AiSongEntry.FAILED_UNKNOWN, entry.failedReason,
        )
        // Cause code is never the chosen-reason.
        assertEquals(
            AiSongEntry.FAILED_UNKNOWN,
            AiSongsPolicy.failedReasonCode(entry),
        )
    }

    @Test fun failedReasonRoundTripsAndClearsWhenNotFailed() {
        val failed = aiEntry(
            failedReason = AiSongEntry.FAILED_EXHAUSTED,
        )
        val back = AiSongEntry.fromJson(failed.toJson())!!
        assertEquals(
            AiSongEntry.FAILED_EXHAUSTED, back.failedReason,
        )
        val queued = aiEntry(
            status = AiSongStatus.QUEUED,
            failedReason = AiSongEntry.FAILED_EXHAUSTED,
        )
        assertEquals(
            "",
            AiSongEntry.fromJson(queued.toJson())!!.failedReason,
        )
        assertEquals(
            "",
            queued.toJson().optString("failedReason"),
        )
        // Junk code on a FAILED row reads as unknown.
        assertEquals(
            AiSongEntry.FAILED_UNKNOWN,
            AiSongEntry.sanitizeFailedReason(
                "junk", AiSongStatus.FAILED,
            ),
        )
    }

    @Test fun failAppendedWritesQueueRejected() {
        val entry = aiEntry(status = AiSongStatus.QUEUED)
        val out = AiSongsPolicy.failAppendedEntry(
            listOf(entry), entry,
        )
        assertEquals(AiSongStatus.FAILED, out.single().status)
        assertEquals(
            AiSongEntry.FAILED_QUEUE_REJECTED,
            out.single().failedReason,
        )
    }

    @Test fun retryEntryClearsFailedReason() {
        val retry = AiFailedRetryPolicy.retryEntry(
            aiEntry(
                failedReason =
                AiSongEntry.FAILED_QUEUE_REJECTED,
            ),
            today = "2026-12-29",
        )
        assertEquals(AiSongStatus.QUEUED, retry.status)
        assertEquals("", retry.failedReason)
    }

    @Test fun failedPagingBeyondTwenty() {
        assertEquals(
            20, AiFailedRetryPolicy.visibleCount(45, 1),
        )
        assertEquals(
            40, AiFailedRetryPolicy.visibleCount(45, 2),
        )
        assertEquals(
            45, AiFailedRetryPolicy.visibleCount(45, 3),
        )
        assertTrue(AiFailedRetryPolicy.hasMore(45, 2))
        assertFalse(AiFailedRetryPolicy.hasMore(45, 3))
        assertFalse(AiFailedRetryPolicy.hasMore(20, 1))
        assertEquals(
            0, AiFailedRetryPolicy.visibleCount(0, 1),
        )
    }

    // ---- Core 9: caption cache bounded LRU ----

    private fun folder(
        name: String,
        lastUsedMs: Long,
        own: Boolean = true,
    ) = PodcastUrduPolicy.CaptionCacheFolder(
        name, lastUsedMs, own,
    )

    @Test fun captionCacheEvictsOldestBeyondCap() {
        val folders = (1..55).map {
            folder("vid%08d".format(it), it.toLong())
        }
        val evict = PodcastUrduPolicy.captionCacheEvictions(
            folders, currentVideoId = "vid00000055",
        )
        assertEquals(5, evict.size)
        assertEquals(
            (1..5).map { "vid%08d".format(it) }, evict,
        )
    }

    @Test fun captionCacheKeepsCurrentAndForeign() {
        val folders = listOf(
            folder("current1", 1), // oldest but current
            folder("foreign1", 2, own = false),
            folder("attempt-x-attempt-manual-9", 3),
            folder("not a video id!", 4),
        ) + (1..50).map {
            folder("vid%08d".format(it), 100L + it)
        }
        val evict = PodcastUrduPolicy.captionCacheEvictions(
            folders, currentVideoId = "current1",
        )
        // 51 own folders, cap 50: exactly one eviction,
        // the oldest own non-current; foreign untouched.
        assertEquals(listOf("vid00000001"), evict)
    }

    @Test fun captionCacheUnderCapEvictsNothing() {
        val folders = (1..50).map {
            folder("vid%08d".format(it), it.toLong())
        }
        assertTrue(
            PodcastUrduPolicy.captionCacheEvictions(
                folders, currentVideoId = "vid00000001",
            ).isEmpty(),
        )
    }

    // ---- Core 10: Gemini single-flight + backoff ----

    @Test fun testKeyBlockedDuringBackoff() {
        assertFalse(
            GeminiGeneratePolicy.testKeyAllowed(
                untilMs = 10_000L, nowMs = 5_000L,
            ),
        )
        assertTrue(
            GeminiGeneratePolicy.testKeyAllowed(
                untilMs = 10_000L, nowMs = 10_000L,
            ),
        )
        assertTrue(
            GeminiGeneratePolicy.testKeyAllowed(
                untilMs = 0L, nowMs = 5_000L,
            ),
        )
    }

    @Test fun geminiGateRunsOneCallAtATime() = runBlocking {
        val gate = GeminiCallGate()
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        val hits = AtomicInteger(0)
        val jobs = (1..8).map {
            async {
                gate.withLock {
                    hits.incrementAndGet()
                    val now = active.incrementAndGet()
                    maxActive.updateAndGet { maxOf(it, now) }
                    delay(15)
                    active.decrementAndGet()
                }
            }
        }
        jobs.awaitAll()
        assertEquals(8, hits.get())
        assertEquals(1, maxActive.get())
    }

    @Test fun geminiGateReleasesOnException() = runBlocking {
        val gate = GeminiCallGate()
        runCatching {
            gate.withLock { error("boom") }
        }
        assertEquals("ok", gate.withLock { "ok" })
    }

    // ---- Backup truth ----

    @Test fun pruneOutcomeRidesInStatus() {
        val status = AutoBackupPlan.successStatusWithPrune(
            AutoBackupPlan.PruneOutcome(pruned = 2, failures = 1),
        )
        assertEquals(
            AutoBackupStatus.SUCCESS,
            AutoBackupPlan.parseStatus(status),
        )
        assertEquals(
            AutoBackupPlan.PruneOutcome(2, 1),
            AutoBackupPlan.pruneOutcomeFromStatus(status),
        )
        // Legacy plain SUCCESS: no outcome claimed.
        assertNull(
            AutoBackupPlan.pruneOutcomeFromStatus("SUCCESS"),
        )
        assertEquals(
            AutoBackupStatus.SUCCESS,
            AutoBackupPlan.parseStatus("SUCCESS"),
        )
        assertEquals(
            AutoBackupStatus.FAILED,
            AutoBackupPlan.parseStatus("FAILED"),
        )
        assertNull(
            AutoBackupPlan.pruneOutcomeFromStatus("junk"),
        )
        assertNull(
            AutoBackupPlan.pruneOutcomeFromStatus(
                "SUCCESS:pruned=-1,prune_failed=0",
            ),
        )
    }

    @Test fun tagMarkSummaryLineIsCountsOnly() {
        assertEquals(
            "ai_tag_marks requested=3 stored=5 write=ok",
            PendingAiTagMarksPolicy.addSummaryLine(3, 5, true),
        )
        assertEquals(
            "ai_tag_marks requested=3 stored=2 write=failed",
            PendingAiTagMarksPolicy.addSummaryLine(3, 2, false),
        )
    }
}
