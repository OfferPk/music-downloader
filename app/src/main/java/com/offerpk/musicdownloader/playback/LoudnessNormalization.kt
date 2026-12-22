package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.ContentCategory
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.tan

/**
 * One measured track: BS.1770-style K-weighted, gated integrated
 * loudness plus the decoded sample peak. Both numbers come from
 * actually decoding the downloaded file (see LoudnessAnalysis) —
 * never from the title, the category, or a guess. A track with no
 * measurement has no gain: playback is exactly as before.
 */
data class LoudnessMeasurement(
    val integratedLufs: Double,
    val peakDbfs: Double,
) {
    val isValid: Boolean
        get() = integratedLufs.isFinite() && peakDbfs.isFinite() &&
            integratedLufs in -70.0..0.0 && peakDbfs in -70.0..12.0
}

/**
 * Pure loudness-normalisation policy (v2.72).
 *
 * ReplayGain-like: every measured track is pulled toward
 * [TARGET_LUFS]. A loud track is attenuated, a quiet track may be
 * boosted, but the boost is doubly capped — at most
 * [MAX_BOOST_DB], and never so far that the measured peak would
 * pass [PEAK_CEILING_DBFS] (plus any extra headroom the caller
 * reserves for EQ/bass boost downstream). Attenuation is capped
 * too, so a very loud track is tamed, not buried; the one
 * exception is a peak already above full scale, which is always
 * pulled under the ceiling even if that needs more attenuation.
 *
 * Unknown, invalid, disabled, or wrong-category tracks get a gain
 * of exactly 1. This object only computes numbers; the PCM gain
 * processor applies them, and the player volume stays owned by
 * the sleep fade / crossfade exactly as before, so the three can
 * never double-apply or fight.
 */
object LoudnessPolicy {

    /** Integrated loudness every measured track is pulled toward. */
    const val TARGET_LUFS: Double = -16.0

    /** A quiet track is never boosted more than this. */
    const val MAX_BOOST_DB: Double = 6.0

    /** A loud track is never attenuated more than this (peak
     *  safety below may still pull further, see [gainDb]). */
    const val MAX_ATTENUATION_DB: Double = 12.0

    /** Measured peak may never be pushed past this level. */
    const val PEAK_CEILING_DBFS: Double = -1.0

    /** Absolute floor, so even a pathological peak stays audible. */
    const val MIN_GAIN_DB: Double = -24.0

    /**
     * Whether normalisation may run for [category]: the global
     * switch and that section's own switch must both be on. A null
     * category (podcast/preview stream) is never normalised.
     * Sections are independent — turning Naat off cannot change
     * Songs, and the reverse.
     */
    fun isEnabled(
        globalEnabled: Boolean,
        category: ContentCategory?,
        categoryEnabled: (ContentCategory) -> Boolean,
    ): Boolean =
        globalEnabled && category != null && categoryEnabled(category)

    /**
     * Gain in dB for [measurement], or exactly 0 when disabled or
     * unmeasured/invalid — no fake gain is ever invented.
     * [extraHeadroomDb] reserves room for downstream EQ/bass
     * boost; it only ever reduces a boost, never deepens a cut
     * the loudness target did not already ask for.
     */
    fun gainDb(
        enabled: Boolean,
        measurement: LoudnessMeasurement?,
        extraHeadroomDb: Double = 0.0,
    ): Double {
        if (!enabled || measurement == null || !measurement.isValid) {
            return 0.0
        }
        val desired = (TARGET_LUFS - measurement.integratedLufs)
            .coerceIn(-MAX_ATTENUATION_DB, MAX_BOOST_DB)
        val headroom = if (extraHeadroomDb.isFinite()) {
            extraHeadroomDb.coerceIn(0.0, 12.0)
        } else {
            0.0
        }
        // Clipping guard: after gain, peak + gain must stay at or
        // below the ceiling (minus reserved EQ headroom). This cap
        // wins over the target and over the attenuation cap.
        val peakCapDb = PEAK_CEILING_DBFS - headroom -
            measurement.peakDbfs
        return minOf(desired, peakCapDb).coerceAtLeast(MIN_GAIN_DB)
    }

    /** Linear multiplier for [gainDb] (1.0 = untouched). */
    fun gainLinear(
        enabled: Boolean,
        measurement: LoudnessMeasurement?,
        extraHeadroomDb: Double = 0.0,
    ): Float =
        10.0.pow(gainDb(enabled, measurement, extraHeadroomDb) / 20.0)
            .toFloat()

    /**
     * A stored measurement only counts for the exact file it was
     * measured from: same size and same modification time. A
     * replaced/re-downloaded file is unknown again (gain 1) until
     * it is re-measured — a stale gain is never applied to new
     * audio that happens to share a library row.
     */
    fun isMeasurementCurrent(
        measuredFileSize: Long?,
        measuredFileModifiedAt: Long?,
        currentFileSize: Long,
        currentFileModifiedAt: Long,
    ): Boolean =
        measuredFileSize != null && measuredFileModifiedAt != null &&
            currentFileSize > 0L &&
            measuredFileSize == currentFileSize &&
            measuredFileModifiedAt == currentFileModifiedAt

    /**
     * Apply [gain] to one 16-bit PCM sample with rounding and a
     * hard clamp: even if a peak slipped past the guard (EQ boost,
     * a decoder surprise), the result saturates instead of
     * wrapping around into harsh distortion. NaN/invalid gain is
     * treated as 1 (untouched), never as silence or a blast.
     */
    fun applyGainToPcm16(sample: Int, gain: Float): Int {
        val safeGain = if (gain.isFinite() && gain >= 0f) gain else 1f
        val limited = VolumeBoostPolicy.limit(sample / 32768f * safeGain)
        return (limited * 32767f).roundToInt()
            .coerceIn(-32_768, 32_767)
    }

    /** Float PCM twin of [applyGainToPcm16], clamped to [-1, 1]. */
    fun applyGainToPcmFloat(sample: Float, gain: Float): Float {
        val safeGain = if (gain.isFinite() && gain >= 0f) gain else 1f
        val safeSample = if (sample.isFinite()) sample else 0f
        return VolumeBoostPolicy.limit(safeSample * safeGain)
    }
}

/**
 * Streaming BS.1770-style loudness accumulator: K-weighting
 * (pre-filter shelf + RLB high-pass, coefficients derived from
 * the real sample rate), 400 ms blocks at 75% overlap, absolute
 * gate at -70 LUFS and the relative gate 10 LU below the
 * ungated mean. Feed interleaved frames in any chunk sizes; the
 * decoder never has to hold the whole track in memory.
 *
 * Only mono/stereo are measured — channel weights for surround
 * layouts would be a guess, so those tracks stay unmeasured
 * (gain 1) instead of carrying a made-up number.
 */
class LoudnessAccumulator(
    private val sampleRate: Int,
    private val channels: Int,
) {
    private val validFormat: Boolean =
        sampleRate in 8_000..192_000 && channels in 1..2

    // Per-channel biquad state for the two K-weighting stages.
    private val shelf = Array(channels.coerceAtLeast(1)) {
        Biquad(shelfCoefficients(sampleRate))
    }
    private val highPass = Array(channels.coerceAtLeast(1)) {
        Biquad(highPassCoefficients(sampleRate))
    }

    private val blockFrames: Int =
        (sampleRate * BLOCK_SECONDS).roundToInt().coerceAtLeast(1)
    private val hopFrames: Int =
        (sampleRate * HOP_SECONDS).roundToInt().coerceAtLeast(1)

    // Ring of per-frame K-weighted energy (sum over channels),
    // with a running sum so each 400 ms block is O(1).
    private val ring = DoubleArray(blockFrames)
    private var ringIndex: Int = 0
    private var ringSum: Double = 0.0
    private var framesSeen: Long = 0L
    private var framesSinceBlock: Int = 0
    private var totalEnergy: Double = 0.0
    private val blockEnergies = ArrayList<Double>()
    private var peak: Double = 0.0

    /**
     * Feed [frameCount] interleaved frames from [samples]
     * starting at [offset]. Non-finite samples count as silence
     * for loudness and never raise the peak.
     */
    fun addFrames(samples: FloatArray, offset: Int, frameCount: Int) {
        if (!validFormat || frameCount <= 0) return
        var index = offset
        repeat(frameCount) {
            var frameEnergy = 0.0
            for (channel in 0 until channels) {
                val raw = samples[index++]
                val sample = if (raw.isFinite()) raw.toDouble() else 0.0
                val magnitude = abs(sample)
                if (magnitude > peak) peak = magnitude
                val weighted = highPass[channel].process(
                    shelf[channel].process(sample),
                )
                frameEnergy += weighted * weighted
            }
            totalEnergy += frameEnergy
            ringSum += frameEnergy - ring[ringIndex]
            ring[ringIndex] = frameEnergy
            ringIndex = (ringIndex + 1) % blockFrames
            framesSeen++
            framesSinceBlock++
            if (framesSeen >= blockFrames &&
                framesSinceBlock >= hopFrames
            ) {
                blockEnergies.add(ringSum / blockFrames)
                framesSinceBlock = 0
            }
        }
    }

    /**
     * The measurement, or null when there is nothing honest to
     * report: unsupported format, under one block of audio,
     * silence, or everything below the absolute gate. Null means
     * "unknown" — the caller must not store or apply a gain.
     */
    fun finish(): LoudnessMeasurement? {
        if (!validFormat || framesSeen < blockFrames || peak <= 0.0) {
            return null
        }
        val blocks = if (blockEnergies.isEmpty()) {
            // Exactly one block (or a hair over): its mean energy
            // is the whole-track mean.
            listOf(totalEnergy / framesSeen)
        } else {
            blockEnergies
        }
        val absoluteGated = blocks.filter { energy ->
            energy > 0.0 && loudnessOf(energy) > ABSOLUTE_GATE_LUFS
        }
        if (absoluteGated.isEmpty()) return null
        val ungatedMean = absoluteGated.average()
        val relativeGate = loudnessOf(ungatedMean) - RELATIVE_GATE_LU
        val gated = absoluteGated.filter { energy ->
            loudnessOf(energy) > relativeGate
        }
        if (gated.isEmpty()) return null
        val integrated = loudnessOf(gated.average())
        val peakDbfs = 20.0 * log10(peak)
        val measurement = LoudnessMeasurement(integrated, peakDbfs)
        return measurement.takeIf { it.isValid }
    }

    private fun loudnessOf(meanSquareSum: Double): Double =
        LOUDNESS_OFFSET + 10.0 * log10(meanSquareSum)

    private class Biquad(private val c: Coefficients) {
        private var x1: Double = 0.0
        private var x2: Double = 0.0
        private var y1: Double = 0.0
        private var y2: Double = 0.0

        fun process(x: Double): Double {
            val y = c.b0 * x + c.b1 * x1 + c.b2 * x2 -
                c.a1 * y1 - c.a2 * y2
            x2 = x1
            x1 = x
            y2 = y1
            y1 = y
            return y
        }
    }

    private data class Coefficients(
        val b0: Double,
        val b1: Double,
        val b2: Double,
        val a1: Double,
        val a2: Double,
    )

    companion object {
        private const val BLOCK_SECONDS: Double = 0.4
        private const val HOP_SECONDS: Double = 0.1
        private const val ABSOLUTE_GATE_LUFS: Double = -70.0
        private const val RELATIVE_GATE_LU: Double = 10.0

        /** BS.1770 calibration offset. */
        private const val LOUDNESS_OFFSET: Double = -0.691

        /** Stage 1: high shelf (pre-filter), BS.1770 values. */
        private fun shelfCoefficients(sampleRate: Int): Coefficients {
            if (sampleRate <= 0) return Coefficients(1.0, 0.0, 0.0, 0.0, 0.0)
            val f0 = 1_681.974450955533
            val gainDb = 3.999843853973347
            val q = 0.7071752369554196
            val k = tan(PI * f0 / sampleRate)
            val vh = 10.0.pow(gainDb / 20.0)
            val vb = vh.pow(0.4996667741545416)
            val a0 = 1.0 + k / q + k * k
            return Coefficients(
                b0 = (vh + vb * k / q + k * k) / a0,
                b1 = 2.0 * (k * k - vh) / a0,
                b2 = (vh - vb * k / q + k * k) / a0,
                a1 = 2.0 * (k * k - 1.0) / a0,
                a2 = (1.0 - k / q + k * k) / a0,
            )
        }

        /** Stage 2: RLB high-pass, BS.1770 values. */
        private fun highPassCoefficients(sampleRate: Int): Coefficients {
            if (sampleRate <= 0) return Coefficients(1.0, 0.0, 0.0, 0.0, 0.0)
            val f0 = 38.13547087602444
            val q = 0.5003270373238773
            val k = tan(PI * f0 / sampleRate)
            val a0 = 1.0 + k / q + k * k
            return Coefficients(
                b0 = 1.0,
                b1 = -2.0,
                b2 = 1.0,
                a1 = 2.0 * (k * k - 1.0) / a0,
                a2 = (1.0 - k / q + k * k) / a0,
            )
        }
    }
}
