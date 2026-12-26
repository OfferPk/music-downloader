package com.offerpk.musicdownloader.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class EqualizerPresetsTest {
    @Test fun presetsHaveFiveBands() {
        EqualizerPresets.PRESETS.values.forEach { assertEquals(5, it.size) }
    }
    @Test fun customCsvParsedAndClamped() {
        assertEquals(
            listOf(1500, -1500, 0, 100, 200),
            EqualizerPresets.levelsFor("Custom", "9999,-9999,0,100,200"),
        )
    }
    @Test fun unknownPresetFallsBackNormal() {
        assertEquals(
            EqualizerPresets.PRESETS["Normal"],
            EqualizerPresets.levelsFor("Nope", ""),
        )
    }
    @Test fun customCurveSurvivesPresetChoice() {
        // Choosing a named preset returns that preset's levels and
        // leaves the saved Custom curve untouched for later.
        val custom = "100,200,300,400,500"
        assertEquals(
            EqualizerPresets.PRESETS["Bass Boost"],
            EqualizerPresets.levelsFor("Bass Boost", custom),
        )
        assertEquals(
            listOf(100, 200, 300, 400, 500),
            EqualizerPresets.levelsFor("Custom", custom),
        )
    }
    @Test fun classicalPresetExactCurveBeforeCustom() {
        // v3.76: gentle smile, middle near natural; Custom
        // stays last so the user's own curve keeps its place.
        assertEquals(
            listOf(400, 300, 100, 200, 400),
            EqualizerPresets.PRESETS["Classical"],
        )
        assertEquals(
            "Classical",
            AudioFxPolicy.normalizePreset("Classical"),
        )
        assertEquals(
            listOf(400, 300, 100, 200, 400),
            EqualizerPresets.levelsFor(
                "Classical", "100,200,300,400,500",
            ),
        )
        val names = EqualizerPresets.PRESETS.keys.toList()
        assertEquals("Custom", names.last())
        assertEquals(names.lastIndex - 1, names.indexOf("Classical"))
    }
    @Test fun damagedCustomCsvRepairedBandByBand() {
        assertEquals(
            listOf(100, 0, 300, 0, 0),
            EqualizerPresets.levelsFor("Custom", "100,x,300"),
        )
    }
}
