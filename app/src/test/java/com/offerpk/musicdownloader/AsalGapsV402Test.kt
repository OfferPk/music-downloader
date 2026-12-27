package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.download.BatchLinkIntake
import com.offerpk.musicdownloader.download.BatchLinkStatus
import com.offerpk.musicdownloader.download.DownloadQueueUx
import com.offerpk.musicdownloader.download.PrivateHostGuard
import com.offerpk.musicdownloader.download.extractFirstUrl
import com.offerpk.musicdownloader.playback.QueueSearchPolicy
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioCategory
import com.offerpk.musicdownloader.playback.RadioStation
import com.offerpk.musicdownloader.ui.PodcastUrduDriverAction
import com.offerpk.musicdownloader.ui.PodcastUrduDriverPolicy
import com.offerpk.musicdownloader.update.UpdateDownloadPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AsalGapsV402Test {

    @Test
    fun pendingSameLinkCategoryVariantsBothSurvive() {
        val decoded = DownloadQueueUx.decodePending(
            DownloadQueueUx.encodePending(
                listOf(
                    DownloadQueueUx.PendingJob(
                        "youtube", "https://y/1",
                        ContentCategory.SONGS, "AUDIO",
                    ),
                    DownloadQueueUx.PendingJob(
                        "youtube", "https://y/1",
                        ContentCategory.NAAT, "AUDIO",
                    ),
                    DownloadQueueUx.PendingJob(
                        "youtube", "https://y/1",
                        ContentCategory.SONGS, "VIDEO",
                    ),
                    // Compatible copy collapses into known pair.
                    DownloadQueueUx.PendingJob(
                        "youtube", "https://y/1",
                    ),
                ),
            ),
        )
        assertEquals(3, decoded.size)
        assertEquals(
            setOf(
                ContentCategory.SONGS to "AUDIO",
                ContentCategory.NAAT to "AUDIO",
                ContentCategory.SONGS to "VIDEO",
            ),
            decoded.map { it.category to it.options }.toSet(),
        )
    }

    @Test
    fun shareFallbackRejectsCredentialsAndTokens() {
        assertNull(
            extractFirstUrl(
                "https://user:pass@example.com/song.mp3",
            ),
        )
        assertNull(
            extractFirstUrl(
                "https://example.com/song.mp3?refresh_token=abc",
            ),
        )
        assertEquals(
            "https://example.com/song.mp3?id=7",
            extractFirstUrl(
                "https://example.com/song.mp3?id=7",
            ),
        )
    }

    @Test
    fun mappedIpv6PrivateFormsRejected() {
        for (host in listOf(
            "::ffff:172.16.0.1",
            "::ffff:169.254.1.1",
            "::ffff:ac10:0001",
            "0:0:0:0:0:ffff:192.168.1.1",
            "::ffff:7f00:0001",
        )) {
            assertTrue(host, PrivateHostGuard.isPrivateOrLocalHost(host))
        }
        assertFalse(
            PrivateHostGuard.isPrivateOrLocalHost(
                "::ffff:8.8.8.8",
            ),
        )
    }

    @Test
    fun batchSensitiveParamsAndSignedWebParams() {
        val result = BatchLinkIntake.parse(
            "https://example.com/a.mp3?refresh_token=x\n" +
                "https://example.com/b.mp3?sig=abc&t=123&s=zz",
        )
        assertEquals(
            BatchLinkStatus.PRIVATE_LOOKING,
            result.items[0].status,
        )
        // sig is sensitive too; signed s/t alone stay.
        assertEquals(
            BatchLinkStatus.PRIVATE_LOOKING,
            result.items[1].status,
        )
        assertEquals(
            "https://example.com/b.mp3?s=zz&t=123",
            BatchLinkIntake.normalizeWebUrl(
                "https://example.com/b.mp3?t=123&s=zz",
            ),
        )
        assertNull(
            BatchLinkIntake.normalizeWebUrl(
                "https://example.com:99999/b.mp3",
            ),
        )
    }

    @Test
    fun updateLaunchResumeGate() {
        assertEquals(
            UpdateDownloadPolicy.LaunchResumeGate.WAIT_INSTALLING,
            UpdateDownloadPolicy.launchResumeGate(
                installing = true,
                wifiOnlyDownloads = false,
                metered = false,
            ),
        )
        assertEquals(
            UpdateDownloadPolicy.LaunchResumeGate.WAIT_WIFI,
            UpdateDownloadPolicy.launchResumeGate(
                installing = false,
                wifiOnlyDownloads = true,
                metered = true,
            ),
        )
        assertEquals(
            UpdateDownloadPolicy.LaunchResumeGate.RESUME,
            UpdateDownloadPolicy.launchResumeGate(
                installing = false,
                wifiOnlyDownloads = true,
                metered = false,
            ),
        )
        assertFalse(UpdateDownloadPolicy.checkMayPublish(1, 2))
        assertTrue(UpdateDownloadPolicy.checkMayPublish(2, 2))
    }

    @Test
    fun podcastUrduExactEpisodeOnly() {
        assertEquals(
            PodcastUrduDriverAction.STOP,
            PodcastUrduDriverPolicy.decide(
                urduChosen = true,
                playingVideoId = "epB",
                podcastStreamActive = true,
                playerPodcastVideoId = "epA",
                activeVideoId = "epA",
            ),
        )
        assertEquals(
            PodcastUrduDriverAction.TICK,
            PodcastUrduDriverPolicy.decide(
                urduChosen = true,
                playingVideoId = "epA",
                podcastStreamActive = true,
                playerPodcastVideoId = "epA",
                activeVideoId = "epA",
            ),
        )
    }

    @Test
    fun queueSearchUrduNormalization() {
        val rows = QueueSearchPolicy.displayRows(
            upcoming = listOf("نعت شریف ۲۰۲۴", "Song One"),
            currentIndex = 0,
            query = "نعت شريف 2024",
            searchableFields = { listOf(it) },
        )
        assertEquals(1, rows.size)
        assertEquals(1, rows[0].queueIndex)
    }

    @Test
    fun radioUrduScriptTagsMatch() {
        fun station(tags: String, language: String) = RadioStation(
            uuid = "u", name = "R", country = "Pakistan",
            tags = tags, language = language,
            streamUrl = "https://example.com/s",
            favicon = null, bitrate = 128, codec = "MP3",
            votes = 1,
        )
        assertTrue(
            RadioBrowser.matchesCategory(
                station("اردو", "اردو"), RadioCategory.URDU,
            ),
        )
        assertTrue(
            RadioBrowser.matchesCategory(
                station("قرآن", ""), RadioCategory.ISLAMIC,
            ),
        )
        assertTrue(
            RadioBrowser.matchesCategory(
                station("پنجابی", ""), RadioCategory.PUNJABI,
            ),
        )
        assertTrue(
            RadioBrowser.categoryFilters(RadioCategory.ISLAMIC)
                .contains("tag" to "quran"),
        )
        assertTrue(
            RadioBrowser.categoryFilters(RadioCategory.LOFI)
                .contains("tag" to "chillout"),
        )
    }
}
