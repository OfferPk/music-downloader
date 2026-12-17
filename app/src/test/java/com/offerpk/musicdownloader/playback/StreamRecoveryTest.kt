package com.offerpk.musicdownloader.playback

import androidx.media3.common.PlaybackException
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.download.SavedPodcast
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Streamed playback (preview / podcast) robustness: an expired URL
 * is re-resolved once per incident — not once ever, and never in a
 * loop — seeks and saved speeds are clamped to something sane, and
 * every failure reaches the user in plain words. Streams are never
 * library songs, so their ids must read as streams everywhere.
 */
class StreamRecoveryTest {

    private val expired = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS

    @Test fun expiredStreamErrorsAreRecoverable() {
        assertTrue(StreamRecoveryPolicy.isRecoverable(expired))
        assertTrue(
            StreamRecoveryPolicy.isRecoverable(
                PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            ),
        )
        assertTrue(
            StreamRecoveryPolicy.isRecoverable(
                PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
            ),
        )
    }

    @Test fun networkAndDecoderErrorsAreNotRetriedByResolving() {
        assertFalse(
            StreamRecoveryPolicy.isRecoverable(
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            ),
        )
        assertFalse(
            StreamRecoveryPolicy.isRecoverable(
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            ),
        )
        assertFalse(
            StreamRecoveryPolicy.isRecoverable(
                PlaybackException.ERROR_CODE_DECODING_FAILED,
            ),
        )
        assertFalse(
            StreamRecoveryPolicy.isRecoverable(
                PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
            ),
        )
    }

    @Test fun firstExpiryRetriesImmediateRefailureDoesNot() {
        val tracker = StreamRecoveryTracker()
        assertTrue(tracker.shouldRetry(expired, 3_600_000L, nowMs = 0L))
        // The fresh URL dies at the same spot seconds later: no loop.
        assertFalse(tracker.shouldRetry(expired, 3_605_000L, nowMs = 5_000L))
        assertFalse(tracker.shouldRetry(expired, 3_620_000L, nowMs = 30_000L))
    }

    @Test fun longPodcastSecondExpiryAfterProgressRetriesAgain() {
        val tracker = StreamRecoveryTracker()
        assertTrue(tracker.shouldRetry(expired, 3_600_000L, nowMs = 0L))
        // An hour of real playback later the new URL expires too.
        assertTrue(
            tracker.shouldRetry(expired, 7_200_000L, nowMs = 3_600_000L),
        )
    }

    @Test fun seekBackThenExpiryRetriesAfterInterval() {
        val tracker = StreamRecoveryTracker()
        assertTrue(tracker.shouldRetry(expired, 3_600_000L, nowMs = 0L))
        // User seeked back, so position alone would block forever;
        // the wall-clock interval lets a later incident recover.
        assertFalse(tracker.shouldRetry(expired, 60_000L, nowMs = 60_000L))
        assertTrue(
            tracker.shouldRetry(
                expired,
                60_000L,
                nowMs = StreamRecoveryTracker.MIN_INTERVAL_MS,
            ),
        )
    }

    @Test fun nonRecoverableErrorDoesNotBlockLaterExpiry() {
        val tracker = StreamRecoveryTracker()
        assertFalse(
            tracker.shouldRetry(
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                100_000L,
                nowMs = 0L,
            ),
        )
        assertTrue(tracker.shouldRetry(expired, 100_000L, nowMs = 1_000L))
    }

    @Test fun resetForgetsPreviousIncidents() {
        val tracker = StreamRecoveryTracker()
        assertTrue(tracker.shouldRetry(expired, 100_000L, nowMs = 0L))
        tracker.reset()
        assertTrue(tracker.shouldRetry(expired, 100_000L, nowMs = 1_000L))
    }

    @Test fun seekIsClampedIntoTheStream() {
        assertEquals(0L, StreamRecoveryPolicy.clampSeek(-5_000L, 60_000L))
        assertEquals(30_000L, StreamRecoveryPolicy.clampSeek(30_000L, 60_000L))
        assertEquals(60_000L, StreamRecoveryPolicy.clampSeek(999_000L, 60_000L))
        // Unknown duration: only the floor applies.
        assertEquals(999_000L, StreamRecoveryPolicy.clampSeek(999_000L, 0L))
        assertEquals(0L, StreamRecoveryPolicy.clampSeek(-1L, -1L))
    }

    @Test fun savedSpeedIsSanitizedToAnOfferedSpeed() {
        val speeds = SavedPodcast.SPEEDS
        assertEquals(1f, StreamRecoveryPolicy.sanitizeSpeed(1f, speeds))
        assertEquals(1.5f, StreamRecoveryPolicy.sanitizeSpeed(1.4f, speeds))
        assertEquals(2f, StreamRecoveryPolicy.sanitizeSpeed(99f, speeds))
        assertEquals(1f, StreamRecoveryPolicy.sanitizeSpeed(0f, speeds))
        assertEquals(1f, StreamRecoveryPolicy.sanitizeSpeed(Float.NaN, speeds))
        assertEquals(
            1f,
            StreamRecoveryPolicy.sanitizeSpeed(Float.POSITIVE_INFINITY, speeds),
        )
    }

    @Test fun streamIdsAreNeverLibrarySongs() {
        assertTrue(StreamRecoveryPolicy.isStreamMediaId("preview:abc123"))
        assertTrue(StreamRecoveryPolicy.isStreamMediaId("podcast:abc123"))
        assertFalse(StreamRecoveryPolicy.isStreamMediaId("42"))
        assertFalse(StreamRecoveryPolicy.isStreamMediaId(null))
        assertFalse(StreamRecoveryPolicy.isStreamMediaId(""))
    }

    @Test fun errorMessagesAreLocalizedAndNameTheStream() {
        // Wording lives in strings.xml (EN/UR); pure logic returns
        // the resource, podcast/preview variants distinct, so no
        // raw code/log can leak into what the user reads.
        assertEquals(
            R.string.err_stream_expired_podcast,
            StreamRecoveryPolicy.errorMessage(expired, StreamKind.PODCAST).resId,
        )
        assertEquals(
            R.string.err_stream_expired_preview,
            StreamRecoveryPolicy.errorMessage(expired, StreamKind.PREVIEW).resId,
        )
        assertEquals(
            R.string.err_no_internet_press_play,
            StreamRecoveryPolicy.errorMessage(
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                StreamKind.PREVIEW,
            ).resId,
        )
        assertEquals(
            R.string.err_timed_out_press_play,
            StreamRecoveryPolicy.errorMessage(
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                StreamKind.PODCAST,
            ).resId,
        )
        assertEquals(
            R.string.err_stream_part_podcast,
            StreamRecoveryPolicy.errorMessage(
                PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                StreamKind.PODCAST,
            ).resId,
        )
        assertEquals(
            R.string.err_stream_stopped_preview,
            StreamRecoveryPolicy.errorMessage(0, StreamKind.PREVIEW).resId,
        )
    }

    @Test fun savedPodcastResumeWindow() {
        fun saved(position: Long, duration: Long) = SavedPodcast(
            url = "https://www.youtube.com/watch?v=abc",
            title = "t",
            positionMs = position,
            durationMs = duration,
            speed = 1.5f,
        )
        assertFalse(saved(5_000L, 3_600_000L).isResumable())
        assertTrue(saved(600_000L, 3_600_000L).isResumable())
        assertFalse(saved(3_595_000L, 3_600_000L).isResumable())
        assertTrue(saved(600_000L, 0L).isResumable())
    }
}
