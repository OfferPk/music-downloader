package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.download.PodcastRestorePolicy
import com.offerpk.musicdownloader.download.PodcastSubscription
import com.offerpk.musicdownloader.playback.RadioBrowser
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.40 slice B asal gaps: podcast restore
 * restrictions live, backup restore/undo
 * live-apply, radio deadline inside HTTP,
 * CancellationException rethrow.
 */
class AsalGapsV440SliceBTest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
            File("app/src/main/java/com/offerpk/musicdownloader/$rel"),
            File("../app/src/main/java/com/offerpk/musicdownloader/$rel"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $rel")
    }

    // ---- Core 4: podcast restore live ----

    @Test fun restoreChangesOnlyRestrictions() {
        val before = listOf(
            PodcastSubscription(
                url = "https://example.com/a",
                autoDownload = true, autoWifiOnly = false,
            ),
            PodcastSubscription(
                url = "https://example.com/b",
                autoDownload = false, autoWifiOnly = true,
            ),
            PodcastSubscription(
                url = "https://example.com/c",
                autoDownload = true, autoWifiOnly = true,
            ),
        )
        val after = listOf(
            before[0].copy(
                autoDownload = false, autoWifiOnly = true,
            ),
            before[1],
            before[2],
        )
        val changes = PodcastRestorePolicy.changes(before, after)
        assertEquals(
            listOf("https://example.com/a"),
            changes.autoTurnedOff,
        )
        assertEquals(
            listOf("https://example.com/a"),
            changes.wifiTurnedOn,
        )
        // No change / loosening never reported.
        val none = PodcastRestorePolicy.changes(before, before)
        assertTrue(none.autoTurnedOff.isEmpty())
        assertTrue(none.wifiTurnedOn.isEmpty())
    }

    @Test fun restoreLiveAppliesLikeToggles() {
        val mgr = source("download/PodcastSubscriptionManager.kt")
        val restore = mgr.substringAfter("fun restoreFromBackup(")
            .substringBefore("fun cleanupPlayed(")
        assertTrue(restore.contains("PodcastRestorePolicy.changes("))
        assertTrue(restore.contains("dequeueAutoQueued(url)"))
        assertTrue(restore.contains("applyAutoWifiOnly(url)"))
        assertTrue(restore.contains("promoteCapHeld()"))
        assertTrue(restore.contains("runBacklogPrefetch()"))
        // Manual episodes are never dequeued by auto-off:
        // dequeueAutoQueued is the auto-only path.
        assertFalse(restore.contains("dequeueSubscription"))
    }

    // ---- Core 5: backup live-apply ----

    @Test fun backupRefreshPausesPodcastThenPokesHeld() {
        val section = source("ui/NetworkBackupSection.kt")
        val refresh = section.substringAfter("fun refreshSettingsUi() {")
            .substringBefore("fun showImportSummary(")
        val pauseAt = refresh.indexOf("pauseActiveIfMetered()")
        val pokeAt = refresh.indexOf("pokeHeldDownloads()")
        assertTrue(pauseAt >= 0)
        assertTrue(pokeAt > pauseAt)
    }

    // ---- Core 6: radio deadline inside HTTP ----

    @Test fun cappedTimeoutNeverExceedsRemaining() {
        // Plenty left: base timeout stands.
        assertEquals(
            6_000,
            RadioBrowser.cappedTimeoutMs(6_000, 100_000L, 0L),
        )
        // Little left: capped to remaining.
        assertEquals(
            1_500,
            RadioBrowser.cappedTimeoutMs(8_000, 10_000L, 8_500L),
        )
        // Past deadline: 1ms floor, never 0 (infinite).
        assertEquals(
            1,
            RadioBrowser.cappedTimeoutMs(8_000, 10_000L, 12_000L),
        )
        assertEquals(
            -2_000L,
            RadioBrowser.remainingMs(10_000L, 12_000L),
        )
        assertTrue(RadioBrowser.HEAL_DEADLINE_MS in 5_000L..30_000L)
    }

    @Test fun httpGetCarriesDeadlineInside() {
        val radio = source("playback/RadioBrowser.kt")
        assertTrue(radio.contains("httpGet(url, deadlineEpochMs)"))
        assertTrue(radio.contains("cappedTimeoutMs("))
        assertTrue(
            radio.contains("stream, MAX_RESPONSE_BYTES,"),
        )
        assertTrue(radio.contains("deadlineEpochMs,"))
        // Heal checks deadline between mirrors too.
        assertTrue(radio.contains("HEAL_DEADLINE_MS"))
    }

    // ---- Core 7: cancellation rethrow ----

    @Test fun cancellationRethrownEverywhere() {
        val mgr = source("download/PodcastSubscriptionManager.kt")
        assertTrue(
            mgr.split("CancellationException").size - 1 >= 3,
        )
        assertTrue(mgr.contains("throw e"))
        assertTrue(mgr.contains("throw error"))
        // Worker propagates instead of success.
        val worker = mgr.substringAfter("class PodcastCheckWorker(")
        assertTrue(worker.contains("CancellationException"))
        val ai = source("ai/AiIndex.kt")
        assertTrue(
            ai.split("catch (e: CancellationException)")
                .size - 1 >= 2,
        )
    }
}
