package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.Library
import com.offerpk.musicdownloader.data.Song

/**
 * One custom library: its songs, a Play button (shuffled queue), and
 * the tools to grow it — add songs by multi-select, rename it, or
 * delete it. Deleting the library never deletes its songs or files;
 * removing a song here only takes it out of this library.
 */
@Composable
fun LibraryDetailScreen(
    library: Library,
    songs: List<Song>,
    allSongs: List<Song>,
    currentSongId: Long?,
    onPlay: (List<Song>) -> Unit,
    /** Tapped song plus the list exactly as shown (sort applied). */
    onSongTap: (Song, List<Song>) -> Unit,
    onToggleFavourite: (Song) -> Unit,
    onRemoveFromLibrary: (Song) -> Unit,
    onAddSongs: (List<Song>) -> Unit,
    onRename: (String) -> Unit,
    onDelete: () -> Unit,
    onBack: () -> Unit,
    /** Last add outcome (added / duplicate skipped), when any. */
    playlistMessage: String? = null,
    modifier: Modifier = Modifier,
) {
    var showAddPicker by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(setOf<Long>()) }
    var showRename by remember { mutableStateOf(false) }
    var renameText by remember { mutableStateOf(library.name) }
    var showDelete by remember { mutableStateOf(false) }
    val alreadyInLibraryIds = remember(songs) { songs.map { it.id }.toSet() }
    var playlistSort by rememberSaveable { mutableStateOf(PlaylistSort.CUSTOM) }
    // View-only order: sorting never rewrites stored positions and
    // never category-filters — this playlist may mix Songs / Naat /
    // Qawwali on purpose, and Play / tap queue exactly this list.
    val displayedSongs = remember(songs, playlistSort) {
        PlaylistPolish.sortSongs(songs, playlistSort)
    }
    val totalDuration = remember(songs) {
        PlaylistPolish.formatTotalDuration(PlaylistPolish.totalDurationSec(songs))
    }
    val coverPaths = remember(songs) { PlaylistPolish.coverThumbnailPaths(songs) }
    val context = LocalContext.current
    val shareLabel = stringResource(R.string.playlist_share_list)

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 16.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = Icons.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.content_back),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            PlaylistCoverCollage(
                coverPaths = coverPaths,
                modifier = Modifier.size(56.dp),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp),
            ) {
                Text(
                    text = library.name,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(
                        R.string.library_detail_count_duration,
                        songs.size,
                        totalDuration,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = {
                    // Export/share the list as plain text (titles,
                    // artists, durations — never file paths).
                    val intent = android.content.Intent(
                        android.content.Intent.ACTION_SEND,
                    ).apply {
                        type = "text/plain"
                        putExtra(
                            android.content.Intent.EXTRA_SUBJECT,
                            library.name,
                        )
                        putExtra(
                            android.content.Intent.EXTRA_TEXT,
                            PlaylistPolish.exportText(
                                library.name,
                                displayedSongs,
                            ),
                        )
                    }
                    context.startActivity(
                        android.content.Intent.createChooser(intent, shareLabel),
                    )
                },
                enabled = songs.isNotEmpty(),
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Share,
                    contentDescription = shareLabel,
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            IconButton(
                onClick = {
                    renameText = library.name
                    showRename = true
                },
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Edit,
                    contentDescription = stringResource(R.string.library_rename),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            IconButton(
                onClick = { showDelete = true },
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = stringResource(R.string.library_delete_library),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        if (showAddPicker) {
            AddSongsPicker(
                allSongs = allSongs,
                alreadyInLibrary = alreadyInLibraryIds,
                selectedIds = selectedIds,
                onToggleSelect = { id ->
                    selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
                },
                onAdd = {
                    onAddSongs(allSongs.filter { it.id in selectedIds })
                    selectedIds = emptySet()
                    showAddPicker = false
                },
                onCancel = {
                    selectedIds = emptySet()
                    showAddPicker = false
                },
                modifier = Modifier.weight(1f),
            )
        } else {
            playlistMessage?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(start = 16.dp, top = 8.dp, end = 16.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            if (songs.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val sortOptions = listOf(
                        PlaylistSort.CUSTOM to R.string.playlist_sort_custom,
                        PlaylistSort.TITLE to R.string.library_sort_title,
                        PlaylistSort.ARTIST to R.string.library_sort_artist,
                        PlaylistSort.NEWEST to R.string.library_sort_newest,
                        PlaylistSort.DURATION to R.string.playlist_sort_duration,
                    )
                    sortOptions.forEach { (option, labelRes) ->
                        FilterChip(
                            selected = playlistSort == option,
                            onClick = { playlistSort = option },
                            label = { Text(stringResource(labelRes)) },
                        )
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = { onPlay(displayedSongs) },
                    enabled = songs.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.library_detail_play),
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
                OutlinedButton(
                    onClick = { showAddPicker = true },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.library_detail_add_songs))
                }
            }

            if (songs.isEmpty()) {
                EmptyState(
                    icon = Icons.Filled.QueueMusic,
                    text = stringResource(R.string.library_detail_empty),
                )
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(displayedSongs, key = { it.id }, contentType = { "song" }) { song ->
                        SongRow(
                            song = song,
                            isCurrent = song.id == currentSongId,
                            onTap = { onSongTap(song, displayedSongs) },
                            onToggleFavourite = { onToggleFavourite(song) },
                            onDelete = { },
                            showDelete = false,
                            onRemoveFromLibrary = onRemoveFromLibrary,
                        )
                    }
                }
            }
        }
    }

    if (showRename) {
        AlertDialog(
            onDismissRequest = { showRename = false },
            title = { Text(stringResource(R.string.library_rename_title)) },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text(stringResource(R.string.library_name_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (renameText.isNotBlank()) {
                            onRename(renameText)
                            showRename = false
                        }
                    },
                    enabled = renameText.isNotBlank(),
                ) { Text(stringResource(R.string.library_rename)) }
            },
            dismissButton = {
                TextButton(onClick = { showRename = false }) {
                    Text(stringResource(R.string.library_cancel))
                }
            },
        )
    }

    if (showDelete) {
        AlertDialog(
            onDismissRequest = { showDelete = false },
            title = { Text(stringResource(R.string.library_delete_library_title)) },
            text = { Text(stringResource(R.string.library_delete_library_body, library.name)) },
            confirmButton = {
                TextButton(onClick = {
                    onDelete()
                    showDelete = false
                }) { Text(stringResource(R.string.library_delete_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showDelete = false }) {
                    Text(stringResource(R.string.library_cancel))
                }
            },
        )
    }
}

/** Multi-select picker: every downloaded song not already in the library. */
@Composable
private fun AddSongsPicker(
    allSongs: List<Song>,
    alreadyInLibrary: Set<Long>,
    selectedIds: Set<Long>,
    onToggleSelect: (Long) -> Unit,
    onAdd: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val available = remember(allSongs, alreadyInLibrary) {
        allSongs.filter { it.id !in alreadyInLibrary }
    }
    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onAdd,
                enabled = selectedIds.isNotEmpty(),
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.library_add_selected, selectedIds.size))
            }
            OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.library_cancel))
            }
        }
        if (available.isEmpty()) {
            EmptyState(
                icon = Icons.Filled.QueueMusic,
                text = stringResource(R.string.library_add_none_left),
            )
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(available, key = { it.id }, contentType = { "pickerSong" }) { song ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToggleSelect(song.id) }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val selectLabel = stringResource(
                            R.string.a11y_select_item,
                            song.title,
                        )
                        Checkbox(
                            checked = song.id in selectedIds,
                            onCheckedChange = { onToggleSelect(song.id) },
                            modifier = Modifier.semantics {
                                contentDescription = selectLabel
                            },
                        )
                        SongArtwork(
                            thumbnailPath = song.thumbnailPath,
                            modifier = Modifier.size(48.dp),
                        )
                        // weight + ellipsis: before this the text column
                        // had neither, so a long title could push the row
                        // out of the screen.
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 12.dp),
                        ) {
                            Text(
                                text = song.title,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = song.uploader,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
    }
}
