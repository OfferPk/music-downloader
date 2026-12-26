package com.offerpk.musicdownloader.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v3.76: provenance, unsubscribe dequeue, Wi-Fi pause, new total. */
class PodcastV376Test {

    private fun ep(
        id: String,
        status: PodcastDownloadStatus,
        source: String = "",
        autoWifiOnly: Boolean = false,
        autoQueued: Boolean = false,
    ) = PodcastEpisode(
        id = id, url = "https://www.youtube.com/watch?v=$id",
        title = id, status = status,
        sourceSubscriptionUrl = source,
        autoWifiOnly = autoWifiOnly,
        autoQueued = autoQueued,
    )

    @Test
    fun unsubscribeDequeuesOnlyThatSourceQueuedWork() {
        val url = "https://www.youtube.com/@show/videos"
        val episodes = listOf(
            ep("a", PodcastDownloadStatus.QUEUED, url, autoQueued = true),
            ep("b", PodcastDownloadStatus.WAITING_WIFI, url, autoQueued = true),
            ep("c", PodcastDownloadStatus.DOWNLOADING, url),
            ep("d", PodcastDownloadStatus.DOWNLOADED, url),
            ep("e", PodcastDownloadStatus.QUEUED),
            ep("f", PodcastDownloadStatus.QUEUED, "other"),
        )
        val out = PodcastEpisodePlanner.dequeueSubscription(episodes, url)
        assertEquals(PodcastDownloadStatus.NOT_DOWNLOADED, out[0].status)
        assertEquals(PodcastDownloadStatus.NOT_DOWNLOADED, out[1].status)
        assertEquals(PodcastDownloadStatus.DOWNLOADING, out[2].status)
        assertEquals(PodcastDownloadStatus.DOWNLOADED, out[3].status)
        assertEquals(PodcastDownloadStatus.QUEUED, out[4].status)
        assertEquals(PodcastDownloadStatus.QUEUED, out[5].status)
        assertEquals(episodes, PodcastEpisodePlanner.dequeueSubscription(episodes, ""))
    }

    @Test
    fun codecRoundTripsProvenanceAndOldSavesStayManual() {
        val url = "https://www.youtube.com/@show/videos"
        val encoded = PodcastEpisodeStoreCodec.encode(
            listOf(ep("a", PodcastDownloadStatus.QUEUED, url, true)),
        )
        val decoded = PodcastEpisodeStoreCodec.decode(encoded)
        assertEquals(url, decoded.single().sourceSubscriptionUrl)
        assertTrue(decoded.single().autoWifiOnly)
        // 11-field old save: no auto rule, no provenance.
        val old = listOf(
            "a", "https://www.youtube.com/watch?v=a", "t", "s",
            "0", "0", "false", "QUEUED", "", "0", "0",
        ).joinToString("\t") {
            java.net.URLEncoder.encode(it, "UTF-8")
        }
        val oldDecoded = PodcastEpisodeStoreCodec.decode(old).single()
        assertEquals("", oldDecoded.sourceSubscriptionUrl)
        assertFalse(oldDecoded.autoWifiOnly)
    }

    @Test
    fun toggleOnRetroactiveAndQueuedUpgrade() {
        val url = "https://www.youtube.com/@show/videos"
        val episodes = listOf(
            ep("a", PodcastDownloadStatus.QUEUED, url, autoQueued = true),
            ep("b", PodcastDownloadStatus.QUEUED),
        )
        val out = PodcastEpisodePlanner.applyAutoWifiOnly(
            episodes, url, metered = true,
        )
        assertTrue(out[0].autoWifiOnly)
        assertEquals(PodcastDownloadStatus.WAITING_WIFI, out[0].status)
        assertFalse(out[1].autoWifiOnly)
        val upgraded = PodcastEpisodePlanner.enqueue(
            episodes, "a", wifiOnly = false, metered = true,
            forceWifiOnly = true,
        )
        assertTrue(upgraded[0].autoWifiOnly)
        assertEquals(PodcastDownloadStatus.QUEUED, upgraded[0].status)
    }

    @Test
    fun meteredPauseOnlyForGatedDownloading() {
        val gated = ep(
            "a", PodcastDownloadStatus.DOWNLOADING,
            autoWifiOnly = true,
        )
        val manual = ep("b", PodcastDownloadStatus.DOWNLOADING)
        assertTrue(
            PodcastEpisodePlanner.shouldPauseForMetered(
                gated, globalWifiOnly = false, metered = true,
            ),
        )
        assertTrue(
            PodcastEpisodePlanner.shouldPauseForMetered(
                manual, globalWifiOnly = true, metered = true,
            ),
        )
        assertFalse(
            PodcastEpisodePlanner.shouldPauseForMetered(
                manual, globalWifiOnly = false, metered = true,
            ),
        )
        assertFalse(
            PodcastEpisodePlanner.shouldPauseForMetered(
                gated, globalWifiOnly = true, metered = false,
            ),
        )
        val paused = PodcastEpisodePlanner.pauseForWifi(
            listOf(gated), "a",
        )
        assertEquals(
            PodcastDownloadStatus.WAITING_WIFI, paused.single().status,
        )
        assertTrue(paused.single().autoWifiOnly)
    }

    @Test
    fun checkSummaryNewTotalSumsAndDropsOnUnsubscribe() {
        val subs = listOf(
            PodcastSubscription(
                url = "https://www.youtube.com/@a/videos",
                lastNewCount = 3,
            ),
            PodcastSubscription(
                url = "https://www.youtube.com/@b/videos",
                lastNewCount = -2,
            ),
            PodcastSubscription(
                url = "https://www.youtube.com/@c/videos",
                lastNewCount = 5,
            ),
        )
        val now = 1_000_000L
        assertEquals(
            8,
            PodcastSubscriptionPlanner.checkSummary(subs, now).newTotal,
        )
        val after = PodcastSubscriptionPlanner.unsubscribe(
            subs, subs[2].url,
        )
        assertEquals(
            3,
            PodcastSubscriptionPlanner.checkSummary(after, now).newTotal,
        )
    }
}
