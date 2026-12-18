package com.offerpk.musicdownloader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lyrics translation/transliteration (v2.83): the user's own pasted
 * alternate, cached offline against a checksum of the original.
 * No fake translation: blank, oversized and original-pasted-back
 * text is refused, and a stale alternate (original changed) is
 * stripped instead of shown against the wrong words. The original
 * lyrics are preserved exactly in every path.
 */
class LyricsTranslationTest {

    private val original = "Har vele channa mera\ntere val munh ve"
    private val roman = "Har vele channa mera (roman)\ntere val munh ve (roman)"

    @Test fun buildBindsAlternateToOriginalChecksum() {
        val built = LyricsTranslation.build(
            roman,
            LyricsAlternateKind.TRANSLITERATION,
            LyricsAlternateLanguage.ROMAN_URDU,
            original,
        )
        assertNotNull(built)
        assertEquals(roman, built!!.text)
        assertEquals(
            LyricsTranslation.checksum(original),
            built.originalChecksum,
        )
        assertTrue(LyricsTranslation.isCurrent(built, original))
    }

    @Test fun whitespaceOnlyOriginalEditKeepsAlternateCurrent() {
        val built = LyricsTranslation.build(
            roman,
            LyricsAlternateKind.TRANSLATION,
            LyricsAlternateLanguage.ENGLISH,
            original,
        )!!
        val reformatted = "\n  Har vele channa mera  \r\ntere val munh ve\n\n"
        assertTrue(LyricsTranslation.isCurrent(built, reformatted))
    }

    @Test fun changedOriginalMakesAlternateStaleAndStripped() {
        val row = TrackLyrics(
            songId = 7L,
            syncedLrc = null,
            plainLyrics = original,
            isCustom = true,
            offsetMs = 1_500L,
            hasOffsetProfile = true,
        ).withAlternate(
            LyricsTranslation.build(
                roman,
                LyricsAlternateKind.TRANSLITERATION,
                LyricsAlternateLanguage.ROMAN_URDU,
                original,
            ),
        )
        assertNotNull(row.currentAlternate())

        val changed = row.copy(plainLyrics = "Bilkul naye alfaaz\ndusri line")
        assertNull(changed.currentAlternate())
        val stripped = changed.stripStaleAlternate()
        assertNull(stripped.alternate())
        // Original, custom flag and timing profile preserved exactly.
        assertEquals("Bilkul naye alfaaz\ndusri line", stripped.plainLyrics)
        assertTrue(stripped.isCustom)
        assertEquals(1_500L, stripped.offsetMs)
        assertTrue(stripped.hasOffsetProfile)
    }

    @Test fun currentAlternateSurvivesStripUntouched() {
        val row = TrackLyrics(3L, null, original).withAlternate(
            LyricsTranslation.build(
                roman,
                LyricsAlternateKind.TRANSLATION,
                LyricsAlternateLanguage.ENGLISH,
                original,
            ),
        )
        assertEquals(row, row.stripStaleAlternate())
        assertEquals(original, row.stripStaleAlternate().plainLyrics)
    }

    @Test fun blankAndOversizedAlternatesAreRefused() {
        assertEquals(
            LyricsAlternateRejection.BLANK,
            LyricsTranslation.rejectionFor("  \n \n", original),
        )
        assertEquals(
            LyricsAlternateRejection.TOO_LONG,
            LyricsTranslation.rejectionFor(
                "x".repeat(LyricsTranslation.MAX_CHARS + 1),
                original,
            ),
        )
        assertNull(
            LyricsTranslation.build(
                " ",
                LyricsAlternateKind.TRANSLATION,
                LyricsAlternateLanguage.ENGLISH,
                original,
            ),
        )
    }

    @Test fun originalPastedBackIsNotAFakeTranslation() {
        assertEquals(
            LyricsAlternateRejection.SAME_AS_ORIGINAL,
            LyricsTranslation.rejectionFor(original, original),
        )
        // Case/punctuation/spacing games do not sneak it through.
        assertEquals(
            LyricsAlternateRejection.SAME_AS_ORIGINAL,
            LyricsTranslation.rejectionFor(
                "HAR VELE, channa mera!  tere val munh ve.",
                original,
            ),
        )
        assertNull(
            LyricsTranslation.rejectionFor(roman, original),
        )
    }

    @Test fun syncedAlternateTimestampsAreStrippedLinesKept() {
        val pasted = "[ti:Song]\n[00:01.00]first roman\n" +
            "[00:05.50][00:09.00]second roman\n\n[00:12.00]third roman"
        assertEquals(
            "first roman\nsecond roman\n\nthird roman",
            LyricsTranslation.cleanAlternate(pasted),
        )
    }

    @Test fun originalTextFollowsDisplayPolicy() {
        val synced = "[00:01.00]line one\n[00:05.00]line two"
        assertEquals(
            "line one\nline two",
            LyricsTranslation.originalText(synced, "plain half"),
        )
        // Broken synced half falls back to plain, like the display.
        assertEquals(
            "plain half",
            LyricsTranslation.originalText("[ti:only a header]", "plain half"),
        )
        assertEquals("", LyricsTranslation.originalText(null, "  "))
    }

    @Test fun pairLinesNeverDropsEitherSide() {
        val pairs = LyricsTranslation.pairLines(
            listOf("one", "two", "three"),
            "ek\ndo",
        )
        assertEquals(
            listOf(
                LyricsLinePair("one", "ek"),
                LyricsLinePair("two", "do"),
                LyricsLinePair("three", ""),
            ),
            pairs,
        )
        val extra = LyricsTranslation.pairLines(
            listOf("one"),
            "ek\ndo\nteen",
        )
        assertEquals(3, extra.size)
        assertEquals(LyricsLinePair("", "teen"), extra[2])
        assertEquals(
            listOf(LyricsLinePair("one", "")),
            LyricsTranslation.pairLines(listOf("one"), null),
        )
    }

    @Test fun languageDefaultsFollowUserLanguage() {
        assertEquals(
            LyricsAlternateLanguage.ROMAN_URDU,
            LyricsAlternateLanguage.defaultForUiLanguage("ur"),
        )
        assertEquals(
            LyricsAlternateLanguage.ROMAN_URDU,
            LyricsAlternateLanguage.defaultForUiLanguage("ur-PK"),
        )
        assertEquals(
            LyricsAlternateLanguage.ENGLISH,
            LyricsAlternateLanguage.defaultForUiLanguage("en"),
        )
        assertEquals(
            LyricsAlternateLanguage.ENGLISH,
            LyricsAlternateLanguage.defaultForUiLanguage(null),
        )
        assertEquals(
            LyricsAlternateLanguage.ROMAN_URDU,
            LyricsAlternateLanguage.fromTag("ur-Latn"),
        )
        assertEquals(
            LyricsAlternateLanguage.ENGLISH,
            LyricsAlternateLanguage.fromTag("nonsense"),
        )
    }

    @Test fun storedRoundTripAndPartialSetRejected() {
        val built = LyricsTranslation.build(
            roman,
            LyricsAlternateKind.TRANSLITERATION,
            LyricsAlternateLanguage.ROMAN_URDU,
            original,
        )!!
        val row = TrackLyrics(9L, null, original).withAlternate(built)
        assertEquals(built, row.alternate())
        // Clearing removes only the alternate, never the original.
        val cleared = row.withAlternate(null)
        assertNull(cleared.alternate())
        assertEquals(original, cleared.plainLyrics)
        // A partial stored set (no checksum) is never trusted.
        assertNull(
            LyricsTranslation.fromStored(roman, "TRANSLATION", "en", null),
        )
        assertNull(
            LyricsTranslation.fromStored(null, "TRANSLATION", "en", "abc"),
        )
        assertFalse(
            LyricsTranslation.isCurrent(built, ""),
        )
    }
}
