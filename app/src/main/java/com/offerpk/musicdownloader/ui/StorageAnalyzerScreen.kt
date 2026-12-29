package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.CacheCleanupPreview
import com.offerpk.musicdownloader.data.CacheFileInput
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.LibraryImportPlanner
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.StorageAgeBucket
import com.offerpk.musicdownloader.data.StorageAnalyzer
import com.offerpk.musicdownloader.data.StorageOverviewKind
import com.offerpk.musicdownloader.data.StorageReport
import com.offerpk.musicdownloader.data.StorageSizeBucket
import com.offerpk.musicdownloader.data.StorageTotal
import com.offerpk.musicdownloader.data.StorageTrackInput
import com.offerpk.musicdownloader.download.StorageSafety
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class StorageConfirm { CACHE, DELETE_SELECTED }

/**
 * Storage analyzer (v2.85): where the library's bytes sit, by
 * section / format / age / size, the largest tracks, and a
 * cache-cleanup preview.
 *
 * Safety: opening this screen only measures. Cache clearing
 * runs only after a confirmation that states the exact file
 * count and size, and only ever inside [cacheRoots] through
 * [StorageSafety.clearCacheContents] — downloaded audio is
 * never a cache file. Audio deletes only the tracks the user
 * ticked in the largest list, after a confirmation naming the
 * exact count, freed size, favourites and reference imports;
 * unticked tracks are unreachable from here. Reference-import
 * originals are never probed for size and never deleted (the
 * existing delete path removes only their library entry).
 */
@Composable
fun StorageAnalyzerScreen(
    songs: List<Song>,
    cacheRoots: List<File>,
    podcastDir: File? = null,
    onDeleteSongs: (List<Song>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by rememberSaveable { mutableStateOf(0) }
    var report by remember { mutableStateOf<StorageReport?>(null) }
    var inputs by remember {
        mutableStateOf<List<StorageTrackInput>>(emptyList())
    }
    var cachePreview by remember {
        mutableStateOf<CacheCleanupPreview?>(null)
    }
    var podcastBytes by remember { mutableStateOf(0L) }
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var confirm by remember { mutableStateOf<StorageConfirm?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(songs, refresh, podcastDir) {
        val scanned = withContext(Dispatchers.IO) {
            val built = songs.map { song ->
                val reference =
                    LibraryImportPlanner.isReferencePath(song.filePath)
                val size = if (reference) {
                    null
                } else {
                    File(song.filePath)
                        .takeIf { it.isFile }
                        ?.length()
                }
                StorageTrackInput(
                    songId = song.id,
                    title = song.title,
                    // Strict (v4.42): unknown stays
                    // unknown, never counted as Songs.
                    category = ContentCategory.parseStrict(
                        song.category,
                    ),
                    filePath = song.filePath,
                    sizeBytes = size,
                    dateAddedMs = song.dateAdded,
                    isFavourite = song.isFavourite,
                    isReference = reference,
                )
            }
            val cache = StorageSafety.scanEntries(
                cacheRoots.map { it to StorageSafety.Bucket.CACHE },
            ).map {
                CacheFileInput(it.name, it.sizeBytes, it.lastModifiedMs)
            }
            val podcastMeasured = podcastDir
                ?.listFiles()
                ?.filter { it.isFile }
                ?.sumOf { it.length().coerceAtLeast(0L) }
                ?: 0L
            Triple(
                built,
                StorageAnalyzer.analyze(
                    built, System.currentTimeMillis(),
                ) to podcastMeasured,
                StorageAnalyzer.cachePreview(cache),
            )
        }
        inputs = scanned.first
        report = scanned.second.first
        podcastBytes = scanned.second.second
        cachePreview = scanned.third
        // A tick survives only while its track still exists.
        val alive = songs.map { it.id }.toSet()
        selectedIds = selectedIds.intersect(alive)
    }

    val currentReport = report
    val deletePlan = remember(inputs, selectedIds) {
        StorageAnalyzer.planSelectedDelete(inputs, selectedIds)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.storage_analyzer_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = stringResource(R.string.storage_analyzer_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        message?.let { text ->
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                },
            )
        }

        if (currentReport == null) {
            Text(stringResource(R.string.storage_analyzer_scanning))
        } else if (currentReport.totalTracks == 0) {
            Text(stringResource(R.string.storage_analyzer_empty))
        } else {
            Text(
                text = stringResource(
                    R.string.storage_analyzer_total,
                    currentReport.totalTracks,
                    formatFileSize(currentReport.totalKnownBytes),
                ),
                style = MaterialTheme.typography.titleMedium,
            )
            if (currentReport.unknownSizeCount > 0) {
                Text(
                    text = stringResource(
                        R.string.storage_analyzer_unknown,
                        currentReport.unknownSizeCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            StorageCard(
                title = stringResource(
                    R.string.storage_analyzer_overview,
                ),
            ) {
                val segments = StorageAnalyzer.overviewSegments(
                    currentReport,
                    podcastBytes,
                    cachePreview?.bytes ?: 0L,
                )
                Row(
                    modifier = Modifier.fillMaxWidth().height(18.dp),
                ) {
                    segments.filter { it.fraction > 0f }
                        .forEach { segment ->
                            Box(
                                modifier = Modifier
                                    .weight(segment.fraction)
                                    .height(18.dp)
                                    .background(
                                        when (segment.kind) {
                                            StorageOverviewKind.SONGS ->
                                                MaterialTheme
                                                    .colorScheme.primary
                                            StorageOverviewKind.NAAT ->
                                                MaterialTheme
                                                    .colorScheme.secondary
                                            StorageOverviewKind.QAWWALI ->
                                                MaterialTheme
                                                    .colorScheme.tertiary
                                            StorageOverviewKind.UNKNOWN ->
                                                MaterialTheme
                                                    .colorScheme.outline
                                            StorageOverviewKind.PODCAST ->
                                                MaterialTheme
                                                    .colorScheme.error
                                            StorageOverviewKind.CACHE ->
                                                MaterialTheme.colorScheme
                                                    .onSurfaceVariant
                                        },
                                    ),
                            )
                        }
                }
                segments.forEach { segment ->
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = stringResource(
                                when (segment.kind) {
                                    StorageOverviewKind.SONGS ->
                                        R.string.category_songs
                                    StorageOverviewKind.NAAT ->
                                        R.string.category_naat
                                    StorageOverviewKind.QAWWALI ->
                                        R.string.category_qawwali
                                    StorageOverviewKind.UNKNOWN ->
                                        R.string
                                            .song_info_category_unknown
                                    StorageOverviewKind.PODCAST ->
                                        R.string
                                            .storage_analyzer_podcast
                                    StorageOverviewKind.CACHE ->
                                        R.string
                                            .storage_analyzer_cache
                                },
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = formatFileSize(segment.bytes),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                }
                if (currentReport.unknownSizeCount > 0) {
                    Text(
                        text = stringResource(
                            R.string
                                .storage_analyzer_unknown_separate,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
            }

            StorageCard(
                title = stringResource(
                    R.string.storage_analyzer_by_category,
                ),
            ) {
                ContentCategory.entries.forEach { category ->
                    BreakdownRow(
                        label = stringResource(category.labelRes),
                        total = currentReport.categoryTotals[category]
                            ?: StorageTotal(),
                        report = currentReport,
                    )
                }
                if (currentReport.unknownCategoryTotal.count > 0) {
                    BreakdownRow(
                        label = stringResource(
                            R.string.song_info_category_unknown,
                        ),
                        total = currentReport
                            .unknownCategoryTotal,
                        report = currentReport,
                    )
                }
            }

            StorageCard(
                title = stringResource(
                    R.string.storage_analyzer_by_format,
                ),
            ) {
                currentReport.formatTotals.forEach { format ->
                    BreakdownRow(
                        label = if (format.format == "UNKNOWN") {
                            stringResource(
                                R.string
                                    .storage_analyzer_format_unknown,
                            )
                        } else {
                            format.format
                        },
                        total = StorageTotal(
                            format.count, format.bytes,
                        ),
                        report = currentReport,
                    )
                }
            }

            StorageCard(
                title = stringResource(
                    R.string.storage_analyzer_by_age,
                ),
            ) {
                StorageAgeBucket.entries.forEach { bucket ->
                    BreakdownRow(
                        label = stringResource(ageLabelRes(bucket)),
                        total = currentReport.ageTotals[bucket]
                            ?: StorageTotal(),
                        report = currentReport,
                    )
                }
            }

            StorageCard(
                title = stringResource(
                    R.string.storage_analyzer_by_size,
                ),
            ) {
                StorageSizeBucket.entries.forEach { bucket ->
                    BreakdownRow(
                        label = stringResource(sizeLabelRes(bucket)),
                        total = currentReport.sizeTotals[bucket]
                            ?: StorageTotal(),
                        report = currentReport,
                    )
                }
            }

            StorageCard(
                title = stringResource(
                    R.string.storage_analyzer_largest,
                ),
            ) {
                Text(
                    text = stringResource(
                        R.string.storage_analyzer_largest_note,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                currentReport.largest.forEach { track ->
                    val checked = track.songId in selectedIds
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            // One TalkBack stop (v3.99).
                            .toggleable(
                                value = checked,
                                role = Role.Checkbox,
                                onValueChange = { tick ->
                                    selectedIds = if (tick) {
                                        selectedIds + track.songId
                                    } else {
                                        selectedIds - track.songId
                                    }
                                },
                            )
                            .semantics(mergeDescendants = true) {}
                            .padding(vertical = 4.dp),
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = null,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = track.title,
                                style = MaterialTheme.typography
                                    .bodyMedium,
                            )
                            Text(
                                text = stringResource(
                                    track.category?.labelRes
                                        ?: R.string
                                            .song_info_category_unknown,
                                ) + " · " +
                                    "${track.format} · " +
                                    formatFileSize(
                                        track.knownSizeBytes ?: 0L,
                                    ),
                                style = MaterialTheme.typography
                                    .bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                            )
                        }
                    }
                }
                if (deletePlan.canDelete) {
                    Text(
                        text = stringResource(
                            R.string.storage_analyzer_selected,
                            deletePlan.count,
                            formatFileSize(
                                deletePlan.audioBytesToFree,
                            ),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Row(
                        horizontalArrangement =
                            Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = {
                                confirm =
                                    StorageConfirm.DELETE_SELECTED
                            },
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                stringResource(
                                    R.string
                                        .storage_analyzer_delete_selected,
                                ),
                            )
                        }
                        OutlinedButton(
                            onClick = { selectedIds = emptySet() },
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                stringResource(
                                    R.string
                                        .storage_analyzer_clear_selection,
                                ),
                            )
                        }
                    }
                }
            }
        }

        StorageCard(
            title = stringResource(
                R.string.storage_analyzer_cache_title,
            ),
        ) {
            val preview = cachePreview
            when {
                preview == null -> Text(
                    stringResource(
                        R.string.storage_analyzer_scanning,
                    ),
                )
                preview.isEmpty -> Text(
                    stringResource(
                        R.string.storage_analyzer_cache_empty,
                    ),
                )
                else -> {
                    Text(
                        text = stringResource(
                            R.string.storage_analyzer_cache_preview,
                            preview.count,
                            formatFileSize(preview.bytes),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Button(
                        onClick = {
                            confirm = StorageConfirm.CACHE
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            stringResource(
                                R.string
                                    .storage_analyzer_cache_clean,
                            ),
                        )
                    }
                }
            }
        }

        OutlinedButton(
            onClick = { refresh++ },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.diagnostics_refresh))
        }
    }

    when (confirm) {
        StorageConfirm.CACHE -> {
            val preview = cachePreview
            ResponsiveAlertDialog(
                onDismissRequest = { confirm = null },
                title = {
                    Text(
                        stringResource(
                            R.string
                                .storage_analyzer_cache_confirm_title,
                        ),
                    )
                },
                text = {
                    Text(
                        stringResource(
                            R.string
                                .storage_analyzer_cache_confirm_body,
                            preview?.count ?: 0,
                            formatFileSize(preview?.bytes ?: 0L),
                        ),
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            confirm = null
                            busy = true
                            scope.launch {
                                val freed = withContext(
                                    Dispatchers.IO,
                                ) {
                                    StorageSafety
                                        .clearCacheContents(cacheRoots)
                                }
                                busy = false
                                message = context.getString(
                                    R.string
                                        .storage_analyzer_cache_done,
                                    formatFileSize(freed),
                                )
                                refresh++
                            }
                        },
                    ) {
                        Text(
                            stringResource(
                                R.string
                                    .storage_analyzer_cache_confirm,
                            ),
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = { confirm = null }) {
                        Text(stringResource(R.string.library_cancel))
                    }
                },
            )
        }
        StorageConfirm.DELETE_SELECTED -> ResponsiveAlertDialog(
            onDismissRequest = { confirm = null },
            title = {
                Text(
                    stringResource(
                        R.string.storage_analyzer_delete_title,
                    ),
                )
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        stringResource(
                            R.string.storage_analyzer_delete_body,
                            deletePlan.count,
                            formatFileSize(
                                deletePlan.audioBytesToFree,
                            ),
                        ),
                    )
                    deletePlan.tracks.take(10).forEach { track ->
                        Text(
                            text = "• ${track.title} (" +
                                formatFileSize(
                                    track.knownSizeBytes ?: 0L,
                                ) + ")",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (deletePlan.count > 10) {
                        Text(
                            stringResource(
                                R.string
                                    .storage_analyzer_more_tracks,
                                deletePlan.count - 10,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (deletePlan.favouriteCount > 0) {
                        Text(
                            stringResource(
                                R.string
                                    .storage_analyzer_delete_favourite,
                                deletePlan.favouriteCount,
                            ),
                        )
                    }
                    if (deletePlan.referenceCount > 0) {
                        Text(
                            stringResource(
                                R.string
                                    .storage_analyzer_delete_reference,
                                deletePlan.referenceCount,
                            ),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirm = null
                        val byId = songs.associateBy { it.id }
                        val chosen = deletePlan.tracks
                            .mapNotNull { byId[it.songId] }
                        // Exactly the ticked tracks, through the
                        // existing delete path (player queue and
                        // reference-original protection included).
                        onDeleteSongs(chosen)
                        message = context.getString(
                            R.string.storage_analyzer_deleted,
                            chosen.size,
                        )
                        selectedIds = emptySet()
                    },
                ) {
                    Text(
                        stringResource(
                            R.string
                                .storage_analyzer_delete_confirm,
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirm = null }) {
                    Text(stringResource(R.string.library_cancel))
                }
            },
        )
        null -> Unit
    }
}

@Composable
private fun StorageCard(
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

@Composable
private fun BreakdownRow(
    label: String,
    total: StorageTotal,
    report: StorageReport,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(
                    R.string.storage_analyzer_row,
                    total.count,
                    formatFileSize(total.bytes),
                    report.sharePercent(total.bytes),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LinearProgressIndicator(
            progress = {
                if (report.totalKnownBytes <= 0L) {
                    0f
                } else {
                    (total.bytes.toFloat() /
                        report.totalKnownBytes.toFloat())
                        .coerceIn(0f, 1f)
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun ageLabelRes(bucket: StorageAgeBucket): Int = when (bucket) {
    StorageAgeBucket.LAST_7_DAYS -> R.string.storage_analyzer_age_7
    StorageAgeBucket.LAST_30_DAYS -> R.string.storage_analyzer_age_30
    StorageAgeBucket.LAST_90_DAYS -> R.string.storage_analyzer_age_90
    StorageAgeBucket.LAST_YEAR -> R.string.storage_analyzer_age_year
    StorageAgeBucket.OLDER -> R.string.storage_analyzer_age_older
    StorageAgeBucket.UNKNOWN_DATE ->
        R.string.storage_analyzer_age_unknown
}

private fun sizeLabelRes(bucket: StorageSizeBucket): Int =
    when (bucket) {
        StorageSizeBucket.UNDER_5_MB ->
            R.string.storage_analyzer_size_under5
        StorageSizeBucket.FROM_5_TO_10_MB ->
            R.string.storage_analyzer_size_5_10
        StorageSizeBucket.FROM_10_TO_25_MB ->
            R.string.storage_analyzer_size_10_25
        StorageSizeBucket.FROM_25_TO_50_MB ->
            R.string.storage_analyzer_size_25_50
        StorageSizeBucket.OVER_50_MB ->
            R.string.storage_analyzer_size_over50
        StorageSizeBucket.UNKNOWN_SIZE ->
            R.string.storage_analyzer_size_unknown
    }
