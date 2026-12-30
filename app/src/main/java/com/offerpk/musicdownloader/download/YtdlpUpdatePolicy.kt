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
        wifiOnlyEnabled: Boolean = false,
        metered: Boolean = false,
    ): Boolean {
        // v4.04: the daily automatic extractor update obeys
        // Wi-Fi Only like every download. Returning false
        // here consumes neither clock.
        if (wifiOnlyEnabled && metered) return false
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

    /** Why an automatic/in-download update must wait. */
    enum class ExtractorUpdateGate {
        ALLOW, SCHEDULE, WIFI, BUDGET, SPEED,
    }

    /**
     * Gate truth for an extractor update nobody tapped
     * for directly (v4.48 Core 4): the daily auto check
     * and the update a download triggers by itself obey
     * the same schedule (v4.51), Wi-Fi-only,
     * budget-pause and speed-cap gates as the song. A
     * Download Now Anyway grant is for that song only —
     * it never authorises the update's own metered
     * spend, and the update's bytes are not measured
     * into the usage ledger, so running it past a
     * closed gate would make both the gate and the
     * ledger lie. The library offers no rate limit for
     * its update transfer, so a live speed cap defers
     * the update instead of letting it run unthrottled
     * beside the cap; an explicit "Update downloader
     * now" tap stays the user's own way through every
     * gate here, and deferring consumes neither stamp,
     * so the next gate-open launch/download retries.
     * Order matches the download gates: schedule, then
     * Wi-Fi, then budget, then speed.
     * [speedCapKbPerSec] is the effective cap for this
     * connection (0 = unlimited, e.g. unmetered Wi-Fi
     * with Wi-Fi-unlimited on). Pure function.
     */
    fun extractorUpdateGate(
        wifiOnlyEnabled: Boolean,
        metered: Boolean,
        budgetPaused: Boolean,
        speedCapKbPerSec: Int,
        scheduleWait: Boolean = false,
    ): ExtractorUpdateGate = when {
        scheduleWait -> ExtractorUpdateGate.SCHEDULE
        wifiOnlyEnabled && metered ->
            ExtractorUpdateGate.WIFI
        budgetPaused -> ExtractorUpdateGate.BUDGET
        speedCapKbPerSec > 0 ->
            ExtractorUpdateGate.SPEED
        else -> ExtractorUpdateGate.ALLOW
    }

    /**
     * How long an update may run before it is declared stuck
     * (v3.37). The library reports through callbacks; if
     * neither ever fires, the running flag used to stay set
     * for the life of the process and every later update —
     * manual included — was refused forever.
     */
    const val WATCHDOG_MS: Long = 5L * 60L * 1000L

    /**
     * May an update start right now? Manual taps ignore both
     * clocks; nothing may start while one is already running
     * (the library unpacks/replaces files underneath), and
     * (v3.37) never while a download is active either — the
     * same underneath-replacement broke the running yt-dlp
     * process the update was meant to help.
     */
    fun canStart(
        alreadyRunning: Boolean,
        activeDownloads: Int = 0,
    ): Boolean = !alreadyRunning && activeDownloads <= 0

    /**
     * May an update start from inside a download task itself
     * (v3.48)? downloadOne() always runs inside an ACTIVE
     * queue task, so activeDownloads is at least 1 there and
     * the plain [canStart] guard refused every first-download
     * and block-triggered update — dead code, while the phone
     * kept retrying with the stale bundled extractor. At the
     * moment this is asked (before the first attempt, or
     * between attempts) no yt-dlp process of THIS task is
     * running, so only OTHER active downloads block it.
     */
    fun canStartForOwnTask(
        alreadyRunning: Boolean,
        activeDownloads: Int,
        ownTaskActive: Boolean,
    ): Boolean {
        if (alreadyRunning) return false
        val others = activeDownloads -
            if (ownTaskActive) 1 else 0
        return others.coerceAtLeast(0) <= 0
    }

    /** A yt-dlp build older than this is stale (v3.48). */
    const val STALE_AFTER_DAYS: Long = 30L

    private const val DAY_MS: Long = 24L * 60L * 60L * 1000L

    /**
     * Must one bounded update run before this download
     * (v3.48)? Yes when no update has EVER succeeded — a
     * past failure stamp must not close the path, which is
     * exactly how the v3.47 first-download update died: the
     * app-open auto-update failed, stamped the failure, and
     * the "both stamps zero" condition never held again.
     * Also yes when the extractor version itself is stale
     * or unknown. A success within the last day suppresses
     * it even then: the extractor is already the newest the
     * update channel offered, and forcing an update before
     * every download would loop forever on a channel whose
     * latest build is itself old.
     */
    fun needsUpdateBeforeDownload(
        lastSuccessMs: Long,
        version: String?,
        nowMs: Long,
    ): Boolean {
        if (lastSuccessMs <= 0L) return true
        // Clock moved backwards past the stamp: refresh
        // once rather than trusting a future-dated success.
        if (nowMs < lastSuccessMs) return true
        if (nowMs - lastSuccessMs < AUTO_INTERVAL_MS) {
            return false
        }
        return isVersionStale(version, nowMs)
    }

    /**
     * Is this yt-dlp version stale at [nowMs] (v3.48)?
     * yt-dlp versions are dates ("2025.01.01", sometimes
     * with a suffix). Unknown or unparseable counts as
     * stale — update and find out — never a crash. A
     * future-dated build (phone clock behind) is not
     * stale, so it cannot cause an update loop.
     */
    fun isVersionStale(version: String?, nowMs: Long): Boolean {
        val versionDay = parseVersionEpochDay(version)
            ?: return true
        if (nowMs <= 0L) return true
        val nowDay = Math.floorDiv(nowMs, DAY_MS)
        return nowDay - versionDay > STALE_AFTER_DAYS
    }

    /** Epoch day of a date-shaped yt-dlp version, or null. */
    fun parseVersionEpochDay(version: String?): Long? {
        val clean = version?.trim().orEmpty()
        val match = VERSION_DATE.matchEntire(clean)
            ?: return null
        val year = match.groupValues[1].toIntOrNull()
            ?: return null
        val month = match.groupValues[2].toIntOrNull()
            ?: return null
        val day = match.groupValues[3].toIntOrNull()
            ?: return null
        if (year !in 2000..2100 || month !in 1..12) {
            return null
        }
        val leap = year % 4 == 0 &&
            (year % 100 != 0 || year % 400 == 0)
        val daysInMonth = when (month) {
            2 -> if (leap) 29 else 28
            4, 6, 9, 11 -> 30
            else -> 31
        }
        if (day !in 1..daysInMonth) return null
        return daysFromCivil(year, month, day)
    }

    private val VERSION_DATE = Regex(
        "(\\d{4})\\.(\\d{1,2})\\.(\\d{1,2})" +
            "(?:[.\\-_].*)?",
    )

    /** Days since 1970-01-01 for a civil date (Hinnant). */
    private fun daysFromCivil(
        yearIn: Int,
        month: Int,
        day: Int,
    ): Long {
        val year = if (month <= 2) yearIn - 1 else yearIn
        val era = Math.floorDiv(year, 400)
        val yearOfEra = year - era * 400
        val monthPrime = (month + 9) % 12
        val dayOfYear = (153 * monthPrime + 2) / 5 + day - 1
        val dayOfEra = yearOfEra * 365 + yearOfEra / 4 -
            yearOfEra / 100 + dayOfYear
        return era * 146097L + dayOfEra - 719468L
    }

    /**
     * The two lines every download error's Details must
     * carry (v3.48): which extractor and which player
     * client actually failed, above the real ERROR line.
     * Missing parts say "unknown" plainly instead of
     * leaving a blank. Only these two values are taken —
     * cookies, links and paths can never ride in here.
     */
    fun errorDetailsHeader(
        version: String?,
        client: String?,
    ): String {
        fun clean(value: String?, fallback: String): String {
            val kept = value.orEmpty().trim()
                .lineSequence().firstOrNull().orEmpty()
                .filter {
                    it.isLetterOrDigit() || it in "._-"
                }
                .take(32)
            return kept.ifBlank { fallback }
        }
        return "yt-dlp version: " +
            clean(version, "unknown") +
            "\nclient: " + clean(client, "default")
    }
}

/** What the Download screen shows about the downloader update. */
sealed interface YtdlpUpdateState {
    data object Idle : YtdlpUpdateState
    data object Updating : YtdlpUpdateState
    data object Updated : YtdlpUpdateState
    data object Failed : YtdlpUpdateState
}
