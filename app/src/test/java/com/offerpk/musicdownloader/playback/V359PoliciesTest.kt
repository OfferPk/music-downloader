package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.ContentCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V359PoliciesTest {
    @Test fun skipSanitizeDropsImpossibleSides() {
        val range = SkipRangePolicy.sanitize(10_000, 10_500, 180_000)
        assertEquals(10_000L, range.startMs)
        assertNull(range.endMs)
        assertEquals(SkipRange(), SkipRangePolicy.sanitize(0, 180_000, 180_000))
    }

    @Test fun skipEntryResumeInsideWins() {
        val range = SkipRange(15_000, 170_000)
        assertEquals(15_000L, SkipRangePolicy.entryPosition(range, 0, 180_000))
        assertEquals(60_000L, SkipRangePolicy.entryPosition(range, 60_000, 180_000))
        assertTrue(SkipRangePolicy.shouldAdvance(range, 170_000, 180_000))
        assertFalse(SkipRangePolicy.shouldAdvance(range, 169_999, 180_000))
    }

    @Test fun silenceRangeKeepsPadding() {
        // 2s silence, 3s sound, 2s silence in 20ms windows.
        val windows = List(100) { true } + List(150) { false } + List(100) { true }
        val range = SilenceTrimPolicy.range(windows, 7_000)
        assertEquals(1_750L, range?.startMs)
        assertEquals(5_250L, range?.endMs)
    }

    @Test fun silenceAllOrNoneIsNull() {
        assertNull(SilenceTrimPolicy.range(List(100) { true }, 2_000))
        assertNull(SilenceTrimPolicy.range(List(100) { false }, 2_000))
        assertTrue(SilenceTrimPolicy.isSilentPeak(0.001))
        assertFalse(SilenceTrimPolicy.isSilentPeak(0.5))
    }

    @Test fun boostPrecedenceAndSpeakerCap() {
        assertEquals(0f, VolumeBoostPolicy.effectiveDb(0f, 9f, EqOutputRoute.BLUETOOTH_CAR), 0.001f)
        assertEquals(9f, VolumeBoostPolicy.effectiveDb(null, 9f, EqOutputRoute.BLUETOOTH_CAR), 0.001f)
        assertEquals(6f, VolumeBoostPolicy.effectiveDb(10f, 0f, EqOutputRoute.SPEAKER), 0.001f)
        assertTrue(VolumeBoostPolicy.needsWarning(6.5f))
        assertFalse(VolumeBoostPolicy.needsWarning(6f))
    }

    @Test fun combinedGainCapsPeakAndUnmeasured() {
        // Peak -3 dBFS: boost capped at 2 dB to stay below -1.
        assertEquals(2.0, VolumeBoostPolicy.combinedGainDb(0.0, 9f, -3.0), 0.001)
        // Unmeasured: +6 cap.
        assertEquals(6.0, VolumeBoostPolicy.combinedGainDb(0.0, 10f, null), 0.001)
        // Loudness + boost never above +10 total.
        assertEquals(10.0, VolumeBoostPolicy.combinedGainDb(6.0, 9f, -20.0), 0.001)
    }

    @Test fun limiterNeverExceedsCeiling() {
        assertEquals(0.5f, VolumeBoostPolicy.limit(0.5f), 0.001f)
        assertTrue(VolumeBoostPolicy.limit(3f) < 1f)
        assertTrue(VolumeBoostPolicy.limit(-3f) > -1f)
        assertEquals(0f, VolumeBoostPolicy.limit(Float.NaN), 0.001f)
    }

    @Test fun carWindowWrapsMidnight() {
        assertTrue(CarAutoStartPolicy.inWindow(true, 22 * 60, 6 * 60, 23 * 60))
        assertTrue(CarAutoStartPolicy.inWindow(true, 22 * 60, 6 * 60, 5 * 60))
        assertFalse(CarAutoStartPolicy.inWindow(true, 22 * 60, 6 * 60, 12 * 60))
        assertTrue(CarAutoStartPolicy.inWindow(false, 0, 1, 12 * 60))
    }

    @Test fun carIdleAndDeviceGuards() {
        assertFalse(
            CarAutoStartPolicy.mayStart(
                masterEnabled = true, chosenDeviceMatches = true,
                anyDeviceChosen = true, isRecognisedCar = false,
                idleOnly = true, playerIdle = false, inWindow = true,
            ),
        )
        assertTrue(
            CarAutoStartPolicy.mayStart(
                masterEnabled = true, chosenDeviceMatches = true,
                anyDeviceChosen = true, isRecognisedCar = false,
                idleOnly = true, playerIdle = true, inWindow = true,
            ),
        )
        assertFalse(
            CarAutoStartPolicy.mayStart(
                masterEnabled = true, chosenDeviceMatches = false,
                anyDeviceChosen = true, isRecognisedCar = true,
                idleOnly = false, playerIdle = true, inWindow = true,
            ),
        )
        assertEquals(ContentCategory.NAAT, CarAutoStartPolicy.categoryFor(CarAutoSource.NAAT))
        assertNull(CarAutoStartPolicy.categoryFor(CarAutoSource.PLAYLIST))
        assertEquals(CarAutoSource.LAST, CarAutoStartPolicy.parseSource("junk"))
    }
}
