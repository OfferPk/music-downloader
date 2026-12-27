package com.offerpk.musicdownloader.ai

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Default100Catalog
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.ui.Default100ActionResult
import com.offerpk.musicdownloader.ui.Default100BulkHolder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.75 asal gaps (AI): podcast gate live/upper, offline
 * fallback reachable, search-failed status + backoff, arc
 * freshness, bulk holder survives collector loss.
 */
class AiV375Test {

    @Test fun podcastGateRejectsLiveAndOverlong() {
        assertFalse(
            PodcastAiPolicy.passesPodcastGate(
                "Business Podcast 24/7 Live Stream", "Show", 3600,
            ),
        )
        assertFalse(
            PodcastAiPolicy.passesPodcastGate(
                "Business Podcast Episode 9", "Show", 12 * 3600,
            ),
        )
        assertTrue(
            PodcastAiPolicy.passesPodcastGate(
                "Business Podcast Episode 9", "Show", 3 * 3600,
            ),
        )
        assertFalse(
            PodcastAiPolicy.passesPodcastGate(
                "Business Podcast Episode 9", "Show", 300,
            ),
        )
    }

    @Test fun offlineFallbackPicksUnplayedNotSeen() {
        val history = listOf(
            PodcastHistoryItem(
                "seen1", "Business Podcast Ep 1", "Show",
                1_800_000, 0, played = false,
            ),
            PodcastHistoryItem(
                "fresh1", "Business Podcast Ep 2", "Show",
                1_800_000, 0, played = false,
            ),
            PodcastHistoryItem(
                "done1", "Business Podcast Ep 3", "Show",
                1_800_000, 1_800_000, played = true,
            ),
        )
        val profile = PodcastAiPolicy.buildProfile(
            history, listOf("Show"), emptyList(),
        )
        val pick = PodcastAiPolicy.offlineFallback(
            history, profile, setOf("seen1"),
        )
        assertEquals("fresh1", pick?.id)
    }

    @Test fun searchFailedStatusAndBackoff() {
        assertEquals(
            "search_failed",
            AiSongsPolicy.batchStatus(
                0, 0, 0, 0, null, searchFailed = true,
            ),
        )
        assertEquals(
            "no_candidates",
            AiSongsPolicy.batchStatus(0, 0, 0, 0, null),
        )
        assertEquals(
            "added_2",
            AiSongsPolicy.batchStatus(
                2, 0, 0, 0, null, searchFailed = true,
            ),
        )
        val now = 10_000_000_000L
        assertTrue(
            AiSongsPolicy.searchBackoffActive(
                "search_failed", now - 60_000, now,
            ),
        )
        assertFalse(
            AiSongsPolicy.searchBackoffActive(
                "search_failed",
                now - AiSongsPolicy.SEARCH_BACKOFF_MS - 1,
                now,
            ),
        )
        // v3.94: zero-song outcomes rest 30 minutes too,
        // then retry — never a 2-hour done mark.
        assertTrue(
            AiSongsPolicy.searchBackoffActive(
                "no_candidates", now - 60_000, now,
            ),
        )
    }

    @Test fun arcEnergyUsesFreshnessAndRange() {
        val now = 100L * 24 * 60 * 60 * 1000
        fun song(bpm: Float?, energy: Float?, at: Long?) = Song(
            id = 1, videoId = "v1", title = "Plain Track",
            uploader = "Artist", durationSec = 240,
            filePath = "/tmp/v1.mp3", thumbnailPath = null,
            category = "SONGS",
            djBpm = bpm, djEnergy = energy, djAnalyzedAt = at,
        )
        // Fresh measurement speaks.
        assertEquals(
            0.9,
            AiGeminiIdeasPolicy.arcEnergy(
                song(150f, 0.9f, now - 1000), now,
            )!!,
            0.001,
        )
        // Stale (31 days) is unknown, not high.
        assertNull(
            AiGeminiIdeasPolicy.arcEnergy(
                song(150f, 0.9f, now - 31L * 86_400_000), now,
            ),
        )
        // Out-of-range BPM is unknown, not clamped high.
        assertNull(
            AiGeminiIdeasPolicy.arcEnergy(
                song(300f, null, now - 1000), now,
            ),
        )
        assertNull(
            AiGeminiIdeasPolicy.arcEnergy(
                song(30f, 0.0f, now - 1000), now,
            ),
        )
    }

    @Test fun bulkHolderSurvivesCollectorLossAndStop() =
        runBlocking {
            val holder = Default100BulkHolder(
                CoroutineScope(SupervisorJob() + Dispatchers.Default),
            )
            val entries = Default100Catalog.entries.take(3)
            val gate = CompletableDeferred<Unit>()
            assertTrue(
                holder.start(entries) { entry ->
                    if (entry == entries[1]) gate.await()
                    Default100ActionResult.STARTED
                },
            )
            // Second start refused while running.
            assertFalse(
                holder.start(entries) {
                    Default100ActionResult.STARTED
                },
            )
            // Collector "rotation": progress still readable
            // from the holder after the screen is recreated.
            withTimeout(5_000) {
                while (holder.progress.value?.done != 1) {
                    delay(10)
                }
            }
            assertTrue(holder.running)
            holder.stop()
            gate.complete(Unit)
            withTimeout(5_000) {
                while (holder.progress.value?.finished != true) {
                    delay(10)
                }
            }
            val final = holder.progress.value!!
            assertTrue(final.cancelled)
            assertTrue(final.done >= 1)
            assertEquals(final.done, final.outcomeSum)
        }

    @Test fun categoryIsolationStillStrict() {
        // Arc pool never crosses sections (regression guard).
        val songs = listOf(
            Song(
                id = 1, videoId = "s1", title = "Song One",
                uploader = "A", durationSec = 240,
                filePath = "/tmp/s1.mp3", thumbnailPath = null,
                category = "SONGS",
            ),
            Song(
                id = 2, videoId = "n1", title = "Naat One",
                uploader = "B", durationSec = 240,
                filePath = "/tmp/n1.mp3", thumbnailPath = null,
                category = "NAAT",
            ),
        )
        val arc = AiGeminiIdeasPolicy.arcOrder(
            songs, ContentCategory.SONGS,
        )
        assertEquals(listOf(1L), arc.map { it.first.id })
    }
}
