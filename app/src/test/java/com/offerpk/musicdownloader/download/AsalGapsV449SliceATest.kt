package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.data.BackupErrorCode
import com.offerpk.musicdownloader.data.BackupException
import com.offerpk.musicdownloader.data.BackupImportPolicy
import com.offerpk.musicdownloader.data.BoundedTextReader
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.ui.aiMoreStatusText
import com.offerpk.musicdownloader.ui.aiReasonRes
import com.offerpk.musicdownloader.update.UpdateDownloadPolicy
import com.offerpk.musicdownloader.update.UpdateLogic
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * v4.49 Slice A asal gaps: held Start Now already-
 * queued shared policy (Core 7), backup byte caps
 * (Core 8), updater kept .part warning (Core 9),
 * budget WARN toast cooldown (Enh 1), repair variant
 * retry busy pair (Enh 2), AI queue_refused status
 * (Enh 3). Categories never mix, nothing is deleted,
 * gates are never bypassed, key/taste/tombstone/
 * interest never leave the phone or enter a backup.
 */
class AsalGapsV449SliceATest {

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

    // ---- Core 7: held Start Now shared policy ----

    @Test
    fun heldStartOutcomesRemoveOrKeepBySharedPolicy() {
        val remove = DownloadQueueUx.HeldDrainAction.REMOVE_HELD
        val keep = DownloadQueueUx.HeldDrainAction.KEEP_HELD
        // Live/owned elsewhere: the stale held copy goes,
        // so cancelling the live copy cannot resurrect it.
        for (outcome in listOf(
            ShareDownloadOutcome.QUEUED,
            ShareDownloadOutcome.CHECKING_DUPLICATE,
            ShareDownloadOutcome.ALREADY_QUEUED,
            ShareDownloadOutcome.WAITING_WIFI,
            ShareDownloadOutcome.WAITING_BUDGET,
            ShareDownloadOutcome.WAITING_SCHEDULE,
        )) {
            assertEquals(
                outcome.name, remove,
                DownloadQueueUx.heldDrainAction(outcome),
            )
        }
        // Nothing owns the job: the saved line is the
        // only copy and stays.
        for (outcome in listOf(
            ShareDownloadOutcome.HELD_SAVED,
            ShareDownloadOutcome.HELD_REFUSED_FULL,
            ShareDownloadOutcome.PAUSED_NOT_SAVED,
            ShareDownloadOutcome.NOT_STARTED,
        )) {
            assertEquals(
                outcome.name, keep,
                DownloadQueueUx.heldDrainAction(outcome),
            )
        }
    }

    @Test
    fun allThreeEnginesUseSharedPolicyForStartHeld() {
        // Drain + Start Now in every engine: at least two
        // heldDrainAction decisions per engine file, and
        // the already-queued feedback rides along.
        for (rel in listOf(
            "download/DownloadEngine.kt",
            "download/FacebookVideoEngine.kt",
            "download/TikTokAudioEngine.kt",
        )) {
            val src = source(rel)
            assertTrue(
                "$rel startHeldLink must decide by heldDrainAction",
                src.split("heldDrainAction(").size - 1 >= 2,
            )
            assertTrue(
                "$rel must give already-queued feedback",
                src.contains("toastAlreadyQueued"),
            )
        }
        // Existing string fits, so it is reused as-is.
        assertTrue(
            source("download/DownloadEngine.kt")
                .contains("R.string.share_already_queued"),
        )
    }

    // ---- Core 8: backup byte caps ----

    @Test
    fun exportByteCapCountsUtf8BytesNotChars() {
        // Urdu char: 1 char, 2 UTF-8 bytes. Inside a
        // char cap, past a byte cap — the old lie.
        val urdu = "ا".repeat(10)
        assertEquals(10, urdu.length)
        assertEquals(20L, BoundedTextReader.utf8Length(urdu))
        assertTrue(
            BackupImportPolicy.fitsFileByteCap(urdu, 20L),
        )
        assertFalse(
            BackupImportPolicy.fitsFileByteCap(urdu, 19L),
        )
        // Exactly at the real cap fits; one byte past
        // does not. (Small-cap form above proves the
        // boundary without a 48 MB test string.)
        assertTrue(
            BackupImportPolicy.fitsFileByteCap("abc", 3L),
        )
        assertFalse(
            BackupImportPolicy.fitsFileByteCap("abcd", 3L),
        )
        assertTrue(
            BackupImportPolicy.MAX_FILE_BYTES >
                BackupImportPolicy.MAX_JSON_CHARS,
        )
    }

    @Test
    fun overByteCapRefusesTypedTooLarge() {
        try {
            BackupImportPolicy.requireFitsFileByteCap(
                "ا".repeat(10), maxBytes = 19L,
            )
            fail("over-cap export must refuse")
        } catch (e: BackupException) {
            assertEquals(BackupErrorCode.TOO_LARGE, e.code)
        }
        // At the cap: no throw.
        BackupImportPolicy.requireFitsFileByteCap(
            "ا".repeat(10), maxBytes = 20L,
        )
    }

    @Test
    fun backupCapsWiredBeforeWriteAndOnReadBack() {
        val worker = source("data/AutoBackupWorker.kt")
        assertTrue(worker.contains("MAX_FILE_BYTES"))
        assertFalse(
            "read-back cap must not be the char cap as bytes",
            worker.contains("BackupImportPolicy.MAX_JSON_CHARS"),
        )
        val export = source("data/BackupExport.kt")
        // Export verify checks bytes; the encrypted
        // envelope is checked before the caller writes.
        assertTrue(export.contains("fitsFileByteCap(json)"))
        assertTrue(
            export.contains(
                "requireFitsFileByteCap(envelope)",
            ),
        )
    }

    // ---- Core 9: updater kept .part warning ----

    @Test
    fun shaKeyedPartCountsWithoutPendingRecord() {
        // Cancel cleared the pending record, kept the
        // sha-keyed .part: its bytes still count.
        assertEquals(
            90L,
            UpdateLogic.keptPartBytes(
                totalBytes = 100L,
                shaKeyedPartBytes = 90L,
                legacyPartBytes = null,
                samePending = false,
            ),
        )
        // Legacy single-name part proves nothing alone.
        assertEquals(
            0L,
            UpdateLogic.keptPartBytes(
                totalBytes = 100L,
                shaKeyedPartBytes = null,
                legacyPartBytes = 90L,
                samePending = false,
            ),
        )
        // Legacy counts only under the exact pending
        // record, and only with no sha-keyed part.
        assertEquals(
            90L,
            UpdateLogic.keptPartBytes(
                totalBytes = 100L,
                shaKeyedPartBytes = null,
                legacyPartBytes = 90L,
                samePending = true,
            ),
        )
        assertEquals(
            40L,
            UpdateLogic.keptPartBytes(
                totalBytes = 100L,
                shaKeyedPartBytes = 40L,
                legacyPartBytes = 90L,
                samePending = true,
            ),
        )
        // Clamp 0..total: longer than the APK is another
        // asset; negative is nothing kept.
        assertEquals(
            0L,
            UpdateLogic.keptPartBytes(100L, 101L, null, true),
        )
        assertEquals(
            0L,
            UpdateLogic.keptPartBytes(100L, -5L, null, true),
        )
        assertEquals(
            100L,
            UpdateLogic.keptPartBytes(100L, 100L, null, false),
        )
        assertEquals(
            0L,
            UpdateLogic.keptPartBytes(100L, null, null, true),
        )
    }

    @Test
    fun keptPartWarningIsTruthfulAndEarnsNoFalseOverride() {
        // Whole APK already kept: no remainder, so no
        // metered / Wi-Fi-only warning at all.
        val full = UpdateLogic.sizeWarning(
            apkSizeBytes = 100L,
            alreadyHaveBytes = UpdateLogic.keptPartBytes(
                100L, 100L, null, samePending = false,
            ),
            freeBytes = Long.MAX_VALUE,
            metered = true,
            wifiOnlyDownloads = true,
        )
        assertEquals(0L, full.remainingBytes)
        assertFalse(full.meteredWarning)
        assertFalse(full.wifiOnlyConflict)
        // Override comes only from a truthful warning
        // or a really blocked gate.
        assertFalse(
            UpdateDownloadPolicy.manualOverrideEarned(
                gateBlocked = false,
                warned = full.meteredWarning ||
                    full.wifiOnlyConflict,
            ),
        )
        // Partial kept bytes quote the true remainder.
        val partial = UpdateLogic.sizeWarning(
            apkSizeBytes = 100L,
            alreadyHaveBytes = UpdateLogic.keptPartBytes(
                100L, 90L, null, samePending = false,
            ),
            freeBytes = Long.MAX_VALUE,
            metered = true,
            wifiOnlyDownloads = false,
        )
        assertEquals(90L, partial.alreadyHaveBytes)
        assertEquals(10L, partial.remainingBytes)
        assertTrue(partial.meteredWarning)
        // Wiring: sizeWarningFor measures through the
        // kept-part policy, not samePending alone.
        assertTrue(
            source("update/UpdateViewModel.kt")
                .contains("UpdateLogic.keptPartBytes("),
        )
    }

    // ---- Enh 1: budget WARN toast cooldown ----

    private fun budget(
        decision: BudgetDecision,
        scope: BudgetScope,
        dailyUsed: Long = 850L,
        monthlyUsed: Long = 0L,
    ) = BudgetStatus(
        decision = decision,
        scope = scope,
        dailyUsedBytes = dailyUsed,
        monthlyUsedBytes = monthlyUsed,
        dailyBudgetBytes = 1000L,
        monthlyBudgetBytes = 1000L,
    )

    @Test
    fun budgetWarnCooldownScopeAndEscalation() {
        val now = 10_000_000L
        val warnDaily = budget(
            BudgetDecision.WARN, BudgetScope.DAILY,
        )
        // First warning shows.
        assertTrue(
            DownloadDataSaver.shouldWarnBudget(
                warnDaily, null, 0, 0L, now,
            ),
        )
        // Same scope/level inside cooldown: silent.
        assertFalse(
            DownloadDataSaver.shouldWarnBudget(
                warnDaily, BudgetScope.DAILY, 1,
                now - 60_000L, now,
            ),
        )
        // After the ~10 minute cooldown: warns again.
        assertTrue(
            DownloadDataSaver.shouldWarnBudget(
                warnDaily, BudgetScope.DAILY, 1,
                now - DownloadDataSaver
                    .BUDGET_WARN_COOLDOWN_MS,
                now,
            ),
        )
        // Backwards clock: inside cooldown, no re-warn.
        assertFalse(
            DownloadDataSaver.shouldWarnBudget(
                warnDaily, BudgetScope.DAILY, 1,
                now + 60_000L, now,
            ),
        )
        // Scope widened (daily -> both) breaks cooldown.
        assertTrue(
            DownloadDataSaver.shouldWarnBudget(
                budget(BudgetDecision.WARN, BudgetScope.BOTH),
                BudgetScope.DAILY, 1, now - 60_000L, now,
            ),
        )
        // The other budget newly warning breaks it too.
        assertTrue(
            DownloadDataSaver.shouldWarnBudget(
                budget(
                    BudgetDecision.WARN, BudgetScope.MONTHLY,
                    dailyUsed = 0L, monthlyUsed = 850L,
                ),
                BudgetScope.DAILY, 1, now - 60_000L, now,
            ),
        )
        // Narrowing back (both -> daily) does not.
        assertFalse(
            DownloadDataSaver.shouldWarnBudget(
                warnDaily, BudgetScope.BOTH, 1,
                now - 60_000L, now,
            ),
        )
        // Escalation: budget now full (level 2) warns
        // at once, even inside cooldown / backwards.
        val full = budget(
            BudgetDecision.WARN, BudgetScope.DAILY,
            dailyUsed = 1000L,
        )
        assertEquals(
            1, DownloadDataSaver.budgetWarnLevel(warnDaily),
        )
        assertEquals(
            2, DownloadDataSaver.budgetWarnLevel(full),
        )
        assertTrue(
            DownloadDataSaver.shouldWarnBudget(
                full, BudgetScope.DAILY, 1,
                now - 60_000L, now,
            ),
        )
        assertTrue(
            DownloadDataSaver.shouldWarnBudget(
                full, BudgetScope.DAILY, 1,
                now + 60_000L, now,
            ),
        )
        // Gating unchanged: ALLOW and PAUSE never toast
        // through this policy; their decisions stand.
        for (decision in listOf(
            BudgetDecision.ALLOW, BudgetDecision.PAUSE,
        )) {
            assertFalse(
                DownloadDataSaver.shouldWarnBudget(
                    budget(decision, BudgetScope.DAILY),
                    null, 0, 0L, now,
                ),
            )
            assertEquals(
                0,
                DownloadDataSaver.budgetWarnLevel(
                    budget(decision, BudgetScope.DAILY),
                ),
            )
        }
    }

    // ---- Enh 2: variant retry busy pair ----

    private fun job(
        status: DownloadQueue.JobStatus,
        owner: String = "youtube",
        url: String = "https://youtu.be/abc123XYZ",
        category: ContentCategory? = ContentCategory.SONGS,
        options: String? = "audio",
    ) = DownloadQueueUx.Job(
        owner = owner, url = url, status = status,
        category = category, options = options,
    )

    @Test
    fun variantRetryBusyOnlyForExactPair() {
        val variant = "https://www.youtube.com/watch?v=abc123XYZ"
        // Exact pair active/queued (canonical link shape
        // still counts): busy.
        for (status in listOf(
            DownloadQueue.JobStatus.ACTIVE,
            DownloadQueue.JobStatus.QUEUED,
        )) {
            assertTrue(
                DownloadQueueUx.variantRetryBusy(
                    listOf(job(status)), "youtube", variant,
                    ContentCategory.SONGS, "audio",
                ),
            )
        }
        // Another category is a different job: not busy.
        assertFalse(
            DownloadQueueUx.variantRetryBusy(
                listOf(job(DownloadQueue.JobStatus.QUEUED)),
                "youtube", variant,
                ContentCategory.NAAT, "audio",
            ),
        )
        // Other options / owner: not busy.
        assertFalse(
            DownloadQueueUx.variantRetryBusy(
                listOf(job(DownloadQueue.JobStatus.QUEUED)),
                "youtube", variant,
                ContentCategory.SONGS, "video",
            ),
        )
        assertFalse(
            DownloadQueueUx.variantRetryBusy(
                listOf(job(DownloadQueue.JobStatus.QUEUED)),
                "tiktok", variant,
                ContentCategory.SONGS, "audio",
            ),
        )
        // Failed/done rows never block; blank never busy.
        assertFalse(
            DownloadQueueUx.variantRetryBusy(
                listOf(job(DownloadQueue.JobStatus.FAILED)),
                "youtube", variant,
                ContentCategory.SONGS, "audio",
            ),
        )
        assertFalse(
            DownloadQueueUx.variantRetryBusy(
                listOf(job(DownloadQueue.JobStatus.QUEUED)),
                "youtube", " ",
                ContentCategory.SONGS, "audio",
            ),
        )
        // Wiring: busy check runs before history drops.
        val screen = source("ui/DownloadsQueueScreen.kt")
        val busyAt = screen.indexOf("variantRetryBusy(")
        val dropAt = screen.indexOf(
            "removeHistoryForRetry(listOf(job))",
        )
        assertTrue(busyAt in 0 until dropAt)
        assertTrue(screen.contains("variantbusy:"))
        assertTrue(
            screen.contains(
                "downloads_feedback_variant_busy",
            ),
        )
    }

    // ---- Enh 3: AI queue_refused status ----

    @Test
    fun batchStatusQueueRefusedTruth() {
        // Candidates found, queue refused all: exact
        // count, never no_candidates.
        assertEquals(
            "queue_refused_3",
            AiSongsPolicy.batchStatus(
                0, 0, 0, 0, null, notAdded = 3,
            ),
        )
        assertEquals(
            "queue_refused_2_NAAT",
            AiSongsPolicy.batchStatus(
                0, 0, 0, 0, ContentCategory.NAAT,
                notAdded = 2,
            ),
        )
        // Some already + some refused: not dressed as
        // already_queued.
        assertEquals(
            "queue_refused_1",
            AiSongsPolicy.batchStatus(
                0, 0, 0, 4, null, notAdded = 1,
            ),
        )
        // Landed songs keep their status; refusals that
        // were backfilled past do not rewrite it.
        assertEquals(
            "added_5",
            AiSongsPolicy.batchStatus(
                5, 0, 0, 0, null, notAdded = 2,
            ),
        )
        // No refusals: old grammar exactly as before.
        assertEquals(
            "no_candidates",
            AiSongsPolicy.batchStatus(0, 0, 0, 0, null),
        )
        assertEquals(
            "already_queued_SONGS",
            AiSongsPolicy.batchStatus(
                0, 0, 0, 4, ContentCategory.SONGS,
            ),
        )
        assertEquals(
            "search_failed",
            AiSongsPolicy.batchStatus(
                0, 0, 0, 0, null, searchFailed = true,
            ),
        )
    }

    @Test
    fun queueRefusedBackoffAndUiMapping() {
        val now = 10_000_000_000L
        assertTrue(
            AiSongsPolicy.searchBackoffActive(
                "queue_refused_3", now - 60_000L, now,
            ),
        )
        assertFalse(
            AiSongsPolicy.searchBackoffActive(
                "queue_refused_3",
                now - AiSongsPolicy.SEARCH_BACKOFF_MS - 1,
                now,
            ),
        )
        // Forced-category status rests no daily run,
        // exactly like the other suffixed statuses.
        assertFalse(
            AiSongsPolicy.searchBackoffActive(
                "queue_refused_3_SONGS", now - 60_000L, now,
            ),
        )
        assertEquals(
            R.string.ai_reason_queue_refused,
            aiReasonRes("queue_refused_3"),
        )
        val more = aiMoreStatusText("queue_refused_3_NAAT")
        assertEquals(
            R.string.ai_more_queue_refused_count, more.res,
        )
        assertEquals(listOf(3), more.args)
        // EN/UR parity for every new string in this
        // slice (salees Urdu, aap-form where addressed).
        for (name in listOf(
            "ai_reason_queue_refused",
            "ai_more_queue_refused_count",
            "downloads_feedback_variant_busy",
        )) {
            assertTrue(
                "EN missing $name",
                resSource("values/strings.xml")
                    .contains("name=\"$name\""),
            )
            assertTrue(
                "UR missing $name",
                resSource("values-ur/strings.xml")
                    .contains("name=\"$name\""),
            )
        }
    }
}
