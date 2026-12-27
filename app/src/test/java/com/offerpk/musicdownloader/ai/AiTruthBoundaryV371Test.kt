package com.offerpk.musicdownloader.ai

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ContentCategoryClassifier
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.download.ShareDownloadOutcome
import com.offerpk.musicdownloader.search.SearchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.71 Truth, Boundary & Flow — AI slice (core 1-4, 10
 * policy/settings + daily trigger/status, podcast
 * fallback/cap/seen, fingerprint/artist/duration gates).
 */
class AiTruthBoundaryV371Test {

    private fun result(
        id: String,
        title: String,
        artist: String,
        duration: Long = 240,
    ) = SearchResult(id, title, artist, duration, null)

    private fun profile(
        category: ContentCategory = ContentCategory.SONGS,
    ) = AiCategoryProfile(
        category = category,
        weight = 50.0,
        artists = listOf("Sidhu Moose Wala" to 30.0),
        genres = emptyList(),
        moods = listOf("punjabi" to 20.0),
    )

    private fun entry(
        id: String,
        category: ContentCategory = ContentCategory.SONGS,
        day: String = "2026-12-25",
        status: AiSongStatus = AiSongStatus.QUEUED,
        origin: String = AiSongEntry.ORIGIN_MORE,
        attempts: Int = 1,
    ) = AiSongEntry(
        videoId = id, title = "Title $id", artist = "Artist",
        category = category, day = day, status = status,
        origin = origin, attempts = attempts,
    )

    // Core 1: Try More production day retry/fail.
    @Test
    fun `try more production day retries next day and exhausts`() {
        val today = "2026-12-26"
        val entries = listOf(
            entry("a", day = "2026-12-25+more"),
            entry("b", day = "2026-12-26+more"),
            entry("c", day = "2026-12-27+more"),
            entry("d", day = "not-a-day+more"),
            entry("e", day = "2026-12-25+more", attempts = 3),
        )
        assertEquals(
            "2026-12-25",
            AiSongsPolicy.productionDay("2026-12-25+more"),
        )
        assertNull(AiSongsPolicy.productionDay("2026-13-40"))
        assertEquals(
            listOf("a"),
            AiSongsPolicy.retryable(
                entries, today, ContentCategory.SONGS,
            ).map { it.videoId },
        )
        assertTrue(AiSongsPolicy.isExhausted(entries[4], today))
        assertFalse(AiSongsPolicy.isExhausted(entries[0], today))
        assertFalse(AiSongsPolicy.isExhausted(entries[1], today))
    }

    // Core 1: queue outcome truth, no false added.
    @Test
    fun `queue truth only queued counts as added`() {
        assertEquals(
            AiSongsPolicy.QueueTruth.QUEUED,
            AiSongsPolicy.queueTruth(ShareDownloadOutcome.QUEUED),
        )
        assertEquals(
            AiSongsPolicy.QueueTruth.WAITING,
            AiSongsPolicy.queueTruth(
                ShareDownloadOutcome.WAITING_WIFI,
            ),
        )
        assertEquals(
            AiSongsPolicy.QueueTruth.WAITING,
            AiSongsPolicy.queueTruth(
                ShareDownloadOutcome.HELD_SAVED,
            ),
        )
        assertEquals(
            AiSongsPolicy.QueueTruth.CHECKING,
            AiSongsPolicy.queueTruth(
                ShareDownloadOutcome.CHECKING_DUPLICATE,
            ),
        )
        assertEquals(
            AiSongsPolicy.QueueTruth.ALREADY,
            AiSongsPolicy.queueTruth(
                ShareDownloadOutcome.ALREADY_QUEUED,
            ),
        )
        assertEquals(
            AiSongsPolicy.QueueTruth.NOT_ADDED,
            AiSongsPolicy.queueTruth(
                ShareDownloadOutcome.PAUSED_NOT_SAVED,
            ),
        )
        assertFalse(
            AiSongsPolicy.fillsBatch(
                AiSongsPolicy.QueueTruth.ALREADY,
            ),
        )
        assertEquals(
            "added_3_SONGS",
            AiSongsPolicy.batchStatus(
                3, 0, 0, 0, ContentCategory.SONGS,
            ),
        )
        assertEquals(
            "waiting_5_NAAT",
            AiSongsPolicy.batchStatus(
                0, 5, 0, 0, ContentCategory.NAAT,
            ),
        )
        assertEquals(
            "checking_5",
            AiSongsPolicy.batchStatus(0, 0, 5, 0, null),
        )
        assertEquals(
            "mixed_q1_w2_c2_SONGS",
            AiSongsPolicy.batchStatus(
                1, 2, 2, 0, ContentCategory.SONGS,
            ),
        )
        assertEquals(
            "already_queued_SONGS",
            AiSongsPolicy.batchStatus(
                0, 0, 0, 4, ContentCategory.SONGS,
            ),
        )
        assertEquals(
            "no_candidates",
            AiSongsPolicy.batchStatus(0, 0, 0, 0, null),
        )
    }

    // Core 2: podcast hard gate.
    @Test
    fun `podcast gate rejects song naat short and unknown`() {
        val profile = PodcastAiPolicy.buildProfile(
            listOf(
                PodcastHistoryItem(
                    "h", "Business podcast", "Chan",
                    3_600_000, 3_600_000, true,
                ),
            ),
            emptyList(), emptyList(),
        )
        val ranked = PodcastAiPolicy.rankCandidates(
            listOf(
                result("song", "Business Song Official", "C", 2700),
                result("naat", "Naat Sharif Podcast", "C", 2700),
                result("qaw", "Qawwali Podcast Night", "C", 2700),
                result("short", "Business podcast clip", "C", 300),
                result("unknown", "Business podcast", "C", 0),
                result("bare", "Business success talk", "C", 2700),
                result(
                    "good", "Business podcast episode", "C", 2700,
                ),
                result(
                    "music", "Music business podcast episode",
                    "C", 2700,
                ),
            ),
            profile, emptySet(),
        )
        assertEquals(
            setOf("good", "music"),
            ranked.map { it.videoId }.toSet(),
        )
        // Gemini plan must ask for a podcast, never a song.
        assertNull(
            PodcastAiPolicy.parseGeminiPlan(
                """{"query":"business song Urdu","reason":"x"}""",
            ),
        )
        assertNull(
            PodcastAiPolicy.parseGeminiPlan(
                """{"query":"naat podcast Urdu","reason":"x"}""",
            ),
        )
        assertTrue(
            PodcastAiPolicy.parseGeminiPlan(
                """{"query":"business podcast Urdu","reason":"x"}""",
            ) != null,
        )
    }

    // Enhancement: podcast offline fallback + seen.
    @Test
    fun `podcast offline fallback picks unheard unseen episode`() {
        val profile = PodcastAiPolicy.buildProfile(
            listOf(
                PodcastHistoryItem(
                    "h", "Business podcast", "BizChan",
                    3_600_000, 3_600_000, true,
                ),
            ),
            emptyList(), emptyList(),
        )
        fun ep(
            id: String, title: String, played: Boolean = false,
            positionMs: Long = 0, durationMs: Long = 2_700_000,
        ) = PodcastHistoryItem(
            id, title, "BizChan", durationMs, positionMs, played,
        )
        val episodes = listOf(
            ep("seen", "Business podcast episode one"),
            ep("played", "Business podcast episode two", true),
            ep(
                "half", "Business podcast episode three",
                positionMs = 2_000_000,
            ),
            ep("naat", "Naat Sharif special"),
            ep(
                "short", "Business podcast clip",
                durationMs = 120_000,
            ),
            ep("good", "Business startup podcast episode"),
        )
        val pick = PodcastAiPolicy.offlineFallback(
            episodes, profile, seenIds = setOf("seen", "h"),
        )
        assertEquals("good", pick?.id)
        // Seen policy unions feedback, stored and today.
        assertEquals(
            setOf("a", "b", "c"),
            PodcastAiPolicy.seenIds(
                listOf(
                    PodcastFeedback(
                        "a", "T", "C",
                        PodcastFeedbackAction.SKIP, 1L,
                    ),
                ),
                listOf("b"), todayPickId = "c",
            ),
        )
    }

    // Enhancement: podcast skip cap is policy, refresh too.
    @Test
    fun `podcast skip cap blocks replacement and refresh`() {
        val today = "2026-12-26"
        assertTrue(
            PodcastAiPolicy.skipDecision(today, 2, today)
                .mayReplace,
        )
        val capped = PodcastAiPolicy.skipDecision(today, 3, today)
        assertEquals(4, capped.skipsToday)
        assertFalse(capped.mayReplace)
        assertEquals(0, capped.replacementsLeft)
        assertFalse(
            PodcastAiPolicy.generationAllowed(
                today, 4, today, hasTodayPick = false,
            ),
        )
        assertTrue(
            PodcastAiPolicy.generationAllowed(
                today, 4, today, hasTodayPick = true,
            ),
        )
        assertTrue(
            PodcastAiPolicy.generationAllowed(
                "2026-12-25", 4, today, hasTodayPick = false,
            ),
        )
    }

    // Core 3: classifier unknown for AI, never Songs.
    @Test
    fun `classifier unknown is null for ai legacy stays songs`() {
        assertNull(
            ContentCategoryClassifier.classifyForAi(
                "Faslon Ko Takalluf", "Some Channel",
            ),
        )
        assertEquals(
            ContentCategory.SONGS,
            ContentCategoryClassifier.classify(
                "Faslon Ko Takalluf", "Some Channel",
            ),
        )
        assertEquals(
            ContentCategory.SONGS,
            ContentCategoryClassifier.classifyForAi(
                "Punjabi Party Hit", "Newcomer",
            ),
        )
        assertEquals(
            ContentCategory.NAAT,
            ContentCategoryClassifier.classifyForAi(
                "Punjabi Naat Sharif", "Someone",
            ),
        )
        // Unknown query never drives a Songs batch.
        assertEquals(
            AiSongsPolicy.localQuery(profile()),
            AiSongsPolicy.ensureMoodQuery(
                "vibes daily", profile(),
            ),
        )
    }

    // Core 3: unknown candidate needs liked-artist evidence,
    // mood-only unknown goes to Review flagged unknown.
    @Test
    fun `unknown candidate review unless liked artist`() {
        val ranked = AiSongsPolicy.rankCandidates(
            listOf(
                result("liked", "Brand New", "Sidhu Moose Wala"),
                result("mood", "Punjabi Dil", "Stranger"),
                result("plain", "Quiet River", "Stranger"),
            ),
            profile(), emptySet(),
        )
        // "Punjabi" is explicit Songs evidence; liked-artist
        // unknown ranks; plain unknown never does.
        assertEquals(
            setOf("liked", "mood"),
            ranked.map { it.videoId }.toSet(),
        )
        val review = AiGeminiIdeasPolicy.reviewCandidates(
            listOf(
                result("u1", "Romantic Dil Da Haal", "Stranger"),
                result("u2", "Brand New", "Sidhu Moose Wala"),
            ),
            profile().copy(moods = listOf("romantic" to 20.0)),
            emptySet(), emptyList(), emptySet(),
        )
        // u1: unknown + mood taste (romantic) = Review unknown.
        // u2: unknown + liked artist = ranks, not held.
        assertEquals(listOf("u1"), review.map { it.videoId })
        assertTrue(review.first().unknownCategory)
        // Gate: unknown blocks by default, explicit mismatch
        // is its own reason, stored-row allowance is narrow.
        assertEquals(
            AiGeminiIdeasPolicy.GateBlock.UNKNOWN_CATEGORY,
            AiGeminiIdeasPolicy.gateBlock(
                "Quiet River", "Stranger", 240,
                ContentCategory.SONGS, emptyList(), emptySet(),
            ),
        )
        assertNull(
            AiGeminiIdeasPolicy.gateBlock(
                "Quiet River", "Stranger", 240,
                ContentCategory.SONGS, emptyList(), emptySet(),
                unknownAllowed = true,
            ),
        )
        assertEquals(
            AiGeminiIdeasPolicy.GateBlock.WRONG_CATEGORY,
            AiGeminiIdeasPolicy.gateBlock(
                "Naat Sharif", "Stranger", 240,
                ContentCategory.SONGS, emptyList(), emptySet(),
                unknownAllowed = true,
            ),
        )
    }

    // Core 3: ai-index stated category scoped / Review.
    @Test
    fun `index stated category confirmed or review never songs`() {
        val entries = AiIndexPolicy.parse(
            """{"entries":[
              {"name":"295","artist":"Sidhu","source":"295 song",
               "category":"SONGS","score":95,"date":"2026-12-26"},
              {"name":"Faslon","artist":"Qari","source":"faslon",
               "category":"SONGS","score":90,"date":"2026-12-26"},
              {"name":"Salam","artist":"X","source":"naat sharif",
               "category":"SONGS","score":89,"date":"2026-12-26"},
              {"name":"Ghost","artist":"Y","source":"ghost song",
               "category":"BOGUS","score":99,"date":"2026-12-26"}
            ]}""",
        )
        assertEquals(3, entries.size)
        assertEquals(
            listOf("295"),
            AiIndexPolicy.visible(
                entries, ContentCategory.SONGS, emptySet(),
            ).map { it.name },
        )
        assertEquals(
            setOf("Faslon", "Salam"),
            AiIndexPolicy.reviewEntries(
                entries, ContentCategory.SONGS, emptySet(),
            ).map { it.name }.toSet(),
        )
    }

    // Core 4: category move migrates entry/record, no penalty.
    @Test
    fun `category move migrates entry and record merges`() {
        val entries = listOf(
            entry(
                "v1", ContentCategory.SONGS,
                status = AiSongStatus.DOWNLOADED,
                origin = AiSongEntry.ORIGIN_DAILY,
            ),
            entry(
                "v1", ContentCategory.NAAT,
                status = AiSongStatus.REMOVED,
            ),
            entry("v2", ContentCategory.SONGS),
        )
        val moved = AiEntryMovePolicy.migrateCategory(
            entries, "v1",
            ContentCategory.SONGS, ContentCategory.NAAT,
        )
        assertEquals(2, moved.size)
        val v1 = moved.first { it.videoId == "v1" }
        assertEquals(ContentCategory.NAAT, v1.category)
        assertEquals(AiSongStatus.DOWNLOADED, v1.status)
        assertEquals("", v1.removedReason)
        // Hisaab in the new section: present, not deleted.
        val song = Song(
            id = 1, videoId = "v1", title = "Title v1",
            uploader = "Artist", durationSec = 240,
            filePath = "/tmp/v1.mp3", thumbnailPath = null,
            category = "NAAT", playCount = 3,
        )
        val rows = AiRecordPolicy.rows(
            moved.filter { it.videoId == "v1" },
            listOf(song), emptyList(),
        )
        assertEquals(1, rows.size)
        assertFalse(rows.first().deleted)
        assertEquals(3, rows.first().plays)

        val events = listOf(
            AiRecordEvent(
                "v1", fullPlays = 2, skips = 1, kept = true,
                category = ContentCategory.SONGS,
                updatedAtMs = 10,
            ),
            AiRecordEvent(
                "v1", fullPlays = 1, earlySkips = 1,
                category = ContentCategory.NAAT,
                updatedAtMs = 20, lastPlayPercent = 90,
            ),
            AiRecordEvent("v9", fullPlays = 5),
        )
        val movedEvents = AiRecordPolicy.migrateCategory(
            events, "v1",
            ContentCategory.SONGS, ContentCategory.NAAT,
        )
        val merged = movedEvents.first { it.videoId == "v1" }
        assertEquals(ContentCategory.NAAT, merged.category)
        assertEquals(3, merged.fullPlays)
        assertEquals(1, merged.skips)
        assertEquals(1, merged.earlySkips)
        assertTrue(merged.kept)
        assertEquals(90, merged.lastPlayPercent)
        assertEquals(2, movedEvents.size)
    }

    // Core 10: auto-network switches + Wi-Fi gate.
    @Test
    fun `auto network switches wifi gate manual bypass`() {
        fun decide(
            kind: AiAutoNetworkKind,
            podcast: Boolean = true,
            index: Boolean = true,
            wifi: Boolean = true,
            metered: Boolean = false,
            manual: Boolean = false,
        ) = AiNetworkPolicy.decide(
            kind, podcast, index, wifi, metered, manual,
        )
        assertEquals(
            AiAutoNetworkDecision.ALLOWED,
            decide(AiAutoNetworkKind.PODCAST),
        )
        assertEquals(
            AiAutoNetworkDecision.OFF,
            decide(AiAutoNetworkKind.PODCAST, podcast = false),
        )
        assertEquals(
            AiAutoNetworkDecision.OFF,
            decide(AiAutoNetworkKind.INDEX, index = false),
        )
        assertEquals(
            AiAutoNetworkDecision.WAITING_WIFI,
            decide(AiAutoNetworkKind.INDEX, metered = true),
        )
        assertEquals(
            AiAutoNetworkDecision.ALLOWED,
            decide(
                AiAutoNetworkKind.INDEX,
                wifi = false, metered = true,
            ),
        )
        assertEquals(
            AiAutoNetworkDecision.MANUAL,
            decide(
                AiAutoNetworkKind.PODCAST, podcast = false,
                metered = true, manual = true,
            ),
        )
        assertFalse(
            AiNetworkPolicy.mayUseNetwork(
                AiAutoNetworkDecision.WAITING_WIFI,
            ),
        )
    }

    // Core 10: aggregate sanitising, no links/instructions.
    @Test
    fun `aggregate summary sanitised counts and names only`() {
        val dirty = AiAggregatePolicy.cleanToken(
            "Evil https://x.example {\"query\":\"naat\"}\nChannel",
        )
        assertFalse(dirty.contains("http"))
        assertFalse(dirty.contains("{"))
        assertFalse(dirty.contains("\n"))
        val summary = AiSongsPolicy.summaryForGemini(
            listOf(
                profile().copy(
                    artists = listOf(
                        "Sidhu https://bad.example" to 30.0,
                    ),
                ),
            ),
        )
        assertFalse(summary.contains("http"))
        assertTrue(summary.contains("SONGS"))
    }

    // Enhancement: fingerprint / artist cap / duration-live.
    @Test
    fun `fingerprint artist cap duration live gates`() {
        val candidates = listOf(
            result("a1", "Punjabi Hit Song", "Sidhu Moose Wala"),
            result(
                "a2", "Punjabi Hit Song Official Video",
                "Sidhu Moose Wala", 242,
            ),
            result("b1", "Punjabi Two Song", "Sidhu Moose Wala"),
            result("c1", "Punjabi Three Song", "Sidhu Moose Wala"),
            result("d1", "Punjabi Four Song", "Other Artist"),
            result("e1", "Punjabi Five Song", "Third Artist"),
            result("live", "Punjabi Live Stream Song", "Other", 240),
            result("short", "Punjabi Song #shorts", "Other", 45),
            result("long", "Punjabi Song Mix", "Other", 3600),
            result("owned", "Punjabi Owned Song", "Other", 240),
        )
        val ranked = AiSongsPolicy.rankCandidates(
            candidates, profile(), emptySet(),
            batchLimit = 5,
            owned = listOf(
                AiSongsPolicy.OwnedFingerprint(
                    "Punjabi Owned", "Other", 241,
                ),
            ),
        )
        val ids = ranked.map { it.videoId }
        // Fingerprint: a2 re-upload and owned never rank.
        assertFalse("a2" in ids)
        assertFalse("owned" in ids)
        // Duration/live gate.
        assertFalse("live" in ids)
        assertFalse("short" in ids)
        assertFalse("long" in ids)
        // Artist soft cap + v4.09 backfill: diverse picks
        // lead, third Sidhu backfills only to fill five.
        assertEquals(5, ids.size)
        assertTrue(
            ids.take(4).count {
                it in setOf("a1", "b1", "c1")
            } <= 2,
        )
        assertEquals("c1", ids.last())
        assertTrue(ids.indexOf("d1") < ids.indexOf("c1"))
    }

    // Enhancement: daily status snapshot truth.
    @Test
    fun `daily status due remaining and last run`() {
        val entries = (1..2).map {
            entry(
                "v$it", day = "2026-12-26",
                origin = AiSongEntry.ORIGIN_DAILY,
                status = AiSongStatus.DOWNLOADED,
            )
        } + entry(
            "more", day = "2026-12-26",
            origin = AiSongEntry.ORIGIN_MORE,
            status = AiSongStatus.DOWNLOADED,
        )
        val status = AiSongsPolicy.dailyStatus(
            enabled = true, entries = entries,
            today = "2026-12-26",
            lastRunDay = "2026-12-26",
            lastStatus = "checking_2",
        )
        // v3.82: no daily cap; count is every origin and
        // a due batch always brings five more.
        assertEquals(3, status.todayCount)
        assertEquals(5, status.remaining)
        assertTrue(status.due)
        assertEquals("checking_2", status.lastStatus)
        assertFalse(
            AiSongsPolicy.dailyStatus(
                enabled = false, entries = entries,
                today = "2026-12-26", lastRunDay = "",
                lastStatus = "off",
            ).due,
        )
    }
}
