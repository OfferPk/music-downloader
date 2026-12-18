package com.offerpk.musicdownloader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Smart playlist rules (v2.77): artist/album/genre/year/category/
 * favourite/play-count matching, preview, auto-update by
 * re-evaluation, and the hard section isolation — Songs, Naat and
 * Qawwali never mix, even under an ANY rule. Manual playlists are
 * a separate store; nothing here can touch them or any audio.
 */
class SmartPlaylistRulesTest {

    private fun song(
        id: Long,
        title: String = "Track $id",
        artist: String = "Artist",
        category: String = "SONGS",
        album: String? = null,
        genre: String? = null,
        year: Int? = null,
        favourite: Boolean = false,
        playCount: Int = 0,
        durationSec: Long = 180,
    ) = Song(
        id = id,
        videoId = "video$id",
        title = title,
        uploader = artist,
        durationSec = durationSec,
        filePath = "/tmp/$id.mp3",
        thumbnailPath = null,
        isFavourite = favourite,
        category = category,
        playCount = playCount,
        album = album,
        releaseYear = year,
        genre = genre,
    )

    private val library = listOf(
        song(
            1, "Alpha", artist = "Nusrat Fateh Ali Khan",
            album = "Live in London", genre = "Qawwali",
            year = 1995, favourite = true, playCount = 12,
        ),
        song(
            2, "Beta", artist = "nusrat fateh ali khan",
            album = "Studio Sessions", genre = "Sufi",
            year = 2001, playCount = 3,
        ),
        song(
            3, "Gamma", artist = "Other Singer",
            album = "Live in London", genre = "Pop",
            year = 1995, favourite = true, playCount = 0,
        ),
        song(4, "Delta", artist = "No Metadata"),
        song(
            5, "Naat One", artist = "Nusrat Fateh Ali Khan",
            category = "NAAT", genre = "Qawwali",
            year = 1995, favourite = true, playCount = 99,
        ),
        song(
            6, "Qawwali One", artist = "Nusrat Fateh Ali Khan",
            category = "QAWWALI", genre = "Qawwali",
            year = 1995, favourite = true, playCount = 99,
        ),
    )

    private fun ids(rules: SmartPlaylistRuleSet) =
        SmartPlaylistRules.preview(library, rules).songs.map { it.id }

    @Test fun artistRuleIsCaseInsensitiveContains() {
        assertEquals(
            listOf(1L, 2L),
            ids(SmartPlaylistRuleSet(artistContains = "NUSRAT")),
        )
        assertEquals(
            listOf(1L, 2L),
            ids(SmartPlaylistRuleSet(artistContains = "  fateh   ali ")),
        )
    }

    @Test fun albumAndGenreRulesSkipUnsetMetadata() {
        assertEquals(
            listOf(1L, 3L),
            ids(SmartPlaylistRuleSet(albumContains = "live in")),
        )
        assertEquals(
            listOf(1L),
            ids(SmartPlaylistRuleSet(genreContains = "qawwali")),
        )
        // Track 4 has no album/genre: it never matches those rules.
        assertFalse(
            SmartPlaylistRules.matches(
                library[3],
                SmartPlaylistRuleSet(albumContains = "a"),
            ),
        )
    }

    @Test fun yearRangeIsInclusiveAndSkipsUnknownYear() {
        assertEquals(
            listOf(1L, 3L),
            ids(SmartPlaylistRuleSet(yearFrom = 1995, yearTo = 1995)),
        )
        assertEquals(
            listOf(1L, 2L, 3L),
            ids(SmartPlaylistRuleSet(yearFrom = 1990)),
        )
        assertEquals(
            listOf(1L, 3L),
            ids(SmartPlaylistRuleSet(yearTo = 2000)),
        )
    }

    @Test fun reversedRangesAreSwappedNotEmpty() {
        val rules = SmartPlaylistRules.sanitize(
            SmartPlaylistRuleSet(
                yearFrom = 2001, yearTo = 1995,
                minPlayCount = 10, maxPlayCount = 3,
            ),
        )
        assertEquals(1995, rules.yearFrom)
        assertEquals(2001, rules.yearTo)
        assertEquals(3, rules.minPlayCount)
        assertEquals(10, rules.maxPlayCount)
    }

    @Test fun favouriteRules() {
        assertEquals(
            listOf(1L, 3L),
            ids(
                SmartPlaylistRuleSet(
                    favourite = SmartFavouriteRule.FAVOURITES_ONLY,
                ),
            ),
        )
        assertEquals(
            listOf(4L, 2L),
            ids(
                SmartPlaylistRuleSet(
                    favourite = SmartFavouriteRule.NOT_FAVOURITE,
                ),
            ),
        )
    }

    @Test fun playCountRange() {
        assertEquals(
            listOf(1L),
            ids(SmartPlaylistRuleSet(minPlayCount = 10)),
        )
        assertEquals(
            listOf(4L, 3L),
            ids(SmartPlaylistRuleSet(maxPlayCount = 0)),
        )
        assertEquals(
            listOf(2L),
            ids(
                SmartPlaylistRuleSet(
                    minPlayCount = 1, maxPlayCount = 5,
                ),
            ),
        )
    }

    @Test fun allRulesMustMatchUnderAll() {
        assertEquals(
            listOf(1L),
            ids(
                SmartPlaylistRuleSet(
                    artistContains = "nusrat",
                    genreContains = "qawwali",
                    favourite = SmartFavouriteRule.FAVOURITES_ONLY,
                    minPlayCount = 10,
                ),
            ),
        )
    }

    @Test fun anyRuleMatchesUnderAny() {
        assertEquals(
            listOf(1L, 3L),
            ids(
                SmartPlaylistRuleSet(
                    match = SmartRuleMatch.ANY,
                    albumContains = "live in london",
                    minPlayCount = 50,
                ),
            ),
        )
    }

    @Test fun categoryIsolationBeatsEveryOtherRule() {
        // Even ANY + a rule the Naat/Qawwali tracks satisfy cannot
        // pull another section into a Songs smart playlist.
        val songsRules = SmartPlaylistRuleSet(
            category = ContentCategory.SONGS,
            match = SmartRuleMatch.ANY,
            artistContains = "nusrat",
            minPlayCount = 50,
        )
        assertEquals(listOf(1L, 2L), ids(songsRules))
        assertEquals(
            listOf(5L),
            ids(songsRules.copy(category = ContentCategory.NAAT)),
        )
        assertEquals(
            listOf(6L),
            ids(songsRules.copy(category = ContentCategory.QAWWALI)),
        )
    }

    @Test fun previewCountsAndDuration() {
        val preview = SmartPlaylistRules.preview(
            library,
            SmartPlaylistRuleSet(artistContains = "nusrat"),
        )
        assertEquals(2, preview.count)
        assertEquals(360L, preview.totalDurationSec)
    }

    @Test fun evaluationAutoUpdatesWithTheLibrary() {
        val playlist = SmartPlaylist(
            id = "smart-1",
            name = "Nusrat favourites",
            rules = SmartPlaylistRuleSet(
                artistContains = "nusrat",
                favourite = SmartFavouriteRule.FAVOURITES_ONLY,
            ),
            createdAtMs = 1,
            updatedAtMs = 1,
        )
        assertEquals(
            listOf(1L),
            SmartPlaylistRules.evaluate(library, playlist)
                .map { it.id },
        )
        // Favouriting track 2 (or a new matching download) is
        // picked up on the next evaluation — no stored copy.
        val changed = library.map {
            if (it.id == 2L) it.copy(isFavourite = true) else it
        } + song(
            7, "New", artist = "Nusrat Fateh Ali Khan",
            favourite = true,
        )
        assertEquals(
            listOf(1L, 2L, 7L),
            SmartPlaylistRules.evaluate(changed, playlist)
                .map { it.id },
        )
        // A section move out also leaves the playlist at once.
        val moved = changed.map {
            if (it.id == 1L) it.copy(category = "NAAT") else it
        }
        assertEquals(
            listOf(2L, 7L),
            SmartPlaylistRules.evaluate(moved, playlist)
                .map { it.id },
        )
    }

    @Test fun saveUpdateDeleteOnlyTouchTheRuleList() {
        val first = SmartPlaylist(
            id = "smart-1", name = "One",
            rules = SmartPlaylistRuleSet(artistContains = "nusrat"),
            createdAtMs = 10, updatedAtMs = 10,
        )
        val saved = SmartPlaylistRules.save(emptyList(), first)
        assertEquals(listOf("smart-1"), saved.map { it.id })

        val edited = first.copy(
            name = "One edited",
            rules = SmartPlaylistRuleSet(genreContains = "pop"),
            createdAtMs = 999, updatedAtMs = 20,
        )
        val updated = SmartPlaylistRules.save(saved, edited)
        assertEquals(1, updated.size)
        assertEquals("One edited", updated[0].name)
        // Creation time survives an edit.
        assertEquals(10L, updated[0].createdAtMs)

        assertTrue(SmartPlaylistRules.delete(updated, "smart-1").isEmpty())
        // Deleting an unknown id changes nothing.
        assertEquals(
            updated,
            SmartPlaylistRules.delete(updated, "nope"),
        )
    }

    @Test fun rulelessOrNamelessPlaylistsAreNotSaved() {
        val ruleless = SmartPlaylist(
            id = "smart-x", name = "All songs",
            rules = SmartPlaylistRuleSet(),
            createdAtMs = 1, updatedAtMs = 1,
        )
        assertFalse(ruleless.rules.hasAnyRule)
        assertTrue(
            SmartPlaylistRules.save(emptyList(), ruleless).isEmpty(),
        )
        assertTrue(
            SmartPlaylistRules.save(
                emptyList(),
                ruleless.copy(
                    name = "  ",
                    rules = SmartPlaylistRuleSet(
                        artistContains = "nusrat",
                    ),
                ),
            ).isEmpty(),
        )
    }

    @Test fun inSectionListsOnlyThatSectionNewestFirst() {
        fun playlist(id: String, category: ContentCategory, at: Long) =
            SmartPlaylist(
                id = id, name = id,
                rules = SmartPlaylistRuleSet(
                    category = category,
                    minPlayCount = 1,
                ),
                createdAtMs = at, updatedAtMs = at,
            )
        val all = listOf(
            playlist("a", ContentCategory.SONGS, 100),
            playlist("b", ContentCategory.NAAT, 300),
            playlist("c", ContentCategory.SONGS, 200),
        )
        assertEquals(
            listOf("c", "a"),
            SmartPlaylistRules.inSection(all, ContentCategory.SONGS)
                .map { it.id },
        )
        assertEquals(
            listOf("b"),
            SmartPlaylistRules.inSection(all, ContentCategory.NAAT)
                .map { it.id },
        )
    }

    @Test fun encodeDecodeRoundTripsEveryField() {
        val original = listOf(
            SmartPlaylist(
                id = "smart-1",
                name = "Tabs\tand % signs\ninside",
                rules = SmartPlaylistRuleSet(
                    category = ContentCategory.QAWWALI,
                    match = SmartRuleMatch.ANY,
                    artistContains = "Nusrat",
                    albumContains = "Live",
                    genreContains = "Sufi",
                    yearFrom = 1990,
                    yearTo = 2000,
                    favourite = SmartFavouriteRule.NOT_FAVOURITE,
                    minPlayCount = 2,
                    maxPlayCount = 20,
                ),
                createdAtMs = 111,
                updatedAtMs = 222,
            ),
            SmartPlaylist(
                id = "smart-2",
                name = "Simple",
                rules = SmartPlaylistRuleSet(minPlayCount = 5),
                createdAtMs = 333,
                updatedAtMs = 444,
            ),
        )
        val decoded = SmartPlaylistRules.decode(
            SmartPlaylistRules.encode(original),
        )
        assertEquals(2, decoded.size)
        assertEquals(
            "Tabs and % signs inside",
            decoded[0].name,
        )
        assertEquals(original[0].rules, decoded[0].rules)
        assertEquals(111L, decoded[0].createdAtMs)
        assertEquals(original[1], decoded[1])
    }

    @Test fun corruptLinesAreSkippedNeverBroadened() {
        assertTrue(SmartPlaylistRules.decode(null).isEmpty())
        assertTrue(SmartPlaylistRules.decode("").isEmpty())
        assertTrue(SmartPlaylistRules.decode("garbage").isEmpty())
        // Unknown category: dropped, not read as Songs/all.
        val badCategory = listOf(
            "smart-9", "Bad", "PODCAST", "ALL", "nusrat",
            "", "", "", "", "ANY", "", "", "1", "1",
        ).joinToString("\t")
        assertTrue(SmartPlaylistRules.decode(badCategory).isEmpty())
    }

    @Test fun sanitizeClampsAndCaps() {
        val rules = SmartPlaylistRules.sanitize(
            SmartPlaylistRuleSet(
                yearFrom = 1200, yearTo = 9999,
                minPlayCount = -5,
            ),
        )
        assertEquals(1900, rules.yearFrom)
        assertEquals(2100, rules.yearTo)
        assertEquals(0, rules.minPlayCount)
        val many = (1..60).map {
            SmartPlaylist(
                id = "smart-$it", name = "P$it",
                rules = SmartPlaylistRuleSet(minPlayCount = 1),
                createdAtMs = it.toLong(),
                updatedAtMs = it.toLong(),
            )
        }
        assertEquals(
            SmartPlaylistRules.MAX_PLAYLISTS,
            SmartPlaylistRules.sanitize(many).size,
        )
    }
}
