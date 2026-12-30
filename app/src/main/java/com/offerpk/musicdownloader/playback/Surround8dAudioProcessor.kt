package com.offerpk.musicdownloader.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/**
 * Media3 wrapper for [Surround8dDsp] (v3.67). Sits after the
 * loudness/volume-boost gain stage in the audio sink, so its
 * trim + soft-clip limiter is the final guard on total gain:
 * whatever the earlier stages boosted, nothing leaving this
 * processor can pass full scale or wrap around.
 *
 * One instance per player (the main player and a crossfade
 * overlap player each get their own, fed the same setting; the
 * overlap also inherits the main player's pan phase so the
 * orbit continues across the hand-over instead of restarting).
 * While the toggle is off and the ramp has finished, input
 * bytes are copied through bit-exact — the original sound,
 * untouched, at zero cost. Formats other than 16-bit / float
 * PCM are declined in [onConfigure], leaving playback exactly
 * as it was rather than guessing at a layout.
 */
@UnstableApi
class Surround8dAudioProcessor : BaseAudioProcessor() {

    @Volatile
    private var enabled: Boolean = false

    @Volatile
    private var bassAmount: Float = 0f

    @Volatile
    private var panDepth: Float = Surround8dPolicy.PAN_DEPTH

    @Volatile
    private var pendingPanPhase: Double? = null

    private var dsp: Surround8dDsp? = null
    private var encoding: Int = C.ENCODING_PCM_16BIT
    private var channels: Int = 2
    private var sampleRate: Int = 44_100

    /** Reused float scratch; grows to the largest buffer seen. */
    private var scratch: FloatArray = FloatArray(0)

    /**
     * Apply the user's toggle + the bass amount for the current
     * output route. Safe before [onConfigure] (the choice is
     * remembered and applied the moment the format arrives) and
     * from any thread. With [immediate] there is no ramp — used
     * at service start and for a crossfade overlap, while still
     * silent, so the first sample already carries the effect.
     */
    fun setSurround(
        enabled: Boolean,
        bassAmount: Float,
        immediate: Boolean = false,
        initialPanPhase: Double? = null,
        panDepth: Float = Surround8dPolicy.PAN_DEPTH,
    ) {
        this.enabled = enabled
        this.bassAmount = bassAmount
        this.panDepth = panDepth
        if (initialPanPhase != null) pendingPanPhase = initialPanPhase
        dsp?.setEnabled(
            enabled = enabled,
            bassAmount = bassAmount,
            immediate = immediate,
            initialPanPhase = initialPanPhase,
            panDepth = panDepth,
        )
    }

    fun isSurroundEnabled(): Boolean = enabled

    /** Current orbit position, for seeding a crossfade overlap. */
    fun currentPanPhase(): Double = dsp?.panPhase ?: pendingPanPhase ?: 0.0

    override fun onConfigure(
        inputAudioFormat: AudioProcessor.AudioFormat,
    ): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        // The DSP is built for at most 8 channels; a wider
        // layout is declined untouched rather than risking
        // channel misalignment (v4.54 hotfix guard).
        if (inputAudioFormat.channelCount > MAX_CHANNELS) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        encoding = inputAudioFormat.encoding
        channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        sampleRate = inputAudioFormat.sampleRate.coerceAtLeast(1)
        // A format change (next track at another rate/layout)
        // gets a fresh DSP at the new format, carrying the same
        // toggle, bass amount and orbit phase, applied at once
        // so the effect never dips between tracks.
        val phase = dsp?.panPhase ?: pendingPanPhase
        dsp = Surround8dDsp(sampleRate, channels).apply {
            setEnabled(
                enabled = enabled,
                bassAmount = bassAmount,
                immediate = true,
                initialPanPhase = phase,
                panDepth = panDepth,
            )
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val output = replaceOutputBuffer(remaining)
        val effect = dsp
        // Bit-exact pass-through while the toggle is off and the
        // switch-off ramp has finished: the original sound.
        if (effect == null || effect.isBypassed) {
            output.put(inputBuffer)
            output.flip()
            return
        }
        val bytesPerSample =
            if (encoding == C.ENCODING_PCM_FLOAT) FLOAT_BYTES else SHORT_BYTES
        val frames = remaining / (bytesPerSample * channels)
        if (frames == 0) {
            // Not even one whole frame: pass the bytes on rather
            // than dropping or inventing audio.
            output.put(inputBuffer)
            output.flip()
            return
        }
        val sampleCount = frames * channels
        if (scratch.size < sampleCount) {
            scratch = FloatArray(sampleCount)
        }
        when (encoding) {
            C.ENCODING_PCM_FLOAT -> {
                for (i in 0 until sampleCount) {
                    scratch[i] = inputBuffer.float
                }
            }
            else -> {
                for (i in 0 until sampleCount) {
                    scratch[i] = inputBuffer.short / 32_768f
                }
            }
        }
        effect.process(scratch, frames)
        when (encoding) {
            C.ENCODING_PCM_FLOAT -> {
                for (i in 0 until sampleCount) {
                    output.putFloat(
                        scratch[i].coerceIn(-1f, 1f),
                    )
                }
            }
            else -> {
                for (i in 0 until sampleCount) {
                    output.putShort(
                        (scratch[i] * 32_767f).roundToInt()
                            .coerceIn(-32_768, 32_767)
                            .toShort(),
                    )
                }
            }
        }
        // Consume any trailing partial-frame bytes so the
        // pipeline never re-offers them; they cannot be a whole
        // frame and dropping them is inaudible. (The output
        // buffer was sized for the full input; flip at the
        // written position.)
        while (inputBuffer.hasRemaining()) {
            inputBuffer.get()
        }
        output.flip()
    }

    /**
     * Seek / new item: drop the reverb and bass tail so the old
     * position cannot ring into the new one. Toggle, bass amount
     * and orbit phase carry on.
     */
    override fun onFlush() {
        dsp?.resetTail()
    }

    override fun onReset() {
        dsp = null
        scratch = FloatArray(0)
    }

    private companion object {
        const val MAX_CHANNELS: Int = 8
        const val SHORT_BYTES: Int = 2
        const val FLOAT_BYTES: Int = 4
    }
}
