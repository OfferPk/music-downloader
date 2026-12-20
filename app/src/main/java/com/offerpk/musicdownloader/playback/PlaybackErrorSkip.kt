package com.offerpk.musicdownloader.playback

/**
 * What to do when the current queued file cannot be played
 * (corrupt, truncated, unreadable), pure so it is unit tested
 * (v3.01). Audit findings this fixes, all in the old handler
 * which unconditionally seeked to next, prepared and called
 * play() up to a fixed cap of 3:
 *
 * 1. Auto-start: a restored queue loads PAUSED on purpose, but
 *    if its first file was corrupt the error handler called
 *    play() after skipping — music started by itself even
 *    though nobody pressed play. A skip now keeps the state
 *    the queue was in: playing stays playing, paused stays
 *    paused on the next track.
 * 2. Last track: seek-to-next on the final item (repeat off)
 *    goes nowhere, so prepare()+play() retried the same
 *    corrupt file until the cap, then left the player in an
 *    error state with playWhenReady still on. The final
 *    corrupt track now stops paused instead of retrying.
 * 3. Fixed cap of 3: four corrupt files in a row stopped the
 *    music even when the fifth was fine, while a small
 *    all-corrupt queue with repeat-all wrapped and retried
 *    files that had already failed. The cap is now the queue
 *    size: every item is tried at most once per error streak,
 *    a good track after any number of corrupt ones is
 *    reached, and an all-corrupt queue always terminates.
 * 4. The error counter was only reset by a track becoming
 *    ready, so a bad queue could leave it spent and the next
 *    queue's first corrupt file got no skip at all. A new
 *    queue (playlist-changed transition) resets it in the
 *    service.
 */
object PlaybackErrorSkip {

    enum class Action {
        /** Skip to the next item and keep playing. */
        SKIP_KEEP_PLAYING,

        /** Skip to the next item but stay paused (no auto-start). */
        SKIP_STAY_PAUSED,

        /** Nothing safe to skip to: stop paused, never retry. */
        STOP,
    }

    /**
     * [consecutiveErrors] includes the error being handled
     * (the service increments before asking).
     */
    fun decide(
        consecutiveErrors: Int,
        mediaItemCount: Int,
        currentIndex: Int,
        repeatAll: Boolean,
        playWhenReady: Boolean,
    ): Action {
        if (mediaItemCount <= 1) return Action.STOP
        // Every item tried once in this streak: terminate
        // instead of wrapping onto a file that already failed.
        if (consecutiveErrors >= mediaItemCount) return Action.STOP
        val atLast = currentIndex >= mediaItemCount - 1
        if (atLast && !repeatAll) return Action.STOP
        return if (playWhenReady) {
            Action.SKIP_KEEP_PLAYING
        } else {
            Action.SKIP_STAY_PAUSED
        }
    }
}
