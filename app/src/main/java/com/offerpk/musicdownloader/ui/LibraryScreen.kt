package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Library
import com.offerpk.musicdownloader.data.LibraryAutoSortPlanner
import com.offerpk.musicdownloader.data.LibraryWithCount
import com.offerpk.musicdownloader.data.Song

private enum class LibraryFilter { ALL, FAVOURITES, LIBRARIES }

/** How the song list is ordered. Applied in the UI — the database
 *  keeps returning newest first and never changes for a sort choice. */
private enum class LibrarySort { NEWEST, TITLE, ARTIST }

@Composable
fun LibraryScreen(
    songs: List<Song>,
    favourites: List<Song>,
    libraries: List<LibraryWithCount>,
    currentSongId: Long?,
    /** Play All receives exactly the shown list (section/favourites/search). */
    onPlayAll: (List<Song>) -> Unit,
    /**
     * Song tap: the song, the shown list, and whether that list is
     * intentional (the section favourites list) rather than a
     * section list whose tap queues the whole section.
     */
    onSongTap: (Song, List<Song>, Boolean) -> Unit,
    onToggleFavourite: (Song) -> Unit,
    onDelete: (Song) -> Unit,
    onCreateLibrary: (String) -> Unit,
    onCreateLibraryWithSong: (String, Song) -> Unit,
    onLibraryTap: (Library) -> Unit,
    onPlayLibrary: (Library) -> Unit,
    onAddSongToLibrary: (Long, Song) -> Unit,
    onPlayNext: (Song) -> Unit = {},
    onAddToQueue: (Song) -> Unit = {},
    onTrim: (Song) -> Unit = {},
    onMoveCategory: (Song, com.offerpk.musicdownloader.data.ContentCategory) -> Unit = { _, _ -> },
    repeatBadge: String = "Repeat: Off",
    onRepeatTarget: (Int) -> Unit = {},
    onAutoSortExisting: () -> Unit = {},
    autoSortRunning: Boolean = false,
    autoSortResult: String? = null,
    modifier: Modifier = Modifier,
) {
    var filter by remember { mutableStateOf(LibraryFilter.ALL) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(LibrarySort.NEWEST) }
    var songToDelete by remember { mutableStateOf<Song?>(null) }
    var section by rememberSaveable {
        mutableStateOf(com.offerpk.musicdownloader.data.ContentCategory.SONGS)
    }
    var showRepeatPicker by remember { mutableStateOf(false) }
    var songToAdd by remember { mutableStateOf<Song?>(null) }
    var showNewLibrary by remember { mutableStateOf(false) }
    var showAutoSortPreview by remember { mutableStateOf(false) }
    // Read-only plan for the preview dialog; recomputed whenever the
    // library changes. Nothing moves until the user confirms.
    val autoSortPreview = remember(songs) {
        LibraryAutoSortPlanner.preview(songs)
    }
    var newLibraryName by remember { mutableStateOf("") }

    Column(modifier = modifier.fillMaxSize()) {
        Text(
            text = stringResource(R.string.library_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp),
        )

        // Search filters the song tabs by title or artist, right here in
        // the UI. The libraries tab has its own names, so the box hides
        // there instead of sitting dead.
        if (filter != LibraryFilter.LIBRARIES) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text(stringResource(R.string.search_field_hint)) },
                leadingIcon = {
                    Icon(imageVector = Icons.Filled.Search, contentDescription = null)
                },
                trailingIcon = if (searchQuery.isNotEmpty()) {
                    {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Clear search",
                            )
                        }
                    }
                } else {
                    null
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, top = 12.dp, end = 16.dp),
            )
        }

        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            com.offerpk.musicdownloader.data.ContentCategory.entries.forEach { cat ->
                FilterChip(
                    selected = section == cat,
                    onClick = { section = cat },
                    label = {
                        Text("${cat.label} (${songs.count { it.category == cat.name }})")
                    },
                )
            }
        }
        if (section != com.offerpk.musicdownloader.data.ContentCategory.SONGS) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(onClick = { onRepeatTarget(0) }) {
                    Text("One by One")
                }
                Button(onClick = { showRepeatPicker = true }) {
                    Text(repeatBadge)
                }
            }
        }
        if (showRepeatPicker) {
            AlertDialog(
                onDismissRequest = { showRepeatPicker = false },
                title = { Text("Repeat current track") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            "1x (Off)" to 0, "3x" to 3, "5x" to 5,
                            "10x" to 10, "∞ Unlimited" to -1,
                        ).forEach { (label, value) ->
                            TextButton(onClick = {
                                onRepeatTarget(value)
                                showRepeatPicker = false
                            }) { Text(label) }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showRepeatPicker = false }) {
                        Text("Cancel")
                    }
                },
            )
        }

        OutlinedButton(
            onClick = { showAutoSortPreview = true },
            enabled = songs.isNotEmpty() && !autoSortRunning,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 12.dp, end = 16.dp),
        ) {
            Text(
                if (autoSortRunning) {
                    "Auto-sorting purani library\u2026"
                } else {
                    "Auto-Sort Purani Library"
                },
            )
        }
        autoSortResult?.let { result ->
            Text(
                text = result,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(
                    start = 16.dp,
                    top = 8.dp,
                    end = 16.dp,
                ),
            )
        }

        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = filter == LibraryFilter.ALL,
                onClick = { filter = LibraryFilter.ALL },
                label = {
                    Text(
                        "${stringResource(R.string.library_all)} (" +
                            "${songs.count { it.category == section.name }})",
                    )
                },
            )
            FilterChip(
                selected = filter == LibraryFilter.FAVOURITES,
                onClick = { filter = LibraryFilter.FAVOURITES },
                label = {
                    Text(
                        "${stringResource(R.string.library_favourites)} (" +
                            "${favourites.count { it.category == section.name }})",
                    )
                },
            )
            FilterChip(
                selected = filter == LibraryFilter.LIBRARIES,
                onClick = { filter = LibraryFilter.LIBRARIES },
                label = { Text("${stringResource(R.string.library_my_libraries)} (${libraries.size})") },
            )
        }

        when (filter) {
            LibraryFilter.ALL, LibraryFilter.FAVOURITES -> {
                val base = (if (filter == LibraryFilter.FAVOURITES) favourites else songs)
                    .filter { it.category == section.name }
                // Case-insensitive title/artist match, then the chosen
                // order. All in memory: no database query, no migration.
                val shown = remember(base, searchQuery, sort) {
                    val query = searchQuery.trim()
                    val matched = if (query.isEmpty()) {
                        base
                    } else {
                        base.filter { song ->
                            song.title.contains(query, ignoreCase = true) ||
                                song.uploader.contains(query, ignoreCase = true)
                        }
                    }
                    when (sort) {
                        LibrarySort.NEWEST ->
                            matched.sortedByDescending { it.dateAdded }
                        LibrarySort.TITLE -> matched.sortedWith(
                            compareBy<Song, String>(String.CASE_INSENSITIVE_ORDER) { it.title }
                                .thenByDescending { it.dateAdded },
                        )
                        LibrarySort.ARTIST -> matched.sortedWith(
                            compareBy<Song, String>(String.CASE_INSENSITIVE_ORDER) { it.uploader }
                                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title },
                        )
                    }
                }

                // Sort labels are plain text for now — strings.xml is out of
                // this change's scope; move them there on the next string pass.
                Row(
                    modifier = Modifier
                        .horizontalScroll(rememberScrollState())
                        .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = sort == LibrarySort.NEWEST,
                        onClick = { sort = LibrarySort.NEWEST },
                        label = { Text("Newest first") },
                    )
                    FilterChip(
                        selected = sort == LibrarySort.TITLE,
                        onClick = { sort = LibrarySort.TITLE },
                        label = { Text("Title A\u2013Z") },
                    )
                    FilterChip(
                        selected = sort == LibrarySort.ARTIST,
                        onClick = { sort = LibrarySort.ARTIST },
                        label = { Text("Artist A\u2013Z") },
                    )
                }
                Button(
                    // Exactly what is shown: this section, this
                    // filter (All/Favourites), this search. Never
                    // the whole mixed library.
                    onClick = { onPlayAll(shown) },
                    enabled = shown.isNotEmpty(),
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

                if (shown.isEmpty() && base.isNotEmpty()) {
                    // Songs exist, the search just matched none of them.
                    EmptyState(
                        icon = Icons.Filled.Search,
                        text = "No songs match \"${searchQuery.trim()}\".",
                        actionLabel = "Clear search",
                        onAction = { searchQuery = "" },
                    )
                } else if (shown.isEmpty()) {
                    EmptyState(
                        icon = if (filter == LibraryFilter.FAVOURITES) {
                            Icons.Filled.Favorite
                        } else {
                            Icons.Filled.MusicNote
                        },
                        text = stringResource(
                            if (filter == LibraryFilter.FAVOURITES) R.string.library_empty_favourites
                            else R.string.library_empty,
                        ),
                    )
                } else {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(shown, key = { it.id }) { song ->
                            SongRow(
                                song = song,
                                isCurrent = song.id == currentSongId,
                                onTap = {
                                    onSongTap(
                                        song,
                                        shown,
                                        filter == LibraryFilter.FAVOURITES,
                                    )
                                },
                                onToggleFavourite = { onToggleFavourite(song) },
                                onDelete = { songToDelete = song },
                                onAddToLibrary = { songToAdd = it },
                                onPlayNext = onPlayNext,
                                onAddToQueue = onAddToQueue,
                                onTrim = onTrim,
                                onMoveCategory = onMoveCategory,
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
                    EmptyState(
                        icon = Icons.Filled.QueueMusic,
                        text = stringResource(R.string.library_no_libraries),
                    )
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

    if (showAutoSortPreview) {
        AlertDialog(
            onDismissRequest = { showAutoSortPreview = false },
            title = { Text("Auto-Sort Purani Library?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Preview only \u2014 abhi kuch move nahi hoga. " +
                            "Har track title/artist se dobara check " +
                            "hoga ke woh Songs, Naat ya Qawwali mein " +
                            "hai.",
                    )
                    Text("Total tracks: ${autoSortPreview.total}")
                    Text(
                        "Already correct: " +
                            "${autoSortPreview.unchanged}",
                    )
                    ContentCategory.entries.forEach { cat ->
                        Text(
                            "Move to ${cat.label}: " +
                                "${autoSortPreview.countTo(cat)}",
                        )
                    }
                    Text(
                        "Total to move: ${autoSortPreview.moveCount}",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    if (autoSortPreview.moveCount == 0) {
                        Text(
                            "Sab tracks pehle se sahi category " +
                                "mein hain.",
                        )
                    } else {
                        Text(
                            "Confirm karne par sirf in tracks ki " +
                                "category badlegi aur file usi " +
                                "category folder mein move hogi. " +
                                "Koi file delete ya overwrite nahi " +
                                "hogi; naam takraye to naya naam " +
                                "milega.",
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showAutoSortPreview = false
                        onAutoSortExisting()
                    },
                    enabled = autoSortPreview.moveCount > 0 &&
                        !autoSortRunning,
                ) {
                    Text(
                        "Confirm Auto-Sort " +
                            "(${autoSortPreview.moveCount})",
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showAutoSortPreview = false },
                ) { Text(stringResource(R.string.library_cancel)) }
            },
        )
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
            // Same filled green circle as the mini-player and the big
            // player — one "play" treatment everywhere.
            FilledIconButton(
                onClick = onPlay,
                modifier = Modifier.size(48.dp),
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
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
