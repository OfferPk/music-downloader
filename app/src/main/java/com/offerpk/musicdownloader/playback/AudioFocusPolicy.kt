package com.offerpk.musicdownloader.playback

import kotlin.math.abs

/**
 * What happens to the music when another app needs the sound
 * for a moment (a navigation prompt, a voice note, a short
 * alert) — Gemini P6, v3.33.
 *
 * [DUCK] is the default and the behaviour the app always had
 * through ExoPlayer: the music goes quiet (20% volume) and
 * comes back by itself. [PAUSE] stops the music for that
 * moment and resumes it when the other sound ends — for
 * listeners who would rather miss nothing of a Naat/Qawwali
 * than hear it under a prompt. A phone call always pauses,
 * in both modes; that is Android's transient-loss rule and
 * is never a user choice.
 */
enum class FocusDuckMode {
    DUCK,
    PAUSE,
    ;

    companion object {
        /** Unknown / missing saved value reads as [DUCK]. */
        fun fromName(name: String?): FocusDuckMode =
            entries.firstOrNull { it.name == name } ?: DUCK
    }
}

/**
 * Pure audio-focus decisions so every branch is unit tested
 * without a phone. The service owns the real AudioManager
 * request and the player; this object only decides.
 *
 * Volume is shared with the crossfade and the sleep fade, so
 * a duck restore only puts the old volume back when the
 * player is still at the ducked level — if a fade has since
 * taken the volume somewhere else, the fade keeps it.
 */
object AudioFocusPolicy {

    /** Ducked volume is this fraction of the listening volume. */
    const val DUCK_FACTOR = 0.2f

    /** The focus changes Android reports, named plainly. */
    enum class Change {
        GAIN,
        LOSS,
        LOSS_TRANSIENT,
        LOSS_TRANSIENT_CAN_DUCK,
    }

    /**
     * What the focus machinery must remember between changes:
     * the level it ducked to and the level to restore, and
     * whether a focus pause should undo itself on gain.
     */
    data class State(
        val duckedVolume: Float? = null,
        val volumeBeforeDuck: Float? = null,
        val resumeOnGain: Boolean = false,
    )

    /** One decision: new state plus what the service must do. */
    data class Decision(
        val state: State,
        val setVolume: Float? = null,
        val pause: Boolean = false,
        val resume: Boolean = false,
        val abandonFocus: Boolean = false,
    )

    fun duckedVolumeFor(currentVolume: Float): Float =
        (currentVolume.coerceIn(0f, 1f) * DUCK_FACTOR)
            .coerceIn(0f, 1f)

    /**
     * The volume to restore after a duck, or null when the
     * player is no longer at the ducked level (a crossfade or
     * sleep fade owns the volume now — never fight it).
     */
    fun restoreVolumeFor(state: State, currentVolume: Float): Float? {
        val ducked = state.duckedVolume ?: return null
        val before = state.volumeBeforeDuck ?: return null
        return if (abs(currentVolume - ducked) < 0.01f) before else null
    }

    fun onChange(
        state: State,
        change: Change,
        mode: FocusDuckMode,
        isPlaying: Boolean,
        currentVolume: Float,
    ): Decision = when (change) {
        Change.LOSS_TRANSIENT_CAN_DUCK -> when {
            // With willPauseWhenDucked the system normally
            // sends LOSS_TRANSIENT instead; if a duck change
            // still arrives in pause mode, pause — the user's
            // choice wins over the system's guess.
            mode == FocusDuckMode.PAUSE ->
                transientPause(state, isPlaying)
            !isPlaying || state.duckedVolume != null ->
                Decision(state)
            else -> {
                val ducked = duckedVolumeFor(currentVolume)
                Decision(
                    state = state.copy(
                        duckedVolume = ducked,
                        volumeBeforeDuck =
                            currentVolume.coerceIn(0f, 1f),
                    ),
                    setVolume = ducked,
                )
            }
        }
        Change.LOSS_TRANSIENT -> transientPause(state, isPlaying)
        Change.LOSS -> Decision(
            // Another app took the sound for good: pause, never
            // auto-resume, restore any duck, give focus back.
            state = State(),
            setVolume = restoreVolumeFor(state, currentVolume),
            pause = isPlaying,
            abandonFocus = true,
        )
        Change.GAIN -> Decision(
            state = State(),
            setVolume = restoreVolumeFor(state, currentVolume),
            resume = state.resumeOnGain,
        )
    }

    private fun transientPause(
        state: State,
        isPlaying: Boolean,
    ): Decision =
        if (isPlaying) {
            // Keep any duck state: gain restores the volume
            // first, then the resume plays at full level.
            Decision(
                state = state.copy(resumeOnGain = true),
                pause = true,
            )
        } else {
            Decision(state)
        }

    /**
     * The user paused (or sleep timer / noisy output did):
     * a pending focus resume is cancelled, any duck is
     * restored, and focus is handed back so other apps are
     * not ducked by a silent player.
     */
    fun onUserPause(state: State, currentVolume: Float): Decision =
        Decision(
            state = State(),
            setVolume = restoreVolumeFor(state, currentVolume),
            abandonFocus = true,
        )

    /**
     * Focus request answered. Granted: play on. Delayed (a
     * call is running): pause now, resume on the gain that
     * arrives when the call ends. Failed: pause, no resume —
     * the user can press play again.
     */
    fun onRequestResult(
        state: State,
        granted: Boolean,
        delayed: Boolean,
        isPlaying: Boolean,
    ): Decision = when {
        granted -> Decision(state)
        delayed -> Decision(
            state = state.copy(resumeOnGain = true),
            pause = isPlaying,
        )
        else -> Decision(
            state = state.copy(resumeOnGain = false),
            pause = isPlaying,
        )
    }
}
