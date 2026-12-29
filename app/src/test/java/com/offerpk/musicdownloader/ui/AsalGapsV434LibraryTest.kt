package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.34 library search gaps: suggestions from the section
 * base only, browse groups found by song name, and the
 * selected-chip scroll offset. Pure logic — the chips,
 * focus handling and card semantics are UI wiring over
 * these rules.
 */
class AsalGapsV434LibraryTest {

    private fun song(
        id: Long,
        title: String = "Song $id",
        uploader: String = "Artist $id",
        category: String = "SONGS",
        album: String? = null,
        genre: String? = null,
        playCount: Int = 0,
        lastPlayedAt: Long? = null,
        dateAdded: Long = id,
    ) = Song(
        id = id,
        videoId = "video$id",
        title = title,
        uploader = uploader,
        durationSec = 180,
        filePath = "/tmp/$id.mp3",
        thumbnailPath = null,
        dateAdded = dateAdded,
        category = category,
        album = album,
        genre = genre,
        playCount = playCount,
        lastPlayedAt = lastPlayedAt,
    )

    // ---- suggestions: ranking and limits ----

    @Test fun blankQueryRanksByPlaysThenRecentThenAdded() {
        // Title opening = artist name, so each song is one
        // candidate and the ranking is read directly.
        val base = listOf(
            song(1, "Alpha", "Alpha", playCount = 10),
            song(2, "Beta", "Beta", playCount = 5,
                lastPlayedAt = 200),
            song(3, "Gamma", "Gamma", playCount = 5,
                lastPlayedAt = 100, dateAdded = 900),
            song(4, "Delta", "Delta", playCount = 5,
                lastPlayedAt = 100, dateAdded = 800),
            song(5, "Echo", "Echo", playCount = 0,
                dateAdded = 999),
        )
        assertEquals(
            listOf("Alpha", "Beta", "Gamma", "Delta", "Echo"),
            LibrarySearchSuggestions.suggest(base, ""),
        )
    }

    @Test fun artistPlaysAddUpAcrossSongs() {
        val base = listOf(
            song(1, "One", "Atif Aslam", playCount = 3),
            song(2, "Two", "Atif Aslam", playCount = 3),
            song(3, "Three", "Bilal Khan", playCount = 5),
        )
        // Atif totals 6 plays over two songs, above Bilal's 5.
        assertEquals(
            "Atif Aslam",
            LibrarySearchSuggestions.suggest(base, "").first(),
        )
    }

    @Test fun limitIsRespected() {
        val base = (1L..20L).map {
            song(it, "Title $it", "Artist $it", playCount = it.toInt())
        }
        assertEquals(8, LibrarySearchSuggestions.suggest(base, "").size)
        assertEquals(
            3, LibrarySearchSuggestions.suggest(base, "", limit = 3).size,
        )
        assertTrue(
            LibrarySearchSuggestions.suggest(base, "", limit = 0)
                .isEmpty(),
        )
        assertTrue(
            LibrarySearchSuggestions.suggest(emptyList(), "").isEmpty(),
        )
    }

    // ---- suggestions: section isolation ----

    @Test fun suggestionsComeFromGivenSectionOnly() {
        val naatBase = listOf(
            song(1, "Madina Madina", "Owais Raza", category = "NAAT",
                playCount = 50),
        )
        val suggestions =
            LibrarySearchSuggestions.suggest(naatBase, "")
        assertTrue("Owais Raza" in suggestions)
        assertFalse(suggestions.any { "Atif" in it })
    }

    @Test fun mixedBaseNeverMixesCategories() {
        // Even a mistakenly mixed base cannot leak the other
        // section's artist, however often it was played.
        val mixed = listOf(
            song(1, "Aadat", "Atif Aslam", playCount = 1),
            song(2, "Madina", "Owais Raza", category = "NAAT",
                playCount = 999),
        )
        val suggestions = LibrarySearchSuggestions.suggest(mixed, "")
        assertFalse(suggestions.any { "Owais" in it })
        assertFalse(suggestions.any { "Madina" in it })
    }

    // ---- suggestions: dedupe and title openings ----

    @Test fun spellingVariantsDedupeToOneSuggestion() {
        val base = listOf(
            song(1, "Pehla", "علی ظفر", playCount = 9),
            // Same name with Arabic ي, weaker song.
            song(2, "Doosra", "علي ظفر", playCount = 1),
            song(3, "Teesra", "Atif Aslam", playCount = 1),
            song(4, "Chautha", "atif aslam", playCount = 1),
        )
        val suggestions = LibrarySearchSuggestions.suggest(base, "")
        assertEquals(1, suggestions.count { "ظفر" in it })
        assertTrue("علی ظفر" in suggestions)
        assertEquals(
            1,
            suggestions.count {
                LibrarySearchText.normalize(it) == "atif aslam"
            },
        )
    }

    @Test fun titleOpeningDropsUploadTail() {
        val base = listOf(
            song(1, "Tum Hi Ho | Official Video", "Arijit Singh",
                playCount = 7),
            song(2, "Kesariya (Lyrics) [HD]", "Arijit Singh",
                playCount = 1),
        )
        val suggestions = LibrarySearchSuggestions.suggest(base, "")
        assertTrue("Tum Hi Ho" in suggestions)
        assertTrue("Kesariya" in suggestions)
        assertFalse(suggestions.any { "Official" in it })
        assertFalse(suggestions.any { "Lyrics" in it })
    }

    // ---- suggestions: prefix completions ----

    @Test fun typingCompletesByPrefixOnly() {
        val base = listOf(
            song(1, "Aadat", "Atif Aslam", playCount = 5),
            song(2, "Billo", "Abrar Ul Haq", playCount = 9),
        )
        assertEquals(
            listOf("Atif Aslam"),
            LibrarySearchSuggestions.suggest(base, "ati"),
        )
        // A mid-word substring is not a completion.
        assertTrue(
            LibrarySearchSuggestions.suggest(base, "tif").isEmpty(),
        )
    }

    @Test fun laterWordCompletionRanksBelowStartMatch() {
        val base = listOf(
            song(1, "Dil Diyan Gallan", "Atif Aslam", playCount = 1),
            song(2, "Kuch Aur", "Rahat Dil Khan", playCount = 99),
        )
        val suggestions = LibrarySearchSuggestions.suggest(base, "dil")
        assertEquals("Dil Diyan Gallan", suggestions.first())
        assertTrue("Rahat Dil Khan" in suggestions)
        // The surname alone still completes the artist.
        assertTrue(
            "Atif Aslam" in
                LibrarySearchSuggestions.suggest(base, "aslam"),
        )
    }

    @Test fun multiWordPrefixAndExactQuery() {
        val base = listOf(
            song(1, "Dil Diyan Gallan", "Atif Aslam", playCount = 5),
        )
        assertTrue(
            "Dil Diyan Gallan" in
                LibrarySearchSuggestions.suggest(base, "dil di"),
        )
        assertTrue(
            "Atif Aslam" in
                LibrarySearchSuggestions.suggest(base, "atif as"),
        )
        // Already typed in full: not offered back.
        assertFalse(
            "Atif Aslam" in
                LibrarySearchSuggestions.suggest(base, "Atif Aslam"),
        )
    }

    @Test fun romanQueryCompletesUrduTitle() {
        val base = listOf(
            song(1, "دل نشین گانا", "کوئی گلوکار", playCount = 5),
        )
        val suggestions = LibrarySearchSuggestions.suggest(base, "dil")
        assertTrue(suggestions.any { it.startsWith("دل") })
    }

    // ---- browse groups by song name ----

    @Test fun songNameKeepsItsGroupWithRealCount() {
        val base = listOf(
            song(1, "Aadat", "Atif Aslam"),
            song(2, "Doorie", "Atif Aslam"),
            song(3, "Woh Lamhe", "Atif Aslam"),
            song(4, "Billo", "Abrar Ul Haq"),
        )
        val groups = LibraryBrowseLogic.groups(
            base, LibraryBrowseDimension.ARTIST,
        )
        val visible = LibraryBrowseLogic.filterGroups(
            groups, "aadat", base, LibraryBrowseDimension.ARTIST,
        )
        assertEquals(listOf("Atif Aslam"), visible.map { it.label })
        // The card count is the group's real size (3), never
        // the number of matching songs (1).
        assertEquals(3, visible[0].songCount)
    }

    @Test fun groupLabelAndBlankQueryStillWork() {
        val base = listOf(
            song(1, "Aadat", "Atif Aslam"),
            song(2, "Billo", "Abrar Ul Haq"),
        )
        val groups = LibraryBrowseLogic.groups(
            base, LibraryBrowseDimension.ARTIST,
        )
        assertEquals(
            groups,
            LibraryBrowseLogic.filterGroups(
                groups, " ", base, LibraryBrowseDimension.ARTIST,
            ),
        )
        assertEquals(
            listOf("Abrar Ul Haq"),
            LibraryBrowseLogic.filterGroups(
                groups, "abrar", base, LibraryBrowseDimension.ARTIST,
            ).map { it.label },
        )
        assertTrue(
            LibraryBrowseLogic.filterGroups(
                groups, "nobody", base, LibraryBrowseDimension.ARTIST,
            ).isEmpty(),
        )
    }

    @Test fun songNameFindsUnknownGroup() {
        val base = listOf(
            song(1, "Lost Song", "Someone", album = null),
            song(2, "Found Song", "Someone", album = "Album One"),
        )
        val groups = LibraryBrowseLogic.groups(
            base, LibraryBrowseDimension.ALBUM,
        )
        val visible = LibraryBrowseLogic.filterGroups(
            groups, "lost", base, LibraryBrowseDimension.ALBUM,
        )
        assertEquals(1, visible.size)
        assertTrue(visible[0].isUnknown)
        assertEquals(1, visible[0].songCount)
    }

    @Test fun browseSongSearchStaysInSection() {
        val songsBase = listOf(
            song(1, "Aadat", "Atif Aslam", category = "SONGS"),
        )
        val groups = LibraryBrowseLogic.groups(
            songsBase, LibraryBrowseDimension.ARTIST,
        )
        // "Madina" exists only as a Naat; with the Songs
        // base it must not pull any Songs group in.
        assertTrue(
            LibraryBrowseLogic.filterGroups(
                groups, "madina", songsBase,
                LibraryBrowseDimension.ARTIST,
            ).isEmpty(),
        )
    }

    // ---- selected chip scroll offset ----

    @Test fun visibleChipDoesNotMoveRow() {
        assertEquals(
            0,
            selectedChipScrollOffset(
                chipStartPx = 16, chipEndPx = 116,
                viewportWidthPx = 360, currentScrollPx = 0,
                maxScrollPx = 500, edgePaddingPx = 16,
            ),
        )
        assertEquals(
            200,
            selectedChipScrollOffset(
                chipStartPx = 300, chipEndPx = 400,
                viewportWidthPx = 360, currentScrollPx = 200,
                maxScrollPx = 500, edgePaddingPx = 16,
            ),
        )
    }

    @Test fun offScreenChipScrollsIntoView() {
        // Chip past the right edge at 360dp: scroll so its
        // end sits one edge-padding inside the viewport.
        assertEquals(
            700 - 360 + 16,
            selectedChipScrollOffset(
                chipStartPx = 600, chipEndPx = 700,
                viewportWidthPx = 360, currentScrollPx = 0,
                maxScrollPx = 900, edgePaddingPx = 16,
            ),
        )
        // Chip behind the left edge: scroll back to it.
        assertEquals(
            100 - 16,
            selectedChipScrollOffset(
                chipStartPx = 100, chipEndPx = 200,
                viewportWidthPx = 360, currentScrollPx = 400,
                maxScrollPx = 900, edgePaddingPx = 16,
            ),
        )
    }

    @Test fun chipOffsetClampsAndWideChipAlignsStart() {
        // Never past the end of the row.
        assertEquals(
            300,
            selectedChipScrollOffset(
                chipStartPx = 600, chipEndPx = 700,
                viewportWidthPx = 360, currentScrollPx = 0,
                maxScrollPx = 300, edgePaddingPx = 16,
            ),
        )
        // Wider than the viewport: align its start.
        assertEquals(
            200 - 16,
            selectedChipScrollOffset(
                chipStartPx = 200, chipEndPx = 700,
                viewportWidthPx = 360, currentScrollPx = 0,
                maxScrollPx = 900, edgePaddingPx = 16,
            ),
        )
        // Degenerate viewport keeps the current offset.
        assertEquals(
            50,
            selectedChipScrollOffset(
                chipStartPx = 600, chipEndPx = 700,
                viewportWidthPx = 0, currentScrollPx = 50,
                maxScrollPx = 900, edgePaddingPx = 16,
            ),
        )
    }
}
