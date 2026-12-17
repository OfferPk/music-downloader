package com.offerpk.musicdownloader.ui

import android.os.SystemClock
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
import androidx.compose.runtime.mutableLongStateOf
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
import com.offerpk.musicdownloader.data.LyricsDisplay
import com.offerpk.musicdownloader.data.LyricsDisplayPolicy
import com.offerpk.musicdownloader.data.LyricsOffset
import com.offerpk.musicdownloader.data.LyricsRepository
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.TrackLyrics
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Synced/plain lyrics sheet. Cached in Room, so after one fetch it
 * works 100% offline. Tap a synced line to seek there; in tap-to-sync
 * mode, tap the line being sung now to save this song's timing
 * profile. A song without its own profile follows the all-songs
 * default offset. Unsynced lyrics fall back to plain text with no
 * timing controls (see [LyricsDisplayPolicy]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricsSheet(
    song: Song,
    positionMs: Long,
    repository: LyricsRepository,
    settings: SettingsStore,
    isPlaying: Boolean = false,
    playbackSpeed: Float = 1f,
    onSeek: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var lyrics by remember(song.id) { mutableStateOf<TrackLyrics?>(null) }
    var loading by remember(song.id) { mutableStateOf(true) }
    var fontSize by remember { mutableStateOf(16) }
    var showPaste by remember { mutableStateOf(false) }
    var pasteText by remember { mutableStateOf("") }
    var globalOffsetMs by remember(song.id) {
        mutableLongStateOf(settings.lyricsGlobalOffsetMs)
    }
    var syncMode by remember(song.id) { mutableStateOf(false) }
    var syncSavedOffsetMs by remember(song.id) {
        mutableStateOf<Long?>(null)
    }

    // The player reports position twice a second; between reports the
    // highlight is projected at the current speed so a speed change
    // never makes the active line lag or jump. The offset itself is
    // media-time and is not scaled by speed.
    var displayPositionMs by remember(song.id) {
        mutableLongStateOf(positionMs)
    }
    var anchorPositionMs by remember(song.id) {
        mutableLongStateOf(positionMs)
    }
    var anchorElapsedMs by remember(song.id) {
        mutableLongStateOf(SystemClock.elapsedRealtime())
    }
    LaunchedEffect(positionMs) {
        anchorPositionMs = positionMs
        anchorElapsedMs = SystemClock.elapsedRealtime()
        displayPositionMs = positionMs
    }
    LaunchedEffect(isPlaying, playbackSpeed) {
        // Re-anchor at what is on screen: changing speed must not
        // send the highlight back to the last polled position.
        anchorPositionMs = displayPositionMs
        anchorElapsedMs = SystemClock.elapsedRealtime()
        if (!isPlaying) return@LaunchedEffect
        while (true) {
            delay(100L)
            displayPositionMs = LyricsOffset.projectedPosition(
                anchorPositionMs,
                SystemClock.elapsedRealtime() - anchorElapsedMs,
                playbackSpeed,
            )
        }
    }

    LaunchedEffect(song.id) {
        lyrics = repository.cached(song.id)
        if (lyrics == null) lyrics = repository.fetchAndCache(song)
        loading = false
    }

    fun saveSongProfile(offsetMs: Long) {
        val current = lyrics ?: return
        val updated = current.copy(
            offsetMs = LyricsOffset.clamp(offsetMs),
            hasOffsetProfile = true,
        )
        lyrics = updated
        scope.launch { repository.save(updated) }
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
            val display = remember(current?.syncedLrc, current?.plainLyrics) {
                if (current == null) {
                    LyricsDisplay.NONE
                } else {
                    LyricsDisplayPolicy.decide(
                        current.syncedLrc, current.plainLyrics,
                    )
                }
            }
            when {
                loading -> Text(stringResource(R.string.lyrics_looking))
                current != null && display == LyricsDisplay.SYNCED -> {
                    val lines = remember(current.syncedLrc) {
                        LrcParser.parse(current.syncedLrc.orEmpty())
                    }
                    val offsetMs = LyricsOffset.resolve(
                        current.hasOffsetProfile,
                        current.offsetMs,
                        globalOffsetMs,
                    )
                    val active = LrcParser.activeIndex(
                        lines,
                        LyricsOffset.effectivePosition(
                            displayPositionMs, offsetMs,
                        ),
                    )
                    val listState = rememberLazyListState()
                    LaunchedEffect(active) {
                        if (active >= 0 && !syncMode) {
                            listState.animateScrollToItem(maxOf(0, active - 2))
                        }
                    }
                    // This song's profile (or the default it follows).
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.padding(top = 12.dp)) {
                            Text(
                                stringResource(
                                    R.string.lyrics_timing_song,
                                    formatOffset(offsetMs),
                                ),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                stringResource(
                                    if (current.hasOffsetProfile) {
                                        R.string.lyrics_timing_using_song
                                    } else {
                                        R.string.lyrics_timing_using_default
                                    },
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                            )
                        }
                        val songEarlierDesc = stringResource(
                            R.string.lyrics_song_earlier_desc,
                        )
                        TextButton(
                            onClick = {
                                saveSongProfile(
                                    LyricsOffset.adjust(offsetMs, 1),
                                )
                            },
                            modifier = Modifier.semantics {
                                contentDescription = songEarlierDesc
                            },
                        ) { Text(stringResource(R.string.lyrics_timing_earlier)) }
                        val songLaterDesc = stringResource(
                            R.string.lyrics_song_later_desc,
                        )
                        TextButton(
                            onClick = {
                                saveSongProfile(
                                    LyricsOffset.adjust(offsetMs, -1),
                                )
                            },
                            modifier = Modifier.semantics {
                                contentDescription = songLaterDesc
                            },
                        ) { Text(stringResource(R.string.lyrics_timing_later)) }
                        if (current.hasOffsetProfile) {
                            val songResetDesc = stringResource(
                                R.string.lyrics_song_reset_desc,
                            )
                            TextButton(
                                onClick = {
                                    // Clear this song's profile: it
                                    // follows the all-songs default
                                    // again. Lyrics are untouched.
                                    val updated = current.copy(
                                        offsetMs = 0L,
                                        hasOffsetProfile = false,
                                    )
                                    lyrics = updated
                                    syncSavedOffsetMs = null
                                    scope.launch {
                                        repository.save(updated)
                                    }
                                },
                                modifier = Modifier.semantics {
                                    contentDescription = songResetDesc
                                },
                            ) {
                                Text(stringResource(R.string.lyrics_timing_reset))
                            }
                        }
                    }
                    // All-songs default profile.
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            stringResource(
                                R.string.lyrics_timing_default,
                                formatOffset(globalOffsetMs),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                        val defaultEarlierDesc = stringResource(
                            R.string.lyrics_default_earlier_desc,
                        )
                        TextButton(
                            onClick = {
                                globalOffsetMs = LyricsOffset.adjust(
                                    globalOffsetMs, 1,
                                )
                                settings.lyricsGlobalOffsetMs =
                                    globalOffsetMs
                            },
                            modifier = Modifier.semantics {
                                contentDescription = defaultEarlierDesc
                            },
                        ) { Text(stringResource(R.string.lyrics_timing_earlier)) }
                        val defaultLaterDesc = stringResource(
                            R.string.lyrics_default_later_desc,
                        )
                        TextButton(
                            onClick = {
                                globalOffsetMs = LyricsOffset.adjust(
                                    globalOffsetMs, -1,
                                )
                                settings.lyricsGlobalOffsetMs =
                                    globalOffsetMs
                            },
                            modifier = Modifier.semantics {
                                contentDescription = defaultLaterDesc
                            },
                        ) { Text(stringResource(R.string.lyrics_timing_later)) }
                        if (globalOffsetMs != 0L) {
                            val defaultResetDesc = stringResource(
                                R.string.lyrics_default_reset_desc,
                            )
                            TextButton(
                                onClick = {
                                    globalOffsetMs = 0L
                                    settings.lyricsGlobalOffsetMs = 0L
                                },
                                modifier = Modifier.semantics {
                                    contentDescription = defaultResetDesc
                                },
                            ) {
                                Text(stringResource(R.string.lyrics_timing_reset))
                            }
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = syncMode,
                            onClick = {
                                syncMode = !syncMode
                                if (syncMode) syncSavedOffsetMs = null
                            },
                            label = {
                                Text(stringResource(R.string.lyrics_sync_tap))
                            },
                        )
                        if (syncMode) {
                            Text(
                                stringResource(R.string.lyrics_sync_tap_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                                modifier = Modifier.padding(top = 12.dp),
                            )
                        }
                    }
                    syncSavedOffsetMs?.let { saved ->
                        Text(
                            stringResource(
                                R.string.lyrics_sync_saved,
                                formatOffset(saved),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                    ) {
                        itemsIndexed(lines) { index, line ->
                            val lineLabel = stringResource(
                                if (syncMode) {
                                    R.string.lyrics_line_sync
                                } else {
                                    R.string.lyrics_line_seek
                                },
                                line.text,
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
                                        if (syncMode) {
                                            val synced =
                                                LyricsOffset.tapToSyncOffset(
                                                    line.timeMs,
                                                    displayPositionMs,
                                                )
                                            saveSongProfile(synced)
                                            syncSavedOffsetMs = synced
                                            syncMode = false
                                        } else {
                                            onSeek(
                                                LyricsOffset.seekTarget(
                                                    line.timeMs, offsetMs,
                                                ),
                                            )
                                        }
                                    }
                                    .semantics {
                                        contentDescription = lineLabel
                                    }
                                    .padding(vertical = 6.dp),
                            )
                        }
                    }
                }
                current != null && display == LyricsDisplay.PLAIN -> {
                    // Unsynced fallback: plain text, no timing
                    // controls that could not work anyway.
                    Text(
                        stringResource(R.string.lyrics_unsynced_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = current.plainLyrics.orEmpty(),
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
                                hasOffsetProfile =
                                    lyrics?.hasOffsetProfile ?: false,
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
