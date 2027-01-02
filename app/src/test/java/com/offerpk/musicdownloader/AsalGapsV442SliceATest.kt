package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.download.BatchLinkIntake
import com.offerpk.musicdownloader.download.BatchLinkStatus
import com.offerpk.musicdownloader.download.DownloadQueueUx
import com.offerpk.musicdownloader.download.DownloadState
import com.offerpk.musicdownloader.download.SensitiveLinkPolicy
import com.offerpk.musicdownloader.download.WaitingSlot
import com.offerpk.musicdownloader.download.extractFirstUrl
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.42 slice A asal gaps: waiting-slot atomic claim
 * (concurrent gate-ejects cannot overwrite the first
 * held job), exact-state CAS release (cancelled job
 * never resurrects, stale caller never Idles a newer
 * waiting job), gate dialog dismiss = Later (job stays
 * waiting, Cancel drains via cancelWaiting), share
 * onNewIntent + offline held save + sheet-local
 * format, scheduler wake only for real schedule-held
 * jobs, and one sensitive-link policy (fragment /
 * key / auth / jwt / code / X-Amz-Signature) that
 * never persists. Pure rules + source anchors.
 */
class AsalGapsV442SliceATest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
            File("app/src/main/java/com/offerpk/musicdownloader/$rel"),
            File("../app/src/main/java/com/offerpk/musicdownloader/$rel"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $rel")
    }

    private fun wifi(url: String, cat: ContentCategory? = null) =
        DownloadState.QueuedForWifi(url, cat, "opt", false)

    // ---- Core 1: atomic waiting-slot claim ----

    @Test fun concurrentClaimsExactlyOneWins() {
        repeat(50) { round ->
            val flow = MutableStateFlow<DownloadState>(
                DownloadState.Idle,
            )
            val urls = (1..8).map {
                "https://www.youtube.com/watch?v=r${round}x$it"
            }
            val pool = Executors.newFixedThreadPool(8)
            val gate = CountDownLatch(1)
            val done = CountDownLatch(urls.size)
            val wins = java.util.Collections
                .synchronizedList(mutableListOf<String>())
            val overflow = java.util.Collections
                .synchronizedList(mutableListOf<String>())
            urls.forEach { url ->
                pool.execute {
                    gate.await()
                    val claimed = WaitingSlot.claim(
                        flow, wifi(url),
                        busy = { false },
                        url = url, category = null,
                        options = "opt",
                    )
                    // Loser overflows to held store: kept.
                    if (claimed) wins.add(url)
                    else overflow.add(url)
                    done.countDown()
                }
            }
            gate.countDown()
            assertTrue(done.await(10, TimeUnit.SECONDS))
            pool.shutdownNow()
            assertEquals(1, wins.size)
            assertEquals(urls.size - 1, overflow.size)
            // The slot holds the winner, nobody overwrote it.
            assertEquals(wins.single(), (flow.value as
                DownloadState.QueuedForWifi).url)
            assertEquals(
                urls.toSet(), (wins + overflow).toSet(),
            )
        }
    }

    @Test fun claimRefusesBusyAndOtherHeldPair() {
        val flow = MutableStateFlow<DownloadState>(
            wifi("https://www.youtube.com/watch?v=a", ContentCategory.SONGS),
        )
        // Same link, Naat copy: other pair, must overflow.
        assertFalse(
            WaitingSlot.claim(
                flow,
                wifi(
                    "https://www.youtube.com/watch?v=a",
                    ContentCategory.NAAT,
                ),
                busy = { false },
                url = "https://www.youtube.com/watch?v=a",
                category = ContentCategory.NAAT,
                options = "opt",
            ),
        )
        // Busy owner, same pair: v4.44 claim merges
        // stricter flags instead of overflowing.
        assertTrue(
            WaitingSlot.claim(
                flow,
                wifi(
                    "https://www.youtube.com/watch?v=a",
                    ContentCategory.SONGS,
                ),
                busy = { true },
                url = "https://www.youtube.com/watch?v=a",
                category = ContentCategory.SONGS,
                options = "opt",
            ),
        )
        // Original held job untouched.
        assertEquals(
            ContentCategory.SONGS,
            (flow.value as DownloadState.QueuedForWifi).category,
        )
    }

    @Test fun parkAndSubmitPathsUseAtomicClaim() {
        val engine = source("download/DownloadEngine.kt")
        assertTrue(engine.contains("WaitingSlot.claim("))
        assertFalse(engine.contains("val slotFree"))
        assertFalse(engine.contains("setWaiting"))
        // 6 submit holds in YT+shared, 3 each FB/TikTok.
        assertEquals(
            6, engine.split("val held = WaitingSlot.claim(")
                .size - 1,
        )
        listOf("FacebookVideoEngine", "TikTokAudioEngine")
            .forEach { name ->
                val src = source("download/$name.kt")
                assertEquals(
                    3,
                    src.split("val held = WaitingSlot.claim(")
                        .size - 1,
                )
                assertTrue(src.contains("flow = _state"))
            }
    }

    // ---- Core 2: exact-state CAS release ----

    @Test fun cancelledJobCannotResurrect() {
        val held = wifi("https://www.youtube.com/watch?v=old")
        val flow = MutableStateFlow<DownloadState>(held)
        // User cancels the exact waiting job.
        assertTrue(WaitingSlot.cancelExact(flow, held))
        assertEquals(DownloadState.Idle, flow.value)
        // Stale network caller with the captured state:
        // transition and start claim both refuse.
        assertFalse(
            WaitingSlot.transition(
                flow, held,
                DownloadState.QueuedForBudget(
                    held.url, null, "opt", false,
                ),
            ),
        )
        assertFalse(WaitingSlot.claimForStart(flow, held))
        assertEquals(DownloadState.Idle, flow.value)
    }

    @Test fun staleCallerCannotIdleNewerWaitingJob() {
        val old = wifi("https://www.youtube.com/watch?v=old")
        val newer = wifi("https://www.youtube.com/watch?v=new")
        val flow = MutableStateFlow<DownloadState>(old)
        // Old cancelled, newer job claims the slot.
        assertTrue(WaitingSlot.cancelExact(flow, old))
        assertTrue(
            WaitingSlot.claim(
                flow, newer, busy = { false },
                url = newer.url, category = null,
                options = "opt",
            ),
        )
        // Stale caller for the old job must not Idle the
        // newer one or start the old URL.
        assertFalse(WaitingSlot.claimForStart(flow, old))
        assertFalse(
            WaitingSlot.transition(
                flow, old,
                DownloadState.QueuedForSchedule(
                    old.url, null,
                    options = "opt",
                ),
            ),
        )
        assertEquals(newer, flow.value)
        // The newer job's own caller still wins once.
        assertTrue(WaitingSlot.claimForStart(flow, newer))
        assertFalse(WaitingSlot.claimForStart(flow, newer))
    }

    @Test fun maybeStartPathsUseCapturedCas() {
        listOf(
            "DownloadEngine", "FacebookVideoEngine",
            "TikTokAudioEngine",
        ).forEach { name ->
            val src = source("download/$name.kt")
            assertTrue(
                name,
                src.contains(
                    "WaitingSlot.claimForStart(_state, captured)",
                ),
            )
            assertTrue(
                name,
                src.contains("WaitingSlot.transition("),
            )
            // No re-read-then-Idle release remains in
            // the maybeStart path.
            val maybeStart = src.substringAfter("private fun maybeStart").take(8000)
            assertFalse(
                name,
                maybeStart.contains("val waiting = _state.value"),
            )
        }
    }

    // ---- Core 3: gate dialog Later vs Cancel ----

    @Test fun dialogKeyIsPerJobAndGate() {
        val a = wifi("https://www.youtube.com/watch?v=a")
        val b = wifi("https://www.youtube.com/watch?v=b")
        val aBudget = DownloadState.QueuedForBudget(
            a.url, null, "opt", false,
        )
        assertTrue(
            WaitingSlot.dialogKey(a) != WaitingSlot.dialogKey(b),
        )
        assertTrue(
            WaitingSlot.dialogKey(a) !=
                WaitingSlot.dialogKey(aBudget),
        )
        assertNull(WaitingSlot.dialogKey(DownloadState.Idle))
    }

    @Test fun gateDialogDismissHidesOnlyCancelDrains() {
        val dialog = source("ui/GateWaitingDialog.kt")
        assertTrue(dialog.contains("onDismissRequest = { hiddenKey = key }"))
        assertTrue(dialog.contains("R.string.queued_gate_later"))
        assertTrue(dialog.contains("onCancelWaiting"))
        listOf("DownloadScreen", "FacebookScreen", "TikTokScreen")
            .forEach { name ->
                val src = source("ui/$name.kt")
                assertTrue(name, src.contains("GateWaitingDialog("))
                assertTrue(
                    name,
                    // v4.44: exact job, not unnamed cancel.
                    src.contains(
                        "viewModel.cancelWaiting(job)",
                    ),
                )
                // No gate dialog dismiss cancels any more.
                assertFalse(
                    name,
                    src.contains(
                        "(state as? DownloadState.QueuedForWifi)?.let",
                    ),
                )
            }
    }

    // ---- Core 4: share truth ----

    @Test fun shareHandlesNewIntentOfflineAndLocalFormat() {
        val share = source("ShareActivity.kt")
        assertTrue(share.contains("override fun onNewIntent"))
        assertTrue(share.contains("handleShare(intent)"))
        // Offline: gate-path hold, not toast-and-finish.
        assertTrue(share.contains("wifiOnly = offline"))
        assertTrue(share.contains("R.string.share_saved_offline"))
        assertFalse(share.contains("onFormatChange"))
        // v4.43: format rides the job snapshot; global
        // quality persists only on an accepted outcome.
        assertTrue(share.contains("ShareDownloadOutcome"))
        assertTrue(
            share.contains("app.settings.downloadQuality = format"),
        )
    }

    // ---- Enh 1: scheduler wake truth ----

    @Test fun wakeArmsOnlyForRealScheduleHeld() {
        fun job(
            gate: DownloadQueueUx.HeldGate?,
            url: String = "https://www.youtube.com/watch?v=x",
        ) = DownloadQueueUx.PendingJob(
            "youtube", url, null, null, heldGate = gate,
        )
        val wifiPending = DownloadQueueUx.encodePending(
            listOf(job(DownloadQueueUx.HeldGate.WIFI)),
        )
        val budgetHeld = DownloadQueueUx.encodeHeld(
            listOf(job(DownloadQueueUx.HeldGate.BUDGET)),
        )
        val activePlain = DownloadQueueUx.encodePending(
            listOf(job(null)),
        )
        assertFalse(
            DownloadQueueUx.hasScheduleHeldJob(wifiPending, ""),
        )
        assertFalse(
            DownloadQueueUx.hasScheduleHeldJob("", budgetHeld),
        )
        assertFalse(
            DownloadQueueUx.hasScheduleHeldJob(activePlain, ""),
        )
        assertFalse(DownloadQueueUx.hasScheduleHeldJob("", ""))
        val schedulePending = DownloadQueueUx.encodePending(
            listOf(job(DownloadQueueUx.HeldGate.SCHEDULE)),
        )
        val scheduleHeld = DownloadQueueUx.encodeHeld(
            listOf(job(DownloadQueueUx.HeldGate.SCHEDULE)),
        )
        assertTrue(
            DownloadQueueUx.hasScheduleHeldJob(schedulePending, ""),
        )
        assertTrue(
            DownloadQueueUx.hasScheduleHeldJob(wifiPending, scheduleHeld),
        )
        // Worker + mirror stamp anchors.
        val worker = source("download/DownloadScheduleWorker.kt")
        assertTrue(worker.contains("hasScheduleHeldJob("))
        assertFalse(
            worker.contains("pendingDownloads.isNotBlank()"),
        )
        val engine = source("download/DownloadEngine.kt")
        assertTrue(engine.contains("HeldGate.SCHEDULE"))
        assertTrue(engine.contains("HeldGate.WIFI"))
        assertTrue(engine.contains("HeldGate.BUDGET"))
    }

    // ---- Enh 2: one sensitive-link policy ----

    @Test fun sensitiveShapesAllCaught() {
        val bad = listOf(
            "https://example.com/v#access_token=abc",
            "https://example.com/v#t=1&access_token=abc",
            "https://example.com/v?key=abc",
            "https://example.com/v?auth=abc",
            "https://example.com/v?jwt=abc",
            "https://example.com/v?code=abc",
            "https://example.com/v?X-Amz-Signature=abc",
            "https://example.com/v?x-amz-credential=abc",
            "https://user:pass@example.com/v",
            "https://example.com/v?api_key=abc",
            "https://example.com/v;sessionid=abc",
        )
        bad.forEach {
            assertTrue(it, SensitiveLinkPolicy
                .hasCredentialsOrSensitiveParams(it))
        }
        val clean = listOf(
            "https://www.youtube.com/watch?v=abcdefghijk",
            "https://www.youtube.com/playlist?list=PLabc",
            "https://www.facebook.com/reel/123456",
            "https://example.com/video.mp4?quality=hd",
            // 'monkey='/'keyboard=' are not key=.
            "https://example.com/v?monkey=1&keyboard=2",
        )
        clean.forEach {
            assertFalse(it, SensitiveLinkPolicy
                .hasCredentialsOrSensitiveParams(it))
        }
    }

    @Test fun sensitiveLinkNeverPersistsOrQueues() {
        val tokenUrl =
            "https://example.com/v.mp4#access_token=secret"
        val pending = DownloadQueueUx.encodePending(
            listOf(
                DownloadQueueUx.PendingJob(
                    "youtube", tokenUrl,
                ),
            ),
        )
        assertEquals("", pending)
        val held = DownloadQueueUx.encodeHeld(
            listOf(
                DownloadQueueUx.PendingJob(
                    "youtube", tokenUrl,
                ),
            ),
        )
        assertEquals("", held)
        val failed = DownloadQueueUx.encodeFailed(
            listOf(
                DownloadQueueUx.FailedJob(
                    owner = "youtube", url = tokenUrl,
                ),
            ),
        )
        assertEquals("", failed)
        // Share fallback skips it; batch marks it private.
        assertNull(extractFirstUrl("dekho $tokenUrl"))
        val batch = BatchLinkIntake.parse(
            "https://www.youtube.com/watch?v=abcdefghijk&code=xyz",
        )
        assertEquals(
            BatchLinkStatus.PRIVATE_LOOKING,
            batch.items.single().status,
        )
        // One policy: batch keeps no second list.
        val batchSrc = source("download/BatchLinkIntake.kt")
        assertTrue(batchSrc.contains("SensitiveLinkPolicy"))
        assertFalse(batchSrc.contains("SENSITIVE_PARAM"))
    }
}
