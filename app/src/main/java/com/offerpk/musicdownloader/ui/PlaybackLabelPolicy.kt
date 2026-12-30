package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.playback.PLAYBACK_RESUME_MIN_POSITION_MS

/**
 * Play / Resume / Pause name truth (v4.48 Core 9).
 *
 * Preview and the Podcast player once said "Play" over
 * a track paused part-way through — the tap continues
 * where it stopped, so the name must say Resume. The
 * reverse lie matters too: a track that has not really
 * started yet (position at or near zero) is "Play",
 * never "Resume". Now Playing, the Mini Player and
 * Car Mode read this same policy (v4.49 Enh5), and the
 * widget gets the same truth as one isResume boolean
 * from the service, so every surface names the tap
 * the same way.
 *
 * [isPlaying] is play INTENT (PlayIntentPolicy.showsPause):
 * buffering with play intent names Pause, because the tap
 * pauses; buffering is the state description, never the
 * action name (v4.48 Core 8, same as Now Playing v4.42).
 */
enum class PlayPauseLabelKind { PLAY, RESUME, PAUSE }

object PlaybackLabelPolicy {

    /**
     * Below this the track has not really started, so a
     * paused tap is Play. At or past it the tap continues
     * from a real place and is Resume. One second also
     * absorbs the first position tick after a start, so
     * the name never flickers Play -> Resume at 0:00.
     */
    const val RESUME_MIN_POSITION_MS: Long =
        PLAYBACK_RESUME_MIN_POSITION_MS

    fun playPauseLabel(
        isPlaying: Boolean,
        positionMs: Long,
    ): PlayPauseLabelKind = when {
        isPlaying -> PlayPauseLabelKind.PAUSE
        positionMs >= RESUME_MIN_POSITION_MS ->
            PlayPauseLabelKind.RESUME
        else -> PlayPauseLabelKind.PLAY
    }
}
