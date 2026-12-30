package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.update.UpdateDownloadPolicy
import com.offerpk.musicdownloader.update.UpdateLogic
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.51 Slice A asal gaps: podcast WAITING_WIFI
 * process-death wake, updater install-aware space,
 * usage gate truth (buffered pending + day
 * attribution + terminal commit), shared-audio
 * storage floor, updater auto-check gate, and
 * maintenance schedule gate. Pure rules + source
 * anchors; no Android, no real user data.
 */
class AsalGapsV451SliceATest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
            File("app/src/main/java/com/offerpk/musicdownloader/$rel"),
            File("../app/src/main/java/com/offerpk/musicdownloader/$rel"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $rel")
    }

    private fun resSource(rel: String): String {
        val candidates = listOf(
            File("src/main/res/$rel"),
            File("app/src/main/res/$rel"),
            File("../app/src/main/res/$rel"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing res $rel")
    }

    // ---- Core 1: podcast WAITING_WIFI wake ----

    @Test fun podcastWifiWakeArmsForWaitingEpisode() {
        val waiting = listOf(
            PodcastDownloadStatus.DOWNLOADED,
            PodcastDownloadStatus.WAITING_WIFI,
        )
        assertTrue(GateWakePolicy.hasWifiWaitingEpisode(waiting))
        // Metered, budget fine: Wi-Fi arrival releases.
        assertTrue(
            GateWakePolicy.podcastWifiWakeNeeded(
                waiting, budgetPausedNow = false,
                meteredNow = true,
            ),
        )
        // Metered AND budget full: Wi-Fi may release
        // both (Wi-Fi-unlimited), so still arm.
        assertTrue(
            GateWakePolicy.podcastWifiWakeNeeded(
                waiting, budgetPausedNow = true,
                meteredNow = true,
            ),
        )
        // Validated Wi-Fi, budget fine: bounded
        // backstop arm (engine-not-ready / storage).
        assertTrue(
            GateWakePolicy.podcastWifiWakeNeeded(
                waiting, budgetPausedNow = false,
                meteredNow = false,
            ),
        )
    }

    @Test fun podcastWifiWakeSuppressedWhenBudgetIsBlocker() {
        val waiting = listOf(PodcastDownloadStatus.WAITING_WIFI)
        // Validated Wi-Fi already here, budget still
        // pauses: no 60-second backstop loop; the
        // boundary wake carries the episode instead.
        assertFalse(
            GateWakePolicy.podcastWifiWakeNeeded(
                waiting, budgetPausedNow = true,
                meteredNow = false,
            ),
        )
        // No Wi-Fi-waiting episode: never arm.
        for (status in PodcastDownloadStatus.entries) {
            if (status == PodcastDownloadStatus.WAITING_WIFI) {
                continue
            }
            assertFalse(
                GateWakePolicy.podcastWifiWakeNeeded(
                    listOf(status), budgetPausedNow = false,
                    meteredNow = true,
                ),
            )
        }
        assertFalse(
            GateWakePolicy.podcastWifiWakeNeeded(
                emptyList(), budgetPausedNow = false,
                meteredNow = true,
            ),
        )
    }

    @Test fun podcastWifiWakeWiringSyncsOnQueueAndPark() {
        val manager = source("download/PodcastDownloadManager.kt")
        assertTrue(manager.contains("fun hasWifiWaitingEpisode()"))
        // Queue path syncs when Wi-Fi-held.
        val queue = manager.substringAfter(
            "fun queueEpisodeDownload(",
        ).substringBefore("fun moveQueuedEpisodeToFront(")
        assertTrue(queue.contains("hasWifiWaitingEpisode()"))
        assertTrue(queue.contains("syncGateWakes()"))
        // Park path syncs after pauseForWifi.
        val park = manager.substringAfter(
            "fun pauseActiveIfMetered()",
        ).substringBefore("private fun cancelParkConfirm()")
        assertTrue(park.contains("pauseForWifi("))
        assertTrue(
            park.indexOf("syncGateWakes()") >
                park.indexOf("pauseForWifi("),
        )
        // Worker ORs the podcast term into the Wi-Fi
        // wake and the boundary wake.
        val worker = source("download/DownloadScheduleWorker.kt")
        // v4.52: worker ORs the stranded-stamp
        // superset of this rule.
        assertTrue(
            worker.contains("podcastStrandedWifiWakeNeeded("),
        )
        assertTrue(worker.contains("hasWifiWaitingEpisode()"))
        // Wake pokes the queue, which re-checks gates
        // (nextToDownload), never bypasses them.
        assertTrue(manager.contains("fun refreshEpisodeQueue()"))
        assertTrue(manager.contains("nextToDownload("))
    }

    // ---- Core 2: updater install-aware space ----

    @Test fun hasSpaceForCountsInstallCopy() {
        val mb = 1024L * 1024L
        val apk = 71L * mb
        val remaining = 31L * mb
        val margin = UpdateDownloadPolicy.SPACE_MARGIN_BYTES
        // Remainder alone fits, remainder + install
        // copy does not: the old check said fine.
        assertTrue(
            UpdateDownloadPolicy.hasSpaceFor(
                remaining + margin, remaining,
            ),
        )
        assertFalse(
            UpdateDownloadPolicy.hasSpaceFor(
                remaining + margin, remaining, apk,
            ),
        )
        // Exactly remainder + copy + margin fits.
        assertTrue(
            UpdateDownloadPolicy.hasSpaceFor(
                remaining + apk + margin, remaining, apk,
            ),
        )
        assertFalse(
            UpdateDownloadPolicy.hasSpaceFor(
                remaining + apk + margin - 1L,
                remaining, apk,
            ),
        )
        // Complete .part: rename case preserved even
        // on a full disk.
        assertTrue(
            UpdateDownloadPolicy.hasSpaceFor(0L, 0L, apk),
        )
        // Unknown space (MAX) never blocks.
        assertTrue(
            UpdateDownloadPolicy.hasSpaceFor(
                Long.MAX_VALUE, remaining, apk,
            ),
        )
        // Overflow saturates, never reads as plenty.
        assertFalse(
            UpdateDownloadPolicy.hasSpaceFor(
                Long.MAX_VALUE - 1L,
                Long.MAX_VALUE - 1L, apk,
            ),
        )
        assertEquals(
            remaining + apk,
            UpdateDownloadPolicy.spaceNeededBytes(
                remaining, apk,
            ),
        )
        assertEquals(
            0L,
            UpdateDownloadPolicy.spaceNeededBytes(0L, apk),
        )
    }

    @Test fun spaceStartDecisionAutoParksManualProceeds() {
        val mb = 1024L * 1024L
        val apk = 71L * mb
        val remaining = 31L * mb
        val tight = remaining + apk // no margin room
        assertEquals(
            UpdateDownloadPolicy.SpaceStartDecision.PARK_AUTO,
            UpdateDownloadPolicy.spaceStartDecision(
                tight, remaining, apk, manualTap = false,
            ),
        )
        // Chief saw the warning and tapped: not blocked.
        assertEquals(
            UpdateDownloadPolicy.SpaceStartDecision
                .START_MANUAL_WARNED,
            UpdateDownloadPolicy.spaceStartDecision(
                tight, remaining, apk, manualTap = true,
            ),
        )
        val roomy = remaining + apk +
            UpdateDownloadPolicy.SPACE_MARGIN_BYTES
        assertEquals(
            UpdateDownloadPolicy.SpaceStartDecision.START,
            UpdateDownloadPolicy.spaceStartDecision(
                roomy, remaining, apk, manualTap = false,
            ),
        )
        assertEquals(
            UpdateDownloadPolicy.SpaceStartDecision.START,
            UpdateDownloadPolicy.spaceStartDecision(
                roomy, remaining, apk, manualTap = true,
            ),
        )
        // Complete .part starts either way.
        assertEquals(
            UpdateDownloadPolicy.SpaceStartDecision.START,
            UpdateDownloadPolicy.spaceStartDecision(
                0L, 0L, apk, manualTap = false,
            ),
        )
    }

    @Test fun sizeWarningQuotesInstallAwareNeed() {
        val mb = 1024L * 1024L
        val warning = UpdateLogic.sizeWarning(
            apkSizeBytes = 71L * mb,
            alreadyHaveBytes = 40L * mb,
            freeBytes = 50L * mb,
            metered = false,
            wifiOnlyDownloads = false,
        )
        assertEquals(31L * mb, warning.remainingBytes)
        assertEquals(102L * mb, warning.neededBytes)
        // 50 MB free holds the 31 MB remainder but not
        // remainder + install copy: warns now.
        assertTrue(warning.lowSpace)
        val complete = UpdateLogic.sizeWarning(
            apkSizeBytes = 71L * mb,
            alreadyHaveBytes = 71L * mb,
            freeBytes = 0L,
            metered = false,
            wifiOnlyDownloads = false,
        )
        assertFalse(complete.lowSpace)
        assertEquals(0L, complete.neededBytes)
        // Wiring: dialog quotes neededBytes, VM parks
        // auto and never blocks the manual tap.
        val dialog = source("ui/UpdateDialog.kt")
        assertTrue(dialog.contains("warning.neededBytes"))
        val vm = source("update/UpdateViewModel.kt")
        assertTrue(vm.contains("spaceStartDecision("))
        assertTrue(vm.contains("PARK_AUTO"))
        // EN/UR warning names the install copy.
        assertTrue(
            resSource("values/strings.xml")
                .contains("install copy"),
        )
        assertTrue(
            resSource("values-ur/strings.xml")
                .contains("انسٹال نقل"),
        )
    }

    // ---- Core 3: usage gate truth ----

    @Test fun accumulatorBucketsKeepSpendDay() {
        val acc = UsageAccumulator()
        // Yesterday evening + after midnight, one buffer.
        acc.add(100L, 0L, "2026-12-29", "2026-12")
        acc.add(50L, 10L, "2026-12-30", "2026-12")
        // Pending attribution: today sees only today's
        // 50; this month sees both.
        assertEquals(
            50L to 150L,
            acc.pendingFor("2026-12-30", "2026-12"),
        )
        val buckets = acc.flush()
        assertEquals(2, buckets.size)
        assertEquals(
            100L,
            buckets.first { it.dayKey == "2026-12-29" }.bytes,
        )
        assertEquals(
            50L,
            buckets.first { it.dayKey == "2026-12-30" }.bytes,
        )
        assertTrue(acc.flush().isEmpty())
        // Last month's bucket counts toward neither.
        val old = UsageAccumulator()
        old.add(70L, 0L, "2026-11-30", "2026-11")
        assertEquals(
            0L to 0L,
            old.pendingFor("2026-12-01", "2026-12"),
        )
        // Future-dated bucket (clock moved back) counts
        // as today, never dropped.
        val future = UsageAccumulator()
        future.add(70L, 0L, "2026-12-31", "2026-12")
        assertEquals(
            70L to 70L,
            future.pendingFor("2026-12-30", "2026-12"),
        )
    }

    @Test fun attributedLedgerChargesSpendPeriod() {
        val ledger = UsageLedger(
            dayKey = "2026-12-30", dayBytes = 1_000L,
            monthKey = "2026-12", monthBytes = 5_000L,
        )
        // Yesterday's bucket flushed today: month only.
        val yesterday = DownloadDataSaver.addUsageAttributed(
            ledger, 100L,
            bucketDayKey = "2026-12-29",
            bucketMonthKey = "2026-12",
            todayKey = "2026-12-30",
            thisMonthKey = "2026-12",
        )
        assertEquals(1_000L, yesterday.dayBytes)
        assertEquals(5_100L, yesterday.monthBytes)
        // Last month's bucket: neither counter.
        val lastMonth = DownloadDataSaver.addUsageAttributed(
            ledger, 100L,
            bucketDayKey = "2026-11-30",
            bucketMonthKey = "2026-11",
            todayKey = "2026-12-30",
            thisMonthKey = "2026-12",
        )
        assertEquals(1_000L, lastMonth.dayBytes)
        assertEquals(5_000L, lastMonth.monthBytes)
        // Today's bucket: both.
        val today = DownloadDataSaver.addUsageAttributed(
            ledger, 100L,
            bucketDayKey = "2026-12-30",
            bucketMonthKey = "2026-12",
            todayKey = "2026-12-30",
            thisMonthKey = "2026-12",
        )
        assertEquals(1_100L, today.dayBytes)
        assertEquals(5_100L, today.monthBytes)
        // Rollover first: stale ledger, yesterday's
        // bucket, new month — nothing re-charged.
        val rolled = DownloadDataSaver.addUsageAttributed(
            UsageLedger(
                dayKey = "2026-11-30", dayBytes = 9_000L,
                monthKey = "2026-11", monthBytes = 90_000L,
            ),
            100L,
            bucketDayKey = "2026-11-30",
            bucketMonthKey = "2026-11",
            todayKey = "2026-12-01",
            thisMonthKey = "2026-12",
        )
        assertEquals(0L, rolled.dayBytes)
        assertEquals(0L, rolled.monthBytes)
    }

    @Test fun pendingRegistryCombinesBothAccumulators() {
        val download = UsageAccumulator()
        val updater = UsageAccumulator()
        PendingUsageRegistry.register(download)
        PendingUsageRegistry.register(updater)
        try {
            download.add(300L, 0L, "2026-12-30", "2026-12")
            updater.add(200L, 0L, "2026-12-30", "2026-12")
            updater.add(40L, 1L, "2026-12-29", "2026-12")
            assertEquals(
                500L to 540L,
                PendingUsageRegistry.pendingFor(
                    "2026-12-30", "2026-12",
                ),
            )
            // Gate truth: ledger + pending crosses a
            // 1_400-byte daily budget the ledger alone
            // (1_000) had not reached.
            val usage = DownloadDataSaver.withPending(
                UsageLedger(
                    dayKey = "2026-12-30", dayBytes = 1_000L,
                    monthKey = "2026-12", monthBytes = 1_000L,
                ),
                pendingDayBytes = 500L,
                pendingMonthBytes = 540L,
            )
            assertEquals(1_500L, usage.dayBytes)
            assertEquals(1_540L, usage.monthBytes)
        } finally {
            PendingUsageRegistry.unregister(download)
            PendingUsageRegistry.unregister(updater)
        }
        assertEquals(
            0L to 0L,
            PendingUsageRegistry.pendingFor(
                "2026-12-30", "2026-12",
            ),
        )
    }

    @Test fun usageGateWiringPendingAndTerminalCommit() {
        val engine = source("download/DownloadEngine.kt")
        assertTrue(
            engine.contains("dataUsageLedgerWithPending()"),
        )
        assertTrue(
            engine.contains("PendingUsageRegistry.register(it)"),
        )
        // Terminal flushes commit.
        val flushAcc = engine.substringAfter(
            "fun flushUsageAccumulator()",
        ).substringBefore("fun resetUsageTracker(")
        assertTrue(flushAcc.contains("commit = true"))
        val flushUsage = engine.substringAfter(
            "fun flushUsage(owner: String",
        ).substringBefore("/**\n     * First start unpacks")
        assertTrue(flushUsage.contains("commit = true"))
        val vm = source("update/UpdateViewModel.kt")
        assertTrue(vm.contains("dataUsageLedgerWithPending()"))
        assertTrue(vm.contains("PendingUsageRegistry"))
        val flushUpdate = vm.substringAfter(
            "private fun flushUpdateUsage()",
        ).substringBefore("/** True on a metered")
        assertTrue(flushUpdate.contains("commit = true"))
        // Settings terminal write really commits.
        val settings = source("data/SettingsStore.kt")
        assertTrue(settings.contains("editor.commit()"))
        assertTrue(
            settings.contains("fun dataUsageLedgerWithPending()"),
        )
        // Worker wake arming reads the same truth.
        val worker = source("download/DownloadScheduleWorker.kt")
        assertTrue(worker.contains("dataUsageLedgerWithPending()"))
    }

    // ---- Enh 1: shared-audio storage floor ----

    @Test fun storageFloorUnknownNeverBlocks() {
        assertFalse(SaveFolderPolicy.isStorageFull(-1L))
        assertTrue(SaveFolderPolicy.isStorageFull(0L))
        assertTrue(
            SaveFolderPolicy.isStorageFull(
                SaveFolderPolicy.MIN_FREE_BYTES - 1L,
            ),
        )
        assertFalse(
            SaveFolderPolicy.isStorageFull(
                SaveFolderPolicy.MIN_FREE_BYTES,
            ),
        )
    }

    @Test fun sharedAudioPreflightBeforeFetch() {
        val engine = source("download/DownloadEngine.kt")
        val shared = engine.substringAfter(
            "private fun beginSharedAudioDownload(",
        ).substringBefore("private fun beginDownload(")
        // Floor checked before the info fetch, so a
        // full phone spends no data.
        assertTrue(shared.contains("storagePreflightOrThrow()"))
        assertTrue(
            shared.indexOf("storagePreflightOrThrow()") <
                shared.indexOf("fetchInfo("),
        )
        // Nothing deleted on this path: .part kept.
        assertFalse(shared.contains(".delete()"))
        // The shared helper is the song path's own
        // preflight (rescue first, honest storage
        // error), not a second copy of the rule.
        val helper = engine.substringAfter(
            "private fun storagePreflightOrThrow()",
        ).substringBefore("private fun beginSharedAudioDownload(")
        assertTrue(helper.contains("rescueSaveDir()"))
        assertTrue(helper.contains("err_download_storage"))
        assertTrue(helper.contains("isStorageFull"))
        val downloadOne = engine.substringAfter(
            "private suspend fun downloadOne(",
        ).substringBefore("ensureDownloaderFreshBeforeDownload(")
        assertTrue(downloadOne.contains("storagePreflightOrThrow()"))
    }

    // ---- Enh 2: updater auto-check gate ----

    @Test fun autoCheckGateDefersWifiAndBudget() {
        assertEquals(
            UpdateDownloadPolicy.AutoCheckGate.DEFER_WIFI,
            UpdateDownloadPolicy.autoCheckGate(
                wifiOnlyDownloads = true, metered = true,
                budgetPaused = false,
            ),
        )
        assertEquals(
            UpdateDownloadPolicy.AutoCheckGate.DEFER_BUDGET,
            UpdateDownloadPolicy.autoCheckGate(
                wifiOnlyDownloads = false, metered = true,
                budgetPaused = true,
            ),
        )
        // Wi-Fi-only on unmetered Wi-Fi runs.
        assertEquals(
            UpdateDownloadPolicy.AutoCheckGate.RUN,
            UpdateDownloadPolicy.autoCheckGate(
                wifiOnlyDownloads = true, metered = false,
                budgetPaused = false,
            ),
        )
        // Metered without Wi-Fi-only and no pause runs.
        assertEquals(
            UpdateDownloadPolicy.AutoCheckGate.RUN,
            UpdateDownloadPolicy.autoCheckGate(
                wifiOnlyDownloads = false, metered = true,
                budgetPaused = false,
            ),
        )
        // Wiring: launch check asks the gate and
        // returns before check() (stamp unconsumed);
        // manual check never asks it.
        val vm = source("update/UpdateViewModel.kt")
        val launch = vm.substringAfter("fun checkOnLaunch()")
            .substringBefore("fun checkManually()")
        assertTrue(launch.contains("autoCheckGate("))
        assertTrue(launch.contains("check(manual = false)"))
        assertFalse(launch.contains("lastUpdateCheck ="))
        val manual = vm.substringAfter("fun checkManually()")
            .substringBefore("private fun check(manual: Boolean)")
        assertFalse(manual.contains("autoCheckGate("))
        assertTrue(manual.contains("check(manual = true)"))
    }

    // ---- Item 6: maintenance schedule gate ----

    @Test fun maintenanceScheduleWaitTruth() {
        val night = ScheduleConfig(
            enabled = true,
            windowStartMinute = 22 * 60,
            windowEndMinute = 6 * 60,
            scope = ScheduleScope.BOTH,
        )
        // Midday, outside the night window: wait.
        assertTrue(
            DownloadScheduler.maintenanceScheduleWait(
                night, minuteOfDay = 12 * 60,
                unmeteredInternet = true, charging = true,
            ),
        )
        // Inside the window: run.
        assertFalse(
            DownloadScheduler.maintenanceScheduleWait(
                night, minuteOfDay = 23 * 60,
                unmeteredInternet = true, charging = true,
            ),
        )
        // Disabled scheduler never defers maintenance.
        assertFalse(
            DownloadScheduler.maintenanceScheduleWait(
                night.copy(enabled = false),
                minuteOfDay = 12 * 60,
                unmeteredInternet = false, charging = false,
            ),
        )
        // Songs-only scope still defers maintenance
        // outside the window (it serves the app).
        assertTrue(
            DownloadScheduler.maintenanceScheduleWait(
                night.copy(scope = ScheduleScope.SONGS),
                minuteOfDay = 12 * 60,
                unmeteredInternet = true, charging = true,
            ),
        )
        // Require-Wi-Fi inside the window on metered:
        // wait, exactly like a download start.
        assertTrue(
            DownloadScheduler.maintenanceScheduleWait(
                night.copy(requireWifi = true),
                minuteOfDay = 23 * 60,
                unmeteredInternet = false, charging = true,
            ),
        )
    }

    @Test fun extractorGateScheduleFirstManualExempt() {
        assertEquals(
            YtdlpUpdatePolicy.ExtractorUpdateGate.SCHEDULE,
            YtdlpUpdatePolicy.extractorUpdateGate(
                wifiOnlyEnabled = true, metered = true,
                budgetPaused = true, speedCapKbPerSec = 128,
                scheduleWait = true,
            ),
        )
        assertEquals(
            YtdlpUpdatePolicy.ExtractorUpdateGate.ALLOW,
            YtdlpUpdatePolicy.extractorUpdateGate(
                wifiOnlyEnabled = false, metered = false,
                budgetPaused = false, speedCapKbPerSec = 0,
                scheduleWait = false,
            ),
        )
        // Wiring: engine gate reads the schedule; the
        // manual tap path never asks the gate.
        val engine = source("download/DownloadEngine.kt")
        assertTrue(engine.contains("maintenanceScheduleWait("))
        val manual = engine.substringAfter(
            "fun updateYtdlpNow()",
        ).substringBefore("fun updateEngineAndRetry(")
        assertFalse(manual.contains("extractorUpdateGateNow("))
        assertTrue(manual.contains("runYtdlpUpdate()"))
        // Updater silent check defers on schedule too,
        // stamp unconsumed (return before check()).
        val vm = source("update/UpdateViewModel.kt")
        val launch = vm.substringAfter("fun checkOnLaunch()")
            .substringBefore("fun checkManually()")
        assertTrue(launch.contains("maintenanceScheduleWait()"))
        assertTrue(
            launch.indexOf("maintenanceScheduleWait()") <
                launch.indexOf("check(manual = false)"),
        )
    }
}
