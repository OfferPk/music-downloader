package com.offerpk.musicdownloader.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The counter lives in the playback service and is driven by player
 * transitions, so these tests simulate the exact transition sequence
 * the service sees with the screen locked / in the car: REPEAT when a
 * counted play wraps, AUTO when the final play ends and the queue
 * advances, SEEK for Next/Previous, PLAYLIST_CHANGED for a new queue.
 */
class RepeatCounterTest {

    @Test fun exactThreePlaysNoExtraPlay() {
        val counter = RepeatCounter()
        // Chosen during play 1: repeat-one until the final play.
        assertEquals(
            RepeatModeAction.REPEAT_ONE,
            counter.setTarget(3, 42L, RepeatCounter.MODE_ALL),
        )
        assertEquals("Repeat: 0/3", counter.badge())
        // Play 1 wraps into play 2.
        assertEquals(
            RepeatModeAction.REPEAT_ONE,
            counter.onRepeatTransition(42L),
        )
        assertEquals("Repeat: 1/3", counter.badge())
        // Play 2 wraps into play 3 (the final play): the normal mode
        // is restored during play 3, so it ends into the queue
        // instead of starting a 4th play.
        assertEquals(
            RepeatModeAction.RESTORE_FALLBACK,
            counter.onRepeatTransition(42L),
        )
        assertEquals("Repeat: 2/3", counter.badge())
        assertTrue(counter.isFinalPlay)
        // Play 3 ends and the queue advances by itself.
        assertEquals(
            RepeatModeAction.RESTORE_FALLBACK,
            counter.onAutoTransition(43L),
        )
        assertEquals(3, counter.completed)
        assertTrue(counter.finished)
        assertFalse(counter.isActive)
        assertEquals("Completed plays ✓", counter.badge())
        // The badge clears when the following track ends.
        assertEquals(
            RepeatModeAction.NONE,
            counter.onAutoTransition(44L),
        )
        assertEquals("Repeat: Off", counter.badge())
    }

    @Test fun targetOneNeverRepeats() {
        val counter = RepeatCounter()
        assertEquals(
            RepeatModeAction.RESTORE_FALLBACK,
            counter.setTarget(1, 7L, RepeatCounter.MODE_OFF),
        )
        assertEquals(
            RepeatModeAction.RESTORE_FALLBACK,
            counter.onAutoTransition(8L),
        )
        assertEquals(1, counter.completed)
        assertTrue(counter.finished)
    }

    @Test fun targetOneAtEndOfQueueFinishesOnEnded() {
        val counter = RepeatCounter()
        counter.setTarget(5, 7L, RepeatCounter.MODE_OFF)
        repeat(4) { counter.onRepeatTransition(7L) }
        assertTrue(counter.isFinalPlay)
        // Last track, fallback off: playback ends instead of advancing.
        assertEquals(
            RepeatModeAction.RESTORE_FALLBACK,
            counter.onPlaybackEnded(),
        )
        assertEquals(5, counter.completed)
        assertTrue(counter.finished)
    }

    @Test fun infiniteCountsEveryWrap() {
        val counter = RepeatCounter()
        assertEquals(
            RepeatModeAction.REPEAT_ONE,
            counter.setTarget(-1, 9L, RepeatCounter.MODE_ALL),
        )
        assertEquals("Repeat: ∞", counter.badge())
        repeat(4) {
            assertEquals(
                RepeatModeAction.REPEAT_ONE,
                counter.onRepeatTransition(9L),
            )
        }
        assertEquals(4, counter.completed)
        assertEquals("Repeat: ∞ · 4 played", counter.badge())
        assertTrue(counter.isActive)
        // Turning it off restores the normal mode.
        assertEquals(
            RepeatModeAction.RESTORE_FALLBACK,
            counter.setTarget(0, 9L, RepeatCounter.MODE_ALL),
        )
        assertEquals("Repeat: Off", counter.badge())
    }

    @Test fun manualNextTransfersTargetAndRestartsCount() {
        val counter = RepeatCounter()
        counter.setTarget(10, 1L, RepeatCounter.MODE_ALL)
        counter.onRepeatTransition(1L)
        counter.onRepeatTransition(1L)
        // Next from the car / lock screen: same target, fresh count.
        assertEquals(
            RepeatModeAction.REPEAT_ONE,
            counter.onSeekTransition(2L),
        )
        assertEquals(2L, counter.trackId)
        assertEquals(0, counter.completed)
        assertEquals("Repeat: 0/10", counter.badge())
    }

    @Test fun restartSameTrackDoesNotCountAsCompleted() {
        val counter = RepeatCounter()
        counter.setTarget(3, 1L, RepeatCounter.MODE_ALL)
        assertEquals(
            RepeatModeAction.NONE,
            counter.onSeekTransition(1L),
        )
        assertEquals(0, counter.completed)
    }

    @Test fun newQueueCancelsAndRestoresFallback() {
        val counter = RepeatCounter()
        counter.setTarget(10, 1L, RepeatCounter.MODE_ALL)
        counter.onRepeatTransition(1L)
        assertEquals(
            RepeatModeAction.RESTORE_FALLBACK,
            counter.onPlaylistChanged(5L),
        )
        assertFalse(counter.isActive)
        assertEquals("Repeat: Off", counter.badge())
    }

    @Test fun previewOrPodcastCancelsWithoutTouchingRepeatMode() {
        val counter = RepeatCounter()
        counter.setTarget(-1, 1L, RepeatCounter.MODE_ALL)
        // Non-numeric media id: the preview/podcast set repeat-off
        // itself, so the counter must not restore repeat-all over it.
        assertEquals(
            RepeatModeAction.NONE,
            counter.onPlaylistChanged(null),
        )
        assertFalse(counter.isActive)
    }

    @Test fun pendingTargetAdoptedByNextLocalTrack() {
        val counter = RepeatCounter()
        // Chosen in the Library before anything was playing.
        assertEquals(
            RepeatModeAction.NONE,
            counter.setTarget(3, null, RepeatCounter.MODE_ALL),
        )
        assertTrue(counter.snapshot().isPending)
        assertEquals(
            RepeatModeAction.REPEAT_ONE,
            counter.onPlaylistChanged(11L),
        )
        assertEquals(11L, counter.trackId)
        assertEquals("Repeat: 0/3", counter.badge())
    }

    @Test fun repeatOneFallbackIsCoercedSoCountStaysExact() {
        val counter = RepeatCounter()
        counter.setTarget(3, 1L, RepeatCounter.MODE_ONE)
        assertEquals(RepeatCounter.MODE_ALL, counter.fallbackRepeatMode)
        // Changing the normal mode mid-count only changes the
        // fallback; repeat-one stays until the final play.
        assertEquals(
            RepeatModeAction.NONE,
            counter.updateFallback(RepeatCounter.MODE_OFF),
        )
        counter.onRepeatTransition(1L)
        assertEquals(
            RepeatModeAction.RESTORE_FALLBACK,
            counter.onRepeatTransition(1L),
        )
        // A fallback change during the final play applies at once.
        assertEquals(
            RepeatModeAction.RESTORE_FALLBACK,
            counter.updateFallback(RepeatCounter.MODE_ALL),
        )
        assertEquals(RepeatCounter.MODE_ALL, counter.fallbackRepeatMode)
    }

    @Test fun unknownFallbackModeSanitizesToRepeatAll() {
        // A corrupt/foreign mode value must never reach the
        // player as-is; OFF and ALL are kept exactly, ONE and
        // everything unknown read as ALL (v3.34).
        val counter = RepeatCounter()
        counter.setTarget(3, 1L, 99)
        assertEquals(RepeatCounter.MODE_ALL, counter.fallbackRepeatMode)
        counter.updateFallback(-7)
        assertEquals(RepeatCounter.MODE_ALL, counter.fallbackRepeatMode)
        counter.updateFallback(RepeatCounter.MODE_OFF)
        assertEquals(RepeatCounter.MODE_OFF, counter.fallbackRepeatMode)
        counter.updateFallback(RepeatCounter.MODE_ALL)
        assertEquals(RepeatCounter.MODE_ALL, counter.fallbackRepeatMode)
    }

    @Test fun endedBeforeFinalPlayNeverBadgesCompleted() {
        // Queue stops during play 1 of 5 (track removed, error):
        // the owed plays never happened, so no completed badge.
        val counter = RepeatCounter()
        counter.setTarget(5, 7L, RepeatCounter.MODE_OFF)
        assertEquals(
            RepeatModeAction.RESTORE_FALLBACK,
            counter.onPlaybackEnded(),
        )
        assertFalse(counter.finished)
        assertFalse(counter.isActive)
        assertEquals("Repeat: Off", counter.badge())
    }

    @Test fun endedWhilePendingNeverBadgesCompleted() {
        val counter = RepeatCounter()
        counter.setTarget(1, null, RepeatCounter.MODE_ALL)
        assertEquals(
            RepeatModeAction.NONE,
            counter.onPlaybackEnded(),
        )
        assertFalse(counter.finished)
        assertEquals("Repeat: Off", counter.badge())
    }

    @Test fun autoAdvanceBeforeFinalPlayNeverBadgesCompleted() {
        // Repeat-one overridden mid-count and the queue moved on
        // by itself: stale count, not a completed one.
        val counter = RepeatCounter()
        counter.setTarget(5, 7L, RepeatCounter.MODE_ALL)
        counter.onRepeatTransition(7L)
        assertEquals(
            RepeatModeAction.RESTORE_FALLBACK,
            counter.onAutoTransition(8L),
        )
        assertFalse(counter.finished)
        assertFalse(counter.isActive)
        assertEquals("Repeat: Off", counter.badge())
    }

    @Test fun invalidTargetTurnsCountingOff() {
        val counter = RepeatCounter()
        counter.setTarget(3, 1L, RepeatCounter.MODE_ALL)
        assertEquals(
            RepeatModeAction.RESTORE_FALLBACK,
            counter.setTarget(-2, 1L, RepeatCounter.MODE_ALL),
        )
        assertFalse(counter.isActive)
    }
}
