package com.offerpk.musicdownloader.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * One play count per playback instance (v2.58): pause/resume
 * never recounts, a repeat wrap or next track counts again, and
 * a queue that never actually sounds counts nothing.
 */
class PlayCountTrackerTest {

    @Test fun countsOnceWhenTrackActuallyPlays() {
        val tracker = PlayCountTracker()
        tracker.onTransition(7L)
        assertEquals(7L, tracker.onPlaying(7L))
        // Pause + resume the same instance: no recount.
        assertNull(tracker.onPlaying(7L))
        assertNull(tracker.onPlaying(7L))
    }

    @Test fun loadedPausedCountsNothingUntilPlaying() {
        val tracker = PlayCountTracker()
        tracker.onTransition(7L)
        // No onPlaying call while paused/buffering/error-skipped.
        tracker.onTransition(8L)
        assertEquals(8L, tracker.onPlaying(8L))
    }

    @Test fun repeatWrapAndNextTrackCountAgain() {
        val tracker = PlayCountTracker()
        tracker.onTransition(7L)
        assertEquals(7L, tracker.onPlaying(7L))
        // Repeat-one wrap: same id, new instance.
        tracker.onTransition(7L)
        assertEquals(7L, tracker.onPlaying(7L))
        // Auto-advance / manual next.
        tracker.onTransition(9L)
        assertEquals(9L, tracker.onPlaying(9L))
        // Back to the earlier track is a fresh play.
        tracker.onTransition(7L)
        assertEquals(7L, tracker.onPlaying(7L))
    }

    @Test fun previewPodcastAndEmptyNeverCount() {
        val tracker = PlayCountTracker()
        tracker.onTransition(null)
        assertNull(tracker.onPlaying(null))
        tracker.onTransition(7L)
        assertEquals(7L, tracker.onPlaying(7L))
        tracker.onTransition(null)
        assertNull(tracker.onPlaying(null))
    }

    @Test fun missedTransitionStillCountsOnce() {
        val tracker = PlayCountTracker()
        assertEquals(3L, tracker.onPlaying(3L))
        assertNull(tracker.onPlaying(3L))
        assertEquals(4L, tracker.onPlaying(4L))
        assertNull(tracker.onPlaying(4L))
    }
}
