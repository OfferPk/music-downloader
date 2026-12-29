package com.offerpk.musicdownloader.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.sp

/**
 * The app's look, in one place. Since v2.81 the colours come from
 * Theme Studio: the user picks light / dark / follow-system, an
 * accent palette, optional Android 12+ dynamic (wallpaper) colour,
 * an optional high-contrast scheme, and a separate accent for each
 * of Songs / Naat / Qawwali. All of those rules are pure and tested
 * in ThemeStudio.kt; this file only turns the resolved colours into
 * a Material scheme. The defaults reproduce the old fixed green
 * scheme, so an untouched install looks exactly as before.
 *
 * Corner-radius family:
 *  small  8dp — chips, small controls
 *  medium 12dp — cards, row artwork
 *  large  16dp — hero artwork, primary buttons
 *  extraLarge 28dp — dialogs (Material 3 default)
 *
 * Type hierarchy:
 *  headlineSmall — screen titles + song titles (24sp, semibold)
 *  titleLarge — sub-screen headers, e.g. "Preview", library name
 *  titleMedium — section headers, e.g. "Settings", Discover sections
 *  bodyLarge / bodyMedium / bodySmall — content, meta, hints
 */

/** The Theme Studio choices currently applied, for section accents. */
val LocalThemeStudioConfig = compositionLocalOf {
    ThemeStudioConfig.DEFAULT
}

/** Whether the applied scheme is the dark one (mode already resolved). */
val LocalThemeDark = compositionLocalOf { false }

private fun ResolvedThemeColors.toColorScheme(): ColorScheme {
    val primaryColor = Color(primary)
    val containerColor = Color(primaryContainer)
    val onContainerColor = Color(onPrimaryContainer)
    return if (dark) {
        darkColorScheme(
            primary = primaryColor,
            onPrimary = Color(onPrimary),
            primaryContainer = containerColor,
            onPrimaryContainer = onContainerColor,
            secondary = primaryColor,
            onSecondary = Color(onPrimary),
            secondaryContainer = containerColor,
            onSecondaryContainer = onContainerColor,
            tertiary = onContainerColor,
            background = Color(background),
            surface = Color(surface),
            surfaceVariant = Color(surfaceVariant),
            onBackground = Color(onBackground),
            onSurface = Color(onSurface),
            onSurfaceVariant = Color(onSurfaceVariant),
            // v3.80 full scheme: containers derived from the
            // resolved palette, never M3 baseline purple.
            surfaceTint = primaryColor,
            surfaceContainerLowest = Color(background),
            surfaceContainerLow = Color(surface),
            surfaceContainer = Color(surfaceVariant),
            surfaceContainerHigh = Color(surfaceVariant),
            surfaceContainerHighest = Color(surfaceVariant),
            tertiaryContainer = containerColor,
            onTertiaryContainer = onContainerColor,
            errorContainer = if (dark) {
                Color(0xFF93000A)
            } else {
                Color(0xFFF9DEDC)
            },
            onErrorContainer = if (dark) {
                Color(0xFFF9DEDC)
            } else {
                Color(0xFF410E0B)
            },
            inverseSurface = Color(onSurface),
            inverseOnSurface = Color(surface),
            inversePrimary = Color(inversePrimary),
            scrim = Color(0xFF000000),
            outline = Color(outline),
            outlineVariant = Color(outline),
        )
    } else {
        lightColorScheme(
            primary = primaryColor,
            onPrimary = Color(onPrimary),
            primaryContainer = containerColor,
            onPrimaryContainer = onContainerColor,
            secondary = primaryColor,
            onSecondary = Color(onPrimary),
            secondaryContainer = containerColor,
            onSecondaryContainer = onContainerColor,
            tertiary = onContainerColor,
            background = Color(background),
            surface = Color(surface),
            surfaceVariant = Color(surfaceVariant),
            onBackground = Color(onBackground),
            onSurface = Color(onSurface),
            onSurfaceVariant = Color(onSurfaceVariant),
            // v3.80 full scheme: containers derived from the
            // resolved palette, never M3 baseline purple.
            surfaceTint = primaryColor,
            surfaceContainerLowest = Color(background),
            surfaceContainerLow = Color(surface),
            surfaceContainer = Color(surfaceVariant),
            surfaceContainerHigh = Color(surfaceVariant),
            surfaceContainerHighest = Color(surfaceVariant),
            tertiaryContainer = containerColor,
            onTertiaryContainer = onContainerColor,
            errorContainer = if (dark) {
                Color(0xFF93000A)
            } else {
                Color(0xFFF9DEDC)
            },
            onErrorContainer = if (dark) {
                Color(0xFFF9DEDC)
            } else {
                Color(0xFF410E0B)
            },
            inverseSurface = Color(onSurface),
            inverseOnSurface = Color(surface),
            inversePrimary = Color(inversePrimary),
            scrim = Color(0xFF000000),
            outline = Color(outline),
            outlineVariant = Color(outline),
        )
    }
}

private val AppShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

private val AppTypography = Typography(
    headlineSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 32.sp,
        letterSpacing = 0.sp,
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = 0.sp,
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.sp,
    ),
)

/**
 * Urdu script typography (v3.81): letter-spacing breaks
 * Arabic-script joining and Nastaliq needs taller lines.
 * English look is unchanged. Locked by the v4.38
 * typography unit test: every style keeps its size,
 * letter-spacing goes to zero and a set line height
 * grows by exactly x1.35 (unset stays unset).
 */
internal fun urduTypography(base: Typography): Typography {
    fun fix(style: TextStyle): TextStyle = style.copy(
        letterSpacing = 0.sp,
        lineHeight = if (style.lineHeight.type == TextUnitType.Sp) {
            (style.lineHeight.value * 1.35f).sp
        } else {
            style.lineHeight
        },
    )
    return Typography(
        displayLarge = fix(base.displayLarge),
        displayMedium = fix(base.displayMedium),
        displaySmall = fix(base.displaySmall),
        headlineLarge = fix(base.headlineLarge),
        headlineMedium = fix(base.headlineMedium),
        headlineSmall = fix(base.headlineSmall),
        titleLarge = fix(base.titleLarge),
        titleMedium = fix(base.titleMedium),
        titleSmall = fix(base.titleSmall),
        bodyLarge = fix(base.bodyLarge),
        bodyMedium = fix(base.bodyMedium),
        bodySmall = fix(base.bodySmall),
        labelLarge = fix(base.labelLarge),
        labelMedium = fix(base.labelMedium),
        labelSmall = fix(base.labelSmall),
    )
}

@Composable
fun MusicDownloaderTheme(
    config: ThemeStudioConfig = ThemeStudioConfig.DEFAULT,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val dark = config.isDark(systemDark)
    // Dynamic colour comes from the wallpaper (Android 12+). It is
    // skipped under high contrast, where readability outranks it;
    // the per-section accents still apply either way.
    // The SDK check stays at the call site (not only inside
    // useDynamicColor) so dynamic colour can never be reached
    // below Android 12 — lint NewApi root fix, same behaviour.
    val colorScheme = if (
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ThemeStudio.useDynamicColor(config, Build.VERSION.SDK_INT)
    ) {
        val context = LocalContext.current
        if (dark) {
            dynamicDarkColorScheme(context)
        } else {
            dynamicLightColorScheme(context)
        }
    } else {
        ThemeStudio.resolve(config, systemDark).toColorScheme()
    }
    CompositionLocalProvider(
        LocalThemeStudioConfig provides config,
        LocalThemeDark provides dark,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            shapes = AppShapes,
            // v4.28: Urdu titles appear in English UI too;
            // letter-spacing breaks Nastaliq joining, so
            // the zero-spacing/tall-line form always applies.
            typography = urduTypography(AppTypography),
            content = content,
        )
    }
}

/**
 * The pre-Theme-Studio entry point, kept for callers that only know
 * light vs dark. New code passes a [ThemeStudioConfig].
 */
@Composable
fun MusicDownloaderTheme(
    darkTheme: Boolean,
    content: @Composable () -> Unit,
) {
    MusicDownloaderTheme(
        config = ThemeStudioConfig.DEFAULT.copy(
            mode = if (darkTheme) ThemeMode.DARK else ThemeMode.LIGHT,
        ),
        content = content,
    )
}
