package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Library bulk actions: selection maths and action planning.
 * There is intentionally no bulk-delete plan to test — bulk
 * actions can only favourite, add to a playlist, or move section.
 */
class LibraryBulkActionsTest {

    private fun song(
        id: Long,
        category: String = "SONGS",
        favourite: Boolean = false,
    ) = Song(
        id = id,
        videoId = "video$id",
        title = "Track $id",
        uploader = "Artist",
        durationSec = 180,
        filePath = "/tmp/$id.mp3",
        thumbnailPath = null,
        isFavourite = favourite,
        dateAdded = id,
        category = category,
    )

    private val library = listOf(
        song(6, category = "NAAT", favourite = true),
        song(5),
        song(4, favourite = true),
        song(3, category = "QAWWALI"),
        song(2),
        song(1, category = "NAAT"),
    )

    @Test fun toggleAddsAndRemovesWithoutMutating() {
        val start = setOf(5L)
        assertEquals(setOf(5L, 2L), LibraryBulkSelection.toggle(start, 2L))
        assertEquals(emptySet<Long>(), LibraryBulkSelection.toggle(start, 5L))
        assertEquals(setOf(5L), start)
    }

    @Test fun selectAllShownKeepsOtherSectionSelection() {
        // Select in Songs, switch to Naat, select all shown there:
        // the selection becomes mixed and must be detectable.
        val songsShown = library.filter { it.category == "SONGS" }
        var selected = LibraryBulkSelection.selectAllShown(emptySet(), songsShown)
        assertEquals(setOf(5L, 4L, 2L), selected)
        val naatShown = library.filter { it.category == "NAAT" }
        selected = LibraryBulkSelection.selectAllShown(selected, naatShown)
        assertEquals(setOf(6L, 5L, 4L, 2L, 1L), selected)
        val picked = LibraryBulkSelection.selectedSongs(library, selected)
        assertTrue(LibraryBulkSelection.isMixedCategory(picked))
        assertEquals(
            mapOf("NAAT" to 2, "SONGS" to 3),
            LibraryBulkSelection.countsByCategory(picked),
        )
    }

    @Test fun selectedSongsKeepLibraryOrderAndIgnoreUnknownIds() {
        val picked = LibraryBulkSelection.selectedSongs(
            library,
            setOf(1L, 99L, 5L, 3L),
        )
        assertEquals(listOf(5L, 3L, 1L), picked.map { it.id })
        assertEquals(
            emptyList<Song>(),
            LibraryBulkSelection.selectedSongs(library, emptySet()),
        )
    }

    @Test fun pruneDropsDeletedIdsOnly() {
        assertEquals(
            setOf(5L, 1L),
            LibraryBulkSelection.prune(setOf(5L, 42L, 1L), library),
        )
        assertEquals(
            emptySet<Long>(),
            LibraryBulkSelection.prune(emptySet(), library),
        )
    }

    @Test fun singleSectionSelectionIsNotMixed() {
        val picked = library.filter { it.category == "NAAT" }
        assertFalse(LibraryBulkSelection.isMixedCategory(picked))
        assertFalse(LibraryBulkSelection.isMixedCategory(emptyList()))
    }

    @Test fun favouritePlanOnlyChangesTracksNeedingChange() {
        val picked = listOf(library[0], library[1], library[2])
        val toFavourite = LibraryBulkPlanner.planFavourite(picked, true)
        assertEquals(listOf(5L), toFavourite.toChange.map { it.id })
        assertEquals(2, toFavourite.alreadyInState)
        val toUnfavourite = LibraryBulkPlanner.planFavourite(picked, false)
        assertEquals(listOf(6L, 4L), toUnfavourite.toChange.map { it.id })
        assertEquals(1, toUnfavourite.alreadyInState)
        // Empty selection plans nothing.
        val empty = LibraryBulkPlanner.planFavourite(emptyList(), true)
        assertTrue(empty.toChange.isEmpty())
        assertEquals(0, empty.alreadyInState)
    }

    @Test fun categoryPlanSkipsAlreadyThereAndReportsMix() {
        val picked = LibraryBulkSelection.selectedSongs(
            library,
            setOf(6L, 5L, 3L, 1L),
        )
        val plan = LibraryBulkPlanner.planCategoryChange(
            picked,
            ContentCategory.NAAT,
        )
        assertEquals(listOf(5L, 3L), plan.toMove.map { it.id })
        assertEquals(2, plan.alreadyThere)
        assertEquals(4, plan.totalSelected)
        assertTrue(plan.mixedSource)
        assertEquals(
            mapOf("NAAT" to 2, "SONGS" to 1, "QAWWALI" to 1),
            plan.sourceCounts,
        )
        // Moving a single-section selection into its own section
        // is a no-op plan, not a mixed one.
        val noop = LibraryBulkPlanner.planCategoryChange(
            library.filter { it.category == "SONGS" },
            ContentCategory.SONGS,
        )
        assertTrue(noop.toMove.isEmpty())
        assertEquals(3, noop.alreadyThere)
        assertFalse(noop.mixedSource)
    }

    @Test fun playlistPlanIsDistinctLibraryOrder() {
        val picked = listOf(library[1], library[0], library[1], library[3])
        assertEquals(
            listOf(5L, 6L, 3L),
            LibraryBulkPlanner.planPlaylistSongIds(picked),
        )
        assertEquals(
            emptyList<Long>(),
            LibraryBulkPlanner.planPlaylistSongIds(emptyList()),
        )
    }
}
