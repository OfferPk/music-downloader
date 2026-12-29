package com.offerpk.musicdownloader.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** v2.90: views/likes/upload age under search results. */
class SearchResultStatsTest {

    private fun result(id: String, views: Long?) = SearchResult(
        videoId = id, title = "Song $id", artist = "Artist",
        durationSec = 200L, thumbnailUrl = null, viewCount = views,
    )

    @Test fun mostViewedFirstUnknownViewsLast() {
        val sorted = SearchResultStats.sortedByViews(
            listOf(
                result("a", 100L),
                result("b", null),
                result("c", 5_000_000L),
                result("d", 0L),
                result("e", null),
                result("f", 100L),
            ),
        )
        // Top views first; a real 0 still beats unknown; equal
        // counts and unknowns keep YouTube's search order.
        assertEquals(
            listOf("c", "a", "f", "d", "b", "e"),
            sorted.map { it.videoId },
        )
    }

    @Test fun mergeFillsLikesDateInPlaceOrderFrozen() {
        // v4.44: stats merge in place — the first-paint
        // order never moves under the user's thumb, even
        // when a fresher count would outrank the row above.
        val merged = SearchResultStats.merge(
            listOf(result("a", 100L), result("b", null)),
            mapOf(
                "b" to SearchResultStats.VideoStats(
                    viewCount = 900L, likeCount = 42L,
                    uploadDateMs = 1_700_000_000_000L,
                ),
                "a" to SearchResultStats.VideoStats(likeCount = 7L),
            ),
        )
        assertEquals(listOf("a", "b"), merged.map { it.videoId })
        assertEquals(900L, merged[1].viewCount)
        assertEquals(42L, merged[1].likeCount)
        assertEquals(1_700_000_000_000L, merged[1].uploadDateMs)
        // A null fetched value never erases a known number.
        assertEquals(100L, merged[0].viewCount)
        assertEquals(7L, merged[0].likeCount)
        assertNull(merged[0].uploadDateMs)
    }

    @Test fun frozenOrderAppliesToFreshObjectsOnly() {
        val fresh = listOf(
            result("b", 900L), result("a", 100L),
        )
        val frozen = SearchResultStats.applyFrozenOrder(
            listOf("a", "b"), fresh,
        )
        assertEquals(listOf("a", "b"), frozen!!.map { it.videoId })
        assertEquals(900L, frozen[1].viewCount)
        // Different membership is a different list: null,
        // so the caller sorts it as new.
        assertNull(
            SearchResultStats.applyFrozenOrder(
                listOf("a", "c"), fresh,
            ),
        )
        assertNull(
            SearchResultStats.applyFrozenOrder(
                listOf("a"), fresh,
            ),
        )
    }

    @Test fun parseStatsLineRealAndMissingValues() {
        val parsed = SearchResultStats.parseStatsLine(
            "abc123\t1234567\t45678\t20250619\t1750000000",
        )
        assertEquals("abc123", parsed!!.first)
        assertEquals(1_234_567L, parsed.second.viewCount)
        assertEquals(45_678L, parsed.second.likeCount)
        assertEquals(1_750_000_000_000L, parsed.second.uploadDateMs)

        val missing = SearchResultStats.parseStatsLine(
            "xyz\tNA\tNA\tNA\tNA",
        )
        assertNull(missing!!.second.viewCount)
        assertNull(missing.second.likeCount)
        assertNull(missing.second.uploadDateMs)

        assertNull(SearchResultStats.parseStatsLine("not a stats line"))
        assertNull(SearchResultStats.parseStatsLine(""))
    }

    @Test fun uploadDateFromDayOnlyAndBadValues() {
        val ms = SearchResultStats.uploadDateMs("20250619", "NA")
        assertEquals(
            LocalDate.of(2025, 6, 19)
                .atStartOfDay(java.time.ZoneOffset.UTC)
                .toInstant().toEpochMilli(),
            ms,
        )
        assertNull(SearchResultStats.uploadDateMs("20251340", ""))
        assertNull(SearchResultStats.uploadDateMs("", ""))
        assertNull(SearchResultStats.uploadDateMs("NA", "-5"))
    }

    @Test fun ageInDaysMonthsYears() {
        val zone = ZoneId.systemDefault()
        fun ms(date: LocalDate) =
            date.atStartOfDay(zone).toInstant().toEpochMilli()
        val today = LocalDate.of(2026, 12, 19)
        val now = ms(today)
        assertEquals(
            SearchResultStats.Age(SearchResultStats.AgeUnit.TODAY, 0),
            SearchResultStats.age(ms(today), now),
        )
        assertEquals(
            SearchResultStats.Age(SearchResultStats.AgeUnit.DAYS, 5),
            SearchResultStats.age(ms(today.minusDays(5)), now),
        )
        assertEquals(
            SearchResultStats.Age(SearchResultStats.AgeUnit.MONTHS, 1),
            SearchResultStats.age(ms(today.minusMonths(1)), now),
        )
        assertEquals(
            SearchResultStats.Age(SearchResultStats.AgeUnit.MONTHS, 6),
            SearchResultStats.age(ms(today.minusMonths(6)), now),
        )
        assertEquals(
            SearchResultStats.Age(SearchResultStats.AgeUnit.YEARS, 2),
            SearchResultStats.age(ms(today.minusYears(2)), now),
        )
        // Future-dated (clock skew) reads as today, never negative.
        assertEquals(
            SearchResultStats.Age(SearchResultStats.AgeUnit.TODAY, 0),
            SearchResultStats.age(ms(today.plusDays(3)), now),
        )
    }

    @Test fun dedupeKeepsTopViewsCopyOfSameSong() {
        val deduped = SearchResultsPolicy.dedupe(
            listOf(
                result("a", 100L).copy(
                    title = "Tum Hi Ho", artist = "Arijit",
                    durationSec = 262L,
                ),
                result("b", 9_000L).copy(
                    title = "tum hi ho", artist = "ARIJIT",
                    durationSec = 262L,
                ),
            ),
        )
        assertEquals(listOf("b"), deduped.map { it.videoId })
    }
}
