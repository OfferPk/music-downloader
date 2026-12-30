package com.offerpk.musicdownloader.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.offerpk.musicdownloader.MainActivity
import com.offerpk.musicdownloader.R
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * One auto-backup run at a time (v4.52 Core 5):
 * the periodic schedule and "Back up now" are
 * separate WorkManager unique works, so without
 * this lock they could write the same folder at
 * once — two files racing, retention pruning
 * against a half-written sibling, status stamps
 * overwriting each other. Both runs take this
 * single lock; the second waits, then runs its
 * own backup against the settled folder. Work
 * Manager runs this worker in the app process,
 * so one process-wide lock is the whole gate.
 */
object AutoBackupRunLock {
    private val mutex = Mutex()

    /** True while a backup run holds the lock. */
    val isRunning: Boolean get() = mutex.isLocked

    suspend fun <T> withLock(
        block: suspend () -> T,
    ): T = mutex.withLock { block() }
}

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

    override suspend fun doWork(): Result =
        // Periodic + run-now, one lock (v4.52 Core 5).
        AutoBackupRunLock.withLock { doWorkLocked() }

    private suspend fun doWorkLocked(): Result {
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
            notifyFailureIfDue(
                settings, AutoBackupStatus.PERMISSION_LOST,
            )
            Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            // v4.31: cancellation is not a backup failure
            // and must not consume retry/notify state.
            throw e
        } catch (e: Exception) {
            settings.autoBackupLastStatus = AutoBackupStatus.FAILED.name
            notifyFailureIfDue(
                settings, AutoBackupStatus.FAILED,
            )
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
            podcastSpeedProvider = {
                val prefs = context.getSharedPreferences(
                    "podcast-resume", Context.MODE_PRIVATE,
                )
                if (prefs.contains("speed")) {
                    prefs.getFloat("speed", 1f)
                } else {
                    null
                }
            },
            // Facebook tab choice rides the
            // auto-backup too (v4.53 Core 4): read
            // from the engine's own prefs; strict
            // enum validation happens in the
            // snapshot, absent stays absent.
            facebookOptionsProvider = {
                val prefs = context.getSharedPreferences(
                    "facebook_download",
                    Context.MODE_PRIVATE,
                )
                prefs.getString("mode", null) to
                    prefs.getString("video_quality", null)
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
            // v4.49 Core 8: the read cap is a BYTE cap, so
            // it is MAX_FILE_BYTES — MAX_JSON_CHARS as
            // bytes refused a valid Urdu-heavy export
            // (2 bytes/char) the manual read-back accepts.
            val written = context.contentResolver
                .openInputStream(file.uri)?.use { input ->
                    com.offerpk.musicdownloader.data
                        .BoundedTextReader.read(
                            input,
                            BackupImportPolicy.MAX_FILE_BYTES,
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
            // The partial file this run just created is
            // NOT deleted (v4.52 Core 5, zero
            // deletion): retention recognises it as
            // unparseable, ignores it for the keep
            // count, never prunes a good backup
            // because of it, and never deletes it.
            throw e
        }
        settings.autoBackupLastSuccessAt = now
        // Prune truth (v4.37): the stored status carries
        // the prune outcome instead of a silent SUCCESS
        // when retention deletions failed.
        val pruneOutcome = pruneOldBackups(
            tree, settings.autoBackupKeep, file.uri.toString(),
        )
        settings.autoBackupLastStatus =
            AutoBackupPlan.successStatusWithPrune(pruneOutcome)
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
    ): AutoBackupPlan.PruneOutcome {
        var pruned = 0
        var failures = 0
        val listed = runCatching {
            val children = tree.listFiles().toList()
            // Parseability sach (v4.52 Core 5): an own
            // file retention cannot parse (partial /
            // torn / newer format) is marked
            // unparseable, so the plan ignores it for
            // the keep count and never deletes it —
            // and never prunes a good backup because
            // of it. The just-written file was already
            // read back and parsed above. Validation
            // is bounded to the newest own files; any
            // older unvalidated file is ignored too
            // (kept, never deleted on a guess).
            val validateUris = children
                .filter { child ->
                    child.isFile &&
                        AutoBackupPlan.isOwnBackupFile(
                            child.name,
                        )
                }
                .sortedByDescending { it.lastModified() }
                .take(MAX_RETENTION_VALIDATE)
                .map { it.uri.toString() }
                .toSet()
            val plan = AutoBackupPlan.retentionDeletions(
                children.mapNotNull { child ->
                    val name = child.name ?: return@mapNotNull null
                    if (!child.isFile) return@mapNotNull null
                    val uri = child.uri.toString()
                    AutoBackupPlan.FolderFile(
                        name = name,
                        lastModified = child.lastModified(),
                        uri = uri,
                        parseable = uri == justWrittenUri ||
                            (uri in validateUris &&
                                isParseableBackupFile(child)),
                    )
                },
                keep,
                justWrittenUri,
            )
            val byUri = children.associateBy { it.uri.toString() }
            plan.forEach { entry ->
                val target = byUri[entry.uri]
                if (target == null ||
                    !AutoBackupPlan.isOwnBackupFile(target.name) ||
                    // Re-judged right before deletion
                    // (v4.52 Core 5): a file that no
                    // longer parses is kept, not pruned.
                    !isParseableBackupFile(target)
                ) {
                    // Planned but not deletable as our own
                    // file: counted, never forced.
                    failures++
                    return@forEach
                }
                val deleted = runCatching { target.delete() }
                    .getOrDefault(false)
                if (deleted) pruned++ else failures++
            }
        }
        if (listed.isFailure && pruned == 0 && failures == 0) {
            // The folder could not even be listed: one
            // honest failure, not a silent zero.
            failures = 1
        }
        return AutoBackupPlan.PruneOutcome(pruned, failures)
    }

    /**
     * Tell the user a backup is not landing (v4.30),
     * under [AutoBackupNotifyPolicy]: final failures
     * only, once a day per status, silent when the
     * notification permission is off.
     */
    private fun notifyFailureIfDue(
        settings: SettingsStore,
        status: AutoBackupStatus,
    ) {
        val now = System.currentTimeMillis()
        if (!AutoBackupNotifyPolicy.shouldNotify(
                status = status,
                runAttemptCount = runAttemptCount,
                maxRetries = MAX_RETRIES,
                lastNotifiedStatus =
                    settings.autoBackupLastNotifiedStatus,
                lastNotifiedAtMs =
                    settings.autoBackupLastNotifiedAt,
                nowMs = now,
            )
        ) {
            return
        }
        val context = applicationContext
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            // v4.31: permission off must not consume the
            // 24h dedupe; granting it later still warns.
            return
        }
        settings.autoBackupLastNotifiedStatus = status.name
        settings.autoBackupLastNotifiedAt = now
        runCatching {
            val manager = context.getSystemService(
                Context.NOTIFICATION_SERVICE,
            ) as NotificationManager
            if (manager.getNotificationChannel(
                    CHANNEL_ID,
                ) == null
            ) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        context.getString(
                            R.string.auto_backup_channel,
                        ),
                        NotificationManager.IMPORTANCE_DEFAULT,
                    ),
                )
            }
            val openApp = PendingIntent.getActivity(
                context,
                NotificationDestination.BACKUP_SETTINGS
                    .requestCode,
                Intent(context, MainActivity::class.java)
                    .apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP
                        // Land on backup settings (v4.45).
                        putExtra(
                            EXTRA_OPEN_DESTINATION,
                            NotificationDestination
                                .BACKUP_SETTINGS.name,
                        )
                    },
                PendingIntent.FLAG_UPDATE_CURRENT or
                    PendingIntent.FLAG_IMMUTABLE,
            )
            val body = context.getString(
                if (status ==
                    AutoBackupStatus.PERMISSION_LOST
                ) {
                    R.string.auto_backup_notify_permission
                } else {
                    R.string.auto_backup_notify_failed
                },
            )
            val notification = NotificationCompat.Builder(
                context, CHANNEL_ID,
            )
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle(
                    context.getString(
                        R.string.auto_backup_notify_title,
                    ),
                )
                .setContentText(body)
                .setStyle(
                    NotificationCompat.BigTextStyle()
                        .bigText(body),
                )
                .setAutoCancel(true)
                .setContentIntent(openApp)
                .build()
            NotificationManagerCompat.from(context)
                .notify(NOTIFICATION_ID, notification)
        }
    }

    /**
     * Can [BackupFormat] read this folder file
     * (v4.52 Core 5)? Bounded read, parse only —
     * the content never leaves this check. Any IO
     * failure reads unparseable: kept, never pruned
     * on a guess.
     */
    private fun isParseableBackupFile(
        file: DocumentFile,
    ): Boolean = runCatching {
        val text = applicationContext.contentResolver
            .openInputStream(file.uri)?.use { input ->
                BoundedTextReader.read(
                    input,
                    BackupImportPolicy.MAX_FILE_BYTES,
                )
            } ?: return false
        AutoBackupPlan.isParseableBackupText(text)
    }.getOrDefault(false)

    companion object {
        const val MAX_RETRIES = 3

        /**
         * Own files retention will parse-judge in one
         * run (v4.52 Core 5); older ones are ignored
         * (kept) rather than judged on a guess.
         */
        const val MAX_RETENTION_VALIDATE = 64
        private const val CHANNEL_ID = "auto_backup"
        private const val NOTIFICATION_ID = 2871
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
        // KEEP, never REPLACE (v4.52 Core 5): a
        // second tap must not cancel a run already
        // writing (that is how partial files are
        // born). The running/queued run is the
        // backup the tap asked for, and the single
        // run lock serialises it against periodic.
        WorkManager.getInstance(context).enqueueUniqueWork(
            UNIQUE_NOW,
            ExistingWorkPolicy.KEEP,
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
