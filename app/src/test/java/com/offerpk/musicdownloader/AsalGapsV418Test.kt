package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiGeminiIdeasPolicy
import com.offerpk.musicdownloader.ai.AiIndexEntry
import com.offerpk.musicdownloader.ai.AiIndexPolicy
import com.offerpk.musicdownloader.ai.PodcastAiPolicy
import com.offerpk.musicdownloader.data.BackupPodcastSubscription
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.radioFavouritesOverflow
import com.offerpk.musicdownloader.data.restrictiveBackupSubscription
import com.offerpk.musicdownloader.download.CookieStore
import com.offerpk.musicdownloader.download.DownloadScheduler
import com.offerpk.musicdownloader.download.ScheduleConfig
import com.offerpk.musicdownloader.download.ScheduleScope
import com.offerpk.musicdownloader.playback.QueueSyncPolicy
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioCategory
import com.offerpk.musicdownloader.playback.RadioStation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v4.18 asal gaps. */
class AsalGapsV418Test {

    @Test fun schedulerWakeNeedsActualConditions() {
        assertNull(
            DownloadScheduler.wakeDelaySeconds(
                0, true, true,
                wifiPresent = true, chargingPresent = true,
            ),
        )
        assertEquals(
            900L, // v4.21 captive Wi-Fi bounded recheck
            DownloadScheduler.wakeDelaySeconds(
                0, true, false, wifiPresent = false,
            ),
        )
        val podcastsOnly = ScheduleConfig(
            enabled = true, scope = ScheduleScope.PODCASTS,
        )
        assertFalse(
            DownloadScheduler.heldInScope(
                podcastsOnly, songHeld = true,
                podcastHeld = false,
            ),
        )
        assertTrue(
            DownloadScheduler.heldInScope(
                podcastsOnly, songHeld = false,
                podcastHeld = true,
            ),
        )
    }

    @Test fun cookieExactGoogleNameAndExpiryBoundary() {
        assertTrue(
            CookieStore.googleCookieNameAllowed("__Secure-1PSID"),
        )
        assertTrue(
            CookieStore.googleCookieNameAllowed(
                "__Secure-3PAPISIDTS",
            ),
        )
        assertFalse(
            CookieStore.googleCookieNameAllowed(
                "__Secure-XYZPSIDevil",
            ),
        )
        val line = ".youtube.com\tTRUE\t/\tTRUE\t1000\tSID\tv"
        val summary = CookieStore.parse(line, 1_000L)
        assertEquals(1, summary?.expired)
    }

    @Test fun indexUnknownTitlePassesWrongCategoryBlocks() {
        assertNull(
            AiGeminiIdeasPolicy.gateBlock(
                "Pasoori", "Ali Sethi", 240,
                ContentCategory.SONGS, emptyList(), emptySet(),
                unknownAllowed = true,
            ),
        )
        assertTrue(
            AiGeminiIdeasPolicy.gateBlock(
                "Beautiful Naat", "Someone", 240,
                ContentCategory.SONGS, emptyList(), emptySet(),
                unknownAllowed = true,
            ) != null,
        )
    }

    @Test fun podcastPluralAndSafeReason() {
        assertTrue(
            PodcastAiPolicy.passesPodcastGate(
                "Best Podcasts Episode 12", "Show", 1800,
            ),
        )
        assertFalse(
            PodcastAiPolicy.passesPodcastGate(
                "Beautiful Naat Podcasts", "Show", 1800,
            ),
        )
        assertEquals(
            "", PodcastAiPolicy.safeReason("Ye suno, acha hai"),
        )
        assertEquals(
            "", PodcastAiPolicy.safeReason("Acha\u202E hai"),
        )
        assertEquals(
            "آپ کے لیے موزوں ہے",
            PodcastAiPolicy.safeReason("آپ کے لیے موزوں ہے"),
        )
    }

    @Test fun backupRestoreOnlyMoreRestrictive() {
        val sub = BackupPodcastSubscription(
            url = "https://example.com/feed",
            autoDownload = true, autoWifiOnly = false,
        )
        assertTrue(restrictiveBackupSubscription(sub).autoWifiOnly)
        val stations = (1..205).map {
            RadioStation(
                uuid = "s$it", name = "Station $it",
                country = "", tags = "", language = "",
                streamUrl = "https://example.com/$it",
                favicon = null,
                bitrate = 0, codec = "", votes = 0,
            )
        }
        assertEquals(
            5,
            radioFavouritesOverflow(
                RadioBrowser.encodeStations(stations.take(190)),
                RadioBrowser.encodeStations(stations.drop(190)),
            ),
        )
    }

    @Test fun freshDisplayKeepsOrderAndCategory() {
        val shown = Song(
            id = 7, videoId = "v", title = "Old",
            uploader = "A", durationSec = 10,
            filePath = "/old", thumbnailPath = null,
            isFavourite = false, category = "NAAT",
        )
        val fresh = shown.copy(
            title = "New", isFavourite = true,
            category = "SONGS", filePath = "/new",
        )
        val merged = QueueSyncPolicy.freshDisplay(
            listOf(shown), listOf(fresh),
        )[0]
        assertEquals("New", merged.title)
        assertTrue(merged.isFavourite)
        assertEquals("NAAT", merged.category)
        assertEquals("/old", merged.filePath)
    }

    @Test fun indexReverseMatchNeedsCoverage() {
        val entry = AiIndexEntry(
            name = "Dil Diyan Gallan",
            artist = "Atif Aslam",
            category = ContentCategory.SONGS,
            source = "dil diyan gallan atif",
            score = 1, date = "2026-12-28",
        )
        assertFalse(
            AiIndexPolicy.matchesEntry(
                entry, "Dil", "Atif Aslam",
            ),
        )
        assertTrue(
            AiIndexPolicy.matchesEntry(
                entry, "Dil Diyan Gallan", "Atif Aslam",
            ),
        )
    }

    @Test fun radioHindiDevanagari() {
        val station = RadioStation(
            uuid = "h", name = "Station", country = "",
            tags = "", language = "हिन्दी",
            streamUrl = "u", favicon = null,
            bitrate = 0, codec = "", votes = 0,
        )
        assertTrue(
            RadioBrowser.matchesCategory(
                station, RadioCategory.HINDI,
            ),
        )
    }
}
