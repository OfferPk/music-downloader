package com.offerpk.musicdownloader.ui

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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.download.DownloadState
import com.offerpk.musicdownloader.download.DownloadViewModel
import com.offerpk.musicdownloader.search.SearchFilters
import com.offerpk.musicdownloader.search.SearchResult
import com.offerpk.musicdownloader.search.SearchResultsPolicy
import com.offerpk.musicdownloader.search.SearchUiState
import com.offerpk.musicdownloader.search.SearchViewModel

/**
 * The second download route — separate from the Download tab, which
 * stays exactly as it is (paste a link → download). Here the user
 * searches by song name, listens to a preview first, and only then
 * downloads the songs they like.
 */
@Composable
fun SearchScreen(
    viewModel: SearchViewModel,
    downloadViewModel: DownloadViewModel,
    downloadedVideoIds: Set<String>,
    onPlayDownloaded: (String) -> Unit,
    /** Downloaded library, for offline matches + stored categories. */
    downloadedSongs: List<Song> = emptyList(),
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    val previewLoadingId by viewModel.previewLoadingId.collectAsState()
    val previewError by viewModel.previewError.collectAsState()
    val downloadState by downloadViewModel.state.collectAsState()
    val recentSearches by viewModel.recentSearches.collectAsState()

    var query by rememberSaveable { mutableStateOf("") }
    // Result filters, kept across rotation; "Clear filters" (and
    // the All chip) resets both at once.
    var filterCategoryName by rememberSaveable { mutableStateOf("") }
    var filterDownloadedOnly by rememberSaveable { mutableStateOf(false) }
    val filters = SearchFilters(
        category = ContentCategory.entries
            .firstOrNull { it.name == filterCategoryName },
        downloadedOnly = filterDownloadedOnly,
    )
    fun clearFilters() {
        filterCategoryName = ""
        filterDownloadedOnly = false
    }

    // Stored category per downloaded song: wins over the title
    // classifier for badges/filters (user may have moved it).
    val downloadedCategoryByVideoId = remember(downloadedSongs) {
        downloadedSongs.associate {
            it.videoId to ContentCategory.fromName(it.category)
        }
    }
    // Downloaded songs matching what is typed: shown while idle
    // and when the online search fails (offline), so a song the
    // user already has is always one tap away.
    val offlineMatches = remember(downloadedSongs, query) {
        SearchResultsPolicy.offlineDownloadedMatches(downloadedSongs, query)
    }

    fun runSearch() {
        if (query.isNotBlank()) viewModel.search(query)
    }

    Column(modifier = modifier.fillMaxSize()) {
        Text(
            text = stringResource(R.string.search_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier
                .padding(start = 16.dp, top = 16.dp, end = 16.dp)
                .semantics { heading() },
        )
        Text(
            text = stringResource(R.string.search_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, top = 4.dp, end = 16.dp),
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text(stringResource(R.string.search_field_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { runSearch() }),
                trailingIcon = if (query.isNotEmpty()) {
                    {
                        IconButton(onClick = {
                            query = ""
                            clearFilters()
                            viewModel.clearSearch()
                        }) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(
                                    R.string.search_clear_query,
                                ),
                            )
                        }
                    }
                } else {
                    null
                },
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = { runSearch() },
                enabled = query.isNotBlank() && state !is SearchUiState.Loading,
                modifier = Modifier.size(56.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = stringResource(R.string.search_button),
                )
            }
        }


        // Recent searches: one tap re-runs, Clear forgets them all.
        // Shown before a search (idle) so they never cover results.
        if (state is SearchUiState.Idle && recentSearches.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.search_recent),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { viewModel.clearRecentSearches() }) {
                    Text(stringResource(R.string.search_recent_clear))
                }
            }
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(recentSearches, key = { it.lowercase() }) { recent ->
                    AssistChip(
                        onClick = {
                            query = recent
                            viewModel.search(recent)
                        },
                        label = { Text(recent) },
                    )
                }
            }
        }

        // Result filters: All / Downloaded / Songs / Naat / Qawwali.
        // Tapping a selected chip turns it off; Clear filters (and
        // All) resets everything in one tap.
        if (state is SearchUiState.Results) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                item {
                    FilterChip(
                        selected = !filters.isActive,
                        onClick = { clearFilters() },
                        label = { Text(stringResource(R.string.search_filter_all)) },
                    )
                }
                item {
                    FilterChip(
                        selected = filterDownloadedOnly,
                        onClick = { filterDownloadedOnly = !filterDownloadedOnly },
                        label = {
                            Text(stringResource(R.string.search_filter_downloaded))
                        },
                    )
                }
                items(ContentCategory.entries.toList(), key = { it.name }) { category ->
                    FilterChip(
                        selected = filters.category == category,
                        onClick = {
                            filterCategoryName =
                                if (filters.category == category) {
                                    ""
                                } else {
                                    category.name
                                }
                        },
                        label = { Text(category.label) },
                    )
                }
                if (filters.isActive) {
                    item {
                        TextButton(onClick = { clearFilters() }) {
                            Text(stringResource(R.string.search_filter_clear))
                        }
                    }
                }
            }
        }

        // Download progress, shared with the Download tab (one download
        // at a time, whichever tab started it).
        when (val s = downloadState) {
            is DownloadState.Downloading -> Text(
                text = "${stringResource(R.string.search_downloading)} ${s.title} " +
                    "(${if (s.percent >= 0) "${s.percent.toInt()}%" else "…"})",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            is DownloadState.Done -> Text(
                text = "${stringResource(R.string.download_done)}\n${s.title}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            is DownloadState.Error -> Text(
                text = s.message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            else -> Unit
        }

        previewError?.let { message ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Filled.ErrorOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 8.dp),
                )
                TextButton(onClick = { viewModel.clearPreviewError() }) {
                    Text(stringResource(R.string.library_cancel))
                }
            }
        }

        when (val s = state) {
            SearchUiState.Idle -> {
                if (offlineMatches.isNotEmpty()) {
                    // Typed words already match downloaded songs:
                    // offer them offline without any search.
                    OfflineDownloadedList(
                        matches = offlineMatches,
                        onPlayDownloaded = onPlayDownloaded,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    EmptyState(
                        icon = Icons.Filled.Search,
                        text = stringResource(R.string.search_empty),
                    )
                }
            }
            SearchUiState.Loading -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = stringResource(R.string.search_loading),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            is SearchUiState.Results -> {
                // Results arrive de-duplicated from the ViewModel;
                // filters only narrow what is shown.
                val shown = SearchResultsPolicy.filter(
                    s.results, filters, downloadedCategoryByVideoId,
                )
                if (shown.isEmpty()) {
                    EmptyState(
                        icon = Icons.Filled.Search,
                        text = stringResource(R.string.search_filter_empty),
                        actionLabel = stringResource(R.string.search_filter_clear),
                        onAction = { clearFilters() },
                    )
                } else {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(shown, key = { it.videoId }) { result ->
                            val downloaded = result.videoId in downloadedVideoIds
                            SearchResultRow(
                                result = result,
                                isDownloaded = downloaded,
                                isDownloading =
                                    downloadState is DownloadState.Downloading ||
                                        downloadState is DownloadState.FetchingInfo,
                                isPreviewLoading = previewLoadingId == result.videoId,
                                onTap = {
                                    if (downloaded) {
                                        onPlayDownloaded(result.videoId)
                                    } else {
                                        viewModel.preview(result)
                                    }
                                },
                                onPreview = { viewModel.preview(result) },
                                onDownload = {
                                    downloadViewModel.download(result.watchUrl)
                                },
                                // Category badge: which isolated
                                // library (Songs / Naat / Qawwali)
                                // this belongs to — the stored
                                // category when downloaded, else
                                // classified from the title.
                                badges = buildList {
                                    if (downloaded) {
                                        add(
                                            stringResource(
                                                R.string.discover_badge_downloaded,
                                            ),
                                        )
                                    }
                                    add(
                                        (
                                            downloadedCategoryByVideoId[result.videoId]
                                                ?: SearchResultsPolicy
                                                    .categoryOf(result)
                                            ).label,
                                    )
                                },
                            )
                        }
                    }
                }
            }
            is SearchUiState.Error -> {
                if (offlineMatches.isNotEmpty()) {
                    // Online search failed (often: no internet),
                    // but downloaded matches still play offline.
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = s.message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { runSearch() }) {
                                Text(stringResource(R.string.search_retry))
                            }
                        }
                        OfflineDownloadedList(
                            matches = offlineMatches,
                            onPlayDownloaded = onPlayDownloaded,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                } else {
                    EmptyState(
                        icon = Icons.Filled.ErrorOutline,
                        text = s.message,
                        actionLabel = stringResource(R.string.search_retry),
                        onAction = { runSearch() },
                    )
                }
            }
        }
    }
}

/**
 * Downloaded songs matching the typed words, playable with no
 * connection. Rows reuse [SearchResultRow] in its downloaded
 * form (checkmark, tap plays the local file), badged with the
 * stored category.
 */
@Composable
private fun OfflineDownloadedList(
    matches: List<Song>,
    onPlayDownloaded: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(modifier = modifier) {
        item {
            Text(
                text = stringResource(R.string.search_offline_downloaded),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(
                    start = 16.dp, top = 12.dp, end = 16.dp, bottom = 4.dp,
                ),
            )
        }
        items(matches, key = { it.videoId }) { song ->
            SearchResultRow(
                result = SearchResult(
                    videoId = song.videoId,
                    title = song.title,
                    artist = song.uploader,
                    durationSec = song.durationSec,
                    thumbnailUrl = null,
                ),
                isDownloaded = true,
                isDownloading = false,
                isPreviewLoading = false,
                onTap = { onPlayDownloaded(song.videoId) },
                onPreview = { onPlayDownloaded(song.videoId) },
                onDownload = {},
                badges = listOf(
                    stringResource(R.string.discover_badge_downloaded),
                    ContentCategory.fromName(song.category).label,
                ),
            )
        }
    }
}
