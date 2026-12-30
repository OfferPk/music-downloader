package com.offerpk.musicdownloader.playback

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import java.nio.ByteBuffer
import kotlin.math.exp

/**
 * PCM gain stage for loudness normalisation (v2.72). This is the
 * one place a quiet track can be boosted past 1.0 — the player
 * volume cannot, it stops at 1 — and the one place the measured
 * peak guard is enforced sample by sample (hard clamp, never
 * wrap-around).
 *
 * Ownership stays clean: this processor only scales PCM by the
 * current track's measured gain. Player volume still belongs to
 * the sleep fade and the crossfade, which multiply on top exactly
 * as before; neither re-applies normalisation, so nothing is
 * applied twice. Gain changes ramp over ~30 ms so a track change
 * or a settings toggle never clicks.
 *
 * One instance per player (the main player and a crossfade
 * overlap player each get their own, with their own track's
 * gain). Formats other than 16-bit / float PCM are declined in
 * [onConfigure], which leaves playback untouched rather than
 * guessing at a layout.
 */
@UnstableApi
class LoudnessGainAudioProcessor : BaseAudioProcessor() {

    @Volatile
    private var targetGain: Float = 1f

    /** Gain actually being applied right now (ramps to target). */
    private var currentGain: Float = 1f

    /** Ramp coefficient in force; slow glide overrides briefly. */
    @Volatile
    private var activeRampCoefficient: Float = 0f
    private var encoding: Int = C.ENCODING_PCM_16BIT
    private var channels: Int = 2
    private var rampCoefficient: Float = 0f
    private var slowRampCoefficient: Float = 0f

    /**
     * Set the gain for the track this player is about to play (or
     * is playing). With [immediate] the ramp is skipped — used
     * before a crossfade overlap starts, while it is still
     * silent, so its first sample already carries the right gain.
     */
    fun setTargetGain(
        gain: Float,
        immediate: Boolean = false,
        slowGlide: Boolean = false,
    ) {
        val safe = if (gain.isFinite() && gain >= 0f) {
            gain.coerceAtMost(MAX_LINEAR_GAIN)
        } else {
            1f
        }
        targetGain = safe
        // A gain that lands mid-song (background loudness
        // measurement finishing) glides over ~2 s instead of
        // jumping in 30 ms, so the volume never steps by
        // itself (v4.54 hotfix, Chief bug 2026-12-31).
        // Track/route/settings changes keep the fast ramp.
        activeRampCoefficient = if (slowGlide && !immediate) {
            slowRampCoefficient
        } else {
            rampCoefficient
        }
        if (immediate) currentGain = safe
    }

    fun currentTargetGain(): Float = targetGain

    override fun onConfigure(
        inputAudioFormat: AudioProcessor.AudioFormat,
    ): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        encoding = inputAudioFormat.encoding
        channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        val sampleRate = inputAudioFormat.sampleRate.coerceAtLeast(1)
        // One-pole ramp, ~30 ms time constant at any sample rate.
        rampCoefficient =
            (1.0 - exp(-1.0 / (sampleRate * RAMP_SECONDS))).toFloat()
        slowRampCoefficient =
            (1.0 - exp(-1.0 / (sampleRate * SLOW_RAMP_SECONDS)))
                .toFloat()
        if (activeRampCoefficient == 0f) {
            activeRampCoefficient = rampCoefficient
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val output = replaceOutputBuffer(remaining)
        // Bit-exact pass-through while no gain is in force: an
        // unmeasured/disabled track is truly untouched.
        if (targetGain == 1f && currentGain == 1f) {
            output.put(inputBuffer)
            output.flip()
            return
        }
        when (encoding) {
            C.ENCODING_PCM_FLOAT -> {
                while (inputBuffer.remaining() >= FLOAT_BYTES) {
                    advanceRamp()
                    repeat(channels) {
                        if (inputBuffer.remaining() >= FLOAT_BYTES) {
                            output.putFloat(
                                LoudnessPolicy.applyGainToPcmFloat(
                                    inputBuffer.float,
                                    currentGain,
                                ),
                            )
                        }
                    }
                }
            }
            else -> {
                while (inputBuffer.remaining() >= SHORT_BYTES) {
                    advanceRamp()
                    repeat(channels) {
                        if (inputBuffer.remaining() >= SHORT_BYTES) {
                            output.putShort(
                                LoudnessPolicy.applyGainToPcm16(
                                    inputBuffer.short.toInt(),
                                    currentGain,
                                ).toShort(),
                            )
                        }
                    }
                }
            }
        }
        // Consume any trailing partial sample bytes so the
        // pipeline never re-offers them; they cannot be a whole
        // sample and dropping them is inaudible.
        while (inputBuffer.hasRemaining()) {
            inputBuffer.get()
        }
        output.flip()
    }

    private fun advanceRamp() {
        val target = targetGain
        if (currentGain == target) return
        val coefficient = if (activeRampCoefficient > 0f) {
            activeRampCoefficient
        } else {
            rampCoefficient
        }
        currentGain += (target - currentGain) * coefficient
        // Snap the last inaudible step so the bit-exact
        // pass-through above can engage again at gain 1.
        if (kotlin.math.abs(target - currentGain) < SNAP_EPSILON) {
            currentGain = target
        }
    }

    companion object {
        private const val SHORT_BYTES: Int = 2
        private const val FLOAT_BYTES: Int = 4
        private const val RAMP_SECONDS: Double = 0.03
        private const val SLOW_RAMP_SECONDS: Double = 2.0
        private const val SNAP_EPSILON: Float = 0.0001f

        /** +10 dB boost cap in linear terms; soft limiter guards peaks. */
        private const val MAX_LINEAR_GAIN: Float = 3.17f
    }
}

/**
 * Renderers factory that installs [processor] in the audio sink,
 * keeping Media3's own chain (silence skipping + Sonic speed)
 * after it. Speed changes therefore still work exactly as
 * before, on already-normalised PCM.
 *
 * When [surroundProcessor] is given (v3.67 8D Bass) it runs
 * after the gain stage: loudness/volume boost first, then the
 * 8D pan/bass/reverb with its trim + soft-clip limiter as the
 * final guard on total gain. Each player (main and crossfade
 * overlap) gets its own pair, fed the same settings.
 */
@UnstableApi
class LoudnessRenderersFactory(
    context: Context,
    private val processor: LoudnessGainAudioProcessor,
    private val surroundProcessor: Surround8dAudioProcessor? = null,
) : DefaultRenderersFactory(context) {

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink =
        DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioTrackPlaybackParams(
                enableAudioTrackPlaybackParams,
            )
            .setAudioProcessors(
                listOfNotNull<AudioProcessor>(
                    processor,
                    surroundProcessor,
                ).toTypedArray(),
            )
            .build()
}
