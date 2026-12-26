package com.offerpk.musicdownloader.ai

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.search.SearchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.68 Gemini-ideas batch: Anti-Mix Review, Hard
 * Tombstone, Kyun Chuna, play % 20/80, Mini Radio Arc,
 * Source Audit mute + 14-day cleanup.
 */
class AiGeminiIdeasV368Test {

    private fun result(
        id: String,
        title: String,
        artist: String,
        duration: Long = 240,
    ) = SearchResult(id, title, artist, duration, null)

    private fun song(
        id: Long,
        title: String,
        energy: Float? = null,
    ) = Song(
        id = id,
        videoId = "v$id",
        title = title,
        uploader = "Artist",
        durationSec = 240,
        filePath = "/tmp/v$id.mp3",
        thumbnailPath = null,
        category = "SONGS",
        djEnergy = energy,
    )

    private fun profile() = AiCategoryProfile(
        category = ContentCategory.SONGS,
        weight = 50.0,
        artists = listOf("Sidhu Moose Wala" to 30.0),
        genres = emptyList(),
        moods = listOf("punjabi" to 20.0),
    )

    @Test
    fun `tombstone blocks re-upload with new videoId`() {
        val stone = AiGeminiIdeasPolicy.tombstoneFor(
            "295 (Official Video)", "Sidhu Moose Wala", 263,
        )
        assertTrue(
            AiGeminiIdeasPolicy.isTombstoned(
                "295 Official Audio Lyrics",
                "Sidhu Moose Wala", 265, listOf(stone),
            ),
        )
        // Different duration far away = different recording.
        assertFalse(
            AiGeminiIdeasPolicy.isTombstoned(
                "295", "Sidhu Moose Wala", 400, listOf(stone),
            ),
        )
        assertFalse(
            AiGeminiIdeasPolicy.isTombstoned(
                "295", "Another Artist", 263, listOf(stone),
            ),
        )
    }

    @Test
    fun `rank excludes tombstoned and muted source`() {
        val stone = AiGeminiIdeasPolicy.tombstoneFor(
            "Punjabi Hit", "Sidhu Moose Wala", 240,
        )
        val ranked = AiSongsPolicy.rankCandidates(
            listOf(
                result("a", "Punjabi Hit", "Sidhu Moose Wala"),
                result("b", "Punjabi New", "Sidhu Moose Wala"),
                result("c", "Punjabi Muted", "Muted Channel"),
            ),
            profile(),
            emptySet(),
            tombstones = listOf(stone),
            mutedSources = setOf(
                AiGeminiIdeasPolicy.sourceKey("Muted Channel"),
            ),
        )
        assertEquals(listOf("b"), ranked.map { it.videoId })
    }

    @Test
    fun `anti-mix review holds doubtful category`() {
        val review = AiGeminiIdeasPolicy.reviewCandidates(
            listOf(
                // Naat-looking but liked artist: review.
                result(
                    "n1", "Naat Sharif Punjabi",
                    "Sidhu Moose Wala",
                ),
                // Plain song: not review, normal ranking.
                result("s1", "Punjabi Song", "Sidhu Moose Wala"),
                // Other category, no taste match: dropped.
                result("x1", "Naat Sharif", "Unknown"),
            ),
            profile(),
            emptySet(),
            emptyList(),
            emptySet(),
        )
        assertEquals(listOf("n1"), review.map { it.videoId })
        assertEquals(
            ContentCategory.NAAT, review.first().detectedCategory,
        )
        assertEquals(
            ContentCategory.SONGS, review.first().wantedCategory,
        )
    }

    @Test
    fun `kyun chuna reason uses real signal`() {
        val reason = AiGeminiIdeasPolicy.reasonFor(
            result("a", "New Track", "Sidhu Moose Wala"),
            profile(),
        )
        assertTrue(reason.startsWith("Kyun chuna:"))
        assertTrue(reason.contains("Sidhu Moose Wala"))
        val moodReason = AiGeminiIdeasPolicy.reasonFor(
            result("b", "Punjabi Vibes", "Someone"),
            profile(),
        )
        assertTrue(moodReason.contains("punjabi"))
    }

    @Test
    fun `play percent verdicts and signal`() {
        assertEquals(-1, AiGeminiIdeasPolicy.playPercentVerdict(10))
        assertEquals(0, AiGeminiIdeasPolicy.playPercentVerdict(50))
        assertEquals(1, AiGeminiIdeasPolicy.playPercentVerdict(85))
        val liked = AiRecordEvent(
            videoId = "a", likedPlays = 2,
        )
        val disliked = AiRecordEvent(
            videoId = "b", earlySkips = 2,
        )
        assertTrue(AiRecordPolicy.signalWeight(liked) > 0)
        assertTrue(AiRecordPolicy.signalWeight(disliked) < 0)
    }

    @Test
    fun `podcast early stop is dislike 80 percent like`() {
        fun item(position: Long) = PodcastHistoryItem(
            id = "p", title = "Business Talk",
            channel = "Chan", durationMs = 100_000,
            positionMs = position, played = false,
        )
        assertTrue(PodcastAiPolicy.listenWeight(item(10_000)) < 0)
        assertEquals(
            5.0, PodcastAiPolicy.listenWeight(item(85_000)), 0.001,
        )
    }

    @Test
    fun `mini radio arc order warm high classic cool`() {
        val songs = listOf(
            song(1, "Party Banger", energy = 0.95f),
            song(2, "Soft Morning", energy = 0.1f),
            song(3, "Mid Tune", energy = 0.5f),
            song(4, "Gentle Night", energy = 0.2f),
            song(5, "Old Classic", energy = 0.45f),
        )
        val arc = AiGeminiIdeasPolicy.arcOrder(
            songs, ContentCategory.SONGS,
        )
        assertEquals(5, arc.size)
        assertEquals(
            AiGeminiIdeasPolicy.ArcSlot.WARM_UP, arc.first().second,
        )
        assertEquals(
            AiGeminiIdeasPolicy.ArcSlot.HIGH_ENERGY,
            arc[1].second,
        )
        assertEquals(1L, arc[1].first.id)
        assertEquals(
            AiGeminiIdeasPolicy.ArcSlot.COOL_DOWN,
            arc.last().second,
        )
        // Every song exactly once, category untouched.
        assertEquals(
            songs.map { it.id }.toSet(),
            arc.map { it.first.id }.toSet(),
        )
    }

    private fun row(
        id: String,
        artist: String,
        status: AiSongStatus,
        addedAtMs: Long = 0L,
        plays: Int = 0,
        songPresent: Boolean = true,
    ): AiRecordRow {
        val entry = AiSongEntry(
            videoId = id, title = "T$id", artist = artist,
            category = ContentCategory.SONGS, day = "2026-12-01",
            status = status, addedAtMs = addedAtMs,
        )
        val song = if (songPresent) {
            song(id.hashCode().toLong(), "T$id")
                .copy(videoId = id, uploader = artist)
        } else {
            null
        }
        return AiRecordRow(
            entry = entry, song = song, plays = plays,
            fullPlays = 0, skips = 0, liked = false,
            kept = false,
            removed = status == AiSongStatus.REMOVED,
            deleted = status == AiSongStatus.DOWNLOADED &&
                song == null,
        )
    }

    @Test
    fun `source audit mutes after three deletes`() {
        val rows = listOf(
            row("1", "Bad Channel", AiSongStatus.REMOVED),
            row("2", "Bad Channel", AiSongStatus.REMOVED),
            row(
                "3", "Bad Channel", AiSongStatus.DOWNLOADED,
                songPresent = false,
            ),
            row("4", "Good Channel", AiSongStatus.DOWNLOADED),
        )
        val scores = AiGeminiIdeasPolicy.sourceScores(
            rows, emptyList(),
        )
        val bad = scores.first {
            it.sourceKey ==
                AiGeminiIdeasPolicy.sourceKey("Bad Channel")
        }
        assertEquals(3, bad.deleted)
        assertTrue(bad.muted)
        val newly = AiGeminiIdeasPolicy.newlyMuted(
            rows, emptyList(),
        )
        assertEquals(1, newly.size)
        // Already muted: not newly muted again.
        assertTrue(
            AiGeminiIdeasPolicy.newlyMuted(rows, newly).isEmpty(),
        )
    }

    @Test
    fun `stale cleanup only 14 day zero play`() {
        val now = 100L * 24 * 60 * 60 * 1000
        val old = now - 15L * 24 * 60 * 60 * 1000
        val rows = listOf(
            row(
                "1", "A", AiSongStatus.DOWNLOADED,
                addedAtMs = old, plays = 0,
            ),
            row(
                "2", "A", AiSongStatus.DOWNLOADED,
                addedAtMs = old, plays = 3,
            ),
            row(
                "3", "A", AiSongStatus.DOWNLOADED,
                addedAtMs = now, plays = 0,
            ),
        )
        val stale = AiGeminiIdeasPolicy.staleAiSongs(rows, now)
        assertEquals(
            listOf("1"), stale.map { it.entry.videoId },
        )
    }

    @Test
    fun `entry json round trip duration and reason`() {
        val entry = AiSongEntry(
            videoId = "x", title = "T", artist = "A",
            category = ContentCategory.NAAT, day = "2026-12-26",
            durationSec = 263, reason = "Kyun chuna: test",
        )
        val back = AiSongEntry.fromJson(entry.toJson())!!
        assertEquals(263L, back.durationSec)
        assertEquals("Kyun chuna: test", back.reason)
        assertEquals(ContentCategory.NAAT, back.category)
    }
}
