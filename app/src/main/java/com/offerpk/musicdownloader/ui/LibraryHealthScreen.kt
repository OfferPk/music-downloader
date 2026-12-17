package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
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
import com.offerpk.musicdownloader.data.LibraryHealthAnalyzer
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.TrackLyrics

private const val MAX_LISTED = 20

private enum class HealthConfirm { MISSING, DUPLICATES }

/**
 * Library health (v2.50): missing audio files, duplicate titles,
 * per-category counts and lyrics coverage in one place.
 *
 * Safety: this screen only reports until the user confirms an
 * action in a dialog that says exactly what will happen.
 * - Missing entries: row-only removal through the existing
 *   cleanup, which re-checks each file and never deletes audio.
 * - Duplicate extra copies: the one action that deletes audio,
 *   and only the extra copies named by the report (one copy of
 *   every title is always kept), after an explicit confirmation
 *   that says the files will be permanently deleted.
 */
@Composable
fun LibraryHealthScreen(
    songs: List<Song>,
    missingFileSongIds: Set<Long>,
    loadLyrics: suspend () -> List<TrackLyrics>,
    onRefreshMissing: () -> Unit,
    onCleanupBroken: () -> Unit,
    onRemoveDuplicateExtras: (List<Song>) -> Unit,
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
                OutlinedButton(
                    onClick = { confirm = HealthConfirm.DUPLICATES },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        stringResource(
                            R.string.health_remove_extras,
                            report.duplicateExtraCount,
                        ),
                    )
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
        HealthConfirm.MISSING -> AlertDialog(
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
        HealthConfirm.DUPLICATES -> AlertDialog(
            onDismissRequest = { confirm = null },
            title = {
                Text(stringResource(R.string.health_remove_extras_title))
            },
            text = {
                Text(
                    stringResource(
                        R.string.health_remove_extras_body,
                        report?.duplicateExtraCount ?: 0,
                        report?.duplicateGroups?.size ?: 0,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val extras = report?.duplicateGroups
                            ?.flatMap { it.extras }
                            .orEmpty()
                        confirm = null
                        if (extras.isNotEmpty()) {
                            onRemoveDuplicateExtras(extras)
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
                TextButton(onClick = { confirm = null }) {
                    Text(stringResource(R.string.library_cancel))
                }
            },
        )
        null -> Unit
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
