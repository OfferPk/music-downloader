package com.offerpk.musicdownloader.download

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.60 slice C: podcast offline integrity + safe
 * repair queue. Pure local verdicts — size/playable
 * re-check of downloaded episodes, separate repair
 * queue, old copy kept as backup until a verified
 * replacement, delete only on explicit confirmation.
 * No network, no key/taste/history, categories and
 * the Songs/Naat/Qawwali library never touched.
 */
class PodcastOfflineIntegrityV460SliceCTest {

    private fun downloaded(
        id: String = "abcdefghijk",
        sizeBytes: Long = 10_000_000L,
        fileName: String? = "podcast-$id.m4a",
        addedAtMs: Long = 1_000L,
    ) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = "Ep $id",
        show = "Show",
        durationMs = 1_800_000L,
        positionMs = 60_000L,
        status = PodcastDownloadStatus.DOWNLOADED,
        fileName = fileName,
        sizeBytes = sizeBytes,
        addedAtMs = addedAtMs,
        category = PodcastCategory.NEWS,
        categorySource = PodcastCategorySource.MANUAL,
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

    @Test
    fun healthyDownloadedEpisodeIsNotQueued() {
        assertNull(
            PodcastOfflineIntegrityPolicy.assess(
                downloaded(),
                actualSizeBytes = 10_000_000L,
                integrityReason = DownloadIntegrity.Reason.OK,
            ),
        )
    }

    @Test
    fun nonDownloadedEpisodesAreNeverAssessed() {
        val queued = downloaded().copy(
            status = PodcastDownloadStatus.QUEUED,
        )
        assertNull(
            PodcastOfflineIntegrityPolicy.assess(
                queued, null, null,
            ),
        )
    }

    @Test
    fun missingAndUnsafeFilesAreQueued() {
        val missing = PodcastOfflineIntegrityPolicy.assess(
            downloaded(), null, null,
        )
        assertEquals(
            PodcastRepairReason.MISSING_FILE, missing?.reason,
        )
        assertEquals(-1L, missing?.actualSizeBytes)
        val unsafe = PodcastOfflineIntegrityPolicy.assess(
            downloaded(fileName = "../song.m4a"),
            123L, null,
        )
        assertEquals(
            PodcastRepairReason.UNSAFE_NAME, unsafe?.reason,
        )
        val noName = PodcastOfflineIntegrityPolicy.assess(
            downloaded(fileName = null), null, null,
        )
        assertEquals(
            PodcastRepairReason.UNSAFE_NAME, noName?.reason,
        )
    }

    @Test
    fun playableProbeVerdictsMapToRepairReasons() {
        val cases = mapOf(
            DownloadIntegrity.Reason.EMPTY to
                PodcastRepairReason.EMPTY_FILE,
            DownloadIntegrity.Reason.TOO_SMALL to
                PodcastRepairReason.TOO_SMALL,
            DownloadIntegrity.Reason.UNREADABLE to
                PodcastRepairReason.UNPLAYABLE,
            DownloadIntegrity.Reason.NO_AUDIO to
                PodcastRepairReason.NO_AUDIO,
            DownloadIntegrity.Reason.TRUNCATED to
                PodcastRepairReason.TRUNCATED,
            DownloadIntegrity.Reason.WRONG_DURATION to
                PodcastRepairReason.WRONG_DURATION,
        )
        cases.forEach { (probe, expected) ->
            val item = PodcastOfflineIntegrityPolicy.assess(
                downloaded(), 5_000_000L, probe,
            )
            assertEquals(expected, item?.reason)
        }
    }

    @Test
    fun shrunkFileIsQueuedEvenWhenHeaderPlays() {
        val item = PodcastOfflineIntegrityPolicy.assess(
            downloaded(sizeBytes = 10_000_000L),
            actualSizeBytes = 4_000_000L,
            integrityReason = DownloadIntegrity.Reason.OK,
        )
        assertEquals(
            PodcastRepairReason.SIZE_SHRUNK, item?.reason,
        )
        assertEquals(10_000_000L, item?.storedSizeBytes)
        assertEquals(4_000_000L, item?.actualSizeBytes)
    }

    @Test
    fun tinyShrinkAndLegacyUnknownSizeNeverFlag() {
        // 10 KB shrink on 10 MB: noise, not damage.
        assertNull(
            PodcastOfflineIntegrityPolicy.assess(
                downloaded(sizeBytes = 10_000_000L),
                actualSizeBytes = 9_990_000L,
                integrityReason = DownloadIntegrity.Reason.OK,
            ),
        )
        // Legacy row, size never recorded: unknown is
        // not broken, size alone must not flag it.
        assertNull(
            PodcastOfflineIntegrityPolicy.assess(
                downloaded(sizeBytes = 0L),
                actualSizeBytes = 4_000_000L,
                integrityReason = DownloadIntegrity.Reason.OK,
            ),
        )
        // A file that grew is not incomplete.
        assertNull(
            PodcastOfflineIntegrityPolicy.assess(
                downloaded(sizeBytes = 4_000_000L),
                actualSizeBytes = 10_000_000L,
                integrityReason = DownloadIntegrity.Reason.OK,
            ),
        )
    }

    @Test
    fun repairQueueDedupesOrdersWorstFirstAndDropsStale() {
        val shrunk = downloaded(
            id = "aaaaaaaaaaa", addedAtMs = 100L,
        )
        val missing = downloaded(
            id = "bbbbbbbbbbb", addedAtMs = 200L,
        )
        val gone = downloaded(
            id = "ccccccccccc", addedAtMs = 300L,
        ).copy(status = PodcastDownloadStatus.NOT_DOWNLOADED)
        fun item(
            episode: PodcastEpisode,
            reason: PodcastRepairReason,
        ) = PodcastRepairItem(
            episodeId = episode.id,
            title = episode.title,
            show = episode.show,
            reason = reason,
            storedSizeBytes = episode.sizeBytes,
            actualSizeBytes = 0L,
        )
        val queue = PodcastOfflineIntegrityPolicy.repairQueue(
            listOf(shrunk, missing, gone),
            listOf(
                item(shrunk, PodcastRepairReason.SIZE_SHRUNK),
                item(shrunk, PodcastRepairReason.SIZE_SHRUNK),
                item(missing, PodcastRepairReason.MISSING_FILE),
                item(gone, PodcastRepairReason.MISSING_FILE),
            ),
        )
        assertEquals(
            listOf("bbbbbbbbbbb", "aaaaaaaaaaa"),
            queue.map { it.episodeId },
        )
    }

    @Test
    fun scanThrottleOnlySkipsAutomaticRescans() {
        assertTrue(
            PodcastOfflineIntegrityPolicy.scanDue(0L, 1L, false),
        )
        assertFalse(
            PodcastOfflineIntegrityPolicy.scanDue(
                100_000L, 110_000L, false,
            ),
        )
        assertTrue(
            PodcastOfflineIntegrityPolicy.scanDue(
                100_000L, 200_000L, false,
            ),
        )
        assertTrue(
            PodcastOfflineIntegrityPolicy.scanDue(
                100_000L, 100_001L, true,
            ),
        )
    }

    @Test
    fun repairNeedsQueueMembershipAndConfirmation() {
        val episode = downloaded()
        assertTrue(
            PodcastOfflineIntegrityPolicy.canStartRepair(
                episode, inRepairQueue = true, confirmed = true,
            ),
        )
        assertFalse(
            PodcastOfflineIntegrityPolicy.canStartRepair(
                episode, inRepairQueue = true, confirmed = false,
            ),
        )
        assertFalse(
            PodcastOfflineIntegrityPolicy.canStartRepair(
                episode, inRepairQueue = false, confirmed = true,
            ),
        )
        // Double tap: already re-queued, no second repair.
        assertFalse(
            PodcastOfflineIntegrityPolicy.canStartRepair(
                episode.copy(
                    status = PodcastDownloadStatus.QUEUED,
                ),
                inRepairQueue = true, confirmed = true,
            ),
        )
        assertFalse(
            PodcastOfflineIntegrityPolicy.canStartRepair(
                null, inRepairQueue = true, confirmed = true,
            ),
        )
    }

    @Test
    fun backupNamesRoundTripAndRejectForeignFiles() {
        val backup = PodcastOfflineIntegrityPolicy
            .backupFileName("podcast-abcdefghijk.m4a", 12345L)
        assertEquals(
            "podcast-abcdefghijk.m4a.repair-backup-12345",
            backup,
        )
        assertEquals(
            "podcast-abcdefghijk.m4a",
            PodcastOfflineIntegrityPolicy
                .originalFileName(backup!!),
        )
        assertEquals(
            "abcdefghijk",
            PodcastOfflineIntegrityPolicy
                .backupEpisodeId(backup),
        )
        val second = PodcastOfflineIntegrityPolicy
            .backupFileName("podcast-abcdefghijk.m4a", 12345L, 2)
        assertTrue(
            PodcastOfflineIntegrityPolicy
                .isRepairBackupName(second!!),
        )
        // A library song, a path and a hand-renamed file
        // are never named as repair backups.
        assertNull(
            PodcastOfflineIntegrityPolicy
                .backupFileName("my-song.m4a", 1L),
        )
        assertFalse(
            PodcastOfflineIntegrityPolicy.isRepairBackupName(
                "my-song.m4a.repair-backup-12345",
            ),
        )
        assertFalse(
            PodcastOfflineIntegrityPolicy.isRepairBackupName(
                "../podcast-abcdefghijk.m4a.repair-backup-1",
            ),
        )
        assertFalse(
            PodcastOfflineIntegrityPolicy.isRepairBackupName(
                "podcast-abcdefghijk.m4a.repair-backup-soon",
            ),
        )
        assertNull(
            PodcastOfflineIntegrityPolicy.backupFileName(
                backup, 999L,
            ),
        )
    }

    @Test
    fun backupDeleteNeedsConfirmationAndVerifiedReplacement() {
        val backup = "podcast-abcdefghijk.m4a.repair-backup-1"
        assertTrue(
            PodcastOfflineIntegrityPolicy.canDeleteBackup(
                confirmed = true, backupName = backup,
                replacementVerified = true,
                userDeletedDownload = false,
            ),
        )
        // No confirmation: never.
        assertFalse(
            PodcastOfflineIntegrityPolicy.canDeleteBackup(
                confirmed = false, backupName = backup,
                replacementVerified = true,
                userDeletedDownload = false,
            ),
        )
        // Replacement not verified yet: old copy stays.
        assertFalse(
            PodcastOfflineIntegrityPolicy.canDeleteBackup(
                confirmed = true, backupName = backup,
                replacementVerified = false,
                userDeletedDownload = false,
            ),
        )
        // The user's own earlier explicit download
        // delete + this explicit confirmation may clear
        // the leftover backup.
        assertTrue(
            PodcastOfflineIntegrityPolicy.canDeleteBackup(
                confirmed = true, backupName = backup,
                replacementVerified = false,
                userDeletedDownload = true,
            ),
        )
        // A foreign file is never deletable here.
        assertFalse(
            PodcastOfflineIntegrityPolicy.canDeleteBackup(
                confirmed = true, backupName = "song.m4a",
                replacementVerified = true,
                userDeletedDownload = true,
            ),
        )
    }

    @Test
    fun restoreOnlyWhenNothingBlocksOrReplacedIt() {
        assertTrue(
            PodcastOfflineIntegrityPolicy.canRestoreBackup(
                backupExists = true, targetExists = false,
                replacementVerified = false,
            ),
        )
        assertFalse(
            PodcastOfflineIntegrityPolicy.canRestoreBackup(
                backupExists = true, targetExists = true,
                replacementVerified = false,
            ),
        )
        assertFalse(
            PodcastOfflineIntegrityPolicy.canRestoreBackup(
                backupExists = true, targetExists = false,
                replacementVerified = true,
            ),
        )
        assertFalse(
            PodcastOfflineIntegrityPolicy.canRestoreBackup(
                backupExists = false, targetExists = false,
                replacementVerified = false,
            ),
        )
    }

    @Test
    fun prepareRepairKeepsListeningStateAndCategory() {
        val episode = downloaded().copy(
            played = false,
            autoQueued = true,
            userDeleted = true,
        )
        val prepared = PodcastRepairPlanner
            .prepareRepair(listOf(episode), episode.id)
            .single()
        assertEquals(
            PodcastDownloadStatus.NOT_DOWNLOADED,
            prepared.status,
        )
        assertNull(prepared.fileName)
        assertEquals(0L, prepared.sizeBytes)
        assertFalse(prepared.autoQueued)
        assertFalse(prepared.userDeleted)
        // Untouched: resume, category, title, show.
        assertEquals(60_000L, prepared.positionMs)
        assertEquals(PodcastCategory.NEWS, prepared.category)
        assertEquals(
            PodcastCategorySource.MANUAL,
            prepared.categorySource,
        )
        assertEquals(episode.title, prepared.title)
        assertEquals(episode.show, prepared.show)
        // Only a downloaded row moves.
        val queued = episode.copy(
            status = PodcastDownloadStatus.QUEUED,
        )
        assertEquals(
            queued,
            PodcastRepairPlanner
                .prepareRepair(listOf(queued), queued.id)
                .single(),
        )
    }

    @Test
    fun restoreBackupReturnsRowButNeverOverwritesVerified() {
        val failed = downloaded().copy(
            status = PodcastDownloadStatus.FAILED,
            fileName = null, sizeBytes = 0L,
        )
        val restored = PodcastRepairPlanner.restoreBackup(
            listOf(failed), failed.id,
            "podcast-${failed.id}.m4a", 4_000_000L,
        ).single()
        assertEquals(
            PodcastDownloadStatus.DOWNLOADED, restored.status,
        )
        assertEquals(4_000_000L, restored.sizeBytes)
        assertEquals(60_000L, restored.positionMs)
        assertEquals(PodcastCategory.NEWS, restored.category)
        // A verified replacement is never overwritten.
        val verified = downloaded()
        assertEquals(
            verified,
            PodcastRepairPlanner.restoreBackup(
                listOf(verified), verified.id,
                "podcast-${verified.id}.m4a", 1L,
            ).single(),
        )
        // An unsafe restored name changes nothing.
        assertEquals(
            failed,
            PodcastRepairPlanner.restoreBackup(
                listOf(failed), failed.id, "../song.m4a", 1L,
            ).single(),
        )
    }

    @Test
    fun managerScanIsReadOnlyAndRepairKeepsOldCopy() {
        val manager = source(
            "download/PodcastDownloadManager.kt",
        )
        // Scan probes with the shared integrity verdict.
        assertTrue(manager.contains("fun scanOfflineIntegrity"))
        assertTrue(manager.contains("DownloadIntegrity.verify"))
        // Repair renames the old file to a backup and
        // queues through the normal manual queue.
        assertTrue(manager.contains("fun startEpisodeRepair"))
        assertTrue(manager.contains("renameTo(target)"))
        assertTrue(manager.contains("queueEpisodeDownload(id)"))
        // Backup delete is gated by the pure policy.
        assertTrue(manager.contains("canDeleteBackup"))
        // Failed replacement restores the old copy.
        assertTrue(manager.contains("restoreRepairBackup("))
        // The repair path never wipes the folder.
        val repairSection = manager.substringAfter(
            "fun scanOfflineIntegrity",
        )
        assertFalse(repairSection.contains("deleteRecursively"))
        assertFalse(repairSection.contains("listFiles()?.forEach"))
    }

    @Test
    fun uiAndStringsEnUrParity() {
        val screen = source("ui/PodcastScreen.kt")
        assertTrue(screen.contains("PodcastRepairCard"))
        assertTrue(screen.contains("pc_repair_confirm_yes"))
        assertTrue(screen.contains("pc_repair_backup_delete"))
        val en = strings("values/strings.xml")
        val ur = strings("values-ur/strings.xml")
        val names = listOf(
            "pc_repair_title", "pc_repair_desc",
            "pc_repair_check_now", "pc_repair_checking",
            "pc_repair_all_ok", "pc_repair_queue_title",
            "pc_repair_item_sizes",
            "pc_repair_reason_missing",
            "pc_repair_reason_unsafe",
            "pc_repair_reason_empty",
            "pc_repair_reason_too_small",
            "pc_repair_reason_unplayable",
            "pc_repair_reason_no_audio",
            "pc_repair_reason_truncated",
            "pc_repair_reason_shrunk",
            "pc_repair_reason_wrong_duration",
            "pc_repair_button", "pc_repair_confirm_title",
            "pc_repair_confirm_body", "pc_repair_confirm_yes",
            "pc_repair_failed", "pc_repair_backup_title",
            "pc_repair_backup_verified",
            "pc_repair_backup_waiting",
            "pc_repair_backup_delete",
            "pc_repair_backup_restore",
            "pc_repair_backup_delete_title",
            "pc_repair_backup_delete_body",
            "pc_repair_backup_restore_title",
            "pc_repair_backup_restore_body",
        )
        names.forEach { name ->
            assertTrue("$name EN", en.contains("name=\"$name\""))
            assertTrue("$name UR", ur.contains("name=\"$name\""))
        }
    }
}
