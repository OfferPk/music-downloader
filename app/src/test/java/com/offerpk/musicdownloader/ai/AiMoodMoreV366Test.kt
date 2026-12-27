package com.offerpk.musicdownloader.ai

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.search.SearchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.66: AI songs must match the playlist/library mood.
 * Chief's first five did not; now mood is learned per
 * category from library + playlists + likes/skips/deletes,
 * a non-matching candidate is skipped (no guessing), and
 * the newest batch's verdict adapts the next batch fast.
 */
class AiMoodMoreV366Test {

    private fun song(
        id: Long,
        title: String,
        artist: String,
        category: String = "SONGS",
        plays: Int = 0,
        favourite: Boolean = false,
    ) = Song(
        id = id,
        videoId = "v$id",
        title = title,
        uploader = artist,
        durationSec = 240,
        filePath = "/tmp/v$id.mp3",
        thumbnailPath = null,
        isFavourite = favourite,
        category = category,
        playCount = plays,
    )

    @Test
    fun `playlist mood is learned and query carries it`() {
        val songs = listOf(
            song(1, "Punjabi Party Anthem", "Artist A", plays = 5),
            song(2, "Punjabi Dance Floor", "Artist A", plays = 3),
            song(3, "Sad Urdu Ghazal", "Artist B"),
        )
        val profile = AiSongsPolicy.profiles(
            songs, emptyList(), emptyList(),
            playlistNamesBySongId = mapOf(
                1L to listOf("Punjabi Party"),
                2L to listOf("Punjabi Party"),
            ),
        ).first { it.category == ContentCategory.SONGS }
        assertEquals("punjabi", profile.moods.first().first)
        val query = AiSongsPolicy.localQuery(profile)
        assertTrue(query.contains("punjabi"))
        assertTrue(!query.contains("latest"))
    }

    @Test
    fun `mood gate rejects guessing and keeps matching`() {
        val songs = listOf(
            song(1, "Punjabi Party Anthem", "Artist A", plays = 10,
                favourite = true),
            song(2, "Punjabi Dance Floor", "Artist A", plays = 8),
        )
        val profile = AiSongsPolicy.profiles(
            songs, emptyList(), emptyList(),
            playlistNamesBySongId = mapOf(
                1L to listOf("Party"), 2L to listOf("Party"),
            ),
        ).first { it.category == ContentCategory.SONGS }
        val ranked = AiSongsPolicy.rankCandidates(
            listOf(
                SearchResult("x1", "Sad Slow Ghazal", "Stranger", 240, null),
                SearchResult("x2", "Punjabi Party Hit", "Newcomer", 240, null),
                SearchResult("x3", "Brand New Track", "Artist A", 240, null),
            ),
            profile,
            excludedIds = emptySet(),
        )
        assertEquals(setOf("x2", "x3"), ranked.map { it.videoId }.toSet())
    }

    @Test
    fun `deleted style never returns and liked style rises fast`() {
        val now = 1_800_000_000_000L
        val songs = listOf(
            song(1, "Romantic Dil Song", "Loved Artist", plays = 2,
                favourite = true),
            song(2, "Punjabi Party One", "Base Artist", plays = 6),
        )
        val entries = listOf(
            AiSongEntry(
                videoId = "v1", title = "Romantic Dil Song",
                artist = "Loved Artist",
                category = ContentCategory.SONGS,
                day = "2026-12-26",
                status = AiSongStatus.DOWNLOADED,
                addedAtMs = now,
            ),
            AiSongEntry(
                videoId = "gone", title = "Sad Judai Song",
                artist = "Hated Artist",
                category = ContentCategory.SONGS,
                day = "2026-12-26",
                status = AiSongStatus.REMOVED,
                addedAtMs = now,
            ),
            // v4.10: one delete no longer bans the whole
            // artist; the second delete crosses threshold.
            AiSongEntry(
                videoId = "gone2", title = "Sad Judai Two",
                artist = "Hated Artist",
                category = ContentCategory.SONGS,
                day = "2026-12-26",
                status = AiSongStatus.REMOVED,
                addedAtMs = now,
            ),
        )
        val profile = AiSongsPolicy.profiles(
            songs, entries, emptyList(), emptyMap(), nowMs = now,
        ).first { it.category == ContentCategory.SONGS }
        assertTrue("hated artist" in profile.dislikedArtists)
        assertTrue(
            profile.artists.first().first == "Loved Artist",
        )
        val ranked = AiSongsPolicy.rankCandidates(
            listOf(
                SearchResult("y1", "Sad Judai Again", "Hated Artist", 240, null),
                SearchResult("y2", "Romantic Dil Again", "Loved Artist", 240, null),
            ),
            profile,
            excludedIds = emptySet(),
        )
        assertEquals(listOf("y2"), ranked.map { it.videoId })
    }

    @Test
    fun `gemini query without mood falls back to local mood query`() {
        val songs = listOf(
            song(1, "Punjabi Party Anthem", "Artist A", plays = 10),
        )
        val profile = AiSongsPolicy.profiles(songs, emptyList())
            .first { it.category == ContentCategory.SONGS }
        assertEquals(
            AiSongsPolicy.localQuery(profile),
            AiSongsPolicy.ensureMoodQuery(
                "latest hindi songs 2026", profile,
            ),
        )
        assertEquals(
            "punjabi party song new",
            AiSongsPolicy.ensureMoodQuery(
                "punjabi party song new", profile,
            ),
        )
    }

    @Test
    fun `hisaab counts downloaded in library liked deleted skipped`() {
        val songs = listOf(
            song(1, "Kept Song", "Artist A", favourite = true),
        )
        val entries = listOf(
            AiSongEntry(
                videoId = "v1", title = "Kept Song",
                artist = "Artist A",
                category = ContentCategory.SONGS,
                day = "2026-12-26",
                status = AiSongStatus.DOWNLOADED,
            ),
            AiSongEntry(
                videoId = "gone", title = "Deleted Song",
                artist = "Artist B",
                category = ContentCategory.SONGS,
                day = "2026-12-26",
                status = AiSongStatus.DOWNLOADED,
            ),
        )
        val totals = AiRecordPolicy.totals(
            AiRecordPolicy.rows(
                entries, songs,
                listOf(AiRecordEvent("v1", skips = 3)),
            ),
        )
        assertEquals(2, totals.total)
        assertEquals(1, totals.inLibrary)
        assertEquals(1, totals.liked)
        assertEquals(1, totals.deleted)
        assertEquals(3, totals.skips)
    }
}
