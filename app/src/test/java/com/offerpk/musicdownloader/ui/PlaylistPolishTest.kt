package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistPolishTest {

    private fun song(
        id: Long,
        title: String = "Song $id",
        uploader: String = "Artist $id",
        durationSec: Long = 180L,
        thumbnailPath: String? = "/covers/$id.jpg",
        dateAdded: Long = id * 1000L,
        category: String = "SONGS",
    ) = Song(
        id = id,
        videoId = "vid$id",
        title = title,
        uploader = uploader,
        durationSec = durationSec,
        filePath = "/music/private-$id.mp3",
        thumbnailPath = thumbnailPath,
        dateAdded = dateAdded,
        category = category,
    )

    @Test
    fun totalDurationSumsAndClampsNegatives() {
        val songs = listOf(
            song(1, durationSec = 200),
            song(2, durationSec = -50),
            song(3, durationSec = 65),
        )
        assertEquals(265L, PlaylistPolish.totalDurationSec(songs))
        assertEquals(0L, PlaylistPolish.totalDurationSec(emptyList()))
    }

    @Test
    fun formatTotalDurationUnderAndOverAnHour() {
        assertEquals("0:00", PlaylistPolish.formatTotalDuration(0))
        assertEquals("3:45", PlaylistPolish.formatTotalDuration(225))
        assertEquals("59:59", PlaylistPolish.formatTotalDuration(3599))
        assertEquals("1:00:00", PlaylistPolish.formatTotalDuration(3600))
        assertEquals("2:03:04", PlaylistPolish.formatTotalDuration(7384))
        assertEquals("0:00", PlaylistPolish.formatTotalDuration(-10))
    }

    @Test
    fun coverPathsAreDistinctOrderedAndCapped() {
        val songs = listOf(
            song(1, thumbnailPath = "/a.jpg"),
            song(2, thumbnailPath = null),
            song(3, thumbnailPath = "/a.jpg"),
            song(4, thumbnailPath = "  "),
            song(5, thumbnailPath = "/b.jpg"),
            song(6, thumbnailPath = "/c.jpg"),
            song(7, thumbnailPath = "/d.jpg"),
            song(8, thumbnailPath = "/e.jpg"),
        )
        assertEquals(
            listOf("/a.jpg", "/b.jpg", "/c.jpg", "/d.jpg"),
            PlaylistPolish.coverThumbnailPaths(songs),
        )
        assertEquals(
            emptyList<String>(),
            PlaylistPolish.coverThumbnailPaths(listOf(song(1, thumbnailPath = null))),
        )
    }

    @Test
    fun coverPathsFromConcatSplitsAndCleans() {
        val joined = listOf("/a.jpg", "/b.jpg", "/a.jpg", "", "/c.jpg", "/d.jpg", "/e.jpg")
            .joinToString(PlaylistPolish.COVER_SEPARATOR.toString())
        assertEquals(
            listOf("/a.jpg", "/b.jpg", "/c.jpg", "/d.jpg"),
            PlaylistPolish.coverPathsFromConcat(joined),
        )
        assertEquals(emptyList<String>(), PlaylistPolish.coverPathsFromConcat(null))
        assertEquals(emptyList<String>(), PlaylistPolish.coverPathsFromConcat(""))
    }

    @Test
    fun sortOptionsReorderWithoutDroppingMixedCategories() {
        // Intentional custom playlist: Songs + Naat + Qawwali together.
        val songs = listOf(
            song(1, title = "beta", uploader = "Zed", durationSec = 300, category = "NAAT"),
            song(2, title = "Alpha", uploader = "amy", durationSec = 100, category = "SONGS"),
            song(3, title = "gamma", uploader = "Amy", durationSec = 200, category = "QAWWALI"),
        )
        assertEquals(listOf(1L, 2L, 3L), ids(PlaylistPolish.sortSongs(songs, PlaylistSort.CUSTOM)))
        assertEquals(listOf(2L, 1L, 3L), ids(PlaylistPolish.sortSongs(songs, PlaylistSort.TITLE)))
        assertEquals(listOf(2L, 3L, 1L), ids(PlaylistPolish.sortSongs(songs, PlaylistSort.ARTIST)))
        assertEquals(listOf(3L, 2L, 1L), ids(PlaylistPolish.sortSongs(songs, PlaylistSort.NEWEST)))
        assertEquals(listOf(2L, 3L, 1L), ids(PlaylistPolish.sortSongs(songs, PlaylistSort.DURATION)))
        for (sort in PlaylistSort.entries) {
            assertEquals(
                "sort $sort must keep every member",
                setOf(1L, 2L, 3L),
                PlaylistPolish.sortSongs(songs, sort).map { it.id }.toSet(),
            )
        }
    }

    @Test
    fun duplicateGuardSkipsExistingAndBatchRepeats() {
        val candidates = listOf(song(2), song(5), song(5), song(7), song(2))
        val result = PlaylistPolish.partitionNewSongs(setOf(2L, 9L), candidates)
        assertEquals(listOf(5L, 7L), ids(result.toAdd))
        assertEquals(3, result.skippedDuplicates)

        val allNew = PlaylistPolish.partitionNewSongs(emptySet(), listOf(song(1), song(2)))
        assertEquals(listOf(1L, 2L), ids(allNew.toAdd))
        assertEquals(0, allNew.skippedDuplicates)
    }

    @Test
    fun exportTextListsNumberedSongsWithoutFilePaths() {
        val songs = listOf(
            song(1, title = "First", uploader = "Singer A", durationSec = 225),
            song(2, title = "Second", uploader = "", durationSec = 3600),
        )
        val text = PlaylistPolish.exportText("  Driving  ", songs)
        assertTrue(text.startsWith("Driving\n2 songs • 1:03:45"))
        assertTrue(text.contains("1. First — Singer A (3:45)"))
        assertTrue(text.contains("2. Second (1:00:00)"))
        assertFalse("export must not leak on-phone paths", text.contains("/music/"))
        assertFalse(text.contains("private-"))
    }

    @Test
    fun exportTextHandlesEmptyAndBlankFields() {
        assertEquals(
            "Playlist\n0 songs • 0:00",
            PlaylistPolish.exportText(" ", emptyList()),
        )
        val text = PlaylistPolish.exportText(
            "Mix",
            listOf(song(1, title = " ", uploader = " ", durationSec = 61)),
        )
        assertTrue(text.contains("1. Unknown title (1:01)"))
    }

    private fun ids(songs: List<Song>): List<Long> = songs.map { it.id }
}
