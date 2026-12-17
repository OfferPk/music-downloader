package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.ContentCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EqOutputPolicyTest {

    private fun resolve(
        auto: Boolean = true,
        route: EqOutputRoute = EqOutputRoute.WIRED,
        category: ContentCategory? = ContentCategory.SONGS,
        manualPreset: String = "Rock",
        customCsv: String = "100,200,300,400,500",
        bass: Int = 800,
        routePresets: Map<EqOutputRoute, String?> = emptyMap(),
        categoryPresets: Map<ContentCategory, String?> = emptyMap(),
    ) = EqOutputPolicy.resolve(
        autoOutput = auto,
        route = route,
        category = category,
        manualPreset = manualPreset,
        customCsv = customCsv,
        manualBassStrength = bass,
        routePresets = routePresets,
        categoryPresets = categoryPresets,
    )

    @Test fun manualModePlaysManualCurveUntouched() {
        // Even on the speaker with a hot curve and full bass: manual
        // means manual, the guard only applies to automatic curves.
        val resolved = resolve(
            auto = false,
            route = EqOutputRoute.SPEAKER,
            manualPreset = "Custom",
            customCsv = "1500,1500,1500,1500,1500",
            bass = 1000,
        )
        assertEquals(EqPresetSource.MANUAL, resolved.source)
        assertEquals(listOf(1500, 1500, 1500, 1500, 1500), resolved.levels)
        assertEquals(1000, resolved.bassStrength)
    }

    @Test fun routeDefaultsAreSensiblePerOutput() {
        assertEquals(
            "Vocal",
            resolve(route = EqOutputRoute.SPEAKER).presetName,
        )
        assertEquals("Pop", resolve(route = EqOutputRoute.WIRED).presetName)
        assertEquals(
            "Club / Desi Beat",
            resolve(route = EqOutputRoute.BLUETOOTH_CAR).presetName,
        )
        assertEquals(
            EqPresetSource.OUTPUT,
            resolve(route = EqOutputRoute.SPEAKER).source,
        )
    }

    @Test fun storedRoutePresetWinsAndUnknownFallsBackToDefault() {
        val chosen = resolve(
            routePresets = mapOf(EqOutputRoute.WIRED to "Bass Boost"),
        )
        assertEquals("Bass Boost", chosen.presetName)
        val damaged = resolve(
            routePresets = mapOf(EqOutputRoute.WIRED to "Nope"),
        )
        assertEquals("Pop", damaged.presetName)
    }

    @Test fun categoryOverrideWinsOverOutputPreset() {
        val resolved = resolve(
            route = EqOutputRoute.BLUETOOTH_CAR,
            category = ContentCategory.NAAT,
            categoryPresets = mapOf(ContentCategory.NAAT to "Vocal"),
        )
        assertEquals(EqPresetSource.CATEGORY, resolved.source)
        assertEquals("Vocal", resolved.presetName)
    }

    @Test fun overrideNeverLeaksToOtherCategoryOrStream() {
        val overrides = mapOf(ContentCategory.NAAT to "Vocal")
        // Qawwali has no override: output preset, not Naat's Vocal.
        val qawwali = resolve(
            category = ContentCategory.QAWWALI,
            categoryPresets = overrides,
        )
        assertEquals(EqPresetSource.OUTPUT, qawwali.source)
        assertEquals("Pop", qawwali.presetName)
        // Podcast/preview (no category) likewise gets the output preset.
        val stream = resolve(category = null, categoryPresets = overrides)
        assertEquals(EqPresetSource.OUTPUT, stream.source)
        assertEquals("Pop", stream.presetName)
    }

    @Test fun unknownCategoryOverrideMeansNoOverride() {
        assertNull(EqOutputPolicy.normalizeCategoryPreset("Nope"))
        assertNull(EqOutputPolicy.normalizeCategoryPreset(null))
        assertNull(EqOutputPolicy.normalizeCategoryPreset(""))
        val resolved = resolve(
            categoryPresets = mapOf(ContentCategory.SONGS to "Nope"),
        )
        assertEquals(EqPresetSource.OUTPUT, resolved.source)
    }

    @Test fun customCurveCanBeAnOutputOrCategoryPreset() {
        val resolved = resolve(
            routePresets = mapOf(EqOutputRoute.WIRED to "Custom"),
            customCsv = "100,200,300,400,500",
        )
        assertEquals(listOf(100, 200, 300, 400, 500), resolved.levels)
    }

    @Test fun speakerGuardCapsBoostAndBass() {
        val guarded = EqOutputPolicy.guardLevels(
            listOf(1500, 1500, 0, -500, 1500),
            EqOutputRoute.SPEAKER,
        )
        assertTrue(guarded.all { it <= 600 })
        // Cuts are never changed by the guard.
        assertEquals(-500, guarded[3])
        assertEquals(
            200,
            EqOutputPolicy.guardBassStrength(1000, EqOutputRoute.SPEAKER),
        )
    }

    @Test fun guardScalesAverageBoostForHeadroom() {
        // Club on Bluetooth: under the per-band cap, but the average
        // boost is scaled back to the headroom limit.
        val guarded = EqOutputPolicy.guardLevels(
            EqualizerPresets.PRESETS.getValue("Club / Desi Beat"),
            EqOutputRoute.BLUETOOTH_CAR,
        )
        assertEquals(listOf(720, 400, 0, 320, 560), guarded)
        assertTrue(guarded.average() <= EqOutputPolicy.MAX_AVERAGE_BOOST)
    }

    @Test fun gentleCurvePassesGuardUnchanged() {
        val vocal = EqualizerPresets.PRESETS.getValue("Pop")
        assertEquals(
            vocal,
            EqOutputPolicy.guardLevels(vocal, EqOutputRoute.SPEAKER),
        )
    }

    @Test fun bassCapsPerOutput() {
        assertEquals(
            600,
            EqOutputPolicy.guardBassStrength(1000, EqOutputRoute.WIRED),
        )
        assertEquals(
            700,
            EqOutputPolicy.guardBassStrength(
                1000,
                EqOutputRoute.BLUETOOTH_CAR,
            ),
        )
        assertEquals(
            0,
            EqOutputPolicy.guardBassStrength(-50, EqOutputRoute.WIRED),
        )
    }

    @Test fun routeClassificationPrecedence() {
        assertEquals(
            EqOutputRoute.BLUETOOTH_CAR,
            EqOutputPolicy.classifyRoute(
                hasBluetoothOutput = true,
                hasWiredOutput = true,
            ),
        )
        assertEquals(
            EqOutputRoute.WIRED,
            EqOutputPolicy.classifyRoute(
                hasBluetoothOutput = false,
                hasWiredOutput = true,
            ),
        )
        assertEquals(
            EqOutputRoute.SPEAKER,
            EqOutputPolicy.classifyRoute(
                hasBluetoothOutput = false,
                hasWiredOutput = false,
            ),
        )
    }

    @Test fun transitionRampsSmoothlyToExactTarget() {
        val from = listOf(0, 0, 0, 0, 0)
        val to = listOf(600, -600, 300, 0, 1200)
        val steps = EqOutputPolicy.transitionSteps(from, to, steps = 6)
        assertEquals(6, steps.size)
        assertEquals(to, steps.last())
        // Monotonic per band: no overshoot past the target.
        steps.forEach { step ->
            step.forEachIndexed { band, level ->
                if (to[band] >= 0) {
                    assertTrue(level in 0..to[band])
                } else {
                    assertTrue(level in to[band]..0)
                }
            }
        }
    }

    @Test fun transitionWithSameCurveIsOneStep() {
        val curve = listOf(100, 200, 300, 400, 500)
        assertEquals(
            listOf(curve),
            EqOutputPolicy.transitionSteps(curve, curve),
        )
        assertEquals(listOf(500), EqOutputPolicy.bassTransitionSteps(500, 500))
    }

    @Test fun bassTransitionEndsExactAndBounded() {
        val steps = EqOutputPolicy.bassTransitionSteps(0, 700, steps = 6)
        assertEquals(6, steps.size)
        assertEquals(700, steps.last())
        assertTrue(steps.all { it in 0..700 })
        assertEquals(steps.sorted(), steps)
    }
}
