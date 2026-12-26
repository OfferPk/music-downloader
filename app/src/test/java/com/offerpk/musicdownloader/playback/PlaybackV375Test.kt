package com.offerpk.musicdownloader.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.75 asal gaps (playback): crossfade into a skip-intro
 * track, queue-rebuild play intent, radio cache age.
 */
class PlaybackV375Test {

    @Test fun overlapGuardMeasuresFromIntroStart() {
        // Next track intro-skip 30s, fade 5s: position 33s is
        // 3s into the fade — safe (old guard cancelled here).
        assertTrue(
            SkipRangePolicy.overlapElapsedSafe(33_000, 30_000, 5_000),
        )
        // 38s = 8s elapsed > 5s fade + 2s slack: runaway.
        assertFalse(
            SkipRangePolicy.overlapElapsedSafe(38_000, 30_000, 5_000),
        )
        // No skip: unchanged behaviour.
        assertTrue(SkipRangePolicy.overlapElapsedSafe(4_000, 0, 5_000))
        assertFalse(SkipRangePolicy.overlapElapsedSafe(8_000, 0, 5_000))
        // Not yet seeked to the start: safe.
        assertTrue(
            SkipRangePolicy.overlapElapsedSafe(0, 30_000, 5_000),
        )
    }

    @Test fun usableDurationIsInsideSkipRange() {
        assertEquals(
            150_000L,
            SkipRangePolicy.usableDurationMs(
                SkipRange(startMs = 30_000, endMs = 180_000),
                240_000,
            ),
        )
        assertEquals(
            210_000L,
            SkipRangePolicy.usableDurationMs(
                SkipRange(startMs = 30_000), 240_000,
            ),
        )
        assertEquals(
            240_000L,
            SkipRangePolicy.usableDurationMs(SkipRange(), 240_000),
        )
        assertEquals(
            0L,
            SkipRangePolicy.usableDurationMs(SkipRange(), 0),
        )
    }

    @Test fun rebuildPreservesPlayIntent() {
        // Buffering / focus-paused: wants to play.
        assertTrue(QueueRebuildPolicy.autoPlay(true, false))
        // Paused by user: stays paused, no blip.
        assertFalse(QueueRebuildPolicy.autoPlay(false, false))
        // Ended never restarts from an edit.
        assertFalse(QueueRebuildPolicy.autoPlay(true, true))
        assertFalse(QueueRebuildPolicy.autoPlay(false, true))
    }

    @Test fun radioCacheAgeTruth() {
        val now = 100L * 24 * 60 * 60 * 1000
        assertEquals(3L, RadioBrowser.cacheAgeDays(now - 3L * 86_400_000, now))
        assertEquals(0L, RadioBrowser.cacheAgeDays(now - 1000, now))
        assertEquals(null, RadioBrowser.cacheAgeDays(0, now))
        assertEquals(null, RadioBrowser.cacheAgeDays(now + 1000, now))
    }
}
