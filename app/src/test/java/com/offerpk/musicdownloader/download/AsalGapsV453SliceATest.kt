package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.BackupFormat
import com.offerpk.musicdownloader.data.BackupSettings
import com.offerpk.musicdownloader.data.backupSettingsFields
import com.offerpk.musicdownloader.data.canonicalBackupSettings
import com.offerpk.musicdownloader.data.countSettingsChanges
import com.offerpk.musicdownloader.data.countSettingsPresent
import com.offerpk.musicdownloader.update.UpdateDownloadPolicy
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.53 Slice A asal gaps: updater auto transfer
 * obeys the schedule gate (AUTO vs MANUAL_TAP
 * origin, SCHEDULE park combos, wake counting,
 * Wi-Fi-wake suppression on validated Wi-Fi),
 * persisted Later snooze (version + 24h), storage
 * estimate preflight (proven-impossible only),
 * backup facebookMode/facebookVideoQuality/
 * sleepTimerFinishTrack, and the shared
 * active-transfer speed-cap count + usage-note
 * truth. Pure rules + source anchors; no Android,
 * no real user data.
 */
class AsalGapsV453SliceATest {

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

    // ---- Core 1: park reason combos ----

    @Test fun updaterParkReasonAllCombos() {
        val r = GateWakePolicy::updaterParkReason
        assertEquals(
            GateWakePolicy.UpdaterParkReason.WIFI,
            r(true, false, false),
        )
        assertEquals(
            GateWakePolicy.UpdaterParkReason.BUDGET,
            r(false, true, false),
        )
        assertEquals(
            GateWakePolicy.UpdaterParkReason.SCHEDULE,
            r(false, false, true),
        )
        assertEquals(
            GateWakePolicy.UpdaterParkReason.BOTH,
            r(true, true, false),
        )
        assertEquals(
            GateWakePolicy.UpdaterParkReason.WIFI_SCHEDULE,
            r(true, false, true),
        )
        assertEquals(
            GateWakePolicy.UpdaterParkReason.BUDGET_SCHEDULE,
            r(false, true, true),
        )
        assertEquals(
            GateWakePolicy.UpdaterParkReason.ALL,
            r(true, true, true),
        )
        assertEquals(
            GateWakePolicy.UpdaterParkReason.UNKNOWN,
            r(false, false, false),
        )
        // Two-argument legacy call still means no schedule.
        assertEquals(
            GateWakePolicy.UpdaterParkReason.BOTH,
            GateWakePolicy.updaterParkReason(true, true),
        )
    }

    @Test fun updaterParkReasonCodecBackCompat() {
        // Old encodings decode exactly as before.
        assertEquals(
            GateWakePolicy.UpdaterParkReason.WIFI,
            GateWakePolicy.UpdaterParkReason.decode("wifi"),
        )
        assertEquals(
            GateWakePolicy.UpdaterParkReason.BUDGET,
            GateWakePolicy.UpdaterParkReason.decode("budget"),
        )
        assertEquals(
            GateWakePolicy.UpdaterParkReason.BOTH,
            GateWakePolicy.UpdaterParkReason.decode("both"),
        )
        assertEquals(
            GateWakePolicy.UpdaterParkReason.UNKNOWN,
            GateWakePolicy.UpdaterParkReason.decode(""),
        )
        assertEquals(
            GateWakePolicy.UpdaterParkReason.UNKNOWN,
            GateWakePolicy.UpdaterParkReason.decode(null),
        )
        assertEquals(
            GateWakePolicy.UpdaterParkReason.UNKNOWN,
            GateWakePolicy.UpdaterParkReason.decode("junk"),
        )
        // Every reason round-trips through its encoding.
        for (reason in
            GateWakePolicy.UpdaterParkReason.entries
        ) {
            assertEquals(
                reason,
                GateWakePolicy.UpdaterParkReason.decode(
                    reason.encode(),
                ),
            )
        }
        // Component truths.
        assertTrue(
            GateWakePolicy.UpdaterParkReason
                .WIFI_SCHEDULE.hasWifi,
        )
        assertTrue(
            GateWakePolicy.UpdaterParkReason
                .WIFI_SCHEDULE.hasSchedule,
        )
        assertFalse(
            GateWakePolicy.UpdaterParkReason
                .WIFI_SCHEDULE.hasBudget,
        )
        assertFalse(
            GateWakePolicy.UpdaterParkReason
                .SCHEDULE.hasWifi,
        )
        assertFalse(
            GateWakePolicy.UpdaterParkReason
                .SCHEDULE.hasBudget,
        )
    }

    @Test fun updaterWifiWakeScheduleSuppression() {
        fun wifi(
            reason: GateWakePolicy.UpdaterParkReason,
            wifiBlockedNow: Boolean = false,
            budgetPausedNow: Boolean = true,
            scheduleBlockedNow: Boolean = false,
            validatedWifiNow: Boolean = false,
            snoozed: Boolean = false,
        ) = GateWakePolicy.updaterWifiWakeNeeded(
            gateParked = true,
            hasPendingRecord = true,
            reason = reason,
            wifiBlockedNow = wifiBlockedNow,
            budgetPausedNow = budgetPausedNow,
            scheduleBlockedNow = scheduleBlockedNow,
            validatedWifiNow = validatedWifiNow,
            snoozed = snoozed,
        )
        val wifi = GateWakePolicy.UpdaterParkReason.WIFI
        val schedule =
            GateWakePolicy.UpdaterParkReason.SCHEDULE
        val wifiSchedule =
            GateWakePolicy.UpdaterParkReason.WIFI_SCHEDULE
        val budget = GateWakePolicy.UpdaterParkReason.BUDGET
        // Validated Wi-Fi + schedule blocker: suppress
        // the 60-second loop, whatever the stamp.
        assertFalse(
            wifi(
                wifiSchedule,
                scheduleBlockedNow = true,
                validatedWifiNow = true,
            ),
        )
        assertFalse(
            wifi(
                schedule,
                scheduleBlockedNow = true,
                validatedWifiNow = true,
            ),
        )
        assertFalse(
            wifi(
                wifi,
                scheduleBlockedNow = true,
                validatedWifiNow = true,
            ),
        )
        // Metered: Wi-Fi arrival is a real release
        // step for a Wi-Fi-naming park.
        assertTrue(
            wifi(
                wifiSchedule,
                wifiBlockedNow = true,
                scheduleBlockedNow = true,
            ),
        )
        // Schedule-only park, still blocked, metered:
        // the schedule wake carries it, not Wi-Fi.
        assertFalse(
            wifi(schedule, scheduleBlockedNow = true),
        )
        // Schedule-only park, window opened, budget
        // open: bounded backstop may resume.
        assertTrue(
            wifi(
                schedule,
                budgetPausedNow = false,
                scheduleBlockedNow = false,
            ),
        )
        // Legacy budget-only suppression unchanged.
        assertFalse(wifi(budget))
        assertTrue(
            wifi(budget, wifiBlockedNow = true),
        )
        assertTrue(
            wifi(budget, budgetPausedNow = false),
        )
        // Snooze arms nothing.
        assertFalse(
            wifi(wifi, wifiBlockedNow = true, snoozed = true),
        )
        // No park / no pending arms nothing.
        assertFalse(
            GateWakePolicy.updaterWifiWakeNeeded(
                gateParked = false,
                hasPendingRecord = true,
                reason = wifiSchedule,
                wifiBlockedNow = true,
            ),
        )
        assertFalse(
            GateWakePolicy.updaterWifiWakeNeeded(
                gateParked = true,
                hasPendingRecord = false,
                reason = wifiSchedule,
                wifiBlockedNow = true,
            ),
        )
    }

    @Test fun updaterBudgetAndScheduleWakeCounting() {
        fun budget(
            reason: GateWakePolicy.UpdaterParkReason,
            snoozed: Boolean = false,
        ) = GateWakePolicy.updaterBudgetWakeNeeded(
            gateParked = true,
            hasPendingRecord = true,
            reason = reason,
            snoozed = snoozed,
        )
        fun scheduleWake(
            reason: GateWakePolicy.UpdaterParkReason,
            scheduleBlockedNow: Boolean,
            snoozed: Boolean = false,
        ) = GateWakePolicy.updaterScheduleWakeNeeded(
            gateParked = true,
            hasPendingRecord = true,
            reason = reason,
            scheduleBlockedNow = scheduleBlockedNow,
            snoozed = snoozed,
        )
        val r = GateWakePolicy.UpdaterParkReason.entries
            .associateBy { it.name }
        assertTrue(budget(r.getValue("BUDGET")))
        assertTrue(budget(r.getValue("BUDGET_SCHEDULE")))
        assertTrue(budget(r.getValue("ALL")))
        assertTrue(budget(r.getValue("UNKNOWN")))
        assertFalse(budget(r.getValue("WIFI")))
        assertFalse(budget(r.getValue("SCHEDULE")))
        assertFalse(budget(r.getValue("WIFI_SCHEDULE")))
        assertFalse(
            budget(r.getValue("BUDGET"), snoozed = true),
        )
        // Schedule wake counts a schedule park, and
        // any park the schedule now also holds.
        assertTrue(
            scheduleWake(r.getValue("SCHEDULE"), true),
        )
        assertTrue(
            scheduleWake(r.getValue("SCHEDULE"), false),
        )
        assertTrue(
            scheduleWake(r.getValue("WIFI"), true),
        )
        assertTrue(
            scheduleWake(r.getValue("UNKNOWN"), true),
        )
        assertFalse(
            scheduleWake(r.getValue("WIFI"), false),
        )
        assertFalse(
            scheduleWake(r.getValue("BUDGET"), false),
        )
        assertFalse(
            scheduleWake(
                r.getValue("SCHEDULE"), true,
                snoozed = true,
            ),
        )
        assertFalse(
            GateWakePolicy.updaterScheduleWakeNeeded(
                gateParked = false,
                hasPendingRecord = true,
                reason = r.getValue("SCHEDULE"),
                scheduleBlockedNow = true,
            ),
        )
        assertFalse(
            GateWakePolicy.updaterScheduleWakeNeeded(
                gateParked = true,
                hasPendingRecord = false,
                reason = r.getValue("SCHEDULE"),
                scheduleBlockedNow = true,
            ),
        )
    }

    @Test fun autoOriginScheduleGateManualExempt() {
        val auto = UpdateDownloadPolicy.TransferOrigin.AUTO
        val manual =
            UpdateDownloadPolicy.TransferOrigin.MANUAL_TAP
        fun gate(
            manualOverride: Boolean = false,
            wifiOnly: Boolean = false,
            metered: Boolean = false,
            budgetPaused: Boolean = false,
            scheduleWait: Boolean = false,
            origin: UpdateDownloadPolicy.TransferOrigin =
                auto,
        ) = UpdateDownloadPolicy.autoTransferGate(
            manualOverride = manualOverride,
            wifiOnlyDownloads = wifiOnly,
            metered = metered,
            budgetPaused = budgetPaused,
            scheduleWait = scheduleWait,
            origin = origin,
        )
        val pause =
            UpdateDownloadPolicy.AutoTransferGate.PAUSE_WAIT
        val go =
            UpdateDownloadPolicy.AutoTransferGate.CONTINUE
        // AUTO obeys the schedule; manual tap exempt.
        assertEquals(pause, gate(scheduleWait = true))
        assertEquals(
            go, gate(scheduleWait = true, origin = manual),
        )
        // Manual tap without earned override still
        // parks on Wi-Fi drop / budget (v4.40 kept).
        assertEquals(
            pause,
            gate(
                wifiOnly = true, metered = true,
                origin = manual,
            ),
        )
        assertEquals(
            pause,
            gate(budgetPaused = true, origin = manual),
        )
        // Earned override continues through all.
        assertEquals(
            go,
            gate(
                manualOverride = true,
                wifiOnly = true, metered = true,
                budgetPaused = true,
                scheduleWait = true,
            ),
        )
        assertEquals(go, gate())
    }

    @Test fun launchResumeGateScheduleWait() {
        fun gate(
            installing: Boolean = false,
            wifiOnly: Boolean = false,
            metered: Boolean = false,
            budgetPaused: Boolean = false,
            scheduleWait: Boolean = false,
        ) = UpdateDownloadPolicy.launchResumeGate(
            installing = installing,
            wifiOnlyDownloads = wifiOnly,
            metered = metered,
            budgetPaused = budgetPaused,
            scheduleWait = scheduleWait,
        )
        assertEquals(
            UpdateDownloadPolicy.LaunchResumeGate
                .WAIT_SCHEDULE,
            gate(scheduleWait = true),
        )
        assertEquals(
            UpdateDownloadPolicy.LaunchResumeGate.RESUME,
            gate(),
        )
        // Installing still wins over every wait.
        assertEquals(
            UpdateDownloadPolicy.LaunchResumeGate
                .WAIT_INSTALLING,
            gate(installing = true, scheduleWait = true),
        )
        // Wi-Fi/budget waits keep their meaning.
        assertEquals(
            UpdateDownloadPolicy.LaunchResumeGate.WAIT_WIFI,
            gate(
                wifiOnly = true, metered = true,
                scheduleWait = true,
            ),
        )
        assertEquals(
            UpdateDownloadPolicy.LaunchResumeGate.WAIT_WIFI,
            gate(budgetPaused = true, scheduleWait = true),
        )
    }

    @Test fun updaterScheduleWiringAnchors() {
        val vm = source("update/UpdateViewModel.kt")
        // Every auto path reads the schedule truth.
        assertTrue(
            vm.contains(
                "scheduleWait = maintenanceScheduleWait()",
            ),
        )
        assertTrue(vm.contains("TransferOrigin.MANUAL_TAP"))
        assertTrue(vm.contains("TransferOrigin.AUTO"))
        assertTrue(
            vm.contains(
                "autoGateBlocked(manualOverride, origin)",
            ),
        )
        assertTrue(
            vm.contains("scheduleBlocked = " +
                "maintenanceScheduleWait()"),
        )
        val worker = source(
            "download/DownloadScheduleWorker.kt",
        )
        // hasHeldJobs counts the updater park now.
        assertTrue(
            worker.contains("updaterScheduleWakeNeeded"),
        )
        assertTrue(
            worker.contains("validatedWifiNow = " +
                "validatedWifiNow"),
        )
        // Schedule edited open in Settings: one
        // bounded poke, guarded by every other gate.
        assertTrue(
            worker.contains("updaterScheduleReadyNow"),
        )
    }

    // ---- Core 2: Later snooze ----

    @Test fun laterSnoozeActiveRules() {
        val now = 1_800_000_000_000L
        val until = UpdateDownloadPolicy
            .laterSnoozeUntilMs(now)
        assertEquals(
            now + 24L * 60L * 60L * 1000L, until,
        )
        fun active(
            snoozeCode: Long,
            snoozeUntil: Long,
            code: Long,
            at: Long,
        ) = UpdateDownloadPolicy.laterSnoozeActive(
            snoozeCode, snoozeUntil, code, at,
        )
        // Same version inside the day: bound.
        assertTrue(active(256L, until, 256L, now))
        assertTrue(
            active(256L, until, 256L, until - 1L),
        )
        // Expired: free.
        assertFalse(active(256L, until, 256L, until))
        assertFalse(
            active(256L, until, 256L, until + 60_000L),
        )
        // Newer version never bound.
        assertFalse(active(256L, until, 257L, now))
        // Old record without the field: as before.
        assertFalse(active(-1L, 0L, 256L, now))
        assertFalse(active(0L, until, 256L, now))
        assertFalse(active(256L, 0L, 256L, now))
        // Clock set back after Later: an implausibly
        // far expiry does not stretch the pause.
        assertFalse(
            active(
                256L, until, 256L,
                now - 24L * 60L * 60L * 1000L,
            ),
        )
    }

    @Test fun dismissActionHideVsLater() {
        val d = UpdateDownloadPolicy::dismissAction
        val hideD = UpdateDownloadPolicy.DismissAction
            .HIDE_DOWNLOADING
        val hideI = UpdateDownloadPolicy.DismissAction
            .HIDE_INSTALLING
        val later = UpdateDownloadPolicy.DismissAction
            .LATER_SNOOZE
        val close = UpdateDownloadPolicy.DismissAction.CLOSE
        // Downloading/Installing dismiss is Hide and
        // never snoozes, target or not.
        assertEquals(hideD, d("Downloading", true))
        assertEquals(hideD, d("Downloading", false))
        assertEquals(hideI, d("Installing", true))
        // Later states snooze their version.
        assertEquals(later, d("Available", true))
        assertEquals(later, d("ReadyToInstall", true))
        assertEquals(later, d("NeedsPermission", true))
        assertEquals(later, d("Failed", true))
        assertEquals(later, d("Checking", true))
        // No version to snooze: plain close.
        assertEquals(close, d("Available", false))
        assertEquals(close, d("Checking", false))
        assertEquals(close, d("Idle", true))
        assertEquals(close, d("UpToDate", true))
    }

    @Test fun laterSnoozeWiringAnchors() {
        val vm = source("update/UpdateViewModel.kt")
        // Dismiss sets it; manual taps clear it.
        assertTrue(vm.contains("setSnooze("))
        assertTrue(vm.contains("clearSnooze()"))
        // Relaunch resume refuses inside the snooze.
        assertTrue(
            vm.contains("if (snoozed(release.versionCode))"),
        )
        // Settings row truth flow exists.
        assertTrue(vm.contains("val laterSnooze"))
        val store = source("data/SettingsStore.kt")
        assertTrue(
            store.contains("update_later_snooze_until_ms"),
        )
        val app = source("MusicApp.kt")
        assertTrue(app.contains("updateLaterSnoozed"))
        val screen = source("ui/DownloadScreen.kt")
        assertTrue(screen.contains("updateLaterSnoozeText"))
    }

    // ---- Core 3: storage estimate ----

    @Test fun estimateRemainingMath() {
        // 240s at 320kbps = 9.6 MB.
        assertEquals(
            240L * 320_000L / 8L,
            SaveFolderPolicy.estimateRemainingBytes(
                240L, 320, 0L,
            ),
        )
        // Kept .part subtracts; over-kept floors at 0.
        assertEquals(
            240L * 320_000L / 8L - 1_000_000L,
            SaveFolderPolicy.estimateRemainingBytes(
                240L, 320, 1_000_000L,
            ),
        )
        assertEquals(
            0L,
            SaveFolderPolicy.estimateRemainingBytes(
                240L, 320, Long.MAX_VALUE / 2,
            ),
        )
        // Unknown duration (live) / bitrate: skip.
        assertNull(
            SaveFolderPolicy.estimateRemainingBytes(
                0L, 320, 0L,
            ),
        )
        assertNull(
            SaveFolderPolicy.estimateRemainingBytes(
                -5L, 320, 0L,
            ),
        )
        assertNull(
            SaveFolderPolicy.estimateRemainingBytes(
                240L, 0, 0L,
            ),
        )
        // Absurd duration saturates, never wraps.
        assertEquals(
            Long.MAX_VALUE,
            SaveFolderPolicy.estimateRemainingBytes(
                Long.MAX_VALUE, 320, 0L,
            ),
        )
    }

    @Test fun estimateBlockProvenImpossibleOnly() {
        val margin = SaveFolderPolicy.ESTIMATE_MARGIN_BYTES
        val remaining = 240L * 320_000L / 8L
        // Free below remainder + margin: block with
        // needed-vs-free truth.
        val block = SaveFolderPolicy.estimateBlock(
            240L, 320, 0L, remaining + margin - 1L,
        )
        assertEquals(remaining + margin, block?.neededBytes)
        assertEquals(
            remaining + margin - 1L, block?.freeBytes,
        )
        // Exactly enough: proceed.
        assertNull(
            SaveFolderPolicy.estimateBlock(
                240L, 320, 0L, remaining + margin,
            ),
        )
        // Plenty free: proceed.
        assertNull(
            SaveFolderPolicy.estimateBlock(
                240L, 320, 0L, remaining * 4,
            ),
        )
        // Unknown free space never blocks.
        assertNull(
            SaveFolderPolicy.estimateBlock(
                240L, 320, 0L, -1L,
            ),
        )
        // Unknown duration/bitrate never blocks,
        // even on a nearly full phone.
        assertNull(
            SaveFolderPolicy.estimateBlock(
                0L, 320, 0L, 1L,
            ),
        )
        assertNull(
            SaveFolderPolicy.estimateBlock(
                240L, 0, 0L, 1L,
            ),
        )
        // Kept .part covering the estimate needs
        // only the margin.
        assertNull(
            SaveFolderPolicy.estimateBlock(
                240L, 320, remaining, margin,
            ),
        )
        assertTrue(
            SaveFolderPolicy.estimateBlock(
                240L, 320, remaining, margin - 1L,
            ) != null,
        )
    }

    @Test fun estimateBitrateParsing() {
        assertEquals(128, SaveFolderPolicy.bitrateKbps("128K"))
        assertEquals(320, SaveFolderPolicy.bitrateKbps("320K"))
        assertEquals(128, SaveFolderPolicy.bitrateKbps("128k"))
        // Native/best and garbage skip the estimate.
        assertNull(SaveFolderPolicy.bitrateKbps("0"))
        assertNull(SaveFolderPolicy.bitrateKbps(""))
        assertNull(SaveFolderPolicy.bitrateKbps(null))
        assertNull(SaveFolderPolicy.bitrateKbps("best"))
        // Facebook audio is the fixed 128k.
        assertEquals(
            128,
            SaveFolderPolicy.bitrateKbps(
                FacebookDownloadOptions.AUDIO_BITRATE,
            ),
        )
    }

    @Test fun estimateBlockClassifiesStorage() {
        val raw = SaveFolderPolicy.ESTIMATE_MARKER +
            " neededBytes=100 freeBytes=10"
        assertEquals(
            DownloadErrorKind.STORAGE,
            classifyDownloadError(raw),
        )
        // No client-loop retry against the same disk.
        assertFalse(shouldRetryDownload(raw))
        assertFalse(shouldTryPlainFallback(raw))
    }

    @Test fun estimateWiringAnchors() {
        val engine = source("download/DownloadEngine.kt")
        assertTrue(
            engine.contains("storageEstimateOrThrow"),
        )
        assertTrue(
            engine.contains(
                "R.string.err_download_storage_estimate",
            ),
        )
        val fb = source("download/FacebookVideoEngine.kt")
        assertTrue(fb.contains("estimateBlockIn"))
        assertTrue(fb.contains("AUDIO_BITRATE"))
        // EN/UR needed-vs-free strings exist.
        assertTrue(
            resSource("values/strings.xml")
                .contains("err_download_storage_estimate"),
        )
        assertTrue(
            resSource("values-ur/strings.xml")
                .contains("err_download_storage_estimate"),
        )
        assertTrue(
            resSource("values/strings.xml")
                .contains("settings_updates_later_snoozed"),
        )
        assertTrue(
            resSource("values-ur/strings.xml")
                .contains("settings_updates_later_snoozed"),
        )
    }

    // ---- Core 4: backup settings ----

    @Test fun backupFacebookSleepRoundTrip() {
        val settings = BackupSettings(
            facebookMode = "AUDIO",
            facebookVideoQuality = "P720",
            sleepTimerFinishTrack = true,
        )
        val json = BackupFormat.settingsToJson(settings)
        assertEquals("AUDIO", json.getString("facebookMode"))
        assertEquals(
            "P720", json.getString("facebookVideoQuality"),
        )
        assertTrue(json.getBoolean("sleepTimerFinishTrack"))
        val parsed = BackupFormat.parseSettings(json)
        assertEquals("AUDIO", parsed.facebookMode)
        assertEquals("P720", parsed.facebookVideoQuality)
        assertEquals(true, parsed.sleepTimerFinishTrack)
        // Canonical form agrees (export verifier).
        val canonical = canonicalBackupSettings(settings)
        assertEquals("AUDIO", canonical.facebookMode)
        assertEquals("P720", canonical.facebookVideoQuality)
        // Every enum value travels.
        for (mode in FacebookDownloadOptions.Mode.entries) {
            assertEquals(
                mode.name,
                BackupFormat.parseSettings(
                    JSONObject().put("facebookMode", mode.name),
                ).facebookMode,
            )
        }
        for (quality in
            FacebookDownloadOptions.VideoQuality.entries
        ) {
            assertEquals(
                quality.name,
                BackupFormat.parseSettings(
                    JSONObject().put(
                        "facebookVideoQuality", quality.name,
                    ),
                ).facebookVideoQuality,
            )
        }
    }

    @Test fun backupFacebookSleepAbsentInvalidUntouched() {
        // Old backup: fields absent entirely.
        val old = BackupFormat.parseSettings(JSONObject())
        assertNull(old.facebookMode)
        assertNull(old.facebookVideoQuality)
        assertNull(old.sleepTimerFinishTrack)
        // Hand-edited / future enum names drop to null.
        val invalid = BackupFormat.parseSettings(
            JSONObject()
                .put("facebookMode", "PODCAST")
                .put("facebookVideoQuality", "P1080")
                .put("sleepTimerFinishTrack", "yes"),
        )
        assertNull(invalid.facebookMode)
        assertNull(invalid.facebookVideoQuality)
        assertNull(invalid.sleepTimerFinishTrack)
        // Canonical drops invalid too.
        val canonical = canonicalBackupSettings(
            BackupSettings(
                facebookMode = "audio",
                facebookVideoQuality = "720",
            ),
        )
        assertNull(canonical.facebookMode)
        assertNull(canonical.facebookVideoQuality)
        // Absent fields are not written.
        val json = BackupFormat.settingsToJson(BackupSettings())
        assertFalse(json.has("facebookMode"))
        assertFalse(json.has("facebookVideoQuality"))
        assertFalse(json.has("sleepTimerFinishTrack"))
    }

    @Test fun backupFacebookSleepPreviewUndoCounting() {
        val phone = BackupSettings(
            facebookMode = "VIDEO",
            facebookVideoQuality = "BEST",
            sleepTimerFinishTrack = false,
        )
        val backup = BackupSettings(
            facebookMode = "AUDIO",
            facebookVideoQuality = "P480",
            sleepTimerFinishTrack = true,
        )
        // Preview present/change counts include all 3.
        assertEquals(3, countSettingsPresent(backup))
        assertEquals(
            3, countSettingsChanges(backup, phone),
        )
        // Same values change nothing (undo put-back
        // matching relies on this equality).
        assertEquals(
            0, countSettingsChanges(phone, phone),
        )
        // Absent backup changes nothing on the phone.
        assertEquals(
            0,
            countSettingsChanges(BackupSettings(), phone),
        )
        // Fields list carries them for preview/undo.
        val names = backupSettingsFields(backup)
            .map { it.first }
        assertTrue("facebookMode" in names)
        assertTrue("facebookVideoQuality" in names)
        assertTrue("sleepTimerFinishTrack" in names)
    }

    @Test fun backupFacebookHookAnchors() {
        val export = source("data/BackupExport.kt")
        assertTrue(
            export.contains("facebookOptionsProvider"),
        )
        assertTrue(
            export.contains("facebookOptionsRestorer"),
        )
        assertTrue(
            export.contains("saveSleepTimerFinishTrack"),
        )
        val main = source("MainActivity.kt")
        assertTrue(
            main.contains("facebookOptionsProvider"),
        )
        assertTrue(
            main.contains("facebookOptionsRestorer"),
        )
        val worker = source("data/AutoBackupWorker.kt")
        assertTrue(
            worker.contains("facebookOptionsProvider"),
        )
        // Key/taste/interest/tombstone never travel:
        // no such backup field exists.
        val names = backupSettingsFields(BackupSettings())
            .map { it.first.lowercase() }
        assertFalse(names.any { "gemini" in it })
        assertFalse(names.any { "taste" in it })
        assertFalse(names.any { "tombstone" in it })
        assertFalse(names.any { "interest" in it })
    }

    // ---- Enh 1: shared speed-cap count ----

    @Test fun sharedActiveTransferCountMath() {
        val c = DownloadDataSaver::sharedActiveTransferCount
        assertEquals(0, c(0, false, false))
        assertEquals(1, c(1, false, false))
        assertEquals(1, c(0, true, false))
        assertEquals(1, c(0, false, true))
        assertEquals(3, c(1, true, true))
        assertEquals(5, c(3, true, true))
        // Negative queue count never subtracts.
        assertEquals(2, c(-2, true, true))
        // The cap share really divides by all three:
        // global 900, queue+podcast+updater = 3.
        assertEquals(
            300,
            DownloadDataSaver.effectivePerDownloadKbPerSec(
                globalKbPerSec = 900,
                perDownloadKbPerSec = 0,
                activeDownloads = c(1, true, true),
                metered = true,
                wifiUnlimited = false,
            ),
        )
    }

    @Test fun sharedCountAndUsageNoteAnchors() {
        val engine = source("download/DownloadEngine.kt")
        assertTrue(
            engine.contains("sharedActiveTransferCount"),
        )
        assertTrue(engine.contains("laneStatus"))
        val vm = source("update/UpdateViewModel.kt")
        assertTrue(
            vm.contains("sharedActiveTransferCount"),
        )
        assertTrue(vm.contains("hasActiveTransfer()"))
        // Usage note truth EN/UR: kept part is not
        // counted again (the old claim is gone).
        val en = resSource("values/strings.xml")
        assertTrue(
            en.contains(
                "does not count its kept part again",
            ),
        )
        assertFalse(
            en.contains(
                "can count its resumed part again",
            ),
        )
        val ur = resSource("values-ur/strings.xml")
        assertTrue(ur.contains("دوبارہ نہیں گنتا"))
        assertFalse(ur.contains("دوبارہ گن سکتا ہے"))
    }
}
