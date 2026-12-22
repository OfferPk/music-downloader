package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.download.RemixDsp
import com.offerpk.musicdownloader.download.RemixDspState
import com.offerpk.musicdownloader.download.RemixParams
import com.offerpk.musicdownloader.download.RemixPreset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RemixDspV358Test {

    private val sampleRate = 44_100

    private fun sine(
        seconds: Double,
        freqHz: Double,
        amplitude: Double = 0.5,
        channels: Int = 1,
    ): ShortArray {
        val frames = (seconds * sampleRate).toInt()
        val out = ShortArray(frames * channels)
        for (frame in 0 until frames) {
            val value = (sin(2.0 * PI * freqHz * frame / sampleRate) *
                amplitude * 32_767.0).toInt().toShort()
            for (channel in 0 until channels) {
                out[frame * channels + channel] = value
            }
        }
        return out
    }

    private fun process(
        input: ShortArray,
        channels: Int,
        params: RemixParams,
    ): ShortArray = RemixDsp.process(
        input, channels, sampleRate, params,
        RemixDspState(sampleRate, channels),
    )

    private fun meanAbsDiff(a: ShortArray, b: ShortArray): Double {
        val n = minOf(a.size, b.size)
        if (n == 0) return 0.0
        var sum = 0.0
        for (i in 0 until n) sum += abs(a[i].toInt() - b[i].toInt())
        return sum / n
    }

    private fun rms(samples: ShortArray, from: Int = 0, until: Int = samples.size): Double {
        if (until <= from) return 0.0
        var sum = 0.0
        for (i in from until until) {
            val v = samples[i].toDouble()
            sum += v * v
        }
        return sqrt(sum / (until - from))
    }

    @Test
    fun presetParamsAreInRangeAndExact() {
        for (preset in RemixPreset.entries) {
            val p = preset.params
            assertTrue(p.speed in RemixParams.MIN_SPEED..RemixParams.MAX_SPEED)
            assertTrue(p.reverb in 0..100)
            assertTrue(p.bass in 0..100)
            assertEquals(p, p.sanitized())
        }
        assertEquals(
            RemixParams(0.85f, 70, 20, false),
            RemixPreset.SLOWED_REVERB.params,
        )
        assertEquals(
            RemixParams(1f, 35, 10, true),
            RemixPreset.SURROUND_8D.params,
        )
        assertEquals(
            RemixParams(1f, 10, 100, false),
            RemixPreset.CAR_BASS.params,
        )
        assertEquals(
            RemixParams(0.92f, 45, 40, false),
            RemixPreset.LOFI_WARM.params,
        )
        assertEquals(
            RemixParams(1.25f, 15, 25, false),
            RemixPreset.NIGHTCORE.params,
        )
    }

    @Test
    fun sanitizeClampsEveryField() {
        assertEquals(
            RemixParams(0.70f, 0, 100, true),
            RemixParams(0.1f, -50, 500, true).sanitized(),
        )
        assertEquals(
            RemixParams(1.30f, 100, 0, false),
            RemixParams(9f, 101, -1, false).sanitized(),
        )
        assertEquals(1f, RemixParams(Float.NaN).sanitized().speed)
        // In-range values pass through untouched.
        val fine = RemixParams(0.9f, 33, 44, true)
        assertEquals(fine, fine.sanitized())
    }

    @Test
    fun speedChangesLengthApproximately() {
        val input = sine(1.0, 440.0)
        val slowed = process(input, 1, RemixParams(speed = 0.85f))
        val faster = process(input, 1, RemixParams(speed = 1.25f))
        val same = process(input, 1, RemixParams(speed = 1f))

        assertTrue(slowed.size > input.size)
        assertTrue(faster.size < input.size)
        assertEquals(input.size / 0.85, slowed.size.toDouble(), 3.0)
        assertEquals(input.size / 1.25, faster.size.toDouble(), 3.0)
        assertEquals(input.size.toDouble(), same.size.toDouble(), 2.0)
    }

    @Test
    fun neutralParamsPassSignalThrough() {
        val input = sine(0.5, 440.0)
        val out = process(input, 1, RemixParams())
        assertTrue(meanAbsDiff(input, out) < 2.0)
    }

    @Test
    fun bassBoostChangesLowSignal() {
        val input = sine(1.0, 80.0, amplitude = 0.4)
        val dry = process(input, 1, RemixParams())
        val boosted = process(input, 1, RemixParams(bass = 100))
        assertTrue(meanAbsDiff(dry, boosted) > 500.0)
        // The boosted low end carries more energy than the dry signal.
        val tailFrom = boosted.size / 2
        assertTrue(
            rms(boosted, tailFrom) > rms(dry, tailFrom) * 1.2,
        )
    }

    @Test
    fun reverbChangesSignalAndRingsIntoSilence() {
        // Short burst, then silence: only reverb can fill the tail.
        val burst = sine(0.1, 440.0, amplitude = 0.6)
        val input = ShortArray(sampleRate) // 1 s, mostly silence
        burst.copyInto(input)

        val dry = process(input, 1, RemixParams())
        val wet = process(input, 1, RemixParams(reverb = 70))

        assertTrue(meanAbsDiff(dry, wet) > 50.0)
        val tailFrom = sampleRate / 4 // well after the burst ended
        assertEquals(0.0, rms(dry, tailFrom), 0.0)
        assertTrue(rms(wet, tailFrom) > 20.0)
    }

    @Test
    fun silenceStaysSilenceForEveryPreset() {
        val silence = ShortArray(sampleRate * 2) // 1 s stereo
        for (preset in RemixPreset.entries) {
            val out = process(silence, 2, preset.params)
            assertTrue(out.isNotEmpty())
            assertTrue(out.all { it.toInt() == 0 })
        }
    }

    @Test
    fun limiterNeverOverflowsOnHotSignal() {
        // Full-scale stereo square-ish wave with everything maxed.
        val frames = sampleRate
        val input = ShortArray(frames * 2)
        for (frame in 0 until frames) {
            val value: Short = if ((frame / 220) % 2 == 0) 32_767 else -32_768
            input[frame * 2] = value
            input[frame * 2 + 1] = value
        }
        val out = process(
            input, 2,
            RemixParams(speed = 0.85f, reverb = 100, bass = 100, pan8d = true),
        )
        assertTrue(out.isNotEmpty())
        assertTrue(out.all { it.toInt() in -32_768..32_767 })
        // Signal is still present and loud, not muted or wrapped quiet.
        assertTrue(rms(out) > 10_000.0)
        assertTrue(out.maxOf { abs(it.toInt()) } > 30_000)
    }

    @Test
    fun pan8dMakesStereoChannelsDifferOverTime() {
        // Identical left/right in; the slow LFO must pull them apart.
        val input = sine(3.0, 440.0, amplitude = 0.4, channels = 2)
        val out = process(input, 2, RemixParams(pan8d = true))
        val frames = out.size / 2

        fun channelDiffRms(fromFrame: Int, untilFrame: Int): Double {
            var sum = 0.0
            for (frame in fromFrame until untilFrame) {
                val diff = out[frame * 2].toDouble() - out[frame * 2 + 1]
                sum += diff * diff
            }
            return sqrt(sum / (untilFrame - fromFrame))
        }

        val early = channelDiffRms(0, sampleRate / 10) // pan near centre
        val late = channelDiffRms(frames - sampleRate, frames) // pan swung over
        assertTrue(late > 1_000.0)
        assertTrue(late > early * 3)
    }

    @Test
    fun pan8dOnMonoIsSafe() {
        val input = sine(0.5, 440.0, amplitude = 0.4, channels = 1)
        val out = process(input, 1, RemixParams(pan8d = true))
        assertEquals(input.size.toDouble(), out.size.toDouble(), 2.0)
        assertTrue(meanAbsDiff(input, out) < 2.0)
    }

    @Test
    fun chunkedProcessingMatchesWholeSignal() {
        val channels = 2
        val input = sine(2.0, 220.0, amplitude = 0.5, channels = channels)
        val params = RemixPreset.SLOWED_REVERB.params.copy(pan8d = true)

        val whole = process(input, channels, params)

        // Odd chunk size on purpose: boundaries land mid-cycle and
        // mid-interpolation, the hardest case for continuity.
        val state = RemixDspState(sampleRate, channels)
        val chunkFrames = 997
        val pieces = mutableListOf<ShortArray>()
        var frame = 0
        val totalFrames = input.size / channels
        while (frame < totalFrames) {
            val count = minOf(chunkFrames, totalFrames - frame)
            pieces += RemixDsp.process(
                input.copyOfRange(
                    frame * channels, (frame + count) * channels,
                ),
                channels, sampleRate, params, state,
            )
            frame += count
        }
        val chunked = ShortArray(pieces.sumOf { it.size })
        var offset = 0
        for (piece in pieces) {
            piece.copyInto(chunked, offset)
            offset += piece.size
        }

        assertEquals(whole.size.toDouble(), chunked.size.toDouble(), 2.0)
        assertTrue(meanAbsDiff(whole, chunked) < 2.0)
    }

    @Test
    fun emptyAndPartialFrameInputIsSafe() {
        val state = RemixDspState(sampleRate, 2)
        assertEquals(
            0,
            RemixDsp.process(
                ShortArray(0), 2, sampleRate, RemixParams(), state,
            ).size,
        )
        // One full stereo frame plus a dangling sample.
        val out = RemixDsp.process(
            shortArrayOf(1_000, -1_000, 5_000),
            2, sampleRate, RemixParams(), state,
        )
        assertTrue(out.size % 2 == 0)
    }
}
