package com.offerpk.musicdownloader.playback

/**
 * Decides when a track start counts as one play (v2.58 stats).
 *
 * One count per playback instance: a new instance begins at every
 * media-item transition (next, previous, auto-advance, repeat
 * wrap, a fresh queue), and the play is counted only once that
 * instance is actually playing — a queue loaded paused, or a bad
 * file skipped on error before it ever sounds, counts nothing.
 * Pausing and resuming the same instance never recounts.
 *
 * Pure state machine so the rule is unit-tested without a player;
 * PlaybackService feeds it transitions and playing changes.
 */
class PlayCountTracker {

    private var currentSongId: Long? = null
    private var countedCurrent: Boolean = false

    /** A new playback instance of [songId] (null = preview/podcast/none). */
    fun onTransition(songId: Long?) {
        currentSongId = songId
        countedCurrent = false
    }

    /**
     * The current instance is really playing. Returns the song id
     * to record exactly once per instance, otherwise null. A
     * [songId] that differs from the last transition is treated
     * as a fresh instance (a missed transition must not lose or
     * double a count).
     */
    fun onPlaying(songId: Long?): Long? {
        if (songId == null) return null
        if (songId != currentSongId) {
            currentSongId = songId
            countedCurrent = false
        }
        if (countedCurrent) return null
        countedCurrent = true
        return songId
    }
}
