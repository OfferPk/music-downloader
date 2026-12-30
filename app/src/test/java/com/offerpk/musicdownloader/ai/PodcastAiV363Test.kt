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
        // v4.50 Enh 3: a bare 400 is not proof of
        // an invalid key; only API_KEY_INVALID is.
        assertEquals(
            GeminiKeyStatus.UNKNOWN,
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

    // ---- v4.24 asal gaps: canonical channel, fold,
    // latest verdict, seen retention ----

    @Test
    fun `canonical channel key strips dressing only`() {
        val key = PodcastAiPolicy.canonicalChannelKey("Business Talk")
        assertEquals("business talk", key)
        for (variant in listOf(
            "Business Talk Podcast",
            "Business Talk Show",
            "Business Talk - Topic",
            "Business Talk Official",
            "Business Talk VEVO",
            "Business Talk Podcast Official",
            "business   talk  podcast",
        )) {
            assertEquals(
                variant, key,
                PodcastAiPolicy.canonicalChannelKey(variant),
            )
        }
        // One-token names are never stripped to nothing.
        assertEquals(
            "podcast",
            PodcastAiPolicy.canonicalChannelKey("Podcast"),
        )
        // Arabic ي/ك fold to Urdu ی/ک through normalizeKey.
        assertEquals(
            PodcastAiPolicy.canonicalChannelKey("یک چینل"),
            PodcastAiPolicy.canonicalChannelKey("يك چينل"),
        )
    }

    @Test
    fun `profile aggregates channel spellings shortest label`() {
        val profile = PodcastAiPolicy.buildProfile(
            listOf(
                history(
                    "a", "Business episode one",
                    channel = "Business Talk Podcast",
                ),
                history(
                    "b", "Business episode two",
                    channel = "Business Talk",
                ),
            ),
            listOf("Business Talk Show"),
            emptyList(),
        )
        assertEquals(1, profile.channels.size)
        assertEquals("Business Talk", profile.topChannel)
        assertEquals(11.5, profile.channels.single().second, 0.001)
        assertEquals(
            "business podcast Business Talk",
            PodcastAiPolicy.localQuery(profile),
        )
        // Disliked spellings aggregate the same way.
        val disliked = PodcastAiPolicy.buildProfile(
            emptyList(),
            emptyList(),
            listOf(
                PodcastFeedback(
                    "s1", "Episode one talk", "Sad Show Podcast",
                    PodcastFeedbackAction.SKIP, 1L,
                ),
                PodcastFeedback(
                    "s2", "Episode two talk", "Sad Show",
                    PodcastFeedbackAction.SKIP, 2L,
                ),
            ),
        )
        assertEquals(1, disliked.dislikedChannels.size)
        assertEquals(
            "Sad Show", disliked.dislikedChannels.single().first,
        )
        assertEquals(
            -8.0, disliked.dislikedChannels.single().second, 0.001,
        )
        assertEquals(2, disliked.skippedCount)
    }

    @Test
    fun `rank and offline match canonical old profile rows`() {
        // A profile carrying the old raw spelling still
        // matches the bare channel name, and vice versa.
        val profile = PodcastProfile(
            topics = emptyList(),
            channels = listOf("Business Talk Podcast" to 5.0),
            preferredMinutes = 45,
            listenedCount = 1,
            completedCount = 1,
            skippedCount = 1,
            dislikedChannels = listOf("Sad Show Podcast" to -4.0),
        )
        val ranked = PodcastAiPolicy.rankCandidates(
            listOf(
                SearchResult(
                    "unknown", "Business podcast episode alpha",
                    "Unknown Channel", 2700, null,
                ),
                SearchResult(
                    "known", "Business podcast episode beta",
                    "Business Talk", 2700, null,
                ),
            ),
            profile,
            excludedIds = emptySet(),
        )
        assertEquals("known", ranked.first().videoId)
        fun item(id: String, title: String, channel: String) =
            PodcastHistoryItem(
                id = id, title = title, channel = channel,
                durationMs = 3_600_000, positionMs = 0,
                played = false,
            )
        val pick = PodcastAiPolicy.offlineFallback(
            listOf(
                item(
                    "disliked", "History episode one", "Sad Show",
                ),
                item(
                    "unknown", "History episode two",
                    "Unknown Channel",
                ),
            ),
            profile,
            seenIds = emptySet(),
        )
        assertEquals("unknown", pick?.id)
    }

    @Test
    fun `arabic spellings fold in topics evidence and live`() {
        // كاروبار with Arabic ك is still business.
        assertTrue(
            "business" in PodcastAiPolicy.topicsIn("كاروبار پر بات"),
        )
        // انٹرويو with Arabic ي is still podcast evidence.
        assertTrue(
            PodcastAiPolicy.hasPodcastEvidence(
                "انٹرويو خاص", "چينل",
            ),
        )
        assertTrue(
            PodcastAiPolicy.hasPodcastEvidence(
                "پوڈكاسٹ قسط", "چینل",
            ),
        )
        // Boundaries/plural evidence do not break.
        assertTrue(
            PodcastAiPolicy.hasPodcastEvidence(
                "Best Podcasts weekly", "Show",
            ),
        )
        assertFalse(
            PodcastAiPolicy.hasPodcastEvidence(
                "Podcasters weekly chat", "Show",
            ),
        )
        // A diacritic live marker folds and still rejects.
        assertFalse(
            PodcastAiPolicy.passesPodcastGate(
                "Business Podcast Líve Stream", "Show", 3600,
            ),
        )
    }

    @Test
    fun `latest verdict by fingerprint wins episode kept`() {
        val skip = PodcastFeedback(
            "old-id", "Business Talk Episode 5", "Biz",
            PodcastFeedbackAction.SKIP, 1L,
        )
        val listenReupload = PodcastFeedback(
            "new-id", "Business Talk Episode 5", "Biz Podcast",
            PodcastFeedbackAction.LISTEN, 2L,
        )
        val overturned = PodcastAiPolicy.buildProfile(
            emptyList(), emptyList(),
            listOf(skip, listenReupload),
        )
        assertEquals(0, overturned.skippedCount)
        assertTrue(overturned.skippedEpisodes.isEmpty())
        // Tie on atMs: the later entry is the verdict.
        val tie = PodcastAiPolicy.buildProfile(
            emptyList(), emptyList(),
            listOf(skip, listenReupload.copy(atMs = 1L)),
        )
        assertEquals(0, tie.skippedCount)
        // Reverse: a later SKIP blocks again.
        val blocked = PodcastAiPolicy.buildProfile(
            emptyList(), emptyList(),
            listOf(
                listenReupload.copy(atMs = 1L),
                skip.copy(atMs = 2L),
            ),
        )
        assertEquals(1, blocked.skippedCount)
        assertEquals(1, blocked.skippedEpisodes.size)
        // Episode 6 is never blocked by Episode 5's skip.
        assertFalse(
            PodcastAiPolicy.isSkippedEpisode(
                "Business Talk Episode 6", "Biz",
                blocked.skippedEpisodes,
            ),
        )
        assertTrue(
            PodcastAiPolicy.isSkippedEpisode(
                "Business Talk Episode 5", "Biz Podcast",
                blocked.skippedEpisodes,
            ),
        )
        // feedbackWith replaces by fingerprint, not only id,
        // and Episode 6 feedback keeps Episode 5's verdict.
        val replaced = PodcastAiPolicy.feedbackWith(
            listOf(skip), listenReupload,
        )
        assertEquals(1, replaced.size)
        assertEquals(
            PodcastFeedbackAction.LISTEN,
            replaced.single().action,
        )
        val both = PodcastAiPolicy.feedbackWith(
            listOf(skip),
            PodcastFeedback(
                "ep6", "Business Talk Episode 6", "Biz",
                PodcastFeedbackAction.LISTEN, 3L,
            ),
        )
        assertEquals(2, both.size)
    }

    @Test
    fun `retain feedback evicts superseded then listens`() {
        fun fb(
            id: String, title: String,
            action: PodcastFeedbackAction, atMs: Long,
        ) = PodcastFeedback(id, title, "Chan", action, atMs)
        val items = listOf(
            fb("a-skip", "Episode A", PodcastFeedbackAction.SKIP, 1L),
            fb(
                "a-listen", "Episode A",
                PodcastFeedbackAction.LISTEN, 2L,
            ),
            fb(
                "b-listen", "Episode B",
                PodcastFeedbackAction.LISTEN, 3L,
            ),
            fb(
                "c-listen", "Episode C",
                PodcastFeedbackAction.LISTEN, 4L,
            ),
            fb("d-skip", "Episode D", PodcastFeedbackAction.SKIP, 5L),
        )
        // Superseded a-skip evicts first even though it is
        // a SKIP; then the oldest latest LISTEN; the latest
        // SKIP survives; chronology is preserved.
        assertEquals(
            listOf("b-listen", "c-listen", "d-skip"),
            PodcastAiPolicy.retainFeedback(items, 3).map { it.id },
        )
        assertEquals(
            items, PodcastAiPolicy.retainFeedback(items, 5),
        )
        assertTrue(
            PodcastAiPolicy.retainFeedback(items, 0).isEmpty(),
        )
    }

    @Test
    fun `seen retention repeat becomes newest`() {
        assertEquals(
            listOf("a", "c", "b"),
            PodcastAiPolicy.retainSeenIds(
                listOf("a", "", "b", "a", " ", "c", "b"),
            ),
        )
        assertEquals(
            listOf("b", "a"),
            PodcastAiPolicy.appendSeen(listOf("a", "b"), "a"),
        )
        // Stored, then feedback order, then today last.
        assertEquals(
            listOf("c", "b", "a"),
            PodcastAiPolicy.seenIds(
                listOf(
                    PodcastFeedback(
                        "b", "T", "C",
                        PodcastFeedbackAction.SKIP, 1L,
                    ),
                ),
                listOf("a", "b", "c"),
                todayPickId = "a",
            ).toList(),
        )
        val capped = PodcastAiPolicy.retainSeenIds(
            (1..6_000).map { "id$it" },
        )
        assertEquals(PodcastAiPolicy.MAX_SEEN, capped.size)
        assertEquals("id1001", capped.first())
        assertEquals("id6000", capped.last())
    }
}
