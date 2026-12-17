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
