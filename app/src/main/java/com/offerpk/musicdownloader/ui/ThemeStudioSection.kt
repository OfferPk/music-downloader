package com.offerpk.musicdownloader.ui

import android.os.Build
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.ContentCategory
import java.util.Locale

/**
 * Theme Studio in Settings (v2.81): mode, accent, dynamic colour,
 * high contrast and a separate accent for Songs / Naat / Qawwali,
 * with a live preview and one-tap reset. Every change is applied
 * and saved immediately by the caller, so the whole app — this
 * screen included — is the preview; the card at the bottom also
 * shows the section chips side by side before you leave Settings.
 */
@Composable
fun ThemeStudioSection(
    config: ThemeStudioConfig,
    onConfigChange: (ThemeStudioConfig) -> Unit,
) {
    val dark = LocalThemeDark.current
    val dynamicSupported =
        ThemeStudio.dynamicColorSupported(Build.VERSION.SDK_INT)

    Text(
        text = stringResource(R.string.theme_studio_title),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.semantics { heading() },
    )
    Text(
        text = stringResource(R.string.theme_studio_desc),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    // Light / dark / follow the phone.
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        val modes = listOf(
            ThemeMode.SYSTEM to R.string.theme_mode_system,
            ThemeMode.LIGHT to R.string.theme_mode_light,
            ThemeMode.DARK to R.string.theme_mode_dark,
        )
        modes.forEachIndexed { index, (mode, labelRes) ->
            SegmentedButton(
                selected = config.mode == mode,
                onClick = { onConfigChange(config.copy(mode = mode)) },
                shape = SegmentedButtonDefaults.itemShape(
                    index = index,
                    count = modes.size,
                ),
            ) {
                Text(stringResource(labelRes))
            }
        }
    }

    ThemeSwitchRow(
        title = stringResource(R.string.theme_dynamic_title),
        description = stringResource(
            if (dynamicSupported) {
                R.string.theme_dynamic_desc
            } else {
                R.string.theme_dynamic_unsupported
            },
        ),
        checked = config.dynamicColor && dynamicSupported,
        enabled = dynamicSupported,
        onCheckedChange = {
            onConfigChange(config.copy(dynamicColor = it))
        },
    )
    ThemeSwitchRow(
        title = stringResource(R.string.theme_high_contrast_title),
        description = stringResource(R.string.theme_high_contrast_desc),
        checked = config.highContrast,
        enabled = true,
        onCheckedChange = {
            onConfigChange(config.copy(highContrast = it))
        },
    )

    Text(
        text = stringResource(R.string.theme_accent_title),
        style = MaterialTheme.typography.bodyLarge,
    )
    AccentSwatchRow(
        selected = config.accent,
        dark = dark,
        onSelect = { onConfigChange(config.copy(accent = it)) },
    )

    Text(
        text = stringResource(R.string.theme_section_accents_title),
        style = MaterialTheme.typography.bodyLarge,
    )
    Text(
        text = stringResource(R.string.theme_section_accents_desc),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    ContentCategory.entries.forEach { category ->
        // v3.80 360px: name on its own line, swatches below —
        // the row squeezed the section name to ~8dp.
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(category.labelRes),
                style = MaterialTheme.typography.bodyMedium,
            )
            AccentSwatchRow(
                selected = config.accentFor(category),
                dark = dark,
                onSelect = {
                    onConfigChange(config.withSectionAccent(category, it))
                },
            )
        }
    }

    ThemePreviewCard(config = config, dark = dark)

    OutlinedButton(
        onClick = { onConfigChange(ThemeStudioConfig.DEFAULT) },
        enabled = config != ThemeStudioConfig.DEFAULT,
    ) {
        Text(stringResource(R.string.theme_reset))
    }
}

@Composable
private fun ThemeSwitchRow(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
        )
    }
}

/**
 * The six accent colours as tappable circles. The touch target is
 * the full 48dp box (the visible circle is smaller), the selected
 * one gets a ring, and TalkBack hears the colour name plus the
 * selected state — colour is never the only signal.
 */
@Composable
private fun AccentSwatchRow(
    selected: AccentPalette,
    dark: Boolean,
    onSelect: (AccentPalette) -> Unit,
) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        AccentPalette.entries.forEach { palette ->
            val name = stringResource(accentNameRes(palette))
            val isSelected = palette == selected
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.RadioButton) {
                        onSelect(palette)
                    }
                    .semantics {
                        contentDescription = name
                        this.selected = isSelected
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(Color(palette.primary(dark)))
                        .then(
                            if (isSelected) {
                                Modifier.border(
                                    width = 3.dp,
                                    color = MaterialTheme
                                        .colorScheme.onSurface,
                                    shape = CircleShape,
                                )
                            } else {
                                Modifier.border(
                                    width = 1.dp,
                                    color = MaterialTheme
                                        .colorScheme.outline,
                                    shape = CircleShape,
                                )
                            },
                        ),
                )
            }
        }
    }
}

private fun accentNameRes(palette: AccentPalette): Int = when (palette) {
    AccentPalette.GREEN -> R.string.theme_accent_green
    AccentPalette.TEAL -> R.string.theme_accent_teal
    AccentPalette.BLUE -> R.string.theme_accent_blue
    AccentPalette.PURPLE -> R.string.theme_accent_purple
    AccentPalette.ORANGE -> R.string.theme_accent_orange
    AccentPalette.ROSE -> R.string.theme_accent_rose
}

/**
 * A miniature of the app in the chosen colours: ground, a title, a
 * primary button and the three section chips. It resolves colours
 * through the same pure rules as the real theme, and reports the
 * text contrast so the accessibility guard is visible, not magic.
 */
@Composable
private fun ThemePreviewCard(config: ThemeStudioConfig, dark: Boolean) {
    val resolved = ThemeStudio.resolve(config, systemDark = dark)
    val ratio = ContrastGuard.contrastRatio(
        resolved.onSurface,
        resolved.surface,
    )
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = Color(resolved.surface),
            contentColor = Color(resolved.onSurface),
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.theme_preview_title),
                style = MaterialTheme.typography.titleMedium,
                color = Color(resolved.onSurface),
            )
            Text(
                text = stringResource(R.string.theme_preview_body),
                style = MaterialTheme.typography.bodySmall,
                color = Color(resolved.onSurfaceVariant),
            )
            Box(
                modifier = Modifier
                    .clip(MaterialTheme.shapes.large)
                    .background(Color(resolved.primary))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text(
                    text = stringResource(R.string.theme_preview_button),
                    style = MaterialTheme.typography.labelLarge,
                    color = Color(resolved.onPrimary),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ContentCategory.entries.forEach { category ->
                    val (container, onContainer, _) =
                        ThemeStudio.sectionColors(
                            config,
                            category,
                            systemDark = dark,
                        )
                    Box(
                        modifier = Modifier
                            .clip(MaterialTheme.shapes.small)
                            .background(Color(container))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = stringResource(category.labelRes),
                            style = MaterialTheme.typography.labelLarge,
                            color = Color(onContainer),
                        )
                    }
                }
            }
            Text(
                text = stringResource(
                    R.string.theme_preview_contrast,
                    String.format(Locale.US, "%.1f", ratio),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = Color(resolved.onSurfaceVariant),
            )
        }
    }
}
