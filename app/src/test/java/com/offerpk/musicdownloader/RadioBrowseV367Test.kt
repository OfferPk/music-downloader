package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioBrowseQuery
import com.offerpk.musicdownloader.playback.RadioCacheEntry
import com.offerpk.musicdownloader.playback.RadioCategory
import com.offerpk.musicdownloader.playback.RadioChip
import com.offerpk.musicdownloader.playback.RadioCountries
import com.offerpk.musicdownloader.playback.RadioStation
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * v3.67 World Live Radio front door + browsing: country/category
 * plans, name+country+tag+language search, mirror fallback,
 * load-more offsets, de-duplication, favourites codec, offline
 * cache, and the no-new-permission / no-eighth-tab guards.
 * Pure logic only — the network is an injected transport.
 */
class RadioBrowseV367Test {

    private fun station(
        uuid: String = "u1",
        name: String = "Radio Pakistan",
        country: String = "Pakistan",
        tags: String = "news,talk",
        language: String = "urdu",
        url: String = "https://example.com/$uuid",
        votes: Int = 10,
    ) = RadioStation(
        uuid = uuid, name = name, country = country, tags = tags,
        language = language, streamUrl = url, favicon = null,
        bitrate = 128, codec = "MP3", votes = votes,
    )

    private fun jsonOf(vararg rows: String): String =
        rows.joinToString(",", "[", "]")

    private fun row(
        uuid: String,
        name: String,
        url: String = "https://example.com/$uuid",
        votes: Int = 10,
        country: String = "Pakistan",
        tags: String = "news",
        language: String = "urdu",
    ): String = """{"stationuuid":"$uuid","name":"$name",""" +
        """"country":"$country","tags":"$tags",""" +
        """"language":"$language","url":"$url","votes":$votes}"""

    // ---- Countries & categories ----

    @Test
    fun pakistanIsFirstCountryAndCodesAreUnique() {
        assertEquals("PK", RadioCountries.list.first().code)
        assertEquals("Pakistan", RadioCountries.list.first().name)
        val codes = RadioCountries.list.map { it.code }
        assertEquals(codes.size, codes.toSet().size)
        // The common countries Chief named are near the top.
        val top = codes.take(8)
        for (code in listOf("IN", "GB", "US", "AE")) {
            assertTrue(code, code in top)
        }
        assertEquals("Pakistan", RadioCountries.byCode("pk")?.name)
        assertNull(RadioCountries.byCode("XX"))
        assertNull(RadioCountries.byCode(null))
    }

    @Test
    fun categoryChipsCoverTheOrderedList() {
        assertEquals(
            listOf(
                RadioCategory.ALL, RadioCategory.NEWS,
                RadioCategory.SPORTS, RadioCategory.ISLAMIC,
                RadioCategory.PUNJABI, RadioCategory.URDU,
                RadioCategory.HINDI, RadioCategory.LOFI,
                RadioCategory.CLASSICAL, RadioCategory.JAZZ,
                RadioCategory.ROCK, RadioCategory.POP,
            ),
            RadioCategory.entries.toList(),
        )
    }

    @Test
    fun languageCategoriesCheckLanguageAndTag() {
        assertEquals(
            listOf(
                "language" to "urdu", "tag" to "urdu",
                "tag" to "اردو", "language" to "اردو",
            ),
            RadioBrowser.categoryFilters(RadioCategory.URDU),
        )
        // v4.24: exactly six — language/tag crossed with
        // hindi / हिन्दी / हिंदी, in that order.
        assertEquals(
            listOf(
                "language" to "hindi", "tag" to "hindi",
                "language" to "हिन्दी", "tag" to "हिन्दी",
                "language" to "हिंदी", "tag" to "हिंदी",
            ),
            RadioBrowser.categoryFilters(RadioCategory.HINDI),
        )
        assertEquals(
            listOf(
                "tag" to "islamic", "tag" to "islam",
                "tag" to "muslim", "tag" to "naat",
                "tag" to "quran", "tag" to "اسلامی",
                "tag" to "نعت", "tag" to "قرآن",
                "tag" to "اسلامي", "tag" to "قران",
                "tag" to "qawwali", "tag" to "hamd",
                "tag" to "tilawat", "tag" to "nasheed",
                "tag" to "قوالی", "tag" to "حمد",
                "tag" to "تلاوت", "tag" to "نشید",
                "tag" to "bayan", "tag" to "manqabat",
                "tag" to "بیان", "tag" to "منقبت",
                // v4.27: sufi/darood/seerat too.
                "tag" to "sufi", "tag" to "darood",
                "tag" to "durood", "tag" to "seerat",
                "tag" to "درود", "tag" to "سیرت",
                "tag" to "صوفی",
            ),
            RadioBrowser.categoryFilters(RadioCategory.ISLAMIC),
        )
        assertTrue(
            RadioBrowser.categoryFilters(RadioCategory.ALL).isEmpty(),
        )
    }

    @Test
    fun hindiNoSearchBrowseIsSixPlansOfTwenty() {
        // v4.24: six Hindi alternatives, existing plan
        // limit logic gives 20 per plan, no search text.
        val plans = RadioBrowser.requestPlans(
            RadioBrowseQuery(
                countryCode = null,
                category = RadioCategory.HINDI,
            ),
        )
        assertEquals(6, plans.size)
        assertEquals(20, RadioBrowser.planLimit(plans.size))
        assertTrue(
            plans.all { ("limit" to "20") in it.params },
        )
        assertTrue(plans.none { it.localCategoryFilter })
        val filters = plans.map { plan ->
            plan.params.first {
                it.first == "language" || it.first == "tag"
            }
        }
        assertEquals(
            RadioBrowser.categoryFilters(RadioCategory.HINDI),
            filters,
        )
    }

    // ---- Request plans ----

    @Test
    fun defaultBrowseIsPakistanAllTypes() {
        val urls = RadioBrowser.browseUrls(RadioBrowseQuery())
        assertEquals(1, urls.size)
        val url = urls.single()
        assertTrue(url.startsWith(RadioBrowser.MIRRORS.first()))
        assertTrue(url.contains("countrycode=PK"))
        assertTrue(url.contains("hidebroken=true"))
        assertTrue(url.contains("order=votes"))
        assertTrue(url.contains("reverse=true"))
        assertTrue(url.contains("limit=60"))
        assertFalse(url.contains("offset="))
        assertFalse(url.contains("tag="))
    }

    @Test
    fun countryAndCategoryCombineInOnePlanPerAlternative() {
        val plans = RadioBrowser.requestPlans(
            RadioBrowseQuery(
                countryCode = "PK",
                category = RadioCategory.ISLAMIC,
            ),
        )
        assertEquals(29, plans.size) // v4.27 sufi/darood/seerat too
        assertTrue(plans.all { ("countrycode" to "PK") in it.params })
        assertTrue(
            plans.any { ("tag" to "islamic") in it.params },
        )
        assertTrue(plans.any { ("tag" to "naat") in it.params })
        assertTrue(plans.any { ("tag" to "quran") in it.params })
        assertTrue(plans.none { it.localCategoryFilter })
    }

    @Test
    fun allCountriesBrowseHasNoCountryFilter() {
        val url = RadioBrowser.browseUrls(
            RadioBrowseQuery(
                countryCode = null,
                category = RadioCategory.JAZZ,
            ),
        ).single()
        assertFalse(url.contains("countrycode="))
        assertTrue(url.contains("tag=jazz"))
    }

    @Test
    fun searchMatchesNameCountryTagAndLanguage() {
        val plans = RadioBrowser.requestPlans(
            RadioBrowseQuery(countryCode = null, search = "urdu"),
        )
        val fields = plans.map { plan ->
            plan.params.first { it.second == "urdu" }.first
        }
        assertEquals(
            listOf("name", "country", "tag", "language"), fields,
        )
    }

    @Test
    fun searchInsideACountryKeepsTheCountryFilter() {
        val plans = RadioBrowser.requestPlans(
            RadioBrowseQuery(countryCode = "PK", search = "fm"),
        )
        // No country-field request: Pakistan is already the filter.
        assertEquals(3, plans.size)
        assertTrue(plans.all { ("countrycode" to "PK") in it.params })
        assertTrue(plans.none { plan ->
            plan.params.any { it.first == "country" }
        })
        assertTrue(plans.any { ("name" to "fm") in it.params })
        assertTrue(plans.any { ("tag" to "fm") in it.params })
        assertTrue(plans.any { ("language" to "fm") in it.params })
    }

    @Test
    fun searchWithSingleFilterCategoryRidesAlong() {
        // v4.26: NEWS is multi-filter now (Urdu tags too),
        // so it filters locally; CLASSICAL remains the
        // single-filter ride-along case.
        val plans = RadioBrowser.requestPlans(
            RadioBrowseQuery(
                countryCode = null,
                category = RadioCategory.CLASSICAL,
                search = "lahore",
            ),
        )
        val byField = plans.associateBy { plan ->
            plan.params.first { it.second == "lahore" }.first
        }
        assertTrue(
            ("tag" to "classical") in
                byField.getValue("name").params,
        )
        assertFalse(byField.getValue("name").localCategoryFilter)
        assertTrue(byField.getValue("tag").localCategoryFilter)
    }

    @Test
    fun searchWithMultiFilterCategoryFiltersLocally() {
        val plans = RadioBrowser.requestPlans(
            RadioBrowseQuery(
                countryCode = "PK",
                category = RadioCategory.URDU,
                search = "fm",
            ),
        )
        assertTrue(plans.all { it.localCategoryFilter })
        assertTrue(plans.all { ("countrycode" to "PK") in it.params })
    }

    @Test
    fun loadMoreOffsetIsInTheUrlAndAdvances() {
        val query = RadioBrowseQuery(offset = 60)
        val url = RadioBrowser.browseUrls(query).single()
        assertTrue(url.contains("offset=60"))
        val page = RadioBrowser.fetchPage(query) { "[]" }
        assertEquals(120, page.nextOffset)
        assertFalse(page.hasMore)
        // A negative offset can never reach the directory.
        val clamped = RadioBrowser.browseUrls(
            RadioBrowseQuery(offset = -5),
        ).single()
        assertFalse(clamped.contains("offset="))
    }

    @Test
    fun searchTextIsEncodedNeverRaw() {
        val urls = RadioBrowser.browseUrls(
            RadioBrowseQuery(countryCode = null, search = "a&b ریڈیو"),
        )
        assertTrue(urls.none { it.contains("ریڈیو") })
        assertTrue(urls.all { it.contains("%26") })
    }

    // ---- Fetch: mirrors, merging, hasMore ----

    @Test
    fun mirrorsAreHttpsWithOriginalFirst() {
        assertEquals(
            "https://de1.api.radio-browser.info/json/stations/search",
            RadioBrowser.MIRRORS.first(),
        )
        assertTrue(RadioBrowser.MIRRORS.size >= 2)
        assertTrue(
            RadioBrowser.MIRRORS.all { it.startsWith("https://") },
        )
        assertEquals(
            RadioBrowser.MIRRORS.size,
            RadioBrowser.MIRRORS.toSet().size,
        )
    }

    @Test
    fun deadFirstMirrorFallsBackToTheNext() {
        val tried = mutableListOf<String>()
        val page = RadioBrowser.fetchPage(RadioBrowseQuery()) { url ->
            tried += url
            if (url.contains("de1.")) throw IOException("down")
            jsonOf(row("a", "Alive FM"))
        }
        assertEquals(listOf("Alive FM"), page.stations.map { it.name })
        assertEquals(2, tried.size)
        assertTrue(tried[1].contains("nl1."))
    }

    @Test
    fun garbageFromAMirrorCountsAsFailureNotEmpty() {
        val page = RadioBrowser.fetchPage(RadioBrowseQuery()) { url ->
            if (url.contains("de1.")) "not json"
            else jsonOf(row("a", "Good FM"))
        }
        assertEquals(listOf("Good FM"), page.stations.map { it.name })
    }

    @Test
    fun emptyAnswerIsSuccessAndStopsMirrorHopping() {
        var calls = 0
        val page = RadioBrowser.fetchPage(RadioBrowseQuery()) {
            calls++
            "[]"
        }
        assertTrue(page.stations.isEmpty())
        assertEquals(1, calls)
    }

    @Test
    fun everyMirrorDownThrowsInsteadOfFakeEmpty() {
        try {
            RadioBrowser.fetchPage(RadioBrowseQuery()) {
                throw IOException("offline")
            }
            fail("expected IOException")
        } catch (expected: IOException) {
            // The UI shows the failed message / cached list.
        }
    }

    @Test
    fun partialSearchFailureStillReturnsFoundStations() {
        // Name request succeeds; tag/language requests die on
        // every mirror. Found stations must not be thrown away.
        val page = RadioBrowser.fetchPage(
            RadioBrowseQuery(countryCode = "PK", search = "fm"),
        ) { url ->
            if (url.contains("name=fm")) {
                jsonOf(row("a", "FM One"))
            } else {
                throw IOException("down")
            }
        }
        assertEquals(listOf("FM One"), page.stations.map { it.name })
    }

    @Test
    fun searchResultsMergeDedupeAndSortByVotes() {
        val page = RadioBrowser.fetchPage(
            RadioBrowseQuery(countryCode = null, search = "x"),
        ) { url ->
            when {
                url.contains("name=x") -> jsonOf(
                    row("a", "Alpha", votes = 5),
                    row("b", "Beta", votes = 50),
                )
                url.contains("country=x") -> jsonOf(
                    row("b", "Beta Again", votes = 50),
                    row("c", "Gamma", votes = 20),
                )
                else -> "[]"
            }
        }
        assertEquals(
            listOf("Beta", "Gamma", "Alpha"),
            page.stations.map { it.name },
        )
    }

    @Test
    fun onlyHttpsStationsSurviveBrowsing() {
        val page = RadioBrowser.fetchPage(RadioBrowseQuery()) {
            jsonOf(
                row("a", "Secure", url = "https://example.com/a"),
                row("b", "Cleartext", url = "http://example.com/b"),
            )
        }
        assertEquals(listOf("Secure"), page.stations.map { it.name })
    }

    @Test
    fun fullRawPageMeansLoadMoreEvenAfterHttpsFiltering() {
        // 60 raw rows, half cleartext: 30 shown, but the
        // directory has more pages, so load-more stays offered.
        val rows = (1..60).map { i ->
            val scheme = if (i % 2 == 0) "https" else "http"
            row("u$i", "Station $i", url = "$scheme://example.com/$i")
        }
        val page = RadioBrowser.fetchPage(RadioBrowseQuery()) {
            jsonOf(*rows.toTypedArray())
        }
        assertEquals(30, page.stations.size)
        assertTrue(page.hasMore)
        assertEquals(60, page.nextOffset)
    }

    @Test
    fun loadMoreMergeNeverDuplicatesAStation() {
        val first = listOf(station("a"), station("b"))
        val second = listOf(
            station("b", name = "B Again"),
            // Same stream URL under a new uuid is still a dupe.
            station("z", url = "https://example.com/a"),
            station("c"),
        )
        val merged = RadioBrowser.mergeStations(first, second)
        assertEquals(listOf("a", "b", "c"), merged.map { it.uuid })
    }

    // ---- Local matching ----

    @Test
    fun matchesCategoryReadsTagsAndLanguage() {
        assertTrue(
            RadioBrowser.matchesCategory(
                station(tags = "news,talk"), RadioCategory.NEWS,
            ),
        )
        assertFalse(
            RadioBrowser.matchesCategory(
                station(tags = "music", language = "english"),
                RadioCategory.NEWS,
            ),
        )
        assertTrue(
            RadioBrowser.matchesCategory(
                station(tags = "naat"), RadioCategory.ISLAMIC,
            ),
        )
        assertTrue(
            RadioBrowser.matchesCategory(
                station(tags = "", language = "urdu,english"),
                RadioCategory.URDU,
            ),
        )
        assertTrue(
            RadioBrowser.matchesCategory(
                station(tags = "lo-fi,chill"), RadioCategory.LOFI,
            ),
        )
        // "pop" inside another word is not the Pop category.
        assertFalse(
            RadioBrowser.matchesCategory(
                station(tags = "popular"), RadioCategory.POP,
            ),
        )
        assertTrue(
            RadioBrowser.matchesCategory(
                station(), RadioCategory.ALL,
            ),
        )
    }

    @Test
    fun matchesSearchCoversNameCountryTagLanguage() {
        val st = station()
        assertTrue(RadioBrowser.matchesSearch(st, "pakistan"))
        assertTrue(RadioBrowser.matchesSearch(st, "NEWS"))
        assertTrue(RadioBrowser.matchesSearch(st, "urdu"))
        assertTrue(RadioBrowser.matchesSearch(st, "radio"))
        assertFalse(RadioBrowser.matchesSearch(st, "jazz"))
        assertTrue(RadioBrowser.matchesSearch(st, "  "))
    }

    // ---- Favourites ----

    @Test
    fun favouritesRoundTripInTheV358Format() {
        val favourites = listOf(station("a"), station("b", name = "B FM"))
        val encoded = RadioBrowser.encodeStations(favourites)
        // Same field names the v3.58 encoder wrote, so saved
        // favourites and old backups read unchanged.
        assertTrue(encoded.contains("\"uuid\":\"a\""))
        assertTrue(encoded.contains("\"url\":\"https://example.com/a\""))
        assertEquals(favourites, RadioBrowser.decodeStations(encoded))
    }

    @Test
    fun oldFavouriteFormatStillDecodes() {
        val old = """[{"uuid":"x","name":"Old FM","country":"Pakistan",""" +
            """"tags":"news","language":"urdu",""" +
            """"url":"https://example.com/x","favicon":"",""" +
            """"bitrate":64,"codec":"MP3","votes":7}]"""
        val decoded = RadioBrowser.decodeStations(old)
        assertEquals(1, decoded.size)
        assertEquals("Old FM", decoded.single().name)
        assertNull(decoded.single().favicon)
    }

    @Test
    fun decodeDropsCleartextBlankAndDuplicates() {
        val raw = """[
          {"uuid":"a","name":"Good","url":"https://example.com/a"},
          {"uuid":"b","name":"Clear","url":"http://example.com/b"},
          {"uuid":"c","name":" ","url":"https://example.com/c"},
          {"uuid":"a","name":"Dupe","url":"https://example.com/d"}
        ]"""
        assertEquals(
            listOf("Good"),
            RadioBrowser.decodeStations(raw).map { it.name },
        )
        assertTrue(RadioBrowser.decodeStations("junk").isEmpty())
        assertTrue(RadioBrowser.decodeStations("").isEmpty())
    }

    @Test
    fun toggleFavouriteWorksForUuidLessStations() {
        val one = station(uuid = "", url = "https://example.com/one")
        val two = station(uuid = "", url = "https://example.com/two")
        var favourites = RadioBrowser.toggleFavourite(emptyList(), one)
        favourites = RadioBrowser.toggleFavourite(favourites, two)
        assertEquals(2, favourites.size)
        assertTrue(RadioBrowser.isFavourite(favourites, one))
        // Removing one uuid-less favourite leaves the other —
        // the old uuid-only toggle removed both at once.
        favourites = RadioBrowser.toggleFavourite(favourites, one)
        assertEquals(listOf(two), favourites)
    }

    // ---- Offline cache ----

    @Test
    fun cacheRoundTripsAndFindsTheExactBrowse() {
        val query = RadioBrowseQuery(
            countryCode = "PK",
            category = RadioCategory.NEWS,
            search = "FM",
        )
        val entry = RadioCacheEntry(
            key = query.cacheKey,
            savedAtMs = 1000L,
            stations = listOf(station("a")),
        )
        val decoded = RadioBrowser.decodeCache(
            RadioBrowser.encodeCache(listOf(entry)),
        )
        assertEquals(listOf(entry), decoded)
        assertEquals(
            listOf("a"),
            RadioBrowser.cachedStations(decoded, query)
                .map { it.uuid },
        )
        // A different browse never borrows this list.
        assertTrue(
            RadioBrowser.cachedStations(
                decoded,
                query.copy(category = RadioCategory.JAZZ),
            ).isEmpty(),
        )
        // Search case/space do not split the cache.
        assertEquals(
            query.cacheKey,
            query.copy(search = " fm ").cacheKey,
        )
    }

    @Test
    fun cacheUpsertReplacesPrunesAndCaps() {
        var entries: List<RadioCacheEntry> = emptyList()
        for (i in 1..10) {
            entries = RadioBrowser.upsertCache(
                entries,
                RadioCacheEntry(
                    key = "k$i",
                    savedAtMs = i.toLong(),
                    stations = listOf(station("s$i")),
                ),
            )
        }
        assertEquals(8, entries.size)
        assertEquals("k10", entries.first().key)
        // Re-saving a browse replaces it, never duplicates it.
        entries = RadioBrowser.upsertCache(
            entries,
            RadioCacheEntry(
                key = "k10",
                savedAtMs = 99L,
                stations = listOf(station("new")),
            ),
        )
        assertEquals(8, entries.size)
        assertEquals(
            listOf("new"),
            entries.first { it.key == "k10" }.stations.map { it.uuid },
        )
        // An empty list is never cached over a good one.
        val kept = RadioBrowser.upsertCache(
            entries,
            RadioCacheEntry("k10", 100L, emptyList()),
        )
        assertEquals(entries, kept)
        assertTrue(RadioBrowser.decodeCache("junk").isEmpty())
        assertTrue(RadioBrowser.decodeCache("").isEmpty())
    }

    // ---- Station-off helper ----

    @Test
    fun nextStationWrapsAndHandlesEdges() {
        val list = listOf(station("a"), station("b"), station("c"))
        assertEquals("b", RadioBrowser.nextStation(list, list[0])?.uuid)
        assertEquals("a", RadioBrowser.nextStation(list, list[2])?.uuid)
        assertEquals("a", RadioBrowser.nextStation(list, null)?.uuid)
        assertNull(RadioBrowser.nextStation(emptyList(), list[0]))
        assertNull(
            RadioBrowser.nextStation(listOf(list[0]), list[0]),
        )
        // Current not in the list (e.g. a favourite): first other.
        assertEquals(
            "a",
            RadioBrowser.nextStation(list, station("zz"))?.uuid,
        )
    }

    // ---- Legacy chips still map to the same browsing ----

    @Test
    fun legacyChipsMapToBrowsingStates() {
        assertEquals(
            RadioBrowseQuery(countryCode = "PK", search = "fm"),
            RadioBrowser.browseQueryFor(RadioChip.PAKISTAN, "fm"),
        )
        assertEquals(
            RadioCategory.ISLAMIC,
            RadioBrowser.browseQueryFor(RadioChip.ISLAMIC, "").category,
        )
        assertEquals(
            RadioCategory.LOFI,
            RadioBrowser.browseQueryFor(RadioChip.LOFI, "").category,
        )
        assertNull(
            RadioBrowser.browseQueryFor(RadioChip.GLOBAL, "")
                .countryCode,
        )
    }

    // ---- Guards: permissions, tabs, front doors ----

    private fun sourceFile(relative: String): File {
        var dir: File? = File(".").absoluteFile
        repeat(10) {
            val base = dir ?: return@repeat
            for (candidate in listOf(
                File(base, relative),
                File(base, "app/$relative"),
            )) {
                if (candidate.isFile) return candidate
            }
            dir = base.parentFile
        }
        error("source not found: $relative")
    }

    @Test
    fun radioAddsNoPermissionAndCleartextStaysOff() {
        val manifest = sourceFile(
            "src/main/AndroidManifest.xml",
        ).readText()
        assertTrue(manifest.contains("android.permission.INTERNET"))
        assertTrue(manifest.contains("usesCleartextTraffic=\"false\""))
        // The exact permission set radio shipped with: browsing
        // must not smuggle a new one in.
        val permissions = Regex(
            "uses-permission\\s+android:name=\"([^\"]+)\"",
        ).findAll(manifest).map { it.groupValues[1] }.toSet()
        assertEquals(
            setOf(
                "android.permission.INTERNET",
                "android.permission.ACCESS_NETWORK_STATE",
                "android.permission.FOREGROUND_SERVICE",
                "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK",
                "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
                "android.permission.WAKE_LOCK",
                "android.permission.POST_NOTIFICATIONS",
                "android.permission.REQUEST_INSTALL_PACKAGES",
                // v3.99 scanner audit: silent-update
                // permission removed; user always confirms.
                "android.permission.BLUETOOTH_CONNECT",
                "android.permission.BLUETOOTH",
                "android.permission.RECORD_AUDIO",
            ),
            permissions,
        )
    }

    @Test
    fun stillSevenTabsAndBothFrontDoorsWired() {
        val bottomBar = sourceFile(
            "src/main/java/com/offerpk/musicdownloader/ui/" +
                "MainBottomBar.kt",
        ).readText()
        assertTrue(
            bottomBar.contains(
                "enum class Tab { DOWNLOAD, FACEBOOK, TIKTOK, " +
                    "PODCAST, SEARCH, LIBRARY, DISCOVER }",
            ),
        )
        val download = sourceFile(
            "src/main/java/com/offerpk/musicdownloader/ui/" +
                "DownloadScreen.kt",
        ).readText()
        val library = sourceFile(
            "src/main/java/com/offerpk/musicdownloader/ui/" +
                "LibraryScreen.kt",
        ).readText()
        val main = sourceFile(
            "src/main/java/com/offerpk/musicdownloader/" +
                "MainActivity.kt",
        ).readText()
        assertTrue(download.contains("WorldRadioEntryCard"))
        assertTrue(library.contains("WorldRadioEntryCard"))
        // Both cards open radio directly; the Tools entry remains.
        assertEquals(
            2,
            Regex("onOpenWorldRadio = \\{").findAll(main).count(),
        )
        assertTrue(main.contains("ToolsDestination.LIVE_RADIO"))
        assertTrue(main.contains("toolsNewReturnToHub"))
    }

    @Test
    fun favouritesStayInBackupAndCacheStaysOut() {
        val export = sourceFile(
            "src/main/java/com/offerpk/musicdownloader/data/" +
                "BackupExport.kt",
        ).readText()
        assertTrue(export.contains("radioFavourites"))
        // The station cache is not user data and is not backed up.
        assertFalse(export.contains("radioCache"))
    }
}
