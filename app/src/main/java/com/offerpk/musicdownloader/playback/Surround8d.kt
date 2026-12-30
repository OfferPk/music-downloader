package com.offerpk.musicdownloader.playback

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 8D Bass player effect (v3.67): the real-time twin of the Remix
 * Lab "8D Surround" preset. Same recipe family as the Remix
 * Lab DSP — slow stereo auto-pan
 * (one full left-right sweep every 10 seconds), a one-pole
 * low-pass bass blend and a light Freeverb-style reverb — but
 * streaming frame-for-frame with no resampler, so it can sit in
 * the player's Media3 chain and be toggled mid-song with a
 * click-free ramp. The file, the library record, downloads and
 * Remix Lab exports are never touched; this only shapes the PCM
 * on its way to the speaker.
 *
 * Honesty rules, enforced here rather than in the UI copy:
 * - Mono stays mono. With one channel there is no pan at all,
 *   only the bass blend and reverb inside safe limits; nothing
 *   invents a second channel or claims surround.
 * - Off is truly off. Once the ramp reaches zero the processor
 *   is bypassed and samples pass through bit-exact.
 * - The wet path is trimmed ([Surround8dPolicy.WET_TRIM]) and
 *   ends in the same soft-clip limiter as the volume booster,
 *   so loudness gain + volume boost + 8D bass together still
 *   cannot push a sample past full scale or wrap it around.
 *
 * Pure Kotlin, no Android types, so the whole effect is unit
 * tested on the JVM. One instance per player stream; not
 * thread-safe beyond the volatile control fields, which the
 * service may set from any thread while the audio thread reads
 * them once per frame.
 */
object Surround8dPolicy {

    /** One full left-right sweep every 10 seconds (as Remix 8D). */
    const val PAN_LFO_HZ: Double = 0.1

    /**
     * Pan depth 0..1. Slightly under full so the sound orbits
     * around the head instead of vanishing into one ear; the
     * equal-power law keeps centre at unity either way.
     * Headphones keep the full orbit; the phone speaker gets
     * a much gentler depth (v4.54 hotfix) — on a speaker the
     * deep orbit only reads as the volume swinging up and
     * down by itself (Chief bug 2026-12-31), and Bluetooth /
     * car sits between the two.
     */
    const val PAN_DEPTH: Float = 0.85f

    fun panDepth(route: EqOutputRoute): Float = when (route) {
        EqOutputRoute.SPEAKER -> 0.35f
        EqOutputRoute.WIRED -> PAN_DEPTH
        EqOutputRoute.BLUETOOTH_CAR -> 0.65f
    }

    /** Light reverb amount 0..1 (Remix SURROUND_8D uses 0.35). */
    const val REVERB_AMOUNT: Float = 0.30f

    /**
     * Wet-path trim (~-2.2 dB). Bass blend, pan peaks and reverb
     * all add energy; the trim buys the headroom back so the
     * limiter only catches true peaks instead of squashing the
     * whole song, and toggling on does not jump in loudness.
     */
    const val WET_TRIM: Float = 0.78f

    /** Toggle / route-change ramp time constant, seconds. */
    const val RAMP_SECONDS: Double = 0.30

    /**
     * Bass amount 0..1 of the Remix maximum for each output.
     * Headphones get the deep bass the toggle promises; the
     * phone speaker gets a deliberately smaller amount — a tiny
     * driver pushed with boosted low end only distorts — and
     * Bluetooth/car sits between the two.
     */
    fun bassAmount(route: EqOutputRoute): Float = when (route) {
        EqOutputRoute.SPEAKER -> 0.20f
        EqOutputRoute.WIRED -> 0.45f
        EqOutputRoute.BLUETOOTH_CAR -> 0.40f
    }

    /**
     * Equal-power pan gains for LFO [phase] (radians), normalised
     * so centre is unity on both channels. Exposed for tests and
     * so the crossfade overlap player can continue the main
     * player's orbit instead of starting its own.
     */
    fun panGains(
        phase: Double,
        depth: Float = PAN_DEPTH,
    ): Pair<Float, Float> {
        val safeDepth = if (depth.isFinite()) {
            depth.coerceIn(0f, 1f)
        } else {
            PAN_DEPTH
        }
        val pan = sin(phase) * safeDepth // -depth (left) .. depth
        val angle = (pan + 1.0) * PI / 4.0
        return (cos(angle) * SQRT_2).toFloat() to
            (sin(angle) * SQRT_2).toFloat()
    }

    private const val SQRT_2 = 1.4142135623730951
}

/**
 * Streaming 8D Bass DSP over interleaved float PCM in [-1, 1].
 * Feed chunks in order; chunk boundaries are invisible (the
 * result is identical to processing the whole signal at once).
 * [process] works in place and never changes the frame count,
 * so playback position, speed and crossfade maths upstream are
 * completely unaffected.
 */
class Surround8dDsp(
    sampleRate: Int,
    channels: Int,
) {
    private val safeSampleRate: Int = sampleRate.coerceAtLeast(1)
    private val safeChannels: Int = channels.coerceIn(1, MAX_CHANNELS)

    // Control state: written by the service thread, read by the
    // audio thread once per frame.
    @Volatile
    private var targetMix: Float = 0f

    @Volatile
    private var targetBassAmount: Float = 0f

    @Volatile
    private var targetPanDepth: Float = Surround8dPolicy.PAN_DEPTH

    /** Mix actually being applied right now (ramps to target). */
    private var currentMix: Float = 0f

    /** Bass amount actually being applied (ramps on route change). */
    private var currentBassAmount: Float = 0f

    /** Pan depth actually being applied (ramps on route change). */
    private var currentPanDepth: Float = Surround8dPolicy.PAN_DEPTH

    private val rampCoefficient: Float =
        (1.0 - exp(-1.0 / (safeSampleRate * Surround8dPolicy.RAMP_SECONDS)))
            .toFloat()

    // --- Bass one-pole low-pass memory, one value per channel.
    private val bassLp = FloatArray(safeChannels)

    // --- Reverb: parallel feedback combs into series allpasses
    // (Freeverb-style, same delay family as RemixDsp), scaled to
    // the sample rate with a per-channel spread so the left and
    // right tails decorrelate.
    private val combBuffers: Array<Array<FloatArray>> =
        Array(safeChannels) { ch ->
            Array(COMB_DELAYS_44K.size) { i ->
                FloatArray(scaledDelay(COMB_DELAYS_44K[i], ch))
            }
        }
    private val combIndex: Array<IntArray> =
        Array(safeChannels) { IntArray(COMB_DELAYS_44K.size) }
    private val combLp: Array<FloatArray> =
        Array(safeChannels) { FloatArray(COMB_DELAYS_44K.size) }
    private val allpassBuffers: Array<Array<FloatArray>> =
        Array(safeChannels) { ch ->
            Array(ALLPASS_DELAYS_44K.size) { i ->
                FloatArray(scaledDelay(ALLPASS_DELAYS_44K[i], ch))
            }
        }
    private val allpassIndex: Array<IntArray> =
        Array(safeChannels) { IntArray(ALLPASS_DELAYS_44K.size) }

    /** 8D auto-pan LFO phase, advanced once per processed frame. */
    @Volatile
    var panPhase: Double = 0.0
        private set

    /**
     * True when the effect is fully off and [process] must leave
     * samples bit-exact. The Media3 wrapper checks this first and
     * copies bytes untouched, so an off toggle costs nothing.
     */
    val isBypassed: Boolean
        get() = targetMix == 0f && currentMix == 0f

    val isEnabled: Boolean
        get() = targetMix > 0f

    /**
     * Turn the effect on or off, with the bass amount for the
     * current output route. The change ramps over ~300 ms
     * (click-free, no restart); with [immediate] the ramp is
     * skipped — used before a crossfade overlap starts and at
     * service start, while still silent. Turning on from a full
     * bypass clears the reverb/bass tail first, so a stale tail
     * from an earlier song can never bleed into this one.
     */
    fun setEnabled(
        enabled: Boolean,
        bassAmount: Float,
        immediate: Boolean = false,
        initialPanPhase: Double? = null,
        panDepth: Float = Surround8dPolicy.PAN_DEPTH,
    ) {
        val safeBass = if (bassAmount.isFinite()) {
            bassAmount.coerceIn(0f, 1f)
        } else {
            0f
        }
        val safeDepth = if (panDepth.isFinite()) {
            panDepth.coerceIn(0f, 1f)
        } else {
            Surround8dPolicy.PAN_DEPTH
        }
        if (enabled && isBypassed) resetTail()
        if (initialPanPhase != null && initialPanPhase.isFinite()) {
            panPhase = initialPanPhase
        }
        targetBassAmount = safeBass
        targetPanDepth = safeDepth
        targetMix = if (enabled) 1f else 0f
        if (immediate) {
            currentMix = targetMix
            currentBassAmount = safeBass
            currentPanDepth = safeDepth
        }
    }

    /** Zero the filter/reverb memory; mix, bass and phase stay. */
    fun resetTail() {
        bassLp.fill(0f)
        combBuffers.forEach { perChannel ->
            perChannel.forEach { it.fill(0f) }
        }
        combLp.forEach { it.fill(0f) }
        allpassBuffers.forEach { perChannel ->
            perChannel.forEach { it.fill(0f) }
        }
    }

    /**
     * Process [frameCount] interleaved frames in place. A fully
     * bypassed effect returns without touching a single sample.
     * Silence in (from a cold start) gives exact silence out.
     */
    fun process(interleaved: FloatArray, frameCount: Int) {
        if (frameCount <= 0 || isBypassed) return
        val ch = safeChannels
        val frames = minOf(frameCount, interleaved.size / ch)
        if (frames <= 0) return

        // Effect coefficients for this chunk. Bass follows the
        // ramped amount, so a route change glides instead of
        // thumping; the rest are fixed by policy.
        val bassAlpha =
            (1.0 - exp(-2.0 * PI * BASS_CUTOFF_HZ / safeSampleRate))
                .toFloat()
        val wet = Surround8dPolicy.REVERB_AMOUNT
        val combFeedback = COMB_FEEDBACK_MIN + wet * COMB_FEEDBACK_RANGE
        val dryGain = 1f - wet * REVERB_DRY_DUCK
        val wetGain = wet * REVERB_WET_GAIN
        val panStep = 2.0 * PI * Surround8dPolicy.PAN_LFO_HZ /
            safeSampleRate

        var index = 0
        repeat(frames) {
            advanceRamps()
            val mix = currentMix
            val bassGain = currentBassAmount * BASS_MAX_GAIN

            // 8D pan gains for this frame. Mono and any extra
            // channels stay at unity; only the first pair orbits.
            var gainL = 1f
            var gainR = 1f
            if (ch >= 2) {
                val gains = Surround8dPolicy.panGains(
                    panPhase, currentPanDepth,
                )
                gainL = gains.first
                gainR = gains.second
            }
            panPhase += panStep
            if (panPhase >= 2.0 * PI) panPhase -= 2.0 * PI

            for (channel in 0 until ch) {
                val raw = interleaved[index]
                val dry = if (raw.isFinite()) raw else 0f
                var x = dry

                // Bass: blend in a one-pole low-pass of the
                // signal. The filter tracks even while the mix
                // ramps, so the low end is already warm when the
                // effect arrives.
                val lp = bassLp[channel] +
                    bassAlpha * (x - bassLp[channel])
                bassLp[channel] = lp
                x += bassGain * lp

                // Reverb: damped feedback combs summed, then
                // allpass diffusion (same structure as RemixDsp).
                val combs = combBuffers[channel]
                var combSum = 0f
                for (i in combs.indices) {
                    val buffer = combs[i]
                    val idx = combIndex[channel][i]
                    val delayed = buffer[idx]
                    val damped = combLp[channel][i] +
                        COMB_DAMPING * (delayed - combLp[channel][i])
                    combLp[channel][i] = damped
                    buffer[idx] = x + damped * combFeedback
                    combIndex[channel][i] =
                        if (idx + 1 >= buffer.size) 0 else idx + 1
                    combSum += delayed
                }
                var wetSignal = combSum / combs.size
                val allpasses = allpassBuffers[channel]
                for (i in allpasses.indices) {
                    val buffer = allpasses[i]
                    val idx = allpassIndex[channel][i]
                    val delayed = buffer[idx]
                    val y = delayed - ALLPASS_GAIN * wetSignal
                    buffer[idx] = wetSignal + ALLPASS_GAIN * y
                    allpassIndex[channel][i] =
                        if (idx + 1 >= buffer.size) 0 else idx + 1
                    wetSignal = y
                }
                x = x * dryGain + wetSignal * wetGain

                // Pan, headroom trim, then the shared soft-clip
                // limiter: the last word on total gain, whatever
                // loudness/volume boost already did upstream.
                x *= when (channel) {
                    0 -> gainL
                    1 -> gainR
                    else -> 1f
                }
                val effected = VolumeBoostPolicy.limit(
                    x * Surround8dPolicy.WET_TRIM,
                )

                // Dry/wet crossfade by the ramped mix. Both sides
                // are bounded by full scale, so every point of the
                // ramp is too; at mix 0 this is the dry sample
                // exactly, which is what makes switch-off seamless.
                interleaved[index] = dry + mix * (effected - dry)
                index++
            }
        }
    }

    private fun advanceRamps() {
        val mixTarget = targetMix
        if (currentMix != mixTarget) {
            currentMix += (mixTarget - currentMix) * rampCoefficient
            // Snap the last inaudible step so the bit-exact
            // bypass can engage again after switch-off.
            if (kotlin.math.abs(mixTarget - currentMix) < SNAP_EPSILON) {
                currentMix = mixTarget
            }
        }
        val bassTarget = targetBassAmount
        if (currentBassAmount != bassTarget) {
            currentBassAmount +=
                (bassTarget - currentBassAmount) * rampCoefficient
            if (kotlin.math.abs(bassTarget - currentBassAmount) <
                SNAP_EPSILON
            ) {
                currentBassAmount = bassTarget
            }
        }
        val depthTarget = targetPanDepth
        if (currentPanDepth != depthTarget) {
            currentPanDepth +=
                (depthTarget - currentPanDepth) * rampCoefficient
            if (kotlin.math.abs(depthTarget - currentPanDepth) <
                SNAP_EPSILON
            ) {
                currentPanDepth = depthTarget
            }
        }
    }

    private fun scaledDelay(baseAt44k: Int, channel: Int): Int {
        val spread = channel * STEREO_SPREAD_44K
        return ((baseAt44k + spread).toDouble() * safeSampleRate / 44_100.0)
            .roundToInt()
            .coerceAtLeast(1)
    }

    private companion object {
        const val MAX_CHANNELS = 8
        const val STEREO_SPREAD_44K = 23
        val COMB_DELAYS_44K = intArrayOf(1116, 1188, 1277, 1356)
        val ALLPASS_DELAYS_44K = intArrayOf(556, 441)

        // ~150 Hz one-pole: boosts kick/bass body, leaves vocals
        // alone (same cutoff as the Remix bass blend).
        const val BASS_CUTOFF_HZ = 150.0
        const val BASS_MAX_GAIN = 1.2f

        const val COMB_FEEDBACK_MIN = 0.70f
        const val COMB_FEEDBACK_RANGE = 0.18f
        const val COMB_DAMPING = 0.25f
        const val ALLPASS_GAIN = 0.5f
        const val REVERB_DRY_DUCK = 0.35f
        const val REVERB_WET_GAIN = 0.9f

        const val SNAP_EPSILON = 0.001f
    }
}
