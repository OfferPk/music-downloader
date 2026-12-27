package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiGeminiIdeasPolicy
import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.ai.AiTombstone
import com.offerpk.musicdownloader.data.BackupData
import com.offerpk.musicdownloader.data.BackupFormat
import com.offerpk.musicdownloader.data.BackupSettings
import com.offerpk.musicdownloader.data.BackupSong
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ListeningGoals
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.download.CookiePlatform
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioCacheEntry
import com.offerpk.musicdownloader.playback.RadioStation
import com.offerpk.musicdownloader.podcast.CaptionSentence
import com.offerpk.musicdownloader.podcast.PodcastUrduPolicy
import com.offerpk.musicdownloader.search.SearchFilters
import com.offerpk.musicdownloader.search.SearchResult
import com.offerpk.musicdownloader.search.SearchResultsPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AsalGapsV408Test {
    private fun song(id: Long, category: String) = Song(
        id = id, videoId = "sameVideo1", title = "Dil Naat",
        uploader = "Artist", durationSec = 200,
        filePath = "/tmp/$id.mp3", thumbnailPath = null,
        category = category, dateAdded = id,
    )

    @Test fun exactCategoryCopyNeverMixes() {
        val songs = listOf(song(1, "SONGS"), song(2, "NAAT"))
        val map = SearchResultsPolicy.downloadedCategories(songs)
        val result = SearchResult(
            "sameVideo1", "Dil Naat", "Artist", 200, null,
        )
        assertEquals(
            ContentCategory.NAAT,
            SearchResultsPolicy.exactCategory(
                result, map, ContentCategory.NAAT,
            ),
        )
        assertEquals(
            ContentCategory.SONGS,
            SearchResultsPolicy.exactCategory(
                result, map, ContentCategory.SONGS,
            ),
        )
        assertEquals(
            1,
            SearchResultsPolicy.filter(
                listOf(result),
                SearchFilters(ContentCategory.QAWWALI),
                map,
            ).size + 1,
        )
        assertEquals(
            2,
            SearchResultsPolicy.offlineDownloadedMatches(
                songs, "dil",
            ).size,
        )
    }

    @Test fun qawwaliTryMoreNoDailyBackoff() {
        val now = 1_000_000L
        for (status in listOf(
            "search_failed_QAWWALI", "already_queued_QAWWALI",
            "partial_2_QAWWALI", "no_candidates_PODCAST",
        )) {
            assertFalse(
                AiSongsPolicy.searchBackoffActive(
                    status, now - 60_000L, now,
                ),
            )
        }
        assertTrue(
            AiSongsPolicy.searchBackoffActive(
                "search_failed", now - 60_000L, now,
            ),
        )
    }

    @Test fun unicodeTombstoneAndMuteBlock() {
        val title = "दिल का गाना"
        val artist = "ਗਾਇਕ"
        val stone = AiGeminiIdeasPolicy.tombstoneFor(
            title, artist, 200, ContentCategory.SONGS,
        )
        assertTrue(stone.titleKey.isNotBlank())
        assertTrue(
            AiGeminiIdeasPolicy.isTombstoned(
                title, artist, 201, listOf(stone),
                ContentCategory.SONGS,
            ),
        )
        assertTrue(
            AiGeminiIdeasPolicy.isMutedSource(
                artist, ContentCategory.SONGS,
                setOf(AiGeminiIdeasPolicy.sourceKey(artist)),
            ),
        )
        val legacy = AiTombstone(
            AiGeminiIdeasPolicy.legacyNormalizeKey("Dil Song"),
            AiGeminiIdeasPolicy.legacyNormalizeKey("Artist"),
            200, category = ContentCategory.SONGS,
        )
        assertTrue(
            AiGeminiIdeasPolicy.isTombstoned(
                "Dil Song", "Artist", 200, listOf(legacy),
                ContentCategory.SONGS,
            ),
        )
    }

    @Test fun listeningHistoryBackupMaxMerge() {
        val today = 20_000L
        val current = "$today\tSONGS\t300\n$today\tNAAT\t120"
        val backup = "$today\tSONGS\t100\n$today\tNAAT\t600"
        val merged = ListeningGoals.mergeEncodedHistory(
            current, backup, today,
        )
        val rows = ListeningGoals.decodeHistory(merged, today)
        assertEquals(
            300L,
            rows.first { it.category == ContentCategory.SONGS }
                .seconds,
        )
        assertEquals(
            600L,
            rows.first { it.category == ContentCategory.NAAT }
                .seconds,
        )
        val json = BackupFormat.toJson(
            BackupData(
                version = BackupFormat.VERSION,
                exportedAt = 1L,
                songs = listOf(
                    BackupSong(
                        videoId = "abc12345678", title = "Dil",
                        uploader = "Artist", isFavourite = false,
                        category = "SONGS",
                    ),
                ),
                libraries = emptyList(),
                settings = BackupSettings(
                    listeningHistory = merged,
                ),
            ),
        )
        val parsed = BackupFormat.parse(json)
        assertTrue(parsed.integrityVerified)
        assertEquals(
            rows,
            ListeningGoals.decodeHistory(
                parsed.settings?.listeningHistory, today,
            ),
        )
    }

    @Test fun radioCacheTruncationStepsBackWholePage() {
        val stations = (1..240).map {
            RadioStation(
                uuid = "s$it", name = "S$it", country = "",
                tags = "", language = "",
                streamUrl = "https://example.com/$it",
                favicon = null, bitrate = 0, codec = "",
                votes = it,
            )
        }
        val kept = RadioBrowser.upsertCache(
            emptyList(),
            RadioCacheEntry(
                key = "k", savedAtMs = 1L, stations = stations,
                hasMore = true, nextOffset = 60, pageStep = 30,
            ),
        ).single()
        assertEquals(120, kept.stations.size)
        assertEquals(30, kept.nextOffset)
        assertTrue(kept.hasMore)
        val roundTrip = RadioBrowser.decodeCache(
            RadioBrowser.encodeCache(listOf(kept)),
        ).single()
        assertEquals(30, roundTrip.pageStep)
    }

    @Test fun podcastGapAndMislabelledUrdu() {
        val sentences = listOf(
            CaptionSentence(0L, 5_000L, "One."),
            CaptionSentence(20_000L, 25_000L, "Two."),
        )
        assertEquals(
            0,
            PodcastUrduPolicy.currentSentenceIndexAt(
                sentences, 2_000L,
            ),
        )
        assertEquals(
            -1,
            PodcastUrduPolicy.currentSentenceIndexAt(
                sentences, 10_000L,
            ),
        )
        assertEquals(
            -1,
            PodcastUrduPolicy.currentSentenceIndexAt(
                sentences, 26_000L,
            ),
        )
        assertFalse(
            PodcastUrduPolicy.captionUsableForAttempt(
                true,
                listOf("This is plain English text here."),
            ),
        )
        assertTrue(
            PodcastUrduPolicy.captionUsableForAttempt(
                false,
                listOf("This is plain English text here."),
            ),
        )
    }

    @Test fun cookiesHttpsOnly() {
        assertEquals(
            CookiePlatform.YOUTUBE,
            CookiePlatform.forUrl("https://www.youtube.com/watch"),
        )
        assertEquals(
            null,
            CookiePlatform.forUrl("http://www.youtube.com/watch"),
        )
    }
}
