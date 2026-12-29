package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.download.CookiePlatform
import com.offerpk.musicdownloader.download.CookieStore
import com.offerpk.musicdownloader.download.DownloadQueue
import com.offerpk.musicdownloader.download.DownloadQueueUx
import com.offerpk.musicdownloader.download.ShareDownloadOutcome
import com.offerpk.musicdownloader.playback.StreamConnectivityHoldTracker
import com.offerpk.musicdownloader.playback.StreamRecoveryPolicy
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.33 asal gaps (download worker): cookie lease
 * merge-back, stream hold backoff, publishStatus race,
 * pending/failed decode integrity, held-drain
 * loss/duplicate, notification truth.
 */
class AsalGapsV433DownloadTest {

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

    // ---- 1. Cookie lease merge-back ----

    private val nowSec = 1_700_000_000L
    private val future = nowSec + 86_400L

    private fun cookieLine(
        domain: String,
        name: String,
        value: String,
        expiry: Long = future,
        secure: String = "TRUE",
        flag: String = "TRUE",
        path: String = "/",
    ): String = listOf(
        domain, flag, path, secure,
        expiry.toString(), name, value,
    ).joinToString("\t")

    private val mainStore = "# Netscape HTTP Cookie File\n" +
        cookieLine(".youtube.com", "SID", "old") + "\n" +
        cookieLine(".facebook.com", "c_user", "fb1") + "\n"

    private fun merge(
        leaseText: String,
        platform: CookiePlatform = CookiePlatform.YOUTUBE,
        leaseGeneration: Long = 3L,
        currentGeneration: Long = 3L,
    ): String? = CookieStore.mergeLeaseLines(
        mainText = mainStore,
        leaseText = leaseText,
        platform = platform,
        leaseGeneration = leaseGeneration,
        currentGeneration = currentGeneration,
        nowSec = nowSec,
    )

    @Test
    fun leaseRotatedLineReplacesSameIdentity() {
        val merged = merge(
            "# Netscape HTTP Cookie File\n" +
                cookieLine(".youtube.com", "SID", "rotated") +
                "\n",
        )
        assertNotNull(merged)
        assertTrue(merged!!.contains("\tSID\trotated"))
        assertFalse(merged.contains("\tSID\told"))
        // Other platform's store line is untouched.
        assertTrue(merged.contains("\tc_user\tfb1"))
        // Header is not duplicated by the lease copy.
        assertEquals(
            1,
            merged.lines().count {
                it.startsWith("# Netscape")
            },
        )
    }

    @Test
    fun leaseNewIdentityAppends() {
        val merged = merge(
            cookieLine(".youtube.com", "VISITOR", "v1") + "\n",
        )
        assertNotNull(merged)
        assertTrue(merged!!.contains("\tSID\told"))
        assertTrue(merged.contains("\tVISITOR\tv1"))
    }

    @Test
    fun leaseCrossPlatformLineNeverMerges() {
        // A facebook.com line inside a YouTube lease is
        // dropped, even with a fresh value.
        assertNull(
            merge(
                cookieLine(".facebook.com", "c_user", "evil") +
                    "\n",
            ),
        )
        assertNull(
            merge(
                cookieLine(".tiktok.com", "sessionid", "x") +
                    "\n",
            ),
        )
    }

    @Test
    fun leaseGoogleNameAllowlistStillApplies() {
        val merged = merge(
            cookieLine(".google.com", "SID", "gsid") + "\n" +
                cookieLine(".google.com", "NID", "gmailish") +
                "\n",
        )
        assertNotNull(merged)
        assertTrue(merged!!.contains("\tSID\tgsid"))
        assertFalse(merged.contains("NID"))
        assertFalse(merged.contains("gmailish"))
    }

    @Test
    fun leaseExpiredAndInsecureLinesDrop() {
        assertNull(
            merge(
                cookieLine(
                    ".youtube.com", "SID", "stale",
                    expiry = nowSec - 10L,
                ) + "\n",
            ),
        )
        assertNull(
            merge(
                cookieLine(
                    ".youtube.com", "SID", "plain",
                    secure = "FALSE",
                ) + "\n",
            ),
        )
        // Session cookie (expiry 0) is live and merges.
        assertNotNull(
            merge(
                cookieLine(
                    ".youtube.com", "SID", "session",
                    expiry = 0L,
                ) + "\n",
            ),
        )
    }

    @Test
    fun leaseGenerationChangeSkipsMerge() {
        // Clear/re-import moved the store generation:
        // the old lease must not resurrect its lines.
        assertNull(
            merge(
                cookieLine(".youtube.com", "SID", "rotated") +
                    "\n",
                leaseGeneration = 3L,
                currentGeneration = 4L,
            ),
        )
    }

    @Test
    fun leaseIdenticalJarWritesNothing() {
        assertNull(
            merge(
                cookieLine(".youtube.com", "SID", "old") +
                    "\n",
            ),
        )
    }

    @Test
    fun leaseFileNamePlatformRoundTrips() {
        for (platform in CookiePlatform.entries) {
            assertEquals(
                platform,
                CookieStore.platformFromLeaseFileName(
                    CookieStore.leaseFileName(platform, "abc-1"),
                ),
            )
        }
        assertNull(
            CookieStore.platformFromLeaseFileName(
                "cookies.txt",
            ),
        )
        assertNull(
            CookieStore.platformFromLeaseFileName(
                "cookies-evil-abc.lease",
            ),
        )
    }

    // ---- 2. Radio/stream hold backoff ----

    @Test
    fun holdTicksAreBoundedBackoff() {
        assertEquals(
            listOf(2_000L, 4_000L, 8_000L, 16_000L),
            StreamRecoveryPolicy.CONNECTIVITY_HOLD_TICKS_MS,
        )
        assertEquals(
            StreamRecoveryPolicy
                .CONNECTIVITY_HOLD_TOTAL_CAP_MS,
            StreamRecoveryPolicy
                .CONNECTIVITY_HOLD_TICKS_MS.sum(),
        )
        assertEquals(
            2_000L,
            StreamRecoveryPolicy.connectivityHoldDelayMs(0),
        )
        assertEquals(
            16_000L,
            StreamRecoveryPolicy.connectivityHoldDelayMs(3),
        )
        assertNull(
            StreamRecoveryPolicy.connectivityHoldDelayMs(4),
        )
        assertNull(
            StreamRecoveryPolicy.connectivityHoldDelayMs(-1),
        )
    }

    @Test
    fun holdNetworkCodesOnlyUntilBudgetSpent() {
        for (attempt in 0..3) {
            assertTrue(
                StreamRecoveryPolicy
                    .shouldHoldForConnectivity(
                        2001, "radio:x",
                        playWhenReady = true,
                        attemptIndex = attempt,
                    ),
            )
            assertTrue(
                StreamRecoveryPolicy
                    .shouldHoldForConnectivity(
                        2002, "podcast:x",
                        playWhenReady = true,
                        attemptIndex = attempt,
                    ),
            )
        }
        // Budget spent: surfaces as a plain error.
        assertFalse(
            StreamRecoveryPolicy.shouldHoldForConnectivity(
                2001, "radio:x", true, attemptIndex = 4,
            ),
        )
        // Dead-stream codes never hold, any attempt.
        for (code in listOf(2003, 2004, 2005)) {
            assertFalse(
                StreamRecoveryPolicy
                    .shouldHoldForConnectivity(
                        code, "radio:x", true,
                        attemptIndex = 0,
                    ),
            )
        }
        // Paused stream and library song never hold.
        assertFalse(
            StreamRecoveryPolicy.shouldHoldForConnectivity(
                2001, "radio:x", false, attemptIndex = 0,
            ),
        )
        assertFalse(
            StreamRecoveryPolicy.shouldHoldForConnectivity(
                2001, "123", true, attemptIndex = 0,
            ),
        )
    }

    @Test
    fun holdTrackerCountsTicksPerIncident() {
        val tracker = StreamConnectivityHoldTracker()
        assertEquals(0, tracker.attemptCount("radio:x"))
        assertFalse(tracker.alreadyAttempted("radio:x"))
        tracker.markAttempted("radio:x")
        tracker.markAttempted("radio:x")
        assertEquals(2, tracker.attemptCount("radio:x"))
        assertTrue(tracker.alreadyAttempted("radio:x"))
        // A different media has its own fresh budget.
        assertEquals(0, tracker.attemptCount("radio:y"))
        tracker.markAttempted("radio:y")
        assertEquals(1, tracker.attemptCount("radio:y"))
        assertEquals(0, tracker.attemptCount("radio:x"))
        // READY / pause / track change re-arms.
        tracker.reset()
        assertEquals(0, tracker.attemptCount("radio:y"))
        assertFalse(tracker.alreadyAttempted("radio:y"))
    }

    // ---- 4. Pending/failed decode integrity ----

    @Test
    fun decodePendingDropsUnknownOwnerEveryFormat() {
        val saved = listOf(
            "youtube|SONGS|https://youtu.be/aaa",
            "evil|SONGS|https://example.com/x",
            "v2|instagram|NAAT|opt|https://example.com/y",
            "v3|podcast||opt|1|123|https://example.com/z",
            "facebook|https://facebook.com/v/1",
            "tiktok|QAWWALI|https://tiktok.com/@a/video/1",
        ).joinToString("\n")
        val jobs = DownloadQueueUx.decodePending(saved)
        assertEquals(
            listOf("youtube", "facebook", "tiktok"),
            jobs.map { it.owner },
        )
    }

    @Test
    fun decodePendingPairDedupeKeepsVariants() {
        val saved = listOf(
            "youtube|SONGS|https://youtu.be/aaa",
            // Exact pair duplicate: collapses.
            "youtube|SONGS|https://youtu.be/aaa",
            // Different category: a different job, kept.
            "youtube|NAAT|https://youtu.be/aaa",
            // Different options: a different job, kept.
            "v2|youtube|SONGS|audio|https://youtu.be/aaa",
        ).joinToString("\n")
        val jobs = DownloadQueueUx.decodePending(saved)
        assertEquals(3, jobs.size)
        assertEquals(
            listOf(
                ContentCategory.SONGS,
                ContentCategory.NAAT,
                ContentCategory.SONGS,
            ),
            jobs.map { it.category },
        )
    }

    @Test
    fun decodePendingDedupeGrantWins() {
        val saved = listOf(
            "youtube|SONGS|https://youtu.be/aaa",
            "v3|youtube|SONGS||1|999|https://youtu.be/aaa",
        ).joinToString("\n")
        val jobs = DownloadQueueUx.decodePending(saved)
        assertEquals(1, jobs.size)
        assertTrue(jobs.single().gateOverride)
        assertEquals(999L, jobs.single().gateOverrideAtMs)
    }

    @Test
    fun decodeFailedDropsUnknownOwnerAndDupes() {
        val saved = listOf(
            "youtube|SONGS|boom|https://youtu.be/aaa",
            "youtube|SONGS|boom again|https://youtu.be/aaa",
            "evil|SONGS|boom|https://example.com/x",
            "youtube|NAAT|boom|https://youtu.be/aaa",
            "v4|tiktok|QAWWALI|opt|msg|label|0|0|" +
                "https://tiktok.com/@a/video/1",
            "v2|instagram|SONGS|opt|msg|https://example.com/y",
        ).joinToString("\n")
        val jobs = DownloadQueueUx.decodeFailed(saved)
        assertEquals(3, jobs.size)
        assertEquals(
            listOf("youtube", "youtube", "tiktok"),
            jobs.map { it.owner },
        )
        // First (newest) duplicate row wins.
        assertEquals("boom", jobs.first().message)
        assertEquals(ContentCategory.NAAT, jobs[1].category)
    }

    // ---- 5. Held drain loss + duplicate ----

    @Test
    fun heldDrainActionMapsEveryOutcome() {
        val remove = DownloadQueueUx.HeldDrainAction.REMOVE_HELD
        val keep = DownloadQueueUx.HeldDrainAction.KEEP_HELD
        assertEquals(
            remove,
            DownloadQueueUx.heldDrainAction(
                ShareDownloadOutcome.QUEUED,
            ),
        )
        assertEquals(
            remove,
            DownloadQueueUx.heldDrainAction(
                ShareDownloadOutcome.CHECKING_DUPLICATE,
            ),
        )
        // Exact pair already live: remove, never save
        // back (cancel must not resurrect it).
        assertEquals(
            remove,
            DownloadQueueUx.heldDrainAction(
                ShareDownloadOutcome.ALREADY_QUEUED,
            ),
        )
        for (waiting in listOf(
            ShareDownloadOutcome.WAITING_WIFI,
            ShareDownloadOutcome.WAITING_BUDGET,
            ShareDownloadOutcome.WAITING_SCHEDULE,
        )) {
            assertEquals(
                remove,
                DownloadQueueUx.heldDrainAction(waiting),
            )
        }
        for (kept in listOf(
            ShareDownloadOutcome.HELD_SAVED,
            ShareDownloadOutcome.PAUSED_NOT_SAVED,
            ShareDownloadOutcome.NOT_STARTED,
        )) {
            assertEquals(
                keep,
                DownloadQueueUx.heldDrainAction(kept),
            )
        }
    }

    @Test
    fun heldDrainIsOneByOneNoClearNoSaveBack() {
        val engine = mainSource("download/DownloadEngine.kt")
        val drain = engine.substringAfter(
            "private fun drainHeldLinks()",
        ).substringBefore("private fun isMeteredConnection")
        // No clear-then-submit and no save-back copy.
        assertFalse(drain.contains("takeHeldLinks(OWNER)"))
        assertFalse(drain.contains("saveHeldLink("))
        // Peek, submit one by one, remove only that pair.
        assertTrue(drain.contains("decodePending"))
        assertTrue(drain.contains("heldDrainAction"))
        assertTrue(drain.contains("removeHeldLink(held, spendMark = false)"))
        // Exception keeps this + remaining held lines.
        assertTrue(drain.contains("catch (e: Exception)"))
    }

    // ---- 3 + 6. publishStatus race, notification truth ----

    @Test
    fun statusCountsExcludeShownJob() {
        // Active shown; queued/retry are all behind it.
        assertEquals(
            DownloadQueue.StatusCounts(
                1, 2, 1, DownloadQueue.ShownKind.ACTIVE,
            ),
            DownloadQueue.statusCounts(1, 2, 1),
        )
        // Queued shown does not count itself.
        assertEquals(
            DownloadQueue.StatusCounts(
                0, 1, 1, DownloadQueue.ShownKind.QUEUED,
            ),
            DownloadQueue.statusCounts(0, 2, 1),
        )
        assertEquals(
            DownloadQueue.StatusCounts(
                0, 0, 0, DownloadQueue.ShownKind.QUEUED,
            ),
            DownloadQueue.statusCounts(0, 1, 0),
        )
        // Retry-backoff only: shown waiting, none behind.
        assertEquals(
            DownloadQueue.StatusCounts(
                0, 0, 0, DownloadQueue.ShownKind.RETRY_WAITING,
            ),
            DownloadQueue.statusCounts(0, 0, 1),
        )
        assertEquals(
            DownloadQueue.StatusCounts(
                0, 0, 2, DownloadQueue.ShownKind.RETRY_WAITING,
            ),
            DownloadQueue.statusCounts(0, 0, 3),
        )
        assertNull(DownloadQueue.statusCounts(0, 0, 0))
    }

    @Test
    fun publishStatusAssignsInsideOneLock() {
        val queue = mainSource("download/DownloadQueue.kt")
        val publish = queue.substringAfter(
            "private fun publishStatus()",
        ).substringBefore("private fun persistFailedHistory")
        val lockAt = publish.indexOf("synchronized(lock)")
        val snapshotsAt = publish.indexOf("_snapshots.value =")
        val statusAt = publish.indexOf("_status.value =")
        assertTrue(lockAt >= 0)
        assertTrue(snapshotsAt > lockAt)
        assertTrue(statusAt > snapshotsAt)
        // One lock for build + both assignments.
        assertEquals(
            1,
            publish.split("synchronized(lock)").size - 1,
        )
    }

    @Test
    fun notificationNeverClaimsDownloadingWhileWaiting() {
        val service = mainSource(
            "download/DownloadService.kt",
        )
        assertTrue(service.contains("ShownKind.RETRY_WAITING"))
        assertTrue(service.contains("notif_waiting_to_retry"))
        assertTrue(
            service.contains("notif_retry_waiting_count"),
        )
        assertTrue(service.contains("songsWaitingOnly"))
    }
}
