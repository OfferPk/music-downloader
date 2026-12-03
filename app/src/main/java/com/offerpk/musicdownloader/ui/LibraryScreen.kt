package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.Library
import com.offerpk.musicdownloader.data.LibraryWithCount
import com.offerpk.musicdownloader.data.Song

private enum class LibraryFilter { ALL, FAVOURITES, LIBRARIES }

@Composable
fun LibraryScreen(
    songs: List<Song>,
    favourites: List<Song>,
    libraries: List<LibraryWithCount>,
    currentSongId: Long?,
    onPlayAll: () -> Unit,
    onSongTap: (Song) -> Unit,
    onToggleFavourite: (Song) -> Unit,
    onDelete: (Song) -> Unit,
    onCreateLibrary: (String) -> Unit,
    onCreateLibraryWithSong: (String, Song) -> Unit,
    onLibraryTap: (Library) -> Unit,
    onPlayLibrary: (Library) -> Unit,
    onAddSongToLibrary: (Long, Song) -> Unit,
    modifier: Modifier = Modifier,
) {
    var filter by remember { mutableStateOf(LibraryFilter.ALL) }
    var songToDelete by remember { mutableStateOf<Song?>(null) }
    var songToAdd by remember { mutableStateOf<Song?>(null) }
    var showNewLibrary by remember { mutableStateOf(false) }
    var newLibraryName by remember { mutableStateOf("") }

    Column(modifier = modifier.fillMaxSize()) {
        Text(
            text = stringResource(R.string.library_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp),
        )

        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = filter == LibraryFilter.ALL,
                onClick = { filter = LibraryFilter.ALL },
                label = { Text("${stringResource(R.string.library_all)} (${songs.size})") },
            )
            FilterChip(
                selected = filter == LibraryFilter.FAVOURITES,
                onClick = { filter = LibraryFilter.FAVOURITES },
                label = { Text("${stringResource(R.string.library_favourites)} (${favourites.size})") },
            )
            FilterChip(
                selected = filter == LibraryFilter.LIBRARIES,
                onClick = { filter = LibraryFilter.LIBRARIES },
                label = { Text("${stringResource(R.string.library_my_libraries)} (${libraries.size})") },
            )
        }

        when (filter) {
            LibraryFilter.ALL, LibraryFilter.FAVOURITES -> {
                val shown = if (filter == LibraryFilter.FAVOURITES) favourites else songs
                Button(
                    onClick = onPlayAll,
                    enabled = songs.isNotEmpty(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                ) {
                    Icon(imageVector = Icons.Filled.PlayArrow, contentDescription = null)
                    Text(
                        text = stringResource(R.string.library_play_all),
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }

                if (shown.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(
                                if (filter == LibraryFilter.FAVOURITES) R.string.library_empty_favourites
                                else R.string.library_empty,
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(shown, key = { it.id }) { song ->
                            SongRow(
                                song = song,
                                isCurrent = song.id == currentSongId,
                                onTap = { onSongTap(song) },
                                onToggleFavourite = { onToggleFavourite(song) },
                                onDelete = { songToDelete = song },
                                onAddToLibrary = { songToAdd = it },
                            )
                        }
                    }
                }
            }
            LibraryFilter.LIBRARIES -> {
                OutlinedButton(
                    onClick = {
                        newLibraryName = ""
                        showNewLibrary = true
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                ) {
                    Text(stringResource(R.string.library_new_library))
                }

                if (libraries.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.library_no_libraries),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(libraries, key = { it.library.id }) { item ->
                            LibraryCard(
                                item = item,
                                onTap = { onLibraryTap(item.library) },
                                onPlay = { onPlayLibrary(item.library) },
                            )
                        }
                    }
                }
            }
        }
    }

    songToDelete?.let { song ->
        AlertDialog(
            onDismissRequest = { songToDelete = null },
            title = { Text(stringResource(R.string.library_delete_title)) },
            text = {
                Text(
                    "${stringResource(R.string.library_delete_body)}\n${song.title}",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onDelete(song)
                    songToDelete = null
                }) { Text(stringResource(R.string.library_delete_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { songToDelete = null }) {
                    Text(stringResource(R.string.library_cancel))
                }
            },
        )
    }

    if (showNewLibrary) {
        AlertDialog(
            onDismissRequest = { showNewLibrary = false },
            title = { Text(stringResource(R.string.library_new_library_title)) },
            text = {
                OutlinedTextField(
                    value = newLibraryName,
                    onValueChange = { newLibraryName = it },
                    label = { Text(stringResource(R.string.library_name_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (newLibraryName.isNotBlank()) {
                            onCreateLibrary(newLibraryName)
                            showNewLibrary = false
                        }
                    },
                    enabled = newLibraryName.isNotBlank(),
                ) { Text(stringResource(R.string.library_create)) }
            },
            dismissButton = {
                TextButton(onClick = { showNewLibrary = false }) {
                    Text(stringResource(R.string.library_cancel))
                }
            },
        )
    }

    songToAdd?.let { song ->
        AddToLibraryDialog(
            song = song,
            libraries = libraries,
            onPick = { libraryId ->
                onAddSongToLibrary(libraryId, song)
                songToAdd = null
            },
            onCreateNew = { name ->
                onCreateLibraryWithSong(name, song)
                songToAdd = null
            },
            onDismiss = { songToAdd = null },
        )
    }
}

/** One custom library: name, song count, play button. Tap opens it. */
@Composable
private fun LibraryCard(
    item: LibraryWithCount,
    onTap: () -> Unit,
    onPlay: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clickable(onClick = onTap),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Filled.QueueMusic,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(32.dp),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp),
            ) {
                Text(
                    text = item.library.name,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                )
                Text(
                    text = stringResource(R.string.library_card_count, item.songCount),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onPlay, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = stringResource(R.string.library_card_play),
                    modifier = Modifier.size(28.dp),
                )
            }
        }
    }
}

/** Pick a library for a song — or create a new one on the spot. */
@Composable
private fun AddToLibraryDialog(
    song: Song,
    libraries: List<LibraryWithCount>,
    onPick: (Long) -> Unit,
    onCreateNew: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var newName by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.library_add_to_library_title)) },
        text = {
            Column {
                Text(
                    text = song.title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (libraries.isEmpty()) {
                    Text(
                        text = stringResource(R.string.library_no_libraries_short),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                } else {
                    Column(modifier = Modifier.padding(top = 8.dp)) {
                        libraries.forEach { item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onPick(item.library.id) }
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = item.library.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = stringResource(
                                        R.string.library_card_count,
                                        item.songCount,
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text(stringResource(R.string.library_new_library_name_hint)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (newName.isNotBlank()) onCreateNew(newName) },
                enabled = newName.isNotBlank(),
            ) { Text(stringResource(R.string.library_create)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.library_cancel))
            }
        },
    )
}
