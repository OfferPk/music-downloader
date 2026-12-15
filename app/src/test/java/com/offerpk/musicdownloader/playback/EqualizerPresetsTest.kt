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
}
