package com.offerpk.musicdownloader.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PodcastSubscriptionsTest {

    private fun entry(id: String, show: String = "Show A") =
        PodcastFeedEntry(id = id, title = "Ep $id", show = show)

    private fun episode(
        id: String,
        played: Boolean = false,
        status: PodcastDownloadStatus =
            PodcastDownloadStatus.DOWNLOADED,
        fileName: String? = "podcast-$id.m4a",
        sizeBytes: Long = 100L,
    ) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = "Ep $id",
        played = played,
        status = status,
        fileName = fileName,
        sizeBytes = sizeBytes,
    )

    @Test
    fun normalizeAcceptsHandleChannelAndPlaylist() {
        assertEquals(
            "https://www.youtube.com/@someshow/videos",
            PodcastSubscriptionPlanner
                .normalizeSubscriptionUrl("@SomeShow"),
        )
        assertEquals(
            "https://www.youtube.com/@someshow/videos",
            PodcastSubscriptionPlanner.normalizeSubscriptionUrl(
                "https://www.youtube.com/@SomeShow",
            ),
        )
        assertEquals(
            "https://www.youtube.com/@someshow/videos",
            PodcastSubscriptionPlanner.normalizeSubscriptionUrl(
                "youtube.com/@SomeShow/videos?si=xyz",
            ),
        )
        val channelId = "UC" + "a".repeat(22)
        assertEquals(
            "https://www.youtube.com/channel/$channelId/videos",
            PodcastSubscriptionPlanner.normalizeSubscriptionUrl(
                "https://m.youtube.com/channel/$channelId",
            ),
        )
        assertEquals(
            "https://www.youtube.com/playlist?list=PLabc1234567",
            PodcastSubscriptionPlanner.normalizeSubscriptionUrl(
                "https://www.youtube.com/playlist?list=PLabc1234567",
            ),
        )
        // A watch link carrying a playlist subscribes to the list.
        assertEquals(
            "https://www.youtube.com/playlist?list=PLabc1234567",
            PodcastSubscriptionPlanner.normalizeSubscriptionUrl(
                "https://www.youtube.com/watch?v=abc12345678" +
                    "&list=PLabc1234567",
            ),
        )
    }

    @Test
    fun normalizeRefusesVideoAndForeignLinks() {
        assertNull(
            PodcastSubscriptionPlanner.normalizeSubscriptionUrl(
                "https://www.youtube.com/watch?v=abc12345678",
            ),
        )
        assertNull(
            PodcastSubscriptionPlanner.normalizeSubscriptionUrl(
                "https://youtu.be/abc12345678",
            ),
        )
        assertNull(
            PodcastSubscriptionPlanner.normalizeSubscriptionUrl(
                "https://example.com/@SomeShow",
            ),
        )
        assertNull(
            PodcastSubscriptionPlanner.normalizeSubscriptionUrl("  "),
        )
        assertNull(
            PodcastSubscriptionPlanner.normalizeSubscriptionUrl(
                "not a link",
            ),
        )
    }

    @Test
    fun subscribeTwiceKeepsOne() {
        val url = "https://www.youtube.com/@someshow/videos"
        val once = PodcastSubscriptionPlanner.subscribe(
            emptyList(), url, nowMs = 1L,
        )
        val twice = PodcastSubscriptionPlanner.subscribe(
            once, url, nowMs = 2L,
        )
        assertEquals(1, twice.size)
        assertEquals(1L, twice[0].addedAtMs)
        assertTrue(
            PodcastSubscriptionPlanner.unsubscribe(twice, url).isEmpty(),
        )
    }

    @Test
    fun firstCheckSeedsBaselineWithoutFlooding() {
        val sub = PodcastSubscription(
            url = "https://www.youtube.com/@someshow/videos",
        )
        val (updated, newEntries) =
            PodcastSubscriptionPlanner.applyCheck(
                sub,
                listOf(entry("id2"), entry("id1")),
                existingEpisodeIds = emptySet(),
                nowMs = 5_000L,
            )
        assertTrue(newEntries.isEmpty())
        assertEquals(0, updated.lastNewCount)
        assertEquals(5_000L, updated.lastCheckedMs)
        assertEquals("Show A", updated.title)
        assertEquals(listOf("id2", "id1"), updated.seenIds)
    }

    @Test
    fun laterCheckFindsOnlyGenuinelyNew() {
        val sub = PodcastSubscription(
            url = "https://www.youtube.com/@someshow/videos",
            lastCheckedMs = 5_000L,
            seenIds = listOf("id2", "id1"),
        )
        val (updated, newEntries) =
            PodcastSubscriptionPlanner.applyCheck(
                sub,
                // id3 new, id2 seen, id4 already added by hand.
                listOf(entry("id3"), entry("id2"), entry("id4")),
                existingEpisodeIds = setOf("id4"),
                nowMs = 9_000L,
            )
        assertEquals(listOf("id3"), newEntries.map { it.id })
        assertEquals(1, updated.lastNewCount)
        assertEquals(
            listOf("id3", "id2", "id4", "id1"), updated.seenIds,
        )
    }

    @Test
    fun failedCheckKeepsBaselineAndRecordsError() {
        val sub = PodcastSubscription(
            url = "u", lastCheckedMs = 5_000L,
            seenIds = listOf("id1"),
        )
        val failed = PodcastSubscriptionPlanner.applyCheckFailure(
            sub, "No internet",
        )
        assertEquals(5_000L, failed.lastCheckedMs)
        assertEquals(listOf("id1"), failed.seenIds)
        assertEquals("No internet", failed.lastError)
    }

    @Test
    fun autoDownloadWifiRules() {
        val off = PodcastSubscription(url = "u")
        assertEquals(
            PodcastAutoDownload.OFF,
            PodcastSubscriptionPlanner.autoDownloadDecision(
                off, metered = false,
            ),
        )
        val wifiOnly = off.copy(
            autoDownload = true, autoWifiOnly = true,
        )
        assertEquals(
            PodcastAutoDownload.QUEUE_WIFI_ONLY,
            PodcastSubscriptionPlanner.autoDownloadDecision(
                wifiOnly, metered = true,
            ),
        )
        assertEquals(
            PodcastAutoDownload.QUEUE,
            PodcastSubscriptionPlanner.autoDownloadDecision(
                wifiOnly, metered = false,
            ),
        )
        val anyNetwork = off.copy(
            autoDownload = true, autoWifiOnly = false,
        )
        assertEquals(
            PodcastAutoDownload.QUEUE,
            PodcastSubscriptionPlanner.autoDownloadDecision(
                anyNetwork, metered = true,
            ),
        )
    }

    @Test
    fun wifiOnlyEpisodeNeverStartsOnMeteredData() {
        val held = episode(
            "held1234567",
            status = PodcastDownloadStatus.WAITING_WIFI,
        ).copy(autoWifiOnly = true)
        val free = episode(
            "free1234567",
            status = PodcastDownloadStatus.QUEUED,
        )
        // Metered: the held episode is skipped, the free one runs.
        assertEquals(
            "free1234567",
            PodcastEpisodePlanner.nextToDownload(
                listOf(held, free), wifiOnly = false, metered = true,
            )?.id,
        )
        assertNull(
            PodcastEpisodePlanner.nextToDownload(
                listOf(held), wifiOnly = false, metered = true,
            ),
        )
        // On Wi-Fi the held episode may start.
        assertEquals(
            "held1234567",
            PodcastEpisodePlanner.nextToDownload(
                listOf(held), wifiOnly = false, metered = false,
            )?.id,
        )
    }

    @Test
    fun enqueueForceWifiOnlyWaitsAndManualTapClears() {
        val ep = episode(
            "ep123456789",
            status = PodcastDownloadStatus.NOT_DOWNLOADED,
            fileName = null,
        )
        val queued = PodcastEpisodePlanner.enqueue(
            listOf(ep), ep.id,
            wifiOnly = false, metered = true, forceWifiOnly = true,
        )[0]
        assertEquals(
            PodcastDownloadStatus.WAITING_WIFI, queued.status,
        )
        assertTrue(queued.autoWifiOnly)
        // A manual Download tap is the user's explicit choice.
        val manual = PodcastEpisodePlanner.enqueue(
            listOf(queued.copy(
                status = PodcastDownloadStatus.NOT_DOWNLOADED,
            )),
            ep.id, wifiOnly = false, metered = true,
        )[0]
        assertEquals(PodcastDownloadStatus.QUEUED, manual.status)
        assertFalse(manual.autoWifiOnly)
    }

    @Test
    fun playedCleanupOnlyNamesPlayedDownloads() {
        val episodes = listOf(
            episode("played12345", played = true, sizeBytes = 300L),
            episode("unplayed123", played = false),
            episode(
                "stream12345", played = true,
                status = PodcastDownloadStatus.NOT_DOWNLOADED,
                fileName = null,
            ),
            // A library-looking file name is never a candidate.
            episode(
                "sneaky12345", played = true,
                fileName = "song.mp3",
            ),
        )
        val candidates = PodcastSubscriptionPlanner
            .playedCleanupCandidates(episodes)
        assertEquals(listOf("played12345"), candidates.map { it.id })
        assertEquals(
            300L,
            PodcastSubscriptionPlanner.playedCleanupBytes(episodes),
        )
    }

    @Test
    fun checkDueHonoursTwelveHourCadence() {
        val hour = 60L * 60L * 1000L
        assertTrue(PodcastSubscriptionPlanner.checkDue(0L, 1L))
        assertFalse(
            PodcastSubscriptionPlanner.checkDue(1_000L, 1_000L + 11 * hour),
        )
        assertTrue(
            PodcastSubscriptionPlanner.checkDue(1_000L, 1_000L + 12 * hour),
        )
    }

    @Test
    fun subscriptionCodecRoundTripsAndSkipsCorrupt() {
        val sub = PodcastSubscription(
            url = "https://www.youtube.com/@someshow/videos",
            title = "Some\tShow",
            autoDownload = true,
            autoWifiOnly = false,
            lastCheckedMs = 5_000L,
            lastNewCount = 2,
            lastError = "No internet",
            seenIds = listOf("id2", "id1"),
            addedAtMs = 1_000L,
        )
        val encoded = PodcastSubscriptionStoreCodec.encode(listOf(sub))
        assertEquals(
            listOf(sub),
            PodcastSubscriptionStoreCodec.decode(encoded),
        )
        assertEquals(
            listOf(sub),
            PodcastSubscriptionStoreCodec.decode(
                "garbage line\n$encoded",
            ),
        )
        assertTrue(PodcastSubscriptionStoreCodec.decode(null).isEmpty())
    }

    @Test
    fun episodeCodecKeepsAutoWifiOnlyAndReadsOldSaves() {
        val ep = episode("ep123456789").copy(autoWifiOnly = true)
        val decoded = PodcastEpisodeStoreCodec.decode(
            PodcastEpisodeStoreCodec.encode(listOf(ep)),
        )
        assertEquals(listOf(ep), decoded)
        // An old 11-field save (pre-v2.84) still decodes.
        val oldLine = listOf(
            "ep123456789", "https://www.youtube.com/watch?v=ep123456789",
            "Ep", "Show", "0", "0", "false", "NOT_DOWNLOADED", "",
            "0", "1000",
        ).joinToString("\t")
        val old = PodcastEpisodeStoreCodec.decode(oldLine)
        assertEquals(1, old.size)
        assertFalse(old[0].autoWifiOnly)
    }
}
