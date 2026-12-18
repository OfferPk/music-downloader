package com.offerpk.musicdownloader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Listening goals + streaks (v2.87): section-wise weekly minutes
 * from real recorded seconds only, Monday weeks, honest streaks
 * and a strictly opt-in gentle reminder. Songs, Naat and Qawwali
 * can never fill each other's goal.
 */
class ListeningGoalsTest {

    // 2026-12-14 is a Monday; 2026-12-18 is the Friday of that week.
    private val monday = ListeningGoals.epochDay(2026, 12, 14)
    private val friday = ListeningGoals.epochDay(2026, 12, 18)
    private val sunday = ListeningGoals.epochDay(2026, 12, 20)

    private fun record(
        day: Long,
        category: ContentCategory,
        minutes: Long,
    ) = ListeningDayRecord(day, category, minutes * 60L)

    @Test fun epochDayAndWeekStartAreCorrect() {
        assertEquals(0L, ListeningGoals.epochDay(1970, 1, 1))
        // 1970-01-01 was a Thursday.
        assertEquals(4, ListeningGoals.dayOfWeek(0L))
        assertEquals(1, ListeningGoals.dayOfWeek(monday))
        assertEquals(5, ListeningGoals.dayOfWeek(friday))
        assertEquals(7, ListeningGoals.dayOfWeek(sunday))
        assertEquals(monday, ListeningGoals.weekStart(friday))
        assertEquals(monday, ListeningGoals.weekStart(sunday))
        assertEquals(monday, ListeningGoals.weekStart(monday))
        // Leap day exists in 2024, and the day after is 1 March.
        assertEquals(
            ListeningGoals.epochDay(2024, 2, 29) + 1,
            ListeningGoals.epochDay(2024, 3, 1),
        )
    }

    @Test fun weeklyMinutesCountOnlyThisSectionAndThisWeek() {
        val history = listOf(
            record(monday, ContentCategory.NAAT, 20),
            record(friday, ContentCategory.NAAT, 25),
            // Other sections never fill the Naat goal.
            record(friday, ContentCategory.SONGS, 500),
            record(friday, ContentCategory.QAWWALI, 500),
            // Last week and future-dated rows never count.
            record(monday - 1, ContentCategory.NAAT, 500),
            record(friday + 1, ContentCategory.NAAT, 500),
        )
        val progress = ListeningGoals.progress(
            history,
            ListeningGoalConfig(
                ContentCategory.NAAT,
                weeklyTargetMinutes = 60,
            ),
            friday,
        )
        assertEquals(45L, progress.weekMinutes)
        assertEquals(15L, progress.remainingMinutes)
        assertEquals(75, progress.percent)
        assertFalse(progress.isMet)
        assertEquals(25L, progress.todayMinutes)
        assertEquals(2, progress.activeDaysThisWeek)
    }

    @Test fun goalMetCapsPercentAndRemaining() {
        val history = listOf(record(monday, ContentCategory.SONGS, 90))
        val progress = ListeningGoals.progress(
            history,
            ListeningGoalConfig(
                ContentCategory.SONGS,
                weeklyTargetMinutes = 60,
            ),
            friday,
        )
        assertTrue(progress.isMet)
        assertEquals(100, progress.percent)
        assertEquals(0L, progress.remainingMinutes)
    }

    @Test fun noTargetMeansNoPercentAndNoFakeHistory() {
        // Empty history is honestly zero: nothing is invented
        // from old play counts.
        val progress = ListeningGoals.progress(
            emptyList(),
            ListeningGoalConfig(ContentCategory.QAWWALI),
            friday,
        )
        assertEquals(0L, progress.weekMinutes)
        assertEquals(0, progress.percent)
        assertEquals(0L, progress.remainingMinutes)
        assertFalse(progress.isMet)
        assertEquals(0, progress.streakDays)
        // Listening without a target still shows real minutes.
        val listened = ListeningGoals.progress(
            listOf(record(friday, ContentCategory.QAWWALI, 12)),
            ListeningGoalConfig(ContentCategory.QAWWALI),
            friday,
        )
        assertEquals(12L, listened.weekMinutes)
        assertEquals(0, listened.percent)
    }

    @Test fun streakEndsTodayOrYesterdayAndIsSectionWise() {
        val history = listOf(
            record(friday - 3, ContentCategory.NAAT, 5),
            record(friday - 2, ContentCategory.NAAT, 5),
            record(friday - 1, ContentCategory.NAAT, 5),
            // Songs listening does not extend the Naat streak,
            // and a sub-minute day does not count either.
            record(friday, ContentCategory.SONGS, 30),
            ListeningDayRecord(friday, ContentCategory.NAAT, 30L),
        )
        // Today has no full Naat minute yet: streak still alive.
        assertEquals(
            3,
            ListeningGoals.streak(history, ContentCategory.NAAT, friday),
        )
        assertEquals(
            1,
            ListeningGoals.streak(
                history,
                ContentCategory.SONGS,
                friday,
            ),
        )
        // A full quiet day breaks it.
        assertEquals(
            0,
            ListeningGoals.streak(
                history,
                ContentCategory.NAAT,
                friday + 1,
            ),
        )
        // Listening today extends it.
        val extended = history +
            record(friday, ContentCategory.NAAT, 2)
        assertEquals(
            4,
            ListeningGoals.streak(
                extended,
                ContentCategory.NAAT,
                friday,
            ),
        )
    }

    @Test fun recordAddsRealSecondsAndCapsTheDay() {
        var history = ListeningGoals.record(
            emptyList(),
            ContentCategory.SONGS,
            friday,
            addSeconds = 90L,
        )
        history = ListeningGoals.record(
            history,
            ContentCategory.SONGS,
            friday,
            addSeconds = 90L,
        )
        assertEquals(1, history.size)
        assertEquals(180L, history.single().seconds)
        // Another section is a separate row, never merged.
        history = ListeningGoals.record(
            history,
            ContentCategory.NAAT,
            friday,
            addSeconds = 60L,
        )
        assertEquals(2, history.size)
        // Zero/negative adds change nothing.
        assertEquals(
            history,
            ListeningGoals.record(
                history,
                ContentCategory.SONGS,
                friday,
                addSeconds = 0L,
            ),
        )
        // A day can never exceed 24h, however stuck the clock.
        val capped = ListeningGoals.record(
            emptyList(),
            ContentCategory.SONGS,
            friday,
            addSeconds = 10L * ListeningGoals.MAX_DAY_SECONDS,
        )
        assertEquals(
            ListeningGoals.MAX_DAY_SECONDS,
            capped.single().seconds,
        )
    }

    @Test fun sanitizeStripsStaleAndDuplicateRows() {
        val history = ListeningGoals.sanitizeHistory(
            listOf(
                record(friday, ContentCategory.SONGS, 10),
                // Duplicate day+section: larger wins, no double count.
                record(friday, ContentCategory.SONGS, 4),
                // Older than the keep window: stripped.
                record(
                    friday - ListeningGoals.HISTORY_KEEP_DAYS - 1,
                    ContentCategory.SONGS,
                    10,
                ),
                ListeningDayRecord(0L, ContentCategory.SONGS, 600L),
                ListeningDayRecord(friday, ContentCategory.NAAT, 0L),
                ListeningDayRecord(friday, ContentCategory.NAAT, -5L),
            ),
            friday,
        )
        assertEquals(1, history.size)
        assertEquals(600L, history.single().seconds)
    }

    @Test fun reminderIsOptInOnceADayAndStopsWhenMet() {
        val config = ListeningGoalConfig(
            ContentCategory.NAAT,
            weeklyTargetMinutes = 60,
            reminderEnabled = true,
            reminderMinuteOfDay = 19 * 60,
        )
        val unmet = ListeningGoals.progress(
            listOf(record(monday, ContentCategory.NAAT, 10)),
            config,
            friday,
        )
        assertTrue(
            ListeningGoals.shouldRemind(
                config,
                unmet,
                friday,
                minuteOfDay = 19 * 60,
            ),
        )
        // Before the chosen time: silent.
        assertFalse(
            ListeningGoals.shouldRemind(
                config,
                unmet,
                friday,
                minuteOfDay = 18 * 60,
            ),
        )
        // Already reminded today: silent.
        assertFalse(
            ListeningGoals.shouldRemind(
                config.copy(lastReminderEpochDay = friday),
                unmet,
                friday,
                minuteOfDay = 20 * 60,
            ),
        )
        // Opted out (the default): silent however unmet.
        assertFalse(
            ListeningGoals.shouldRemind(
                config.copy(reminderEnabled = false),
                unmet,
                friday,
                minuteOfDay = 20 * 60,
            ),
        )
        // No goal set: silent.
        assertFalse(
            ListeningGoals.shouldRemind(
                config.copy(weeklyTargetMinutes = 0),
                unmet,
                friday,
                minuteOfDay = 20 * 60,
            ),
        )
        // Goal met: never a nag.
        val met = ListeningGoals.progress(
            listOf(record(monday, ContentCategory.NAAT, 60)),
            config,
            friday,
        )
        assertFalse(
            ListeningGoals.shouldRemind(
                config,
                met,
                friday,
                minuteOfDay = 20 * 60,
            ),
        )
        // Another section's progress never triggers this reminder.
        val songsProgress = ListeningGoals.progress(
            emptyList(),
            ListeningGoalConfig(
                ContentCategory.SONGS,
                weeklyTargetMinutes = 60,
            ),
            friday,
        )
        assertFalse(
            ListeningGoals.shouldRemind(
                config,
                songsProgress,
                friday,
                minuteOfDay = 20 * 60,
            ),
        )
    }

    @Test fun minutesUntilNextReminderFollowsOptIns() {
        val off = ListeningGoalConfig(ContentCategory.SONGS)
        assertNull(
            ListeningGoals.minutesUntilNextReminder(
                listOf(off),
                friday,
                minuteOfDay = 12 * 60,
            ),
        )
        val evening = ListeningGoalConfig(
            ContentCategory.NAAT,
            weeklyTargetMinutes = 60,
            reminderEnabled = true,
            reminderMinuteOfDay = 19 * 60,
        )
        assertEquals(
            7L * 60L,
            ListeningGoals.minutesUntilNextReminder(
                listOf(evening),
                friday,
                minuteOfDay = 12 * 60,
            ),
        )
        // Time already passed today: tomorrow, not a late ping.
        assertEquals(
            23L * 60L,
            ListeningGoals.minutesUntilNextReminder(
                listOf(evening),
                friday,
                minuteOfDay = 20 * 60,
            ),
        )
        // Already reminded today: tomorrow even before the time.
        assertEquals(
            25L * 60L,
            ListeningGoals.minutesUntilNextReminder(
                listOf(evening.copy(lastReminderEpochDay = friday)),
                friday,
                minuteOfDay = 18 * 60,
            ),
        )
    }

    @Test fun encodeDecodeRoundTripsAndStripsCorruptLines() {
        val configs = listOf(
            ListeningGoalConfig(
                ContentCategory.SONGS,
                weeklyTargetMinutes = 120,
                reminderEnabled = true,
                reminderMinuteOfDay = 9 * 60,
                lastReminderEpochDay = friday,
            ),
            ListeningGoalConfig(ContentCategory.NAAT),
        )
        val decoded = ListeningGoals.decodeConfigs(
            ListeningGoals.encodeConfigs(configs),
        )
        // Always all three sections, in order.
        assertEquals(
            ContentCategory.entries.toList(),
            decoded.map { it.category },
        )
        assertEquals(
            120,
            ListeningGoals.configFor(decoded, ContentCategory.SONGS)
                .weeklyTargetMinutes,
        )
        assertTrue(
            ListeningGoals.configFor(decoded, ContentCategory.SONGS)
                .reminderEnabled,
        )
        // Corrupt / unknown-section lines are stripped, not guessed.
        val corrupt = ListeningGoals.decodeConfigs(
            "PODCAST\t60\t1\t1140\t0\n" +
                "NAAT\tnot-a-number\t1\t1140\t0\n" +
                "QAWWALI\t30\t1\t900\t0\n" +
                "garbage",
        )
        assertEquals(
            0,
            ListeningGoals.configFor(corrupt, ContentCategory.NAAT)
                .weeklyTargetMinutes,
        )
        assertEquals(
            30,
            ListeningGoals.configFor(corrupt, ContentCategory.QAWWALI)
                .weeklyTargetMinutes,
        )
        assertEquals(
            ListeningGoals.sanitizeConfigs(emptyList()),
            ListeningGoals.decodeConfigs(null),
        )

        val history = listOf(
            record(monday, ContentCategory.SONGS, 10),
            record(friday, ContentCategory.NAAT, 5),
        )
        assertEquals(
            ListeningGoals.sanitizeHistory(history, friday),
            ListeningGoals.decodeHistory(
                ListeningGoals.encodeHistory(history, friday),
                friday,
            ),
        )
        val corruptHistory = ListeningGoals.decodeHistory(
            "$friday\tPODCAST\t600\n" +
                "$friday\tSONGS\tbroken\n" +
                "$friday\tSONGS\t600\n" +
                "nonsense",
            friday,
        )
        assertEquals(1, corruptHistory.size)
        assertEquals(ContentCategory.SONGS, corruptHistory.single().category)
        assertTrue(
            ListeningGoals.decodeHistory(null, friday).isEmpty(),
        )
    }

    @Test fun configValuesAreClamped() {
        val config = ListeningGoals.sanitize(
            ListeningGoalConfig(
                ContentCategory.SONGS,
                weeklyTargetMinutes = 999_999,
                reminderMinuteOfDay = 99_999,
                lastReminderEpochDay = -3L,
            ),
        )
        assertEquals(
            ListeningGoals.MAX_WEEKLY_MINUTES,
            config.weeklyTargetMinutes,
        )
        assertEquals(1439, config.reminderMinuteOfDay)
        assertEquals(0L, config.lastReminderEpochDay)
    }
}
