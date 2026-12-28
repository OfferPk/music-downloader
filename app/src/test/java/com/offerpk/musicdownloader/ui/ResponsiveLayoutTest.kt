package com.offerpk.musicdownloader.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Breakpoint rules for large font / landscape / tablet (v2.66). */
class ResponsiveLayoutTest {

    @Test
    fun windowSizeClassesFollowMaterialBreakpoints() {
        assertEquals(
            ResponsiveLayout.WindowSizeClass.COMPACT,
            ResponsiveLayout.windowSizeClass(360),
        )
        assertEquals(
            ResponsiveLayout.WindowSizeClass.COMPACT,
            ResponsiveLayout.windowSizeClass(599),
        )
        assertEquals(
            ResponsiveLayout.WindowSizeClass.MEDIUM,
            ResponsiveLayout.windowSizeClass(600),
        )
        assertEquals(
            ResponsiveLayout.WindowSizeClass.MEDIUM,
            ResponsiveLayout.windowSizeClass(839),
        )
        assertEquals(
            ResponsiveLayout.WindowSizeClass.EXPANDED,
            ResponsiveLayout.windowSizeClass(840),
        )
        assertEquals(
            ResponsiveLayout.WindowSizeClass.EXPANDED,
            ResponsiveLayout.windowSizeClass(1280),
        )
    }

    @Test
    fun contentColumnStopsStretchingOnTablets() {
        assertNull(ResponsiveLayout.contentMaxWidthDp(360))
        assertEquals(720, ResponsiveLayout.contentMaxWidthDp(720))
        assertEquals(840, ResponsiveLayout.contentMaxWidthDp(1280))
    }

    @Test
    fun gridIsOneColumnOnPhonesAndGrowsOnTablets() {
        assertEquals(1, ResponsiveLayout.gridColumns(360))
        assertEquals(1, ResponsiveLayout.gridColumns(599))
        assertEquals(2, ResponsiveLayout.gridColumns(720))
        assertEquals(2, ResponsiveLayout.gridColumns(840))
        assertEquals(3, ResponsiveLayout.gridColumns(1280))
        // Even a very wide window never exceeds three columns, so
        // TalkBack order stays a simple row-wise walk.
        assertEquals(3, ResponsiveLayout.gridColumns(2560))
        assertEquals(1, ResponsiveLayout.gridColumns(0))
    }

    @Test
    fun gridRowsKeepOrderAndShortLastRow() {
        val rows = ResponsiveLayout.gridRows((1..7).toList(), 3)
        assertEquals(listOf(listOf(1, 2, 3), listOf(4, 5, 6), listOf(7)), rows)
        assertEquals(
            listOf(listOf(1), listOf(2)),
            ResponsiveLayout.gridRows(listOf(1, 2), 1),
        )
        assertTrue(ResponsiveLayout.gridRows(emptyList<Int>(), 2).isEmpty())
    }

    @Test
    fun navLabelGrowsWithWindowButNeverClips() {
        // 360dp phone: the old fixed 8sp that fits "Download".
        assertEquals(8f, ResponsiveLayout.navLabelSp(360, 1f), 0.6f)
        // Tablet: reaches the normal 12sp label size.
        assertEquals(12f, ResponsiveLayout.navLabelSp(840, 1f), 0.01f)
        assertEquals(12f, ResponsiveLayout.navLabelSp(1280, 1f), 0.01f)
        // v4.09: fit wins over the old 7sp floor; selected
        // label physically fits at large font.
        assertTrue(
            ResponsiveLayout.navLabelSp(360, 2f) * 2f <= 8.6f,
        )
        assertTrue(
            ResponsiveLayout.navLabelSp(360, 1.3f) * 1.3f <= 8.6f,
        )
        // v3.80 fit guarantee: physical width fits label box.
        assertTrue(
            ResponsiveLayout.navLabelSp(360, 1.15f) * 1.15f <= 8.6f,
        )
        assertTrue(ResponsiveLayout.navLabelSp(840, 1.3f) <= 12f)
    }

    @Test
    fun largeFontOnPhoneShowsOnlySelectedNavLabel() {
        // v4.23: compact width selected label only (Nastaliq legibility).
        assertFalse(ResponsiveLayout.showAllNavLabels(360, 1f))
        assertFalse(ResponsiveLayout.showAllNavLabels(360, 1.15f))
        assertFalse(ResponsiveLayout.showAllNavLabels(360, 1.3f))
        assertFalse(ResponsiveLayout.showAllNavLabels(360, 2f))
        // A tablet has room for every label even at large font.
        assertTrue(ResponsiveLayout.showAllNavLabels(840, 2f))
    }

    @Test
    fun artworkShrinksForLandscapeAndLargeFont() {
        // v3.56: capped at 260dp; at 360x800 the height
        // budget (800 - 540 reserve) allows the full cap.
        assertEquals(260, ResponsiveLayout.artworkSizeDp(360, 800, 1f))
        // Landscape phone: artwork must leave room for controls.
        val landscape = ResponsiveLayout.artworkSizeDp(800, 360, 1f)
        assertTrue("landscape artwork $landscape", landscape in 120..160)
        // Large font trades artwork for text room.
        assertTrue(
            ResponsiveLayout.artworkSizeDp(360, 800, 1.5f) <
                ResponsiveLayout.artworkSizeDp(360, 800, 1f),
        )
        // Never absurdly small or larger than the portrait size.
        assertTrue(ResponsiveLayout.artworkSizeDp(320, 320, 2f) >= 120)
        assertTrue(ResponsiveLayout.artworkSizeDp(1280, 800, 1f) <= 260)
    }

    @Test
    fun spacersShrinkOnShortWindows() {
        assertEquals(24, ResponsiveLayout.sectionSpacerDp(800))
        assertEquals(16, ResponsiveLayout.sectionSpacerDp(600))
        assertEquals(8, ResponsiveLayout.sectionSpacerDp(360))
    }

    @Test
    fun dialogWidthIsCappedAndFloored() {
        assertEquals(328, ResponsiveLayout.dialogMaxWidthDp(360))
        assertEquals(560, ResponsiveLayout.dialogMaxWidthDp(1280))
        assertEquals(280, ResponsiveLayout.dialogMaxWidthDp(300))
    }

    @Test
    fun touchTargetsNeverBelow48dp() {
        assertEquals(48, ResponsiveLayout.touchTargetDp(24))
        assertEquals(48, ResponsiveLayout.touchTargetDp(48))
        assertEquals(64, ResponsiveLayout.touchTargetDp(64))
    }

    @Test
    fun artworkPlaceholderIconScalesWithBox() {
        // Now Playing 260dp box: big note at 45% of the box.
        assertEquals(117, ResponsiveLayout.artworkPlaceholderIconDp(260, 260))
        // Library row 52dp box stays near the old glyph.
        assertEquals(24, ResponsiveLayout.artworkPlaceholderIconDp(52, 52))
        // Smaller side decides; unknown size falls back to 24.
        assertEquals(45, ResponsiveLayout.artworkPlaceholderIconDp(200, 100))
        assertEquals(24, ResponsiveLayout.artworkPlaceholderIconDp(0, 0))
    }

    @Test
    fun nowPlayingControlsFit360x800AtLargeFont() {
        // v3.56 regression: the secondary row was glued to
        // the navigation bar with its active pill clipped.
        // Artwork is height-budgeted so artwork + the 540dp
        // control reserve (plus large-font text room) never
        // exceeds the window height at 360x800.
        for (fontScale in listOf(1f, 1.3f, 1.5f, 2f)) {
            val artwork = ResponsiveLayout.artworkSizeDp(
                360, 800, fontScale,
            )
            val reserve = 540 +
                ((fontScale - 1f).coerceAtLeast(0f) * 120f).toInt()
            assertTrue(
                "font $fontScale artwork $artwork",
                artwork + reserve <= 800,
            )
            assertTrue(artwork <= ResponsiveLayout.MAX_ARTWORK_DP)
        }
        // Secondary toggles: exact 48dp target, 24dp glyph,
        // clear 18dp gap under the transport row.
        assertEquals(48, ResponsiveLayout.SECONDARY_BUTTON_DP)
        assertEquals(24, ResponsiveLayout.SECONDARY_ICON_DP)
        assertEquals(
            18, ResponsiveLayout.TRANSPORT_SECONDARY_GAP_DP,
        )
        // Transport row (10s/prev/pause/next/10s) fits the
        // 312dp content width of a 360dp screen with even
        // gaps and zero overlap.
        assertEquals(288, ResponsiveLayout.transportRowWidthDp())
        assertTrue(ResponsiveLayout.transportRowWidthDp() <= 360 - 48)
    }

    @Test
    fun twoPaneOnlyWhenBothDimensionsFit() {
        assertTrue(ResponsiveLayout.useTwoPane(1280, 800))
        assertFalse(ResponsiveLayout.useTwoPane(840, 400))
        assertFalse(ResponsiveLayout.useTwoPane(720, 800))
        assertFalse(ResponsiveLayout.useTwoPane(360, 800))
    }
}
