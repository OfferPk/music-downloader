package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.ui.AiNavRouting
import com.offerpk.musicdownloader.ui.LibraryBrowseDimension
import com.offerpk.musicdownloader.ui.LibraryBrowseLogic
import com.offerpk.musicdownloader.ui.LibraryLandingKind
import com.offerpk.musicdownloader.ui.LibraryListLogic
import com.offerpk.musicdownloader.ui.LibrarySearchText
import com.offerpk.musicdownloader.ui.LibrarySort
import com.offerpk.musicdownloader.ui.SongInfoPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.33 asal gaps, UI slice: Song Info honesty,
 * Go-To-Artist landing, canonical artist grouping,
 * library-only fuzzy fallback, OLDEST / LONGEST sorts.
 * Pure logic only — no Android, no files, no playback.
 */
class AsalGapsV433UiTest {

    private fun song(
        id: Long,
        title: String = "Song $id",
        uploader: String = "Artist",
        category: String = "SONGS",
        album: String? = null,
        durationSec: Long = 180,
        dateAdded: Long = id * 1000,
        filePath: String = "/music/Songs/$id.mp3",
    ) = Song(
        id = id,
        videoId = "video$id",
        title = title,
        uploader = uploader,
        durationSec = durationSec,
        filePath = filePath,
        thumbnailPath = null,
        dateAdded = dateAdded,
        category = category,
        album = album,
    )

    // --- Artist grouping canonical ---------------------

    @Test fun channelSuffixVariantsShareOneArtistGroup() {
        val base = listOf(
            song(4, uploader = "Atif Aslam"),
            song(3, uploader = "Atif Aslam Official"),
            song(2, uploader = "Atif Aslam - Topic"),
            song(1, uploader = "Atif Aslam VEVO"),
        )
        val groups = LibraryBrowseLogic.groups(
            base, LibraryBrowseDimension.ARTIST,
        )
        assertEquals(1, groups.size)
        assertEquals("atif aslam", groups[0].key)
        assertEquals(4, groups[0].songCount)
        // Stored names are untouched; the label is an
        // original spelling from the group.
        assertTrue(
            groups[0].label in base.map { it.uploader },
        )
        assertEquals(
            "atif aslam",
            LibraryBrowseLogic.canonicalArtistKey(
                "atif aslam official topic",
            ),
        )
    }

    @Test fun soleSuffixWordIsANameNotUnknown() {
        assertEquals(
            "official",
            LibraryBrowseLogic.canonicalArtistKey("official"),
        )
        assertEquals(
            "vevo",
            LibraryBrowseLogic.canonicalArtistKey("vevo"),
        )
        val groups = LibraryBrowseLogic.groups(
            listOf(song(1, uploader = "Official")),
            LibraryBrowseDimension.ARTIST,
        )
        assertEquals(1, groups.size)
        assertFalse(groups[0].isUnknown)
    }

    @Test fun albumSuffixIsNotDropped() {
        val groups = LibraryBrowseLogic.groups(
            listOf(
                song(2, album = "Coke Studio Official"),
                song(1, album = "Coke Studio"),
            ),
            LibraryBrowseDimension.ALBUM,
        )
        assertEquals(2, groups.size)
    }

    @Test fun artistGroupLabelIsMostCommonSpelling() {
        val base = listOf(
            song(3, uploader = "Atif Aslam Official"),
            song(2, uploader = "Atif Aslam"),
            song(1, uploader = "Atif Aslam"),
        )
        val groups = LibraryBrowseLogic.groups(
            base, LibraryBrowseDimension.ARTIST,
        )
        assertEquals(1, groups.size)
        assertEquals("Atif Aslam", groups[0].label)
    }

    // --- Go-To-Artist landing --------------------------

    @Test fun artistLandingStaysInSongsOwnSection() {
        val naat = song(
            1, uploader = "Owais Raza Qadri Official",
            category = "NAAT",
        )
        val landing = AiNavRouting.artistLanding(naat)!!
        assertEquals(
            LibraryLandingKind.BROWSE_GROUP, landing.kind,
        )
        assertEquals(ContentCategory.NAAT, landing.section)
        assertEquals("BROWSE", landing.filterName)
        assertEquals("ARTIST", landing.browseDimensionName)
        assertEquals("owais raza qadri", landing.browseGroupKey)
        assertEquals(
            "Owais Raza Qadri Official",
            landing.browseGroupLabel,
        )
    }

    @Test fun artistLandingRefusesUnknownCategoryAndBlank() {
        assertNull(
            AiNavRouting.artistLanding(
                song(1, category = "PODCAST"),
            ),
        )
        assertNull(
            AiNavRouting.artistLanding(
                song(2, uploader = "  "),
            ),
        )
        assertFalse(
            SongInfoPolicy.canGoToArtist(
                song(3, category = ""),
            ),
        )
        assertTrue(
            SongInfoPolicy.goToArtistBlockedByCategory(
                song(4, category = "UNKNOWN"),
            ),
        )
        assertTrue(
            SongInfoPolicy.canGoToArtist(
                song(5, category = "QAWWALI"),
            ),
        )
    }

    @Test fun browseDimensionParseIsStrict() {
        assertEquals(
            LibraryBrowseDimension.ARTIST,
            AiNavRouting.parseBrowseDimension("ARTIST"),
        )
        assertEquals(
            LibraryBrowseDimension.YEAR,
            AiNavRouting.parseBrowseDimension("YEAR"),
        )
        assertNull(AiNavRouting.parseBrowseDimension("artist"))
        assertNull(AiNavRouting.parseBrowseDimension("BOGUS"))
        assertNull(AiNavRouting.parseBrowseDimension(null))
        assertNull(AiNavRouting.parseBrowseDimension(""))
    }

    // --- Fuzzy fallback (library/browse only) ----------

    @Test fun phoneticFoldRules() {
        assertEquals(
            "kasida", LibrarySearchText.phoneticFold("qasida"),
        )
        assertEquals(
            "sindagi", LibrarySearchText.phoneticFold("zindagi"),
        )
        assertEquals(
            "kasida", LibrarySearchText.phoneticFold("kasida"),
        )
        // Short, digit and Urdu-script tokens never fold.
        assertNull(LibrarySearchText.phoneticFold("zar"))
        assertNull(LibrarySearchText.phoneticFold("qari2"))
        assertNull(LibrarySearchText.phoneticFold("قصیدہ"))
    }

    @Test fun fuzzyFallbackFindsQkAndSzSpellings() {
        val base = listOf(
            song(2, title = "Kasida Burda"),
            song(1, title = "Zindagi Gulzar"),
        )
        val byQ = LibraryListLogic.searchAndSort(
            base, "qasida", LibrarySort.NEWEST,
        )
        assertEquals(listOf(2L), byQ.map { it.id })
        val byS = LibraryListLogic.searchAndSort(
            base, "sindagi", LibrarySort.NEWEST,
        )
        assertEquals(listOf(1L), byS.map { it.id })
    }

    @Test fun exactHitNeverWidensToFuzzy() {
        val base = listOf(
            song(2, title = "Kasida One"),
            song(1, title = "Qasida Two"),
        )
        val shown = LibraryListLogic.searchAndSort(
            base, "kasida", LibrarySort.NEWEST,
        )
        assertEquals(listOf(2L), shown.map { it.id })
    }

    @Test fun shortTokenGetsNoFuzzyFallback() {
        val base = listOf(song(1, title = "Sardar Ji"))
        val shown = LibraryListLogic.searchAndSort(
            base, "zar", LibrarySort.NEWEST,
        )
        assertTrue(shown.isEmpty())
    }

    @Test fun sharedMatchingIsUnchangedByFuzzy() {
        // Queue / radio / smart-playlist paths use these;
        // the phonetic fold must not leak into them.
        assertFalse(
            LibrarySearchText.matchesToken(
                "qasida", listOf("kasida"),
            ),
        )
        assertFalse(
            LibrarySearchText.matchesText(
                "Kasida Burda", "qasida",
            ),
        )
        assertFalse(
            LibrarySearchText.matches(
                song(1, title = "Kasida Burda"),
                listOf("qasida"),
            ),
        )
        // Browse-label fallback is explicit and separate.
        assertTrue(
            LibrarySearchText.matchesPhoneticText(
                "Kasida Singers", listOf("qasida"),
            ),
        )
    }

    // --- Sorts -----------------------------------------

    @Test fun oldestSortUnknownDateLast() {
        val base = listOf(
            song(3, dateAdded = 3000),
            song(2, dateAdded = 0),
            song(1, dateAdded = 1000),
            song(4, dateAdded = -5),
        )
        val shown = LibraryListLogic.searchAndSort(
            base, "", LibrarySort.OLDEST,
        )
        assertEquals(
            listOf(1L, 3L, 4L, 2L), shown.map { it.id },
        )
    }

    @Test fun longestSortUnknownDurationLast() {
        val base = listOf(
            song(3, title = "Beta", durationSec = 600),
            song(2, title = "Alpha", durationSec = 0),
            song(1, title = "Gamma", durationSec = 900),
            song(4, title = "Delta", durationSec = -1),
        )
        val shown = LibraryListLogic.searchAndSort(
            base, "", LibrarySort.LONGEST,
        )
        assertEquals(
            listOf(1L, 3L, 2L, 4L), shown.map { it.id },
        )
    }

    @Test fun sortParseFallbackStays() {
        assertEquals(
            LibrarySort.OLDEST, LibrarySort.parse("OLDEST"),
        )
        assertEquals(
            LibrarySort.LONGEST, LibrarySort.parse("LONGEST"),
        )
        assertEquals(
            LibrarySort.NEWEST, LibrarySort.parse("BOGUS"),
        )
        assertEquals(
            LibrarySort.NEWEST, LibrarySort.parse(null),
        )
    }

    // --- Song Info honesty -----------------------------

    @Test fun fileDisplayNeverFakesAPath() {
        assertEquals(
            "Songs/track.mp3",
            SongInfoPolicy.fileDisplay(
                "/storage/emulated/0/Music/Songs/track.mp3",
            ),
        )
        assertEquals(
            "track.mp3",
            SongInfoPolicy.fileDisplay("track.mp3"),
        )
        // content:// with only a numeric id: hidden.
        assertNull(
            SongInfoPolicy.fileDisplay(
                "content://media/external/audio/media/12345",
            ),
        )
        // content:// carrying a real encoded name: name only.
        assertEquals(
            "my song.mp3",
            SongInfoPolicy.fileDisplay(
                "content://com.android.externalstorage" +
                    ".documents/document/primary%3AMusic" +
                    "%2Fmy%20song.mp3",
            ),
        )
        assertNull(SongInfoPolicy.fileDisplay(""))
        assertNull(SongInfoPolicy.fileDisplay("   "))
    }

    @Test fun probedValuesOnlyWhenReallyProbed() {
        assertEquals(320, SongInfoPolicy.bitrateKbps(320_000))
        assertEquals(128, SongInfoPolicy.bitrateKbps(127_600))
        assertNull(SongInfoPolicy.bitrateKbps(null))
        assertNull(SongInfoPolicy.bitrateKbps(0))
        assertNull(SongInfoPolicy.bitrateKbps(-1))
        assertEquals(
            44100, SongInfoPolicy.sampleRateHz(44100),
        )
        assertNull(SongInfoPolicy.sampleRateHz(null))
        assertNull(SongInfoPolicy.sampleRateHz(0))
        assertEquals(
            "MP3", SongInfoPolicy.codecLabel("audio/mpeg"),
        )
        assertEquals(
            "AAC",
            SongInfoPolicy.codecLabel("audio/mp4a-latm"),
        )
        assertNull(SongInfoPolicy.codecLabel(null))
        assertNull(SongInfoPolicy.codecLabel(""))
        assertEquals(
            "M4A",
            SongInfoPolicy.formatLabel("/music/Songs/a.m4a"),
        )
        assertNull(
            SongInfoPolicy.formatLabel(
                "content://media/external/audio/media/99",
            ),
        )
    }
}
