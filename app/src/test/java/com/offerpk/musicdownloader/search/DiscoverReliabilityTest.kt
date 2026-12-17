package com.offerpk.musicdownloader.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoverReliabilityTest {

    private fun result(id: String, title: String = "Song $id", views: Long? = 2_000_000L) =
        SearchResult(
            videoId = id,
            title = title,
            artist = "Artist",
            durationSec = 200L,
            thumbnailUrl = null,
            viewCount = views,
        )

    private fun section(title: String, vararg ids: String) = DiscoverSection(
        title = title,
        loading = false,
        items = ids.map { result(it) },
    )

    // ---- Cache freshness ----

    @Test fun freshnessBuckets() {
        val now = 10_000_000_000L
        assertEquals(DiscoverFreshness.UNKNOWN, discoverFreshness(null, now))
        assertEquals(DiscoverFreshness.JUST_UPDATED, discoverFreshness(now, now))
        assertEquals(
            DiscoverFreshness.JUST_UPDATED,
            discoverFreshness(now - 59_000L, now),
        )
        assertEquals(
            DiscoverFreshness.MINUTES_OLD,
            discoverFreshness(now - 60_000L, now),
        )
        assertEquals(
            DiscoverFreshness.MINUTES_OLD,
            discoverFreshness(now - 59L * 60_000L, now),
        )
        assertEquals(
            DiscoverFreshness.HOURS_OLD,
            discoverFreshness(now - 60L * 60_000L, now),
        )
        assertEquals(
            DiscoverFreshness.HOURS_OLD,
            discoverFreshness(now - 3L * 3_600_000L, now),
        )
    }

    @Test fun freshnessFutureTimestampNeverNegative() {
        val now = 10_000_000_000L
        // Clock moved backwards: counts as just updated, ages floor at 1.
        assertEquals(
            DiscoverFreshness.JUST_UPDATED,
            discoverFreshness(now + 120_000L, now),
        )
        assertEquals(1L, discoverAgeMinutes(now + 120_000L, now))
        assertEquals(1L, discoverAgeHours(now + 120_000L, now))
    }

    @Test fun freshnessAgeValues() {
        val now = 10_000_000_000L
        assertEquals(5L, discoverAgeMinutes(now - 5L * 60_000L - 30_000L, now))
        assertEquals(2L, discoverAgeHours(now - 2L * 3_600_000L - 60_000L, now))
    }

    // ---- Retry / backoff ----

    @Test fun backoffSequenceAndCap() {
        assertEquals(0L, discoverBackoffMs(0))
        assertEquals(1_000L, discoverBackoffMs(1))
        assertEquals(2_000L, discoverBackoffMs(2))
        assertEquals(4_000L, discoverBackoffMs(3))
        assertEquals(8_000L, discoverBackoffMs(4))
        assertEquals(8_000L, discoverBackoffMs(10))
        assertEquals(3, DISCOVER_MAX_ATTEMPTS)
    }

    @Test fun retryableNetworkErrorsOnly() {
        assertTrue(isRetryableDiscoverError("Unable to resolve host www.youtube.com"))
        assertTrue(isRetryableDiscoverError("Connection reset by peer"))
        assertTrue(isRetryableDiscoverError("Read timed out"))
        assertTrue(isRetryableDiscoverError("HTTP Error 503: Service Unavailable"))
        assertTrue(isRetryableDiscoverError("HTTP Error 429: Too Many Requests"))
        assertFalse(isRetryableDiscoverError("Sign in to confirm you are not a bot"))
        assertFalse(isRetryableDiscoverError("Video unavailable"))
        assertFalse(isRetryableDiscoverError(""))
        assertFalse(isRetryableDiscoverError(null))
    }

    // ---- No duplicate suggestions ----

    @Test fun dedupeAcrossSectionsKeepsFirstOffer() {
        val sections = listOf(
            section("More from A", "v1", "v2"),
            section("Because you liked X", "v2", "v3"),
            section("New & trending", "v3", "v1", "v4"),
        )
        val deduped = dedupeDiscoverSections(sections)
        assertEquals(listOf("v1", "v2"), deduped[0].items.map { it.videoId })
        assertEquals(listOf("v3"), deduped[1].items.map { it.videoId })
        assertEquals(listOf("v4"), deduped[2].items.map { it.videoId })
    }

    @Test fun dedupeWithinSectionAndPreservesFields() {
        val original = DiscoverSection(
            title = "New & trending",
            loading = false,
            items = listOf(result("v1"), result("v1"), result("v2")),
            isTrending = true,
            fetchedAtMs = 123L,
            fromCache = true,
        )
        val deduped = dedupeDiscoverSections(listOf(original)).single()
        assertEquals(listOf("v1", "v2"), deduped.items.map { it.videoId })
        assertTrue(deduped.isTrending)
        assertEquals(123L, deduped.fetchedAtMs)
        assertTrue(deduped.fromCache)
    }

    @Test fun dedupeNoDuplicatesUnchanged() {
        val sections = listOf(section("A", "v1"), section("B", "v2"))
        assertEquals(sections, dedupeDiscoverSections(sections))
    }

    // ---- Hindi/Urdu filter preserved ----

    @Test fun hindiUrduFilterOnExcludesEnglishTrending() {
        val items = listOf(
            result("h1", title = "Tum Hi Ho Hindi Song"),
            result("e1", title = "Shape of You Official Video"),
            result("u1", title = "Coke Studio Pakistan Season"),
        )
        val filtered = filterTrendingResults(items, hindiUrduOnly = true)
        assertEquals(listOf("h1", "u1"), filtered.map { it.videoId })
    }

    @Test fun hindiUrduFilterOffIncludesAllTrending() {
        val items = listOf(
            result("h1", title = "Tum Hi Ho Hindi Song"),
            result("e1", title = "Shape of You Official Video"),
        )
        val filtered = filterTrendingResults(items, hindiUrduOnly = false)
        assertEquals(listOf("h1", "e1"), filtered.map { it.videoId })
    }
}
