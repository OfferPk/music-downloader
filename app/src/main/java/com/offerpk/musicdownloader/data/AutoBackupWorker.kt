package com.offerpk.musicdownloader.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Scheduled auto-backup (v2.59): writes the normal backup JSON into
 * the user-chosen SAF folder on a daily/weekly WorkManager schedule
 * (survives reboot and app updates; no exact-alarm permission, no
 * foreground service). Manual Export/Import are untouched, and a
 * lost folder permission only stops the schedule with a clear
 * warning in Settings — manual backup keeps working regardless.
 *
 * The backup document is exactly [BackupManager.exportJson]'s:
 * playlists/favourites/categories/lyrics/settings, no audio, no
 * paths, no secrets or tokens. Retention deletes only files
 * [AutoBackupPlan.isOwnBackupFile] recognises as this feature's own
 * (see AutoBackup.kt) — user audio and manual exports are never
 * deleted.
 */
class AutoBackupWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val settings = SettingsStore(applicationContext)
        if (
            AutoBackupPlan.parseFrequency(settings.autoBackupFrequency) ==
            AutoBackupFrequency.OFF
        ) {
            return Result.success()
        }
        val folderUri = settings.autoBackupFolderUri
        if (folderUri.isBlank()) return Result.success()
        settings.autoBackupLastAttemptAt = System.currentTimeMillis()
        return try {
            withContext(Dispatchers.IO) { runBackup(settings, folderUri) }
            Result.success()
        } catch (e: SecurityException) {
            // Folder permission revoked (or folder gone): record it so
            // Settings can warn clearly. Retrying cannot fix a missing
            // grant, so this is a finished run, not a retry loop.
            settings.autoBackupLastStatus =
                AutoBackupStatus.PERMISSION_LOST.name
            Result.success()
        } catch (e: Exception) {
            settings.autoBackupLastStatus = AutoBackupStatus.FAILED.name
            if (runAttemptCount < MAX_RETRIES) {
                Result.retry()
            } else {
                Result.failure()
            }
        }
    }

    private suspend fun runBackup(settings: SettingsStore, folderUri: String) {
        val context = applicationContext
        if (!AutoBackupScheduler.hasPersistedWritePermission(context, folderUri)) {
            throw SecurityException("auto-backup folder permission lost")
        }
        val tree = DocumentFile.fromTreeUri(context, Uri.parse(folderUri))
        if (tree == null || !tree.exists() || !tree.canWrite()) {
            throw SecurityException("auto-backup folder not writable")
        }
        val database = MusicDatabase.getInstance(context)
        val json = BackupManager(
            SongRepository(database.songDao()),
            LibraryRepository(database.libraryDao()),
            LyricsRepository(database.lyricsDao()),
            settings,
            CustomArtworkStore.directory(context),
            TrackBookmarkRepository(database.trackBookmarkDao()),
            // Podcast subscriptions ride the auto-backup too
            // (v3.72): URLs + toggles only, via their owner,
            // initialised in MusicApp before any worker runs.
            podcastSubscriptionsProvider = {
                com.offerpk.musicdownloader.download
                    .PodcastSubscriptionManager.backupSnapshot()
            },
        ).exportJson()
        val now = System.currentTimeMillis()
        val file = tree.createFile(
            "application/json",
            AutoBackupPlan.fileName(now).removeSuffix(".json"),
        ) ?: throw IllegalStateException("could not create backup file")
        try {
            val stream = context.contentResolver.openOutputStream(file.uri)
                ?: throw IllegalStateException("could not open backup file")
            stream.use { out ->
                out.write(json.toByteArray(Charsets.UTF_8))
                out.flush()
            }
            // Read-back verify before SUCCESS/prune: a torn
            // SAF write must never replace good old backups.
            val written = context.contentResolver
                .openInputStream(file.uri)?.use { input ->
                    com.offerpk.musicdownloader.data
                        .BoundedTextReader.read(
                            input,
                            BackupImportPolicy.MAX_JSON_CHARS
                                .toLong(),
                        )
                } ?: throw IllegalStateException(
                    "could not read back backup file",
                )
            if (written != json) {
                throw IllegalStateException(
                    "backup read-back mismatch",
                )
            }
            BackupFormat.parse(written)
        } catch (e: Exception) {
            // Remove only the partial file this run just created.
            runCatching { file.delete() }
            throw e
        }
        settings.autoBackupLastSuccessAt = now
        settings.autoBackupLastStatus = AutoBackupStatus.SUCCESS.name
        pruneOldBackups(
            tree, settings.autoBackupKeep, file.uri.toString(),
        )
    }

    /**
     * Keep the newest [keep] of this feature's own backups. The plan
     * (unit-tested) only ever names own-pattern files, and each
     * candidate is re-checked by name right before deletion, so a
     * manual export or an audio file can never be deleted here.
     * A failed prune never fails the backup itself.
     */
    private fun pruneOldBackups(
        tree: DocumentFile,
        keep: Int,
        justWrittenUri: String? = null,
    ) {
        runCatching {
            val children = tree.listFiles().toList()
            val plan = AutoBackupPlan.retentionDeletions(
                children.mapNotNull { child ->
                    val name = child.name ?: return@mapNotNull null
                    if (!child.isFile) return@mapNotNull null
                    AutoBackupPlan.FolderFile(
                        name = name,
                        lastModified = child.lastModified(),
                        uri = child.uri.toString(),
                    )
                },
                keep,
                justWrittenUri,
            )
            val byUri = children.associateBy { it.uri.toString() }
            plan.forEach { entry ->
                val target = byUri[entry.uri] ?: return@forEach
                if (AutoBackupPlan.isOwnBackupFile(target.name)) {
                    runCatching { target.delete() }
                }
            }
        }
    }

    companion object {
        const val MAX_RETRIES = 3
    }
}

/** Keeps the WorkManager schedule in step with the saved settings. */
object AutoBackupScheduler {
    private const val UNIQUE_PERIODIC = "auto-backup-periodic"
    private const val UNIQUE_NOW = "auto-backup-now"

    /**
     * (Re)schedule from current settings. Called on app start and
     * whenever frequency/folder/retention changes, so the schedule
     * always matches what Settings shows. Off or no folder cancels.
     */
    fun sync(context: Context) {
        val settings = SettingsStore(context)
        val frequency =
            AutoBackupPlan.parseFrequency(settings.autoBackupFrequency)
        val workManager = WorkManager.getInstance(context)
        if (
            frequency == AutoBackupFrequency.OFF ||
            settings.autoBackupFolderUri.isBlank()
        ) {
            workManager.cancelUniqueWork(UNIQUE_PERIODIC)
            return
        }
        val intervalMs = AutoBackupPlan.intervalMs(frequency)
        val flexMs = if (frequency == AutoBackupFrequency.DAILY) {
            6L * 60L * 60L * 1000L
        } else {
            AutoBackupPlan.DAY_MS
        }
        val request = PeriodicWorkRequestBuilder<AutoBackupWorker>(
            intervalMs, TimeUnit.MILLISECONDS,
            flexMs, TimeUnit.MILLISECONDS,
        )
            .setInitialDelay(
                AutoBackupPlan.initialDelayMs(
                    frequency,
                    settings.autoBackupLastSuccessAt,
                    System.currentTimeMillis(),
                ),
                TimeUnit.MILLISECONDS,
            )
            .setConstraints(
                Constraints.Builder()
                    .setRequiresBatteryNotLow(true)
                    .build(),
            )
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES,
            )
            .build()
        workManager.enqueueUniquePeriodicWork(
            UNIQUE_PERIODIC,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }

    /** "Back up now" — one immediate run, same worker, same rules. */
    fun runNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<AutoBackupWorker>()
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES,
            )
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            UNIQUE_NOW,
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    /**
     * True while Android still holds our persisted write grant for
     * the chosen folder. False after the user revokes it, the folder
     * is deleted, or the grant was never persisted — Settings shows
     * the permission-lost warning from exactly this check.
     */
    fun hasPersistedWritePermission(context: Context, folderUri: String): Boolean {
        if (folderUri.isBlank()) return false
        val wanted = Uri.parse(folderUri)
        return context.contentResolver.persistedUriPermissions.any { grant ->
            grant.uri == wanted && grant.isWritePermission
        }
    }

    /** Flags to persist when the folder picker returns. */
    const val PICKER_FLAGS: Int =
        Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION
}
