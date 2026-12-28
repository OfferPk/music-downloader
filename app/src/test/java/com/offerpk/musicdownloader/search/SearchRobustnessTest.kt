package com.offerpk.musicdownloader.search

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchRobustnessTest {

    private fun result(
        id: String,
        title: String = "Song $id",
        artist: String = "Artist",
        durationSec: Long = 200L,
    ) = SearchResult(id, title, artist, durationSec, null)

    private fun song(
        id: Long,
        videoId: String,
        title: String,
        uploader: String = "Uploader",
        dateAdded: Long = id,
        category: String = "SONGS",
    ) = Song(
        id = id,
        videoId = videoId,
        title = title,
        uploader = uploader,
        durationSec = 200L,
        filePath = "/music/$videoId.mp3",
        thumbnailPath = null,
        dateAdded = dateAdded,
        category = category,
    )

    // ---- Recent searches ----

    @Test fun recentSearchMovesToFrontAndDedupesCaseInsensitively() {
        val start = listOf("atif aslam", "nusrat", "rahat")
        assertEquals(
            listOf("Nusrat", "atif aslam", "rahat"),
            RecentSearches.add(start, "  Nusrat "),
        )
    }

    @Test fun recentSearchNormalizesWhitespaceAndIgnoresBlank() {
        assertEquals(
            listOf("atif aslam live"),
            RecentSearches.add(emptyList(), "  atif\n  aslam\tlive "),
        )
        assertEquals(
            listOf("nusrat"),
            RecentSearches.add(listOf("nusrat"), "   "),
        )
    }

    @Test fun recentSearchCapsAtTen() {
        var list = emptyList<String>()
        repeat(15) { list = RecentSearches.add(list, "query $it") }
        assertEquals(RecentSearches.MAX_RECENT, list.size)
        assertEquals("query 14", list.first())
        assertEquals("query 5", list.last())
    }

    @Test fun recentSearchEncodeDecodeRoundTripAndSanitizes() {
        val list = listOf("Atif Aslam", "nusrat", "ATIF ASLAM", "", "  rahat  ")
        val decoded = RecentSearches.decode(RecentSearches.encode(list))
        assertEquals(listOf("Atif Aslam", "nusrat", "rahat"), decoded)
        assertEquals(emptyList<String>(), RecentSearches.decode(null))
        assertEquals(emptyList<String>(), RecentSearches.decode("  \n "))
    }

    @Test fun recentSearchRemoveIsCaseInsensitive() {
        assertEquals(
            listOf("rahat"),
            RecentSearches.remove(listOf("Nusrat", "rahat"), "nusrat"),
        )
    }

    // ---- De-duplication ----

    @Test fun dedupeDropsRepeatedVideoIdsKeepingFirst() {
        val results = listOf(
            result("a", title = "First"),
            result("b"),
            result("a", title = "Same id again"),
        )
        assertEquals(listOf("a", "b"), SearchResultsPolicy.dedupe(results).map { it.videoId })
        assertEquals("First", SearchResultsPolicy.dedupe(results).first().title)
    }

    @Test fun dedupeDropsSameSongUnderNewIdButKeepsUnknownDuration() {
        val results = listOf(
            result("a", title = "Tum Hi Ho", artist = "Arijit", durationSec = 262),
            result("b", title = "tum hi ho", artist = "ARIJIT", durationSec = 262),
            result("c", title = "Tum Hi Ho", artist = "Arijit", durationSec = 0),
            result("d", title = "Tum Hi Ho", artist = "Arijit", durationSec = 0),
            result("e", title = "Tum Hi Ho", artist = "Arijit", durationSec = 300),
        )
        assertEquals(
            listOf("a", "c", "d", "e"),
            SearchResultsPolicy.dedupe(results).map { it.videoId },
        )
    }

    @Test fun dedupeDropsBlankVideoIds() {
        val results = listOf(result(""), result("  "), result("a"))
        assertEquals(listOf("a"), SearchResultsPolicy.dedupe(results).map { it.videoId })
    }

    // ---- Filters ----

    @Test fun filterByCategoryUsesClassifier() {
        val results = listOf(
            result("a", title = "Tum Hi Ho"),
            result("b", title = "Naat Sharif - Ya Nabi"),
            result("c", title = "Nusrat Fateh Ali Qawwali Live"),
        )
        val naat = SearchResultsPolicy.filter(
            results, SearchFilters(category = ContentCategory.NAAT), emptyMap(),
        )
        assertEquals(listOf("b"), naat.map { it.videoId })
        val qawwali = SearchResultsPolicy.filter(
            results, SearchFilters(category = ContentCategory.QAWWALI), emptyMap(),
        )
        assertEquals(listOf("c"), qawwali.map { it.videoId })
    }

    @Test fun filterDownloadedOnlyAndStoredCategoryWins() {
        // Title classifies as Naat, but the user stored it under Songs.
        val results = listOf(
            result("a", title = "Naat Sharif"),
            result("b", title = "Plain Song"),
        )
        val downloaded = mapOf(
            "a" to setOf(ContentCategory.SONGS),
        )
        assertEquals(
            listOf("a"),
            SearchResultsPolicy.filter(
                results, SearchFilters(downloadedOnly = true), downloaded,
            ).map { it.videoId },
        )
        assertEquals(
            listOf("a"),
            SearchResultsPolicy.filter(
                results,
                SearchFilters(category = ContentCategory.SONGS, downloadedOnly = true),
                downloaded,
            ).map { it.videoId },
        )
        assertTrue(
            SearchResultsPolicy.filter(
                results, SearchFilters(category = ContentCategory.NAAT), downloaded,
            ).isEmpty(),
        )
    }

    @Test fun clearedFiltersShowEverything() {
        val results = listOf(result("a"), result("b"))
        assertFalse(SearchFilters.NONE.isActive)
        assertTrue(SearchFilters(downloadedOnly = true).isActive)
        assertEquals(
            results,
            SearchResultsPolicy.filter(results, SearchFilters.NONE, emptyMap()),
        )
    }

    // ---- Offline downloaded matches ----

    @Test fun offlineMatchesRequireEveryWordInTitleOrUploader() {
        val songs = listOf(
            song(1, "a", "Tum Hi Ho", uploader = "Arijit Singh"),
            song(2, "b", "Tum Hi Aana"),
            song(3, "c", "Other Song", uploader = "Tum Hi Ho Channel"),
        )
        // v4.25: exact title first, then newest.
        assertEquals(
            listOf("a", "c"),
            SearchResultsPolicy.offlineDownloadedMatches(songs, "tum hi ho")
                .map { it.videoId },
        )
        assertEquals(
            listOf("a"),
            SearchResultsPolicy.offlineDownloadedMatches(songs, "arijit tum")
                .map { it.videoId },
        )
    }

    @Test fun offlineMatchesBlankQueryAndDedupeAndNewestFirst() {
        val songs = listOf(
            song(1, "a", "Love Song", dateAdded = 100),
            song(2, "a", "Love Song copy", dateAdded = 300),
            song(3, "b", "Love Ballad", dateAdded = 200),
            song(4, "", "Love Blank Id", dateAdded = 400),
        )
        assertTrue(SearchResultsPolicy.offlineDownloadedMatches(songs, "  ").isEmpty())
        // Newest copy of a duplicate video id wins, blank ids never show.
        val matches = SearchResultsPolicy.offlineDownloadedMatches(songs, "love")
        assertEquals(listOf("a", "b"), matches.map { it.videoId })
        assertEquals("Love Song copy", matches.first().title)
    }
}
