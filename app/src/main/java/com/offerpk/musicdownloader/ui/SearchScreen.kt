package com.offerpk.musicdownloader.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.EffectiveAppLanguage
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ContentCategoryClassifier
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.download.DownloadState
import com.offerpk.musicdownloader.download.downloadStateShowsSpinnerFor
import com.offerpk.musicdownloader.download.trackVideoId
import com.offerpk.musicdownloader.download.DownloadViewModel
import com.offerpk.musicdownloader.search.SavedSearch
import com.offerpk.musicdownloader.search.SavedSearchKind
import com.offerpk.musicdownloader.search.SavedSearchPlanner
import com.offerpk.musicdownloader.search.SearchFilters
import com.offerpk.musicdownloader.search.SearchQuery
import com.offerpk.musicdownloader.search.SearchResult
import com.offerpk.musicdownloader.search.SearchResultsPolicy
import com.offerpk.musicdownloader.search.SearchUiState
import com.offerpk.musicdownloader.search.SearchViewModel
import java.text.DateFormat
import java.util.Date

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
    onPlayDownloaded: (String, ContentCategory) -> Unit,
    /** Downloaded library, for offline matches + stored categories. */
    downloadedSongs: List<Song> = emptyList(),
    /**
     * AI tag keys (v4.50 Core 9): the shared
     * AiTagPolicy answer, so an AI download is
     * badged in Search too — offline rows and the
     * downloaded copy of an online result alike.
     */
    aiTaggedKeys: Set<Pair<String, String>> = emptySet(),
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val previewLoadingId by viewModel.previewLoadingId.collectAsStateWithLifecycle()
    val previewError by viewModel.previewError.collectAsStateWithLifecycle()
    val downloadState by downloadViewModel.state.collectAsStateWithLifecycle()
    val recentSearches by viewModel.recentSearches.collectAsStateWithLifecycle()
    val savedSearches by viewModel.savedSearches.collectAsStateWithLifecycle()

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
    // Scroll restore (v4.03): back from Preview keeps place;
    // new query/filter starts at top via saver inputs.
    val resultsListState = rememberSaveable(
        query, filterCategoryName, filterDownloadedOnly,
        saver = LazyListState.Saver,
    ) { LazyListState() }
    val chipsListState = rememberSaveable(
        saver = LazyListState.Saver,
    ) { LazyListState() }
    val cachedListState = rememberSaveable(
        query, saver = LazyListState.Saver,
    ) { LazyListState() }

    // v4.32 search sort; VIEWS default = old behaviour.
    var searchSortName by rememberSaveable {
        mutableStateOf(
            com.offerpk.musicdownloader.search
                .SearchResultStats.SearchSort.VIEWS.name,
        )
    }
    val searchSort = com.offerpk.musicdownloader.search
        .SearchResultStats.SearchSort.entries
        .firstOrNull { it.name == searchSortName }
        ?: com.offerpk.musicdownloader.search
            .SearchResultStats.SearchSort.VIEWS

    // Frozen result order (v4.44): the order first painted
    // for one search run + sort choice stays put while
    // stats batches fill numbers in. Only a new search
    // (fresh generation) or a sort-chip tap re-sorts.
    // Saved across rotation so turning the phone does not
    // shuffle the list either.
    var frozenOrderKey by rememberSaveable { mutableStateOf("") }
    var frozenOrderIds by rememberSaveable {
        mutableStateOf<List<String>>(emptyList())
    }
    val resultsNow = state as? SearchUiState.Results
    val freezeKey = resultsNow?.let {
        it.generation.toString() + ":" + searchSort.name
    }
    LaunchedEffect(freezeKey) {
        val key = freezeKey ?: return@LaunchedEffect
        if (frozenOrderKey == key) return@LaunchedEffect
        val current = state as? SearchUiState.Results
            ?: return@LaunchedEffect
        frozenOrderIds = com.offerpk.musicdownloader.search
            .SearchResultStats.sorted(current.results, searchSort)
            .map { it.videoId }
        frozenOrderKey = key
    }

    fun clearFilters() {
        filterCategoryName = ""
        filterDownloadedOnly = false
    }

    // Stored category per downloaded song: wins over the title
    // classifier for badges/filters (user may have moved it).
    val downloadedCategoriesByVideoId = remember(downloadedSongs) {
        SearchResultsPolicy.downloadedCategories(downloadedSongs)
    }
    // Proven-AI exact pairs (v4.50 Core 9) for the
    // downloaded-copy badge on result rows.
    val aiDownloadedPairs = remember(
        downloadedSongs, aiTaggedKeys,
    ) {
        com.offerpk.musicdownloader.ai.AiTagPolicy
            .aiPairs(downloadedSongs, aiTaggedKeys)
    }
    // The one normalized query (v4.41) for button
    // state, saving and running the search.
    val normalizedQuery = remember(query) {
        SearchQuery.normalize(query)
    }
    // Offline matches wait for a short typing pause
    // (v4.41), like Library search; clearing applies
    // at once so stale matches never linger.
    var debouncedQuery by remember { mutableStateOf(query) }
    LaunchedEffect(query) {
        if (query.isEmpty()) {
            debouncedQuery = ""
        } else {
            kotlinx.coroutines.delay(250L)
            debouncedQuery = query
        }
    }
    // Downloaded songs matching what is typed: shown while idle
    // and when the online search fails (offline), so a song the
    // user already has is always one tap away. The index is
    // folded once per library change (v4.41); only the
    // debounced query re-runs the filter.
    val offlineIndex = remember(downloadedSongs) {
        LibrarySearchText.indexSongs(downloadedSongs)
    }
    // Library badge numbers over the full library
    // (v4.53 Enh3), the same numbering Library rows
    // wear, so a numeric offline query finds the
    // badge row on top with its true section label.
    val offlineNumbersBySongId = remember(downloadedSongs) {
        LibraryListLogic.numbersBySongId(downloadedSongs)
    }
    var offlineLimit by rememberSaveable(query) {
        mutableStateOf(20)
    }
    val offlinePage = remember(
        offlineIndex, debouncedQuery, offlineLimit,
        filters.category, offlineNumbersBySongId,
    ) {
        SearchResultsPolicy.offlineDownloadedMatchesPage(
            offlineIndex, debouncedQuery, offlineLimit,
            filters.category, offlineNumbersBySongId,
        )
    }
    val offlineMatches = offlinePage.first

    BackHandler(
        enabled = state !is SearchUiState.Idle ||
            query.isNotEmpty() || filters.isActive,
    ) {
        if (filters.isActive) {
            clearFilters()
        } else if (state !is SearchUiState.Idle) {
            viewModel.clearSearch()
        } else {
            query = ""
        }
    }

    fun runSearch() {
        // Loading guard (v4.41): keyboard Search and
        // every retry/re-run button share this gate
        // with the (disabled-while-loading) search
        // button; the ViewModel refuses re-entry too.
        if (state is SearchUiState.Loading) return
        if (normalizedQuery.isEmpty()) return
        // Field shows exactly what will be searched,
        // labelled and remembered.
        query = normalizedQuery
        viewModel.search(
            normalizedQuery, category = filters.category,
        )
    }

    // Saved-search dialogs (save / rename / delete). Delete asks
    // first and says plainly that only the saved entry goes.
    // Pre-download metadata preview (v4.63 slice B): the
    // download tap opens the preview first; nothing is
    // submitted until Save & Download in the dialog.
    var metadataPreview by remember {
        mutableStateOf<Pair<SearchResult, ContentCategory>?>(null)
    }
    var showSaveDialog by rememberSaveable { mutableStateOf(false) }
    var renameTargetId by rememberSaveable { mutableStateOf("") }
    var deleteTargetId by rememberSaveable { mutableStateOf("") }
    val renameTarget = savedSearches.firstOrNull { it.id == renameTargetId }
    val deleteTarget = savedSearches.firstOrNull { it.id == deleteTargetId }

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
                // Short floating label + full hint as the
                // placeholder (v3.51): the long hint as the
                // label was cut on the border at 360dp, where
                // the field is only ~264dp wide beside the
                // search button. Same pattern as Library.
                label = {
                    Text(
                        stringResource(R.string.search_field_label),
                        maxLines = 1,
                    )
                },
                placeholder = {
                    Text(
                        stringResource(R.string.search_field_hint),
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style
                            .TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = null,
                    )
                },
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
            // FilledIconButton (v4.42): a regular Button's
            // content padding clipped the icon at 56dp;
            // the icon button centres it whole. Same
            // localized name, same disabled-while-loading.
            FilledIconButton(
                onClick = { runSearch() },
                enabled = normalizedQuery.isNotEmpty() &&
                    state !is SearchUiState.Loading,
                modifier = Modifier.size(56.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = stringResource(R.string.search_button),
                )
            }
        }


        // Save this search (words + category) on this phone only.
        if (normalizedQuery.isNotEmpty() &&
            state !is SearchUiState.Loading
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = { showSaveDialog = true }) {
                    Icon(
                        imageVector = Icons.Filled.Bookmark,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = stringResource(R.string.saved_search_save),
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            }
        }
        metadataPreview?.let { (result, section) ->
            SongsMetadataPreviewDialog(
                result = result,
                initialSection = section,
                onSaveAndDownload = { edit ->
                    downloadViewModel.downloadWithMetadata(
                        result.watchUrl, edit,
                    )
                },
                onDismiss = { metadataPreview = null },
            )
        }
        if (showSaveDialog) {
            SaveSearchDialog(
                initialName = normalizedQuery,
                initialCategory = filters.category,
                onDismiss = { showSaveDialog = false },
                onSave = { name, category ->
                    viewModel.saveSearch(normalizedQuery, category, name)
                    showSaveDialog = false
                },
            )
        }
        renameTarget?.let { target ->
            RenameSavedSearchDialog(
                saved = target,
                onDismiss = { renameTargetId = "" },
                onRename = { newName ->
                    viewModel.renameSavedSearch(target.id, newName)
                    renameTargetId = ""
                },
            )
        }
        deleteTarget?.let { target ->
            AlertDialog(
                onDismissRequest = { deleteTargetId = "" },
                title = {
                    Text(stringResource(R.string.saved_search_delete_title))
                },
                text = {
                    Text(
                        stringResource(
                            R.string.saved_search_delete_body, target.name,
                        ),
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        viewModel.deleteSavedSearch(target.id)
                        deleteTargetId = ""
                    }) {
                        Text(stringResource(R.string.library_delete_confirm))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { deleteTargetId = "" }) {
                        Text(stringResource(R.string.library_cancel))
                    }
                },
            )
        }

        // Recent searches: one tap re-runs, Clear forgets them all.
        // Shown before a search (idle) so they never cover results.
        if (state is SearchUiState.Idle && query.isBlank() && recentSearches.isNotEmpty()) {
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
                state = chipsListState,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(
                    recentSearches,
                    // v4.26: same query in two sections
                    // is two chips, never a duplicate key.
                    key = {
                        it.query.lowercase() + "|" +
                            (it.category?.name ?: "")
                    },
                ) { entry ->
                    // v4.25: the section this search ran
                    // under was saved with it — never
                    // re-guessed from the query words, so
                    // a singer named Mustafa keeps Songs
                    // and a Naat search stays Naat. Legacy
                    // entries without a saved section fall
                    // back to the old classifier guess.
                    val recent = entry.query
                    val recentCategory = entry.category
                        ?: ContentCategoryClassifier
                            .classify(recent)
                    // v4.27: Songs scope is named too, the
                    // filter chip agrees with the search,
                    // long chips ellipsise, and TalkBack
                    // hears the full query + section.
                    val recentLabel = "$recent • " +
                        stringResource(recentCategory.labelRes)
                    AssistChip(
                        onClick = {
                            query = recent
                            filterCategoryName =
                                recentCategory.name
                            viewModel.search(
                                recent,
                                category = recentCategory,
                            )
                        },
                        modifier = Modifier
                            .widthIn(max = 280.dp)
                            .semantics {
                                contentDescription = recentLabel
                            },
                        label = {
                            Text(
                                recentLabel,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }
        }

        // Saved searches + favourite artists: one tap re-runs with
        // the saved category restored; rename/delete touch only
        // the saved entry. Shown while idle, like recents.
        if (state is SearchUiState.Idle && query.isBlank() && savedSearches.isNotEmpty()) {
            SavedSearchesSection(
                savedSearches = savedSearches,
                onRerun = { saved ->
                    val plan = SavedSearchPlanner.rerunPlan(saved)
                    query = plan.query
                    filterCategoryName = plan.filters.category?.name ?: ""
                    filterDownloadedOnly = false
                    viewModel.search(
                        plan.query, plan.savedId,
                        plan.filters.category,
                    )
                },
                onRename = { renameTargetId = it.id },
                onDelete = { deleteTargetId = it.id },
            )
        }

        // Result filters: All / Downloaded / Songs / Naat / Qawwali.
        // Tapping a selected chip turns it off; Clear filters (and
        // All) resets everything in one tap. Selected chip
        // visible (v4.45): shared row, category selection wins
        // the scroll, then Downloaded, then All; manual scroll
        // is never fought.
        if (state is SearchUiState.Results) {
            val selectedFilterIndex = when {
                filters.category != null -> 2 +
                    ContentCategory.entries
                        .indexOf(filters.category)
                filterDownloadedOnly -> 1
                else -> 0
            }
            SelectedChipScrollRow(
                selectedIndex = selectedFilterIndex,
                topPadding = 4.dp,
                bottomPadding = 4.dp,
            ) { chipModifier ->
                FilterChip(
                    selected = !filters.isActive,
                    onClick = { clearFilters() },
                    label = {
                        Text(stringResource(R.string.search_filter_all))
                    },
                    modifier = chipModifier(0),
                )
                FilterChip(
                    selected = filterDownloadedOnly,
                    onClick = {
                        filterDownloadedOnly = !filterDownloadedOnly
                    },
                    label = {
                        Text(
                            stringResource(
                                R.string.search_filter_downloaded,
                            ),
                        )
                    },
                    modifier = chipModifier(1),
                )
                ContentCategory.entries.forEachIndexed {
                        index, category ->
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
                        label = {
                            Text(stringResource(category.labelRes))
                        },
                        modifier = chipModifier(2 + index),
                    )
                }
                if (filters.isActive) {
                    TextButton(
                        onClick = { clearFilters() },
                        modifier = chipModifier(
                            2 + ContentCategory.entries.size,
                        ),
                    ) {
                        Text(
                            stringResource(
                                R.string.search_filter_clear,
                            ),
                        )
                    }
                }
            }
        }

        // Sort chips (v4.32): original / views / newest /
        // shortest, unknown values always last. Selected
        // chip visible via the shared row (v4.45).
        if (state is SearchUiState.Results) {
            val sortChoices = com.offerpk.musicdownloader.search
                .SearchResultStats.SearchSort.entries.toList()
            SelectedChipScrollRow(
                selectedIndex = sortChoices.indexOf(searchSort)
                    .coerceAtLeast(0),
                topPadding = 4.dp,
                bottomPadding = 4.dp,
            ) { chipModifier ->
                sortChoices.forEachIndexed { index, choice ->
                    FilterChip(
                        selected = searchSort == choice,
                        onClick = {
                            searchSortName = choice.name
                        },
                        label = {
                            Text(
                                stringResource(
                                    when (choice) {
                                        com.offerpk
                                            .musicdownloader
                                            .search
                                            .SearchResultStats
                                            .SearchSort.ORIGINAL ->
                                            R.string
                                                .search_sort_original
                                        com.offerpk
                                            .musicdownloader
                                            .search
                                            .SearchResultStats
                                            .SearchSort.VIEWS ->
                                            R.string
                                                .search_sort_views
                                        com.offerpk
                                            .musicdownloader
                                            .search
                                            .SearchResultStats
                                            .SearchSort.NEWEST ->
                                            R.string
                                                .search_sort_newest
                                        com.offerpk
                                            .musicdownloader
                                            .search
                                            .SearchResultStats
                                            .SearchSort.SHORTEST ->
                                            R.string
                                                .search_sort_shortest
                                    },
                                ),
                            )
                        },
                        modifier = chipModifier(index),
                    )
                }
            }
        }

        // Download progress, shared with the Download tab (one download
        // at a time, whichever tab started it).
        // v4.10: Done/Error only for a track in these
        // results (or an unkeyed summary); another tab's
        // finished download never claims this screen.
        val bannerTrackIds =
            (state as? SearchUiState.Results)
                ?.results?.map { it.videoId }?.toSet()
                .orEmpty()
        when (val s = downloadState) {
            is DownloadState.Downloading -> DownloadProgressBar(
                title = "${stringResource(
                    R.string.search_downloading,
                )} ${s.title}",
                percent = s.percent,
                modifier = Modifier.padding(
                    horizontal = 16.dp, vertical = 8.dp,
                ),
            )
            is DownloadState.Done -> if (
                s.trackVideoId() == null ||
                s.trackVideoId() in bannerTrackIds
            ) Text(
                text = "${stringResource(R.string.download_done)}\n${s.title}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
            is DownloadState.Error -> if (
                s.trackVideoId() == null ||
                s.trackVideoId() in bannerTrackIds
            ) Text(
                text = s.message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .semantics { liveRegion = LiveRegionMode.Assertive },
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

        // TalkBack live status (v4.04): always composed,
        // visually 1dp so the screen layout does not move.
        val searchLiveText = when (val s = state) {
            SearchUiState.Loading ->
                stringResource(R.string.search_loading)
            is SearchUiState.Results -> stringResource(
                R.string.v404_search_results_count,
                SearchResultsPolicy.filter(
                    s.results, filters,
                    downloadedCategoriesByVideoId,
                ).size,
            )
            is SearchUiState.Error -> s.message
            SearchUiState.Idle -> ""
        }
        LiveStatusText(
            text = previewError ?: searchLiveText,
            assertive = previewError != null ||
                state is SearchUiState.Error,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 1.dp)
                .padding(horizontal = 16.dp),
        )

        when (val s = state) {
            SearchUiState.Idle -> {
                if (offlineMatches.isNotEmpty()) {
                    // Typed words already match downloaded songs:
                    // offer them offline without any search.
                    OfflineDownloadedList(
                        matches = offlineMatches,
                        total = offlinePage.second,
                        onShowMore = { offlineLimit += 20 },
                        onPlayDownloaded = onPlayDownloaded,
                        aiTaggedKeys = aiTaggedKeys,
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
                // v4.30: typed words moved on — say plainly
                // these are the previous query's results.
                if (SearchResultsPolicy.isStaleResults(
                        s.query, query,
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        verticalAlignment =
                            Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(
                                R.string.search_stale_results,
                                com.offerpk.musicdownloader.ui
                                    .LibrarySearchText
                                    .bidiIsolate(s.query),
                            ),
                            style = MaterialTheme.typography
                                .bodyMedium,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                                .semantics {
                                    liveRegion =
                                        LiveRegionMode.Polite
                                },
                        )
                        TextButton(
                            onClick = { runSearch() },
                            enabled = normalizedQuery.isNotEmpty() &&
                                state !is SearchUiState.Loading,
                        ) {
                            Text(
                                stringResource(
                                    R.string.search_button,
                                ),
                            )
                        }
                    }
                }
                // Results arrive de-duplicated from the ViewModel;
                // filters only narrow what is shown. The
                // first-paint order is frozen (v4.44):
                // stats merges update numbers in place,
                // and only a new search or sort chip —
                // a fresh freeze key — re-sorts.
                val ordered = if (
                    frozenOrderKey ==
                    s.generation.toString() + ":" + searchSort.name
                ) {
                    com.offerpk.musicdownloader.search
                        .SearchResultStats.applyFrozenOrder(
                            frozenOrderIds, s.results,
                        )
                } else {
                    null
                } ?: com.offerpk.musicdownloader.search
                    .SearchResultStats.sorted(s.results, searchSort)
                val shown = SearchResultsPolicy.filter(
                    ordered, filters,
                    downloadedCategoriesByVideoId,
                )
                if (shown.isEmpty()) {
                    EmptyState(
                        icon = Icons.Filled.Search,
                        text = stringResource(R.string.search_filter_empty),
                        actionLabel = stringResource(R.string.search_filter_clear),
                        onAction = { clearFilters() },
                        live = true,
                    )
                } else {
                    LazyColumn(state = resultsListState, modifier = Modifier.fillMaxSize()) {
                        items(shown, key = { it.videoId }) { result ->
                            val copyState =
                                SearchResultsPolicy
                                    .downloadedCopyState(
                                        result,
                                        downloadedCategoriesByVideoId,
                                        filters.category,
                                    )
                            val downloaded =
                                copyState.isExactDownloaded
                            val resultCategory =
                                copyState.actionCategory
                            Column {
                            SearchResultRow(
                                result = result,
                                showStats = true,
                                isDownloaded = downloaded,
                                isDownloading =
                                    downloadStateShowsSpinnerFor(
                                        downloadState, result.videoId,
                                    ),
                                isPreviewLoading = previewLoadingId == result.videoId,
                                onTap = {
                                    if (downloaded) {
                                        onPlayDownloaded(result.videoId, resultCategory)
                                    } else {
                                        viewModel.preview(result)
                                    }
                                },
                                onPreview = { viewModel.preview(result) },
                                onDownload = {
                                    // Metadata preview first
                                    // (v4.63 slice B), opening
                                    // in the category shown on
                                    // the row (v3.14): a Naat
                                    // result never lands in
                                    // Songs unless the user
                                    // moves it in the preview.
                                    metadataPreview =
                                        result to resultCategory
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
                                    if (downloaded &&
                                        (result.videoId to
                                            resultCategory.name) in
                                            aiDownloadedPairs
                                    ) {
                                        add(
                                            stringResource(
                                                R.string.ai_badge,
                                            ),
                                        )
                                    }
                                    copyState.ownedCategories
                                        .filter {
                                            it != resultCategory
                                        }
                                        .forEach { other ->
                                            add(
                                                stringResource(
                                                    R.string
                                                        .downloaded_in_other_category,
                                                    stringResource(
                                                        other.labelRes,
                                                    ),
                                                ),
                                            )
                                        }
                                    add(
                                        stringResource(
                                            resultCategory.labelRes,
                                        ),
                                    )
                                },
                            )
                            // Favourite this channel/artist under
                            // the result's own category, so Songs,
                            // Naat and Qawwali favourites stay apart.
                            val isFavourite = SavedSearchPlanner
                                .isFavouriteArtist(
                                    savedSearches, result.artist,
                                    resultCategory,
                                )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 72.dp, end = 8.dp),
                            ) {
                                TextButton(
                                    onClick = {
                                        viewModel.saveFavouriteArtist(
                                            result.artist, resultCategory,
                                        )
                                    },
                                    enabled = !isFavourite &&
                                        result.artist.isNotBlank(),
                                ) {
                                    Icon(
                                        imageVector = if (isFavourite) {
                                            Icons.Filled.Favorite
                                        } else {
                                            Icons.Filled.FavoriteBorder
                                        },
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Text(
                                        text = stringResource(
                                            if (isFavourite) {
                                                R.string
                                                    .saved_search_favourite_saved
                                            } else {
                                                R.string
                                                    .saved_search_favourite_artist
                                            },
                                            result.artist,
                                        ),
                                        modifier = Modifier.padding(start = 6.dp),
                                    )
                                }
                            }
                            }
                        }
                    }
                }
            }
            is SearchUiState.Error -> {
                // Offline / failed: show this saved search's
                // cached results, labelled with when they were
                // fetched, or say plainly there is no cache.
                val cachedSaved = SavedSearchPlanner.cachedFor(
                    savedSearches, normalizedQuery,
                    filters.category,
                )
                val cachedResults = cachedSaved?.let {
                    SavedSearchPlanner.offlineResults(
                        it, filters.category,
                        downloadedCategoriesByVideoId,
                    )
                } ?: emptyList()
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
                            total = offlinePage.second,
                            onShowMore = { offlineLimit += 20 },
                            onPlayDownloaded = onPlayDownloaded,
                            aiTaggedKeys = aiTaggedKeys,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                } else if (cachedSaved != null &&
                    cachedResults.isNotEmpty()
                ) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Text(
                            text = s.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(
                                horizontal = 16.dp, vertical = 4.dp,
                            ),
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.saved_search_offline_cached,
                                    savedTimestamp(
                                        cachedSaved.cachedAtMs ?: 0L,
                                    ),
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { runSearch() }) {
                                Text(stringResource(R.string.search_retry))
                            }
                        }
                        LazyColumn(state = cachedListState, modifier = Modifier.fillMaxSize()) {
                            items(cachedResults, key = { it.videoId }) { result ->
                                val copyState =
                                    SearchResultsPolicy
                                        .downloadedCopyState(
                                            result,
                                            downloadedCategoriesByVideoId,
                                            filters.category,
                                        )
                                val downloaded =
                                    copyState.isExactDownloaded
                                val resultCategory =
                                    copyState.actionCategory
                                SearchResultRow(
                                    result = result,
                                    showStats = true,
                                    isDownloaded = downloaded,
                                    isDownloading =
                                        downloadStateShowsSpinnerFor(
                                            downloadState,
                                            result.videoId,
                                        ),
                                    isPreviewLoading =
                                        previewLoadingId == result.videoId,
                                    onTap = {
                                        if (downloaded) {
                                            onPlayDownloaded(result.videoId, resultCategory)
                                        } else {
                                            viewModel.preview(result)
                                        }
                                    },
                                    onPreview = { viewModel.preview(result) },
                                    onDownload = {
                                        // Cached row: metadata
                                        // preview first (v4.63
                                        // slice B), opening in
                                        // the category on its
                                        // badge (v3.14).
                                        metadataPreview =
                                            result to resultCategory
                                    },
                                    badges = buildList {
                                        if (downloaded) {
                                            add(
                                                stringResource(
                                                    R.string
                                                        .discover_badge_downloaded,
                                                ),
                                            )
                                        }
                                        if (downloaded &&
                                            (result.videoId to
                                                resultCategory.name) in
                                                aiDownloadedPairs
                                        ) {
                                            add(
                                                stringResource(
                                                    R.string.ai_badge,
                                                ),
                                            )
                                        }
                                        copyState.ownedCategories
                                            .filter {
                                                it != resultCategory
                                            }
                                            .forEach { other ->
                                                add(
                                                    stringResource(
                                                        R.string
                                                            .downloaded_in_other_category,
                                                        stringResource(
                                                            other.labelRes,
                                                        ),
                                                    ),
                                                )
                                            }
                                        add(
                                            resultCategory.labelRes.let {
                                                    stringResource(it)
                                                },
                                        )
                                    },
                                )
                            }
                        }
                    }
                } else {
                    EmptyState(
                        icon = Icons.Filled.ErrorOutline,
                        text = s.message + "\n" + stringResource(
                            R.string.saved_search_offline_none,
                        ),
                        actionLabel = stringResource(R.string.search_retry),
                        onAction = { runSearch() },
                        live = true,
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
    total: Int,
    onShowMore: () -> Unit,
    onPlayDownloaded: (String, ContentCategory) -> Unit,
    aiTaggedKeys: Set<Pair<String, String>> = emptySet(),
    modifier: Modifier = Modifier,
) {
    LazyColumn(modifier = modifier) {
        item {
            Text(
                text = stringResource(
                    R.string.search_offline_count,
                    matches.size, total,
                ) + " • " + stringResource(
                    R.string.search_offline_downloaded,
                ),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(
                    start = 16.dp, top = 12.dp, end = 16.dp, bottom = 4.dp,
                ),
            )
        }
        items(matches, key = { it.id }) { song ->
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
                onTap = {
                    // v4.29: strict category only; the
                    // offline policy already excludes an
                    // unknown row, this is defence in depth
                    // against a dead-end Songs tap.
                    ContentCategory.parseStrict(song.category)
                        ?.let { exact ->
                            onPlayDownloaded(song.videoId, exact)
                        }
                },
                onPreview = {
                    ContentCategory.parseStrict(song.category)
                        ?.let { exact ->
                            onPlayDownloaded(song.videoId, exact)
                        }
                },
                onDownload = {},
                badges = listOfNotNull(
                    stringResource(R.string.discover_badge_downloaded),
                    // AI badge (v4.50 Core 9): only a
                    // proven AI download, beside the
                    // section badge; unknown section
                    // still shows no section badge.
                    if (com.offerpk.musicdownloader.ai
                            .AiTagPolicy.isAiDownload(
                                song, aiTaggedKeys,
                            )
                    ) {
                        stringResource(R.string.ai_badge)
                    } else {
                        null
                    },
                    ContentCategory.parseStrict(song.category)
                        ?.let { exact ->
                            stringResource(exact.labelRes)
                        },
                ),
            )
        }
        if (matches.size < total) {
            item {
                TextButton(onClick = onShowMore) {
                    Text(
                        stringResource(
                            R.string.library_show_more,
                            matches.size, total,
                        ),
                    )
                }
            }
        }
    }
}

/** Local date/time label for a saved-results cache timestamp. */
private fun savedTimestamp(epochMs: Long): String =
    DateFormat.getDateTimeInstance(
        DateFormat.SHORT, DateFormat.SHORT,
        EffectiveAppLanguage.locale(),
    )
        .format(Date(epochMs))

/**
 * Saved searches + favourite artists, local only. One tap on a
 * row re-runs it with its category; the edit/delete buttons carry
 * the saved name in their TalkBack labels and touch only the
 * saved entry — never downloaded songs or files.
 */
@Composable
private fun SavedSearchesSection(
    savedSearches: List<SavedSearch>,
    onRerun: (SavedSearch) -> Unit,
    onRename: (SavedSearch) -> Unit,
    onDelete: (SavedSearch) -> Unit,
) {
    Text(
        text = stringResource(R.string.saved_searches_title),
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier
            .padding(start = 16.dp, end = 16.dp, top = 8.dp)
            .semantics { heading() },
    )
    Text(
        text = stringResource(R.string.saved_searches_local_only),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp),
    )
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 240.dp),
    ) {
        items(savedSearches, key = { it.id }) { saved ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 8.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val rerunLabel = stringResource(
                    R.string.saved_search_rerun, saved.name,
                )
                TextButton(
                    onClick = { onRerun(saved) },
                    modifier = Modifier
                        .weight(1f)
                        .semantics { contentDescription = rerunLabel },
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = saved.name,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        val kindLabel = stringResource(
                            if (saved.kind == SavedSearchKind.ARTIST) {
                                R.string.saved_search_kind_artist
                            } else {
                                R.string.saved_search_kind_search
                            },
                        )
                        val categoryLabel = saved.category?.let {
                            stringResource(it.labelRes)
                        } ?: stringResource(
                                R.string.saved_search_all_categories,
                            )
                        Text(
                            text = "$kindLabel • $categoryLabel • " +
                                saved.query,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                        Text(
                            text = if (saved.cachedAtMs != null &&
                                saved.cachedResults.isNotEmpty()
                            ) {
                                stringResource(
                                    R.string.saved_search_last_results,
                                    savedTimestamp(saved.cachedAtMs),
                                )
                            } else {
                                stringResource(
                                    R.string.saved_search_no_cached,
                                )
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                }
                IconButton(
                    onClick = { onRename(saved) },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Edit,
                        contentDescription = stringResource(
                            R.string.saved_search_rename, saved.name,
                        ),
                    )
                }
                IconButton(
                    onClick = { onDelete(saved) },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = stringResource(
                            R.string.saved_search_delete, saved.name,
                        ),
                    )
                }
            }
        }
    }
}

/** Name + category picker for saving the current search. */
@Composable
private fun SaveSearchDialog(
    initialName: String,
    initialCategory: ContentCategory?,
    onDismiss: () -> Unit,
    onSave: (String, ContentCategory?) -> Unit,
) {
    var name by rememberSaveable(initialName) { mutableStateOf(initialName) }
    var categoryName by rememberSaveable(initialCategory) {
        mutableStateOf(initialCategory?.name ?: "")
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.saved_search_save_title)) },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = {
                        Text(stringResource(R.string.saved_search_name))
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = stringResource(R.string.saved_search_category),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                )
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        FilterChip(
                            selected = categoryName.isEmpty(),
                            onClick = { categoryName = "" },
                            label = {
                                Text(
                                    stringResource(
                                        R.string
                                            .saved_search_all_categories,
                                    ),
                                )
                            },
                        )
                    }
                    items(
                        ContentCategory.entries.toList(),
                        key = { it.name },
                    ) { category ->
                        FilterChip(
                            selected = categoryName == category.name,
                            onClick = { categoryName = category.name },
                            label = { Text(stringResource(category.labelRes)) },
                        )
                    }
                }
                Text(
                    text = stringResource(
                        R.string.saved_searches_local_only,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(
                        name,
                        ContentCategory.entries
                            .firstOrNull { it.name == categoryName },
                    )
                },
                enabled = name.isNotBlank(),
            ) {
                Text(stringResource(R.string.lyrics_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.library_cancel))
            }
        },
    )
}

/** Rename one saved search; the query/category never change. */
@Composable
private fun RenameSavedSearchDialog(
    saved: SavedSearch,
    onDismiss: () -> Unit,
    onRename: (String) -> Unit,
) {
    var name by rememberSaveable(saved.id) { mutableStateOf(saved.name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(R.string.saved_search_rename_title))
        },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.saved_search_name)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onRename(name) },
                enabled = name.isNotBlank(),
            ) {
                Text(stringResource(R.string.lyrics_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.library_cancel))
            }
        },
    )
}
