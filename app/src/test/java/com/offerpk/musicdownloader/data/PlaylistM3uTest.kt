package com.offerpk.musicdownloader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistM3uTest {

    private fun song(
        id: Long,
        title: String = "Song $id",
        uploader: String = "Artist $id",
        durationSec: Long = 180L,
        filePath: String = "/music/Songs/vid$id.mp3",
        category: String = "SONGS",
    ) = Song(
        id = id,
        videoId = "vid$id",
        title = title,
        uploader = uploader,
        durationSec = durationSec,
        filePath = filePath,
        thumbnailPath = null,
        dateAdded = id * 1000L,
        category = category,
    )

    @Test
    fun formatWritesExtendedM3uAndRoundTrips() {
        val songs = listOf(
            song(1, title = "Pehla Gaana", uploader = "Singer One", durationSec = 214),
            song(2, title = "Doosra", uploader = "", durationSec = -5),
        )
        val text = PlaylistM3u.format("Driving", songs)
        assertEquals(
            "#EXTM3U\n" +
                "#PLAYLIST:Driving\n" +
                "#EXTINF:214,Singer One - Pehla Gaana\n" +
                "/music/Songs/vid1.mp3\n" +
                "#EXTINF:0,Doosra\n" +
                "/music/Songs/vid2.mp3\n",
            text,
        )
        val parsed = PlaylistM3u.parse(text)
        assertEquals("Driving", parsed.playlistName)
        assertEquals(0, parsed.overflowCount)
        assertEquals(2, parsed.entries.size)
        assertEquals("Pehla Gaana", parsed.entries[0].title)
        assertEquals("Singer One", parsed.entries[0].artist)
        assertEquals(214L, parsed.entries[0].durationSec)
        assertEquals("/music/Songs/vid1.mp3", parsed.entries[0].path)
        assertEquals("Doosra", parsed.entries[1].title)
        assertEquals("", parsed.entries[1].artist)
    }

    @Test
    fun formatStripsNewlinesSoTitlesCannotBreakTheFile() {
        val text = PlaylistM3u.format(
            "My\nList",
            listOf(song(1, title = "A\nB", uploader = "X\rY")),
        )
        val parsed = PlaylistM3u.parse(text)
        assertEquals("My List", parsed.playlistName)
        assertEquals(1, parsed.entries.size)
        assertEquals("A B", parsed.entries[0].title)
    }

    @Test
    fun exportFileNameIsSafe() {
        assertEquals("Driving.m3u", PlaylistM3u.exportFileName("Driving"))
        assertEquals("a b c.m3u", PlaylistM3u.exportFileName("a/b:c"))
        assertEquals("playlist.m3u", PlaylistM3u.exportFileName("   "))
        assertEquals("playlist.m3u", PlaylistM3u.exportFileName("///"))
    }

    @Test
    fun parseHandlesBomCrlfCommentsAndPathOnlyEntries() {
        val text = "\uFEFF#EXTM3U\r\n" +
            "# a comment\r\n" +
            "\r\n" +
            "#EXTINF:-1,Some Artist - Some Title\r\n" +
            "Music\\some_file.mp3\r\n" +
            "/storage/emulated/0/Music/only_path_song.m4a\r\n" +
            "#EXTINF:99,No Path Song\r\n"
        val parsed = PlaylistM3u.parse(text)
        assertNull(parsed.playlistName)
        assertEquals(3, parsed.entries.size)
        assertEquals("Some Title", parsed.entries[0].title)
        assertEquals("Some Artist", parsed.entries[0].artist)
        assertEquals(0L, parsed.entries[0].durationSec)
        assertEquals("only path song", parsed.entries[1].title)
        assertEquals("", parsed.entries[1].artist)
        assertEquals("No Path Song", parsed.entries[2].title)
        assertEquals("", parsed.entries[2].path)
    }

    @Test
    fun parseCapsEntriesAndReportsOverflow() {
        val text = buildString {
            appendLine("#EXTM3U")
            repeat(PlaylistM3u.MAX_ENTRIES + 3) { appendLine("/music/$it.mp3") }
        }
        val parsed = PlaylistM3u.parse(text)
        assertEquals(PlaylistM3u.MAX_ENTRIES, parsed.entries.size)
        assertEquals(3, parsed.overflowCount)
    }

    @Test
    fun matchByExactPathWinsEvenWhenTitleDiffers() {
        val library = listOf(song(1, title = "Renamed In App"))
        val entries = listOf(
            PlaylistM3u.Entry("Old Title", "Old Artist", 10, "/music/Songs/vid1.mp3"),
        )
        val result = PlaylistM3u.match(entries, library)
        assertEquals(listOf(1L), result.matched.map { it.id })
        assertEquals(0, result.unmatchedCount)
    }

    @Test
    fun matchByUniqueFileNameNeedsTitleAgreement() {
        val library = listOf(
            song(1, title = "Mera Gaana", filePath = "/music/Songs/abc123.mp3"),
        )
        val agreeing = PlaylistM3u.match(
            listOf(
                PlaylistM3u.Entry(
                    "Mera Gaana", "Koi Aur", 10, "/other/phone/abc123.mp3",
                ),
            ),
            library,
        )
        assertEquals(listOf(1L), agreeing.matched.map { it.id })

        val contradicting = PlaylistM3u.match(
            listOf(
                PlaylistM3u.Entry(
                    "Bilkul Alag", "Koi Aur", 10, "/other/phone/abc123.mp3",
                ),
            ),
            library,
        )
        assertTrue(contradicting.matched.isEmpty())
        assertEquals(1, contradicting.unmatchedCount)
    }

    @Test
    fun matchByTitleAndArtistIsCaseAndPunctuationInsensitive() {
        val library = listOf(
            song(1, title = "Dil Diyan Gallan (Official)", uploader = "Atif Aslam"),
        )
        val result = PlaylistM3u.match(
            listOf(
                PlaylistM3u.Entry(
                    "dil diyan gallan official", "ATIF ASLAM", 0, "",
                ),
            ),
            library,
        )
        assertEquals(listOf(1L), result.matched.map { it.id })
    }

    @Test
    fun matchNeverFallsBackToSameTitleByAnotherArtist() {
        val library = listOf(song(1, title = "Salam", uploader = "Artist A"))
        val result = PlaylistM3u.match(
            listOf(PlaylistM3u.Entry("Salam", "Artist B", 0, "")),
            library,
        )
        assertTrue(result.matched.isEmpty())
        assertEquals(1, result.unmatchedCount)
        assertEquals(listOf("Artist B - Salam"), result.unmatchedTitles)
    }

    @Test
    fun matchTitleOnlyWhenArtistBlankAndTitleUnique() {
        val library = listOf(
            song(1, title = "Unique One"),
            song(2, title = "Same Name", uploader = "A"),
            song(3, title = "Same Name", uploader = "B"),
        )
        val result = PlaylistM3u.match(
            listOf(
                PlaylistM3u.Entry("Unique One", "", 0, ""),
                PlaylistM3u.Entry("Same Name", "", 0, ""),
            ),
            library,
        )
        assertEquals(listOf(1L), result.matched.map { it.id })
        assertEquals(1, result.unmatchedCount)
    }

    @Test
    fun matchSkipsDuplicatesAndKeepsOrderAndCategories() {
        val library = listOf(
            song(1, title = "Song One", category = "SONGS"),
            song(2, title = "Naat One", category = "NAAT"),
            song(3, title = "Qawwali One", category = "QAWWALI"),
        )
        val entries = listOf(
            PlaylistM3u.Entry("Qawwali One", "Artist 3", 0, ""),
            PlaylistM3u.Entry("Song One", "Artist 1", 0, ""),
            PlaylistM3u.Entry("Song One", "Artist 1", 0, ""),
            PlaylistM3u.Entry("Naat One", "Artist 2", 0, ""),
            PlaylistM3u.Entry("Missing", "Nobody", 0, ""),
        )
        val result = PlaylistM3u.match(entries, library, existingIds = setOf(2L))
        // M3U order kept; the repeated entry and the track already
        // in the playlist are duplicate skips; categories ride along
        // unchanged so section isolation is untouched.
        assertEquals(listOf(3L, 1L), result.matched.map { it.id })
        assertEquals(listOf("QAWWALI", "SONGS"), result.matched.map { it.category })
        assertEquals(2, result.duplicateCount)
        assertEquals(1, result.unmatchedCount)
        assertEquals(listOf("Nobody - Missing"), result.unmatchedTitles)
    }

    @Test
    fun matchReportsUnmatchedCountWithCappedTitles() {
        val entries = (1..8).map {
            PlaylistM3u.Entry("Missing $it", "", 0, "")
        }
        val result = PlaylistM3u.match(entries, emptyList())
        assertTrue(result.matched.isEmpty())
        assertEquals(8, result.unmatchedCount)
        assertEquals(
            PlaylistM3u.MAX_REPORTED_UNMATCHED,
            result.unmatchedTitles.size,
        )
    }
}
