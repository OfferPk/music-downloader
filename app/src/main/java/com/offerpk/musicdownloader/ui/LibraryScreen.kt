package com.offerpk.musicdownloader.ui

import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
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
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.ai.AiSongsStore
import com.offerpk.musicdownloader.ai.AiTagPolicy
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Library
import com.offerpk.musicdownloader.data.LibraryAutoSortPlanner
import com.offerpk.musicdownloader.data.LibraryWithCount
import com.offerpk.musicdownloader.data.ListeningDailyRecord
import com.offerpk.musicdownloader.data.ListeningLedgerStore
import com.offerpk.musicdownloader.data.SmartCollection
import com.offerpk.musicdownloader.data.SmartCollectionKind
import com.offerpk.musicdownloader.data.SmartCollections
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.data.SmartPlaylist
import com.offerpk.musicdownloader.data.SmartPlaylistRules
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.TrackMetadata
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class LibraryFilter {
    ALL, FAVOURITES, BROWSE, SMART, LIBRARIES,

    // Default 100 (v3.67): the built-in list segment, separate
    // from My Library — its entries never join the library
    // counts or song numbers until downloaded into Songs.
    DEFAULT100,
}

@OptIn(
    ExperimentalFoundationApi::class,
    ExperimentalLayoutApi::class,
)
@Composable
fun LibraryScreen(
    songs: List<Song>,
    favourites: List<Song>,
    libraries: List<LibraryWithCount>,
    currentSongId: Long?,
    /** Play All receives exactly the shown list (section/favourites/search). */
    onPlayAll: (List<Song>) -> Unit,
    /** v4.15: Play-all label tells the shuffle truth. */
    shuffleEnabled: Boolean = false,
    /**
     * Song tap: the song, the shown list, and whether that list is
     * intentional (the section favourites list) rather than a
     * section list whose tap queues the whole section.
     */
    onSongTap: (Song, List<Song>, Boolean) -> Unit,
    /** Mini Arc / AI queue: exact order, tagged (v3.69). */
    onPlayAiQueue: (List<Song>) -> Unit = {},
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
    onCopyPublic: (Song) -> Unit = {},
    publicCopyRunning: Set<Long> = emptySet(),
    repeatState:
        com.offerpk.musicdownloader.playback.RepeatCounterState =
        com.offerpk.musicdownloader.playback.RepeatCounterState(),
    onRepeatTarget: (Int) -> Unit = {},
    onAutoSortExisting: () -> Unit = {},
    autoSortRunning: Boolean = false,
    autoSortResult: String? = null,
    canUndoMove: Boolean = false,
    moveUndoRunning: Boolean = false,
    moveUndoMessage: String? = null,
    moveUndoFocusNonce: Int = 0,
    moveAnnouncementNonce: Int = 0,
    bulkAnnouncementNonce: Int = 0,
    autoSortAnnouncementNonce: Int = 0,
    onUndoMove: () -> Unit = {},
    onRefreshMoveUndo: () -> Unit = {},
    moveSnapshotBanner: String? = null,
    onAcknowledgeMoveSnapshot: () -> Unit = {},
    /** Last playlist add outcome (added / duplicate skipped). */
    playlistMessage: String? = null,
    onOpenLibraryHealth: () -> Unit = {},
    /** Storage analyzer (v2.85); measurement + confirmed cleanup only. */
    onOpenStorageAnalyzer: () -> Unit = {},
    /** Big-controls car dashboard (v2.75); navigation only. */
    onOpenCarMode: () -> Unit = {},
    /** Tools & Studio hub (v3.32); navigation only. */
    onOpenToolsHub: () -> Unit = {},
    /** World Live Radio front door (v3.67); navigation only,
     *  radio streams never mix into Songs/Naat/Qawwali. */
    onOpenWorldRadio: () -> Unit = {},
    /** Folder import (v2.76): inserts one imported row. */
    onAddImportedSong: suspend (Song) -> Long = { 0L },
    /** Multi-select bulk actions (v2.53). No bulk delete exists. */
    onBulkSetFavourite: (List<Song>, Boolean) -> Unit = { _, _ -> },
    onBulkMoveCategory: (List<Song>, ContentCategory) -> Unit = { _, _ -> },
    /**
     * Missing-file re-download (v4.36): each item goes
     * to the ordinary download engine in its own
     * category with normal gates (no override); the
     * returned outcomes align with [items] by index.
     */
    onBulkRedownloadMissing: suspend (
        List<BulkRedownloadItem>,
    ) -> List<com.offerpk.musicdownloader.download
        .ShareDownloadOutcome> = { items ->
        List(items.size) {
            com.offerpk.musicdownloader.download
                .ShareDownloadOutcome.NOT_STARTED
        }
    },
    onAddSongsToLibrary: (Long, List<Song>) -> Unit = { _, _ -> },
    onCreateLibraryWithSongs: (String, List<Song>) -> Unit = { _, _ -> },
    /** Custom cover manager apply (null uri = remove custom cover). */
    onApplySongArtwork: suspend (Song, android.net.Uri?) -> Boolean =
        { _, _ -> false },
    bulkMessage: String? = null,
    bulkRunning: Boolean = false,
    /** Metadata editor (v2.69): load pre-fill, save, bulk fix, undo. */
    onLoadEditorMetadata: suspend (Song) -> TrackMetadata =
        { TrackMetadata.fromSong(it) },
    onSaveMetadata: (Song, TrackMetadata, TrackMetadata) -> Unit =
        { _, _, _ -> },
    onBulkUpdateMetadata: (List<Song>, String?, String?) -> Unit =
        { _, _, _ -> },
    metadataMessage: String? = null,
    metadataRunning: Boolean = false,
    canUndoMetadata: Boolean = false,
    onUndoMetadata: () -> Unit = {},
    /** Section a launcher shortcut asked for; consumed once below. */
    requestedSection: ContentCategory? = null,
    onRequestedSectionConsumed: () -> Unit = {},
    /** Voice control asked for this section's favourites list. */
    requestedFavourites: Boolean = false,
    onRequestedFavouritesConsumed: () -> Unit = {},
    /**
     * Exact landing (v3.70): AI Downloads (All filter,
     * section unchanged, AI section scrolled into view) or
     * Default 100 (Songs + Default 100 segment). Applied
     * once, then consumed. Navigation only: nothing plays.
     */
    landingRequest: LibraryLandingRequest? = null,
    onLandingRequestConsumed: () -> Unit = {},
    /** Voice control (v2.86): result, ducking start and end. */
    onVoiceResult: (com.offerpk.musicdownloader.playback
        .VoiceParseResult) -> VoiceFeedback = {
        VoiceFeedback(R.string.voice_unknown)
    },
    onVoiceListeningStart: () -> Unit = {},
    onVoiceListeningEnd: (com.offerpk.musicdownloader.playback
        .VoiceParseResult?) -> Unit = {},
    /**
     * Shown section report (v4.52 Core 7): the
     * caller scopes a library voice named play
     * named > shown > playing, so it needs the
     * section actually on screen.
     */
    onShownSectionChange: (ContentCategory) -> Unit = {},
    /** Default 100 card Preview/Download (v3.67). */
    onDefault100Preview: suspend (
        com.offerpk.musicdownloader.data.Default100Entry,
    ) -> Default100ActionResult = { Default100ActionResult.FAILED },
    onDefault100Download: suspend (
        com.offerpk.musicdownloader.data.Default100Entry,
    ) -> Default100ActionResult = { Default100ActionResult.FAILED },
    /** v4.32 persisted sort: initial + change sink. */
    initialSort: LibrarySort = LibrarySort.NEWEST,
    onSortChange: (LibrarySort) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    // v4.07: rotation must not reset filter/selection.
    var filter by rememberSaveable { mutableStateOf(LibraryFilter.ALL) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    // v4.35: Smart and Libraries own their searches —
    // typing in one tab never filters (or clears)
    // another tab's list.
    var smartSearchQuery by rememberSaveable {
        mutableStateOf("")
    }
    var librariesSearchQuery by rememberSaveable {
        mutableStateOf("")
    }
    // v4.34: suggestion chips show only while the search
    // box holds focus; they never push the list around
    // when the user is just browsing.
    var searchFocused by remember { mutableStateOf(false) }
    var suggestionsVisible by remember { mutableStateOf(false) }
    LaunchedEffect(searchFocused) {
        if (searchFocused) {
            suggestionsVisible = true
        } else {
            // A chip tap first moves focus off the field;
            // hiding in the same frame would cancel the
            // tap before it lands, so the row leaves a
            // beat after blur instead.
            delay(200)
            suggestionsVisible = false
        }
    }
    var sort by rememberSaveable {
        mutableStateOf(initialSort)
    }
    fun chooseSort(choice: LibrarySort) {
        sort = choice
        onSortChange(choice)
    }
    // Browse (v3.18): dimension + open group. Switching section
    // closes the group so a queue can never leave its section.
    var browseDimension by rememberSaveable {
        mutableStateOf(LibraryBrowseDimension.ARTIST)
    }
    var browseGroupKey by rememberSaveable {
        mutableStateOf<String?>(null)
    }
    // v4.35 group-list order; Name (Year: newest) default.
    var browseGroupSort by rememberSaveable {
        mutableStateOf(LibraryBrowseGroupSort.NAME)
    }
    var browseGroupLabel by rememberSaveable { mutableStateOf("") }
    var songToDelete by remember { mutableStateOf<Song?>(null) }
    var songForArtwork by remember { mutableStateOf<Song?>(null) }
    var songForMetadata by remember { mutableStateOf<Song?>(null) }
    var metadataInitial by remember { mutableStateOf<TrackMetadata?>(null) }
    var showBulkMetadata by remember { mutableStateOf(false) }
    var section by rememberSaveable {
        mutableStateOf(com.offerpk.musicdownloader.data.ContentCategory.SONGS)
    }
    // Report the shown section (v4.52 Core 7) for
    // voice named-play scoping; reporting only,
    // nothing plays or moves.
    LaunchedEffect(section) {
        onShownSectionChange(section)
    }
    // A launcher shortcut lands on its own section's list (the All
    // filter, so the tracks themselves show), then hands control
    // back to the chips. Navigation only: nothing plays.
    LaunchedEffect(requestedSection, requestedFavourites) {
        if (requestedSection == null && !requestedFavourites) {
            return@LaunchedEffect
        }
        // A shortcut lands on the section's All list; a voice
        // "pasandeeda dikhao" lands on its Favourites list.
        // Navigation only either way: nothing plays.
        requestedSection?.let { section = it }
        // v4.25: a shortcut landing shows the whole
        // section — a stale search query must not make
        // the library look empty.
        searchQuery = ""
        smartSearchQuery = ""
        librariesSearchQuery = ""
        filter = if (requestedFavourites) {
            LibraryFilter.FAVOURITES
        } else {
            LibraryFilter.ALL
        }
        onRequestedSectionConsumed()
        onRequestedFavouritesConsumed()
    }
    val aiDownloadsAnchor = remember { BringIntoViewRequester() }
    val default100Anchor = remember { BringIntoViewRequester() }
    val goalsAnchor = remember { BringIntoViewRequester() }
    // Go-To-Artist (v4.33): land on the artist's group in
    // the song's own section, search cleared. The heading
    // is the group's most common spelling, resolved from
    // that section's songs only — never another section's.
    fun goToArtist(song: Song) {
        val landing = AiNavRouting.artistLanding(song) ?: return
        section = landing.section ?: section
        searchQuery = ""
        smartSearchQuery = ""
        librariesSearchQuery = ""
        filter = LibraryFilter.BROWSE
        browseDimension = LibraryBrowseDimension.ARTIST
        browseGroupKey = landing.browseGroupKey
        browseGroupLabel = LibraryBrowseLogic.groups(
            songs.filter { it.category == song.category },
            LibraryBrowseDimension.ARTIST,
        ).firstOrNull { it.key == landing.browseGroupKey }
            ?.label?.takeIf { it.isNotEmpty() }
            ?: landing.browseGroupLabel
    }
    LaunchedEffect(landingRequest) {
        val request = landingRequest ?: return@LaunchedEffect
        val landing = request.landing
        landing.section?.let { section = it }
        searchQuery = ""
        smartSearchQuery = ""
        librariesSearchQuery = ""
        filter = LibraryFilter.valueOf(landing.filterName)
        // v4.33 browse-group landing (Go-To-Artist): open
        // exactly that dimension + group; anything else
        // keeps the old behaviour (group list / list).
        val landingDimension =
            AiNavRouting.parseBrowseDimension(
                landing.browseDimensionName,
            )
        if (landing.kind == LibraryLandingKind.BROWSE_GROUP &&
            landingDimension != null &&
            landing.browseGroupKey != null
        ) {
            browseDimension = landingDimension
            browseGroupKey = landing.browseGroupKey
            browseGroupLabel = landing.section?.let { landed ->
                LibraryBrowseLogic.groups(
                    songs.filter { it.category == landed.name },
                    landingDimension,
                ).firstOrNull {
                    it.key == landing.browseGroupKey
                }?.label?.takeIf { it.isNotEmpty() }
            } ?: landing.browseGroupLabel
        } else {
            browseGroupKey = null
        }
        // Let the landed segment compose, then scroll its
        // section into view exactly.
        delay(60)
        runCatching {
            when (landing.kind) {
                LibraryLandingKind.AI_DOWNLOADS ->
                    aiDownloadsAnchor.bringIntoView()
                LibraryLandingKind.DEFAULT100 ->
                    default100Anchor.bringIntoView()
                LibraryLandingKind.LISTENING_GOALS ->
                    goalsAnchor.bringIntoView()
                // Section/filter landing: the list itself is
                // the destination, nothing to scroll to.
                LibraryLandingKind.FILTER_ONLY -> Unit
                // Browse group already opened above.
                LibraryLandingKind.BROWSE_GROUP -> Unit
            }
        }
        onLandingRequestConsumed()
    }
    var showRepeatPicker by remember { mutableStateOf(false) }
    var songToAdd by remember { mutableStateOf<Song?>(null) }
    var showNewLibrary by rememberSaveable { mutableStateOf(false) }
    var showAutoSortPreview by remember { mutableStateOf(false) }
    var showImportFolder by remember { mutableStateOf(false) }
    var newLibraryName by rememberSaveable { mutableStateOf("") }
    // Multi-select (v2.53): long-press a row or tap Select.
    // Selection survives section/filter/search switches, so it
    // can span Songs/Naat/Qawwali; the bulk bar then shows the
    // isolation warning and category moves ask for confirmation.
    var selectionMode by rememberSaveable { mutableStateOf(false) }
    var selectedIds by rememberSaveable(
        stateSaver = listSaver<Set<Long>, Long>(
            save = { it.toList() },
            restore = { it.toSet() },
        ),
    ) { mutableStateOf<Set<Long>>(emptySet()) }
    var showBulkAddToLibrary by remember { mutableStateOf(false) }
    var showBulkCategoryPicker by remember { mutableStateOf(false) }
    var pendingBulkCategory by remember {
        mutableStateOf<ContentCategory?>(null)
    }
    // Missing re-download (v4.36): plan shown for
    // confirm, then the counted outcome. File checks
    // run off the main thread; submit re-plans fresh.
    val bulkScope = rememberCoroutineScope()
    var redownloadPlan by remember {
        mutableStateOf<BulkRedownloadPlan?>(null)
    }
    var redownloadBusy by remember { mutableStateOf(false) }
    var redownloadResult by remember {
        mutableStateOf<Pair<BulkRedownloadPlan,
            BulkRedownloadOutcomes>?>(null)
    }
    suspend fun freshRedownloadPlan(
        selected: List<Song>,
    ): BulkRedownloadPlan = withContext(Dispatchers.IO) {
        LibraryMissingRedownloadPlanner.plan(selected) { path ->
            File(path).let { it.isFile && it.length() > 0L }
        }
    }
    // Songs deleted elsewhere leave the selection quietly.
    LaunchedEffect(songs) {
        selectedIds = LibraryBulkSelection.prune(selectedIds, songs)
    }
    val selectedSongs = remember(songs, selectedIds) {
        LibraryBulkSelection.selectedSongs(songs, selectedIds)
    }
    val selectionMixed = remember(selectedSongs) {
        LibraryBulkSelection.isMixedCategory(selectedSongs)
    }
    val selectionCounts = remember(selectedSongs) {
        LibraryBulkSelection.countsByCategory(selectedSongs)
    }
    // Search text is instant in the field, but re-filtering a large
    // library waits for a short typing pause. Clearing applies at
    // once so the full list comes back without a laggy beat.
    val debouncedQuery = rememberDebouncedQuery(searchQuery)
    val debouncedSmartQuery =
        rememberDebouncedQuery(smartSearchQuery)
    val debouncedLibrariesQuery =
        rememberDebouncedQuery(librariesSearchQuery)
    // One pass per library change, not one scan per chip per
    // recomposition.
    val categoryCounts = remember(songs) {
        LibraryListLogic.countsByCategory(songs)
    }
    val favouriteCounts = remember(favourites) {
        LibraryListLogic.countsByCategory(favourites)
    }
    // Small unique number per song (v3.61), from the full
    // library so All / Favourites / Browse / Smart all show the
    // same number for the same song, and a new download takes
    // the next number in its category by itself.
    val libraryNumbers = remember(songs) {
        LibraryListLogic.numbersBySongId(songs)
    }
    // AI tag (v3.65): AI-downloaded songs carry a clear AI
    // pill in this main list too (All / Favourites / Browse /
    // Smart), matched from the stored AI entries by videoId +
    // category — so the AI five already on the phone are
    // tagged with no migration, and a tag never crosses
    // Songs/Naat/Qawwali. Recomputed when the library changes
    // (a landed AI download changes [songs]).
    val aiTagContext = LocalContext.current
    val aiTaggedKeys = remember(songs) {
        AiTagPolicy.taggedKeys(
            AiSongsStore(aiTagContext).load().entries,
        )
    }
    // Shown list hoisted out of the tab branch so the bulk bar's
    // "select all shown" uses exactly what the list displays:
    // this section, this filter, this search. Never mixed.
    val source =
        if (filter == LibraryFilter.FAVOURITES) favourites else songs
    val base = remember(source, section) {
        LibraryListLogic.inCategory(source, section.name)
    }
    val shown = remember(
        base, debouncedQuery, sort, libraryNumbers,
    ) {
        // v4.35: badge-number search over this section.
        LibraryListLogic.searchAndSort(
            base, debouncedQuery, sort, libraryNumbers,
        )
    }
    // Cross-section hint (v4.51 Enh5): only when the
    // shown list is empty under a real query — the
    // other sections' counts, unknown apart, and
    // (under Favourites) this section's All count.
    // The list itself never mixes; a hint button
    // only switches section/filter, query kept.
    val crossHints = remember(
        source, songs, section, debouncedQuery,
        libraryNumbers, filter, shown.isEmpty(),
    ) {
        if (shown.isEmpty() &&
            debouncedQuery.isNotBlank()
        ) {
            LibraryListLogic.crossSectionHints(
                source = source,
                allSongs = songs,
                current = section,
                query = debouncedQuery,
                numbersById = libraryNumbers,
                favouritesOnly =
                    filter == LibraryFilter.FAVOURITES,
            )
        } else {
            LibraryCrossHints(emptyList(), 0, 0)
        }
    }
    // Select-all uses the branch's displayed list (v4.09).
    var displayedForSelectAll by remember {
        mutableStateOf<List<Song>>(emptyList())
    }
    LaunchedEffect(filter, shown) {
        if (filter == LibraryFilter.ALL ||
            filter == LibraryFilter.FAVOURITES
        ) {
            displayedForSelectAll = shown
        } else if (filter == LibraryFilter.DEFAULT100 ||
            filter == LibraryFilter.LIBRARIES
        ) {
            displayedForSelectAll = emptyList()
        }
    }
    val backAction = LibraryBackPolicy.resolve(
        selectionMode = selectionMode,
        selectionVisible =
            filter != LibraryFilter.DEFAULT100,
        browseGroupOpen = browseGroupKey != null,
        browseVisible = filter == LibraryFilter.BROWSE,
        searchQuery = searchQuery,
        searchVisible =
            filter != LibraryFilter.LIBRARIES &&
                filter != LibraryFilter.SMART &&
                filter != LibraryFilter.DEFAULT100,
        // v4.35: Back clears only the visible tab's
        // own search.
        searchTab = when (filter) {
            LibraryFilter.SMART -> LibrarySearchTab.SMART
            LibraryFilter.LIBRARIES ->
                LibrarySearchTab.LIBRARIES
            LibraryFilter.DEFAULT100 -> LibrarySearchTab.NONE
            else -> LibrarySearchTab.SONGS
        },
        smartQuery = smartSearchQuery,
        librariesQuery = librariesSearchQuery,
    )
    BackHandler(enabled = backAction != LibraryBackAction.NONE) {
        when (backAction) {
            LibraryBackAction.CLEAR_SELECTION -> {
                selectionMode = false
                selectedIds = emptySet()
            }
            LibraryBackAction.CLOSE_BROWSE_GROUP ->
                browseGroupKey = null
            LibraryBackAction.CLEAR_SEARCH ->
                searchQuery = ""
            LibraryBackAction.CLEAR_SMART_SEARCH ->
                smartSearchQuery = ""
            LibraryBackAction.CLEAR_LIBRARIES_SEARCH ->
                librariesSearchQuery = ""
            LibraryBackAction.NONE -> Unit
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        Text(
            text = stringResource(R.string.library_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier
                .padding(start = 16.dp, top = 16.dp, end = 16.dp)
                .semantics { heading() },
        )

        // v2.93 (babar's screenshot): the controls above the
        // filter chips used to be a fixed stack taller than the
        // screen, so buttons below Library Health Check were
        // cut in half and unreachable. They now scroll in the
        // space left over (weight, fill = false): every button
        // is reachable whole, and the filter chips + song list
        // below always keep their own visible space at 360px.
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
        ) {
        // World Live Radio (v3.67): front-door card, one tap
        // straight to the radio screen. Additive — nothing
        // below moves, and no station enters the Library.
        WorldRadioEntryCard(
            onClick = onOpenWorldRadio,
            modifier = Modifier.padding(
                start = 16.dp, top = 12.dp, end = 16.dp,
            ),
        )

        // Tools & Studio hub (v3.32): searchable door to
        // every tool/setting. Additive — nothing below moves.
        val toolsHubLabel = stringResource(R.string.tools_hub_button)
        OutlinedButton(
            onClick = onOpenToolsHub,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 12.dp, end = 16.dp)
                .semantics { contentDescription = toolsHubLabel },
        ) {
            Text(text = toolsHubLabel)
        }

        // Car Mode: big section tabs and transport for driving,
        // no typing. Opening it never starts playback.
        val carModeLabel = stringResource(R.string.car_open)
        Button(
            onClick = onOpenCarMode,
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .padding(start = 16.dp, top = 12.dp, end = 16.dp)
                .semantics { contentDescription = carModeLabel },
        ) {
            Icon(
                imageVector = Icons.Filled.DirectionsCar,
                contentDescription = null,
            )
            Text(
                text = carModeLabel,
                modifier = Modifier.padding(start = 8.dp),
            )
        }

        // Voice control: one big microphone button, no typing.
        // Commands are non-destructive only (play / pause / next /
        // section / favourites); see VoiceCommandParser.
        VoiceCommandButton(
            onResult = onVoiceResult,
            onListeningStart = onVoiceListeningStart,
            onListeningEnd = onVoiceListeningEnd,
            modifier = Modifier.padding(
                start = 16.dp,
                top = 12.dp,
                end = 16.dp,
            ),
        )

        // Search filters the visible tab right here in
        // the UI (v4.35): song tabs by title/artist/badge,
        // Smart inside the selected collection, Libraries
        // by playlist name — each tab its own query.
        // Default 100 keeps no box, as before.
        if (filter != LibraryFilter.DEFAULT100) {
            val focusManager = LocalFocusManager.current
            val activeQuery = when (filter) {
                LibraryFilter.SMART -> smartSearchQuery
                LibraryFilter.LIBRARIES -> librariesSearchQuery
                else -> searchQuery
            }
            fun setActiveQuery(value: String) {
                when (filter) {
                    LibraryFilter.SMART ->
                        smartSearchQuery = value
                    LibraryFilter.LIBRARIES ->
                        librariesSearchQuery = value
                    else -> searchQuery = value
                }
            }
            OutlinedTextField(
                value = activeQuery,
                onValueChange = { setActiveQuery(it) },
                // v4.04: accessible name stays after typing.
                label = {
                    Text(
                        stringResource(
                            when (filter) {
                                LibraryFilter.SMART ->
                                    R.string.smart_search_label
                                LibraryFilter.LIBRARIES ->
                                    R.string
                                        .libraries_search_label
                                else -> R.string
                                    .v404_library_search_label
                            },
                        ),
                    )
                },
                placeholder = { Text(stringResource(R.string.search_field_hint)) },
                leadingIcon = {
                    Icon(imageVector = Icons.Filled.Search, contentDescription = null)
                },
                trailingIcon = if (activeQuery.isNotEmpty()) {
                    {
                        IconButton(
                            onClick = { setActiveQuery("") },
                        ) {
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
                // v4.25: keyboard Search dismisses the
                // keyboard; live filtering already ran.
                keyboardActions = KeyboardActions(
                    onSearch = { focusManager.clearFocus() },
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, top = 12.dp, end = 16.dp)
                    .onFocusChanged { searchFocused = it.isFocused },
            )
            // v4.34 suggestions: from this section's base
            // only (never another section, never the online
            // recent searches). Focused + empty shows the
            // strongest artists / title openings; typing
            // narrows to prefix completions. A tap only
            // sets the query — nothing plays.
            if (suggestionsVisible &&
                filter != LibraryFilter.SMART &&
                filter != LibraryFilter.LIBRARIES
            ) {
                // Index folded once per base (v4.41);
                // only the debounced query re-ranks.
                val suggestionIndex = remember(base) {
                    LibrarySearchSuggestions.index(base)
                }
                val suggestions = remember(
                    suggestionIndex, debouncedQuery,
                ) {
                    LibrarySearchSuggestions.suggest(
                        suggestionIndex, debouncedQuery,
                    )
                }
                if (suggestions.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .horizontalScroll(rememberScrollState())
                            .padding(
                                start = 16.dp, top = 8.dp, end = 16.dp,
                            ),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        suggestions.forEach { suggestion ->
                            val suggestionDescription = stringResource(
                                R.string.v434_library_search_suggestion,
                                suggestion,
                            )
                            FilterChip(
                                selected = false,
                                onClick = { searchQuery = suggestion },
                                label = {
                                    Text(
                                        text = suggestion,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Filled.Search,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                },
                                modifier = Modifier.semantics {
                                    contentDescription =
                                        suggestionDescription
                                },
                            )
                        }
                    }
                }
            }
        }

        // v4.21: debounced result count, polite live region;
        // always composed so TalkBack announces the change.
        // v4.29 scope truth: the count speaks only for the
        // list actually shown — All/Favourites songs, or
        // the open Browse group's songs. Browse group list,
        // Smart, Libraries and Default100 never borrow the
        // section song count and contradict their own rows.
        val browseGroupCount = if (
            filter == LibraryFilter.BROWSE &&
            browseGroupKey != null
        ) {
            LibraryBrowseLogic.songsInGroup(
                base, browseDimension,
                browseGroupKey!!, debouncedQuery, sort,
                libraryNumbers,
            ).size
        } else {
            null
        }
        val searchResultCount = when (filter) {
            LibraryFilter.ALL,
            LibraryFilter.FAVOURITES -> shown.size
            LibraryFilter.BROWSE -> browseGroupCount
            else -> null
        }
        LiveStatusText(
            text = if (debouncedQuery.isNotBlank() &&
                searchResultCount != null &&
                searchResultCount > 0
            ) {
                stringResource(
                    R.string.v421_library_search_results,
                    searchResultCount,
                    stringResource(section.labelRes),
                )
            } else {
                ""
            },
            modifier = Modifier.padding(
                start = 16.dp, end = 16.dp, top = 4.dp,
            ),
        )

        // Selected section chip visible (v4.45): shared row,
        // same RTL offset maths, manual scroll untouched.
        SelectedChipScrollRow(
            selectedIndex = com.offerpk.musicdownloader.data
                .ContentCategory.entries.indexOf(section)
                .coerceAtLeast(0),
            topPadding = 12.dp,
            bottomPadding = 12.dp,
        ) { chipModifier ->
            // Each section chip carries its Theme Studio accent
            // (Songs / Naat / Qawwali), so the open section is
            // recognisable by colour as well as by its label.
            val themeConfig = LocalThemeStudioConfig.current
            val themeDark = LocalThemeDark.current
            com.offerpk.musicdownloader.data.ContentCategory.entries.forEachIndexed { index, cat ->
                val (container, onContainer, _) =
                    ThemeStudio.sectionColors(
                        themeConfig,
                        cat,
                        systemDark = themeDark,
                    )
                FilterChip(
                    selected = section == cat,
                    onClick = {
                        section = cat
                        browseGroupKey = null
                        if (
                            filter == LibraryFilter.DEFAULT100 &&
                            cat != ContentCategory.SONGS
                        ) {
                            filter = LibraryFilter.ALL
                        }
                    },
                    label = {
                        Text("${stringResource(cat.labelRes)} (${categoryCounts[cat.name] ?: 0})")
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor =
                            Color(container),
                        selectedLabelColor =
                            Color(onContainer),
                    ),
                    modifier = chipModifier(index),
                )
            }
        }
        // AI Downloads belongs to My Library, not to the
        // Default 100 list segment.
        if (filter != LibraryFilter.DEFAULT100) {
            Box(
                modifier = Modifier.bringIntoViewRequester(
                    aiDownloadsAnchor,
                ),
            ) {
            AiDownloadsSection(
                songs = songs,
                section = section,
                onPlayQueue = onPlayAiQueue,
                onToggleFavourite = onToggleFavourite,
                onDelete = { songToDelete = it },
            )
            }
        }
        if (section != com.offerpk.musicdownloader.data.ContentCategory.SONGS) {
            Row(
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(onClick = { onRepeatTarget(0) }) {
                    Text(stringResource(R.string.library_one_by_one))
                }
                Button(onClick = { showRepeatPicker = true }) {
                    Text(
                        when {
                            repeatState.finished ->
                                stringResource(
                                    R.string.repeat_badge_finished,
                                )
                            repeatState.target == -1 &&
                                repeatState.completed > 0 ->
                                stringResource(
                                    R.string
                                        .repeat_badge_infinite_played,
                                    repeatState.completed,
                                )
                            repeatState.target == -1 ->
                                stringResource(
                                    R.string.repeat_badge_infinite,
                                )
                            repeatState.target > 0 ->
                                stringResource(
                                    R.string.repeat_badge_count,
                                    repeatState.completed,
                                    repeatState.target,
                                )
                            else -> stringResource(
                                R.string.repeat_badge_off,
                            )
                        },
                    )
                }
            }
        }
        if (showRepeatPicker) {
            ResponsiveAlertDialog(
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

        // Four tools in two rows of two (v2.93): half the
        // height of four full-width buttons, labels wrap to
        // two centred lines instead of clipping at 360px.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 12.dp, end = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { showAutoSortPreview = true },
                enabled = songs.isNotEmpty() && !autoSortRunning,
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = if (autoSortRunning) {
                        stringResource(
                            R.string.library_autosort_running,
                        )
                    } else {
                        stringResource(R.string.library_autosort)
                    },
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            OutlinedButton(
                onClick = { showImportFolder = true },
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = stringResource(R.string.import_open),
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (showImportFolder) {
            LibraryImportDialog(
                existingSongs = songs,
                onAddImportedSong = onAddImportedSong,
                onDismiss = { showImportFolder = false },
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 8.dp, end = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onOpenLibraryHealth,
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = stringResource(R.string.health_open),
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            OutlinedButton(
                onClick = onOpenStorageAnalyzer,
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = stringResource(
                        R.string.storage_analyzer_open,
                    ),
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        LaunchedEffect(Unit) { onRefreshMoveUndo() }
        moveSnapshotBanner?.let { banner ->
            Column(
                modifier = Modifier.padding(
                    start = 16.dp, top = 8.dp, end = 16.dp,
                ),
            ) {
                Text(
                    text = banner,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
                )
                OutlinedButton(
                    onClick = onAcknowledgeMoveSnapshot,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            R.string
                                .move_snapshot_acknowledge,
                        ),
                    )
                }
            }
        }
        val undoFocus = androidx.compose.runtime.remember {
            androidx.compose.ui.focus.FocusRequester()
        }
        LaunchedEffect(moveUndoFocusNonce) {
            if (moveUndoFocusNonce > 0) {
                runCatching { undoFocus.requestFocus() }
            }
        }
        // Always-composed live region (v3.86): TalkBack
        // reliably announces only a node that already
        // exists; key(nonce) recreates it so an identical
        // repeated message is spoken again.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = if (
                canUndoMove || moveUndoMessage != null
            ) {
                Modifier.padding(
                    start = 16.dp, top = 8.dp, end = 16.dp,
                )
            } else {
                Modifier.height(0.dp)
            },
        ) {
            key(moveAnnouncementNonce) {
                Text(
                    text = moveUndoMessage.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                        .semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                )
            }
            if (canUndoMove) {
                    OutlinedButton(
                        onClick = onUndoMove,
                        enabled = !moveUndoRunning,
                        modifier = Modifier.heightIn(min = 48.dp)
                            .focusRequester(undoFocus),
                    ) {
                        Text(
                            stringResource(
                                R.string.move_undo_button,
                            ),
                        )
                    }
            }
        }
        key(autoSortAnnouncementNonce) {
            Text(
                text = autoSortResult.orEmpty(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = if (autoSortResult != null) {
                    Modifier.padding(
                        start = 16.dp, top = 8.dp, end = 16.dp,
                    )
                } else {
                    Modifier.height(0.dp)
                }.semantics {
                    liveRegion = LiveRegionMode.Polite
                },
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

        key(bulkAnnouncementNonce) {
            Text(
                text = bulkMessage.orEmpty(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = if (bulkMessage != null) {
                    Modifier.padding(
                        start = 16.dp, top = 8.dp, end = 16.dp,
                    )
                } else {
                    Modifier.height(0.dp)
                }.semantics {
                    liveRegion = LiveRegionMode.Polite
                },
            )
        }

        metadataMessage?.let { message ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 16.dp, top = 8.dp, end = 16.dp),
            ) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
                if (canUndoMetadata) {
                    TextButton(
                        onClick = onUndoMetadata,
                        enabled = !metadataRunning,
                    ) {
                        Text(stringResource(R.string.metadata_undo))
                    }
                }
            }
        }

        }

        // v4.34: the selected filter chip scrolls into
        // view at 360dp (enum order = chip order).
        SelectedChipScrollRow(
            selectedIndex = filter.ordinal,
            topPadding = 12.dp,
            bottomPadding = 12.dp,
        ) { chipModifier ->
            FilterChip(
                selected = filter == LibraryFilter.ALL,
                onClick = { filter = LibraryFilter.ALL },
                label = {
                    Text(
                        "${stringResource(R.string.library_all)} (" +
                            "${categoryCounts[section.name] ?: 0})",
                    )
                },
                modifier = chipModifier(0),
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
                modifier = chipModifier(1),
            )
            FilterChip(
                selected = filter == LibraryFilter.BROWSE,
                onClick = { filter = LibraryFilter.BROWSE },
                label = { Text(stringResource(R.string.library_browse)) },
                modifier = chipModifier(2),
            )
            FilterChip(
                selected = filter == LibraryFilter.SMART,
                onClick = { filter = LibraryFilter.SMART },
                label = { Text(stringResource(R.string.library_smart)) },
                modifier = chipModifier(3),
            )
            FilterChip(
                selected = filter == LibraryFilter.LIBRARIES,
                onClick = { filter = LibraryFilter.LIBRARIES },
                label = { Text("${stringResource(R.string.library_my_libraries)} (${libraries.size})") },
                modifier = chipModifier(4),
            )
            // Default 100 (v3.67): its own segment; opening it
            // lands on Songs because every entry is Songs.
            FilterChip(
                selected = filter == LibraryFilter.DEFAULT100,
                onClick = {
                    section = ContentCategory.SONGS
                    browseGroupKey = null
                    // v4.26: selection must not stay alive
                    // invisibly behind Default 100 and
                    // surprise the user on return.
                    selectionMode = false
                    selectedIds = emptySet()
                    filter = LibraryFilter.DEFAULT100
                },
                label = {
                    Text(stringResource(R.string.default100_title))
                },
                modifier = chipModifier(5),
            )
        }

        if (selectionMode && filter != LibraryFilter.DEFAULT100) {
            // Bulk action bar. Safe actions only — favourite,
            // playlist, section move; there is no bulk delete.
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                Column(
                    modifier = Modifier.padding(
                        horizontal = 12.dp,
                        vertical = 8.dp,
                    ),
                ) {
                    FlowRow(
                        horizontalArrangement =
                            Arrangement.spacedBy(4.dp),
                        verticalArrangement =
                            Arrangement.spacedBy(4.dp),
                    ) {
                        IconButton(onClick = {
                            selectionMode = false
                            selectedIds = emptySet()
                        }) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(
                                    R.string.bulk_exit_selection,
                                ),
                            )
                        }
                        Text(
                            text = stringResource(
                                R.string.bulk_selected_count,
                                selectedSongs.size,
                            ),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier
                                .weight(1f)
                                .semantics {
                                    liveRegion = LiveRegionMode.Polite
                                },
                        )
                        TextButton(
                            onClick = {
                                selectedIds =
                                    LibraryBulkSelection.selectAllShown(
                                        selectedIds,
                                        displayedForSelectAll,
                                    )
                            },
                            enabled =
                                displayedForSelectAll.isNotEmpty(),
                        ) {
                            Text(
                                stringResource(
                                    R.string.bulk_select_all_shown,
                                    displayedForSelectAll.size,
                                ),
                            )
                        }
                        TextButton(
                            onClick = { selectedIds = emptySet() },
                            enabled = selectedIds.isNotEmpty(),
                        ) {
                            Text(stringResource(R.string.bulk_clear))
                        }
                    }
                    if (selectionMixed) {
                        Text(
                            text = stringResource(
                                R.string.bulk_mixed_warning,
                                selectionCounts[
                                    ContentCategory.SONGS.name
                                ] ?: 0,
                                selectionCounts[
                                    ContentCategory.NAAT.name
                                ] ?: 0,
                                selectionCounts[
                                    ContentCategory.QAWWALI.name
                                ] ?: 0,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                    }
                    Row(
                        modifier = Modifier.horizontalScroll(
                            rememberScrollState(),
                        ),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = {
                                onBulkSetFavourite(selectedSongs, true)
                            },
                            enabled = selectedSongs.isNotEmpty() &&
                                !bulkRunning,
                        ) {
                            Text(stringResource(R.string.bulk_favourite))
                        }
                        OutlinedButton(
                            onClick = {
                                onBulkSetFavourite(selectedSongs, false)
                            },
                            enabled = selectedSongs.isNotEmpty() &&
                                !bulkRunning,
                        ) {
                            Text(stringResource(R.string.bulk_unfavourite))
                        }
                        OutlinedButton(
                            onClick = { showBulkAddToLibrary = true },
                            enabled = selectedSongs.isNotEmpty() &&
                                !bulkRunning,
                        ) {
                            Text(
                                stringResource(
                                    R.string.bulk_add_to_playlist,
                                ),
                            )
                        }
                        OutlinedButton(
                            onClick = { showBulkMetadata = true },
                            enabled = selectedSongs.isNotEmpty() &&
                                !bulkRunning && !metadataRunning,
                        ) {
                            Text(
                                stringResource(
                                    R.string.bulk_metadata_button,
                                ),
                            )
                        }
                        OutlinedButton(
                            onClick = { showBulkCategoryPicker = true },
                            enabled = selectedSongs.isNotEmpty() &&
                                !bulkRunning,
                        ) {
                            Text(
                                stringResource(
                                    if (bulkRunning) {
                                        R.string.bulk_moving
                                    } else {
                                        R.string.bulk_move_section
                                    },
                                ),
                            )
                        }
                        // Missing re-download (v4.36): fresh
                        // file check, then a confirm naming
                        // per-section and skip counts.
                        OutlinedButton(
                            onClick = {
                                val selected = selectedSongs
                                redownloadBusy = true
                                bulkScope.launch {
                                    redownloadPlan =
                                        freshRedownloadPlan(selected)
                                    redownloadBusy = false
                                }
                            },
                            enabled = selectedSongs.isNotEmpty() &&
                                !bulkRunning && !redownloadBusy,
                        ) {
                            Text(
                                stringResource(
                                    R.string
                                        .bulk_redownload_missing,
                                ),
                            )
                        }
                    }
                }
            }
        }

        when (filter) {
            LibraryFilter.DEFAULT100 -> {
                Default100Section(
                    songs = songs,
                    onPreview = onDefault100Preview,
                    onDownload = onDefault100Download,
                    onPlayLibrarySong = { song ->
                        // Songs queue only, like a Songs-list tap.
                        onSongTap(
                            song,
                            songs.filter {
                                it.category ==
                                    ContentCategory.SONGS.name
                            },
                            true,
                        )
                    },
                    modifier = Modifier.fillMaxSize()
                        .bringIntoViewRequester(default100Anchor),
                )
            }
            LibraryFilter.ALL, LibraryFilter.FAVOURITES -> {
                // Paging window over the shown list: the lazy list
                // only ever holds a page of rows, growing as the
                // user nears the end. Play All / song tap still
                // receive the full shown list, so the queue is
                // exactly as before. Any scope change restarts at
                // the first page.
                var visibleCount by rememberSaveable(
                    filter, section, debouncedQuery, sort,
                ) {
                    mutableIntStateOf(LibraryListLogic.PAGE_SIZE)
                }
                val visibleSongs = remember(shown, visibleCount) {
                    LibraryListLogic.visiblePage(shown, visibleCount)
                }
                val listState = rememberSaveable(
                    filter, section, debouncedQuery, sort,
                    saver = LazyListState.Saver,
                ) { LazyListState() }
                val pagingColumns = ResponsiveLayout.gridColumns(
                    LocalConfiguration.current.screenWidthDp,
                )
                val totalRows =
                    (visibleSongs.size + pagingColumns - 1) /
                        pagingColumns
                val nearEnd by remember(
                    listState, totalRows,
                    visibleSongs.size, shown.size,
                ) {
                    derivedStateOf {
                        val lastVisible =
                            listState.layoutInfo.visibleItemsInfo
                                .lastOrNull()?.index ?: 0
                        LibraryListLogic.shouldLoadMore(
                            lastVisible, totalRows,
                            visibleSongs.size, shown.size,
                        )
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

                LibrarySortChips(sort, ::chooseSort)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        // Exactly what is shown: this section, this
                        // filter (All/Favourites), this search. Never
                        // the whole mixed library.
                        onClick = { onPlayAll(shown) },
                        enabled = shown.isNotEmpty() && !selectionMode,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(imageVector = Icons.Filled.PlayArrow, contentDescription = null)
                        Text(
                            text = stringResource(
                                R.string.library_play_all_scoped,
                                stringResource(
                                    playAllLabelRes(shuffleEnabled),
                                ),
                                stringResource(section.labelRes),
                                shown.size,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                    if (!selectionMode) {
                        OutlinedButton(
                            onClick = { selectionMode = true },
                            enabled = shown.isNotEmpty(),
                        ) {
                            Text(stringResource(R.string.bulk_select))
                        }
                    }
                }

                if (shown.isEmpty()) {
                    // No match here (v4.51 Enh5): the
                    // empty face, plus the cross-
                    // section hint when another section
                    // (or All, under Favourites) holds
                    // the match. Switching keeps the
                    // query; lists never mix.
                    Column(modifier = Modifier.fillMaxSize()) {
                        Box(modifier = Modifier.weight(1f)) {
                            if (base.isNotEmpty()) {
                                EmptyState(
                                    icon = Icons.Filled.Search,
                                    text = stringResource(R.string.library_no_match, debouncedQuery.trim()),
                                    actionLabel = stringResource(R.string.content_clear_search),
                                    onAction = { searchQuery = "" },
                                    live = true,
                                )
                            } else {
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
                            }
                        }
                        if (!crossHints.isEmpty) {
                            CrossSectionHintBlock(
                                hints = crossHints,
                                favouritesOnly =
                                    filter ==
                                        LibraryFilter
                                            .FAVOURITES,
                                onOpenSection = { target ->
                                    section = target
                                },
                                onOpenAll = {
                                    filter =
                                        LibraryFilter.ALL
                                },
                            )
                        }
                    }
                } else {
                    // v2.66: responsive grid — one column on a
                    // phone, 2-3 on a tablet/landscape. Rows are
                    // chunked inside the same LazyColumn so paging,
                    // selection and TalkBack order (left-to-right,
                    // top-to-bottom) are exactly as before.
                    val gridColumns = ResponsiveLayout.gridColumns(
                        LocalConfiguration.current.screenWidthDp,
                    )
                    val songRows = ResponsiveLayout.gridRows(
                        visibleSongs,
                        gridColumns,
                    )
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(
                            songRows,
                            key = { row -> row.first().id },
                            contentType = { "songRow" },
                        ) { row ->
                          Row(modifier = Modifier.fillMaxWidth()) {
                           row.forEach { song ->
                            SongRow(
                                modifier = Modifier.weight(1f),
                                song = song,
                                isCurrent = song.id == currentSongId,
                                onTap = {
                                    if (selectionMode) {
                                        selectedIds =
                                            LibraryBulkSelection.toggle(
                                                selectedIds,
                                                song.id,
                                            )
                                    } else {
                                        onSongTap(
                                            song,
                                            shown,
                                            filter ==
                                                LibraryFilter.FAVOURITES,
                                        )
                                    }
                                },
                                onToggleFavourite = { onToggleFavourite(song) },
                                onDelete = { songToDelete = song },
                                onAddToLibrary = { songToAdd = it },
                                onPlayNext = onPlayNext,
                                onAddToQueue = onAddToQueue,
                                onTrim = onTrim,
                                onMoveCategory = onMoveCategory,
                                onCopyPublic = onCopyPublic,
                                copyPublicRunning =
                                    song.id in publicCopyRunning,
                                onCustomArtwork = { songForArtwork = it },
                                onEditMetadata = { songForMetadata = it },
                                onLongPress = {
                                    selectionMode = true
                                    selectedIds =
                                        LibraryBulkSelection.toggle(
                                            selectedIds,
                                            song.id,
                                        )
                                },
                                selectionMode = selectionMode,
                                isSelected = song.id in selectedIds,
                                libraryNumber = libraryNumbers[song.id],
                                isAiDownload = AiTagPolicy
                                    .isAiDownload(song, aiTaggedKeys),
                                onGoToArtist = { goToArtist(it) },
                                // v4.35: paint the applied
                                // (debounced) search match.
                                searchQuery = debouncedQuery,
                            )
                           }
                           // Keep a short last row aligned to the grid.
                           repeat(gridColumns - row.size) {
                               Spacer(modifier = Modifier.weight(1f))
                           }
                          }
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
                                        stringResource(
                                            R.string.library_show_more,
                                            visibleSongs.size,
                                            shown.size,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            LibraryFilter.BROWSE -> {
                // Artist / album / genre browsing (v3.18), inside
                // this section only: base is already section-scoped,
                // so groups and their Play All queues can never mix
                // Songs with Naat or Qawwali. The search box narrows
                // group names here, and songs inside a group.
                val browseGroups = remember(
                    base, browseDimension, browseGroupSort,
                ) {
                    LibraryBrowseLogic.groups(
                        base, browseDimension, browseGroupSort,
                    )
                }
                val visibleGroups = remember(
                    browseGroups, base, browseDimension,
                    debouncedQuery, libraryNumbers,
                ) {
                    // v4.34: base songs go in too, so a song
                    // name keeps its group in the list; the
                    // card count stays the real group count.
                    // v4.35: a badge number keeps its group.
                    val exact = LibraryBrowseLogic.filterGroups(
                        browseGroups, debouncedQuery,
                        base, browseDimension, libraryNumbers,
                    )
                    // v4.33 fuzzy fallback for browse search
                    // only: exact/alias found no group, so
                    // q/k and s/z spellings get one chance.
                    val tokens =
                        LibrarySearchText.tokens(debouncedQuery)
                    if (exact.isEmpty() && tokens.isNotEmpty()) {
                        // v4.34: the fuzzy chance covers song
                        // names inside the group too.
                        val phoneticSongKeys = base
                            .filter { song ->
                                LibrarySearchText
                                    .matchesPhonetic(song, tokens)
                            }
                            .map {
                                LibraryBrowseLogic.keyOf(
                                    it, browseDimension,
                                )
                            }
                            .toSet()
                        browseGroups.filter { group ->
                            val label = if (group.isUnknown) {
                                "unknown نامعلوم"
                            } else {
                                group.label
                            }
                            group.key in phoneticSongKeys ||
                                LibrarySearchText
                                    .matchesPhoneticText(label, tokens)
                        }
                    } else {
                        exact
                    }
                }
                // v4.34: selected dimension chip scrolls
                // into view at 360dp (enum order = chip order).
                SelectedChipScrollRow(
                    selectedIndex = browseDimension.ordinal,
                    topPadding = 0.dp,
                    bottomPadding = 12.dp,
                ) { chipModifier ->
                    FilterChip(
                        selected = browseDimension ==
                            LibraryBrowseDimension.ARTIST,
                        onClick = {
                            browseDimension = LibraryBrowseDimension.ARTIST
                            browseGroupKey = null
                        },
                        label = {
                            Text(stringResource(R.string.browse_artist))
                        },
                        modifier = chipModifier(0),
                    )
                    FilterChip(
                        selected = browseDimension ==
                            LibraryBrowseDimension.ALBUM,
                        onClick = {
                            browseDimension = LibraryBrowseDimension.ALBUM
                            browseGroupKey = null
                        },
                        label = {
                            Text(stringResource(R.string.browse_album))
                        },
                        modifier = chipModifier(1),
                    )
                    FilterChip(
                        selected = browseDimension ==
                            LibraryBrowseDimension.GENRE,
                        onClick = {
                            browseDimension = LibraryBrowseDimension.GENRE
                            browseGroupKey = null
                        },
                        label = {
                            Text(stringResource(R.string.browse_genre))
                        },
                        modifier = chipModifier(2),
                    )
                    FilterChip(
                        selected = browseDimension ==
                            LibraryBrowseDimension.YEAR,
                        onClick = {
                            browseDimension =
                                LibraryBrowseDimension.YEAR
                            browseGroupKey = null
                        },
                        label = {
                            Text(stringResource(R.string.browse_year))
                        },
                        modifier = chipModifier(3),
                    )
                }
                val groupKey = browseGroupKey
                if (groupKey == null && base.isNotEmpty()) {
                    // v4.35 group-list order chips; the
                    // Name chip reads "Newest first" for
                    // Year, which is its honest order.
                    val groupSortChoices = listOf(
                        LibraryBrowseGroupSort.NAME to
                            if (browseDimension ==
                                LibraryBrowseDimension.YEAR
                            ) {
                                R.string.library_sort_newest
                            } else {
                                R.string.browse_group_sort_name
                            },
                        LibraryBrowseGroupSort.MOST_SONGS to
                            R.string
                                .browse_group_sort_most_songs,
                        LibraryBrowseGroupSort.LONGEST_TOTAL to
                            R.string.browse_group_sort_longest,
                        LibraryBrowseGroupSort.MOST_FAVOURITES to
                            R.string
                                .browse_group_sort_most_favourites,
                    )
                    SelectedChipScrollRow(
                        selectedIndex = groupSortChoices
                            .indexOfFirst {
                                it.first == browseGroupSort
                            }
                            .coerceAtLeast(0),
                        topPadding = 0.dp,
                        bottomPadding = 12.dp,
                    ) { chipModifier ->
                        groupSortChoices.forEachIndexed {
                                index, (choice, labelRes) ->
                            FilterChip(
                                selected =
                                    browseGroupSort == choice,
                                onClick = {
                                    browseGroupSort = choice
                                },
                                label = {
                                    Text(
                                        stringResource(labelRes),
                                    )
                                },
                                modifier = chipModifier(index),
                            )
                        }
                    }
                }
                if (groupKey == null) {
                    LaunchedEffect(Unit) {
                        displayedForSelectAll = emptyList()
                    }
                    if (base.isEmpty()) {
                        EmptyState(
                            icon = Icons.Filled.MusicNote,
                            text = stringResource(R.string.library_empty),
                        )
                    } else if (visibleGroups.isEmpty()) {
                        EmptyState(
                            icon = Icons.Filled.Search,
                            text = stringResource(
                                R.string.library_no_match,
                                debouncedQuery.trim(),
                            ),
                            actionLabel = stringResource(
                                R.string.content_clear_search,
                            ),
                            onAction = { searchQuery = "" },
                            live = true,
                        )
                    } else {
                        if (
                            browseDimension !=
                                LibraryBrowseDimension.ARTIST &&
                            browseGroups.all { it.isUnknown }
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.browse_no_metadata_hint,
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                                modifier = Modifier.padding(
                                    start = 16.dp, end = 16.dp, bottom = 8.dp,
                                ),
                            )
                        }
                        LazyColumn(modifier = Modifier.fillMaxSize()) {
                            items(
                                visibleGroups,
                                key = { it.key },
                                contentType = { "browseGroup" },
                            ) { group ->
                                BrowseGroupCard(
                                    group = group,
                                    dimension = browseDimension,
                                    onTap = {
                                        browseGroupKey = group.key
                                        browseGroupLabel = group.label
                                    },
                                )
                            }
                        }
                    }
                } else {
                    val groupSongs = remember(
                        base, browseDimension, groupKey,
                        debouncedQuery, sort, libraryNumbers,
                    ) {
                        LibraryBrowseLogic.songsInGroup(
                            base, browseDimension, groupKey,
                            debouncedQuery, sort, libraryNumbers,
                        )
                    }
                    LaunchedEffect(groupSongs) {
                        displayedForSelectAll = groupSongs
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = { browseGroupKey = null }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = null,
                            )
                            Text(
                                text = stringResource(R.string.content_back),
                                modifier = Modifier.padding(start = 4.dp),
                            )
                        }
                        Text(
                            text = browseGroupLabel.ifEmpty {
                                stringResource(
                                    when (browseDimension) {
                                        LibraryBrowseDimension.ARTIST ->
                                            R.string.library_unknown_artist
                                        LibraryBrowseDimension.ALBUM ->
                                            R.string.browse_unknown_album
                                        LibraryBrowseDimension.GENRE ->
                                            R.string.browse_unknown_genre
                                        LibraryBrowseDimension.YEAR ->
                                            R.string.browse_unknown_year
                                    },
                                )
                            },
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 8.dp),
                        )
                    }
                    LibrarySortChips(sort, ::chooseSort)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            // Exactly this group in this section.
                            onClick = { onPlayAll(groupSongs) },
                            enabled = groupSongs.isNotEmpty() &&
                                !selectionMode,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.PlayArrow,
                                contentDescription = null,
                            )
                            Text(
                                text = stringResource(
                                    R.string.library_play_all_scoped,
                                    stringResource(
                                        playAllLabelRes(
                                            shuffleEnabled,
                                        ),
                                    ),
                                    stringResource(
                                        section.labelRes,
                                    ),
                                    groupSongs.size,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(
                                    start = 8.dp,
                                ),
                            )
                        }
                        if (!selectionMode) {
                            OutlinedButton(
                                onClick = { selectionMode = true },
                                enabled = groupSongs.isNotEmpty(),
                            ) {
                                Text(stringResource(R.string.bulk_select))
                            }
                        }
                    }
                    if (groupSongs.isEmpty()) {
                        EmptyState(
                            icon = Icons.Filled.Search,
                            text = stringResource(
                                R.string.library_no_match,
                                debouncedQuery.trim(),
                            ),
                            actionLabel = stringResource(
                                R.string.content_clear_search,
                            ),
                            onAction = { searchQuery = "" },
                            live = true,
                        )
                    } else {
                        LazyColumn(modifier = Modifier.fillMaxSize()) {
                            items(
                                groupSongs,
                                key = { it.id },
                                contentType = { "songRow" },
                            ) { song ->
                                SongRow(
                                    song = song,
                                    isCurrent = song.id == currentSongId,
                                    onTap = {
                                        if (selectionMode) {
                                            selectedIds =
                                                LibraryBulkSelection.toggle(
                                                    selectedIds,
                                                    song.id,
                                                )
                                        } else {
                                            onSongTap(song, groupSongs, false)
                                        }
                                    },
                                    onToggleFavourite = {
                                        onToggleFavourite(song)
                                    },
                                    onDelete = { songToDelete = song },
                                    onAddToLibrary = { songToAdd = it },
                                    onPlayNext = onPlayNext,
                                    onAddToQueue = onAddToQueue,
                                    onTrim = onTrim,
                                    onMoveCategory = onMoveCategory,
            onCopyPublic = onCopyPublic,
            copyPublicRunning =
                song.id in publicCopyRunning,
                                    onCustomArtwork = {
                                        songForArtwork = it
                                    },
                                    onEditMetadata = {
                                        songForMetadata = it
                                    },
                                    onLongPress = {
                                        selectionMode = true
                                        selectedIds =
                                            LibraryBulkSelection.toggle(
                                                selectedIds,
                                                song.id,
                                            )
                                    },
                                    selectionMode = selectionMode,
                                    isSelected = song.id in selectedIds,
                                    libraryNumber =
                                        libraryNumbers[song.id],
                                    isAiDownload = AiTagPolicy
                                        .isAiDownload(
                                            song, aiTaggedKeys,
                                        ),
                                    onGoToArtist = {
                                        goToArtist(it)
                                    },
                                    searchQuery = debouncedQuery,
                                )
                            }
                        }
                    }
                }
            }
            LibraryFilter.SMART -> {
                // Listening stats + smart collections for the
                // section chosen above only — Songs, Naat and
                // Qawwali never mix, in the counts or the queue.
                SmartCollectionsSection(
                    goalsAnchor = goalsAnchor,
                    aiTaggedKeys = aiTaggedKeys,
                    songs = songs,
                    section = section,
                    currentSongId = currentSongId,
                    onPlayAll = onPlayAll,
                    shuffleEnabled = shuffleEnabled,
                    onSongTap = onSongTap,
                    onToggleFavourite = onToggleFavourite,
                    onDelete = { songToDelete = it },
                    onAddToLibrary = { songToAdd = it },
                    onPlayNext = onPlayNext,
                    onAddToQueue = onAddToQueue,
                    onTrim = onTrim,
                    onMoveCategory = onMoveCategory,
                    onCopyPublic = onCopyPublic,
                    publicCopyRunning = publicCopyRunning,
                    onCustomArtwork = { songForArtwork = it },
                    onEditMetadata = { songForMetadata = it },
                    onGoToArtist = { goToArtist(it) },
                    selectionMode = selectionMode,
                    selectedIds = selectedIds,
                    onToggleSelect = { song ->
                        selectedIds =
                            LibraryBulkSelection.toggle(
                                selectedIds, song.id,
                            )
                    },
                    onLongPressSelect = { song ->
                        selectionMode = true
                        selectedIds =
                            LibraryBulkSelection.toggle(
                                selectedIds, song.id,
                            )
                    },
                    onDisplayedSongs = {
                        displayedForSelectAll = it
                    },
                    // v4.35: Smart tab's own search.
                    searchQuery = debouncedSmartQuery,
                    onClearSearch = { smartSearchQuery = "" },
                )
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

                // v4.35: Libraries search by playlist name
                // (Urdu-aware); the chip count above stays
                // the honest total.
                val visibleLibraries = remember(
                    libraries, debouncedLibrariesQuery,
                ) {
                    LibraryListLogic.filterByName(
                        libraries, debouncedLibrariesQuery,
                    ) { it.library.name }
                }
                if (libraries.isEmpty()) {
                    EmptyState(
                        icon = Icons.Filled.QueueMusic,
                        text = stringResource(R.string.library_no_libraries),
                    )
                } else if (visibleLibraries.isEmpty()) {
                    EmptyState(
                        icon = Icons.Filled.Search,
                        text = stringResource(
                            R.string.library_no_match,
                            debouncedLibrariesQuery.trim(),
                        ),
                        actionLabel = stringResource(
                            R.string.content_clear_search,
                        ),
                        onAction = {
                            librariesSearchQuery = ""
                        },
                        live = true,
                    )
                } else {
                    val libraryColumns = ResponsiveLayout.gridColumns(
                        LocalConfiguration.current.screenWidthDp,
                    )
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(
                            ResponsiveLayout.gridRows(visibleLibraries, libraryColumns),
                            key = { row -> row.first().library.id },
                            contentType = { "libraryRow" },
                        ) { row ->
                            Row(modifier = Modifier.fillMaxWidth()) {
                                row.forEach { item ->
                                    LibraryCard(
                                        item = item,
                                        onTap = { onLibraryTap(item.library) },
                                        onPlay = { onPlayLibrary(item.library) },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                repeat(libraryColumns - row.size) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    songForArtwork?.let { song ->
        // Re-read from the live list so the dialog always shows
        // the current cover state after an apply.
        val liveSong = songs.firstOrNull { it.id == song.id } ?: song
        CustomArtworkDialog(
            title = liveSong.title,
            currentArtworkPath =
                com.offerpk.musicdownloader.data.CustomArtwork.select(
                    liveSong.customArtworkPath, liveSong.thumbnailPath,
                ) { java.io.File(it).isFile },
            hasCustomArtwork = !liveSong.customArtworkPath.isNullOrBlank(),
            onApply = { uri -> onApplySongArtwork(liveSong, uri) },
            onDismiss = { songForArtwork = null },
        )
    }

    // Metadata editor: pre-fill loads from the row + mp3 tag
    // first, so the dialog never shows a blank album the file
    // actually carries (saving could otherwise erase it).
    LaunchedEffect(songForMetadata) {
        val song = songForMetadata
        metadataInitial = if (song == null) {
            null
        } else {
            onLoadEditorMetadata(song)
        }
    }
    songForMetadata?.let { song ->
        metadataInitial?.let { initial ->
            MetadataEditorDialog(
                song = song,
                initial = initial,
                onSave = { previous, new ->
                    onSaveMetadata(song, previous, new)
                },
                onDismiss = { songForMetadata = null },
            )
        }
    }
    if (showBulkMetadata) {
        BulkMetadataDialog(
            selected = selectedSongs,
            onConfirm = { artist, album ->
                onBulkUpdateMetadata(selectedSongs, artist, album)
                selectionMode = false
                selectedIds = emptySet()
            },
            onDismiss = { showBulkMetadata = false },
        )
    }

    // Missing re-download confirm (v4.36): per-section
    // item counts and every skip bucket named, so the
    // numbers always add up to the selection. Submit
    // re-plans fresh — a file that came back (card
    // remounted, sync finished) is present then and
    // never re-downloaded over.
    redownloadPlan?.let { plan ->
        ResponsiveAlertDialog(
            onDismissRequest = {
                if (!redownloadBusy) redownloadPlan = null
            },
            title = {
                Text(
                    stringResource(
                        R.string.bulk_redownload_title,
                        plan.selectedCount,
                    ),
                )
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (plan.items.isEmpty()) {
                        Text(
                            stringResource(
                                R.string.bulk_redownload_none,
                            ),
                        )
                    } else {
                        plan.countsByCategory().forEach {
                            (category, count) ->
                            Text(
                                stringResource(
                                    R.string
                                        .bulk_redownload_category_count,
                                    stringResource(category.labelRes),
                                    count,
                                ),
                            )
                        }
                        Text(
                            stringResource(
                                R.string.bulk_redownload_gates_note,
                            ),
                            style = MaterialTheme
                                .typography.bodyMedium,
                        )
                    }
                    if (plan.presentCount > 0) {
                        Text(
                            stringResource(
                                R.string.bulk_redownload_present_skip,
                                plan.presentCount,
                            ),
                        )
                    }
                    if (plan.notDownloadableCount > 0) {
                        Text(
                            stringResource(
                                R.string
                                    .bulk_redownload_not_downloadable_skip,
                                plan.notDownloadableCount,
                            ),
                        )
                    }
                    if (plan.unknownCategoryCount > 0) {
                        Text(
                            stringResource(
                                R.string
                                    .bulk_redownload_unknown_skip,
                                plan.unknownCategoryCount,
                            ),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val selected = selectedSongs
                        redownloadBusy = true
                        bulkScope.launch {
                            val fresh =
                                freshRedownloadPlan(selected)
                            val outcomes = if (
                                fresh.items.isEmpty()
                            ) {
                                emptyList()
                            } else {
                                onBulkRedownloadMissing(
                                    fresh.items,
                                )
                            }
                            val counted =
                                LibraryMissingRedownloadPlanner
                                    .countOutcomes(
                                        fresh.items, outcomes,
                                    )
                            // Only accepted rows leave the
                            // selection; skipped and
                            // not-started rows stay.
                            selectedIds =
                                LibraryMissingRedownloadPlanner
                                    .remainingSelection(
                                        selectedIds,
                                        counted.acceptedSongIds,
                                    )
                            if (selectedIds.isEmpty()) {
                                selectionMode = false
                            }
                            redownloadPlan = null
                            redownloadResult = fresh to counted
                            redownloadBusy = false
                        }
                    },
                    enabled = plan.items.isNotEmpty() &&
                        !redownloadBusy,
                ) {
                    Text(
                        stringResource(
                            R.string.bulk_redownload_confirm,
                            plan.items.size,
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { redownloadPlan = null },
                    enabled = !redownloadBusy,
                ) { Text(stringResource(R.string.library_cancel)) }
            },
        )
    }

    // Counted outcome (v4.36): queued / held / already
    // / not started exactly as the engine answered,
    // plus the fresh plan's skip count.
    redownloadResult?.let { (plan, outcomes) ->
        ResponsiveAlertDialog(
            onDismissRequest = { redownloadResult = null },
            title = {
                Text(
                    stringResource(
                        R.string.bulk_redownload_result_title,
                    ),
                )
            },
            text = {
                Text(
                    stringResource(
                        R.string.bulk_redownload_result,
                        outcomes.queued,
                        outcomes.held,
                        outcomes.already,
                        outcomes.notStarted,
                        plan.skipCount,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { redownloadResult = null },
                ) {
                    Text(
                        stringResource(
                            R.string.downloads_feedback_dismiss,
                        ),
                    )
                }
            },
        )
    }

    if (showAutoSortPreview) {
        // Read-only plan, computed only while the preview is open —
        // not on every library emission (position saves included).
        // Nothing moves until the user confirms.
        val autoSortPreview = remember(songs) {
            LibraryAutoSortPlanner.preview(songs)
        }
        ResponsiveAlertDialog(
            onDismissRequest = { showAutoSortPreview = false },
            title = { Text(stringResource(R.string.library_autosort_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.library_autosort_preview))
                    Text(stringResource(R.string.library_autosort_total, autoSortPreview.total))
                    Text(stringResource(R.string.library_autosort_correct, autoSortPreview.unchanged))
                    ContentCategory.entries.forEach { cat ->
                        Text(stringResource(R.string.library_autosort_move_to, stringResource(cat.labelRes), autoSortPreview.countTo(cat)))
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
        ResponsiveAlertDialog(
            onDismissRequest = { songToDelete = null },
            title = { Text(stringResource(R.string.trash_move_title)) },
            text = {
                Text(
                    "${stringResource(R.string.trash_move_body)}\n${song.title}",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onDelete(song)
                    songToDelete = null
                }) { Text(stringResource(R.string.trash_move_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { songToDelete = null }) {
                    Text(stringResource(R.string.library_cancel))
                }
            },
        )
    }

    if (showNewLibrary) {
        ResponsiveAlertDialog(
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
            title = stringResource(R.string.library_add_to_library_title),
            subtitle = song.title,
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

    if (showBulkAddToLibrary) {
        // A playlist is an intentional list, so a mixed-section
        // selection may be added as-is; duplicates are skipped
        // by the repository and reported in the result message.
        AddToLibraryDialog(
            title = stringResource(
                R.string.bulk_add_to_playlist_title,
                selectedSongs.size,
            ),
            subtitle = if (selectionMixed) {
                stringResource(R.string.bulk_playlist_mixed_note)
            } else {
                stringResource(
                    R.string.bulk_selected_count,
                    selectedSongs.size,
                )
            },
            libraries = libraries,
            onPick = { libraryId ->
                onAddSongsToLibrary(libraryId, selectedSongs)
                showBulkAddToLibrary = false
            },
            onCreateNew = { name ->
                onCreateLibraryWithSongs(name, selectedSongs)
                showBulkAddToLibrary = false
            },
            onDismiss = { showBulkAddToLibrary = false },
        )
    }

    if (showBulkCategoryPicker) {
        ResponsiveAlertDialog(
            onDismissRequest = { showBulkCategoryPicker = false },
            title = {
                Text(
                    stringResource(
                        R.string.bulk_move_title,
                        selectedSongs.size,
                    ),
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (selectionMixed) {
                        Text(
                            text = stringResource(
                                R.string.bulk_mixed_warning,
                                selectionCounts[
                                    ContentCategory.SONGS.name
                                ] ?: 0,
                                selectionCounts[
                                    ContentCategory.NAAT.name
                                ] ?: 0,
                                selectionCounts[
                                    ContentCategory.QAWWALI.name
                                ] ?: 0,
                            ),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    ContentCategory.entries.forEach { cat ->
                        val plan = LibraryBulkPlanner.planCategoryChange(
                            selectedSongs,
                            cat,
                        )
                        TextButton(
                            onClick = {
                                showBulkCategoryPicker = false
                                pendingBulkCategory = cat
                            },
                            enabled = plan.toMove.isNotEmpty(),
                        ) {
                            Text(
                                stringResource(
                                    R.string.bulk_move_to_option,
                                    stringResource(cat.labelRes),
                                    plan.toMove.size,
                                    plan.alreadyThere,
                                ),
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showBulkCategoryPicker = false },
                ) { Text(stringResource(R.string.library_cancel)) }
            },
        )
    }

    pendingBulkCategory?.let { target ->
        val plan = LibraryBulkPlanner.planCategoryChange(
            selectedSongs,
            target,
        )
        ResponsiveAlertDialog(
            onDismissRequest = { pendingBulkCategory = null },
            title = {
                Text(
                    stringResource(
                        R.string.bulk_move_confirm_title,
                        plan.toMove.size,
                        stringResource(target.labelRes),
                    ),
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        stringResource(
                            R.string.bulk_move_confirm_body,
                            plan.toMove.size,
                            stringResource(target.labelRes),
                        ),
                    )
                    if (plan.alreadyThere > 0) {
                        Text(
                            stringResource(
                                R.string.bulk_move_already_note,
                                plan.alreadyThere,
                                stringResource(target.labelRes),
                            ),
                        )
                    }
                    if (plan.mixedSource) {
                        Text(
                            text = stringResource(
                                R.string.bulk_mixed_warning,
                                plan.sourceCounts[
                                    ContentCategory.SONGS.name
                                ] ?: 0,
                                plan.sourceCounts[
                                    ContentCategory.NAAT.name
                                ] ?: 0,
                                plan.sourceCounts[
                                    ContentCategory.QAWWALI.name
                                ] ?: 0,
                            ),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Text(stringResource(R.string.bulk_move_queue_note))
                    Text(stringResource(R.string.bulk_move_safe_note))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onBulkMoveCategory(selectedSongs, target)
                        pendingBulkCategory = null
                        selectionMode = false
                        selectedIds = emptySet()
                    },
                    enabled = plan.toMove.isNotEmpty() && !bulkRunning,
                ) {
                    Text(
                        stringResource(
                            R.string.bulk_move_confirm,
                            plan.toMove.size,
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingBulkCategory = null }) {
                    Text(stringResource(R.string.library_cancel))
                }
            },
        )
    }
}

/** One artist / album / genre group row in Browse (v3.18). */
@Composable
private fun BrowseGroupCard(
    group: LibraryBrowseGroup,
    dimension: LibraryBrowseDimension,
    onTap: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            // v4.34: one TalkBack stop for the whole card —
            // name, count and duration read together, then
            // the tap action. No inner button to keep apart.
            .semantics(mergeDescendants = true) {}
            .clickable(role = Role.Button, onClick = onTap),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = when (dimension) {
                    LibraryBrowseDimension.ARTIST -> Icons.Filled.Person
                    LibraryBrowseDimension.ALBUM -> Icons.Filled.Album
                    LibraryBrowseDimension.GENRE -> Icons.Filled.Category
                    LibraryBrowseDimension.YEAR -> Icons.Filled.DateRange
                },
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(32.dp),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp),
            ) {
                Text(
                    text = group.label.ifEmpty {
                        stringResource(
                            when (dimension) {
                                LibraryBrowseDimension.ARTIST ->
                                    R.string.library_unknown_artist
                                LibraryBrowseDimension.ALBUM ->
                                    R.string.browse_unknown_album
                                LibraryBrowseDimension.GENRE ->
                                    R.string.browse_unknown_genre
                                LibraryBrowseDimension.YEAR ->
                                    R.string.browse_unknown_year
                            },
                        )
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(
                        R.string.library_card_count_duration,
                        group.songCount,
                        formatTotalDuration(group.totalDurationSec),
                    ) + if (group.favouriteCount > 0) {
                        " \u2022 " + stringResource(
                            R.string.browse_group_favourites,
                            group.favouriteCount,
                        )
                    } else {
                        ""
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** One custom library: name, song count, play button. Tap opens it. */
@Composable
private fun LibraryCard(
    item: LibraryWithCount,
    onTap: () -> Unit,
    onPlay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            // v4.34: one TalkBack stop for name + count +
            // duration; the Play button below merges its
            // own descendants, so it stays a separate stop
            // and is never swallowed by the card.
            .semantics(mergeDescendants = true) {}
            .clickable(role = Role.Button, onClick = onTap),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlaylistCoverCollage(
                coverPaths =
                    com.offerpk.musicdownloader.data.CustomArtwork.selectPlaylist(
                        item.library.customArtworkPath,
                        PlaylistPolish.coverPathsFromConcat(item.coverPaths),
                    ) { java.io.File(it).isFile },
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
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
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
                modifier = Modifier
                    .size(48.dp)
                    .semantics(mergeDescendants = true) {},
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = stringResource(
                        R.string.library_card_play,
                        item.library.name,
                    ),
                    modifier = Modifier.size(28.dp),
                )
            }
        }
    }
}

/** Pick a library for a song/selection — or create one on the spot. */
@Composable
private fun AddToLibraryDialog(
    title: String,
    subtitle: String,
    libraries: List<LibraryWithCount>,
    onPick: (Long) -> Unit,
    onCreateNew: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var newName by remember { mutableStateOf("") }
    ResponsiveAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                Text(
                    text = subtitle,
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
                                    .heightIn(min = 48.dp)
                                    .clickable(role = Role.Button) {
                                        onPick(item.library.id)
                                    }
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

/** Display title for one smart collection kind. */
@Composable
private fun smartCollectionTitle(kind: SmartCollectionKind): String =
    stringResource(
        when (kind) {
            SmartCollectionKind.RECENTLY_PLAYED ->
                R.string.smart_recently_played
            SmartCollectionKind.MOST_PLAYED -> R.string.smart_most_played
            SmartCollectionKind.NEVER_PLAYED -> R.string.smart_never_played
            SmartCollectionKind.RECENTLY_ADDED ->
                R.string.smart_recently_added
        },
    )

/** Honest empty text for one smart collection kind. */
@Composable
private fun smartCollectionEmpty(kind: SmartCollectionKind): String =
    stringResource(
        when (kind) {
            SmartCollectionKind.RECENTLY_PLAYED ->
                R.string.smart_empty_recently_played
            SmartCollectionKind.MOST_PLAYED ->
                R.string.smart_empty_most_played
            SmartCollectionKind.NEVER_PLAYED ->
                R.string.smart_empty_never_played
            SmartCollectionKind.RECENTLY_ADDED ->
                R.string.smart_empty_recently_added
        },
    )

/**
 * Listening stats + the four smart collections for ONE section
 * (v2.58). Tapping a collection card shows its tracks below;
 * its Play All queues exactly that collection of that section,
 * and tapping a track queues the same collection from that
 * track — never the whole section, never another section.
 */
/** Play-all label resource for the shuffle state (v4.15). */
internal fun playAllLabelRes(shuffleEnabled: Boolean): Int =
    if (shuffleEnabled) {
        R.string.library_play_all_shuffle
    } else {
        R.string.library_play_all
    }

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SmartCollectionsSection(
    goalsAnchor: BringIntoViewRequester? = null,
    aiTaggedKeys: Set<Pair<String, String>> = emptySet(),
    songs: List<Song>,
    section: ContentCategory,
    currentSongId: Long?,
    onPlayAll: (List<Song>) -> Unit,
    shuffleEnabled: Boolean = false,
    onSongTap: (Song, List<Song>, Boolean) -> Unit,
    onToggleFavourite: (Song) -> Unit,
    onDelete: (Song) -> Unit,
    onAddToLibrary: (Song) -> Unit,
    onPlayNext: (Song) -> Unit,
    onAddToQueue: (Song) -> Unit,
    onTrim: (Song) -> Unit,
    onMoveCategory: (Song, ContentCategory) -> Unit,
    onCopyPublic: (Song) -> Unit = {},
    publicCopyRunning: Set<Long> = emptySet(),
    onCustomArtwork: (Song) -> Unit = {},
    onEditMetadata: (Song) -> Unit = {},
    onGoToArtist: (Song) -> Unit = {},
    selectionMode: Boolean = false,
    selectedIds: Set<Long> = emptySet(),
    onToggleSelect: (Song) -> Unit = {},
    onLongPressSelect: (Song) -> Unit = {},
    onDisplayedSongs: (List<Song>) -> Unit = {},
    /** Smart tab's own search (v4.35), already debounced. */
    searchQuery: String = "",
    onClearSearch: () -> Unit = {},
) {
    val stats = remember(songs, section) {
        SmartCollections.stats(songs, section)
    }
    val collections = remember(songs, section) {
        SmartCollections.collections(songs, section)
    }
    // Same library number as the All list (v3.61): computed
    // from the full library, so it never changes per collection.
    val libraryNumbers = remember(songs) {
        LibraryListLogic.numbersBySongId(songs)
    }
    var selectedKind by rememberSaveable {
        mutableStateOf(SmartCollectionKind.RECENTLY_PLAYED)
    }
    val selected = collections.first { it.kind == selectedKind }
    // v4.35: search filters inside the selected
    // collection only, keeping the collection's own
    // order (most played / recently added / …) exactly;
    // badge numbers match too, section-scoped as the
    // collection itself is. Select-all counts this
    // filtered list, never the hidden remainder.
    val filteredSelected = remember(
        selected.songs, searchQuery, libraryNumbers,
    ) {
        LibraryListLogic.filterByQuery(
            selected.songs, searchQuery, libraryNumbers,
        )
    }
    LaunchedEffect(filteredSelected) {
        onDisplayedSongs(filteredSelected)
    }

    // Smart playlists (v2.77): only the rules are stored
    // (SettingsStore); tracks are evaluated live from [songs]
    // below, so the list auto-updates with the library. Manual
    // playlists live in the database and are never touched here.
    val context = LocalContext.current
    val settings = remember { SettingsStore(context) }
    var smartPlaylists by remember {
        mutableStateOf(
            SmartPlaylistRules.decode(settings.smartPlaylists),
        )
    }
    var selectedSmartId by rememberSaveable {
        mutableStateOf<String?>(null)
    }
    var editingSmart by remember {
        mutableStateOf<SmartPlaylist?>(null)
    }
    var showSmartEditor by remember { mutableStateOf(false) }
    var smartToDelete by remember {
        mutableStateOf<SmartPlaylist?>(null)
    }
    var showSmartLimit by remember { mutableStateOf(false) }
    fun persistSmartPlaylists(list: List<SmartPlaylist>) {
        smartPlaylists = SmartPlaylistRules.sanitize(list)
        settings.smartPlaylists =
            SmartPlaylistRules.encode(smartPlaylists)
    }

    // Listening history ledger (v4.55): loaded once
    // for the report card and the Most/Recently row
    // meta, refreshed when the section changes or a
    // new play is counted. Null while loading, so
    // the report never claims an empty history
    // before the real records arrive. Phone-only:
    // the records never leave this device here.
    var ledgerRecords by remember {
        mutableStateOf<List<ListeningDailyRecord>?>(null)
    }
    LaunchedEffect(section, stats.totalPlays) {
        ledgerRecords = withContext(Dispatchers.IO) {
            runCatching {
                ListeningLedgerStore(context).records()
            }.getOrDefault(emptyList())
        }
    }
    val ledgerBySong = remember(ledgerRecords, section) {
        ledgerRecords?.let {
            ListeningHistoryReportPolicy.bySong(it, section)
        } ?: emptyMap()
    }

    LazyColumn(modifier = Modifier.fillMaxSize()) {
        item(key = "smart-stats", contentType = "stats") {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                Column(
                    modifier = Modifier.padding(
                        horizontal = 16.dp,
                        vertical = 12.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(
                            R.string.smart_title,
                            stringResource(section.labelRes),
                        ),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = stringResource(
                            R.string.smart_stats_tracks,
                            stats.totalTracks,
                            formatTotalDuration(stats.totalDurationSec),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = stringResource(
                            R.string.smart_stats_plays,
                            stats.totalPlays,
                            stats.playedTracks,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = stringResource(
                            R.string.smart_stats_never_fav,
                            stats.neverPlayedTracks,
                            stats.favouriteTracks,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = stringResource(R.string.smart_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        item(key = "listening-history", contentType = "history") {
            // Listening history report for THIS section
            // only (v4.55), between the stats card and
            // the goals card: 1/2/6 month periods, top
            // songs and the app/car split, never mixed
            // across Songs / Naat / Qawwali.
            ListeningHistoryCard(
                section = section,
                songs = songs,
                records = ledgerRecords,
            )
        }
        item(key = "listening-goals", contentType = "goals") {
            // Weekly goal + streak for THIS section only (v2.87);
            // minutes are real played seconds, never mixed across
            // Songs / Naat / Qawwali. The anchor lets the goal
            // reminder notification land exactly here (v4.45).
            Box(
                modifier = if (goalsAnchor != null) {
                    Modifier.bringIntoViewRequester(goalsAnchor)
                } else {
                    Modifier
                },
            ) {
                ListeningGoalsCard(section = section)
            }
        }
        smartPlaylistItems(
            aiTaggedKeys = aiTaggedKeys,
            songs = songs,
            section = section,
            playlists = SmartPlaylistRules.inSection(
                smartPlaylists,
                section,
            ),
            selectedId = selectedSmartId,
            currentSongId = currentSongId,
            onSelect = { selectedSmartId = it },
            onNew = {
                editingSmart = null
                showSmartEditor = true
            },
            onEdit = { playlist ->
                editingSmart = playlist
                showSmartEditor = true
            },
            onDelete = { smartToDelete = it },
            onPlayAll = onPlayAll,
            onSongTap = onSongTap,
            onToggleFavourite = onToggleFavourite,
            onDeleteSong = onDelete,
            onAddToLibrary = onAddToLibrary,
            onPlayNext = onPlayNext,
            onAddToQueue = onAddToQueue,
            onTrim = onTrim,
            onMoveCategory = onMoveCategory,
            onCopyPublic = onCopyPublic,
            publicCopyRunning = publicCopyRunning,
            onCustomArtwork = onCustomArtwork,
            onEditMetadata = onEditMetadata,
            onGoToArtist = onGoToArtist,
            // v4.36: Smart search also filters inside the
            // selected smart playlist, badge numbers shared.
            searchQuery = searchQuery,
            libraryNumbers = libraryNumbers,
            onClearSearch = onClearSearch,
        )
        items(
            collections,
            key = { "smart-${it.kind.name}" },
            contentType = { "collection" },
        ) { collection ->
            val isSelectedCollection =
                collection.kind == selectedKind
            val playSongs = if (isSelectedCollection &&
                searchQuery.isNotBlank()
            ) {
                filteredSelected
            } else {
                collection.songs
            }
            SmartCollectionCard(
                collection = collection,
                section = section,
                isSelected = isSelectedCollection,
                onSelect = { selectedKind = collection.kind },
                onPlayAll = { onPlayAll(playSongs) },
                playCount = playSongs.size,
                shuffleEnabled = shuffleEnabled,
            )
        }
        item(key = "smart-selected-title", contentType = "heading") {
            Column {
                Text(
                    text = smartCollectionTitle(selected.kind),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier
                        .padding(
                            start = 16.dp, top = 16.dp, end = 16.dp,
                        )
                        .semantics { heading() },
                )
                if (searchQuery.isNotBlank()) {
                    // v4.35: filtered of total, honestly.
                    Text(
                        text = stringResource(
                            R.string.playlist_search_count,
                            filteredSelected.size,
                            selected.songs.size,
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
                            start = 16.dp, end = 16.dp, top = 4.dp,
                        ),
                    )
                }
            }
        }
        if (selected.songs.isNotEmpty() &&
            filteredSelected.isEmpty()
        ) {
            // v4.35: collection has songs, search matched
            // none — not the collection's own empty text.
            item(key = "smart-search-empty", contentType = "empty") {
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
        } else if (selected.songs.isEmpty()) {
            item(key = "smart-selected-empty", contentType = "empty") {
                Text(
                    text = smartCollectionEmpty(selected.kind),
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
                key = { "smart-song-${it.id}" },
                contentType = { "song" },
            ) { song ->
                SongRow(
                    song = song,
                    isCurrent = song.id == currentSongId,
                    onTap = {
                        if (selectionMode) {
                            onToggleSelect(song)
                        } else {
                            // v4.35: tap queues the filtered
                            // collection exactly as shown.
                            onSongTap(song, filteredSelected, true)
                        }
                    },
                    onLongPress = { onLongPressSelect(song) },
                    selectionMode = selectionMode,
                    isSelected = song.id in selectedIds,
                    onToggleFavourite = { onToggleFavourite(song) },
                    onDelete = { onDelete(song) },
                    onAddToLibrary = onAddToLibrary,
                    onPlayNext = onPlayNext,
                    onAddToQueue = onAddToQueue,
                    onTrim = onTrim,
                    onMoveCategory = onMoveCategory,
            onCopyPublic = onCopyPublic,
            copyPublicRunning =
                song.id in publicCopyRunning,
                    onCustomArtwork = onCustomArtwork,
                    onEditMetadata = onEditMetadata,
                    libraryNumber = libraryNumbers[song.id],
                    isAiDownload = AiTagPolicy.isAiDownload(
                        song, aiTaggedKeys,
                    ),
                    onGoToArtist = onGoToArtist,
                    searchQuery = searchQuery,
                    // Ledger plays + listened time on
                    // the meta line (v4.55), Most /
                    // Recently only. The title keeps
                    // its own two lines above, so at
                    // 360dp the title is never cut for
                    // this; the meta line ellipsises.
                    listeningMeta = if (
                        selected.kind ==
                        SmartCollectionKind.MOST_PLAYED ||
                        selected.kind ==
                        SmartCollectionKind.RECENTLY_PLAYED
                    ) {
                        ledgerBySong[song.id]?.let { top ->
                            stringResource(
                                R.string.history_top_meta,
                                top.plays,
                                formatTotalDuration(
                                    top.listenedMs / 1000L,
                                ),
                            )
                        }
                    } else {
                        null
                    },
                )
            }
        }
    }

    if (showSmartEditor) {
        SmartPlaylistEditorDialog(
            initial = editingSmart,
            defaultCategory = section,
            songs = songs,
            onSave = { playlist ->
                val result = SmartPlaylistRules.saveResult(
                    smartPlaylists, playlist,
                )
                if (result.limitReached) {
                    // Editor stays open with the typed rule;
                    // nothing saved, nothing deleted.
                    showSmartLimit = true
                } else {
                    persistSmartPlaylists(result.playlists)
                    selectedSmartId = playlist.id
                    showSmartEditor = false
                    editingSmart = null
                }
            },
            onDismiss = {
                showSmartEditor = false
                editingSmart = null
            },
        )
    }

    if (showSmartLimit) {
        ResponsiveAlertDialog(
            onDismissRequest = { showSmartLimit = false },
            title = {
                Text(
                    stringResource(
                        R.string.smart_playlist_limit_title,
                    ),
                )
            },
            text = {
                Text(
                    stringResource(
                        R.string.smart_playlist_limit_body,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { showSmartLimit = false },
                ) {
                    Text(stringResource(R.string.library_cancel))
                }
            },
        )
    }

    smartToDelete?.let { playlist ->
        ResponsiveAlertDialog(
            onDismissRequest = { smartToDelete = null },
            title = {
                Text(
                    stringResource(
                        R.string.smart_playlist_delete_title,
                    ),
                )
            },
            text = {
                Text(
                    stringResource(
                        R.string.smart_playlist_delete_body,
                        playlist.name,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        persistSmartPlaylists(
                            SmartPlaylistRules.delete(
                                smartPlaylists,
                                playlist.id,
                            ),
                        )
                        if (selectedSmartId == playlist.id) {
                            selectedSmartId = null
                        }
                        smartToDelete = null
                    },
                ) {
                    Text(
                        stringResource(R.string.smart_playlist_delete),
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { smartToDelete = null }) {
                    Text(stringResource(R.string.library_cancel))
                }
            },
        )
    }
}

/** One collection: title, count + duration, and its own Play All. */
@Composable
private fun SmartCollectionCard(
    collection: SmartCollection,
    section: ContentCategory,
    isSelected: Boolean,
    onSelect: () -> Unit,
    onPlayAll: () -> Unit,
    /** Songs Play will queue (v4.35: filtered while
     *  searching the selected collection). */
    playCount: Int = collection.count,
    shuffleEnabled: Boolean = false,
) {
    val title = smartCollectionTitle(collection.kind)
    val playAllDescription = stringResource(
        R.string.smart_play_all_desc,
        title,
        stringResource(section.labelRes),
    )
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .semantics { selected = isSelected }
            .clickable(role = Role.Button, onClick = onSelect),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = stringResource(
                        R.string.smart_collection_meta,
                        collection.count,
                        formatTotalDuration(collection.totalDurationSec),
                    ) + if (
                        collection.kind ==
                        SmartCollectionKind.RECENTLY_PLAYED ||
                        collection.kind == SmartCollectionKind.MOST_PLAYED
                    ) {
                        " • " + stringResource(
                            R.string.smart_collection_plays,
                            collection.totalPlays,
                        )
                    } else {
                        ""
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Button(
                onClick = onPlayAll,
                enabled = playCount > 0,
                modifier = Modifier.semantics {
                    contentDescription = playAllDescription
                },
            ) {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = null,
                )
                Text(
                    text = stringResource(
                        R.string.library_play_all_scoped,
                        stringResource(
                            playAllLabelRes(shuffleEnabled),
                        ),
                        stringResource(section.labelRes),
                        playCount,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
    }
}


/**
 * One tab's search debounce (v4.35): typing waits a
 * short pause before re-filtering; clearing applies at
 * once so the full list returns without a laggy beat.
 * Each tab calls this with its own query.
 */
@Composable
private fun rememberDebouncedQuery(query: String): String {
    var debounced by remember { mutableStateOf(query) }
    LaunchedEffect(query) {
        if (query.isEmpty()) {
            debounced = ""
        } else {
            delay(LibraryListLogic.SEARCH_DEBOUNCE_MS)
            debounced = query
        }
    }
    return debounced
}

/** Sort chips (v4.32): one row, scrolls at 360dp. */
@Composable
private fun LibrarySortChips(
    sort: LibrarySort,
    onSort: (LibrarySort) -> Unit,
) {
    val choices = listOf(
        LibrarySort.NEWEST to R.string.library_sort_newest,
        LibrarySort.TITLE to R.string.library_sort_title,
        LibrarySort.ARTIST to R.string.library_sort_artist,
        LibrarySort.MOST_PLAYED to
            R.string.library_sort_most_played,
        LibrarySort.RECENTLY_PLAYED to
            R.string.library_sort_recently_played,
        LibrarySort.DURATION to
            R.string.library_sort_duration,
        LibrarySort.OLDEST to
            R.string.library_sort_oldest,
        LibrarySort.LONGEST to
            R.string.library_sort_longest,
        // v4.35 metadata sorts, unknown last.
        LibrarySort.ALBUM to R.string.library_sort_album,
        LibrarySort.YEAR to R.string.library_sort_year,
        LibrarySort.FAVOURITES_FIRST to
            R.string.library_sort_favourites_first,
    )
    SelectedChipScrollRow(
        selectedIndex = choices.indexOfFirst { it.first == sort }
            .coerceAtLeast(0),
        topPadding = 0.dp,
        bottomPadding = 12.dp,
    ) { chipModifier ->
        choices.forEachIndexed { index, (choice, labelRes) ->
            FilterChip(
                selected = sort == choice,
                onClick = { onSort(choice) },
                label = { Text(stringResource(labelRes)) },
                modifier = chipModifier(index),
            )
        }
    }
}

/**
 * Cross-section hint block (v4.51 Enh5): full-width
 * buttons naming the other section and its match
 * count; tapping switches section (or Favourites to
 * All) with the search query kept, so the match is
 * one tap away and the lists still never mix. An
 * unknown-section match is named as unknown with no
 * button — there is no section to open for it. One
 * TalkBack stop per button, count inside the name;
 * 360dp and RTL keep full-width targets.
 */
@Composable
private fun CrossSectionHintBlock(
    hints: LibraryCrossHints,
    favouritesOnly: Boolean,
    onOpenSection: (ContentCategory) -> Unit,
    onOpenAll: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        hints.other.forEach { hint ->
            val label = stringResource(
                if (favouritesOnly) {
                    R.string
                        .v451c_library_cross_favourites_button
                } else {
                    R.string.v451c_library_cross_button
                },
                stringResource(hint.section.labelRes),
                hint.count,
            )
            OutlinedButton(
                onClick = { onOpenSection(hint.section) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .semantics {
                        contentDescription = label
                    },
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography
                        .bodyLarge,
                )
            }
        }
        if (favouritesOnly &&
            hints.sameSectionAllCount > 0
        ) {
            val label = stringResource(
                R.string.v451c_library_cross_all_button,
                hints.sameSectionAllCount,
            )
            OutlinedButton(
                onClick = onOpenAll,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .semantics {
                        contentDescription = label
                    },
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography
                        .bodyLarge,
                )
            }
        }
        if (hints.unknownCount > 0) {
            Text(
                text = stringResource(
                    R.string.v451c_library_cross_unknown,
                    hints.unknownCount,
                ),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme
                    .onSurfaceVariant,
                modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                },
            )
        }
    }
}
