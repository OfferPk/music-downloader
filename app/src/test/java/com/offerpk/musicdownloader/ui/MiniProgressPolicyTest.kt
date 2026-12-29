package com.offerpk.musicdownloader.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Mini-player progress truth (v4.38, Enhancement 5):
 * unknown duration hides the bar instead of a fake 0%;
 * a known duration gives a clamped fraction.
 */
class MiniProgressPolicyTest {

    @Test
    fun unknownDurationHidesBar() {
        assertNull(MiniProgressPolicy.fraction(0L, 0L))
        assertNull(MiniProgressPolicy.fraction(5_000L, 0L))
        assertNull(MiniProgressPolicy.fraction(5_000L, -1L))
        assertNull(MiniProgressPolicy.fraction(-1L, 60_000L))
    }

    @Test
    fun knownDurationClampsFraction() {
        assertEquals(
            0f, MiniProgressPolicy.fraction(0L, 60_000L),
        )
        assertEquals(
            0.5f, MiniProgressPolicy.fraction(30_000L, 60_000L),
        )
        assertEquals(
            1f, MiniProgressPolicy.fraction(60_000L, 60_000L),
        )
        // Past-the-end ticks clamp, never overflow.
        assertEquals(
            1f, MiniProgressPolicy.fraction(90_000L, 60_000L),
        )
    }
}
