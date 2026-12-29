package com.offerpk.musicdownloader.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.34 download-safety pure rules: queued gate
 * recheck selection, grant expiry at start time,
 * podcast 500 MiB auto halt, network badge truth and
 * foreground re-arm decision. No Android, no files.
 */
class AsalGapsV434DownloadTest {

    // ---- Shared gate evaluator: schedule → Wi-Fi → budget ----

    @Test
    fun gateOrderScheduleBeatsWifiAndBudget() {
        assertEquals(
            DownloadGatePolicy.Block.SCHEDULE,
            DownloadGatePolicy.block(
                scheduleWait = true,
                wifiOnlyEnabled = true,
                metered = true,
                budgetPause = true,
            ),
        )
    }

    @Test
    fun gateWifiBeatsBudget() {
        assertEquals(
            DownloadGatePolicy.Block.WIFI,
            DownloadGatePolicy.block(
                scheduleWait = false,
                wifiOnlyEnabled = true,
                metered = true,
                budgetPause = true,
            ),
        )
    }

    @Test
    fun gateBudgetBlocksWhenWifiOpen() {
        assertEquals(
            DownloadGatePolicy.Block.BUDGET,
            DownloadGatePolicy.block(
                scheduleWait = false,
                wifiOnlyEnabled = true,
                metered = false,
                budgetPause = true,
            ),
        )
    }

    @Test
    fun gateOpenWhenNothingBlocks() {
        assertNull(
            DownloadGatePolicy.block(
                scheduleWait = false,
                wifiOnlyEnabled = false,
                metered = true,
                budgetPause = false,
            ),
        )
    }

    @Test
    fun liveOverrideBeatsEveryGate() {
        assertNull(
            DownloadGatePolicy.block(
                scheduleWait = true,
                wifiOnlyEnabled = true,
                metered = true,
                budgetPause = true,
                overrideLive = true,
            ),
        )
    }

    // ---- Grant expiry read at start time ----

    @Test
    fun grantLiveInsideWindowExpiredAfter() {
        val grantedAt = 1_000_000L
        assertTrue(
            DownloadQueueUx.effectiveGateOverride(
                true, grantedAt,
                grantedAt + DownloadQueueUx.GATE_OVERRIDE_TTL_MS,
            ),
        )
        assertFalse(
            DownloadQueueUx.effectiveGateOverride(
                true, grantedAt,
                grantedAt + DownloadQueueUx.GATE_OVERRIDE_TTL_MS + 1,
            ),
        )
    }

    @Test
    fun noGrantOrNoTimestampNeverLive() {
        assertFalse(
            DownloadQueueUx.effectiveGateOverride(
                false, 1_000L, 2_000L,
            ),
        )
        assertFalse(
            DownloadQueueUx.effectiveGateOverride(
                true, 0L, 2_000L,
            ),
        )
    }

    // ---- Queue scan: eject blocked, claim first eligible ----

    private fun candidate(
        owner: String,
        block: DownloadGatePolicy.Block? = null,
        ejectable: Boolean = true,
    ) = QueueGateSelection.Candidate(owner, block, ejectable)

    @Test
    fun blockedEjectsAndFirstEligibleRuns() {
        val result = QueueGateSelection.select(
            listOf(
                candidate(
                    "youtube",
                    DownloadGatePolicy.Block.WIFI,
                ),
                candidate("facebook"),
                candidate(
                    "tiktok",
                    DownloadGatePolicy.Block.BUDGET,
                ),
            ),
            busyOwners = emptySet(),
            slotAvailable = true,
        )
        // Behind the claimed job: not scanned this round.
        assertEquals(listOf(0), result.ejectIndices)
        assertEquals(1, result.claimIndex)
    }

    @Test
    fun allBlockedEjectAndNothingRuns() {
        val result = QueueGateSelection.select(
            listOf(
                candidate(
                    "youtube",
                    DownloadGatePolicy.Block.SCHEDULE,
                ),
                candidate(
                    "youtube",
                    DownloadGatePolicy.Block.WIFI,
                ),
            ),
            busyOwners = emptySet(),
            slotAvailable = true,
        )
        assertEquals(listOf(0, 1), result.ejectIndices)
        assertNull(result.claimIndex)
    }

    @Test
    fun noSlotMeansNoScanNoEject() {
        val result = QueueGateSelection.select(
            listOf(
                candidate(
                    "youtube",
                    DownloadGatePolicy.Block.WIFI,
                ),
            ),
            busyOwners = emptySet(),
            slotAvailable = false,
        )
        assertTrue(result.ejectIndices.isEmpty())
        assertNull(result.claimIndex)
    }

    @Test
    fun busyOwnerSkippedLaterEngineRuns() {
        val result = QueueGateSelection.select(
            listOf(
                candidate("youtube"),
                candidate("tiktok"),
            ),
            busyOwners = setOf("youtube"),
            slotAvailable = true,
        )
        assertTrue(result.ejectIndices.isEmpty())
        assertEquals(1, result.claimIndex)
    }

    @Test
    fun blockedWithoutHeldHomeNeverEjectsOrRuns() {
        val result = QueueGateSelection.select(
            listOf(
                candidate(
                    "youtube",
                    DownloadGatePolicy.Block.WIFI,
                    ejectable = false,
                ),
                candidate("facebook"),
            ),
            busyOwners = emptySet(),
            slotAvailable = true,
        )
        assertTrue(result.ejectIndices.isEmpty())
        assertEquals(1, result.claimIndex)
    }

    // ---- Podcast 500 MiB auto halt ----

    @Test
    fun haltAutoBoundariesAndUnknown() {
        assertFalse(LowStoragePolicy.haltAuto(-1L))
        assertTrue(LowStoragePolicy.haltAuto(0L))
        assertTrue(
            LowStoragePolicy.haltAuto(
                LowStoragePolicy.AUTO_HALT_BYTES - 1,
            ),
        )
        assertFalse(
            LowStoragePolicy.haltAuto(
                LowStoragePolicy.AUTO_HALT_BYTES,
            ),
        )
        assertEquals(
            500L * 1024 * 1024,
            LowStoragePolicy.AUTO_HALT_BYTES,
        )
    }

    private fun episode(
        id: String,
        status: PodcastDownloadStatus,
        autoQueued: Boolean = false,
        capHeld: Boolean = false,
    ) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = id,
        status = status,
        autoQueued = autoQueued,
        capHeld = capHeld,
        sourceSubscriptionUrl = if (autoQueued || capHeld) {
            "https://www.youtube.com/@show"
        } else {
            ""
        },
    )

    @Test
    fun nextToDownloadHaltsAutoManualBehindRuns() {
        val episodes = listOf(
            episode(
                "auto1",
                PodcastDownloadStatus.QUEUED,
                autoQueued = true,
            ),
            episode("manual1", PodcastDownloadStatus.QUEUED),
        )
        val next = PodcastEpisodePlanner.nextToDownload(
            episodes,
            wifiOnly = false,
            metered = false,
            storageHaltAuto = true,
        )
        assertEquals("manual1", next?.id)
    }

    @Test
    fun nextToDownloadAutoRunsWhenNoHalt() {
        val episodes = listOf(
            episode(
                "auto1",
                PodcastDownloadStatus.QUEUED,
                autoQueued = true,
            ),
        )
        val next = PodcastEpisodePlanner.nextToDownload(
            episodes,
            wifiOnly = false,
            metered = false,
            storageHaltAuto = false,
        )
        assertEquals("auto1", next?.id)
    }

    @Test
    fun manualTapClearsAutoQueued() {
        val episodes = listOf(
            episode(
                "auto1",
                PodcastDownloadStatus.QUEUED,
                autoQueued = true,
            ),
        )
        val after = PodcastEpisodePlanner.enqueue(
            episodes, "auto1",
            wifiOnly = false, metered = false,
            autoQueued = false,
        )
        assertFalse(after.single().autoQueued)
        assertEquals(
            PodcastDownloadStatus.QUEUED,
            after.single().status,
        )
    }

    @Test
    fun autoRequeueKeepsAutoManualStaysManual() {
        val auto = listOf(
            episode(
                "a", PodcastDownloadStatus.QUEUED,
                autoQueued = true,
            ),
        )
        assertTrue(
            PodcastEpisodePlanner.enqueue(
                auto, "a",
                wifiOnly = false, metered = false,
                autoQueued = true,
            ).single().autoQueued,
        )
        val manual = listOf(
            episode("m", PodcastDownloadStatus.QUEUED),
        )
        assertFalse(
            PodcastEpisodePlanner.enqueue(
                manual, "m",
                wifiOnly = false, metered = false,
                autoQueued = true,
            ).single().autoQueued,
        )
    }

    @Test
    fun foregroundDropsForStorageHeldAutoOnly() {
        val autoOnly = listOf(
            episode(
                "auto1",
                PodcastDownloadStatus.QUEUED,
                autoQueued = true,
            ),
        )
        assertNull(
            PodcastForegroundPolicy.from(
                autoOnly,
                wifiBlocked = false,
                storageHaltAuto = true,
            ),
        )
        val withManual = autoOnly + episode(
            "manual1", PodcastDownloadStatus.QUEUED,
        )
        assertNotNull(
            PodcastForegroundPolicy.from(
                withManual,
                wifiBlocked = false,
                storageHaltAuto = true,
            ),
        )
    }

    @Test
    fun foregroundKeepsRunningAutoDuringHalt() {
        val running = listOf(
            episode(
                "auto1",
                PodcastDownloadStatus.DOWNLOADING,
                autoQueued = true,
            ),
        )
        assertNotNull(
            PodcastForegroundPolicy.from(
                running,
                wifiBlocked = false,
                storageHaltAuto = true,
            ),
        )
    }

    @Test
    fun bannerOnlyWhenAutoActuallyHalted() {
        val lowFree = 120L * 1024 * 1024
        val halted = listOf(
            episode(
                "auto1",
                PodcastDownloadStatus.QUEUED,
                autoQueued = true,
            ),
            episode(
                "held1",
                PodcastDownloadStatus.NOT_DOWNLOADED,
                capHeld = true,
            ),
            episode("manual1", PodcastDownloadStatus.QUEUED),
        )
        val banner = PodcastStorageBannerPolicy.banner(
            halted, lowFree,
        )
        assertNotNull(banner)
        assertEquals(120L, banner?.freeMb)
        assertEquals(2, banner?.haltedAutoCount)
        // Unknown space never banners.
        assertNull(
            PodcastStorageBannerPolicy.banner(halted, -1L),
        )
        // Plenty of space never banners.
        assertNull(
            PodcastStorageBannerPolicy.banner(
                halted,
                LowStoragePolicy.AUTO_HALT_BYTES,
            ),
        )
        // Low space but no auto waiting: no banner.
        assertNull(
            PodcastStorageBannerPolicy.banner(
                listOf(
                    episode(
                        "manual1",
                        PodcastDownloadStatus.QUEUED,
                    ),
                ),
                lowFree,
            ),
        )
        // Running auto alone is not halted.
        assertNull(
            PodcastStorageBannerPolicy.banner(
                listOf(
                    episode(
                        "auto1",
                        PodcastDownloadStatus.DOWNLOADING,
                        autoQueued = true,
                    ),
                ),
                lowFree,
            ),
        )
    }

    // ---- Network badge truth ----

    private fun facts(
        hasNetwork: Boolean = true,
        validated: Boolean = true,
        captive: Boolean = false,
        metered: Boolean = false,
        wifi: Boolean = false,
        cellular: Boolean = false,
        ethernet: Boolean = false,
    ) = NetworkBadgePolicy.Facts(
        hasNetwork, validated, captive, metered,
        wifi, cellular, ethernet,
    )

    @Test
    fun badgeOfflineNeverMobile() {
        assertEquals(
            NetworkBadge.OFFLINE,
            NetworkBadgePolicy.badge(
                facts(hasNetwork = false, cellular = true),
            ),
        )
    }

    @Test
    fun badgeCaptiveAndUnvalidatedAreLimited() {
        assertEquals(
            NetworkBadge.LIMITED,
            NetworkBadgePolicy.badge(
                facts(captive = true, wifi = true),
            ),
        )
        assertEquals(
            NetworkBadge.LIMITED,
            NetworkBadgePolicy.badge(
                facts(validated = false, cellular = true),
            ),
        )
    }

    @Test
    fun badgeWifiMeteredAndUnmetered() {
        assertEquals(
            NetworkBadge.WIFI_UNMETERED,
            NetworkBadgePolicy.badge(facts(wifi = true)),
        )
        assertEquals(
            NetworkBadge.WIFI_METERED,
            NetworkBadgePolicy.badge(
                facts(wifi = true, metered = true),
            ),
        )
    }

    @Test
    fun badgeMobileMeteredAndUnmetered() {
        assertEquals(
            NetworkBadge.MOBILE_METERED,
            NetworkBadgePolicy.badge(
                facts(cellular = true, metered = true),
            ),
        )
        assertEquals(
            NetworkBadge.MOBILE_UNMETERED,
            NetworkBadgePolicy.badge(facts(cellular = true)),
        )
    }

    @Test
    fun badgeEthernetAndUnknownTransport() {
        assertEquals(
            NetworkBadge.ETHERNET,
            NetworkBadgePolicy.badge(facts(ethernet = true)),
        )
        assertEquals(
            NetworkBadge.UNKNOWN,
            NetworkBadgePolicy.badge(facts()),
        )
    }

    // ---- Foreground re-arm + gate-held terminal ----

    @Test
    fun rearmOnlyWhenEitherQueueHasWork() {
        assertFalse(
            DownloadQueue.shouldRearmForeground(
                songQueueActive = false,
                podcastQueueActive = false,
            ),
        )
        assertTrue(
            DownloadQueue.shouldRearmForeground(
                songQueueActive = true,
                podcastQueueActive = false,
            ),
        )
        assertTrue(
            DownloadQueue.shouldRearmForeground(
                songQueueActive = false,
                podcastQueueActive = true,
            ),
        )
    }

    @Test
    fun gateHeldStatesAreEjectTerminal() {
        assertTrue(
            DownloadQueueGuard.isGateHeld(
                DownloadState.QueuedForWifi("u", null, null),
            ),
        )
        assertTrue(
            DownloadQueueGuard.isGateHeld(
                DownloadState.QueuedForBudget("u", null, null),
            ),
        )
        assertFalse(
            DownloadQueueGuard.isGateHeld(DownloadState.Idle),
        )
        // A new held state ends the task; the held state
        // already showing before start does not.
        val leftover =
            DownloadState.QueuedForWifi("old", null, null)
        val watcher =
            DownloadQueueGuard.TerminalWatcher(leftover)
        assertFalse(watcher.accept(leftover))
        assertTrue(
            watcher.accept(
                DownloadState.QueuedForWifi(
                    "new", null, null,
                ),
            ),
        )
    }
}
