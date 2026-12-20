package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.playback.PlaybackErrorSkip.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackErrorSkipTest {

    @Test
    fun playingQueueSkipsCorruptAndKeepsPlaying() {
        assertEquals(
            Action.SKIP_KEEP_PLAYING,
            PlaybackErrorSkip.decide(
                consecutiveErrors = 1,
                mediaItemCount = 10,
                currentIndex = 0,
                repeatAll = false,
                playWhenReady = true,
            ),
        )
    }

    @Test
    fun pausedRestoredQueueNeverAutoStarts() {
        // The v3.01 headline: a restored queue loads paused; a
        // corrupt first file must land paused on the next track,
        // not start the music by itself.
        assertEquals(
            Action.SKIP_STAY_PAUSED,
            PlaybackErrorSkip.decide(
                consecutiveErrors = 1,
                mediaItemCount = 10,
                currentIndex = 0,
                repeatAll = false,
                playWhenReady = false,
            ),
        )
    }

    @Test
    fun lastCorruptTrackStopsInsteadOfRetryingItself() {
        assertEquals(
            Action.STOP,
            PlaybackErrorSkip.decide(
                consecutiveErrors = 1,
                mediaItemCount = 5,
                currentIndex = 4,
                repeatAll = false,
                playWhenReady = true,
            ),
        )
    }

    @Test
    fun lastCorruptTrackWrapsOnlyWithRepeatAll() {
        assertEquals(
            Action.SKIP_KEEP_PLAYING,
            PlaybackErrorSkip.decide(
                consecutiveErrors = 1,
                mediaItemCount = 5,
                currentIndex = 4,
                repeatAll = true,
                playWhenReady = true,
            ),
        )
    }

    @Test
    fun goodTrackAfterManyCorruptIsReached() {
        // Old fixed cap of 3 stopped here; the queue-size cap
        // keeps skipping while untried items remain.
        assertEquals(
            Action.SKIP_KEEP_PLAYING,
            PlaybackErrorSkip.decide(
                consecutiveErrors = 4,
                mediaItemCount = 10,
                currentIndex = 3,
                repeatAll = false,
                playWhenReady = true,
            ),
        )
    }

    @Test
    fun allCorruptQueueTerminatesWithoutRetrying() {
        // Repeat-all, every item already failed once in this
        // streak: stop instead of wrapping onto a known-bad file.
        assertEquals(
            Action.STOP,
            PlaybackErrorSkip.decide(
                consecutiveErrors = 3,
                mediaItemCount = 3,
                currentIndex = 2,
                repeatAll = true,
                playWhenReady = true,
            ),
        )
        assertEquals(
            Action.STOP,
            PlaybackErrorSkip.decide(
                consecutiveErrors = 2,
                mediaItemCount = 2,
                currentIndex = 0,
                repeatAll = true,
                playWhenReady = true,
            ),
        )
    }

    @Test
    fun singleItemAndEmptyQueueStop() {
        assertEquals(
            Action.STOP,
            PlaybackErrorSkip.decide(
                consecutiveErrors = 1,
                mediaItemCount = 1,
                currentIndex = 0,
                repeatAll = true,
                playWhenReady = true,
            ),
        )
        assertEquals(
            Action.STOP,
            PlaybackErrorSkip.decide(
                consecutiveErrors = 1,
                mediaItemCount = 0,
                currentIndex = 0,
                repeatAll = false,
                playWhenReady = false,
            ),
        )
    }
}
