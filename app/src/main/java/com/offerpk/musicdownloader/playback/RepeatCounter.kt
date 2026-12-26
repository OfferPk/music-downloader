package com.offerpk.musicdownloader.playback

/**
 * Immutable snapshot of the service-side repeat counter, published to
 * controllers (the phone UI) through the media session extras. The UI
 * only observes this; it never counts plays itself, so counting stays
 * accurate with the screen locked, the app backgrounded, or playback
 * controlled from the car / Bluetooth.
 *
 * [target] 0 = off, -1 = infinite, N = play the track exactly N times
 * in total (the play already in progress when N is chosen is play 1).
 * [completed] is how many of those plays have finished. [trackId] is
 * null while a target chosen before anything was playing is pending
 * adoption by the next local track. [finished] stays true after the
 * Nth play ends, until the next queue / manual track change, so the
 * UI can show that the requested plays completed.
 */
data class RepeatCounterState(
    val target: Int = 0,
    val completed: Int = 0,
    val trackId: Long? = null,
    val finished: Boolean = false,
    val badge: String = "Repeat: Off",
) {
    /** Counting is in progress (not off, not already finished). */
    val isActive: Boolean get() = target != 0 && !finished

    /** Chosen before a local track was playing; awaiting adoption. */
    val isPending: Boolean get() = isActive && trackId == null
}

/** What the service should do to the player's repeat mode next. */
enum class RepeatModeAction {
    /** Leave the player's repeat mode as it is. */
    NONE,

    /** Repeat the current track (more counted plays are still owed). */
    REPEAT_ONE,

    /**
     * Restore the user's normal repeat mode. This is applied during
     * the final counted play, not after it, so the track ends exactly
     * N times and then advances (or stops) like normal playback —
     * there is never an extra (N+1)th play.
     */
    RESTORE_FALLBACK,
}

/**
 * Pure N-times / infinite repeat state machine, owned by
 * [PlaybackService] and driven by real player transitions instead of
 * UI position polling:
 *
 * - a REPEAT transition means one counted play finished and the next
 *   one started;
 * - an AUTO transition means the final counted play finished and the
 *   queue moved on by itself;
 * - a SEEK transition to another track (Next/Previous in the app, on
 *   the lock screen, or in the car) transfers the remaining target to
 *   that track, as the old UI counter did — it stays inside the
 *   queue already playing and never adds tracks, so it cannot
 *   introduce another category (Songs / Naat / Qawwali);
 * - a PLAYLIST_CHANGED transition (a new queue, a preview, a podcast)
 *   cancels the counter, unless the target was still pending, in
 *   which case the new local track adopts it.
 *
 * Repeat modes are plain ints matching Player.REPEAT_MODE_OFF (0),
 * REPEAT_MODE_ONE (1) and REPEAT_MODE_ALL (2), so this class stays
 * free of Android/Media3 types and is unit-testable on the JVM. A
 * fallback of REPEAT_MODE_ONE is coerced to REPEAT_MODE_ALL: restoring
 * repeat-one after N plays would silently repeat forever and break
 * the exact count. Any other unknown mode value (a corrupt saved
 * setting or a foreign controller's extras) is sanitized to
 * REPEAT_MODE_ALL too, never handed to the player as-is; OFF and
 * ALL are kept exactly.
 */
class RepeatCounter {
    var target: Int = 0
        private set
    var completed: Int = 0
        private set
    var trackId: Long? = null
        private set
    var finished: Boolean = false
        private set
    var fallbackRepeatMode: Int = MODE_ALL
        private set

    val isActive: Boolean get() = target != 0 && !finished

    /** The play now in progress is the last counted one. */
    val isFinalPlay: Boolean
        get() = target > 0 && completed >= target - 1

    fun snapshot(): RepeatCounterState = RepeatCounterState(
        target = target,
        completed = completed,
        trackId = trackId,
        finished = finished,
        badge = badge(),
    )

    fun badge(): String = when {
        finished -> "Completed plays ✓"
        target == -1 && completed > 0 -> "Repeat: ∞ · $completed played"
        target == -1 -> "Repeat: ∞"
        target > 0 -> "Repeat: $completed/$target"
        else -> "Repeat: Off"
    }

    /**
     * Choose a target for [trackId] (null = pending, nothing local is
     * playing yet), remembering the user's normal [fallbackRepeatMode]
     * to restore for the final play. Target 0 turns counting off.
     */
    fun setTarget(
        target: Int,
        trackId: Long?,
        fallbackRepeatMode: Int,
    ): RepeatModeAction {
        this.fallbackRepeatMode = coerceFallback(fallbackRepeatMode)
        if (target == 0 || target < -1) {
            reset()
            return RepeatModeAction.RESTORE_FALLBACK
        }
        this.target = target
        this.trackId = trackId
        completed = 0
        finished = false
        return if (trackId == null) {
            RepeatModeAction.NONE
        } else {
            actionForCurrentPlay()
        }
    }

    /**
     * The user changed their normal repeat mode while counting. Only
     * the fallback changes; repeat-one stays in force until the final
     * counted play, when the new fallback is applied at once.
     */
    fun updateFallback(fallbackRepeatMode: Int): RepeatModeAction {
        this.fallbackRepeatMode = coerceFallback(fallbackRepeatMode)
        return if (isActive && trackId != null && isFinalPlay) {
            RepeatModeAction.RESTORE_FALLBACK
        } else {
            RepeatModeAction.NONE
        }
    }

    /** One counted play finished and the track started again. */
    fun onRepeatTransition(trackId: Long?): RepeatModeAction {
        if (!isActive) return RepeatModeAction.NONE
        if (this.trackId == null) {
            // Pending target adopted late: this repeat is a finished
            // play of the track now repeating.
            this.trackId = trackId ?: return cancel()
        } else if (trackId != this.trackId) {
            // Some other track is repeating; the counter is stale.
            // Cancel without touching its repeat mode.
            reset()
            return RepeatModeAction.NONE
        }
        completed++
        return when {
            target > 0 && completed >= target -> {
                finished = true
                RepeatModeAction.RESTORE_FALLBACK
            }
            // Infinite, or more plays owed: keep repeating. When the
            // next play is the final one, actionForCurrentPlay()
            // restores the fallback during it.
            else -> actionForCurrentPlay()
        }
    }

    /** Playback advanced to [newTrackId] by itself (track ended). */
    fun onAutoTransition(newTrackId: Long?): RepeatModeAction {
        if (finished) {
            // The completed badge showed for one track; clear it.
            reset()
            return RepeatModeAction.NONE
        }
        if (!isActive) return RepeatModeAction.NONE
        if (trackId == null) {
            // Pending target: adopt the track playback moved to.
            return adopt(newTrackId)
        }
        if (target == -1) {
            // Infinite repeat should never advance by itself; the
            // repeat mode was overridden somewhere. Stop counting
            // and put the normal mode back.
            reset()
            return RepeatModeAction.RESTORE_FALLBACK
        }
        if (!isFinalPlay) {
            // The queue advanced before the final counted play:
            // repeat-one was overridden somewhere (an error skip,
            // another controller). The owed plays never happened,
            // so claiming them completed would be a false badge —
            // the count is stale, stop it and restore the normal
            // mode for the track now playing.
            reset()
            return RepeatModeAction.RESTORE_FALLBACK
        }
        // The final counted play ended (the fallback was restored
        // during it, so the queue advanced normally).
        completed = target
        finished = true
        return RepeatModeAction.RESTORE_FALLBACK
    }

    /** The user jumped to [newTrackId] (Next/Previous/queue tap). */
    fun onSeekTransition(newTrackId: Long?): RepeatModeAction {
        if (finished) {
            reset()
            return RepeatModeAction.NONE
        }
        if (!isActive) return RepeatModeAction.NONE
        if (newTrackId == null) return cancel()
        if (trackId == null) return adopt(newTrackId)
        if (newTrackId == trackId) {
            // Restarting the same track is not a completed play.
            return RepeatModeAction.NONE
        }
        // Transfer the target to the new track, starting its count
        // from zero. This stays inside the queue already playing and
        // adds no tracks, so category isolation is not weakened.
        trackId = newTrackId
        completed = 0
        return actionForCurrentPlay()
    }

    /**
     * The playlist itself changed: a new queue, a preview or a
     * podcast replaced what was playing, or the counted track was
     * removed. A pending target is adopted by the new local track;
     * an in-progress count is cancelled — except a same-track
     * rebuild in place (v3.71 queue-edit exit from Auto-DJ/Arc,
     * shuffle rebuild, Stop Auto-DJ), which keeps the exact
     * count on the track still playing.
     */
    fun onPlaylistChanged(newTrackId: Long?): RepeatModeAction {
        if (finished) {
            reset()
            return RepeatModeAction.NONE
        }
        if (!isActive) return RepeatModeAction.NONE
        if (trackId == null) return adopt(newTrackId)
        if (newTrackId != null && newTrackId == trackId) {
            return RepeatModeAction.NONE
        }
        reset()
        // A preview/podcast (non-numeric id) sets repeat-off itself;
        // restoring the fallback would make it repeat. A new local
        // queue gets the normal mode back so it cannot repeat-one
        // forever behind the UI's back.
        return if (newTrackId != null) {
            RepeatModeAction.RESTORE_FALLBACK
        } else {
            RepeatModeAction.NONE
        }
    }

    /** Playback reached the end of the queue and stopped. */
    fun onPlaybackEnded(): RepeatModeAction {
        if (!isActive) return RepeatModeAction.NONE
        if (target > 0 && trackId != null && isFinalPlay) {
            // Only the final counted play ending here completes
            // the count. Ending earlier (the counted track was
            // removed, an error stopped the queue) or while the
            // target was still pending means the owed plays never
            // happened — never badge them as completed.
            completed = target
            finished = true
            return RepeatModeAction.RESTORE_FALLBACK
        }
        if (target > 0 && trackId != null) {
            // Stale count on a stopped queue: clear it and put the
            // normal mode back for whatever plays next.
            reset()
            return RepeatModeAction.RESTORE_FALLBACK
        }
        // Pending target (nothing was ever adopted) or infinite
        // repeat ending: the item went away; stop without
        // touching the player's repeat mode.
        reset()
        return RepeatModeAction.NONE
    }

    /** Cancel counting without changing the player's repeat mode. */
    fun cancel(): RepeatModeAction {
        reset()
        return RepeatModeAction.NONE
    }

    fun reset() {
        target = 0
        completed = 0
        trackId = null
        finished = false
    }

    private fun adopt(newTrackId: Long?): RepeatModeAction {
        if (newTrackId == null) return cancel()
        trackId = newTrackId
        completed = 0
        return actionForCurrentPlay()
    }

    private fun actionForCurrentPlay(): RepeatModeAction =
        if (target == -1 || (target > 1 && !isFinalPlay)) {
            RepeatModeAction.REPEAT_ONE
        } else {
            // Target 1, or the final counted play is in progress.
            RepeatModeAction.RESTORE_FALLBACK
        }

    private fun coerceFallback(mode: Int): Int = when (mode) {
        MODE_OFF, MODE_ALL -> mode
        // MODE_ONE would repeat forever after the count; every
        // unknown value is corrupt/foreign. Both read as ALL,
        // the app's normal repeat mode.
        else -> MODE_ALL
    }

    companion object {
        // Values match Player.REPEAT_MODE_OFF / _ONE / _ALL.
        const val MODE_OFF = 0
        const val MODE_ONE = 1
        const val MODE_ALL = 2
    }
}
