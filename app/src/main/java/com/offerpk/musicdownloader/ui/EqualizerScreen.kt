package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.EffectiveAppLanguage
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.playback.AudioFxPolicy
import com.offerpk.musicdownloader.playback.EqOutputRoute
import com.offerpk.musicdownloader.playback.EqualizerPresets
import com.offerpk.musicdownloader.playback.FocusDuckMode
import com.offerpk.musicdownloader.playback.TransitionMode

/**
 * 5-band equalizer + bass boost + per-category playback speed.
 * Every change is persisted (one atomic snapshot) and pushed to
 * the playback service at once.
 *
 * Preset clarity rules:
 *  - choosing a named preset never overwrites the saved Custom
 *    curve — tapping Custom brings the user's own sliders back;
 *  - moving a band slider switches to Custom and updates that
 *    saved curve;
 *  - Reset returns to Normal with no bass, and still keeps Custom;
 *  - automatic output EQ (v2.60) is opt-in and separate: while it
 *    is on, the output/category presets below play and the manual
 *    controls are paused; "Use manual EQ" turns it off and the
 *    manual curve — never overwritten — plays again at once.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EqualizerScreen(
    settings: SettingsStore,
    speeds: Map<ContentCategory, Float>,
    onSpeedChange: (ContentCategory, Float) -> Unit,
    onApply: () -> Unit,
    modifier: Modifier = Modifier,
    /**
     * Section playing when the screen opens (v4.33): the
     * speed chips start on that section, so a Naat listener
     * never edits Songs speed by mistake. Null (nothing /
     * preview / podcast playing) keeps the Songs default.
     * Only the opening value — a later track change never
     * yanks the user's own chip choice away.
     */
    initialSpeedCategory: ContentCategory? = null,
) {
    var enabled by remember { mutableStateOf(settings.eqEnabled) }
    var preset by remember { mutableStateOf(settings.eqPreset) }
    // The user's own curve, kept apart from the displayed bands so
    // a preset tap cannot destroy it.
    var customBands by remember {
        mutableStateOf(AudioFxPolicy.parseCustomBands(settings.eqCustomBands))
    }
    var bands by remember {
        mutableStateOf(
            EqualizerPresets.levelsFor(settings.eqPreset, settings.eqCustomBands),
        )
    }
    var bass by remember { mutableStateOf(settings.bassBoost.toFloat()) }
    var speedCategory by remember {
        mutableStateOf(
            initialSpeedCategory ?: ContentCategory.SONGS,
        )
    }
    var autoOutput by remember { mutableStateOf(settings.eqAutoOutput) }
    var routePresets by remember {
        mutableStateOf(
            EqOutputRoute.entries.associateWith { settings.eqRoutePreset(it) },
        )
    }
    var categoryPresets by remember {
        mutableStateOf(
            ContentCategory.entries.associateWith {
                settings.eqCategoryPreset(it)
            },
        )
    }

    // Track hand-over (v2.70): off / gapless / crossfade.
    var transitionMode by remember {
        mutableStateOf(settings.transitionMode)
    }
    var crossfadeSeconds by remember {
        mutableStateOf(settings.crossfadeSeconds.toFloat())
    }
    var allowNaatQawwaliCrossfade by remember {
        mutableStateOf(settings.crossfadeAllowNaatQawwali)
    }

    // Loudness normalisation (v2.72): global + per-section.
    var loudnessGlobal by remember {
        mutableStateOf(settings.loudnessNormalizationEnabled)
    }
    var loudnessCategories by remember {
        mutableStateOf(
            ContentCategory.entries.associateWith {
                settings.loudnessEnabledForCategory(it)
            },
        )
    }

    fun saveLoudness() {
        settings.saveLoudnessSettings(
            globalEnabled = loudnessGlobal,
            categoryEnabled = loudnessCategories,
        )
        // Applies to the playing track at once and wakes
        // background measurement when switched on.
        onApply()
    }

    // Audio focus (v3.33, Gemini P6): duck or pause when
    // another app needs the sound for a moment.
    var focusDuckMode by remember {
        mutableStateOf(settings.focusDuckMode)
    }

    fun saveFocusDuckMode() {
        settings.saveFocusDuckMode(focusDuckMode)
        // The service re-asks for focus with the new choice
        // at once (same apply command as EQ/transition).
        onApply()
    }

    fun saveTransition() {
        settings.saveTransitionSettings(
            mode = transitionMode,
            crossfadeSeconds = crossfadeSeconds.toInt(),
            allowNaatQawwali = allowNaatQawwaliCrossfade,
        )
        // The service re-reads the choice and cancels any fade
        // already running, so a change mid-fade is safe.
        onApply()
    }

    fun save() {
        settings.saveEqualizer(
            enabled = enabled,
            preset = preset,
            customBands = customBands,
            bassStrength = bass.toInt(),
        )
        settings.saveEqOutputPresets(
            autoOutput = autoOutput,
            routePresets = routePresets,
            categoryPresets = categoryPresets,
        )
        onApply()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(R.string.eq_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() },
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.eq_on),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
            )
            val eqOnLabel = stringResource(R.string.eq_on)
            Switch(
                checked = enabled,
                onCheckedChange = { enabled = it; save() },
                modifier = Modifier.semantics {
                    contentDescription = eqOnLabel
                },
            )
        }
        // Automatic EQ per output / category (opt-in, v2.60).
        Text(
            stringResource(R.string.eq_auto_title),
            style = MaterialTheme.typography.titleMedium,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.eq_auto_output),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
            )
            val autoLabel = stringResource(R.string.eq_auto_output)
            Switch(
                checked = autoOutput,
                onCheckedChange = { autoOutput = it; save() },
                modifier = Modifier.semantics {
                    contentDescription = autoLabel
                },
            )
        }
        Text(
            stringResource(
                if (autoOutput) {
                    R.string.eq_auto_note
                } else {
                    R.string.eq_manual_active_note
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (autoOutput) {
            EqOutputRoute.entries.forEach { route ->
                Text(
                    stringResource(routeLabelRes(route)),
                    style = MaterialTheme.typography.bodyLarge,
                )
                PresetChipRow(
                    selected = routePresets[route],
                    allowNone = false,
                    onSelect = { name ->
                        if (name != null) {
                            routePresets = routePresets + (route to name)
                            save()
                        }
                    },
                )
            }
            Text(
                stringResource(R.string.eq_category_override_title),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                stringResource(R.string.eq_category_override_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ContentCategory.entries.forEach { category ->
                Text(stringResource(category.labelRes), style = MaterialTheme.typography.bodyLarge)
                PresetChipRow(
                    selected = categoryPresets[category],
                    allowNone = true,
                    onSelect = { name ->
                        categoryPresets = categoryPresets + (category to name)
                        save()
                    },
                )
            }
            Text(
                stringResource(R.string.eq_guard_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = {
                autoOutput = false
                save()
            }) { Text(stringResource(R.string.eq_use_manual)) }
        }
        Text(
            stringResource(R.string.eq_manual_title),
            style = MaterialTheme.typography.titleMedium,
        )
        // Preset chips, two rows. Paused while automatic EQ is on,
        // so what plays is never a surprise mix of both.
        // v3.80 360px: chips wrap, never clip.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            run {
                EqualizerPresets.PRESETS.keys.forEach { name ->
                    FilterChip(
                        selected = preset == name,
                        enabled = !autoOutput,
                        onClick = {
                            preset = name
                            bands = if (name == "Custom") {
                                customBands
                            } else {
                                EqualizerPresets.PRESETS.getValue(name)
                            }
                            save()
                        },
                        label = { Text(stringResource(presetLabelRes(name))) },
                    )
                }
            }
        }
        // What the selected preset means, in plain words.
        Text(
            stringResource(presetDescriptionRes(preset)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // Vertical band sliders.
        // v4.24: bands run 60Hz to 14kHz left-to-right;
        // preset/category/speed chips and switches stay RTL.
        MediaLtr {
        Row(
            modifier = Modifier.fillMaxWidth().height(220.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            bands.forEachIndexed { index, level ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    val bandLabel = stringResource(
                        R.string.eq_band, EqualizerPresets.BAND_LABELS[index],
                    )
                    val bandState = stringResource(
                        R.string.slider_db_state,
                        String.format(
                            EffectiveAppLanguage.locale(),
                            "%.1f", level / 100f,
                        ),
                    )
                    Box(
                        modifier = Modifier.height(170.dp).width(48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        MediaLtr {
                        Slider(
                            value = level.toFloat(),
                            onValueChange = { value ->
                                bands = bands.toMutableList().apply {
                                    this[index] = value.toInt()
                                }
                                // A hand-moved slider is the Custom
                                // curve from now on.
                                customBands = bands
                                preset = "Custom"
                            },
                            onValueChangeFinished = { save() },
                            valueRange = -1500f..1500f,
                            enabled = enabled && !autoOutput,
                            modifier = Modifier
                                .width(160.dp)
                                .graphicsLayer { rotationZ = -90f }
                                .semantics {
                                    contentDescription = bandLabel
                                    stateDescription = bandState
                                    // TalkBack step (v4.37):
                                    // exactly 0.5dB per
                                    // accessibility move, not
                                    // a large slice of 30dB.
                                    setProgress { requested ->
                                        if (enabled &&
                                            !autoOutput
                                        ) {
                                            bands = bands
                                                .toMutableList()
                                                .apply {
                                                    this[index] =
                                                        EqTalkBackPolicy
                                                            .quantisedStep(
                                                                requested,
                                                                level
                                                                    .toFloat(),
                                                                -1500f,
                                                                1500f,
                                                            ).toInt()
                                                }
                                            customBands = bands
                                            preset = "Custom"
                                            save()
                                            true
                                        } else {
                                            false
                                        }
                                    }
                                },
                        )
                        }
                    }
                    Text(
                        EqualizerPresets.BAND_LABELS[index],
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        }
        Text(stringResource(R.string.eq_bass_boost), style = MaterialTheme.typography.titleMedium)
        val bassLabel = stringResource(R.string.eq_bass_boost)
        val bassState = stringResource(
            R.string.slider_db_state,
            String.format(
                EffectiveAppLanguage.locale(),
                "%.1f", bass / 100f,
            ),
        )
        // v4.24: bass slider geometry only; its label stays RTL.
        MediaLtr {
        Slider(
            value = bass,
            onValueChange = { bass = it },
            onValueChangeFinished = { save() },
            valueRange = 0f..1000f,
            enabled = enabled && !autoOutput,
            modifier = Modifier.semantics {
                contentDescription = bassLabel
                stateDescription = bassState
                // TalkBack step (v4.37): 0.5dB per move.
                setProgress { requested ->
                    if (enabled && !autoOutput) {
                        bass = EqTalkBackPolicy.quantisedStep(
                            requested, bass, 0f, 1000f,
                        )
                        save()
                        true
                    } else {
                        false
                    }
                }
            },
        )
        }
        OutlinedButton(enabled = !autoOutput, onClick = {
            preset = "Normal"
            bands = EqualizerPresets.PRESETS.getValue("Normal")
            bass = 0f
            // Custom is deliberately kept — see the note below.
            save()
        }) { Text(stringResource(R.string.eq_reset)) }
        Text(
            stringResource(R.string.eq_custom_kept_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Text(stringResource(R.string.eq_playback_speed), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(R.string.eq_speed_category_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ContentCategory.entries.forEach { category ->
                FilterChip(
                    selected = speedCategory == category,
                    onClick = { speedCategory = category },
                    label = { Text(stringResource(category.labelRes)) },
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AudioFxPolicy.MUSIC_SPEEDS.forEach { value ->
                FilterChip(
                    selected = speeds[speedCategory] == value,
                    onClick = { onSpeedChange(speedCategory, value) },
                    label = { Text("${value}x") },
                )
            }
        }
        // Track transition (v2.70): off / gapless / crossfade.
        Text(
            stringResource(R.string.transition_title),
            style = MaterialTheme.typography.titleMedium,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = transitionMode == TransitionMode.OFF,
                onClick = {
                    transitionMode = TransitionMode.OFF
                    saveTransition()
                },
                label = { Text(stringResource(R.string.transition_off)) },
            )
            FilterChip(
                selected = transitionMode == TransitionMode.GAPLESS,
                onClick = {
                    transitionMode = TransitionMode.GAPLESS
                    saveTransition()
                },
                label = {
                    Text(stringResource(R.string.transition_gapless))
                },
            )
            FilterChip(
                selected = transitionMode == TransitionMode.CROSSFADE,
                onClick = {
                    transitionMode = TransitionMode.CROSSFADE
                    saveTransition()
                },
                label = {
                    Text(stringResource(R.string.transition_crossfade))
                },
            )
        }
        Text(
            stringResource(R.string.transition_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (transitionMode == TransitionMode.CROSSFADE) {
            Text(
                stringResource(
                    R.string.transition_seconds,
                    crossfadeSeconds.toInt(),
                ),
                style = MaterialTheme.typography.bodyLarge,
            )
            val secondsLabel = stringResource(
                R.string.transition_seconds, crossfadeSeconds.toInt(),
            )
            // v4.24: crossfade slider geometry only; label/switch stay RTL.
            MediaLtr {
            Slider(
                value = crossfadeSeconds,
                onValueChange = { crossfadeSeconds = it },
                onValueChangeFinished = { saveTransition() },
                valueRange = 2f..12f,
                steps = 9,
                modifier = Modifier.semantics {
                    contentDescription = secondsLabel
                },
            )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(
                        R.string.transition_allow_naat_qawwali,
                    ),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyLarge,
                )
                val allowLabel = stringResource(
                    R.string.transition_allow_naat_qawwali,
                )
                Switch(
                    checked = allowNaatQawwaliCrossfade,
                    onCheckedChange = {
                        allowNaatQawwaliCrossfade = it
                        saveTransition()
                    },
                    modifier = Modifier.semantics {
                        contentDescription = allowLabel
                    },
                )
            }
            Text(
                stringResource(R.string.transition_naat_qawwali_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // Loudness normalisation (v2.72): measured per track,
        // global switch plus one switch per section.
        Text(
            stringResource(R.string.loudness_title),
            style = MaterialTheme.typography.titleMedium,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.loudness_global),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
            )
            val loudnessLabel =
                stringResource(R.string.loudness_global)
            Switch(
                checked = loudnessGlobal,
                onCheckedChange = {
                    loudnessGlobal = it
                    saveLoudness()
                },
                modifier = Modifier.semantics {
                    contentDescription = loudnessLabel
                },
            )
        }
        Text(
            stringResource(R.string.loudness_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (loudnessGlobal) {
            ContentCategory.entries.forEach { category ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(
                            R.string.loudness_category,
                            stringResource(category.labelRes),
                        ),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    val categoryLabel = stringResource(
                        R.string.loudness_category,
                        stringResource(category.labelRes),
                    )
                    Switch(
                        checked = loudnessCategories[category] ?: true,
                        onCheckedChange = { checked ->
                            loudnessCategories =
                                loudnessCategories +
                                    (category to checked)
                            saveLoudness()
                        },
                        modifier = Modifier.semantics {
                            contentDescription = categoryLabel
                        },
                    )
                }
            }
            Text(
                stringResource(R.string.loudness_category_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // Safe volume booster defaults (v3.59): per output, per-song
        // value in Now Playing / Library menu overrides these.
        Text(
            stringResource(R.string.v359_boost_defaults_title),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            stringResource(R.string.v359_boost_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        var boostSpeaker by remember { mutableStateOf(settings.boostSpeakerDb) }
        var boostHeadphone by remember { mutableStateOf(settings.boostHeadphoneDb) }
        var boostCar by remember { mutableStateOf(settings.boostCarDb) }
        BoostRow(R.string.v359_boost_speaker, boostSpeaker, boostSpeaker, 6f, allowDefault = false) {
            boostSpeaker = it ?: 0f; settings.boostSpeakerDb = boostSpeaker; onApply()
        }
        BoostRow(R.string.v359_boost_headphone, boostHeadphone, boostHeadphone, 10f, allowDefault = false) {
            boostHeadphone = it ?: 0f; settings.boostHeadphoneDb = boostHeadphone; onApply()
        }
        BoostRow(R.string.v359_boost_car, boostCar, boostCar, 10f, allowDefault = false) {
            boostCar = it ?: 0f; settings.boostCarDb = boostCar; onApply()
        }
        if (boostHeadphone > 6f || boostCar > 6f) {
            Text(
                stringResource(R.string.v359_boost_warning),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        // Audio focus (v3.33): a call always pauses; this
        // choice is only for short prompts and alerts.
        Text(
            stringResource(R.string.audio_focus_title),
            style = MaterialTheme.typography.titleMedium,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = focusDuckMode == FocusDuckMode.DUCK,
                onClick = {
                    focusDuckMode = FocusDuckMode.DUCK
                    saveFocusDuckMode()
                },
                label = {
                    Text(stringResource(R.string.audio_focus_duck))
                },
            )
            FilterChip(
                selected = focusDuckMode == FocusDuckMode.PAUSE,
                onClick = {
                    focusDuckMode = FocusDuckMode.PAUSE
                    saveFocusDuckMode()
                },
                label = {
                    Text(stringResource(R.string.audio_focus_pause))
                },
            )
        }
        Text(
            stringResource(R.string.audio_focus_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(R.string.eq_no_hardware_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** v4.20: chip label localized; stored key unchanged. */
private fun presetLabelRes(preset: String): Int = when (preset) {
    "Bass Boost" -> R.string.eq_preset_label_bass_boost
    "Club / Desi Beat" -> R.string.eq_preset_label_club
    "Pop" -> R.string.eq_preset_label_pop
    "Rock" -> R.string.eq_preset_label_rock
    "Vocal" -> R.string.eq_preset_label_vocal
    "Classical" -> R.string.eq_preset_label_classical
    "Custom" -> R.string.eq_preset_label_custom
    else -> R.string.eq_preset_label_normal
}

/** Plain-words description of each preset, shown under the chips. */
private fun presetDescriptionRes(preset: String): Int = when (preset) {
    "Bass Boost" -> R.string.eq_preset_bass_boost
    "Club / Desi Beat" -> R.string.eq_preset_club
    "Pop" -> R.string.eq_preset_pop
    "Rock" -> R.string.eq_preset_rock
    "Vocal" -> R.string.eq_preset_vocal
    "Classical" -> R.string.eq_preset_classical
    "Custom" -> R.string.eq_preset_custom
    else -> R.string.eq_preset_normal
}

/** One horizontally scrolling row of preset chips (plus optional None). */
@Composable
private fun PresetChipRow(
    selected: String?,
    allowNone: Boolean,
    onSelect: (String?) -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
    ) {
        if (allowNone) {
            FilterChip(
                selected = selected == null,
                onClick = { onSelect(null) },
                label = { Text(stringResource(R.string.eq_override_none)) },
            )
        }
        EqualizerPresets.PRESETS.keys.forEach { name ->
            FilterChip(
                selected = selected == name,
                onClick = { onSelect(name) },
                label = { Text(stringResource(presetLabelRes(name))) },
            )
        }
    }
}

/** Plain-words label of each output route. */
private fun routeLabelRes(route: EqOutputRoute): Int = when (route) {
    EqOutputRoute.SPEAKER -> R.string.eq_route_speaker
    EqOutputRoute.WIRED -> R.string.eq_route_wired
    EqOutputRoute.BLUETOOTH_CAR -> R.string.eq_route_bluetooth_car
}

/**
 * TalkBack stepping for the EQ band and bass sliders
 * (v4.37). Slider values are hundredths of a decibel
 * (band -1500..1500, bass 0..1000), so one accessibility
 * move is exactly 0.5dB = 50 units from the current value
 * toward the requested one — never the platform's large
 * default jump. An exact request for either end is
 * honoured, and the result always stays inside the range.
 * Pure maths, unit-tested; touch dragging is unchanged.
 */
internal object EqTalkBackPolicy {

    /** 0.5dB in slider units (hundredths of a decibel). */
    const val STEP_UNITS = 50f

    fun quantisedStep(
        requested: Float,
        current: Float,
        min: Float,
        max: Float,
    ): Float {
        val wanted = requested.coerceIn(min, max)
        if (wanted == min || wanted == max) return wanted
        val stepped = when {
            wanted > current -> current + STEP_UNITS
            wanted < current -> current - STEP_UNITS
            else -> current
        }
        return stepped.coerceIn(min, max)
    }
}
