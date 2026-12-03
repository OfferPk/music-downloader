package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.Song

@Composable
fun LibraryScreen(
    songs: List<Song>,
    favourites: List<Song>,
    currentSongId: Long?,
    onPlayAll: () -> Unit,
    onSongTap: (Song) -> Unit,
    onToggleFavourite: (Song) -> Unit,
    onDelete: (Song) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showFavouritesOnly by rememberSaveable { mutableStateOf(false) }
    var songToDelete by remember { mutableStateOf<Song?>(null) }
    val shown = if (showFavouritesOnly) favourites else songs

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
                selected = !showFavouritesOnly,
                onClick = { showFavouritesOnly = false },
                label = { Text("${stringResource(R.string.library_all)} (${songs.size})") },
            )
            FilterChip(
                selected = showFavouritesOnly,
                onClick = { showFavouritesOnly = true },
                label = { Text("${stringResource(R.string.library_favourites)} (${favourites.size})") },
            )
        }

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
                        if (showFavouritesOnly) R.string.library_empty_favourites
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
                    )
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
}
