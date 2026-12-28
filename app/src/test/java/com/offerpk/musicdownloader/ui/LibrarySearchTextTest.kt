package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Urdu-script library search (v3.17): letter variants, airaab,
 * tatweel, ZWNJ, Urdu digits and word order must not hide a
 * song that is in the library, and sections never mix.
 * Variant characters use exact Arabic/Urdu code points.
 */
class LibrarySearchTextTest {

    private fun song(
        id: Long,
        title: String,
        uploader: String = "Artist",
        category: String = "SONGS",
        album: String? = null,
        genre: String? = null,
        releaseYear: Int? = null,
    ) = Song(
        id = id,
        videoId = "video$id",
        title = title,
        uploader = uploader,
        durationSec = 180,
        filePath = "/tmp/$id.mp3",
        thumbnailPath = null,
        dateAdded = id,
        category = category,
        album = album,
        genre = genre,
        releaseYear = releaseYear,
    )

    private fun search(base: List<Song>, query: String): List<Long> =
        LibraryListLogic.searchAndSort(base, query, LibrarySort.NEWEST)
            .map { it.id }

    @Test fun airaabInTitleFoundByPlainQuery() {
        // مُحَمَّد with zabar/pesh/shadda in the stored title.
        val title = "مُحَمَّد کا ذکر"
        val base = listOf(song(1, title), song(2, "کوئی اور گانا"))
        assertEquals(listOf(1L), search(base, "محمد ذکر"))
        assertEquals(listOf(1L), search(base, "محم"))
    }

    @Test fun arabicLetterFormsMatchUrduForms() {
        val base = listOf(song(1, "علی کی محفل"), song(2, "دل کا گانا"))
        // Query typed with Arabic ي (U+064A) and ك (U+0643).
        assertEquals(listOf(1L), search(base, "علي كي"))
        // And the reverse: Arabic forms stored, Urdu query typed.
        val stored = listOf(song(3, "علي كي محفل"))
        assertEquals(listOf(3L), search(stored, "علی کی"))
    }

    @Test fun tatweelAndZwnjDoNotHideSongs() {
        // دل‌نشین with ZWNJ, مــحفل stretched with tatweel.
        val base = listOf(song(1, "دل‌نشین مــحفل"), song(2, "اور گانا"))
        assertEquals(listOf(1L), search(base, "دل نشین محفل"))
        assertEquals(listOf(1L), search(base, "دلنشین"))
    }

    @Test fun urduDigitsMatchLatinDigits() {
        val base = listOf(song(1, "محفل 2024"), song(2, "محفل 2023"))
        // ۲۰۲۴ in Extended Arabic-Indic digits.
        assertEquals(listOf(1L), search(base, "محفل ۲۰۲۴"))
        // ٢٠٢٤ in Arabic-Indic digits.
        assertEquals(listOf(1L), search(base, "٢٠٢٤"))
    }

    @Test fun bariYeAndDoachashmeeFold() {
        assertEquals(
            LibrarySearchText.normalize("میرے بھائی"),
            LibrarySearchText.normalize("میری بہائی"),
        )
    }

    @Test fun alefAndHamzaVariantsFold() {
        val base = listOf(song(1, "آواز دل"), song(2, "چلاؤ گانا"))
        assertEquals(listOf(1L), search(base, "اواز"))
        assertEquals(listOf(2L), search(base, "چلاو"))
        assertEquals(
            LibrarySearchText.normalize("إسلام"),
            LibrarySearchText.normalize("اسلام"),
        )
        // Teh marbuta and alef maksura fold to Urdu forms.
        assertEquals("مدرسہ", LibrarySearchText.normalize("مدرسة"))
        assertEquals("موسیقی", LibrarySearchText.normalize("موسىقى"))
    }

    @Test fun wordsAnyOrderAcrossFields() {
        val base = listOf(
            song(
                1, "Dil Diyan Gallan", uploader = "Atif Aslam",
                album = "Coke Studio", genre = "Sufi", releaseYear = 2017,
            ),
            song(2, "Gallan Hor", uploader = "Someone Else"),
        )
        assertEquals(listOf(1L), search(base, "aslam gallan"))
        assertEquals(listOf(1L), search(base, "sufi coke ۲۰۱۷"))
        // v4.21 relevance: title-prefix before word-prefix.
        assertEquals(listOf(2L, 1L), search(base, "gallan"))
    }

    @Test fun everyWordMustMatch() {
        val base = listOf(song(1, "علی کی محفل"))
        assertTrue(search(base, "محفل ناموجود").isEmpty())
        assertTrue(search(base, "xyz").isEmpty())
    }

    @Test fun punctuationAndLatinDiacriticsIgnored() {
        val base = listOf(
            song(1, "Nusrat-Fateh, Ali!"),
            song(2, "Café del Mar"),
        )
        assertEquals(listOf(1L), search(base, "nusrat fateh"))
        assertEquals(listOf(2L), search(base, "cafe"))
        // Punctuation-only query behaves like a blank box.
        assertEquals(listOf(1L, 2L), search(base, "!!!"))
        assertEquals(listOf(1L, 2L), search(base, "  "))
    }

    @Test fun sectionsNeverMixInSearch() {
        val mixed = listOf(
            song(2, "محفل ذکر", category = "NAAT"),
            song(1, "محفل گانا", category = "SONGS"),
        )
        val songsOnly = LibraryListLogic.inCategory(mixed, "SONGS")
        assertEquals(listOf(1L), search(songsOnly, "محفل"))
        val naatOnly = LibraryListLogic.inCategory(mixed, "NAAT")
        assertEquals(listOf(2L), search(naatOnly, "محفل"))
    }

    @Test fun sortStillAppliesAfterUrduSearch() {
        val base = listOf(
            song(2, "ب محفل"),
            song(1, "ا محفل"),
        )
        val byTitle = LibraryListLogic.searchAndSort(
            base, "محفل", LibrarySort.TITLE,
        ).map { it.id }
        assertEquals(listOf(1L, 2L), byTitle)
    }

    @Test fun largeLibraryUrduSearch() {
        val large = (1L..5_000L).map { id ->
            song(
                id = id,
                title = if (id % 500L == 0L) "خاص محفل $id" else "گانا $id",
            )
        }
        val found = search(large, "خاص محفل")
        assertEquals(10, found.size)
        assertTrue(found.all { it % 500L == 0L })
    }
}
