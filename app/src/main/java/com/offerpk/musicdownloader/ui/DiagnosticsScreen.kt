package com.offerpk.musicdownloader.ui

import android.os.Build
import android.os.Environment
import android.os.StatFs
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.diagnostics.DiagnosticsReport
import com.offerpk.musicdownloader.diagnostics.ErrorHistoryStore
import com.offerpk.musicdownloader.download.DownloadQueue
import com.offerpk.musicdownloader.download.StorageSafety
import com.offerpk.musicdownloader.update.UpdateChecker
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/**
 * Diagnostics (v2.45, error history v2.46): app version, storage,
 * download-queue state and the persistent download-error history
 * on one screen, with a copyable report for support. The report is
 * built by [DiagnosticsReport], which includes only counts, sizes,
 * versions and sanitized error text — never titles, links, file
 * paths, account details or tokens. The history itself was scrubbed
 * before storage, is capped, expires, and can be cleared here;
 * nothing else on this screen changes or deletes anything.
 */
@Composable
fun DiagnosticsScreen(
    engineReady: StateFlow<Boolean>,
    ytdlpVersion: StateFlow<String?>,
    librarySongCount: Int,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val snapshots by DownloadQueue.snapshots.collectAsState()
    val errorHistory by ErrorHistoryStore.entries.collectAsState()
    val ready by engineReady.collectAsState()
    val ytdlp by ytdlpVersion.collectAsState()

    val versionName = remember {
        runCatching { UpdateChecker.installedVersionName(context) }
            .getOrDefault("")
    }
    val versionCode = remember {
        runCatching { UpdateChecker.installedVersionCode(context) }
            .getOrDefault(0L)
    }

    var refresh by rememberSaveable { mutableStateOf(0) }
    var copied by rememberSaveable { mutableStateOf(false) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    var summary by remember {
        mutableStateOf<StorageSafety.Summary?>(null)
    }
    var deviceFree by remember { mutableStateOf<Long?>(null) }
    var deviceTotal by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(refresh) {
        copied = false
        confirmClear = false
        withContext(Dispatchers.IO) {
            runCatching { ErrorHistoryStore.load(context) }
        }
        val scanned = withContext(Dispatchers.IO) {
            val musicRoot = context.getExternalFilesDir(
                Environment.DIRECTORY_MUSIC,
            )
            val music = File(musicRoot, "MusicDownloader")
            val videos = File(
                context.getExternalFilesDir(
                    Environment.DIRECTORY_MOVIES,
                ),
                "MusicDownloader",
            )
            // Same roots and order as the storage manager, so the
            // two screens always agree (TikTok claims its subtree
            // inside the music folder first).
            val result = StorageSafety.scan(
                listOf(
                    File(music, "TikTok") to
                        StorageSafety.Bucket.TIKTOK,
                    music to StorageSafety.Bucket.LIBRARY,
                    File(musicRoot, "Ringtones") to
                        StorageSafety.Bucket.LIBRARY,
                    videos to StorageSafety.Bucket.VIDEO,
                    context.cacheDir to StorageSafety.Bucket.CACHE,
                ) + listOfNotNull(context.externalCacheDir).map {
                    it to StorageSafety.Bucket.CACHE
                },
            )
            val stat = runCatching {
                StatFs(context.filesDir.absolutePath)
            }.getOrNull()
            Triple(
                result,
                stat?.availableBytes,
                stat?.totalBytes,
            )
        }
        summary = scanned.first
        deviceFree = scanned.second
        deviceTotal = scanned.third
    }

    val queueCounts = DiagnosticsReport.queueCounts(
        snapshots.map { it.status.name },
    )
    val activeOwners = snapshots
        .filter { it.status == DownloadQueue.JobStatus.ACTIVE }
        .map { it.owner }
    // Persistent history (v2.46): scrubbed before storage, capped
    // and expiring, so it survives process death and Clear really
    // empties the list. The copyable report carries the newest few.
    val errors = DiagnosticsReport.cleanErrors(
        errorHistory.map { entry ->
            DiagnosticsReport.ErrorEntry(
                owner = entry.owner,
                message = entry.message,
                details = entry.details,
                timestampMs = entry.timestampMs,
                count = entry.count,
            )
        },
    )

    val currentSummary = summary
    val report = if (currentSummary == null) {
        null
    } else {
        DiagnosticsReport.build(
            DiagnosticsReport.Input(
                versionName = versionName,
                versionCode = versionCode,
                androidRelease = Build.VERSION.RELEASE ?: "",
                androidSdk = Build.VERSION.SDK_INT,
                engineReady = ready,
                ytdlpVersion = ytdlp,
                librarySongCount = librarySongCount,
                storage = StorageSafety.Bucket.entries.map { bucket ->
                    val total = currentSummary.total(bucket)
                    DiagnosticsReport.StorageLine(
                        bucket = bucket.name.lowercase(),
                        count = total.count,
                        bytes = total.bytes,
                    )
                },
                deviceFreeBytes = deviceFree,
                deviceTotalBytes = deviceTotal,
                queue = queueCounts,
                activeOwners = activeOwners,
                errors = errors,
            ),
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.diagnostics_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = stringResource(R.string.diagnostics_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        DiagnosticsCard(title = stringResource(R.string.diagnostics_app)) {
            Text(
                stringResource(
                    R.string.diagnostics_version,
                    versionName,
                    versionCode,
                ),
            )
            Text(
                stringResource(
                    R.string.diagnostics_android,
                    Build.VERSION.RELEASE ?: "",
                    Build.VERSION.SDK_INT,
                ),
            )
            Text(
                stringResource(
                    if (ready) {
                        R.string.diagnostics_engine_ready
                    } else {
                        R.string.diagnostics_engine_not_ready
                    },
                ),
            )
            DiagnosticsReport.safeVersion(ytdlp)?.let { version ->
                Text(stringResource(R.string.diagnostics_ytdlp, version))
            }
            Text(
                stringResource(
                    R.string.diagnostics_library_songs,
                    librarySongCount,
                ),
            )
        }

        DiagnosticsCard(
            title = stringResource(R.string.storage_title),
        ) {
            if (currentSummary == null) {
                Text(stringResource(R.string.storage_scanning))
            } else {
                fun mb(bytes: Long): String =
                    DiagnosticsReport.formatBytes(bytes)
                Text(
                    stringResource(
                        R.string.storage_breakdown,
                        mb(
                            currentSummary
                                .total(StorageSafety.Bucket.LIBRARY).bytes,
                        ),
                        mb(
                            currentSummary
                                .total(StorageSafety.Bucket.TIKTOK).bytes,
                        ),
                        mb(
                            currentSummary
                                .total(StorageSafety.Bucket.VIDEO).bytes,
                        ),
                        mb(
                            currentSummary
                                .total(StorageSafety.Bucket.CACHE).bytes,
                        ),
                    ),
                )
                val partial =
                    currentSummary.total(StorageSafety.Bucket.PARTIAL)
                val quarantined =
                    currentSummary.total(StorageSafety.Bucket.QUARANTINE)
                val temps =
                    currentSummary.total(StorageSafety.Bucket.ORPHAN_TEMP)
                Text(
                    stringResource(
                        R.string.storage_leftovers,
                        partial.count,
                        mb(partial.bytes),
                        quarantined.count,
                        mb(quarantined.bytes),
                        temps.count,
                        mb(temps.bytes),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (deviceFree != null && deviceTotal != null) {
                    Text(
                        stringResource(
                            R.string.diagnostics_device_free,
                            mb(deviceFree ?: 0L),
                            mb(deviceTotal ?: 0L),
                        ),
                    )
                }
            }
        }

        DiagnosticsCard(
            title = stringResource(R.string.diagnostics_queue),
        ) {
            Text(
                stringResource(
                    R.string.diagnostics_queue_counts,
                    queueCounts.active,
                    queueCounts.queued,
                    queueCounts.done,
                    queueCounts.failed,
                    queueCounts.cancelled,
                ),
            )
            val owners = activeOwners
                .map { DiagnosticsReport.safeOwner(it) }
                .distinct()
            Text(
                stringResource(
                    R.string.diagnostics_active_engines,
                    if (owners.isEmpty()) {
                        stringResource(R.string.diagnostics_none)
                    } else {
                        owners.joinToString(", ")
                    },
                ),
            )
        }

        DiagnosticsCard(
            title = stringResource(R.string.diagnostics_last_errors),
        ) {
            Text(
                text = stringResource(
                    R.string.diagnostics_history_note,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (errorHistory.isEmpty()) {
                Text(stringResource(R.string.diagnostics_no_errors))
            } else {
                errorHistory.forEach { entry ->
                    Text(
                        text = "[${entry.owner}] ${entry.message}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    entry.details?.let { details ->
                        Text(
                            text = details,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                    val time = DiagnosticsReport.formatErrorTime(
                        entry.timestampMs,
                    )
                    Text(
                        text = if (entry.count > 1) {
                            stringResource(
                                R.string.diagnostics_error_meta_count,
                                time,
                                entry.count,
                            )
                        } else {
                            stringResource(
                                R.string.diagnostics_error_meta,
                                time,
                            )
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
                // Two taps to clear, so a stray touch cannot wipe
                // the history a support report still needs.
                OutlinedButton(
                    onClick = {
                        if (confirmClear) {
                            ErrorHistoryStore.clear(context)
                            confirmClear = false
                            copied = false
                        } else {
                            confirmClear = true
                        }
                    },
                ) {
                    Text(
                        stringResource(
                            if (confirmClear) {
                                R.string.diagnostics_clear_confirm
                            } else {
                                R.string.diagnostics_clear_history
                            },
                        ),
                    )
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = {
                    report?.let {
                        clipboardManager.setText(AnnotatedString(it))
                        copied = true
                    }
                },
                enabled = report != null,
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.diagnostics_copy))
            }
            OutlinedButton(onClick = { refresh++ }) {
                Text(stringResource(R.string.diagnostics_refresh))
            }
        }
        if (copied) {
            Text(
                text = stringResource(R.string.diagnostics_copied),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun DiagnosticsCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            content()
        }
    }
}
