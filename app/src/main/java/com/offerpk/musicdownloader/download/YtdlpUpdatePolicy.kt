package com.offerpk.musicdownloader.download

/**
 * When the downloader (yt-dlp) may update itself (v3.06).
 *
 * The old code stamped "last checked" BEFORE the update ran
 * and swallowed every failure, so one failed attempt — no
 * internet at app start, a hiccup mid-update, the process
 * killed — silently blocked every retry for a full 24 hours,
 * and there was no button to force one. A stale yt-dlp is
 * exactly what makes downloads start failing when YouTube
 * changes its player, so the user was stuck with broken
 * downloads and no way out for a day.
 *
 * Now only a SUCCESS stamps the 24-hour clock. A failure
 * stamps a separate, short backoff so an offline phone does
 * not retry on every app open, but the next launch after
 * that hour tries again by itself. A manual tap is never
 * gated by either clock — only by an update already running.
 * Pure functions, no Android.
 */
object YtdlpUpdatePolicy {

    /** Automatic check at most once a day after a success. */
    const val AUTO_INTERVAL_MS: Long = 24L * 60L * 60L * 1000L

    /** After a failure, wait this long before auto-retrying. */
    const val FAILURE_BACKOFF_MS: Long = 60L * 60L * 1000L

    /**
     * Is an automatic update due? [lastSuccessMs] is when an
     * update last COMPLETED (0 = never), [lastFailureMs] when
     * one last failed (0 = never / cleared by a success).
     * Timestamps in the future (clock moved backwards) count
     * as due: a wrong clock must not lock updates out for
     * longer than the interval itself.
     */
    /**
     * Backoff after [failureCount] failures in a row
     * (v3.31): 1h, 2h, then capped at 4h. A phone that
     * keeps failing (no route to the update host) stops
     * spending data every hour, while one transient
     * failure still retries within the hour. Success
     * resets the count to zero.
     */
    fun failureBackoffMs(failureCount: Int): Long {
        val steps = (failureCount - 1).coerceIn(0, 2)
        return FAILURE_BACKOFF_MS shl steps
    }

    fun autoUpdateDue(
        nowMs: Long,
        lastSuccessMs: Long,
        lastFailureMs: Long,
    ): Boolean = autoUpdateDue(
        nowMs, lastSuccessMs, lastFailureMs, failureCount = 1,
    )

    fun autoUpdateDue(
        nowMs: Long,
        lastSuccessMs: Long,
        lastFailureMs: Long,
        failureCount: Int,
    ): Boolean {
        if (lastSuccessMs > 0L && nowMs >= lastSuccessMs &&
            nowMs - lastSuccessMs < AUTO_INTERVAL_MS
        ) {
            return false
        }
        if (lastFailureMs > 0L && nowMs >= lastFailureMs &&
            nowMs - lastFailureMs <
            failureBackoffMs(failureCount)
        ) {
            return false
        }
        return true
    }

    /**
     * May an update start right now? Manual taps ignore both
     * clocks; nothing may start while one is already running
     * (the library unpacks/replaces files underneath).
     */
    fun canStart(alreadyRunning: Boolean): Boolean =
        !alreadyRunning
}

/** What the Download screen shows about the downloader update. */
sealed interface YtdlpUpdateState {
    data object Idle : YtdlpUpdateState
    data object Updating : YtdlpUpdateState
    data object Updated : YtdlpUpdateState
    data object Failed : YtdlpUpdateState
}
