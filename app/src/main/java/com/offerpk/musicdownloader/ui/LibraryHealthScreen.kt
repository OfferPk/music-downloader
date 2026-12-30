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
import androidx.compose.ui.semantics.contentDescription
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
import com.offerpk.musicdownloader.data.OrphanFile
import com.offerpk.musicdownloader.data.RelinkMatch
import com.offerpk.musicdownloader.data.RelinkReason
import com.offerpk.musicdownloader.download.PublicRename
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.TrashPolicy
import java.io.File
import com.offerpk.musicdownloader.data.TrackLyrics
import com.offerpk.musicdownloader.download.MovedCopy
import com.offerpk.musicdownloader.download.MovedCopyLocation
import com.offerpk.musicdownloader.download.MovedDuplicates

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
    movedState: MovedDuplicatesState,
    movedMessage: String?,
    onScanMoved: () -> Unit,
    onDeleteMoved: (Set<String>) -> Unit,
    trashedSongs: List<Song> = emptyList(),
    onRestoreTrashed: (Song) -> Unit = {},
    onDeleteTrashedPermanently: (List<Song>) -> Unit = {},
    relinkState: RelinkState = RelinkState.Idle,
    relinkMessage: String? = null,
    onScanRelink: () -> Unit = {},
    onApplyRelink: (Set<Long>) -> Unit = {},
    onImportOrphans: (Set<String>) -> Unit = {},
    renameState: PublicRenameState = PublicRenameState.Idle,
    renameMessage: String? = null,
    onScanRename: () -> Unit = {},
    onApplyRename: (Set<Long>) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val clipboardManager = LocalClipboardManager.current
    var refresh by rememberSaveable { mutableStateOf(0) }
    var copied by rememberSaveable { mutableStateOf(false) }
    var lyrics by remember { mutableStateOf<List<TrackLyrics>?>(null) }
    var confirm by remember { mutableStateOf<HealthConfirm?>(null) }
    // Trash (v3.09) confirmation state: permanent deletion only
    // ever happens from these explicit dialogs, with the exact
    // song/list shown. Expired songs are labelled, never
    // auto-deleted.
    var trashToDelete by remember { mutableStateOf<Song?>(null) }
    var confirmEmptyTrash by remember { mutableStateOf(false) }
    var confirmDeleteExpired by remember { mutableStateOf(false) }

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
                        stringResource(cat.labelRes),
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
                            stringResource(group.category.labelRes),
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

        RelinkSection(
            state = relinkState,
            message = relinkMessage,
            onScan = onScanRelink,
            onApplyRelink = onApplyRelink,
            onImportOrphans = onImportOrphans,
        )

        PublicRenameSection(
            state = renameState,
            message = renameMessage,
            onScan = onScanRename,
            onApplyRename = onApplyRename,
        )

        DuplicateReviewSection(
            state = duplicateReview,
            message = duplicateMessage,
            playlistNames = playlistNames,
            onScan = onScanDuplicates,
            onCancelScan = onCancelDuplicateScan,
            onPreviewSong = onPreviewSong,
            onApplyMerge = onApplyDuplicateMerge,
        )

        MovedDuplicatesSection(
            state = movedState,
            message = movedMessage,
            onScan = onScanMoved,
            onDelete = onDeleteMoved,
        )

        HealthCard(title = stringResource(R.string.trash_title)) {
            Text(
                stringResource(R.string.trash_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (trashedSongs.isEmpty()) {
                Text(stringResource(R.string.trash_empty))
            } else {
                val now = System.currentTimeMillis()
                val expired = TrashPolicy.expired(trashedSongs, now)
                Text(
                    stringResource(
                        R.string.trash_count,
                        trashedSongs.size,
                        formatFileSize(
                            TrashPolicy.uniqueSizeBytes(
                                trashedSongs.map { it.filePath },
                            ) { path ->
                                File(path).let { f ->
                                    if (f.isFile) f.length() else 0L
                                }
                            },
                        ),
                    ),
                )
                if (expired.isNotEmpty()) {
                    Text(
                        stringResource(
                            R.string.trash_expired_count,
                            expired.size,
                        ),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                trashedSongs.take(MAX_LISTED).forEach { song ->
                    val trashedAt = song.trashedAt ?: now
                    val daysLeft = TrashPolicy.daysLeft(trashedAt, now)
                    Column(
                        verticalArrangement =
                            Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "• ${song.title}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            text = if (daysLeft > 0) {
                                stringResource(
                                    R.string.trash_days_left,
                                    daysLeft,
                                    formatFileSize(
                                        File(song.filePath).let { f ->
                                            if (f.isFile) {
                                                f.length()
                                            } else {
                                                0L
                                            }
                                        },
                                    ),
                                )
                            } else {
                                stringResource(
                                    R.string.trash_expired_line,
                                )
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                        Row(
                            horizontalArrangement =
                                Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = { onRestoreTrashed(song) },
                            ) {
                                Text(
                                    stringResource(
                                        R.string.trash_restore,
                                    ),
                                )
                            }
                            OutlinedButton(
                                onClick = { trashToDelete = song },
                            ) {
                                Text(
                                    stringResource(
                                        R.string.trash_delete_permanent,
                                    ),
                                )
                            }
                        }
                    }
                }
                if (trashedSongs.size > MAX_LISTED) {
                    Text(
                        stringResource(
                            R.string.health_and_more,
                            trashedSongs.size - MAX_LISTED,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
                if (expired.isNotEmpty()) {
                    OutlinedButton(
                        onClick = { confirmDeleteExpired = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            stringResource(
                                R.string.trash_delete_expired,
                                expired.size,
                            ),
                        )
                    }
                }
                OutlinedButton(
                    onClick = { confirmEmptyTrash = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.trash_empty_button))
                }
            }
        }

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

    trashToDelete?.let { song ->
        ResponsiveAlertDialog(
            onDismissRequest = { trashToDelete = null },
            title = {
                Text(stringResource(R.string.trash_delete_title))
            },
            text = {
                Text(
                    stringResource(
                        R.string.trash_delete_body,
                        song.title,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        trashToDelete = null
                        onDeleteTrashedPermanently(listOf(song))
                    },
                ) {
                    Text(
                        stringResource(R.string.trash_delete_confirm),
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { trashToDelete = null }) {
                    Text(stringResource(R.string.library_cancel))
                }
            },
        )
    }

    if (confirmDeleteExpired) {
        val expired = TrashPolicy.expired(
            trashedSongs, System.currentTimeMillis(),
        )
        ResponsiveAlertDialog(
            onDismissRequest = { confirmDeleteExpired = false },
            title = {
                Text(stringResource(R.string.trash_delete_title))
            },
            text = {
                Text(
                    stringResource(
                        R.string.trash_delete_expired_body,
                        expired.size,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDeleteExpired = false
                        onDeleteTrashedPermanently(expired)
                    },
                ) {
                    Text(
                        stringResource(R.string.trash_delete_confirm),
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmDeleteExpired = false },
                ) {
                    Text(stringResource(R.string.library_cancel))
                }
            },
        )
    }

    if (confirmEmptyTrash) {
        ResponsiveAlertDialog(
            onDismissRequest = { confirmEmptyTrash = false },
            title = {
                Text(stringResource(R.string.trash_empty_title))
            },
            text = {
                Text(
                    stringResource(
                        R.string.trash_empty_body,
                        trashedSongs.size,
                        formatFileSize(
                            TrashPolicy.uniqueSizeBytes(
                                trashedSongs.map { it.filePath },
                            ) { path ->
                                File(path).let { f ->
                                    if (f.isFile) f.length() else 0L
                                }
                            },
                        ),
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmEmptyTrash = false
                        onDeleteTrashedPermanently(trashedSongs)
                    },
                ) {
                    Text(
                        stringResource(R.string.trash_empty_confirm),
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmEmptyTrash = false }) {
                    Text(stringResource(R.string.library_cancel))
                }
            },
        )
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
    val categoryLabels = ContentCategory.entries.associateWith {
        stringResource(it.labelRes)
    }
    // Unknown section named unknown (v4.42), never Songs.
    val unknownCategoryLabel = stringResource(
        R.string.song_info_category_unknown,
    )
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
                                            "(${ContentCategory.parseStrict(it.category)?.let { cat -> categoryLabels.getValue(cat) } ?: unknownCategoryLabel})"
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
                                // Unknown copy named as
                                // unknown (v4.51 Core 8),
                                // never as Songs.
                                (group.categories.map {
                                    categoryLabels.getValue(it)
                                } + if (group.hasUnknownCategory) {
                                    listOf(
                                        stringResource(
                                            R.string
                                                .song_info_category_unknown,
                                        ),
                                    )
                                } else {
                                    emptyList()
                                }).joinToString(", "),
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
    val categoryLabels = ContentCategory.entries.associateWith {
        stringResource(it.labelRes)
    }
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
                        (group.categories.map {
                                    categoryLabels.getValue(it)
                                } + if (group.hasUnknownCategory) {
                                    listOf(
                                        stringResource(
                                            R.string
                                                .song_info_category_unknown,
                                        ),
                                    )
                                } else {
                                    emptyList()
                                }).joinToString(", "),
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
                        modifier = Modifier.semantics {
                            contentDescription = song.title
                        },
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = song.title,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = stringResource(
                                R.string.health_dup_song_meta,
                                stringResource(
                                    ContentCategory
                                        .labelResOrUnknown(
                                            song.category,
                                        ),
                                ),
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
        Checkbox(
            checked = checked, onCheckedChange = onCheckedChange,
            modifier = Modifier.semantics {
                contentDescription = label
            },
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}


/**
 * MovedDuplicates review (v3.04): wrong-section copies that
 * were moved aside instead of deleted are listed with size
 * and place. Nothing is ticked by default, unticked copies
 * stay, a copy the library points at cannot be ticked, and
 * the delete button only opens the confirmation dialog —
 * deletion fires from that dialog's confirm alone.
 */
@Composable
private fun MovedDuplicatesSection(
    state: MovedDuplicatesState,
    message: String?,
    onScan: () -> Unit,
    onDelete: (Set<String>) -> Unit,
) {
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var confirmDelete by remember { mutableStateOf(false) }
    val copies = (state as? MovedDuplicatesState.Ready)
        ?.copies.orEmpty()
    // Drop ticks for copies a fresh scan no longer shows.
    LaunchedEffect(copies.map { it.id }) {
        selected = selected.intersect(copies.map { it.id }.toSet())
    }
    val selectedCopies = copies.filter { it.id in selected }

    HealthCard(title = stringResource(R.string.health_moved_title)) {
        Text(
            text = stringResource(R.string.health_moved_note),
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
            MovedDuplicatesState.Idle -> {
                Button(
                    onClick = onScan,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.health_moved_scan))
                }
            }
            MovedDuplicatesState.Scanning -> {
                Text(stringResource(R.string.health_moved_scanning))
            }
            is MovedDuplicatesState.Ready -> {
                if (state.copies.isEmpty()) {
                    Text(stringResource(R.string.health_moved_none))
                } else {
                    Text(
                        stringResource(
                            R.string.health_moved_found,
                            state.copies.size,
                            formatFileSize(
                                MovedDuplicates.totalBytes(state.copies),
                            ),
                        ),
                    )
                    Row(
                        horizontalArrangement =
                            Arrangement.spacedBy(12.dp),
                    ) {
                        TextButton(
                            onClick = {
                                selected = state.copies
                                    .filter { it.deletable }
                                    .map { it.id }.toSet()
                            },
                        ) {
                            Text(stringResource(R.string.select_all))
                        }
                        TextButton(
                            onClick = { selected = emptySet() },
                        ) {
                            Text(
                                stringResource(
                                    R.string
                                        .storage_analyzer_clear_selection,
                                ),
                            )
                        }
                    }
                    state.copies.take(MAX_LISTED).forEach { copy ->
                        MovedCopyRow(
                            copy = copy,
                            checked = copy.id in selected,
                            onCheckedChange = { ticked ->
                                selected = if (ticked) {
                                    selected + copy.id
                                } else {
                                    selected - copy.id
                                }
                            },
                        )
                    }
                    if (state.copies.size > MAX_LISTED) {
                        Text(
                            stringResource(
                                R.string.health_and_more,
                                state.copies.size - MAX_LISTED,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme
                                .colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = stringResource(
                                R.string.health_moved_more_note,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme
                                .colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(
                        onClick = { confirmDelete = true },
                        enabled = selectedCopies.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            stringResource(
                                R.string.health_moved_delete_button,
                                selectedCopies.size,
                            ),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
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

    if (confirmDelete && selectedCopies.isNotEmpty()) {
        ResponsiveAlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = {
                Text(
                    stringResource(R.string.health_moved_confirm_title),
                )
            },
            text = {
                Text(
                    stringResource(
                        R.string.health_moved_confirm_body,
                        selectedCopies.size,
                        formatFileSize(
                            MovedDuplicates.totalBytes(selectedCopies),
                        ),
                        selectedCopies.take(MAX_LISTED)
                            .joinToString("\n") {
                                "• ${it.displayName}"
                            },
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        val ids = selected
                        selected = emptySet()
                        onDelete(ids)
                    },
                ) {
                    Text(
                        stringResource(R.string.health_delete_files),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text(stringResource(R.string.library_cancel))
                }
            },
        )
    }
}

@Composable
private fun MovedCopyRow(
    copy: MovedCopy,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Checkbox(
            checked = checked && copy.deletable,
            onCheckedChange = onCheckedChange,
            enabled = copy.deletable,
            modifier = Modifier.semantics {
                contentDescription = copy.displayName
            },
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = copy.displayName,
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = stringResource(
                    R.string.health_moved_meta,
                    stringResource(
                        when (copy.location) {
                            MovedCopyLocation.PRIVATE_MUSIC ->
                                R.string.health_moved_loc_private_music
                            MovedCopyLocation.PRIVATE_VIDEO ->
                                R.string.health_moved_loc_private_video
                            MovedCopyLocation.PUBLIC_MUSIC ->
                                R.string.health_moved_loc_public_music
                            MovedCopyLocation.PUBLIC_VIDEO ->
                                R.string.health_moved_loc_public_video
                        },
                    ),
                    formatFileSize(copy.sizeBytes),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (copy.inLibrary) {
                Text(
                    text = stringResource(
                        R.string.health_moved_in_library,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

/**
 * Relink missing songs / orphan files (v3.10). Scanning only
 * reads the app's own folders. A proposed pair is applied
 * only after the confirmation dialog, and applying changes
 * only the stored path — the file is never moved or deleted
 * and the row keeps its favourite, playlists and bookmarks.
 * Orphan files with no library row are listed too; only
 * section-folder orphans can be ticked for import, so a new
 * song's section is its folder's, never a guess.
 */
@Composable
private fun RelinkSection(
    state: RelinkState,
    message: String?,
    onScan: () -> Unit,
    onApplyRelink: (Set<Long>) -> Unit,
    onImportOrphans: (Set<String>) -> Unit,
) {
    val categoryLabels = ContentCategory.entries.associateWith {
        stringResource(it.labelRes)
    }
    val plan = (state as? RelinkState.Ready)?.plan
    var selectedMatches by remember {
        mutableStateOf<Set<Long>>(emptySet())
    }
    var selectedOrphans by remember {
        mutableStateOf<Set<String>>(emptySet())
    }
    var confirmRelink by remember { mutableStateOf(false) }
    var confirmImport by remember { mutableStateOf(false) }
    // A fresh plan starts with every proposed pair ticked
    // (each pair is exact-id or unique-title) and no orphan
    // ticked: importing a new song is always an explicit tick.
    LaunchedEffect(plan?.matches?.map { it.song.id }) {
        selectedMatches = plan?.matches
            ?.map { it.song.id }?.toSet() ?: emptySet()
    }
    LaunchedEffect(plan?.importableOrphans?.map { it.path }) {
        selectedOrphans = selectedOrphans.intersect(
            plan?.importableOrphans?.map { it.path }?.toSet()
                ?: emptySet(),
        )
    }
    val chosenMatches = plan?.matches
        ?.filter { it.song.id in selectedMatches }.orEmpty()
    val chosenOrphans = plan?.importableOrphans
        ?.filter { it.path in selectedOrphans }.orEmpty()
    val importablePaths = plan?.importableOrphans
        ?.map { it.path }?.toSet() ?: emptySet()

    HealthCard(title = stringResource(R.string.health_relink_title)) {
        Text(
            text = stringResource(R.string.health_relink_note),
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
            RelinkState.Idle -> {
                Button(
                    onClick = onScan,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.health_relink_scan))
                }
            }
            RelinkState.Scanning -> {
                Text(stringResource(R.string.health_relink_scanning))
            }
            is RelinkState.Ready -> {
                val ready = state.plan
                Text(
                    stringResource(
                        R.string.health_relink_found,
                        ready.matches.size,
                        ready.unmatchedMissing.size,
                        ready.unmatchedOrphans.size,
                    ),
                )
                if (ready.matches.isEmpty() &&
                    ready.unmatchedOrphans.isEmpty()
                ) {
                    Text(stringResource(R.string.health_relink_none))
                }
                ready.matches.take(MAX_LISTED).forEach { match ->
                    RelinkMatchRow(
                        match = match,
                        checked = match.song.id in selectedMatches,
                        onCheckedChange = { ticked ->
                            selectedMatches = if (ticked) {
                                selectedMatches + match.song.id
                            } else {
                                selectedMatches - match.song.id
                            }
                        },
                    )
                }
                if (ready.matches.size > MAX_LISTED) {
                    Text(
                        stringResource(
                            R.string.health_and_more,
                            ready.matches.size - MAX_LISTED,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme
                            .colorScheme.onSurfaceVariant,
                    )
                }
                if (ready.matches.isNotEmpty()) {
                    Button(
                        onClick = { confirmRelink = true },
                        enabled = chosenMatches.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            stringResource(
                                R.string.health_relink_button,
                                chosenMatches.size,
                            ),
                        )
                    }
                }
                if (ready.unmatchedOrphans.isNotEmpty()) {
                    Text(
                        text = stringResource(
                            R.string.health_relink_orphans,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    ready.unmatchedOrphans
                        .take(MAX_LISTED)
                        .forEach { orphan ->
                            OrphanRow(
                                orphan = orphan,
                                importable =
                                    orphan.path in importablePaths,
                                checked =
                                    orphan.path in selectedOrphans,
                                onCheckedChange = { ticked ->
                                    selectedOrphans = if (ticked) {
                                        selectedOrphans + orphan.path
                                    } else {
                                        selectedOrphans - orphan.path
                                    }
                                },
                            )
                        }
                    if (ready.unmatchedOrphans.size > MAX_LISTED) {
                        Text(
                            stringResource(
                                R.string.health_and_more,
                                ready.unmatchedOrphans.size -
                                    MAX_LISTED,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme
                                .colorScheme.onSurfaceVariant,
                        )
                    }
                    if (ready.importableOrphans.isNotEmpty()) {
                        OutlinedButton(
                            onClick = { confirmImport = true },
                            enabled = chosenOrphans.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                stringResource(
                                    R.string
                                        .health_relink_import_button,
                                    chosenOrphans.size,
                                ),
                            )
                        }
                    }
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

    if (confirmRelink && chosenMatches.isNotEmpty()) {
        ResponsiveAlertDialog(
            onDismissRequest = { confirmRelink = false },
            title = {
                Text(
                    stringResource(
                        R.string.health_relink_confirm_title,
                    ),
                )
            },
            text = {
                Text(
                    stringResource(
                        R.string.health_relink_confirm_body,
                        chosenMatches.size,
                        chosenMatches.take(MAX_LISTED)
                            .joinToString("\n") {
                                "• ${it.song.title}"
                            },
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRelink = false
                        onApplyRelink(selectedMatches)
                    },
                ) {
                    Text(
                        stringResource(
                            R.string.health_relink_confirm_action,
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmRelink = false },
                ) {
                    Text(stringResource(R.string.library_cancel))
                }
            },
        )
    }

    if (confirmImport && chosenOrphans.isNotEmpty()) {
        ResponsiveAlertDialog(
            onDismissRequest = { confirmImport = false },
            title = {
                Text(
                    stringResource(
                        R.string.health_relink_import_title,
                    ),
                )
            },
            text = {
                Text(
                    stringResource(
                        R.string.health_relink_import_body,
                        chosenOrphans.size,
                        chosenOrphans.take(MAX_LISTED)
                            .joinToString("\n") { orphan ->
                                "• ${orphan.displayName} " +
                                    "(${orphan.folderCategory?.let { categoryLabels.getValue(it) }})"
                            },
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmImport = false
                        val paths = selectedOrphans
                        selectedOrphans = emptySet()
                        onImportOrphans(paths)
                    },
                ) {
                    Text(
                        stringResource(
                            R.string.health_relink_import_action,
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmImport = false },
                ) {
                    Text(stringResource(R.string.library_cancel))
                }
            },
        )
    }
}

@Composable
private fun RelinkMatchRow(
    match: RelinkMatch,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Checkbox(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.semantics {
                contentDescription = match.song.title
            },
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = match.song.title,
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = stringResource(
                    R.string.health_relink_match_meta,
                    stringResource(
                        ContentCategory.labelResOrUnknown(
                            match.song.category,
                        ),
                    ),
                    match.orphan.displayName,
                    formatFileSize(match.orphan.sizeBytes),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(
                    when (match.reason) {
                        RelinkReason.EXACT_ID ->
                            R.string.health_relink_exact
                        RelinkReason.UNIQUE_TITLE ->
                            R.string.health_relink_title_match
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun OrphanRow(
    orphan: OrphanFile,
    importable: Boolean,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(modifier = Modifier.fillMaxWidth()) {
        if (importable) {
            Checkbox(
                checked = checked,
                onCheckedChange = onCheckedChange,
                modifier = Modifier.semantics {
                    contentDescription = orphan.displayName
                },
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = orphan.displayName,
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = stringResource(
                    R.string.health_relink_orphan_meta,
                    orphan.folderCategory?.let {
                        stringResource(it.labelRes)
                    } ?: stringResource(
                            R.string.health_relink_orphan_root,
                        ),
                    formatFileSize(orphan.sizeBytes),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!importable) {
                Text(
                    text = stringResource(
                        if (orphan.folderCategory == null) {
                            R.string.health_relink_orphan_root_note
                        } else {
                            R.string.health_relink_orphan_spare_note
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme
                        .colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Public title rename (v3.11): public files still named by
 * bare id, renamed in place to "<Title> [<id>]" only after
 * the confirmation dialog. The plan never includes a
 * hand-renamed, private or wrong-section file.
 */
@Composable
private fun PublicRenameSection(
    state: PublicRenameState,
    message: String?,
    onScan: () -> Unit,
    onApplyRename: (Set<Long>) -> Unit,
) {
    val renames = (state as? PublicRenameState.Ready)
        ?.renames.orEmpty()
    var selected by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var confirmRename by remember { mutableStateOf(false) }
    LaunchedEffect(renames.map { it.song.id }) {
        selected = renames.map { it.song.id }.toSet()
    }
    val chosen = renames.filter { it.song.id in selected }

    HealthCard(title = stringResource(R.string.health_rename_title)) {
        Text(
            text = stringResource(R.string.health_rename_note),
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
            PublicRenameState.Idle -> {
                Button(
                    onClick = onScan,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.health_rename_scan))
                }
            }
            PublicRenameState.Scanning -> {
                Text(stringResource(R.string.health_rename_scanning))
            }
            is PublicRenameState.Ready -> {
                if (state.renames.isEmpty()) {
                    Text(stringResource(R.string.health_rename_none))
                } else {
                    Text(
                        stringResource(
                            R.string.health_rename_found,
                            state.renames.size,
                        ),
                    )
                    state.renames.take(MAX_LISTED).forEach { rename ->
                        Row(modifier = Modifier.fillMaxWidth()) {
                            Checkbox(
                                checked = rename.song.id in selected,
                                modifier = Modifier.semantics {
                                    contentDescription =
                                        rename.desiredName
                                },
                                onCheckedChange = { ticked ->
                                    selected = if (ticked) {
                                        selected + rename.song.id
                                    } else {
                                        selected - rename.song.id
                                    }
                                },
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = rename.desiredName,
                                    style = MaterialTheme
                                        .typography.bodySmall,
                                )
                                Text(
                                    text = stringResource(
                                        R.string
                                            .health_rename_from,
                                        rename.currentName,
                                        stringResource(
                                            ContentCategory
                                                .labelResOrUnknown(
                                                    rename.song
                                                        .category,
                                                ),
                                        ),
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
                    if (state.renames.size > MAX_LISTED) {
                        Text(
                            stringResource(
                                R.string.health_and_more,
                                state.renames.size - MAX_LISTED,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme
                                .colorScheme.onSurfaceVariant,
                        )
                    }
                    Button(
                        onClick = { confirmRename = true },
                        enabled = chosen.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            stringResource(
                                R.string.health_rename_button,
                                chosen.size,
                            ),
                        )
                    }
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

    if (confirmRename && chosen.isNotEmpty()) {
        ResponsiveAlertDialog(
            onDismissRequest = { confirmRename = false },
            title = {
                Text(
                    stringResource(
                        R.string.health_rename_confirm_title,
                    ),
                )
            },
            text = {
                Text(
                    stringResource(
                        R.string.health_rename_confirm_body,
                        chosen.size,
                        chosen.take(MAX_LISTED)
                            .joinToString("\n") {
                                "• ${it.desiredName}"
                            },
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRename = false
                        onApplyRename(selected)
                    },
                ) {
                    Text(
                        stringResource(
                            R.string.health_rename_confirm_action,
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmRename = false },
                ) {
                    Text(stringResource(R.string.library_cancel))
                }
            },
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
