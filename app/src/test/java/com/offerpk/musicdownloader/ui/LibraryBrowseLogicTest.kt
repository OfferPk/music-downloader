package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Artist/album/genre browsing (v3.18): variants merge, the
 * unknown group is honest and last, search narrows groups,
 * and a group's songs never leave their section.
 */
class LibraryBrowseLogicTest {

    private fun song(
        id: Long,
        title: String = "Song $id",
        uploader: String = "Artist",
        category: String = "SONGS",
        album: String? = null,
        genre: String? = null,
        favourite: Boolean = false,
        durationSec: Long = 180,
    ) = Song(
        id = id,
        videoId = "video$id",
        title = title,
        uploader = uploader,
        durationSec = durationSec,
        filePath = "/tmp/$id.mp3",
        thumbnailPath = null,
        isFavourite = favourite,
        dateAdded = id,
        category = category,
        album = album,
        genre = genre,
    )

    @Test fun artistVariantsMergeIntoOneGroup() {
        val base = listOf(
            song(3, uploader = "atif aslam"),
            song(2, uploader = "Atif Aslam", favourite = true),
            song(1, uploader = "Atif Aslam"),
            song(4, uploader = "Bilal Khan"),
        )
        val groups = LibraryBrowseLogic.groups(
            base, LibraryBrowseDimension.ARTIST,
        )
        assertEquals(2, groups.size)
        val atif = groups.first { it.key == "atif aslam" }
        assertEquals("Atif Aslam", atif.label)
        assertEquals(3, atif.songCount)
        assertEquals(1, atif.favouriteCount)
        assertEquals(540L, atif.totalDurationSec)
    }

    @Test fun urduAndArabicArtistSpellingsMerge() {
        val base = listOf(
            song(2, uploader = "علی ظفر"),
            // Same name with Arabic ي.
            song(1, uploader = "علي ظفر"),
        )
        val groups = LibraryBrowseLogic.groups(
            base, LibraryBrowseDimension.ARTIST,
        )
        assertEquals(1, groups.size)
        assertEquals(2, groups[0].songCount)
    }

    @Test fun unknownAlbumAndGenreGroupLast() {
        val base = listOf(
            song(1, album = null, genre = "  "),
            song(2, album = "Coke Studio", genre = "Sufi"),
            song(3, album = "", genre = null),
        )
        val albums = LibraryBrowseLogic.groups(
            base, LibraryBrowseDimension.ALBUM,
        )
        assertEquals(2, albums.size)
        assertEquals("Coke Studio", albums[0].label)
        assertTrue(albums[1].isUnknown)
        assertEquals("", albums[1].label)
        assertEquals(2, albums[1].songCount)

        val genres = LibraryBrowseLogic.groups(
            base, LibraryBrowseDimension.GENRE,
        )
        assertEquals(listOf("Sufi", ""), genres.map { it.label })
        assertEquals(2, genres[1].songCount)
    }

    @Test fun groupsSortedByNameUnknownLast() {
        val base = listOf(
            song(1, uploader = "Zara"),
            song(2, uploader = ""),
            song(3, uploader = "atif"),
            song(4, uploader = "Bilal"),
        )
        val groups = LibraryBrowseLogic.groups(
            base, LibraryBrowseDimension.ARTIST,
        )
        assertEquals(
            listOf("atif", "Bilal", "Zara", ""),
            groups.map { it.label },
        )
    }

    @Test fun groupSearchNarrowsByEitherScript() {
        val base = listOf(
            song(1, uploader = "علی ظفر"),
            song(2, uploader = "Atif Aslam"),
        )
        val groups = LibraryBrowseLogic.groups(
            base, LibraryBrowseDimension.ARTIST,
        )
        // Arabic ي query finds the Urdu-spelled artist group.
        assertEquals(
            listOf("علی ظفر"),
            LibraryBrowseLogic.filterGroups(groups, "علي")
                .map { it.label },
        )
        assertEquals(
            listOf("Atif Aslam"),
            LibraryBrowseLogic.filterGroups(groups, "aslam atif")
                .map { it.label },
        )
        assertEquals(groups, LibraryBrowseLogic.filterGroups(groups, " "))
        assertTrue(
            LibraryBrowseLogic.filterGroups(groups, "nobody").isEmpty(),
        )
    }

    @Test fun songsInGroupStayInSectionAndSort() {
        val mixed = listOf(
            song(4, title = "B Song", uploader = "Atif Aslam"),
            song(3, title = "Naat One", uploader = "Atif Aslam",
                category = "NAAT"),
            song(2, title = "A Song", uploader = "atif aslam"),
            song(1, title = "Other", uploader = "Bilal"),
        )
        val base = LibraryListLogic.inCategory(mixed, "SONGS")
        val newest = LibraryBrowseLogic.songsInGroup(
            base, LibraryBrowseDimension.ARTIST, "atif aslam",
            "", LibrarySort.NEWEST,
        )
        assertEquals(listOf(4L, 2L), newest.map { it.id })
        assertTrue(newest.all { it.category == "SONGS" })
        val byTitle = LibraryBrowseLogic.songsInGroup(
            base, LibraryBrowseDimension.ARTIST, "atif aslam",
            "", LibrarySort.TITLE,
        )
        assertEquals(listOf(2L, 4L), byTitle.map { it.id })
        // Search inside the group still applies.
        val searched = LibraryBrowseLogic.songsInGroup(
            base, LibraryBrowseDimension.ARTIST, "atif aslam",
            "b song", LibrarySort.NEWEST,
        )
        assertEquals(listOf(4L), searched.map { it.id })
    }

    @Test fun unknownGroupSongsAreTheUnsetOnes() {
        val base = listOf(
            song(2, album = null),
            song(1, album = "Album One"),
        )
        val unknown = LibraryBrowseLogic.songsInGroup(
            base, LibraryBrowseDimension.ALBUM, "",
            "", LibrarySort.NEWEST,
        )
        assertEquals(listOf(2L), unknown.map { it.id })
    }

    @Test fun emptyLibraryHasNoGroups() {
        assertTrue(
            LibraryBrowseLogic.groups(
                emptyList(), LibraryBrowseDimension.GENRE,
            ).isEmpty(),
        )
    }

    @Test fun largeLibraryGrouping() {
        val large = (1L..5_000L).map { id ->
            song(id, uploader = "Artist ${id % 50}", album = "Album ${id % 10}")
        }
        val artists = LibraryBrowseLogic.groups(
            large, LibraryBrowseDimension.ARTIST,
        )
        assertEquals(50, artists.size)
        assertEquals(5_000, artists.sumOf { it.songCount })
        val albums = LibraryBrowseLogic.groups(
            large, LibraryBrowseDimension.ALBUM,
        )
        assertEquals(10, albums.size)
        assertTrue(albums.all { it.songCount == 500 })
    }
}
