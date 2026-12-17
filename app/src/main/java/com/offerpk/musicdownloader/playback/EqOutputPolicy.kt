package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.ContentCategory
import kotlin.math.roundToInt

/** Where the sound is going right now, for automatic EQ presets. */
enum class EqOutputRoute { SPEAKER, WIRED, BLUETOOTH_CAR }

/** Which rule produced the curve that is actually playing. */
enum class EqPresetSource { MANUAL, OUTPUT, CATEGORY }

/** The equalizer curve + bass strength resolved for one moment. */
data class ResolvedEqPreset(
    val levels: List<Int>,
    val bassStrength: Int,
    val source: EqPresetSource,
    val route: EqOutputRoute,
    val presetName: String,
)

/**
 * Pure decisions behind per-output / per-category equalizer presets
 * (v2.60), kept Android-free so unit tests can pin them down.
 *
 * The rules that matter:
 *  - automatic output EQ is opt-in: with it off the manual preset /
 *    Custom curve plays exactly as before, untouched by any guard;
 *  - with it on, an optional per-category override (Songs / Naat /
 *    Qawwali) wins over the output preset, and a category with no
 *    override — or a podcast/preview with no category at all —
 *    falls back to the output preset, so one section's curve can
 *    never leak into another section or a stream;
 *  - automatic curves pass a clipping guard: no band boosts past
 *    the output's safe cap (a phone speaker gets far less bass
 *    boost than wired headphones), the average boost is scaled
 *    back to leave headroom, and bass strength is capped per
 *    output. Cuts (negative levels) are never changed;
 *  - route / category changes ramp through interpolated steps
 *    instead of jumping, so the sound glides to the new curve.
 *
 * This only ever chooses an EQ curve. It never touches queues,
 * so category playback isolation is exactly as before.
 */
object EqOutputPolicy {

    /** Sensible starting preset per output until the user changes it. */
    val DEFAULT_ROUTE_PRESETS: Map<EqOutputRoute, String> = mapOf(
        EqOutputRoute.SPEAKER to "Vocal",
        EqOutputRoute.WIRED to "Pop",
        EqOutputRoute.BLUETOOTH_CAR to "Club / Desi Beat",
    )

    /** Highest single-band boost (millibels) each output may get. */
    private val MAX_BOOST: Map<EqOutputRoute, Int> = mapOf(
        EqOutputRoute.SPEAKER to 600,
        EqOutputRoute.WIRED to 1000,
        EqOutputRoute.BLUETOOTH_CAR to 900,
    )

    /** Highest bass-boost strength (0..1000) each output may get. */
    private val MAX_BASS: Map<EqOutputRoute, Int> = mapOf(
        EqOutputRoute.SPEAKER to 200,
        EqOutputRoute.WIRED to 600,
        EqOutputRoute.BLUETOOTH_CAR to 700,
    )

    /**
     * Average boost (millibels across all five bands) an automatic
     * curve may keep. Above this the positive bands scale down
     * together, leaving headroom so loud tracks do not clip.
     */
    const val MAX_AVERAGE_BOOST = 400

    /** Steps a route/category change ramps through. */
    const val TRANSITION_STEPS = 6

    /** Bluetooth/car wins over wired, wired over the phone speaker. */
    fun classifyRoute(
        hasBluetoothOutput: Boolean,
        hasWiredOutput: Boolean,
    ): EqOutputRoute = when {
        hasBluetoothOutput -> EqOutputRoute.BLUETOOTH_CAR
        hasWiredOutput -> EqOutputRoute.WIRED
        else -> EqOutputRoute.SPEAKER
    }

    /** A stored route preset the UI knows, else that route's default. */
    fun normalizeRoutePreset(route: EqOutputRoute, name: String?): String =
        if (name != null && EqualizerPresets.PRESETS.containsKey(name)) {
            name
        } else {
            DEFAULT_ROUTE_PRESETS.getValue(route)
        }

    /**
     * A stored category override, or null for "no override".
     * Anything unknown is no override, never a guessed preset.
     */
    fun normalizeCategoryPreset(name: String?): String? =
        if (name != null && EqualizerPresets.PRESETS.containsKey(name)) {
            name
        } else {
            null
        }

    /**
     * Clipping guard for an automatic curve on [route]: cap each
     * band's boost, then scale all boosts down together if their
     * average still leaves too little headroom. Cuts pass through.
     */
    fun guardLevels(levels: List<Int>, route: EqOutputRoute): List<Int> {
        val cap = MAX_BOOST.getValue(route)
        val capped = AudioFxPolicy.sanitizeBands(levels).map { level ->
            if (level > cap) cap else level
        }
        val average = capped.average()
        if (average <= MAX_AVERAGE_BOOST) return capped
        val scale = MAX_AVERAGE_BOOST / average
        return capped.map { level ->
            if (level > 0) (level * scale).roundToInt() else level
        }
    }

    /** Bass strength capped for [route] (speaker bass distorts first). */
    fun guardBassStrength(strength: Int, route: EqOutputRoute): Int =
        AudioFxPolicy.sanitizeBassStrength(strength)
            .coerceAtMost(MAX_BASS.getValue(route))

    /**
     * Resolve what should play now. [category] is null for a
     * podcast/preview/nothing, which never gets a category override.
     * Manual mode returns the manual curve exactly as saved.
     */
    fun resolve(
        autoOutput: Boolean,
        route: EqOutputRoute,
        category: ContentCategory?,
        manualPreset: String,
        customCsv: String,
        manualBassStrength: Int,
        routePresets: Map<EqOutputRoute, String?>,
        categoryPresets: Map<ContentCategory, String?>,
    ): ResolvedEqPreset {
        if (!autoOutput) {
            val preset = AudioFxPolicy.normalizePreset(manualPreset)
            return ResolvedEqPreset(
                levels = EqualizerPresets.levelsFor(preset, customCsv),
                bassStrength =
                    AudioFxPolicy.sanitizeBassStrength(manualBassStrength),
                source = EqPresetSource.MANUAL,
                route = route,
                presetName = preset,
            )
        }
        val categoryPreset = category?.let {
            normalizeCategoryPreset(categoryPresets[it])
        }
        val preset = categoryPreset
            ?: normalizeRoutePreset(route, routePresets[route])
        return ResolvedEqPreset(
            levels = guardLevels(
                EqualizerPresets.levelsFor(preset, customCsv),
                route,
            ),
            bassStrength = guardBassStrength(manualBassStrength, route),
            source = if (categoryPreset != null) {
                EqPresetSource.CATEGORY
            } else {
                EqPresetSource.OUTPUT
            },
            route = route,
            presetName = preset,
        )
    }

    /**
     * Interpolated curves from [from] to [to] for a smooth apply.
     * The last step is exactly [to]; identical curves need one step.
     */
    fun transitionSteps(
        from: List<Int>,
        to: List<Int>,
        steps: Int = TRANSITION_STEPS,
    ): List<List<Int>> {
        val start = AudioFxPolicy.sanitizeBands(from)
        val target = AudioFxPolicy.sanitizeBands(to)
        if (start == target) return listOf(target)
        val count = steps.coerceIn(1, 12)
        return List(count) { index ->
            if (index == count - 1) {
                target
            } else {
                val fraction = (index + 1).toFloat() / count
                List(AudioFxPolicy.BAND_COUNT) { band ->
                    (start[band] + (target[band] - start[band]) * fraction)
                        .roundToInt()
                }
            }
        }
    }

    /** Interpolated bass strengths for the same smooth apply. */
    fun bassTransitionSteps(
        from: Int,
        to: Int,
        steps: Int = TRANSITION_STEPS,
    ): List<Int> {
        val start = AudioFxPolicy.sanitizeBassStrength(from)
        val target = AudioFxPolicy.sanitizeBassStrength(to)
        if (start == target) return listOf(target)
        val count = steps.coerceIn(1, 12)
        return List(count) { index ->
            if (index == count - 1) {
                target
            } else {
                val fraction = (index + 1).toFloat() / count
                (start + (target - start) * fraction).roundToInt()
            }
        }
    }
}
