package com.offerpk.musicdownloader.playback

/**
 * Pure volume maths for the sleep timer's gentle stop.
 *
 * The fade runs over the last [FADE_WINDOW_MS] before the timer
 * ends. A timer (or the rest of a track, for end-of-track sleep)
 * shorter than that fades over its whole remaining time instead,
 * so a 10-second remainder still starts at full volume and reaches
 * silence exactly at the end — proportional, never a sudden drop
 * part-way through.
 *
 * The curve is smoothstep: it leaves full volume slowly, falls
 * fastest in the middle, and eases into silence, which sounds far
 * gentler than a straight line at the same length. This object
 * only computes numbers; the ViewModel owns the timer and the
 * player volume, and nothing here touches the queue, the repeat
 * counter, or category isolation.
 */
object SleepFade {

    /** How long before the end the volume starts to fall. */
    const val FADE_WINDOW_MS: Long = 30_000L

    /**
     * The fade length for a timer/remainder of [totalMs]: the full
     * window, or the whole remainder when that is shorter. A
     * non-positive total has no fade.
     */
    fun fadeWindowMs(totalMs: Long): Long =
        totalMs.coerceIn(0L, FADE_WINDOW_MS)

    /**
     * Volume multiplier (0..1) with [remainingMs] left of a fade
     * that lasts [fadeWindowMs]. At or before the window start it
     * is 1 (untouched), at zero remaining it is 0 (silence), and
     * in between it follows the smoothstep curve. Seeking back out
     * of the window therefore returns exactly 1 again.
     */
    fun volumeFactor(remainingMs: Long, fadeWindowMs: Long): Float {
        if (remainingMs <= 0L) return 0f
        if (fadeWindowMs <= 0L) return 1f
        if (remainingMs >= fadeWindowMs) return 1f
        val fraction = remainingMs.toFloat() / fadeWindowMs.toFloat()
        // Smoothstep: gentle at both ends, monotonic in between.
        return fraction * fraction * (3f - 2f * fraction)
    }

    /**
     * The player volume to apply: the volume the user was listening
     * at ([baseVolume], captured before the fade began) scaled by
     * [volumeFactor]. Restoring after the timer is simply applying
     * [baseVolume] again, so the next play is at normal volume.
     */
    fun volumeFor(baseVolume: Float, remainingMs: Long, fadeWindowMs: Long): Float =
        baseVolume.coerceIn(0f, 1f) * volumeFactor(remainingMs, fadeWindowMs)

    /** True while the fade is actually lowering the volume. */
    fun isFading(remainingMs: Long, fadeWindowMs: Long): Boolean =
        fadeWindowMs > 0L && remainingMs in 1 until fadeWindowMs
}
