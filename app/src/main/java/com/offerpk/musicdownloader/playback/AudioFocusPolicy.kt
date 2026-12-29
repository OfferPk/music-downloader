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

    /**
     * Crossfade duck factor (v3.74): while a duck is in
     * force BOTH crossfade players scale by this factor on
     * every fade tick, so the tick can never overwrite the
     * duck back to full volume and the incoming track is
     * ducked exactly like the outgoing one. 1 = no duck.
     */
    fun duckFactor(state: State): Float =
        if (state.duckedVolume != null) DUCK_FACTOR else 1f

    /**
     * The listening (unducked) volume a crossfade starting
     * now must capture as its base (v3.74). If a duck began
     * before the fade, the player is sitting at the ducked
     * level; capturing that as the base and then applying
     * [duckFactor] on the tick would duck twice, and a
     * focus gain mid-fade could never restore past it.
     * The remembered pre-duck level is the true base; the
     * tick's duck factor reproduces the ducked level.
     */
    fun crossfadeBaseVolume(
        state: State,
        playerVolume: Float,
    ): Float {
        val base = if (state.duckedVolume != null) {
            state.volumeBeforeDuck ?: playerVolume
        } else {
            playerVolume
        }
        return if (base.isNaN()) 0f else base.coerceIn(0f, 1f)
    }

    /**
     * The single-player volume a crossfade hands back on
     * completion or cancel (v3.74): the base, still ducked
     * while a duck is in force. That is exactly
     * [State.duckedVolume] for a duck taken against this
     * base, so the later focus gain restores the base
     * through [restoreVolumeFor] instead of finding the
     * player somewhere else and leaving it ducked (or
     * blasting full volume under the prompt).
     */
    fun volumeAfterCrossfade(
        state: State,
        baseVolume: Float,
    ): Float {
        val base = if (baseVolume.isNaN()) {
            0f
        } else {
            baseVolume.coerceIn(0f, 1f)
        }
        return (base * duckFactor(state)).coerceIn(0f, 1f)
    }

    /**
     * The conceptual single-player level focus decisions
     * must reason about while a crossfade owns the real
     * player volumes (v3.74): the ducked level while
     * ducked, else the fade base. The outgoing player's
     * momentary fade gain is neither — ducking from it
     * would remember a mid-fade level as the listening
     * volume, and a gain could never match it to restore.
     */
    fun crossfadeEffectiveVolume(
        state: State,
        baseVolume: Float,
    ): Float = state.duckedVolume
        ?: volumeAfterCrossfade(state, baseVolume)

    /**
     * The listening (unducked) volume a sleep fade starting
     * now must capture as its base (v4.41): exactly the
     * crossfade rule. If a duck began before the fade, the
     * player sits at the ducked level; capturing that and
     * then composing base x sleep x duck would duck twice,
     * and cancel/extend could never restore past it. The
     * remembered pre-duck level is the true base.
     */
    fun sleepBaseVolume(
        state: State,
        playerVolume: Float,
    ): Float = crossfadeBaseVolume(state, playerVolume)

    /**
     * The one composed sleep-fade volume (v4.41):
     * base x sleep factor x duck factor. Every sleep tick
     * and every duck/gain during the fade writes this, so
     * neither engine can overwrite the other back to full
     * volume under a prompt or strand the music ducked
     * after the prompt ends. NaN inputs read as silence /
     * no fade rather than poisoning the player volume.
     */
    fun sleepFadeVolume(
        baseVolume: Float,
        sleepFactor: Float,
        state: State,
    ): Float {
        val base = if (baseVolume.isNaN()) {
            0f
        } else {
            baseVolume.coerceIn(0f, 1f)
        }
        val sleep = if (sleepFactor.isNaN()) {
            1f
        } else {
            sleepFactor.coerceIn(0f, 1f)
        }
        return (base * sleep * duckFactor(state))
            .coerceIn(0f, 1f)
    }

    /**
     * The conceptual level focus decisions reason about
     * while the sleep fade owns the real player volume
     * (v4.41): the ducked level while ducked, else the
     * unducked base — never the momentary faded level,
     * which a duck would otherwise remember as the
     * listening volume and a gain could never match.
     */
    fun sleepEffectiveVolume(
        state: State,
        baseVolume: Float,
    ): Float = state.duckedVolume
        ?: sleepFadeVolume(baseVolume, 1f, state)

    /**
     * Volume handed back when the sleep fade ends,
     * extends out of its window, or is cancelled
     * (v4.41): the unducked base, still ducked while a
     * duck is in force, so the later focus gain restores
     * the base through [restoreVolumeFor].
     */
    fun volumeAfterSleepFade(
        state: State,
        baseVolume: Float,
    ): Float = sleepFadeVolume(baseVolume, 1f, state)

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
