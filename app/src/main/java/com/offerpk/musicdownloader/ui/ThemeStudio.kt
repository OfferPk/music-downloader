package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.ContentCategory
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Theme Studio (v2.81): the pure, testable rules behind the app's
 * colours. No Android or Compose types live here — colours are plain
 * ARGB [Long]s — so every rule (mode resolution, palette choice,
 * per-section accents, the accessibility contrast guard, and the
 * saved-settings encoding) is unit-tested on the JVM. Theme.kt turns
 * a [ResolvedThemeColors] into a Material colour scheme, and the
 * settings section edits a [ThemeStudioConfig] and applies it live.
 *
 * Songs / Naat / Qawwali each carry their own accent so the section
 * you are in is recognisable at a glance (the chips in the Library).
 * That is a colour cue only: playback isolation between the sections
 * is unchanged and never depends on the theme.
 */

/** How the app decides between its light and dark scheme. */
enum class ThemeMode { SYSTEM, LIGHT, DARK }

/**
 * One accent family. [primaryLight] is deep enough to read on a light
 * background, [primaryDark] is light enough to read on the dark
 * background; the container pair is the soft pill behind a selected
 * chip/tab, with its own readable on-colour. Every pair here is
 * checked against WCAG AA by the contrast guard in the tests.
 */
enum class AccentPalette(
    val primaryLight: Long,
    val primaryDark: Long,
    val containerLight: Long,
    val onContainerLight: Long,
    val containerDark: Long,
    val onContainerDark: Long,
) {
    GREEN(
        0xFF2E7D32, 0xFF66BB6A,
        0xFFC8E6C9, 0xFF1B5E20, 0xFF1E4D24, 0xFFA5D6A7,
    ),
    TEAL(
        0xFF00695C, 0xFF4DB6AC,
        0xFFB2DFDB, 0xFF004D40, 0xFF00332E, 0xFFB2DFDB,
    ),
    BLUE(
        0xFF1565C0, 0xFF64B5F6,
        0xFFBBDEFB, 0xFF0D47A1, 0xFF0D2E52, 0xFFBBDEFB,
    ),
    PURPLE(
        0xFF6A1B9A, 0xFFBA68C8,
        0xFFE1BEE7, 0xFF4A148C, 0xFF311B4D, 0xFFE1BEE7,
    ),
    ORANGE(
        0xFFBF360C, 0xFFFFB74D,
        0xFFFFCCBC, 0xFF6D1B05, 0xFF4A2400, 0xFFFFCCBC,
    ),
    ROSE(
        0xFFAD1457, 0xFFF48FB1,
        0xFFF8BBD0, 0xFF880E4F, 0xFF4A0E2E, 0xFFF8BBD0,
    ),
    ;

    fun primary(dark: Boolean): Long = if (dark) primaryDark else primaryLight

    fun container(dark: Boolean): Long =
        if (dark) containerDark else containerLight

    fun onContainer(dark: Boolean): Long =
        if (dark) onContainerDark else onContainerLight

    companion object {
        fun fromName(name: String?): AccentPalette =
            entries.firstOrNull { it.name == name } ?: GREEN
    }
}

/**
 * Everything the user picked in Theme Studio. [dynamicColor] asks
 * Android 12+ for wallpaper-based colours (the accent palette then
 * only colours the section chips); [highContrast] overrides both the
 * palette and dynamic colour, because readability wins.
 */
data class ThemeStudioConfig(
    val mode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = false,
    val highContrast: Boolean = false,
    val accent: AccentPalette = AccentPalette.GREEN,
    val songsAccent: AccentPalette = AccentPalette.GREEN,
    val naatAccent: AccentPalette = AccentPalette.TEAL,
    val qawwaliAccent: AccentPalette = AccentPalette.PURPLE,
) {
    /** True when the dark scheme should show, given the phone's setting. */
    fun isDark(systemDark: Boolean): Boolean = when (mode) {
        ThemeMode.SYSTEM -> systemDark
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

    fun accentFor(category: ContentCategory): AccentPalette =
        when (category) {
            ContentCategory.SONGS -> songsAccent
            ContentCategory.NAAT -> naatAccent
            ContentCategory.QAWWALI -> qawwaliAccent
        }

    fun withSectionAccent(
        category: ContentCategory,
        palette: AccentPalette,
    ): ThemeStudioConfig = when (category) {
        ContentCategory.SONGS -> copy(songsAccent = palette)
        ContentCategory.NAAT -> copy(naatAccent = palette)
        ContentCategory.QAWWALI -> copy(qawwaliAccent = palette)
    }

    /** One compact line for SharedPreferences; see [decode]. */
    fun encode(): String = listOf(
        "v1",
        mode.name,
        if (dynamicColor) "1" else "0",
        if (highContrast) "1" else "0",
        accent.name,
        songsAccent.name,
        naatAccent.name,
        qawwaliAccent.name,
    ).joinToString("|")

    companion object {
        /** The factory look: system mode, green accent, section tints. */
        val DEFAULT = ThemeStudioConfig()

        /**
         * Reads [encode] output back. Anything unknown, missing or
         * from a newer version falls back field-by-field to the
         * default instead of crashing or losing the whole theme.
         */
        fun decode(raw: String?): ThemeStudioConfig {
            if (raw.isNullOrBlank()) return DEFAULT
            val parts = raw.split("|")
            if (parts.firstOrNull() != "v1") return DEFAULT
            fun part(index: Int): String? = parts.getOrNull(index)
            return ThemeStudioConfig(
                mode = ThemeMode.entries
                    .firstOrNull { it.name == part(1) } ?: ThemeMode.SYSTEM,
                dynamicColor = part(2) == "1",
                highContrast = part(3) == "1",
                accent = AccentPalette.fromName(part(4)),
                songsAccent = AccentPalette.fromName(part(5)),
                naatAccent = AccentPalette.fromName(part(6)),
                qawwaliAccent = AccentPalette.fromName(part(7)),
            )
        }
    }
}

/** The concrete colours one config resolves to, as ARGB [Long]s. */
data class ResolvedThemeColors(
    val dark: Boolean,
    val primary: Long,
    val onPrimary: Long,
    val primaryContainer: Long,
    val onPrimaryContainer: Long,
    val background: Long,
    val surface: Long,
    val surfaceVariant: Long,
    val onBackground: Long,
    val onSurface: Long,
    val onSurfaceVariant: Long,
    val outline: Long,
) {
    /**
     * Accent for actions on [onSurface] (the inverse surface).
     * v4.01: raw primary was 1.48–3.34:1 there in every
     * palette; keep it only when AA, else black/white.
     */
    val inversePrimary: Long
        get() = ContrastGuard.guardedOnColor(onSurface, primary)
}

/** WCAG contrast maths plus the guard that keeps text readable. */
object ContrastGuard {

    const val BLACK: Long = 0xFF000000
    const val WHITE: Long = 0xFFFFFFFF

    /** WCAG 2.x relative luminance of an ARGB colour, 0.0–1.0. */
    fun relativeLuminance(argb: Long): Double {
        fun channel(shift: Int): Double {
            val srgb = ((argb shr shift) and 0xFF).toDouble() / 255.0
            return if (srgb <= 0.03928) {
                srgb / 12.92
            } else {
                ((srgb + 0.055) / 1.055).pow(2.4)
            }
        }
        return 0.2126 * channel(16) +
            0.7152 * channel(8) +
            0.0722 * channel(0)
    }

    /** WCAG contrast ratio between two ARGB colours, 1.0–21.0. */
    fun contrastRatio(first: Long, second: Long): Double {
        val a = relativeLuminance(first)
        val b = relativeLuminance(second)
        return (max(a, b) + 0.05) / (min(a, b) + 0.05)
    }

    /** AA for normal text is 4.5:1; large text only needs 3:1. */
    fun meetsAa(
        foreground: Long,
        background: Long,
        largeText: Boolean = false,
    ): Boolean =
        contrastRatio(foreground, background) >= if (largeText) 3.0 else 4.5

    /**
     * Black or white, whichever reads better on [background]. One of
     * the two always reaches at least ~4.58:1, so text placed with
     * this colour is AA-safe on any accent the user can pick.
     */
    fun bestOnColor(background: Long): Long =
        if (contrastRatio(BLACK, background) >=
            contrastRatio(WHITE, background)
        ) {
            BLACK
        } else {
            WHITE
        }

    /**
     * Keeps the designer's [preferred] on-colour when it already
     * passes AA, and swaps in [bestOnColor] when it would not — the
     * guard that stops a pale accent from washing its label out.
     */
    fun guardedOnColor(background: Long, preferred: Long): Long =
        if (meetsAa(preferred, background)) {
            preferred
        } else {
            bestOnColor(background)
        }
}

/** Resolves configs to colours; the only place palettes meet modes. */
object ThemeStudio {

    /** Dynamic (wallpaper) colour exists from Android 12 (API 31). */
    fun dynamicColorSupported(sdkInt: Int): Boolean = sdkInt >= 31

    /**
     * Dynamic colour is used only when the user asked for it, the
     * phone supports it, and high contrast is off — accessibility
     * always outranks decoration.
     */
    fun useDynamicColor(config: ThemeStudioConfig, sdkInt: Int): Boolean =
        config.dynamicColor &&
            !config.highContrast &&
            dynamicColorSupported(sdkInt)

    fun resolve(
        config: ThemeStudioConfig,
        systemDark: Boolean,
    ): ResolvedThemeColors {
        val dark = config.isDark(systemDark)
        if (config.highContrast) return highContrastColors(dark)
        val palette = config.accent
        val primary = palette.primary(dark)
        return if (dark) {
            ResolvedThemeColors(
                dark = true,
                primary = primary,
                onPrimary = ContrastGuard.guardedOnColor(
                    primary, ContrastGuard.BLACK,
                ),
                primaryContainer = palette.containerDark,
                onPrimaryContainer = ContrastGuard.guardedOnColor(
                    palette.containerDark, palette.onContainerDark,
                ),
                background = 0xFF121212,
                surface = 0xFF1E1E1E,
                surfaceVariant = 0xFF2A2A2A,
                onBackground = 0xFFEDEDED,
                onSurface = 0xFFEDEDED,
                onSurfaceVariant = 0xFFBDBDBD,
                outline = 0xFF8A8A8A,
            )
        } else {
            ResolvedThemeColors(
                dark = false,
                primary = primary,
                onPrimary = ContrastGuard.guardedOnColor(
                    primary, ContrastGuard.WHITE,
                ),
                primaryContainer = palette.containerLight,
                onPrimaryContainer = ContrastGuard.guardedOnColor(
                    palette.containerLight, palette.onContainerLight,
                ),
                background = 0xFFFAFAF7,
                surface = 0xFFFFFFFF,
                surfaceVariant = 0xFFE7ECE7,
                onBackground = 0xFF1A1C1A,
                onSurface = 0xFF1A1C1A,
                onSurfaceVariant = 0xFF444B44,
                outline = 0xFF73796F,
            )
        }
    }

    /**
     * The accent trio for one section's chip: container pill,
     * readable label on it, and the strong primary for icons/text on
     * the plain background. High contrast flattens every section to
     * the same maximum-contrast pair — sections stay labelled in
     * text, so nothing is identified by colour alone.
     */
    fun sectionColors(
        config: ThemeStudioConfig,
        category: ContentCategory,
        systemDark: Boolean,
    ): Triple<Long, Long, Long> {
        val dark = config.isDark(systemDark)
        if (config.highContrast) {
            val resolved = highContrastColors(dark)
            return Triple(
                resolved.primaryContainer,
                resolved.onPrimaryContainer,
                resolved.primary,
            )
        }
        val palette = config.accentFor(category)
        val container = palette.container(dark)
        return Triple(
            container,
            ContrastGuard.guardedOnColor(
                container, palette.onContainer(dark),
            ),
            palette.primary(dark),
        )
    }

    /**
     * Maximum-contrast schemes: pure black/white grounds, a primary
     * that clears AAA (7:1) on the ground, and outlines as strong as
     * the text so card and chip edges never disappear.
     */
    private fun highContrastColors(dark: Boolean): ResolvedThemeColors =
        if (dark) {
            ResolvedThemeColors(
                dark = true,
                primary = 0xFFFFFF00,
                onPrimary = ContrastGuard.BLACK,
                primaryContainer = ContrastGuard.BLACK,
                onPrimaryContainer = 0xFFFFFF00,
                background = ContrastGuard.BLACK,
                surface = ContrastGuard.BLACK,
                surfaceVariant = 0xFF1A1A1A,
                onBackground = ContrastGuard.WHITE,
                onSurface = ContrastGuard.WHITE,
                onSurfaceVariant = ContrastGuard.WHITE,
                outline = ContrastGuard.WHITE,
            )
        } else {
            ResolvedThemeColors(
                dark = false,
                primary = 0xFF0000CC,
                onPrimary = ContrastGuard.WHITE,
                primaryContainer = ContrastGuard.WHITE,
                onPrimaryContainer = 0xFF0000CC,
                background = ContrastGuard.WHITE,
                surface = ContrastGuard.WHITE,
                surfaceVariant = 0xFFF2F2F2,
                onBackground = ContrastGuard.BLACK,
                onSurface = ContrastGuard.BLACK,
                onSurfaceVariant = ContrastGuard.BLACK,
                outline = ContrastGuard.BLACK,
            )
        }
}
