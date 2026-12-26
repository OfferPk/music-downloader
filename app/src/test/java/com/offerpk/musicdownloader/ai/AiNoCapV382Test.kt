package com.offerpk.musicdownloader.ai

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.search.SearchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiNoCapV382Test {

    @Test fun batchDueAfterUpdateAndEveryTwoHoursNoDailyCap() {
        val now = 10_000_000_000L
        // Update install: new version code = batch due now,
        // even if a batch ran minutes ago today.
        assertTrue(
            AiSongsPolicy.batchDue(now - 60_000, 184, 185, now),
        )
        assertFalse(
            AiSongsPolicy.batchDue(now - 60_000, 185, 185, now),
        )
        assertTrue(
            AiSongsPolicy.batchDue(
                now - AiSongsPolicy.BATCH_INTERVAL_MS,
                185, 185, now,
            ),
        )
        assertTrue(
            AiSongsPolicy.batchDue(now - 60_000, 185, 185, now, force = true),
        )
        assertEquals(5, AiSongsPolicy.BATCH_SIZE)
    }

    private val profile = AiCategoryProfile(
        category = ContentCategory.SONGS,
        weight = 50.0,
        artists = listOf("Artist A" to 30.0),
        genres = emptyList(),
        moods = listOf("punjabi" to 20.0),
    )

    @Test fun relaxedPassAdmitsMoodMatchButNeverOtherCategory() {
        val candidates = listOf(
            SearchResult("m1", "Punjabi Party Hit", "Newcomer", 240, null),
            SearchResult("n1", "Naat Sharif Punjabi", "Someone", 240, null),
        )
        val strict = AiSongsPolicy.rankCandidates(
            candidates, profile, emptySet(),
        )
        val relaxed = AiSongsPolicy.rankCandidates(
            candidates, profile, emptySet(), relaxed = true,
        )
        assertTrue(relaxed.any { it.videoId == "m1" })
        assertFalse(relaxed.any { it.videoId == "n1" })
        assertTrue(strict.size <= relaxed.size)
    }

    @Test fun todayCountHasNoCeiling() {
        val entries = (1..15).map {
            AiSongEntry(
                videoId = "v$it", title = "T$it", artist = "A",
                category = ContentCategory.SONGS,
                day = "2026-12-26",
            )
        }
        assertEquals(
            15,
            AiSongsPolicy.dailyCountToday(entries, "2026-12-26"),
        )
    }
}
