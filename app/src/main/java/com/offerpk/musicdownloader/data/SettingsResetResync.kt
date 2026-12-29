package com.offerpk.musicdownloader.data

/**
 * Settings reset/undo worker resync (v4.39).
 *
 * A group reset or its undo rewrites preference keys, but
 * two pieces of live work read those keys only when they
 * are (re)armed:
 *
 *  - the AI daily-songs periodic worker: resetting the AI
 *    group turns daily songs back ON by default, yet a
 *    worker cancelled while the switch was off stayed
 *    cancelled until the next app open; undoing back to
 *    OFF (or flipping the Wi-Fi-only constraint either
 *    way) likewise left stale WorkManager state behind.
 *  - podcast backlog prefetch: undoing a Podcast/UI
 *    reset can turn the opt-in back ON, but nothing ran
 *    the prefetch trigger the toggle itself runs.
 *
 * This pure plan says what must resync after a reset or
 * undo, from the RESULTING settings, in both directions.
 * It reads no snapshot and touches no allow-list: the
 * reset keys and snapshot privacy in [SettingsResetPolicy]
 * are exactly as before. The caller executes the plan
 * with the same calls the switches themselves make
 * (AiDailySongsWork.sync with updateExisting, which
 * cancels when resulting-off and re-arms with fresh
 * constraints when resulting-on; runBacklogPrefetch,
 * which re-reads the opt-in and every gate fresh).
 *
 * Resulting-off prefetch needs no action and gets none:
 * the opt-in is read fresh at every trigger, so no new
 * episode can queue, and already-queued episodes stay
 * exactly as the toggle-off path leaves them — nothing
 * is cancelled or deleted by a reset.
 */
data class SettingsResetResyncPlan(
    /** Re-sync the AI daily worker to resulting settings. */
    val syncAiWorker: Boolean,
    /** Run the backlog-prefetch trigger now. */
    val runPodcastPrefetch: Boolean,
)

object SettingsResetResyncPolicy {

    /**
     * Plan for [group] after reset OR undo has landed.
     * [podcastPrefetchEnabled] is the resulting opt-in
     * value (reset default off, or the undone value).
     * The AI worker syncs unconditionally for its group
     * because the sync itself reads the resulting
     * enabled/Wi-Fi values and cancels or re-arms.
     */
    fun plan(
        group: SettingsResetGroup,
        podcastPrefetchEnabled: Boolean,
    ): SettingsResetResyncPlan = when (group) {
        SettingsResetGroup.AI -> SettingsResetResyncPlan(
            syncAiWorker = true,
            runPodcastPrefetch = false,
        )
        SettingsResetGroup.PODCAST_UI ->
            SettingsResetResyncPlan(
                syncAiWorker = false,
                runPodcastPrefetch = podcastPrefetchEnabled,
            )
        SettingsResetGroup.DOWNLOADS_NETWORK,
        SettingsResetGroup.PLAYBACK ->
            SettingsResetResyncPlan(
                syncAiWorker = false,
                runPodcastPrefetch = false,
            )
    }
}
