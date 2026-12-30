package com.offerpk.musicdownloader.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.ai.AiSongsStore
import com.offerpk.musicdownloader.ai.AiTagPolicy
import androidx.core.content.FileProvider
import com.offerpk.musicdownloader.data.Library
import com.offerpk.musicdownloader.data.PlaylistM3u
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.effectiveArtworkPath
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    /** Raw .m3u file text picked by the user, to import into this playlist. */
    onImportM3u: (String) -> Unit,
    onRename: (String) -> Unit,
    onDelete: () -> Unit,
    /** Custom playlist cover apply (null uri = remove). */
    onApplyLibraryArtwork: suspend (android.net.Uri?) -> Boolean = { false },
    /** Custom song cover apply (null uri = remove). */
    onApplySongArtwork: suspend (Song, android.net.Uri?) -> Boolean =
        { _, _ -> false },
    onBack: () -> Unit,
    /** Last add outcome (added / duplicate skipped), when any. */
    playlistMessage: String? = null,
    /**
     * Go-To-Artist from the Song Info sheet (v4.34):
     * same optional shape SongRow takes; null hides that
     * button, so the existing caller is untouched until
     * it passes its artist landing.
     */
    onGoToArtist: ((Song) -> Unit)? = null,
    /**
     * Standing shuffle switch (v4.50 Enh1): Play
     * queues through it, so the button label names
     * it instead of always claiming shuffle.
     */
    shuffleEnabled: Boolean = false,
    modifier: Modifier = Modifier,
) {
    var showAddPicker by rememberSaveable { mutableStateOf(false) }
    var selectedIds by rememberSaveable(
        stateSaver = listSaver<Set<Long>, Long>(
            save = { it.toList() },
            restore = { it.toSet() },
        ),
    ) { mutableStateOf<Set<Long>>(emptySet()) }
    // Back closes picker first, selection kept (v4.09).
    BackHandler(enabled = showAddPicker) {
        showAddPicker = false
    }
    var showRename by rememberSaveable(library.id) { mutableStateOf(false) }
    var renameText by rememberSaveable(library.id) { mutableStateOf(library.name) }
    var showDelete by remember { mutableStateOf(false) }
    var showArtwork by remember { mutableStateOf(false) }
    var showHeaderMenu by remember { mutableStateOf(false) }
    var songForArtwork by remember { mutableStateOf<Song?>(null) }
    val alreadyInLibraryIds = remember(songs) { songs.map { it.id }.toSet() }
    var playlistSort by rememberSaveable { mutableStateOf(PlaylistSort.CUSTOM) }
    // v4.35 detail search, remembered per playlist so a
    // rotation keeps it and another playlist never
    // inherits it.
    var searchQuery by rememberSaveable(library.id) {
        mutableStateOf("")
    }
    // Back clears the search before leaving (v4.35),
    // like the Library list; the add-picker keeps its
    // own earlier Back above.
    BackHandler(
        enabled = !showAddPicker && searchQuery.isNotBlank(),
    ) {
        searchQuery = ""
    }
    // View-only order: sorting never rewrites stored positions and
    // never category-filters — this playlist may mix Songs / Naat /
    // Qawwali on purpose. sortedSongs is the whole playlist in
    // the chosen order (export/share always use it, whole);
    // filteredSongs is what is shown, played and tapped.
    val sortedSongs = remember(songs, playlistSort) {
        PlaylistPolish.sortSongs(songs, playlistSort)
    }
    val filteredSongs = remember(sortedSongs, searchQuery) {
        PlaylistPolish.searchSongs(sortedSongs, searchQuery)
    }
    val totalDuration = remember(songs) {
        PlaylistPolish.formatTotalDuration(PlaylistPolish.totalDurationSec(songs))
    }
    val coverPaths = remember(songs, library.customArtworkPath) {
        PlaylistPolish.playlistCoverPaths(library.customArtworkPath, songs)
    }
    val context = LocalContext.current
    // AI tag (v3.65): same clear AI pill as the main Library.
    val aiTaggedKeys = remember(songs) {
        AiTagPolicy.taggedKeys(
            AiSongsStore(context).load().entries,
        )
    }
    val shareLabel = stringResource(R.string.playlist_share_list)
    // Localized export wording (v4.42): the shared text
    // speaks the app language, EN or Urdu script.
    val exportLabels = PlaylistPolish.ExportLabels(
        defaultName = stringResource(
            R.string.playlist_export_default_name,
        ),
        songsWord = stringResource(
            R.string.playlist_export_songs_word,
        ),
        unknownTitle = stringResource(
            R.string.playlist_export_unknown_title,
        ),
    )
    val scope = rememberCoroutineScope()
    // M3U busy guard (v3.87): export/share double-tap
    // cannot start a second write or chooser.
    var m3uBusy by remember { mutableStateOf(false) }
    // M3U export: the user picks where the .m3u file goes (SAF, no
    // storage permission). Tracks are written in the order shown.
    val m3uExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("audio/x-mpegurl"),
    ) { uri ->
        if (uri == null) {
            m3uBusy = false
        } else {
            scope.launch {
                try {
                val saved = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use {
                            it.write(
                                PlaylistM3u.format(library.name, sortedSongs)
                                    .toByteArray(),
                            )
                        } ?: error("no output stream")
                    }.isSuccess
                }
                Toast.makeText(
                    context,
                    if (saved) {
                        R.string.playlist_m3u_exported
                    } else {
                        R.string.playlist_m3u_export_failed
                    },
                    Toast.LENGTH_SHORT,
                ).show()
                } finally {
                    m3uBusy = false
                }
            }
        }
    }
    // M3U import: read the picked file and hand its text to the
    // ViewModel, which matches it against the existing library
    // only — no audio is created, moved or deleted.
    val m3uImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val text = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)
                            ?.bufferedReader()?.use { reader ->
                                // Bounded (v3.91): cap is
                                // enforced while reading,
                                // not after the whole file
                                // is already in memory.
                                PlaylistM3u.readBounded(reader)
                            }
                    }.getOrNull()
                }
                if (text.isNullOrBlank()) {
                    Toast.makeText(
                        context,
                        R.string.playlist_m3u_import_failed,
                        Toast.LENGTH_SHORT,
                    ).show()
                } else {
                    onImportM3u(text)
                }
            }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 16.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = {
                    // v4.35: first Back clears the search.
                    if (searchQuery.isNotBlank() &&
                        !showAddPicker
                    ) {
                        searchQuery = ""
                    } else {
                        onBack()
                    }
                },
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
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
                    // v4.35: while searching the count says
                    // filtered of total, with the shown
                    // songs' own duration — never the whole
                    // playlist's numbers over a short list.
                    text = if (searchQuery.isBlank()) {
                        stringResource(
                            R.string
                                .library_detail_count_duration,
                            songs.size,
                            totalDuration,
                        )
                    } else {
                        stringResource(
                            R.string.playlist_search_count,
                            filteredSongs.size,
                            songs.size,
                            PlaylistPolish.formatTotalDuration(
                                PlaylistPolish.totalDurationSec(
                                    filteredSongs,
                                ),
                            ),
                        )
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // Header actions in one overflow menu (v4.10):
            // four 48dp buttons left the title ~20dp at
            // 360dp; the title now keeps the row.
            Box {
                IconButton(
                    onClick = { showHeaderMenu = true },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.MoreVert,
                        contentDescription = stringResource(
                            R.string.content_more_options,
                        ),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
                DropdownMenu(
                    expanded = showHeaderMenu,
                    onDismissRequest = { showHeaderMenu = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(shareLabel) },
                        leadingIcon = {
                            Icon(Icons.Filled.Share, null)
                        },
                        enabled = songs.isNotEmpty(),
                        onClick = {
                            showHeaderMenu = false
                            // Export/share the list as plain
                            // text (titles, artists, durations
                            // — never file paths).
                            val intent = android.content.Intent(
                                android.content.Intent.ACTION_SEND,
                            ).apply {
                                type = "text/plain"
                                putExtra(
                                    android.content.Intent
                                        .EXTRA_SUBJECT,
                                    library.name,
                                )
                                putExtra(
                                    android.content.Intent
                                        .EXTRA_TEXT,
                                    // v4.35: share is always
                                    // the whole playlist in
                                    // the chosen order — a
                                    // search never silently
                                    // shrinks the export.
                                    PlaylistPolish.exportText(
                                        library.name,
                                        sortedSongs,
                                        exportLabels,
                                    ),
                                )
                            }
                            context.startActivity(
                                android.content.Intent
                                    .createChooser(
                                        intent, shareLabel,
                                    ),
                            )
                        },
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(
                                    R.string
                                        .artwork_playlist_button,
                                    library.name,
                                ),
                            )
                        },
                        leadingIcon = {
                            Icon(Icons.Filled.Image, null)
                        },
                        onClick = {
                            showHeaderMenu = false
                            showArtwork = true
                        },
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(
                                    R.string.library_rename,
                                ),
                            )
                        },
                        leadingIcon = {
                            Icon(Icons.Filled.Edit, null)
                        },
                        onClick = {
                            showHeaderMenu = false
                            renameText = library.name
                            showRename = true
                        },
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(
                                    R.string
                                        .library_delete_library,
                                ),
                            )
                        },
                        leadingIcon = {
                            Icon(Icons.Filled.Delete, null)
                        },
                        onClick = {
                            showHeaderMenu = false
                            showDelete = true
                        },
                    )
                }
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
                // v4.35 playlist search: same field shape
                // as the Library list (label stays while
                // typing, clear button, keyboard Search
                // dismisses — filtering is already live).
                val focusManager = LocalFocusManager.current
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    label = {
                        Text(
                            stringResource(
                                R.string.playlist_search_label,
                            ),
                        )
                    },
                    placeholder = {
                        Text(
                            stringResource(
                                R.string.search_field_hint,
                            ),
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Search,
                            contentDescription = null,
                        )
                    },
                    trailingIcon = if (searchQuery.isNotEmpty()) {
                        {
                            IconButton(
                                onClick = { searchQuery = "" },
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription =
                                        stringResource(
                                            R.string
                                                .content_clear_search,
                                        ),
                                )
                            }
                        }
                    } else {
                        null
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        imeAction = ImeAction.Search,
                    ),
                    keyboardActions = KeyboardActions(
                        onSearch = { focusManager.clearFocus() },
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = 16.dp, top = 12.dp, end = 16.dp,
                        ),
                )
                // Selected sort chip visible (v4.45): shared
                // row; selection/first appearance only.
                SelectedChipScrollRow(
                    selectedIndex = listOf(
                        PlaylistSort.CUSTOM, PlaylistSort.TITLE,
                        PlaylistSort.ARTIST, PlaylistSort.NEWEST,
                        PlaylistSort.DURATION,
                        PlaylistSort.MOST_PLAYED,
                        PlaylistSort.RECENTLY_PLAYED,
                        PlaylistSort.OLDEST, PlaylistSort.LONGEST,
                        PlaylistSort.ALBUM, PlaylistSort.YEAR,
                        PlaylistSort.FAVOURITES_FIRST,
                    ).indexOf(playlistSort).coerceAtLeast(0),
                    topPadding = 8.dp,
                    bottomPadding = 8.dp,
                ) { chipModifier ->
                    // v4.35: Library sort parity, existing
                    // labels reused; CUSTOM stays first
                    // and remains the default.
                    val sortOptions = listOf(
                        PlaylistSort.CUSTOM to R.string.playlist_sort_custom,
                        PlaylistSort.TITLE to R.string.library_sort_title,
                        PlaylistSort.ARTIST to R.string.library_sort_artist,
                        PlaylistSort.NEWEST to R.string.library_sort_newest,
                        PlaylistSort.DURATION to R.string.playlist_sort_duration,
                        PlaylistSort.MOST_PLAYED to
                            R.string.library_sort_most_played,
                        PlaylistSort.RECENTLY_PLAYED to
                            R.string.library_sort_recently_played,
                        PlaylistSort.OLDEST to
                            R.string.library_sort_oldest,
                        PlaylistSort.LONGEST to
                            R.string.library_sort_longest,
                        PlaylistSort.ALBUM to
                            R.string.library_sort_album,
                        PlaylistSort.YEAR to
                            R.string.library_sort_year,
                        PlaylistSort.FAVOURITES_FIRST to
                            R.string.library_sort_favourites_first,
                    )
                    sortOptions.forEachIndexed {
                            index, (option, labelRes) ->
                        FilterChip(
                            selected = playlistSort == option,
                            onClick = { playlistSort = option },
                            label = { Text(stringResource(labelRes)) },
                            modifier = chipModifier(index),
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
                // Play label truth (v4.50 Enh1):
                // shuffle on/off and, while searching,
                // the filtered count — seen on the
                // button and spoken as its name.
                val playLabel = PlaylistPlayLabelPolicy.label(
                    shuffleEnabled = shuffleEnabled,
                    searchActive = searchQuery.isNotBlank(),
                    shownCount = filteredSongs.size,
                    totalCount = songs.size,
                )
                val playLabelText = when (playLabel.kind) {
                    PlaylistPlayLabelPolicy.Kind.SHUFFLE_ON ->
                        stringResource(
                            R.string
                                .v450c_playlist_play_shuffle_on,
                        )
                    PlaylistPlayLabelPolicy.Kind.SHUFFLE_OFF ->
                        stringResource(
                            R.string
                                .v450c_playlist_play_shuffle_off,
                        )
                    PlaylistPlayLabelPolicy.Kind
                        .SHUFFLE_ON_FILTERED ->
                        stringResource(
                            R.string
                                .v450c_playlist_play_shuffle_on_filtered,
                            playLabel.shownCount,
                            playLabel.totalCount,
                        )
                    PlaylistPlayLabelPolicy.Kind
                        .SHUFFLE_OFF_FILTERED ->
                        stringResource(
                            R.string
                                .v450c_playlist_play_shuffle_off_filtered,
                            playLabel.shownCount,
                            playLabel.totalCount,
                        )
                }
                Button(
                    // v4.35: Play queues exactly what the
                    // search shows, nothing hidden.
                    onClick = { onPlay(filteredSongs) },
                    enabled = filteredSongs.isNotEmpty(),
                    modifier = Modifier.weight(1f)
                        .semantics {
                            contentDescription = playLabelText
                        },
                ) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = playLabelText,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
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

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        m3uBusy = true
                        m3uExportLauncher.launch(
                            PlaylistM3u.exportFileName(library.name),
                        )
                    },
                    enabled = songs.isNotEmpty() && !m3uBusy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = stringResource(R.string.playlist_m3u_export),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                OutlinedButton(
                    onClick = {
                        m3uBusy = true
                        scope.launch {
                            try {
                            val shared = withContext(Dispatchers.IO) {
                                runCatching {
                                    val dir = File(
                                        context.cacheDir,
                                        "playlists",
                                    ).apply { mkdirs() }
                                    val file = File(
                                        dir,
                                        PlaylistM3u.exportFileName(library.name),
                                    )
                                    file.writeText(
                                        PlaylistM3u.format(
                                            library.name,
                                            sortedSongs,
                                        ),
                                    )
                                    FileProvider.getUriForFile(
                                        context,
                                        context.packageName + ".fileprovider",
                                        file,
                                    )
                                }.getOrNull()
                            }
                            if (shared == null) {
                                Toast.makeText(
                                    context,
                                    R.string.playlist_m3u_export_failed,
                                    Toast.LENGTH_SHORT,
                                ).show()
                            } else {
                                val intent = android.content.Intent(
                                    android.content.Intent.ACTION_SEND,
                                ).apply {
                                    type = "audio/x-mpegurl"
                                    putExtra(
                                        android.content.Intent.EXTRA_STREAM,
                                        shared,
                                    )
                                    putExtra(
                                        android.content.Intent.EXTRA_SUBJECT,
                                        library.name,
                                    )
                                    // Grant rides in ClipData too
                                    // (v3.00), like the song share:
                                    // the flag alone is dropped by
                                    // the chooser on some versions.
                                    clipData = android.content.ClipData
                                        .newUri(
                                            context.contentResolver,
                                            library.name,
                                            shared,
                                        )
                                    addFlags(
                                        android.content.Intent
                                            .FLAG_GRANT_READ_URI_PERMISSION,
                                    )
                                }
                                val opened = runCatching {
                                    context.startActivity(
                                        android.content.Intent
                                            .createChooser(
                                                intent,
                                                context.getString(
                                                    R.string
                                                        .playlist_m3u_share,
                                                ),
                                            ),
                                    )
                                }.isSuccess
                                if (!opened) {
                                    Toast.makeText(
                                        context,
                                        R.string.share_file_failed,
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            }
                            } finally {
                                m3uBusy = false
                            }
                        }
                    },
                    enabled = songs.isNotEmpty() && !m3uBusy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = stringResource(R.string.playlist_m3u_share),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                OutlinedButton(
                    onClick = {
                        m3uImportLauncher.launch(
                            arrayOf(
                                "audio/x-mpegurl",
                                "audio/mpegurl",
                                "application/vnd.apple.mpegurl",
                                "text/plain",
                                "*/*",
                            ),
                        )
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = stringResource(R.string.playlist_m3u_import),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (songs.isEmpty()) {
                EmptyState(
                    icon = Icons.Filled.QueueMusic,
                    text = stringResource(R.string.library_detail_empty),
                )
            } else if (filteredSongs.isEmpty()) {
                // v4.35: songs exist, the search matched
                // none — say so, with the way back.
                EmptyState(
                    icon = Icons.Filled.Search,
                    text = stringResource(
                        R.string.library_no_match,
                        searchQuery.trim(),
                    ),
                    actionLabel = stringResource(
                        R.string.content_clear_search,
                    ),
                    onAction = { searchQuery = "" },
                    live = true,
                )
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(filteredSongs, key = { it.id }, contentType = { "song" }) { song ->
                        SongRow(
                            song = song,
                            isCurrent = song.id == currentSongId,
                            // v4.35: tap queues the filtered
                            // list exactly as shown.
                            onTap = { onSongTap(song, filteredSongs) },
                            searchQuery = searchQuery,
                            onToggleFavourite = { onToggleFavourite(song) },
                            onDelete = { },
                            showDelete = false,
                            onRemoveFromLibrary = onRemoveFromLibrary,
                            onCustomArtwork = { songForArtwork = it },
                            isAiDownload = AiTagPolicy
                                .isAiDownload(song, aiTaggedKeys),
                            // Mixed identity (v4.50
                            // Core 10): pill + spoken
                            // section only when this
                            // playlist really mixes.
                            showSectionPill =
                                MixedSectionLabelPolicy
                                    .showSectionPill(
                                        filteredSongs.map {
                                            it.category
                                        },
                                    ),
                            onGoToArtist = onGoToArtist,
                        )
                    }
                }
            }
        }
    }

    if (showArtwork) {
        CustomArtworkDialog(
            title = library.name,
            currentArtworkPath = coverPaths.firstOrNull(),
            hasCustomArtwork = !library.customArtworkPath.isNullOrBlank(),
            onApply = onApplyLibraryArtwork,
            onDismiss = { showArtwork = false },
        )
    }

    songForArtwork?.let { song ->
        val liveSong = songs.firstOrNull { it.id == song.id }
            ?: allSongs.firstOrNull { it.id == song.id } ?: song
        CustomArtworkDialog(
            title = liveSong.title,
            currentArtworkPath = liveSong.effectiveArtworkPath(),
            hasCustomArtwork = !liveSong.customArtworkPath.isNullOrBlank(),
            onApply = { uri -> onApplySongArtwork(liveSong, uri) },
            onDismiss = { songForArtwork = null },
        )
    }

    if (showRename) {
        ResponsiveAlertDialog(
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
        ResponsiveAlertDialog(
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
    var pickerQuery by rememberSaveable { mutableStateOf("") }
    var pickerCategory by rememberSaveable {
        mutableStateOf<String?>(null)
    }
    val displayed = remember(
        available, pickerQuery, pickerCategory,
    ) {
        AddSongsPickerLogic.filter(
            available, pickerQuery, pickerCategory,
        )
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
        OutlinedTextField(
            value = pickerQuery,
            onValueChange = { pickerQuery = it },
            label = {
                Text(stringResource(R.string.search_field_hint))
            },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = pickerCategory == null,
                onClick = { pickerCategory = null },
                label = {
                    Text(
                        stringResource(
                            R.string.saved_search_all_categories,
                        ),
                    )
                },
            )
            com.offerpk.musicdownloader.data.ContentCategory
                .entries.forEach { category ->
                    FilterChip(
                        selected = pickerCategory == category.name,
                        onClick = {
                            pickerCategory = category.name
                        },
                        label = {
                            Text(
                                stringResource(category.labelRes),
                            )
                        },
                    )
                }
            Text(
                text = stringResource(
                    R.string.bulk_selected_count,
                    selectedIds.size,
                ),
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        if (displayed.isEmpty()) {
            EmptyState(
                icon = Icons.Filled.QueueMusic,
                text = stringResource(
                    if (available.isEmpty()) {
                        R.string.library_add_none_left
                    } else {
                        R.string.library_no_match
                    },
                    pickerQuery.trim(),
                ),
            )
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(displayed, key = { it.id }, contentType = { "pickerSong" }) { song ->
                    val selectLabel = stringResource(
                        R.string.a11y_select_item,
                        song.title,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            // One TalkBack stop (v3.99).
                            .toggleable(
                                value = song.id in selectedIds,
                                role = Role.Checkbox,
                                onValueChange = {
                                    onToggleSelect(song.id)
                                },
                            )
                            .semantics {
                                contentDescription = selectLabel
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = song.id in selectedIds,
                            onCheckedChange = null,
                        )
                        SongArtwork(
                            thumbnailPath = song.effectiveArtworkPath(),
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
                                text = displayArtist(
                                    song.uploader, stringResource(R.string.library_unknown_artist),
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                // Unknown section reads as
                                // unknown (v4.42), never Songs.
                                text = stringResource(
                                    com.offerpk.musicdownloader
                                        .data.ContentCategory
                                        .labelResOrUnknown(
                                            song.category,
                                        ),
                                ),
                                style = MaterialTheme.typography
                                    .labelMedium,
                                color = MaterialTheme.colorScheme
                                    .primary,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
    }
}

// M3U size cap lives in PlaylistM3u.MAX_CHARS (v3.91).
