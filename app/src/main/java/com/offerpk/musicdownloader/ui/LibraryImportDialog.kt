package com.offerpk.musicdownloader.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ImportMode
import com.offerpk.musicdownloader.data.ImportSkipReason
import com.offerpk.musicdownloader.data.LibraryImportEngine
import com.offerpk.musicdownloader.data.LibraryImportPlanner
import com.offerpk.musicdownloader.data.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private enum class ImportPhase { CHOOSE, SCANNING, PREVIEW, IMPORTING, DONE }

/**
 * "Import existing audio folder" (v2.76): pick a folder with SAF,
 * see a scan preview (counts per section, duplicates skipped,
 * manual section assignment), choose copy-vs-reference, then import
 * with progress and cancel. Original files are never moved or
 * deleted — the dialog says so in both modes.
 */
@Composable
fun LibraryImportDialog(
    existingSongs: List<Song>,
    onAddImportedSong: suspend (Song) -> Long,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Snapshot: rows imported by this dialog must not re-plan the
    // preview underneath the user.
    val existingSnapshot = remember { existingSongs }

    var phase by remember { mutableStateOf(ImportPhase.CHOOSE) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var scanAudio by remember { mutableIntStateOf(0) }
    var scanSeen by remember { mutableIntStateOf(0) }
    var scanResult by remember {
        mutableStateOf<LibraryImportEngine.ScanResult?>(null)
    }
    var overrides by remember {
        mutableStateOf<Map<String, ContentCategory>>(emptyMap())
    }
    var manualAll by remember { mutableStateOf<ContentCategory?>(null) }
    var mode by remember { mutableStateOf(ImportMode.COPY) }
    var importDone by remember { mutableIntStateOf(0) }
    var importTotal by remember { mutableIntStateOf(0) }
    var importCurrent by remember { mutableStateOf("") }
    var result by remember {
        mutableStateOf<LibraryImportEngine.ImportResult?>(null)
    }
    var job by remember { mutableStateOf<Job?>(null) }

    val plan = remember(scanResult, overrides, manualAll) {
        scanResult?.let { scan ->
            LibraryImportPlanner.plan(
                candidates = scan.candidates,
                existing = existingSnapshot,
                manualCategories = overrides,
                manualAll = manualAll,
            )
        }
    }

    fun startScan(treeUri: Uri) {
        LibraryImportEngine.persistFolderAccess(context, treeUri)
        phase = ImportPhase.SCANNING
        errorText = null
        scanAudio = 0
        scanSeen = 0
        scanResult = null
        overrides = emptyMap()
        manualAll = null
        job = scope.launch {
            try {
                val scan = LibraryImportEngine.scan(context, treeUri) {
                    audio, seen ->
                    if (seen % 5 == 0 || audio != scanAudio) {
                        scanAudio = audio
                        scanSeen = seen
                    }
                }
                scanResult = scan
                phase = ImportPhase.PREVIEW
            } catch (_: CancellationException) {
                phase = ImportPhase.CHOOSE
            } catch (_: Exception) {
                errorText = context.getString(R.string.import_scan_failed)
                phase = ImportPhase.CHOOSE
            }
        }
    }

    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) startScan(uri)
    }

    fun startImport() {
        val currentPlan = plan ?: return
        if (currentPlan.importCount == 0) return
        phase = ImportPhase.IMPORTING
        importDone = 0
        importTotal = currentPlan.importCount
        importCurrent = ""
        job = scope.launch {
            try {
                result = LibraryImportEngine.importTracks(
                    context = context,
                    items = currentPlan.importable,
                    mode = mode,
                    addSong = onAddImportedSong,
                ) { done, total, current ->
                    importDone = done
                    importTotal = total
                    importCurrent = current
                }
                phase = ImportPhase.DONE
            } catch (_: CancellationException) {
                // Engine converts its own cancellation into a result;
                // this is only a safety net.
                phase = ImportPhase.PREVIEW
            }
        }
    }

    val busy = phase == ImportPhase.SCANNING ||
        phase == ImportPhase.IMPORTING

    ResponsiveAlertDialog(
        onDismissRequest = {
            if (busy) job?.cancel() else onDismiss()
        },
        title = { Text(stringResource(R.string.import_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (phase) {
                    ImportPhase.CHOOSE -> {
                        Text(stringResource(R.string.import_choose_note))
                        Text(
                            stringResource(R.string.import_originals_note),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                        errorText?.let { error ->
                            Text(
                                error,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.semantics {
                                    liveRegion = LiveRegionMode.Polite
                                },
                            )
                        }
                    }
                    ImportPhase.SCANNING -> {
                        Text(
                            stringResource(
                                R.string.import_scanning,
                                scanAudio,
                                scanSeen,
                            ),
                            modifier = Modifier.semantics {
                                liveRegion = LiveRegionMode.Polite
                            },
                        )
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(stringResource(R.string.import_scan_note))
                    }
                    ImportPhase.PREVIEW -> {
                        val currentPlan = plan
                        val scan = scanResult
                        if (currentPlan == null || scan == null) {
                            Text(stringResource(R.string.import_scan_failed))
                        } else {
                            Text(
                                stringResource(
                                    R.string.import_preview_found,
                                    scan.candidates.size,
                                    currentPlan.importCount,
                                    formatFileSize(currentPlan.totalBytes),
                                ),
                            )
                            ContentCategory.entries.forEach { category ->
                                Text(
                                    stringResource(
                                        R.string.import_preview_category,
                                        stringResource(category.labelRes),
                                        currentPlan.countFor(category),
                                    ),
                                )
                            }
                            if (currentPlan.duplicateCount > 0) {
                                Text(
                                    stringResource(
                                        R.string.import_preview_duplicates,
                                        currentPlan.duplicateCount,
                                    ),
                                )
                            }
                            val otherSkipped =
                                currentPlan.countSkipped(
                                    ImportSkipReason.UNSUPPORTED,
                                ) + currentPlan.countSkipped(
                                    ImportSkipReason.EMPTY,
                                ) + scan.unsupportedCount
                            if (otherSkipped > 0) {
                                Text(
                                    stringResource(
                                        R.string.import_preview_unsupported,
                                        otherSkipped,
                                    ),
                                )
                            }
                            if (currentPlan.artworkCount > 0) {
                                Text(
                                    stringResource(
                                        R.string.import_preview_artwork,
                                        currentPlan.artworkCount,
                                    ),
                                )
                            }
                            if (scan.truncated) {
                                Text(
                                    stringResource(
                                        R.string.import_preview_truncated,
                                    ),
                                )
                            }
                            if (currentPlan.importCount == 0) {
                                Text(
                                    stringResource(
                                        R.string.import_preview_none,
                                    ),
                                )
                            } else {
                                Text(
                                    stringResource(
                                        R.string.import_assign_all,
                                    ),
                                    style = MaterialTheme.typography
                                        .titleSmall,
                                )
                                Row(
                                    horizontalArrangement =
                                        Arrangement.spacedBy(8.dp),
                                ) {
                                    FilterChip(
                                        selected = manualAll == null,
                                        onClick = { manualAll = null },
                                        label = {
                                            Text(
                                                stringResource(
                                                    R.string.import_auto,
                                                ),
                                            )
                                        },
                                    )
                                    ContentCategory.entries.forEach { cat ->
                                        FilterChip(
                                            selected = manualAll == cat,
                                            onClick = { manualAll = cat },
                                            label = { Text(stringResource(cat.labelRes)) },
                                        )
                                    }
                                }
                                Text(
                                    stringResource(
                                        R.string.import_assign_hint,
                                    ),
                                    style = MaterialTheme.typography
                                        .bodyMedium,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                )
                                val artworkLabel = stringResource(
                                    R.string.import_has_artwork,
                                )
                                LazyColumn(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 240.dp),
                                ) {
                                    items(
                                        currentPlan.importable,
                                        key = { it.candidate.uri },
                                    ) { item ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 4.dp),
                                            verticalAlignment =
                                                Alignment.CenterVertically,
                                        ) {
                                            Column(
                                                modifier = Modifier
                                                    .weight(1f),
                                            ) {
                                                Text(
                                                    item.candidate.title,
                                                    maxLines = 1,
                                                    overflow =
                                                        TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    buildString {
                                                        if (item.candidate
                                                                .artist
                                                                .isNotBlank()
                                                        ) {
                                                            append(
                                                                item.candidate
                                                                    .artist,
                                                            )
                                                            append(" • ")
                                                        }
                                                        if (item.candidate
                                                                .durationSec > 0
                                                        ) {
                                                            append(
                                                                formatDuration(
                                                                    item.candidate
                                                                        .durationSec,
                                                                ),
                                                            )
                                                            append(" • ")
                                                        }
                                                        append(
                                                            formatFileSize(
                                                                item.candidate
                                                                    .sizeBytes,
                                                            ),
                                                        )
                                                        if (item.candidate
                                                                .hasArtwork
                                                        ) {
                                                            append(" • ")
                                                            append(artworkLabel)
                                                        }
                                                    },
                                                    style = MaterialTheme
                                                        .typography.bodySmall,
                                                    color = MaterialTheme
                                                        .colorScheme
                                                        .onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow =
                                                        TextOverflow.Ellipsis,
                                                )
                                            }
                                            FilterChip(
                                                selected =
                                                    item.manualCategory,
                                                onClick = {
                                                    overrides = overrides +
                                                        (item.candidate.uri to
                                                            LibraryImportPlanner
                                                                .nextCategory(
                                                                    item.category,
                                                                ))
                                                },
                                                label = {
                                                    Text(stringResource(item.category.labelRes))
                                                },
                                            )
                                        }
                                    }
                                }
                                Text(
                                    stringResource(R.string.import_mode_title),
                                    style = MaterialTheme.typography
                                        .titleSmall,
                                )
                                ImportMode.entries.forEach { entry ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .selectable(
                                                selected = mode == entry,
                                                onClick = { mode = entry },
                                                role = Role.RadioButton,
                                            )
                                            .padding(vertical = 4.dp),
                                        verticalAlignment =
                                            Alignment.CenterVertically,
                                    ) {
                                        RadioButton(
                                            selected = mode == entry,
                                            onClick = null,
                                        )
                                        Column(
                                            modifier = Modifier
                                                .padding(start = 8.dp),
                                        ) {
                                            Text(
                                                stringResource(
                                                    if (entry ==
                                                        ImportMode.COPY
                                                    ) {
                                                        R.string
                                                            .import_mode_copy
                                                    } else {
                                                        R.string
                                                            .import_mode_reference
                                                    },
                                                ),
                                            )
                                            Text(
                                                stringResource(
                                                    if (entry ==
                                                        ImportMode.COPY
                                                    ) {
                                                        R.string
                                                            .import_mode_copy_note
                                                    } else {
                                                        R.string
                                                            .import_mode_reference_note
                                                    },
                                                ),
                                                style = MaterialTheme
                                                    .typography.bodySmall,
                                                color = MaterialTheme
                                                    .colorScheme
                                                    .onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                                Text(
                                    stringResource(
                                        R.string.import_originals_note,
                                    ),
                                    style = MaterialTheme.typography
                                        .bodyMedium,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                )
                            }
                        }
                    }
                    ImportPhase.IMPORTING -> {
                        Text(
                            stringResource(
                                R.string.import_progress,
                                importDone,
                                importTotal,
                            ),
                            modifier = Modifier.semantics {
                                liveRegion = LiveRegionMode.Polite
                            },
                        )
                        if (importTotal > 0) {
                            LinearProgressIndicator(
                                progress = {
                                    importDone.toFloat() /
                                        importTotal.toFloat()
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (importCurrent.isNotBlank()) {
                            Text(
                                importCurrent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(stringResource(R.string.import_cancel_note))
                    }
                    ImportPhase.DONE -> {
                        val done = result
                        Text(
                            when {
                                done == null -> stringResource(
                                    R.string.import_scan_failed,
                                )
                                done.cancelled -> stringResource(
                                    R.string.import_done_cancelled,
                                    done.imported,
                                    done.failed,
                                )
                                else -> stringResource(
                                    R.string.import_done,
                                    done.imported,
                                    done.failed,
                                )
                            },
                            modifier = Modifier.semantics {
                                liveRegion = LiveRegionMode.Polite
                            },
                        )
                        plan?.let { currentPlan ->
                            if (currentPlan.duplicateCount > 0) {
                                Text(
                                    stringResource(
                                        R.string.import_preview_duplicates,
                                        currentPlan.duplicateCount,
                                    ),
                                )
                            }
                        }
                        Text(
                            stringResource(R.string.import_originals_note),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = {
            when (phase) {
                ImportPhase.CHOOSE -> TextButton(
                    onClick = { folderPicker.launch(null) },
                ) {
                    Text(stringResource(R.string.import_choose_folder))
                }
                ImportPhase.SCANNING -> TextButton(
                    onClick = { job?.cancel() },
                ) {
                    Text(stringResource(R.string.import_cancel_scan))
                }
                ImportPhase.PREVIEW -> TextButton(
                    onClick = { startImport() },
                    enabled = (plan?.importCount ?: 0) > 0,
                ) {
                    Text(
                        stringResource(
                            R.string.import_confirm,
                            plan?.importCount ?: 0,
                        ),
                    )
                }
                ImportPhase.IMPORTING -> TextButton(
                    onClick = { job?.cancel() },
                ) {
                    Text(stringResource(R.string.import_cancel))
                }
                ImportPhase.DONE -> TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.import_done_close))
                }
            }
        },
        dismissButton = if (busy) {
            null
        } else {
            {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.library_cancel))
                }
            }
        },
    )
}
