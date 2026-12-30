package com.offerpk.musicdownloader.download

/** Which queue a scheduled job belongs to. Songs and podcasts stay
 * in their own queues; the scheduler only decides WHEN a job may
 * start, never where it lands (v2.74). */
enum class ScheduleKind { SONG, PODCAST }

/** Which queues the schedule applies to. */
enum class ScheduleScope { SONGS, PODCASTS, BOTH }

/** Why a job is being held by the scheduler. */
enum class ScheduleWaitReason {
    OUTSIDE_WINDOW,
    QUIET_HOURS,
    WAITING_WIFI,
    WAITING_CHARGING,
    /** Window and quiet hours together allow no minute. */
    NEVER_ALLOWED,
}

enum class ScheduleDecision { ALLOW, WAIT }

/**
 * Download scheduler settings (v2.74). Times are minutes of the
 * local day (0..1439). The window is start-inclusive,
 * end-exclusive and may wrap past midnight (22:00-06:00).
 * start == end means the window is open all day. Quiet hours
 * wrap the same way and block starts even inside the window,
 * but quiet start == end is an empty quiet range (v4.24):
 * it must not silently block the whole day. They only apply
 * while [quietEnabled] is on.
 */
data class ScheduleConfig(
    val enabled: Boolean = false,
    val windowStartMinute: Int = 22 * 60,
    val windowEndMinute: Int = 6 * 60,
    val quietEnabled: Boolean = false,
    val quietStartMinute: Int = 23 * 60,
    val quietEndMinute: Int = 7 * 60,
    /** Only start on an unmetered (Wi-Fi) connection. */
    val requireWifi: Boolean = false,
    /** Only start while the phone is charging (or full on charger). */
    val requireCharging: Boolean = false,
    val scope: ScheduleScope = ScheduleScope.BOTH,
) {
    fun sanitized(): ScheduleConfig = copy(
        windowStartMinute = DownloadScheduler.sanitizeMinute(windowStartMinute),
        windowEndMinute = DownloadScheduler.sanitizeMinute(windowEndMinute),
        quietStartMinute = DownloadScheduler.sanitizeMinute(quietStartMinute),
        quietEndMinute = DownloadScheduler.sanitizeMinute(quietEndMinute),
    )

    fun appliesTo(kind: ScheduleKind): Boolean = when (scope) {
        ScheduleScope.BOTH -> true
        ScheduleScope.SONGS -> kind == ScheduleKind.SONG
        ScheduleScope.PODCASTS -> kind == ScheduleKind.PODCAST
    }
}

data class ScheduleStatus(
    val decision: ScheduleDecision,
    /** Null when [decision] is ALLOW. */
    val reason: ScheduleWaitReason?,
    /**
     * Minutes until the time rules (window + quiet hours) allow a
     * start: 0 when they already do, null when they never do
     * (quiet hours cover the whole window). Wi-Fi/charging waits
     * are not predictable, so they never change this value.
     */
    val minutesUntilTimeWindow: Int?,
)

/**
 * Pure download-scheduler policy (v2.74): time windows, quiet
 * hours, Wi-Fi/charging conditions and manual override. No
 * Android types here, so every rule is unit-tested; the engines
 * only feed it the local minute, the connection and the charger.
 *
 * Honest limits, by construction:
 * - The gate applies before a download starts. A download already
 *   running when the window ends (or quiet hours begin) is not
 *   killed; the next one waits.
 * - "Wi-Fi" means an unmetered internet connection, the same
 *   signal the Wi-Fi-only gate and data saver already use. A
 *   metered hotspot therefore waits, which is the safe side.
 * - A manual Download Now Anyway always overrides every rule
 *   here. The separate Wi-Fi-only and data-budget gates keep
 *   their own override behaviour.
 */
object DownloadScheduler {

    const val MINUTES_PER_DAY = 24 * 60

    fun sanitizeMinute(minute: Int): Int =
        ((minute % MINUTES_PER_DAY) + MINUTES_PER_DAY) % MINUTES_PER_DAY

    fun parseScope(name: String?): ScheduleScope =
        ScheduleScope.entries.firstOrNull { it.name == name }
            ?: ScheduleScope.BOTH

    /** "22:05" for a minute of day; out-of-range values wrap. */
    fun formatMinute(minute: Int): String {
        val m = sanitizeMinute(minute)
        return "%02d:%02d".format(m / 60, m % 60)
    }

    /** Parse "H:MM"/"HH:MM"; null when it is not a real time. */
    fun parseMinute(text: String?): Int? {
        val parts = text?.trim()?.split(":") ?: return null
        if (parts.size != 2) return null
        val hour = parts[0].toIntOrNull() ?: return null
        val minute = parts[1].toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null
        return hour * 60 + minute
    }

    /**
     * Is [minute] inside [start, end)? start == end is the whole
     * day; start > end wraps past midnight.
     */
    fun inRange(minute: Int, start: Int, end: Int): Boolean {
        val m = sanitizeMinute(minute)
        val s = sanitizeMinute(start)
        val e = sanitizeMinute(end)
        return when {
            s == e -> true
            s < e -> m >= s && m < e
            else -> m >= s || m < e
        }
    }

    /**
     * Quiet-hours range (v4.24): equal start/end means no
     * quiet minute at all, unlike the download window where
     * equal start/end deliberately means open all day.
     */
    fun inQuietRange(minute: Int, start: Int, end: Int): Boolean {
        val s = sanitizeMinute(start)
        val e = sanitizeMinute(end)
        if (s == e) return false
        return inRange(minute, s, e)
    }

    /** Time rules only: inside the window and outside quiet hours. */
    fun timeAllowed(config: ScheduleConfig, minute: Int): Boolean {
        val c = config.sanitized()
        if (!inRange(minute, c.windowStartMinute, c.windowEndMinute)) {
            return false
        }
        if (c.quietEnabled &&
            inQuietRange(minute, c.quietStartMinute, c.quietEndMinute)
        ) {
            return false
        }
        return true
    }

    /**
     * Minutes from [minute] until the time rules first allow a
     * start (0 = right now), or null when quiet hours cover the
     * whole window so no minute of the day qualifies.
     */
    /**
     * v4.17: wake delay, or null when no wake is needed.
     * Time already allowed and no Wi-Fi/charging constraint
     * holding the job means the in-app gates can start it
     * now; arming a 5-second wake anyway looped forever
     * while any pending line existed (active jobs mirror
     * into pending too), churning battery/WorkManager.
     */
    fun wakeDelaySeconds(
        untilMinutes: Int?,
        requireWifi: Boolean,
        requireCharging: Boolean,
        wifiPresent: Boolean = false,
        chargingPresent: Boolean = false,
        secondOfMinute: Int = 0,
    ): Long? = when {
        untilMinutes == null -> null
        // v4.18: time allowed AND the actual Wi-Fi/charging
        // conditions already met means no wake is needed;
        // arming 5s anyway looped WorkManager forever.
        untilMinutes == 0 &&
            (!requireWifi || wifiPresent) &&
            (!requireCharging || chargingPresent) -> null
        // v4.19: land 5s into the allowed minute, not up
        // to 64s late when sync happens at second :59.
        // v4.21: captive Wi-Fi is UNMETERED, so WorkManager's
        // constraint passes while validated internet is absent;
        // a 5s wake then looped forever. Bounded 15-minute
        // recheck; gate pokes still wake it sooner on a real
        // network change.
        else -> if (untilMinutes == 0 && requireWifi &&
            !wifiPresent
        ) 900L else if (untilMinutes == 0) 5L else
            (untilMinutes * 60L -
                secondOfMinute.coerceIn(0, 59) + 5L)
                .coerceAtLeast(5L)
    }

    /** v4.18: wake only for a held kind inside the scope. */
    fun heldInScope(
        config: ScheduleConfig,
        songHeld: Boolean,
        podcastHeld: Boolean,
    ): Boolean =
        (songHeld && config.appliesTo(ScheduleKind.SONG)) ||
            (podcastHeld && config.appliesTo(ScheduleKind.PODCAST))

    fun minutesUntilTimeWindow(
        config: ScheduleConfig,
        minute: Int,
    ): Int? {
        val start = sanitizeMinute(minute)
        for (offset in 0 until MINUTES_PER_DAY) {
            if (timeAllowed(config, start + offset)) return offset
        }
        return null
    }

    /**
     * Decide whether a new download may start now. Disabled, out
     * of scope, or [manualOverride] always allows. Otherwise the
     * first failing rule wins, in this order: quiet hours (the
     * user's do-not-disturb), window, Wi-Fi, charging.
     */
    fun evaluate(
        config: ScheduleConfig,
        kind: ScheduleKind,
        minuteOfDay: Int,
        unmeteredInternet: Boolean,
        charging: Boolean,
        manualOverride: Boolean = false,
    ): ScheduleStatus {
        val c = config.sanitized()
        if (!c.enabled || manualOverride || !c.appliesTo(kind)) {
            return ScheduleStatus(ScheduleDecision.ALLOW, null, 0)
        }
        val until = minutesUntilTimeWindow(c, minuteOfDay)
        val reason = when {
            // v4.24: name the impossible combination plainly;
            // the job stays saved and Download Now Anyway
            // remains the user's own override.
            until == null -> ScheduleWaitReason.NEVER_ALLOWED
            c.quietEnabled && inQuietRange(
                minuteOfDay, c.quietStartMinute, c.quietEndMinute,
            ) -> ScheduleWaitReason.QUIET_HOURS
            !inRange(
                minuteOfDay, c.windowStartMinute, c.windowEndMinute,
            ) -> ScheduleWaitReason.OUTSIDE_WINDOW
            c.requireWifi && !unmeteredInternet ->
                ScheduleWaitReason.WAITING_WIFI
            c.requireCharging && !charging ->
                ScheduleWaitReason.WAITING_CHARGING
            else -> null
        }
        return ScheduleStatus(
            decision = if (reason == null) {
                ScheduleDecision.ALLOW
            } else {
                ScheduleDecision.WAIT
            },
            reason = reason,
            minutesUntilTimeWindow = until,
        )
    }

    /**
     * Schedule wait for automatic maintenance (v4.51):
     * the yt-dlp auto update and the updater's silent
     * launch check spend data nobody tapped for, so
     * they respect the download window exactly like a
     * download start. Maintenance serves the whole
     * app, so a WAIT for either in-scope kind defers
     * it; a disabled scheduler (or a scope covering
     * neither kind, which cannot happen) never does.
     * Manual taps are exempt — callers simply do not
     * ask for them — and deferring consumes no stamp,
     * so the next in-window launch retries.
     */
    fun maintenanceScheduleWait(
        config: ScheduleConfig,
        minuteOfDay: Int,
        unmeteredInternet: Boolean,
        charging: Boolean,
    ): Boolean {
        if (!config.enabled) return false
        return ScheduleKind.entries.any { kind ->
            config.appliesTo(kind) && evaluate(
                config, kind, minuteOfDay,
                unmeteredInternet, charging,
            ).decision == ScheduleDecision.WAIT
        }
    }
}
