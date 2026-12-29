package com.offerpk.musicdownloader.playback

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Ambient layers the mixer can blend under (or instead of) music. */
enum class AmbientSound { RAIN, THUNDER, WIND, FIRE, WHITE_NOISE, BROWN_NOISE }

/**
 * Sleep-timer ambient fade trigger (v4.41): exactly
 * one fade start when the remaining time enters the
 * window — not one restart per 250 ms tick, each
 * capturing already-faded volumes as its start — and
 * a restore when the timer is extended, handed over,
 * seeked back, or cancelled before the end, so the
 * ambient layers come back at their pre-fade volumes
 * instead of dying under a timer that no longer ends.
 * Expiry itself (remaining reaching ~0, then null)
 * never restores: the fade finishing is the point.
 */
object AmbientSleepFadePolicy {
    const val FADE_WINDOW_MS = 3_500L

    /** Cancel above this remaining restores; at/below
     *  it the fade is already at the expiry edge and
     *  is indistinguishable from the timer ending. */
    const val CANCEL_RESTORE_ABOVE_MS = 500L

    enum class Action { NONE, START_FADE, RESTORE }

    data class Decision(
        val action: Action,
        val triggered: Boolean,
    )

    fun decide(
        previousRemainingMs: Long?,
        remainingMs: Long?,
        triggered: Boolean,
    ): Decision = when {
        !triggered &&
            remainingMs != null &&
            remainingMs in 1..FADE_WINDOW_MS ->
            Decision(Action.START_FADE, triggered = true)
        triggered &&
            remainingMs != null &&
            remainingMs > FADE_WINDOW_MS ->
            // Extend / handover / seek back out.
            Decision(Action.RESTORE, triggered = false)
        triggered && remainingMs == null ->
            if ((previousRemainingMs ?: 0L) >
                CANCEL_RESTORE_ABOVE_MS
            ) {
                // Cancelled before the end.
                Decision(Action.RESTORE, triggered = false)
            } else {
                // The timer ended; fade stands.
                Decision(Action.NONE, triggered = false)
            }
        else -> Decision(Action.NONE, triggered)
    }
}

/**
 * Procedural ambient mixer: every sound is synthesised offline
 * on the phone — no audio assets, no network, nothing to
 * download. Each sound is a short generated loop (see
 * [AmbientSynth]) played through its own [AudioTrack], so any
 * blend works: rain + distant thunder, fire + wind, and so on.
 *
 * Volume 0 stops and releases that sound's track; a positive
 * volume starts it if needed. [fadeOutAndStop] eases every
 * layer down together (sleep timer) instead of cutting them.
 *
 * All entry points are thread-safe; a manual [setVolume] or
 * [stopAll] cancels a fade in progress. Track failures are
 * swallowed — an ambient layer must never crash playback.
 */
class AmbientMixer {

    private val lock = Any()
    private val volumes = mutableMapOf<AmbientSound, Float>()
    private val tracks = mutableMapOf<AmbientSound, AudioTrack>()
    private val loops = mutableMapOf<AmbientSound, ShortArray>()

    /** Bumped whenever a fade is cancelled or replaced. */
    private var fadeGeneration = 0

    /**
     * Pre-fade volumes of a sleep fade (v4.41), kept
     * so extend/cancel can restore them exactly.
     * Non-null also means the fade already triggered:
     * a second fadeOutAndStop is a no-op, never a
     * restart from already-faded levels. A manual
     * setVolume/stopAll clears it (user truth wins).
     */
    private var sleepFadeVolumes: Map<AmbientSound, Float>? = null

    /**
     * Sets [sound]'s volume, clamped to 0..1. Zero stops and
     * releases its track; a positive value starts the loop if
     * it is not already playing. Cancels any fade in progress.
     */
    fun setVolume(sound: AmbientSound, volume: Float) {
        val clamped = AmbientSynth.clampVolume(volume)
        synchronized(lock) {
            fadeGeneration++
            sleepFadeVolumes = null
            applyVolumeLocked(sound, clamped)
        }
    }

    /** Current volume of [sound], 0 when it is not playing. */
    fun volume(sound: AmbientSound): Float =
        synchronized(lock) { volumes[sound] ?: 0f }

    /** True while [sound]'s loop is actually playing. */
    fun isPlaying(sound: AmbientSound): Boolean =
        synchronized(lock) {
            tracks.containsKey(sound) && (volumes[sound] ?: 0f) > 0f
        }

    /** Stops and releases every layer at once. */
    fun stopAll() {
        synchronized(lock) {
            fadeGeneration++
            sleepFadeVolumes = null
            stopAllLocked()
        }
    }

    /**
     * Cancel a sleep fade and put every layer back
     * at its pre-fade volume (v4.41) — the timer was
     * extended or cancelled, so the ambient sound
     * the user chose keeps playing. No fade captured
     * = nothing is touched.
     */
    fun cancelSleepFadeAndRestore() {
        synchronized(lock) {
            val restore = sleepFadeVolumes ?: return
            sleepFadeVolumes = null
            fadeGeneration++
            for (sound in AmbientSound.entries) {
                applyVolumeLocked(sound, restore[sound] ?: 0f)
            }
        }
    }

    /**
     * Fades every playing layer to silence over [durationMs],
     * then stops and releases them. With nothing playing (or a
     * non-positive duration) it simply stops everything. Runs
     * on a short-lived daemon thread; [setVolume]/[stopAll]
     * cancel it.
     */
    fun fadeOutAndStop(durationMs: Long = 3000) {
        val generation: Int
        val startVolumes: Map<AmbientSound, Float>
        synchronized(lock) {
            // One trigger (v4.41): already fading for
            // this sleep timer — never restart from
            // the already-faded levels.
            if (sleepFadeVolumes != null) return
            generation = ++fadeGeneration
            startVolumes = volumes.filterValues { it > 0f }
            if (durationMs <= 0L || startVolumes.isEmpty()) {
                stopAllLocked()
                return
            }
            sleepFadeVolumes = startVolumes
        }
        val thread = Thread {
            val startedAt = System.currentTimeMillis()
            while (true) {
                val elapsed = System.currentTimeMillis() - startedAt
                val factor = AmbientSynth.fadeFactor(elapsed, durationMs)
                synchronized(lock) {
                    if (generation != fadeGeneration) return@Thread
                    if (factor <= 0f) {
                        stopAllLocked()
                        return@Thread
                    }
                    for ((sound, start) in startVolumes) {
                        val current = start * factor
                        volumes[sound] = current
                        runCatching { tracks[sound]?.setVolume(current) }
                    }
                }
                try {
                    Thread.sleep(FADE_STEP_MS)
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }
        }
        thread.isDaemon = true
        thread.name = "ambient-fade"
        thread.start()
    }

    /** Applies a clamped volume; caller must hold [lock]. */
    private fun applyVolumeLocked(sound: AmbientSound, clamped: Float) {
        if (clamped <= 0f) {
            volumes[sound] = 0f
            releaseTrackLocked(sound)
            return
        }
        val track = tracks[sound] ?: startTrackLocked(sound)
        if (track == null) {
            // The device refused a track; report silence honestly.
            volumes[sound] = 0f
            return
        }
        volumes[sound] = clamped
        runCatching { track.setVolume(clamped) }
    }

    /** Creates and starts [sound]'s looping track, or null. */
    private fun startTrackLocked(sound: AmbientSound): AudioTrack? {
        val loop = loops.getOrPut(sound) { AmbientSynth.generateLoop(sound) }
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(AmbientSynth.SAMPLE_RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(loop.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
        }.getOrNull() ?: return null
        val written = runCatching {
            track.write(loop, 0, loop.size)
        }.getOrDefault(0)
        if (written < loop.size) {
            runCatching { track.release() }
            return null
        }
        val started = runCatching {
            track.setLoopPoints(0, loop.size, -1)
            track.play()
            true
        }.getOrDefault(false)
        if (!started) {
            runCatching { track.release() }
            return null
        }
        tracks[sound] = track
        return track
    }

    private fun releaseTrackLocked(sound: AmbientSound) {
        val track = tracks.remove(sound) ?: return
        runCatching { track.pause() }
        runCatching { track.flush() }
        runCatching { track.release() }
    }

    private fun stopAllLocked() {
        for (sound in AmbientSound.entries) {
            volumes[sound] = 0f
            releaseTrackLocked(sound)
        }
    }

    private companion object {
        const val FADE_STEP_MS = 50L
    }
}

/**
 * Pure synthesis maths behind [AmbientMixer]: no Android types,
 * so every recipe is unit-testable on the JVM.
 *
 * Loops are [LOOP_SECONDS] of mono PCM16 at [SAMPLE_RATE] —
 * small enough to keep all six cached (~1 MB) and long enough
 * that the repeat is not obvious. Each recipe is deterministic
 * (fixed seed per sound), peak-normalised below clipping, and
 * crossfaded at the seam so the loop point never clicks.
 */
internal object AmbientSynth {

    const val SAMPLE_RATE = 22_050
    const val LOOP_SECONDS = 4
    const val LOOP_FRAMES = SAMPLE_RATE * LOOP_SECONDS

    /** Crossfade length that hides the loop seam. */
    private const val SEAM_FRAMES = SAMPLE_RATE / 4

    /** Volume clamped to 0..1; NaN becomes silence. */
    fun clampVolume(volume: Float): Float =
        if (volume.isNaN()) 0f else volume.coerceIn(0f, 1f)

    /**
     * Fade multiplier [elapsedMs] into a fade of [durationMs]:
     * 1 at the start, 0 at (and past) the end, smoothstep in
     * between so the last of the sound leaves gently.
     */
    fun fadeFactor(elapsedMs: Long, durationMs: Long): Float {
        if (durationMs <= 0L) return 0f
        if (elapsedMs <= 0L) return 1f
        if (elapsedMs >= durationMs) return 0f
        val remaining = 1f - elapsedMs.toFloat() / durationMs.toFloat()
        return remaining * remaining * (3f - 2f * remaining)
    }

    /** The seamless PCM16 loop for [sound]. */
    fun generateLoop(sound: AmbientSound): ShortArray {
        // Generate past the loop end, then blend that tail into
        // the head: the last sample then flows into the first
        // exactly as the generator would have continued.
        val total = LOOP_FRAMES + SEAM_FRAMES
        val raw = when (sound) {
            AmbientSound.RAIN -> rain(total)
            AmbientSound.THUNDER -> thunder(total)
            AmbientSound.WIND -> wind(total)
            AmbientSound.FIRE -> fire(total)
            AmbientSound.WHITE_NOISE -> whiteNoise(total)
            AmbientSound.BROWN_NOISE -> brownNoise(total)
        }
        val out = FloatArray(LOOP_FRAMES)
        for (i in 0 until LOOP_FRAMES) {
            out[i] = if (i < SEAM_FRAMES) {
                val t = i.toFloat() / SEAM_FRAMES
                raw[LOOP_FRAMES + i] * (1f - t) + raw[i] * t
            } else {
                raw[i]
            }
        }
        return toPcm16(out, peakFor(sound))
    }

    /** Target peak per sound, leaving headroom for layering. */
    private fun peakFor(sound: AmbientSound): Float = when (sound) {
        AmbientSound.RAIN -> 0.75f
        AmbientSound.THUNDER -> 0.85f
        AmbientSound.WIND -> 0.8f
        AmbientSound.FIRE -> 0.8f
        AmbientSound.WHITE_NOISE -> 0.5f
        AmbientSound.BROWN_NOISE -> 0.85f
    }

    private fun randomFor(sound: AmbientSound): Random =
        Random(0x5EED + sound.ordinal * 7919)

    /** Uniform white noise, -1..1. */
    private fun whiteNoise(frames: Int): FloatArray {
        val random = randomFor(AmbientSound.WHITE_NOISE)
        return FloatArray(frames) { random.nextFloat() * 2f - 1f }
    }

    /** Leaky-integrated noise: deep, soft, no hiss. */
    private fun brownNoise(frames: Int): FloatArray {
        val random = randomFor(AmbientSound.BROWN_NOISE)
        val out = FloatArray(frames)
        var last = 0f
        for (i in 0 until frames) {
            val white = random.nextFloat() * 2f - 1f
            last = (last + 0.02f * white) / 1.02f
            out[i] = last * 3.5f
        }
        return out
    }

    /**
     * Rain: white noise through two gentle low-pass stages for
     * the hiss-and-patter body, a touch of raw noise on top for
     * the closest drops, and a slow random swell so it breathes.
     */
    private fun rain(frames: Int): FloatArray {
        val random = randomFor(AmbientSound.RAIN)
        val out = FloatArray(frames)
        var stage1 = 0f
        var stage2 = 0f
        var swell = 0f
        var swellTarget = 0f
        for (i in 0 until frames) {
            val white = random.nextFloat() * 2f - 1f
            stage1 += 0.45f * (white - stage1)
            stage2 += 0.45f * (stage1 - stage2)
            if (i % (SAMPLE_RATE / 2) == 0) {
                swellTarget = random.nextFloat() * 2f - 1f
            }
            swell += 0.0002f * (swellTarget - swell)
            val gain = 0.85f + 0.3f * swell
            out[i] = (stage2 * 1.6f + white * 0.12f) * gain
        }
        return out
    }

    /**
     * Wind: heavily low-passed noise whose brightness and level
     * rise and fall twice per loop (whole cycles, so the seam
     * stays smooth) — gusts, not a steady fan.
     */
    private fun wind(frames: Int): FloatArray {
        val random = randomFor(AmbientSound.WIND)
        val out = FloatArray(frames)
        var low = 0f
        var lower = 0f
        for (i in 0 until frames) {
            val phase = 2.0 * PI * 2.0 * i / LOOP_FRAMES
            val gust = 0.5f + 0.5f * sin(phase).toFloat()
            val alpha = 0.015f + 0.05f * gust
            val white = random.nextFloat() * 2f - 1f
            low += alpha * (white - low)
            lower += alpha * (low - lower)
            out[i] = lower * (0.45f + 0.85f * gust) * 6f
        }
        return out
    }

    /**
     * Thunder: a deep brown-noise rumble under one slow swell
     * per loop, plus a quiet 45 Hz body tone riding the same
     * swell (180 whole cycles per loop, so no seam click).
     */
    private fun thunder(frames: Int): FloatArray {
        val random = randomFor(AmbientSound.THUNDER)
        val out = FloatArray(frames)
        var last = 0f
        var low = 0f
        for (i in 0 until frames) {
            val white = random.nextFloat() * 2f - 1f
            last = (last + 0.02f * white) / 1.02f
            low += 0.012f * (last * 3.5f - low)
            val swellPhase = PI * i / LOOP_FRAMES
            val swell = sin(swellPhase).toFloat()
            val env = 0.3f + 0.7f * swell * swell
            val body = sin(2.0 * PI * 45.0 * i / SAMPLE_RATE).toFloat()
            out[i] = (low * 2.2f + body * 0.18f) * env
        }
        return out
    }

    /**
     * Fire: a low, warm noise bed with random crackles — short
     * decaying bursts of bright noise, a few bigger pops among
     * many small snaps.
     */
    private fun fire(frames: Int): FloatArray {
        val random = randomFor(AmbientSound.FIRE)
        val out = FloatArray(frames)
        var low = 0f
        for (i in 0 until frames) {
            val white = random.nextFloat() * 2f - 1f
            low += 0.06f * (white - low)
            out[i] = low * 0.9f
        }
        // Roughly 14 crackles a second, lengths 5-70 ms.
        val crackles = frames * 14 / SAMPLE_RATE
        repeat(crackles) {
            val start = random.nextInt(frames)
            val length = SAMPLE_RATE / 200 + random.nextInt(SAMPLE_RATE / 15)
            val big = random.nextFloat() < 0.12f
            val amplitude = if (big) {
                0.9f + random.nextFloat() * 0.6f
            } else {
                0.25f + random.nextFloat() * 0.5f
            }
            val decay = exp(-3.0 / length).toFloat()
            var envelope = amplitude
            var previous = 0f
            for (j in 0 until length) {
                val index = start + j
                if (index >= frames) break
                val white = random.nextFloat() * 2f - 1f
                // Bright edge: difference of successive noise.
                out[index] += (white - previous) * 0.5f * envelope
                previous = white
                envelope *= decay
            }
        }
        return out
    }

    /** Peak-normalises [samples] to [peak] and converts to PCM16. */
    private fun toPcm16(samples: FloatArray, peak: Float): ShortArray {
        var max = 0f
        for (sample in samples) max = maxOf(max, abs(sample))
        val scale = if (max > 0f) peak * Short.MAX_VALUE / max else 0f
        return ShortArray(samples.size) { i ->
            (samples[i] * scale).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
    }

    /** RMS level 0..1; used by tests to prove a loop is audible. */
    internal fun rms(samples: ShortArray): Float {
        if (samples.isEmpty()) return 0f
        var sum = 0.0
        for (sample in samples) {
            val v = sample.toDouble() / Short.MAX_VALUE
            sum += v * v
        }
        return sqrt(sum / samples.size).toFloat()
    }
}
