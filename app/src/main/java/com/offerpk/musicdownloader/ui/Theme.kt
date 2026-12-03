package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The app's look, in one place. Dark theme, green accent — the car at
 * night. Every screen reads its colours, shapes and type from here;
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
fun MusicDownloaderTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkColors,
        shapes = AppShapes,
        typography = AppTypography,
        content = content,
    )
}
