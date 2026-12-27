package com.offerpk.musicdownloader.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure data-saver policy (v2.67): speed-cap sharing, the yt-dlp
 * limit-rate argument, daily/monthly budget warn/pause, Wi-Fi
 * unlimited, and the measured-usage ledger rollover.
 */
class DownloadDataSaverTest {

    private val mb = 1024L * 1024L

    // ---- speed caps -------------------------------------------------

    @Test
    fun unlimitedWhenNoCapSet() {
        assertEquals(
            0,
            DownloadDataSaver.effectivePerDownloadKbPerSec(
                globalKbPerSec = 0,
                perDownloadKbPerSec = 0,
                activeDownloads = 2,
                metered = true,
                wifiUnlimited = true,
            ),
        )
        assertNull(DownloadDataSaver.ytDlpLimitRateArg(0))
        assertNull(DownloadDataSaver.ytDlpLimitRateArg(-5))
    }

    @Test
    fun perDownloadCapAppliesAlone() {
        assertEquals(
            256,
            DownloadDataSaver.effectivePerDownloadKbPerSec(
                0, 256, activeDownloads = 3,
                metered = true, wifiUnlimited = true,
            ),
        )
        assertEquals("256K", DownloadDataSaver.ytDlpLimitRateArg(256))
    }

    @Test
    fun globalCapIsSplitAcrossActiveDownloads() {
        assertEquals(
            512,
            DownloadDataSaver.effectivePerDownloadKbPerSec(
                1024, 0, activeDownloads = 2,
                metered = true, wifiUnlimited = true,
            ),
        )
        assertEquals(
            341,
            DownloadDataSaver.effectivePerDownloadKbPerSec(
                1024, 0, activeDownloads = 3,
                metered = true, wifiUnlimited = true,
            ),
        )
        // One download alone gets the whole global cap; a bogus
        // active count never divides by zero.
        assertEquals(
            1024,
            DownloadDataSaver.effectivePerDownloadKbPerSec(
                1024, 0, activeDownloads = 0,
                metered = true, wifiUnlimited = true,
            ),
        )
    }

    @Test
    fun smallerOfGlobalShareAndPerDownloadWins() {
        assertEquals(
            128,
            DownloadDataSaver.effectivePerDownloadKbPerSec(
                2048, 128, activeDownloads = 2,
                metered = true, wifiUnlimited = true,
            ),
        )
        assertEquals(
            256,
            DownloadDataSaver.effectivePerDownloadKbPerSec(
                512, 2048, activeDownloads = 2,
                metered = true, wifiUnlimited = true,
            ),
        )
    }

    @Test
    fun wifiUnlimitedRemovesCapOnlyOnUnmetered() {
        assertEquals(
            0,
            DownloadDataSaver.effectivePerDownloadKbPerSec(
                512, 256, activeDownloads = 1,
                metered = false, wifiUnlimited = true,
            ),
        )
        // Metered still capped, and Wi-Fi-unlimited off caps Wi-Fi too.
        assertEquals(
            256,
            DownloadDataSaver.effectivePerDownloadKbPerSec(
                512, 256, activeDownloads = 1,
                metered = true, wifiUnlimited = true,
            ),
        )
        assertEquals(
            256,
            DownloadDataSaver.effectivePerDownloadKbPerSec(
                512, 256, activeDownloads = 1,
                metered = false, wifiUnlimited = false,
            ),
        )
    }

    @Test
    fun speedSanitizeClampsStoredValues() {
        assertEquals(0, DownloadDataSaver.sanitizeSpeedKbPerSec(0))
        assertEquals(0, DownloadDataSaver.sanitizeSpeedKbPerSec(-1))
        assertEquals(16, DownloadDataSaver.sanitizeSpeedKbPerSec(1))
        assertEquals(10240, DownloadDataSaver.sanitizeSpeedKbPerSec(999999))
        assertTrue(
            DownloadDataSaver.SPEED_CHOICES_KB_PER_SEC.first() == 0,
        )
    }

    // ---- budgets ----------------------------------------------------

    private fun evaluate(
        metered: Boolean = true,
        wifiUnlimited: Boolean = true,
        dailyUsed: Long = 0L,
        monthlyUsed: Long = 0L,
        dailyBudgetMb: Int = 500,
        monthlyBudgetMb: Int = 5120,
        action: BudgetAction = BudgetAction.PAUSE_AT_LIMIT,
        estimate: Long = 0L,
    ) = DownloadDataSaver.evaluateBudget(
        metered, wifiUnlimited, dailyUsed, monthlyUsed,
        dailyBudgetMb, monthlyBudgetMb, action, estimate,
    )

    @Test
    fun underBudgetAllows() {
        val status = evaluate(dailyUsed = 100 * mb, monthlyUsed = 100 * mb)
        assertEquals(BudgetDecision.ALLOW, status.decision)
        assertEquals(BudgetScope.NONE, status.scope)
    }

    @Test
    fun warnsAtEightyPercentDaily() {
        val status = evaluate(dailyUsed = 400 * mb)
        assertEquals(BudgetDecision.WARN, status.decision)
        assertEquals(BudgetScope.DAILY, status.scope)
        assertEquals(0.8, status.dailyFraction!!, 0.0001)
    }

    @Test
    fun pausesAtDailyLimit() {
        val status = evaluate(dailyUsed = 500 * mb)
        assertEquals(BudgetDecision.PAUSE, status.decision)
        assertEquals(BudgetScope.DAILY, status.scope)
    }

    @Test
    fun pausesAtMonthlyLimitEvenWhenDayIsFresh() {
        val status = evaluate(
            dailyUsed = 0L, monthlyUsed = 5120 * mb,
        )
        assertEquals(BudgetDecision.PAUSE, status.decision)
        assertEquals(BudgetScope.MONTHLY, status.scope)
    }

    @Test
    fun bothBudgetsFullReportsBoth() {
        val status = evaluate(
            dailyUsed = 600 * mb, monthlyUsed = 6000 * mb,
        )
        assertEquals(BudgetDecision.PAUSE, status.decision)
        assertEquals(BudgetScope.BOTH, status.scope)
    }

    @Test
    fun warnOnlyNeverPauses() {
        val status = evaluate(
            dailyUsed = 900 * mb,
            action = BudgetAction.WARN_ONLY,
        )
        assertEquals(BudgetDecision.WARN, status.decision)
    }

    @Test
    fun unlimitedBudgetsNeverBlock() {
        val status = evaluate(
            dailyUsed = 99999 * mb, monthlyUsed = 99999 * mb,
            dailyBudgetMb = 0, monthlyBudgetMb = 0,
        )
        assertEquals(BudgetDecision.ALLOW, status.decision)
        assertNull(status.dailyFraction)
        assertNull(status.monthlyFraction)
    }

    @Test
    fun wifiUnlimitedBypassesBudgetOnUnmeteredOnly() {
        assertEquals(
            BudgetDecision.ALLOW,
            evaluate(metered = false, dailyUsed = 900 * mb).decision,
        )
        assertEquals(
            BudgetDecision.PAUSE,
            evaluate(
                metered = false, wifiUnlimited = false,
                dailyUsed = 900 * mb,
            ).decision,
        )
        assertEquals(
            BudgetDecision.PAUSE,
            evaluate(metered = true, dailyUsed = 900 * mb).decision,
        )
    }

    @Test
    fun estimateCanWarnAndPauseBeforeCrossing() {
        assertEquals(
            BudgetDecision.WARN,
            evaluate(dailyUsed = 350 * mb, estimate = 60 * mb).decision,
        )
        assertEquals(
            BudgetDecision.PAUSE,
            evaluate(dailyUsed = 450 * mb, estimate = 60 * mb).decision,
        )
        // A negative estimate is ignored, never a discount.
        assertEquals(
            BudgetDecision.PAUSE,
            evaluate(dailyUsed = 500 * mb, estimate = -100 * mb).decision,
        )
    }

    @Test
    fun budgetActionParsingDefaultsToPause() {
        assertEquals(
            BudgetAction.WARN_ONLY,
            DownloadDataSaver.parseBudgetAction("WARN_ONLY"),
        )
        assertEquals(
            BudgetAction.PAUSE_AT_LIMIT,
            DownloadDataSaver.parseBudgetAction("PAUSE_AT_LIMIT"),
        )
        assertEquals(
            BudgetAction.PAUSE_AT_LIMIT,
            DownloadDataSaver.parseBudgetAction(null),
        )
        assertEquals(
            BudgetAction.PAUSE_AT_LIMIT,
            DownloadDataSaver.parseBudgetAction("nonsense"),
        )
    }

    // ---- measured usage ---------------------------------------------

    @Test
    fun progressDeltaCountsNewBytesPerFile() {
        assertEquals(0L, DownloadDataSaver.progressDelta(null, 1000L)) // v4.17 baseline
        assertEquals(500L, DownloadDataSaver.progressDelta(1000L, 1500L))
        assertEquals(0L, DownloadDataSaver.progressDelta(1500L, 1500L))
        // Bytes drop = next playlist song / merged track: its own
        // bytes count from its start.
        assertEquals(300L, DownloadDataSaver.progressDelta(9000L, 300L))
        assertEquals(0L, DownloadDataSaver.progressDelta(100L, 0L))
        assertEquals(0L, DownloadDataSaver.progressDelta(null, -1L))
    }

    @Test
    fun usageRecordingFollowsMeteredAndWifiUnlimited() {
        assertTrue(DownloadDataSaver.shouldRecordUsage(true, true))
        assertTrue(DownloadDataSaver.shouldRecordUsage(true, false))
        assertFalse(DownloadDataSaver.shouldRecordUsage(false, true))
        assertTrue(DownloadDataSaver.shouldRecordUsage(false, false))
    }

    @Test
    fun ledgerRollsOverDayAndMonth() {
        val ledger = UsageLedger(
            dayKey = "2026-12-18", dayBytes = 10 * mb,
            monthKey = "2026-12", monthBytes = 100 * mb,
        )
        // Same day: both counters keep counting.
        val same = DownloadDataSaver.addUsage(
            ledger, 5 * mb, "2026-12-18", "2026-12",
        )
        assertEquals(15 * mb, same.dayBytes)
        assertEquals(105 * mb, same.monthBytes)
        // Next day, same month: day resets, month keeps counting.
        val nextDay = DownloadDataSaver.addUsage(
            ledger, 5 * mb, "2026-12-19", "2026-12",
        )
        assertEquals(5 * mb, nextDay.dayBytes)
        assertEquals(105 * mb, nextDay.monthBytes)
        // Next month: both reset.
        val nextMonth = DownloadDataSaver.addUsage(
            ledger, 5 * mb, "2027-01-01", "2027-01",
        )
        assertEquals(5 * mb, nextMonth.dayBytes)
        assertEquals(5 * mb, nextMonth.monthBytes)
        // Rollover alone (opening Settings on a new day) zeroes
        // the stale day without inventing usage.
        val rolled = DownloadDataSaver.rollover(
            ledger, "2026-12-19", "2026-12",
        )
        assertEquals(0L, rolled.dayBytes)
        assertEquals(100 * mb, rolled.monthBytes)
    }

    @Test
    fun ledgerKeysAndSaturation() {
        assertEquals(
            "2026-12-08", DownloadDataSaver.dayKey(2026, 12, 8),
        )
        assertEquals("2027-01", DownloadDataSaver.monthKey(2027, 1))
        val huge = UsageLedger(
            dayKey = "2026-12-18", dayBytes = Long.MAX_VALUE - 1,
            monthKey = "2026-12", monthBytes = Long.MAX_VALUE - 1,
        )
        val added = DownloadDataSaver.addUsage(
            huge, 100L, "2026-12-18", "2026-12",
        )
        assertEquals(Long.MAX_VALUE, added.dayBytes)
        assertEquals(Long.MAX_VALUE, added.monthBytes)
        // Negative additions never subtract measured usage.
        val unchanged = DownloadDataSaver.addUsage(
            huge, -100L, "2026-12-18", "2026-12",
        )
        assertEquals(Long.MAX_VALUE - 1, unchanged.dayBytes)
    }
}
