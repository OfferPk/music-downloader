package com.offerpk.musicdownloader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Listening stats + smart collections (v2.58): ranking, section
 * isolation (Songs / Naat / Qawwali never mix in a collection or
 * its totals) and honest handling of an upgraded library whose
 * play history starts empty.
 */
class SmartCollectionsTest {

    private fun song(
        id: Long,
        title: String = "Track $id",
        category: String = "SONGS",
        dateAdded: Long = id * 100,
        durationSec: Long = 180,
        favourite: Boolean = false,
        playCount: Int = 0,
        lastPlayedAt: Long? = null,
    ) = Song(
        id = id,
        videoId = "video$id",
        title = title,
        uploader = "Artist",
        durationSec = durationSec,
        filePath = "/tmp/$id.mp3",
        thumbnailPath = null,
        isFavourite = favourite,
        dateAdded = dateAdded,
        category = category,
        playCount = playCount,
        lastPlayedAt = lastPlayedAt,
    )

    private val mixed = listOf(
        song(1, "Old Song", dateAdded = 100),
        song(2, "Hit Song", dateAdded = 200, playCount = 9, lastPlayedAt = 5_000),
        song(3, "Recent Song", dateAdded = 300, playCount = 2, lastPlayedAt = 9_000),
        song(4, "New Song", dateAdded = 400, favourite = true),
        song(5, "Hit Naat", category = "NAAT", playCount = 99, lastPlayedAt = 99_000),
        song(6, "Fresh Naat", category = "NAAT", dateAdded = 600),
        song(7, "Hit Qawwali", category = "QAWWALI", playCount = 50, lastPlayedAt = 50_000),
    )

    private fun ids(
        category: ContentCategory,
        kind: SmartCollectionKind,
        songs: List<Song> = mixed,
    ) = SmartCollections.collection(songs, category, kind).songs.map { it.id }

    @Test fun recentlyPlayedRanksByLastPlayWithinSectionOnly() {
        assertEquals(
            listOf(3L, 2L),
            ids(ContentCategory.SONGS, SmartCollectionKind.RECENTLY_PLAYED),
        )
        assertEquals(
            listOf(5L),
            ids(ContentCategory.NAAT, SmartCollectionKind.RECENTLY_PLAYED),
        )
    }

    @Test fun mostPlayedRanksByCountThenRecency() {
        val songs = listOf(
            song(1, playCount = 3, lastPlayedAt = 100),
            song(2, playCount = 7, lastPlayedAt = 50),
            song(3, playCount = 7, lastPlayedAt = 900),
            song(4, playCount = 0, lastPlayedAt = null),
        )
        assertEquals(
            listOf(3L, 2L, 1L),
            ids(ContentCategory.SONGS, SmartCollectionKind.MOST_PLAYED, songs),
        )
    }

    @Test fun neverPlayedIsOldestFirstAndExcludesAnyPlaySignal() {
        // A last-played stamp alone (count lost) still means played.
        val songs = mixed + song(8, "Stamped", dateAdded = 50, lastPlayedAt = 10)
        assertEquals(
            listOf(1L, 4L),
            ids(ContentCategory.SONGS, SmartCollectionKind.NEVER_PLAYED, songs),
        )
        assertEquals(
            listOf(6L),
            ids(ContentCategory.NAAT, SmartCollectionKind.NEVER_PLAYED, songs),
        )
    }

    @Test fun recentlyAddedIsNewestFirstWithinSection() {
        assertEquals(
            listOf(4L, 3L, 2L, 1L),
            ids(ContentCategory.SONGS, SmartCollectionKind.RECENTLY_ADDED),
        )
        assertEquals(
            listOf(6L, 5L),
            ids(ContentCategory.NAAT, SmartCollectionKind.RECENTLY_ADDED),
        )
    }

    @Test fun collectionsNeverMixSections() {
        for (category in ContentCategory.entries) {
            for (collection in SmartCollections.collections(mixed, category)) {
                assertEquals(category, collection.category)
                assertTrue(
                    "${collection.kind} mixed sections",
                    collection.songs.all { it.category == category.name },
                )
            }
        }
        // Display order is fixed: recent, most, never, added.
        assertEquals(
            SmartCollectionKind.entries,
            SmartCollections.collections(mixed, ContentCategory.SONGS)
                .map { it.kind },
        )
    }

    @Test fun countsDurationAndPlaysTotals() {
        val most = SmartCollections.collection(
            mixed, ContentCategory.SONGS, SmartCollectionKind.MOST_PLAYED,
        )
        assertEquals(2, most.count)
        assertEquals(360L, most.totalDurationSec)
        assertEquals(11L, most.totalPlays)
        // Corrupt values never subtract from a total.
        val bad = SmartCollections.collection(
            listOf(song(1, durationSec = -5, playCount = -2, lastPlayedAt = 1)),
            ContentCategory.SONGS,
            SmartCollectionKind.RECENTLY_PLAYED,
        )
        assertEquals(0L, bad.totalDurationSec)
        assertEquals(0L, bad.totalPlays)
    }

    @Test fun statsArePerSection() {
        val songs = SmartCollections.stats(mixed, ContentCategory.SONGS)
        assertEquals(4, songs.totalTracks)
        assertEquals(720L, songs.totalDurationSec)
        assertEquals(11L, songs.totalPlays)
        assertEquals(2, songs.playedTracks)
        assertEquals(2, songs.neverPlayedTracks)
        assertEquals(1, songs.favouriteTracks)
        assertEquals(9_000L, songs.lastPlayedAt)

        val naat = SmartCollections.stats(mixed, ContentCategory.NAAT)
        assertEquals(2, naat.totalTracks)
        assertEquals(99L, naat.totalPlays)
        assertEquals(1, naat.neverPlayedTracks)
    }

    @Test fun upgradedLibraryWithNoHistoryIsHonest() {
        val old = listOf(song(1), song(2, category = "NAAT"))
        val stats = SmartCollections.stats(old, ContentCategory.SONGS)
        assertEquals(0L, stats.totalPlays)
        assertEquals(0, stats.playedTracks)
        assertEquals(1, stats.neverPlayedTracks)
        assertEquals(null, stats.lastPlayedAt)
        assertTrue(
            ids(
                ContentCategory.SONGS,
                SmartCollectionKind.RECENTLY_PLAYED,
                old,
            ).isEmpty(),
        )
        assertEquals(
            listOf(1L),
            ids(ContentCategory.SONGS, SmartCollectionKind.NEVER_PLAYED, old),
        )
    }

    @Test fun emptyLibraryAndUnknownCategoryAreSafe() {
        for (category in ContentCategory.entries) {
            val stats = SmartCollections.stats(emptyList(), category)
            assertEquals(0, stats.totalTracks)
            assertTrue(
                SmartCollections.collections(emptyList(), category)
                    .all { it.songs.isEmpty() && it.count == 0 },
            )
        }
        // A legacy/unknown category string joins no section.
        val odd = listOf(song(1, category = "PODCAST", playCount = 5))
        assertTrue(
            SmartCollections.collections(odd, ContentCategory.SONGS)
                .all { it.songs.isEmpty() },
        )
    }
}
