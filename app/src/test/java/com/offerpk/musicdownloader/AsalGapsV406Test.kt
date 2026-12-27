package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiGeminiIdeasPolicy
import com.offerpk.musicdownloader.ai.AiMutedSource
import com.offerpk.musicdownloader.ai.AiRecordEvent
import com.offerpk.musicdownloader.ai.AiRecordPolicy
import com.offerpk.musicdownloader.ai.AiReviewItem
import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.download.CookiePlatform
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioCacheEntry
import com.offerpk.musicdownloader.playback.RadioStation
import com.offerpk.musicdownloader.ui.LibrarySearchText
import com.offerpk.musicdownloader.ui.formatDuration
import com.offerpk.musicdownloader.update.UpdateLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AsalGapsV406Test {
    @Test fun cookieUserinfoSpoofRejected() {
        assertFalse(CookiePlatform.YOUTUBE.ownsUrl(
            "https://youtube.com:443@evil.example/x"))
        assertTrue(CookiePlatform.YOUTUBE.ownsUrl(
            "https://www.youtube.com:443/watch?v=1"))
        assertTrue(CookiePlatform.YOUTUBE.ownsUrl(
            "https://youtu.be./abc"))
    }
    @Test fun apkRedirectAllowlist() {
        assertTrue(UpdateLogic.isAllowedApkRedirectUrl(
            "https://release-assets.githubusercontent.com/a"))
        assertFalse(UpdateLogic.isAllowedApkRedirectUrl(
            "https://evil.example/a.apk"))
        assertFalse(UpdateLogic.isAllowedApkRedirectUrl(
            "https://github.com@evil.example/a"))
    }
    @Test fun durationHours() {
        assertEquals("59:59", formatDuration(3599))
        assertEquals("1:00:00", formatDuration(3600))
        assertEquals("2:02:05", formatDuration(7325))
    }
    @Test fun aiRecordStrongSignalSurvives() {
        val strong = AiRecordEvent("kept", kept = true,
            updatedAtMs = 1, category = ContentCategory.SONGS)
        val neutral = (1..20).map {
            AiRecordEvent("n$it", updatedAtMs = 100L + it,
                category = ContentCategory.NAAT)
        }
        val kept = AiRecordPolicy.retainEvents(
            listOf(strong) + neutral, max = 8)
        assertTrue(kept.any { it.videoId == "kept" })
        assertEquals(8, kept.size)
    }
    @Test fun mutedActiveAndDeferredReviewSurvive() {
        val muted = listOf(AiMutedSource("old", 3, atMs = 1)) +
            (1..10).map {
                AiMutedSource("x$it", 0, atMs = 100L + it,
                    active = false)
            }
        assertTrue(AiGeminiIdeasPolicy.retainMuted(muted, 4)
            .any { it.sourceKey == "old" })
        fun item(id: String, deferred: Long = 0) = AiReviewItem(
            videoId = id, title = id, artist = "A",
            wantedCategory = ContentCategory.SONGS,
            detectedCategory = ContentCategory.SONGS,
            deferredAtMs = deferred)
        val rows = listOf(item("deferred", 5)) +
            (1..15).map { item("r$it") }
        assertTrue(AiGeminiIdeasPolicy.retainReview(rows, 12)
            .any { it.videoId == "deferred" })
    }
    @Test fun partialBatchNotComplete() {
        assertFalse(AiSongsPolicy.batchComplete(2, 0, 5))
        assertTrue(AiSongsPolicy.batchComplete(5, 0, 5))
        assertTrue(AiSongsPolicy.batchComplete(3, 2, 5))
        assertTrue(AiSongsPolicy.searchBackoffActive(
            "partial_2_of_5", 1000, 2000))
    }
    @Test fun radioCacheOffsetConsistent() {
        val stations = (1..10).map {
            RadioStation(uuid = "s$it", name = "S$it",
                country = "PK", tags = "", language = "ur",
                streamUrl = "https://example.com/$it",
                favicon = null, bitrate = 64, codec = "MP3",
                votes = it)
        }
        val entry = RadioCacheEntry(
            key = "k", stations = stations, savedAtMs = 1,
            hasMore = true, nextOffset = 180)
        val out = RadioBrowser.upsertCache(
            emptyList(), entry, maxStations = 4)
        assertEquals(4, out[0].stations.size)
        // Legacy entry has no pageStep: back to 0, never skip.
        assertEquals(0, out[0].nextOffset)
    }
    @Test fun searchRomanUrduAlias() {
        assertTrue("دل" in LibrarySearchText.expandToken("dil"))
        assertTrue("dil" in LibrarySearchText.expandToken("دل"))
        assertTrue("نعت" in LibrarySearchText.expandToken("naat"))
    }
}
