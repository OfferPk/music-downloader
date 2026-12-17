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
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Library
import com.offerpk.musicdownloader.data.LibraryAutoSortPlanner
import com.offerpk.musicdownloader.data.LibraryWithCount
import com.offerpk.musicdownloader.data.Song
import kotlinx.coroutines.delay

private enum class LibraryFilter { ALL, FAVOURITES, LIBRARIES }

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
    /** Last playlist add outcome (added / duplicate skipped). */
    playlistMessage: String? = null,
    onOpenLibraryHealth: () -> Unit = {},
    /** Section a launcher shortcut asked for; consumed once below. */
    requestedSection: ContentCategory? = null,
    onRequestedSectionConsumed: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var filter by remember { mutableStateOf(LibraryFilter.ALL) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(LibrarySort.NEWEST) }
    var songToDelete by remember { mutableStateOf<Song?>(null) }
    var section by rememberSaveable {
        mutableStateOf(com.offerpk.musicdownloader.data.ContentCategory.SONGS)
    }
    // A launcher shortcut lands on its own section's list (the All
    // filter, so the tracks themselves show), then hands control
    // back to the chips. Navigation only: nothing plays.
    LaunchedEffect(requestedSection) {
        val sectionRequest = requestedSection ?: return@LaunchedEffect
        section = sectionRequest
        filter = LibraryFilter.ALL
        onRequestedSectionConsumed()
    }
    var showRepeatPicker by remember { mutableStateOf(false) }
    var songToAdd by remember { mutableStateOf<Song?>(null) }
    var showNewLibrary by remember { mutableStateOf(false) }
    var showAutoSortPreview by remember { mutableStateOf(false) }
    var newLibraryName by remember { mutableStateOf("") }
    // Search text is instant in the field, but re-filtering a large
    // library waits for a short typing pause. Clearing applies at
    // once so the full list comes back without a laggy beat.
    var debouncedQuery by remember { mutableStateOf(searchQuery) }
    LaunchedEffect(searchQuery) {
        if (searchQuery.isEmpty()) {
            debouncedQuery = ""
        } else {
            delay(LibraryListLogic.SEARCH_DEBOUNCE_MS)
            debouncedQuery = searchQuery
        }
    }
    // One pass per library change, not one scan per chip per
    // recomposition.
    val categoryCounts = remember(songs) {
        LibraryListLogic.countsByCategory(songs)
    }
    val favouriteCounts = remember(favourites) {
        LibraryListLogic.countsByCategory(favourites)
    }

    Column(modifier = modifier.fillMaxSize()) {
        Text(
            text = stringResource(R.string.library_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier
                .padding(start = 16.dp, top = 16.dp, end = 16.dp)
                .semantics { heading() },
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
                                contentDescription = stringResource(R.string.content_clear_search),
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
                        Text("${cat.label} (${categoryCounts[cat.name] ?: 0})")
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
                    Text(stringResource(R.string.library_one_by_one))
                }
                Button(onClick = { showRepeatPicker = true }) {
                    Text(repeatBadge)
                }
            }
        }
        if (showRepeatPicker) {
            AlertDialog(
                onDismissRequest = { showRepeatPicker = false },
                title = { Text(stringResource(R.string.library_repeat_current)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            stringResource(R.string.library_repeat_off) to 0, "3x" to 3, "5x" to 5,
                            "10x" to 10, stringResource(R.string.library_repeat_unlimited) to -1,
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
                        Text(stringResource(R.string.library_cancel))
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
                    stringResource(R.string.library_autosort_running)
                } else {
                    stringResource(R.string.library_autosort)
                },
            )
        }
        OutlinedButton(
            onClick = onOpenLibraryHealth,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 8.dp, end = 16.dp),
        ) {
            Text(stringResource(R.string.health_open))
        }
        autoSortResult?.let { result ->
            Text(
                text = result,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(start = 16.dp, top = 8.dp, end = 16.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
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
                            "${categoryCounts[section.name] ?: 0})",
                    )
                },
            )
            FilterChip(
                selected = filter == LibraryFilter.FAVOURITES,
                onClick = { filter = LibraryFilter.FAVOURITES },
                label = {
                    Text(
                        "${stringResource(R.string.library_favourites)} (" +
                            "${favouriteCounts[section.name] ?: 0})",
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
                val source =
                    if (filter == LibraryFilter.FAVOURITES) favourites else songs
                // Memoised: a fresh filtered list on every
                // recomposition also defeated the shown-list memo
                // below (new list identity/equality scan each time).
                val base = remember(source, section) {
                    LibraryListLogic.inCategory(source, section.name)
                }
                // Case-insensitive title/artist match, then the chosen
                // order, on the debounced query. All in memory: no
                // database query per keystroke.
                val shown = remember(base, debouncedQuery, sort) {
                    LibraryListLogic.searchAndSort(base, debouncedQuery, sort)
                }
                // Paging window over the shown list: the lazy list
                // only ever holds a page of rows, growing as the
                // user nears the end. Play All / song tap still
                // receive the full shown list, so the queue is
                // exactly as before. Any scope change restarts at
                // the first page.
                var visibleCount by remember(filter, section, debouncedQuery, sort) {
                    mutableIntStateOf(LibraryListLogic.PAGE_SIZE)
                }
                val visibleSongs = remember(shown, visibleCount) {
                    LibraryListLogic.visiblePage(shown, visibleCount)
                }
                val listState = rememberLazyListState()
                val nearEnd by remember(listState, visibleSongs.size, shown.size) {
                    derivedStateOf {
                        val lastVisible =
                            listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index
                                ?: 0
                        visibleCount < shown.size &&
                            lastVisible >= visibleSongs.size - 8
                    }
                }
                LaunchedEffect(nearEnd) {
                    if (nearEnd) {
                        visibleCount = LibraryListLogic.nextVisibleCount(
                            visibleCount,
                            shown.size,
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
                        label = { Text(stringResource(R.string.library_sort_newest)) },
                    )
                    FilterChip(
                        selected = sort == LibrarySort.TITLE,
                        onClick = { sort = LibrarySort.TITLE },
                        label = { Text(stringResource(R.string.library_sort_title)) },
                    )
                    FilterChip(
                        selected = sort == LibrarySort.ARTIST,
                        onClick = { sort = LibrarySort.ARTIST },
                        label = { Text(stringResource(R.string.library_sort_artist)) },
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
                        text = stringResource(R.string.library_no_match, debouncedQuery.trim()),
                        actionLabel = stringResource(R.string.content_clear_search),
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
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(
                            visibleSongs,
                            key = { it.id },
                            contentType = { "song" },
                        ) { song ->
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
                        if (visibleCount < shown.size) {
                            item(key = "show-more", contentType = "footer") {
                                TextButton(
                                    onClick = {
                                        visibleCount =
                                            LibraryListLogic.nextVisibleCount(
                                                visibleCount,
                                                shown.size,
                                            )
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        "Show more " +
                                            "(${visibleSongs.size} of " +
                                            "${shown.size} shown)",
                                    )
                                }
                            }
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
                        items(libraries, key = { it.library.id }, contentType = { "library" }) { item ->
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
        // Read-only plan, computed only while the preview is open —
        // not on every library emission (position saves included).
        // Nothing moves until the user confirms.
        val autoSortPreview = remember(songs) {
            LibraryAutoSortPlanner.preview(songs)
        }
        AlertDialog(
            onDismissRequest = { showAutoSortPreview = false },
            title = { Text(stringResource(R.string.library_autosort_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.library_autosort_preview))
                    Text(stringResource(R.string.library_autosort_total, autoSortPreview.total))
                    Text(stringResource(R.string.library_autosort_correct, autoSortPreview.unchanged))
                    ContentCategory.entries.forEach { cat ->
                        Text(stringResource(R.string.library_autosort_move_to, cat.label, autoSortPreview.countTo(cat)))
                    }
                    Text(
                        stringResource(R.string.library_autosort_total_move, autoSortPreview.moveCount),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    if (autoSortPreview.moveCount == 0) {
                        Text(stringResource(R.string.library_autosort_all_correct))
                    } else {
                        Text(stringResource(R.string.library_autosort_confirm_note))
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
                    Text(stringResource(R.string.library_autosort_confirm, autoSortPreview.moveCount))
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
            PlaylistCoverCollage(
                coverPaths = PlaylistPolish.coverPathsFromConcat(item.coverPaths),
                modifier = Modifier.size(56.dp),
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
                    text = stringResource(
                        R.string.library_card_count_duration,
                        item.songCount,
                        PlaylistPolish.formatTotalDuration(item.totalDurationSec),
                    ),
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
