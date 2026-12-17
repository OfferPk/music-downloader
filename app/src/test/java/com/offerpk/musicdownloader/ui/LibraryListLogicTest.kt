package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Library performance logic: category isolation, search and sort
 * semantics must stay exactly as before, and the paging window
 * must cap at the shown total.
 */
class LibraryListLogicTest {

    private fun song(
        id: Long,
        title: String,
        uploader: String = "Artist",
        category: String = "SONGS",
        favourite: Boolean = false,
        dateAdded: Long = id,
    ) = Song(
        id = id,
        videoId = "video$id",
        title = title,
        uploader = uploader,
        durationSec = 180,
        filePath = "/tmp/$id.mp3",
        thumbnailPath = null,
        isFavourite = favourite,
        dateAdded = dateAdded,
        category = category,
    )

    // Newest first, as both DAO queries return.
    private val mixed = listOf(
        song(6, "Zikr", category = "NAAT", favourite = true),
        song(5, "banana Song", uploader = "Zara"),
        song(4, "Apple song", uploader = "atif", favourite = true),
        song(3, "Qawwali Night", category = "QAWWALI"),
        song(2, "apple Song", uploader = "Bilal"),
        song(1, "Old Naat", category = "NAAT"),
    )

    @Test fun countsByCategorySinglePass() {
        val counts = LibraryListLogic.countsByCategory(mixed)
        assertEquals(3, counts["SONGS"])
        assertEquals(2, counts["NAAT"])
        assertEquals(1, counts["QAWWALI"])
        assertEquals(null, counts["MISSING"])
        assertEquals(emptyMap<String, Int>(), LibraryListLogic.countsByCategory(emptyList()))
    }

    @Test fun categoryScopeNeverMixesSections() {
        val songs = LibraryListLogic.inCategory(mixed, "SONGS")
        assertEquals(listOf(5L, 4L, 2L), songs.map { it.id })
        assertTrue(songs.all { it.category == "SONGS" })
        // Favourites source stays scoped the same way.
        val favourites = LibraryListLogic.inCategory(
            mixed.filter { it.isFavourite },
            "SONGS",
        )
        assertEquals(listOf(4L), favourites.map { it.id })
    }

    @Test fun searchMatchesTitleOrArtistCaseInsensitive() {
        val base = LibraryListLogic.inCategory(mixed, "SONGS")
        val byTitle = LibraryListLogic.searchAndSort(base, " APPLE ", LibrarySort.NEWEST)
        assertEquals(listOf(4L, 2L), byTitle.map { it.id })
        val byArtist = LibraryListLogic.searchAndSort(base, "zara", LibrarySort.NEWEST)
        assertEquals(listOf(5L), byArtist.map { it.id })
        val none = LibraryListLogic.searchAndSort(base, "nope", LibrarySort.NEWEST)
        assertTrue(none.isEmpty())
        val blank = LibraryListLogic.searchAndSort(base, "  ", LibrarySort.NEWEST)
        assertEquals(base.map { it.id }, blank.map { it.id })
    }

    @Test fun newestKeepsDaoOrderTitleAndArtistSort() {
        val base = LibraryListLogic.inCategory(mixed, "SONGS")
        // Input is newest-first; NEWEST must not reorder it.
        assertEquals(
            listOf(5L, 4L, 2L),
            LibraryListLogic.searchAndSort(base, "", LibrarySort.NEWEST).map { it.id },
        )
        // Title A-Z case-insensitive; equal titles -> newer first.
        assertEquals(
            listOf(4L, 2L, 5L),
            LibraryListLogic.searchAndSort(base, "", LibrarySort.TITLE).map { it.id },
        )
        // Artist A-Z case-insensitive, then title.
        assertEquals(
            listOf(4L, 2L, 5L),
            LibraryListLogic.searchAndSort(base, "", LibrarySort.ARTIST).map { it.id },
        )
    }

    @Test fun pagingWindowCapsAtTotal() {
        val page = LibraryListLogic.PAGE_SIZE
        assertEquals(page * 2, LibraryListLogic.nextVisibleCount(page, page * 3))
        assertEquals(page + 5, LibraryListLogic.nextVisibleCount(page, page + 5))
        assertEquals(10, LibraryListLogic.nextVisibleCount(page, 10))
        val shown = (1L..(page + 5).toLong()).map { song(it, "Track $it") }
        assertEquals(page, LibraryListLogic.visiblePage(shown, page).size)
        assertEquals(shown, LibraryListLogic.visiblePage(shown, page + 100))
        assertEquals(shown.take(3), LibraryListLogic.visiblePage(shown, 3))
    }

    @Test fun largeLibrarySearchAndCounts() {
        val large = (1L..5_000L).map { id ->
            song(
                id = id,
                title = if (id % 100L == 0L) "Special Track $id" else "Track $id",
                category = when (id % 3L) {
                    0L -> "NAAT"
                    1L -> "SONGS"
                    else -> "QAWWALI"
                },
            )
        }
        val counts = LibraryListLogic.countsByCategory(large)
        assertEquals(5_000, counts.values.sum())
        val base = LibraryListLogic.inCategory(large, "SONGS")
        assertTrue(base.all { it.category == "SONGS" })
        val found = LibraryListLogic.searchAndSort(base, "special", LibrarySort.NEWEST)
        assertTrue(found.isNotEmpty())
        assertTrue(found.all { it.title.contains("Special") && it.category == "SONGS" })
        assertEquals(
            LibraryListLogic.PAGE_SIZE,
            LibraryListLogic.visiblePage(base, LibraryListLogic.PAGE_SIZE).size,
        )
    }
}
