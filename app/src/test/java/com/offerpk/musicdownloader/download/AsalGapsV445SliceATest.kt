package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.45 Slice A: Wi-Fi wake, budget-boundary wake,
 * auto-retry backoff persistence and per-job held drain.
 * Pure policy/codec truth; the Android wake wiring only
 * enqueues what these decisions say.
 */
class AsalGapsV445SliceATest {

    private val now = 1_800_000_000_000L

    private fun job(
        heldGate: DownloadQueueUx.HeldGate? = null,
        wifiOnly: Boolean = false,
        grantAtMs: Long = 0L,
        retryAtMs: Long = 0L,
        retryCount: Int = 0,
        category: ContentCategory? = ContentCategory.NAAT,
    ) = DownloadQueueUx.PendingJob(
        owner = "youtube",
        url = "https://www.youtube.com/watch?v=abc123XYZ_-",
        category = category,
        heldGate = heldGate,
        wifiOnly = wifiOnly,
        gateOverride = grantAtMs > 0L,
        gateOverrideAtMs = grantAtMs,
        retryAtMs = retryAtMs,
        retryCount = retryCount,
    )

    // ---- Core 1: Wi-Fi wake need ----

    @Test
    fun wifiStampJobNeedsWifiWake() {
        assertTrue(
            GateWakePolicy.needsWifiWake(
                listOf(
                    job(
                        heldGate =
                            DownloadQueueUx.HeldGate.WIFI,
                    ),
                ),
                now,
            ),
        )
        // Per-job Wi-Fi-only saved behind another job.
        assertTrue(
            GateWakePolicy.needsWifiWake(
                listOf(job(wifiOnly = true)),
                now,
            ),
        )
    }

    @Test
    fun liveGrantIsExemptFromWifiWake() {
        val granted = job(
            heldGate = DownloadQueueUx.HeldGate.WIFI,
            grantAtMs = now - 1_000L,
        )
        assertFalse(
            GateWakePolicy.needsWifiWake(
                listOf(granted), now,
            ),
        )
        // Expired grant: gated again, wake needed.
        val expired = job(
            heldGate = DownloadQueueUx.HeldGate.WIFI,
            grantAtMs = now -
                DownloadQueueUx.GATE_OVERRIDE_TTL_MS - 1L,
        )
        assertTrue(
            GateWakePolicy.needsWifiWake(
                listOf(expired), now,
            ),
        )
    }

    @Test
    fun budgetOrScheduleStampAloneNeedsNoWifiWake() {
        assertFalse(
            GateWakePolicy.needsWifiWake(
                listOf(
                    job(
                        heldGate =
                            DownloadQueueUx.HeldGate.BUDGET,
                    ),
                    job(
                        heldGate =
                            DownloadQueueUx.HeldGate.SCHEDULE,
                    ),
                    job(),
                ),
                now,
            ),
        )
    }

    @Test
    fun captiveWifiReArmsBoundedNeverLoops() {
        // No unmetered yet: constraint itself waits.
        assertEquals(
            0L,
            GateWakePolicy.wifiWakeDelaySeconds(
                unmeteredPresent = false,
                validated = false,
            ),
        )
        // Captive: constraint already satisfied, so the
        // wake must wait bounded instead of refiring.
        assertEquals(
            900L,
            GateWakePolicy.wifiWakeDelaySeconds(
                unmeteredPresent = true,
                validated = false,
            ),
        )
        // Validated already: bounded backstop only.
        assertEquals(
            60L,
            GateWakePolicy.wifiWakeDelaySeconds(
                unmeteredPresent = true,
                validated = true,
            ),
        )
    }

    @Test
    fun updaterWakeOnlyWhileGateParked() {
        assertTrue(
            GateWakePolicy.updaterWakeNeeded(
                gateParked = true,
                hasPendingRecord = true,
            ),
        )
        // Later dismiss clears the park: no arm.
        assertFalse(
            GateWakePolicy.updaterWakeNeeded(
                gateParked = false,
                hasPendingRecord = true,
            ),
        )
        assertFalse(
            GateWakePolicy.updaterWakeNeeded(
                gateParked = true,
                hasPendingRecord = false,
            ),
        )
    }

    // ---- Core 2: budget boundary wake ----

    private fun cal(
        tz: TimeZone,
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
    ): Long = Calendar.getInstance(tz).apply {
        set(year, month - 1, day, hour, minute, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    @Test
    fun dailyPauseWakesAtMidnightPlus5s() {
        val tz = TimeZone.getTimeZone("Asia/Karachi")
        val at = cal(tz, 2026, 12, 29, 20, 0)
        val delay = GateWakePolicy.budgetBoundaryDelayMs(
            at, tz, dailyFull = true, monthlyFull = false,
        )!!
        assertEquals(
            cal(tz, 2026, 12, 30, 0, 0) - at + 5_000L,
            delay,
        )
    }

    @Test
    fun monthlyPauseWakesAtMonthStartNotDailyLoop() {
        val tz = TimeZone.getTimeZone("Asia/Karachi")
        val at = cal(tz, 2026, 12, 29, 20, 0)
        // Both full: month-start releases both; a
        // midnight wake would still find PAUSE daily.
        val delay = GateWakePolicy.budgetBoundaryDelayMs(
            at, tz, dailyFull = true, monthlyFull = true,
        )!!
        assertEquals(
            cal(tz, 2027, 1, 1, 0, 0) - at + 5_000L,
            delay,
        )
        // Still PAUSE after a wake near month end:
        // next correct boundary is still month-start.
        val later = cal(tz, 2026, 12, 31, 23, 0)
        assertEquals(
            cal(tz, 2027, 1, 1, 0, 0) - later + 5_000L,
            GateWakePolicy.budgetBoundaryDelayMs(
                later, tz,
                dailyFull = false, monthlyFull = true,
            ),
        )
    }

    @Test
    fun noFullBudgetNoBoundaryWake() {
        assertNull(
            GateWakePolicy.budgetBoundaryDelayMs(
                now, TimeZone.getTimeZone("UTC"),
                dailyFull = false, monthlyFull = false,
            ),
        )
    }

    @Test
    fun fullBudgetsOnlyOnPauseAtLimit() {
        val pause = BudgetStatus(
            BudgetDecision.PAUSE, BudgetScope.BOTH,
            dailyUsedBytes = 100L,
            monthlyUsedBytes = 50L,
            dailyBudgetBytes = 100L,
            monthlyBudgetBytes = 100L,
        )
        assertEquals(
            true to false, GateWakePolicy.fullBudgets(pause),
        )
        // WARN scope names a budget; it is not full.
        val warn = pause.copy(
            decision = BudgetDecision.WARN,
            dailyUsedBytes = 80L,
        )
        assertEquals(
            false to false, GateWakePolicy.fullBudgets(warn),
        )
        val allow = pause.copy(
            decision = BudgetDecision.ALLOW,
        )
        assertEquals(
            false to false, GateWakePolicy.fullBudgets(allow),
        )
    }

    @Test
    fun budgetStampNeedsWakeGrantExempt() {
        assertTrue(
            GateWakePolicy.needsBudgetWake(
                listOf(
                    job(
                        heldGate =
                            DownloadQueueUx.HeldGate.BUDGET,
                    ),
                ),
                now,
            ),
        )
        assertFalse(
            GateWakePolicy.needsBudgetWake(
                listOf(
                    job(
                        heldGate =
                            DownloadQueueUx.HeldGate.BUDGET,
                        grantAtMs = now - 1_000L,
                    ),
                ),
                now,
            ),
        )
    }

    // ---- Core 3: auto-retry backoff persist ----

    @Test
    fun retryTruthRoundTripsV7CategoryKept() {
        val saved = job(
            retryAtMs = now + 60_000L, retryCount = 2,
        )
        val encoded = DownloadQueueUx.encodePending(
            listOf(saved),
        )
        assertTrue(encoded.startsWith("v7|"))
        val decoded = DownloadQueueUx.decodePending(encoded)
        assertEquals(1, decoded.size)
        assertEquals(now + 60_000L, decoded[0].retryAtMs)
        assertEquals(2, decoded[0].retryCount)
        // Naat stays Naat — categories never mix.
        assertEquals(ContentCategory.NAAT, decoded[0].category)
    }

    @Test
    fun oldLinesDecodeWithNoRetryTruth() {
        val legacy = listOf(
            "youtube|NAAT|https://youtu.be/abc123XYZ_-",
            "v6|youtube|QAWWALI||0|0|WIFI|123|0|||0|" +
                "https://youtu.be/abc123XYZ_-",
            "v4|facebook|SONGS||0|0|BUDGET|123|" +
                "https://facebook.com/watch/?v=1",
        )
        val decoded = DownloadQueueUx.decodePending(
            legacy.joinToString("\n"),
        )
        assertEquals(3, decoded.size)
        decoded.forEach {
            assertEquals(0L, it.retryAtMs)
            assertEquals(0, it.retryCount)
        }
        assertEquals(
            ContentCategory.QAWWALI, decoded[1].category,
        )
    }

    @Test
    fun plainJobLineStaysByteIdentical() {
        val plain = job(category = ContentCategory.SONGS)
        val encoded = DownloadQueueUx.encodePending(
            listOf(plain),
        )
        assertFalse(encoded.startsWith("v7|"))
        assertEquals(
            "youtube|SONGS|" +
                "https://www.youtube.com/watch?v=abc123XYZ_-",
            encoded,
        )
    }

    @Test
    fun mergeNeverResetsSpentRetryCount() {
        val timer = job(retryAtMs = now + 5_000L, retryCount = 2)
        val plainCopy = job()
        val merged = DownloadQueueUx.mergePendingCopies(
            plainCopy, timer,
        )
        assertEquals(2, merged.retryCount)
        assertEquals(now + 5_000L, merged.retryAtMs)
        // Further-along run wins over a stale timer.
        val queuedAttempt = job(retryCount = 3)
        val merged2 = DownloadQueueUx.mergePendingCopies(
            timer, queuedAttempt,
        )
        assertEquals(3, merged2.retryCount)
        assertEquals(0L, merged2.retryAtMs)
    }

    @Test
    fun restoreFutureBackoffRearmsTimerWhenOn() {
        val saved = job(retryAtMs = now + 60_000L, retryCount = 1)
        assertEquals(
            DownloadQueueUx.RetryRestoreAction.TIMER,
            DownloadQueueUx.retryRestoreAction(
                saved, now, autoRetryOn = true,
            ),
        )
        // Third retry still pending: timer, cap intact.
        assertEquals(
            DownloadQueueUx.RetryRestoreAction.TIMER,
            DownloadQueueUx.retryRestoreAction(
                job(retryAtMs = now + 60_000L, retryCount = 3),
                now, autoRetryOn = true,
            ),
        )
    }

    @Test
    fun restoreFutureBackoffOffIsFailedHistoryOnly() {
        val saved = job(retryAtMs = now + 60_000L, retryCount = 1)
        assertEquals(
            DownloadQueueUx.RetryRestoreAction.FAILED_HISTORY,
            DownloadQueueUx.retryRestoreAction(
                saved, now, autoRetryOn = false,
            ),
        )
    }

    @Test
    fun restoreElapsedBackoffSubmitsCountCarried() {
        val saved = job(retryAtMs = now - 1L, retryCount = 2)
        assertEquals(
            DownloadQueueUx.RetryRestoreAction.SUBMIT_NOW,
            DownloadQueueUx.retryRestoreAction(
                saved, now, autoRetryOn = true,
            ),
        )
        // Even with the toggle off, an elapsed backoff
        // is a plain saved job again.
        assertEquals(
            DownloadQueueUx.RetryRestoreAction.SUBMIT_NOW,
            DownloadQueueUx.retryRestoreAction(
                saved, now, autoRetryOn = false,
            ),
        )
        // No backoff at all: plain submit.
        assertEquals(
            DownloadQueueUx.RetryRestoreAction.SUBMIT_NOW,
            DownloadQueueUx.retryRestoreAction(
                job(retryCount = 2), now, autoRetryOn = false,
            ),
        )
    }

    @Test
    fun restoreCorruptBackoffNeverAutoStarts() {
        // Past the cap of 3.
        assertEquals(
            DownloadQueueUx.RetryRestoreAction.FAILED_HISTORY,
            DownloadQueueUx.retryRestoreAction(
                job(retryAtMs = now + 60_000L, retryCount = 4),
                now, autoRetryOn = true,
            ),
        )
        // Fire time absurdly far out: corrupt clock.
        assertEquals(
            DownloadQueueUx.RetryRestoreAction.FAILED_HISTORY,
            DownloadQueueUx.retryRestoreAction(
                job(
                    retryAtMs = now +
                        DownloadQueueUx.MAX_RETRY_WAIT_MS + 1L,
                    retryCount = 1,
                ),
                now, autoRetryOn = true,
            ),
        )
        // A live explicit grant is the user's override.
        assertEquals(
            DownloadQueueUx.RetryRestoreAction.SUBMIT_NOW,
            DownloadQueueUx.retryRestoreAction(
                job(retryAtMs = now + 60_000L, retryCount = 1),
                now, autoRetryOn = false,
                hasLiveGrant = true,
            ),
        )
    }

    // ---- Core 4: held drain per-job ----

    @Test
    fun drainClosedGateSkipsNoGrantKeepsLine() {
        assertEquals(
            GateWakePolicy.HeldDrainDecision.SKIP_KEEP,
            GateWakePolicy.heldDrainDecision(
                gatesOpen = false, carryGrant = false,
                wifiOnly = false, metered = true,
            ),
        )
    }

    @Test
    fun drainClosedGateSubmitsLiveGrantOnly() {
        assertEquals(
            GateWakePolicy.HeldDrainDecision.SUBMIT,
            GateWakePolicy.heldDrainDecision(
                gatesOpen = false, carryGrant = true,
                wifiOnly = true, metered = true,
            ),
        )
    }

    @Test
    fun drainOpenGateSubmitsPlainJob() {
        assertEquals(
            GateWakePolicy.HeldDrainDecision.SUBMIT,
            GateWakePolicy.heldDrainDecision(
                gatesOpen = true, carryGrant = false,
                wifiOnly = false, metered = true,
            ),
        )
        // Own Wi-Fi-only flag still holds on metered.
        assertEquals(
            GateWakePolicy.HeldDrainDecision.SKIP_KEEP,
            GateWakePolicy.heldDrainDecision(
                gatesOpen = true, carryGrant = false,
                wifiOnly = true, metered = true,
            ),
        )
        assertEquals(
            GateWakePolicy.HeldDrainDecision.SUBMIT,
            GateWakePolicy.heldDrainDecision(
                gatesOpen = true, carryGrant = false,
                wifiOnly = true, metered = false,
            ),
        )
    }

    @Test
    fun drainNeverShortensRunningBackoff() {
        assertEquals(
            GateWakePolicy.HeldDrainDecision.SKIP_KEEP,
            GateWakePolicy.heldDrainDecision(
                gatesOpen = true, carryGrant = false,
                wifiOnly = false, metered = false,
                retryAtMs = now + 60_000L, nowMs = now,
            ),
        )
        // Elapsed backoff drains normally.
        assertEquals(
            GateWakePolicy.HeldDrainDecision.SUBMIT,
            GateWakePolicy.heldDrainDecision(
                gatesOpen = true, carryGrant = false,
                wifiOnly = false, metered = false,
                retryAtMs = now - 1L, nowMs = now,
            ),
        )
    }

    @Test
    fun anyUngrantedHeldJobIgnoresPlainMirrorLines() {
        assertFalse(
            GateWakePolicy.anyUngrantedHeldJob(
                listOf(job()), now,
            ),
        )
        assertTrue(
            GateWakePolicy.anyUngrantedHeldJob(
                listOf(
                    job(
                        heldGate =
                            DownloadQueueUx.HeldGate.SCHEDULE,
                    ),
                ),
                now,
            ),
        )
        assertFalse(
            GateWakePolicy.anyUngrantedHeldJob(
                listOf(
                    job(
                        heldGate =
                            DownloadQueueUx.HeldGate.SCHEDULE,
                        grantAtMs = now - 1_000L,
                    ),
                ),
                now,
            ),
        )
    }
}
