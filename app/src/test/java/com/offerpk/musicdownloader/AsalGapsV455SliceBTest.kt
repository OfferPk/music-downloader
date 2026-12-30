package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiCategoryProfile
import com.offerpk.musicdownloader.ai.AiSongEntry
import com.offerpk.musicdownloader.ai.AiSongStatus
import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.ai.AiSongsStore
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ListeningDailyRecord
import com.offerpk.musicdownloader.data.Song
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.55 slice B: weekly AI ten most-listened-like
 * downloads. Separate BatchKind/weekly path — the
 * daily clock, owed duty, allocation epoch and
 * backoff are never eaten by the weekly batch, one
 * duty per week with no catch-up stack, allocation
 * only from real last-7-days ledger history (never
 * lifetime playCount, never a Songs-only guess),
 * category-isolated boost, truthful waiting status,
 * and the Gemini summary still carries no title or
 * artist. No version bump in this slice.
 */
class AsalGapsV455SliceBTest {

    // 2026-12-28 is a Monday; today is that Wednesday.
    private val monday: Long =
        LocalDate.of(2026, 12, 28).toEpochDay()
    private val today: Long = monday + 2L

    private fun record(
        epochDay: Long = today,
        songId: Long = 1L,
        videoId: String = "vid1",
        category: ContentCategory = ContentCategory.SONGS,
        plays: Int = 1,
        listenedMs: Long = 180_000L,
    ) = ListeningDailyRecord(
        epochDay = epochDay,
        songId = songId,
        videoId = videoId,
        category = category,
        plays = plays,
        listenedMs = listenedMs,
        appMs = listenedMs,
        carMs = 0L,
        unknownMs = 0L,
    )

    private fun song(
        id: Long,
        videoId: String,
        title: String,
        uploader: String,
        category: ContentCategory,
        playCount: Int = 0,
    ) = Song(
        id = id,
        videoId = videoId,
        title = title,
        uploader = uploader,
        durationSec = 240L,
        filePath = "/tmp/$videoId.mp3",
        thumbnailPath = null,
        category = category.name,
        playCount = playCount,
    )

    private fun entry(
        videoId: String,
        category: ContentCategory,
        origin: String,
        day: String = "2026-12-29",
        status: AiSongStatus = AiSongStatus.QUEUED,
    ) = AiSongEntry(
        videoId = videoId,
        title = "Title $videoId",
        artist = "Artist $videoId",
        category = category,
        day = day,
        status = status,
        origin = origin,
    )

    // ---- Week marker + due / rollover / no catch-up ----

    @Test
    fun `week start is monday for every weekday`() {
        for (offset in 0L..6L) {
            assertEquals(
                monday,
                AiSongsPolicy.weekStartEpochDay(monday + offset),
            )
        }
        assertEquals(
            monday + 7L,
            AiSongsPolicy.weekStartEpochDay(monday + 7L),
        )
    }

    @Test
    fun `first run due only with real last seven days history`() {
        val due = AiSongsPolicy.weeklyDecision(
            lastWeeklyWeekStart = 0L,
            weeklyOwedAllocation = emptyMap(),
            records = listOf(record(epochDay = today - 6L)),
            todayEpochDay = today,
        )
        assertTrue(due.due)
        assertFalse(due.waitingHistory)
        assertEquals(10, due.allocation.values.sum())

        // Eight days old is not this week's history.
        val stale = AiSongsPolicy.weeklyDecision(
            lastWeeklyWeekStart = 0L,
            weeklyOwedAllocation = emptyMap(),
            records = listOf(record(epochDay = today - 7L)),
            todayEpochDay = today,
        )
        assertFalse(stale.due)
        assertTrue(stale.waitingHistory)
        assertTrue(stale.allocation.isEmpty())

        // No ledger at all: waiting, never a guess.
        val none = AiSongsPolicy.weeklyDecision(
            lastWeeklyWeekStart = 0L,
            weeklyOwedAllocation = emptyMap(),
            records = emptyList(),
            todayEpochDay = today,
        )
        assertFalse(none.due)
        assertTrue(none.waitingHistory)

        // Future-dated rows are not history either.
        val future = AiSongsPolicy.weeklyDecision(
            lastWeeklyWeekStart = 0L,
            weeklyOwedAllocation = emptyMap(),
            records = listOf(record(epochDay = today + 3L)),
            todayEpochDay = today,
        )
        assertFalse(future.due)
        assertTrue(future.waitingHistory)
    }

    @Test
    fun `three weeks away earns one fresh ten never a stack`() {
        val decision = AiSongsPolicy.weeklyDecision(
            lastWeeklyWeekStart = monday - 21L,
            weeklyOwedAllocation = mapOf(
                ContentCategory.NAAT to 4,
            ),
            records = listOf(record()),
            todayEpochDay = today,
        )
        assertTrue(decision.due)
        assertFalse(decision.topUp)
        // Exactly ten, and the stale owed Naat duty
        // from three weeks ago is replaced, not added.
        assertEquals(
            mapOf(ContentCategory.SONGS to 10),
            decision.allocation,
        )
    }

    @Test
    fun `done this week is not due again`() {
        val decision = AiSongsPolicy.weeklyDecision(
            lastWeeklyWeekStart = monday,
            weeklyOwedAllocation = emptyMap(),
            records = listOf(record()),
            todayEpochDay = today,
        )
        assertFalse(decision.due)
        assertFalse(decision.waitingHistory)
    }

    @Test
    fun `partial owed tops up same week and expires on rollover`() {
        val owed = mapOf(
            ContentCategory.SONGS to 2,
            ContentCategory.NAAT to 1,
        )
        val topUp = AiSongsPolicy.weeklyDecision(
            lastWeeklyWeekStart = monday,
            weeklyOwedAllocation = owed,
            records = listOf(record()),
            todayEpochDay = today,
        )
        assertTrue(topUp.due)
        assertTrue(topUp.topUp)
        assertEquals(owed, topUp.allocation)

        // Next week the old owed duty is gone: a fresh
        // ten from the new last seven days replaces it.
        val nextWeek = AiSongsPolicy.weeklyDecision(
            lastWeeklyWeekStart = monday,
            weeklyOwedAllocation = owed,
            records = listOf(
                record(
                    epochDay = monday + 8L,
                    category = ContentCategory.QAWWALI,
                ),
            ),
            todayEpochDay = monday + 9L,
        )
        assertTrue(nextWeek.due)
        assertFalse(nextWeek.topUp)
        assertEquals(
            mapOf(ContentCategory.QAWWALI to 10),
            nextWeek.allocation,
        )
    }

    @Test
    fun `future week marker is not due and invents nothing`() {
        val decision = AiSongsPolicy.weeklyDecision(
            lastWeeklyWeekStart = monday + 14L,
            weeklyOwedAllocation = emptyMap(),
            records = listOf(record()),
            todayEpochDay = today,
        )
        assertFalse(decision.due)
        assertFalse(decision.waitingHistory)
        assertTrue(decision.allocation.isEmpty())
    }

    // ---- Allocation: share, zero-history, no fallback ----

    @Test
    fun `allocation follows listening share zero history gets zero`() {
        val allocation = AiSongsPolicy.weeklyAllocation(
            records = listOf(
                record(
                    videoId = "s1",
                    category = ContentCategory.SONGS,
                    plays = 0,
                    listenedMs = 700_000L,
                ),
                record(
                    videoId = "n1",
                    category = ContentCategory.NAAT,
                    plays = 0,
                    listenedMs = 300_000L,
                ),
            ),
            todayEpochDay = today,
        )
        assertEquals(
            mapOf(
                ContentCategory.SONGS to 7,
                ContentCategory.NAAT to 3,
            ),
            allocation,
        )
        // Qawwali heard nothing this week: exactly
        // zero, no invented seat.
        assertFalse(
            allocation.containsKey(ContentCategory.QAWWALI),
        )
    }

    @Test
    fun `no history allocates nothing no songs only fallback`() {
        assertTrue(
            AiSongsPolicy.weeklyAllocation(
                emptyList(), today,
            ).isEmpty(),
        )
        // Empty rows (no plays, no time) are not taste.
        assertTrue(
            AiSongsPolicy.weeklyAllocation(
                listOf(
                    record(plays = 0, listenedMs = 0L),
                ),
                today,
            ).isEmpty(),
        )
        assertFalse(
            AiSongsPolicy.weeklyHistoryPresent(
                listOf(record(plays = 0, listenedMs = 0L)),
                today,
            ),
        )
    }

    @Test
    fun `weekly owed sanitize caps at ten daily cap stays five`() {
        val big = mapOf(
            ContentCategory.SONGS to 9,
            ContentCategory.NAAT to 9,
            ContentCategory.QAWWALI to 9,
        )
        assertEquals(
            10,
            AiSongsPolicy.sanitizeWeeklyOwedAllocation(big)
                .values.sum(),
        )
        assertEquals(
            5,
            AiSongsPolicy.sanitizeOwedAllocation(big)
                .values.sum(),
        )
        assertEquals(
            mapOf(ContentCategory.NAAT to 3),
            AiSongsPolicy.weeklyOwedShortfall(
                allocation = mapOf(
                    ContentCategory.SONGS to 7,
                    ContentCategory.NAAT to 3,
                ),
                filledByCategory = mapOf(
                    ContentCategory.SONGS to 7,
                ),
                alreadyByCategory = emptyMap(),
            ),
        )
    }

    // ---- Boost: category isolation, bounded ----

    @Test
    fun `boost is exact category only and bounded`() {
        val boost = AiSongsPolicy.weeklyBoostBySong(
            records = listOf(
                record(
                    videoId = "shared",
                    category = ContentCategory.SONGS,
                    plays = 500,
                    listenedMs = 999_000_000L,
                ),
                record(
                    videoId = "old",
                    epochDay = today - 7L,
                ),
                record(videoId = "  "),
            ),
            todayEpochDay = today,
        )
        assertEquals(
            AiSongsPolicy.MAX_WEEKLY_BOOST,
            boost["shared" to ContentCategory.SONGS] ?: -1.0,
            0.001,
        )
        // Same videoId in Naat gets nothing.
        assertFalse(
            boost.containsKey(
                "shared" to ContentCategory.NAAT,
            ),
        )
        assertFalse(
            boost.containsKey("old" to ContentCategory.SONGS),
        )
        assertEquals(1, boost.size)
    }

    @Test
    fun `profile boost never crosses category`() {
        val songs = listOf(
            song(
                1L, "shared", "Dil Song", "Songs Artist",
                ContentCategory.SONGS,
            ),
            song(
                2L, "shared", "Noor Naat", "Naat Artist",
                ContentCategory.NAAT,
            ),
        )
        val plain = AiSongsPolicy.profiles(
            songs, emptyList(), nowMs = 1_700_000_000_000L,
        )
        val boosted = AiSongsPolicy.profiles(
            songs, emptyList(), nowMs = 1_700_000_000_000L,
            weeklyBoost = mapOf(
                ("shared" to ContentCategory.SONGS) to 20.0,
            ),
        )
        fun artistWeight(
            profiles: List<AiCategoryProfile>,
            category: ContentCategory,
            artist: String,
        ) = profiles.first { it.category == category }
            .artists.firstOrNull { it.first == artist }
            ?.second ?: 0.0
        assertTrue(
            artistWeight(
                boosted, ContentCategory.SONGS, "Songs Artist",
            ) > artistWeight(
                plain, ContentCategory.SONGS, "Songs Artist",
            ),
        )
        assertEquals(
            artistWeight(
                plain, ContentCategory.NAAT, "Naat Artist",
            ),
            artistWeight(
                boosted, ContentCategory.NAAT, "Naat Artist",
            ),
            0.001,
        )
    }

    // ---- Daily path untouched by weekly ----

    @Test
    fun `weekly merge preserves daily clock owed epoch status`() {
        val baseline = AiSongsStore.State(
            lastStatus = "added_5",
            lastAttemptAtMs = 111L,
            lastBatchAtMs = 222L,
            lastVersionCode = 257L,
            owedTopUpCount = 2,
            owedAllocation = mapOf(
                ContentCategory.NAAT to 2,
            ),
            allocationEpoch = 7L,
            learningGeneration = 3L,
        )
        // A weekly batch snapshot: only weekly fields
        // moved, every daily field is the baseline's.
        val weeklyBatch = baseline.copy(
            entries = listOf(
                entry(
                    "w1", ContentCategory.SONGS,
                    AiSongEntry.ORIGIN_WEEKLY,
                ),
            ),
            lastWeeklyWeekStart = monday,
            weeklyOwedAllocation = mapOf(
                ContentCategory.SONGS to 3,
            ),
            weeklyStatus = "partial_7_of_10",
            weeklyAttemptAtMs = 999L,
        )
        val merged = AiSongsPolicy.mergeBatchState(
            baseline, baseline, weeklyBatch,
        )
        assertEquals("added_5", merged.lastStatus)
        assertEquals(111L, merged.lastAttemptAtMs)
        assertEquals(222L, merged.lastBatchAtMs)
        assertEquals(257L, merged.lastVersionCode)
        assertEquals(2, merged.owedTopUpCount)
        assertEquals(
            mapOf(ContentCategory.NAAT to 2),
            merged.owedAllocation,
        )
        assertEquals(7L, merged.allocationEpoch)
        assertEquals(monday, merged.lastWeeklyWeekStart)
        assertEquals(
            mapOf(ContentCategory.SONGS to 3),
            merged.weeklyOwedAllocation,
        )
        assertEquals("partial_7_of_10", merged.weeklyStatus)
    }

    @Test
    fun `daily merge never rewinds a weekly finish`() {
        val baseline = AiSongsStore.State(
            learningGeneration = 3L,
        )
        val current = baseline.copy(
            lastWeeklyWeekStart = monday,
            weeklyStatus = "added_10",
            weeklyAttemptAtMs = 500L,
        )
        val dailyBatch = baseline.copy(
            lastStatus = "added_5",
            lastBatchAtMs = 600L,
            allocationEpoch = 1L,
        )
        val merged = AiSongsPolicy.mergeBatchState(
            baseline, current, dailyBatch,
        )
        assertEquals(monday, merged.lastWeeklyWeekStart)
        assertEquals("added_10", merged.weeklyStatus)
        assertEquals(500L, merged.weeklyAttemptAtMs)
        assertEquals("added_5", merged.lastStatus)
    }

    @Test
    fun `reset clears weekly duty and batch cannot resurrect it`() {
        // Reset writes a fresh State: weekly defaults.
        val reset = AiSongsStore.State(
            learningGeneration = 9L,
        )
        assertEquals(0L, reset.lastWeeklyWeekStart)
        assertTrue(reset.weeklyOwedAllocation.isEmpty())
        assertEquals("", reset.weeklyStatus)
        assertEquals(0L, reset.weeklyAttemptAtMs)

        // A weekly batch started before the reset
        // merging after it must not bring the duty back.
        val baseline = AiSongsStore.State(
            learningGeneration = 3L,
            lastWeeklyWeekStart = monday,
            weeklyOwedAllocation = mapOf(
                ContentCategory.SONGS to 4,
            ),
            weeklyStatus = "partial_6_of_10",
        )
        val batch = baseline.copy(
            weeklyStatus = "added_10",
            weeklyOwedAllocation = emptyMap(),
        )
        val merged = AiSongsPolicy.mergeBatchState(
            baseline, reset, batch,
        )
        assertEquals(0L, merged.lastWeeklyWeekStart)
        assertTrue(merged.weeklyOwedAllocation.isEmpty())
        assertEquals("", merged.weeklyStatus)
        assertEquals(0L, merged.weeklyAttemptAtMs)
        assertEquals(9L, merged.learningGeneration)
    }

    @Test
    fun `weekly backoff is its own waiting states never rest`() {
        val now = 1_700_000_000_000L
        assertTrue(
            AiSongsPolicy.weeklyBackoffActive(
                "search_failed", now - 60_000L, now,
            ),
        )
        assertTrue(
            AiSongsPolicy.weeklyBackoffActive(
                "partial_7_of_10", now - 60_000L, now,
            ),
        )
        assertFalse(
            AiSongsPolicy.weeklyBackoffActive(
                "waiting_wifi", now - 60_000L, now,
            ),
        )
        assertFalse(
            AiSongsPolicy.weeklyBackoffActive(
                "waiting_history", now - 60_000L, now,
            ),
        )
        assertFalse(
            AiSongsPolicy.weeklyBackoffActive(
                "waiting_budget", now - 60_000L, now,
            ),
        )
        assertFalse(
            AiSongsPolicy.weeklyBackoffActive(
                "search_failed",
                now - AiSongsPolicy.SEARCH_BACKOFF_MS - 1L,
                now,
            ),
        )
        // The daily backoff reader never sees a weekly
        // status, and vice versa.
        assertFalse(
            AiSongsPolicy.searchBackoffActive(
                "added_10", now - 60_000L, now,
            ),
        )
    }

    @Test
    fun `weekly origin never eats daily five and retries alone`() {
        val entries = listOf(
            entry(
                "w1", ContentCategory.SONGS,
                AiSongEntry.ORIGIN_WEEKLY, day = "2026-12-30",
            ),
            entry(
                "d1", ContentCategory.SONGS,
                AiSongEntry.ORIGIN_DAILY, day = "2026-12-30",
            ),
        )
        assertEquals(
            AiSongsPolicy.BATCH_SIZE - 1,
            AiSongsPolicy.remainingToday(
                entries, "2026-12-30",
            ),
        )
        val retry = AiSongsPolicy.retryable(
            entries, "2026-12-31", null,
            originFilter = AiSongEntry.ORIGIN_WEEKLY,
        )
        assertEquals(listOf("w1"), retry.map { it.videoId })
    }

    // ---- Status truth ----

    @Test
    fun `waiting budget and wifi are never added`() {
        assertEquals(
            "waiting_budget",
            AiSongsPolicy.weeklyBatchStatus(
                queued = 0, waitingWifi = 0,
                waitingBudget = 10, waitingOther = 0,
                checking = 0, already = 0, notAdded = 0,
                searchFailed = false, remaining = 10,
            ),
        )
        assertEquals(
            "waiting_wifi",
            AiSongsPolicy.weeklyBatchStatus(
                queued = 0, waitingWifi = 10,
                waitingBudget = 0, waitingOther = 0,
                checking = 0, already = 0, notAdded = 0,
                searchFailed = false, remaining = 10,
            ),
        )
        assertEquals(
            "partial_7_of_10",
            AiSongsPolicy.weeklyBatchStatus(
                queued = 7, waitingWifi = 0,
                waitingBudget = 0, waitingOther = 0,
                checking = 0, already = 0, notAdded = 0,
                searchFailed = false, remaining = 10,
            ),
        )
        assertEquals(
            "added_10",
            AiSongsPolicy.weeklyBatchStatus(
                queued = 10, waitingWifi = 0,
                waitingBudget = 0, waitingOther = 0,
                checking = 0, already = 0, notAdded = 0,
                searchFailed = false, remaining = 10,
            ),
        )
        assertEquals(
            "already_queued",
            AiSongsPolicy.weeklyBatchStatus(
                queued = 0, waitingWifi = 0,
                waitingBudget = 0, waitingOther = 0,
                checking = 0, already = 10, notAdded = 0,
                searchFailed = false, remaining = 10,
            ),
        )
    }

    @Test
    fun `schema accepts weekly fields and rejects wrong types`() {
        assertTrue(
            AiSongsStore.isValidSchema(
                """{"entries":[],"lastWeeklyWeekStart":20450,
                "weeklyOwedAllocation":{"SONGS":3},
                "weeklyStatus":"partial_7_of_10",
                "weeklyAttemptAtMs":123}""",
            ),
        )
        // Old state without weekly fields still loads.
        assertTrue(
            AiSongsStore.isValidSchema(
                """{"entries":[],"lastStatus":"added_5"}""",
            ),
        )
        assertFalse(
            AiSongsStore.isValidSchema(
                """{"entries":[],"weeklyStatus":7}""",
            ),
        )
        assertFalse(
            AiSongsStore.isValidSchema(
                """{"entries":[],
                "weeklyOwedAllocation":{"PODCAST":3}}""",
            ),
        )
        assertFalse(
            AiSongsStore.isValidSchema(
                """{"entries":[],"lastWeeklyWeekStart":"x"}""",
            ),
        )
    }

    // ---- Gemini summary guard, extended for weekly ----

    @Test
    fun `gemini summary and prompt carry no title or artist`() {
        val songs = listOf(
            song(
                1L, "v1", "Secret Title Words",
                "Secret Artist Name", ContentCategory.SONGS,
                playCount = 50,
            ),
            song(
                2L, "v2", "Hidden Naat Title",
                "Hidden Naat Artist", ContentCategory.NAAT,
                playCount = 50,
            ),
        )
        // Weekly-boosted profiles go through the exact
        // same aggregate summary: boost changes local
        // weights only, no new field leaves the phone.
        val profiles = AiSongsPolicy.profiles(
            songs, emptyList(), nowMs = 1_700_000_000_000L,
            weeklyBoost = mapOf(
                ("v1" to ContentCategory.SONGS) to 24.0,
                ("v2" to ContentCategory.NAAT) to 24.0,
            ),
        )
        val allocated = setOf(
            ContentCategory.SONGS, ContentCategory.NAAT,
        )
        val summary = AiSongsPolicy.summaryForGemini(
            profiles, allocatedCategories = allocated,
        )
        val prompt = AiSongsPolicy.geminiPrompt(
            profiles, allocatedCategories = allocated,
        )
        for (secret in listOf(
            "Secret", "Hidden", "v1", "v2",
        )) {
            assertFalse(summary.contains(secret))
            assertFalse(prompt.contains(secret))
        }
    }
}
