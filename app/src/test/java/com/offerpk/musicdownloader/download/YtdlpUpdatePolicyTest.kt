package com.offerpk.musicdownloader.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YtdlpUpdatePolicyTest {

    private val hour = 60L * 60L * 1000L
    private val day = 24L * hour
    private val now = 1_800_000_000_000L

    @Test
    fun neverUpdated_isDue() {
        assertTrue(YtdlpUpdatePolicy.autoUpdateDue(now, 0L, 0L))
    }

    @Test
    fun successWithinDay_notDue() {
        assertFalse(
            YtdlpUpdatePolicy.autoUpdateDue(now, now - hour, 0L),
        )
        assertFalse(
            YtdlpUpdatePolicy.autoUpdateDue(
                now, now - day + 1L, 0L,
            ),
        )
    }

    @Test
    fun successOlderThanDay_isDue() {
        assertTrue(
            YtdlpUpdatePolicy.autoUpdateDue(now, now - day, 0L),
        )
        assertTrue(
            YtdlpUpdatePolicy.autoUpdateDue(
                now, now - 7L * day, 0L,
            ),
        )
    }

    @Test
    fun failureDoesNotBlockForADay() {
        // The v3.06 bug: a failed attempt consumed the whole
        // 24 hours. Now only the short backoff applies, even
        // when no update has ever succeeded.
        assertFalse(
            YtdlpUpdatePolicy.autoUpdateDue(now, 0L, now - 1L),
        )
        assertTrue(
            YtdlpUpdatePolicy.autoUpdateDue(
                now, 0L, now - hour,
            ),
        )
        assertTrue(
            YtdlpUpdatePolicy.autoUpdateDue(
                now, now - 2L * day, now - 2L * hour,
            ),
        )
    }

    @Test
    fun recentFailureBacksOffEvenWhenSuccessIsOld() {
        assertFalse(
            YtdlpUpdatePolicy.autoUpdateDue(
                now, now - 3L * day, now - 30L * 60L * 1000L,
            ),
        )
    }

    @Test
    fun futureTimestampsDoNotLockUpdatesOut() {
        // Clock moved backwards after stamping: due again
        // rather than locked out past the interval.
        assertTrue(
            YtdlpUpdatePolicy.autoUpdateDue(now, now + day, 0L),
        )
        assertTrue(
            YtdlpUpdatePolicy.autoUpdateDue(now, 0L, now + hour),
        )
    }

    @Test
    fun failureBackoffGrowsAndCaps() {
        // v3.31: 1h, 2h, then capped at 4h.
        assertEquals(hour, YtdlpUpdatePolicy.failureBackoffMs(1))
        assertEquals(
            2L * hour, YtdlpUpdatePolicy.failureBackoffMs(2),
        )
        assertEquals(
            4L * hour, YtdlpUpdatePolicy.failureBackoffMs(3),
        )
        assertEquals(
            4L * hour, YtdlpUpdatePolicy.failureBackoffMs(99),
        )
        // Three failures in a row: not due at 2h, due at 4h.
        assertFalse(
            YtdlpUpdatePolicy.autoUpdateDue(
                now, 0L, now - 2L * hour, failureCount = 3,
            ),
        )
        assertTrue(
            YtdlpUpdatePolicy.autoUpdateDue(
                now, 0L, now - 4L * hour, failureCount = 3,
            ),
        )
    }

    @Test
    fun manualTapIgnoresClocksButNotARunningUpdate() {
        // canStart takes no clock at all: a manual tap is
        // gated only by an update already running.
        assertTrue(YtdlpUpdatePolicy.canStart(false))
        assertFalse(YtdlpUpdatePolicy.canStart(true))
    }
}
