package com.offerpk.musicdownloader.playback

import androidx.media3.common.PlaybackException
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.download.PodcastPositionSavePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.78 slice A: podcast exact position save from the service,
 * radio network-loss / behind-live-window handling, and strict
 * category parsing for speed/EQ/loudness (unknown is never
 * Songs). Categories stay separate; library skip logic and
 * preview/podcast messages are unchanged.
 */
class PlaybackV378Test {

    // ---- (1) podcast force-save policy ----

    @Test fun forceSaveBypassesMovementThrottle() {
        // Same episode, only 1s past the last save: the throttle
        // alone would drop it, force (pause/error/destroy) saves
        // the exact second.
        assertFalse(
            PodcastPositionSavePolicy.shouldSave(
                episodeId = "ep1",
                lastSavedEpisodeId = "ep1",
                lastSavedPositionMs = 600_000L,
                positionMs = 601_000L,
                finished = false,
                storedPositionMs = 600_000L,
            ),
        )
        assertTrue(
            PodcastPositionSavePolicy.shouldSave(
                episodeId = "ep1",
                lastSavedEpisodeId = "ep1",
                lastSavedPositionMs = 600_000L,
                positionMs = 601_000L,
                finished = false,
                storedPositionMs = 600_000L,
                force = true,
            ),
        )
    }

    @Test fun forceSaveAtZeroNeverErasesStoredResumePoint() {
        // Error before the seek lands reports position 0; that 0
        // must not wipe a real resume point, even under force.
        assertFalse(
            PodcastPositionSavePolicy.shouldSave(
                episodeId = "ep1",
                lastSavedEpisodeId = "ep1",
                lastSavedPositionMs = 600_000L,
                positionMs = 0L,
                finished = false,
                storedPositionMs = 600_000L,
                force = true,
            ),
        )
        // Nothing stored yet: a forced 0 is harmless and saves.
        assertTrue(
            PodcastPositionSavePolicy.shouldSave(
                episodeId = "ep1",
                lastSavedEpisodeId = null,
                lastSavedPositionMs = -1L,
                positionMs = 0L,
                finished = false,
                storedPositionMs = 0L,
                force = true,
            ),
        )
    }

    @Test fun forceSaveFinishedStillSaves() {
        assertTrue(
            PodcastPositionSavePolicy.shouldSave(
                episodeId = "ep1",
                lastSavedEpisodeId = "ep1",
                lastSavedPositionMs = 3_599_000L,
                positionMs = 3_600_000L,
                finished = true,
                storedPositionMs = 3_599_000L,
                force = true,
            ),
        )
    }

    // ---- (2) radio network loss / behind live window ----

    @Test fun radioMediaIdIsRecognised() {
        assertTrue(StreamRecoveryPolicy.isRadioMediaId("radio:abc-123"))
        assertFalse(StreamRecoveryPolicy.isRadioMediaId("podcast:abc"))
        assertFalse(StreamRecoveryPolicy.isRadioMediaId("42"))
        assertFalse(StreamRecoveryPolicy.isRadioMediaId(null))
    }

    @Test fun behindLiveWindowRecoversOnlyForRadio() {
        val behind = PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW
        assertTrue(
            StreamRecoveryPolicy.shouldRecoverLiveEdge(
                behind, "radio:abc", nowMs = 100_000L,
                lastRecoveryAtMs = 0L,
            ),
        )
        // A library song / podcast is not a live stream.
        assertFalse(
            StreamRecoveryPolicy.shouldRecoverLiveEdge(
                behind, "42", nowMs = 100_000L, lastRecoveryAtMs = 0L,
            ),
        )
        assertFalse(
            StreamRecoveryPolicy.shouldRecoverLiveEdge(
                behind, "podcast:abc", nowMs = 100_000L,
                lastRecoveryAtMs = 0L,
            ),
        )
        // Other errors never take the live-edge path.
        assertFalse(
            StreamRecoveryPolicy.shouldRecoverLiveEdge(
                PlaybackException
                    .ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                "radio:abc", nowMs = 100_000L, lastRecoveryAtMs = 0L,
            ),
        )
    }

    @Test fun liveEdgeRecoveryIsBoundedByInterval() {
        val behind = PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW
        val interval = StreamRecoveryPolicy.LIVE_EDGE_MIN_INTERVAL_MS
        // Repeat inside the window: no seek/prepare loop.
        assertFalse(
            StreamRecoveryPolicy.shouldRecoverLiveEdge(
                behind, "radio:abc",
                nowMs = 100_000L + interval - 1L,
                lastRecoveryAtMs = 100_000L,
            ),
        )
        // After the window a fresh recovery is allowed again.
        assertTrue(
            StreamRecoveryPolicy.shouldRecoverLiveEdge(
                behind, "radio:abc",
                nowMs = 100_000L + interval,
                lastRecoveryAtMs = 100_000L,
            ),
        )
    }

    @Test fun networkErrorsAreNamedPlainlyForRadio() {
        assertTrue(
            StreamRecoveryPolicy.isNetworkError(
                PlaybackException
                    .ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            ),
        )
        assertTrue(
            StreamRecoveryPolicy.isNetworkError(
                PlaybackException
                    .ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            ),
        )
        assertFalse(
            StreamRecoveryPolicy.isNetworkError(
                PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW,
            ),
        )
        assertEquals(
            R.string.err_radio_no_internet,
            StreamRecoveryPolicy.errorMessage(
                PlaybackException
                    .ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                StreamKind.RADIO,
            ).resId,
        )
        assertEquals(
            R.string.err_radio_timed_out,
            StreamRecoveryPolicy.errorMessage(
                PlaybackException
                    .ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                StreamKind.RADIO,
            ).resId,
        )
        assertEquals(
            R.string.err_radio_stopped,
            StreamRecoveryPolicy.errorMessage(
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                StreamKind.RADIO,
            ).resId,
        )
        // Podcast/preview network wording is unchanged.
        assertEquals(
            R.string.err_no_internet_press_play,
            StreamRecoveryPolicy.errorMessage(
                PlaybackException
                    .ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                StreamKind.PODCAST,
            ).resId,
        )
        assertEquals(
            R.string.err_timed_out_press_play,
            StreamRecoveryPolicy.errorMessage(
                PlaybackException
                    .ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                StreamKind.PREVIEW,
            ).resId,
        )
    }

    // ---- (4) strict category: unknown is never Songs ----

    @Test fun unknownCategoryIsNeutralNotSongs() {
        assertNull(CategoryPlaybackPolicy.categoryOrNull("RADIO"))
        assertNull(CategoryPlaybackPolicy.categoryOrNull("PODCAST"))
        assertNull(CategoryPlaybackPolicy.categoryOrNull(""))
        assertNull(CategoryPlaybackPolicy.categoryOrNull(null))
        assertEquals(
            ContentCategory.SONGS,
            CategoryPlaybackPolicy.categoryOrNull("SONGS"),
        )
        assertEquals(
            ContentCategory.NAAT,
            CategoryPlaybackPolicy.categoryOrNull("NAAT"),
        )
        assertEquals(
            ContentCategory.QAWWALI,
            CategoryPlaybackPolicy.categoryOrNull("QAWWALI"),
        )
    }

    @Test fun unknownCategorySpeedIsExactlyOne() {
        val saved = { category: ContentCategory ->
            when (category) {
                ContentCategory.SONGS -> 1.5f
                ContentCategory.NAAT -> 0.75f
                ContentCategory.QAWWALI -> 1.25f
            }
        }
        assertEquals(
            1.5f,
            CategoryPlaybackPolicy.speedFor("SONGS", saved),
            0f,
        )
        assertEquals(
            0.75f,
            CategoryPlaybackPolicy.speedFor("NAAT", saved),
            0f,
        )
        // Unknown never borrows the Songs speed.
        assertEquals(
            1f,
            CategoryPlaybackPolicy.speedFor("RADIO", saved),
            0f,
        )
        assertEquals(
            1f,
            CategoryPlaybackPolicy.speedFor(null, saved),
            0f,
        )
    }

    @Test fun unknownCategoryIsNeverLoudnessNormalised() {
        assertFalse(
            LoudnessPolicy.isEnabled(
                globalEnabled = true,
                category =
                    CategoryPlaybackPolicy.categoryOrNull("RADIO"),
                categoryEnabled = { true },
            ),
        )
        assertTrue(
            LoudnessPolicy.isEnabled(
                globalEnabled = true,
                category =
                    CategoryPlaybackPolicy.categoryOrNull("SONGS"),
                categoryEnabled = { true },
            ),
        )
    }
}
