package com.offerpk.musicdownloader.search

import com.offerpk.musicdownloader.data.ContentCategory
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedSearchesTest {

    private fun result(
        id: String,
        title: String = "Song $id",
        artist: String = "Artist",
    ) = SearchResult(id, title, artist, 200L, null)

    // ---- Save / identity / category separation ----

    @Test fun saveKeepsQueryAndCategoryAndDefaultsNameToQuery() {
        val saved = SavedSearchPlanner.save(
            emptyList(), "  Nusrat   Fateh ", ContentCategory.QAWWALI,
            nowMs = 1_000L,
        )
        assertEquals(1, saved.size)
        assertEquals("Nusrat Fateh", saved[0].query)
        assertEquals("Nusrat Fateh", saved[0].name)
        assertEquals(ContentCategory.QAWWALI, saved[0].category)
        assertEquals(SavedSearchKind.SEARCH, saved[0].kind)
    }

    @Test fun sameWordsDifferentCategoryAreSeparateSavedSearches() {
        var saved = SavedSearchPlanner.save(
            emptyList(), "salam", ContentCategory.SONGS, nowMs = 1L,
        )
        saved = SavedSearchPlanner.save(
            saved, "salam", ContentCategory.NAAT, nowMs = 2L,
        )
        assertEquals(2, saved.size)
        assertEquals(
            setOf(ContentCategory.SONGS, ContentCategory.NAAT),
            saved.map { it.category }.toSet(),
        )
    }

    @Test fun savingAgainUpdatesInPlaceInsteadOfDuplicating() {
        val first = SavedSearchPlanner.save(
            emptyList(), "atif aslam", ContentCategory.SONGS,
            nowMs = 1L,
        )
        val again = SavedSearchPlanner.save(
            first, "Atif Aslam", ContentCategory.SONGS,
            name = "My Atif", nowMs = 9L,
        )
        assertEquals(1, again.size)
        assertEquals(first[0].id, again[0].id)
        assertEquals(1L, again[0].createdAtMs)
        assertEquals("My Atif", again[0].name)
    }

    @Test fun blankQuerySavesNothingAndListIsCapped() {
        assertTrue(
            SavedSearchPlanner.save(
                emptyList(), "   ", null, nowMs = 1L,
            ).isEmpty(),
        )
        var saved = emptyList<SavedSearch>()
        repeat(40) {
            saved = SavedSearchPlanner.save(
                saved, "query $it", null, nowMs = it.toLong(),
            )
        }
        assertEquals(SavedSearchPlanner.MAX_SAVED, saved.size)
        assertEquals("query 39", saved.first().query)
    }

    // ---- Favourite channels/artists ----

    @Test fun favouriteArtistIsItsOwnKindWithCategory() {
        val saved = SavedSearchPlanner.saveFavouriteArtist(
            emptyList(), "Owais Raza Qadri", ContentCategory.NAAT,
            nowMs = 5L,
        )
        assertEquals(SavedSearchKind.ARTIST, saved[0].kind)
        assertEquals("Owais Raza Qadri", saved[0].query)
        assertTrue(
            SavedSearchPlanner.isFavouriteArtist(
                saved, "owais raza qadri", ContentCategory.NAAT,
            ),
        )
        // Same artist under Songs is a different favourite:
        // categories never merge.
        assertFalse(
            SavedSearchPlanner.isFavouriteArtist(
                saved, "Owais Raza Qadri", ContentCategory.SONGS,
            ),
        )
    }

    // ---- Rename / delete (saved search only) ----

    @Test fun renameAndDeleteTouchOnlyThatSavedSearch() {
        var saved = SavedSearchPlanner.save(
            emptyList(), "one", ContentCategory.SONGS, nowMs = 1L,
        )
        saved = SavedSearchPlanner.save(
            saved, "two", ContentCategory.NAAT, nowMs = 2L,
        )
        val renamed = SavedSearchPlanner.rename(
            saved, saved[1].id, "  Pehla  ",
        )
        assertEquals("Pehla", renamed[1].name)
        assertEquals("two", renamed[0].name)
        // Blank rename changes nothing.
        assertEquals(
            renamed,
            SavedSearchPlanner.rename(renamed, renamed[0].id, "  "),
        )
        val deleted = SavedSearchPlanner.delete(renamed, renamed[0].id)
        assertEquals(listOf("one"), deleted.map { it.query })
    }

    // ---- One-tap re-run plan ----

    @Test fun rerunPlanRestoresWordsAndCategoryFilter() {
        val saved = SavedSearchPlanner.save(
            emptyList(), "rahat qawwali", ContentCategory.QAWWALI,
            nowMs = 1L,
        )[0]
        val plan = SavedSearchPlanner.rerunPlan(saved)
        assertEquals(saved.id, plan.savedId)
        assertEquals("rahat qawwali", plan.query)
        assertEquals(ContentCategory.QAWWALI, plan.filters.category)
        assertFalse(plan.filters.downloadedOnly)
    }

    // ---- Recent-results cache + timestamp ----

    @Test fun recordRunCachesCategoryFilteredResultsWithTimestamp() {
        val saved = SavedSearchPlanner.save(
            emptyList(), "salam", ContentCategory.NAAT, nowMs = 1L,
        )
        val ran = SavedSearchPlanner.recordRun(
            saved, saved[0].id, nowMs = 50_000L,
            results = listOf(
                result("a", "Naat Sharif Salam"),
                result("b", "Party Song"),
                result("a", "Naat Sharif Salam"),
            ),
        )
        assertEquals(50_000L, ran[0].lastRunAtMs)
        assertEquals(50_000L, ran[0].cachedAtMs)
        // The Songs result and the duplicate never enter the
        // Naat cache.
        assertEquals(listOf("a"), ran[0].cachedResults.map { it.videoId })
    }

    @Test fun emptyRunClearsStaleCacheInsteadOfDressingItAsRecent() {
        var saved = SavedSearchPlanner.save(
            emptyList(), "salam", ContentCategory.NAAT, nowMs = 1L,
            results = listOf(result("a", "Naat Sharif")),
        )
        assertEquals(1, saved[0].cachedResults.size)
        saved = SavedSearchPlanner.recordRun(
            saved, saved[0].id, nowMs = 99L,
            results = listOf(result("b", "Party Song")),
        )
        assertTrue(saved[0].cachedResults.isEmpty())
        assertNull(saved[0].cachedAtMs)
        assertEquals(99L, saved[0].lastRunAtMs)
    }

    @Test fun cacheIsCappedAndAgeIsPlanned() {
        val many = (1..25).map { result("id$it") }
        val saved = SavedSearchPlanner.save(
            emptyList(), "songs", ContentCategory.SONGS, nowMs = 0L,
            results = many,
        )[0]
        assertEquals(
            SavedSearchPlanner.MAX_CACHED_RESULTS,
            saved.cachedResults.size,
        )
        assertEquals(
            SavedCacheAge(SavedCacheFreshness.JUST_NOW, 0L),
            SavedSearchPlanner.cacheAge(saved, 30_000L),
        )
        assertEquals(
            SavedCacheAge(SavedCacheFreshness.MINUTES, 5L),
            SavedSearchPlanner.cacheAge(saved, 5L * 60_000L),
        )
        assertEquals(
            SavedCacheAge(SavedCacheFreshness.HOURS, 3L),
            SavedSearchPlanner.cacheAge(saved, 3L * 3_600_000L),
        )
        assertEquals(
            SavedCacheAge(SavedCacheFreshness.DAYS, 2L),
            SavedSearchPlanner.cacheAge(saved, 2L * 86_400_000L),
        )
        val noCache = saved.copy(cachedAtMs = null, cachedResults = emptyList())
        assertEquals(
            SavedCacheFreshness.NONE,
            SavedSearchPlanner.cacheAge(noCache, 0L).freshness,
        )
    }

    // ---- Offline state ----

    @Test fun offlineCacheNeverBorrowsAnotherCategory() {
        val saved = SavedSearchPlanner.save(
            emptyList(), "salam", ContentCategory.NAAT, nowMs = 1L,
            results = listOf(result("a", "Naat Sharif Salam")),
        )
        assertEquals(
            saved[0].id,
            SavedSearchPlanner.cachedFor(
                saved, "Salam", ContentCategory.NAAT,
            )?.id,
        )
        // A Songs search for the same words gets no Naat cache.
        assertNull(
            SavedSearchPlanner.cachedFor(
                saved, "salam", ContentCategory.SONGS,
            ),
        )
        assertNull(
            SavedSearchPlanner.cachedFor(saved, "other", null),
        )
    }

    @Test fun offlineResultsAreNarrowedToTheWantedCategory() {
        val saved = SavedSearchPlanner.save(
            emptyList(), "mix", null, nowMs = 1L,
            results = listOf(
                result("a", "Naat Sharif"),
                result("b", "Party Song"),
            ),
        )[0]
        assertEquals(
            listOf("b"),
            SavedSearchPlanner.offlineResults(
                saved, ContentCategory.SONGS,
            ).map { it.videoId },
        )
        assertEquals(
            listOf("a"),
            SavedSearchPlanner.offlineResults(
                saved, ContentCategory.NAAT,
            ).map { it.videoId },
        )
    }

    // ---- Storage encoding ----

    @Test fun encodeDecodeRoundTripKeepsEverything() {
        var saved = SavedSearchPlanner.save(
            emptyList(), "atif\taslam\nlive", ContentCategory.SONGS,
            name = "Atif %09 Live", nowMs = 7L,
            results = listOf(
                SearchResult(
                    "vid1", "Title\twith\nbreaks", "Atif Aslam",
                    213L, "https://img.example/x.jpg", 12345L,
                ),
            ),
        )
        saved = SavedSearchPlanner.saveFavouriteArtist(
            saved, "Nusrat Fateh Ali Khan", ContentCategory.QAWWALI,
            nowMs = 8L,
        )
        val decoded = SavedSearchPlanner.decode(
            SavedSearchPlanner.encode(saved),
        )
        assertEquals(saved, decoded)
        assertEquals(
            emptyList<SavedSearch>(), SavedSearchPlanner.decode(null),
        )
        assertEquals(
            emptyList<SavedSearch>(), SavedSearchPlanner.decode(" \n "),
        )
    }

    @Test fun corruptStoredLinesAreSkippedNotGuessed() {
        val good = SavedSearchPlanner.encode(
            SavedSearchPlanner.save(
                emptyList(), "salam", ContentCategory.NAAT, nowMs = 1L,
            ),
        )
        val unknownCategory = good.replace("NAAT", "PODCAST")
        val decoded = SavedSearchPlanner.decode(
            listOf("garbage line", unknownCategory, good)
                .joinToString("\n"),
        )
        // Unknown category drops that entry instead of broadening
        // it to all categories; the good line still loads.
        assertEquals(1, decoded.size)
        assertEquals(ContentCategory.NAAT, decoded[0].category)
    }

    // ---- English + Roman Urdu accessibility strings ----

    private fun stringsFile(relative: String): File {
        var dir: File? = File(".").absoluteFile
        repeat(10) {
            val base = dir ?: return@repeat
            for (candidate in listOf(
                File(base, relative), File(base, "app/$relative"),
            )) {
                if (candidate.isFile) return candidate
            }
            dir = base.parentFile
        }
        error("strings file not found: $relative")
    }

    private fun parse(file: File): Map<String, String> {
        val regex = Regex(
            """<string name="([^"]+)">(.*?)</string>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        return regex.findAll(file.readText())
            .associate { it.groupValues[1] to it.groupValues[2] }
    }

    @Test fun savedSearchStringsExistInEnglishAndRomanUrdu() {
        val en = parse(stringsFile("src/main/res/values/strings.xml"))
        val ur = parse(stringsFile("src/main/res/values-ur/strings.xml"))
        val keys = listOf(
            "saved_searches_title",
            "saved_searches_local_only",
            "saved_search_save",
            "saved_search_save_title",
            "saved_search_name",
            "saved_search_category",
            "saved_search_all_categories",
            "saved_search_rename",
            "saved_search_rename_title",
            "saved_search_delete",
            "saved_search_delete_title",
            "saved_search_delete_body",
            "saved_search_rerun",
            "saved_search_kind_search",
            "saved_search_kind_artist",
            "saved_search_last_results",
            "saved_search_no_cached",
            "saved_search_offline_cached",
            "saved_search_offline_none",
            "saved_search_favourite_artist",
            "saved_search_favourite_saved",
        )
        for (key in keys) {
            assertTrue("missing english: $key", en[key]?.isNotBlank() == true)
            assertTrue(
                "missing roman urdu: $key", ur[key]?.isNotBlank() == true,
            )
            val args = { value: String ->
                Regex("""%\d+\$[a-zA-Z]""").findAll(value)
                    .map { it.value }.sorted().toList()
            }
            assertEquals(
                "format args differ: $key",
                args(en.getValue(key)), args(ur.getValue(key)),
            )
        }
        // The local-only promise is spelled out in both languages:
        // no backend, no notifications are claimed.
        assertTrue(
            en.getValue("saved_searches_local_only")
                .contains("this phone only", ignoreCase = true),
        )
        assertTrue(
            ur.getValue("saved_searches_local_only")
                .contains("sirf is phone", ignoreCase = true),
        )
        // Delete copy says only the saved search goes, in both.
        assertTrue(
            en.getValue("saved_search_delete_body")
                .contains("Downloaded songs stay", ignoreCase = true),
        )
        assertTrue(
            ur.getValue("saved_search_delete_body")
                .contains("Downloaded gaane", ignoreCase = true),
        )
    }
}
