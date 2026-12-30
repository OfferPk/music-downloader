package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.download.DownloadQueue
import com.offerpk.musicdownloader.download.ShareDownloadOutcome
import com.offerpk.musicdownloader.download.UsageAccumulator
import com.offerpk.musicdownloader.download.WifiOnlyGate
import com.offerpk.musicdownloader.download.restoreOutcomeRetains
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.39 slice A asal gaps: active Wi-Fi Only park,
 * updater Cancel one meaning, DownloadService
 * lifecycle, restore isolation/retention, usage
 * accumulator + notification key-first. Pure rules +
 * source anchors; no Android, no real user data.
 */
class AsalGapsV439SliceATest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
            File("app/src/main/java/com/offerpk/musicdownloader/$rel"),
            File("../app/src/main/java/com/offerpk/musicdownloader/$rel"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $rel")
    }

    // ---- Core 1: active Wi-Fi park decision ----

    @Test fun parkOnlyWifiGateMeteredNoLiveGrant() {
        assertTrue(
            WifiOnlyGate.shouldParkActive(
                wifiOnlyEnabled = true,
                metered = true,
                liveExplicitGrant = false,
            ),
        )
        // Live explicit grant exempt: user said spend it.
        assertFalse(
            WifiOnlyGate.shouldParkActive(true, true, true),
        )
        // Unmetered / gate off never parks.
        assertFalse(
            WifiOnlyGate.shouldParkActive(true, false, false),
        )
        assertFalse(
            WifiOnlyGate.shouldParkActive(false, true, false),
        )
    }

    @Test fun flapConfirmRereadsTruth() {
        assertTrue(WifiOnlyGate.PARK_CONFIRM_DELAY_MS in 1_000L..10_000L)
        // Healed during the window: no park.
        assertFalse(WifiOnlyGate.parkConfirmed(true, false, false))
        // Grant tapped during the window: no park.
        assertFalse(WifiOnlyGate.parkConfirmed(true, true, true))
        // Still metered, still gated: park.
        assertTrue(WifiOnlyGate.parkConfirmed(true, true, false))
    }

    @Test fun parkWiringAllEnginesExactIdentity() {
        val engine = source("download/DownloadEngine.kt")
        val fb = source("download/FacebookVideoEngine.kt")
        val tt = source("download/TikTokAudioEngine.kt")
        val queue = source("download/DownloadQueue.kt")
        // Every engine's task carries the park callback.
        assertEquals(
            2,
            engine.split("parkActiveForWifi = { task ->").size - 1,
        )
        assertTrue(fb.contains("parkActiveForWifi = { task ->"))
        assertTrue(tt.contains("parkActiveForWifi = { task ->"))
        // Exact task identity + exact category/options.
        for (src in listOf(engine, fb, tt)) {
            assertTrue(src.contains("activeTaskRef !== task"))
            assertTrue(
                Regex(
                    "DownloadState\\.QueuedForWifi\\(\\s*" +
                        "task\\.url, task\\.category, task\\.options,",
                ).containsMatchIn(src),
            )
        }
        // Queue exempts live grants, revalidates active.
        assertTrue(queue.contains("fun parkActiveForWifi(")) // v4.40 global-or-per-job
        assertTrue(queue.contains("!gateOverrideLive(it)"))
        assertTrue(queue.contains("task in activeTasks"))
        // Confirm scheduler + onLost trigger + auto-resume
        // watcher re-arm on park.
        assertTrue(engine.contains("PARK_CONFIRM_DELAY_MS"))
        assertTrue(engine.contains("override fun onLost"))
        assertTrue(engine.contains("onNetworkTruthChanged()"))
        // Schedule/budget never park mid-download: the
        // park decision reads only the Wi-Fi gate.
        val parkFn = engine.substring(
            engine.indexOf("fun onNetworkTruthChanged()"),
            engine.indexOf("private fun parkActiveDownloadForWifi"),
        )
        assertFalse(parkFn.contains("gateBlockNow"))
        assertFalse(parkFn.contains("budgetStatus"))
        assertFalse(parkFn.contains("scheduleStatus"))
    }

    // ---- Core 2: updater Cancel one meaning ----

    @Test fun updaterCancelSharedParkNeverDeletes() {
        val vm = source("update/UpdateViewModel.kt")
        assertTrue(vm.contains("parkCancelledTransfer(dialogHidden = true)"))
        assertTrue(vm.contains("parkCancelledTransfer(dialogHidden = false)"))
        val park = vm.substring(
            vm.indexOf("private fun parkCancelledTransfer"),
            vm.indexOf("private fun startDownload("),
        )
        // Park keeps bytes, clears pending, Available.
        assertFalse(park.contains(".delete()"))
        assertTrue(park.contains("clearPendingDownload()"))
        assertTrue(park.contains("UpdateState.Available("))
        assertTrue(park.contains("_laneStatus.value = null"))
        assertTrue(park.contains("downloadStarting.set(false)"))
        // Dialog cancel no longer sweeps kept variants.
        val cancel = vm.substring(
            vm.indexOf("fun cancelDownload()"),
            vm.indexOf("fun installUpdate("),
        )
        assertFalse(cancel.contains(".delete()"))
        assertFalse(cancel.contains("listFiles"))
    }

    // ---- Core 3: DownloadService lifecycle ----

    @Test fun rearmIncludesUpdaterLane() {
        assertTrue(
            DownloadQueue.shouldRearmForeground(
                songQueueActive = false,
                podcastQueueActive = false,
                updaterLaneActive = true,
            ),
        )
        assertFalse(
            DownloadQueue.shouldRearmForeground(false, false, false),
        )
        assertTrue(
            DownloadQueue.shouldRearmForeground(true, false),
        )
    }

    @Test fun serviceStopRecheckTimeoutPausedKeyFirst() {
        val svc = source("download/DownloadService.kt")
        // Stop recheck on current flows + stopSelf(startId).
        assertTrue(svc.contains("stopIfStillIdle()"))
        assertTrue(svc.contains("stopSelf(latestStartId)"))
        assertTrue(svc.contains("latestStartId = startId"))
        // No bare stopSelf() left.
        assertFalse(svc.contains("stopSelf()\n"))
        // onTimeout consumes summary + paused note,
        // kills no transfer.
        val timeout = svc.substring(
            svc.indexOf("override fun onTimeout"),
            svc.indexOf("private fun stopIfStillIdle"),
        )
        assertTrue(timeout.contains("postSessionSummaryIfDue()"))
        assertTrue(timeout.contains("postPausedNotification()"))
        assertTrue(timeout.contains("stopSelf(startId)"))
        assertFalse(timeout.contains("cancelActive"))
        assertFalse(timeout.contains("requestLaneCancel"))
        // Paused note reuses existing strings only.
        assertTrue(svc.contains("R.string.err_update_paused_continue"))
        // Key-first: key computed before build.
        val show = svc.substring(
            svc.indexOf("private fun showNotification("),
            svc.indexOf("private fun notificationKey("),
        )
        assertTrue(
            show.indexOf("notificationKey(") <
                show.indexOf("buildNotification("),
        )
        // MusicApp re-arm reads the updater lane.
        val app = source("MusicApp.kt")
        assertTrue(app.contains("updaterLaneActive ="))
        assertTrue(app.contains("UpdateViewModel.laneStatus.value"))
    }

    // ---- Core 4: restore isolation + retention ----

    @Test fun restoreRetentionOutcomes() {
        assertTrue(
            restoreOutcomeRetains(
                ShareDownloadOutcome.CHECKING_DUPLICATE,
            ),
        )
        assertTrue(
            restoreOutcomeRetains(ShareDownloadOutcome.NOT_STARTED),
        )
        assertTrue(
            restoreOutcomeRetains(
                ShareDownloadOutcome.HELD_REFUSED_FULL,
            ),
        )
        for (outcome in listOf(
            ShareDownloadOutcome.QUEUED,
            ShareDownloadOutcome.ALREADY_QUEUED,
            ShareDownloadOutcome.WAITING_WIFI,
            ShareDownloadOutcome.WAITING_BUDGET,
            ShareDownloadOutcome.WAITING_SCHEDULE,
            ShareDownloadOutcome.HELD_SAVED,
            ShareDownloadOutcome.PAUSED_NOT_SAVED,
        )) {
            assertFalse(restoreOutcomeRetains(outcome))
        }
    }

    @Test fun restorePerJobTryCatchAndPrune() {
        val app = source("MusicApp.kt")
        // No all-or-nothing restore / blanket clear left.
        assertFalse(app.contains("savedJobs.forEach(::submitRestored)"))
        assertFalse(app.contains("notYetRestored.set(emptyList())"))
        assertTrue(app.contains("restoreOutcomeRetains(outcome)"))
        assertTrue(app.contains("notYetRestored.set(retained)"))
        // Held restore isolates per link, never breaks.
        val held = app.substring(
            app.indexOf("for (held in downloadEngine.heldJobs.value)"),
            app.indexOf("scope.launch {", app.indexOf("for (held in")),
        )
        assertTrue(held.contains("continue"))
        assertFalse(held.contains("break"))
        // Retained pruned once visible queued/waiting.
        assertTrue(app.contains("stillRetained"))
        assertTrue(app.contains("live.category == job.category"))
        assertTrue(app.contains("live.options == job.options"))
    }

    // ---- Enh 4: usage accumulator ----

    // v4.51: buckets carry their spend day; the sums
    // below are the same truths as before.
    private fun bucketSum(
        buckets: List<
            com.offerpk.musicdownloader.download.UsageBucket>,
    ): Long = buckets.sumOf { it.bytes }

    @Test fun accumulatorFlushesAt256Kb() {
        val acc = UsageAccumulator()
        assertEquals(
            0L, bucketSum(acc.add(100_000L, 0L, "2026-12-30", "2026-12")),
        )
        assertEquals(100_000L, acc.pendingBytes)
        val out = acc.add(200_000L, 100L, "2026-12-30", "2026-12")
        assertEquals(300_000L, bucketSum(out))
        assertEquals(0L, acc.pendingBytes)
        // Exactly at the threshold flushes.
        assertEquals(
            UsageAccumulator.FLUSH_BYTES,
            bucketSum(
                acc.add(
                    UsageAccumulator.FLUSH_BYTES, 200L,
                    "2026-12-30", "2026-12",
                ),
            ),
        )
    }

    @Test fun accumulatorFlushesAfter2s() {
        val acc = UsageAccumulator()
        assertEquals(0L, bucketSum(acc.add(10L, 1_000L, "2026-12-30", "2026-12")))
        assertEquals(0L, bucketSum(acc.add(10L, 2_999L, "2026-12-30", "2026-12")))
        assertEquals(30L, bucketSum(acc.add(10L, 3_000L, "2026-12-30", "2026-12")))
        assertEquals(0L, acc.pendingBytes)
    }

    @Test fun accumulatorTerminalFlushExactlyOnce() {
        val acc = UsageAccumulator()
        acc.add(50L, 0L, "2026-12-30", "2026-12")
        acc.add(70L, 10L, "2026-12-30", "2026-12")
        assertEquals(120L, bucketSum(acc.flush()))
        assertEquals(0L, bucketSum(acc.flush()))
        // Non-positive deltas never buffer or flush.
        assertEquals(0L, bucketSum(acc.add(0L, 20L, "2026-12-30", "2026-12")))
        assertEquals(0L, bucketSum(acc.add(-5L, 20L, "2026-12-30", "2026-12")))
        assertEquals(0L, bucketSum(acc.flush()))
        // Clock restarts after a flush.
        assertEquals(0L, bucketSum(acc.add(10L, 100_000L, "2026-12-30", "2026-12")))
        assertEquals(0L, bucketSum(acc.add(10L, 101_999L, "2026-12-30", "2026-12")))
        assertEquals(30L, bucketSum(acc.add(10L, 102_000L, "2026-12-30", "2026-12")))
    }

    @Test fun usageWiringTerminalFlushes() {
        val engine = source("download/DownloadEngine.kt")
        assertTrue(engine.contains("UsageAccumulator()"))
        assertTrue(engine.contains("usageAccumulator.add("))
        assertTrue(engine.contains("fun flushUsageAccumulator()"))
        // Reset flushes first; park/cancel flush too.
        val reset = engine.substring(
            engine.indexOf("fun resetUsageTracker("),
            engine.indexOf("fun recordProgressUsage("),
        )
        assertTrue(reset.contains("flushUsageAccumulator()"))
        val flush = engine.substring(
            engine.indexOf("fun flushUsage(owner: String"),
            engine.indexOf("/**\n     * First start unpacks"),
        )
        assertTrue(flush.contains("usageAccumulator.flush()"))
    }
}
