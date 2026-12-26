package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.BackupData
import com.offerpk.musicdownloader.data.BackupFormat
import com.offerpk.musicdownloader.data.BackupSettings
import com.offerpk.musicdownloader.data.backupSettingsFields
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 8D Bass player toggle (v3.67): PCM behaviour of the real-time
 * DSP — on/off, mono/stereo, silence, limiter, click-free ramp
 * and bit-exact bypass — plus the setting's backup round-trip.
 */
class Surround8dV367Test {

    private val sampleRate = 44_100

    private fun sine(
        seconds: Double,
        freqHz: Double,
        amplitude: Double = 0.5,
        channels: Int = 2,
    ): FloatArray {
        val frames = (seconds * sampleRate).toInt()
        val out = FloatArray(frames * channels)
        for (frame in 0 until frames) {
            val value = (sin(2.0 * PI * freqHz * frame / sampleRate) *
                amplitude).toFloat()
            for (channel in 0 until channels) {
                out[frame * channels + channel] = value
            }
        }
        return out
    }

    private fun rms(
        samples: FloatArray,
        channels: Int,
        channel: Int,
        fromSec: Double,
        untilSec: Double,
    ): Double {
        val from = (fromSec * sampleRate).toInt()
        val until = (untilSec * sampleRate).toInt()
        var sum = 0.0
        for (frame in from until until) {
            val v = samples[frame * channels + channel].toDouble()
            sum += v * v
        }
        return sqrt(sum / (until - from))
    }

    private fun enabledDsp(
        channels: Int,
        route: EqOutputRoute = EqOutputRoute.WIRED,
    ): Surround8dDsp = Surround8dDsp(sampleRate, channels).apply {
        setEnabled(
            enabled = true,
            bassAmount = Surround8dPolicy.bassAmount(route),
            immediate = true,
        )
    }

    @Test
    fun offIsBitExactStereoAndMono() {
        for (channels in listOf(1, 2)) {
            val input = sine(1.0, 440.0, channels = channels)
            val original = input.copyOf()
            val dsp = Surround8dDsp(sampleRate, channels)
            assertTrue(dsp.isBypassed)
            dsp.process(input, input.size / channels)
            assertTrue(
                "off must not touch a single sample",
                original.contentEquals(input),
            )
        }
    }

    @Test
    fun silenceInSilenceOutWhenOn() {
        val input = FloatArray(sampleRate * 2)
        enabledDsp(channels = 2).process(input, sampleRate)
        assertTrue(input.all { it == 0f })
    }

    @Test
    fun stereoOrbitsLeftAndRight() {
        // Identical channels in; the 10 s sweep peaks right at
        // ~2.5 s and left at ~7.5 s.
        val input = sine(9.0, 440.0, amplitude = 0.4)
        enabledDsp(channels = 2).process(input, input.size / 2)
        val rightWindowL = rms(input, 2, 0, 2.0, 3.0)
        val rightWindowR = rms(input, 2, 1, 2.0, 3.0)
        val leftWindowL = rms(input, 2, 0, 7.0, 8.0)
        val leftWindowR = rms(input, 2, 1, 7.0, 8.0)
        assertTrue(
            "right peak: R=$rightWindowR must exceed L=$rightWindowL",
            rightWindowR > rightWindowL * 1.5,
        )
        assertTrue(
            "left peak: L=$leftWindowL must exceed R=$leftWindowR",
            leftWindowL > leftWindowR * 1.5,
        )
    }

    @Test
    fun monoGetsBassAndReverbButNoFakePan() {
        val dry = sine(3.0, 60.0, amplitude = 0.3, channels = 1)
        val input = dry.copyOf()
        enabledDsp(channels = 1).process(input, input.size)
        assertFalse(
            "mono must still change (bass/reverb)",
            dry.contentEquals(input),
        )
        // Deep bass: low sine comes out stronger than it went in
        // once settled, despite the wet trim.
        val dryRms = rms(dry, 1, 0, 2.0, 3.0)
        val wetRms = rms(input, 1, 0, 2.0, 3.0)
        assertTrue(
            "bass boost: wet=$wetRms must exceed dry=$dryRms",
            wetRms > dryRms,
        )
        assertTrue(input.all { abs(it) <= 0.99f })
    }

    @Test
    fun speakerBassIsGentlerThanHeadphones() {
        assertTrue(
            Surround8dPolicy.bassAmount(EqOutputRoute.SPEAKER) <
                Surround8dPolicy.bassAmount(
                    EqOutputRoute.BLUETOOTH_CAR,
                ),
        )
        assertTrue(
            Surround8dPolicy.bassAmount(EqOutputRoute.BLUETOOTH_CAR) <
                Surround8dPolicy.bassAmount(EqOutputRoute.WIRED),
        )
        fun lowRms(route: EqOutputRoute): Double {
            val input = sine(3.0, 60.0, amplitude = 0.3, channels = 1)
            enabledDsp(channels = 1, route = route)
                .process(input, input.size)
            return rms(input, 1, 0, 2.0, 3.0)
        }
        assertTrue(
            lowRms(EqOutputRoute.WIRED) >
                lowRms(EqOutputRoute.SPEAKER),
        )
    }

    @Test
    fun limiterHoldsFullScaleAndBoostedInput() {
        // Full-scale low sine: bass + pan + reverb all push past
        // full scale; the limiter must hold every sample inside
        // it, with no sign wrap.
        val input = sine(4.0, 50.0, amplitude = 1.0)
        val dry = input.copyOf()
        enabledDsp(channels = 2).process(input, input.size / 2)
        assertTrue(input.all { abs(it) <= 0.99f })
        for (i in input.indices) {
            if (dry[i] > 0.9f) assertTrue(input[i] > 0f)
            if (dry[i] < -0.9f) assertTrue(input[i] < 0f)
        }

        // Loudness + volume boost at their combined cap upstream
        // (soft-limited to ~0.99), then 8D: still bounded.
        val boosted = sine(4.0, 50.0, amplitude = 0.9)
        for (i in boosted.indices) {
            boosted[i] = VolumeBoostPolicy.limit(boosted[i] * 3.17f)
        }
        enabledDsp(channels = 2).process(boosted, boosted.size / 2)
        assertTrue(boosted.all { abs(it) <= 0.99f })
    }

    @Test
    fun toggleRampsClickFreeAndOffReturnsBitExact() {
        val dsp = Surround8dDsp(sampleRate, 2)
        // One second dry (bypassed), then toggle on mid-song.
        val dryChunk = sine(1.0, 440.0)
        val dryCopy = dryChunk.copyOf()
        dsp.process(dryChunk, sampleRate)
        assertTrue(dryCopy.contentEquals(dryChunk))

        dsp.setEnabled(
            enabled = true,
            bassAmount = Surround8dPolicy.bassAmount(
                EqOutputRoute.WIRED,
            ),
        )
        val rampChunk = sine(2.0, 440.0)
        dsp.process(rampChunk, rampChunk.size / 2)
        // No click: sample-to-sample steps stay in the same
        // order as the dry sine's own maximum step.
        val dryMaxStep = 0.5 * 2.0 * PI * 440.0 / sampleRate
        var maxStep = 0.0
        for (frame in 1 until rampChunk.size / 2) {
            for (channel in 0 until 2) {
                val step = abs(
                    rampChunk[frame * 2 + channel] -
                        rampChunk[(frame - 1) * 2 + channel],
                ).toDouble()
                if (step > maxStep) maxStep = step
            }
        }
        assertTrue(
            "ramp step $maxStep vs dry $dryMaxStep",
            maxStep < dryMaxStep * 2.5,
        )
        assertFalse(dsp.isBypassed)

        // Toggle off: after the ramp the original sound returns
        // bit-exact, with no restart and no residue.
        dsp.setEnabled(enabled = false, bassAmount = 0f)
        val fadeChunk = sine(3.0, 440.0)
        dsp.process(fadeChunk, fadeChunk.size / 2)
        assertTrue(dsp.isBypassed)
        val after = sine(1.0, 440.0)
        val afterCopy = after.copyOf()
        dsp.process(after, sampleRate)
        assertTrue(afterCopy.contentEquals(after))
    }

    @Test
    fun chunkBoundariesAreInvisible() {
        val whole = sine(3.0, 220.0, amplitude = 0.4)
        val chunked = whole.copyOf()
        enabledDsp(channels = 2).process(whole, whole.size / 2)
        val dsp = enabledDsp(channels = 2)
        var frame = 0
        val totalFrames = chunked.size / 2
        while (frame < totalFrames) {
            val frames = minOf(1024, totalFrames - frame)
            val slice = chunked.copyOfRange(
                frame * 2, (frame + frames) * 2,
            )
            dsp.process(slice, frames)
            slice.copyInto(chunked, frame * 2)
            frame += frames
        }
        assertTrue(whole.contentEquals(chunked))
    }

    @Test
    fun nonFiniteInputStaysFinite() {
        val input = sine(1.0, 440.0)
        input[100] = Float.NaN
        input[101] = Float.POSITIVE_INFINITY
        input[5000] = Float.NEGATIVE_INFINITY
        enabledDsp(channels = 2).process(input, input.size / 2)
        assertTrue(input.all { it.isFinite() && abs(it) <= 0.99f })
    }

    @Test
    fun panLawIsEqualPowerWithUnityCentre() {
        val centre = Surround8dPolicy.panGains(0.0)
        assertEquals(1f, centre.first, 0.001f)
        assertEquals(1f, centre.second, 0.001f)
        for (step in 0 until 64) {
            val (l, r) = Surround8dPolicy.panGains(
                step * 2.0 * PI / 64,
            )
            // Equal power: L^2 + R^2 constant, neither channel
            // ever boosted past the normalised peak.
            assertEquals(2.0, (l * l + r * r).toDouble(), 0.01)
            assertTrue(l in 0f..1.42f && r in 0f..1.42f)
        }
    }

    @Test
    fun settingTravelsInBackupAndOldBackupLeavesItAlone() {
        val data = BackupData(
            version = BackupFormat.VERSION,
            exportedAt = 123L,
            songs = emptyList(),
            libraries = emptyList(),
            settings = BackupSettings(surround8dEnabled = true),
        )
        val parsed = BackupFormat.parse(BackupFormat.toJson(data))
        assertEquals(true, parsed.settings?.surround8dEnabled)
        assertTrue(
            backupSettingsFields(parsed.settings!!)
                .any { it.first == "surround8dEnabled" && it.second == true },
        )

        // A backup from before the toggle says nothing about it:
        // null = leave the phone's choice alone.
        val old = BackupData(
            version = BackupFormat.VERSION,
            exportedAt = 124L,
            songs = emptyList(),
            libraries = emptyList(),
            settings = BackupSettings(),
        )
        val parsedOld = BackupFormat.parse(BackupFormat.toJson(old))
        assertNull(parsedOld.settings?.surround8dEnabled)
    }
}
