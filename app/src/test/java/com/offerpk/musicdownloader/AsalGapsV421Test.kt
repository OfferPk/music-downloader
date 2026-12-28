package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiGeminiIdeasPolicy
import com.offerpk.musicdownloader.ai.AiNetworkPolicy
import com.offerpk.musicdownloader.ai.AiRecordEvent
import com.offerpk.musicdownloader.ai.AiRecordPolicy
import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.data.BackupRestorePolicy
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.download.DownloadScheduler
import com.offerpk.musicdownloader.download.PodcastCheckRetryPolicy
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioCategory
import com.offerpk.musicdownloader.playback.RadioStation
import com.offerpk.musicdownloader.playback.normalizeCarText
import com.offerpk.musicdownloader.podcast.PodcastUrduPolicy
import com.offerpk.musicdownloader.ui.LibraryListLogic
import com.offerpk.musicdownloader.ui.LibrarySearchText
import com.offerpk.musicdownloader.ui.LibrarySort
import com.offerpk.musicdownloader.ui.RadioListLogic
import com.offerpk.musicdownloader.ui.formatFileSize
import com.offerpk.musicdownloader.ui.formatTotalDuration
import com.offerpk.musicdownloader.update.UpdateDownloadPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v4.21 asal gaps. */
class AsalGapsV421Test {

    @Test fun captiveSchedulerWakeIsBounded() {
        assertEquals(
            900L,
            DownloadScheduler.wakeDelaySeconds(
                0, requireWifi = true, requireCharging = false,
                wifiPresent = false,
            ),
        )
        assertNull(
            DownloadScheduler.wakeDelaySeconds(
                0, requireWifi = true, requireCharging = false,
                wifiPresent = true,
            ),
        )
    }

    @Test fun aiAutoNetworkNeedsValidatedInternet() {
        assertTrue(AiNetworkPolicy.meteredOrUnknown(false, false))
        assertFalse(AiNetworkPolicy.meteredOrUnknown(true, false))
        assertTrue(AiNetworkPolicy.meteredOrUnknown(true, true))
    }

    @Test fun updaterChunkedBodiesDoNotTrapRetry() {
        assertTrue(
            UpdateDownloadPolicy.unknownLengthNeedsFreshRequest(
                200, -1L, 100L,
            ),
        )
        assertFalse(
            UpdateDownloadPolicy.unknownLengthNeedsFreshRequest(
                200, -1L, 0L,
            ),
        )
        assertTrue(
            UpdateDownloadPolicy.bodyMatchesAsset(
                206, -1L, 100L, 1000L,
                "bytes 100-999/1000",
            ),
        )
        assertFalse(
            UpdateDownloadPolicy.bodyMatchesAsset(
                206, -1L, 100L, 1000L,
                "bytes 100-999/2000",
            ),
        )
    }

    @Test fun podcastCheckRetryIsBounded() {
        assertTrue(PodcastCheckRetryPolicy.shouldRetry(0))
        assertTrue(PodcastCheckRetryPolicy.shouldRetry(2))
        assertFalse(PodcastCheckRetryPolicy.shouldRetry(3))
    }

    @Test fun tombstoneSpellingVariantsStayDeleted() {
        val stone = AiGeminiIdeasPolicy.tombstoneFor(
            "Don't Go", "Ali & Sara", 240L,
            ContentCategory.SONGS,
        )
        assertTrue(
            AiGeminiIdeasPolicy.isTombstoned(
                "Dont Go (Nightcore)", "Ali and Sara", 180L,
                listOf(stone), ContentCategory.SONGS,
            ),
        )
        assertTrue(
            AiGeminiIdeasPolicy.isTombstoned(
                "Don't Go (Bass Boosted)", "Ali & Sara", 240L,
                listOf(stone), ContentCategory.SONGS,
            ),
        )
        // Arabic presentation forms fold to ordinary letters.
        assertEquals(
            AiGeminiIdeasPolicy.normalizeKey("محمد"),
            AiGeminiIdeasPolicy.normalizeKey("ﻣﺤﻤﺪ"),
        )
        assertNotEquals(
            AiGeminiIdeasPolicy.normalizeKey("कि"),
            AiGeminiIdeasPolicy.normalizeKey("का"),
        )
    }

    @Test fun skippedSongTeachesDislikeExplicitUnkeepWins() {
        val song = Song(
            id = 1, videoId = "v1", title = "Sad Dil",
            uploader = "Skip Singer", durationSec = 200,
            filePath = "/tmp/v1.mp3", thumbnailPath = null,
            category = "SONGS", dateAdded = 1L,
        )
        val record = AiRecordEvent(
            videoId = "v1", skips = 5, earlySkips = 5,
            kept = true, keptChoice = false,
            category = ContentCategory.SONGS,
        )
        assertTrue(AiRecordPolicy.signalWeight(record) < 0.0)
        val profile = AiSongsPolicy.profiles(
            listOf(song), emptyList(), listOf(record),
            nowMs = 1_000_000L,
        ).first { it.category == ContentCategory.SONGS }
        assertFalse(
            profile.artists.any { it.first == "Skip Singer" },
        )
    }

    @Test fun backupDjAndDateAddedTruth() {
        assertTrue(
            BackupRestorePolicy.djMeasurementRestorable(
                240, 242, 0.7f, 0.9f,
            ),
        )
        assertFalse(
            BackupRestorePolicy.djMeasurementRestorable(
                240, 300, 0.7f, 0.9f,
            ),
        )
        assertFalse(
            BackupRestorePolicy.djMeasurementRestorable(
                240, 240, null, 0.9f,
            ),
        )
        assertEquals(
            100L,
            BackupRestorePolicy.mergedDateAddedMs(200L, 100L),
        )
        assertEquals(
            200L,
            BackupRestorePolicy.mergedDateAddedMs(200L, 300L),
        )
        assertEquals(
            200L,
            BackupRestorePolicy.mergedDateAddedMs(200L, null),
        )
    }

    @Test fun noCaptionsNegativeCacheFreshness() {
        val now = 10L * 24 * 60 * 60 * 1000
        assertTrue(
            PodcastUrduPolicy.noCaptionsFresh(now - 1000, now),
        )
        assertFalse(
            PodcastUrduPolicy.noCaptionsFresh(
                now - PodcastUrduPolicy.NO_CAPTIONS_TTL_MS - 1,
                now,
            ),
        )
        assertFalse(PodcastUrduPolicy.noCaptionsFresh(0, now))
    }

    private fun station(
        uuid: String,
        name: String,
        url: String = "https://x.example/s",
    ) = RadioStation(
        uuid = uuid, name = name, country = "", tags = "",
        language = "", streamUrl = url, favicon = null,
        bitrate = 64, codec = "MP3", votes = 0,
    )

    @Test fun radioUrduTagsRequestedAndFavouriteHeals() {
        assertTrue(
            RadioBrowser.categoryFilters(RadioCategory.ISLAMIC)
                .contains("tag" to "نعت"),
        )
        assertTrue(
            RadioBrowser.categoryFilters(RadioCategory.URDU)
                .contains("tag" to "اردو"),
        )
        val favourite = station("u1", "Fav", "https://old.example/s")
        val refreshed = RadioBrowser.refreshFavourites(
            listOf(favourite),
            listOf(station("u1", "Fav", "https://new.example/s")),
        )
        assertEquals(1, refreshed.size)
        assertEquals(
            "https://new.example/s", refreshed.single().streamUrl,
        )
        assertEquals(
            listOf(favourite),
            RadioBrowser.refreshFavourites(
                listOf(favourite),
                listOf(station("other", "Other")),
            ),
        )
    }

    @Test fun searchMarksRelevanceAndRadioAlias() {
        assertNotEquals(
            LibrarySearchText.normalize("कि"),
            LibrarySearchText.normalize("का"),
        )
        assertNotEquals(
            normalizeCarText("ਦਿਲ"),
            normalizeCarText("ਦਾਲ"),
        )
        fun song(id: Long, title: String) = Song(
            id = id, videoId = "v$id", title = title,
            uploader = "Artist", durationSec = 200,
            filePath = "/tmp/$id.mp3", thumbnailPath = null,
            category = "SONGS", dateAdded = id,
        )
        val shown = LibraryListLogic.searchAndSort(
            listOf(song(2, "My Dil Song"), song(1, "Dil")),
            "dil", LibrarySort.NEWEST,
        )
        assertEquals("Dil", shown.first().title)
        assertTrue(
            RadioListLogic.matchesSearchScope(
                station("u2", "دل ایف ایم"), "dil",
            ),
        )
    }

    @Test fun urduFormatGrammarAndUnits() {
        assertEquals("1 گھنٹہ", formatTotalDuration(3600, true))
        assertEquals(
            "2 گھنٹے 5 منٹ", formatTotalDuration(7500, true),
        )
        assertEquals("2h", formatTotalDuration(7200, false))
        assertEquals(
            "12.4 ایم بی",
            formatFileSize(13_000_000L, urdu = true),
        )
        assertEquals(
            "12.4 MB",
            formatFileSize(13_000_000L, urdu = false),
        )
    }
}
