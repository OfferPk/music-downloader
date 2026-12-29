package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory

/**
 * Gate-held jobs for the queue screen (v3.43).
 *
 * Each engine holds at most one Wi-Fi / budget / schedule job
 * outside [DownloadQueue], in its own state. The queue screen
 * used to read only the YouTube engine's state, so a held
 * Facebook or TikTok job was invisible there: the screen could
 * say "empty" while a saved job waited, and there was no
 * Download Now Anyway / Cancel Waiting for it on that screen.
 * This pure decision collects the held job from every engine,
 * keeping each job's own owner, gate, category and options
 * snapshot together so its card, label and actions can never
 * be routed to another engine or another job's choice.
 */
object WaitingJobs {

    enum class Gate { WIFI, BUDGET, SCHEDULE }

    data class Job(
        val owner: String,
        val gate: Gate,
        val url: String,
        val category: ContentCategory?,
        val options: String?,
        /** Scheduler truth for a schedule-held job (v4.24). */
        val scheduleReason: ScheduleWaitReason? = null,
        /** v4.41: the waiting job's own Wi-Fi flag. */
        val wifiOnly: Boolean = false,
    )

    /**
     * Held jobs in a stable source order (YouTube, Facebook,
     * TikTok). A state that is not gate-held, or a held state
     * with a blank link (nothing honest to show or start),
     * contributes no card.
     */
    fun fromStates(
        youtube: DownloadState,
        facebook: DownloadState,
        tiktok: DownloadState,
    ): List<Job> = listOfNotNull(
        jobOf("youtube", youtube),
        jobOf("facebook", facebook),
        jobOf("tiktok", tiktok),
    )

    private fun jobOf(owner: String, state: DownloadState): Job? =
        when (state) {
            is DownloadState.QueuedForWifi -> Job(
                owner, Gate.WIFI, state.url,
                state.category, state.options,
                wifiOnly = state.wifiOnly,
            )
            is DownloadState.QueuedForBudget -> Job(
                owner, Gate.BUDGET, state.url,
                state.category, state.options,
                wifiOnly = state.wifiOnly,
            )
            is DownloadState.QueuedForSchedule -> Job(
                owner, Gate.SCHEDULE, state.url,
                state.category, state.options,
                scheduleReason = state.reason,
                wifiOnly = state.wifiOnly,
            )
            else -> null
        }?.takeIf { it.url.isNotBlank() }
}
