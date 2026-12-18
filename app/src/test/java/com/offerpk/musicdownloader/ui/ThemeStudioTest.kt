package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.ContentCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Theme Studio rules (v2.81): pure logic, no Android types. */
class ThemeStudioTest {

    @Test
    fun defaultThemeMatchesTheOldFixedLook() {
        val config = ThemeStudioConfig.DEFAULT
        assertEquals(ThemeMode.SYSTEM, config.mode)
        assertFalse(config.dynamicColor)
        assertFalse(config.highContrast)
        assertEquals(AccentPalette.GREEN, config.accent)
        // The pre-Theme-Studio scheme colours, unchanged.
        val dark = ThemeStudio.resolve(config, systemDark = true)
        assertEquals(0xFF66BB6A, dark.primary)
        assertEquals(0xFF121212, dark.background)
        val light = ThemeStudio.resolve(config, systemDark = false)
        assertEquals(0xFF2E7D32, light.primary)
        assertEquals(0xFFFAFAF7, light.background)
    }

    @Test
    fun modeDecidesDarkOrLight() {
        val system = ThemeStudioConfig(mode = ThemeMode.SYSTEM)
        assertTrue(system.isDark(systemDark = true))
        assertFalse(system.isDark(systemDark = false))
        val light = ThemeStudioConfig(mode = ThemeMode.LIGHT)
        assertFalse(light.isDark(systemDark = true))
        val dark = ThemeStudioConfig(mode = ThemeMode.DARK)
        assertTrue(dark.isDark(systemDark = false))
        assertTrue(
            ThemeStudio.resolve(dark, systemDark = false).dark,
        )
        assertFalse(
            ThemeStudio.resolve(light, systemDark = true).dark,
        )
    }

    @Test
    fun encodeDecodeRoundTripsEveryChoice() {
        val config = ThemeStudioConfig(
            mode = ThemeMode.DARK,
            dynamicColor = true,
            highContrast = true,
            accent = AccentPalette.ROSE,
            songsAccent = AccentPalette.BLUE,
            naatAccent = AccentPalette.ORANGE,
            qawwaliAccent = AccentPalette.TEAL,
        )
        assertEquals(config, ThemeStudioConfig.decode(config.encode()))
        assertEquals(
            ThemeStudioConfig.DEFAULT,
            ThemeStudioConfig.decode(
                ThemeStudioConfig.DEFAULT.encode(),
            ),
        )
    }

    @Test
    fun decodeNeverCrashesOnBadSavedData() {
        assertEquals(
            ThemeStudioConfig.DEFAULT,
            ThemeStudioConfig.decode(null),
        )
        assertEquals(
            ThemeStudioConfig.DEFAULT,
            ThemeStudioConfig.decode(""),
        )
        assertEquals(
            ThemeStudioConfig.DEFAULT,
            ThemeStudioConfig.decode("garbage"),
        )
        assertEquals(
            ThemeStudioConfig.DEFAULT,
            ThemeStudioConfig.decode("v99|DARK|1|1|ROSE"),
        )
        // Unknown fields fall back one by one; known ones survive.
        val partial = ThemeStudioConfig.decode(
            "v1|DARK|1|0|NOPE|BLUE|WHAT|TEAL",
        )
        assertEquals(ThemeMode.DARK, partial.mode)
        assertTrue(partial.dynamicColor)
        assertEquals(AccentPalette.GREEN, partial.accent)
        assertEquals(AccentPalette.BLUE, partial.songsAccent)
        assertEquals(AccentPalette.GREEN, partial.naatAccent)
        assertEquals(AccentPalette.TEAL, partial.qawwaliAccent)
    }

    @Test
    fun everyPalettePassesAaInLightAndDark() {
        for (palette in AccentPalette.entries) {
            for (dark in listOf(false, true)) {
                val config = ThemeStudioConfig(
                    mode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT,
                    accent = palette,
                )
                val colors = ThemeStudio.resolve(config, systemDark = dark)
                assertTrue(
                    "$palette dark=$dark onPrimary",
                    ContrastGuard.meetsAa(
                        colors.onPrimary, colors.primary,
                    ),
                )
                assertTrue(
                    "$palette dark=$dark container",
                    ContrastGuard.meetsAa(
                        colors.onPrimaryContainer,
                        colors.primaryContainer,
                    ),
                )
                assertTrue(
                    "$palette dark=$dark primary on background",
                    ContrastGuard.meetsAa(
                        colors.primary, colors.background,
                    ),
                )
                assertTrue(
                    "$palette dark=$dark text",
                    ContrastGuard.meetsAa(
                        colors.onSurface, colors.surface,
                    ),
                )
                assertTrue(
                    "$palette dark=$dark muted text",
                    ContrastGuard.meetsAa(
                        colors.onSurfaceVariant, colors.surface,
                    ),
                )
            }
        }
    }

    @Test
    fun contrastGuardMathAndFallback() {
        assertEquals(
            21.0,
            ContrastGuard.contrastRatio(
                ContrastGuard.BLACK, ContrastGuard.WHITE,
            ),
            0.01,
        )
        assertEquals(
            1.0,
            ContrastGuard.contrastRatio(
                ContrastGuard.WHITE, ContrastGuard.WHITE,
            ),
            0.001,
        )
        assertEquals(
            ContrastGuard.WHITE,
            ContrastGuard.bestOnColor(ContrastGuard.BLACK),
        )
        assertEquals(
            ContrastGuard.BLACK,
            ContrastGuard.bestOnColor(ContrastGuard.WHITE),
        )
        // A preferred colour that already passes is kept...
        assertEquals(
            ContrastGuard.WHITE,
            ContrastGuard.guardedOnColor(
                0xFF2E7D32, ContrastGuard.WHITE,
            ),
        )
        // ...and one that would wash out is swapped for a safe one.
        val guarded = ContrastGuard.guardedOnColor(
            0xFFFFEB3B, ContrastGuard.WHITE,
        )
        assertEquals(ContrastGuard.BLACK, guarded)
        assertTrue(ContrastGuard.meetsAa(guarded, 0xFFFFEB3B))
        // Large text needs only 3:1.
        assertTrue(
            ContrastGuard.meetsAa(
                0xFF777777, ContrastGuard.WHITE, largeText = true,
            ),
        )
        assertFalse(
            ContrastGuard.meetsAa(0xFF999999, ContrastGuard.WHITE),
        )
    }

    @Test
    fun bestOnColorIsAlwaysAaSafe() {
        // Sweep a coarse colour cube: black or white on any colour
        // must clear AA, which is what makes arbitrary accents safe.
        val steps = listOf(0x00, 0x33, 0x66, 0x99, 0xCC, 0xFF)
        for (r in steps) for (g in steps) for (b in steps) {
            val argb = 0xFF000000L or
                (r.toLong() shl 16) or (g.toLong() shl 8) or b.toLong()
            val on = ContrastGuard.bestOnColor(argb)
            assertTrue(
                "on-colour for $argb",
                ContrastGuard.meetsAa(on, argb),
            )
        }
    }

    @Test
    fun sectionAccentsAreSeparatePerCategory() {
        val config = ThemeStudioConfig.DEFAULT
        // Distinct by default so the open section is recognisable.
        assertEquals(
            AccentPalette.GREEN,
            config.accentFor(ContentCategory.SONGS),
        )
        assertEquals(
            AccentPalette.TEAL,
            config.accentFor(ContentCategory.NAAT),
        )
        assertEquals(
            AccentPalette.PURPLE,
            config.accentFor(ContentCategory.QAWWALI),
        )
        // Changing one section leaves the other two untouched.
        val changed = config.withSectionAccent(
            ContentCategory.NAAT, AccentPalette.ROSE,
        )
        assertEquals(
            AccentPalette.ROSE,
            changed.accentFor(ContentCategory.NAAT),
        )
        assertEquals(
            config.songsAccent,
            changed.accentFor(ContentCategory.SONGS),
        )
        assertEquals(
            config.qawwaliAccent,
            changed.accentFor(ContentCategory.QAWWALI),
        )
        // Every section chip pair passes AA in both schemes.
        for (category in ContentCategory.entries) {
            for (dark in listOf(false, true)) {
                val (container, onContainer, primary) =
                    ThemeStudio.sectionColors(
                        changed, category, systemDark = dark,
                    )
                assertTrue(
                    "$category dark=$dark chip",
                    ContrastGuard.meetsAa(onContainer, container),
                )
                assertTrue(
                    "$category dark=$dark primary",
                    ContrastGuard.meetsAa(
                        primary,
                        if (dark) 0xFF121212 else 0xFFFAFAF7,
                    ),
                )
            }
        }
    }

    @Test
    fun highContrastOverridesAccentAndDynamic() {
        val config = ThemeStudioConfig(
            mode = ThemeMode.DARK,
            dynamicColor = true,
            highContrast = true,
            accent = AccentPalette.ROSE,
        )
        assertFalse(ThemeStudio.useDynamicColor(config, sdkInt = 35))
        val dark = ThemeStudio.resolve(config, systemDark = false)
        assertEquals(ContrastGuard.BLACK, dark.background)
        assertEquals(ContrastGuard.WHITE, dark.onSurface)
        assertTrue(
            ContrastGuard.contrastRatio(
                dark.primary, dark.background,
            ) >= 7.0,
        )
        val light = ThemeStudio.resolve(
            config.copy(mode = ThemeMode.LIGHT),
            systemDark = true,
        )
        assertEquals(ContrastGuard.WHITE, light.background)
        assertEquals(ContrastGuard.BLACK, light.onSurface)
        assertTrue(
            ContrastGuard.contrastRatio(
                light.primary, light.background,
            ) >= 7.0,
        )
        // Sections flatten to one maximum-contrast pair.
        val sections = ContentCategory.entries.map { category ->
            ThemeStudio.sectionColors(
                config, category, systemDark = true,
            )
        }
        assertEquals(1, sections.toSet().size)
    }

    @Test
    fun dynamicColourNeedsAndroid12AndUserChoice() {
        assertFalse(ThemeStudio.dynamicColorSupported(30))
        assertTrue(ThemeStudio.dynamicColorSupported(31))
        assertTrue(ThemeStudio.dynamicColorSupported(35))
        val on = ThemeStudioConfig(dynamicColor = true)
        assertTrue(ThemeStudio.useDynamicColor(on, sdkInt = 31))
        assertFalse(ThemeStudio.useDynamicColor(on, sdkInt = 30))
        assertFalse(
            ThemeStudio.useDynamicColor(
                ThemeStudioConfig(dynamicColor = false),
                sdkInt = 35,
            ),
        )
    }
}
