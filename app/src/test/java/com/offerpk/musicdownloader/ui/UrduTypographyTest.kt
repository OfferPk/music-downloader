package com.offerpk.musicdownloader.ui

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Urdu typography lock (v4.38, Core 10): Nastaliq needs
 * zero letter-spacing (spacing breaks Arabic-script
 * joining) and taller lines (x1.35). Every style keeps
 * its size and weight; a style with no set line height
 * stays unset instead of gaining an invented one.
 */
class UrduTypographyTest {

    private fun styles(t: Typography): List<TextStyle> = listOf(
        t.displayLarge, t.displayMedium, t.displaySmall,
        t.headlineLarge, t.headlineMedium, t.headlineSmall,
        t.titleLarge, t.titleMedium, t.titleSmall,
        t.bodyLarge, t.bodyMedium, t.bodySmall,
        t.labelLarge, t.labelMedium, t.labelSmall,
    )

    @Test
    fun everyStyleZeroSpacingAndTallerLines() {
        val base = Typography()
        val urdu = urduTypography(base)
        styles(base).zip(styles(urdu)).forEach { (b, u) ->
            assertEquals(0.sp, u.letterSpacing)
            assertEquals(b.fontSize, u.fontSize)
            assertEquals(b.fontWeight, u.fontWeight)
            if (b.lineHeight == TextUnit.Unspecified) {
                assertEquals(TextUnit.Unspecified, u.lineHeight)
            } else {
                assertEquals(
                    b.lineHeight.value * 1.35f,
                    u.lineHeight.value,
                    0.001f,
                )
            }
        }
    }

    @Test
    fun labelSmallPillTextGetsUrduLineHeight() {
        // The v4.38 category pill is labelSmall: its line
        // must grow like every other Urdu style.
        val base = Typography(
            labelSmall = TextStyle(
                fontWeight = FontWeight.Medium,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                letterSpacing = 0.5.sp,
            ),
        )
        val pill = urduTypography(base).labelSmall
        assertEquals(11.sp, pill.fontSize)
        assertEquals(0.sp, pill.letterSpacing)
        assertTrue(pill.lineHeight.value > 16f)
        assertEquals(16f * 1.35f, pill.lineHeight.value, 0.001f)
    }

    @Test
    fun unsetLineHeightStaysUnset() {
        val base = Typography(
            bodyMedium = TextStyle(fontSize = 14.sp),
        )
        val urdu = urduTypography(base)
        assertEquals(
            TextUnit.Unspecified,
            urdu.bodyMedium.lineHeight,
        )
        assertEquals(0.sp, urdu.bodyMedium.letterSpacing)
    }
}
