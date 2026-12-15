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
