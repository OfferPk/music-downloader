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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.data.BackupManager
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.download.DownloadQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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
                Toast.makeText(context, "Backup saved ✓", Toast.LENGTH_SHORT).show()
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
                    summary = "Playlists created: ${result.librariesCreated}\n" +
                        "Songs linked: ${result.songsLinkedToLibraries}\n" +
                        "Favourites restored: ${result.favouritesRestored}\n" +
                        "Categories restored: ${result.categoriesRestored}" +
                        " (kept yours: ${result.categoryConflictsKept})\n" +
                        "Lyrics restored: ${result.lyricsRestored}" +
                        " (kept yours: ${result.lyricsKeptExisting})\n" +
                        "Settings restored: ${result.settingsRestored}\n" +
                        "Not on this phone yet: ${result.missingSongs.size}" +
                        if (result.lyricsForMissingSongs > 0) {
                            " (${result.lyricsForMissingSongs} with lyrics" +
                                " waiting — re-import after downloading)"
                        } else {
                            ""
                        }
                } catch (e: Exception) {
                    summary = "Import failed: ${e.message}"
                }
            }
        }
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Network & Backup", style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Download on Wi-Fi Only")
                Text(
                    "On mobile data you will be asked first",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = wifiOnly, onCheckedChange = {
                wifiOnly = it
                settings.wifiOnlyDownloads = it
            })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Auto-Retry Failed Downloads")
                Text(
                    "Up to 3 retries with backoff",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = autoRetry, onCheckedChange = {
                autoRetry = it
                settings.autoRetryDownloads = it
                DownloadQueue.autoRetry = it
            })
        }
        Text("Max Concurrent Downloads")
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
                )
            }
        }
        Text("Backup & Restore", style = MaterialTheme.typography.titleMedium)
        Text(
            "Playlists, favourites, categories, lyrics and settings " +
                "as one JSON file. Import merges safely — nothing is " +
                "overwritten or deleted.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                enabled = backupManager != null,
                onClick = { exportLauncher.launch("music-downloader-backup.json") },
            ) { Text("Export Backup") }
            OutlinedButton(
                enabled = backupManager != null,
                onClick = {
                    importLauncher.launch(arrayOf("application/json", "*/*"))
                },
            ) { Text("Import Backup") }
        }
    }

    summary?.let { text ->
        AlertDialog(
            onDismissRequest = { summary = null },
            title = { Text("Restore summary") },
            text = { Text(text) },
            confirmButton = {
                TextButton(onClick = { summary = null }) { Text("OK") }
            },
        )
    }
}
