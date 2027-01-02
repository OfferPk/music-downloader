package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.BackupData
import com.offerpk.musicdownloader.data.BackupFormat
import com.offerpk.musicdownloader.data.BackupPodcastSubscription
import com.offerpk.musicdownloader.data.PodcastToggleUndoEntry
import com.offerpk.musicdownloader.data.RestoreUndoJournalCodec
import com.offerpk.musicdownloader.data.RestoreUndoJournal
import com.offerpk.musicdownloader.data.podcastSubscriptionsToRestrict
import com.offerpk.musicdownloader.data.podcastTogglePutBack
import com.offerpk.musicdownloader.data.podcastToggleUndoEntries
import com.offerpk.musicdownloader.data.restrictiveBackupByUrl
import com.offerpk.musicdownloader.data.restrictiveMergedAutoRules
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.58 slice C: per-show charging-only auto rule,
 * per-show auto queue choice (1/3/5), and the
 * played-cleanup review list. Podcast-only
 * throughout: nothing here can name a Songs /
 * Naat / Qawwali row, and no delete is automatic.
 */
class PodcastAutoV458SliceCTest {

    private val showA = "https://www.youtube.com/@showa/videos"
    private val showB = "https://www.youtube.com/@showb/videos"

    private fun episode(
        id: String,
        source: String = showA,
        status: PodcastDownloadStatus =
            PodcastDownloadStatus.NOT_DOWNLOADED,
        autoQueued: Boolean = false,
        capHeld: Boolean = false,
        played: Boolean = false,
        addedAtMs: Long = 0L,
        autoChargingOnly: Boolean = false,
        fileName: String? = null,
        sizeBytes: Long = 0L,
        show: String = "Show A",
    ) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = "Ep $id",
        show = show,
        played = played,
        status = status,
        fileName = fileName,
        sizeBytes = sizeBytes,
        addedAtMs = addedAtMs,
        sourceSubscriptionUrl = source,
        autoQueued = autoQueued,
        capHeld = capHeld,
        autoChargingOnly = autoChargingOnly,
    )

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
            File("app/src/main/java/com/offerpk/musicdownloader/$rel"),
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

    // ---- codec: appended fields, old saves default ----

    @Test fun subscriptionCodecRoundTripAndLegacy() {
        val sub = PodcastSubscription(
            url = showA,
            autoDownload = true,
            autoChargingOnly = true,
            autoMaxQueue = 5,
        )
        val decoded = PodcastSubscriptionStoreCodec.decode(
            PodcastSubscriptionStoreCodec.encode(listOf(sub)),
        )
        assertEquals(1, decoded.size)
        assertTrue(decoded[0].autoChargingOnly)
        assertEquals(5, decoded[0].autoMaxQueue)
        // Legacy 12-field save (no charging/max fields)
        // reads charging off and the shipped choice 3.
        val legacy = PodcastSubscriptionStoreCodec
            .encode(listOf(sub))
            .substringBeforeLast("\t")
            .substringBeforeLast("\t")
        val old = PodcastSubscriptionStoreCodec.decode(legacy)
        assertEquals(1, old.size)
        assertFalse(old[0].autoChargingOnly)
        assertEquals(3, old[0].autoMaxQueue)
        // A hand-edited choice outside 1/3/5 defaults.
        val odd = PodcastSubscriptionStoreCodec.decode(
            PodcastSubscriptionStoreCodec.encode(
                listOf(sub.copy(autoMaxQueue = 4)),
            ),
        )
        assertEquals(3, odd[0].autoMaxQueue)
        assertEquals(
            listOf(1, 3, 5),
            PodcastSubscriptionPlanner.AUTO_MAX_QUEUE_CHOICES,
        )
    }

    @Test fun episodeCodecChargingRoundTripAndLegacy() {
        val ep = episode(
            "aaaaaaaaaaa",
            status = PodcastDownloadStatus.QUEUED,
            autoQueued = true,
            autoChargingOnly = true,
        )
        val decoded = PodcastEpisodeStoreCodec.decode(
            PodcastEpisodeStoreCodec.encode(listOf(ep)),
        )
        assertTrue(decoded[0].autoChargingOnly)
        // Strip field 22 (v4.61 description) and then
        // field 21 (charging) to build the pre-v4.58
        // legacy row this test is about.
        val legacy = PodcastEpisodeStoreCodec
            .encode(listOf(ep)).substringBeforeLast("\t")
            .substringBeforeLast("\t")
            .substringBeforeLast("\t")
            .substringBeforeLast("\t")
        assertFalse(
            PodcastEpisodeStoreCodec.decode(legacy)[0]
                .autoChargingOnly,
        )
    }

    // ---- per-show queue choice in the planner ----

    @Test fun autoQueueRespectsChoiceAndActiveCount() {
        val ids = (1..8).map { "id$it" }
        // Default 3, shipped behaviour.
        assertEquals(
            setOf("id1", "id2", "id3"),
            PodcastSubscriptionPlanner.autoQueueIds(ids, 0),
        )
        // Choice 1 / 5.
        assertEquals(
            setOf("id1"),
            PodcastSubscriptionPlanner.autoQueueIds(
                ids, 0, autoMaxQueue = 1,
            ),
        )
        assertEquals(
            5,
            PodcastSubscriptionPlanner.autoQueueIds(
                ids, 0, autoMaxQueue = 5,
            ).size,
        )
        // Already-active work counts: 2 active, choice
        // 5 queues 3 more; choice lowered to 1 with 2
        // active queues nothing (and cancels nothing —
        // the planner only ever names new queueing).
        assertEquals(
            3,
            PodcastSubscriptionPlanner.autoQueueIds(
                ids, 2,
                perShowAutoActive = 2, autoMaxQueue = 5,
            ).size,
        )
        assertTrue(
            PodcastSubscriptionPlanner.autoQueueIds(
                ids, 2,
                perShowAutoActive = 2, autoMaxQueue = 1,
            ).isEmpty(),
        )
        // Global cap still bounds every choice.
        assertEquals(
            1,
            PodcastSubscriptionPlanner.autoQueueIds(
                ids, 9, autoMaxQueue = 5,
            ).size,
        )
        assertTrue(
            PodcastSubscriptionPlanner.autoQueueIds(
                ids, 10, autoMaxQueue = 5,
            ).isEmpty(),
        )
    }

    @Test fun promotionRespectsPerShowChoice() {
        val held = listOf(
            episode("a1", capHeld = true, addedAtMs = 5),
            episode("a2", capHeld = true, addedAtMs = 4),
            episode("a3", capHeld = true, addedAtMs = 3),
            episode(
                "b1", source = showB,
                capHeld = true, addedAtMs = 2,
            ),
            episode(
                "b2", source = showB,
                capHeld = true, addedAtMs = 1,
            ),
        )
        val subs = listOf(
            PodcastSubscription(url = showA, autoMaxQueue = 1),
            PodcastSubscription(url = showB, autoMaxQueue = 5),
        )
        // A promotes only its 1, B both of its held.
        assertEquals(
            listOf("a1", "b1", "b2"),
            PodcastSubscriptionPlanner.capHeldPromotionIds(
                held, existingAutoActive = 0,
                subscriptions = subs,
            ),
        )
        // One A already active at choice 1: no A
        // promotion, queued A work untouched.
        val withActive = held + episode(
            "a0",
            status = PodcastDownloadStatus.QUEUED,
            autoQueued = true,
        )
        assertEquals(
            listOf("b1", "b2"),
            PodcastSubscriptionPlanner.capHeldPromotionIds(
                withActive, existingAutoActive = 1,
                subscriptions = subs,
            ),
        )
        // A held episode whose show is not in the
        // supplied list never promotes.
        assertEquals(
            listOf("b1", "b2"),
            PodcastSubscriptionPlanner.capHeldPromotionIds(
                held, existingAutoActive = 0,
                subscriptions = listOf(subs[1]),
            ),
        )
        // Legacy call without subscriptions: shipped
        // default of 3 per show.
        assertEquals(
            listOf("a1", "a2", "a3", "b1", "b2"),
            PodcastSubscriptionPlanner.capHeldPromotionIds(
                held, existingAutoActive = 0,
            ),
        )
    }

    @Test fun prefetchRespectsPerShowChoice() {
        val episodes = listOf(
            episode(
                "a-active", autoQueued = true,
                status = PodcastDownloadStatus.QUEUED,
                addedAtMs = 1,
            ),
            episode("a-next", addedAtMs = 2),
            episode("b-next", source = showB, addedAtMs = 3),
        )
        // Choice 1 with one active: A skipped.
        assertEquals(
            listOf("b-next"),
            PodcastSubscriptionPlanner.backlogPrefetchIds(
                episodes,
                listOf(
                    PodcastSubscription(
                        url = showA, autoMaxQueue = 1,
                    ),
                    PodcastSubscription(url = showB),
                ),
                enabled = true, existingAutoActive = 1,
            ),
        )
        // Choice 5 with one active: A may prefetch
        // its oldest unplayed, one per trigger.
        assertEquals(
            listOf("a-next", "b-next"),
            PodcastSubscriptionPlanner.backlogPrefetchIds(
                episodes,
                listOf(
                    PodcastSubscription(
                        url = showA, autoMaxQueue = 5,
                    ),
                    PodcastSubscription(url = showB),
                ),
                enabled = true, existingAutoActive = 1,
            ),
        )
    }

    @Test fun autoActiveCountByShowCountsGateWaits() {
        val episodes = listOf(
            episode(
                "a1", autoQueued = true,
                status = PodcastDownloadStatus.QUEUED,
                autoChargingOnly = true,
            ),
            episode(
                "a2", autoQueued = true,
                status = PodcastDownloadStatus.WAITING_WIFI,
            ),
            episode(
                "a-manual",
                status = PodcastDownloadStatus.QUEUED,
            ),
            episode(
                "b1", source = showB, autoQueued = true,
                status = PodcastDownloadStatus.DOWNLOADING,
            ),
            episode(
                "a-done", autoQueued = true,
                status = PodcastDownloadStatus.DOWNLOADED,
            ),
        )
        assertEquals(
            mapOf(showA to 2, showB to 1),
            PodcastSubscriptionPlanner
                .autoActiveCountByShow(episodes),
        )
        assertEquals(
            2,
            PodcastSubscriptionPlanner
                .autoActiveCountForShow(episodes, showA),
        )
        assertEquals(
            0,
            PodcastSubscriptionPlanner
                .autoActiveCountForShow(episodes, "nope"),
        )
    }

    // ---- charging start gate, manual exempt ----

    @Test fun chargingGateHoldsAutoStartManualExempt() {
        val held = episode(
            "held",
            status = PodcastDownloadStatus.QUEUED,
            autoQueued = true,
            autoChargingOnly = true,
        )
        val manual = episode(
            "manual",
            status = PodcastDownloadStatus.QUEUED,
        )
        // Unplugged: held auto skipped, manual behind
        // it starts.
        assertEquals(
            "manual",
            PodcastEpisodePlanner.nextToDownload(
                listOf(held, manual),
                wifiOnly = false, metered = false,
                charging = false,
            )?.id,
        )
        assertNull(
            PodcastEpisodePlanner.nextToDownload(
                listOf(held),
                wifiOnly = false, metered = false,
                charging = false,
            ),
        )
        // Charging: the held episode starts.
        assertEquals(
            "held",
            PodcastEpisodePlanner.nextToDownload(
                listOf(held, manual),
                wifiOnly = false, metered = false,
                charging = true,
            )?.id,
        )
        // Download Now Anyway pick is exempt.
        assertEquals(
            "held",
            PodcastEpisodePlanner.nextToDownload(
                listOf(held, manual),
                wifiOnly = false, metered = false,
                onlyId = "held", charging = false,
            )?.id,
        )
        // A stale flag on manual work never gates it.
        val staleManual = held.copy(autoQueued = false)
        assertEquals(
            "held",
            PodcastEpisodePlanner.nextToDownload(
                listOf(staleManual),
                wifiOnly = false, metered = false,
                charging = false,
            )?.id,
        )
        assertTrue(
            PodcastSubscriptionPlanner
                .autoChargingAllowsStart(false, false),
        )
        assertFalse(
            PodcastSubscriptionPlanner
                .autoChargingAllowsStart(true, false),
        )
        assertTrue(
            PodcastSubscriptionPlanner
                .autoChargingAllowsStart(true, true),
        )
    }

    @Test fun enqueueChargingFlagManualClearsOverrideKeeps() {
        val base = listOf(episode("ep1"))
        val auto = PodcastEpisodePlanner.enqueue(
            base, "ep1",
            wifiOnly = false, metered = false,
            autoQueued = true, forceChargingOnly = true,
        )
        assertTrue(auto[0].autoChargingOnly)
        assertTrue(auto[0].autoQueued)
        // Manual tap clears the rule and the auto flag.
        val manual = PodcastEpisodePlanner.enqueue(
            auto, "ep1",
            wifiOnly = false, metered = false,
        )
        assertFalse(manual[0].autoChargingOnly)
        assertFalse(manual[0].autoQueued)
        // Schedule override preserves the rule.
        val override = PodcastEpisodePlanner.enqueue(
            base, "ep1",
            wifiOnly = false, metered = false,
            keepAutoWifiOnly = true,
            scheduleOverride = true,
            forceChargingOnly = true,
        )
        assertTrue(override[0].autoChargingOnly)
    }

    @Test fun applyClearChargingOnlyAutoQueuedOnly() {
        val episodes = listOf(
            episode(
                "auto-q", autoQueued = true,
                status = PodcastDownloadStatus.QUEUED,
            ),
            episode(
                "manual-q",
                status = PodcastDownloadStatus.QUEUED,
            ),
            episode(
                "auto-running", autoQueued = true,
                status = PodcastDownloadStatus.DOWNLOADING,
            ),
            episode(
                "other", source = showB, autoQueued = true,
                status = PodcastDownloadStatus.QUEUED,
            ),
        )
        val applied = PodcastEpisodePlanner
            .applyAutoChargingOnly(episodes, showA)
        assertTrue(applied[0].autoChargingOnly)
        assertFalse(applied[1].autoChargingOnly)
        // Running episode never stopped or flagged.
        assertFalse(applied[2].autoChargingOnly)
        assertEquals(
            PodcastDownloadStatus.DOWNLOADING,
            applied[2].status,
        )
        assertFalse(applied[3].autoChargingOnly)
        val cleared = PodcastEpisodePlanner
            .clearAutoChargingOnly(applied, showA)
        assertFalse(cleared[0].autoChargingOnly)
        assertTrue(
            PodcastEpisodePlanner.showChargingOnlyCue(
                applied[0],
            ),
        )
        assertFalse(
            PodcastEpisodePlanner.showChargingOnlyCue(
                applied[2],
            ),
        )
    }

    @Test fun foregroundChargingHeldKeepsNoService() {
        val held = episode(
            "held",
            status = PodcastDownloadStatus.QUEUED,
            autoQueued = true,
            autoChargingOnly = true,
        )
        assertNull(
            PodcastForegroundPolicy.from(
                listOf(held),
                wifiBlocked = false, charging = false,
            ),
        )
        assertTrue(
            PodcastForegroundPolicy.from(
                listOf(held),
                wifiBlocked = false, charging = true,
            ) != null,
        )
        val manual = episode(
            "manual",
            status = PodcastDownloadStatus.QUEUED,
        )
        assertTrue(
            PodcastForegroundPolicy.from(
                listOf(held, manual),
                wifiBlocked = false, charging = false,
            ) != null,
        )
    }

    // ---- charger wake reuses the existing wake ----

    @Test fun chargingWakePolicyNeededDelaySuppression() {
        val held = listOf(
            GateWakePolicy.PodcastWakeEpisode(
                status = PodcastDownloadStatus.QUEUED,
                wifiGated = false,
                chargingGated = true,
            ),
        )
        assertTrue(
            GateWakePolicy.podcastChargingWakeNeeded(
                held, chargingNow = false,
                otherBlockerNow = false,
            ),
        )
        // Charging here + another blocker: suppressed,
        // that blocker's wake carries the episode.
        assertFalse(
            GateWakePolicy.podcastChargingWakeNeeded(
                held, chargingNow = true,
                otherBlockerNow = true,
            ),
        )
        assertTrue(
            GateWakePolicy.podcastChargingWakeNeeded(
                held, chargingNow = true,
                otherBlockerNow = false,
            ),
        )
        // Manual / downloaded rows arm nothing.
        assertFalse(
            GateWakePolicy.podcastChargingWakeNeeded(
                listOf(
                    GateWakePolicy.PodcastWakeEpisode(
                        status =
                            PodcastDownloadStatus.DOWNLOADED,
                        wifiGated = false,
                        chargingGated = true,
                    ),
                ),
                chargingNow = false,
                otherBlockerNow = false,
            ),
        )
        assertEquals(
            0L,
            GateWakePolicy.chargingWakeDelaySeconds(
                pluggedNow = false, chargingNow = false,
            ),
        )
        assertEquals(
            GateWakePolicy.CAPTIVE_REARM_SECONDS,
            GateWakePolicy.chargingWakeDelaySeconds(
                pluggedNow = true, chargingNow = false,
            ),
        )
        assertEquals(
            GateWakePolicy.VALIDATED_BACKSTOP_SECONDS,
            GateWakePolicy.chargingWakeDelaySeconds(
                pluggedNow = true, chargingNow = true,
            ),
        )
        // The wake is the existing gate-wake worker
        // under a requiresCharging constraint.
        val worker = source(
            "download/DownloadScheduleWorker.kt",
        )
        assertTrue(worker.contains("syncChargingWake"))
        assertTrue(worker.contains("setRequiresCharging(true)"))
        assertTrue(worker.contains("download-charging-wake"))
    }

    // ---- backup restrictive OR / min ----

    @Test fun backupRestrictiveChargingOrMaxMin() {
        val existing = BackupPodcastSubscription(
            url = showA,
            autoDownload = true,
            autoWifiOnly = false,
            autoChargingOnly = false,
            autoMaxQueue = 5,
        )
        val incoming = BackupPodcastSubscription(
            url = showA,
            autoDownload = true,
            autoWifiOnly = false,
            autoChargingOnly = true,
            autoMaxQueue = 1,
        )
        val merged = restrictiveMergedAutoRules(
            existing, incoming,
        )
        assertTrue(merged.autoChargingOnly)
        assertEquals(1, merged.autoMaxQueue)
        // Never loosens: charging on stays on, a
        // higher backup choice cannot raise the cap.
        val loose = restrictiveMergedAutoRules(
            existing.copy(
                autoChargingOnly = true, autoMaxQueue = 1,
            ),
            incoming.copy(
                autoChargingOnly = false, autoMaxQueue = 5,
            ),
        )
        assertTrue(loose.autoChargingOnly)
        assertEquals(1, loose.autoMaxQueue)
        // Duplicates merge most-restrictive too.
        val byUrl = restrictiveBackupByUrl(
            listOf(existing, incoming),
        )
        assertTrue(byUrl.getValue(showA).autoChargingOnly)
        assertEquals(1, byUrl.getValue(showA).autoMaxQueue)
        // Preview count sees a charging/max-only
        // restriction.
        assertEquals(
            1,
            podcastSubscriptionsToRestrict(
                listOf(existing), listOf(incoming),
            ),
        )
        assertEquals(
            0,
            podcastSubscriptionsToRestrict(
                listOf(
                    existing.copy(
                        autoWifiOnly = true,
                        autoChargingOnly = true,
                        autoMaxQueue = 1,
                    ),
                ),
                listOf(incoming),
            ),
        )
    }

    @Test fun backupFormatRoundTripAndOldDefaults() {
        val subs = listOf(
            BackupPodcastSubscription(
                url = showA,
                autoDownload = true,
                autoWifiOnly = true,
                addedAtMs = 9L,
                autoChargingOnly = true,
                autoMaxQueue = 5,
            ),
        )
        val data = BackupData(
            version = BackupFormat.VERSION,
            exportedAt = 7L,
            songs = emptyList(),
            libraries = emptyList(),
            podcastSubscriptions = subs,
        )
        val json = BackupFormat.toJson(data)
        assertTrue(json.contains("autoChargingOnly"))
        assertTrue(json.contains("autoMaxQueue"))
        assertEquals(
            subs,
            BackupFormat.parse(json).podcastSubscriptions,
        )
        // Older backup without the keys: charging off,
        // shipped choice 3.
        val old = """{"version":2,"exportedAt":1,"songs":[],""" +
            """"libraries":[],"podcastSubscriptions":[""" +
            """{"url":"$showA","autoDownload":true,""" +
            """"autoWifiOnly":true}]}"""
        val parsed = BackupFormat.parse(old)
            .podcastSubscriptions!!.single()
        assertFalse(parsed.autoChargingOnly)
        assertEquals(3, parsed.autoMaxQueue)
        // Hand-edited choice outside 1/3/5 defaults.
        val odd = old.replace(
            "\"autoWifiOnly\":true}",
            "\"autoWifiOnly\":true,\"autoMaxQueue\":99}",
        )
        assertEquals(
            3,
            BackupFormat.parse(odd)
                .podcastSubscriptions!!.single().autoMaxQueue,
        )
    }

    @Test fun undoJournalChargingMaxGuardedPutBack() {
        val existing = BackupPodcastSubscription(
            url = showA,
            autoDownload = true,
            autoWifiOnly = true,
            autoChargingOnly = false,
            autoMaxQueue = 5,
        )
        val incoming = existing.copy(
            autoChargingOnly = true, autoMaxQueue = 1,
        )
        val entries = podcastToggleUndoEntries(
            listOf(existing), listOf(incoming),
        )
        assertEquals(1, entries.size)
        assertEquals(5, entries[0].beforeAutoMaxQueue)
        assertEquals(1, entries[0].afterAutoMaxQueue)
        assertFalse(entries[0].beforeAutoChargingOnly)
        assertTrue(entries[0].afterAutoChargingOnly)
        // Put-back while values still hold the
        // restore-applied ones.
        val putBack = podcastTogglePutBack(
            entries[0],
            currentAutoDownload = true,
            currentAutoWifiOnly = true,
            currentAutoChargingOnly = true,
            currentAutoMaxQueue = 1,
        )
        assertEquals(false, putBack.autoChargingOnly)
        assertEquals(5, putBack.autoMaxQueue)
        assertEquals(0, putBack.kept)
        // A newer user choice stays theirs, counted.
        val kept = podcastTogglePutBack(
            entries[0],
            currentAutoDownload = true,
            currentAutoWifiOnly = true,
            currentAutoChargingOnly = true,
            currentAutoMaxQueue = 3,
        )
        assertNull(kept.autoMaxQueue)
        assertEquals(1, kept.kept)
        // Journal codec round-trips the new fields;
        // an older journal without them still decodes.
        val journal = RestoreUndoJournal(
            restoredAt = 1L,
            podcastToggles = entries,
        )
        val decoded = RestoreUndoJournalCodec.decode(
            RestoreUndoJournalCodec.encode(journal),
        )
        assertEquals(entries, decoded!!.podcastToggles)
        val oldEntry = PodcastToggleUndoEntry(
            url = showA,
            beforeAutoDownload = true,
            beforeAutoWifiOnly = false,
            afterAutoDownload = false,
            afterAutoWifiOnly = true,
        )
        val oldDecoded = RestoreUndoJournalCodec.decode(
            RestoreUndoJournalCodec.encode(
                RestoreUndoJournal(
                    restoredAt = 1L,
                    podcastToggles = listOf(oldEntry),
                ),
            ),
        )
        assertEquals(
            listOf(oldEntry), oldDecoded!!.podcastToggles,
        )
    }

    @Test fun restorePolicyChargingTurnedOn() {
        val before = listOf(
            PodcastSubscription(url = showA),
            PodcastSubscription(
                url = showB, autoChargingOnly = true,
            ),
        )
        val after = listOf(
            PodcastSubscription(
                url = showA, autoChargingOnly = true,
            ),
            PodcastSubscription(
                url = showB, autoChargingOnly = true,
            ),
        )
        val changes = PodcastRestorePolicy.changes(
            before, after,
        )
        assertEquals(listOf(showA), changes.chargingTurnedOn)
        assertTrue(changes.autoTurnedOff.isEmpty())
    }

    // ---- played cleanup review ----

    @Test fun cleanupReviewRowsAndRevalidatedSelection() {
        val episodes = listOf(
            episode(
                "p1", played = true,
                status = PodcastDownloadStatus.DOWNLOADED,
                fileName = "podcast-p1.m4a",
                sizeBytes = 300L,
            ),
            episode(
                "p2", played = true, show = "Show B",
                source = showB,
                status = PodcastDownloadStatus.DOWNLOADED,
                fileName = "podcast-p2.m4a",
                sizeBytes = 200L,
            ),
            episode(
                "unplayed",
                status = PodcastDownloadStatus.DOWNLOADED,
                fileName = "podcast-unplayed.m4a",
                sizeBytes = 999L,
            ),
            episode(
                "unsafe", played = true,
                status = PodcastDownloadStatus.DOWNLOADED,
                fileName = "../song.m4a",
                sizeBytes = 999L,
            ),
        )
        val review = PodcastSubscriptionPlanner
            .playedCleanupReview(episodes)
        assertEquals(listOf("p1", "p2"), review.map { it.id })
        assertEquals("Ep p1", review[0].title)
        assertEquals("Show B", review[1].show)
        assertEquals(200L, review[1].sizeBytes)
        // Only ticked files are selected.
        assertEquals(
            listOf("p2"),
            PodcastSubscriptionPlanner
                .playedCleanupSelection(
                    episodes, setOf("p2"),
                ).map { it.id },
        )
        assertEquals(
            200L,
            PodcastSubscriptionPlanner
                .playedCleanupSelectedBytes(
                    episodes, setOf("p2"),
                ),
        )
        // Revalidation at confirm: p1 unplayed while
        // the dialog was open drops out even though
        // it was ticked; unticked p2 stays out.
        val changed = episodes.map {
            if (it.id == "p1") it.copy(played = false) else it
        }
        assertTrue(
            PodcastSubscriptionPlanner
                .playedCleanupSelection(
                    changed, setOf("p1"),
                ).isEmpty(),
        )
        // Nothing ticked deletes nothing.
        assertTrue(
            PodcastSubscriptionPlanner
                .playedCleanupSelection(
                    episodes, emptySet(),
                ).isEmpty(),
        )
    }

    // ---- UI / strings wiring ----

    @Test fun uiReviewDialogChipsSwitchesAndStrings() {
        val ui = source("ui/PodcastScreen.kt")
        assertTrue(ui.contains("playedCleanupReview"))
        assertTrue(ui.contains("Role.Checkbox"))
        assertTrue(ui.contains("Checkbox("))
        assertTrue(ui.contains("cleanupSelected"))
        assertTrue(ui.contains("selectedIds = cleanupSelected"))
        assertTrue(ui.contains("pc_subs_auto_charging"))
        assertTrue(ui.contains("AUTO_MAX_QUEUE_CHOICES"))
        assertTrue(ui.contains("pc_subs_auto_max_option"))
        assertTrue(ui.contains("showChargingOnlyCue"))
        val en = strings("values/strings.xml")
        val ur = strings("values-ur/strings.xml")
        for (key in listOf(
            "pc_subs_auto_charging",
            "pc_subs_auto_max_queue",
            "pc_subs_auto_max_desc",
            "pc_subs_auto_max_option",
            "podcast_auto_charging_only",
            "pc_cleanup_review_body",
            "pc_cleanup_selected",
            "pc_cleanup_item_desc",
        )) {
            assertTrue(key, en.contains("name=\"$key\""))
            assertTrue(key, ur.contains("name=\"$key\""))
        }
        // Manager confirm path revalidates selection.
        val mgr = source(
            "download/PodcastSubscriptionManager.kt",
        )
        assertTrue(mgr.contains("playedCleanupSelection"))
        assertTrue(mgr.contains("setAutoChargingOnly"))
        assertTrue(mgr.contains("setAutoMaxQueue"))
        assertTrue(
            mgr.contains("never cancels queued"),
        )
    }
}
