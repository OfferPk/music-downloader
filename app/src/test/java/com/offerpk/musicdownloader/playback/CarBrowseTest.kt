package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Android Auto polish: per-section Recent/Favourites stay
 * isolated, and voice search survives filler words, spoken
 * section hints, punctuation and word-order slips.
 */
class CarBrowseTest {

    private fun song(
        id: Long,
        category: String,
        title: String = "Track $id",
        uploader: String = "Artist",
        favourite: Boolean = false,
        dateAdded: Long = id * 1000,
        favoritedAt: Long? = null,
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
        favoritedAt = favoritedAt,
        category = category,
    )

    private val mixed = listOf(
        song(1, "SONGS", title = "Dil Diyan Gallan"),
        song(2, "NAAT", title = "Mustafa Jane Rehmat", favourite = true),
        song(3, "QAWWALI", title = "Tumhe Dillagi", uploader = "Nusrat Fateh Ali Khan"),
        song(4, "SONGS", title = "Gallan Goodiyaan", favourite = true),
        song(5, "NAAT", title = "Ya Nabi Salam Alaika"),
        song(6, "QAWWALI", title = "Dillagi Live", favourite = true),
    )

    @Test fun recentIsOneSectionNewestFirst() {
        val recent = recentSectionSongs(mixed, "NAAT")
        assertEquals(listOf(5L, 2L), recent.map { it.id })
        assertEquals(setOf("NAAT"), recent.map { it.category }.toSet())
    }

    @Test fun recentHonoursLimit() {
        val many = (1L..40L).map { song(it, "SONGS") } +
            song(99, "NAAT", dateAdded = Long.MAX_VALUE)
        val recent = recentSectionSongs(many, "SONGS")
        assertEquals(CAR_RECENT_LIMIT, recent.size)
        assertEquals(40L, recent.first().id)
        assertTrue(recent.none { it.category == "NAAT" })
    }

    @Test fun favouritesAreOneSectionMostRecentFirst() {
        val songs = listOf(
            song(1, "SONGS", favourite = true, favoritedAt = 100),
            song(2, "NAAT", favourite = true, favoritedAt = 999),
            song(3, "SONGS", favourite = true, favoritedAt = 300),
            song(4, "SONGS", favourite = true),
            song(5, "SONGS"),
        )
        assertEquals(
            listOf(3L, 1L, 4L),
            favouriteSectionSongs(songs, "SONGS").map { it.id },
        )
    }

    // ---- v3.02: missing files never reach the car ----

    @Test fun playableFilterKeepsOrderAndSections() {
        val present = setOf(1L, 3L, 5L)
        val kept = playableCarSongs(mixed) { it.id in present }
        assertEquals(listOf(1L, 3L, 5L), kept.map { it.id })
        assertEquals(
            listOf("SONGS", "QAWWALI", "NAAT"),
            kept.map { it.category },
        )
    }

    @Test fun missingNewestDoesNotEatRecentSlot() {
        val many = (1L..30L).map { song(it, "SONGS") }
        val present = (1L..29L).toSet() // newest (30) file gone
        val recent = recentSectionSongs(
            playableCarSongs(many) { it.id in present }, "SONGS",
        )
        assertEquals(CAR_RECENT_LIMIT, recent.size)
        assertEquals(29L, recent.first().id)
    }

    @Test fun missingFavouriteDropsFromFavouritesOnly() {
        val songs = listOf(
            song(1, "NAAT", favourite = true, favoritedAt = 300),
            song(2, "NAAT", favourite = true, favoritedAt = 200),
            song(3, "SONGS", favourite = true, favoritedAt = 400),
        )
        val kept = playableCarSongs(songs) { it.id != 1L }
        assertEquals(
            listOf(2L),
            favouriteSectionSongs(kept, "NAAT").map { it.id },
        )
        assertEquals(
            listOf(3L),
            favouriteSectionSongs(kept, "SONGS").map { it.id },
        )
    }

    @Test fun searchSkipsMissingAndSectionHintStillScopes() {
        val present = setOf(2L, 5L, 6L)
        val kept = playableCarSongs(mixed) { it.id in present }
        // Exact title match (1) is missing: no result, not an error.
        assertTrue(searchCarSongs(kept, "play Dil Diyan Gallan").isEmpty())
        assertEquals(
            listOf(5L),
            searchCarSongs(kept, "play naat Ya Nabi").map { it.id },
        )
    }

    @Test fun allMissingMeansEmptyCarLists() {
        val kept = playableCarSongs(mixed) { false }
        assertTrue(kept.isEmpty())
        assertTrue(recentSectionSongs(kept, "SONGS").isEmpty())
        assertTrue(searchCarSongs(kept, "play naat").isEmpty())
    }

    @Test fun queueStartExactOccurrenceWins() {
        // Duplicate library entries keep their own place.
        assertEquals(
            2,
            carQueueStartIndex(
                listOf(7L, 8L, 7L), 2, listOf(7L, 8L, 7L),
            ),
        )
        assertEquals(
            1,
            carQueueStartIndex(listOf(1L, 2L, 3L), 1, listOf(1L, 2L, 3L)),
        )
    }

    @Test fun queueStartMissingTrackSkipsForward() {
        // Requested 2 is gone: 3 starts, not a shifted index.
        assertEquals(
            1,
            carQueueStartIndex(listOf(1L, 2L, 3L), 1, listOf(1L, 3L)),
        )
        // Non-song items in the request are skipped the same way.
        assertEquals(
            0,
            carQueueStartIndex(listOf(null, 9L), 0, listOf(9L)),
        )
    }

    @Test fun queueStartWrapsAndHandlesEmpty() {
        // Nothing after the missing last track survives: wrap.
        assertEquals(
            0,
            carQueueStartIndex(listOf(1L, 2L), 1, listOf(1L)),
        )
        assertEquals(0, carQueueStartIndex(listOf(1L), 0, emptyList()))
        assertEquals(0, carQueueStartIndex(emptyList(), 0, listOf(1L)))
        // Out-of-range start from a head unit never crashes.
        assertEquals(
            0,
            carQueueStartIndex(listOf(1L, 2L), 99, listOf(2L)),
        )
    }

    @Test fun voiceFillerIsStripped() {
        assertEquals(
            listOf(1L),
            searchCarSongs(mixed, "play Dil Diyan Gallan please")
                .map { it.id },
        )
        assertEquals(
            listOf(6L, 3L),
            searchCarSongs(mixed, "chalao dillagi").map { it.id },
        )
        assertEquals(
            listOf(5L),
            searchCarSongs(mixed, "گانا چلاؤ Ya Nabi").map { it.id },
        )
    }

    @Test fun spokenSectionRestrictsSearch() {
        // "dillagi" exists only in Qawwali; asking for naat
        // must not leak it, and asking qawwali finds it.
        assertTrue(searchCarSongs(mixed, "play naat dillagi").isEmpty())
        assertEquals(
            listOf(6L, 3L),
            searchCarSongs(mixed, "play qawali dillagi").map { it.id },
        )
        assertEquals(
            listOf(2L, 5L).sorted(),
            searchCarSongs(mixed, "نعت چلاؤ").map { it.id }.sorted(),
        )
    }

    @Test fun sectionOnlyQueryListsRecentOfThatSection() {
        val result = searchCarSongs(mixed, "play naat")
        assertEquals(listOf(5L, 2L), result.map { it.id })
    }

    @Test fun fillerOnlyQueryReturnsNothing() {
        assertTrue(searchCarSongs(mixed, "play music").isEmpty())
        assertTrue(searchCarSongs(mixed, "   ").isEmpty())
        assertTrue(searchCarSongs(mixed, "").isEmpty())
    }

    @Test fun tokensMatchInAnyOrderAcrossTitleAndArtist() {
        assertEquals(
            listOf(3L),
            searchCarSongs(mixed, "nusrat dillagi").map { it.id },
        )
        assertEquals(
            listOf(3L),
            searchCarSongs(mixed, "Dillagi, Nusrat-Fateh!").map { it.id },
        )
    }

    @Test fun exactTitleRanksFirst() {
        val songs = listOf(
            song(1, "SONGS", title = "Gallan Gallan Remix", dateAdded = 9000),
            song(2, "SONGS", title = "Gallan", dateAdded = 1000),
        )
        assertEquals(
            listOf(2L, 1L),
            searchCarSongs(songs, "gallan").map { it.id },
        )
    }

    @Test fun playSongsListsRecentSongsOnly() {
        // "play songs" / "gaane chalao" mean the Songs section,
        // exactly like "play naat" means Naat (v3.34: both used
        // to return nothing, the words were plain filler).
        assertEquals(
            listOf(4L, 1L),
            searchCarSongs(mixed, "play songs").map { it.id },
        )
        assertEquals(
            listOf(4L, 1L),
            searchCarSongs(mixed, "gaane chalao").map { it.id },
        )
        assertEquals(
            listOf(4L, 1L),
            searchCarSongs(mixed, "گانے چلاؤ").map { it.id },
        )
        assertEquals(
            ContentCategory.SONGS,
            parseCarQuery("play song").category,
        )
    }

    @Test fun genericSongWordWithTitleStillSearchesEverySection() {
        // With a title spoken, gaana/song is generic filler: it
        // must not hide a Naat title behind a Songs scope.
        assertEquals(
            listOf(5L),
            searchCarSongs(mixed, "play gaana Ya Nabi").map { it.id },
        )
        assertEquals(
            listOf(5L),
            searchCarSongs(mixed, "play song Ya Nabi").map { it.id },
        )
        val parsed = parseCarQuery("gaane chalao Ya Nabi")
        assertEquals(null, parsed.category)
        assertEquals(listOf("ya", "nabi"), parsed.tokens)
    }

    @Test fun explicitSectionHintWinsOverGenericSongWord() {
        assertEquals(
            listOf(5L, 2L),
            searchCarSongs(mixed, "play naat song").map { it.id },
        )
        assertEquals(
            listOf(6L, 3L),
            searchCarSongs(mixed, "qawwali gaane chalao")
                .map { it.id },
        )
    }

    @Test fun parseLiftsFirstSectionHintOnly() {
        val parsed = parseCarQuery("play naat mustafa naat")
        assertEquals(ContentCategory.NAAT, parsed.category)
        assertEquals(listOf("mustafa", "naat"), parsed.tokens)
    }

    @Test fun normalizeFoldsPunctuationAndScriptVariants() {
        assertEquals("nusrat fateh ali", normalizeCarText("Nusrat-Fateh, Ali!"))
        assertEquals(
            normalizeCarText("نعت شریف"),
            normalizeCarText("نعت شريف"),
        )
    }
}
