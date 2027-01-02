package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiVault
import com.offerpk.musicdownloader.data.BackupManager
import com.offerpk.musicdownloader.data.BackupMissingDownloadPlanner
import com.offerpk.musicdownloader.data.BackupPodcastSubscription
import com.offerpk.musicdownloader.data.BackupPreview
import com.offerpk.musicdownloader.data.BackupSong
import com.offerpk.musicdownloader.data.podcastSubscriptionsToRestrict
import com.offerpk.musicdownloader.data.undoCreatedLibraryDeletable
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioStation
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.42 slice B asal gaps: backup preview restriction
 * truth, process-wide backup mutex, missing-download
 * bulk offer fail-closed, radio heal Recent refresh,
 * undo of a restore-created playlist with a relinked
 * cover.
 */
class AsalGapsV442SliceBTest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
            File("app/src/main/java/com/offerpk/musicdownloader/$rel"),
            File("../app/src/main/java/com/offerpk/musicdownloader/$rel"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $rel")
    }

    private fun sub(
        handle: String,
        auto: Boolean = false,
        wifi: Boolean = true,
    ) = BackupPodcastSubscription(
        url = "https://www.youtube.com/@$handle/videos",
        autoDownload = auto,
        autoWifiOnly = wifi,
    )

    // ---- 5: restriction truth ----

    @Test fun restrictCountsAutoOffAndWifiOn() {
        val existing = listOf(
            sub("alpha", auto = true, wifi = true),
            sub("beta", auto = true, wifi = false),
            sub("gamma", auto = false, wifi = false),
        )
        val backup = listOf(
            // Auto off in backup: restricts alpha.
            sub("alpha", auto = false, wifi = true),
            // Auto stays on: Wi-Fi forced on, restricts beta.
            sub("beta", auto = true, wifi = false),
            // Wi-Fi on in backup: restricts gamma.
            sub("gamma", auto = false, wifi = true),
        )
        assertEquals(
            3,
            podcastSubscriptionsToRestrict(existing, backup),
        )
    }

    @Test fun restrictNeverCountsLooseningOrNew() {
        val existing = listOf(
            sub("alpha", auto = false, wifi = true),
            sub("beta", auto = true, wifi = true),
        )
        val backup = listOf(
            // Backup looser than phone: no change lands.
            sub("alpha", auto = true, wifi = false),
            // Identical: no restriction.
            sub("beta", auto = true, wifi = true),
            // New subscription: an add, not a restriction.
            sub("delta", auto = false, wifi = true),
        )
        assertEquals(
            0,
            podcastSubscriptionsToRestrict(existing, backup),
        )
        // Existing show absent from backup: untouched.
        assertEquals(
            0,
            podcastSubscriptionsToRestrict(existing, emptyList()),
        )
    }

    @Test fun restrictDuplicatesMergeMostRestrictive() {
        val existing = listOf(sub("alpha", auto = true, wifi = false))
        // One duplicate says auto on/Wi-Fi off, the other
        // auto off: most-restrictive wins, never the last.
        val backup = listOf(
            sub("alpha", auto = false, wifi = true),
            sub("Alpha", auto = true, wifi = false),
        )
        assertEquals(
            1,
            podcastSubscriptionsToRestrict(existing, backup),
        )
        // Control-character row is strict-rejected, so it
        // restricts nothing.
        val junk = listOf(
            BackupPodcastSubscription(
                url = "https://www.youtube.com/@alpha/videos\u0001",
                autoDownload = false,
                autoWifiOnly = true,
            ),
        )
        assertEquals(
            0,
            podcastSubscriptionsToRestrict(existing, junk),
        )
    }

    @Test fun previewRestrictOnlyIsNotChangesNothing() {
        val preview = BackupPreview(
            formatVersion = 2,
            exportedAt = 1L,
            fileSizeBytes = 10L,
            totalSongs = 0,
            presentSongs = 0,
            missingSongs = 0,
            favouritesToRestore = 0,
            categoriesToApply = 0,
            categoryConflictsKept = 0,
            lyricsToRestore = 0,
            lyricsKeptExisting = 0,
            bookmarksToAdd = 0,
            totalLibraries = 0,
            librariesToCreate = 0,
            linksToAdd = 0,
            settingsPresent = 0,
            settingsThatWillChange = 0,
            podcastSubscriptionsToRestrict = 2,
        )
        assertFalse(preview.changesNothing)
        assertTrue(
            preview.copy(podcastSubscriptionsToRestrict = 0)
                .changesNothing,
        )
    }

    @Test fun previewOneSnapshotAndSummaryCount() {
        val src = source("data/BackupExport.kt")
        val preview = src.substringAfter("suspend fun previewJson")
            .substringBefore("suspend fun importJson")
        // Provider invoked once for all podcast counts.
        assertEquals(
            1,
            preview.split("podcastSubscriptionsProvider")
                .size - 1,
        )
        assertTrue(
            preview.contains("podcastSubscriptionsToRestrict("),
        )
        val import = src.substringAfter("suspend fun importJson")
            .substringBefore("fun pendingUndoJournal")
        assertTrue(
            import.contains("podcastSubscriptionsRestricted"),
        )
        val ui = source("ui/NetworkBackupSection.kt")
        assertTrue(
            ui.contains("backup_preview_podcast_restricted"),
        )
        assertTrue(
            ui.contains("backup_summary_podcast_restricted"),
        )
        // Owner merge shares the counted policy.
        val mgr = source("download/PodcastSubscriptionManager.kt")
        assertTrue(mgr.contains("restrictiveBackupByUrl(restored)"))
        assertTrue(mgr.contains("restrictiveMergedAutoRules("))
    }

    // ---- 6: process-wide mutex ----

    @Test fun backupMutexSerialisesAcrossCallers() = runBlocking {
        val order = mutableListOf<String>()
        val first = async {
            BackupManager.operationMutex.withLock {
                order += "first-start"
                delay(60)
                order += "first-end"
            }
        }
        delay(10)
        val second = async {
            BackupManager.operationMutex.withLock {
                order += "second"
            }
        }
        first.await()
        second.await()
        assertEquals(
            listOf("first-start", "first-end", "second"),
            order,
        )
    }

    @Test fun importUndoExportShareCompanionMutex() {
        val src = source("data/BackupExport.kt")
        assertTrue(src.contains("companion object"))
        assertTrue(src.contains("internal val operationMutex = Mutex()"))
        // All three operations take the one lock; the
        // encrypted twins reach it through these, once.
        assertEquals(
            3,
            src.split("operationMutex.withLock").size - 1,
        )
        // v4.44: exportJson delegates to the result
        // form, which takes the one lock.
        assertTrue(
            src.contains(
                "suspend fun exportJsonWithResult()" +
                    ": BackupExportResult =\n" +
                    "        operationMutex.withLock",
            ),
        )
        assertTrue(
            src.contains(
                "suspend fun importJson(json: String)" +
                    ": ImportResult =\n" +
                    "        operationMutex.withLock",
            ),
        )
        assertTrue(src.contains("): UndoResult = operationMutex.withLock"))
        val ui = source("ui/NetworkBackupSection.kt")
        assertTrue(ui.contains("var restoreBusy"))
        assertTrue(ui.contains("backup_restore_working"))
        assertEquals(
            3,
            ui.split("restoreBusy = true").size - 1,
        )
        assertEquals(
            3,
            ui.split("restoreBusy = false").size - 1,
        )
    }

    // ---- 7: fail-closed bulk offer ----

    private fun song(
        videoId: String,
        category: String? = "SONGS",
        isAiDownload: Boolean = false,
    ) = BackupSong(
        videoId = videoId,
        title = "Title $videoId",
        uploader = "Uploader",
        isFavourite = false,
        category = category,
        durationSec = 200L,
        isAiDownload = isAiDownload,
    )

    @Test fun unreadableRemovalRecordHoldsWholeOffer() {
        val missing = listOf(
            song("abc123XYZ_-", "SONGS", isAiDownload = true),
            song("def456UVW_1", "NAAT"),
            song("ig-abcdefgh", "SONGS"),
            song("ghi789RST_2", category = null),
        )
        val held = BackupMissingDownloadPlanner.plan(
            missing,
            removalRecordReadable = false,
        )
        // No offer rows at all; would-be rows held, the
        // other buckets keep their own truth, sum exact.
        assertTrue(held.items.isEmpty())
        assertEquals(2, held.heldUnreadableCount)
        assertEquals(1, held.notDownloadableCount)
        assertEquals(1, held.unknownCategoryCount)
        assertEquals(0, held.tombstonedCount)
        assertEquals(4, held.excludedCount)
        // A genuinely empty (readable) record offers as
        // before — empty is not unreadable.
        val offered = BackupMissingDownloadPlanner.plan(
            missing,
            removalRecordReadable = true,
        )
        assertEquals(2, offered.items.size)
        assertEquals(0, offered.heldUnreadableCount)
        // Readable + tombstoned still excludes the row.
        val tombstoned = BackupMissingDownloadPlanner.plan(
            missing,
            removalRecordReadable = true,
        ) { row, _ -> row.videoId == "abc123XYZ_-" }
        assertEquals(1, tombstoned.items.size)
        assertEquals(1, tombstoned.tombstonedCount)
    }

    @Test fun vaultDistinguishesAbsentFromUnreadable() {
        val dir = Files.createTempDirectory("ai-vault-test")
            .toFile()
        try {
            val file = File(dir, "store.json")
            val valid: (String) -> Boolean = { it == "good" }
            // Absent: genuinely empty record.
            assertEquals(
                AiVault.ReadOutcome.Absent,
                AiVault.readOutcome(file, valid),
            )
            // Valid main reads as text.
            file.writeText("good")
            assertEquals(
                AiVault.ReadOutcome.Text("good"),
                AiVault.readOutcome(file, valid),
            )
            // Corrupt main, no .bak: unreadable, not empty.
            file.writeText("corrupt")
            assertEquals(
                AiVault.ReadOutcome.Unreadable,
                AiVault.readOutcome(file, valid),
            )
            // After quarantine the slots are empty, but
            // the record is lost, not empty: still
            // unreadable on the next read.
            assertEquals(
                AiVault.ReadOutcome.Unreadable,
                AiVault.readOutcome(file, valid),
            )
            // Corrupt main with a valid last-good .bak:
            // the .bak is the readable record.
            file.writeText("corrupt")
            File(dir, "store.json.bak").writeText("good")
            assertEquals(
                AiVault.ReadOutcome.Text("good"),
                AiVault.readOutcome(file, valid),
            )
            // Legacy read() behaviour unchanged.
            assertEquals("good", AiVault.read(file, valid))
        } finally {
            dir.deleteRecursively()
        }
        val ui = source("ui/NetworkBackupSection.kt")
        assertTrue(ui.contains(".loadChecked()"))
        assertTrue(ui.contains("removalRecordReadable"))
        assertTrue(
            ui.contains("backup_missing_download_held_unreadable"),
        )
    }

    // ---- 8: radio heal Recent refresh ----

    private fun station(
        uuid: String,
        url: String,
        name: String = "Station $uuid",
    ) = RadioStation(
        uuid = uuid, name = name, country = "Pakistan",
        tags = "", language = "", streamUrl = url,
        favicon = null, bitrate = 64, codec = "MP3", votes = 1,
    )

    @Test fun refreshRecentHealsRowOrderCountUnchanged() {
        val recent = listOf(
            station("uuid-1", "https://dead.example/stream"),
            station("uuid-2", "https://live.example/stream"),
            // Same dead stream under another uuid.
            station("uuid-3", "https://dead.example/stream"),
        )
        val healed = station(
            "uuid-1", "https://fresh.example/stream",
        ).copy(bitrate = 128, codec = "AAC")
        val refreshed = RadioBrowser.refreshRecent(
            recent, healed, "https://dead.example/stream",
        )
        assertEquals(recent.size, refreshed.size)
        assertEquals(
            listOf("uuid-1", "uuid-2", "uuid-3"),
            refreshed.map { it.uuid },
        )
        assertEquals(
            "https://fresh.example/stream",
            refreshed[0].streamUrl,
        )
        assertEquals(128, refreshed[0].bitrate)
        // Untouched row byte-identical.
        assertEquals(recent[1], refreshed[1])
        assertEquals(
            "https://fresh.example/stream",
            refreshed[2].streamUrl,
        )
        // No match / blank healed URL: list unchanged.
        assertEquals(
            recent,
            RadioBrowser.refreshRecent(
                recent,
                station("uuid-9", "https://x.example/s"),
                "https://other.example/s",
            ),
        )
        assertEquals(
            recent,
            RadioBrowser.refreshRecent(
                recent, station("uuid-1", ""), null,
            ),
        )
    }

    @Test fun healWritesRecentAndViewModelReReads() {
        val service = source("playback/PlaybackService.kt")
        assertTrue(service.contains("RadioBrowser.decodeRecent("))
        assertTrue(service.contains("RadioBrowser.refreshRecent("))
        assertTrue(service.contains("RadioBrowser.encodeRecent("))
        assertTrue(service.contains("app.settings.radioRecentRaw ="))
        val vm = source("ui/PlayerViewModel.kt")
        assertTrue(vm.contains("controller.radio.collect"))
        assertTrue(
            vm.contains(
                "RadioBrowser.decodeRecent(\n" +
                    "                    settings.radioRecentRaw,",
            ),
        )
    }

    // ---- extra: undo created playlist relinked cover ----

    @Test fun undoCreatedPlaylistCoverBeforeOrAfter() {
        // Artwork put-back already ran: current = before.
        assertTrue(
            undoCreatedLibraryDeletable(
                nameMatches = true,
                songsEmpty = true,
                currentArtworkPath = null,
                artworkBefore = null,
                artworkAfter = "playlist-cover.jpg",
            ),
        )
        // Put-back not yet visible: current = after.
        assertTrue(
            undoCreatedLibraryDeletable(
                nameMatches = true,
                songsEmpty = true,
                currentArtworkPath = "playlist-cover.jpg",
                artworkBefore = null,
                artworkAfter = "playlist-cover.jpg",
            ),
        )
        // User chose another cover since: playlist stays.
        assertFalse(
            undoCreatedLibraryDeletable(
                nameMatches = true,
                songsEmpty = true,
                currentArtworkPath = "user-cover.jpg",
                artworkBefore = null,
                artworkAfter = "playlist-cover.jpg",
            ),
        )
        // No journal artwork entry + user-added cover: stays.
        assertFalse(
            undoCreatedLibraryDeletable(
                nameMatches = true,
                songsEmpty = true,
                currentArtworkPath = "user-cover.jpg",
                artworkBefore = null,
                artworkAfter = null,
            ),
        )
        // Rename or a song the user added: stays.
        assertFalse(
            undoCreatedLibraryDeletable(
                nameMatches = false,
                songsEmpty = true,
                currentArtworkPath = null,
                artworkBefore = null,
                artworkAfter = "playlist-cover.jpg",
            ),
        )
        assertFalse(
            undoCreatedLibraryDeletable(
                nameMatches = true,
                songsEmpty = false,
                currentArtworkPath = null,
                artworkBefore = null,
                artworkAfter = "playlist-cover.jpg",
            ),
        )
        val src = source("data/BackupExport.kt")
        assertTrue(src.contains("undoCreatedLibraryDeletable("))
    }
}
