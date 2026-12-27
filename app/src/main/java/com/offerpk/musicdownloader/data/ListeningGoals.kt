package com.offerpk.musicdownloader.data

/**
 * Listening goals + streaks (v2.87), section-wise.
 *
 * Each section (Songs / Naat / Qawwali) has its own weekly-minutes
 * goal, its own day-by-day listening history and its own streak.
 * Nothing is ever added across sections: a Naat minute can never
 * fill a Songs goal, and the reminder for one section never counts
 * another section's listening. The section filter is applied
 * before every sum, exactly like smart playlists.
 *
 * No fake history: the app only ever records real seconds that
 * were actually playing, starting with this version. Play counts
 * from before are NOT turned into invented minutes (a play count
 * times a track length would pretend a skipped track was heard
 * in full), so a fresh install honestly starts at zero and the
 * first week simply fills up as the user listens.
 *
 * Pure and free of Android/UI types so every rule is unit-tested.
 * Storage is two encoded strings in SettingsStore (like smart
 * playlists): no database migration, so the library can never be
 * wiped by this feature, and no audio file is ever touched.
 */

/** One section's goal. [weeklyTargetMinutes] 0 = goal off. */
data class ListeningGoalConfig(
    val category: ContentCategory,
    val weeklyTargetMinutes: Int = 0,
    /** Gentle reminder is strictly opt-in; default off. */
    val reminderEnabled: Boolean = false,
    /** Minute of day (0..1439) the reminder may fire from. */
    val reminderMinuteOfDay: Int = DEFAULT_REMINDER_MINUTE,
    /** Epoch day the last reminder fired, so it fires once a day. */
    val lastReminderEpochDay: Long = 0L,
) {
    val isGoalOn: Boolean get() = weeklyTargetMinutes > 0

    companion object {
        /** 19:00 — evening, after the day has had its chance. */
        const val DEFAULT_REMINDER_MINUTE = 19 * 60
    }
}

/** Real seconds actually listened in one section on one day. */
data class ListeningDayRecord(
    val epochDay: Long,
    val category: ContentCategory,
    val seconds: Long,
)

/** One section's goal progress for the current week. */
data class ListeningGoalProgress(
    val category: ContentCategory,
    val weeklyTargetMinutes: Int,
    /** Whole minutes really listened this week (Mon..Sun). */
    val weekMinutes: Long,
    val weekSeconds: Long,
    /** Minutes still to go; 0 when the goal is met or off. */
    val remainingMinutes: Long,
    /** 0..100; 0 while the goal is off. */
    val percent: Int,
    val isMet: Boolean,
    val todayMinutes: Long,
    /** Days this week with at least one listened minute. */
    val activeDaysThisWeek: Int,
    /**
     * Consecutive days (ending today, or yesterday if today has
     * no minute yet) with at least one listened minute in THIS
     * section. A quiet today does not break the streak until the
     * day is actually over.
     */
    val streakDays: Int,
)

object ListeningGoals {

    /** A week cannot hold more minutes than this. */
    const val MAX_WEEKLY_MINUTES = 7 * 24 * 60
    const val MAX_DAY_SECONDS = 24L * 60L * 60L

    /** Keep just over a year of days: streaks stay honest. */
    const val HISTORY_KEEP_DAYS = 400L

    /** One listened minute makes a day count toward the streak. */
    const val STREAK_MIN_SECONDS = 60L

    /** Preset weekly targets offered in the UI; 0 = off. */
    val TARGET_PRESETS = listOf(0, 30, 60, 120, 180, 300)

    /** Preset reminder times offered in the UI (minute of day). */
    val REMINDER_PRESETS = listOf(9 * 60, 15 * 60, 19 * 60, 21 * 60)

    // ---- Dates (pure civil-date maths, no timezone guessing) ----

    /**
     * Days since 1970-01-01 for a civil date (Howard Hinnant's
     * algorithm). Callers pass the phone's local year/month/day,
     * so "today" is the user's today, never UTC's.
     */
    fun epochDay(year: Int, month: Int, day: Int): Long {
        val y = if (month <= 2) year - 1 else year
        val era = Math.floorDiv(y, 400)
        val yoe = y - era * 400
        val mp = (month + 9) % 12
        val doy = (153 * mp + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146097L + doe - 719468L
    }

    /** 1 = Monday .. 7 = Sunday for an epoch day. */
    fun dayOfWeek(epochDay: Long): Int =
        (Math.floorMod(epochDay + 3L, 7L) + 1L).toInt()

    /** Epoch day of the Monday of the week containing [epochDay]. */
    fun weekStart(epochDay: Long): Long =
        epochDay - (dayOfWeek(epochDay) - 1)

    // ---- Sanitising ----

    fun sanitize(config: ListeningGoalConfig): ListeningGoalConfig =
        config.copy(
            weeklyTargetMinutes = config.weeklyTargetMinutes
                .coerceIn(0, MAX_WEEKLY_MINUTES),
            reminderMinuteOfDay = config.reminderMinuteOfDay
                .coerceIn(0, 1439),
            lastReminderEpochDay = config.lastReminderEpochDay
                .coerceAtLeast(0L),
        )

    /** One config per section, always all three, in section order. */
    fun sanitizeConfigs(
        list: List<ListeningGoalConfig>,
    ): List<ListeningGoalConfig> = ContentCategory.entries.map { cat ->
        sanitize(
            list.firstOrNull { it.category == cat }
                ?: ListeningGoalConfig(cat),
        )
    }

    fun configFor(
        list: List<ListeningGoalConfig>,
        category: ContentCategory,
    ): ListeningGoalConfig =
        sanitizeConfigs(list).first { it.category == category }

    /**
     * Safe history: real days only, seconds clamped to one day,
     * duplicate day+section rows merged by taking the larger
     * value (re-reading stored data can never double-count), and
     * rows older than the keep window relative to [todayEpochDay]
     * stripped. Future rows (clock moved back) are kept but every
     * sum below ignores days after today, so they can never fill
     * this week's goal early.
     */
    fun sanitizeHistory(
        list: List<ListeningDayRecord>,
        todayEpochDay: Long,
    ): List<ListeningDayRecord> {
        val byKey = mutableMapOf<Pair<Long, ContentCategory>, Long>()
        for (record in list) {
            if (record.epochDay <= 0L || record.seconds <= 0L) continue
            if (record.epochDay < todayEpochDay - HISTORY_KEEP_DAYS) {
                continue
            }
            val key = record.epochDay to record.category
            val seconds = record.seconds.coerceAtMost(MAX_DAY_SECONDS)
            val existing = byKey[key]
            if (existing == null || seconds > existing) {
                byKey[key] = seconds
            }
        }
        return byKey.entries
            .map { (key, seconds) ->
                ListeningDayRecord(key.first, key.second, seconds)
            }
            .sortedWith(
                compareBy<ListeningDayRecord> { it.epochDay }
                    .thenBy { it.category.ordinal },
            )
    }

    /**
     * Add [addSeconds] of real listening in [category] on
     * [epochDay]. This is the only way history grows: measured
     * playing time, never an estimate. A day's total is capped at
     * 24h so a stuck clock cannot invent a longer day.
     */
    fun record(
        history: List<ListeningDayRecord>,
        category: ContentCategory,
        epochDay: Long,
        addSeconds: Long,
        todayEpochDay: Long = epochDay,
    ): List<ListeningDayRecord> {
        if (addSeconds <= 0L || epochDay <= 0L) {
            return sanitizeHistory(history, todayEpochDay)
        }
        val clean = sanitizeHistory(history, todayEpochDay)
        val existing = clean.firstOrNull {
            it.epochDay == epochDay && it.category == category
        }
        val merged = (existing?.seconds ?: 0L) + addSeconds
        val rest = clean.filterNot {
            it.epochDay == epochDay && it.category == category
        }
        return sanitizeHistory(
            rest + ListeningDayRecord(epochDay, category, merged),
            todayEpochDay,
        )
    }

    // ---- Progress ----

    fun progress(
        history: List<ListeningDayRecord>,
        config: ListeningGoalConfig,
        todayEpochDay: Long,
    ): ListeningGoalProgress {
        val clean = sanitizeHistory(history, todayEpochDay)
        val goal = sanitize(config)
        val start = weekStart(todayEpochDay)
        // Section first, then this week up to today: another
        // section's minutes and future-dated rows never count.
        val week = clean.filter {
            it.category == goal.category &&
                it.epochDay in start..todayEpochDay
        }
        val weekSeconds = week.sumOf { it.seconds }
        val weekMinutes = weekSeconds / 60L
        val target = goal.weeklyTargetMinutes
        val todaySeconds = clean.firstOrNull {
            it.category == goal.category &&
                it.epochDay == todayEpochDay
        }?.seconds ?: 0L
        return ListeningGoalProgress(
            category = goal.category,
            weeklyTargetMinutes = target,
            weekMinutes = weekMinutes,
            weekSeconds = weekSeconds,
            remainingMinutes = if (target <= 0) {
                0L
            } else {
                (target - weekMinutes).coerceAtLeast(0L)
            },
            percent = if (target <= 0) {
                0
            } else {
                ((weekMinutes * 100L) / target).toInt()
                    .coerceIn(0, 100)
            },
            isMet = target > 0 && weekMinutes >= target,
            todayMinutes = todaySeconds / 60L,
            activeDaysThisWeek = week.count {
                it.seconds >= STREAK_MIN_SECONDS
            },
            streakDays = streak(clean, goal.category, todayEpochDay),
        )
    }

    /**
     * Current streak for one section. Today counts if it already
     * has a listened minute; if not, the streak is measured
     * ending yesterday, so it only breaks after a full quiet day.
     */
    fun streak(
        history: List<ListeningDayRecord>,
        category: ContentCategory,
        todayEpochDay: Long,
    ): Int {
        val active = history
            .filter {
                it.category == category &&
                    it.seconds >= STREAK_MIN_SECONDS &&
                    it.epochDay <= todayEpochDay
            }
            .map { it.epochDay }
            .toSet()
        var day = if (todayEpochDay in active) {
            todayEpochDay
        } else {
            todayEpochDay - 1
        }
        var count = 0
        while (day in active) {
            count++
            day--
        }
        return count
    }

    // ---- Gentle reminder decision ----

    /**
     * Should the gentle reminder fire now for this section? Only
     * when the user opted in, a goal is set and not yet met, the
     * chosen time has arrived, and no reminder already fired
     * today. At most one reminder per section per day, and never
     * a nag after the goal is done.
     */
    fun shouldRemind(
        config: ListeningGoalConfig,
        progress: ListeningGoalProgress,
        todayEpochDay: Long,
        minuteOfDay: Int,
    ): Boolean {
        val goal = sanitize(config)
        if (!goal.reminderEnabled || !goal.isGoalOn) return false
        if (progress.category != goal.category) return false
        if (progress.isMet) return false
        if (goal.lastReminderEpochDay == todayEpochDay) return false
        return minuteOfDay.coerceIn(0, 1439) >= goal.reminderMinuteOfDay
    }

    /**
     * Minutes from [minuteOfDay] until the next reminder moment
     * across all opted-in sections (today's remaining times, else
     * tomorrow's earliest), or null when no reminder is opted in.
     * A section already reminded today waits until tomorrow.
     */
    fun minutesUntilNextReminder(
        configs: List<ListeningGoalConfig>,
        todayEpochDay: Long,
        minuteOfDay: Int,
    ): Long? {
        val now = minuteOfDay.coerceIn(0, 1439)
        val opted = sanitizeConfigs(configs).filter {
            it.reminderEnabled && it.isGoalOn
        }
        if (opted.isEmpty()) return null
        val todayWaits = opted
            .filter { it.lastReminderEpochDay != todayEpochDay }
            .map { it.reminderMinuteOfDay - now }
            .filter { it > 0 }
        if (todayWaits.isNotEmpty()) return todayWaits.min().toLong()
        val earliestTomorrow = opted.minOf { it.reminderMinuteOfDay }
        return (1440 - now + earliestTomorrow).toLong()
    }

    // ---- Storage encoding (one row per line, tab-separated) ----
    // A corrupt or stale line is stripped, never guessed at: an
    // unknown section or a broken number drops the row instead of
    // broadening it into a section the user never chose.

    fun encodeConfigs(list: List<ListeningGoalConfig>): String =
        sanitizeConfigs(list).joinToString("\n") { config ->
            listOf(
                config.category.name,
                config.weeklyTargetMinutes.toString(),
                if (config.reminderEnabled) "1" else "0",
                config.reminderMinuteOfDay.toString(),
                config.lastReminderEpochDay.toString(),
            ).joinToString("\t")
        }

    fun decodeConfigs(stored: String?): List<ListeningGoalConfig> {
        if (stored.isNullOrBlank()) return sanitizeConfigs(emptyList())
        return sanitizeConfigs(stored.split("\n").mapNotNull { line ->
            val f = line.split("\t")
            if (f.size != 5) return@mapNotNull null
            val category = ContentCategory.entries
                .firstOrNull { it.name == f[0] }
                ?: return@mapNotNull null
            ListeningGoalConfig(
                category = category,
                weeklyTargetMinutes = f[1].toIntOrNull()
                    ?: return@mapNotNull null,
                reminderEnabled = f[2] == "1",
                reminderMinuteOfDay = f[3].toIntOrNull()
                    ?: return@mapNotNull null,
                lastReminderEpochDay = f[4].toLongOrNull() ?: 0L,
            )
        })
    }

    fun encodeHistory(
        list: List<ListeningDayRecord>,
        todayEpochDay: Long,
    ): String = sanitizeHistory(list, todayEpochDay)
        .joinToString("\n") { record ->
            listOf(
                record.epochDay.toString(),
                record.category.name,
                record.seconds.toString(),
            ).joinToString("\t")
        }

    /** Backup merge: per day+section max, never overwrite down. */
    fun mergeEncodedHistory(
        current: String?,
        backup: String?,
        todayEpochDay: Long,
    ): String = encodeHistory(
        decodeHistory(current, todayEpochDay) +
            decodeHistory(backup, todayEpochDay),
        todayEpochDay,
    )

    fun decodeHistory(
        stored: String?,
        todayEpochDay: Long,
    ): List<ListeningDayRecord> {
        if (stored.isNullOrBlank()) return emptyList()
        return sanitizeHistory(
            stored.split("\n").mapNotNull { line ->
                val f = line.split("\t")
                if (f.size != 3) return@mapNotNull null
                val category = ContentCategory.entries
                    .firstOrNull { it.name == f[1] }
                    ?: return@mapNotNull null
                ListeningDayRecord(
                    epochDay = f[0].toLongOrNull()
                        ?: return@mapNotNull null,
                    category = category,
                    seconds = f[2].toLongOrNull()
                        ?: return@mapNotNull null,
                )
            },
            todayEpochDay,
        )
    }
}
