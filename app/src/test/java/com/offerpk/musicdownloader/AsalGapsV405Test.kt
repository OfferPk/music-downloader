package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiGeminiIdeasPolicy
import com.offerpk.musicdownloader.ai.AiReviewItem
import com.offerpk.musicdownloader.ai.AiSongEntry
import com.offerpk.musicdownloader.ai.AiSongStatus
import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ImportCandidate
import com.offerpk.musicdownloader.data.LibraryHealthAnalyzer
import com.offerpk.musicdownloader.data.LibraryImportPlanner
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.diagnostics.SecretScrub
import com.offerpk.musicdownloader.download.CookiePlatform
import com.offerpk.musicdownloader.download.CookieStore
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioBrowseQuery
import com.offerpk.musicdownloader.playback.RadioCacheEntry
import com.offerpk.musicdownloader.search.SearchResult
import com.offerpk.musicdownloader.search.SearchSavePolicy
import com.offerpk.musicdownloader.search.SearchUiState
import com.offerpk.musicdownloader.ui.ThumbnailUrlPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AsalGapsV405Test {
    private fun entry(id: String, status: AiSongStatus) =
        AiSongEntry(
            videoId = id, title = id, artist = "A",
            category = ContentCategory.SONGS,
            day = "2026-12-27", status = status,
            removedReason = if (status == AiSongStatus.REMOVED) {
                AiSongEntry.REASON_USER
            } else {
                ""
            },
        )

    @Test fun aiRetentionKeepsRemovedAndDownloaded() {
        val rows = listOf(
            entry("removed", AiSongStatus.REMOVED),
            entry("kept", AiSongStatus.DOWNLOADED),
        ) + (1..10).map { entry("failed$it", AiSongStatus.FAILED) }
        val kept = AiSongsPolicy.retainEntries(rows, max = 4)
            .map { it.videoId }
        assertTrue("removed" in kept)
        assertTrue("kept" in kept)
        assertEquals(4, kept.size)
    }

    @Test fun reviewCapPerCategory() {
        fun item(id: String, cat: ContentCategory) = AiReviewItem(
            videoId = id, title = id, artist = "A",
            wantedCategory = cat, detectedCategory = cat,
        )
        val rows = (1..12).map {
            item("s$it", ContentCategory.SONGS)
        } + item("n1", ContentCategory.NAAT)
        val kept = AiGeminiIdeasPolicy.retainReview(rows)
        assertEquals(13, kept.size)
        assertTrue(kept.any { it.videoId == "n1" })
    }

    @Test fun moodUnicodeTokensAndUrdu() {
        val moods = AiSongsPolicy.moodsIn("(Sad) محبت پنجابی")
        assertTrue("sad" in moods)
        assertTrue("romantic" in moods)
        assertTrue("punjabi" in moods)
        assertFalse("sad" in AiSongsPolicy.moodsIn("saddle"))
    }

    @Test fun radioPartialAndCachePagination() {
        val query = RadioBrowseQuery(
            countryCode = "PK", search = "test",
        )
        var calls = 0
        val page = RadioBrowser.fetchPage(query) {
            calls++
            if (calls == 1) {
                """[{"name":"One","url_resolved":"https://example.com/a","stationuuid":"1"}]"""
            } else {
                throw java.io.IOException("down")
            }
        }
        assertTrue(page.partial)
        assertTrue(page.hasMore)
        val entry = RadioCacheEntry(
            key = "k", savedAtMs = 1L,
            stations = page.stations,
            hasMore = true, nextOffset = 60,
        )
        val decoded = RadioBrowser.decodeCache(
            RadioBrowser.encodeCache(listOf(entry)),
        ).single()
        assertTrue(decoded.hasMore)
        assertEquals(60, decoded.nextOffset)
    }

    @Test fun unknownCategoryNotCountedAsSongs() {
        fun song(id: Long, category: String) = Song(
            id = id, videoId = "v$id", title = "Same",
            uploader = "A", durationSec = 10,
            filePath = "/m/$id.mp3", thumbnailPath = null,
            category = category,
        )
        val report = LibraryHealthAnalyzer.analyze(
            listOf(song(1, "SONGS"), song(2, "PODCAST")),
            emptySet(), emptyList(),
        )
        assertEquals(1, report.categoryCounts[ContentCategory.SONGS])
        assertEquals(1, report.unknownCategoryCount)
        assertTrue(report.duplicateGroups.isEmpty())
    }

    @Test fun importGenreAndCategoryDuplicate() {
        val candidate = ImportCandidate(
            uri = "content://x/1", displayName = "a.mp3",
            relativePath = "a.mp3", mimeType = "audio/mpeg",
            sizeBytes = 10, title = "Generic", artist = "A",
            genre = "Naat", durationSec = 200,
        )
        assertEquals(
            ContentCategory.NAAT, candidate.guessedCategory,
        )
        val existing = Song(
            videoId = "v", title = "Generic", uploader = "A",
            durationSec = 200, filePath = "/m/a.mp3",
            thumbnailPath = null, category = "SONGS",
        )
        val plan = LibraryImportPlanner.plan(
            listOf(candidate), listOf(existing),
        )
        assertEquals(1, plan.importCount)
        assertEquals(
            ContentCategory.NAAT,
            plan.importable.single().category,
        )
    }

    @Test fun cookieFilterOnlyPlatform() {
        val text = """
            # Netscape HTTP Cookie File
            .youtube.com	TRUE	/	TRUE	9999999999	SID	ytvalue
            .facebook.com	TRUE	/	TRUE	9999999999	c_user	fbvalue
            .bank.example	TRUE	/	TRUE	9999999999	session	bankvalue
        """.trimIndent()
        val filtered = CookieStore.filterForPlatform(
            text, CookiePlatform.YOUTUBE,
        )
        assertTrue("ytvalue" in filtered)
        assertFalse("fbvalue" in filtered)
        assertFalse("bankvalue" in filtered)
    }

    @Test fun secretScrubSignedParams() {
        val scrubbed = SecretScrub.scrub(
            "https://x.test/v?pot=abc&lsig=def&ip=1.2.3.4&expire=99",
        )
        assertFalse("abc" in scrubbed)
        assertFalse("def" in scrubbed)
        assertFalse("1.2.3.4" in scrubbed)
    }

    @Test fun searchSaveQueryIdentity() {
        val result = SearchResult(
            videoId = "v", title = "T", artist = "A",
            durationSec = 10, thumbnailUrl = null,
        )
        val state = SearchUiState.Results(listOf(result), "old")
        assertTrue(
            SearchSavePolicy.resultsForSave(state, "new")
                .isEmpty(),
        )
        assertEquals(
            1,
            SearchSavePolicy.resultsForSave(state, " OLD ").size,
        )
    }

    @Test fun thumbnailHostAllowlist() {
        assertTrue(
            ThumbnailUrlPolicy.safe(
                "https://i.ytimg.com/vi/x/hq.jpg",
            ) != null,
        )
        assertNull(
            ThumbnailUrlPolicy.safe("https://127.0.0.1/x.jpg"),
        )
        assertNull(
            ThumbnailUrlPolicy.safe(
                "https://ytimg.com.evil.test/x.jpg",
            ),
        )
        assertNull(
            ThumbnailUrlPolicy.safe("http://i.ytimg.com/x.jpg"),
        )
    }
}
