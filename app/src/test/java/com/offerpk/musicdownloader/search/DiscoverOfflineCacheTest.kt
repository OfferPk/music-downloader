package com.offerpk.musicdownloader.search

import com.offerpk.musicdownloader.data.ContentCategory
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Pure tests for the Discover offline cache packs (v2.78): category
 * separation, freshness/stale, size, the Wi-Fi-only refresh gate,
 * and the honesty rule that saved suggestions are never presented
 * as live results. No Android, no network — the store tests use a
 * temporary folder only.
 */
class DiscoverOfflineCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val now = 10_000_000_000L

    private fun result(
        id: String,
        title: String = "Song $id",
        artist: String = "Artist",
        views: Long? = 2_000_000L,
    ) = SearchResult(
        videoId = id,
        title = title,
        artist = artist,
        durationSec = 200L,
        thumbnailUrl = "https://example.invalid/$id.jpg",
        viewCount = views,
    )

    // ---- Refresh gate: manual refresh, Wi-Fi only option ----

    @Test fun gateOfflineNeverRuns() {
        assertEquals(
            DiscoverRefreshGate.BLOCKED_OFFLINE,
            discoverRefreshGate(
                wifiOnly = false,
                network = DiscoverNetworkState.OFFLINE,
            ),
        )
        assertEquals(
            DiscoverRefreshGate.BLOCKED_OFFLINE,
            discoverRefreshGate(
                wifiOnly = true,
                network = DiscoverNetworkState.OFFLINE,
            ),
        )
    }

    @Test fun gateWifiOnlyBlocksMobileAllowsWifi() {
        assertEquals(
            DiscoverRefreshGate.BLOCKED_WIFI_ONLY,
            discoverRefreshGate(
                wifiOnly = true,
                network = DiscoverNetworkState.MOBILE_OR_OTHER,
            ),
        )
        assertEquals(
            DiscoverRefreshGate.ALLOWED,
            discoverRefreshGate(
                wifiOnly = true,
                network = DiscoverNetworkState.WIFI,
            ),
        )
    }

    @Test fun gateOptionOffAllowsMobileAndWifi() {
        assertEquals(
            DiscoverRefreshGate.ALLOWED,
            discoverRefreshGate(
                wifiOnly = false,
                network = DiscoverNetworkState.MOBILE_OR_OTHER,
            ),
        )
        assertEquals(
            DiscoverRefreshGate.ALLOWED,
            discoverRefreshGate(
                wifiOnly = false,
                network = DiscoverNetworkState.WIFI,
            ),
        )
    }

    // ---- Packs by category: Songs / Naat / Qawwali never mix ----

    @Test fun packsGroupByCategoryAndStayApart() {
        val packs = buildDiscoverCachePacks(
            items = listOf(
                result("s1", title = "Tum Hi Ho Hindi Song"),
                result("n1", title = "Naat Sharif Ya Nabi"),
                result("q1", title = "Qawwali Nusrat Fateh Ali"),
                result("s2", title = "Another Love Song"),
            ),
            savedAtMs = now,
        )
        assertEquals(
            listOf(
                ContentCategory.SONGS,
                ContentCategory.NAAT,
                ContentCategory.QAWWALI,
            ),
            packs.map { it.category },
        )
        val byCategory = packs.associateBy { it.category }
        assertEquals(
            listOf("s1", "s2"),
            byCategory.getValue(ContentCategory.SONGS)
                .items.map { it.videoId },
        )
        assertEquals(
            listOf("n1"),
            byCategory.getValue(ContentCategory.NAAT)
                .items.map { it.videoId },
        )
        assertEquals(
            listOf("q1"),
            byCategory.getValue(ContentCategory.QAWWALI)
                .items.map { it.videoId },
        )
        assertTrue(packs.all { it.savedAtMs == now })
    }

    @Test fun packsDropBlanksDuplicatesAndCap() {
        val many = (1..40).map { result("v$it") } +
            listOf(
                result("v1", title = "Duplicate Song"),
                result("", title = "Blank id Song"),
                result("blank-title", title = "  "),
            )
        val packs = buildDiscoverCachePacks(many, savedAtMs = now)
        val songs = packs.single()
        assertEquals(
            DISCOVER_CACHE_MAX_ITEMS_PER_PACK,
            songs.items.size,
        )
        assertEquals(
            songs.items.map { it.videoId }.distinct(),
            songs.items.map { it.videoId },
        )
    }

    @Test fun packsEmptyInputMakesNoFakePack() {
        assertTrue(buildDiscoverCachePacks(emptyList(), now).isEmpty())
        // A category with no real items produces no pack at all.
        val packs = buildDiscoverCachePacks(
            listOf(result("n1", title = "Hamd Naat")),
            savedAtMs = now,
        )
        assertEquals(listOf(ContentCategory.NAAT), packs.map { it.category })
    }

    // ---- Merge: unfilled category keeps its old pack + timestamp ----

    @Test fun mergeKeepsOldPackForUnfilledCategory() {
        val oldSongs = DiscoverCachePack(
            ContentCategory.SONGS, now - 5_000L, listOf(result("old")),
        )
        val oldNaat = DiscoverCachePack(
            ContentCategory.NAAT, now - 9_000L, listOf(result("naat")),
        )
        val freshSongs = DiscoverCachePack(
            ContentCategory.SONGS, now, listOf(result("new")),
        )
        val merged = mergeDiscoverCachePacks(
            existing = listOf(oldSongs, oldNaat),
            fresh = listOf(freshSongs),
        )
        val byCategory = merged.associateBy { it.category }
        assertEquals(now, byCategory.getValue(ContentCategory.SONGS).savedAtMs)
        assertEquals(
            listOf("new"),
            byCategory.getValue(ContentCategory.SONGS)
                .items.map { it.videoId },
        )
        // Naat was not refilled: old items AND old timestamp stay,
        // so it ages into the stale label honestly.
        assertEquals(
            now - 9_000L,
            byCategory.getValue(ContentCategory.NAAT).savedAtMs,
        )
        assertEquals(
            listOf("naat"),
            byCategory.getValue(ContentCategory.NAAT)
                .items.map { it.videoId },
        )
    }

    @Test fun mergeEmptyFreshPackNeverWipesSaved() {
        val old = DiscoverCachePack(
            ContentCategory.SONGS, now - 1_000L, listOf(result("keep")),
        )
        val merged = mergeDiscoverCachePacks(
            existing = listOf(old),
            fresh = listOf(
                DiscoverCachePack(ContentCategory.SONGS, now, emptyList()),
            ),
        )
        assertEquals(listOf(old), merged)
    }

    // ---- Freshness / stale ----

    @Test fun staleOnlyAfterADay() {
        assertFalse(isDiscoverCacheStale(now, now))
        assertFalse(
            isDiscoverCacheStale(now - DISCOVER_CACHE_STALE_MS + 1, now),
        )
        assertTrue(isDiscoverCacheStale(now - DISCOVER_CACHE_STALE_MS, now))
        assertTrue(isDiscoverCacheStale(now - 3 * 86_400_000L, now))
        // Clock moved backwards: never stale, age floors at 1 day.
        assertFalse(isDiscoverCacheStale(now + 86_400_000L, now))
        assertEquals(1L, discoverAgeDays(now + 86_400_000L, now))
        assertEquals(3L, discoverAgeDays(now - 3 * 86_400_000L - 1, now))
    }

    @Test fun packInfosCoverAllCategoriesWithSizeAndStale() {
        val packs = listOf(
            DiscoverCachePack(
                ContentCategory.SONGS,
                now - 2 * 86_400_000L,
                listOf(result("s1"), result("s2")),
            ),
            DiscoverCachePack(
                ContentCategory.NAAT,
                now - 60_000L,
                listOf(result("n1")),
            ),
        )
        val infos = discoverCachePackInfos(
            packs = packs,
            sizeBytesByCategory = mapOf(
                ContentCategory.SONGS to 2_048L,
                ContentCategory.NAAT to 512L,
            ),
            nowMs = now,
        )
        assertEquals(ContentCategory.entries, infos.map { it.category })
        val songs = infos[0]
        assertEquals(2, songs.itemCount)
        assertEquals(2_048L, songs.sizeBytes)
        assertTrue(songs.stale)
        val naat = infos[1]
        assertEquals(1, naat.itemCount)
        assertFalse(naat.stale)
        val qawwali = infos[2]
        assertEquals(0, qawwali.itemCount)
        assertEquals(0L, qawwali.sizeBytes)
        assertNull(qawwali.savedAtMs)
        assertFalse(qawwali.stale)
    }

    @Test fun sizeFormatting() {
        assertEquals("0 B", formatDiscoverCacheSize(0L))
        assertEquals("0 B", formatDiscoverCacheSize(-5L))
        assertEquals("812 B", formatDiscoverCacheSize(812L))
        assertEquals("1 KB", formatDiscoverCacheSize(1_024L))
        assertEquals("12 KB", formatDiscoverCacheSize(12 * 1_024L + 500L))
        assertEquals(
            "1.2 MB",
            formatDiscoverCacheSize(12L * 1_024L * 1_024L / 10L),
        )
    }

    // ---- Sections from packs: saved, never fake live ----

    @Test fun sectionsFromPacksAreMarkedSavedWithRealAge() {
        val savedAt = now - 2 * 86_400_000L
        val packs = listOf(
            DiscoverCachePack(
                ContentCategory.SONGS,
                savedAt,
                listOf(result("s1"), result("owned"), result("s1")),
            ),
            DiscoverCachePack(
                ContentCategory.NAAT,
                now - 60_000L,
                listOf(result("n1")),
            ),
        )
        val sections = discoverSectionsFromPacks(
            packs = packs,
            ownedVideoIds = setOf("owned"),
            nowMs = now,
        )
        assertEquals(2, sections.size)
        val songs = sections[0]
        assertEquals(ContentCategory.SONGS, songs.category)
        assertEquals(listOf("s1"), songs.items.map { it.videoId })
        assertTrue(songs.fromCache)
        assertTrue(songs.offlinePack)
        assertTrue(songs.stale)
        assertFalse(songs.loading)
        assertFalse(songs.failed)
        // The real saved time rides along — never "now".
        assertEquals(savedAt, songs.fetchedAtMs)
        val naat = sections[1]
        assertEquals(ContentCategory.NAAT, naat.category)
        assertTrue(naat.fromCache)
        assertTrue(naat.offlinePack)
        assertFalse(naat.stale)
    }

    @Test fun sectionsFromPacksDropEmptyAndFullyOwned() {
        val packs = listOf(
            DiscoverCachePack(
                ContentCategory.SONGS, now, listOf(result("owned")),
            ),
            DiscoverCachePack(
                ContentCategory.NAAT, now, emptyList(),
            ),
        )
        assertTrue(
            discoverSectionsFromPacks(packs, setOf("owned"), now).isEmpty(),
        )
        assertTrue(
            discoverSectionsFromPacks(emptyList(), emptySet(), now).isEmpty(),
        )
    }

    // ---- Encode / decode ----

    @Test fun encodeDecodeRoundTripKeepsRealValues() {
        val pack = DiscoverCachePack(
            category = ContentCategory.QAWWALI,
            savedAtMs = now - 123_456L,
            items = listOf(
                result("q1", title = "Qawwali \"Live\" — قوالی"),
                SearchResult(
                    videoId = "q2",
                    title = "No views reported",
                    artist = "",
                    durationSec = 0L,
                    thumbnailUrl = null,
                    viewCount = null,
                ),
            ),
        )
        val decoded = decodeDiscoverCachePack(
            encodeDiscoverCachePack(pack),
            ContentCategory.QAWWALI,
        )
        assertEquals(pack, decoded)
        // Unknown views stay unknown, never invented as 0.
        assertNull(decoded!!.items[1].viewCount)
        assertNull(decoded.items[1].thumbnailUrl)
    }

    @Test fun decodeRejectsCorruptWrongVersionAndWrongCategory() {
        val pack = DiscoverCachePack(
            ContentCategory.SONGS, now, listOf(result("s1")),
        )
        val text = encodeDiscoverCachePack(pack)
        assertNull(decodeDiscoverCachePack(null, ContentCategory.SONGS))
        assertNull(decodeDiscoverCachePack("", ContentCategory.SONGS))
        assertNull(decodeDiscoverCachePack("not json", ContentCategory.SONGS))
        assertNull(
            decodeDiscoverCachePack(text.dropLast(20), ContentCategory.SONGS),
        )
        // A Songs pack must never load as the Naat pack.
        assertNull(decodeDiscoverCachePack(text, ContentCategory.NAAT))
        assertNull(
            decodeDiscoverCachePack(
                text.replace("\"version\":1", "\"version\":99"),
                ContentCategory.SONGS,
            ),
        )
        assertNull(
            decodeDiscoverCachePack(
                """{"version":1,"category":"SONGS","savedAtMs":0,"items":[]}""",
                ContentCategory.SONGS,
            ),
        )
    }

    @Test fun decodeDropsBrokenItemsKeepsGoodOnes() {
        val text = """
            {"version":1,"category":"NAAT","savedAtMs":$now,"items":[
              {"videoId":"","title":"blank id"},
              {"videoId":"n1","title":"Real Naat","artist":"A",
               "durationSec":-5,"viewCount":42},
              {"videoId":"n1","title":"duplicate"},
              "not an object",
              {"videoId":"n2","title":"Second Naat"}
            ]}
        """.trimIndent()
        val decoded = decodeDiscoverCachePack(text, ContentCategory.NAAT)
        assertEquals(
            listOf("n1", "n2"),
            decoded!!.items.map { it.videoId },
        )
        assertEquals(0L, decoded.items[0].durationSec)
        assertEquals(42L, decoded.items[0].viewCount)
        assertNull(decoded.items[1].viewCount)
    }

    // ---- Store: own files only, corrupt reads as empty ----

    @Test fun storeSaveLoadAndSizes() {
        val dir = File(tempFolder.root, "discover_offline_cache")
        val store = DiscoverOfflineCacheStore(dir)
        assertTrue(store.loadPacks().isEmpty())
        assertEquals(
            mapOf(
                ContentCategory.SONGS to 0L,
                ContentCategory.NAAT to 0L,
                ContentCategory.QAWWALI to 0L,
            ),
            store.packSizes(),
        )

        val songs = DiscoverCachePack(
            ContentCategory.SONGS, now, listOf(result("s1")),
        )
        val naat = DiscoverCachePack(
            ContentCategory.NAAT, now - 1_000L, listOf(result("n1")),
        )
        assertTrue(store.savePacks(listOf(songs, naat)))

        val loaded = store.loadPacks().associateBy { it.category }
        assertEquals(songs, loaded[ContentCategory.SONGS])
        assertEquals(naat, loaded[ContentCategory.NAAT])
        assertNull(loaded[ContentCategory.QAWWALI])
        val sizes = store.packSizes()
        assertTrue(sizes.getValue(ContentCategory.SONGS) > 0L)
        assertTrue(sizes.getValue(ContentCategory.NAAT) > 0L)
        assertEquals(0L, sizes.getValue(ContentCategory.QAWWALI))

        // Replacing one category leaves the other pack untouched.
        val newerSongs = DiscoverCachePack(
            ContentCategory.SONGS, now + 1_000L, listOf(result("s2")),
        )
        assertTrue(store.savePacks(listOf(newerSongs)))
        val reloaded = store.loadPacks().associateBy { it.category }
        assertEquals(newerSongs, reloaded[ContentCategory.SONGS])
        assertEquals(naat, reloaded[ContentCategory.NAAT])
        // No temp files are left behind after a save.
        assertTrue(
            dir.listFiles().orEmpty().none { it.name.endsWith(".tmp") },
        )
    }

    @Test fun storeCorruptPackReadsAsNothingSaved() {
        val dir = File(tempFolder.root, "discover_offline_cache")
        dir.mkdirs()
        File(dir, "discover_pack_songs.json").writeText("{broken")
        val store = DiscoverOfflineCacheStore(dir)
        assertTrue(store.loadPacks().isEmpty())
        // Saving over the corrupt pack recovers cleanly.
        val songs = DiscoverCachePack(
            ContentCategory.SONGS, now, listOf(result("s1")),
        )
        assertTrue(store.savePacks(listOf(songs)))
        assertEquals(listOf(songs), store.loadPacks())
    }
}
