package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.ContentCategory
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure gain/clamp/measurement maths for loudness normalisation
 * (v2.72). The rules pinned here: unknown or disabled means
 * exactly gain 1 (no fake gain), loud tracks attenuate toward
 * the target, quiet tracks boost only within the boost cap and
 * the measured-peak clipping guard, and sections switch
 * independently.
 */
class LoudnessNormalizationTest {

    private val eps = 0.001

    @Test fun unknownOrDisabledIsExactlyUnity() {
        assertEquals(
            0.0,
            LoudnessPolicy.gainDb(enabled = true, measurement = null),
            eps,
        )
        assertEquals(
            1f,
            LoudnessPolicy.gainLinear(enabled = true, measurement = null),
            0.0001f,
        )
        val loud = LoudnessMeasurement(-8.0, -0.5)
        assertEquals(
            0.0,
            LoudnessPolicy.gainDb(enabled = false, measurement = loud),
            eps,
        )
        // Invalid measurements are unknown, never a guessed gain.
        assertEquals(
            0.0,
            LoudnessPolicy.gainDb(
                enabled = true,
                measurement = LoudnessMeasurement(Double.NaN, -1.0),
            ),
            eps,
        )
        assertEquals(
            0.0,
            LoudnessPolicy.gainDb(
                enabled = true,
                measurement = LoudnessMeasurement(-16.0, Double.NaN),
            ),
            eps,
        )
    }

    @Test fun loudTrackAttenuatesTowardTarget() {
        // -8 LUFS is 8 dB over the -16 target: pull down 8 dB.
        val gainDb = LoudnessPolicy.gainDb(
            enabled = true,
            measurement = LoudnessMeasurement(-8.0, -0.5),
        )
        assertEquals(-8.0, gainDb, eps)
        assertEquals(
            0.398,
            LoudnessPolicy.gainLinear(
                enabled = true,
                measurement = LoudnessMeasurement(-8.0, -0.5),
            ).toDouble(),
            0.001,
        )
    }

    @Test fun attenuationIsCapped() {
        // -2 LUFS wants -14 dB; the cap keeps it at -12 dB so a
        // very loud track is tamed, not buried.
        assertEquals(
            -12.0,
            LoudnessPolicy.gainDb(
                enabled = true,
                measurement = LoudnessMeasurement(-2.0, -0.1),
            ),
            eps,
        )
    }

    @Test fun quietTrackBoostsWithinBoostCap() {
        // -26 LUFS wants +10 dB; boost cap is +6 dB and the
        // -12 dBFS peak leaves room for all of it.
        assertEquals(
            6.0,
            LoudnessPolicy.gainDb(
                enabled = true,
                measurement = LoudnessMeasurement(-26.0, -12.0),
            ),
            eps,
        )
    }

    @Test fun peakGuardLimitsBoost() {
        // Same quiet track, but its peak is already -3 dBFS:
        // only +2 dB fits under the -1 dBFS ceiling.
        assertEquals(
            2.0,
            LoudnessPolicy.gainDb(
                enabled = true,
                measurement = LoudnessMeasurement(-26.0, -3.0),
            ),
            eps,
        )
        // Peak already at the ceiling: no boost at all.
        assertEquals(
            0.0,
            LoudnessPolicy.gainDb(
                enabled = true,
                measurement = LoudnessMeasurement(-26.0, -1.0),
            ),
            eps,
        )
    }

    @Test fun peakAboveFullScaleIsPulledUnderCeiling() {
        // Quiet on average but the decoded peak is +2 dBFS: the
        // clipping guard wins over the loudness target.
        assertEquals(
            -3.0,
            LoudnessPolicy.gainDb(
                enabled = true,
                measurement = LoudnessMeasurement(-20.0, 2.0),
            ),
            eps,
        )
    }

    @Test fun eqHeadroomOnlyReducesBoost() {
        val quiet = LoudnessMeasurement(-26.0, -6.0)
        assertEquals(
            5.0,
            LoudnessPolicy.gainDb(enabled = true, measurement = quiet),
            eps,
        )
        assertEquals(
            2.0,
            LoudnessPolicy.gainDb(
                enabled = true,
                measurement = quiet,
                extraHeadroomDb = 3.0,
            ),
            eps,
        )
        // A loud track's cut is unchanged by EQ headroom.
        val loud = LoudnessMeasurement(-8.0, -0.5)
        assertEquals(
            -8.0,
            LoudnessPolicy.gainDb(
                enabled = true,
                measurement = loud,
                extraHeadroomDb = 3.0,
            ),
            eps,
        )
    }

    @Test fun sectionsSwitchIndependently() {
        val categoryEnabled = { category: ContentCategory ->
            category != ContentCategory.NAAT
        }
        assertTrue(
            LoudnessPolicy.isEnabled(
                globalEnabled = true,
                category = ContentCategory.SONGS,
                categoryEnabled = categoryEnabled,
            ),
        )
        assertFalse(
            LoudnessPolicy.isEnabled(
                globalEnabled = true,
                category = ContentCategory.NAAT,
                categoryEnabled = categoryEnabled,
            ),
        )
        assertTrue(
            LoudnessPolicy.isEnabled(
                globalEnabled = true,
                category = ContentCategory.QAWWALI,
                categoryEnabled = categoryEnabled,
            ),
        )
        // Global off wins over every section; a stream (null
        // category) is never normalised.
        assertFalse(
            LoudnessPolicy.isEnabled(
                globalEnabled = false,
                category = ContentCategory.SONGS,
                categoryEnabled = { true },
            ),
        )
        assertFalse(
            LoudnessPolicy.isEnabled(
                globalEnabled = true,
                category = null,
                categoryEnabled = { true },
            ),
        )
    }

    @Test fun measurementMustMatchTheExactFile() {
        assertTrue(
            LoudnessPolicy.isMeasurementCurrent(
                measuredFileSize = 1_000L,
                measuredFileModifiedAt = 42L,
                currentFileSize = 1_000L,
                currentFileModifiedAt = 42L,
            ),
        )
        // Replaced file (size or mtime moved): stale, gain 1
        // until re-measured.
        assertFalse(
            LoudnessPolicy.isMeasurementCurrent(1_000L, 42L, 1_001L, 42L),
        )
        assertFalse(
            LoudnessPolicy.isMeasurementCurrent(1_000L, 42L, 1_000L, 43L),
        )
        assertFalse(
            LoudnessPolicy.isMeasurementCurrent(null, null, 1_000L, 42L),
        )
        assertFalse(
            LoudnessPolicy.isMeasurementCurrent(0L, 42L, 0L, 42L),
        )
    }

    @Test fun pcm16GainClampsInsteadOfWrapping() {
        // v3.59 soft limiter: peaks are held below full scale,
        // never wrapped and never hard-clipped at the rail.
        val limited = LoudnessPolicy.applyGainToPcm16(30_000, 2f)
        assertTrue(limited in 24_000..32_767)
        val limitedNeg = LoudnessPolicy.applyGainToPcm16(-30_000, 2f)
        assertTrue(limitedNeg in -32_768..-24_000)
        assertEquals(5_000, LoudnessPolicy.applyGainToPcm16(10_000, 0.5f))
        assertEquals(10_000, LoudnessPolicy.applyGainToPcm16(10_000, 1f))
        // Invalid gain is untouched, never silence or a blast.
        assertEquals(
            10_000,
            LoudnessPolicy.applyGainToPcm16(10_000, Float.NaN),
        )
        assertEquals(0.5f, LoudnessPolicy.applyGainToPcmFloat(0.25f, 2f), 0f)
        assertTrue(LoudnessPolicy.applyGainToPcmFloat(0.9f, 2f) in 0.75f..0.99f)
        assertTrue(LoudnessPolicy.applyGainToPcmFloat(-0.9f, 2f) in -0.99f..-0.75f)
        assertEquals(
            0f,
            LoudnessPolicy.applyGainToPcmFloat(Float.NaN, 2f),
            0f,
        )
    }

    @Test fun silenceAndShortAudioAreUnknown() {
        val silent = LoudnessAccumulator(48_000, 2)
        silent.addFrames(FloatArray(48_000 * 2), 0, 48_000)
        assertNull(silent.finish())

        val short = LoudnessAccumulator(48_000, 2)
        val frames = sineFrames(48_000, 2, seconds = 0.1, amplitude = 0.5)
        short.addFrames(frames, 0, frames.size / 2)
        assertNull(short.finish())

        // Surround layouts are not guessed at.
        val surround = LoudnessAccumulator(48_000, 6)
        val surroundFrames = FloatArray(48_000 * 6) { 0.25f }
        surround.addFrames(surroundFrames, 0, 48_000)
        assertNull(surround.finish())
    }

    @Test fun sineMeasuresNearExpectedLoudnessAndPeak() {
        val accumulator = LoudnessAccumulator(48_000, 2)
        val frames = sineFrames(48_000, 2, seconds = 2.0, amplitude = 0.5)
        // Feed in uneven chunks: chunking must not matter.
        var offset = 0
        var chunkFrames = 1_000
        while (offset < frames.size) {
            val count = minOf(chunkFrames, (frames.size - offset) / 2)
            accumulator.addFrames(frames, offset, count)
            offset += count * 2
            chunkFrames += 777
        }
        val measurement = accumulator.finish()
        assertNotNull(measurement)
        measurement!!
        // Stereo 1 kHz sine at amplitude 0.5: peak -6.02 dBFS,
        // integrated roughly -6.7 LUFS before K-weighting colour.
        assertEquals(-6.02, measurement.peakDbfs, 0.05)
        assertTrue(
            "LUFS ${measurement.integratedLufs} out of range",
            measurement.integratedLufs in -8.5..-5.0,
        )
    }

    @Test fun gatingIgnoresLongSilence() {
        val accumulator = LoudnessAccumulator(48_000, 2)
        val loud = sineFrames(48_000, 2, seconds = 2.0, amplitude = 0.5)
        accumulator.addFrames(loud, 0, loud.size / 2)
        // Eight seconds of silence must not drag the integrated
        // loudness down: the gates drop those blocks.
        accumulator.addFrames(FloatArray(48_000 * 8 * 2), 0, 48_000 * 8)
        val measurement = accumulator.finish()
        assertNotNull(measurement)
        assertTrue(
            "LUFS ${measurement!!.integratedLufs} dragged by silence",
            measurement.integratedLufs in -9.5..-5.0,
        )
    }

    @Test fun quietSineGetsCappedBoost() {
        val accumulator = LoudnessAccumulator(44_100, 1)
        val frames = sineFrames(44_100, 1, seconds = 2.0, amplitude = 0.01)
        accumulator.addFrames(frames, 0, frames.size)
        val measurement = accumulator.finish()
        assertNotNull(measurement)
        // Very quiet: the +6 dB boost cap applies, no more.
        assertEquals(
            6.0,
            LoudnessPolicy.gainDb(
                enabled = true,
                measurement = measurement,
            ),
            eps,
        )
    }

    private fun sineFrames(
        sampleRate: Int,
        channels: Int,
        seconds: Double,
        amplitude: Double,
    ): FloatArray {
        val frameCount = (sampleRate * seconds).toInt()
        val out = FloatArray(frameCount * channels)
        for (frame in 0 until frameCount) {
            val value = (
                amplitude *
                    sin(2.0 * PI * 1_000.0 * frame / sampleRate)
                ).toFloat()
            for (channel in 0 until channels) {
                out[frame * channels + channel] = value
            }
        }
        return out
    }
}
