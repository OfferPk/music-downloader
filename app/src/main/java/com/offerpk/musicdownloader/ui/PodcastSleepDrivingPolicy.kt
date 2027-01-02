package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.download.PodcastEpisode

/**
 * Podcast sleep + driving decisions (v4.62 slice C).
 *
 * Duplicate audit: the general Now Playing sleep timer
 * (15/30/45/60, end-of-track, fade) already shipped, and
 * the podcast card already had -30/-15/+15/+30 jumps.
 * The real gaps were that the Podcast tab itself had no
 * sleep controls, the end-of-episode watcher keyed on a
 * library song id so a podcast stream never faded, a
 * jump did not persist its landing point at once, and
 * there was no bare-button driving row for a podcast.
 * This policy holds only the pure decisions; playback,
 * fade and position saving stay with the existing
 * PlayerViewModel / service paths. Podcast episodes
 * only — Songs/Naat/Qawwali are never touched, nothing
 * is deleted, and no position or history leaves the
 * phone.
 */
internal object PodcastSleepDrivingPolicy {

    /** Sleep choices on the podcast card, minutes. */
    val SLEEP_MINUTES: List<Int> = listOf(15, 30, 45, 60)

    /** Driving jump back, milliseconds. */
    const val DRIVING_BACK_MS: Long = -15_000L

    /** Driving jump forward, milliseconds. */
    const val DRIVING_FORWARD_MS: Long = 30_000L

    /** Bare driving button height; thumb-sized. */
    const val DRIVING_BUTTON_HEIGHT_DP: Int = 88

    /** Gap between driving buttons. */
    const val DRIVING_GAP_DP: Int = 8

    /**
     * Widths of the four driving buttons (-15,
     * Play/Pause, +30, Agli) inside [availableDp]:
     * Play/Pause widest, every button at least 56dp
     * wide at 360dp screen width (card + screen
     * padding leaves about 296dp), gaps included in
     * the total so the row never overflows.
     */
    data class DrivingWidths(
        val backDp: Int,
        val playPauseDp: Int,
        val forwardDp: Int,
        val nextDp: Int,
    ) {
        val totalDp: Int
            get() = backDp + playPauseDp + forwardDp +
                nextDp + DRIVING_GAP_DP * 3
    }

    fun drivingWidths(availableDp: Int): DrivingWidths {
        val usable = (availableDp - DRIVING_GAP_DP * 3)
            .coerceAtLeast(0)
        // Weights 1 : 1.4 : 1 : 1.2, remainder to
        // Play/Pause so the total is exact.
        val unit = usable / 4.6f
        val back = unit.toInt()
        val forward = unit.toInt()
        val next = (unit * 1.2f).toInt()
        val playPause = usable - back - forward - next
        return DrivingWidths(back, playPause, forward, next)
    }

    /**
     * The Agli (next) episode: the first unplayed
     * episode after the current one in list order,
     * else the next episode after it whatever its
     * state, else the first unplayed episode that is
     * not the current one. Never the current episode,
     * never a library song; null when nothing else
     * exists, so the button disables with its reason.
     */
    fun nextEpisode(
        episodes: List<PodcastEpisode>,
        currentId: String?,
    ): PodcastEpisode? {
        if (episodes.isEmpty()) return null
        val currentIndex = episodes.indexOfFirst {
            it.id == currentId
        }
        if (currentIndex >= 0) {
            val after = episodes.drop(currentIndex + 1)
            after.firstOrNull { !it.played }?.let { return it }
            after.firstOrNull()?.let { return it }
        }
        return episodes.firstOrNull {
            it.id != currentId && !it.played
        }
    }

    /** Jump landing point, clamped inside the episode. */
    fun jumpTargetMs(
        positionMs: Long,
        deltaMs: Long,
        durationMs: Long,
    ): Long {
        val target = positionMs + deltaMs
        return if (durationMs > 0) {
            target.coerceIn(0L, durationMs)
        } else {
            target.coerceAtLeast(0L)
        }
    }

    enum class EndDecision {
        /** Keep watching; fade by remaining time. */
        CONTINUE,

        /** This episode ended: pause and clear. */
        PAUSE_AND_FINISH,

        /** Episode replaced/stopped: clear, no pause. */
        FINISH_WITHOUT_PAUSE,
    }

    /**
     * End-of-episode sleep for a podcast stream
     * (v4.62): the library watcher keyed on a song id
     * never matched a stream, so the fade never ran.
     * This decision keys on the armed episode id: a
     * different or stopped episode clears without
     * pausing the new thing (Agli stays sounding),
     * and playback ending on the armed episode after
     * it was seen playing pauses and clears.
     */
    fun endOfEpisodeDecision(
        armedEpisodeId: String?,
        currentEpisodeId: String?,
        playbackEnded: Boolean,
        seenPlaying: Boolean,
    ): EndDecision = when {
        armedEpisodeId == null ->
            EndDecision.FINISH_WITHOUT_PAUSE
        currentEpisodeId != armedEpisodeId ->
            EndDecision.FINISH_WITHOUT_PAUSE
        playbackEnded && seenPlaying ->
            EndDecision.PAUSE_AND_FINISH
        else -> EndDecision.CONTINUE
    }

    /** Remaining episode time for the fade, or null. */
    fun remainingMs(
        positionMs: Long,
        durationMs: Long,
    ): Long? = if (durationMs > 0) {
        (durationMs - positionMs).coerceAtLeast(0L)
    } else {
        null
    }
}
