package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.playback.SleepEndOfTrackPolicy.Decision
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * End-of-track sleep (v3.34): the old watcher compared only the
 * song id, so a repeat-one / N-times wrap of the same track and
 * a queue ending on the same id never paused, and arming with
 * nothing playing paused the first track the moment it started.
 * These sequences feed the policy the real signals the player
 * reports: current id, REPEAT-transition count, STATE_ENDED.
 */
class SleepEndOfTrackPolicyTest {

    @Test fun advancingToNextTrackPauses() {
        val policy = SleepEndOfTrackPolicy(7L, 0L)
        assertEquals(
            Decision.CONTINUE,
            policy.onSample(7L, 0L, false, isPlaying = true),
        )
        assertEquals(
            Decision.PAUSE_AND_FINISH,
            policy.onSample(8L, 0L, false, isPlaying = true),
        )
    }

    @Test fun repeatWrapOfSameTrackPauses() {
        // Repeat-one (or the Nth repeat play wrapping): the id
        // never changes, the wrap count does.
        val policy = SleepEndOfTrackPolicy(7L, 3L)
        assertEquals(
            Decision.CONTINUE,
            policy.onSample(7L, 3L, false, isPlaying = true),
        )
        assertEquals(
            Decision.PAUSE_AND_FINISH,
            policy.onSample(7L, 4L, false, isPlaying = true),
        )
    }

    @Test fun queueEndingOnSameTrackPauses() {
        val policy = SleepEndOfTrackPolicy(7L, 0L)
        assertEquals(
            Decision.CONTINUE,
            policy.onSample(7L, 0L, false, isPlaying = true),
        )
        // STATE_ENDED keeps the last track current.
        assertEquals(
            Decision.PAUSE_AND_FINISH,
            policy.onSample(7L, 0L, true, isPlaying = false),
        )
    }

    @Test fun alreadyEndedAtArmTimeDoesNotCancelSleep() {
        // Armed on a finished queue, then play is pressed: the
        // stale ended state must not clear the timer before the
        // replay even starts; its real end still pauses.
        val policy = SleepEndOfTrackPolicy(7L, 0L)
        assertEquals(
            Decision.CONTINUE,
            policy.onSample(7L, 0L, true, isPlaying = false),
        )
        assertEquals(
            Decision.CONTINUE,
            policy.onSample(7L, 0L, false, isPlaying = true),
        )
        assertEquals(
            Decision.PAUSE_AND_FINISH,
            policy.onSample(7L, 0L, true, isPlaying = false),
        )
    }

    @Test fun armedWithNothingPlayingAdoptsFirstTrack() {
        val policy = SleepEndOfTrackPolicy(null, 5L)
        assertEquals(
            Decision.CONTINUE,
            policy.onSample(null, 5L, false, isPlaying = false),
        )
        // First track starts: adopt it, never pause it at once.
        // A wrap from before adoption (count already past the
        // arm-time value) is the new baseline, not an end.
        assertEquals(
            Decision.CONTINUE,
            policy.onSample(9L, 6L, false, isPlaying = true),
        )
        assertEquals(9L, policy.armedSongId)
        assertEquals(
            Decision.CONTINUE,
            policy.onSample(9L, 6L, false, isPlaying = true),
        )
        assertEquals(
            Decision.PAUSE_AND_FINISH,
            policy.onSample(9L, 7L, false, isPlaying = true),
        )
    }

    @Test fun replacedByStreamFinishesWithoutPausing() {
        // The user starts a preview/podcast (no current song)
        // while sleep is armed: the timer clears and must not
        // pause what they just chose to hear.
        val policy = SleepEndOfTrackPolicy(7L, 0L)
        assertEquals(
            Decision.CONTINUE,
            policy.onSample(7L, 0L, false, isPlaying = true),
        )
        assertEquals(
            Decision.FINISH_WITHOUT_PAUSE,
            policy.onSample(null, 0L, false, isPlaying = true),
        )
    }
}
