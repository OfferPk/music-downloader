package com.offerpk.musicdownloader.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Audio focus ducking (v3.33, Gemini P6): duck is the
 * default and the old behaviour; pause is the user's
 * choice; a call (transient loss) always pauses and
 * resumes; permanent loss never auto-resumes; a duck
 * restore never fights a crossfade/sleep fade.
 */
class AudioFocusPolicyTest {

    private val fresh = AudioFocusPolicy.State()

    @Test
    fun unknownModeReadsAsDuck() {
        assertEquals(FocusDuckMode.DUCK, FocusDuckMode.fromName(null))
        assertEquals(FocusDuckMode.DUCK, FocusDuckMode.fromName(""))
        assertEquals(
            FocusDuckMode.DUCK,
            FocusDuckMode.fromName("nonsense"),
        )
        assertEquals(
            FocusDuckMode.PAUSE,
            FocusDuckMode.fromName("PAUSE"),
        )
    }

    @Test
    fun duckLowersToTwentyPercentAndGainRestores() {
        val ducked = AudioFocusPolicy.onChange(
            fresh,
            AudioFocusPolicy.Change.LOSS_TRANSIENT_CAN_DUCK,
            FocusDuckMode.DUCK,
            isPlaying = true,
            currentVolume = 1f,
        )
        assertEquals(0.2f, ducked.setVolume!!, 0.001f)
        assertFalse(ducked.pause)
        val gained = AudioFocusPolicy.onChange(
            ducked.state,
            AudioFocusPolicy.Change.GAIN,
            FocusDuckMode.DUCK,
            isPlaying = true,
            currentVolume = 0.2f,
        )
        assertEquals(1f, gained.setVolume!!, 0.001f)
        assertFalse(gained.resume)
        assertEquals(AudioFocusPolicy.State(), gained.state)
    }

    @Test
    fun duckScalesFromCurrentVolumeNotFull() {
        // Sleep fade already at 0.5: duck to 0.1, restore 0.5.
        val ducked = AudioFocusPolicy.onChange(
            fresh,
            AudioFocusPolicy.Change.LOSS_TRANSIENT_CAN_DUCK,
            FocusDuckMode.DUCK,
            isPlaying = true,
            currentVolume = 0.5f,
        )
        assertEquals(0.1f, ducked.setVolume!!, 0.001f)
        assertEquals(0.5f, ducked.state.volumeBeforeDuck!!, 0.001f)
    }

    @Test
    fun secondDuckChangeDoesNotDuckAgain() {
        val first = AudioFocusPolicy.onChange(
            fresh,
            AudioFocusPolicy.Change.LOSS_TRANSIENT_CAN_DUCK,
            FocusDuckMode.DUCK,
            isPlaying = true,
            currentVolume = 1f,
        )
        val second = AudioFocusPolicy.onChange(
            first.state,
            AudioFocusPolicy.Change.LOSS_TRANSIENT_CAN_DUCK,
            FocusDuckMode.DUCK,
            isPlaying = true,
            currentVolume = 0.2f,
        )
        assertNull(second.setVolume)
        assertEquals(first.state, second.state)
    }

    @Test
    fun duckWhilePausedChangesNothing() {
        val d = AudioFocusPolicy.onChange(
            fresh,
            AudioFocusPolicy.Change.LOSS_TRANSIENT_CAN_DUCK,
            FocusDuckMode.DUCK,
            isPlaying = false,
            currentVolume = 1f,
        )
        assertNull(d.setVolume)
        assertFalse(d.pause)
        assertEquals(fresh, d.state)
    }

    @Test
    fun pauseModePausesOnDuckChangeAndResumesOnGain() {
        val paused = AudioFocusPolicy.onChange(
            fresh,
            AudioFocusPolicy.Change.LOSS_TRANSIENT_CAN_DUCK,
            FocusDuckMode.PAUSE,
            isPlaying = true,
            currentVolume = 1f,
        )
        assertTrue(paused.pause)
        assertNull(paused.setVolume)
        assertTrue(paused.state.resumeOnGain)
        val gained = AudioFocusPolicy.onChange(
            paused.state,
            AudioFocusPolicy.Change.GAIN,
            FocusDuckMode.PAUSE,
            isPlaying = false,
            currentVolume = 1f,
        )
        assertTrue(gained.resume)
    }

    @Test
    fun callPausesInBothModesAndResumesAfter() {
        for (mode in FocusDuckMode.entries) {
            val paused = AudioFocusPolicy.onChange(
                fresh,
                AudioFocusPolicy.Change.LOSS_TRANSIENT,
                mode,
                isPlaying = true,
                currentVolume = 1f,
            )
            assertTrue("$mode", paused.pause)
            val gained = AudioFocusPolicy.onChange(
                paused.state,
                AudioFocusPolicy.Change.GAIN,
                mode,
                isPlaying = false,
                currentVolume = 1f,
            )
            assertTrue("$mode", gained.resume)
        }
    }

    @Test
    fun transientLossWhilePausedArmsNoResume() {
        val d = AudioFocusPolicy.onChange(
            fresh,
            AudioFocusPolicy.Change.LOSS_TRANSIENT,
            FocusDuckMode.DUCK,
            isPlaying = false,
            currentVolume = 1f,
        )
        assertFalse(d.pause)
        assertFalse(d.state.resumeOnGain)
    }

    @Test
    fun permanentLossPausesAbandonsAndNeverResumes() {
        val ducked = AudioFocusPolicy.onChange(
            fresh,
            AudioFocusPolicy.Change.LOSS_TRANSIENT_CAN_DUCK,
            FocusDuckMode.DUCK,
            isPlaying = true,
            currentVolume = 0.8f,
        )
        val lost = AudioFocusPolicy.onChange(
            ducked.state,
            AudioFocusPolicy.Change.LOSS,
            FocusDuckMode.DUCK,
            isPlaying = true,
            currentVolume = 0.16f,
        )
        assertTrue(lost.pause)
        assertTrue(lost.abandonFocus)
        assertEquals(0.8f, lost.setVolume!!, 0.001f)
        assertFalse(lost.state.resumeOnGain)
    }

    @Test
    fun gainDoesNotFightAFadeThatTookTheVolume() {
        val ducked = AudioFocusPolicy.onChange(
            fresh,
            AudioFocusPolicy.Change.LOSS_TRANSIENT_CAN_DUCK,
            FocusDuckMode.DUCK,
            isPlaying = true,
            currentVolume = 1f,
        )
        // Crossfade/sleep fade moved volume to 0.6 meanwhile.
        val gained = AudioFocusPolicy.onChange(
            ducked.state,
            AudioFocusPolicy.Change.GAIN,
            FocusDuckMode.DUCK,
            isPlaying = true,
            currentVolume = 0.6f,
        )
        assertNull(gained.setVolume)
    }

    @Test
    fun userPauseCancelsResumeRestoresDuckAndAbandons() {
        val paused = AudioFocusPolicy.onChange(
            fresh,
            AudioFocusPolicy.Change.LOSS_TRANSIENT,
            FocusDuckMode.PAUSE,
            isPlaying = true,
            currentVolume = 1f,
        )
        val user = AudioFocusPolicy.onUserPause(paused.state, 1f)
        assertTrue(user.abandonFocus)
        assertFalse(user.state.resumeOnGain)
        assertFalse(user.resume)
    }

    @Test
    fun delayedFocusPausesAndResumesOnGain() {
        // Play pressed during a call: delayed grant.
        val d = AudioFocusPolicy.onRequestResult(
            fresh,
            granted = false,
            delayed = true,
            isPlaying = true,
        )
        assertTrue(d.pause)
        assertTrue(d.state.resumeOnGain)
    }

    @Test
    fun failedFocusPausesWithoutResume() {
        val d = AudioFocusPolicy.onRequestResult(
            fresh.copy(resumeOnGain = true),
            granted = false,
            delayed = false,
            isPlaying = true,
        )
        assertTrue(d.pause)
        assertFalse(d.state.resumeOnGain)
    }

    @Test
    fun grantedFocusChangesNothing() {
        val d = AudioFocusPolicy.onRequestResult(
            fresh,
            granted = true,
            delayed = false,
            isPlaying = true,
        )
        assertFalse(d.pause)
        assertNull(d.setVolume)
        assertEquals(fresh, d.state)
    }
}
