package com.offerpk.musicdownloader.ui

/**
 * Sleep label truth (v4.50 Enh2), pure so it is
 * unit-tested: end-of-track mode names itself,
 * never a countdown. The watcher writes the
 * track's remaining time into the remaining flow
 * (the ambient fade reads it), so a label that
 * preferred "remaining" called end-of-track sleep
 * "Sleep in 3:24" — a duration timer that does not
 * exist. Duration and combined (duration, then
 * finish the track) keep their countdown wording
 * exactly; only the watcher mode changes label.
 */
object SleepLabelPolicy {

    enum class Kind {
        NONE,
        END_OF_TRACK,
        DURATION,
        COMBINED,
    }

    fun kind(
        endOfTrack: Boolean,
        remainingMs: Long?,
        finishTrack: Boolean,
        timerMinutes: Int? = null,
    ): Kind = when {
        // The watcher wins over any remaining value
        // it published for the fade.
        endOfTrack -> Kind.END_OF_TRACK
        remainingMs != null && finishTrack -> Kind.COMBINED
        remainingMs != null -> Kind.DURATION
        timerMinutes != null && finishTrack -> Kind.COMBINED
        timerMinutes != null -> Kind.DURATION
        else -> Kind.NONE
    }

    /** Show the pill/line at all. */
    fun visible(
        endOfTrack: Boolean,
        remainingMs: Long?,
        finishTrack: Boolean,
        timerMinutes: Int? = null,
    ): Boolean = kind(
        endOfTrack, remainingMs, finishTrack, timerMinutes,
    ) != Kind.NONE
}
