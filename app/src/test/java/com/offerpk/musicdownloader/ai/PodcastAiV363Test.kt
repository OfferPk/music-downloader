package com.offerpk.musicdownloader.ai

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.search.SearchResult
import javax.crypto.KeyGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PodcastAiV363Test {

    private fun history(
        id: String,
        title: String,
        channel: String = "Channel",
        played: Boolean = true,
        ratio: Double = 1.0,
    ) = PodcastHistoryItem(
        id = id,
        title = title,
        channel = channel,
        durationMs = 3_600_000,
        positionMs = (3_600_000 * ratio).toLong(),
        played = played,
    )

    @Test
    fun `business listener profile learns business`() {
        val profile = PodcastAiPolicy.buildProfile(
            listOf(
                history("a", "Business startup marketing talk"),
                history("b", "Entrepreneur company growth podcast"),
            ),
            emptyList(),
            emptyList(),
        )
        assertEquals("business", profile.topTopic)
        assertTrue(PodcastAiPolicy.localQuery(profile).contains("business"))
        assertEquals(2, profile.completedCount)
    }

    @Test
    fun `skip feedback lowers topic and counts`() {
        val profile = PodcastAiPolicy.buildProfile(
            listOf(history("a", "Cricket sports match podcast")),
            emptyList(),
            listOf(
                PodcastFeedback(
                    "x", "Cricket sports show", "Sports",
                    PodcastFeedbackAction.SKIP, 1L,
                ),
            ),
        )
        assertEquals(1, profile.skippedCount)
        assertTrue(
            (profile.topics.firstOrNull { it.first == "sports" }
                ?.second ?: 0.0) < 5.0,
        )
    }

    @Test
    fun `ranking excludes heard and short clips sink`() {
        val profile = PodcastAiPolicy.buildProfile(
            listOf(history("a", "Business podcast")),
            emptyList(),
            emptyList(),
        )
        val ranked = PodcastAiPolicy.rankCandidates(
            listOf(
                SearchResult("heard", "Business podcast", "C", 3600, null),
                SearchResult("short", "Business podcast clip", "C", 120, null),
                SearchResult("good", "Business podcast episode", "C", 2700, null),
            ),
            profile,
            excludedIds = setOf("heard"),
        )
        assertEquals("good", ranked.first().videoId)
        assertFalse(ranked.any { it.videoId == "heard" })
    }

    @Test
    fun `gemini summary has no urls or ids and plan parses`() {
        val profile = PodcastAiPolicy.buildProfile(
            listOf(history("secretid123", "Business podcast")),
            emptyList(),
            emptyList(),
        )
        val summary = profile.summaryForGemini()
        assertFalse(summary.contains("secretid123"))
        assertFalse(summary.contains("http"))
        val plan = PodcastAiPolicy.parseGeminiPlan(
            """{"query":"business podcast Urdu","reason":"Business pasand hai"}""",
        )
        assertNotNull(plan)
        assertEquals("business podcast Urdu", plan!!.query)
        assertNull(PodcastAiPolicy.parseGeminiPlan("not json"))
    }

    @Test
    fun `key crypto round trip and tamper fails`() {
        val key = KeyGenerator.getInstance("AES")
            .apply { init(256) }.generateKey()
        val stored = GeminiKeyCrypto.encrypt(key, "test-key-value")
        assertFalse(stored.contains("test-key-value"))
        assertEquals("test-key-value", GeminiKeyCrypto.decrypt(key, stored))
        assertNull(GeminiKeyCrypto.decrypt(key, stored + "x"))
    }

    @Test
    fun `key status mapping`() {
        assertEquals(
            GeminiKeyStatus.OK,
            GeminiPodcastClient.statusForHttpCode(200),
        )
        assertEquals(
            GeminiKeyStatus.INVALID,
            GeminiPodcastClient.statusForHttpCode(400),
        )
        assertEquals(
            GeminiKeyStatus.RATE_LIMITED,
            GeminiPodcastClient.statusForHttpCode(429),
        )
    }

    private fun song(
        id: Long,
        category: String,
        artist: String,
        plays: Int,
        favourite: Boolean = false,
    ) = Song(
        id = id,
        videoId = "video$id",
        title = "Title $id",
        uploader = artist,
        durationSec = 240,
        filePath = "/tmp/$id.mp3",
        thumbnailPath = null,
        isFavourite = favourite,
        category = category,
        playCount = plays,
    )

    @Test
    fun `ai allocation follows category listening and sums five`() {
        val songs = listOf(
            song(1, "SONGS", "Artist A", plays = 10, favourite = true),
            song(2, "SONGS", "Artist A", plays = 5),
            song(3, "NAAT", "Naat Artist", plays = 2),
        )
        val profiles = AiSongsPolicy.profiles(songs, emptyList())
        val allocation = AiSongsPolicy.allocation(profiles)
        assertEquals(5, allocation.values.sum())
        assertTrue(
            (allocation[ContentCategory.SONGS] ?: 0) >
                (allocation[ContentCategory.NAAT] ?: 0),
        )
        assertEquals(0, allocation[ContentCategory.QAWWALI] ?: 0)
    }

    @Test
    fun `empty library starts songs only`() {
        val allocation = AiSongsPolicy.allocation(
            AiSongsPolicy.profiles(emptyList(), emptyList()),
        )
        assertEquals(mapOf(ContentCategory.SONGS to 5), allocation)
    }

    @Test
    fun `removed ai song never returns and artist drops`() {
        val songs = listOf(song(1, "SONGS", "Artist A", plays = 1))
        val removed = listOf(
            AiSongEntry(
                videoId = "gone",
                title = "Gone",
                artist = "Artist A",
                category = ContentCategory.SONGS,
                day = "2026-12-25",
                status = AiSongStatus.REMOVED,
            ),
        )
        val profile = AiSongsPolicy.profiles(songs, removed)
            .first { it.category == ContentCategory.SONGS }
        assertTrue(profile.artists.none { it.first == "Artist A" })
        val ranked = AiSongsPolicy.rankCandidates(
            listOf(
                SearchResult("gone", "New song", "Artist B", 240, null),
                SearchResult("fresh", "Fresh song", "Artist B", 240, null),
            ),
            profile,
            excludedIds = setOf("gone"),
        )
        assertEquals(listOf("fresh"), ranked.map { it.videoId })
    }

    @Test
    fun `ai candidate from another category is rejected`() {
        val profile = AiSongsPolicy.profiles(
            listOf(song(1, "SONGS", "Artist A", plays = 3)),
            emptyList(),
        ).first { it.category == ContentCategory.SONGS }
        val ranked = AiSongsPolicy.rankCandidates(
            listOf(
                SearchResult(
                    "naat1", "Beautiful Naat Sharif", "Someone",
                    300, null,
                ),
                SearchResult("song1", "New Urdu song", "Artist A", 240, null),
            ),
            profile,
            excludedIds = emptySet(),
        )
        assertEquals(listOf("song1"), ranked.map { it.videoId })
    }

    @Test
    fun `daily limit counts today only`() {
        val entries = (1..5).map {
            AiSongEntry(
                videoId = "v$it",
                title = "T$it",
                artist = "A",
                category = ContentCategory.SONGS,
                day = "2026-12-26",
            )
        } + AiSongEntry(
            videoId = "old",
            title = "Old",
            artist = "A",
            category = ContentCategory.SONGS,
            day = "2026-12-25",
        )
        assertEquals(
            0,
            AiSongsPolicy.remainingToday(entries, "2026-12-26"),
        )
        assertEquals(
            4,
            AiSongsPolicy.remainingToday(entries, "2026-12-25"),
        )
    }

    @Test
    fun `gemini song queries parse per category`() {
        val queries = AiSongsPolicy.parseGeminiQueries(
            """{"SONGS":"punjabi song latest","NAAT":"naat sharif new"}""",
        )
        assertEquals("punjabi song latest", queries[ContentCategory.SONGS])
        assertEquals("naat sharif new", queries[ContentCategory.NAAT])
        assertTrue(AiSongsPolicy.parseGeminiQueries("nope").isEmpty())
    }
}
