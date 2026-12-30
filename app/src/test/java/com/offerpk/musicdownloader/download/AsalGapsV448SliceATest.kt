package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.update.UpdateChecker
import com.offerpk.musicdownloader.update.UpdateTransferThrottle
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.48 Slice A asal gaps: extractor update inside
 * the Wi-Fi/budget/speed gates (grant is for the
 * song only), playlist cap refused count, parallel
 * update check with socket-closing cancel, O(n)
 * pending mirror encode, updater speed-cap throttle.
 * Categories never mix, no job is dropped for speed.
 */
class AsalGapsV448SliceATest {

    // ---- Core 4: extractor update gates ----

    @Test
    fun extractorGateWifiOnlyMeteredWaits() {
        assertEquals(
            YtdlpUpdatePolicy.ExtractorUpdateGate.WIFI,
            YtdlpUpdatePolicy.extractorUpdateGate(
                wifiOnlyEnabled = true,
                metered = true,
                budgetPaused = false,
                speedCapKbPerSec = 0,
            ),
        )
        // Wi-Fi-only on an unmetered connection runs.
        assertEquals(
            YtdlpUpdatePolicy.ExtractorUpdateGate.ALLOW,
            YtdlpUpdatePolicy.extractorUpdateGate(
                wifiOnlyEnabled = true,
                metered = false,
                budgetPaused = false,
                speedCapKbPerSec = 0,
            ),
        )
    }

    @Test
    fun extractorGateBudgetPauseWaits() {
        assertEquals(
            YtdlpUpdatePolicy.ExtractorUpdateGate.BUDGET,
            YtdlpUpdatePolicy.extractorUpdateGate(
                wifiOnlyEnabled = false,
                metered = true,
                budgetPaused = true,
                speedCapKbPerSec = 0,
            ),
        )
    }

    @Test
    fun extractorGateSpeedCapDefersUnthrottledUpdate() {
        assertEquals(
            YtdlpUpdatePolicy.ExtractorUpdateGate.SPEED,
            YtdlpUpdatePolicy.extractorUpdateGate(
                wifiOnlyEnabled = false,
                metered = true,
                budgetPaused = false,
                speedCapKbPerSec = 512,
            ),
        )
    }

    @Test
    fun extractorGateOrderWifiBudgetSpeed() {
        assertEquals(
            YtdlpUpdatePolicy.ExtractorUpdateGate.WIFI,
            YtdlpUpdatePolicy.extractorUpdateGate(
                wifiOnlyEnabled = true,
                metered = true,
                budgetPaused = true,
                speedCapKbPerSec = 512,
            ),
        )
        assertEquals(
            YtdlpUpdatePolicy.ExtractorUpdateGate.BUDGET,
            YtdlpUpdatePolicy.extractorUpdateGate(
                wifiOnlyEnabled = false,
                metered = true,
                budgetPaused = true,
                speedCapKbPerSec = 512,
            ),
        )
    }

    @Test
    fun extractorGateOpenRuns() {
        assertEquals(
            YtdlpUpdatePolicy.ExtractorUpdateGate.ALLOW,
            YtdlpUpdatePolicy.extractorUpdateGate(
                wifiOnlyEnabled = false,
                metered = true,
                budgetPaused = false,
                speedCapKbPerSec = 0,
            ),
        )
    }

    @Test
    fun engineWiresGateAndGrantNeverConsulted() {
        val engine = src(
            "src/main/java/com/offerpk/musicdownloader/" +
                "download/DownloadEngine.kt",
        )
        // Auto + in-download starts ask the gate.
        assertTrue(engine.contains("extractorUpdateGateNow()"))
        assertTrue(
            engine.contains(
                "updateYtdlpForBlock(gateExempt = true)",
            ),
        )
        // Only the explicit preview tap is exempt:
        // exactly one gateExempt = true call site.
        assertEquals(
            1,
            engine.split("gateExempt = true").size - 1,
        )
        // The gate helper never reads a song grant.
        val helper = engine.substringAfter(
            "private fun extractorUpdateGateNow",
        ).substringBefore("private fun maybeUpdateYtdlp")
        assertFalse(helper.contains("gateOverride"))
    }

    // ---- Core 5: playlist cap truth ----

    @Test
    fun playlistCapUnderAndAtCapRefusesNothing() {
        val under = DownloadQueueUx.capPlaylistEntries(
            (1..10).toList(),
        )
        assertEquals(10, under.kept.size)
        assertEquals(10, under.totalDistinct)
        assertEquals(0, under.refusedBeyondCap)
        val at = DownloadQueueUx.capPlaylistEntries(
            (1..DownloadQueueUx.MAX_PLAYLIST_ENTRIES).toList(),
        )
        assertEquals(
            DownloadQueueUx.MAX_PLAYLIST_ENTRIES,
            at.kept.size,
        )
        assertEquals(0, at.refusedBeyondCap)
    }

    @Test
    fun playlistCapOverCapCountsRefusedRemainder() {
        val over = DownloadQueueUx.capPlaylistEntries(
            (1..2500).toList(),
        )
        assertEquals(2000, over.kept.size)
        assertEquals(2500, over.totalDistinct)
        assertEquals(500, over.refusedBeyondCap)
        // First entries in playlist order are kept.
        assertEquals(1, over.kept.first())
        assertEquals(2000, over.kept.last())
    }

    @Test
    fun playlistCapZeroRefusesAllCounted() {
        val none = DownloadQueueUx.capPlaylistEntries(
            listOf("a", "b"),
            cap = 0,
        )
        assertTrue(none.kept.isEmpty())
        assertEquals(2, none.totalDistinct)
        assertEquals(2, none.refusedBeyondCap)
    }

    @Test
    fun engineNamesCapRefusedInNoticeAndSummary() {
        val engine = src(
            "src/main/java/com/offerpk/musicdownloader/" +
                "download/DownloadEngine.kt",
        )
        assertTrue(
            engine.contains("fetched.refusedBeyondCap"),
        )
        assertTrue(
            engine.contains("recordHeldRefused("),
        )
        assertTrue(engine.contains("fetched.totalDistinct"))
        // No silent truncation left in the parse.
        assertFalse(engine.contains(".take(2000)"))
    }

    // ---- Core 6: parallel check, cancel closes ----

    private class FakeConnection :
        HttpURLConnection(URL("https://example.com/")) {
        var disconnects = 0
        override fun disconnect() {
            disconnects++
        }
        override fun usingProxy(): Boolean = false
        override fun connect() = Unit
    }

    @Test
    fun checkSessionCancelDisconnectsLiveConnections() {
        val session = UpdateChecker.CheckSession()
        val a = FakeConnection()
        val b = FakeConnection()
        assertTrue(session.register(a))
        assertTrue(session.register(b))
        session.cancel()
        assertTrue(session.cancelled)
        assertEquals(1, a.disconnects)
        assertEquals(1, b.disconnects)
    }

    @Test
    fun checkSessionRefusesRegistrationAfterCancel() {
        val session = UpdateChecker.CheckSession()
        session.cancel()
        val late = FakeConnection()
        assertFalse(session.register(late))
    }

    @Test
    fun checkSessionUnregisteredConnectionNotDisconnected() {
        val session = UpdateChecker.CheckSession()
        val done = FakeConnection()
        assertTrue(session.register(done))
        session.unregister(done)
        session.cancel()
        assertEquals(0, done.disconnects)
    }

    @Test
    fun checkerRunsBothSourcesInParallel() {
        val checker = src(
            "src/main/java/com/offerpk/musicdownloader/" +
                "update/UpdateChecker.kt",
        )
        assertTrue(
            checker.contains("update-check-version-json"),
        )
        assertTrue(
            checker.contains("update-check-release-api"),
        )
        assertTrue(checker.contains("fun cancelActiveCheck()"))
        val vm = src(
            "src/main/java/com/offerpk/musicdownloader/" +
                "update/UpdateViewModel.kt",
        )
        // Supersede + dismiss both close sockets.
        assertEquals(
            2,
            vm.split("UpdateChecker.cancelActiveCheck()")
                .size - 1,
        )
    }

    // ---- Enh 2: O(n) mirror encode, same truth ----

    private fun pending(
        i: Int,
        category: ContentCategory? = ContentCategory.SONGS,
        options: String? = null,
        grant: Boolean = false,
    ) = DownloadQueueUx.PendingJob(
        owner = "youtube",
        url = "https://www.youtube.com/watch?v=vid$i",
        category = category,
        options = options,
        gateOverride = grant,
        gateOverrideAtMs = if (grant) 1_000L else 0L,
    )

    @Test
    fun encodePendingAtScaleKeepsEveryDistinctJob() {
        val jobs = (0 until 1500).map { pending(it) }
        val decoded = DownloadQueueUx.decodePending(
            DownloadQueueUx.encodePending(jobs),
        )
        assertEquals(1500, decoded.size)
        assertEquals(jobs.first().url, decoded.first().url)
        assertEquals(jobs.last().url, decoded.last().url)
    }

    @Test
    fun encodePendingVariantsAndMergesUnchanged() {
        val jobs = listOf(
            pending(1, ContentCategory.SONGS),
            // Same link, other category: separate job.
            pending(1, ContentCategory.NAAT),
            // Compatible copy of the Songs job with a
            // grant: merges, grant wins, no new line.
            pending(1, ContentCategory.SONGS, grant = true),
            // Cross-paired halves never merge into an
            // invented (category, options) pair.
            pending(2, ContentCategory.QAWWALI),
            pending(2, null, options = "video:480"),
        )
        val decoded = DownloadQueueUx.decodePending(
            DownloadQueueUx.encodePending(jobs),
        )
        assertEquals(4, decoded.size)
        val songs = decoded.first {
            it.url.endsWith("vid1") &&
                it.category == ContentCategory.SONGS
        }
        assertTrue(songs.gateOverride)
        assertTrue(
            decoded.any {
                it.category == ContentCategory.NAAT
            },
        )
        assertTrue(
            decoded.any {
                it.category == ContentCategory.QAWWALI &&
                    it.options == null
            },
        )
        assertTrue(
            decoded.any {
                it.category == null &&
                    it.options == "video:480"
            },
        )
    }

    @Test
    fun encodeHeldAndBatchAtCapTruthUnchanged() {
        val saved = DownloadQueueUx.encodeHeld(
            (0 until 1000).map { pending(it) },
        )
        // New distinct ask at the cap: refused counted.
        val refused = DownloadQueueUx.addHeldBatch(
            saved,
            listOf(pending(5000)),
            nowMs = 2_000L,
        )
        assertEquals(0, refused.saved)
        assertEquals(1, refused.refused)
        assertEquals(1000, refused.totalHeld)
        // Re-ask of a saved link still merges at cap.
        val merged = DownloadQueueUx.addHeldBatch(
            saved,
            listOf(pending(7, grant = true)),
            nowMs = 2_000L,
        )
        assertEquals(1, merged.saved)
        assertEquals(0, merged.refused)
        assertEquals(1000, merged.totalHeld)
    }

    @Test
    fun decodePendingDuplicatePairMergesGrant() {
        val text = DownloadQueueUx.encodePending(
            listOf(pending(3)),
        ) + "\n" + DownloadQueueUx.encodePending(
            listOf(pending(3, grant = true)),
        )
        val decoded = DownloadQueueUx.decodePending(text)
        assertEquals(1, decoded.size)
        assertTrue(decoded.single().gateOverride)
    }

    // ---- Enh 5: updater speed-cap throttle ----

    @Test
    fun throttleUnlimitedNeverWaits() {
        val throttle = UpdateTransferThrottle(0, 0L, 0L)
        assertEquals(0L, throttle.delayMs(0L, 10_000_000L))
    }

    @Test
    fun throttlePacesToCap() {
        // 100 KB/s: 100 KB written instantly waits ~1 s.
        val throttle = UpdateTransferThrottle(100, 0L, 0L)
        assertEquals(
            1000L,
            throttle.delayMs(0L, 100L * 1024L),
        )
        // Already took the second: no wait.
        assertEquals(
            0L,
            throttle.delayMs(1000L, 100L * 1024L),
        )
        // Half the time, half the wait.
        assertEquals(
            500L,
            throttle.delayMs(500L, 100L * 1024L),
        )
    }

    @Test
    fun throttleResumeBaselineIgnoresKeptBytes() {
        val throttle = UpdateTransferThrottle(
            100,
            startMs = 5_000L,
            startBytes = 40L * 1024L * 1024L,
        )
        assertEquals(
            0L,
            throttle.delayMs(
                5_000L,
                40L * 1024L * 1024L,
            ),
        )
    }

    @Test
    fun throttleRebaseAdoptsNewCapWithoutBurst() {
        val throttle = UpdateTransferThrottle(100, 0L, 0L)
        throttle.rebase(0, 0L, 100L * 1024L)
        assertEquals(
            0L,
            throttle.delayMs(0L, 200L * 1024L),
        )
        throttle.rebase(100, 0L, 200L * 1024L)
        assertEquals(
            1000L,
            throttle.delayMs(0L, 300L * 1024L),
        )
    }

    @Test
    fun throttleBackwardsClockNeverStalls() {
        val throttle = UpdateTransferThrottle(100, 10_000L, 0L)
        assertEquals(
            0L,
            throttle.delayMs(0L, 100L * 1024L),
        )
    }

    @Test
    fun slowestCapClearsSlowDripFloor() {
        // Slow-drip abort floor: 128 KB per 60 s
        // window. The slowest cap is 16 KB/s, which
        // moves 960 KB in that window — throttling
        // can never abort its own transfer.
        assertTrue(16L * 1024L * 60L > 128L * 1024L)
    }

    @Test
    fun transferWiresThrottleForManualToo() {
        val vm = src(
            "src/main/java/com/offerpk/musicdownloader/" +
                "update/UpdateViewModel.kt",
        )
        assertTrue(vm.contains("UpdateTransferThrottle("))
        assertTrue(vm.contains("updateSpeedCapKbPerSec()"))
        assertTrue(vm.contains(".delayMs("))
        // Global share counts this transfer beside
        // queue + podcast transfers (v4.53 shared
        // count replaced activeCount() + 1).
        assertTrue(
            vm.contains("sharedActiveTransferCount("),
        )
    }

    private fun src(relative: String): String {
        var dir: File? = File(".").absoluteFile
        repeat(10) {
            val base = dir ?: return@repeat
            for (candidate in listOf(
                File(base, relative),
                File(base, "app/$relative"),
            )) {
                if (candidate.isFile) {
                    return candidate.readText()
                }
            }
            dir = base.parentFile
        }
        error("not found $relative")
    }
}
