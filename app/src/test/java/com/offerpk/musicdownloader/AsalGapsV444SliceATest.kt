package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.download.AiJobOrigin
import com.offerpk.musicdownloader.download.BatchLinkIntake
import com.offerpk.musicdownloader.download.DownloadQueue
import com.offerpk.musicdownloader.download.DownloadQueueUx
import com.offerpk.musicdownloader.download.DownloadState
import com.offerpk.musicdownloader.download.ShareNetworkPolicy
import com.offerpk.musicdownloader.download.WaitingJobs
import com.offerpk.musicdownloader.download.WaitingSlot
import com.offerpk.musicdownloader.update.InstallClaimPolicy
import com.offerpk.musicdownloader.update.LatestRelease
import com.offerpk.musicdownloader.update.UpdateState
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.44 slice A asal gaps: waiting job never
 * overwritten (spill exact / Error / Duplicate),
 * gate dialog + status card exact identity,
 * updater Later claim race, batch same-line
 * category, share engine-ready/captive, queue
 * attempt identity. Pure rules + source anchors.
 */
class AsalGapsV444SliceATest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
            File("app/src/main/java/com/offerpk/musicdownloader/$rel"),
            File("../app/src/main/java/com/offerpk/musicdownloader/$rel"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $rel")
    }

    private val origin = AiJobOrigin(
        "aaaaaaaaaaa", ContentCategory.NAAT,
    )

    private fun waitingBudget() = DownloadState.QueuedForBudget(
        url = "https://www.youtube.com/watch?v=aaaaaaaaaaa",
        category = ContentCategory.NAAT,
        options = "opt-naat",
        wifiOnly = true,
        aiOrigin = origin,
        manualAsk = true,
    )

    // ---- Core 1: waiting occupied + spill exact ----

    @Test fun waitingSlotIsOccupiedAndErrorCannotPublish() {
        assertTrue(WaitingSlot.occupied(waitingBudget(), false))
        assertTrue(
            WaitingSlot.occupied(DownloadState.Idle, true),
        )
        assertFalse(
            WaitingSlot.occupied(DownloadState.Idle, false),
        )
        val flow = MutableStateFlow<DownloadState>(
            waitingBudget(),
        )
        // Error / Duplicate / Idle publish over waiting: no.
        assertFalse(
            WaitingSlot.publishUnlessOccupied(
                flow, { false },
                DownloadState.Error("bad link"),
            ),
        )
        assertTrue(flow.value is DownloadState.QueuedForBudget)
        assertFalse(
            WaitingSlot.publishUnlessOccupied(
                flow, { false }, DownloadState.Idle,
            ),
        )
        assertTrue(flow.value is DownloadState.QueuedForBudget)
        // Unoccupied: publishes.
        val idle = MutableStateFlow<DownloadState>(
            DownloadState.Idle,
        )
        assertTrue(
            WaitingSlot.publishUnlessOccupied(
                idle, { false },
                DownloadState.Error("bad link"),
            ),
        )
        assertTrue(idle.value is DownloadState.Error)
    }

    @Test fun secondJobSpillsExactWaitingJobToHeld() {
        val flow = MutableStateFlow<DownloadState>(
            waitingBudget(),
        )
        var spilled: WaitingJobs.Job? = null
        val result = WaitingSlot.prepareEnqueue(
            flow, "youtube",
            "https://www.youtube.com/watch?v=bbbbbbbbbbb",
            ContentCategory.SONGS, "opt-songs",
        ) { job -> spilled = job; true }
        assertTrue(result is WaitingSlot.PrepareResult.Ready)
        assertNull(
            (result as WaitingSlot.PrepareResult.Ready).samePair,
        )
        assertEquals(DownloadState.Idle, flow.value)
        val pending = spilled!!.toPendingJob()
        // Gate stamp, category, options, flags exact.
        assertEquals("youtube", pending.owner)
        assertEquals(
            DownloadQueueUx.HeldGate.BUDGET, pending.heldGate,
        )
        assertEquals(ContentCategory.NAAT, pending.category)
        assertEquals("opt-naat", pending.options)
        assertTrue(pending.wifiOnly)
        assertEquals(origin, pending.aiOrigin)
        assertTrue(pending.manualAsk)
        assertFalse(pending.gateOverride)
    }

    @Test fun spillRefusedKeepsWaitingAndRefusesEnqueue() {
        val flow = MutableStateFlow<DownloadState>(
            waitingBudget(),
        )
        val result = WaitingSlot.prepareEnqueue(
            flow, "youtube",
            "https://www.youtube.com/watch?v=bbbbbbbbbbb",
            ContentCategory.SONGS, "opt-songs",
        ) { false }
        assertEquals(
            WaitingSlot.PrepareResult.Refused, result,
        )
        // Waiting job untouched, nothing deleted.
        assertEquals(waitingBudget(), flow.value)
    }

    @Test fun samePairUngatedClaimsWaitingNoHeldDuplicate() {
        val flow = MutableStateFlow<DownloadState>(
            waitingBudget(),
        )
        var spillCalled = false
        val result = WaitingSlot.prepareEnqueue(
            flow, "youtube", waitingBudget().url,
            ContentCategory.NAAT, "opt-naat",
        ) { spillCalled = true; true }
        assertFalse(spillCalled)
        val samePair =
            (result as WaitingSlot.PrepareResult.Ready).samePair
        assertEquals("opt-naat", samePair!!.options)
        assertTrue(samePair.wifiOnly)
        assertEquals(origin, samePair.aiOrigin)
        assertTrue(samePair.manualAsk)
        assertEquals(DownloadState.Idle, flow.value)
    }

    @Test fun samePairClaimMergesStricterFlags() {
        val flow = MutableStateFlow<DownloadState>(
            DownloadState.QueuedForWifi(
                "https://www.youtube.com/watch?v=aaaaaaaaaaa",
                ContentCategory.NAAT, "opt-naat",
                wifiOnly = false, aiOrigin = null,
                manualAsk = false,
            ),
        )
        // Re-claim same pair, stricter, queue busy:
        // one waiting job, merged flags, latest gate.
        assertTrue(
            WaitingSlot.claim(
                flow, waitingBudget(),
                busy = { true },
                url = waitingBudget().url,
                category = ContentCategory.NAAT,
                options = "opt-naat",
            ),
        )
        val merged = flow.value as DownloadState.QueuedForBudget
        assertTrue(merged.wifiOnly)
        assertEquals(origin, merged.aiOrigin)
        assertTrue(merged.manualAsk)
        // Plain re-claim never loosens the stricter copy.
        assertTrue(
            WaitingSlot.claim(
                flow,
                DownloadState.QueuedForWifi(
                    waitingBudget().url,
                    ContentCategory.NAAT, "opt-naat",
                ),
                busy = { false },
                url = waitingBudget().url,
                category = ContentCategory.NAAT,
                options = "opt-naat",
            ),
        )
        val kept = flow.value as DownloadState.QueuedForWifi
        assertTrue(kept.wifiOnly)
        assertEquals(origin, kept.aiOrigin)
        assertTrue(kept.manualAsk)
        // Different pair never claims over waiting.
        assertFalse(
            WaitingSlot.claim(
                flow,
                DownloadState.QueuedForWifi(
                    "https://www.youtube.com/watch?v=bbbbbbbbbbb",
                    ContentCategory.SONGS, "opt-songs",
                ),
                busy = { false },
                url = "https://www.youtube.com/watch?v=bbbbbbbbbbb",
                category = ContentCategory.SONGS,
                options = "opt-songs",
            ),
        )
    }

    @Test fun enginesGuardErrorDuplicateAndSpill() {
        val yt = source("download/DownloadEngine.kt")
        assertTrue(yt.contains("publishUnlessOccupied"))
        assertTrue(yt.contains("prepareEnqueue"))
        assertTrue(yt.contains("spillWaitingJob"))
        assertTrue(yt.contains("HELD_REFUSED_FULL"))
        // Duplicate held path when occupied.
        assertTrue(yt.contains("duplicateCheckMayPublish"))
        listOf(
            "download/FacebookVideoEngine.kt",
            "download/TikTokAudioEngine.kt",
        ).forEach { rel ->
            val src = source(rel)
            assertTrue(rel, src.contains("prepareEnqueue"))
            assertTrue(rel, src.contains("publishUnlessOccupied"))
            assertTrue(rel, src.contains("toPendingJob()"))
        }
        // Mirror uses the same exact identity.
        assertTrue(
            source("MusicApp.kt").contains("toPendingJob()"),
        )
    }

    // ---- Core 2: exact gate identity ----

    @Test fun anywayAndCancelNeedExactJob() {
        val job = WaitingJobs.jobFor(
            "youtube", waitingBudget(),
        )!!
        val flow = MutableStateFlow<DownloadState>(
            waitingBudget(),
        )
        // Every mismatch is a no-op.
        listOf(
            job.copy(owner = "facebook"),
            job.copy(category = ContentCategory.SONGS),
            job.copy(options = "opt-other"),
            job.copy(gate = WaitingJobs.Gate.WIFI),
            job.copy(wifiOnly = false),
            job.copy(manualAsk = false),
            job.copy(aiOrigin = null),
            job.copy(url = "https://example.com/other"),
        ).forEach { wrong ->
            assertFalse(
                WaitingSlot.claimForStartJob(
                    flow, "youtube", wrong,
                ),
            )
            assertFalse(
                WaitingSlot.cancelJob(flow, "youtube", wrong),
            )
            assertEquals(waitingBudget(), flow.value)
        }
        // Exact job claims for start exactly once.
        assertTrue(
            WaitingSlot.claimForStartJob(flow, "youtube", job),
        )
        assertEquals(DownloadState.Idle, flow.value)
        assertFalse(
            WaitingSlot.claimForStartJob(flow, "youtube", job),
        )
        // Exact cancel.
        flow.value = waitingBudget()
        assertTrue(WaitingSlot.cancelJob(flow, "youtube", job))
        assertEquals(DownloadState.Idle, flow.value)
    }

    @Test fun dialogAndCardsPassExactJob() {
        val dialog = source("ui/GateWaitingDialog.kt")
        assertTrue(dialog.contains("owner: String"))
        assertTrue(dialog.contains("(WaitingJobs.Job) -> Unit"))
        assertTrue(dialog.contains("onDownloadNowAnyway(job)"))
        assertTrue(dialog.contains("onCancelWaiting(job)"))
        listOf(
            "ui/DownloadScreen.kt" to "youtube",
            "ui/FacebookScreen.kt" to "facebook",
            "ui/TikTokScreen.kt" to "tiktok",
        ).forEach { (rel, owner) ->
            val src = source(rel)
            assertTrue(rel, src.contains("owner = \"$owner\""))
            assertTrue(
                rel,
                src.contains("viewModel.downloadNowAnyway(job)"),
            )
            assertTrue(
                rel,
                src.contains("viewModel.cancelWaiting(job)"),
            )
            assertTrue(rel, src.contains("WaitingJobs.jobFor("))
            assertFalse(rel, src.contains("cancelWaiting()"))
        }
        listOf(
            "download/DownloadEngine.kt",
            "download/FacebookVideoEngine.kt",
            "download/TikTokAudioEngine.kt",
        ).forEach { rel ->
            val src = source(rel)
            assertTrue(
                rel,
                src.contains(
                    "fun downloadNowAnyway(job: WaitingJobs.Job)",
                ),
            )
            assertTrue(
                rel,
                src.contains(
                    "fun cancelWaiting(job: WaitingJobs.Job)",
                ),
            )
            assertTrue(rel, src.contains("claimForStartJob"))
            assertTrue(rel, src.contains("WaitingSlot.cancelJob"))
        }
    }

    // ---- Core 3: updater Later claim ----

    private fun release(code: Long = 247L) = LatestRelease(
        versionCode = code,
        versionName = "4.44",
        apkUrl = "https://example.com/app.apk",
        apkSha256 = "abc123",
        apkSizeBytes = 1000L,
    )

    @Test fun installClaimLiveOnlyWhileExact() {
        val file = File("/tmp/updates/app.apk")
        val state = UpdateState.ReadyToInstall(file, "4.44")
        val claim = InstallClaimPolicy.claim(
            7L, state, file, release(),
        )
        assertTrue(
            InstallClaimPolicy.isLive(
                claim, 7L, state, release(),
            ),
        )
        // Dismiss invalidated the generation.
        assertFalse(
            InstallClaimPolicy.isLive(
                claim, 8L, UpdateState.Idle, release(),
            ),
        )
        // State moved on.
        assertFalse(
            InstallClaimPolicy.isLive(
                claim, 7L, UpdateState.Idle, release(),
            ),
        )
        // Release changed.
        assertFalse(
            InstallClaimPolicy.isLive(
                claim, 7L, state, release(code = 248L),
            ),
        )
        assertFalse(
            InstallClaimPolicy.isLive(
                claim, 7L, state, null,
            ),
        )
        // File identity exact.
        assertTrue(InstallClaimPolicy.fileMatches(claim, file))
        assertFalse(
            InstallClaimPolicy.fileMatches(
                claim, File("/tmp/updates/other.apk"),
            ),
        )
    }

    @Test fun updaterRechecksClaimEverywhere() {
        val src = source("update/UpdateViewModel.kt")
        assertTrue(src.contains("newInstallClaim"))
        assertTrue(src.contains("publishIfClaimLive"))
        // dismiss invalidates atomically.
        val dismiss = src.substringAfter("fun dismiss()")
        assertTrue(
            dismiss.contains(
                "installClaimGeneration.incrementAndGet()",
            ),
        )
        // Settings-return: claim + space check.
        val settingsReturn =
            src.substringAfter("fun onReturnedFromSettings()")
                .substringBefore("fun manualInstall()")
        assertTrue(settingsReturn.contains("newInstallClaim"))
        assertTrue(settingsReturn.contains("installSpaceOk"))
        assertTrue(settingsReturn.contains("publishIfClaimLive"))
        // installUpdate: guarded delete + commit.
        val install = src.substringAfter("fun installUpdate(")
            .substringBefore("private fun installDefaultRoute")
        assertTrue(install.contains("fileMatches(claim, file)"))
        assertTrue(install.contains("publishIfClaimLive"))
    }

    // ---- Core 4: batch same-line category ----

    @Test fun sameLineHintsSegmentedByNeighbourLinks() {
        val result = BatchLinkIntake.parse(
            "Naat Sharif https://youtu.be/aaaaaaaaaaa " +
                "Qawwali night https://youtu.be/bbbbbbbbbbb",
        )
        assertEquals(2, result.readyItems.size)
        // Second link: only its own segment.
        assertTrue(
            result.readyItems[1].titleHint.contains("Qawwali"),
        )
        assertFalse(
            result.readyItems[1].titleHint.contains("Naat"),
        )
        assertEquals(
            ContentCategory.QAWWALI,
            BatchLinkIntake.hintCategory(
                result.readyItems[1].titleHint,
            ),
        )
        // First link segment carries conflicting
        // evidence: category null, real title decides.
        assertNull(
            BatchLinkIntake.hintCategory(
                result.readyItems[0].titleHint,
            ),
        )
    }

    @Test fun hintCategoryConflictNullExplicitUnchanged() {
        assertEquals(
            ContentCategory.NAAT,
            BatchLinkIntake.hintCategory("Naat Sharif"),
        )
        assertEquals(
            ContentCategory.QAWWALI,
            BatchLinkIntake.hintCategory("Qawwali night"),
        )
        assertNull(
            BatchLinkIntake.hintCategory("Naat and Qawwali"),
        )
        assertNull(BatchLinkIntake.hintCategory("نعت قوالی"))
        assertNull(BatchLinkIntake.hintCategory("hello"))
        assertNull(BatchLinkIntake.hintCategory(""))
        // Explicit batch category rides unchanged even
        // over a conflicting hint.
        val explicit = BatchLinkIntake.parse(
            "Naat https://youtu.be/aaaaaaaaaaa Qawwali " +
                "https://youtu.be/bbbbbbbbbbb",
            category = ContentCategory.NAAT,
        )
        assertEquals(ContentCategory.NAAT, explicit.category)
        assertTrue(
            explicit.readyItems.all {
                it.category == ContentCategory.NAAT
            },
        )
        assertTrue(
            source("MainActivity.kt")
                .contains("intake.category ?:"),
        )
    }

    // ---- Enh 1: share ready/captive/held exact ----

    @Test fun captiveOrUnvalidatedIsNotOnline() {
        assertTrue(ShareNetworkPolicy.isOnline(true, true, false))
        assertFalse(ShareNetworkPolicy.isOnline(true, false, false))
        assertFalse(ShareNetworkPolicy.isOnline(true, true, true))
        assertFalse(ShareNetworkPolicy.isOnline(false, true, false))
    }

    @Test fun shareDownloadEnabledAndHeldExact() {
        val share = source("ShareActivity.kt")
        // Manual Download enabled even engine not-ready.
        assertTrue(share.contains("enabled = !started"))
        assertFalse(share.contains("enabled = engineReady"))
        // Bounded wait + held fallback reachable.
        assertTrue(share.contains("ENGINE_WAIT_MS"))
        assertTrue(share.contains("saveHeldFallback"))
        // Validated/captive check.
        assertTrue(share.contains("NET_CAPABILITY_VALIDATED"))
        assertTrue(
            share.contains("NET_CAPABILITY_CAPTIVE_PORTAL"),
        )
        // Category/format preserved in held.
        assertTrue(share.contains("heldOptionsFor"))
        assertTrue(share.contains("manualAsk = true"))
    }

    // ---- Enh 2: queue attempt identity ----

    private fun historyRow(
        generation: Long,
        status: DownloadQueue.JobStatus =
            DownloadQueue.JobStatus.FAILED,
    ) = DownloadQueue.Snapshot(
        owner = "youtube",
        label = "YouTube download",
        url = "https://www.youtube.com/watch?v=aaaaaaaaaaa",
        status = status,
        state = DownloadState.Error("failed"),
        category = ContentCategory.NAAT,
        options = "opt-naat",
        generation = generation,
    )

    @Test fun alreadyRecordedIsAttemptSpecific() {
        val rows = listOf(historyRow(generation = 3L))
        // Same attempt recorded.
        assertTrue(
            DownloadQueue.alreadyRecordedForAttempt(
                rows, "youtube", rows[0].url,
                ContentCategory.NAAT, "opt-naat", 3L,
            ),
        )
        // New attempt (auto-retry fresh generation):
        // old row does not hide its failure.
        assertFalse(
            DownloadQueue.alreadyRecordedForAttempt(
                rows, "youtube", rows[0].url,
                ContentCategory.NAAT, "opt-naat", 4L,
            ),
        )
        // Queued/active rows and generation 0 never count.
        assertFalse(
            DownloadQueue.alreadyRecordedForAttempt(
                listOf(
                    historyRow(
                        3L, DownloadQueue.JobStatus.QUEUED,
                    ),
                ),
                "youtube", rows[0].url,
                ContentCategory.NAAT, "opt-naat", 3L,
            ),
        )
        assertFalse(
            DownloadQueue.alreadyRecordedForAttempt(
                rows, "youtube", rows[0].url,
                ContentCategory.NAAT, "opt-naat", 0L,
            ),
        )
    }

    @Test fun retryFreshGenerationAndHistoryGeneration() {
        val queue = source("download/DownloadQueue.kt")
        // Enqueue + auto-retry requeue both assign fresh.
        assertTrue(
            queue.split("task.generation = ++nextTaskGeneration")
                .size >= 3,
        )
        // Terminal + catch history rows carry generation.
        assertTrue(
            queue.split("generation = task.generation")
                .size >= 3,
        )
        assertTrue(queue.contains("alreadyRecordedForAttempt"))
    }
}
