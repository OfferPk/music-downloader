package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.EffectiveAppLanguage
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.SongRepository
import com.offerpk.musicdownloader.download.AudioTrimmer
import com.offerpk.musicdownloader.download.RemixParams
import com.offerpk.musicdownloader.download.RemixPreset
import com.offerpk.musicdownloader.playback.AmbientMixer
import com.offerpk.musicdownloader.playback.AmbientSound
import com.offerpk.musicdownloader.playback.BidiTitle
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioBrowseQuery
import com.offerpk.musicdownloader.playback.RadioCacheEntry
import com.offerpk.musicdownloader.playback.RadioCategory
import com.offerpk.musicdownloader.playback.RadioCountries
import com.offerpk.musicdownloader.playback.RadioStation
import com.offerpk.musicdownloader.playback.radioMediaId
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One ambient mixer for the whole app (v3.58). */
object AmbientMixerHolder {
    val mixer = AmbientMixer()
}

enum class ToolsNewTab { REMIX, RADIO, AMBIENT, AUTO_DJ }

@Composable
fun ToolsStudioNewScreen(
    tab: ToolsNewTab,
    songs: List<Song>,
    settings: SettingsStore,
    repository: SongRepository,
    playerViewModel: PlayerViewModel,
    onBack: () -> Unit,
    libraries: List<com.offerpk.musicdownloader.data.LibraryWithCount> =
        emptyList(),
    libraryRepository: com.offerpk.musicdownloader.data
        .LibraryRepository? = null,
    autoDjAnalysis: com.offerpk.musicdownloader.playback
        .AutoDjAnalysisManager? = null,
    onSavePlaylist: (String, List<Song>) -> Unit = { _, _ -> },
) {
    if (tab == ToolsNewTab.RADIO) {
        // Radio owns a LazyColumn (v3.82): composing every
        // station in a scroll Column caused overlap/ghosting.
        LiveRadioSection(settings, playerViewModel, onBack)
        return
    }
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OutlinedButton(onClick = onBack) {
            Text(stringResource(R.string.common_back_arrow))
        }
        when (tab) {
            ToolsNewTab.REMIX -> RemixLabSection(songs, repository, playerViewModel)
            ToolsNewTab.RADIO -> Unit
            ToolsNewTab.AMBIENT -> AmbientSection(settings)
            ToolsNewTab.AUTO_DJ -> if (
                libraryRepository != null && autoDjAnalysis != null
            ) {
                AutoDjSection(
                    songs = songs,
                    libraries = libraries,
                    libraryRepository = libraryRepository,
                    settings = settings,
                    analysis = autoDjAnalysis,
                    playerViewModel = playerViewModel,
                    onSavePlaylist = onSavePlaylist,
                )
            }
        }
    }
}

// ---------------- Remix Lab ----------------

@Composable
private fun RemixLabSection(
    songs: List<Song>,
    repository: SongRepository,
    playerViewModel: PlayerViewModel,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf<Song?>(null) }
    // v3.80: preset identity is the enum, never the
    // localized label (language switch kept selection).
    var selectedPreset by remember {
        mutableStateOf<RemixPreset?>(RemixPreset.SLOWED_REVERB)
    }
    var remixQuery by rememberSaveable { mutableStateOf("") }
    var remixCategory by rememberSaveable {
        mutableStateOf<String?>(null)
    }
    var params by remember { mutableStateOf(RemixPreset.SLOWED_REVERB.params) }
    var progress by remember { mutableStateOf<Int?>(null) }
    var messageRes by remember { mutableStateOf<Int?>(null) }
    var madeFile by remember { mutableStateOf<File?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var cancelled by remember { mutableStateOf(false) }

    Text(stringResource(R.string.tools_remix_title))
    Text(stringResource(R.string.remix_pick_song))
    // v3.80: search + category chips; remix always saves
    // in the song's own category (hard line).
    OutlinedTextField(
        value = remixQuery,
        onValueChange = { remixQuery = it },
        label = { Text(stringResource(R.string.remix_search_hint)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.horizontalScroll(rememberScrollState()),
    ) {
        FilterChip(
            selected = remixCategory == null,
            onClick = { remixCategory = null },
            label = { Text(stringResource(R.string.remix_all)) },
        )
        listOf("SONGS", "NAAT", "QAWWALI").forEach { cat ->
            FilterChip(
                selected = remixCategory == cat,
                onClick = { remixCategory = cat },
                label = {
                    Text(
                        localizedCategoryLabel(
                            com.offerpk.musicdownloader.data
                                .ContentCategory.fromName(cat),
                        ),
                    )
                },
            )
        }
    }
    // v4.28: remembered filter (slider ticks must not
    // re-filter the library) + honest showing count.
    val remixMatches = remember(songs, remixQuery, remixCategory) {
        val remixTokens = LibrarySearchText.tokens(remixQuery)
        songs.filter { song ->
            (remixCategory == null ||
                song.category == remixCategory) &&
                LibrarySearchText.matches(song, remixTokens)
        }
    }
    if (remixMatches.size > 50) {
        Text(
            stringResource(
                R.string.remix_showing_count,
                50, remixMatches.size,
            ),
        )
    }
    remixMatches.take(50).forEach { song ->
        Card(
            modifier = Modifier.fillMaxWidth()
                .heightIn(min = 48.dp)
                .selectable(
                    selected = selected?.id == song.id,
                    role = Role.RadioButton,
                ) { selected = song },
        ) {
            Text(
                text = (if (selected?.id == song.id) "● " else "○ ") +
                    song.title + " — " + (
                        com.offerpk.musicdownloader.data
                            .ContentCategory
                            .parseStrict(song.category)
                            ?.let { localizedCategoryLabel(it) }
                            ?: song.category
                        ),
                modifier = Modifier.padding(12.dp),
            )
        }
    }
    val presets = listOf(
        RemixPreset.SLOWED_REVERB to R.string.remix_preset_slowed,
        RemixPreset.SURROUND_8D to R.string.remix_preset_8d,
        RemixPreset.CAR_BASS to R.string.remix_preset_bass,
        RemixPreset.LOFI_WARM to R.string.remix_preset_lofi,
        RemixPreset.NIGHTCORE to R.string.remix_preset_nightcore,
    )
    presets.forEach { (preset, label) ->
        val name = stringResource(label)
        FilterChip(
            selected = selectedPreset == preset,
            onClick = { selectedPreset = preset; params = preset.params },
            label = { Text(name) },
        )
    }
    val speedLabel =
        stringResource(R.string.remix_speed, params.speed)
    Text(speedLabel)
    MediaLtr { // v4.25: media slider LTR in Urdu RTL
        Slider(
            value = params.speed,
            onValueChange = { params = params.copy(speed = it) },
            valueRange = 0.70f..1.30f,
            modifier = Modifier.semantics {
                contentDescription = speedLabel
            },
        )
    }
    val reverbLabel =
        stringResource(R.string.remix_reverb, params.reverb)
    Text(reverbLabel)
    MediaLtr { // v4.25: media slider LTR in Urdu RTL
        Slider(
            value = params.reverb.toFloat(),
            onValueChange = { params = params.copy(reverb = it.toInt()) },
            valueRange = 0f..100f,
            modifier = Modifier.semantics {
                contentDescription = reverbLabel
            },
        )
    }
    val bassLabel =
        stringResource(R.string.remix_bass, params.bass)
    Text(bassLabel)
    MediaLtr { // v4.25: media slider LTR in Urdu RTL
        Slider(
            value = params.bass.toFloat(),
            onValueChange = { params = params.copy(bass = it.toInt()) },
            valueRange = 0f..100f,
            modifier = Modifier.semantics {
                contentDescription = bassLabel
            },
        )
    }
    OutlinedButton(onClick = {
        params = RemixParams(); selectedPreset = null
    }) { Text(stringResource(R.string.remix_reset)) }

    progress?.let { pct ->
        LinearProgressIndicator(progress = { pct / 100f }, modifier = Modifier.fillMaxWidth())
        Text(stringResource(R.string.remix_making, pct))
        OutlinedButton(onClick = { cancelled = true; job?.cancel() }) {
            Text(stringResource(R.string.remix_cancel))
        }
    }
    messageRes?.let {
        Text(
            stringResource(it),
            modifier = Modifier.semantics {
                liveRegion = LiveRegionMode.Polite
            },
        )
    }

    fun make(previewOnly: Boolean) {
        val song = selected ?: return
        cancelled = false
        progress = 0
        messageRes = null
        job = scope.launch {
            val result = withContext(Dispatchers.IO) {
                val source = File(song.filePath)
                val dir = source.parentFile ?: context.filesDir
                // v4.39: Urdu title stem kept in Urdu
                // script; suffix is the localized preset
                // name, never the enum constant.
                val suffix = selectedPreset?.let { preset ->
                    context.getString(
                        presets.first { it.first == preset }.second,
                    )
                } ?: context.getString(
                    R.string.file_stem_fallback_remix,
                )
                val stem = com.offerpk.musicdownloader.download
                    .PublicFileName.derivedStem(
                        song.title, suffix,
                        context.getString(
                            R.string.file_stem_fallback_remix,
                        ),
                    )
                val previewStem = stem + " " + context.getString(
                    R.string.file_suffix_preview,
                )
                val output = AudioTrimmer.uniqueClipFile(
                    if (previewOnly) context.cacheDir else dir,
                    if (previewOnly) previewStem else stem,
                    "m4a",
                )
                var ok = AudioTrimmer.remixToM4a(
                    source, output, params.sanitized(),
                    limitMs = if (previewOnly) 15_000L else null,
                    onProgress = { pct -> progress = pct },
                    cancelled = { cancelled },
                )
                var outFile = output
                if (!ok && !cancelled) {
                    val wav = AudioTrimmer.uniqueClipFile(
                        if (previewOnly) context.cacheDir else dir,
                        if (previewOnly) previewStem else stem,
                        "wav",
                    )
                    ok = AudioTrimmer.remixToWav(
                        source, wav, params.sanitized(),
                        limitMs = if (previewOnly) 15_000L else null,
                        onProgress = { pct -> progress = pct },
                        cancelled = { cancelled },
                    )
                    outFile = wav
                }
                if (ok && !previewOnly) {
                    repository.addSong(
                        song.copy(
                            id = 0,
                            videoId = song.videoId + "-remix-" +
                                System.currentTimeMillis(),
                            title = song.title + " (" + suffix + ")",
                            filePath = outFile.absolutePath,
                            durationSec = (song.durationSec /
                                params.sanitized().speed).toLong(),
                            isFavourite = false,
                            favoritedAt = null,
                            sourceHash = null,
                            playCount = 0,
                            lastPlayedAt = null,
                            lastPositionMs = 0,
                            loudnessLufs = null,
                            loudnessPeakDbfs = null,
                            loudnessMeasuredAt = null,
                            loudnessFileSize = null,
                            loudnessFileModifiedAt = null,
                            trashedAt = null,
                            trashOriginalPath = null,
                        ),
                    )
                }
                if (ok) outFile else null
            }
            progress = null
            if (result != null) {
                madeFile = result
                if (previewOnly) {
                    playerViewModel.playPreviewFile(result, song.title)
                } else {
                    messageRes = R.string.remix_done
                }
            } else if (!cancelled) {
                messageRes = R.string.remix_failed
            }
        }
    }

    selected?.let { song ->
        Text(
            text = stringResource(R.string.remix_pick_song) +
                ": " + song.title,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = { make(previewOnly = true) },
            enabled = selected != null && progress == null,
        ) { Text(stringResource(R.string.remix_preview)) }
        Button(
            onClick = { make(previewOnly = false) },
            enabled = selected != null && progress == null,
        ) { Text(stringResource(R.string.remix_make)) }
    }
    madeFile?.let { file ->
        OutlinedButton(onClick = {
            shareClipToWhatsApp(context, file, file.nameWithoutExtension)
        }) { Text(stringResource(R.string.remix_share_whatsapp)) }
    }
}

// ---------------- Live Radio ----------------

/**
 * Front-door World Radio card (v3.67), shown at the top of the
 * Download and Library screens: one tap goes straight to the
 * radio screen. The Tools & Studio entry stays as well, and no
 * eighth bottom tab is added — seven tabs already fill 360px.
 * Navigation only; tapping never starts or stops playback.
 */
@Composable
fun WorldRadioEntryCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val title = stringResource(R.string.tools_radio_title)
    val subtitle = stringResource(R.string.radio_entry_sub)
    Card(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable(role = Role.Button) { onClick() }
            // One TalkBack stop (v4.48 Enh4): title and
            // subtitle speak together as the button's
            // name; the emoji and chevron below are
            // decoration and stay silent instead of
            // adding their own stops ("radio emoji",
            // "greater-than") on the way through.
            .semantics(mergeDescendants = true) {
                contentDescription = title + ". " + subtitle
            },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "📻",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.clearAndSetSemantics {},
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = if (
                    LocalLayoutDirection.current ==
                    LayoutDirection.Rtl
                ) {
                    "‹"
                } else {
                    "›"
                },
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
    }
}

/**
 * World Live Radio (v3.58 engine, v3.67 browsing): country chips
 * with Pakistan first, category chips, and search over name,
 * country, tag and language. One tap plays through the existing
 * player, so background, lock screen, Car Mode and Sleep Timer
 * keep working. The last list per browse is cached: reopening
 * shows it at once, and offline it stays with a clear note
 * instead of an empty screen. Radio never touches the Library —
 * nothing is saved, moved or deleted there.
 */
@Composable
private fun LiveRadioSection(
    settings: SettingsStore,
    playerViewModel: PlayerViewModel,
    onBack: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    // Browsing state survives rotation/process death; the typed
    // search only applies when Search is tapped, so half-typed
    // words never fire requests or change the cache key.
    var countryCode by rememberSaveable { mutableStateOf<String?>("PK") }
    var categoryName by rememberSaveable {
        mutableStateOf(RadioCategory.ALL.name)
    }
    val category = RadioCategory.entries
        .firstOrNull { it.name == categoryName } ?: RadioCategory.ALL
    var query by rememberSaveable { mutableStateOf("") }
    var appliedSearch by rememberSaveable { mutableStateOf("") }
    var stations by remember { mutableStateOf<List<RadioStation>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var loadMoreFailed by remember { mutableStateOf(false) }
    // v4.29: partial load-more made no progress (same
    // offset, no new station) — stop offering the same
    // tap forever and say so plainly.
    var loadMoreNoProgress by remember {
        mutableStateOf(false)
    }
    var offlineCache by remember { mutableStateOf(false) }
    var partialResults by remember { mutableStateOf(false) }
    var favouritesFull by remember { mutableStateOf(false) }
    var cacheSavedAtMs by remember { mutableStateOf(0L) }
    var hasMore by remember { mutableStateOf(false) }
    var nextOffset by remember { mutableIntStateOf(0) }
    var favourites by remember {
        // Deduped on load (v3.71): the same station saved
        // twice under different uuids shows once.
        mutableStateOf(
            RadioListLogic.dedupe(
                RadioBrowser.decodeStations(
                    settings.radioFavouritesRaw,
                ),
            ),
        )
    }
    // A newer browse supersedes an older in-flight one, so a slow
    // answer for a chip the user already left can never overwrite
    // the list they are looking at.
    var generation by remember { mutableIntStateOf(0) }
    var inFlightKey by remember { mutableStateOf<String?>(null) }
    val radio by playerViewModel.radio.collectAsStateWithLifecycle()
    // Recent stations + ICY title + sleep countdown (v4.34).
    val radioRecent by playerViewModel.radioRecent
        .collectAsStateWithLifecycle()
    val radioNowPlaying by playerViewModel.radioNowPlaying
        .collectAsStateWithLifecycle()
    val sleepRemainingMs by playerViewModel.sleepRemainingMs
        .collectAsStateWithLifecycle()
    val sleepEndOfTrack by playerViewModel.sleepEndOfTrack
        .collectAsStateWithLifecycle()
    val playerError by playerViewModel.playerError.collectAsStateWithLifecycle()
    val playbackState by playerViewModel.playbackState
        .collectAsStateWithLifecycle()
    val isPlaying by playerViewModel.isPlaying
        .collectAsStateWithLifecycle()
    // Buffering truth (v4.38): remember which station
    // already reached READY, so a later BUFFERING is a
    // rebuffer ("Buffering"), not a first "Connecting".
    // Keyed by uuid+URL: a healed URL starts fresh.
    var readyStationKey by rememberSaveable {
        mutableStateOf<String?>(null)
    }
    val radioKey = radio?.let {
        it.uuid + "|" + it.streamUrl
    }
    LaunchedEffect(playbackState, radioKey) {
        if (playbackState ==
            RadioPlaybackPolicy.STATE_READY &&
            radioKey != null
        ) {
            readyStationKey = radioKey
        }
    }
    val radioState = RadioPlaybackPolicy.state(
        hasStation = radio != null,
        playbackState = playbackState,
        isPlaying = isPlaying,
        hasError = playerError != null,
        everReady = radioKey != null &&
            readyStationKey == radioKey,
    )
    // Favourite heal lives in PlaybackService (v4.38),
    // so it also runs in the background; this screen
    // no longer races it. The service merges the healed
    // URL into stored favourites — re-read them when
    // playback recovers so this screen never shows (or
    // re-saves) the dead URL over the healed one. A
    // toggle/browse save on this screen writes storage
    // and state together, so adopting storage only ever
    // picks up the service's heal.
    LaunchedEffect(
        playbackState, playerError, radio?.streamUrl,
    ) {
        val stored = RadioListLogic.dedupe(
            RadioBrowser.decodeStations(
                settings.radioFavouritesRaw,
            ),
        )
        if (stored != favourites) {
            favourites = stored
        }
        // Browse list heal adoption (v4.45): the
        // shown stations take the healed URL from
        // the stored favourites / refreshed browse
        // cache in place — order/count unchanged —
        // so this screen never shows, plays or
        // re-saves the dead URL after a heal.
        if (stations.isNotEmpty()) {
            val cacheStations = RadioBrowser
                .decodeCache(settings.radioCacheRaw)
                .flatMap { it.stations }
            val adopted = RadioBrowser
                .adoptHealedStations(
                    stations, stored + cacheStations,
                )
            if (adopted != stations) {
                stations = adopted
            }
        }
    }

    fun saveFavourites(next: List<RadioStation>) {
        val deduped = RadioListLogic.dedupe(next)
        // Cap truth (v3.94): decode keeps 200, so a 201st
        // favourite must be refused loudly, not vanish on
        // restart. Removal always works.
        if (deduped.size > RadioBrowser.MAX_FAVOURITES &&
            deduped.size > favourites.size
        ) {
            favouritesFull = true
            return
        }
        favouritesFull = false
        favourites = deduped
        settings.radioFavouritesRaw =
            RadioBrowser.encodeStations(deduped)
    }

    fun load(
        country: String?,
        cat: RadioCategory,
        search: String,
        offset: Int,
        reset: Boolean,
        force: Boolean = false,
    ) {
        val browse = RadioBrowseQuery(country, cat, search, offset)
        val flightKey = browse.cacheKey + "|" + offset
        // Double-tap guard: the same page already loading is not
        // requested twice. A different browse still supersedes.
        if (inFlightKey == flightKey) return
        inFlightKey = flightKey
        val myGeneration = ++generation
        val cachedEntry = if (reset) {
            RadioBrowser.cachedEntry(
                RadioBrowser.decodeCache(settings.radioCacheRaw),
                browse,
            )
        } else {
            null
        }
        val cached = cachedEntry?.stations ?: emptyList()
        if (reset) {
            cacheSavedAtMs = cachedEntry?.savedAtMs ?: 0L
        }
        if (reset) {
            // Instant reopen (v3.82): cache shows at once with
            // NO Loading spinner; a fresh cache (30 min) is
            // not fetched again at all, so Back never reloads.
            stations = cached
            loadMoreNoProgress = false
            hasMore = cachedEntry?.hasMore ?: false
            nextOffset = cachedEntry?.nextOffset ?: 0
            failed = false
            offlineCache = false
            partialResults = cachedEntry?.partial ?: false
            loading = cached.isEmpty()
            // v4.07: a superseded load-more must not leave
            // the button stuck on Loading forever.
            loadingMore = false
            if (!force && cached.isNotEmpty() &&
                RadioPlaybackPolicy.cacheIsFresh(
                    cacheSavedAtMs,
                    System.currentTimeMillis(),
                    partial = cachedEntry?.partial ?: false,
                )
            ) {
                inFlightKey = null
                return
            }
        } else {
            loadingMore = true
        }
        loadMoreFailed = false
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { RadioBrowser.fetchPage(browse) }
            }
            if (myGeneration != generation) return@launch
            inFlightKey = null
            loading = false
            loadingMore = false
            result.onSuccess { page ->
                val merged = if (reset) {
                    page.stations
                } else {
                    RadioBrowser.mergeStations(stations, page.stations)
                }
                // v4.29 no-progress truth: a partial page
                // that added no station and did not advance
                // the offset would repeat identically on
                // every Load More tap. Keep the list, stop
                // the loop, and tell the user plainly. A
                // fresh browse/retry starts clean.
                val noProgress = !reset && page.partial &&
                    merged.size <= stations.size &&
                    page.nextOffset <= offset
                loadMoreNoProgress = noProgress
                stations = merged
                // v4.21: a favourite whose stream URL moved
                // heals from the browse page instead of playing
                // a dead URL forever.
                val refreshedFavourites =
                    RadioBrowser.refreshFavourites(
                        favourites, page.stations,
                    )
                if (refreshedFavourites != favourites) {
                    saveFavourites(refreshedFavourites)
                }
                hasMore = page.hasMore && !noProgress
                nextOffset = page.nextOffset
                failed = false
                offlineCache = false
                partialResults = page.partial
                // Cache the whole shown list for this browse, so
                // offline reopening keeps load-more results too.
                // v4.05: a partial page never replaces a
                // larger complete cached list.
                if (!page.partial || merged.size >= cached.size) {
                    settings.radioCacheRaw =
                        RadioBrowser.encodeCache(
                            RadioBrowser.upsertCache(
                                RadioBrowser.decodeCache(
                                    settings.radioCacheRaw,
                                ),
                                RadioCacheEntry(
                                    key = browse.cacheKey,
                                    savedAtMs =
                                        System.currentTimeMillis(),
                                    stations = merged,
                                    hasMore = page.hasMore &&
                                        !noProgress,
                                    nextOffset = page.nextOffset,
                                    pageStep = page.pageStep,
                                    partial = page.partial,
                                ),
                            ),
                        )
                }
            }.onFailure {
                when {
                    !reset -> loadMoreFailed = true
                    cached.isNotEmpty() -> {
                        stations = cached
                        offlineCache = true
                        failed = false
                    }
                    else -> {
                        stations = emptyList()
                        failed = true
                        offlineCache = false
                    }
                }
            }
        }
    }

    fun browse(
        country: String?,
        cat: RadioCategory,
        search: String,
        force: Boolean = false,
    ) {
        countryCode = country
        categoryName = cat.name
        appliedSearch = search.trim()
        load(
            country, cat, search.trim(),
            offset = 0, reset = true, force = force,
        )
    }

    LaunchedEffect(Unit) {
        load(countryCode, category, appliedSearch, offset = 0, reset = true)
    }
    // Recent first (v4.34), deduped: favourites and browse
    // results below never repeat a station already shown in
    // Recent, so one station appears once on the screen.
    val shownRecent = visibleRecentStations(
        radioRecent, appliedSearch,
    )
    val shownFavourites = RadioBrowser.excludingStations(
        RadioListLogic.visibleFavourites(
            favourites, appliedSearch,
        ),
        shownRecent,
    )
    val shownStations = RadioListLogic.visibleStations(
        stations, shownFavourites + shownRecent,
    )
    val visibleStationCount =
        shownStations.size + shownFavourites.size +
            shownRecent.size

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
    item(key = "radio-header") {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    OutlinedButton(onClick = onBack) {
        Text(stringResource(R.string.common_back_arrow))
    }
    Text(
        text = stringResource(R.string.tools_radio_title),
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.semantics { heading() },
    )
    Text(
        text = stringResource(R.string.radio_https_note),
        style = MaterialTheme.typography.bodySmall,
    )

    val searchLabel = stringResource(R.string.radio_search_button)
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text(stringResource(R.string.radio_search_hint)) },
            modifier = Modifier.weight(1f),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(
                onSearch = { browse(countryCode, category, query) },
            ),
        )
        Button(
            onClick = { browse(countryCode, category, query) },
            modifier = Modifier
                .sizeIn(minWidth = 56.dp, minHeight = 48.dp)
                .semantics { contentDescription = searchLabel },
        ) {
            Icon(
                imageVector = Icons.Filled.Search,
                contentDescription = null,
            )
        }
    }
    if (query.isNotBlank() || appliedSearch.isNotBlank()) {
        OutlinedButton(
            onClick = {
                query = ""
                browse(countryCode, category, "")
            },
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.radio_clear_search)) }
    }

    // Country browsing: Pakistan first, then All countries, then
    // the common countries. One horizontally scrolling row, so
    // 360px and Urdu RTL never squeeze or clip a chip name.
    Text(
        text = stringResource(R.string.radio_country_label),
        style = MaterialTheme.typography.labelLarge,
    )
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val pakistan = RadioCountries.list.first()
        FilterChip(
            selected = countryCode == pakistan.code,
            onClick = { browse(pakistan.code, category, appliedSearch) },
            label = {
                        Text(
                            stringResource(pakistan.labelRes),
                            maxLines = 1,
                        )
                    },
            modifier = Modifier.heightIn(min = 48.dp),
        )
        FilterChip(
            selected = countryCode == null,
            onClick = { browse(null, category, appliedSearch) },
            label = {
                Text(
                    stringResource(R.string.radio_all_countries),
                    maxLines = 1,
                )
            },
            modifier = Modifier.heightIn(min = 48.dp),
        )
        RadioCountries.list.drop(1).forEach { country ->
            FilterChip(
                selected = countryCode == country.code,
                onClick = { browse(country.code, category, appliedSearch) },
                label = {
                            Text(
                                stringResource(country.labelRes),
                                maxLines = 1,
                            )
                        },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }

    // Category browsing, same one-row scrolling shape.
    Text(
        text = stringResource(R.string.radio_category_label),
        style = MaterialTheme.typography.labelLarge,
    )
    val categories = listOf(
        RadioCategory.ALL to R.string.radio_category_all,
        RadioCategory.NEWS to R.string.radio_chip_news,
        RadioCategory.SPORTS to R.string.radio_chip_sports,
        RadioCategory.ISLAMIC to R.string.radio_chip_islamic,
        RadioCategory.PUNJABI to R.string.radio_chip_punjabi,
        RadioCategory.URDU to R.string.radio_chip_urdu,
        RadioCategory.HINDI to R.string.radio_chip_hindi,
        RadioCategory.LOFI to R.string.radio_chip_lofi,
        RadioCategory.CLASSICAL to R.string.radio_chip_classical,
        RadioCategory.JAZZ to R.string.radio_chip_jazz,
        RadioCategory.ROCK to R.string.radio_chip_rock,
        RadioCategory.POP to R.string.radio_chip_pop,
    )
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        categories.forEach { (cat, label) ->
            FilterChip(
                selected = category == cat,
                onClick = { browse(countryCode, cat, appliedSearch) },
                label = { Text(stringResource(label), maxLines = 1) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }

    // Now playing: clear name, Stop, favourite, and — when the
    // station is off — a plain message with retry / another
    // station, never a silent failure.
    radio?.let { current ->
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(
                        R.string.radio_now_playing, current.name,
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                // ICY now-playing line (v4.34), under the
                // station name: mediaId-bound, sanitized by
                // displayTitle, bidi-wrapped, and dropped
                // when it only repeats the station. It never
                // decides a category and is stored nowhere.
                val icyTitle = radioNowPlaying
                    ?.takeIf {
                        it.mediaId == current.radioMediaId()
                    }
                    ?.title
                    ?.let {
                        RadioListLogic.displayTitle(
                            it, current.name,
                        )
                    }
                    ?.takeIf {
                        it.isNotBlank() &&
                            !it.equals(current.name, true)
                    }
                if (icyTitle != null) {
                    Text(
                        text = stringResource(
                            R.string.radio_icy_now_playing,
                            BidiTitle.wrap(icyTitle),
                        ),
                        style = MaterialTheme.typography
                            .bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val subtitle = stationSubtitle(current)
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                LiveStatusText(
                    text = stringResource(
                        when (radioState) {
                            RadioPlaybackUiState.LOADING ->
                                R.string.radio_connecting
                            RadioPlaybackUiState.BUFFERING ->
                                R.string.radio_buffering
                            RadioPlaybackUiState.PLAYING ->
                                R.string.radio_playing_badge
                            RadioPlaybackUiState.PAUSED ->
                                R.string.radio_paused
                            RadioPlaybackUiState.FAILED ->
                                R.string.radio_station_off
                            RadioPlaybackUiState.NONE ->
                                R.string.radio_connecting
                        },
                    ),
                    assertive =
                        radioState == RadioPlaybackUiState.FAILED,
                )
                // Sleep countdown on the radio card (v4.34):
                // the same sleep_in wording as Now Playing,
                // so radio listening shows when it will stop.
                if (sleepRemainingMs != null) {
                    Text(
                        text = stringResource(
                            R.string.sleep_in,
                            formatDurationMillis(sleepRemainingMs ?: 0L),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else if (sleepEndOfTrack) {
                    Text(
                        text = stringResource(
                            R.string.sleep_end_of_track,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                // ENDED-without-error also earns Retry
                // (v3.91): FAILED state, not only a
                // player error object.
                if (radioState ==
                    RadioPlaybackUiState.FAILED
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { playerViewModel.playRadio(current) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(stringResource(R.string.radio_retry)) }
                        OutlinedButton(
                            onClick = {
                                val pool = RadioBrowser.mergeStations(
                                    stations, favourites,
                                )
                                val next = RadioBrowser.nextStation(
                                    pool, current,
                                )
                                if (next != null) {
                                    playerViewModel.playRadio(next)
                                } else {
                                    playerViewModel.stopRadio()
                                }
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(
                                stringResource(
                                    R.string.radio_another_station,
                                ),
                            )
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { playerViewModel.stopRadio() },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.radio_stop)) }
                    val favouriteLabel = stringResource(
                        if (RadioListLogic.isFavourite(
                                favourites, current,
                            )
                        ) {
                            R.string.radio_favourite_remove
                        } else {
                            R.string.radio_favourite_add
                        },
                        current.name,
                    )
                    TextButton(
                        onClick = {
                            saveFavourites(
                                RadioListLogic.toggleFavourite(
                                    favourites, current,
                                ),
                            )
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                            .semantics {
                                contentDescription = favouriteLabel
                            },
                    ) {
                        Icon(
                            imageVector = if (
                                RadioListLogic.isFavourite(
                                    favourites, current,
                                )
                            ) {
                                Icons.Filled.Favorite
                            } else {
                                Icons.Filled.FavoriteBorder
                            },
                            contentDescription = null,
                        )
                    }
                }
            }
        }
    }

    if (favouritesFull) {
        Text(stringResource(R.string.radio_favourites_full))
    }
    if (loading) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        Text(stringResource(R.string.radio_loading))
    }
    if (offlineCache) {
        // Cache age label (v3.75): old lists say so.
        val ageDays = RadioBrowser.cacheAgeDays(
            cacheSavedAtMs, System.currentTimeMillis(),
        )
        Text(
            if (ageDays != null && ageDays >= 1L) {
                stringResource(
                    R.string.radio_offline_cache_age, ageDays,
                )
            } else {
                stringResource(R.string.radio_offline_cache)
            },
        )
        OutlinedButton(
            onClick = {
                browse(countryCode, category, appliedSearch, force = true)
            },
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.radio_retry)) }
    }
    if (partialResults) {
        Text(stringResource(R.string.radio_partial_results))
    }
    if (failed) {
        Text(stringResource(R.string.radio_failed))
        OutlinedButton(
            onClick = {
                browse(countryCode, category, appliedSearch, force = true)
            },
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.radio_retry)) }
    }
    if (!loading && !failed && stations.isEmpty()) {
        Text(stringResource(R.string.radio_empty))
    }
    if (visibleStationCount > 0) {
        Text(
            text = stringResource(
                R.string.radio_station_count, visibleStationCount,
            ),
            style = MaterialTheme.typography.bodySmall,
        )
    }
    }
    }
    // Recent stations (v4.34) before Favourites. The name
    // is plainly "Recent" — never a library category such
    // as Naat/Qawwali, whatever the station plays.
    if (shownRecent.isNotEmpty()) {
        item(key = "radio-recent-header") {
            Text(
                text = stringResource(R.string.radio_recent) +
                    " (" + shownRecent.size + ")",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
        }
        items(
            shownRecent,
            key = { "recent:" + RadioBrowser.identity(it) + it.streamUrl },
        ) { station ->
            StationRow(
                station = station,
                isFavourite = RadioListLogic.isFavourite(
                    favourites, station,
                ),
                isPlaying = radio?.let {
                    RadioBrowser.identity(it) ==
                        RadioBrowser.identity(station)
                } == true,
                playbackState = radioState,
                onPlay = { playerViewModel.playRadio(station) },
                onToggleFavourite = {
                    saveFavourites(
                        RadioListLogic.toggleFavourite(favourites, station),
                    )
                },
            )
        }
    }
    if (shownFavourites.isNotEmpty()) {
        item(key = "radio-favourites-header") {
            Text(
                text = stringResource(R.string.radio_favourites) +
                    " (" + shownFavourites.size + ")",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
        }
        items(
            shownFavourites,
            key = { "fav:" + RadioBrowser.identity(it) + it.streamUrl },
        ) { station ->
            StationRow(
                station = station,
                isFavourite = true,
                isPlaying = radio?.let {
                    RadioBrowser.identity(it) ==
                        RadioBrowser.identity(station)
                } == true,
                playbackState = radioState,
                onPlay = { playerViewModel.playRadio(station) },
                onToggleFavourite = {
                    saveFavourites(
                        RadioListLogic.toggleFavourite(favourites, station),
                    )
                },
            )
        }
    }
    items(
        shownStations,
        key = { "st:" + RadioBrowser.identity(it) + it.streamUrl },
    ) { station ->
        StationRow(
            station = station,
            isFavourite = RadioListLogic.isFavourite(favourites, station),
            isPlaying = radio?.let {
                RadioBrowser.identity(it) ==
                    RadioBrowser.identity(station)
            } == true,
            playbackState = radioState,
            onPlay = { playerViewModel.playRadio(station) },
            onToggleFavourite = {
                saveFavourites(
                    RadioListLogic.toggleFavourite(favourites, station),
                )
            },
        )
    }

    item(key = "radio-load-more") {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    if (loadMoreFailed) {
        Text(stringResource(R.string.radio_load_more_failed))
    }
    if (loadMoreNoProgress) {
        Text(
            stringResource(
                R.string.v429_radio_partial_no_progress,
            ),
        )
        OutlinedButton(
            onClick = {
                browse(
                    countryCode, category, appliedSearch,
                    force = true,
                )
            },
            modifier = Modifier.fillMaxWidth()
                .heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.radio_retry)) }
    }
    // v4.10: load-more follows hasMore alone; a filter
    // hiding every shown station must not hide the way
    // to fetch more.
    if (hasMore) {
        OutlinedButton(
            onClick = {
                load(
                    countryCode, category, appliedSearch,
                    offset = nextOffset, reset = false,
                )
            },
            enabled = !loadingMore && !loading,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            Text(
                stringResource(
                    if (loadingMore) {
                        R.string.radio_loading
                    } else {
                        R.string.radio_load_more
                    },
                ),
            )
        }
    }
    }
    }
    }
}

/** Localized radio sub-tags (v4.03), display only. */
internal fun radioSubTags(tags: String, urdu: Boolean): List<String> {
    val known = mapOf(
        "sufi" to ("Sufi" to "صوفی"),
        "ghazal" to ("Ghazal" to "غزل"),
        "classical" to ("Classical" to "کلاسیکی"),
        "naat" to ("Naat" to "نعت"),
        "qawwali" to ("Qawwali" to "قوالی"),
        "punjabi" to ("Punjabi" to "پنجابی"),
        "urdu" to ("Urdu" to "اردو"),
        "lofi" to ("Lo-fi" to "لو فائی"),
        "rock" to ("Rock" to "راک"),
        "news" to ("News" to "خبریں"),
    )
    return tags.split(',', ';', '|')
        .map { it.trim() }.filter { it.isNotBlank() }
        .map { raw ->
            known[raw.lowercase()]?.let {
                if (urdu) it.second else it.first
            } ?: raw
        }.distinctBy { it.lowercase() }.take(2)
}

/** Country • language • tags • bitrate line under a station name. */
private fun stationSubtitle(station: RadioStation): String =
    listOf(
        station.country,
        station.language,
        radioSubTags(
            station.tags,
            EffectiveAppLanguage.isUrdu(),
        ).joinToString(", "),

        if (station.bitrate > 0) "${station.bitrate} kbps" else "",
    ).filter { it.isNotBlank() }.joinToString(" • ")

/**
 * Recent stations to show (v4.34), pure: deduped and
 * capped by [RadioBrowser.visibleRecent], following the
 * applied search scope exactly like favourites/results.
 */
internal fun visibleRecentStations(
    recent: List<RadioStation>,
    appliedSearch: String,
): List<RadioStation> = RadioBrowser.visibleRecent(recent)
    .filter { RadioListLogic.matchesSearchScope(it, appliedSearch) }

/**
 * Combined screen-reader label for one radio station
 * (v3.85), pure so it is unit-tested: the play action
 * (which already names the station), then the subtitle,
 * then the playback state when there is one. Blank and
 * exact-duplicate parts drop out, so the station is never
 * read twice and no empty pause is announced. The
 * favourite action is NOT part of this label — it stays
 * its own separate button beside the info column.
 */
internal fun radioStationCombinedLabel(
    stationName: String,
    subtitle: String,
    stateLabel: String?,
    playLabel: String,
): String = listOf(
    playLabel.ifBlank { stationName },
    subtitle,
    stateLabel.orEmpty(),
).map { it.trim() }
    .filter { it.isNotBlank() }
    .distinct()
    .joinToString(". ") { it.trimEnd('.') }

@Composable
private fun StationRow(
    station: RadioStation,
    isFavourite: Boolean,
    isPlaying: Boolean,
    playbackState: RadioPlaybackUiState =
        RadioPlaybackUiState.NONE,
    onPlay: () -> Unit,
    onToggleFavourite: () -> Unit,
) {
    val displayName = RadioListLogic.displayTitle(station.name, station.name)
    val playLabel = stringResource(R.string.radio_tap_to_play, displayName)
    val favouriteLabel = stringResource(
        if (isFavourite) {
            R.string.radio_favourite_remove
        } else {
            R.string.radio_favourite_add
        },
        displayName,
    )
    val subtitle = stationSubtitle(station)
    // Tap feedback at once (v3.82): Connecting while
    // buffering, Playing only when sound is really on,
    // Failed with retry above. The words are computed once
    // and shared by the visible badge and the combined
    // screen-reader label, so the two can never disagree.
    val stateLabel = if (!isPlaying) {
        null
    } else {
        when (playbackState) {
            RadioPlaybackUiState.LOADING ->
                stringResource(R.string.radio_connecting)
            RadioPlaybackUiState.BUFFERING ->
                stringResource(R.string.radio_buffering)
            RadioPlaybackUiState.PAUSED ->
                stringResource(R.string.radio_paused)
            RadioPlaybackUiState.FAILED ->
                stringResource(R.string.radio_station_off)
            else -> stringResource(R.string.radio_playing_badge)
        }
    }
    val combinedLabel = radioStationCombinedLabel(
        stationName = displayName,
        subtitle = subtitle,
        stateLabel = stateLabel,
        playLabel = playLabel,
    )
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Info column is the play button (v3.85): one
            // merged semantics node with Role.Button and the
            // combined label, instead of a clickable card
            // whose texts a screen reader walked separately
            // from the play action. The favourite button
            // below stays a separate node with its own label.
            Column(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .semantics(mergeDescendants = true) {
                        contentDescription = combinedLabel
                        role = Role.Button
                    }
                    .clickable(role = Role.Button) { onPlay() },
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (stateLabel != null) {
                    Text(
                        text = when (playbackState) {
                            RadioPlaybackUiState.LOADING,
                            RadioPlaybackUiState.BUFFERING,
                            -> "… " + stateLabel
                            RadioPlaybackUiState.PAUSED ->
                                "❚❚ " + stateLabel
                            RadioPlaybackUiState.FAILED ->
                                "! " + stateLabel
                            else -> "▶ " + stateLabel
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (
                            playbackState ==
                            RadioPlaybackUiState.FAILED
                        ) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        maxLines = 1,
                    )
                }
            }
            TextButton(
                onClick = onToggleFavourite,
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .semantics { contentDescription = favouriteLabel },
            ) {
                Icon(
                    imageVector = if (isFavourite) {
                        Icons.Filled.Favorite
                    } else {
                        Icons.Filled.FavoriteBorder
                    },
                    contentDescription = null,
                )
            }
        }
    }
}

// ---------------- Ambient Mixer ----------------

@Composable
private fun AmbientSection(settings: SettingsStore) {
    var volumes by remember {
        mutableStateOf(
            settings.ambientVolumesRaw.split(",")
                .mapNotNull { part ->
                    val kv = part.split("=")
                    if (kv.size == 2) {
                        runCatching {
                            AmbientSound.valueOf(kv[0]) to
                                (kv[1].toIntOrNull() ?: 0)
                        }.getOrNull()
                    } else {
                        null
                    }
                }.toMap(),
        )
    }
    fun save(next: Map<AmbientSound, Int>) {
        volumes = next
        settings.ambientVolumesRaw = next.entries
            .filter { it.value > 0 }
            .joinToString(",") { "${it.key.name}=${it.value}" }
    }
    Text(
        text = stringResource(R.string.tools_ambient_title),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.semantics { heading() },
    )
    Text(stringResource(R.string.ambient_note))
    val labels = listOf(
        AmbientSound.RAIN to R.string.ambient_rain,
        AmbientSound.THUNDER to R.string.ambient_thunder,
        AmbientSound.WIND to R.string.ambient_wind,
        AmbientSound.FIRE to R.string.ambient_fire,
        AmbientSound.WHITE_NOISE to R.string.ambient_white,
        AmbientSound.BROWN_NOISE to R.string.ambient_brown,
    )
    labels.forEach { (sound, label) ->
        val value = volumes[sound] ?: 0
        val ambientLabel = stringResource(label) + "  $value"
        Text(ambientLabel)
        MediaLtr { // v4.25: media slider LTR in Urdu RTL
            Slider(
                value = value.toFloat(),
                onValueChange = { v ->
                    val next = volumes + (sound to v.toInt())
                    save(next)
                    AmbientMixerHolder.mixer.setVolume(sound, v / 100f)
                },
                valueRange = 0f..100f,
                modifier = Modifier.semantics {
                    contentDescription = ambientLabel
                },
            )
        }
    }
    OutlinedButton(onClick = {
        AmbientMixerHolder.mixer.stopAll()
        save(emptyMap())
    }) { Text(stringResource(R.string.ambient_stop_all)) }
}
