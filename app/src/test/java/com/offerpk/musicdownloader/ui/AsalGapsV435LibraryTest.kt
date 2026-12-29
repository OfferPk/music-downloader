package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.35 library gaps: playlist sort parity with unknown
 * values last, playlist-detail search, badge-number
 * search, per-tab Smart/Libraries search rules, Browse
 * group sorts, new song sorts, and match highlighting.
 * Pure logic — the fields, chips and row paint are UI
 * wiring over these rules.
 */
class AsalGapsV435LibraryTest {

    private fun song(
        id: Long,
        title: String = "Song $id",
        uploader: String = "Artist $id",
        category: String = "SONGS",
        durationSec: Long = 180L,
        dateAdded: Long = id * 1000L,
        playCount: Int = 0,
        lastPlayedAt: Long? = null,
        album: String? = null,
        releaseYear: Int? = null,
        genre: String? = null,
        favourite: Boolean = false,
    ) = Song(
        id = id,
        videoId = "video$id",
        title = title,
        uploader = uploader,
        durationSec = durationSec,
        filePath = "/tmp/$id.mp3",
        thumbnailPath = null,
        isFavourite = favourite,
        dateAdded = dateAdded,
        category = category,
        playCount = playCount,
        lastPlayedAt = lastPlayedAt,
        album = album,
        releaseYear = releaseYear,
        genre = genre,
    )

    private fun ids(songs: List<Song>) = songs.map { it.id }

    // ---- 1. Playlist sort parity, unknown last ----

    @Test fun playlistDurationUnknownLast() {
        val songs = listOf(
            song(1, durationSec = 0),
            song(2, durationSec = 300),
            song(3, durationSec = -5),
            song(4, durationSec = 60),
        )
        val sorted = PlaylistPolish.sortSongs(
            songs, PlaylistSort.DURATION,
        )
        // Shortest real first; both unknowns at the end.
        assertEquals(listOf(4L, 2L), ids(sorted).take(2))
        assertEquals(setOf(1L, 3L), ids(sorted).drop(2).toSet())
    }

    @Test fun playlistMostAndRecentlyPlayedParity() {
        val songs = listOf(
            song(1, playCount = 2, lastPlayedAt = 900),
            song(2, playCount = 9, lastPlayedAt = 100),
            song(3, playCount = 9, lastPlayedAt = 500),
            song(4, playCount = 0, lastPlayedAt = null),
        )
        assertEquals(
            listOf(3L, 2L, 1L, 4L),
            ids(
                PlaylistPolish.sortSongs(
                    songs, PlaylistSort.MOST_PLAYED,
                ),
            ),
        )
        assertEquals(
            listOf(1L, 3L, 2L, 4L),
            ids(
                PlaylistPolish.sortSongs(
                    songs, PlaylistSort.RECENTLY_PLAYED,
                ),
            ),
        )
    }

    @Test fun playlistOldestAndLongestUnknownLast() {
        val songs = listOf(
            song(1, dateAdded = 0, durationSec = 0),
            song(2, dateAdded = 500, durationSec = 600),
            song(3, dateAdded = 100, durationSec = 60),
        )
        assertEquals(
            listOf(3L, 2L, 1L),
            ids(
                PlaylistPolish.sortSongs(
                    songs, PlaylistSort.OLDEST,
                ),
            ),
        )
        assertEquals(
            listOf(2L, 3L, 1L),
            ids(
                PlaylistPolish.sortSongs(
                    songs, PlaylistSort.LONGEST,
                ),
            ),
        )
    }

    @Test fun playlistCustomOrderUntouched() {
        val songs = listOf(song(3), song(1), song(2))
        assertEquals(
            listOf(3L, 1L, 2L),
            ids(
                PlaylistPolish.sortSongs(
                    songs, PlaylistSort.CUSTOM,
                ),
            ),
        )
    }

    // ---- 2. Playlist-detail search ----

    @Test fun playlistSearchReusesLibraryMatching() {
        val songs = listOf(
            song(1, "Dil Se", "Atif Aslam"),
            song(2, "دل نشین", "Nusrat"),
            song(3, "Other", "Someone"),
        )
        // Roman query finds the Urdu title (alias), word
        // order across fields works, blank keeps all in
        // the sorted order given.
        assertEquals(
            listOf(1L, 2L),
            ids(PlaylistPolish.searchSongs(songs, "dil")),
        )
        assertEquals(
            listOf(1L),
            ids(PlaylistPolish.searchSongs(songs, "atif dil")),
        )
        assertEquals(
            listOf(1L, 2L, 3L),
            ids(PlaylistPolish.searchSongs(songs, "  ")),
        )
        assertTrue(
            PlaylistPolish.searchSongs(songs, "nope").isEmpty(),
        )
    }

    // ---- 3. Badge-number search ----

    // Newest first, as the DAO returns; badges run
    // oldest=1 .. newest=N inside the category.
    private val numberedBase = (5 downTo 1).map {
        song(it.toLong(), "Plain", "Singer")
    }
    private val numbers = (1..5).associate { it.toLong() to it }

    @Test fun numberSearchUnionsBadgeWithText() {
        val base = listOf(
            song(5, "Five Alive"),
            song(4, "Track 5 Remix"),
            song(3, "Plain"),
            song(2, "Plain Two"),
            song(1, "Plain One"),
        )
        val shown = LibraryListLogic.searchAndSort(
            base, "5", LibrarySort.NEWEST, numbers,
        )
        // Badge 5 first (relevance top), then the text hit.
        assertEquals(listOf(5L, 4L), ids(shown))
    }

    @Test fun numberSearchBadgeOnlyAndUrduDigits() {
        val shown = LibraryListLogic.searchAndSort(
            numberedBase, "۳", LibrarySort.NEWEST, numbers,
        )
        assertEquals(listOf(3L), ids(shown))
        // No numbers map (old callers): text only, no badge.
        assertTrue(
            LibraryListLogic.searchAndSort(
                numberedBase, "3", LibrarySort.NEWEST,
            ).isEmpty(),
        )
    }

    @Test fun numberSearchExplicitSortKeepsItsOrder() {
        val base = listOf(
            song(5, "Zebra", playCount = 1),
            song(4, "Track 5", playCount = 50),
            song(3, "Apple", playCount = 9),
        )
        // MOST_PLAYED order stands; badge song included,
        // not promoted.
        assertEquals(
            listOf(4L, 5L),
            ids(
                LibraryListLogic.searchAndSort(
                    base, "5", LibrarySort.MOST_PLAYED, numbers,
                ),
            ),
        )
        assertEquals(
            listOf(4L, 5L),
            ids(
                LibraryListLogic.searchAndSort(
                    base, "5", LibrarySort.TITLE, numbers,
                ),
            ),
        )
    }

    @Test fun multiTokenNumberIsNotBadgeSearch() {
        val base = listOf(
            song(5, "Dil Se", "Singer"),
            song(4, "Dil 5", "Singer"),
            song(3, "Other", "Singer"),
        )
        assertEquals(
            listOf(4L),
            ids(
                LibraryListLogic.searchAndSort(
                    base, "dil 5", LibrarySort.NEWEST, numbers,
                ),
            ),
        )
        assertEquals(
            null,
            LibraryListLogic.badgeNumberQuery(
                listOf("dil", "5"),
            ),
        )
        assertEquals(
            7,
            LibraryListLogic.badgeNumberQuery(listOf("007")),
        )
    }

    @Test fun numberSearchStaysInCategoryBase() {
        // Same badge exists in Naat; the Songs-scoped base
        // can only return the Songs one.
        val all = listOf(
            song(11, category = "NAAT", dateAdded = 5000),
            song(5, category = "SONGS", dateAdded = 5000),
        )
        val allNumbers = LibraryListLogic.numbersBySongId(
            (1..5).map { song(it.toLong()) } +
                (7..11).map {
                    song(it.toLong(), category = "NAAT")
                },
        )
        val songsBase = LibraryListLogic.inCategory(all, "SONGS")
        assertEquals(
            listOf(5L),
            ids(
                LibraryListLogic.searchAndSort(
                    songsBase, "5", LibrarySort.NEWEST,
                    allNumbers,
                ),
            ),
        )
    }

    // ---- 4. Smart / Libraries tab search ----

    @Test fun smartFilterKeepsCollectionOrder() {
        // Collection order = most played, not newest.
        val collection = listOf(
            song(3, "Dil A", playCount = 30),
            song(1, "Dil B", playCount = 20),
            song(2, "Other", playCount = 10),
        )
        assertEquals(
            listOf(3L, 1L),
            ids(
                LibraryListLogic.filterByQuery(
                    collection, "dil", numbers,
                ),
            ),
        )
        // Blank keeps the whole collection untouched.
        assertEquals(
            listOf(3L, 1L, 2L),
            ids(
                LibraryListLogic.filterByQuery(
                    collection, "", numbers,
                ),
            ),
        )
    }

    @Test fun librariesNameSearchUrduAware() {
        val names = listOf("Dil Walay", "دل والے", "Road Trip")
        assertEquals(
            listOf("Dil Walay", "دل والے"),
            LibraryListLogic.filterByName(names, "dil") { it },
        )
        assertEquals(
            names,
            LibraryListLogic.filterByName(names, " ") { it },
        )
        assertTrue(
            LibraryListLogic.filterByName(names, "xyz") { it }
                .isEmpty(),
        )
    }

    @Test fun backClearsOnlyVisibleTabSearch() {
        fun resolve(
            tab: LibrarySearchTab,
            selection: Boolean = false,
            groupOpen: Boolean = false,
        ) = LibraryBackPolicy.resolve(
            selectionMode = selection,
            selectionVisible = true,
            browseGroupOpen = groupOpen,
            browseVisible = tab == LibrarySearchTab.SONGS,
            searchQuery = "dil",
            searchVisible = true,
            searchTab = tab,
            smartQuery = "dil",
            librariesQuery = "dil",
        )
        assertEquals(
            LibraryBackAction.CLEAR_SEARCH,
            resolve(LibrarySearchTab.SONGS),
        )
        assertEquals(
            LibraryBackAction.CLEAR_SMART_SEARCH,
            resolve(LibrarySearchTab.SMART),
        )
        assertEquals(
            LibraryBackAction.CLEAR_LIBRARIES_SEARCH,
            resolve(LibrarySearchTab.LIBRARIES),
        )
        assertEquals(
            LibraryBackAction.NONE,
            resolve(LibrarySearchTab.NONE),
        )
        // Selection and open browse group still win first.
        assertEquals(
            LibraryBackAction.CLEAR_SELECTION,
            resolve(LibrarySearchTab.SMART, selection = true),
        )
        assertEquals(
            LibraryBackAction.CLOSE_BROWSE_GROUP,
            resolve(LibrarySearchTab.SONGS, groupOpen = true),
        )
    }

    // ---- 5. Browse group sort + new song sorts ----

    private val browseBase = listOf(
        song(1, uploader = "Beta", durationSec = 100,
            favourite = true),
        song(2, uploader = "Beta", durationSec = 100,
            favourite = true),
        song(3, uploader = "Alpha", durationSec = 900),
        song(4, uploader = "", durationSec = 5000,
            favourite = true),
        song(5, uploader = "Gamma", durationSec = 50,
            favourite = true),
        song(6, uploader = "Gamma", durationSec = 50),
        song(7, uploader = "Gamma", durationSec = 50),
    )

    @Test fun browseGroupSortNameDefaultUnknownLast() {
        val groups = LibraryBrowseLogic.groups(
            browseBase, LibraryBrowseDimension.ARTIST,
        )
        assertEquals(
            listOf("Alpha", "Beta", "Gamma", ""),
            groups.map { it.label },
        )
    }

    @Test fun browseGroupSortMostSongsLongestFavourites() {
        fun labels(sort: LibraryBrowseGroupSort) =
            LibraryBrowseLogic.groups(
                browseBase, LibraryBrowseDimension.ARTIST, sort,
            ).map { it.label }
        // Unknown (1 song, longest, favourite) last always.
        assertEquals(
            listOf("Gamma", "Beta", "Alpha", ""),
            labels(LibraryBrowseGroupSort.MOST_SONGS),
        )
        assertEquals(
            listOf("Alpha", "Beta", "Gamma", ""),
            labels(LibraryBrowseGroupSort.LONGEST_TOTAL),
        )
        assertEquals(
            listOf("Beta", "Gamma", "Alpha", ""),
            labels(LibraryBrowseGroupSort.MOST_FAVOURITES),
        )
    }

    @Test fun browseYearNameSortNewestFirstUnknownLast() {
        val base = listOf(
            song(1, releaseYear = 2001),
            song(2, releaseYear = 2024),
            song(3, releaseYear = null),
            song(4, releaseYear = 0),
        )
        val groups = LibraryBrowseLogic.groups(
            base, LibraryBrowseDimension.YEAR,
        )
        assertEquals(
            listOf("2024", "2001", ""),
            groups.map { it.label },
        )
    }

    @Test fun songSortAlbumYearFavouritesUnknownLast() {
        val base = listOf(
            song(1, "A", album = null, releaseYear = null,
                dateAdded = 50),
            song(2, "B", album = "Zoo", releaseYear = 2001,
                favourite = true, dateAdded = 100),
            song(3, "C", album = "apple", releaseYear = 2024,
                dateAdded = 300),
            song(4, "D", album = "  ", releaseYear = 0,
                favourite = true, dateAdded = 200),
        )
        assertEquals(
            listOf(3L, 2L),
            ids(
                LibraryListLogic.searchAndSort(
                    base, "", LibrarySort.ALBUM,
                ),
            ).take(2),
        )
        assertEquals(
            listOf(3L, 2L),
            ids(
                LibraryListLogic.searchAndSort(
                    base, "", LibrarySort.YEAR,
                ),
            ).take(2),
        )
        // Favourites first (newest inside), then the rest.
        assertEquals(
            listOf(4L, 2L, 3L, 1L),
            ids(
                LibraryListLogic.searchAndSort(
                    base, "", LibrarySort.FAVOURITES_FIRST,
                ),
            ),
        )
        // Playlist parity for the same three.
        assertEquals(
            listOf(4L, 2L, 3L, 1L),
            ids(
                PlaylistPolish.sortSongs(
                    base, PlaylistSort.FAVOURITES_FIRST,
                ),
            ),
        )
    }

    @Test fun browseNumberSearchKeepsBadgeGroup() {
        val base = listOf(
            song(5, "Plain", uploader = "Beta"),
            song(4, "Plain", uploader = "Alpha"),
        )
        val groups = LibraryBrowseLogic.groups(
            base, LibraryBrowseDimension.ARTIST,
        )
        val visible = LibraryBrowseLogic.filterGroups(
            groups, "5", base,
            LibraryBrowseDimension.ARTIST, numbers,
        )
        assertEquals(listOf("Beta"), visible.map { it.label })
    }

    // ---- 6. Match highlight ----

    private fun ranges(text: String, query: String) =
        LibrarySearchText.highlightRanges(text, query)
            .map { it.start to it.endExclusive }

    @Test fun highlightDirectSubstringOnly() {
        // Ordinary word: only the matched letters.
        assertEquals(
            listOf(1 to 5),
            ranges("Aslam Khan", "slam"),
        )
        // Alias word same script: prefix only.
        assertEquals(
            listOf(0 to 3),
            ranges("Dilbar", "dil"),
        )
    }

    @Test fun highlightCrossScriptAliasWholeWord() {
        // Roman query over Urdu title, and the reverse:
        // no shared letters, so the whole word paints.
        assertEquals(
            listOf(0 to 4),
            ranges("دلبر جان", "dil"),
        )
        assertEquals(
            listOf(0 to 6),
            ranges("Dilbar Jaan", "دل"),
        )
    }

    @Test fun highlightPhoneticWholeWord() {
        assertEquals(
            listOf(0 to 6),
            ranges("Kasida Sharif", "qasida"),
        )
        // A direct hit in the same text wins; phonetic
        // does not also paint its lookalike.
        assertEquals(
            listOf(7 to 13),
            ranges("Kasida Qasida", "qasida"),
        )
    }

    @Test fun highlightCompactJoinedSpan() {
        // Joined typing over spaced title paints across
        // the space; spaced query over joined title
        // merges into the whole word.
        assertEquals(
            listOf(0 to 6),
            ranges("Dil Se", "dilse"),
        )
        assertEquals(
            listOf(0 to 5),
            ranges("Dilse", "dil se"),
        )
        assertEquals(
            listOf(0 to 7),
            ranges("دل نشین", "دلنشین"),
        )
    }

    @Test fun highlightMapKeepsAiraabWithLetter() {
        // Title carries a kasra the query does not; the
        // span covers the marked letter, via the index map.
        val title = "دِل" // dal + kasra + lam
        assertEquals(
            listOf(0 to title.length),
            ranges(title, "دل"),
        )
        val mapped = LibrarySearchText.normalizeWithMap(title)
        assertEquals("دل", mapped.text)
        assertEquals(listOf(0, 2), mapped.indexMap)
        // normalize and normalizeWithMap never drift.
        assertEquals(
            LibrarySearchText.normalize("Café دل!"),
            LibrarySearchText.normalizeWithMap("Café دل!").text,
        )
    }

    @Test fun highlightMergeCapAndBlank() {
        assertTrue(ranges("Dil Se", "").isEmpty())
        assertTrue(ranges("Dil Se", "nope").isEmpty())
        // Repeated matches merge/cap instead of painting
        // the whole row span by span.
        val many = ranges(
            "na na na na na na na na na na na na na na na",
            "na",
        )
        assertEquals(
            LibrarySearchText.MAX_HIGHLIGHT_RANGES,
            many.size,
        )
        // Adjacent token spans merge into one.
        assertEquals(
            listOf(0 to 5),
            ranges("Dilse", "dil se"),
        )
    }
}
