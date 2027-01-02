package com.offerpk.musicdownloader.download

/**
 * Podcast offline integrity + safe repair queue
 * (v4.60 slice C).
 *
 * Duplicate audit (main v4.59): a finished episode
 * download is already verified once by
 * [DownloadIntegrity] inside the engine, and
 * [PodcastEpisodePlanner.isOfflinePlayable] only
 * proves the file still EXISTS. Nothing re-checked
 * a downloaded episode afterwards: a file truncated
 * or corrupted later (storage fault, half-finished
 * copy, another app) stayed DOWNLOADED, was offered
 * as an offline pick, and failed only at play time
 * with no repair path except manual delete +
 * re-download. This file is that missing re-check —
 * it does not repeat the download-time check, it
 * reuses its verdict type.
 *
 * Contract, all local, nothing leaves the phone:
 * - A scan only READS: file size on disk plus the
 *   same playable probe the download path uses
 *   ([DownloadIntegrity.verify]). It never deletes,
 *   moves, renames or re-queues anything, and it
 *   never changes an episode's status. Broken or
 *   incomplete episodes land in a SEPARATE repair
 *   queue; the episode row stays exactly as it was
 *   until the user acts.
 * - Repair starts only on the user's explicit
 *   confirmation. The old file is first renamed to
 *   a repair-backup name in the same podcast folder
 *   (never deleted), then a fresh copy is queued
 *   through the normal podcast queue with every
 *   existing gate (Wi-Fi-only, budget, schedule,
 *   storage) unchanged. Episodes never enter the
 *   Songs / Naat / Qawwali library or queues.
 * - The old backup is deleted ONLY after the
 *   replacement download has landed and passed the
 *   engine's integrity verification, and only after
 *   a second explicit confirmation naming that one
 *   backup file. There is no wipe, no bulk delete,
 *   and no automatic cleanup of backups.
 * - If the replacement fails and no new final file
 *   is in the way, the backup is renamed back and
 *   the episode returns to DOWNLOADED exactly as
 *   before the repair — a failed repair loses
 *   nothing that was there before it.
 * - Category, played state, resume point, title and
 *   show are never touched by scan, repair or
 *   restore. No key, taste or listening history is
 *   read here, and nothing is sent anywhere.
 */
enum class PodcastRepairReason {
    /** Status says downloaded, the file is gone. */
    MISSING_FILE,

    /** No safe podcast file name on the row. */
    UNSAFE_NAME,

    /** File exists but holds no audio bytes. */
    EMPTY_FILE,

    /** File far too small to hold the episode. */
    TOO_SMALL,

    /** Probe cannot read it as playable audio. */
    UNPLAYABLE,

    /** Readable container, but no audio track. */
    NO_AUDIO,

    /** Playable head, drastically short tail. */
    TRUNCATED,

    /** Much smaller than when it was downloaded. */
    SIZE_SHRUNK,

    /** Duration impossibly unlike the episode. */
    WRONG_DURATION,
}

/** One broken/incomplete downloaded episode. */
data class PodcastRepairItem(
    val episodeId: String,
    val title: String,
    val show: String,
    val reason: PodcastRepairReason,
    /** Size recorded at download time; 0 = unknown. */
    val storedSizeBytes: Long,
    /** Size on disk now; -1 = file missing. */
    val actualSizeBytes: Long,
)

/** One kept old copy waiting for a delete decision. */
data class PodcastRepairBackup(
    val episodeId: String,
    val title: String,
    val backupFileName: String,
    val sizeBytes: Long,
    /** Replacement landed + verified (scan-clean). */
    val replacementVerified: Boolean,
    /**
     * Delete may be offered: verified replacement, or
     * the user already explicitly deleted this
     * episode's download. The delete itself still
     * needs its own explicit confirmation.
     */
    val canDelete: Boolean = replacementVerified,
)

object PodcastOfflineIntegrityPolicy {

    /**
     * A downloaded file that shrank by more than this
     * (and more than [SHRUNK_MIN_FRACTION] of itself)
     * since download is incomplete, even when its
     * header still probes playable. Legacy rows with
     * no recorded size (0) are never flagged on size
     * alone — unknown is not broken.
     */
    const val SHRUNK_MIN_BYTES = 64L * 1024L
    const val SHRUNK_MIN_FRACTION = 0.02

    /** Automatic re-scans closer than this are skipped. */
    const val RESCAN_MIN_INTERVAL_MS = 60_000L

    const val BACKUP_MARKER = ".repair-backup-"

    /**
     * Pure verdict for one episode. [actualSizeBytes]
     * is null when the file is missing;
     * [integrityReason] is the [DownloadIntegrity]
     * probe verdict for the file on disk, or null
     * when no probe ran (missing/unsafe name). Null
     * return = healthy or not a downloaded episode.
     */
    fun assess(
        episode: PodcastEpisode,
        actualSizeBytes: Long?,
        integrityReason: DownloadIntegrity.Reason?,
    ): PodcastRepairItem? {
        if (episode.status !=
            PodcastDownloadStatus.DOWNLOADED
        ) {
            return null
        }
        fun item(
            reason: PodcastRepairReason,
            actual: Long,
        ) = PodcastRepairItem(
            episodeId = episode.id,
            title = episode.title.ifBlank { episode.id },
            show = episode.show,
            reason = reason,
            storedSizeBytes =
                episode.sizeBytes.coerceAtLeast(0L),
            actualSizeBytes = actual,
        )
        val name = episode.fileName
        if (name == null ||
            !PodcastEpisodePlanner
                .isSafePodcastFileName(name)
        ) {
            return item(
                PodcastRepairReason.UNSAFE_NAME,
                actualSizeBytes ?: -1L,
            )
        }
        if (actualSizeBytes == null) {
            return item(PodcastRepairReason.MISSING_FILE, -1L)
        }
        val actual = actualSizeBytes.coerceAtLeast(0L)
        when (integrityReason) {
            null, DownloadIntegrity.Reason.OK -> Unit
            DownloadIntegrity.Reason.MISSING ->
                return item(
                    PodcastRepairReason.MISSING_FILE, -1L,
                )
            DownloadIntegrity.Reason.EMPTY ->
                return item(PodcastRepairReason.EMPTY_FILE, actual)
            DownloadIntegrity.Reason.TOO_SMALL ->
                return item(PodcastRepairReason.TOO_SMALL, actual)
            DownloadIntegrity.Reason.UNREADABLE,
            DownloadIntegrity.Reason.NO_VIDEO,
            -> return item(
                PodcastRepairReason.UNPLAYABLE, actual,
            )
            DownloadIntegrity.Reason.NO_AUDIO ->
                return item(PodcastRepairReason.NO_AUDIO, actual)
            DownloadIntegrity.Reason.TRUNCATED ->
                return item(PodcastRepairReason.TRUNCATED, actual)
            DownloadIntegrity.Reason.WRONG_DURATION ->
                return item(
                    PodcastRepairReason.WRONG_DURATION, actual,
                )
        }
        val stored = episode.sizeBytes
        if (stored > 0L && actual < stored) {
            val shrunkBy = stored - actual
            if (shrunkBy > SHRUNK_MIN_BYTES &&
                shrunkBy > stored * SHRUNK_MIN_FRACTION
            ) {
                return item(
                    PodcastRepairReason.SIZE_SHRUNK, actual,
                )
            }
        }
        return null
    }

    /**
     * The repair queue from scan findings: one entry
     * per episode (a double finding never queues the
     * same repair twice), worst first — missing and
     * empty before merely shrunk — then oldest
     * episode first, so the order is stable between
     * scans and never reshuffles under the user.
     */
    fun repairQueue(
        episodes: List<PodcastEpisode>,
        findings: List<PodcastRepairItem>,
    ): List<PodcastRepairItem> {
        val byId = episodes.associateBy { it.id }
        return findings
            .filter { item ->
                byId[item.episodeId]?.status ==
                    PodcastDownloadStatus.DOWNLOADED
            }
            .distinctBy { it.episodeId }
            .sortedWith(
                compareBy<PodcastRepairItem> {
                    severity(it.reason)
                }.thenBy {
                    byId[it.episodeId]?.addedAtMs ?: 0L
                }.thenBy { it.episodeId },
            )
    }

    private fun severity(reason: PodcastRepairReason): Int =
        when (reason) {
            PodcastRepairReason.MISSING_FILE,
            PodcastRepairReason.UNSAFE_NAME,
            PodcastRepairReason.EMPTY_FILE,
            -> 0
            PodcastRepairReason.TOO_SMALL,
            PodcastRepairReason.UNPLAYABLE,
            PodcastRepairReason.NO_AUDIO,
            -> 1
            PodcastRepairReason.TRUNCATED,
            PodcastRepairReason.WRONG_DURATION,
            -> 2
            PodcastRepairReason.SIZE_SHRUNK -> 3
        }

    /** True when an automatic scan may run again. */
    fun scanDue(
        lastScanAtMs: Long,
        nowMs: Long,
        forced: Boolean,
    ): Boolean = forced ||
        lastScanAtMs <= 0L ||
        nowMs - lastScanAtMs >= RESCAN_MIN_INTERVAL_MS

    /**
     * Repair may start only for a downloaded episode
     * that is really in the repair queue, and only
     * with explicit confirmation. A double tap, a
     * stale row or an already-queued episode is a
     * plain no — the queue gates themselves are the
     * normal download gates, applied by the caller.
     */
    fun canStartRepair(
        episode: PodcastEpisode?,
        inRepairQueue: Boolean,
        confirmed: Boolean,
    ): Boolean = confirmed &&
        inRepairQueue &&
        episode?.status ==
        PodcastDownloadStatus.DOWNLOADED

    /**
     * Backup name for [fileName] at [nowMs], or null
     * when the name is not a safe podcast file name.
     * The original name stays a prefix, so the backup
     * is recognisable and restorable by name alone —
     * no extra stored state to lose in a crash.
     */
    fun backupFileName(
        fileName: String,
        nowMs: Long,
        counter: Int = 0,
    ): String? {
        if (!PodcastEpisodePlanner
                .isSafePodcastFileName(fileName) ||
            BACKUP_MARKER in fileName
        ) {
            return null
        }
        val suffix = if (counter <= 0) {
            "$BACKUP_MARKER$nowMs"
        } else {
            "$BACKUP_MARKER$nowMs-$counter"
        }
        return fileName + suffix
    }

    /**
     * The original file name a backup came from, or
     * null when [backupName] is not a well-formed
     * repair backup of a safe podcast file. Anything
     * else (a library song, a path, a hand-renamed
     * file) is never named here, so restore/delete
     * can only ever touch our own backups.
     */
    fun originalFileName(backupName: String): String? {
        if ('/' in backupName || '\\' in backupName ||
            ".." in backupName
        ) {
            return null
        }
        val markerAt = backupName.indexOf(BACKUP_MARKER)
        if (markerAt <= 0) return null
        val original = backupName.substring(0, markerAt)
        val stamp = backupName.substring(
            markerAt + BACKUP_MARKER.length,
        )
        if (!stamp.matches(Regex("\\d+(-\\d+)?"))) return null
        return original.takeIf {
            PodcastEpisodePlanner.isSafePodcastFileName(it)
        }
    }

    fun isRepairBackupName(backupName: String): Boolean =
        originalFileName(backupName) != null

    /**
     * Episode id a backup belongs to: the original
     * name is `podcast-<id>.<ext>`, so the id is the
     * middle part. Null when it cannot be read —
     * such a file is left exactly as it is.
     */
    fun backupEpisodeId(backupName: String): String? {
        val original = originalFileName(backupName)
            ?: return null
        val stem = original.removePrefix(
            PodcastEpisodePlanner.PODCAST_FILE_PREFIX,
        ).substringBeforeLast('.', "")
        return stem.takeIf { it.isNotBlank() }
    }

    /**
     * The one delete gate for an old backup: explicit
     * confirmation AND a verified replacement (the
     * episode is downloaded again and scan-clean).
     * The single exception is an episode whose
     * download the user already explicitly deleted
     * ([userDeletedDownload]) — then the backup is
     * the leftover of their own delete decision, and
     * this second explicit confirmation is what
     * removes it. Never automatic, never bulk.
     */
    fun canDeleteBackup(
        confirmed: Boolean,
        backupName: String,
        replacementVerified: Boolean,
        userDeletedDownload: Boolean,
    ): Boolean = confirmed &&
        isRepairBackupName(backupName) &&
        (replacementVerified || userDeletedDownload)

    /**
     * After a failed replacement the backup goes back
     * only when it exists, no new final file blocks
     * the original name, and no verified replacement
     * landed. Otherwise both files stay untouched.
     */
    fun canRestoreBackup(
        backupExists: Boolean,
        targetExists: Boolean,
        replacementVerified: Boolean,
    ): Boolean = backupExists &&
        !targetExists &&
        !replacementVerified
}

/**
 * Episode-row transitions for repair. Kept beside
 * the policy so the planner's existing transitions
 * stay byte-identical for every old path.
 */
object PodcastRepairPlanner {

    /**
     * Confirmed repair begins: the row leaves
     * DOWNLOADED so the normal queue can take it.
     * Resume point, played state, category, title,
     * show and subscription provenance stay; the
     * user-deleted marker clears (this repair IS the
     * user's explicit choice) and no auto flag rides
     * along — the re-queue is a manual job under the
     * usual gates. Only a DOWNLOADED row moves.
     */
    fun prepareRepair(
        episodes: List<PodcastEpisode>,
        id: String,
    ): List<PodcastEpisode> = episodes.map { episode ->
        if (episode.id != id ||
            episode.status !=
            PodcastDownloadStatus.DOWNLOADED
        ) {
            episode
        } else {
            episode.copy(
                status =
                    PodcastDownloadStatus.NOT_DOWNLOADED,
                fileName = null,
                sizeBytes = 0L,
                progressPercent = -1,
                autoQueued = false,
                capHeld = false,
                userDeleted = false,
            )
        }
    }

    /**
     * Replacement failed, backup renamed back: the
     * row returns to DOWNLOADED with the restored
     * file. Only a FAILED / NOT_DOWNLOADED row with
     * a safe restored name moves; a row that meanwhile
     * downloaded a verified copy is never overwritten.
     */
    fun restoreBackup(
        episodes: List<PodcastEpisode>,
        id: String,
        fileName: String,
        sizeBytes: Long,
    ): List<PodcastEpisode> {
        if (!PodcastEpisodePlanner
                .isSafePodcastFileName(fileName)
        ) {
            return episodes
        }
        return episodes.map { episode ->
            if (episode.id != id ||
                episode.status ==
                PodcastDownloadStatus.DOWNLOADED ||
                episode.status ==
                PodcastDownloadStatus.DOWNLOADING
            ) {
                episode
            } else {
                episode.copy(
                    status =
                        PodcastDownloadStatus.DOWNLOADED,
                    fileName = fileName,
                    sizeBytes = sizeBytes.coerceAtLeast(0L),
                    progressPercent = 100,
                    autoQueued = false,
                    capHeld = false,
                )
            }
        }
    }
}
