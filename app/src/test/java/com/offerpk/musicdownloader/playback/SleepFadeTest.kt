package com.offerpk.musicdownloader.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sleep fade is pure maths: last 30 seconds smoothstep to
 * silence, shorter remainders fade proportionally over their whole
 * length, and the base volume is only ever scaled — never lost —
 * so cancel/extend/end can restore it exactly.
 */
class SleepFadeTest {

    private val eps = 0.0001f

    @Test fun fadeWindowIsThirtySecondsOrTheWholeRemainder() {
        assertEquals(30_000L, SleepFade.fadeWindowMs(15 * 60_000L))
        assertEquals(30_000L, SleepFade.fadeWindowMs(30_000L))
        // Shorter than the window: fade over everything that is left.
        assertEquals(10_000L, SleepFade.fadeWindowMs(10_000L))
        assertEquals(1L, SleepFade.fadeWindowMs(1L))
        assertEquals(0L, SleepFade.fadeWindowMs(0L))
        assertEquals(0L, SleepFade.fadeWindowMs(-5_000L))
    }

    @Test fun fullVolumeUntilTheWindowStarts() {
        val window = SleepFade.FADE_WINDOW_MS
        assertEquals(1f, SleepFade.volumeFactor(15 * 60_000L, window), eps)
        assertEquals(1f, SleepFade.volumeFactor(window + 1, window), eps)
        assertEquals(1f, SleepFade.volumeFactor(window, window), eps)
        assertFalse(SleepFade.isFading(window, window))
        assertTrue(SleepFade.isFading(window - 1, window))
    }

    @Test fun silenceAtTheEnd() {
        val window = SleepFade.FADE_WINDOW_MS
        assertEquals(0f, SleepFade.volumeFactor(0L, window), eps)
        assertEquals(0f, SleepFade.volumeFactor(-1L, window), eps)
        assertFalse(SleepFade.isFading(0L, window))
    }

    @Test fun smoothstepMidpointAndQuarterPoints() {
        val window = SleepFade.FADE_WINDOW_MS
        // Half-way through the fade the volume is halved.
        assertEquals(0.5f, SleepFade.volumeFactor(window / 2, window), eps)
        // Smoothstep, not linear: gentler than the straight line at
        // both ends (above 0.75 with 3/4 left, below 0.25 at 1/4).
        assertEquals(0.84375f, SleepFade.volumeFactor(window * 3 / 4, window), eps)
        assertEquals(0.15625f, SleepFade.volumeFactor(window / 4, window), eps)
    }

    @Test fun fadeIsMonotonicAndNeverJumps() {
        val window = SleepFade.FADE_WINDOW_MS
        var previous = 1f
        var remaining = window
        while (remaining >= 0L) {
            val factor = SleepFade.volumeFactor(remaining, window)
            assertTrue("factor rose at $remaining", factor <= previous + eps)
            // 250 ms ticks (the ViewModel's step) move the volume by
            // only a small amount: no audible steps.
            assertTrue("step too big at $remaining", previous - factor < 0.02f)
            previous = factor
            remaining -= 250L
        }
        assertEquals(0f, previous, eps)
    }

    @Test fun shortRemainderFadesProportionally() {
        // End-of-track set with 10 s left: full at 10 s, half at 5 s,
        // silence at 0 — the same curve compressed, no sudden drop.
        val window = SleepFade.fadeWindowMs(10_000L)
        assertEquals(1f, SleepFade.volumeFactor(10_000L, window), eps)
        assertEquals(0.5f, SleepFade.volumeFactor(5_000L, window), eps)
        assertEquals(0f, SleepFade.volumeFactor(0L, window), eps)
    }

    @Test fun baseVolumeIsScaledNotReplaced() {
        val window = SleepFade.FADE_WINDOW_MS
        // A quieter base volume fades from itself and restores to
        // itself, not to full blast.
        assertEquals(0.8f, SleepFade.volumeFor(0.8f, window, window), eps)
        assertEquals(0.4f, SleepFade.volumeFor(0.8f, window / 2, window), eps)
        assertEquals(0f, SleepFade.volumeFor(0.8f, 0L, window), eps)
        // Out-of-range bases are clamped, never amplified.
        assertEquals(1f, SleepFade.volumeFor(1.5f, window, window), eps)
        assertEquals(0f, SleepFade.volumeFor(-0.5f, window, window), eps)
    }

    @Test fun seekingBackOutOfTheWindowRestoresFullFactor() {
        val window = SleepFade.FADE_WINDOW_MS
        assertTrue(SleepFade.volumeFactor(5_000L, window) < 0.1f)
        // Remaining grows again (seek back / extend): factor is 1,
        // so the ViewModel puts the base volume straight back.
        assertEquals(1f, SleepFade.volumeFactor(45_000L, window), eps)
    }

    @Test fun noWindowMeansNoFadeUntilTheEnd() {
        assertEquals(1f, SleepFade.volumeFactor(5_000L, 0L), eps)
        assertEquals(0f, SleepFade.volumeFactor(0L, 0L), eps)
        assertFalse(SleepFade.isFading(5_000L, 0L))
    }
}
