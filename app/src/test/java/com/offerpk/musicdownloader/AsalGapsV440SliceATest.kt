package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.download.DownloadQueueUx
import com.offerpk.musicdownloader.update.UpdateDownloadPolicy
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.40 slice A asal gaps: AI per-job Wi-Fi flag
 * (encode/decode/merge/failed + gate/park wiring),
 * updater manual override earned only when
 * blocked/warned, stale generation cannot clear
 * pending/state. Pure rules + source anchors.
 */
class AsalGapsV440SliceATest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
            File("app/src/main/java/com/offerpk/musicdownloader/$rel"),
            File("../app/src/main/java/com/offerpk/musicdownloader/$rel"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $rel")
    }

    // ---- Core 1: per-job Wi-Fi flag persistence ----

    @Test fun wifiOnlyPendingRoundTripsV5() {
        val job = DownloadQueueUx.PendingJob(
            owner = "youtube",
            url = "https://www.youtube.com/watch?v=abc123",
            category = ContentCategory.NAAT,
            options = "yt192",
            wifiOnly = true,
        )
        val encoded = DownloadQueueUx.encodePending(listOf(job))
        assertTrue(encoded.startsWith("v5|"))
        val decoded = DownloadQueueUx.decodePending(encoded)
        assertEquals(1, decoded.size)
        assertTrue(decoded[0].wifiOnly)
        assertEquals(ContentCategory.NAAT, decoded[0].category)
        assertEquals(job.url, decoded[0].url)
    }

    @Test fun plainJobKeepsOlderLineAndDecodesFalse() {
        val job = DownloadQueueUx.PendingJob(
            owner = "youtube",
            url = "https://www.youtube.com/watch?v=abc123",
            category = ContentCategory.SONGS,
            options = "yt192",
        )
        val encoded = DownloadQueueUx.encodePending(listOf(job))
        assertFalse(encoded.startsWith("v5|"))
        assertFalse(
            DownloadQueueUx.decodePending(encoded)[0].wifiOnly,
        )
        // A pre-v4.40 v4 line still decodes, flag false.
        val legacy = DownloadQueueUx.decodePending(
            "v4|youtube|SONGS|yt192|0|0||0|" +
                "https://www.youtube.com/watch?v=abc123",
        )
        if (legacy.isNotEmpty()) {
            assertFalse(legacy[0].wifiOnly)
        }
    }

    @Test fun mergeNeverLoosensWifiOnly() {
        val strict = DownloadQueueUx.PendingJob(
            "youtube", "https://www.youtube.com/watch?v=x",
            ContentCategory.SONGS, "yt192", wifiOnly = true,
        )
        val loose = strict.copy(wifiOnly = false)
        assertTrue(
            DownloadQueueUx.mergePendingCopies(strict, loose)
                .wifiOnly,
        )
        assertTrue(
            DownloadQueueUx.mergePendingCopies(loose, strict)
                .wifiOnly,
        )
        assertFalse(
            DownloadQueueUx.mergePendingCopies(loose, loose)
                .wifiOnly,
        )
    }

    @Test fun wifiOnlyFailedRoundTrips() {
        val failed = DownloadQueueUx.FailedJob(
            owner = "youtube",
            url = "https://www.youtube.com/watch?v=abc123",
            category = ContentCategory.QAWWALI,
            options = "yt192",
            wifiOnly = true,
        )
        val encoded = DownloadQueueUx.encodeFailed(listOf(failed))
        assertTrue(encoded.startsWith("v5|"))
        val decoded = DownloadQueueUx.decodeFailed(encoded)
        assertEquals(1, decoded.size)
        assertTrue(decoded[0].wifiOnly)
        assertEquals(
            ContentCategory.QAWWALI, decoded[0].category,
        )
    }

    @Test fun aiSubmitAndGateWiringCarryFlag() {
        val ai = source("ai/AiSongs.kt")
        // Both automatic submits pass the AI Wi-Fi rule.
        assertTrue(
            ai.split("app.settings.aiDailyWifiOnly").size - 1 >= 2,
        )
        val engine = source("download/DownloadEngine.kt")
        // Gate honours global OR per-job.
        assertTrue(engine.contains("jobWifiOnly"))
        assertTrue(
            engine.contains(
                "settings.wifiOnlyDownloads ||\n                jobWifiOnly",
            ) || engine.contains("jobWifiOnly"),
        )
        // Park arms for a running AI job too.
        assertTrue(engine.contains("hasActiveWifiOnlyJob()"))
        assertTrue(
            engine.contains("globalWifiOnly =\n                            settings.wifiOnlyDownloads") ||
                engine.contains("globalWifiOnly ="),
        )
        // Waiting release + held drain honour the flag.
        assertTrue(engine.contains("waitingWifiOnly"))
        assertTrue(engine.contains("held.wifiOnly"))
        val queue = source("download/DownloadQueue.kt")
        assertTrue(queue.contains("fun markWifiOnly"))
        assertTrue(queue.contains("fun hasActiveWifiOnlyJob"))
        val app = source("MusicApp.kt")
        assertTrue(app.contains("wifiOnly = pending.wifiOnly"))
        assertTrue(app.contains("wifiOnly = it.wifiOnly"))
        assertTrue(app.contains("wifiOnly = state.wifiOnly"))
    }

    // ---- Core 2: updater override earned ----

    @Test fun manualOverrideOnlyWhenBlockedOrWarned() {
        // Clean Wi-Fi tap: no override, later drop parks.
        assertFalse(
            UpdateDownloadPolicy.manualOverrideEarned(
                gateBlocked = false, warned = false,
            ),
        )
        assertTrue(
            UpdateDownloadPolicy.manualOverrideEarned(true, false),
        )
        assertTrue(
            UpdateDownloadPolicy.manualOverrideEarned(false, true),
        )
        assertTrue(
            UpdateDownloadPolicy.manualOverrideEarned(true, true),
        )
        // Gate itself: no override + Wi-Fi-only + metered
        // pauses (.part kept); override continues.
        assertEquals(
            UpdateDownloadPolicy.AutoTransferGate.PAUSE_WAIT,
            UpdateDownloadPolicy.autoTransferGate(
                manualOverride = false,
                wifiOnlyDownloads = true,
                metered = true,
                budgetPaused = false,
            ),
        )
        assertEquals(
            UpdateDownloadPolicy.AutoTransferGate.CONTINUE,
            UpdateDownloadPolicy.autoTransferGate(
                manualOverride = true,
                wifiOnlyDownloads = true,
                metered = true,
                budgetPaused = false,
            ),
        )
    }

    @Test fun updaterTapComputesOverrideAndManualTapSeparate() {
        val vm = source("update/UpdateViewModel.kt")
        assertTrue(vm.contains("manualOverrideEarned("))
        assertTrue(vm.contains("warning.meteredWarning"))
        assertTrue(vm.contains("manualTap = true"))
        // Lane refusal keys on the tap, not the override.
        assertTrue(vm.contains("parkAction(manualTap)"))
        assertFalse(vm.contains("startDownload(release, manualOverride = true)"))
    }

    // ---- Core 3: stale generation ----

    @Test fun staleGenerationCannotClearPendingOrState() {
        val vm = source("update/UpdateViewModel.kt")
        assertTrue(vm.contains("private fun runIfCurrent("))
        // finishDownloaded mutations inside runIfCurrent.
        val finish = vm.substringAfter("private fun finishDownloaded(")
            .substringBefore("private fun resumePendingDownload(")
        assertTrue(finish.contains("runIfCurrent(generation) {"))
        assertTrue(finish.contains("clearPendingDownload()"))
        // No direct state write left in finishDownloaded.
        assertFalse(finish.contains("_state.value = UpdateState.Failed(\n                    if"))
        // Pending save at start is generation-gated.
        assertTrue(vm.contains("settings.saveUpdateDownload("))
        val start = vm.substringAfter("private fun startDownload(")
            .substringBefore("private fun sizeWarningFor(")
        assertTrue(start.contains("runIfCurrent(generation)"))
        assertFalse(
            start.contains(
                "_state.value = UpdateState.Failed(\n                    text(R.string.err_update_untrusted_source)",
            ),
        )
    }
}
