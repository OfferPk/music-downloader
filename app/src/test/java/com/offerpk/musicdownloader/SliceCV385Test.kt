package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.MoveJournalBatch
import com.offerpk.musicdownloader.data.MoveJournalEntry
import com.offerpk.musicdownloader.data.MoveJournalPolicy
import com.offerpk.musicdownloader.data.MoveUndoBreakdown
import com.offerpk.musicdownloader.data.MoveUndoEntryOutcome
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.download.MediaStorePublisher
import com.offerpk.musicdownloader.download.PodcastDownloadStatus
import com.offerpk.musicdownloader.download.PodcastEpisode
import com.offerpk.musicdownloader.download.PodcastEpisodePlanner
import com.offerpk.musicdownloader.download.PodcastSubscriptionPlanner
import com.offerpk.musicdownloader.ui.radioStationCombinedLabel
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Slice C v3.85: cap-held label + stale-marker clear with
 * promotion of others, auto-queued cue scope, cancel-all
 * never promotes, radio combined a11y label, move-undo
 * breakdown invariant, journal boot prune, and the export
 * identical-copy preflight. Pure planners and source
 * wiring locks only — no device, no network, no deletion.
 */
class SliceCV385Test {

    private fun episode(
        id: String,
        status: PodcastDownloadStatus =
            PodcastDownloadStatus.NOT_DOWNLOADED,
        source: String = "https://youtube.com/@showA",
        autoQueued: Boolean = false,
        capHeld: Boolean = false,
        addedAt: Long = 0L,
    ) = PodcastEpisode(
        id = id,
        url = "https://youtube.com/watch?v=$id",
        title = id,
        status = status,
        addedAtMs = addedAt,
        sourceSubscriptionUrl = source,
        autoQueued = autoQueued,
        capHeld = capHeld,
    )

    // ---- Cap-held label + auto-queued cue scope ----

    @Test fun capHeldLabelOnlyWhileHeldNotDownloaded() {
        assertTrue(
            PodcastEpisodePlanner.showCapHeldLabel(
                episode("a", capHeld = true),
            ),
        )
        // No marker, no label.
        assertFalse(
            PodcastEpisodePlanner.showCapHeldLabel(
                episode("a", capHeld = false),
            ),
        )
        // A stale marker on any other status never labels.
        for (status in PodcastDownloadStatus.entries) {
            if (status ==
                PodcastDownloadStatus.NOT_DOWNLOADED
            ) {
                continue
            }
            assertFalse(
                "cap-held label leaked on $status",
                PodcastEpisodePlanner.showCapHeldLabel(
                    episode("a", status = status, capHeld = true),
                ),
            )
        }
    }

    @Test fun autoQueuedCueOnlyQueuedWaitingDownloading() {
        val shown = setOf(
            PodcastDownloadStatus.QUEUED,
            PodcastDownloadStatus.WAITING_WIFI,
            PodcastDownloadStatus.WAITING_BUDGET,
            PodcastDownloadStatus.WAITING_SCHEDULE,
            PodcastDownloadStatus.DOWNLOADING,
        )
        for (status in PodcastDownloadStatus.entries) {
            assertEquals(
                "auto-queued cue wrong on $status",
                status in shown,
                PodcastEpisodePlanner.showAutoQueuedCue(
                    episode(
                        "a", status = status, autoQueued = true,
                    ),
                ),
            )
            // Manual work never carries the cue.
            assertFalse(
                PodcastEpisodePlanner.showAutoQueuedCue(
                    episode(
                        "a", status = status, autoQueued = false,
                    ),
                ),
            )
        }
    }

    // ---- Unsubscribe / auto-off stale clear + promotion ----

    @Test fun unsubscribeClearsStaleCapHeldMarker() {
        val showA = "https://youtube.com/@showA"
        val showB = "https://youtube.com/@showB"
        val episodes = listOf(
            // Cap-held: never queued, autoQueued false — the
            // exact row the old queued-only rule left stale.
            episode("heldA", source = showA, capHeld = true),
            episode(
                "queuedA", source = showA, autoQueued = true,
                status = PodcastDownloadStatus.QUEUED,
            ),
            episode(
                "doneA", source = showA,
                status = PodcastDownloadStatus.DOWNLOADED,
            ),
            episode("heldB", source = showB, capHeld = true),
            episode("manual", source = ""),
        )
        val after = PodcastEpisodePlanner.dequeueSubscription(
            episodes, showA,
        ).associateBy { it.id }
        // Stale marker cleared, row itself stays listed.
        assertFalse(after.getValue("heldA").capHeld)
        assertEquals(
            PodcastDownloadStatus.NOT_DOWNLOADED,
            after.getValue("heldA").status,
        )
        // Queued auto work leaves the queue as before.
        assertEquals(
            PodcastDownloadStatus.NOT_DOWNLOADED,
            after.getValue("queuedA").status,
        )
        assertFalse(after.getValue("queuedA").autoQueued)
        // Downloaded and manual rows untouched.
        assertEquals(
            PodcastDownloadStatus.DOWNLOADED,
            after.getValue("doneA").status,
        )
        assertEquals(episodes.last(), after.getValue("manual"))
        // The other show's held episode keeps its marker so
        // it can promote into the freed slot.
        assertTrue(after.getValue("heldB").capHeld)
    }

    @Test fun autoOffClearsStaleCapHeldMarker() {
        val showA = "https://youtube.com/@showA"
        val after = PodcastEpisodePlanner.dequeueAutoQueued(
            listOf(episode("heldA", source = showA, capHeld = true)),
            showA,
        )
        assertFalse(after.single().capHeld)
        assertEquals(
            PodcastDownloadStatus.NOT_DOWNLOADED,
            after.single().status,
        )
    }

    @Test fun freedSlotsPromoteOtherShowsHeldEpisodes() {
        val showA = "https://youtube.com/@showA"
        val showB = "https://youtube.com/@showB"
        // Show A fills the whole auto cap; show B is held.
        val active = (1..10).map { i ->
            episode(
                "a$i", source = showA, autoQueued = true,
                status = PodcastDownloadStatus.QUEUED,
                addedAt = i.toLong(),
            )
        }
        val held = listOf(
            episode(
                "heldA", source = showA, capHeld = true,
                addedAt = 99L,
            ),
            episode(
                "heldB", source = showB, capHeld = true,
                addedAt = 50L,
            ),
        )
        val before = active + held
        // Cap full: nothing promotes yet.
        assertTrue(
            PodcastSubscriptionPlanner.capHeldPromotionIds(
                before,
                PodcastSubscriptionPlanner.autoActiveCount(before),
            ).isEmpty(),
        )
        // Unsubscribe A: its queued work leaves, its stale
        // marker clears, and B's held episode is exactly
        // what promotion picks next — never A's.
        val after = PodcastEpisodePlanner.dequeueSubscription(
            before, showA,
        )
        assertEquals(
            listOf("heldB"),
            PodcastSubscriptionPlanner.capHeldPromotionIds(
                after,
                PodcastSubscriptionPlanner.autoActiveCount(after),
            ),
        )
    }

    @Test fun cancelAllNeverPromotesCapHeld() {
        val episodes = listOf(
            episode(
                "q", autoQueued = true,
                status = PodcastDownloadStatus.QUEUED,
            ),
            episode(
                "d", autoQueued = true,
                status = PodcastDownloadStatus.DOWNLOADING,
            ),
            episode(
                "w", autoQueued = true,
                status = PodcastDownloadStatus.WAITING_WIFI,
            ),
            episode("held", capHeld = true, addedAt = 5L),
            episode(
                "done",
                status = PodcastDownloadStatus.DOWNLOADED,
            ),
            episode(
                "failed", autoQueued = true,
                status = PodcastDownloadStatus.FAILED,
            ),
        )
        val after = PodcastEpisodePlanner.cancelAllQueued(
            episodes,
        ).associateBy { it.id }
        for (id in listOf("q", "d", "w")) {
            assertEquals(
                PodcastDownloadStatus.NOT_DOWNLOADED,
                after.getValue(id).status,
            )
            assertFalse(after.getValue(id).autoQueued)
        }
        // The cap-held episode is NOT queued by cancel-all:
        // it stays held, exactly as it was. Promotion is a
        // separate decision (slot freed by finish / cancel
        // one / unsubscribe / boot), never cancel-all's.
        assertEquals(
            PodcastDownloadStatus.NOT_DOWNLOADED,
            after.getValue("held").status,
        )
        assertTrue(after.getValue("held").capHeld)
        assertFalse(after.getValue("held").autoQueued)
        // Downloaded / failed untouched, nothing deleted.
        assertEquals(
            PodcastDownloadStatus.DOWNLOADED,
            after.getValue("done").status,
        )
        assertEquals(
            PodcastDownloadStatus.FAILED,
            after.getValue("failed").status,
        )
    }

    // ---- Radio combined label ----

    @Test fun radioCombinedLabelJoinsActionSubtitleState() {
        assertEquals(
            "Play Radio Pakistan. Pakistan \u2022 Urdu " +
                "\u2022 128 kbps. Playing",
            radioStationCombinedLabel(
                stationName = "Radio Pakistan",
                subtitle = "Pakistan \u2022 Urdu \u2022 128 kbps",
                stateLabel = "Playing",
                playLabel = "Play Radio Pakistan",
            ),
        )
        // No state, no subtitle: just the play action, and
        // the station name is not read a second time.
        assertEquals(
            "Play Radio Pakistan",
            radioStationCombinedLabel(
                stationName = "Radio Pakistan",
                subtitle = "",
                stateLabel = null,
                playLabel = "Play Radio Pakistan",
            ),
        )
        // Blank play label falls back to the station name;
        // blanks and exact duplicates drop out.
        assertEquals(
            "Radio Pakistan",
            radioStationCombinedLabel(
                stationName = "Radio Pakistan",
                subtitle = "Radio Pakistan",
                stateLabel = "  ",
                playLabel = "",
            ),
        )
        // A state already ending in a full stop does not
        // gain a second one from the separator.
        assertEquals(
            "Play X. This station is off right now. " +
                "Please pick another",
            radioStationCombinedLabel(
                stationName = "X",
                subtitle = "",
                stateLabel =
                "This station is off right now. " +
                    "Please pick another.",
                playLabel = "Play X",
            ),
        )
    }

    // ---- Move-undo breakdown ----

    private fun entry(
        id: Long,
        from: ContentCategory = ContentCategory.SONGS,
        to: ContentCategory = ContentCategory.NAAT,
    ) = MoveJournalEntry(
        songId = id,
        videoId = "vid$id",
        fromCategory = from,
        toCategory = to,
        fromPath = "/music/Songs/vid$id.mp3",
        toPath = "/music/Naat/vid$id.mp3",
    )

    private fun song(
        id: Long,
        category: String = "NAAT",
        path: String = "/music/Naat/vid$id.mp3",
        videoId: String = "vid$id",
    ) = Song(
        id = id,
        videoId = videoId,
        title = "T",
        uploader = "U",
        durationSec = 60,
        filePath = path,
        thumbnailPath = null,
        category = category,
    )

    @Test fun breakdownClassifiesEveryEntryExactlyOnce() {
        val batch = MoveJournalBatch(
            1L, 0L, (1L..7L).map { entry(it) },
        )
        val current = listOf(
            song(1L), // restored file
            song(2L), // category only
            // 3 missing entirely
            song(4L, category = "QAWWALI",
                path = "/music/Qawwali/vid4.mp3"), // changed
            song(5L, path = "/music/Naat/other.mp3"), // changed
            song(6L), // attempted, failed
            song(7L), // undoable, no outcome recorded
        )
        val breakdown = MoveJournalPolicy.breakdown(
            batch, current,
            outcomes = mapOf(
                1L to MoveUndoEntryOutcome.RESTORED_FILE,
                2L to MoveUndoEntryOutcome.CATEGORY_ONLY,
                6L to MoveUndoEntryOutcome.FAILED,
            ),
        )
        assertEquals(
            MoveUndoBreakdown(
                restoredFile = 1,
                categoryOnly = 1,
                skippedMissing = 1,
                skippedChanged = 2,
                failed = 2,
            ),
            breakdown,
        )
        // Total invariant: every entry accounted for.
        assertEquals(batch.entries.size, breakdown.total)
        assertEquals(2, breakdown.restored)
        assertEquals(3, breakdown.skipped)
        assertEquals(5, breakdown.leftAsIs)
    }

    @Test fun breakdownIdentityReplacedIsChangedNotMissing() {
        val batch = MoveJournalBatch(1L, 0L, listOf(entry(1L)))
        val breakdown = MoveJournalPolicy.breakdown(
            batch,
            listOf(song(1L, videoId = "someone-else")),
        )
        assertEquals(0, breakdown.skippedMissing)
        assertEquals(1, breakdown.skippedChanged)
        assertEquals(1, breakdown.total)
    }

    @Test fun breakdownEmptyBatchAndPlusInvariant() {
        val empty = MoveJournalPolicy.breakdown(
            MoveJournalBatch(1L, 0L, emptyList()), emptyList(),
        )
        assertEquals(MoveUndoBreakdown(), empty)
        assertEquals(0, empty.total)
        val sum = MoveUndoBreakdown(restoredFile = 2, failed = 1) +
            MoveUndoBreakdown(
                categoryOnly = 3, skippedMissing = 4,
                skippedChanged = 5,
            )
        assertEquals(15, sum.total)
        assertEquals(5, sum.restored)
        assertEquals(9, sum.skipped)
        try {
            MoveUndoBreakdown(failed = -1)
            fail("negative breakdown count must be refused")
        } catch (_: IllegalArgumentException) {
            // Expected: counts can never go negative.
        }
    }

    // ---- Journal boot prune decision ----

    @Test fun bootPrunePersistsOnlyOnChange() {
        val now = 100L * 24 * 60 * 60 * 1000
        val fresh = MoveJournalBatch(
            2L, now, listOf(entry(1L)),
        )
        val old = MoveJournalBatch(
            1L, now - MoveJournalPolicy.PRUNE_AGE_MS - 1,
            listOf(entry(2L)),
        )
        // Healthy journal: no rewrite on boot.
        val healthy = MoveJournalPolicy.pruneOnBoot(
            MoveJournalPolicy.encode(listOf(fresh)), now,
        )
        assertFalse(healthy.shouldPersist)
        assertEquals(listOf(fresh), healthy.batches)
        // Old batch present: prune persists the fresh rest.
        val pruned = MoveJournalPolicy.pruneOnBoot(
            MoveJournalPolicy.encode(listOf(old, fresh)), now,
        )
        assertTrue(pruned.shouldPersist)
        assertEquals(listOf(fresh), pruned.batches)
        // Everything old: persists the empty journal (the
        // entries really are gone, by age, not by accident).
        val allOld = MoveJournalPolicy.pruneOnBoot(
            MoveJournalPolicy.encode(listOf(old)), now,
        )
        assertTrue(allOld.shouldPersist)
        assertTrue(allOld.batches.isEmpty())
    }

    @Test fun bootPruneNeverOverwritesCorruptOrBlank() {
        val now = System.currentTimeMillis()
        for (raw in listOf(
            null, "", "   ", "not json", "{\"v\":99}",
            "{\"v\":1,\"batches\":[", "[1,2,3]",
        )) {
            val decision = MoveJournalPolicy.pruneOnBoot(raw, now)
            assertFalse(
                "corrupt/blank journal must not persist: $raw",
                decision.shouldPersist,
            )
        }
        // Valid but empty journal: nothing to change.
        val emptyValid = MoveJournalPolicy.pruneOnBoot(
            "{\"v\":1,\"batches\":[]}", now,
        )
        assertFalse(emptyValid.shouldPersist)
        assertTrue(emptyValid.batches.isEmpty())
    }

    // ---- Export identical-copy preflight ----

    @Test fun alreadyPublicRequiresDirectCategoryFolder() {
        assertTrue(
            MediaStorePublisher.isAlreadyPublic(
                "/storage/emulated/0/Music/MusicDownloader/" +
                    "Naat/a.mp3",
                ContentCategory.NAAT,
            ),
        )
        // Nested under the category: NOT already there —
        // export must still copy it into the folder itself.
        assertFalse(
            MediaStorePublisher.isAlreadyPublic(
                "/storage/emulated/0/Music/MusicDownloader/" +
                    "Naat/sub/a.mp3",
                ContentCategory.NAAT,
            ),
        )
        assertFalse(
            MediaStorePublisher.isAlreadyPublic(
                "/storage/emulated/0/Music/MusicDownloader/" +
                    "Naat/sub/deeper/a.mp3",
                ContentCategory.NAAT,
            ),
        )
        // Wrong category never counts (no category mixing).
        assertFalse(
            MediaStorePublisher.isAlreadyPublic(
                "/storage/emulated/0/Music/MusicDownloader/" +
                    "Naat/a.mp3",
                ContentCategory.SONGS,
            ),
        )
        // Folder path / trailing slash is not a file there.
        assertFalse(
            MediaStorePublisher.isAlreadyPublic(
                "/storage/emulated/0/Music/MusicDownloader/Naat/",
                ContentCategory.NAAT,
            ),
        )
        // Private app folder is not the public folder.
        assertFalse(
            MediaStorePublisher.isAlreadyPublic(
                "/data/app/files/Music/Naat/a.mp3",
                ContentCategory.NAAT,
            ),
        )
        // Video root, direct vs nested.
        assertTrue(
            MediaStorePublisher.isAlreadyPublic(
                "/storage/emulated/0/Movies/MusicDownloader/" +
                    "Songs/a.mp4",
                ContentCategory.SONGS, isVideo = true,
            ),
        )
        assertFalse(
            MediaStorePublisher.isAlreadyPublic(
                "/storage/emulated/0/Movies/MusicDownloader/" +
                    "Songs/sub/a.mp4",
                ContentCategory.SONGS, isVideo = true,
            ),
        )
    }

    @Test fun identicalPublicCopyNeedsFullProof() {
        val expectedPath = "Music/MusicDownloader/Naat"
        fun candidate(
            name: String = "a.mp3",
            path: String? = expectedPath,
            size: Long = 1000L,
            pending: Boolean = false,
            hash: String? = "abc123",
        ) = MediaStorePublisher.PublicCopyCandidate(
            displayName = name,
            relativePath = path,
            sizeBytes = size,
            isPending = pending,
            contentHash = hash,
        )
        // Proven identical: already there, zero recreate.
        assertTrue(
            MediaStorePublisher.isIdenticalPublicCopy(
                candidate(), "a.mp3", expectedPath, 1000L,
                "abc123",
            ),
        )
        // Trailing-slash relative path is the same folder.
        assertTrue(
            MediaStorePublisher.isIdenticalPublicCopy(
                candidate(path = "$expectedPath/"),
                "a.mp3", expectedPath, 1000L, "abc123",
            ),
        )
        // Nested copy never proves the folder copy exists.
        assertFalse(
            MediaStorePublisher.isIdenticalPublicCopy(
                candidate(path = "$expectedPath/sub"),
                "a.mp3", expectedPath, 1000L, "abc123",
            ),
        )
        // Other category folder never counts.
        assertFalse(
            MediaStorePublisher.isIdenticalPublicCopy(
                candidate(path = "Music/MusicDownloader/Songs"),
                "a.mp3", expectedPath, 1000L, "abc123",
            ),
        )
        // Pending half-written row, wrong size, wrong name,
        // different bytes, unread bytes: all unproven.
        assertFalse(
            MediaStorePublisher.isIdenticalPublicCopy(
                candidate(pending = true),
                "a.mp3", expectedPath, 1000L, "abc123",
            ),
        )
        assertFalse(
            MediaStorePublisher.isIdenticalPublicCopy(
                candidate(size = 999L),
                "a.mp3", expectedPath, 1000L, "abc123",
            ),
        )
        assertFalse(
            MediaStorePublisher.isIdenticalPublicCopy(
                candidate(name = "b.mp3"),
                "a.mp3", expectedPath, 1000L, "abc123",
            ),
        )
        assertFalse(
            MediaStorePublisher.isIdenticalPublicCopy(
                candidate(hash = "different"),
                "a.mp3", expectedPath, 1000L, "abc123",
            ),
        )
        assertFalse(
            MediaStorePublisher.isIdenticalPublicCopy(
                candidate(hash = null),
                "a.mp3", expectedPath, 1000L, "abc123",
            ),
        )
        assertFalse(
            MediaStorePublisher.isIdenticalPublicCopy(
                candidate(), "a.mp3", expectedPath, 1000L, null,
            ),
        )
        // Metadata alone earns a hash check, nothing more.
        assertTrue(
            MediaStorePublisher.isPublicCopyCandidate(
                candidate(hash = null),
                "a.mp3", expectedPath, 1000L,
            ),
        )
        assertFalse(
            MediaStorePublisher.isPublicCopyCandidate(
                candidate(path = "$expectedPath/sub"),
                "a.mp3", expectedPath, 1000L,
            ),
        )
    }

    // ---- Wiring locks (source) ----

    private fun sourceFile(relative: String): File {
        var dir: File? = File(".").absoluteFile
        repeat(10) {
            val base = dir ?: return@repeat
            for (candidate in listOf(
                File(base, relative),
                File(base, "app/$relative"),
            )) {
                if (candidate.isFile) return candidate
            }
            dir = base.parentFile
        }
        error("source not found: $relative")
    }

    private fun mainSource(relative: String): String =
        sourceFile("src/main/java/com/offerpk/musicdownloader/$relative")
            .readText()

    @Test fun podcastScreenWiresCapHeldAndAutoQueuedLabels() {
        val screen = mainSource("ui/PodcastScreen.kt")
        assertTrue(screen.contains("R.string.podcast_cap_held"))
        assertTrue(screen.contains("showCapHeldLabel"))
        assertTrue(screen.contains("R.string.podcast_auto_queued"))
        assertTrue(screen.contains("showAutoQueuedCue"))
    }

    @Test fun unsubscribeAndAutoOffPromoteOthers() {
        val manager = mainSource(
            "download/PodcastSubscriptionManager.kt",
        )
        val unsubscribe = manager
            .substringAfter("fun unsubscribe(")
            .substringBefore("fun setAutoDownload(")
        assertTrue(unsubscribe.contains("dequeueSubscription"))
        assertTrue(unsubscribe.contains("promoteCapHeld()"))
        val autoOff = manager
            .substringAfter("fun setAutoDownload(")
            .substringBefore("fun setAutoWifiOnly(")
        assertTrue(autoOff.contains("dequeueAutoQueued"))
        assertTrue(autoOff.contains("promoteCapHeld()"))
    }

    @Test fun cancelAllManagerNeverPromotes() {
        val manager = mainSource(
            "download/PodcastDownloadManager.kt",
        )
        val cancelAll = manager
            .substringAfter("fun cancelAllPodcastDownloads()")
            .substringBefore("fun deleteDownloadedEpisode(")
        // Test lock: cancel-all must not promote cap-held
        // episodes into the slots it just freed.
        assertFalse(cancelAll.contains("onAutoSlotFreed"))
        assertFalse(cancelAll.contains("promoteCapHeld"))
        assertTrue(cancelAll.contains("cancelAllQueued"))
    }

    @Test fun bootPromotesCapHeldAndPrunesJournal() {
        val app = mainSource("MusicApp.kt")
        assertTrue(app.contains("promoteCapHeld()"))
        assertTrue(app.contains("pruneOnBoot()"))
    }

    @Test fun radioInfoColumnMergedButtonFavouriteSeparate() {
        val tools = mainSource("ui/ToolsStudioNewScreens.kt")
        val row = tools
            .substringAfter("private fun StationRow(")
            .substringBefore("AmbientSection")
        assertTrue(row.contains("mergeDescendants = true"))
        assertTrue(row.contains("Role.Button"))
        assertTrue(row.contains("radioStationCombinedLabel"))
        assertTrue(row.contains("contentDescription = combinedLabel"))
        // Favourite keeps its own label and tap, outside the
        // merged info column.
        assertTrue(row.contains("contentDescription = favouriteLabel"))
        assertTrue(row.contains("onToggleFavourite"))
    }

    @Test fun exportPreflightIsReadOnlyAndCopyOnly() {
        val publisher = mainSource(
            "download/MediaStorePublisher.kt",
        )
        val copy = publisher
            .substringAfter("fun copyToPublic(")
            .substringBefore("private fun publishScoped(")
        assertTrue(copy.contains("hasIdenticalPublicCopy"))
        assertTrue(copy.contains("ALREADY_THERE"))
        val preflight = publisher
            .substringAfter("private fun hasIdenticalPublicCopy(")
            .substringBefore("fun copyToPublic(")
        // Zero delete/recreate in the preflight itself.
        assertFalse(preflight.contains(".delete("))
        assertFalse(preflight.contains("resolver.insert"))
        assertFalse(preflight.contains("deleteOwnedDuplicates"))
    }

    @Test fun newStringsHaveUrduScriptAndDiffer() {
        fun parse(relative: String): Map<String, String> {
            val regex = Regex(
                "<string name=\"([^\"]+)\">(.*?)</string>",
                RegexOption.DOT_MATCHES_ALL,
            )
            return regex.findAll(sourceFile(relative).readText())
                .associate {
                    it.groupValues[1] to it.groupValues[2]
                }
        }
        val en = parse("src/main/res/values/strings.xml")
        val ur = parse("src/main/res/values-ur/strings.xml")
        val urduScript = Regex("[\u0600-\u06FF]")
        for (key in listOf(
            "podcast_auto_queued", "move_undo_breakdown",
        )) {
            assertTrue("missing EN $key", en[key] != null)
            assertTrue("missing UR $key", ur[key] != null)
            assertTrue(
                "UR $key must carry Urdu script",
                urduScript.containsMatchIn(ur[key].orEmpty()),
            )
            assertFalse(
                "EN/UR $key must differ (ratchet zero slack)",
                en[key] == ur[key],
            )
        }
    }
}
