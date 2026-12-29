package com.offerpk.musicdownloader.download

/**
 * Whether the app UI is in the foreground right now
 * (v4.37). Set from MainActivity's existing lifecycle
 * observer (ON_RESUME / ON_PAUSE); read by
 * [DownloadService] when the song queue drains, so a
 * completion summary is posted only when the user is
 * not already looking at the app. Defaults to false:
 * a service started from a share sheet or scheduler
 * wake has no resumed activity claiming otherwise.
 */
object AppForeground {
    @Volatile
    var isForeground: Boolean = false
}

/**
 * Download completion/failure summary truth (v4.37):
 * when the song queue drains to idle, one coalesced
 * notification may say how the session ended — but
 * only when it says something true and useful.
 */
object DownloadSummaryPolicy {

    /**
     * Terminal counts for one queue session (since
     * the queue last went idle / the service last
     * drained it). A playlist task counts once, as
     * the queue task it is; its per-song failures are
     * failed-history rows, not extra session counts.
     */
    data class SessionCounts(
        val done: Int = 0,
        val failed: Int = 0,
        val cancelled: Int = 0,
    ) {
        val total: Int
            get() = done + failed + cancelled
    }

    /**
     * Post the summary only when:
     * - the app is not in the foreground (the user
     *   can already see the queue screen truth), and
     * - at least one job actually finished or failed.
     *
     * A drain where the user cancelled everything —
     * cancel-all, or cancel-current on the only job —
     * posts nothing: they just acted, a "0 done"
     * notification would only nag. Jobs that finished
     * or failed BEFORE a later cancel still count, so
     * that summary posts with truthful counts
     * (cancelled named alongside when non-zero).
     */
    fun shouldPost(
        counts: SessionCounts,
        appForeground: Boolean,
    ): Boolean =
        !appForeground && (counts.done > 0 || counts.failed > 0)
}
