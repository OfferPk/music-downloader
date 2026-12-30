package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.download.DownloadQueueUx
import com.offerpk.musicdownloader.download.DownloadState
import com.offerpk.musicdownloader.download.PodcastDownloadStatus
import com.offerpk.musicdownloader.download.PodcastEpisode
import com.offerpk.musicdownloader.download.PodcastForegroundPolicy
import com.offerpk.musicdownloader.download.PodcastWifiParkPolicy
import com.offerpk.musicdownloader.download.UsageAccumulator
import com.offerpk.musicdownloader.download.WaitingJobs
import com.offerpk.musicdownloader.update.UpdateDownloadPolicy
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.41 slice A asal gaps: retry / duplicate-anyway
 * mints no gate grant (live grant + Wi-Fi flag
 * carry for every owner), updater Later unregisters
 * the gate wake and a check release change clears /
 * re-arms it by generation, podcast park flap-
 * confirm + foreground count truth, updater usage
 * accumulator reuse with park/finish/fail flush,
 * time-bound gate recheck, podcast cancel/error/
 * stall buffered-usage flush. Pure rules + anchors.
 */
class AsalGapsV441SliceATest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
            File("app/src/main/java/com/offerpk/musicdownloader/$rel"),
            File("../app/src/main/java/com/offerpk/musicdownloader/$rel"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $rel")
    }

    private fun episode(
        id: String,
        status: PodcastDownloadStatus,
        autoWifiOnly: Boolean = false,
    ) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = "Episode $id",
        status = status,
        autoWifiOnly = autoWifiOnly,
    )

    // ---- Core 1: retry/duplicate grant truth ----

    @Test fun downloadAnywayMintsNoGrantByDefault() {
        val engine = source("download/DownloadEngine.kt")
        val fn = engine.substringAfter("fun downloadAnyway(")
            .substringBefore("private fun enqueueDownload(")
        assertTrue(fn.contains("gateOverride: Boolean = false"))
        assertTrue(fn.contains("wifiOnly: Boolean = false"))
        assertTrue(fn.contains("gateOverride = gateOverride"))
        assertTrue(fn.contains("wifiOnly = wifiOnly"))
        // No self-minted fresh grant remains here.
        assertFalse(fn.contains("gateOverride = true"))
        assertFalse(fn.contains("System.currentTimeMillis()"))
    }

    @Test fun duplicateStateCarriesWifiAndGrant() {
        val dup = DownloadState.Duplicate(
            title = "t", songId = 1L,
            url = "https://www.youtube.com/watch?v=x",
            category = ContentCategory.NAAT,
            options = "yt192",
            wifiOnly = true,
            gateOverride = true,
            gateOverrideAtMs = 123L,
        )
        assertTrue(dup.wifiOnly)
        assertTrue(dup.gateOverride)
        assertEquals(123L, dup.gateOverrideAtMs)
        assertEquals(ContentCategory.NAAT, dup.category)
        // Defaults: a plain manual duplicate has no
        // grant and no Wi-Fi flag to invent.
        val plain = DownloadState.Duplicate("t", 1L, "u")
        assertFalse(plain.wifiOnly)
        assertFalse(plain.gateOverride)
        val engine = source("download/DownloadEngine.kt")
        assertTrue(engine.contains("wifiOnly = wifiOnly,"))
        val screen = source("ui/DownloadScreen.kt")
        assertTrue(screen.contains("gateOverride ="))
        assertTrue(screen.contains("s.gateOverride"))
        assertTrue(screen.contains("wifiOnly = s.wifiOnly"))
    }

    @Test fun retryCarriesGrantAndWifiForEveryOwner() {
        val main = source("MainActivity.kt")
        // Facebook + TikTok + shared + YouTube retry.
        assertTrue(
            main.split("wifiOnly = job.wifiOnly").size - 1 >= 4,
        )
        assertTrue(main.contains("gateOverride = retryGrant"))
        // Waiting-now carries the waiting Wi-Fi flag.
        assertTrue(
            main.split("waiting.owner")
                .size - 1 >= 2,
        )
        // Live grant only: expired retry grant is
        // false before any owner is called.
        val now = 10_000_000_000L
        val expired = DownloadQueueUx.PendingJob(
            owner = "youtube", url = "u",
            gateOverride = true,
            gateOverrideAtMs = now -
                DownloadQueueUx.GATE_OVERRIDE_TTL_MS - 1L,
            wifiOnly = true,
        )
        assertFalse(
            DownloadQueueUx.effectiveGateOverride(expired, now),
        )
        val live = expired.copy(gateOverrideAtMs = now - 1_000L)
        assertTrue(
            DownloadQueueUx.effectiveGateOverride(live, now),
        )
    }

    @Test fun waitingJobsCarryWifiOnly() {
        val jobs = WaitingJobs.fromStates(
            youtube = DownloadState.QueuedForWifi(
                "https://youtube.example/watch?v=1",
                ContentCategory.SONGS, "yt192",
                wifiOnly = true,
            ),
            facebook = DownloadState.QueuedForBudget(
                "https://facebook.example/watch/2",
                ContentCategory.NAAT, "AUDIO:P128",
                wifiOnly = false,
            ),
            tiktok = DownloadState.QueuedForSchedule(
                "https://tiktok.example/v/3",
                ContentCategory.QAWWALI, options = "tt:mp3_128",
                wifiOnly = true,
            ),
        )
        assertEquals(listOf(true, false, true), jobs.map { it.wifiOnly })
        // Pair identity untouched.
        assertEquals(
            listOf(
                ContentCategory.SONGS, ContentCategory.NAAT,
                ContentCategory.QAWWALI,
            ),
            jobs.map { it.category },
        )
    }

    @Test fun heldAndWaitingStartsCarryWifiOnly() {
        for (rel in listOf(
            "download/DownloadEngine.kt",
            "download/FacebookVideoEngine.kt",
            "download/TikTokAudioEngine.kt",
        )) {
            val src = source(rel)
            assertTrue(rel, src.contains("wifiOnly = job.wifiOnly"))
            assertTrue(
                rel, src.contains("wifiOnly = waitingWifiOnly"),
            )
            // Warned tap grant stays explicit.
            assertTrue(
                rel, src.contains("explicitGateOverride = true"),
            )
        }
    }

    // ---- Core 2: updater gate wake lifecycle ----

    @Test fun dismissUnregistersGateWake() {
        val vm = source("update/UpdateViewModel.kt")
        val dismiss = vm.substringAfter("fun dismiss() {")
            .substringBefore("private fun updatesDir(")
        assertTrue(dismiss.contains("unregisterGateWake(clearPark = true)"))
        // Downloading/Installing hide-only branches
        // come before the unregistering else branch.
        assertTrue(
            dismiss.indexOf("UpdateState.Downloading") <
                dismiss.indexOf("unregisterGateWake(clearPark = true)"),
        )
    }

    @Test fun checkReleaseChangeClearsOrRearmsWake() {
        val vm = source("update/UpdateViewModel.kt")
        assertTrue(vm.contains("gateWakeGeneration"))
        assertTrue(vm.contains("recheckGateWake(generation)"))
        assertTrue(
            vm.contains("checkedRelease == gateWakeRelease"),
        )
        assertTrue(vm.contains("registerGateWake(checkedRelease)"))
        // Superseded arm can never wake.
        assertTrue(
            vm.contains(
                "generation != gateWakeGeneration.get()",
            ),
        )
    }

    // ---- Enhancement 3: podcast park + count ----

    @Test fun podcastParkNeedsFlapConfirmTruth() {
        val gated = episode(
            "a", PodcastDownloadStatus.DOWNLOADING,
            autoWifiOnly = true,
        )
        // First metered reading arms.
        assertTrue(
            PodcastWifiParkPolicy.shouldArm(
                gated, globalWifiOnly = false, metered = true,
            ),
        )
        // Still gated + metered at confirm: parks.
        assertTrue(
            PodcastWifiParkPolicy.parkConfirmed(
                armedEpisodeId = "a",
                activeEpisodeId = "a",
                episodeNow = gated,
                globalWifiOnlyNow = false,
                meteredNow = true,
            ),
        )
        // Roam healed inside the window: no park.
        assertFalse(
            PodcastWifiParkPolicy.parkConfirmed(
                "a", "a", gated,
                globalWifiOnlyNow = false,
                meteredNow = false,
            ),
        )
        // Episode finished/cancelled: no park.
        assertFalse(
            PodcastWifiParkPolicy.parkConfirmed(
                "a", null,
                gated.copy(
                    status = PodcastDownloadStatus.DOWNLOADED,
                ),
                globalWifiOnlyNow = true,
                meteredNow = true,
            ),
        )
        // A different episode is active now: no park.
        assertFalse(
            PodcastWifiParkPolicy.parkConfirmed(
                "a", "b", gated,
                globalWifiOnlyNow = true,
                meteredNow = true,
            ),
        )
    }

    @Test fun manualUngatedPodcastNeverParks() {
        val manual = episode(
            "m", PodcastDownloadStatus.DOWNLOADING,
            autoWifiOnly = false,
        )
        assertFalse(
            PodcastWifiParkPolicy.shouldArm(
                manual, globalWifiOnly = false, metered = true,
            ),
        )
        assertFalse(
            PodcastWifiParkPolicy.parkConfirmed(
                "m", "m", manual,
                globalWifiOnlyNow = false,
                meteredNow = true,
            ),
        )
        // Global rule on: gated, confirm may park.
        assertTrue(
            PodcastWifiParkPolicy.shouldArm(
                manual, globalWifiOnly = true, metered = true,
            ),
        )
        val manager = source("download/PodcastDownloadManager.kt")
        assertTrue(manager.contains("PARK_CONFIRM_DELAY_MS"))
        assertTrue(manager.contains("cancelParkConfirm()"))
    }

    @Test fun foregroundCountsNeverDouble() {
        val status = PodcastForegroundPolicy.from(
            listOf(
                episode("a", PodcastDownloadStatus.DOWNLOADING),
                episode("b", PodcastDownloadStatus.QUEUED),
                episode("c", PodcastDownloadStatus.WAITING_WIFI),
                episode("d", PodcastDownloadStatus.WAITING_BUDGET),
            ),
            wifiBlocked = true,
        )
        // b + d queued, c waiting: total behind = 3.
        assertEquals(2, status?.queuedCount)
        assertEquals(1, status?.waitingWifiCount)
        // Next-only waiting episode: neither count.
        val nextOnly = PodcastForegroundPolicy.from(
            listOf(
                episode("a", PodcastDownloadStatus.WAITING_WIFI),
                episode("b", PodcastDownloadStatus.WAITING_WIFI),
            ),
            wifiBlocked = false,
        )
        assertEquals(0, nextOnly?.queuedCount)
        assertEquals(1, nextOnly?.waitingWifiCount)
    }

    // ---- Enhancement 4: usage flush + recheck bound ----

    @Test fun gateRecheckIsByteAndTimeBound() {
        val bytes = UpdateDownloadPolicy.GATE_RECHECK_BYTES
        val after = UpdateDownloadPolicy.GATE_RECHECK_AFTER_MS
        assertTrue(UpdateDownloadPolicy.gateRecheckDue(bytes, 0L))
        assertTrue(UpdateDownloadPolicy.gateRecheckDue(1L, after))
        assertFalse(
            UpdateDownloadPolicy.gateRecheckDue(1L, after - 1L),
        )
        // No bytes moving: time alone never rechecks.
        assertFalse(UpdateDownloadPolicy.gateRecheckDue(0L, after * 10))
        // Backwards clock alone never rechecks.
        assertFalse(UpdateDownloadPolicy.gateRecheckDue(1L, -5_000L))
        val vm = source("update/UpdateViewModel.kt")
        assertTrue(vm.contains("gateRecheckDue("))
    }

    @Test fun updaterReusesAccumulatorAndFlushes() {
        // Accumulator truth the updater now shares:
        // buffered tail flushes exactly once.
        val acc = UsageAccumulator()
        assertEquals(
            0L,
            acc.add(64L * 1024L, 1_000L, "2026-12-30", "2026-12")
                .sumOf { it.bytes },
        )
        assertEquals(64L * 1024L, acc.flush().sumOf { it.bytes })
        assertEquals(0L, acc.flush().sumOf { it.bytes })
        val vm = source("update/UpdateViewModel.kt")
        assertTrue(vm.contains("UsageAccumulator()"))
        assertTrue(vm.contains("fun flushUpdateUsage()"))
        // Park, cancel-park, finish/fail finally,
        // gate park and cleared all flush.
        assertTrue(
            vm.split("flushUpdateUsage()").size - 1 >= 5,
        )
        assertTrue(vm.contains("} finally {"))
    }

    @Test fun podcastTerminalPathsFlushBufferedUsage() {
        val engine = source("download/DownloadEngine.kt")
        val cancel = engine
            .substringAfter("fun cancelPodcastDownload() {")
            .substringBefore("fun downloadSharedAudio(")
        assertTrue(cancel.contains("flushUsageAccumulator()"))
        // Error catches flush too (failure + throwable
        // + cancellation), done keeps its tail flush.
        val podcast = engine
            .substringAfter("fun downloadPodcastEpisode(")
            .substringBefore("fun cancelPodcastDownload() {")
        assertTrue(
            podcast.split("flushUsageAccumulator()")
                .size - 1 >= 3,
        )
        assertTrue(podcast.contains("flushUsage(PODCAST_OWNER"))
        val manager = source("download/PodcastDownloadManager.kt")
        // Stall + cancel route through the flushing
        // engine cancel; error flushes in manager too.
        assertTrue(manager.contains("eng.flushUsageAccumulator()"))
    }
}
