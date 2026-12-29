package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.playback.HeadsetResumeEvent
import com.offerpk.musicdownloader.playback.HeadsetResumeOffer
import com.offerpk.musicdownloader.playback.HeadsetResumePolicy
import com.offerpk.musicdownloader.ui.LyricsTalkBackPolicy
import com.offerpk.musicdownloader.ui.MiniPlayerSwipe
import com.offerpk.musicdownloader.ui.MiniPlayerSwipePolicy
import com.offerpk.musicdownloader.ui.SleepDimPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v4.35 playback gaps: headset-disconnect tap-to-resume,
 * mini-player swipe next/previous, sleep dim opt-in and
 * lyrics TalkBack announcements. Pure decisions only —
 * no player, no window, no TalkBack.
 */
class AsalGapsV435PlaybackTest {

    private fun mainSource(path: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$path"),
            File("app/src/main/java/com/offerpk/musicdownloader/$path"),
            File("../app/src/main/java/com/offerpk/musicdownloader/$path"),
        )
        return candidates.first { it.exists() }.readText()
    }

    // ---- Headset disconnect resume offer ----

    private fun offer(
        mediaId: String = "42",
        expiresAtMs: Long = 11_000L,
    ) = HeadsetResumeOffer(mediaId, expiresAtMs)

    @Test
    fun noisyWhilePlayingCreatesTenSecondOffer() {
        val created = HeadsetResumePolicy.reduce(
            current = null,
            event = HeadsetResumeEvent.NOISY_DISCONNECT,
            wasPlaying = true,
            mediaId = "42",
            nowMs = 1_000L,
        )
        assertEquals(offer(), created)
        assertEquals(
            10_000L,
            HeadsetResumePolicy.OFFER_WINDOW_MS,
        )
    }

    @Test
    fun noisyWhilePausedCreatesNoOffer() {
        assertNull(
            HeadsetResumePolicy.reduce(
                current = null,
                event = HeadsetResumeEvent.NOISY_DISCONNECT,
                wasPlaying = false,
                mediaId = "42",
                nowMs = 1_000L,
            ),
        )
        // A second disconnect while paused also ends a
        // live offer instead of extending it.
        assertNull(
            HeadsetResumePolicy.reduce(
                current = offer(),
                event = HeadsetResumeEvent.NOISY_DISCONNECT,
                wasPlaying = false,
                mediaId = "42",
                nowMs = 2_000L,
            ),
        )
    }

    @Test
    fun noisyWithoutTrackCreatesNoOffer() {
        assertNull(
            HeadsetResumePolicy.reduce(
                current = null,
                event = HeadsetResumeEvent.NOISY_DISCONNECT,
                wasPlaying = true,
                mediaId = null,
                nowMs = 1_000L,
            ),
        )
        assertNull(
            HeadsetResumePolicy.reduce(
                current = null,
                event = HeadsetResumeEvent.NOISY_DISCONNECT,
                wasPlaying = true,
                mediaId = "  ",
                nowMs = 1_000L,
            ),
        )
    }

    @Test
    fun carBluetoothNeverCreatesOrFiresOffer() {
        // No offer exists: a car connect creates none,
        // even mid-playback (autoplay stays its own
        // separate opt-in in BluetoothReceiver).
        assertNull(
            HeadsetResumePolicy.reduce(
                current = null,
                event = HeadsetResumeEvent.CAR_BLUETOOTH_CONNECT,
                wasPlaying = true,
                mediaId = "42",
                nowMs = 1_000L,
            ),
        )
        // A live offer is left exactly as it was: the
        // car neither fires it nor extends its window.
        assertEquals(
            offer(),
            HeadsetResumePolicy.reduce(
                current = offer(),
                event = HeadsetResumeEvent.CAR_BLUETOOTH_CONNECT,
                wasPlaying = false,
                mediaId = "42",
                nowMs = 5_000L,
            ),
        )
    }

    @Test
    fun userPlayPauseTrackSleepAndFocusLossCancel() {
        val cancels = listOf(
            HeadsetResumeEvent.USER_PAUSE,
            HeadsetResumeEvent.USER_PLAY,
            HeadsetResumeEvent.TRACK_CHANGE,
            HeadsetResumeEvent.SLEEP_TIMER,
            HeadsetResumeEvent.FOCUS_LOSS,
        )
        for (event in cancels) {
            assertNull(
                "$event must cancel the offer",
                HeadsetResumePolicy.reduce(
                    current = offer(),
                    event = event,
                    wasPlaying = false,
                    mediaId = "42",
                    nowMs = 2_000L,
                ),
            )
        }
    }

    @Test
    fun offerExpiresAfterTenSeconds() {
        assertEquals(
            offer(),
            HeadsetResumePolicy.reduce(
                current = offer(),
                event = HeadsetResumeEvent.TICK,
                wasPlaying = false,
                mediaId = "42",
                nowMs = 10_999L,
            ),
        )
        assertNull(
            HeadsetResumePolicy.reduce(
                current = offer(),
                event = HeadsetResumeEvent.TICK,
                wasPlaying = false,
                mediaId = "42",
                nowMs = 11_000L,
            ),
        )
        assertTrue(
            HeadsetResumePolicy.isLive(offer(), 10_999L, "42"),
        )
        assertFalse(
            HeadsetResumePolicy.isLive(offer(), 11_000L, "42"),
        )
        assertFalse(
            HeadsetResumePolicy.isLive(offer(), 5_000L, "43"),
        )
        assertEquals(
            6_000L,
            HeadsetResumePolicy.remainingMs(offer(), 5_000L),
        )
        assertEquals(
            0L,
            HeadsetResumePolicy.remainingMs(offer(), 99_000L),
        )
    }

    @Test
    fun tapResumesOnlyLiveOfferForSamePausedTrack() {
        assertTrue(
            HeadsetResumePolicy.canResume(
                offer = offer(),
                buttonMediaId = "42",
                currentMediaId = "42",
                isPlaying = false,
                nowMs = 5_000L,
            ),
        )
        // Expired window: stale button does nothing.
        assertFalse(
            HeadsetResumePolicy.canResume(
                offer = offer(),
                buttonMediaId = "42",
                currentMediaId = "42",
                isPlaying = false,
                nowMs = 11_000L,
            ),
        )
        // Track changed under the button.
        assertFalse(
            HeadsetResumePolicy.canResume(
                offer = offer(),
                buttonMediaId = "42",
                currentMediaId = "43",
                isPlaying = false,
                nowMs = 5_000L,
            ),
        )
        // Button made for a different track.
        assertFalse(
            HeadsetResumePolicy.canResume(
                offer = offer(),
                buttonMediaId = "43",
                currentMediaId = "42",
                isPlaying = false,
                nowMs = 5_000L,
            ),
        )
        // Already playing again: nothing to resume.
        assertFalse(
            HeadsetResumePolicy.canResume(
                offer = offer(),
                buttonMediaId = "42",
                currentMediaId = "42",
                isPlaying = true,
                nowMs = 5_000L,
            ),
        )
        assertFalse(
            HeadsetResumePolicy.canResume(
                offer = null,
                buttonMediaId = "42",
                currentMediaId = "42",
                isPlaying = false,
                nowMs = 5_000L,
            ),
        )
    }

    @Test
    fun noisyPauseKeptAndCarReceiverUntouched() {
        val service = mainSource("playback/PlaybackService.kt")
        assertTrue(
            service.contains("ACTION_AUDIO_BECOMING_NOISY"),
        )
        assertTrue(service.contains("COMMAND_HEADSET_RESUME"))
        val car = mainSource("playback/BluetoothReceiver.kt")
        assertFalse(car.contains("HEADSET_RESUME"))
        assertFalse(car.contains("headsetResume"))
    }

    // ---- Mini-player swipe ----

    private fun swipe(
        dx: Float,
        dy: Float = 0f,
        isRtl: Boolean = false,
        hasNext: Boolean = true,
        hasPrevious: Boolean = true,
    ) = MiniPlayerSwipePolicy.decide(
        totalDxPx = dx,
        totalDyPx = dy,
        thresholdPx = 100f,
        isRtl = isRtl,
        hasNext = hasNext,
        hasPrevious = hasPrevious,
    )

    @Test
    fun ltrSwipeLeftIsNextRightIsPrevious() {
        assertEquals(MiniPlayerSwipe.NEXT, swipe(dx = -150f))
        assertEquals(MiniPlayerSwipe.PREVIOUS, swipe(dx = 150f))
    }

    @Test
    fun rtlSwipeMirrorsReadingDirection() {
        // Urdu/RTL: right is Next, left is Previous —
        // the pager direction — even though the bar's
        // layout stays MediaLtr.
        assertEquals(
            MiniPlayerSwipe.NEXT,
            swipe(dx = 150f, isRtl = true),
        )
        assertEquals(
            MiniPlayerSwipe.PREVIOUS,
            swipe(dx = -150f, isRtl = true),
        )
    }

    @Test
    fun shortSwipeAndTapMeanNothing() {
        assertEquals(MiniPlayerSwipe.NONE, swipe(dx = -99f))
        assertEquals(MiniPlayerSwipe.NONE, swipe(dx = 0f))
        assertEquals(MiniPlayerSwipe.NEXT, swipe(dx = -100f))
    }

    @Test
    fun diagonalOrVerticalDragIsDirectionLockedOut() {
        // Vertical travel past 1/1.5 of horizontal: a
        // scroll/diagonal, never a skip.
        assertEquals(
            MiniPlayerSwipe.NONE,
            swipe(dx = -150f, dy = 120f),
        )
        assertEquals(
            MiniPlayerSwipe.NONE,
            swipe(dx = -150f, dy = -150f),
        )
        // Mostly horizontal still counts.
        assertEquals(
            MiniPlayerSwipe.NEXT,
            swipe(dx = -150f, dy = 90f),
        )
    }

    @Test
    fun swipeWithoutThatCallbackMeansNothing() {
        assertEquals(
            MiniPlayerSwipe.NONE,
            swipe(dx = -150f, hasNext = false),
        )
        assertEquals(
            MiniPlayerSwipe.NONE,
            swipe(dx = 150f, hasPrevious = false),
        )
        // The other direction still works.
        assertEquals(
            MiniPlayerSwipe.PREVIOUS,
            swipe(dx = 150f, hasNext = false),
        )
    }

    // ---- Sleep dim ----

    @Test
    fun dimOnlyWhenOptedInSleepArmedAndIdle30s() {
        assertTrue(
            SleepDimPolicy.shouldDim(
                enabled = true,
                sleepActive = true,
                msSinceTouch = 30_000L,
            ),
        )
        assertFalse(
            SleepDimPolicy.shouldDim(
                enabled = true,
                sleepActive = true,
                msSinceTouch = 29_999L,
            ),
        )
        // Default off: never dims unasked.
        assertFalse(
            SleepDimPolicy.shouldDim(
                enabled = false,
                sleepActive = true,
                msSinceTouch = 600_000L,
            ),
        )
        // No sleep timer: never dims.
        assertFalse(
            SleepDimPolicy.shouldDim(
                enabled = true,
                sleepActive = false,
                msSinceTouch = 600_000L,
            ),
        )
    }

    @Test
    fun dimBrightnessAndExactRestore() {
        assertEquals(
            SleepDimPolicy.DIM_BRIGHTNESS,
            SleepDimPolicy.brightnessToApply(
                dimmed = true,
                originalBrightness = 0.8f,
            ),
        )
        // Restore writes back exactly what was there,
        // including -1 (follow the system).
        assertEquals(
            0.8f,
            SleepDimPolicy.brightnessToApply(
                dimmed = false,
                originalBrightness = 0.8f,
            ),
        )
        assertEquals(
            -1f,
            SleepDimPolicy.brightnessToApply(
                dimmed = false,
                originalBrightness = -1f,
            ),
        )
        assertEquals(
            0f,
            SleepDimPolicy.brightnessToApply(
                dimmed = false,
                originalBrightness = 0f,
            ),
        )
        // An impossible original restores to system
        // default, never a guessed level.
        assertEquals(
            -1f,
            SleepDimPolicy.brightnessToApply(
                dimmed = false,
                originalBrightness = 7f,
            ),
        )
    }

    @Test
    fun sleepDimNeverKeepsScreenOn() {
        val screen = mainSource("ui/NowPlayingScreen.kt")
        assertFalse(screen.contains("FLAG_KEEP_SCREEN_ON"))
        assertFalse(screen.contains("keepScreenOn"))
        assertTrue(screen.contains("screenBrightness"))
    }

    // ---- Lyrics TalkBack announcements ----

    @Test
    fun announceActiveLineWhenOptedInAndPlaying() {
        assertEquals(
            "Dil diya hai",
            LyricsTalkBackPolicy.announcement(
                enabled = true,
                isPlaying = true,
                activeIndex = 3,
                lastAnnouncedIndex =
                    LyricsTalkBackPolicy.NOTHING_ANNOUNCED,
                lineText = "Dil diya hai",
            ),
        )
        assertEquals(
            "Jaan bhi denge",
            LyricsTalkBackPolicy.announcement(
                enabled = true,
                isPlaying = true,
                activeIndex = 4,
                lastAnnouncedIndex = 3,
                lineText = "  Jaan bhi denge  ",
            ),
        )
    }

    @Test
    fun noAnnouncementWhenOffPausedOrSameLine() {
        // Default off.
        assertNull(
            LyricsTalkBackPolicy.announcement(
                enabled = false,
                isPlaying = true,
                activeIndex = 3,
                lastAnnouncedIndex =
                    LyricsTalkBackPolicy.NOTHING_ANNOUNCED,
                lineText = "Dil diya hai",
            ),
        )
        // Paused seek stays silent.
        assertNull(
            LyricsTalkBackPolicy.announcement(
                enabled = true,
                isPlaying = false,
                activeIndex = 3,
                lastAnnouncedIndex =
                    LyricsTalkBackPolicy.NOTHING_ANNOUNCED,
                lineText = "Dil diya hai",
            ),
        )
        // Same line never announces twice in a row.
        assertNull(
            LyricsTalkBackPolicy.announcement(
                enabled = true,
                isPlaying = true,
                activeIndex = 3,
                lastAnnouncedIndex = 3,
                lineText = "Dil diya hai",
            ),
        )
    }

    @Test
    fun blankAndMissingLinesSayNothing() {
        assertNull(
            LyricsTalkBackPolicy.announcement(
                enabled = true,
                isPlaying = true,
                activeIndex = -1,
                lastAnnouncedIndex =
                    LyricsTalkBackPolicy.NOTHING_ANNOUNCED,
                lineText = "Dil diya hai",
            ),
        )
        assertNull(
            LyricsTalkBackPolicy.announcement(
                enabled = true,
                isPlaying = true,
                activeIndex = 3,
                lastAnnouncedIndex = 2,
                lineText = "   ",
            ),
        )
        assertNull(
            LyricsTalkBackPolicy.announcement(
                enabled = true,
                isPlaying = true,
                activeIndex = 3,
                lastAnnouncedIndex = 2,
                lineText = null,
            ),
        )
    }

    @Test
    fun lyricsAnnouncementIsPoliteAndNeverTrapsFocus() {
        val sheet = mainSource("ui/LyricsSheet.kt")
        assertTrue(sheet.contains("LiveRegionMode.Polite"))
        assertFalse(sheet.contains("LiveRegionMode.Assertive"))
        assertFalse(sheet.contains("FocusRequester"))
        assertFalse(sheet.contains("requestFocus"))
    }
}
