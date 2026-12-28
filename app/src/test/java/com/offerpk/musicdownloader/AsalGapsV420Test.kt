package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiGeminiIdeasPolicy
import com.offerpk.musicdownloader.ai.PodcastAiPolicy
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.download.CookieStore
import com.offerpk.musicdownloader.download.WifiOnlyGate
import com.offerpk.musicdownloader.playback.BidiTitle
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioCategory
import com.offerpk.musicdownloader.playback.RadioStation
import com.offerpk.musicdownloader.ui.formatTotalDuration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** v4.20 asal gaps. */
class AsalGapsV420Test {

    @Test fun offlineOrCaptiveCountsMetered() {
        assertTrue(WifiOnlyGate.meteredOrUnknown(false, false))
        assertFalse(WifiOnlyGate.meteredOrUnknown(true, false))
        assertTrue(WifiOnlyGate.meteredOrUnknown(true, true))
    }

    @Test fun cookieWhitespaceTrimmedStoredAndFiltered() {
        val line = "  .youtube.com\tTRUE\t/\tTRUE\t" +
            "9999999999\tSID\tv  "
        val stored = CookieStore.storedImportText(line, 1L)
        assertTrue(stored?.contains("\n.youtube.com") == true)
        assertFalse(stored?.contains("  .youtube") == true)
        val filtered = CookieStore.filterForPlatform(
            line,
            com.offerpk.musicdownloader.download
                .CookiePlatform.YOUTUBE,
            1L,
        )
        assertTrue(filtered.startsWith(".youtube.com"))
    }

    @Test fun remixReuploadTombstonedPlainNot() {
        val stone = AiGeminiIdeasPolicy.tombstoneFor(
            "Dil Diyan Gallan", "Atif", 240L,
            ContentCategory.SONGS,
        )
        assertTrue(
            AiGeminiIdeasPolicy.isTombstoned(
                "Dil Diyan Gallan (Remix)", "Atif", 300L,
                listOf(stone), ContentCategory.SONGS,
            ),
        )
        assertFalse(
            AiGeminiIdeasPolicy.isTombstoned(
                "Dil Diyan Gallan", "Atif", 300L,
                listOf(stone), ContentCategory.SONGS,
            ),
        )
    }

    @Test fun combiningMarksKeepKeysApartLegacyGuards() {
        assertNotEquals(
            AiGeminiIdeasPolicy.normalizeKey("कि"),
            AiGeminiIdeasPolicy.normalizeKey("का"),
        )
        assertNotEquals(
            AiGeminiIdeasPolicy.normalizeKey("ਦਿਲ"),
            AiGeminiIdeasPolicy.normalizeKey("ਦਾਲ"),
        )
        // Old stored key lost its marks; still guards.
        val legacy = com.offerpk.musicdownloader.ai
            .AiTombstone(
                titleKey = AiGeminiIdeasPolicy
                    .stripCombiningMarks(
                        AiGeminiIdeasPolicy
                            .tombstoneTitleKey("कि गाना", "A"),
                    ),
                artistKey = "a",
                durationSec = 200L,
                category = ContentCategory.SONGS,
            )
        assertTrue(
            AiGeminiIdeasPolicy.isTombstoned(
                "कि गाना", "A", 200L, listOf(legacy),
                ContentCategory.SONGS,
            ),
        )
    }

    @Test fun radioStationNameIsCategoryEvidence() {
        fun station(name: String, tags: String) =
            RadioStation(
                uuid = name, name = name, country = "",
                tags = tags, language = "",
                streamUrl = "https://x.example/s",
                favicon = null, bitrate = 0, codec = "",
                votes = 0,
            )
        assertTrue(
            RadioBrowser.matchesCategory(
                station("Quran Radio", "religion,talk"),
                RadioCategory.ISLAMIC,
            ),
        )
        assertTrue(
            RadioBrowser.matchesCategory(
                station("Punjabi FM", "music"),
                RadioCategory.PUNJABI,
            ),
        )
        assertTrue(
            RadioBrowser.matchesCategory(
                station("LoFi Girl Radio", "chillhop"),
                RadioCategory.LOFI,
            ),
        )
        assertFalse(
            RadioBrowser.matchesCategory(
                station("Rock FM", "music"),
                RadioCategory.ISLAMIC,
            ),
        )
    }

    @Test fun urduPodcastTopicsAndEvidence() {
        val topics = PodcastAiPolicy.topicsIn(
            "کاروبار پر گفتگو | انٹرویو",
        )
        assertTrue("business" in topics)
        assertTrue("interview" in topics)
        assertTrue(
            PodcastAiPolicy.hasPodcastEvidence(
                "کاروبار پر گفتگو", "چینل",
            ),
        )
        assertTrue(
            PodcastAiPolicy.topicsIn("تاریخ اور صحت")
                .containsAll(listOf("history", "health")),
        )
    }

    @Test fun urduTotalDurationUnits() {
        assertEquals("2 گھنٹے 5 منٹ", formatTotalDuration(7500, true))
        assertEquals("45 منٹ", formatTotalDuration(2700, true))
        assertEquals("30 سیکنڈ", formatTotalDuration(30, true))
        assertEquals("2h 5m", formatTotalDuration(7500, false))
    }

    @Test fun bidiWrapUrduOnly() {
        assertTrue(BidiTitle.wrap("دل").startsWith("⁨"))
        assertEquals("Dil", BidiTitle.wrap("Dil"))
    }
}
