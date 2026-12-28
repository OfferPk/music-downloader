package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.download.CookiePlatform
import com.offerpk.musicdownloader.download.CookieStore
import com.offerpk.musicdownloader.download.QueueDedupe
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioCategory
import com.offerpk.musicdownloader.playback.RadioStation
import com.offerpk.musicdownloader.search.RecentSearches
import com.offerpk.musicdownloader.search.SearchResultsPolicy
import com.offerpk.musicdownloader.ui.naturalSortKey
import com.offerpk.musicdownloader.update.UpdateDownloadPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** v4.25 asal gaps: Core 10 + 5 enhancements. */
class AsalGapsV425Test {

    @Test fun partialBatchTopsUpOnlyOwed() {
        assertEquals(1, AiSongsPolicy.partialTopUpRemaining("partial_4_of_5"))
        assertEquals(3, AiSongsPolicy.partialTopUpRemaining("partial_2_of_5"))
        assertEquals(1, AiSongsPolicy.partialTopUpRemaining("partial_2_of_3"))
        assertEquals(5, AiSongsPolicy.partialTopUpRemaining("partial_0_of_5"))
        assertEquals(5, AiSongsPolicy.partialTopUpRemaining("added_5"))
        assertEquals(5, AiSongsPolicy.partialTopUpRemaining("partial_9_of_5"))
        assertEquals(5, AiSongsPolicy.partialTopUpRemaining(""))
    }

    @Test fun recentSearchRemembersCategory() {
        val list = RecentSearches.addEntry(
            emptyList(), "Mustafa Zahid", ContentCategory.SONGS,
        )
        val encoded = RecentSearches.encodeEntries(list)
        val decoded = RecentSearches.decodeEntries(encoded)
        assertEquals(ContentCategory.SONGS, decoded.single().category)
        assertEquals("Mustafa Zahid", decoded.single().query)
        val naat = RecentSearches.addEntry(
            decoded, "Owais Raza", ContentCategory.NAAT,
        )
        assertEquals(ContentCategory.NAAT, naat.first().category)
        // Legacy plain lines survive, category unknown.
        val legacy = RecentSearches.decodeEntries("atif aslam\nnusrat")
        assertEquals(2, legacy.size)
        assertEquals(null, legacy.first().category)
    }

    private fun song(
        id: Long,
        title: String,
        category: String,
        dateAdded: Long,
    ) = Song(
        id = id, videoId = "v$id", title = title,
        uploader = "Artist", durationSec = 200,
        filePath = "/tmp/$id.mp3", thumbnailPath = null,
        dateAdded = dateAdded, category = category,
    )

    @Test fun offlineMatchesRespectCategoryAndExactFirst() {
        val songs = listOf(
            song(1, "Dil Naat", "NAAT", 100),
            song(2, "Dil", "SONGS", 999),
            song(3, "Dil", "NAAT", 50),
        )
        val naat = SearchResultsPolicy.offlineDownloadedMatches(
            songs, "dil", 20, ContentCategory.NAAT,
        )
        assertEquals(listOf(3L, 1L), naat.map { it.id })
        val all = SearchResultsPolicy.offlineDownloadedMatches(
            songs, "dil", 20,
        )
        assertEquals(3, all.size)
        assertEquals(2L, all.first().id)
    }

    @Test fun radioIslamicIncludesQawwaliHamdTilawat() {
        fun station(tags: String) = RadioStation(
            uuid = "u", name = "FM", country = "", tags = tags,
            language = "", streamUrl = "https://x",
            favicon = null, bitrate = 64, codec = "MP3",
            votes = 0,
        )
        for (tag in listOf("qawwali", "hamd", "tilawat", "nasheed", "قوالی")) {
            assertTrue(
                tag,
                RadioBrowser.matchesCategory(
                    station(tag), RadioCategory.ISLAMIC,
                ),
            )
        }
        assertFalse(
            RadioBrowser.matchesCategory(
                station("qawwali"), RadioCategory.HINDI,
            ),
        )
        val filters = RadioBrowser.categoryFilters(RadioCategory.ISLAMIC)
        assertTrue(filters.contains("tag" to "qawwali"))
        assertTrue(filters.contains("tag" to "قوالی"))
        // Merged cap still bounded by plan limit.
        assertTrue(
            RadioBrowser.planLimit(filters.size) * filters.size <= 120,
        )
    }

    @Test fun genreKeyCanonical() {
        assertEquals(
            AiSongsPolicy.genreKey("Punjabi"),
            AiSongsPolicy.genreKey(" punjabi "),
        )
        assertEquals("pop", AiSongsPolicy.genreKey("Pop"))
    }

    @Test fun queueDedupeCanonicalYoutubeForms() {
        val existing = listOf(
            listOf("yt", "https://youtu.be/abcDEF123_-", "SONGS", null),
        )
        assertTrue(
            QueueDedupe.isAlreadyQueued(
                existing, "yt",
                "https://www.youtube.com/watch?v=abcDEF123_-&si=xyz",
                "SONGS",
            ),
        )
        assertTrue(
            QueueDedupe.isAlreadyQueued(
                existing, "yt",
                "https://www.youtube.com/shorts/abcDEF123_-",
                "SONGS",
            ),
        )
        // Same video, Naat copy is its own pair.
        assertFalse(
            QueueDedupe.isAlreadyQueued(
                existing, "yt",
                "https://youtu.be/abcDEF123_-", "NAAT",
            ),
        )
        // Playlist link never collapses into the single.
        assertFalse(
            QueueDedupe.isAlreadyQueued(
                existing, "yt",
                "https://www.youtube.com/watch?v=abcDEF123_-&list=PL1",
                "SONGS",
            ),
        )
    }

    @Test fun contentRangeUnknownTotalAccepted() {
        assertTrue(
            UpdateDownloadPolicy.bodyMatchesAsset(
                httpStatus = 206,
                contentLength = 100L,
                existingBytes = 900L,
                expectedBytes = 1000L,
                contentRangeHeader = "bytes 900-999/*",
            ),
        )
        assertFalse(
            UpdateDownloadPolicy.bodyMatchesAsset(
                httpStatus = 206,
                contentLength = 100L,
                existingBytes = 900L,
                expectedBytes = 1000L,
                contentRangeHeader = "bytes 900-999/2000",
            ),
        )
    }

    @Test fun bariYeSortsAfterChotiYe() {
        assertTrue(naturalSortKey("بڑی") < naturalSortKey("بڑے"))
        assertTrue(
            naturalSortKey("Track 2") < naturalSortKey("Track 10"),
        )
    }

    @Test fun cookieCoverageScopeTruth() {
        val yt = CookiePlatform.YOUTUBE
        assertFalse(
            CookieStore.scopeMatchesTarget(
                "accounts.google.com", "/", yt,
            ),
        )
        assertTrue(
            CookieStore.scopeMatchesTarget(".google.com", "/", yt),
        )
        assertTrue(
            CookieStore.scopeMatchesTarget(
                "www.youtube.com", "/", yt,
            ),
        )
        assertTrue(
            CookieStore.scopeMatchesTarget(
                ".youtube.com", "/watch", yt,
            ),
        )
        assertFalse(
            CookieStore.scopeMatchesTarget(
                ".youtube.com", "/accounts", yt,
            ),
        )
        assertFalse(
            CookieStore.scopeMatchesTarget(
                "music.youtube.com", "/", yt,
            ),
        )
    }

    @Test fun cookieSummaryAccountsOnlyDoesNotCover() {
        val now = 1_700_000_000L
        val text = "accounts.google.com\tFALSE\t/\tTRUE\t" +
            "${now + 10000}\tSID\tsecret"
        val summary = CookieStore.parse(text, now)
        assertEquals(1, summary!!.total)
        assertFalse(summary.covers(CookiePlatform.YOUTUBE))
    }

    @Test fun slidersMediaLtrAndKeyboardSearchWired() {
        val roots = listOf(
            File("app/src/main/java/com/offerpk/musicdownloader/ui"),
            File("src/main/java/com/offerpk/musicdownloader/ui"),
        )
        val dir = roots.first { it.isDirectory }
        dir.listFiles { f -> f.extension == "kt" }!!.forEach { file ->
            val lines = file.readLines()
            lines.forEachIndexed { i, line ->
                if (Regex("""^\s*(RangeSlider|Slider)\(""")
                        .containsMatchIn(line)
                ) {
                    val before = lines.subList(
                        maxOf(0, i - 3), i,
                    ).joinToString("\n")
                    assertTrue(
                        "${file.name}:${i + 1} slider not MediaLtr",
                        before.contains("MediaLtr"),
                    )
                }
            }
            val text = file.readText()
            if (text.contains("ImeAction.Search")) {
                assertTrue(
                    "${file.name} Search IME without action",
                    text.contains("keyboardActions"),
                )
            }
        }
    }
}
