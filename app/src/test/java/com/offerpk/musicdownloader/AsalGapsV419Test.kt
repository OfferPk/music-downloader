package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiCategoryProfile
import com.offerpk.musicdownloader.ai.AiGeminiIdeasPolicy
import com.offerpk.musicdownloader.ai.AiRecordEvent
import com.offerpk.musicdownloader.ai.AiRecordPolicy
import com.offerpk.musicdownloader.ai.AiSongEntry
import com.offerpk.musicdownloader.ai.AiSongStatus
import com.offerpk.musicdownloader.ai.PodcastAiPolicy
import com.offerpk.musicdownloader.ai.PodcastFeedback
import com.offerpk.musicdownloader.ai.PodcastFeedbackAction
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.MetadataDraft
import com.offerpk.musicdownloader.data.MetadataEditor
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.download.CookieStore
import com.offerpk.musicdownloader.download.DownloadScheduler
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioCategory
import com.offerpk.musicdownloader.playback.RadioStation
import com.offerpk.musicdownloader.playback.parseSmartShuffleSeed
import com.offerpk.musicdownloader.search.SearchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v4.19 asal gaps. */
class AsalGapsV419Test {

    @Test fun insecureLoginCookieDrops() {
        val insecure = ".youtube.com\tTRUE\t/\tFALSE\t9999999999\tSID\tv"
        val secure = ".youtube.com\tTRUE\t/\tTRUE\t9999999999\tSID\tv"
        assertEquals(null, CookieStore.storedImportText(insecure, 1L))
        assertTrue(
            CookieStore.storedImportText(secure, 1L)
                ?.contains("SID") == true,
        )
    }

    @Test fun wakeLandsFiveSecondsIntoMinute() {
        assertEquals(
            6L,
            DownloadScheduler.wakeDelaySeconds(
                1, false, false, secondOfMinute = 59,
            ),
        )
        assertEquals(
            65L,
            DownloadScheduler.wakeDelaySeconds(
                1, false, false, secondOfMinute = 0,
            ),
        )
    }

    @Test fun safeReasonBlocksTumAndZeroWidth() {
        assertEquals("", PodcastAiPolicy.safeReason("tum sun lo"))
        assertEquals("", PodcastAiPolicy.safeReason("تمہارے لیے"))
        assertEquals("", PodcastAiPolicy.safeReason("aap\u200B suniye"))
        assertTrue(
            PodcastAiPolicy.safeReason("aap ke liye munasib hai")
                .isNotBlank(),
        )
    }

    @Test fun radioLofiTokenAndPunjabiGurmukhi() {
        fun station(tags: String, language: String = "") =
            RadioStation(
                uuid = "u", name = "S", country = "",
                tags = tags, language = language,
                streamUrl = "u", favicon = null,
                bitrate = 0, codec = "", votes = 0,
            )
        assertFalse(
            RadioBrowser.matchesCategory(
                station("hello,fitness"), RadioCategory.LOFI,
            ),
        )
        assertTrue(
            RadioBrowser.matchesCategory(
                station("lo fi"), RadioCategory.LOFI,
            ),
        )
        assertTrue(
            RadioBrowser.matchesCategory(
                station("", "ਪੰਜਾਬੀ"), RadioCategory.PUNJABI,
            ),
        )
    }

    @Test fun urduDigitsSeedAndYear() {
        assertEquals(2024L, parseSmartShuffleSeed("۲۰۲۴"))
        val valid = MetadataEditor.validate(
            MetadataDraft("Title", "Artist", year = "۲۰۲۴"),
        )
        assertEquals(2024, valid.metadata?.year)
    }

    @Test fun podcastFeedbackIdempotent() {
        val event = PodcastFeedback(
            "id", "T", "C", PodcastFeedbackAction.LISTEN, 1L,
        )
        val twice = PodcastAiPolicy.feedbackWith(
            PodcastAiPolicy.feedbackWith(emptyList(), event),
            event.copy(atMs = 2L),
        )
        assertEquals(1, twice.size)
        assertEquals(2L, twice.single().atMs)
    }

    @Test fun explicitKeepOffWinsDerived() {
        val entry = AiSongEntry(
            videoId = "v", title = "T", artist = "A",
            category = ContentCategory.SONGS, day = "2026-12-28",
            status = AiSongStatus.DOWNLOADED,
        )
        val song = Song(
            id = 1, videoId = "v", title = "T", uploader = "A",
            durationSec = 100, filePath = "/x",
            thumbnailPath = null, isFavourite = true,
            category = "SONGS", playCount = 3,
        )
        val row = AiRecordPolicy.rows(
            listOf(entry), listOf(song),
            listOf(
                AiRecordEvent(
                    videoId = "v", kept = false,
                    keptChoice = false,
                    category = ContentCategory.SONGS,
                ),
            ),
        ).single()
        assertFalse(row.kept)
    }

    @Test fun reviewSkipsMutedTitleAndShort() {
        val profile = AiCategoryProfile(
            category = ContentCategory.SONGS, weight = 1.0,
            artists = listOf("Liked Artist" to 10.0),
            genres = emptyList(),
            moods = listOf("sad" to 10.0),
        )
        fun result(id: String, title: String, duration: Long) =
            SearchResult(
                videoId = id, title = title,
                artist = "Unknown", durationSec = duration,
                thumbnailUrl = null,
            )
        val rows = AiGeminiIdeasPolicy.reviewCandidates(
            listOf(
                result("a", "Muted Artist sad unknown", 180),
                result("b", "Liked Artist sad unknown", 30),
            ),
            profile, emptySet(), emptyList(),
            setOf("SONGS|muted artist"),
        )
        assertTrue(rows.isEmpty())
    }
}
