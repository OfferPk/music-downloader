package com.offerpk.musicdownloader.playback

/**
 * Pure end-of-track sleep decisions (v3.34).
 *
 * The old watcher only compared the current song id, so it
 * never fired when the same track wrapped under repeat-one or
 * an N-times repeat (the id never changes), and it looped
 * forever when the queue ended on the same id. It also fired
 * at once when armed with nothing playing, the moment the
 * first track started. This policy is fed real player signals
 * instead — the current song id, a count of REPEAT media-item
 * transitions, whether the player reached STATE_ENDED, and
 * whether it is playing — and decides:
 *
 * - the armed track wrapped (repeat count rose): pause;
 * - the queue ended on the armed track after it was seen
 *   playing: pause (an already-ended queue at arm time is
 *   ignored until playback is seen, so arming sleep on a
 *   finished queue and pressing play does not cancel it);
 * - a different track is current: the armed track is over,
 *   pause, as before;
 * - no track is current any more (a preview/podcast or Stop
 *   replaced it): finish WITHOUT pausing — the user started
 *   something else on purpose and sleep must not pause it;
 * - armed with nothing playing: adopt the first track that
 *   starts, with the repeat count at that moment as baseline,
 *   so a wrap that happened before adoption never counts.
 *
 * Nothing here touches the queue, the repeat counter or the
 * category: it only says when the ViewModel should pause.
 */
class SleepEndOfTrackPolicy(
    startSongId: Long?,
    startRepeatWrapCount: Long,
) {
    enum class Decision {
        /** Keep watching (and fading near the end). */
        CONTINUE,

        /** The armed track ended: pause and clear the timer. */
        PAUSE_AND_FINISH,

        /** The armed track was replaced: clear, do not pause. */
        FINISH_WITHOUT_PAUSE,
    }

    /** The track sleep is armed on; null while still pending. */
    var armedSongId: Long? = startSongId
        private set

    private var baselineWrapCount: Long = startRepeatWrapCount
    private var seenPlaying: Boolean = false
    private var finished: Boolean = false

    fun onSample(
        currentSongId: Long?,
        repeatWrapCount: Long,
        playbackEnded: Boolean,
        isPlaying: Boolean,
    ): Decision {
        if (finished) return Decision.FINISH_WITHOUT_PAUSE
        val armed = armedSongId
        if (armed == null) {
            // Pending: adopt the first local track that starts.
            if (currentSongId == null) return Decision.CONTINUE
            armedSongId = currentSongId
            baselineWrapCount = repeatWrapCount
            seenPlaying = isPlaying
            return Decision.CONTINUE
        }
        if (currentSongId == null) {
            finished = true
            return Decision.FINISH_WITHOUT_PAUSE
        }
        if (currentSongId != armed) {
            finished = true
            return Decision.PAUSE_AND_FINISH
        }
        if (isPlaying) seenPlaying = true
        if (repeatWrapCount > baselineWrapCount) {
            // Repeat-one / N-repeat / one-track repeat-all wrap:
            // the armed play ended and the same track restarted.
            finished = true
            return Decision.PAUSE_AND_FINISH
        }
        if (playbackEnded && seenPlaying) {
            // The queue ended on the armed track (its id stays
            // current in STATE_ENDED, which the old id-only
            // watcher could never see).
            finished = true
            return Decision.PAUSE_AND_FINISH
        }
        return Decision.CONTINUE
    }
}
