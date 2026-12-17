package com.offerpk.musicdownloader.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.offerpk.musicdownloader.R
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import com.offerpk.musicdownloader.data.AutoBackupFrequency
import com.offerpk.musicdownloader.data.AutoBackupPlan
import com.offerpk.musicdownloader.data.AutoBackupScheduler
import com.offerpk.musicdownloader.data.AutoBackupStatus
import com.offerpk.musicdownloader.data.BackupManager
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.download.DownloadQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.withContext

/**
 * Smart network controls + playlist backup/restore (SAF, no extra
 * storage permission). Import merges, never overwrites.
 */
@Composable
fun NetworkBackupSection(
    settings: SettingsStore,
    backupManager: BackupManager?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var wifiOnly by remember { mutableStateOf(settings.wifiOnlyDownloads) }
    var maxConcurrent by remember {
        mutableStateOf(settings.maxConcurrentDownloads)
    }
    var autoRetry by remember { mutableStateOf(settings.autoRetryDownloads) }
    var summary by remember { mutableStateOf<String?>(null) }
    // Auto-backup (v2.59) state, refreshed from settings on change.
    var autoFrequency by remember {
        mutableStateOf(
            AutoBackupPlan.parseFrequency(settings.autoBackupFrequency),
        )
    }
    var autoFolderName by remember {
        mutableStateOf(settings.autoBackupFolderName)
    }
    var autoKeep by remember { mutableStateOf(settings.autoBackupKeep) }
    var autoRefresh by remember { mutableStateOf(0) }
    val autoFolderUri = settings.autoBackupFolderUri
    val autoPermissionLost = autoRefresh.let {
        autoFolderUri.isNotBlank() &&
            !AutoBackupScheduler.hasPersistedWritePermission(
                context, autoFolderUri,
            )
    }
    val folderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            // Persist read+write so the scheduled worker can write
            // there later, with the app closed. If persisting fails,
            // the permission-lost warning below says so plainly.
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri, AutoBackupScheduler.PICKER_FLAGS,
                )
            }
            settings.autoBackupFolderUri = uri.toString()
            val name = runCatching {
                DocumentFile.fromTreeUri(context, uri)?.name
            }.getOrNull().orEmpty()
            settings.autoBackupFolderName = name
            autoFolderName = name
            autoRefresh++
            AutoBackupScheduler.sync(context)
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null && backupManager != null) {
            scope.launch {
                val json = backupManager.exportJson()
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use {
                        it.write(json.toByteArray())
                    }
                }
                Toast.makeText(context, R.string.backup_saved, Toast.LENGTH_SHORT).show()
            }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null && backupManager != null) {
            scope.launch {
                try {
                    val json = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)
                            ?.bufferedReader()?.readText() ?: ""
                    }
                    val result = backupManager.importJson(json)
                    // Restored preferences take effect now, not next launch:
                    // refresh the switches above and the download queue.
                    wifiOnly = settings.wifiOnlyDownloads
                    maxConcurrent = settings.maxConcurrentDownloads
                    autoRetry = settings.autoRetryDownloads
                    DownloadQueue.maxConcurrent = settings.maxConcurrentDownloads
                    DownloadQueue.autoRetry = settings.autoRetryDownloads
                    summary = listOf(
                        context.getString(
                            R.string.backup_summary_playlists,
                            result.librariesCreated,
                        ),
                        context.getString(
                            R.string.backup_summary_songs,
                            result.songsLinkedToLibraries,
                        ),
                        context.getString(
                            R.string.backup_summary_favourites,
                            result.favouritesRestored,
                        ),
                        context.getString(
                            R.string.backup_summary_categories,
                            result.categoriesRestored,
                            result.categoryConflictsKept,
                        ),
                        context.getString(
                            R.string.backup_summary_lyrics,
                            result.lyricsRestored,
                            result.lyricsKeptExisting,
                        ),
                        context.getString(
                            R.string.backup_summary_settings,
                            result.settingsRestored,
                        ),
                        context.getString(
                            R.string.backup_summary_missing,
                            result.missingSongs.size,
                        ) + if (result.lyricsForMissingSongs > 0) {
                            context.getString(
                                R.string.backup_summary_missing_lyrics,
                                result.lyricsForMissingSongs,
                            )
                        } else {
                            ""
                        },
                    ).joinToString("\n")
                } catch (e: Exception) {
                    summary = context.getString(
                        R.string.backup_import_failed,
                        e.message ?: "",
                    )
                }
            }
        }
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            stringResource(R.string.network_backup_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.network_wifi_only))
                Text(
                    stringResource(R.string.network_wifi_only_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val wifiOnlyLabel = stringResource(R.string.network_wifi_only)
            Switch(
                checked = wifiOnly,
                onCheckedChange = {
                    wifiOnly = it
                    settings.wifiOnlyDownloads = it
                },
                modifier = Modifier.semantics {
                    contentDescription = wifiOnlyLabel
                },
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.network_auto_retry))
                Text(
                    stringResource(R.string.network_auto_retry_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val autoRetryLabel = stringResource(R.string.network_auto_retry)
            Switch(
                checked = autoRetry,
                onCheckedChange = {
                    autoRetry = it
                    settings.autoRetryDownloads = it
                    DownloadQueue.autoRetry = it
                },
                modifier = Modifier.semantics {
                    contentDescription = autoRetryLabel
                },
            )
        }
        Text(stringResource(R.string.network_max_concurrent))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(1, 2, 3).forEach { value ->
                FilterChip(
                    selected = maxConcurrent == value,
                    onClick = {
                        maxConcurrent = value
                        settings.maxConcurrentDownloads = value
                        DownloadQueue.maxConcurrent = value
                    },
                    label = { Text(value.toString()) },
                    modifier = Modifier.semantics {
                        contentDescription = context.getString(
                            R.string.a11y_max_concurrent,
                            value,
                        )
                    },
                )
            }
        }
        Text(
            stringResource(R.string.backup_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            stringResource(R.string.backup_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                enabled = backupManager != null,
                onClick = { exportLauncher.launch("music-downloader-backup.json") },
            ) { Text(stringResource(R.string.backup_export)) }
            OutlinedButton(
                enabled = backupManager != null,
                onClick = {
                    importLauncher.launch(arrayOf("application/json", "*/*"))
                },
            ) { Text(stringResource(R.string.backup_import)) }
        }
        Text(
            stringResource(R.string.auto_backup_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            stringResource(R.string.auto_backup_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                AutoBackupFrequency.OFF to R.string.auto_backup_off,
                AutoBackupFrequency.DAILY to R.string.auto_backup_daily,
                AutoBackupFrequency.WEEKLY to R.string.auto_backup_weekly,
            ).forEach { (frequency, labelRes) ->
                val label = stringResource(labelRes)
                FilterChip(
                    selected = autoFrequency == frequency,
                    onClick = {
                        autoFrequency = frequency
                        settings.autoBackupFrequency = frequency.name
                        AutoBackupScheduler.sync(context)
                        autoRefresh++
                    },
                    label = { Text(label) },
                    modifier = Modifier.semantics {
                        contentDescription = context.getString(
                            R.string.a11y_auto_backup_frequency, label,
                        )
                    },
                )
            }
        }
        Text(
            if (autoFolderName.isBlank()) {
                stringResource(R.string.auto_backup_folder_none)
            } else {
                stringResource(
                    R.string.auto_backup_folder_chosen, autoFolderName,
                )
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (
            autoFrequency != AutoBackupFrequency.OFF &&
            autoFolderUri.isBlank()
        ) {
            Text(
                stringResource(R.string.auto_backup_need_folder),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                },
            )
        }
        if (autoPermissionLost) {
            Text(
                stringResource(R.string.auto_backup_permission_lost),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                },
            )
        }
        Text(stringResource(R.string.auto_backup_keep))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AutoBackupPlan.KEEP_CHOICES.forEach { value ->
                FilterChip(
                    selected = autoKeep == value,
                    onClick = {
                        autoKeep = value
                        settings.autoBackupKeep = value
                    },
                    label = {
                        Text(
                            stringResource(
                                R.string.auto_backup_keep_count, value,
                            ),
                        )
                    },
                    modifier = Modifier.semantics {
                        contentDescription = context.getString(
                            R.string.a11y_auto_backup_keep, value,
                        )
                    },
                )
            }
        }
        val lastSuccess = settings.autoBackupLastSuccessAt
        Text(
            if (lastSuccess <= 0L) {
                stringResource(R.string.auto_backup_last_never)
            } else {
                stringResource(
                    R.string.auto_backup_last_at,
                    DateFormat.getDateTimeInstance()
                        .format(Date(lastSuccess)),
                )
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        when (AutoBackupPlan.parseStatus(settings.autoBackupLastStatus)) {
            AutoBackupStatus.SUCCESS -> Text(
                stringResource(R.string.auto_backup_status_success),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            AutoBackupStatus.FAILED -> Text(
                stringResource(R.string.auto_backup_status_failed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            // PERMISSION_LOST is the warning above; NEVER needs no line.
            else -> Unit
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { folderLauncher.launch(null) }) {
                Text(stringResource(R.string.auto_backup_choose_folder))
            }
            OutlinedButton(
                enabled = autoFrequency != AutoBackupFrequency.OFF &&
                    autoFolderUri.isNotBlank() && !autoPermissionLost,
                onClick = {
                    AutoBackupScheduler.runNow(context)
                    Toast.makeText(
                        context,
                        R.string.auto_backup_started,
                        Toast.LENGTH_SHORT,
                    ).show()
                },
            ) { Text(stringResource(R.string.auto_backup_run_now)) }
        }
    }

    summary?.let { text ->
        AlertDialog(
            onDismissRequest = { summary = null },
            title = { Text(stringResource(R.string.backup_restore_summary)) },
            text = {
                Text(
                    text,
                    modifier = Modifier.semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = { summary = null }) { Text(stringResource(R.string.update_ok)) }
            },
        )
    }
}
