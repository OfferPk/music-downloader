package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.ai.AiTagPolicy
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.SmartFavouriteRule
import com.offerpk.musicdownloader.data.SmartPlaylist
import com.offerpk.musicdownloader.data.SmartPlaylistRuleSet
import com.offerpk.musicdownloader.data.SmartPlaylistRules
import com.offerpk.musicdownloader.data.SmartRuleMatch
import com.offerpk.musicdownloader.data.Song

/**
 * Smart playlists (v2.77) inside the Library Smart tab.
 *
 * Only the current section's smart playlists are listed, each
 * evaluated live from [songs] — a new download, favourite toggle,
 * metadata edit, play count or section move updates the list by
 * itself (auto-update). Play All and a track tap queue exactly
 * that smart playlist of that section, never another section.
 * Manual playlists are a separate store and are never read or
 * written here; deleting a smart playlist deletes only its rule.
 */
internal fun LazyListScope.smartPlaylistItems(
    aiTaggedKeys: Set<Pair<String, String>> = emptySet(),
    songs: List<Song>,
    section: ContentCategory,
    playlists: List<SmartPlaylist>,
    selectedId: String?,
    currentSongId: Long?,
    onSelect: (String?) -> Unit,
    onNew: () -> Unit,
    onEdit: (SmartPlaylist) -> Unit,
    onDelete: (SmartPlaylist) -> Unit,
    onPlayAll: (List<Song>) -> Unit,
    onSongTap: (Song, List<Song>, Boolean) -> Unit,
    onToggleFavourite: (Song) -> Unit,
    onDeleteSong: (Song) -> Unit,
    onAddToLibrary: (Song) -> Unit,
    onPlayNext: (Song) -> Unit,
    onAddToQueue: (Song) -> Unit,
    onTrim: (Song) -> Unit,
    onMoveCategory: (Song, ContentCategory) -> Unit,
    onCopyPublic: (Song) -> Unit = {},
    publicCopyRunning: Set<Long> = emptySet(),
    onCustomArtwork: (Song) -> Unit,
    onEditMetadata: (Song) -> Unit,
    /**
     * Go-To-Artist from the Song Info sheet (v4.34):
     * same optional shape SongRow takes; null hides that
     * button, so existing callers are untouched until
     * they pass their artist landing.
     */
    onGoToArtist: ((Song) -> Unit)? = null,
    /**
     * Smart tab search (v4.36), already debounced: filters
     * inside the selected smart playlist only, exactly as
     * the smart collections already do. Play All and a tap
     * on the selected playlist queue the filtered list as
     * shown; other playlists keep their full preview.
     */
    searchQuery: String = "",
    /** Library badge numbers for search + row badges. */
    libraryNumbers: Map<Long, Int> = emptyMap(),
    onClearSearch: () -> Unit = {},
) {
    item(key = "smart-playlists-header", contentType = "heading") {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(
                    R.string.smart_playlists_title,
                    stringResource(section.labelRes),
                ),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.smart_playlists_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = onNew) {
                Text(stringResource(R.string.smart_playlist_new))
            }
        }
    }
    if (playlists.isEmpty()) {
        item(key = "smart-playlists-empty", contentType = "empty") {
            Text(
                text = stringResource(
                    R.string.smart_playlists_empty,
                    stringResource(section.labelRes),
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(
                    horizontal = 16.dp,
                    vertical = 8.dp,
                ),
            )
        }
    }
    // Selected preview + search filter (v4.36): computed
    // once here so the selected card's Play All, the
    // filtered/total line and the rows below all describe
    // the same list. filterByQuery keeps the playlist's
    // own order and matches badge numbers section-scoped,
    // exactly like the smart collections.
    val selected = playlists.firstOrNull { it.id == selectedId }
    val selectedPreview = selected?.let {
        SmartPlaylistRules.preview(songs, it.rules)
    }
    val filteredSelected = selectedPreview?.let { preview ->
        LibraryListLogic.filterByQuery(
            preview.songs, searchQuery, libraryNumbers,
        )
    }.orEmpty()
    items(
        playlists,
        key = { "smart-playlist-${it.id}" },
        contentType = { "smartPlaylist" },
    ) { playlist ->
        val preview = remember(songs, playlist) {
            SmartPlaylistRules.preview(songs, playlist.rules)
        }
        val isSelectedPlaylist = playlist.id == selectedId
        // Play All queues what is shown (v4.36): the
        // filtered list for the selected playlist while a
        // search is active, the full preview otherwise.
        val playSongs = if (isSelectedPlaylist &&
            searchQuery.isNotBlank()
        ) {
            filteredSelected
        } else {
            preview.songs
        }
        SmartPlaylistCard(
            playlist = playlist,
            section = section,
            trackCount = preview.count,
            totalDurationSec = preview.totalDurationSec,
            isSelected = isSelectedPlaylist,
            onSelect = {
                onSelect(
                    if (playlist.id == selectedId) null else playlist.id,
                )
            },
            onPlayAll = { onPlayAll(playSongs) },
            playCount = playSongs.size,
            onEdit = { onEdit(playlist) },
            onDelete = { onDelete(playlist) },
        )
    }
    if (selected != null && selectedPreview != null) {
        val preview = selectedPreview
        item(
            key = "smart-playlist-selected-title",
            contentType = "heading",
        ) {
            Column {
                Text(
                    text = selected.name,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier
                        .padding(
                            start = 16.dp, top = 12.dp,
                            end = 16.dp,
                        )
                        .semantics { heading() },
                )
                if (searchQuery.isNotBlank()) {
                    // Filtered of total, honestly (v4.36),
                    // same line the smart collections use.
                    Text(
                        text = stringResource(
                            R.string.playlist_search_count,
                            filteredSelected.size,
                            preview.songs.size,
                            formatTotalDuration(
                                filteredSelected.sumOf {
                                    it.durationSec
                                        .coerceAtLeast(0L)
                                },
                            ),
                        ),
                        style =
                        MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                        modifier = Modifier.padding(
                            start = 16.dp, end = 16.dp,
                            top = 4.dp,
                        ),
                    )
                }
            }
        }
        if (preview.songs.isNotEmpty() &&
            filteredSelected.isEmpty()
        ) {
            // Search matched none (v4.36): not the
            // playlist's own empty text, and clearing the
            // search brings the full preview back.
            item(
                key = "smart-playlist-search-empty",
                contentType = "empty",
            ) {
                Column(
                    modifier = Modifier.padding(
                        horizontal = 16.dp, vertical = 12.dp,
                    ),
                ) {
                    Text(
                        text = stringResource(
                            R.string.library_no_match,
                            searchQuery.trim(),
                        ),
                        style =
                        MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                    TextButton(onClick = onClearSearch) {
                        Text(
                            stringResource(
                                R.string.content_clear_search,
                            ),
                        )
                    }
                }
            }
        } else if (preview.songs.isEmpty()) {
            item(
                key = "smart-playlist-selected-empty",
                contentType = "empty",
            ) {
                Text(
                    text = stringResource(
                        R.string.smart_playlist_no_matches,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(
                        horizontal = 16.dp,
                        vertical = 12.dp,
                    ),
                )
            }
        } else {
            items(
                filteredSelected,
                key = { "smart-playlist-song-${it.id}" },
                contentType = { "song" },
            ) { song ->
                SongRow(
                    song = song,
                    isCurrent = song.id == currentSongId,
                    // Intentional list: queue this smart
                    // playlist only, from this track — one
                    // section, always; while searching, the
                    // filtered list exactly as shown (v4.36).
                    onTap = {
                        onSongTap(song, filteredSelected, true)
                    },
                    onToggleFavourite = { onToggleFavourite(song) },
                    onDelete = { onDeleteSong(song) },
                    onAddToLibrary = onAddToLibrary,
                    onPlayNext = onPlayNext,
                    onAddToQueue = onAddToQueue,
                    onTrim = onTrim,
                    onMoveCategory = onMoveCategory,
                    onCopyPublic = onCopyPublic,
                    copyPublicRunning = song.id in publicCopyRunning,
                    onCustomArtwork = onCustomArtwork,
                    onEditMetadata = onEditMetadata,
                    isAiDownload = AiTagPolicy.isAiDownload(
                        song, aiTaggedKeys,
                    ),
                    onGoToArtist = onGoToArtist,
                    // Same badge number + match highlight
                    // as every other Library list (v4.36).
                    libraryNumber = libraryNumbers[song.id],
                    searchQuery = searchQuery,
                )
            }
        }
    }
}

/** One smart playlist: name, rule summary, live count, actions. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SmartPlaylistCard(
    playlist: SmartPlaylist,
    section: ContentCategory,
    trackCount: Int,
    totalDurationSec: Long,
    isSelected: Boolean,
    onSelect: () -> Unit,
    onPlayAll: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    /**
     * Songs Play All would really queue (v4.36): the
     * filtered count for the selected playlist while
     * searching, else the full count. Null = trackCount.
     */
    playCount: Int? = null,
) {
    val playAllDescription = stringResource(
        R.string.smart_play_all_desc,
        playlist.name,
        stringResource(section.labelRes),
    )
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .semantics { selected = isSelected }
            .clickable(role = Role.Button, onClick = onSelect),
    ) {
        Column(
            modifier = Modifier.padding(
                horizontal = 16.dp,
                vertical = 12.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = playlist.name,
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = smartRuleSummary(playlist.rules),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(
                    R.string.smart_collection_meta,
                    trackCount,
                    formatTotalDuration(totalDurationSec),
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // FlowRow (v4.14): 360dp Urdu labels wrap
            // instead of squeezing Delete off the card.
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Button(
                    onClick = onPlayAll,
                    enabled = (playCount ?: trackCount) > 0,
                    modifier = Modifier.semantics {
                        contentDescription = playAllDescription
                    },
                ) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = null,
                    )
                    Text(
                        text = stringResource(R.string.library_play_all),
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
                TextButton(onClick = onEdit) {
                    Text(stringResource(R.string.smart_playlist_edit))
                }
                TextButton(onClick = onDelete) {
                    Text(stringResource(R.string.smart_playlist_delete))
                }
            }
        }
    }
}

/** Short human summary of the set rules, for the card. */
@Composable
private fun smartRuleSummary(rules: SmartPlaylistRuleSet): String {
    val parts = mutableListOf<String>()
    parts += stringResource(rules.category.labelRes)
    if (rules.artistContains.isNotBlank()) {
        parts += stringResource(
            R.string.smart_rule_artist_summary,
            rules.artistContains,
        )
    }
    if (rules.albumContains.isNotBlank()) {
        parts += stringResource(
            R.string.smart_rule_album_summary,
            rules.albumContains,
        )
    }
    if (rules.genreContains.isNotBlank()) {
        parts += stringResource(
            R.string.smart_rule_genre_summary,
            rules.genreContains,
        )
    }
    if (rules.yearFrom != null || rules.yearTo != null) {
        parts += stringResource(
            R.string.smart_rule_year_summary,
            rules.yearFrom?.toString() ?: "…",
            rules.yearTo?.toString() ?: "…",
        )
    }
    when (rules.favourite) {
        SmartFavouriteRule.ANY -> Unit
        SmartFavouriteRule.FAVOURITES_ONLY -> parts += stringResource(
            R.string.smart_rule_favourites_only,
        )
        SmartFavouriteRule.NOT_FAVOURITE -> parts += stringResource(
            R.string.smart_rule_not_favourite,
        )
    }
    if (rules.minPlayCount != null || rules.maxPlayCount != null) {
        parts += stringResource(
            R.string.smart_rule_plays_summary,
            rules.minPlayCount?.toString() ?: "0",
            rules.maxPlayCount?.toString() ?: "∞",
        )
    }
    rules.maxDurationSec?.let { sec ->
        parts += stringResource(
            R.string.smart_rule_max_duration_summary,
            (sec + 59) / 60,
        )
    }
    rules.addedWithinDays?.let { days ->
        parts += stringResource(
            R.string.smart_rule_added_within_summary, days,
        )
    }
    rules.notPlayedWithinDays?.let { days ->
        parts += stringResource(
            R.string.smart_rule_not_played_summary, days,
        )
    }
    val joined = parts.joinToString(" • ")
    return if (rules.match == SmartRuleMatch.ANY) {
        stringResource(R.string.smart_rule_any_summary, joined)
    } else {
        joined
    }
}

/**
 * Create/edit one smart playlist. Every field is optional except
 * the name and at least one rule; the preview count and first
 * matches update live as the rules change, before anything is
 * saved. Saving stores only the rule — no song is copied, moved
 * or deleted, and manual playlists are untouched.
 */
@Composable
internal fun SmartPlaylistEditorDialog(
    initial: SmartPlaylist?,
    defaultCategory: ContentCategory,
    songs: List<Song>,
    onSave: (SmartPlaylist) -> Unit,
    onDismiss: () -> Unit,
) {
    val start = initial?.rules
        ?: SmartPlaylistRuleSet(category = defaultCategory)
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var category by remember { mutableStateOf(start.category) }
    var match by remember { mutableStateOf(start.match) }
    var artist by remember { mutableStateOf(start.artistContains) }
    var album by remember { mutableStateOf(start.albumContains) }
    var genre by remember { mutableStateOf(start.genreContains) }
    var yearFrom by remember {
        mutableStateOf(start.yearFrom?.toString() ?: "")
    }
    var yearTo by remember {
        mutableStateOf(start.yearTo?.toString() ?: "")
    }
    var favourite by remember { mutableStateOf(start.favourite) }
    var minPlays by remember {
        mutableStateOf(start.minPlayCount?.toString() ?: "")
    }
    var maxPlays by remember {
        mutableStateOf(start.maxPlayCount?.toString() ?: "")
    }
    // v4.32 fields; duration is entered in minutes.
    var maxDurationMin by remember {
        mutableStateOf(
            start.maxDurationSec?.let { (it + 59) / 60 }
                ?.toString() ?: "",
        )
    }
    var addedWithinDays by remember {
        mutableStateOf(start.addedWithinDays?.toString() ?: "")
    }
    var notPlayedWithinDays by remember {
        mutableStateOf(
            start.notPlayedWithinDays?.toString() ?: "",
        )
    }

    fun parseNumber(text: String): Int? =
        text.trim().takeIf { it.isNotEmpty() }
            ?.let { LibrarySearchText.parseLocalizedInt(it) }

    val numbersValid = listOf(
        yearFrom, yearTo, minPlays, maxPlays,
        maxDurationMin, addedWithinDays, notPlayedWithinDays,
    )
        .all {
            it.isBlank() ||
                LibrarySearchText.parseLocalizedInt(it.trim()) != null
        }
    val rules = SmartPlaylistRules.sanitize(
        SmartPlaylistRuleSet(
            category = category,
            match = match,
            artistContains = artist,
            albumContains = album,
            genreContains = genre,
            yearFrom = parseNumber(yearFrom),
            yearTo = parseNumber(yearTo),
            favourite = favourite,
            minPlayCount = parseNumber(minPlays),
            maxPlayCount = parseNumber(maxPlays),
            maxDurationSec = parseNumber(maxDurationMin)
                ?.takeIf { it > 0 }?.times(60),
            addedWithinDays = parseNumber(addedWithinDays),
            notPlayedWithinDays =
                parseNumber(notPlayedWithinDays),
        ),
    )
    val preview = remember(songs, rules) {
        SmartPlaylistRules.preview(songs, rules)
    }
    val canSave = name.isNotBlank() && rules.hasAnyRule && numbersValid

    ResponsiveAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (initial == null) {
                        R.string.smart_playlist_new_title
                    } else {
                        R.string.smart_playlist_edit_title
                    },
                ),
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(
                    rememberScrollState(),
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = {
                        Text(
                            stringResource(
                                R.string.smart_playlist_name_hint,
                            ),
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = stringResource(
                        R.string.smart_rule_category,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(
                    modifier = Modifier.horizontalScroll(
                        rememberScrollState(),
                    ),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ContentCategory.entries.forEach { entry ->
                        FilterChip(
                            selected = category == entry,
                            onClick = { category = entry },
                            label = { Text(stringResource(entry.labelRes)) },
                        )
                    }
                }
                Text(
                    text = stringResource(
                        R.string.smart_rule_category_note,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.horizontalScroll(
                        rememberScrollState(),
                    ),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = match == SmartRuleMatch.ALL,
                        onClick = { match = SmartRuleMatch.ALL },
                        label = {
                            Text(
                                stringResource(
                                    R.string.smart_rule_match_all,
                                ),
                            )
                        },
                    )
                    FilterChip(
                        selected = match == SmartRuleMatch.ANY,
                        onClick = { match = SmartRuleMatch.ANY },
                        label = {
                            Text(
                                stringResource(
                                    R.string.smart_rule_match_any,
                                ),
                            )
                        },
                    )
                }
                OutlinedTextField(
                    value = artist,
                    onValueChange = { artist = it },
                    label = {
                        Text(
                            stringResource(R.string.smart_rule_artist),
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = album,
                    onValueChange = { album = it },
                    label = {
                        Text(stringResource(R.string.smart_rule_album))
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = genre,
                    onValueChange = { genre = it },
                    label = {
                        Text(stringResource(R.string.smart_rule_genre))
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = yearFrom,
                        onValueChange = { yearFrom = it },
                        label = {
                            Text(
                                stringResource(
                                    R.string.smart_rule_year_from,
                                ),
                            )
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = yearTo,
                        onValueChange = { yearTo = it },
                        label = {
                            Text(
                                stringResource(
                                    R.string.smart_rule_year_to,
                                ),
                            )
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.horizontalScroll(
                        rememberScrollState(),
                    ),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected =
                            favourite == SmartFavouriteRule.ANY,
                        onClick = {
                            favourite = SmartFavouriteRule.ANY
                        },
                        label = {
                            Text(
                                stringResource(
                                    R.string.smart_rule_favourite_any,
                                ),
                            )
                        },
                    )
                    FilterChip(
                        selected = favourite ==
                            SmartFavouriteRule.FAVOURITES_ONLY,
                        onClick = {
                            favourite =
                                SmartFavouriteRule.FAVOURITES_ONLY
                        },
                        label = {
                            Text(
                                stringResource(
                                    R.string.smart_rule_favourites_only,
                                ),
                            )
                        },
                    )
                    FilterChip(
                        selected = favourite ==
                            SmartFavouriteRule.NOT_FAVOURITE,
                        onClick = {
                            favourite =
                                SmartFavouriteRule.NOT_FAVOURITE
                        },
                        label = {
                            Text(
                                stringResource(
                                    R.string.smart_rule_not_favourite,
                                ),
                            )
                        },
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = minPlays,
                        onValueChange = { minPlays = it },
                        label = {
                            Text(
                                stringResource(
                                    R.string.smart_rule_min_plays,
                                ),
                            )
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = maxPlays,
                        onValueChange = { maxPlays = it },
                        label = {
                            Text(
                                stringResource(
                                    R.string.smart_rule_max_plays,
                                ),
                            )
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = maxDurationMin,
                        onValueChange = { maxDurationMin = it },
                        label = {
                            Text(
                                stringResource(
                                    R.string
                                        .smart_rule_max_duration_min,
                                ),
                            )
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = addedWithinDays,
                        onValueChange = { addedWithinDays = it },
                        label = {
                            Text(
                                stringResource(
                                    R.string
                                        .smart_rule_added_within_days,
                                ),
                            )
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                }
                OutlinedTextField(
                    value = notPlayedWithinDays,
                    onValueChange = { notPlayedWithinDays = it },
                    label = {
                        Text(
                            stringResource(
                                R.string
                                    .smart_rule_not_played_days,
                            ),
                        )
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!numbersValid) {
                    Text(
                        text = stringResource(
                            R.string.smart_rule_numbers_invalid,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (!rules.hasAnyRule) {
                    Text(
                        text = stringResource(
                            R.string.smart_rule_need_one,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
                Text(
                    text = stringResource(
                        R.string.smart_rule_preview,
                        preview.count,
                        formatTotalDuration(preview.totalDurationSec),
                        stringResource(category.labelRes),
                    ),
                    style = MaterialTheme.typography.bodyLarge,
                )
                preview.songs.take(5).forEach { song ->
                    Text(
                        text = "• ${song.title} — " +
                        displayArtist(song.uploader, stringResource(R.string.library_unknown_artist)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
                if (preview.count > 5) {
                    Text(
                        text = stringResource(
                            R.string.smart_rule_preview_more,
                            preview.count - 5,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val now = System.currentTimeMillis()
                    onSave(
                        SmartPlaylist(
                            id = initial?.id
                                ?: SmartPlaylistRules.newId(now, name),
                            name = name,
                            rules = rules,
                            createdAtMs = initial?.createdAtMs ?: now,
                            updatedAtMs = now,
                        ),
                    )
                },
                enabled = canSave,
            ) {
                Text(stringResource(R.string.smart_playlist_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.library_cancel))
            }
        },
    )
}
