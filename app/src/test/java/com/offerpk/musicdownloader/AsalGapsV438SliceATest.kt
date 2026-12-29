package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.BackupData
import com.offerpk.musicdownloader.data.BackupExportVerifier
import com.offerpk.musicdownloader.data.BackupFormat
import com.offerpk.musicdownloader.data.BackupSettings
import com.offerpk.musicdownloader.data.backupSettingsFields
import com.offerpk.musicdownloader.data.countSettingsChanges
import com.offerpk.musicdownloader.download.PodcastDownloadStatus
import com.offerpk.musicdownloader.download.PodcastEpisode
import com.offerpk.musicdownloader.download.PodcastEpisodeFilter
import com.offerpk.musicdownloader.download.PodcastEpisodeFilterPlanner
import com.offerpk.musicdownloader.download.PodcastEpisodePlanner
import com.offerpk.musicdownloader.download.PodcastPrefetchBatteryPolicy
import com.offerpk.musicdownloader.podcast.PodcastUrduPolicy
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.38 slice A asal gaps: podcast LazyColumn filter
 * planner, backup prefetch travel, battery-saver
 * prefetch gate, AI backoff tick + Urdu re-rate.
 * Pure planners + source anchors; no real user data,
 * no key/taste/tombstone anywhere near backup.
 */
class AsalGapsV438SliceATest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
            File("app/src/main/java/com/offerpk/musicdownloader/$rel"),
            File("../app/src/main/java/com/offerpk/musicdownloader/$rel"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $rel")
    }

    private fun ep(
        id: String,
        played: Boolean = false,
        status: PodcastDownloadStatus =
            PodcastDownloadStatus.NOT_DOWNLOADED,
        sizeBytes: Long = 0L,
    ) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = id,
        show = "Show",
        played = played,
        status = status,
        sizeBytes = sizeBytes,
    )

    // ---- Core 1: filter planner ----

    @Test fun filterCountsAndViewsKeepOrder() {
        val episodes = listOf(
            ep("a", played = true,
                status = PodcastDownloadStatus.DOWNLOADED),
            ep("b"),
            ep("c", status = PodcastDownloadStatus.DOWNLOADED),
            ep("d", played = true),
            ep("e", status = PodcastDownloadStatus.QUEUED),
        )
        val counts = PodcastEpisodeFilterPlanner.counts(episodes)
        assertEquals(5, counts.all)
        assertEquals(3, counts.unplayed)
        assertEquals(2, counts.downloaded)
        assertEquals(
            3,
            counts.forFilter(PodcastEpisodeFilter.UNPLAYED),
        )
        assertEquals(
            listOf("a", "b", "c", "d", "e"),
            PodcastEpisodeFilterPlanner.filter(
                episodes, PodcastEpisodeFilter.ALL,
            ).map { it.id },
        )
        assertEquals(
            listOf("b", "c", "e"),
            PodcastEpisodeFilterPlanner.filter(
                episodes, PodcastEpisodeFilter.UNPLAYED,
            ).map { it.id },
        )
        assertEquals(
            listOf("a", "c"),
            PodcastEpisodeFilterPlanner.filter(
                episodes, PodcastEpisodeFilter.DOWNLOADED,
            ).map { it.id },
        )
    }

    @Test fun filterEmptyAndWholeListStorageUntouched() {
        assertEquals(
            PodcastEpisodeFilterPlanner.Counts(0, 0, 0),
            PodcastEpisodeFilterPlanner.counts(emptyList()),
        )
        val episodes = listOf(
            ep("a", played = true,
                status = PodcastDownloadStatus.DOWNLOADED,
                sizeBytes = 100L),
            ep("b",
                status = PodcastDownloadStatus.DOWNLOADED,
                sizeBytes = 50L),
        )
        // Storage is whole-list even under Unplayed view:
        // the played downloaded bytes never hide.
        val visible = PodcastEpisodeFilterPlanner.filter(
            episodes, PodcastEpisodeFilter.UNPLAYED,
        )
        assertEquals(listOf("b"), visible.map { it.id })
        assertEquals(
            150L,
            PodcastEpisodePlanner.totalDownloadedBytes(episodes),
        )
    }

    @Test fun podcastScreenIsSingleLazyColumn() {
        val screen = source("ui/PodcastScreen.kt")
        assertTrue(screen.contains("LazyColumn("))
        assertFalse(screen.contains("verticalScroll("))
        assertTrue(
            screen.contains("key = { episode -> episode.id }"),
        )
        assertTrue(
            screen.contains(
                "key = { subscription -> subscription.url }",
            ),
        )
        // Urdu landing still scrolls + anchors.
        assertTrue(screen.contains("animateScrollToItem(4)"))
        assertTrue(screen.contains("bringIntoView()"))
        // Whole-list paths never read the filtered view.
        assertTrue(
            screen.contains(
                "storageByShow(episodes)",
            ),
        )
        assertTrue(
            screen.contains("playedCleanupCandidates(episodes)"),
        )
    }

    // ---- Core 5: backup prefetch travel ----

    @Test fun prefetchSwitchTravelsAndCounts() {
        for (value in listOf(true, false)) {
            val data = BackupData(
                version = BackupFormat.VERSION, exportedAt = 1L,
                songs = emptyList(), libraries = emptyList(),
                settings = BackupSettings(
                    podcastBacklogPrefetchEnabled = value,
                ),
            )
            val parsed = BackupFormat.parse(
                BackupFormat.toJson(data),
            )
            assertEquals(
                value,
                parsed.settings?.podcastBacklogPrefetchEnabled,
            )
            assertNull(
                BackupExportVerifier.mismatchSection(data, parsed),
            )
        }
        val names = backupSettingsFields(
            BackupSettings(podcastBacklogPrefetchEnabled = true),
        ).map { it.first }
        assertTrue(names.contains("podcastBacklogPrefetchEnabled"))
        assertEquals(
            1,
            countSettingsChanges(
                BackupSettings(
                    podcastBacklogPrefetchEnabled = true,
                ),
                BackupSettings(
                    podcastBacklogPrefetchEnabled = false,
                ),
            ),
        )
    }

    @Test fun prefetchAbsentOrInvalidLeavesPhoneAlone() {
        val absent = BackupFormat.parseSettings(
            org.json.JSONObject(),
        )
        assertNull(absent.podcastBacklogPrefetchEnabled)
        val invalid = BackupFormat.parseSettings(
            org.json.JSONObject()
                .put("podcastBacklogPrefetchEnabled", "yes"),
        )
        assertNull(invalid.podcastBacklogPrefetchEnabled)
        // Absent never counts as a change.
        assertEquals(
            0,
            countSettingsChanges(
                BackupSettings(),
                BackupSettings(
                    podcastBacklogPrefetchEnabled = true,
                ),
            ),
        )
        // A dropped field fails read-back verify by section.
        val expected = BackupData(
            version = BackupFormat.VERSION, exportedAt = 1L,
            songs = emptyList(), libraries = emptyList(),
            settings = BackupSettings(
                podcastBacklogPrefetchEnabled = true,
            ),
        )
        val dropped = expected.copy(
            settings = BackupSettings(),
        )
        assertEquals(
            "podcastSettings",
            BackupExportVerifier.mismatchSection(
                expected, dropped,
            ),
        )
    }

    // ---- Core 8: battery-saver prefetch gate ----

    @Test fun batterySaverGateTruthTable() {
        assertTrue(
            PodcastPrefetchBatteryPolicy.mayQueuePrefetch(
                batterySaverOn = false, charging = false,
            ),
        )
        assertTrue(
            PodcastPrefetchBatteryPolicy.mayQueuePrefetch(
                batterySaverOn = false, charging = true,
            ),
        )
        assertFalse(
            PodcastPrefetchBatteryPolicy.mayQueuePrefetch(
                batterySaverOn = true, charging = false,
            ),
        )
        assertTrue(
            PodcastPrefetchBatteryPolicy.mayQueuePrefetch(
                batterySaverOn = true, charging = true,
            ),
        )
    }

    @Test fun batteryGateWiredIntoPrefetchOnly() {
        val manager = source(
            "download/PodcastSubscriptionManager.kt",
        )
        assertTrue(manager.contains("prefetchBatteryAllows()"))
        assertTrue(manager.contains("isPowerSaveMode"))
        // Auto-download decision path is not gated by it:
        // the gate appears only in prefetch/promotion.
        val autoSection = manager.substringAfterLast(
            "PodcastAutoDownload.QUEUE ->",
        )
        assertFalse(
            autoSection.substringBefore("recordFailure")
                .contains("prefetchBatteryAllows"),
        )
    }

    // ---- Core 9: backoff tick + Urdu re-rate ----

    @Test fun urduReRateOnlySpeakingSentence() {
        // Speaking sentence + real speed step: re-rate.
        assertTrue(
            PodcastUrduPolicy.shouldReRate(
                lastSpeed = 1f, speed = 1.5f, index = 3,
                speakingIndex = 3, doneIndex = 2,
                isPlaying = true,
            ),
        )
        // Done sentence never repeats for a speed change.
        assertFalse(
            PodcastUrduPolicy.shouldReRate(
                lastSpeed = 1f, speed = 1.5f, index = 3,
                speakingIndex = 3, doneIndex = 3,
                isPlaying = true,
            ),
        )
        // Different sentence: normal start path, no re-rate.
        assertFalse(
            PodcastUrduPolicy.shouldReRate(
                lastSpeed = 1f, speed = 1.5f, index = 4,
                speakingIndex = 3, doneIndex = 2,
                isPlaying = true,
            ),
        )
        // No speed change / float wobble / paused: nothing.
        assertFalse(
            PodcastUrduPolicy.shouldReRate(
                lastSpeed = 1.5f, speed = 1.5f, index = 3,
                speakingIndex = 3, doneIndex = 2,
                isPlaying = true,
            ),
        )
        assertFalse(
            PodcastUrduPolicy.shouldReRate(
                lastSpeed = 1f, speed = 1.01f, index = 3,
                speakingIndex = 3, doneIndex = 2,
                isPlaying = true,
            ),
        )
        assertFalse(
            PodcastUrduPolicy.shouldReRate(
                lastSpeed = 1f, speed = 2f, index = 3,
                speakingIndex = 3, doneIndex = 2,
                isPlaying = false,
            ),
        )
        val controller = source(
            "podcast/PodcastUrduController.kt",
        )
        assertTrue(controller.contains("shouldReRate("))
    }

    @Test fun aiBackoffLabelTicksToExpiry() {
        val ai = source("ui/AiUi.kt")
        assertTrue(ai.contains("backoffUntilMs"))
        assertTrue(ai.contains("delay(20_000L)"))
        assertTrue(
            ai.contains("backoffMinutesLeft(\n                    backoffUntilMs, backoffNowMs,"),
        )
    }
}
