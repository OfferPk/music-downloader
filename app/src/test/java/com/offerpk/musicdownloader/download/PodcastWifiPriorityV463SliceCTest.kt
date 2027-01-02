package com.offerpk.musicdownloader.download

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.63 slice C: Podcast priority Wi-Fi queue.
 * Duplicate audit: v4.47 category ranking orders
 * which auto candidates get queued, Up Next pin
 * (v4.62 A) orders listening — neither ordered the
 * download start, which was plain saved order.
 * Zyada suna show pehle on Wi-Fi, pin tartib
 * barqarar, history phone-only, nothing deleted,
 * categories never mix.
 */
class PodcastWifiPriorityV463SliceCTest {

    private val now = 1_800_000_000_000L
    private val day = 86_400_000L

    private fun ep(
        id: String,
        show: String = "Show $id",
        sub: String = "",
        status: PodcastDownloadStatus =
            PodcastDownloadStatus.WAITING_WIFI,
        auto: Boolean = true,
        autoWifi: Boolean = true,
        forcedWifi: Boolean = false,
        addedAtMs: Long = now,
        played: Boolean = false,
        upNextOrder: Int = -1,
        pinned: Boolean = false,
        capHeld: Boolean = false,
        chargingOnly: Boolean = false,
        scheduleOverride: Boolean = false,
    ) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = "Episode $id",
        show = show,
        status = status,
        addedAtMs = addedAtMs,
        autoWifiOnly = autoWifi,
        sourceSubscriptionUrl = sub,
        scheduleOverride = scheduleOverride,
        autoQueued = auto,
        capHeld = capHeld,
        forcedWifiOnly = forcedWifi,
        autoChargingOnly = chargingOnly,
        played = played,
        upNextOrder = upNextOrder,
        upNextPinned = pinned,
    )

    private fun entry(
        id: String,
        heardMin: Long,
        baselineMin: Long = 0L,
        penaltyMin: Long = 0L,
        lastAtMs: Long = now,
    ) = PodcastInterestEntry(
        episodeId = id,
        category = PodcastCategory.PODCAST,
        accruedMs = heardMin * 60_000L,
        baselineMs = baselineMin * 60_000L,
        penaltyMs = penaltyMin * 60_000L,
        lastListenedAtMs = lastAtMs,
        lastSkipAtMs = lastAtMs,
    )

    private fun ids(episodes: List<PodcastEpisode>) =
        episodes.map { it.id }

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
            File(
                "app/src/main/java/com/offerpk/" +
                    "musicdownloader/$rel",
            ),
        )
        return candidates.firstOrNull { it.exists() }
            ?.readText() ?: error("missing source $rel")
    }

    private fun strings(rel: String): String {
        val candidates = listOf(
            File("src/main/res/$rel"),
            File("app/src/main/res/$rel"),
        )
        return candidates.firstOrNull { it.exists() }
            ?.readText() ?: error("missing strings $rel")
    }

    @Test
    fun zyadaSunaShowDownloadsFirstOnWifi() {
        val low = ep("low1", show = "Kam Suna")
        val high = ep("high1", show = "Zyada Suna")
        val scores = mapOf(
            PodcastWifiPriorityQueue.showKey(low) to 20.0,
            PodcastWifiPriorityQueue.showKey(high) to 600.0,
        )
        val ordered = PodcastWifiPriorityQueue
            .orderedWaiting(listOf(low, high), scores, nowMs = now)
        assertEquals(listOf("high1", "low1"), ids(ordered))
        // The real start pick agrees on Wi-Fi.
        val next = PodcastEpisodePlanner.nextToDownload(
            listOf(low, high),
            wifiOnly = false, metered = false,
            showScores = scores, nowMs = now,
        )
        assertEquals("high1", next?.id)
    }

    @Test
    fun pinTartibBarqararAheadOfHistory() {
        // Pins saved in reverse pin order; a much-heard
        // show must not pass either pin, and the pins
        // keep their own exact order.
        val pinB = ep("pinB", upNextOrder = 1, pinned = true)
        val high = ep("high1", show = "Zyada Suna")
        val pinA = ep("pinA", upNextOrder = 0, pinned = true)
        val scores = mapOf(
            PodcastWifiPriorityQueue.showKey(high) to 5_000.0,
        )
        val ordered = PodcastWifiPriorityQueue.orderedWaiting(
            listOf(pinB, high, pinA), scores, nowMs = now,
        )
        assertEquals(
            listOf("pinA", "pinB", "high1"), ids(ordered),
        )
        // A stale pin on a played row never leads.
        val playedPin = ep(
            "old1", played = true,
            upNextOrder = 0, pinned = true,
        )
        assertFalse(
            PodcastWifiPriorityQueue.isPinned(playedPin),
        )
    }

    @Test
    fun manualPlaceNeverPushedBackByHistory() {
        val wifiLow = ep("low1", show = "Kam Suna")
        val manual = ep(
            "man1", auto = false, autoWifi = false,
            status = PodcastDownloadStatus.QUEUED,
        )
        val wifiHigh = ep("high1", show = "Zyada Suna")
        val scores = mapOf(
            PodcastWifiPriorityQueue.showKey(wifiHigh) to 900.0,
        )
        // Wi-Fi cohort reorders inside its own slots;
        // the manual row keeps its exact middle place.
        val ordered = PodcastWifiPriorityQueue.orderedWaiting(
            listOf(wifiLow, manual, wifiHigh),
            scores, nowMs = now,
        )
        assertEquals(
            listOf("high1", "man1", "low1"), ids(ordered),
        )
        // Manual first stays first even against history.
        val manualFirst = PodcastWifiPriorityQueue
            .orderedWaiting(
                listOf(manual, wifiLow, wifiHigh),
                scores, nowMs = now,
            )
        assertEquals(
            listOf("man1", "high1", "low1"), ids(manualFirst),
        )
    }

    @Test
    fun noHistoryKeepsLegacySavedOrderExactly() {
        val old = ep("old1", addedAtMs = now - 90 * day)
        val fresh = ep("new1", addedAtMs = now)
        // Age alone never reorders without history.
        assertEquals(
            listOf("new1", "old1"),
            ids(
                PodcastWifiPriorityQueue.orderedWaiting(
                    listOf(fresh, old),
                    emptyMap(), nowMs = now,
                ),
            ),
        )
        val next = PodcastEpisodePlanner.nextToDownload(
            listOf(fresh, old),
            wifiOnly = false, metered = false, nowMs = now,
        )
        assertEquals("new1", next?.id)
    }

    @Test
    fun gatesUnchangedPinAndHistoryNeverBypass() {
        val pinnedWifi = ep(
            "pin1", upNextOrder = 0, pinned = true,
        )
        val highWifi = ep("high1", show = "Zyada Suna")
        val manual = ep(
            "man1", auto = false, autoWifi = false,
            status = PodcastDownloadStatus.QUEUED,
        )
        val scores = mapOf(
            PodcastWifiPriorityQueue.showKey(highWifi) to 900.0,
        )
        // On metered data both Wi-Fi rows wait; the
        // manual row behind them still starts.
        val onMetered = PodcastEpisodePlanner.nextToDownload(
            listOf(pinnedWifi, highWifi, manual),
            wifiOnly = false, metered = true,
            showScores = scores, nowMs = now,
        )
        assertEquals("man1", onMetered?.id)
        // Global Wi-Fi-only on metered: nothing starts.
        assertNull(
            PodcastEpisodePlanner.nextToDownload(
                listOf(highWifi, manual),
                wifiOnly = true, metered = true,
                showScores = scores, nowMs = now,
            ),
        )
        // Budget pause and a running download still win.
        assertNull(
            PodcastEpisodePlanner.nextToDownload(
                listOf(highWifi),
                wifiOnly = false, metered = false,
                budgetPaused = true,
                showScores = scores, nowMs = now,
            ),
        )
        val running = ep(
            "run1",
            status = PodcastDownloadStatus.DOWNLOADING,
        )
        assertNull(
            PodcastEpisodePlanner.nextToDownload(
                listOf(running, highWifi),
                wifiOnly = false, metered = false,
                showScores = scores, nowMs = now,
            ),
        )
        // Schedule-held high show waits; override runs.
        val held = ep(
            "held1", show = "Zyada Suna",
            status = PodcastDownloadStatus.WAITING_SCHEDULE,
        )
        assertNull(
            PodcastEpisodePlanner.nextToDownload(
                listOf(held),
                wifiOnly = false, metered = false,
                scheduleBlocked = true,
                showScores = scores, nowMs = now,
            ),
        )
        // Charging-only auto work waits unplugged.
        val charging = ep("chg1", chargingOnly = true)
        assertNull(
            PodcastEpisodePlanner.nextToDownload(
                listOf(charging),
                wifiOnly = false, metered = false,
                charging = false,
                showScores = scores, nowMs = now,
            ),
        )
        // Storage halt stops auto, manual behind runs.
        val halted = PodcastEpisodePlanner.nextToDownload(
            listOf(highWifi, manual),
            wifiOnly = false, metered = false,
            storageHaltAuto = true,
            showScores = scores, nowMs = now,
        )
        assertEquals("man1", halted?.id)
    }

    @Test
    fun userNamedPickBeatsPinAndHistory() {
        val pinned = ep("pin1", upNextOrder = 0, pinned = true)
        val high = ep("high1", show = "Zyada Suna")
        val chosen = ep(
            "man1", auto = false, autoWifi = false,
            status = PodcastDownloadStatus.QUEUED,
        )
        val scores = mapOf(
            PodcastWifiPriorityQueue.showKey(high) to 900.0,
        )
        val next = PodcastEpisodePlanner.nextToDownload(
            listOf(pinned, high, chosen),
            wifiOnly = false, metered = false,
            onlyId = "man1",
            showScores = scores, nowMs = now,
        )
        assertEquals("man1", next?.id)
    }

    @Test
    fun showScoresJoinLocalHistoryByShow() {
        val heardA = ep(
            "a1", show = "Purana Naam",
            sub = "https://example.com/feed-a",
            status = PodcastDownloadStatus.DOWNLOADED,
            played = true,
        )
        val heardB = ep(
            "a2", show = "Naya Naam",
            sub = "https://example.com/feed-a",
            status = PodcastDownloadStatus.DOWNLOADED,
            played = true,
        )
        val byName = ep(
            "b1", show = "  Doosra   Show ",
            status = PodcastDownloadStatus.DOWNLOADED,
            played = true,
        )
        val blankShow = ep(
            "c1", show = "",
            status = PodcastDownloadStatus.DOWNLOADED,
            played = true,
        )
        val state = PodcastInterestLedgerState(
            entries = mapOf(
                "a1" to entry("a1", heardMin = 120),
                // Reset baseline: only 30 of 90 count.
                "a2" to entry(
                    "a2", heardMin = 90, baselineMin = 60,
                ),
                "b1" to entry(
                    "b1", heardMin = 60, penaltyMin = 15,
                ),
                // Blank show never pools; gone row ignored.
                "c1" to entry("c1", heardMin = 500),
                "gone" to entry("gone", heardMin = 500),
            ),
        )
        val scores = PodcastWifiPriorityQueue.showScores(
            listOf(heardA, heardB, byName, blankShow),
            state, now,
        )
        // Same subscription pools across a rename.
        assertEquals(
            150.0,
            scores.getValue(
                PodcastWifiPriorityQueue.showKey(heardA),
            ),
            0.001,
        )
        // Normalised name key; penalty subtracted.
        assertEquals(
            45.0,
            scores.getValue("show:doosra show"),
            0.001,
        )
        assertEquals(2, scores.size)
        // Old listening decays below fresh listening.
        val oldState = PodcastInterestLedgerState(
            entries = mapOf(
                "a1" to entry(
                    "a1", heardMin = 120,
                    lastAtMs = now - 120 * day,
                ),
            ),
        )
        val oldScores = PodcastWifiPriorityQueue.showScores(
            listOf(heardA), oldState, now,
        )
        assertTrue(
            oldScores.values.single() < 120.0,
        )
        assertTrue(oldScores.values.single() > 0.0)
    }

    @Test
    fun cohortIsAutoWifiWorkOnly() {
        val manualWifi = ep("man1", auto = false)
        val autoPlain = ep(
            "auto1", autoWifi = false,
            status = PodcastDownloadStatus.QUEUED,
        )
        val autoForced = ep(
            "auto2", autoWifi = false, forcedWifi = true,
            status = PodcastDownloadStatus.QUEUED,
        )
        assertFalse(
            PodcastWifiPriorityQueue
                .isWifiPriorityWork(manualWifi, false),
        )
        assertFalse(
            PodcastWifiPriorityQueue
                .isWifiPriorityWork(autoPlain, false),
        )
        // Global Wi-Fi-only makes auto work Wi-Fi work.
        assertTrue(
            PodcastWifiPriorityQueue
                .isWifiPriorityWork(autoPlain, true),
        )
        assertTrue(
            PodcastWifiPriorityQueue
                .isWifiPriorityWork(autoForced, false),
        )
        // Cap-held / downloaded / failed never queue here.
        val capHeld = ep(
            "cap1", capHeld = true,
            status = PodcastDownloadStatus.NOT_DOWNLOADED,
        )
        val done = ep(
            "done1",
            status = PodcastDownloadStatus.DOWNLOADED,
        )
        val failed = ep(
            "fail1",
            status = PodcastDownloadStatus.FAILED,
        )
        val waiting = ep("wait1")
        assertEquals(
            listOf("wait1"),
            ids(
                PodcastWifiPriorityQueue.orderedWaiting(
                    listOf(capHeld, done, failed, waiting),
                    mapOf("show:show wait1" to 10.0),
                    nowMs = now,
                ),
            ),
        )
    }

    @Test
    fun antiStarveOldEpisodeEventuallyRises() {
        val freshHeard = ep("fresh1", show = "Suna Show")
        val oldUnheard = ep(
            "old1", show = "Naya Show",
            addedAtMs = now - 60 * day,
        )
        val smallGap = mapOf(
            PodcastWifiPriorityQueue.showKey(freshHeard) to 30.0,
        )
        // Long waiting beats a small listening gap.
        assertEquals(
            listOf("old1", "fresh1"),
            ids(
                PodcastWifiPriorityQueue.orderedWaiting(
                    listOf(freshHeard, oldUnheard),
                    smallGap, nowMs = now,
                ),
            ),
        )
        // A much-heard show still goes first.
        val bigGap = mapOf(
            PodcastWifiPriorityQueue.showKey(freshHeard) to
                3_000.0,
        )
        assertEquals(
            listOf("fresh1", "old1"),
            ids(
                PodcastWifiPriorityQueue.orderedWaiting(
                    listOf(oldUnheard, freshHeard),
                    bigGap, nowMs = now,
                ),
            ),
        )
    }

    @Test
    fun queueCardPositionIsRealStartOrder() {
        val low = ep("low1", show = "Kam Suna")
        val high = ep("high1", show = "Zyada Suna")
        val pinned = ep("pin1", upNextOrder = 0, pinned = true)
        val capHeld = ep(
            "cap1", capHeld = true,
            status = PodcastDownloadStatus.NOT_DOWNLOADED,
        )
        val scores = mapOf(
            PodcastWifiPriorityQueue.showKey(high) to 600.0,
        )
        val jobs = PodcastQueueJobs.fromEpisodes(
            listOf(low, high, pinned, capHeld),
            showScores = scores, nowMs = now,
        )
        val byId = jobs.associateBy { it.id }
        assertEquals(1, byId.getValue("pin1").position)
        assertTrue(byId.getValue("pin1").pinned)
        assertEquals(2, byId.getValue("high1").position)
        assertTrue(byId.getValue("high1").wifiPriority)
        assertEquals(3, byId.getValue("low1").position)
        assertNull(byId.getValue("cap1").position)
        assertFalse(byId.getValue("cap1").wifiPriority)
        // Nothing deleted: every work row still a card.
        assertEquals(4, jobs.size)
    }

    @Test
    fun duplicateAndBlankIdsNeverDoubleQueue() {
        val first = ep("dup1", show = "Zyada Suna")
        val dupe = ep("dup1", show = "Kam Suna")
        val blank = ep("", show = "Zyada Suna")
        val ordered = PodcastWifiPriorityQueue.orderedWaiting(
            listOf(first, dupe, blank),
            mapOf(
                PodcastWifiPriorityQueue.showKey(first) to 10.0,
            ),
            nowMs = now,
        )
        assertEquals(listOf("dup1"), ids(ordered))
    }

    @Test
    fun historyStaysOnPhoneAndCategoriesNeverMix() {
        val planner = source(
            "download/PodcastWifiPriorityQueue.kt",
        )
        // No AI, no backup, no song-section types are
        // reachable from the ordering decision.
        assertFalse(planner.contains("import com.offerpk"))
        assertFalse(planner.contains("ContentCategory"))
        assertFalse(planner.contains("BackupExport"))
        val manager = source(
            "download/PodcastDownloadManager.kt",
        )
        // Read-only ledger, present-only, fail-open to
        // legacy order; scores feed nextToDownload.
        assertTrue(manager.contains("wifiShowScores("))
        assertTrue(manager.contains("LoadOutcome.PRESENT"))
        assertTrue(manager.contains("showScores = if"))
        val viewModel = source(
            "download/PodcastViewModel.kt",
        )
        assertTrue(viewModel.contains("wifiShowScores"))
        // EN/UR parity for the two new card lines.
        val en = strings("values/strings.xml")
        val ur = strings("values-ur/strings.xml")
        for (name in listOf(
            "v463c_wifi_queue_priority",
            "v463c_wifi_queue_pinned",
        )) {
            assertTrue(en.contains("name=\"$name\""))
            assertTrue(ur.contains("name=\"$name\""))
        }
        // Queue screen shows the reason as wrapping
        // text (360px-safe) and offers no move-to-front
        // the priority order would not keep.
        val screen = source("ui/DownloadsQueueScreen.kt")
        assertTrue(screen.contains("v463c_wifi_queue_priority"))
        assertTrue(screen.contains("v463c_wifi_queue_pinned"))
        assertTrue(screen.contains("!job.wifiPriority"))
        assertTrue(screen.contains("!job.pinned"))
    }
}
