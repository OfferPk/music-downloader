package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.download.DownloadEngine
import com.offerpk.musicdownloader.download.SafeIdToken
import com.offerpk.musicdownloader.download.YoutubeClients
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioBrowseQuery
import com.offerpk.musicdownloader.podcast.CaptionSentence
import com.offerpk.musicdownloader.podcast.PodcastUrduPolicy
import com.offerpk.musicdownloader.search.RecentSearches
import com.offerpk.musicdownloader.ui.lyricsLineHeightSp
import com.offerpk.musicdownloader.ui.naturalSortKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AsalGapsV407Test {
    @Test fun certCheckingNeverRelaxed() {
        val last = YoutubeClients.DOWNLOAD_ORDERED.lastIndex
        assertFalse(YoutubeClients.attemptOptions(
            last, "SSL: CERTIFICATE_VERIFY_FAILED",
        ).noCheckCertificates)
        assertFalse(YoutubeClients.attemptOptions(
            last, "SSL: CERTIFICATE_VERIFY_FAILED",
            hasCookies = true,
        ).noCheckCertificates)
    }

    @Test fun safeIdTokenBlocksTraversal() {
        assertEquals("dQw4w9WgXcQ", SafeIdToken.of("dQw4w9WgXcQ"))
        val evil = SafeIdToken.of("../../etc/passwd")
        assertFalse(evil.contains('/'))
        assertFalse(evil.contains('.'))
        assertFalse(SafeIdToken.of("a/b").contains('/'))
        assertFalse(SafeIdToken.of("%(title)s").contains('%'))
        assertEquals("item", SafeIdToken.of("///"))
        assertTrue(SafeIdToken.of("x".repeat(500)).length <= 80)
    }

    @Test fun podcastDoneSentenceNotRepeated() {
        val sentences = listOf(
            CaptionSentence(0L, 20_000L, "Long window."),
            CaptionSentence(20_000L, 25_000L, "Next."),
        )
        assertTrue(PodcastUrduPolicy.shouldSpeak(
            sentences, 0, 1_000L, isPlaying = true,
            speakingIndex = -1, doneIndex = -1,
        ))
        assertFalse(PodcastUrduPolicy.shouldSpeak(
            sentences, 0, 5_000L, isPlaying = true,
            speakingIndex = -1, doneIndex = 0,
        ))
        assertTrue(PodcastUrduPolicy.shouldSpeak(
            sentences, 1, 21_000L, isPlaying = true,
            speakingIndex = -1, doneIndex = 0,
        ))
    }

    @Test fun tryMoreFailureNoDailyBackoff() {
        val now = 1_000_000L
        assertFalse(AiSongsPolicy.searchBackoffActive(
            "search_failed_SONGS", now - 60_000L, now,
        ))
        assertFalse(AiSongsPolicy.searchBackoffActive(
            "no_candidates_NAAT", now - 60_000L, now,
        ))
        assertTrue(AiSongsPolicy.searchBackoffActive(
            "search_failed", now - 60_000L, now,
        ))
    }

    @Test fun radioPlanLimitFitsMergedCap() {
        assertEquals(60, RadioBrowser.planLimit(1))
        assertEquals(60, RadioBrowser.planLimit(2))
        assertEquals(40, RadioBrowser.planLimit(3))
        assertEquals(30, RadioBrowser.planLimit(4))
        // v4.26 alias search: dil + دل forms x 4 fields
        // = 8 plans, each limit 15, merged <= 120.
        val plans = RadioBrowser.requestPlans(
            RadioBrowseQuery(countryCode = null, search = "dil"),
        )
        assertEquals(8, plans.size)
        assertTrue(plans.all {
            ("limit" to "15") in it.params
        })
    }

    @Test fun recentSearchUrduVariantsOneChip() {
        val arabicYe = "دل" + 'ي'
        val urduYe = "دل" + 'ی'
        val list = RecentSearches.add(
            RecentSearches.add(emptyList(), arabicYe), urduYe,
        )
        assertEquals(1, list.size)
        assertEquals(urduYe, list.single())
        assertTrue(RecentSearches.remove(list, arabicYe).isEmpty())
    }

    @Test fun naturalSortKeyNumbersAndUrdu() {
        assertTrue(
            naturalSortKey("Track 2") < naturalSortKey("Track 10"),
        )
        assertEquals(
            naturalSortKey("دل" + 'ي'),
            naturalSortKey("دل" + 'ی'),
        )
    }

    @Test fun lyricsLineHeightUrduTaller() {
        assertEquals(25.6f, lyricsLineHeightSp(16, "دل"), 0.01f)
        assertEquals(21.6f, lyricsLineHeightSp(16, "dil"), 0.01f)
    }

    @Test fun thumbnailSampleSizeBounds() {
        assertEquals(1, DownloadEngine.thumbnailSampleSize(600, 600))
        assertEquals(1, DownloadEngine.thumbnailSampleSize(0, 0))
        assertEquals(
            32, DownloadEngine.thumbnailSampleSize(20000, 20000),
        )
        assertEquals(
            2, DownloadEngine.thumbnailSampleSize(2400, 1200),
        )
    }
}
