package com.offerpk.musicdownloader.download

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Remix effect parameters. [speed] is a playback-rate multiplier
 * (below 1 = slower and longer, above 1 = faster and shorter, pitch
 * follows speed like a slowed/nightcore edit); [reverb] and [bass]
 * are 0..100 amounts; [pan8d] enables the slow stereo auto-pan.
 * Always run values through [sanitized] before use: the DSP does it
 * internally too, so out-of-range input can never destabilise it.
 */
data class RemixParams(
    val speed: Float = 1f,
    val reverb: Int = 0,
    val bass: Int = 0,
    val pan8d: Boolean = false,
) {
    fun sanitized(): RemixParams = RemixParams(
        speed = if (speed.isNaN()) 1f else speed.coerceIn(MIN_SPEED, MAX_SPEED),
        reverb = reverb.coerceIn(0, 100),
        bass = bass.coerceIn(0, 100),
        pan8d = pan8d,
    )

    companion object {
        const val MIN_SPEED = 0.70f
        const val MAX_SPEED = 1.30f
    }
}

/** One-tap remix recipes. Every preset is already inside the safe range. */
enum class RemixPreset(val params: RemixParams) {
    SLOWED_REVERB(RemixParams(speed = 0.85f, reverb = 70, bass = 20, pan8d = false)),
    SURROUND_8D(RemixParams(speed = 1f, reverb = 35, bass = 10, pan8d = true)),
    CAR_BASS(RemixParams(speed = 1f, reverb = 10, bass = 100, pan8d = false)),
    LOFI_WARM(RemixParams(speed = 0.92f, reverb = 45, bass = 40, pan8d = false)),
    NIGHTCORE(RemixParams(speed = 1.25f, reverb = 15, bass = 25, pan8d = false)),
}

/**
 * Streaming state for [RemixDsp.process]: resampler position and the
 * retained tail frame, bass low-pass memory, reverb delay lines and
 * the 8D pan phase. One state per stream (one song / preview); feed
 * chunks in order with the same params and the result is identical
 * to processing the whole signal at once, so chunk boundaries never
 * click, drift or lose samples. Not thread-safe: one stream at a time.
 */
class RemixDspState(
    val sampleRate: Int,
    val channels: Int,
) {
    internal val safeSampleRate: Int = sampleRate.coerceAtLeast(1)
    internal val safeChannels: Int = channels.coerceIn(1, MAX_CHANNELS)

    // --- Resampler: global input-frame position of the next output
    // frame, how many input frames have arrived, and the last frame(s)
    // retained because interpolation may still need them next chunk.
    internal var nextPos: Double = 0.0
    internal var totalInputFrames: Long = 0L
    internal var tail: FloatArray = FloatArray(0)
    internal var tailStartFrame: Long = 0L

    // --- Bass one-pole low-pass memory, one value per channel.
    internal val bassLp = FloatArray(safeChannels)

    // --- Reverb: parallel feedback combs into series allpasses
    // (Freeverb-style), delay lengths scaled to the sample rate with
    // a small per-channel spread so left/right tails decorrelate.
    internal val combBuffers: Array<Array<FloatArray>> =
        Array(safeChannels) { ch ->
            Array(COMB_DELAYS_44K.size) { i ->
                FloatArray(scaledDelay(COMB_DELAYS_44K[i], ch))
            }
        }
    internal val combIndex: Array<IntArray> =
        Array(safeChannels) { IntArray(COMB_DELAYS_44K.size) }
    internal val combLp: Array<FloatArray> =
        Array(safeChannels) { FloatArray(COMB_DELAYS_44K.size) }
    internal val allpassBuffers: Array<Array<FloatArray>> =
        Array(safeChannels) { ch ->
            Array(ALLPASS_DELAYS_44K.size) { i ->
                FloatArray(scaledDelay(ALLPASS_DELAYS_44K[i], ch))
            }
        }
    internal val allpassIndex: Array<IntArray> =
        Array(safeChannels) { IntArray(ALLPASS_DELAYS_44K.size) }

    // --- 8D auto-pan LFO phase, advanced once per output frame.
    internal var panPhase: Double = 0.0

    private fun scaledDelay(baseAt44k: Int, channel: Int): Int {
        val spread = channel * STEREO_SPREAD_44K
        return ((baseAt44k + spread).toDouble() * safeSampleRate / 44_100.0)
            .roundToInt()
            .coerceAtLeast(1)
    }

    internal companion object {
        const val MAX_CHANNELS = 8
        const val STEREO_SPREAD_44K = 23
        val COMB_DELAYS_44K = intArrayOf(1116, 1188, 1277, 1356)
        val ALLPASS_DELAYS_44K = intArrayOf(556, 441)
    }
}

/**
 * Offline remix DSP on interleaved 16-bit PCM. Chain per output frame:
 * resample (speed) -> bass low-pass blend -> reverb -> 8D pan ->
 * soft-clip limiter. Pure Kotlin, no Android types, flat memory:
 * state holds only delay lines plus at most a frame or two of tail.
 */
object RemixDsp {

    /**
     * Transform one chunk. [input] is interleaved 16-bit PCM with
     * [channels] channels at [sampleRate]; a trailing partial frame is
     * dropped. Output length is roughly input frames / speed (slower =
     * longer). [state] must be the same instance across the chunks of
     * one stream and match [channels]/[sampleRate]; create a fresh
     * state per song. Silence in gives silence out, and the limiter
     * guarantees no sample ever wraps past the 16-bit range.
     */
    fun process(
        input: ShortArray,
        channels: Int,
        sampleRate: Int,
        params: RemixParams,
        state: RemixDspState,
    ): ShortArray {
        val ch = channels.coerceIn(1, RemixDspState.MAX_CHANNELS)
        val sr = sampleRate.coerceAtLeast(1)
        val p = params.sanitized()
        val framesIn = input.size / ch
        if (framesIn == 0) return ShortArray(0)

        val totalBefore = state.totalInputFrames
        val totalAfter = totalBefore + framesIn
        val lastIndex = totalAfter - 1
        val step = p.speed.toDouble()

        // Effect coefficients for this chunk (params are expected to
        // stay constant across a stream; changing them mid-stream is
        // still safe, only the resampler step follows the new speed).
        val bassGain = p.bass / 100f * BASS_MAX_GAIN
        val bassAlpha = (1.0 - exp(-2.0 * PI * BASS_CUTOFF_HZ / sr)).toFloat()
        val wet = p.reverb / 100f
        val combFeedback = COMB_FEEDBACK_MIN + wet * COMB_FEEDBACK_RANGE
        val dryGain = 1f - wet * REVERB_DRY_DUCK
        val wetGain = wet * REVERB_WET_GAIN
        val panStep = 2.0 * PI * PAN_LFO_HZ / sr

        // Upper bound on output frames this chunk can produce.
        val capacity = if (state.nextPos > lastIndex) {
            0
        } else {
            ((lastIndex - state.nextPos) / step).toInt() + 2
        }
        val out = ShortArray(capacity * ch)
        var outFrames = 0
        var pos = state.nextPos

        // Frame accessor over [retained tail + this chunk], addressed
        // by global input-frame index so chunking is invisible.
        fun sampleAt(frame: Long, channel: Int): Float =
            if (frame < totalBefore) {
                val idx = ((frame - state.tailStartFrame) * ch + channel).toInt()
                if (idx in state.tail.indices) state.tail[idx] else 0f
            } else {
                input[((frame - totalBefore) * ch + channel).toInt()] / 32_768f
            }

        while (true) {
            val base = floor(pos).toLong()
            val frac = (pos - base).toFloat()
            // Interpolation needs the next frame unless pos lands
            // exactly on a frame; otherwise wait for the next chunk.
            val needed = if (frac > FRACTION_EPSILON) base + 1 else base
            if (needed > lastIndex) break

            // 8D pan gains for this frame (mono and extra channels
            // stay at unity; only the first pair is panned).
            var gainL = 1f
            var gainR = 1f
            if (p.pan8d && ch >= 2) {
                val pan = sin(state.panPhase) // -1 (left) .. 1 (right)
                val angle = (pan + 1.0) * PI / 4.0
                // Equal-power law, normalised so centre is unity.
                gainL = (cos(angle) * SQRT_2).toFloat()
                gainR = (sin(angle) * SQRT_2).toFloat()
            }
            state.panPhase += panStep
            if (state.panPhase >= 2.0 * PI) state.panPhase -= 2.0 * PI

            for (channel in 0 until ch) {
                val a = sampleAt(base, channel)
                var x = if (frac > FRACTION_EPSILON) {
                    a + (sampleAt(base + 1, channel) - a) * frac
                } else {
                    a
                }

                // Bass: blend in a one-pole low-pass of the signal.
                // At bass=0 the blend is zero but the filter still
                // tracks, so raising bass mid-stream cannot thump.
                val lpChannel = channel % state.bassLp.size
                val lp = state.bassLp[lpChannel] +
                    bassAlpha * (x - state.bassLp[lpChannel])
                state.bassLp[lpChannel] = lp
                x += bassGain * lp

                // Reverb: feedback combs (damped) summed, then
                // allpass diffusion. Runs even at reverb=0 so the
                // tail is already warm if the amount rises; the wet
                // gain is what gates audibility.
                val reverbChannel = channel % state.combBuffers.size
                val combs = state.combBuffers[reverbChannel]
                var combSum = 0f
                for (i in combs.indices) {
                    val buffer = combs[i]
                    val idx = state.combIndex[reverbChannel][i]
                    val delayed = buffer[idx]
                    val damped = state.combLp[reverbChannel][i] +
                        COMB_DAMPING * (delayed - state.combLp[reverbChannel][i])
                    state.combLp[reverbChannel][i] = damped
                    buffer[idx] = x + damped * combFeedback
                    state.combIndex[reverbChannel][i] =
                        if (idx + 1 >= buffer.size) 0 else idx + 1
                    combSum += delayed
                }
                var wetSignal = combSum / combs.size
                val allpasses = state.allpassBuffers[reverbChannel]
                for (i in allpasses.indices) {
                    val buffer = allpasses[i]
                    val idx = state.allpassIndex[reverbChannel][i]
                    val delayed = buffer[idx]
                    val y = delayed - ALLPASS_GAIN * wetSignal
                    buffer[idx] = wetSignal + ALLPASS_GAIN * y
                    state.allpassIndex[reverbChannel][i] =
                        if (idx + 1 >= buffer.size) 0 else idx + 1
                    wetSignal = y
                }
                x = x * dryGain + wetSignal * wetGain

                // 8D pan, then the soft-clip limiter.
                x *= when (channel) {
                    0 -> gainL
                    1 -> gainR
                    else -> 1f
                }
                out[outFrames * ch + channel] = softClipToShort(x)
            }
            outFrames++
            pos += step
        }

        state.nextPos = pos
        state.totalInputFrames = totalAfter

        // Retain only the frames future interpolation can still touch
        // (from floor(nextPos) onward; normally the final frame).
        val retainFrom = floor(pos).toLong().coerceIn(totalBefore, totalAfter)
        val retainFrames = (totalAfter - retainFrom).toInt()
        if (retainFrames > 0) {
            val newTail = FloatArray(retainFrames * ch)
            for (f in 0 until retainFrames) {
                for (channel in 0 until ch) {
                    newTail[f * ch + channel] = sampleAt(retainFrom + f, channel)
                }
            }
            state.tail = newTail
            state.tailStartFrame = retainFrom
        } else {
            state.tail = FloatArray(0)
            state.tailStartFrame = totalAfter
        }

        return if (outFrames * ch == out.size) out else out.copyOf(outFrames * ch)
    }

    /**
     * Piecewise soft clip: exact passthrough up to [CLIP_KNEE], then a
     * tanh knee asymptoting at full scale, so boosted bass/reverb/pan
     * compresses instead of wrapping. Result is always a valid
     * 16-bit sample; silence stays exactly zero.
     */
    private fun softClipToShort(x: Float): Short {
        val magnitude = abs(x)
        val clipped = if (magnitude <= CLIP_KNEE) {
            x
        } else {
            val over = (magnitude - CLIP_KNEE) / (1f - CLIP_KNEE)
            val shaped = CLIP_KNEE + (1f - CLIP_KNEE) * tanh(over.toDouble()).toFloat()
            if (x < 0f) -shaped else shaped
        }
        return (clipped * 32_767f).roundToInt().coerceIn(-32_768, 32_767).toShort()
    }

    private const val FRACTION_EPSILON = 1e-6f
    private const val SQRT_2 = 1.4142135623730951

    // ~150 Hz one-pole: boosts kick/bass body, leaves vocals alone.
    private const val BASS_CUTOFF_HZ = 150.0
    private const val BASS_MAX_GAIN = 1.2f

    // Comb feedback grows with the amount so 100 rings longer, not
    // just louder; damping keeps the tail dark instead of metallic.
    private const val COMB_FEEDBACK_MIN = 0.70f
    private const val COMB_FEEDBACK_RANGE = 0.18f
    private const val COMB_DAMPING = 0.25f
    private const val ALLPASS_GAIN = 0.5f
    private const val REVERB_DRY_DUCK = 0.35f
    private const val REVERB_WET_GAIN = 0.9f

    // One full left-right sweep every 10 seconds.
    private const val PAN_LFO_HZ = 0.1
    private const val CLIP_KNEE = 0.85f
}
