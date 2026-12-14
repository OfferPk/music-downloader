package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The app's look, in one place. Green accent in both a dark scheme
 * (the car at night) and a light scheme; by default the app follows
 * the system theme, so a phone set to light mode gets the light
 * scheme. Every screen reads its colours, shapes and type from here;
 * nothing hardcodes a radius, a weight or a colour that belongs to the
 * system (the v2.2 explicit light colours on the out-of-Scaffold
 * screens are the one exception — see PreviewScreen).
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
private val DarkColors = darkColorScheme(
    primary = Color(0xFF66BB6A),
    onPrimary = Color(0xFF003300),
    // Dark-green containers: the selected bottom-nav tab gets a
    // dark-green pill with a light-green icon, clearly distinct from
    // the unselected grey tabs (before this the pill was Material's
    // default grey-green).
    primaryContainer = Color(0xFF1E4D24),
    onPrimaryContainer = Color(0xFFA5D6A7),
    secondary = Color(0xFF81C784),
    secondaryContainer = Color(0xFF1E4D24),
    onSecondaryContainer = Color(0xFFA5D6A7),
    tertiary = Color(0xFFA5D6A7),
    background = Color(0xFF121212),
    surface = Color(0xFF1E1E1E),
    surfaceVariant = Color(0xFF2A2A2A),
    onBackground = Color(0xFFEDEDED),
    onSurface = Color(0xFFEDEDED),
    onSurfaceVariant = Color(0xFFBDBDBD),
)

// Light counterpart of DarkColors: same green family, deepened so text
// and icons keep contrast on a light background (the dark scheme's
// light-green primary would wash out on white). The selected bottom-nav
// tab gets a pale-green pill with a dark-green icon, mirroring dark.
private val LightColors = lightColorScheme(
    primary = Color(0xFF2E7D32),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFC8E6C9),
    onPrimaryContainer = Color(0xFF1B5E20),
    secondary = Color(0xFF388E3C),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFC8E6C9),
    onSecondaryContainer = Color(0xFF1B5E20),
    tertiary = Color(0xFF558B2F),
    onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFFAFAF7),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFE7ECE7),
    onBackground = Color(0xFF1A1C1A),
    onSurface = Color(0xFF1A1C1A),
    onSurfaceVariant = Color(0xFF444B44),
    outline = Color(0xFF73796F),
    outlineVariant = Color(0xFFC3C9BF),
)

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
        letterSpacing = 0.15.sp,
    ),
)

@Composable
fun MusicDownloaderTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        shapes = AppShapes,
        typography = AppTypography,
        content = content,
    )
}
