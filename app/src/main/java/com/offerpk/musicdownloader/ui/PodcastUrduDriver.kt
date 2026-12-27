package com.offerpk.musicdownloader.ui

/**
 * Podcast Urdu driver decision (v3.71 core 8).
 *
 * One PodcastUrduController lives in MainActivity above the
 * tab switch; a small loop there asks this policy what to do
 * from the saved language choice, the podcast tab's playing
 * episode, the player's own podcast stream, and the
 * controller's bound episode. Pure decision only — the loop
 * performs start / tick / stop, so tab switches and
 * backgrounding never dispose the controller, and pause /
 * stop / language change restore the original volume through
 * the controller's existing stop/tick paths.
 */
enum class PodcastUrduDriverAction {
    /** Bind Urdu to a new episode, then tick. */
    START_AND_TICK,

    /** Urdu already bound to this episode: just tick. */
    TICK,

    /** Urdu must stop and restore the original volume. */
    STOP,

    /** Nothing bound, nothing to do. */
    IDLE,
}

object PodcastUrduDriverPolicy {

    /**
     * @param urduChosen saved Podcast language is Urdu.
     * @param playingVideoId episode the Podcast tab believes
     *   is playing, or null.
     * @param podcastStreamActive the player itself holds a
     *   podcast stream (false the moment a song/preview/radio
     *   takes over or the stream is stopped outside), so Urdu
     *   never speaks over a song while state catches up.
     * @param activeVideoId episode the controller is bound to.
     */
    fun decide(
        urduChosen: Boolean,
        playingVideoId: String?,
        podcastStreamActive: Boolean,
        playerPodcastVideoId: String? = playingVideoId,
        activeVideoId: String?,
    ): PodcastUrduDriverAction {
        val shouldRun = urduChosen &&
            playingVideoId != null &&
            podcastStreamActive &&
            // v4.02: tab state and player stream must be the
            // same episode, else Urdu binds to wrong audio.
            playerPodcastVideoId == playingVideoId
        return when {
            shouldRun && activeVideoId != playingVideoId ->
                PodcastUrduDriverAction.START_AND_TICK
            shouldRun -> PodcastUrduDriverAction.TICK
            activeVideoId != null -> PodcastUrduDriverAction.STOP
            else -> PodcastUrduDriverAction.IDLE
        }
    }
}
