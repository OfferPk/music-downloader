package com.offerpk.musicdownloader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContentCategoryTest {
    @Test fun naatEnglishRomanUrdu() {
        assertEquals(ContentCategory.NAAT,
            ContentCategoryClassifier.classify("Naat Sharif - Owais Raza Qadri"))
        assertEquals(ContentCategory.NAAT,
            ContentCategoryClassifier.classify("Ya Nabi Salam Alaika"))
        assertEquals(ContentCategory.NAAT,
            ContentCategoryClassifier.classify("Beautiful Hamd 2024"))
    }
    @Test fun naatUrduScript() {
        assertEquals(ContentCategory.NAAT,
            ContentCategoryClassifier.classify("نعت شریف"))
    }
    @Test fun qawwaliVariants() {
        assertEquals(ContentCategory.QAWWALI,
            ContentCategoryClassifier.classify("Nusrat Fateh Ali Khan Qawwali"))
        assertEquals(ContentCategory.QAWWALI,
            ContentCategoryClassifier.classify("قوالی"))
        assertEquals(ContentCategory.QAWWALI,
            ContentCategoryClassifier.classify("Rahat Fateh Ali Qawwali Night"))
    }
    @Test fun normalSongsNoFalsePositive() {
        assertEquals(ContentCategory.SONGS,
            ContentCategoryClassifier.classify("Tum Hi Ho - Arijit Singh"))
        assertEquals(ContentCategory.SONGS,
            ContentCategoryClassifier.classify("Party Anthem Remix 2024"))
    }
    @Test fun weakNaatWordsInOrdinarySongsStaySongs() {
        // v3.78: salam / madina / mustafa inside an ordinary
        // song (explicit Songs evidence present) must not file
        // it under Naat or Qawwali.
        assertEquals(ContentCategory.SONGS,
            ContentCategoryClassifier.classify(
                "Salam-e-Ishq - Bollywood Song"))
        assertEquals(ContentCategory.SONGS,
            ContentCategoryClassifier.classify(
                "Mustafa Mustafa - Hindi Song"))
        assertEquals(ContentCategory.SONGS,
            ContentCategoryClassifier.classify(
                "Madina Town - Punjabi Song"))
        assertEquals(ContentCategory.SONGS,
            ContentCategoryClassifier.classifyForAi(
                "Salam Namaste - Party Song"))
    }
    @Test fun weakNaatWordAsArtistNameIsNotNaat() {
        // v3.78: Mustafa is also a singer's name; in the
        // artist field it is not Naat evidence at all.
        assertEquals(ContentCategory.SONGS,
            ContentCategoryClassifier.classify(
                "Tera Mera Rishta", artist = "Mustafa Zahid"))
        assertNull(ContentCategoryClassifier.classifyForAi(
            "Tera Mera Rishta", artist = "Mustafa Zahid"))
    }
    @Test fun weakNaatWordsAloneInTitleStillNaat() {
        // The fix must not push real Naat into Songs: with no
        // Songs evidence, the weak title word still counts.
        assertEquals(ContentCategory.NAAT,
            ContentCategoryClassifier.classify("Madina Madina"))
        assertEquals(ContentCategory.NAAT,
            ContentCategoryClassifier.classify(
                "Mustafa Jane Rehmat"))
        assertEquals(ContentCategory.NAAT,
            ContentCategoryClassifier.classifyForAi(
                "Madina Madina"))
        // Strong evidence still beats Songs words.
        assertEquals(ContentCategory.NAAT,
            ContentCategoryClassifier.classify(
                "Punjabi Naat Sharif Song"))
    }
    private fun song(id: Long, title: String, category: String) = Song(
        id = id,
        videoId = "video$id",
        title = title,
        uploader = "",
        durationSec = 0L,
        filePath = "/music/$id.mp3",
        thumbnailPath = null,
        category = category,
    )

    @Test fun autoSortPreviewCountsOnlyMismatches() {
        val preview = LibraryAutoSortPlanner.preview(
            listOf(
                song(1L, "Naat Sharif", "SONGS"),
                song(2L, "Nusrat Fateh Ali Qawwali", "SONGS"),
                song(3L, "Tum Hi Ho", "NAAT"),
                song(4L, "Party Anthem", "SONGS"),
                song(5L, "Beautiful Hamd", "NAAT"),
            ),
        )
        assertEquals(5, preview.total)
        assertEquals(2, preview.unchanged)
        assertEquals(3, preview.moveCount)
        assertEquals(1, preview.countTo(ContentCategory.SONGS))
        assertEquals(1, preview.countTo(ContentCategory.NAAT))
        assertEquals(1, preview.countTo(ContentCategory.QAWWALI))
        // Preview is read-only: stored categories are untouched.
        assertEquals(
            listOf(1L, 2L, 3L),
            preview.moves.map { it.song.id },
        )
    }

    @Test fun autoSortPreviewEmptyLibrary() {
        val preview = LibraryAutoSortPlanner.preview(emptyList())
        assertEquals(0, preview.total)
        assertEquals(0, preview.unchanged)
        assertEquals(0, preview.moveCount)
    }
}
