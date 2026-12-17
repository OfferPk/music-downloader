package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.offerpk.musicdownloader.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.offerpk.musicdownloader.data.LrcParser
import com.offerpk.musicdownloader.data.LyricsOffset
import com.offerpk.musicdownloader.data.LyricsRepository
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.TrackLyrics
import kotlinx.coroutines.launch

/**
 * Synced/plain lyrics sheet. Cached in Room, so after one fetch it
 * works 100% offline. Tap a synced line to seek there.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricsSheet(
    song: Song,
    positionMs: Long,
    repository: LyricsRepository,
    onSeek: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var lyrics by remember(song.id) { mutableStateOf<TrackLyrics?>(null) }
    var loading by remember(song.id) { mutableStateOf(true) }
    var fontSize by remember { mutableStateOf(16) }
    var showPaste by remember { mutableStateOf(false) }
    var pasteText by remember { mutableStateOf("") }

    LaunchedEffect(song.id) {
        lyrics = repository.cached(song.id)
        if (lyrics == null) lyrics = repository.fetchAndCache(song)
        loading = false
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.lyrics_title), style = MaterialTheme.typography.titleLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(stringResource(R.string.lyrics_size_small) to 14, stringResource(R.string.lyrics_size_medium) to 16, stringResource(R.string.lyrics_size_large) to 20)
                    .forEach { (label, size) ->
                        FilterChip(
                            selected = fontSize == size,
                            onClick = { fontSize = size },
                            label = { Text(label) },
                        )
                    }
                TextButton(onClick = {
                    loading = true
                    scope.launch {
                        lyrics = repository.fetchAndCache(song)
                        loading = false
                    }
                }) { Text(stringResource(R.string.lyrics_refresh)) }
                TextButton(onClick = {
                    pasteText = lyrics?.plainLyrics ?: lyrics?.syncedLrc ?: ""
                    showPaste = true
                }) { Text(stringResource(R.string.lyrics_paste_edit)) }
            }

            if (lyrics?.isCustom == true) {
                Text(
                    stringResource(R.string.lyrics_custom_saved),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            val current = lyrics
            when {
                loading -> Text(stringResource(R.string.lyrics_looking))
                current?.syncedLrc != null -> {
                    val lines = remember(current.syncedLrc) {
                        LrcParser.parse(current.syncedLrc)
                    }
                    val offsetMs = current.offsetMs
                    val active = LrcParser.activeIndex(
                        lines,
                        LyricsOffset.effectivePosition(positionMs, offsetMs),
                    )
                    val listState = rememberLazyListState()
                    LaunchedEffect(active) {
                        if (active >= 0) {
                            listState.animateScrollToItem(maxOf(0, active - 2))
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            stringResource(
                                R.string.lyrics_timing,
                                formatOffset(offsetMs),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                        TextButton(onClick = {
                            val updated = current.copy(
                                offsetMs = LyricsOffset.adjust(offsetMs, 1),
                            )
                            lyrics = updated
                            scope.launch { repository.save(updated) }
                        }) { Text(stringResource(R.string.lyrics_timing_earlier)) }
                        TextButton(onClick = {
                            val updated = current.copy(
                                offsetMs = LyricsOffset.adjust(offsetMs, -1),
                            )
                            lyrics = updated
                            scope.launch { repository.save(updated) }
                        }) { Text(stringResource(R.string.lyrics_timing_later)) }
                        if (offsetMs != 0L) {
                            TextButton(onClick = {
                                val updated = current.copy(offsetMs = 0L)
                                lyrics = updated
                                scope.launch { repository.save(updated) }
                            }) {
                                Text(stringResource(R.string.lyrics_timing_reset))
                            }
                        }
                    }
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                    ) {
                        itemsIndexed(lines) { index, line ->
                            val lineLabel = stringResource(
                                R.string.lyrics_line_seek, line.text,
                            )
                            Text(
                                text = line.text.ifBlank { "♪" },
                                fontSize = fontSize.sp,
                                fontWeight = if (index == active) {
                                    FontWeight.Bold
                                } else {
                                    FontWeight.Normal
                                },
                                color = if (index == active) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable {
                                        onSeek(
                                            LyricsOffset.seekTarget(
                                                line.timeMs, offsetMs,
                                            ),
                                        )
                                    }
                                    .semantics {
                                        contentDescription = lineLabel
                                    }
                                    .padding(vertical = 6.dp),
                            )
                        }
                    }
                }
                current?.plainLyrics != null -> {
                    Text(
                        text = current.plainLyrics,
                        fontSize = fontSize.sp,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState()),
                    )
                }
                else -> Text(stringResource(R.string.lyrics_none))
            }
        }
    }

    if (showPaste) {
        AlertDialog(
            onDismissRequest = { showPaste = false },
            title = { Text(stringResource(R.string.lyrics_paste_title)) },
            text = {
                OutlinedTextField(
                    value = pasteText,
                    onValueChange = { pasteText = it },
                    minLines = 6,
                    maxLines = 12,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    // Blank paste must not wipe lyrics already saved.
                    if (pasteText.isNotBlank()) {
                        val isSynced = pasteText.contains(
                            Regex("""\[\d+:\d{2}"""),
                        )
                        scope.launch {
                            val saved = TrackLyrics(
                                songId = song.id,
                                syncedLrc = if (isSynced) pasteText else null,
                                plainLyrics = if (isSynced) null else pasteText,
                                // User's own words: Refresh and backup
                                // import must never replace them.
                                isCustom = true,
                                offsetMs = lyrics?.offsetMs ?: 0L,
                            )
                            repository.save(saved)
                            lyrics = saved
                        }
                    }
                    showPaste = false
                }) { Text(stringResource(R.string.lyrics_save)) }
            },
            dismissButton = {
                TextButton(onClick = { showPaste = false }) { Text(stringResource(R.string.library_cancel)) }
            },
        )
    }
}

/** Signed seconds label for a timing offset, e.g. "+1.5s" / "-0.5s". */
private fun formatOffset(offsetMs: Long): String {
    val sign = if (offsetMs < 0) "-" else "+"
    val absMs = kotlin.math.abs(offsetMs)
    return "$sign${absMs / 1000}.${(absMs % 1000) / 100}s"
}
