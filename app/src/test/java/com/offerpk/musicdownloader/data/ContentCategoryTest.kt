package com.offerpk.musicdownloader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test fun repeatCounterExact() {
        val counter = RepeatCounter()
        counter.setTarget(3, 42L)
        assertFalse(counter.onPlayCompleted())
        assertEquals("Repeat: 1/3", counter.badge())
        assertFalse(counter.onPlayCompleted())
        assertTrue(counter.onPlayCompleted())
    }
    @Test fun repeatCounterResetOnTrackChange() {
        val counter = RepeatCounter()
        counter.setTarget(10, 1L)
        counter.onPlayCompleted()
        counter.onTrackChanged(2L)
        assertEquals(0, counter.completed)
    }
}
