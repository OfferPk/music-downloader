package com.offerpk.musicdownloader.ui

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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.RadioButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.DuplicateConfidence
import com.offerpk.musicdownloader.data.DuplicateGroup
import com.offerpk.musicdownloader.data.DuplicateMergeOptions
import com.offerpk.musicdownloader.data.DuplicateMergePlanner
import com.offerpk.musicdownloader.data.LibraryHealthAnalyzer
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.TrackLyrics

private const val MAX_LISTED = 20

private enum class HealthConfirm { MISSING }

/**
 * Library health (v2.50): missing audio files, duplicate titles,
 * per-category counts and lyrics coverage in one place.
 *
 * Safety: this screen only reports until the user confirms an
 * action in a dialog that says exactly what will happen.
 * - Missing entries: row-only removal through the existing
 *   cleanup, which re-checks each file and never deletes audio.
 * - Duplicate review (v2.73): exact audio-hash groups and
 *   probable title+duration groups, decided one group at a
 *   time. The old bulk "delete every extra title copy" action
 *   is gone: audio deletes only after that group's own
 *   confirmation, with the keep copy chosen by the user,
 *   preview play per copy, optional favourite / playlist /
 *   play-count merge onto the kept copy, and a warning when a
 *   group spans sections.
 */
@Composable
fun LibraryHealthScreen(
    songs: List<Song>,
    missingFileSongIds: Set<Long>,
    loadLyrics: suspend () -> List<TrackLyrics>,
    onRefreshMissing: () -> Unit,
    onCleanupBroken: () -> Unit,
    duplicateReview: DuplicateReviewState,
    duplicateMessage: String?,
    playlistNames: Map<Long, String>,
    onScanDuplicates: () -> Unit,
    onCancelDuplicateScan: () -> Unit,
    onPreviewSong: (Song) -> Unit,
    onApplyDuplicateMerge: (
        DuplicateGroup, Long, DuplicateMergeOptions,
    ) -> Unit,
    modifier: Modifier = Modifier,
) {
    val clipboardManager = LocalClipboardManager.current
    var refresh by rememberSaveable { mutableStateOf(0) }
    var copied by rememberSaveable { mutableStateOf(false) }
    var lyrics by remember { mutableStateOf<List<TrackLyrics>?>(null) }
    var confirm by remember { mutableStateOf<HealthConfirm?>(null) }

    LaunchedEffect(refresh) {
        copied = false
        lyrics = runCatching { loadLyrics() }.getOrDefault(emptyList())
    }

    val loadedLyrics = lyrics
    val report = remember(songs, missingFileSongIds, loadedLyrics) {
        loadedLyrics?.let {
            LibraryHealthAnalyzer.analyze(songs, missingFileSongIds, it)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.health_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = stringResource(R.string.health_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (report == null) {
            Text(stringResource(R.string.health_checking))
            return@Column
        }

        if (report.isHealthy && report.totalSongs > 0) {
            Text(
                text = stringResource(R.string.health_all_good),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        HealthCard(title = stringResource(R.string.health_overview)) {
            Text(
                stringResource(
                    R.string.health_total_songs,
                    report.totalSongs,
                ),
            )
            ContentCategory.entries.forEach { cat ->
                Text(
                    stringResource(
                        R.string.health_category_count,
                        cat.label,
                        report.categoryCounts[cat] ?: 0,
                    ),
                )
            }
            if (report.unknownCategoryCount > 0) {
                Text(
                    stringResource(
                        R.string.health_unknown_category,
                        report.unknownCategoryCount,
                    ),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        HealthCard(title = stringResource(R.string.health_missing)) {
            if (report.missingSongs.isEmpty()) {
                Text(stringResource(R.string.health_missing_none))
            } else {
                Text(
                    stringResource(
                        R.string.health_missing_count,
                        report.missingSongs.size,
                    ),
                )
                report.missingSongs.take(MAX_LISTED).forEach { song ->
                    Text(
                        text = "• ${song.title}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (report.missingSongs.size > MAX_LISTED) {
                    Text(
                        stringResource(
                            R.string.health_and_more,
                            report.missingSongs.size - MAX_LISTED,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedButton(
                    onClick = { confirm = HealthConfirm.MISSING },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        stringResource(
                            R.string.health_remove_missing,
                            report.missingSongs.size,
                        ),
                    )
                }
            }
        }

        HealthCard(title = stringResource(R.string.health_duplicates)) {
            if (report.duplicateGroups.isEmpty()) {
                Text(stringResource(R.string.health_duplicates_none))
            } else {
                Text(
                    stringResource(
                        R.string.health_duplicates_count,
                        report.duplicateGroups.size,
                        report.duplicateExtraCount,
                    ),
                )
                report.duplicateGroups.take(MAX_LISTED).forEach { group ->
                    Text(
                        text = stringResource(
                            R.string.health_duplicate_line,
                            group.keep.title,
                            group.category.label,
                            group.songs.size,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (report.duplicateGroups.size > MAX_LISTED) {
                    Text(
                        stringResource(
                            R.string.health_and_more,
                            report.duplicateGroups.size - MAX_LISTED,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = stringResource(R.string.health_dup_use_review),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        DuplicateReviewSection(
            state = duplicateReview,
            message = duplicateMessage,
            playlistNames = playlistNames,
            onScan = onScanDuplicates,
            onCancelScan = onCancelDuplicateScan,
            onPreviewSong = onPreviewSong,
            onApplyMerge = onApplyDuplicateMerge,
        )

        HealthCard(title = stringResource(R.string.health_lyrics)) {
            Text(
                stringResource(
                    R.string.health_lyrics_coverage,
                    report.lyricsWithCount,
                    report.totalSongs,
                    report.lyricsCoveragePercent,
                ),
            )
            Text(
                stringResource(
                    R.string.health_lyrics_breakdown,
                    report.lyricsSyncedCount,
                    report.lyricsPlainOnlyCount,
                    report.lyricsCustomCount,
                    report.lyricsMissingCount,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (report.orphanLyricsCount > 0) {
                Text(
                    stringResource(
                        R.string.health_orphan_lyrics,
                        report.orphanLyricsCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = {
                    clipboardManager.setText(
                        AnnotatedString(
                            LibraryHealthAnalyzer.summary(report),
                        ),
                    )
                    copied = true
                },
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.health_copy_summary))
            }
            OutlinedButton(
                onClick = {
                    onRefreshMissing()
                    refresh++
                },
            ) {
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

    when (confirm) {
        HealthConfirm.MISSING -> ResponsiveAlertDialog(
            onDismissRequest = { confirm = null },
            title = {
                Text(stringResource(R.string.health_remove_missing_title))
            },
            text = {
                Text(
                    stringResource(
                        R.string.health_remove_missing_body,
                        report?.missingSongs?.size ?: 0,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirm = null
                        onCleanupBroken()
                    },
                ) {
                    Text(stringResource(R.string.health_remove))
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


/**
 * Duplicate review (v2.73): scan on demand, then one card per
 * group. Keep choice and merge options are per group, preview
 * plays a single copy (never a mixed-section queue), and the
 * delete button only opens that group's confirmation dialog —
 * the merge callback fires from the dialog's confirm alone.
 */
@Composable
private fun DuplicateReviewSection(
    state: DuplicateReviewState,
    message: String?,
    playlistNames: Map<Long, String>,
    onScan: () -> Unit,
    onCancelScan: () -> Unit,
    onPreviewSong: (Song) -> Unit,
    onApplyMerge: (DuplicateGroup, Long, DuplicateMergeOptions) -> Unit,
) {
    var keepByGroup by remember {
        mutableStateOf<Map<String, Long>>(emptyMap())
    }
    var optionsByGroup by remember {
        mutableStateOf<Map<String, DuplicateMergeOptions>>(emptyMap())
    }
    var confirmGroup by remember { mutableStateOf<DuplicateGroup?>(null) }

    HealthCard(title = stringResource(R.string.health_dup_title)) {
        Text(
            text = stringResource(R.string.health_dup_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (message != null) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        when (state) {
            DuplicateReviewState.Idle -> {
                Button(
                    onClick = onScan,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.health_dup_scan))
                }
            }
            is DuplicateReviewState.Scanning -> {
                Text(
                    stringResource(
                        R.string.health_dup_scanning,
                        state.done,
                        state.total,
                    ),
                )
                LinearProgressIndicator(
                    progress = {
                        if (state.total == 0) {
                            1f
                        } else {
                            state.done.toFloat() / state.total
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(
                    onClick = onCancelScan,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.health_dup_cancel_scan))
                }
            }
            is DuplicateReviewState.Ready -> {
                if (state.groups.isEmpty()) {
                    Text(
                        stringResource(
                            R.string.health_dup_none,
                            state.scannedSongs,
                        ),
                    )
                } else {
                    Text(
                        stringResource(
                            R.string.health_dup_found,
                            state.groups.size,
                            state.scannedSongs,
                        ),
                    )
                }
                state.groups.take(MAX_LISTED).forEach { group ->
                    val keepId = keepByGroup[group.id]
                        ?.takeIf { id -> group.songs.any { it.id == id } }
                        ?: group.suggestedKeep.id
                    val options = optionsByGroup[group.id]
                        ?: DuplicateMergeOptions()
                    DuplicateGroupCard(
                        group = group,
                        keepId = keepId,
                        options = options,
                        onKeepChange = { id ->
                            keepByGroup = keepByGroup + (group.id to id)
                        },
                        onOptionsChange = { updated ->
                            optionsByGroup =
                                optionsByGroup + (group.id to updated)
                        },
                        onPreviewSong = onPreviewSong,
                        onDeleteClick = { confirmGroup = group },
                    )
                }
                if (state.groups.size > MAX_LISTED) {
                    Text(
                        stringResource(
                            R.string.health_and_more,
                            state.groups.size - MAX_LISTED,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedButton(
                    onClick = onScan,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.health_dup_rescan))
                }
            }
        }
    }

    val group = confirmGroup
    if (group != null && state is DuplicateReviewState.Ready) {
        val keepId = keepByGroup[group.id]
            ?.takeIf { id -> group.songs.any { it.id == id } }
            ?: group.suggestedKeep.id
        val options = optionsByGroup[group.id] ?: DuplicateMergeOptions()
        // Plan preview only (confirmed = true builds the plan;
        // nothing runs until the dialog confirm below).
        val plan = DuplicateMergePlanner.plan(
            group = group,
            keepId = keepId,
            options = options,
            playlistIdsBySong = state.playlistIdsBySong,
            confirmed = true,
        )
        val keep = group.songs.firstOrNull { it.id == keepId }
        ResponsiveAlertDialog(
            onDismissRequest = { confirmGroup = null },
            title = {
                Text(stringResource(R.string.health_dup_confirm_title))
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (keep != null && plan != null) {
                        Text(
                            stringResource(
                                R.string.health_dup_confirm_body,
                                keep.title,
                                plan.deleteIds.size,
                                group.songs
                                    .filter { it.id in plan.deleteIds }
                                    .joinToString("\n") {
                                        "• ${it.title} " +
                                            "(${ContentCategory.fromName(it.category).label})"
                                    },
                            ),
                        )
                    }
                    val keepCandidate = group.candidates
                        .firstOrNull { it.song.id == keepId }
                    if (keepCandidate?.audioHash == null &&
                        group.candidates.any {
                            it.song.id != keepId && it.audioHash != null
                        }
                    ) {
                        Text(
                            text = stringResource(
                                R.string
                                    .health_dup_confirm_keep_missing,
                            ),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (group.confidence ==
                        DuplicateConfidence.PROBABLE
                    ) {
                        Text(
                            text = stringResource(
                                R.string.health_dup_confirm_probable,
                            ),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (group.crossCategory) {
                        Text(
                            text = stringResource(
                                R.string.health_dup_cross_warning,
                                group.categories.joinToString(", ") {
                                    it.label
                                },
                            ),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (plan != null && keep != null) {
                        if (plan.favouriteAfter && !keep.isFavourite) {
                            Text(
                                stringResource(
                                    R.string
                                        .health_dup_merge_summary_favourite,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        if (plan.playlistIdsToAdd.isNotEmpty()) {
                            Text(
                                stringResource(
                                    R.string
                                        .health_dup_merge_summary_playlists,
                                    plan.playlistIdsToAdd.joinToString(
                                        ", ",
                                    ) { id ->
                                        playlistNames[id] ?: "#$id"
                                    },
                                ),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        if (options.mergePlayCount &&
                            plan.playCountAfter != keep.playCount
                        ) {
                            Text(
                                stringResource(
                                    R.string
                                        .health_dup_merge_summary_playcount,
                                    plan.playCountAfter,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmGroup = null
                        if (plan != null) {
                            onApplyMerge(group, keepId, options)
                        }
                    },
                ) {
                    Text(
                        stringResource(R.string.health_delete_files),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmGroup = null }) {
                    Text(stringResource(R.string.library_cancel))
                }
            },
        )
    }
}

@Composable
private fun DuplicateGroupCard(
    group: DuplicateGroup,
    keepId: Long,
    options: DuplicateMergeOptions,
    onKeepChange: (Long) -> Unit,
    onOptionsChange: (DuplicateMergeOptions) -> Unit,
    onPreviewSong: (Song) -> Unit,
    onDeleteClick: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(
                    if (group.confidence ==
                        DuplicateConfidence.EXACT_HASH
                    ) {
                        R.string.health_dup_exact
                    } else {
                        R.string.health_dup_probable
                    },
                ),
                style = MaterialTheme.typography.titleSmall,
                color = if (group.confidence ==
                    DuplicateConfidence.EXACT_HASH
                ) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.error
                },
            )
            if (group.crossCategory) {
                Text(
                    text = stringResource(
                        R.string.health_dup_cross_warning,
                        group.categories.joinToString(", ") { it.label },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Text(
                text = stringResource(R.string.health_dup_keep),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            group.candidates.forEach { candidate ->
                val song = candidate.song
                Row(modifier = Modifier.fillMaxWidth()) {
                    RadioButton(
                        selected = song.id == keepId,
                        onClick = { onKeepChange(song.id) },
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = song.title,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = stringResource(
                                R.string.health_dup_song_meta,
                                ContentCategory.fromName(song.category).label,
                                formatDuration(song.durationSec),
                                song.playCount,
                            ) + (song.qualityLabel
                                ?.let { " · $it" } ?: ""),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme
                                .colorScheme.onSurfaceVariant,
                        )
                        if (song.isFavourite) {
                            Text(
                                text = stringResource(
                                    R.string.health_dup_favourite,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Text(
                            text = candidate.audioHash?.let { hash ->
                                stringResource(
                                    R.string.health_dup_hash,
                                    hash.take(12),
                                )
                            } ?: stringResource(
                                R.string.health_dup_no_hash,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme
                                .colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { onPreviewSong(song) }) {
                        Text(stringResource(R.string.health_dup_preview))
                    }
                }
            }
            MergeOptionRow(
                label = stringResource(
                    R.string.health_dup_merge_favourite,
                ),
                checked = options.mergeFavourite,
                onCheckedChange = {
                    onOptionsChange(options.copy(mergeFavourite = it))
                },
            )
            MergeOptionRow(
                label = stringResource(
                    R.string.health_dup_merge_playlists,
                ),
                checked = options.mergePlaylists,
                onCheckedChange = {
                    onOptionsChange(options.copy(mergePlaylists = it))
                },
            )
            MergeOptionRow(
                label = stringResource(
                    R.string.health_dup_merge_playcount,
                ),
                checked = options.mergePlayCount,
                onCheckedChange = {
                    onOptionsChange(options.copy(mergePlayCount = it))
                },
            )
            OutlinedButton(
                onClick = onDeleteClick,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    stringResource(
                        R.string.health_dup_delete_button,
                        group.songs.size - 1,
                    ),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun MergeOptionRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}

@Composable
private fun HealthCard(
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
