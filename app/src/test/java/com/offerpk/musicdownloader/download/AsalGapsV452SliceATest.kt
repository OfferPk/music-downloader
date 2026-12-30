package com.offerpk.musicdownloader.download

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.52 Slice A asal gaps: song Wi-Fi wake loop on
 * validated Wi-Fi (budget/schedule blocker) + schedule
 * wake for a WIFI-stamp held job, podcast stranded
 * stamp Wi-Fi wake, shared ChargingPolicy (FULL
 * unplugged is not charging), usage flush on ON_PAUSE
 * from both engines exactly-once, and background
 * podcast feed check deferring on budget/schedule
 * with manual exempt. Pure rules + source anchors;
 * no Android, no real user data.
 */
class AsalGapsV452SliceATest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
            File("app/src/main/java/com/offerpk/musicdownloader/$rel"),
            File("../app/src/main/java/com/offerpk/musicdownloader/$rel"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $rel")
    }

    private val now = 1_800_000_000_000L

    private fun wifiJob(
        gateOverride: Boolean = false,
    ) = DownloadQueueUx.PendingJob(
        owner = "download",
        url = "https://example.invalid/watch?v=aaaaaaaaaaa",
        gateOverride = gateOverride,
        gateOverrideAtMs = if (gateOverride) now else 0L,
        heldGate = DownloadQueueUx.HeldGate.WIFI,
    )

    // ---- Core 1: song Wi-Fi wake loop ----

    @Test fun songWifiWakeSuppressesOnValidatedWithBlocker() {
        val jobs = listOf(wifiJob())
        // Metered, no Wi-Fi yet: arrival releases, arm
        // even with the budget full (Wi-Fi-unlimited
        // may release both).
        assertTrue(
            GateWakePolicy.songWifiWakeNeeded(
                jobs, now, wifiBlockedNow = true,
                validatedWifiNow = false,
                budgetPausedNow = true,
                scheduleBlockedNow = true,
            ),
        )
        // Captive (unmetered, not validated): bounded
        // re-arm, never suppressed.
        assertTrue(
            GateWakePolicy.songWifiWakeNeeded(
                jobs, now, wifiBlockedNow = true,
                validatedWifiNow = false,
                budgetPausedNow = false,
                scheduleBlockedNow = false,
            ),
        )
        // Validated Wi-Fi + budget blocker: suppress
        // the 60-second loop; boundary wake carries.
        assertFalse(
            GateWakePolicy.songWifiWakeNeeded(
                jobs, now, wifiBlockedNow = false,
                validatedWifiNow = true,
                budgetPausedNow = true,
                scheduleBlockedNow = false,
            ),
        )
        // Validated Wi-Fi + schedule blocker: suppress;
        // schedule wake carries (next test).
        assertFalse(
            GateWakePolicy.songWifiWakeNeeded(
                jobs, now, wifiBlockedNow = false,
                validatedWifiNow = true,
                budgetPausedNow = false,
                scheduleBlockedNow = true,
            ),
        )
        // Validated Wi-Fi, no blocker: bounded
        // backstop still arms (transient hold).
        assertTrue(
            GateWakePolicy.songWifiWakeNeeded(
                jobs, now, wifiBlockedNow = false,
                validatedWifiNow = true,
                budgetPausedNow = false,
                scheduleBlockedNow = false,
            ),
        )
        // Nothing held: never arm.
        assertFalse(
            GateWakePolicy.songWifiWakeNeeded(
                emptyList(), now, wifiBlockedNow = true,
                validatedWifiNow = false,
                budgetPausedNow = false,
                scheduleBlockedNow = false,
            ),
        )
        // Live grant exempts its job throughout.
        assertFalse(
            GateWakePolicy.songWifiWakeNeeded(
                listOf(wifiJob(gateOverride = true)), now,
                wifiBlockedNow = true,
                validatedWifiNow = false,
                budgetPausedNow = false,
                scheduleBlockedNow = false,
            ),
        )
        // Another stamp held while Wi-Fi blocks arms
        // on metered, suppresses on validated+budget.
        val budgetJob = wifiJob().copy(
            heldGate = DownloadQueueUx.HeldGate.BUDGET,
        )
        assertTrue(
            GateWakePolicy.songWifiWakeNeeded(
                listOf(budgetJob), now,
                wifiBlockedNow = true,
                validatedWifiNow = false,
                budgetPausedNow = true,
                scheduleBlockedNow = false,
            ),
        )
        assertFalse(
            GateWakePolicy.songWifiWakeNeeded(
                listOf(budgetJob), now,
                wifiBlockedNow = false,
                validatedWifiNow = true,
                budgetPausedNow = true,
                scheduleBlockedNow = false,
            ),
        )
    }

    @Test fun wifiHeldJobArmsScheduleWakeWhenScheduleHolds() {
        val jobs = listOf(wifiJob())
        fun status(
            decision: ScheduleDecision,
            reason: ScheduleWaitReason?,
        ) = ScheduleStatus(decision, reason, 60)
        // Window / quiet / charging waits arm it.
        for (reason in listOf(
            ScheduleWaitReason.OUTSIDE_WINDOW,
            ScheduleWaitReason.QUIET_HOURS,
            ScheduleWaitReason.WAITING_CHARGING,
            ScheduleWaitReason.NEVER_ALLOWED,
        )) {
            assertTrue(
                GateWakePolicy.wifiHeldNeedsScheduleWake(
                    jobs, now,
                    status(ScheduleDecision.WAIT, reason),
                ),
            )
        }
        // Schedule waiting only for Wi-Fi: the
        // UNMETERED wake already covers arrival.
        assertFalse(
            GateWakePolicy.wifiHeldNeedsScheduleWake(
                jobs, now,
                status(
                    ScheduleDecision.WAIT,
                    ScheduleWaitReason.WAITING_WIFI,
                ),
            ),
        )
        // Schedule open: nothing to wake for.
        assertFalse(
            GateWakePolicy.wifiHeldNeedsScheduleWake(
                jobs, now,
                status(ScheduleDecision.ALLOW, null),
            ),
        )
        // Live grant: job may start, no wake.
        assertFalse(
            GateWakePolicy.wifiHeldNeedsScheduleWake(
                listOf(wifiJob(gateOverride = true)), now,
                status(
                    ScheduleDecision.WAIT,
                    ScheduleWaitReason.OUTSIDE_WINDOW,
                ),
            ),
        )
        // Wiring: worker feeds both truths from one
        // evaluation per kind.
        val worker = source("download/DownloadScheduleWorker.kt")
        assertTrue(worker.contains("songWifiWakeNeeded("))
        assertTrue(worker.contains("wifiHeldNeedsScheduleWake("))
        assertTrue(worker.contains("validatedWifiNow"))
    }

    // ---- Core 2: podcast stranded stamp ----

    @Test fun podcastStrandedStampArmsWifiWake() {
        fun episode(
            status: PodcastDownloadStatus,
            wifiGated: Boolean,
        ) = GateWakePolicy.PodcastWakeEpisode(status, wifiGated)
        // Every queued / gate-waiting stamp that the
        // Wi-Fi gate also blocks arms while metered,
        // budget full or not (arrival may release both).
        for (status in listOf(
            PodcastDownloadStatus.QUEUED,
            PodcastDownloadStatus.WAITING_WIFI,
            PodcastDownloadStatus.WAITING_BUDGET,
            PodcastDownloadStatus.WAITING_SCHEDULE,
        )) {
            assertTrue(
                GateWakePolicy.podcastStrandedWifiWakeNeeded(
                    listOf(episode(status, wifiGated = true)),
                    budgetPausedNow = true,
                    meteredNow = true,
                    scheduleBlockedNow = true,
                ),
            )
        }
        // WAITING_WIFI arms on its stamp alone.
        assertTrue(
            GateWakePolicy.podcastStrandedWifiWakeNeeded(
                listOf(
                    episode(
                        PodcastDownloadStatus.WAITING_WIFI,
                        wifiGated = false,
                    ),
                ),
                budgetPausedNow = false,
                meteredNow = true,
            ),
        )
        // Not Wi-Fi-blocked: schedule/budget/queued
        // stamps alone never arm the Wi-Fi wake.
        for (status in listOf(
            PodcastDownloadStatus.QUEUED,
            PodcastDownloadStatus.WAITING_BUDGET,
            PodcastDownloadStatus.WAITING_SCHEDULE,
        )) {
            assertFalse(
                GateWakePolicy.podcastStrandedWifiWakeNeeded(
                    listOf(episode(status, wifiGated = false)),
                    budgetPausedNow = false,
                    meteredNow = true,
                ),
            )
        }
        // Terminal / active / cap states never arm,
        // even if a stale rule flag rides the row.
        for (status in PodcastDownloadStatus.entries) {
            if (status in listOf(
                    PodcastDownloadStatus.QUEUED,
                    PodcastDownloadStatus.WAITING_WIFI,
                    PodcastDownloadStatus.WAITING_BUDGET,
                    PodcastDownloadStatus.WAITING_SCHEDULE,
                )
            ) {
                continue
            }
            assertFalse(
                GateWakePolicy.podcastStrandedWifiWakeNeeded(
                    listOf(episode(status, wifiGated = true)),
                    budgetPausedNow = false,
                    meteredNow = true,
                ),
            )
        }
    }

    @Test fun podcastValidatedSuppressionKept() {
        val waiting = listOf(
            GateWakePolicy.PodcastWakeEpisode(
                PodcastDownloadStatus.WAITING_WIFI,
                wifiGated = false,
            ),
        )
        // Validated Wi-Fi + budget pause: suppressed,
        // boundary wake carries (v4.51 rule kept).
        assertFalse(
            GateWakePolicy.podcastStrandedWifiWakeNeeded(
                waiting, budgetPausedNow = true,
                meteredNow = false,
            ),
        )
        // Validated Wi-Fi + schedule wait: suppressed,
        // schedule wake carries.
        assertFalse(
            GateWakePolicy.podcastStrandedWifiWakeNeeded(
                waiting, budgetPausedNow = false,
                meteredNow = false,
                scheduleBlockedNow = true,
            ),
        )
        // Validated Wi-Fi, no blocker: backstop arms.
        assertTrue(
            GateWakePolicy.podcastStrandedWifiWakeNeeded(
                waiting, budgetPausedNow = false,
                meteredNow = false,
            ),
        )
        // The v4.51 status-only rule agrees.
        assertFalse(
            GateWakePolicy.podcastWifiWakeNeeded(
                listOf(PodcastDownloadStatus.WAITING_WIFI),
                budgetPausedNow = false,
                meteredNow = false,
                scheduleBlockedNow = true,
            ),
        )
        // Wiring: manager exposes wake states, worker
        // ORs the stranded term, queue path syncs.
        val manager = source("download/PodcastDownloadManager.kt")
        assertTrue(manager.contains("fun episodeWakeStates("))
        assertTrue(
            manager.contains("podcastStrandedWifiWakeNeeded("),
        )
        val worker = source("download/DownloadScheduleWorker.kt")
        assertTrue(
            worker.contains("podcastStrandedWifiWakeNeeded("),
        )
        assertTrue(worker.contains("episodeWakeStates("))
    }

    // ---- Core 9: shared ChargingPolicy ----

    @Test fun chargingNeedsPluggedAndChargingOrFull() {
        // Plugged (AC/USB/wireless/dock) + charging/full.
        for (plugged in listOf(1, 2, 4, 8)) {
            assertTrue(
                ChargingPolicy.isCharging(
                    plugged, ChargingPolicy.STATUS_CHARGING,
                ),
            )
            assertTrue(
                ChargingPolicy.isCharging(
                    plugged, ChargingPolicy.STATUS_FULL,
                ),
            )
        }
        // FULL (or charging) unplugged is NOT charging.
        assertFalse(
            ChargingPolicy.isCharging(
                0, ChargingPolicy.STATUS_FULL,
            ),
        )
        assertFalse(
            ChargingPolicy.isCharging(
                0, ChargingPolicy.STATUS_CHARGING,
            ),
        )
        // Plugged but discharging / not charging /
        // unknown / unreadable: not charging.
        for (status in listOf(1, 3, 4, -1)) {
            assertFalse(ChargingPolicy.isCharging(1, status))
            assertFalse(ChargingPolicy.isCharging(0, status))
        }
        // Constants mirror BatteryManager.
        assertEquals(2, ChargingPolicy.STATUS_CHARGING)
        assertEquals(5, ChargingPolicy.STATUS_FULL)
    }

    @Test fun allFiveChargingCopiesUseSharedPolicy() {
        val copies = listOf(
            "download/DownloadEngine.kt",
            "download/DownloadScheduleWorker.kt",
            "update/UpdateViewModel.kt",
            "download/PodcastSubscriptionManager.kt",
            "ui/NetworkBackupSection.kt",
        )
        for (rel in copies) {
            val text = source(rel)
            assertTrue(rel, text.contains("ChargingPolicy.isCharging("))
            assertTrue(rel, text.contains("EXTRA_PLUGGED"))
            // No copy keeps its own status-only rule.
            assertFalse(
                rel,
                text.contains("BATTERY_STATUS_CHARGING"),
            )
            assertFalse(
                rel,
                text.contains("BATTERY_STATUS_FULL"),
            )
        }
    }

    // ---- Enh 1: usage flush on ON_PAUSE, both engines ----

    @Test fun usageFlushOnPauseBothEnginesExactlyOnce() {
        // Exactly-once is the accumulator drain: first
        // flush writes the buckets, second writes none.
        val acc = UsageAccumulator()
        acc.add(500L, 0L, "2026-12-30", "2026-12")
        assertEquals(500L, acc.flush().sumOf { it.bytes })
        assertTrue(acc.flush().isEmpty())
        // Wiring: ON_PAUSE flushes the download engine
        // and (inside onAppPaused) the updater, each
        // through its committing terminal flush.
        val main = source("MainActivity.kt")
        val pause = main.substringAfter(
            "Lifecycle.Event.ON_PAUSE",
        ).substringBefore("UpdateDialog(")
        assertTrue(pause.contains("flushUsageAccumulator()"))
        assertTrue(pause.contains("updateViewModel.onAppPaused()"))
        val vm = source("update/UpdateViewModel.kt")
        val onPaused = vm.substringAfter("fun onAppPaused()")
            .substringBefore("fun onAppResumed()")
        assertTrue(onPaused.contains("flushUpdateUsage()"))
        val engine = source("download/DownloadEngine.kt")
        val flushAcc = engine.substringAfter(
            "fun flushUsageAccumulator()",
        ).substringBefore("fun resetUsageTracker(")
        assertTrue(flushAcc.contains("commit = true"))
    }

    // ---- Enh 2: background feed check defers ----

    @Test fun backgroundFeedCheckDefersBudgetAndSchedule() {
        assertTrue(
            PodcastSubscriptionPlanner
                .backgroundFeedCheckDeferred(
                    budgetPaused = true,
                    scheduleBlocked = false,
                ),
        )
        assertTrue(
            PodcastSubscriptionPlanner
                .backgroundFeedCheckDeferred(
                    budgetPaused = false,
                    scheduleBlocked = true,
                ),
        )
        assertTrue(
            PodcastSubscriptionPlanner
                .backgroundFeedCheckDeferred(
                    budgetPaused = true,
                    scheduleBlocked = true,
                ),
        )
        assertFalse(
            PodcastSubscriptionPlanner
                .backgroundFeedCheckDeferred(
                    budgetPaused = false,
                    scheduleBlocked = false,
                ),
        )
        // Wiring: background path asks before checking,
        // defers without recording (no failure, no
        // save/stamp), manual paths never ask.
        val manager =
            source("download/PodcastSubscriptionManager.kt")
        val background = manager.substringAfter(
            "suspend fun checkDueNow()",
        ).substringBefore("private fun scheduleFailedRetry()")
        assertTrue(
            background.contains("backgroundFeedCheckDeferred("),
        )
        assertTrue(
            background.indexOf("backgroundFeedCheckDeferred(") <
                background.indexOf("checkUrls(allowed"),
        )
        val defer = background.substringAfter(
            "backgroundFeedCheckDeferred(",
        ).substringBefore("// Background check honours")
        assertTrue(defer.contains("scheduleFailedRetry()"))
        assertTrue(defer.contains("return"))
        assertFalse(defer.contains("recordFailure"))
        assertFalse(defer.contains("save("))
        val manual = manager.substringAfter(
            "suspend fun checkNow()",
        ).substringBefore("suspend fun checkDueNow()")
        assertFalse(manual.contains("backgroundFeedCheckDeferred("))
        val manualOne = manager.substringAfter(
            "suspend fun checkOneNow(",
        ).substringBefore("private suspend fun checkUrls(")
        assertFalse(
            manualOne.contains("backgroundFeedCheckDeferred("),
        )
    }
}
