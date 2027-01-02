package com.offerpk.musicdownloader.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.offerpk.musicdownloader.MusicApp
import com.offerpk.musicdownloader.data.EffectiveAppLanguage
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.download.PodcastCategory
import com.offerpk.musicdownloader.download.PodcastCategorySource
import com.offerpk.musicdownloader.download.PodcastCategoryClassifyState
import com.offerpk.musicdownloader.download.PodcastCategoryInterest
import com.offerpk.musicdownloader.download.PodcastCategoryPlanner
import com.offerpk.musicdownloader.download.PodcastCatchupBudget
import com.offerpk.musicdownloader.download.PodcastDurationFilter
import com.offerpk.musicdownloader.download.PodcastTopicGuestFilter
import com.offerpk.musicdownloader.download.PodcastCatchupPlanner
import com.offerpk.musicdownloader.download.PodcastDownloadStatus
import com.offerpk.musicdownloader.download.PodcastEpisode
import com.offerpk.musicdownloader.download.PodcastEpisodeFilter
import com.offerpk.musicdownloader.download.PodcastEpisodeFilterPlanner
import com.offerpk.musicdownloader.download.PodcastEpisodePlanner
import com.offerpk.musicdownloader.download.PodcastRepairBackup
import com.offerpk.musicdownloader.download.PodcastRepairItem
import com.offerpk.musicdownloader.download.PodcastRepairReason
import com.offerpk.musicdownloader.download.PodcastState
import com.offerpk.musicdownloader.download.PodcastStorageBudgetLevel
import com.offerpk.musicdownloader.download.PodcastStorageBudgetStore
import com.offerpk.musicdownloader.download.PodcastStoragePlanner
import com.offerpk.musicdownloader.download.PodcastSubscription
import com.offerpk.musicdownloader.download.PodcastSubscriptionPlanner
import com.offerpk.musicdownloader.download.PodcastUpNextPlanner
import com.offerpk.musicdownloader.download.PodcastViewModel
import com.offerpk.musicdownloader.download.SavedPodcast
import com.offerpk.musicdownloader.download.SavedPodcastStore
import com.offerpk.musicdownloader.playback.PlayIntentPolicy
import com.offerpk.musicdownloader.playback.PlayerController
import com.offerpk.musicdownloader.playback.PreviewTrack
import com.offerpk.musicdownloader.playback.StreamRecoveryPolicy
import com.offerpk.musicdownloader.podcast.PodcastChapter
import com.offerpk.musicdownloader.podcast.PodcastChapterFetcher
import com.offerpk.musicdownloader.podcast.PodcastChapterPolicy
import com.offerpk.musicdownloader.podcast.PodcastChaptersFetchResult
import com.offerpk.musicdownloader.podcast.CaptionFetchResult
import com.offerpk.musicdownloader.podcast.CaptionSentence
import com.offerpk.musicdownloader.podcast.PodcastCaptionFetcher
import com.offerpk.musicdownloader.podcast.PodcastChaptersStore
import com.offerpk.musicdownloader.podcast.PodcastLanguage
import com.offerpk.musicdownloader.podcast.PodcastResumeRecap
import com.offerpk.musicdownloader.podcast.PodcastNote
import com.offerpk.musicdownloader.podcast.PodcastNotePolicy
import com.offerpk.musicdownloader.podcast.PodcastNoteTapAction
import com.offerpk.musicdownloader.podcast.PodcastNoteWriteResult
import com.offerpk.musicdownloader.podcast.PodcastNotesStore
import com.offerpk.musicdownloader.podcast.PodcastOriginalVolume
import com.offerpk.musicdownloader.podcast.PodcastShowPref
import com.offerpk.musicdownloader.podcast.PodcastShowPrefPolicy
import com.offerpk.musicdownloader.podcast.PodcastShowPrefsStore
import com.offerpk.musicdownloader.podcast.PodcastTranscriptHit
import com.offerpk.musicdownloader.podcast.PodcastTranscriptSearch
import com.offerpk.musicdownloader.podcast.PodcastUrduController
import com.offerpk.musicdownloader.podcast.PodcastUrduPolicy
import com.offerpk.musicdownloader.podcast.PodcastUrduSpeaker
import com.offerpk.musicdownloader.podcast.PodcastUrduState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.abs

/**
 * Podcast: paste a YouTube link and its audio streams in the
 * background — nothing is added to the Library. It keeps playing
 * with the screen off, in the background,
 * and across tab switches, until the user taps Stop here or on the
 * notification. Switching tabs never stops it; starting a local
 * song or a preview does (the player holds one thing at a time).
 *
 * Long podcasts get speed control (1x / 1.25x / 1.5x / 2x) and
 * ±15s / ±30s jump buttons. The last link, position and speed are
 * saved in SharedPreferences so reopening this tab offers to resume
 * where the user left off instead of starting the podcast over.
 *
 * Episode manager (v2.61): added episodes are listed with their own
 * download queue/status, resume point, played/unplayed state and
 * per-show storage. Episodes are separate from the Songs / Naat /
 * Qawwali library; deleting a downloaded episode always asks for
 * explicit confirmation first.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun PodcastScreen(
    viewModel: PodcastViewModel,
    playerViewModel: PlayerViewModel,
    modifier: Modifier = Modifier,
    /**
     * Exact landing (v3.70): a growing nonce asking for
     * Urdu language set + the language card scrolled into
     * view, once, then consumed. It never starts a podcast:
     * playback begins only from the user's own Play tap
     * (an already-playing podcast follows the language
     * choice exactly as tapping the Urdu chip does).
     */
    urduLandingRequest: Int = 0,
    onUrduLandingRequestConsumed: () -> Unit = {},
    /**
     * The single activity-owned Podcast Urdu controller and
     * its transport (v3.71 core 8). Owned above the tab
     * switch in MainActivity so Urdu survives tab changes
     * and backgrounding; this screen only observes/commands
     * it and must never shut it down on dispose.
     */
    urduController: PodcastUrduController,
    transport: PlayerController?,
    /** Opens Gemini key settings (v4.46 classify no-key path). */
    onOpenAiKeySettings: () -> Unit = {},
) {
    val state by viewModel.state.collectAsState()
    val episodes by viewModel.episodes.collectAsState()
    val subscriptions by viewModel.subscriptions.collectAsState()
    val subscriptionChecking by viewModel.subscriptionChecking
        .collectAsState()
    val subscriptionProgress by viewModel
        .subscriptionCheckProgress.collectAsState()
    val episodeError by viewModel.episodeError.collectAsState()
    // v4.60 slice C: offline integrity repair queue
    // + kept old copies, both read-only until the
    // user confirms an action below.
    val repairQueue by viewModel.repairQueue.collectAsState()
    val repairBackups by viewModel.repairBackups
        .collectAsState()
    val repairScanning by viewModel.repairScanning
        .collectAsState()
    val ready by viewModel.engineReady.collectAsState()
    val ytdlpVersion by viewModel.ytdlpVersion.collectAsState()
    val isPlaying by playerViewModel.isPlaying.collectAsState()
    val playbackState by playerViewModel.playbackState
        .collectAsState()
    val positionMs by playerViewModel.positionMs.collectAsState()
    val durationMs by playerViewModel.durationMs.collectAsState()
    // Podcast sleep (v4.62 slice C): the same timer
    // Now Playing arms, read here so the podcast card
    // shows the true armed state and remaining time.
    val sleepTimerMinutes by playerViewModel
        .sleepTimerMinutes.collectAsState()
    val sleepRemainingMs by playerViewModel
        .sleepRemainingMs.collectAsState()
    val sleepEndOfTrack by playerViewModel
        .sleepEndOfTrack.collectAsState()

    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current

    // Resume point (link + position + speed) in SharedPreferences.
    val prefs = remember {
        context.getSharedPreferences(PODCAST_PREFS, Context.MODE_PRIVATE)
    }
    var savedPodcast by remember { mutableStateOf(readSavedPodcast(prefs)) }

    // Per-show playback prefs store (v4.59 slice A):
    // phone-only, never backup/Gemini.
    val showPrefsStore = remember {
        PodcastShowPrefsStore.fromContext(context)
    }

    // Podcast storage budget (v4.63 slice A):
    // phone-only store, never backup/Gemini.
    val storageBudgetStore = remember {
        PodcastStorageBudgetStore.fromContext(context)
    }
    var storageBudgetMb by remember {
        mutableStateOf(storageBudgetStore.readMb())
    }

    // Speed / jump transport + Urdu controller are owned by
    // MainActivity (single instance, v3.71): leaving this tab
    // must not disconnect the transport, shut Urdu down, or
    // restore/duck the original voice. Play/pause/stop/seek
    // still go through PlayerViewModel as before.
    val app = context.applicationContext as? MusicApp
    // transport never changes for a given app, so this conditional
    // collect is stable across recompositions.
    val speed: Float = if (transport != null) {
        val collected by transport.playbackSpeed.collectAsState()
        collected
    } else {
        1f
    }

    // Podcast language (v3.67 Hissa 5): original voice or Urdu
    // machine translation read by the phone's Urdu voice. The
    // choice is saved in SettingsStore (and backup); the
    // controller ducks the original only while Urdu truly speaks
    // and always restores it on stop/pause/language change.
    var podcastLanguage by remember {
        mutableStateOf(
            app?.settings?.podcastLanguage ?: PodcastLanguage.ORIGINAL,
        )
    }
    var urduVolumeChoice by remember {
        mutableStateOf(
            app?.settings?.podcastUrduOriginalVolume
                ?: PodcastOriginalVolume.MUTED,
        )
    }
    // Backlog prefetch opt-in (v4.37), default off.
    var backlogPrefetch by remember {
        mutableStateOf(
            app?.settings?.podcastBacklogPrefetchEnabled
                ?: false,
        )
    }
    val urduState by urduController.state.collectAsState()
    // Episode filter chips (v4.38): display-only, the
    // whole list still drives storage/cleanup/delete.
    var episodeFilter by rememberSaveable {
        mutableStateOf<PodcastEpisodeFilter>(PodcastEpisodeFilter.ALL)
    }
    // Category chips + search (v4.46): display-only,
    // combined with the filter above. Category stored
    // by name so rotation/process death restores it.
    var selectedCategoryName by rememberSaveable {
        mutableStateOf<String?>(null)
    }
    val selectedCategory = selectedCategoryName?.let { name ->
        runCatching { PodcastCategory.valueOf(name) }.getOrNull()
    }
    var episodeSearch by rememberSaveable { mutableStateOf("") }
    // Topic/guest filter (v4.61 slice C): per-show
    // chip + duration bucket, display-only and
    // combined with category, All/Unplayed/
    // Downloaded and the title/show/description
    // search above. Stored by name so rotation and
    // process death restore them; a show that no
    // longer exists simply matches nothing and
    // Show-all clears it.
    var selectedShow by rememberSaveable {
        mutableStateOf<String?>(null)
    }
    var durationFilterName by rememberSaveable {
        mutableStateOf(PodcastDurationFilter.ANY.name)
    }
    val durationFilter = runCatching {
        PodcastDurationFilter.valueOf(durationFilterName)
    }.getOrDefault(PodcastDurationFilter.ANY)
    // Scroll-up on category/search change (v4.47
    // Enh1): results restart from their top instead of
    // leaving the user deep in the old list. Only when
    // scrolled past the categories item, and never on
    // first composition / rotation restore. The item
    // index counts the unconditional items above it
    // (title, AI, link, paste/play, language, episode
    // actions, status, episodes title) plus the two
    // conditional ones (episode error, resume).
    var lastCategorySearch by remember {
        mutableStateOf<Pair<String?, String>?>(null)
    }
    val categoriesItemIndex = 8 +
        (if (episodeError != null) 1 else 0) +
        (if (state is PodcastState.Idle &&
            savedPodcast?.isResumable() == true
        ) {
            1
        } else {
            0
        }) +
        // v4.58 notes panel: one more conditional item
        // above the categories when a focus episode
        // (loaded, or the saved resume episode) exists.
        (if (state is PodcastState.Playing ||
            (savedPodcast?.isResumable() == true &&
                PodcastVideoPolicy.videoIdFromLink(
                    savedPodcast?.url,
                ) != null)
        ) {
            1
        } else {
            0
        }) +
        // v4.59 slice C catch-up card: one more item
        // above the categories whenever episodes exist.
        (if (episodes.isNotEmpty()) 1 else 0) +
        // v4.60 slice A chapters panel: same focus
        // condition as the notes panel above.
        (if (state is PodcastState.Playing ||
            (savedPodcast?.isResumable() == true &&
                PodcastVideoPolicy.videoIdFromLink(
                    savedPodcast?.url,
                ) != null)
        ) {
            1
        } else {
            0
        })
    val categoryClassifyState by viewModel
        .categoryClassifyState.collectAsState()
    val categoryWeights by viewModel
        .categoryInterestWeights.collectAsState()
    val categoryCounts = remember(episodes) {
        PodcastCategoryPlanner.counts(episodes)
    }
    val categoryPercents = remember(categoryWeights) {
        PodcastCategoryInterest.percents(categoryWeights)
    }
    // Per-filter scroll (v4.39): each filter keeps its
    // own saveable list state, so switching All ->
    // Unplayed -> Downloaded and back lands exactly
    // where that filter was left, rotation included.
    // The filter still only changes what is displayed.
    val allListState = rememberSaveable(
        saver = LazyListState.Saver,
    ) { LazyListState() }
    val unplayedListState = rememberSaveable(
        saver = LazyListState.Saver,
    ) { LazyListState() }
    val downloadedListState = rememberSaveable(
        saver = LazyListState.Saver,
    ) { LazyListState() }
    val podcastListState = when (episodeFilter) {
        PodcastEpisodeFilter.ALL -> allListState
        PodcastEpisodeFilter.UNPLAYED -> unplayedListState
        PodcastEpisodeFilter.DOWNLOADED -> downloadedListState
    }
    LaunchedEffect(selectedCategoryName, episodeSearch) {
        val current = selectedCategoryName to episodeSearch
        val previous = lastCategorySearch
        lastCategorySearch = current
        if (previous != null && previous != current &&
            podcastListState.firstVisibleItemIndex >
            categoriesItemIndex
        ) {
            runCatching {
                podcastListState.scrollToItem(
                    categoriesItemIndex,
                )
            }
        }
    }
    val urduLanguageAnchor = remember { BringIntoViewRequester() }
    LaunchedEffect(urduLandingRequest) {
        if (urduLandingRequest > 0) {
            podcastLanguage = PodcastLanguage.URDU
            app?.settings?.podcastLanguage = PodcastLanguage.URDU
            kotlinx.coroutines.delay(60)
            // v4.38 LazyColumn: the language card (item
            // index 4 — title, AI card, link, paste/play
            // above it, all unconditional) may not be
            // composed yet, so scroll it into composition
            // first, then the anchor settles it exactly.
            runCatching {
                podcastListState.animateScrollToItem(4)
            }
            runCatching { urduLanguageAnchor.bringIntoView() }
            onUrduLandingRequestConsumed()
        }
    }

    var url by rememberSaveable { mutableStateOf(savedPodcast?.url ?: "") }
    // In-app YouTube video (v4.56, Chief hukm): official
    // IFrame embed only; audio path below is untouched.
    var videoId by rememberSaveable { mutableStateOf<String?>(null) }
    var videoTitle by rememberSaveable { mutableStateOf("") }
    var videoUrl by rememberSaveable { mutableStateOf("") }
    var videoStartSec by rememberSaveable { mutableStateOf(0L) }
    var videoBadLink by remember { mutableStateOf(false) }
    LaunchedEffect(videoId) {
        if (videoId != null) {
            runCatching { podcastListState.animateScrollToItem(1) }
        }
    }
    var episodeToDelete by remember {
        mutableStateOf<PodcastEpisode?>(null)
    }
    var subscriptionUrl by rememberSaveable { mutableStateOf("") }
    var subscriptionBadLink by remember { mutableStateOf(false) }
    var subscriptionCapReached by remember {
        mutableStateOf(false)
    }
    var cleanupConfirm by remember { mutableStateOf(false) }
    // Played-cleanup review selection (v4.58 slice
    // C): ticked ids snapshot when the dialog opens
    // (all candidates ticked); confirm revalidates.
    var cleanupSelected by remember {
        mutableStateOf<Set<String>>(emptySet())
    }
    // Purani-suni review (v4.63 slice A): ticked
    // ids snapshot when the dialog opens (all old
    // listened ticked); nothing deletes until the
    // explicit delete tap, revalidated then.
    var oldPlayedConfirm by remember { mutableStateOf(false) }
    var oldPlayedSelected by remember {
        mutableStateOf<Set<String>>(emptySet())
    }
    var unsubscribeConfirmUrl by remember { mutableStateOf<String?>(null) }
    // v4.60 slice C confirm targets: repair, old
    // backup delete and old copy restore each ask
    // separately — nothing moves on a single tap.
    var repairToConfirm by remember {
        mutableStateOf<PodcastRepairItem?>(null)
    }
    var backupToDelete by remember {
        mutableStateOf<PodcastRepairBackup?>(null)
    }
    var backupToRestore by remember {
        mutableStateOf<PodcastRepairBackup?>(null)
    }

    val resolving = state is PodcastState.Resolving
    val playingTrack = (state as? PodcastState.Playing)?.track

    // Urdu start/stop/tick driving lives in MainActivity
    // (v3.71): it reads the saved language + volume choice
    // and the player clock above the tab switch, so Urdu
    // keeps following the podcast on other tabs and in the
    // background. The chips below write the same settings
    // and command the same single controller at once, so
    // the change is instant on this tab too.

    // Wi-Fi may have arrived (or the engine just became ready):
    // waiting/queued episodes get their chance to start.
    LaunchedEffect(ready) {
        if (ready) viewModel.refreshEpisodeQueue()
    }
    // v4.60 slice C: opening the tab re-checks
    // downloaded files locally (throttled in the
    // manager, read-only, IO) so a file broken
    // since the last visit shows in the repair
    // queue without the user hunting for it.
    LaunchedEffect(Unit) {
        viewModel.scanOfflineIntegrity()
    }

    // A saved point too early / too close to the end is not worth
    // offering — drop it so it does not linger forever.
    LaunchedEffect(Unit) {
        val saved = savedPodcast
        if (saved != null && !saved.isResumable()) {
            clearSavedPodcast(prefs)
            savedPodcast = null
        }
    }

    // Save the resume point while this screen is open: every ~5s
    // of movement, and immediately on pause. Near the end counts
    // as finished, so the saved point is cleared instead.
    var lastSavedPositionMs by remember(playingTrack?.videoId) {
        mutableStateOf(-1L)
    }
    LaunchedEffect(playingTrack?.videoId, positionMs, isPlaying) {
        val track = playingTrack ?: return@LaunchedEffect
        // Single writer (v4.57): Dekho open for this same
        // podcast owns the resume point; the Suno save
        // stays quiet so the two never overwrite-fight.
        if (!PodcastVideoPolicy.audioMayWrite(
                videoId != null && videoId == track.videoId,
            )
        ) {
            return@LaunchedEffect
        }
        // Outro end is a finish (v4.59 slice A): the
        // service marked it played and cleared the resume
        // slot; this save must not resurrect either.
        val outroEpisode = episodes.firstOrNull {
            it.id == track.videoId
        }
        if (PodcastShowPrefPolicy.outroReached(
                showPrefsStore.read(
                    outroEpisode?.sourceSubscriptionUrl,
                    outroEpisode?.show
                        ?.takeIf { it.isNotBlank() }
                        ?: track.artist,
                ),
                positionMs, durationMs,
            )
        ) {
            clearSavedPodcast(prefs)
            savedPodcast = null
            lastSavedPositionMs = -1L
            return@LaunchedEffect
        }
        // Per-episode resume point + played state (throttled in
        // the ViewModel), separate from the single saved podcast.
        viewModel.updateEpisodePosition(
            track.videoId, positionMs, durationMs,
        )
        when {
            durationMs > 0 &&
                positionMs >= durationMs - SavedPodcast.RESUME_END_MARGIN_MS -> {
                clearSavedPodcast(prefs)
                savedPodcast = null
                lastSavedPositionMs = -1L
            }
            positionMs >= SAVE_MIN_POSITION_MS &&
                (abs(positionMs - lastSavedPositionMs) >= SAVE_EVERY_MS ||
                    !isPlaying) -> {
                val saved = SavedPodcast(
                    url = track.watchUrl,
                    title = track.title,
                    positionMs = positionMs,
                    durationMs = durationMs,
                    speed = speed,
                )
                writeSavedPodcast(prefs, saved)
                savedPodcast = saved
                lastSavedPositionMs = positionMs
            }
        }
    }

    // Leaving the tab (podcast keeps playing in the background):
    // save the latest known point on the way out.
    val latestTrack by rememberUpdatedState(playingTrack)
    val latestPositionMs by rememberUpdatedState(positionMs)
    val latestDurationMs by rememberUpdatedState(durationMs)
    val latestSpeed by rememberUpdatedState(speed)
    val latestVideoId by rememberUpdatedState(videoId)
    val latestEpisodes by rememberUpdatedState(episodes)
    DisposableEffect(Unit) {
        onDispose {
            val track = latestTrack
            // Outro finish (v4.59 slice A) never saves a
            // resume point on the way out either.
            val outroDone = track != null &&
                PodcastShowPrefPolicy.outroReached(
                    latestEpisodes.firstOrNull {
                        it.id == track.videoId
                    }?.let { episode ->
                        showPrefsStore.read(
                            episode.sourceSubscriptionUrl,
                            episode.show
                                .takeIf { it.isNotBlank() }
                                ?: track.artist,
                        )
                    } ?: showPrefsStore.read(
                        null, track.artist,
                    ),
                    latestPositionMs, latestDurationMs,
                )
            if (track != null && !outroDone &&
                PodcastVideoPolicy.audioMayWrite(
                    latestVideoId != null &&
                        latestVideoId == track.videoId,
                ) &&
                latestPositionMs >= SAVE_MIN_POSITION_MS &&
                !(latestDurationMs > 0 &&
                    latestPositionMs >=
                    latestDurationMs - SavedPodcast.RESUME_END_MARGIN_MS)
            ) {
                writeSavedPodcast(
                    prefs,
                    SavedPodcast(
                        url = track.watchUrl,
                        title = track.title,
                        positionMs = latestPositionMs,
                        durationMs = latestDurationMs,
                        speed = latestSpeed,
                    ),
                )
            }
        }
    }

    /**
     * Open Dekho (v4.57): start resolves from an explicit
     * t=, the live Suno place, the episode resume, or
     * the saved-podcast resume for this same video, so
     * a pasted link also continues where aap left it.
     * Opening Dekho pauses whatever is sounding — one
     * player, one writer of the resume point; Suno
     * itself (voice, Urdu, speed) is untouched.
     */
    fun openVideo(
        link: String,
        title: String,
        explicitStartSec: Long? = null,
    ) {
        val id = PodcastVideoPolicy.videoIdFromLink(link)
        if (id == null) {
            videoBadLink = true
            return
        }
        videoBadLink = false
        val episode = episodes.firstOrNull { it.id == id }
        val saved = savedPodcast?.takeIf {
            it.isResumable() &&
                PodcastVideoPolicy.videoIdFromLink(it.url) == id
        }
        videoStartSec = PodcastVideoPolicy.resolveStartSeconds(
            explicitSec = explicitStartSec,
            liveAudioMs = if (playingTrack?.videoId == id) {
                positionMs
            } else {
                null
            },
            episodeResumeMs = episode?.let {
                PodcastEpisodePlanner.resumePositionMs(it)
            },
            savedResumeMs = saved?.positionMs,
        )
        videoId = id
        videoTitle = title.ifBlank { episode?.title.orEmpty() }
        videoUrl = link
        if (isPlaying) playerViewModel.pause()
    }

    /**
     * Dekho progress (v4.57) into the existing stores:
     * the per-episode position store through the
     * ViewModel (the planner marks Played near the
     * end), plus the single saved-podcast slot so the
     * Resume card offers Watch from there at the same
     * place. Only the canonical watch URL is stored,
     * never a pasted token-bearing link. If Suno for
     * this same podcast is sounding again, Suno is the
     * writer and Dekho stays quiet.
     */
    fun saveVideoProgress(
        positionSec: Long,
        durationSec: Long,
        force: Boolean,
    ) {
        val id = videoId ?: return
        if (!PodcastVideoPolicy.videoMayWrite(
                isPlaying && playingTrack?.videoId == id,
            )
        ) {
            return
        }
        val positionMs = positionSec.coerceAtLeast(0L) * 1000L
        val durationMs = durationSec.coerceAtLeast(0L) * 1000L
        viewModel.updateEpisodePosition(
            id, positionMs, durationMs, force,
        )
        val episode = episodes.firstOrNull { it.id == id }
        val effectiveDurationMs = if (durationMs > 0) {
            durationMs
        } else {
            episode?.durationMs ?: 0L
        }
        val savedId = savedPodcast?.let {
            PodcastVideoPolicy.videoIdFromLink(it.url)
        }
        when {
            PodcastEpisodePlanner.isFinished(
                positionMs, effectiveDurationMs,
            ) -> {
                if (savedId == id) {
                    clearSavedPodcast(prefs)
                    savedPodcast = null
                }
            }
            positionMs >= SAVE_MIN_POSITION_MS -> {
                val toSave = SavedPodcast(
                    url = "https://www.youtube.com/watch?v=$id",
                    title = videoTitle.ifBlank {
                        episode?.title.orEmpty()
                    }.ifBlank {
                        if (savedId == id) {
                            savedPodcast?.title.orEmpty()
                        } else {
                            ""
                        }
                    },
                    positionMs = positionMs,
                    durationMs = effectiveDurationMs,
                    speed = PodcastVideoPolicy.sanitizeSpeed(
                        prefs.getFloat(
                            SavedPodcastStore.KEY_SPEED, 1f,
                        ),
                    ),
                )
                writeSavedPodcast(prefs, toSave)
                savedPodcast = toSave
            }
        }
    }

    // Episode notes timeline (v4.58 slice A): the panel
    // follows the episode that is loaded, else the saved
    // resume episode, so notes stay reachable after Stop.
    // Notes live in their own phone-only store — never in
    // backup, never sent to Gemini (see PodcastNotes.kt).
    val notesStore = remember {
        PodcastNotesStore.fromContext(context)
    }
    // Per-show prefs revision (v4.59 slice A) re-reads
    // the subscription cards after a chip tap.
    var showPrefsRevision by rememberSaveable {
        mutableStateOf(0)
    }
    // The playing show's identity: subscription URL when
    // the episode came from one, else its show name. Null
    // = unknown show, speed chip stays global.
    val playingEpisodeForPrefs = episodes.firstOrNull {
        it.id == playingTrack?.videoId
    }
    val playingShowKey = PodcastShowPrefPolicy.keyFor(
        playingEpisodeForPrefs?.sourceSubscriptionUrl,
        playingEpisodeForPrefs?.show
            ?.takeIf { it.isNotBlank() }
            ?: playingTrack?.artist,
    )
    val savedNotesVideoId = savedPodcast?.takeIf {
        it.isResumable()
    }?.let { PodcastVideoPolicy.videoIdFromLink(it.url) }
    val notesFocusId = playingTrack?.videoId ?: savedNotesVideoId
    val notesFocusEpisode = episodes.firstOrNull {
        it.id == notesFocusId
    }
    val notesFocusTitle = playingTrack?.title
        ?: notesFocusEpisode?.title
        ?: savedPodcast?.title.orEmpty()
    var notesRevision by rememberSaveable { mutableStateOf(0) }
    val focusNotes = remember(notesFocusId, notesRevision) {
        notesFocusId?.let { notesStore.notesFor(it) }
            ?: emptyList()
    }
    val notesDurationMs = if (
        playingTrack?.videoId == notesFocusId && durationMs > 0
    ) {
        durationMs
    } else {
        notesFocusEpisode?.durationMs?.takeIf { it > 0 }
            ?: savedPodcast?.durationMs ?: 0L
    }

    // Episode chapters + resume recap (v4.60 slice A):
    // the same focus episode as notes (loaded, else the
    // saved resume episode). Chapters are the episode's
    // own, fetched once and cached on this phone only —
    // never in backup, never sent to Gemini (see
    // PodcastChapters.kt). A fresh cache answers at
    // once; a stale cache shows while it refreshes and
    // stays if the refresh fails; no chapters from the
    // maker is its own honest state, never a made-up
    // list. The state carries its episode id so one
    // episode's chapters can never show under another.
    val chaptersStore = remember {
        PodcastChaptersStore.fromContext(context)
    }
    val chapterFetcher = remember {
        PodcastChapterFetcher(context)
    }
    var chaptersState by remember {
        mutableStateOf<PodcastChaptersUiState>(
            PodcastChaptersUiState.Loading(null),
        )
    }
    var chaptersRetryNonce by rememberSaveable {
        mutableStateOf(0)
    }
    var chaptersRetryForId by rememberSaveable {
        mutableStateOf<String?>(null)
    }
    LaunchedEffect(notesFocusId, ready, chaptersRetryNonce) {
        val focusId = notesFocusId
        if (focusId == null) {
            chaptersState = PodcastChaptersUiState.Loading(null)
            return@LaunchedEffect
        }
        val cached = chaptersStore.read(
            focusId, notesDurationMs,
        )
        val force = chaptersRetryNonce > 0 &&
            chaptersRetryForId == focusId
        if (cached != null && !force &&
            PodcastChapterPolicy.cacheFresh(
                cached, System.currentTimeMillis(),
            )
        ) {
            chaptersState = PodcastChaptersUiState.Ready(
                focusId, cached.chapters,
                refreshFailed = false,
            )
            return@LaunchedEffect
        }
        if (cached != null) {
            // Stale saved chapters show at once; the
            // refresh below only replaces them on a real
            // answer, so offline never blanks the list.
            chaptersState = PodcastChaptersUiState.Ready(
                focusId, cached.chapters,
                refreshFailed = false,
            )
        } else {
            chaptersState =
                PodcastChaptersUiState.Loading(focusId)
        }
        if (!ready) return@LaunchedEffect
        when (
            val result = chapterFetcher.fetch(
                focusId, notesDurationMs,
            )
        ) {
            is PodcastChaptersFetchResult.Found -> {
                val written = chaptersStore.write(
                    focusId, result.chapters,
                    notesDurationMs,
                )
                chaptersState = PodcastChaptersUiState.Ready(
                    focusId,
                    written?.chapters ?: result.chapters,
                    refreshFailed = false,
                )
            }
            PodcastChaptersFetchResult.NoChapters -> {
                chaptersStore.write(
                    focusId, emptyList(), notesDurationMs,
                )
                chaptersState = PodcastChaptersUiState.Ready(
                    focusId, emptyList(),
                    refreshFailed = false,
                )
            }
            is PodcastChaptersFetchResult.Failed -> {
                chaptersState = if (cached != null) {
                    PodcastChaptersUiState.Ready(
                        focusId, cached.chapters,
                        refreshFailed = true,
                    )
                } else {
                    PodcastChaptersUiState.Failed(focusId)
                }
            }
        }
    }
    // Recap place: the live place while this episode is
    // loaded, else the saved resume place. Remaining
    // time and the chapter left in are real or absent —
    // PodcastChapterPolicy.recap never invents either.
    val chaptersFocusPositionMs = if (
        playingTrack?.videoId == notesFocusId
    ) {
        positionMs
    } else {
        savedPodcast?.takeIf {
            PodcastVideoPolicy.videoIdFromLink(it.url) ==
                notesFocusId
        }?.positionMs
            ?: notesFocusEpisode?.let {
                PodcastEpisodePlanner.resumePositionMs(it)
            } ?: 0L
    }
    val focusChapters = (
        chaptersState as? PodcastChaptersUiState.Ready
        )?.takeIf { it.videoId == notesFocusId }?.chapters
    val focusRecap = focusChapters?.let { chapters ->
        PodcastChapterPolicy.recap(
            chapters, chaptersFocusPositionMs,
            notesDurationMs,
        )
    }

    // Episode transcript search (v4.61 slice A): the
    // same focus episode as notes/chapters. Captions
    // load only when the user asks (the load button),
    // through the same fetcher Podcast Urdu uses —
    // creator manual captions first, original-language
    // auto captions as fallback, cached on this phone
    // only. The search itself is local
    // (PodcastTranscriptSearch): no backup, no Gemini,
    // no key/taste/history. No captions is its own
    // honest state; a transcript is never made up.
    // Every state carries its episode id so one
    // episode's words can never show under another.
    val transcriptCaptionFetcher = remember {
        PodcastCaptionFetcher(context)
    }
    var transcriptState by remember {
        mutableStateOf<PodcastTranscriptUiState>(
            PodcastTranscriptUiState.Idle(null),
        )
    }
    var transcriptLoadNonce by rememberSaveable {
        mutableStateOf(0)
    }
    var transcriptLoadForId by rememberSaveable {
        mutableStateOf<String?>(null)
    }
    LaunchedEffect(notesFocusId) {
        // A new focus episode starts unloaded: the old
        // episode's words leave with it.
        if (transcriptState.videoId != notesFocusId) {
            transcriptState =
                PodcastTranscriptUiState.Idle(notesFocusId)
        }
    }
    LaunchedEffect(transcriptLoadNonce) {
        val loadId = transcriptLoadForId
        if (transcriptLoadNonce == 0 || loadId == null ||
            loadId != notesFocusId
        ) {
            return@LaunchedEffect
        }
        transcriptState =
            PodcastTranscriptUiState.Loading(loadId)
        transcriptState = when (
            val result =
                transcriptCaptionFetcher.fetch(loadId)
        ) {
            is CaptionFetchResult.Found ->
                if (result.sentences.isEmpty()) {
                    PodcastTranscriptUiState.NoCaptions(
                        loadId,
                    )
                } else {
                    PodcastTranscriptUiState.Ready(
                        loadId,
                        result.sentences,
                        manual = result.manual,
                    )
                }
            CaptionFetchResult.NoCaptions ->
                PodcastTranscriptUiState.NoCaptions(loadId)
            is CaptionFetchResult.Failed ->
                PodcastTranscriptUiState.Failed(loadId)
        }
    }

    // One guarded jump for chapters and transcript
    // hits alike (v4.61 slice A): seek inside the
    // loaded episode, else play this episode from the
    // exact moment. False only when this episode
    // cannot be opened from here at all.
    val jumpToFocusTime: (Long) -> Boolean = { startMs ->
        when (
            PodcastChapterPolicy.tapAction(
                notesFocusId,
                playingTrack?.videoId,
                isPlaying,
            )
        ) {
            PodcastNoteTapAction.SEEK_ONLY -> {
                playerViewModel.seekTo(startMs)
                true
            }
            PodcastNoteTapAction.SEEK_AND_PLAY -> {
                playerViewModel.seekTo(startMs)
                if (!isPlaying) {
                    playerViewModel.togglePlayPause()
                }
                true
            }
            PodcastNoteTapAction.PLAY_FROM_NOTE -> {
                val episode = episodes.firstOrNull {
                    it.id == notesFocusId
                }
                if (episode != null) {
                    viewModel.playEpisodeAt(
                        episode, startMs,
                    )
                    true
                } else if (
                    PodcastChapterPolicy.validVideoId(
                        notesFocusId,
                    ) != null
                ) {
                    viewModel.play(
                        "https://www.youtube.com" +
                            "/watch?v=" + notesFocusId,
                        startMs,
                    )
                    true
                } else {
                    false
                }
            }
            PodcastNoteTapAction.UNAVAILABLE -> false
        }
    }

    // Single LazyColumn (v4.38): episode and
    // subscription cards compose only near the screen,
    // with stable keys. Every other block is one item;
    // storage, cleanup and delete stay whole-list.
    LazyColumn(
        state = podcastListState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "title") {
            Text(
                text = stringResource(R.string.pc_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
        }
        if (videoId != null) item(key = "videoPlayer") {
            PodcastVideoCard(
                videoId = videoId!!,
                title = videoTitle,
                startSeconds = videoStartSec,
                onAudioOnly = { positionSec ->
                    val link = videoUrl
                    videoId = null
                    if (link.isNotBlank()) {
                        viewModel.play(link, positionSec * 1000)
                    }
                },
                onClose = { videoId = null },
                // Dekho starts at the same per-show speed
                // as Suno when the show is known (v4.59
                // slice A); otherwise the global speed.
                initialSpeed = PodcastShowPrefPolicy
                    .effectiveSpeed(
                        episodes.firstOrNull {
                            it.id == videoId
                        }?.let { episode ->
                            showPrefsStore.read(
                                episode.sourceSubscriptionUrl,
                                episode.show,
                            )
                        },
                        prefs.getFloat(
                            SavedPodcastStore.KEY_SPEED, 1f,
                        ),
                    ),
                onProgress = { positionSec, durationSec, force ->
                    saveVideoProgress(
                        positionSec, durationSec, force,
                    )
                },
                onSpeedChanged = { selected ->
                    // One speed for Suno and Dekho (v4.59
                    // slice A): per-show when the episode's
                    // show is known, global otherwise.
                    val episode = episodes.firstOrNull {
                        it.id == videoId
                    }
                    val key = PodcastShowPrefPolicy.keyFor(
                        episode?.sourceSubscriptionUrl,
                        episode?.show,
                    )
                    if (key != null && episode != null) {
                        val current = showPrefsStore.read(
                            episode.sourceSubscriptionUrl,
                            episode.show,
                        ) ?: PodcastShowPref()
                        showPrefsStore.write(
                            episode.sourceSubscriptionUrl,
                            episode.show,
                            current.copy(
                                speed = PodcastVideoPolicy
                                    .sanitizeSpeed(selected),
                            ),
                        )
                        showPrefsRevision++
                    } else {
                        prefs.edit().putFloat(
                            SavedPodcastStore.KEY_SPEED,
                            PodcastVideoPolicy
                                .sanitizeSpeed(selected),
                        ).apply()
                    }
                    savedPodcast =
                        savedPodcast?.copy(speed = selected)
                },
            )
        }
        if (videoBadLink) item(key = "videoBadLink") {
            StatusCard(
                icon = {
                    Icon(
                        imageVector = Icons.Filled.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                    )
                },
                text = stringResource(R.string.v456_video_bad_link),
                actionLabel = stringResource(R.string.library_cancel),
                onAction = { videoBadLink = false },
            )
        }
        item(key = "quickActions") {
            // Quick actions + honest counts (v4.56): one
            // glance at episodes/downloaded/queue, big
            // wrap-safe buttons at 360dp.
            val downloadedCount = episodes.count {
                it.status == PodcastDownloadStatus.DOWNLOADED
            }
            val queueCount = episodes.count {
                it.status == PodcastDownloadStatus.QUEUED ||
                    it.status == PodcastDownloadStatus.WAITING_WIFI ||
                    it.status == PodcastDownloadStatus.WAITING_BUDGET ||
                    it.status == PodcastDownloadStatus.WAITING_SCHEDULE ||
                    it.status == PodcastDownloadStatus.DOWNLOADING
            }
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.v456_quick_title),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = stringResource(
                            R.string.v456_quick_summary,
                            episodes.size, downloadedCount, queueCount,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Button(
                            onClick = {
                                openVideo(
                                    url, "",
                                    PodcastVideoPolicy
                                        .startSecondsFromLink(url)
                                        .takeIf { it > 0L },
                                )
                            },
                            enabled = url.isNotBlank(),
                        ) {
                            Text(stringResource(R.string.v456_video_watch))
                        }
                        OutlinedButton(
                            onClick = { viewModel.play(url) },
                            enabled = url.isNotBlank() && ready &&
                                !resolving,
                        ) {
                            Text(stringResource(R.string.v456_suno))
                        }
                        OutlinedButton(
                            onClick = {
                                episodeFilter =
                                    PodcastEpisodeFilter.DOWNLOADED
                            },
                        ) {
                            Text(
                                stringResource(
                                    R.string.pc_filter_downloaded,
                                    downloadedCount,
                                ),
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                episodeFilter =
                                    PodcastEpisodeFilter.UNPLAYED
                            },
                        ) {
                            Text(
                                stringResource(
                                    R.string.pc_filter_unplayed,
                                    episodes.count { !it.played },
                                ),
                            )
                        }
                    }
                }
            }
        }
        item(key = "ai") {
            PodcastAiCard(
                episodes = episodes,
                subscriptions = subscriptions,
                engineReady = ready,
                onListen = { viewModel.play(it) },
                // v4.49 Core 4: offline pick pool and
                // Listen read the downloaded-file truth
                // and play through the episode path.
                isDownloadedPlayable = {
                    viewModel.isDownloadedEpisodePlayable(it)
                },
                onListenDownloaded = {
                    viewModel.playEpisode(it)
                },
            )
        }
        item(key = "url") {
            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                label = { Text(stringResource(R.string.pc_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        item(key = "pastePlay") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        val pasted = clipboardManager.getText()?.text?.trim().orEmpty()
                        if (pasted.isNotEmpty()) url = pasted
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Filled.ContentPaste,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.download_paste),
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
                Button(
                    onClick = {
                        // Speed persists across podcasts: a fresh link
                        // starts at the last chosen speed, not silently
                        // back at 1x because a preview/song reset it.
                        savedPodcast?.let {
                            transport?.setPlaybackSpeed(
                                StreamRecoveryPolicy.sanitizeSpeed(
                                    it.speed, SavedPodcast.SPEEDS,
                                ),
                            )
                        }
                        viewModel.play(url)
                    },
                    enabled = url.isNotBlank() && ready && !resolving,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.pc_play))
                }
            }
        }
        item(key = "watchVideo") {
            Button(
                onClick = {
                    openVideo(
                        url, "",
                        PodcastVideoPolicy
                            .startSecondsFromLink(url)
                            .takeIf { it > 0L },
                    )
                },
                enabled = url.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.v456_video_watch))
            }
        }
        item(key = "language") {
            // Language select: original voice / Urdu. Urdu is machine
            // translation of the captions read aloud — said plainly,
            // never sold as dubbing. The anchor box is the exact
            // landing for AI-home / Tools deep links (v3.70).
            Box(
                modifier = Modifier.bringIntoViewRequester(
                    urduLanguageAnchor,
                ),
            ) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.pc_lang_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        FilterChip(
                            selected =
                                podcastLanguage == PodcastLanguage.ORIGINAL,
                            onClick = {
                                podcastLanguage = PodcastLanguage.ORIGINAL
                                app?.settings?.podcastLanguage =
                                    PodcastLanguage.ORIGINAL
                                urduController.stop()
                            },
                            label = {
                                Text(
                                    stringResource(R.string.pc_lang_original),
                                )
                            },
                        )
                        FilterChip(
                            selected =
                                podcastLanguage == PodcastLanguage.URDU,
                            onClick = {
                                podcastLanguage = PodcastLanguage.URDU
                                app?.settings?.podcastLanguage =
                                    PodcastLanguage.URDU
                                playingTrack?.let { track ->
                                    urduController.start(
                                        track.videoId, urduVolumeChoice,
                                    )
                                }
                            },
                            label = {
                                Text(stringResource(R.string.pc_lang_urdu))
                            },
                        )
                    }
                    if (podcastLanguage == PodcastLanguage.URDU) {
                        FlowRow(
                            horizontalArrangement =
                                Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            PodcastOriginalVolume.entries.forEach { choice ->
                                FilterChip(
                                    selected = urduVolumeChoice == choice,
                                    onClick = {
                                        urduVolumeChoice = choice
                                        app?.settings
                                            ?.podcastUrduOriginalVolume =
                                            choice
                                        urduController
                                            .setVolumeChoice(choice)
                                    },
                                    label = {
                                        Text(
                                            stringResource(
                                                if (choice ==
                                                    PodcastOriginalVolume.MUTED
                                                ) {
                                                    R.string
                                                        .pc_urdu_volume_muted
                                                } else {
                                                    R.string.pc_urdu_volume_low
                                                },
                                            ),
                                        )
                                    },
                                )
                            }
                        }
                        Text(
                            text = stringResource(R.string.pc_lang_note),
                            style = MaterialTheme.typography.bodySmall,
                            color =
                                MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        PodcastUrduStatus(
                            state = urduState,
                            onDownloadModel = {
                                urduController.downloadModel()
                            },
                            onInstallVoice = {
                                runCatching {
                                    context.startActivity(
                                        PodcastUrduSpeaker
                                            .installVoiceIntent(),
                                    )
                                }.isSuccess
                            },
                        )
                    }
                }
            }
            }
        }
        item(key = "episodeActions") {
            // Episode manager actions for the pasted link.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = { viewModel.addEpisode(url) },
                    enabled = url.isNotBlank(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.pc_add_episode))
                }
                OutlinedButton(
                    onClick = { viewModel.addAndDownloadEpisode(url) },
                    enabled = url.isNotBlank() && ready,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.pc_download_episode))
                }
            }
        }
        if (episodeError != null) item(key = "episodeError") {
            episodeError?.let { error ->
                StatusCard(
                    icon = {
                        Icon(
                            imageVector = Icons.Filled.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                        )
                    },
                    text = error,
                    actionLabel = stringResource(R.string.library_cancel),
                    onAction = { viewModel.clearEpisodeError() },
                )
            }
        }
        if (state is PodcastState.Idle &&
            savedPodcast?.isResumable() == true
        ) item(key = "resume") {
            // Resume offer: a podcast was left part-way through.
            val saved = savedPodcast
            if (state is PodcastState.Idle && saved != null && saved.isResumable()) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.pc_resume_title),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        if (saved.title.isNotBlank()) {
                            Text(
                                text = saved.title,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = if (saved.durationMs > 0) {
                                stringResource(R.string.pc_left_at_of, formatDurationMillis(saved.positionMs), formatDurationMillis(saved.durationMs))
                            } else {
                                stringResource(R.string.pc_left_at, formatDurationMillis(saved.positionMs))
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        // Resume recap (v4.60 slice A):
                        // the chapter left in and the real
                        // remaining time, from the saved
                        // chapters only. While chapters are
                        // still loading or failed, no recap
                        // line is guessed here — the
                        // chapters panel below says why.
                        focusRecap?.let { recap ->
                            PodcastResumeRecapLines(
                                recap = recap,
                                leftOff = true,
                            )
                        }
                        // Wrap-safe at 360dp (v4.57): Suno
                        // resume, Dekho from the same place,
                        // or start over.
                        FlowRow(
                            horizontalArrangement =
                                Arrangement.spacedBy(8.dp),
                            verticalArrangement =
                                Arrangement.spacedBy(4.dp),
                        ) {
                            Button(
                                onClick = {
                                    url = saved.url
                                    transport?.setPlaybackSpeed(saved.speed)
                                    viewModel.play(saved.url, saved.positionMs)
                                },
                                enabled = ready && !resolving,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(R.string.pc_resume))
                            }
                            Button(
                                onClick = {
                                    url = saved.url
                                    openVideo(saved.url, saved.title)
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(
                                    stringResource(
                                        R.string
                                            .v457_video_watch_from_there,
                                    ),
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    clearSavedPodcast(prefs)
                                    savedPodcast = null
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(R.string.pc_start_over))
                            }
                        }
                    }
                }
            }
        }
        item(key = "status") {
            // Status.
            when (val s = state) {
                PodcastState.Idle -> {
                    Text(
                        text = stringResource(R.string.pc_idle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                is PodcastState.Resolving -> StatusCard(
                    icon = { CircularProgressIndicator(modifier = Modifier.size(24.dp)) },
                    text = stringResource(R.string.pc_resolving),
                )
                is PodcastState.Playing -> {
                    val track = s.track
                    // Podcast field for the player pill
                    // (v4.47 Core 8): the playing episode
                    // row names it; a pasted link with no
                    // row stays plain Podcast, never a
                    // guessed field and never Songs.
                    val playingEpisode = episodes
                        .firstOrNull { it.id == track.videoId }
                    // Local position mehfooz (v4.62): one
                    // writer for seek, driving jump and
                    // Agli, so the landing point is saved
                    // on the phone at once, never only on
                    // the next periodic save. Dekho-owned
                    // and outro-finished points stay as
                    // they were; nothing leaves the phone.
                    fun persistPosition(targetMs: Long) {
                        val clamped = StreamRecoveryPolicy
                            .clampSeek(targetMs, durationMs)
                        if (videoId != track.videoId &&
                            clamped >= SAVE_MIN_POSITION_MS &&
                            !(durationMs > 0 &&
                                clamped >= durationMs -
                                SavedPodcast.RESUME_END_MARGIN_MS)
                        ) {
                            val toSave = SavedPodcast(
                                url = track.watchUrl,
                                title = track.title,
                                positionMs = clamped,
                                durationMs = durationMs,
                                speed = speed,
                            )
                            writeSavedPodcast(prefs, toSave)
                            savedPodcast = toSave
                            lastSavedPositionMs = clamped
                            viewModel.updateEpisodePosition(
                                track.videoId, clamped,
                                durationMs, force = true,
                            )
                        }
                    }
                    val nextEpisode = PodcastSleepDrivingPolicy
                        .nextEpisode(episodes, track.videoId)
                    PodcastNowPlayingCard(
                        track = track,
                        podcastCategory = playingEpisode?.let {
                            PodcastCategoryPlanner
                                .displayCategory(it)
                        },
                        isBuffering = PlayIntentPolicy
                            .isBuffering(playbackState),
                        isPlaying = isPlaying,
                        positionMs = positionMs,
                        durationMs = durationMs,
                        speed = speed,
                        onTogglePlayPause = { playerViewModel.togglePlayPause() },
                        onSeek = { target ->
                            playerViewModel.seekTo(target)
                            persistPosition(target)
                        },
                        onJump = { deltaMs ->
                            if (transport != null) {
                                transport.seekBy(deltaMs)
                            } else {
                                playerViewModel.seekTo(
                                    (positionMs + deltaMs).coerceIn(
                                        0L,
                                        durationMs.coerceAtLeast(0L),
                                    ),
                                )
                            }
                            // Jump landing point saved at
                            // once (v4.62), same writer as
                            // seek: a driving -15/+30 tap
                            // survives the app dying.
                            persistPosition(
                                PodcastSleepDrivingPolicy
                                    .jumpTargetMs(
                                        positionMs, deltaMs,
                                        durationMs,
                                    ),
                            )
                        },
                        sleepTimerMinutes = sleepTimerMinutes,
                        sleepRemainingMs = sleepRemainingMs,
                        sleepEndOfEpisode = sleepEndOfTrack,
                        onSetSleepTimer = { minutes ->
                            playerViewModel.setSleepTimer(minutes)
                        },
                        onSleepEndOfEpisode = {
                            playerViewModel.setSleepEndOfTrack()
                        },
                        hasNextEpisode = nextEpisode != null,
                        onNextEpisode = {
                            // Agli (v4.62): save where
                            // this episode was left, then
                            // play the next episode from
                            // its own resume point. Podcast
                            // only; sections never mix.
                            persistPosition(positionMs)
                            nextEpisode?.let {
                                viewModel.playEpisode(it)
                            }
                        },
                        onSpeedSelected = { selected ->
                            transport?.setPlaybackSpeed(selected)
                            if (playingShowKey != null) {
                                // Known show (v4.59 slice A):
                                // this speed belongs to the
                                // show only; the global speed
                                // for other shows is untouched.
                                val current = showPrefsStore.read(
                                    playingEpisodeForPrefs
                                        ?.sourceSubscriptionUrl,
                                    playingEpisodeForPrefs?.show
                                        ?.takeIf {
                                            it.isNotBlank()
                                        } ?: track.artist,
                                ) ?: PodcastShowPref()
                                showPrefsStore.write(
                                    playingEpisodeForPrefs
                                        ?.sourceSubscriptionUrl,
                                    playingEpisodeForPrefs?.show
                                        ?.takeIf {
                                            it.isNotBlank()
                                        } ?: track.artist,
                                    current.copy(
                                        speed = StreamRecoveryPolicy
                                            .sanitizeSpeed(
                                                selected,
                                                SavedPodcast.SPEEDS,
                                            ),
                                    ),
                                )
                                showPrefsRevision++
                            } else {
                                // Unknown show: global speed,
                                // so a later resume comes
                                // back at this speed.
                                prefs.edit().putFloat(
                                    SavedPodcastStore.KEY_SPEED,
                                    StreamRecoveryPolicy
                                        .sanitizeSpeed(
                                            selected,
                                            SavedPodcast.SPEEDS,
                                        ),
                                ).apply()
                            }
                            savedPodcast = savedPodcast?.copy(speed = selected)
                        },
                        onStop = {
                            // Save the resume point before stopping, so
                            // reopening the tab offers to continue here.
                            // Outro finish (v4.59 slice A) saves
                            // nothing: it already closed.
                            if (videoId != track.videoId &&
                                !PodcastShowPrefPolicy
                                    .outroReached(
                                        showPrefsStore.read(
                                            playingEpisodeForPrefs
                                                ?.sourceSubscriptionUrl,
                                            playingEpisodeForPrefs
                                                ?.show
                                                ?.takeIf {
                                                    it.isNotBlank()
                                                } ?: track.artist,
                                        ),
                                        positionMs, durationMs,
                                    ) &&
                                positionMs >= SAVE_MIN_POSITION_MS &&
                                !(durationMs > 0 &&
                                    positionMs >=
                                    durationMs - SavedPodcast.RESUME_END_MARGIN_MS)
                            ) {
                                val toSave = SavedPodcast(
                                    url = track.watchUrl,
                                    title = track.title,
                                    positionMs = positionMs,
                                    durationMs = durationMs,
                                    speed = speed,
                                )
                                writeSavedPodcast(prefs, toSave)
                                savedPodcast = toSave
                            }
                            playerViewModel.stopPodcast()
                            viewModel.clear()
                        },
                    )
                }
                is PodcastState.Error -> StatusCard(
                    icon = {
                        Icon(
                            imageVector = Icons.Filled.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                        )
                    },
                    text = s.message,
                    details = s.details,
                    actionLabel = stringResource(R.string.library_cancel),
                    onAction = { viewModel.clearError() },
                )
            }
        }
        if (notesFocusId != null) item(key = "episodeNotes") {
            PodcastNotesPanel(
                episodeTitle = notesFocusTitle,
                notes = focusNotes,
                canAddAtCurrent =
                    playingTrack?.videoId == notesFocusId,
                currentPositionMs = positionMs,
                onAdd = { position, title, note ->
                    val (updated, result) = notesStore.add(
                        notesFocusId, position, title, note,
                        notesDurationMs,
                    )
                    if (result ==
                        PodcastNoteWriteResult.SAVED
                    ) {
                        notesRevision++
                    }
                    result to updated.size
                },
                onEdit = { noteId, position, title, note ->
                    val (_, result) = notesStore.edit(
                        notesFocusId, noteId, position,
                        title, note, notesDurationMs,
                    )
                    if (result ==
                        PodcastNoteWriteResult.SAVED
                    ) {
                        notesRevision++
                    }
                    result
                },
                onDelete = { noteId ->
                    val (_, result) = notesStore.delete(
                        notesFocusId, noteId,
                    )
                    if (result ==
                        PodcastNoteWriteResult.SAVED
                    ) {
                        notesRevision++
                    }
                    result
                },
                onTapNote = { note ->
                    when (
                        PodcastNotePolicy.tapAction(
                            note.videoId,
                            playingTrack?.videoId,
                            isPlaying,
                        )
                    ) {
                        PodcastNoteTapAction.SEEK_ONLY -> {
                            // Same episode sounding: seek
                            // inside it, nothing else moves.
                            playerViewModel.seekTo(
                                note.positionMs,
                            )
                            true
                        }
                        PodcastNoteTapAction.SEEK_AND_PLAY -> {
                            playerViewModel.seekTo(
                                note.positionMs,
                            )
                            if (!isPlaying) {
                                playerViewModel
                                    .togglePlayPause()
                            }
                            true
                        }
                        PodcastNoteTapAction.PLAY_FROM_NOTE -> {
                            val episode = episodes
                                .firstOrNull {
                                    it.id == note.videoId
                                }
                            if (episode != null) {
                                viewModel.playEpisodeAt(
                                    episode, note.positionMs,
                                )
                                true
                            } else if (
                                PodcastNotePolicy
                                    .validVideoId(
                                        note.videoId,
                                    ) != null
                            ) {
                                viewModel.play(
                                    "https://www.youtube.com" +
                                        "/watch?v=" +
                                        note.videoId,
                                    note.positionMs,
                                )
                                true
                            } else {
                                false
                            }
                        }
                        PodcastNoteTapAction.UNAVAILABLE ->
                            false
                    }
                },
            )
        }
        if (notesFocusId != null) item(key = "episodeChapters") {
            PodcastChaptersPanel(
                episodeTitle = notesFocusTitle,
                state = chaptersState,
                focusVideoId = notesFocusId,
                recap = focusRecap,
                isLoadedFocus =
                    playingTrack?.videoId == notesFocusId,
                isPlaying = isPlaying,
                onRetry = {
                    chaptersRetryForId = notesFocusId
                    chaptersRetryNonce++
                },
                onTapChapter = { chapter ->
                    jumpToFocusTime(chapter.startMs)
                },
            )
        }
        if (notesFocusId != null) item(
            key = "episodeTranscript",
        ) {
            PodcastTranscriptPanel(
                episodeTitle = notesFocusTitle,
                state = transcriptState,
                focusVideoId = notesFocusId,
                onLoad = {
                    transcriptLoadForId = notesFocusId
                    transcriptLoadNonce++
                },
                onTapHit = { hit ->
                    jumpToFocusTime(hit.startMs)
                },
            )
        }
        item(key = "episodesTitle") {
            // Episode manager: queue/status, resume, played state,
            // storage per show. Separate from the library by design.
            Text(
                text = stringResource(R.string.pc_episodes_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
        }
        if (episodes.isNotEmpty()) {
            // Catch-up pack (v4.59 slice C): oldest
            // unplayed episodes inside a 15/30/60 minute
            // budget, planned locally from the rows
            // already here. Tap plays through the same
            // playEpisode path as an episode card; this
            // card never downloads, deletes or marks.
            item(key = "episodeCatchup") {
                PodcastCatchupCard(
                    episodes = episodes,
                    isOfflinePlayable = { episode ->
                        viewModel
                            .isDownloadedEpisodePlayable(
                                episode,
                            )
                    },
                    onPlay = { episode ->
                        prefs.getFloat(
                            SavedPodcastStore.KEY_SPEED, 1f,
                        ).let { saved ->
                            transport?.setPlaybackSpeed(
                                StreamRecoveryPolicy
                                    .sanitizeSpeed(
                                        saved,
                                        SavedPodcast.SPEEDS,
                                    ),
                            )
                        }
                        viewModel.playEpisode(episode)
                    },
                )
            }
        }
        if (episodes.isNotEmpty()) {
            // Podcast Up Next (v4.62 slice A): the
            // user's own listening order, drag + pin,
            // bacha kul waqt, saved on this phone.
            // Played episodes never re-enter alone.
            item(key = "episodeUpNext") {
                PodcastUpNextCard(
                    episodes = episodes,
                    onPlay = { episode ->
                        transport?.setPlaybackSpeed(
                            PodcastShowPrefPolicy.effectiveSpeed(
                                showPrefsStore.read(
                                    episode.sourceSubscriptionUrl,
                                    episode.show,
                                ),
                                prefs.getFloat(
                                    SavedPodcastStore.KEY_SPEED,
                                    1f,
                                ),
                            ),
                        )
                        viewModel.playEpisode(episode)
                    },
                    onRemove = { episode ->
                        viewModel.removeEpisodeFromUpNext(
                            episode.id,
                        )
                    },
                    onSetPinned = { episode, pinned ->
                        viewModel.setEpisodeUpNextPinned(
                            episode.id, pinned,
                        )
                    },
                    onMoveBy = { episode, delta ->
                        viewModel.moveEpisodeInUpNextBy(
                            episode.id, delta,
                        )
                    },
                )
            }
        }
        if (episodes.isEmpty()) {
        item(key = "episodesEmpty") {
            Text(
                text = stringResource(R.string.pc_episodes_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        }
        if (episodes.isNotEmpty()) {
            // Category chips (v4.46 Core 7): All + six
            // with counts, selected chip scrolled into
            // view (360dp/RTL/large-font safe row).
            item(key = "episodeCategories") {
                Column(
                    verticalArrangement =
                        Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(
                            R.string.v446c_categories_title,
                        ),
                        style = MaterialTheme.typography
                            .titleMedium,
                        modifier = Modifier.semantics {
                            heading()
                        },
                    )
                    SelectedChipScrollRow(
                        selectedIndex = selectedCategory
                            ?.let { it.ordinal + 1 } ?: 0,
                        topPadding = 4.dp,
                        bottomPadding = 4.dp,
                        horizontalPadding = 0.dp,
                    ) { chipModifier ->
                        val allLabel = stringResource(
                            R.string.v446c_cat_all,
                        )
                        val allA11y = stringResource(
                            if (selectedCategory == null) {
                                R.string
                                    .v446c_chip_a11y_selected
                            } else {
                                R.string
                                    .v446c_chip_a11y_not_selected
                            },
                            allLabel, episodes.size,
                        )
                        FilterChip(
                            selected = selectedCategory == null,
                            onClick = {
                                selectedCategoryName = null
                            },
                            modifier = chipModifier(0)
                                .semantics {
                                    contentDescription = allA11y
                                },
                            label = {
                                Text(
                                    stringResource(
                                        R.string
                                            .v446c_chip_label_count,
                                        allLabel, episodes.size,
                                    ),
                                )
                            },
                        )
                        PodcastCategory.entries
                            .forEachIndexed { index, category ->
                                val label =
                                    podcastCategoryLabel(category)
                                val count =
                                    categoryCounts[category] ?: 0
                                val a11y = stringResource(
                                    if (selectedCategory ==
                                        category
                                    ) {
                                        R.string
                                            .v446c_chip_a11y_selected
                                    } else {
                                        R.string
                                            .v446c_chip_a11y_not_selected
                                    },
                                    label, count,
                                )
                                FilterChip(
                                    selected =
                                        selectedCategory ==
                                            category,
                                    onClick = {
                                        selectedCategoryName =
                                            category.name
                                    },
                                    modifier =
                                        chipModifier(index + 1)
                                            .semantics {
                                                contentDescription =
                                                    a11y
                                            },
                                    label = {
                                        Text(
                                            stringResource(
                                                R.string
                                                    .v446c_chip_label_count,
                                                label, count,
                                            ),
                                        )
                                    },
                                )
                            }
                    }
                    OutlinedTextField(
                        value = episodeSearch,
                        onValueChange = { episodeSearch = it },
                        label = {
                            Text(
                                stringResource(
                                    R.string.v446c_search_hint,
                                ),
                            )
                        },
                        singleLine = true,
                        trailingIcon = if (
                            episodeSearch.isNotEmpty()
                        ) {
                            {
                                IconButton(
                                    onClick = {
                                        episodeSearch = ""
                                    },
                                    modifier = Modifier
                                        .size(48.dp),
                                ) {
                                    Icon(
                                        imageVector =
                                            Icons.Filled.Close,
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
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            item(key = "episodeCategoryInterest") {
                PodcastCategoryInterestCard(
                    percents = categoryPercents,
                    topCategory = PodcastCategoryInterest
                        .topCategory(categoryWeights),
                    onReset = {
                        viewModel.resetCategoryInterest()
                    },
                )
            }
            item(key = "episodeCategoryClassify") {
                PodcastCategoryClassifyCard(
                    state = categoryClassifyState,
                    onClassify = {
                        viewModel.classifyCategoriesWithGemini()
                    },
                    onOpenAiKeySettings = onOpenAiKeySettings,
                )
            }
            item(key = "episodeFilter") {
                val counts = PodcastEpisodeFilterPlanner
                    .counts(episodes)
                FlowRow(
                    horizontalArrangement =
                        Arrangement.spacedBy(8.dp),
                    verticalArrangement =
                        Arrangement.spacedBy(4.dp),
                ) {
                    PodcastEpisodeFilter.entries.forEach { filter ->
                        FilterChip(
                            selected = episodeFilter == filter,
                            onClick = { episodeFilter = filter },
                            label = {
                                Text(
                                    stringResource(
                                        when (filter) {
                                            PodcastEpisodeFilter.ALL ->
                                                R.string.pc_filter_all
                                            PodcastEpisodeFilter
                                                .UNPLAYED ->
                                                R.string
                                                    .pc_filter_unplayed
                                            PodcastEpisodeFilter
                                                .DOWNLOADED ->
                                                R.string
                                                    .pc_filter_downloaded
                                        },
                                        counts.forFilter(filter),
                                    ),
                                )
                            },
                        )
                    }
                }
            }
            // Topic/guest filter (v4.61 slice C):
            // per-show chips + duration buckets,
            // display-only. Search above already
            // matches title/show/description locally;
            // these chips combine with it and with
            // category + All/Unplayed/Downloaded.
            item(key = "episodeTopicGuestFilter") {
                val showOptions = PodcastTopicGuestFilter
                    .showOptions(episodes)
                val durationCounts = PodcastTopicGuestFilter
                    .durationCounts(episodes)
                Column(
                    verticalArrangement =
                        Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(
                            R.string.v461c_topic_guest_title,
                        ),
                        style = MaterialTheme.typography
                            .titleMedium,
                        modifier = Modifier.semantics {
                            heading()
                        },
                    )
                    Text(
                        text = stringResource(
                            R.string.v461c_topic_guest_note,
                        ),
                        style = MaterialTheme.typography
                            .bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                    if (showOptions.isNotEmpty()) {
                        val selectedShowIndex = showOptions
                            .indexOfFirst { option ->
                                PodcastTopicGuestFilter
                                    .matchesShow(
                                        PodcastEpisode(
                                            id = "",
                                            url = "",
                                            title = "",
                                            show = option.name,
                                        ),
                                        selectedShow,
                                    ) &&
                                    selectedShow != null
                            }
                        SelectedChipScrollRow(
                            selectedIndex =
                                selectedShowIndex + 1,
                            topPadding = 4.dp,
                            bottomPadding = 4.dp,
                            horizontalPadding = 0.dp,
                        ) { chipModifier ->
                            FilterChip(
                                selected = selectedShow == null,
                                onClick = {
                                    selectedShow = null
                                },
                                modifier = chipModifier(0),
                                label = {
                                    Text(
                                        stringResource(
                                            R.string
                                                .v461c_show_all,
                                            episodes.size,
                                        ),
                                        maxLines = 1,
                                        overflow =
                                            TextOverflow
                                                .Ellipsis,
                                    )
                                },
                            )
                            showOptions.forEachIndexed {
                                    index, option ->
                                FilterChip(
                                    selected =
                                        index ==
                                        selectedShowIndex,
                                    onClick = {
                                        selectedShow =
                                            option.name
                                    },
                                    modifier =
                                        chipModifier(index + 1)
                                            .widthIn(
                                                max = 220.dp,
                                            ),
                                    label = {
                                        Text(
                                            stringResource(
                                                R.string
                                                    .v446c_chip_label_count,
                                                option.name,
                                                option.count,
                                            ),
                                            maxLines = 1,
                                            overflow =
                                                TextOverflow
                                                    .Ellipsis,
                                        )
                                    },
                                )
                            }
                        }
                    }
                    Text(
                        text = stringResource(
                            R.string.v461c_duration_title,
                        ),
                        style = MaterialTheme.typography
                            .labelLarge,
                    )
                    FlowRow(
                        horizontalArrangement =
                            Arrangement.spacedBy(8.dp),
                        verticalArrangement =
                            Arrangement.spacedBy(4.dp),
                    ) {
                        PodcastDurationFilter.entries
                            .forEach { bucket ->
                                FilterChip(
                                    selected =
                                        durationFilter == bucket,
                                    onClick = {
                                        durationFilterName =
                                            bucket.name
                                    },
                                    label = {
                                        Text(
                                            stringResource(
                                                when (bucket) {
                                                    PodcastDurationFilter
                                                        .ANY ->
                                                        R.string
                                                            .v461c_duration_any
                                                    PodcastDurationFilter
                                                        .UP_TO_15 ->
                                                        R.string
                                                            .v461c_duration_up_to_15
                                                    PodcastDurationFilter
                                                        .MIN_15_TO_30 ->
                                                        R.string
                                                            .v461c_duration_15_30
                                                    PodcastDurationFilter
                                                        .MIN_30_TO_60 ->
                                                        R.string
                                                            .v461c_duration_30_60
                                                    PodcastDurationFilter
                                                        .OVER_60 ->
                                                        R.string
                                                            .v461c_duration_over_60
                                                    PodcastDurationFilter
                                                        .UNKNOWN ->
                                                        R.string
                                                            .v461c_duration_unknown
                                                },
                                                durationCounts[bucket]
                                                    ?: 0,
                                            ),
                                            maxLines = 1,
                                        )
                                    },
                                )
                            }
                    }
                }
            }
            // Chip + filter + search + show + duration
            // combine exactly; only the plain All view
            // ranks by interest (more-listened up,
            // less down, none hidden).
            val filteredEpisodes = PodcastTopicGuestFilter
                .filter(
                    PodcastCategoryPlanner.filter(
                        episodes, selectedCategory,
                        episodeFilter, episodeSearch,
                    ),
                    selectedShow, durationFilter,
                )
            val visibleEpisodes = if (
                selectedCategory == null &&
                episodeFilter == PodcastEpisodeFilter.ALL &&
                episodeSearch.isBlank() &&
                !PodcastTopicGuestFilter.isActive(
                    selectedShow, durationFilter,
                )
            ) {
                PodcastCategoryPlanner.rankedByInterest(
                    filteredEpisodes, categoryWeights,
                )
            } else {
                filteredEpisodes
            }
            if (visibleEpisodes.isNotEmpty() &&
                (selectedCategory != null ||
                    episodeFilter !=
                    PodcastEpisodeFilter.ALL ||
                    episodeSearch.isNotBlank() ||
                    PodcastTopicGuestFilter.isActive(
                        selectedShow, durationFilter,
                    ))
            ) {
                item(key = "episodeFilterResultsCount") {
                    Text(
                        text = stringResource(
                            R.string.v461c_results_count,
                            visibleEpisodes.size,
                        ),
                        style = MaterialTheme.typography
                            .bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
            }
            if (visibleEpisodes.isEmpty()) {
                item(key = "episodeFilterEmpty") {
                    Column(
                        verticalArrangement =
                            Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(
                                R.string.pc_filter_empty,
                            ),
                            style = MaterialTheme.typography
                                .bodyMedium,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                        // Show all (v4.47 Enh1): one tap
                        // clears search, filter and
                        // category together, so an empty
                        // result is never a dead end.
                        OutlinedButton(
                            onClick = {
                                episodeSearch = ""
                                episodeFilter =
                                    PodcastEpisodeFilter.ALL
                                selectedCategoryName = null
                                selectedShow = null
                                durationFilterName =
                                    PodcastDurationFilter
                                        .ANY.name
                            },
                        ) {
                            Text(
                                stringResource(
                                    R.string.v447c_show_all,
                                ),
                            )
                        }
                    }
                }
            }
            items(
                visibleEpisodes,
                key = { episode -> episode.id },
            ) { episode ->
                PodcastEpisodeCard(
                    episode = episode,
                    onPlay = {
                        // Per-show speed when set (v4.59
                        // slice A), else the global speed;
                        // the service re-applies it on the
                        // transition either way.
                        transport?.setPlaybackSpeed(
                            PodcastShowPrefPolicy.effectiveSpeed(
                                showPrefsStore.read(
                                    episode.sourceSubscriptionUrl,
                                    episode.show,
                                ),
                                prefs.getFloat(
                                    SavedPodcastStore.KEY_SPEED,
                                    1f,
                                ),
                            ),
                        )
                        viewModel.playEpisode(episode)
                    },
                    onWatch = {
                        openVideo(episode.url, episode.title)
                    },
                    onDownload = {
                        viewModel.queueEpisodeDownload(episode.id)
                    },
                    onDownloadNowAnyway = {
                        viewModel.downloadEpisodeNowAnyway(episode.id)
                    },
                    onCancelDownload = {
                        viewModel.cancelEpisodeDownload(episode.id)
                    },
                    onTogglePlayed = {
                        viewModel.setEpisodePlayed(
                            episode.id, !episode.played,
                        )
                    },
                    onDeleteDownload = { episodeToDelete = episode },
                    onChangeCategory = { category ->
                        viewModel.setEpisodeCategory(
                            episode.id, category,
                        )
                    },
                    onResetCategoryToAuto = {
                        viewModel
                            .clearEpisodeCategoryToAuto(
                                episode.id,
                            )
                    },
                    onToggleUpNext = {
                        if (PodcastUpNextPlanner
                                .isQueued(episode)
                        ) {
                            viewModel
                                .removeEpisodeFromUpNext(
                                    episode.id,
                                )
                        } else {
                            viewModel.addEpisodeToUpNext(
                                episode.id,
                            )
                        }
                    },
                )
            }
        }
        // Podcast storage detail (v4.63 slice A):
        // per show MB + episodes, suni/unplayed
        // split, phone-local budget warning and the
        // purani-suni review entry. Whole list, like
        // cleanup — filters stay display-only. The
        // card also stays when a budget is set but
        // nothing is downloaded, so Chief can always
        // turn the budget off again.
        val showStorage = PodcastStoragePlanner
            .byShow(episodes)
        val storageTotal = PodcastStoragePlanner
            .total(episodes)
        val budgetStatus = PodcastStoragePlanner
            .budgetStatus(
                storageTotal.totalBytes, storageBudgetMb,
            )
        val oldPlayed = PodcastStoragePlanner
            .oldPlayedReview(
                episodes, System.currentTimeMillis(),
            )
        if (showStorage.isNotEmpty() ||
            storageBudgetMb > 0
        ) item(
            key = "episodeStorage",
        ) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement =
                        Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(
                            R.string.pc_storage_title,
                        ),
                        style = MaterialTheme
                            .typography.titleMedium,
                    )
                    showStorage.forEach { show ->
                        Text(
                            text = stringResource(
                                R.string.pc_storage_show,
                                show.show.ifBlank {
                                    stringResource(
                                        R.string
                                            .pc_episode_unknown_show,
                                    )
                                },
                                formatFileSize(show.totalBytes),
                            ),
                            style = MaterialTheme
                                .typography.bodyMedium,
                        )
                        Text(
                            text = stringResource(
                                R.string
                                    .pc_storage_show_detail,
                                show.downloadedEpisodes,
                                show.playedEpisodes,
                                formatFileSize(show.playedBytes),
                                show.unplayedEpisodes,
                                formatFileSize(
                                    show.unplayedBytes,
                                ),
                            ),
                            style = MaterialTheme
                                .typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                    Text(
                        text = stringResource(
                            R.string.pc_storage_total,
                            formatFileSize(
                                storageTotal.totalBytes,
                            ),
                        ),
                        style = MaterialTheme
                            .typography.bodyMedium,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                    if (storageTotal
                            .unknownSizeEpisodes > 0
                    ) {
                        Text(
                            text = stringResource(
                                R.string
                                    .pc_storage_unknown_size,
                                storageTotal
                                    .unknownSizeEpisodes,
                            ),
                            style = MaterialTheme
                                .typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(
                            R.string
                                .pc_storage_budget_title,
                        ),
                        style = MaterialTheme
                            .typography.titleSmall,
                    )
                    Text(
                        text = stringResource(
                            R.string.pc_storage_budget_note,
                        ),
                        style = MaterialTheme
                            .typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement =
                            Arrangement.spacedBy(8.dp),
                        verticalArrangement =
                            Arrangement.spacedBy(4.dp),
                    ) {
                        PodcastStoragePlanner
                            .BUDGET_MB_CHOICES
                            .forEach { choiceMb ->
                                FilterChip(
                                    selected =
                                        storageBudgetMb ==
                                            choiceMb,
                                    onClick = {
                                        storageBudgetMb =
                                            choiceMb
                                        storageBudgetStore
                                            .writeMb(choiceMb)
                                    },
                                    label = {
                                        Text(
                                            if (choiceMb == 0) {
                                                stringResource(
                                                    R.string
                                                        .pc_storage_budget_off,
                                                )
                                            } else {
                                                stringResource(
                                                    R.string
                                                        .data_saver_budget_value,
                                                    choiceMb,
                                                )
                                            },
                                        )
                                    },
                                )
                            }
                    }
                    if (budgetStatus.level !=
                        PodcastStorageBudgetLevel.OFF
                    ) {
                        LinearProgressIndicator(
                            progress = {
                                (budgetStatus.percentUsed
                                    .coerceIn(0, 100) /
                                    100f)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            text = when (budgetStatus.level) {
                                PodcastStorageBudgetLevel
                                    .OVER -> stringResource(
                                    R.string
                                        .pc_storage_budget_over,
                                    formatFileSize(
                                        budgetStatus.overBytes,
                                    ),
                                    formatFileSize(
                                        budgetStatus.usedBytes,
                                    ),
                                    formatFileSize(
                                        budgetStatus
                                            .budgetBytes,
                                    ),
                                    budgetStatus.percentUsed,
                                )
                                PodcastStorageBudgetLevel
                                    .NEAR -> stringResource(
                                    R.string
                                        .pc_storage_budget_near,
                                    formatFileSize(
                                        budgetStatus.usedBytes,
                                    ),
                                    formatFileSize(
                                        budgetStatus
                                            .budgetBytes,
                                    ),
                                    budgetStatus.percentUsed,
                                    formatFileSize(
                                        budgetStatus
                                            .remainingBytes,
                                    ),
                                )
                                else -> stringResource(
                                    R.string
                                        .pc_storage_budget_ok,
                                    formatFileSize(
                                        budgetStatus.usedBytes,
                                    ),
                                    formatFileSize(
                                        budgetStatus
                                            .budgetBytes,
                                    ),
                                    budgetStatus.percentUsed,
                                    formatFileSize(
                                        budgetStatus
                                            .remainingBytes,
                                    ),
                                )
                            },
                            style = MaterialTheme
                                .typography.bodyMedium,
                            color = if (
                                budgetStatus.level ==
                                PodcastStorageBudgetLevel.OVER
                            ) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme
                                    .onSurfaceVariant
                            },
                        )
                    }
                    if (oldPlayed.isNotEmpty()) {
                        OutlinedButton(
                            onClick = {
                                oldPlayedSelected = oldPlayed
                                    .map { it.id }.toSet()
                                oldPlayedConfirm = true
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                stringResource(
                                    R.string
                                        .pc_old_played_button,
                                    oldPlayed.size,
                                    formatFileSize(
                                        oldPlayed.sumOf {
                                            it.sizeBytes
                                        },
                                    ),
                                ),
                            )
                        }
                    }
                }
            }
        }
        if (episodeToDelete != null) item(
            key = "episodeDeleteDialog",
        ) {
            // Delete only after explicit confirmation, and only
            // the episode file — never a library song.
            val deleting = episodeToDelete
            if (deleting != null) {
                ResponsiveAlertDialog(
                    onDismissRequest = { episodeToDelete = null },
                    title = {
                        Text(
                            stringResource(
                                R.string.pc_delete_confirm_title,
                            ),
                        )
                    },
                    text = {
                        Text(
                            stringResource(
                                R.string.pc_delete_confirm_body,
                                formatFileSize(deleting.sizeBytes),
                            ),
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                viewModel.deleteDownloadedEpisode(
                                    deleting.id, confirmed = true,
                                )
                                episodeToDelete = null
                            },
                        ) {
                            Text(
                                stringResource(
                                    R.string.pc_delete_confirm_yes,
                                ),
                            )
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = { episodeToDelete = null },
                        ) {
                            Text(
                                stringResource(R.string.library_cancel),
                            )
                        }
                    },
                )
            }
        }
        item(key = "subsTitle") {
            // Subscriptions (v2.84): follow a channel/playlist.
            // Manual check + ~12h background check; honest note, no
            // live-alert claim. Auto-download honours its Wi-Fi rule.
            Text(
                text = stringResource(R.string.pc_subs_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
        }
        item(key = "subsUrl") {
            OutlinedTextField(
                value = subscriptionUrl,
                onValueChange = {
                    subscriptionUrl = it
                    subscriptionBadLink = false
                    subscriptionCapReached = false
                },
                label = { Text(stringResource(R.string.pc_subs_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        item(key = "subsButtons") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    onClick = {
                        when (viewModel.subscribe(subscriptionUrl)) {
                            com.offerpk.musicdownloader.download
                                .PodcastSubscribeOutcome.ADDED,
                            com.offerpk.musicdownloader.download
                                .PodcastSubscribeOutcome
                                .ALREADY_SUBSCRIBED -> {
                                // subscribe() checks only the new one.
                                subscriptionUrl = ""
                            }
                            com.offerpk.musicdownloader.download
                                .PodcastSubscribeOutcome
                                .CAP_REACHED ->
                                subscriptionCapReached = true
                            com.offerpk.musicdownloader.download
                                .PodcastSubscribeOutcome
                                .INVALID_LINK ->
                                subscriptionBadLink = true
                        }
                    },
                    enabled = subscriptionUrl.isNotBlank(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.pc_subs_add))
                }
                OutlinedButton(
                    onClick = { viewModel.checkSubscriptionsNow() },
                    enabled = ready && !subscriptionChecking &&
                        subscriptions.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        stringResource(
                            if (subscriptionChecking) {
                                R.string.pc_subs_checking
                            } else {
                                R.string.pc_subs_check_now
                            },
                        ),
                    )
                }
            }
        }
        if (subscriptionCapReached) item(key = "subsCap") {
            if (subscriptionCapReached) {
                Text(
                    text = stringResource(
                        R.string.pc_subs_cap_reached,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        if (subscriptionBadLink) item(key = "subsBadLink") {
            if (subscriptionBadLink) {
                Text(
                    text = stringResource(R.string.pc_subs_bad_link),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        item(key = "subsNote") {
            Text(
                text = stringResource(R.string.pc_subs_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item(key = "prefetchToggle") {
            // Backlog prefetch (v4.37): opt-in, default
            // off; Wi-Fi-only always, existing gates hold.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) {}
                    .toggleable(
                        value = backlogPrefetch,
                        role = Role.Switch,
                        onValueChange = { enabled ->
                            backlogPrefetch = enabled
                            app?.settings
                                ?.podcastBacklogPrefetchEnabled =
                                enabled
                            if (enabled) {
                                viewModel.runBacklogPrefetch()
                            }
                        },
                    )
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(
                            R.string.pc_backlog_prefetch_title,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = stringResource(
                            R.string.pc_backlog_prefetch_desc,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
                Switch(
                    checked = backlogPrefetch,
                    onCheckedChange = null,
                )
            }
        }
        if (subscriptions.isEmpty()) {
        item(key = "subsEmpty") {
            Text(
                text = stringResource(R.string.pc_subs_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        } else {
        item(key = "subsSummary") {
            val nowMs = System.currentTimeMillis()
            val summary = PodcastSubscriptionPlanner
                .checkSummary(subscriptions, nowMs)
            Text(
                text = stringResource(
                    R.string.pc_subs_summary,
                    summary.total, summary.failed, summary.due,
                    summary.newTotal,
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        subscriptionProgress?.let { progress ->
            item(key = "subsProgress") {
                Text(
                    text = stringResource(
                        R.string.pc_subs_checking_one,
                        progress.title.ifBlank { progress.url },
                        progress.index, progress.total,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            }
            items(
                subscriptions,
                key = { subscription -> subscription.url },
            ) { subscription ->
                PodcastSubscriptionCard(
                    subscription = subscription,
                    checkingThis = subscriptionProgress?.url ==
                        subscription.url,
                    checkEnabled = ready && !subscriptionChecking,
                    onCheckNow = {
                        viewModel.checkSubscriptionNow(
                            subscription.url,
                        )
                    },
                    onAutoDownload = { enabled ->
                        viewModel.setSubscriptionAutoDownload(
                            subscription.url, enabled,
                        )
                    },
                    onAutoWifiOnly = { enabled ->
                        viewModel.setSubscriptionAutoWifiOnly(
                            subscription.url, enabled,
                        )
                    },
                    onAutoChargingOnly = { enabled ->
                        viewModel
                            .setSubscriptionAutoChargingOnly(
                                subscription.url, enabled,
                            )
                    },
                    onAutoMaxQueue = { choice ->
                        viewModel.setSubscriptionAutoMaxQueue(
                            subscription.url, choice,
                        )
                    },
                    onRemove = {
                        unsubscribeConfirmUrl = subscription.url
                    },
                    showPref = remember(
                        subscription.url, showPrefsRevision,
                    ) {
                        showPrefsStore.read(
                            subscription.url, subscription.title,
                        ) ?: PodcastShowPref()
                    },
                    onShowPrefChanged = { pref ->
                        showPrefsStore.write(
                            subscription.url,
                            subscription.title, pref,
                        )
                        showPrefsRevision++
                        // Live-apply when this show is the
                        // one sounding: speed at once, gain
                        // through the service loudness path.
                        // Intro/outro are read by the skip
                        // monitor on its next tick.
                        if (playingEpisodeForPrefs
                                ?.sourceSubscriptionUrl ==
                            subscription.url
                        ) {
                            pref.speed?.let { speed ->
                                transport
                                    ?.setPlaybackSpeed(speed)
                            }
                            transport?.applyEqualizer()
                        }
                    },
                )
            }
        }
        // Played cleanup: only played downloaded episode
        // files, only after explicit confirmation — never
        // automatic, and always the WHOLE list (v4.38
        // filter is display-only).
        val cleanupCandidates = PodcastSubscriptionPlanner
            .playedCleanupCandidates(episodes)
        if (cleanupCandidates.isNotEmpty()) item(
            key = "cleanup",
        ) {
            if (cleanupCandidates.isNotEmpty()) {
                OutlinedButton(
                    onClick = {
                        cleanupSelected = cleanupCandidates
                            .map { it.id }.toSet()
                        cleanupConfirm = true
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        stringResource(
                            R.string.pc_cleanup_played,
                            formatFileSize(
                                PodcastSubscriptionPlanner
                                    .playedCleanupBytes(episodes),
                            ),
                        ),
                    )
                }
            }
        }
        // Offline integrity + safe repair queue
        // (v4.60 slice C): below the categories, so
        // the scroll index above never shifts. The
        // card is always present when episodes exist
        // (check button + honest all-OK line); broken
        // episodes and kept old copies list inside it,
        // each action behind its own confirm dialog.
        if (episodes.isNotEmpty() ||
            repairBackups.isNotEmpty()
        ) item(key = "repairQueue") {
            PodcastRepairCard(
                repairQueue = repairQueue,
                repairBackups = repairBackups,
                scanning = repairScanning,
                hasDownloaded = episodes.any {
                    it.status ==
                        PodcastDownloadStatus.DOWNLOADED
                },
                onCheckNow = {
                    viewModel.scanOfflineIntegrity(
                        force = true,
                    )
                },
                onRepair = { repairToConfirm = it },
                onDeleteBackup = { backupToDelete = it },
                onRestoreBackup = { backupToRestore = it },
            )
        }
        if (repairToConfirm != null) item(
            key = "repairDialog",
        ) {
            repairToConfirm?.let { itemToRepair ->
                ResponsiveAlertDialog(
                    onDismissRequest = {
                        repairToConfirm = null
                    },
                    title = {
                        Text(
                            stringResource(
                                R.string
                                    .pc_repair_confirm_title,
                            ),
                        )
                    },
                    text = {
                        Text(
                            stringResource(
                                R.string
                                    .pc_repair_confirm_body,
                            ),
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                viewModel.startEpisodeRepair(
                                    itemToRepair.episodeId,
                                    confirmed = true,
                                )
                                repairToConfirm = null
                            },
                        ) {
                            Text(
                                stringResource(
                                    R.string
                                        .pc_repair_confirm_yes,
                                ),
                            )
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = {
                                repairToConfirm = null
                            },
                        ) {
                            Text(
                                stringResource(
                                    R.string.library_cancel,
                                ),
                            )
                        }
                    },
                )
            }
        }
        if (backupToDelete != null) item(
            key = "repairBackupDeleteDialog",
        ) {
            backupToDelete?.let { backup ->
                ResponsiveAlertDialog(
                    onDismissRequest = {
                        backupToDelete = null
                    },
                    title = {
                        Text(
                            stringResource(
                                R.string
                                    .pc_repair_backup_delete_title,
                            ),
                        )
                    },
                    text = {
                        Text(
                            stringResource(
                                R.string
                                    .pc_repair_backup_delete_body,
                                formatFileSize(
                                    backup.sizeBytes,
                                ),
                            ),
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                viewModel.deleteRepairBackup(
                                    backup.backupFileName,
                                    confirmed = true,
                                )
                                backupToDelete = null
                            },
                        ) {
                            Text(
                                stringResource(
                                    R.string
                                        .pc_repair_backup_delete,
                                ),
                            )
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = {
                                backupToDelete = null
                            },
                        ) {
                            Text(
                                stringResource(
                                    R.string.library_cancel,
                                ),
                            )
                        }
                    },
                )
            }
        }
        if (backupToRestore != null) item(
            key = "repairBackupRestoreDialog",
        ) {
            backupToRestore?.let { backup ->
                ResponsiveAlertDialog(
                    onDismissRequest = {
                        backupToRestore = null
                    },
                    title = {
                        Text(
                            stringResource(
                                R.string
                                    .pc_repair_backup_restore_title,
                            ),
                        )
                    },
                    text = {
                        Text(
                            stringResource(
                                R.string
                                    .pc_repair_backup_restore_body,
                            ),
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                viewModel.restoreRepairBackup(
                                    backup.episodeId,
                                    confirmed = true,
                                )
                                backupToRestore = null
                            },
                        ) {
                            Text(
                                stringResource(
                                    R.string
                                        .pc_repair_backup_restore,
                                ),
                            )
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = {
                                backupToRestore = null
                            },
                        ) {
                            Text(
                                stringResource(
                                    R.string.library_cancel,
                                ),
                            )
                        }
                    },
                )
            }
        }
        if (unsubscribeConfirmUrl != null) item(
            key = "unsubscribeDialog",
        ) {
            unsubscribeConfirmUrl?.let { confirmUrl ->
                ResponsiveAlertDialog(
                    onDismissRequest = { unsubscribeConfirmUrl = null },
                    title = {
                        Text(stringResource(R.string.pc_subs_remove))
                    },
                    text = {
                        Text(
                            stringResource(
                                R.string.pc_unsubscribe_confirm_body,
                            ),
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                viewModel.unsubscribe(confirmUrl)
                                unsubscribeConfirmUrl = null
                            },
                        ) {
                            Text(stringResource(R.string.pc_subs_remove))
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = { unsubscribeConfirmUrl = null },
                        ) {
                            Text(stringResource(R.string.library_cancel))
                        }
                    },
                )
            }
        }
        if (cleanupConfirm) item(key = "cleanupDialog") {
            if (cleanupConfirm) {
                // Review list (v4.58 slice C): every
                // played downloaded file with title,
                // show and size, ticked by default;
                // only ticked files are deleted and
                // the selection is revalidated at
                // confirm in the manager.
                val reviewItems = PodcastSubscriptionPlanner
                    .playedCleanupReview(episodes)
                val selectedNow = PodcastSubscriptionPlanner
                    .playedCleanupSelection(
                        episodes, cleanupSelected,
                    )
                ResponsiveAlertDialog(
                    onDismissRequest = { cleanupConfirm = false },
                    title = {
                        Text(
                            stringResource(
                                R.string.pc_cleanup_confirm_title,
                            ),
                        )
                    },
                    text = {
                        Column(
                            verticalArrangement =
                                Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                stringResource(
                                    R.string
                                        .pc_cleanup_review_body,
                                ),
                            )
                            Text(
                                text = stringResource(
                                    R.string.pc_cleanup_selected,
                                    selectedNow.size,
                                    formatFileSize(
                                        PodcastSubscriptionPlanner
                                            .playedCleanupSelectedBytes(
                                                episodes,
                                                cleanupSelected,
                                            ),
                                    ),
                                ),
                                style = MaterialTheme
                                    .typography.bodyMedium,
                            )
                            Row(
                                horizontalArrangement =
                                    Arrangement.spacedBy(8.dp),
                            ) {
                                TextButton(
                                    onClick = {
                                        cleanupSelected =
                                            reviewItems
                                                .map { it.id }
                                                .toSet()
                                    },
                                ) {
                                    Text(
                                        stringResource(
                                            R.string.select_all,
                                        ),
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        cleanupSelected =
                                            emptySet()
                                    },
                                ) {
                                    Text(
                                        stringResource(
                                            R.string.deselect_all,
                                        ),
                                    )
                                }
                            }
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 320.dp),
                            ) {
                                items(
                                    reviewItems,
                                    key = { it.id },
                                ) { item ->
                                    val ticked =
                                        item.id in cleanupSelected
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .semantics(
                                                mergeDescendants =
                                                    true,
                                            ) {}
                                            .toggleable(
                                                value = ticked,
                                                role = Role.Checkbox,
                                                onValueChange = {
                                                    cleanupSelected =
                                                        if (it) {
                                                            cleanupSelected +
                                                                item.id
                                                        } else {
                                                            cleanupSelected -
                                                                item.id
                                                        }
                                                },
                                            )
                                            .padding(vertical = 4.dp),
                                        verticalAlignment =
                                            Alignment
                                                .CenterVertically,
                                    ) {
                                        Checkbox(
                                            checked = ticked,
                                            onCheckedChange = null,
                                        )
                                        Column(
                                            modifier = Modifier
                                                .weight(1f),
                                        ) {
                                            Text(
                                                text = item.title
                                                    .ifBlank {
                                                        item.show
                                                    },
                                                style = MaterialTheme
                                                    .typography
                                                    .bodyMedium,
                                                maxLines = 2,
                                                overflow =
                                                    TextOverflow
                                                        .Ellipsis,
                                            )
                                            Text(
                                                text = stringResource(
                                                    R.string
                                                        .pc_cleanup_item_desc,
                                                    item.show,
                                                    formatFileSize(
                                                        item.sizeBytes,
                                                    ),
                                                ),
                                                style = MaterialTheme
                                                    .typography
                                                    .bodySmall,
                                                color = MaterialTheme
                                                    .colorScheme
                                                    .onSurfaceVariant,
                                                maxLines = 2,
                                                overflow =
                                                    TextOverflow
                                                        .Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                viewModel.cleanupPlayedEpisodes(
                                    confirmed = true,
                                    selectedIds = cleanupSelected,
                                )
                                cleanupConfirm = false
                            },
                            enabled = selectedNow.isNotEmpty(),
                        ) {
                            Text(
                                stringResource(
                                    R.string.pc_cleanup_confirm_yes,
                                ),
                            )
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = { cleanupConfirm = false },
                        ) {
                            Text(stringResource(R.string.library_cancel))
                        }
                    },
                )
            }
        }
        if (oldPlayedConfirm) item(key = "oldPlayedDialog") {
            if (oldPlayedConfirm) {
                // Purani-suni review (v4.63 slice A):
                // played downloaded episodes added
                // 30+ days ago, oldest first, ticked
                // by default. Listing deletes nothing;
                // only the explicit delete tap below
                // deletes, only ticked rows still
                // valid at that moment, through the
                // existing confirmed cleanup path.
                val nowMs = System.currentTimeMillis()
                val reviewItems = PodcastStoragePlanner
                    .oldPlayedReview(episodes, nowMs)
                val selectedNow = PodcastStoragePlanner
                    .oldPlayedSelection(
                        episodes, oldPlayedSelected, nowMs,
                    )
                ResponsiveAlertDialog(
                    onDismissRequest = {
                        oldPlayedConfirm = false
                    },
                    title = {
                        Text(
                            stringResource(
                                R.string.pc_old_played_title,
                            ),
                        )
                    },
                    text = {
                        Column(
                            verticalArrangement =
                                Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                stringResource(
                                    R.string
                                        .pc_old_played_body,
                                ),
                            )
                            Text(
                                text = stringResource(
                                    R.string.pc_cleanup_selected,
                                    selectedNow.size,
                                    formatFileSize(
                                        selectedNow.sumOf {
                                            it.sizeBytes
                                        },
                                    ),
                                ),
                                style = MaterialTheme
                                    .typography.bodyMedium,
                            )
                            Row(
                                horizontalArrangement =
                                    Arrangement.spacedBy(8.dp),
                            ) {
                                TextButton(
                                    onClick = {
                                        oldPlayedSelected =
                                            reviewItems
                                                .map { it.id }
                                                .toSet()
                                    },
                                ) {
                                    Text(
                                        stringResource(
                                            R.string.select_all,
                                        ),
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        oldPlayedSelected =
                                            emptySet()
                                    },
                                ) {
                                    Text(
                                        stringResource(
                                            R.string.deselect_all,
                                        ),
                                    )
                                }
                            }
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 320.dp),
                            ) {
                                items(
                                    reviewItems,
                                    key = { it.id },
                                ) { item ->
                                    val ticked =
                                        item.id in
                                            oldPlayedSelected
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .semantics(
                                                mergeDescendants =
                                                    true,
                                            ) {}
                                            .toggleable(
                                                value = ticked,
                                                role = Role.Checkbox,
                                                onValueChange = {
                                                    oldPlayedSelected =
                                                        if (it) {
                                                            oldPlayedSelected +
                                                                item.id
                                                        } else {
                                                            oldPlayedSelected -
                                                                item.id
                                                        }
                                                },
                                            )
                                            .padding(vertical = 4.dp),
                                        verticalAlignment =
                                            Alignment
                                                .CenterVertically,
                                    ) {
                                        Checkbox(
                                            checked = ticked,
                                            onCheckedChange = null,
                                        )
                                        Column(
                                            modifier = Modifier
                                                .weight(1f),
                                        ) {
                                            Text(
                                                text = item.title
                                                    .ifBlank {
                                                        item.show
                                                    },
                                                style = MaterialTheme
                                                    .typography
                                                    .bodyMedium,
                                                maxLines = 2,
                                                overflow =
                                                    TextOverflow
                                                        .Ellipsis,
                                            )
                                            Text(
                                                text = stringResource(
                                                    R.string
                                                        .pc_old_played_item_desc,
                                                    item.show,
                                                    formatFileSize(
                                                        item.sizeBytes,
                                                    ),
                                                    item.ageDays
                                                        .toInt(),
                                                ),
                                                style = MaterialTheme
                                                    .typography
                                                    .bodySmall,
                                                color = MaterialTheme
                                                    .colorScheme
                                                    .onSurfaceVariant,
                                                maxLines = 2,
                                                overflow =
                                                    TextOverflow
                                                        .Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                // Revalidate at the tap:
                                // only ids still purani
                                // suni right now go to
                                // the confirmed cleanup.
                                val ids = PodcastStoragePlanner
                                    .oldPlayedSelection(
                                        episodes,
                                        oldPlayedSelected,
                                        System
                                            .currentTimeMillis(),
                                    )
                                    .map { it.id }.toSet()
                                if (ids.isNotEmpty()) {
                                    viewModel
                                        .cleanupPlayedEpisodes(
                                            confirmed = true,
                                            selectedIds = ids,
                                        )
                                }
                                oldPlayedConfirm = false
                            },
                            enabled = selectedNow.isNotEmpty(),
                        ) {
                            Text(
                                stringResource(
                                    R.string
                                        .pc_old_played_delete,
                                ),
                            )
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = {
                                oldPlayedConfirm = false
                            },
                        ) {
                            Text(
                                stringResource(
                                    R.string.library_cancel,
                                ),
                            )
                        }
                    },
                )
            }
        }
        item(key = "managerNote") {
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.pc_manager_note),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }

    }
}

/**
 * Urdu status under the language select: every state is said
 * plainly — captions loading, model download (Wi-Fi, size shown),
 * translating progress, the current Urdu sentence (RTL), or the
 * honest fallback with the original voice still playing.
 */
@Composable
private fun PodcastUrduStatus(
    state: PodcastUrduState,
    onDownloadModel: () -> Unit,
    onInstallVoice: () -> Boolean,
) {
    var installFailed by remember { mutableStateOf(false) }
    when (state) {
        PodcastUrduState.Idle -> Unit
        PodcastUrduState.LoadingCaptions -> Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp))
            Text(
                text = stringResource(R.string.pc_urdu_loading_captions),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        PodcastUrduState.ModelNeeded -> Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(
                    R.string.pc_urdu_model_needed,
                    PodcastUrduPolicy.MODEL_SIZE_MB,
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(onClick = onDownloadModel) {
                Text(stringResource(R.string.pc_urdu_model_download))
            }
        }
        PodcastUrduState.DownloadingModel -> Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp))
            Text(
                text = stringResource(
                    R.string.pc_urdu_model_downloading,
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        is PodcastUrduState.Translating -> Text(
            text = stringResource(
                R.string.pc_urdu_translating, state.done, state.total,
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
        is PodcastUrduState.Ready -> Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (state.voiceState) {
                PodcastUrduSpeaker.State.READY -> Text(
                    text = stringResource(R.string.pc_urdu_ready),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.semantics {
                        liveRegion =
                            androidx.compose.ui.semantics
                                .LiveRegionMode.Polite
                    },
                )
                PodcastUrduSpeaker.State.STARTING -> Text(
                    text = stringResource(
                        R.string.pc_urdu_tts_checking,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                PodcastUrduSpeaker.State.UNAVAILABLE -> Text(
                    text = stringResource(
                        R.string.pc_urdu_tts_unavailable,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                PodcastUrduSpeaker.State.VOICE_MISSING -> {
                    Text(
                        text = stringResource(
                            R.string.pc_urdu_tts_missing,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OutlinedButton(onClick = {
                        installFailed = !onInstallVoice()
                    }) {
                        Text(
                            stringResource(
                                R.string.pc_urdu_tts_install,
                            ),
                        )
                    }
                }
            }
            if (installFailed) {
                Text(
                    text = stringResource(
                        R.string.pc_urdu_tts_install_failed,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            state.currentText?.takeIf { it.isNotBlank() }?.let { text ->
                Text(
                    text = stringResource(
                        R.string.pc_urdu_sentence_label,
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                ) {
                    Text(
                        text = text,
                        // Urdu joining breaks under Latin
                        // letter-spacing (v3.83): dedicated
                        // style even in English UI.
                        style = MaterialTheme.typography
                            .titleMedium.copy(
                                letterSpacing = 0.sp,
                                lineHeight = MaterialTheme
                                    .typography.titleMedium
                                    .fontSize * 1.9f,
                            ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        is PodcastUrduState.Fallback -> Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(
                    when (state.kind) {
                        PodcastUrduPolicy.Fallback.NO_CAPTIONS ->
                            R.string.pc_urdu_no_captions
                        PodcastUrduPolicy.Fallback.MODEL_MISSING ->
                            R.string.pc_urdu_model_missing
                        PodcastUrduPolicy.Fallback.TTS_VOICE_MISSING ->
                            R.string.pc_urdu_tts_missing
                        else -> R.string.pc_urdu_failed
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (state.kind ==
                PodcastUrduPolicy.Fallback.MODEL_MISSING
            ) {
                Button(onClick = onDownloadModel) {
                    Text(
                        stringResource(R.string.pc_urdu_model_download),
                    )
                }
            }
            if (state.kind ==
                PodcastUrduPolicy.Fallback.TTS_VOICE_MISSING
            ) {
                OutlinedButton(onClick = { onInstallVoice() }) {
                    Text(stringResource(R.string.pc_urdu_tts_install))
                }
            }
        }
    }
}

/**
 * The podcast that is streaming now: artwork, title, seek bar,
 * ±15s / ±30s jump, speed (1x / 1.25x / 1.5x / 2x), pause, Stop.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PodcastNowPlayingCard(
    track: PreviewTrack,
    /**
     * Podcast-internal field (v4.47 Core 8), or null
     * when the playing link has no episode row. The
     * pill reads "Podcast • field", or plain Podcast
     * when null — never Songs.
     */
    podcastCategory: PodcastCategory? = null,
    /** Buffering truth (v4.47 Core 8): spinner + state. */
    isBuffering: Boolean = false,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    speed: Float,
    onTogglePlayPause: () -> Unit,
    onSeek: (Long) -> Unit,
    onJump: (Long) -> Unit,
    onSpeedSelected: (Float) -> Unit,
    onStop: () -> Unit,
    // Podcast sleep (v4.62 slice C): same armed
    // timer Now Playing shows; fade + pause stay in
    // PlayerViewModel, this card only arms/cancels.
    sleepTimerMinutes: Int? = null,
    sleepRemainingMs: Long? = null,
    sleepEndOfEpisode: Boolean = false,
    onSetSleepTimer: (Int?) -> Unit = {},
    onSleepEndOfEpisode: () -> Unit = {},
    // Driving Agli (v4.62): next episode exists or
    // the bare button disables with its reason.
    hasNextEpisode: Boolean = false,
    onNextEpisode: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Card(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.pc_now_playing),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                // Podcast field pill (v4.47 Core 8):
                // "Podcast • ISP" when the episode row
                // names a field, plain Podcast otherwise.
                // Label only, merged for TalkBack.
                val podcastPillLabel = if (
                    podcastCategory != null
                ) {
                    stringResource(
                        R.string.v447c_podcast_category_label,
                        podcastCategoryLabel(podcastCategory),
                    )
                } else {
                    stringResource(R.string.v446c_cat_podcast)
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(
                            MaterialTheme.colorScheme
                                .secondaryContainer,
                        )
                        .semantics(mergeDescendants = true) {
                            contentDescription =
                                podcastPillLabel
                        }
                        .padding(
                            horizontal = 10.dp, vertical = 4.dp,
                        ),
                ) {
                    Text(
                        text = podcastPillLabel,
                        style = MaterialTheme.typography
                            .labelMedium,
                        color = MaterialTheme.colorScheme
                            .onSecondaryContainer,
                    )
                }
                Spacer(modifier = Modifier.size(8.dp))
                // Label only, not a dead button (v3.83).
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement =
                    Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .background(
                            MaterialTheme.colorScheme
                                .secondaryContainer,
                            RoundedCornerShape(50),
                        )
                        .padding(
                            horizontal = 10.dp, vertical = 4.dp,
                        ),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Cloud,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        stringResource(R.string.pc_streaming_chip),
                        style = MaterialTheme.typography
                            .labelMedium,
                    )
                }
            }

            RemoteArtwork(
                thumbnailUrl = track.thumbnailUrl,
                modifier = Modifier
                    .size(200.dp)
                    .clip(RoundedCornerShape(16.dp)),
            )

            Text(
                text = track.title,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                // Display only (v4.45): a stored blank /
                // "Unknown artist" reads in the app language;
                // the stored value itself is never rewritten.
                text = displayArtist(
                    track.artist,
                    stringResource(R.string.library_unknown_artist),
                ),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )

            // Seek bar.
            var sliderPosition by remember(track.videoId) {
                mutableStateOf<Float?>(null)
            }
            // SeekBarPolicy truth (v4.45), same as Now
            // Playing: while the duration is unknown the
            // thumb stays at the start (never coerced to
            // the end of a 0..1 placeholder range), seek is
            // disabled, and the drag label is the clamped
            // drag target. Known duration: exact as before.
            val sliderRange = 0f..SeekBarPolicy.rangeEnd(durationMs)
            val effectivePositionMs = sliderPosition?.let {
                SeekBarPolicy.dragTargetMs(it, durationMs)
            } ?: positionMs
            val seekLabel = stringResource(R.string.content_seek)
            val seekBackLabel = stringResource(
                R.string.podcast_skip_back_15,
            )
            val seekForwardLabel = stringResource(
                R.string.podcast_skip_forward_15,
            )
            val remainingMs = SeekBarPolicy.remainingMs(
                effectivePositionMs, durationMs,
            )
            val seekState = if (remainingMs != null) {
                stringResource(
                    R.string.slider_time_remaining_state,
                    formatSpokenDurationMillis(effectivePositionMs),
                    formatSpokenDurationMillis(durationMs),
                    formatSpokenDurationMillis(remainingMs),
                )
            } else {
                // Unknown duration (v4.45): say so plainly
                // instead of "0:10 of 0:00".
                stringResource(
                    R.string.v445c_seek_unknown_duration_state,
                    formatSpokenDurationMillis(positionMs),
                )
            }
            MediaLtr {
            Slider(
                value = SeekBarPolicy.thumbValue(
                    sliderPosition, positionMs, durationMs,
                ),
                onValueChange = { sliderPosition = it },
                onValueChangeFinished = {
                    sliderPosition?.let {
                        onSeek(
                            SeekBarPolicy.dragTargetMs(it, durationMs),
                        )
                    }
                    sliderPosition = null
                },
                valueRange = sliderRange,
                enabled = SeekBarPolicy.seekEnabled(durationMs),
                modifier = Modifier.fillMaxWidth().semantics {
                    contentDescription = seekLabel
                    stateDescription = seekState
                    // v4.39: TalkBack setProgress quantised
                    // to the same 15s step as the jump
                    // buttons, never a huge slice.
                    setProgress { requested ->
                        onSeek(
                            SeekBarPolicy.accessibilityTargetMs(
                                requested, positionMs, durationMs,
                                stepMs = 15_000L,
                            ),
                        )
                        true
                    }
                    customActions = listOf(
                        CustomAccessibilityAction(seekBackLabel) {
                            onJump(-15_000L); true
                        },
                        CustomAccessibilityAction(
                            seekForwardLabel,
                        ) {
                            onJump(15_000L); true
                        },
                    )
                },
            )
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(
                    // v4.18 drag target, not stale position.
                    text = formatDurationMillis(
                        effectivePositionMs,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = formatDurationMillis(durationMs),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            }
            // Jump back / forward — the buttons a long podcast
            // needs when something was missed or is worth skipping.
            // v4.24: jump order -30s -15s +15s +30s;
            // speed chips and Play/Stop stay RTL.
            MediaLtr {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(-30_000L, -15_000L, 15_000L, 30_000L).forEach { deltaMs ->
                    val jumpLabel = stringResource(
                        if (deltaMs < 0) {
                            R.string.podcast_jump_back
                        } else {
                            R.string.podcast_jump_forward
                        },
                        (kotlin.math.abs(deltaMs) / 1000).toInt(),
                    )
                    OutlinedButton(
                        onClick = { onJump(deltaMs) },
                        enabled = durationMs > 0,
                        contentPadding = PaddingValues(horizontal = 4.dp),
                        modifier = Modifier.weight(1f)
                            .semantics {
                                contentDescription = jumpLabel
                            },
                    ) {
                        Text(
                            if (deltaMs < 0) {
                                "-${-deltaMs / 1000}s"
                            } else {
                                "+${deltaMs / 1000}s"
                            },
                        )
                    }
                }
            }
            }

            // Playback speed. FlowRow so the chips wrap instead of
            // clipping on a narrow phone.
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(
                    8.dp,
                    Alignment.CenterHorizontally,
                ),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.pc_speed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SavedPodcast.SPEEDS.forEach { option ->
                    FilterChip(
                        selected = speed == option,
                        onClick = { onSpeedSelected(option) },
                        label = { Text(formatSpeed(option)) },
                    )
                }
            }

            // Podcast sleep (v4.62 slice C): 15/30/45/60
            // or qist khatam (end of this episode), with
            // the existing fade before pause. Chips wrap
            // at 360dp / large font; the armed choice and
            // remaining time read from the same timer
            // Now Playing shows, so the two never differ.
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(
                    8.dp,
                    Alignment.CenterHorizontally,
                ),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(
                        R.string.v462c_podcast_sleep,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
                PodcastSleepDrivingPolicy.SLEEP_MINUTES
                    .forEach { minutes ->
                        FilterChip(
                            selected = sleepTimerMinutes ==
                                minutes && !sleepEndOfEpisode,
                            onClick = {
                                onSetSleepTimer(minutes)
                            },
                            label = {
                                Text(
                                    stringResource(
                                        R.string.sleep_minutes,
                                        minutes,
                                    ),
                                )
                            },
                            modifier = Modifier.heightIn(
                                min = 48.dp,
                            ),
                        )
                    }
                FilterChip(
                    selected = sleepEndOfEpisode,
                    onClick = onSleepEndOfEpisode,
                    label = {
                        Text(
                            stringResource(
                                R.string
                                    .v462c_sleep_end_episode,
                            ),
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
                FilterChip(
                    selected = sleepTimerMinutes == null &&
                        !sleepEndOfEpisode,
                    onClick = { onSetSleepTimer(null) },
                    label = {
                        Text(
                            stringResource(
                                R.string.v462c_sleep_off,
                            ),
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
            if (sleepRemainingMs != null &&
                (sleepTimerMinutes != null ||
                    sleepEndOfEpisode)
            ) {
                Text(
                    text = stringResource(
                        R.string.sleep_in,
                        formatDurationMillis(
                            sleepRemainingMs,
                        ),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            }

            // Driving mode (v4.62 slice C): bare thumb
            // buttons only — -15, Play/Pause, +30, Agli.
            // Normal controls above stay untouched; this
            // row is added, nothing is removed.
            var drivingMode by rememberSaveable {
                mutableStateOf(false)
            }
            FilterChip(
                selected = drivingMode,
                onClick = { drivingMode = !drivingMode },
                label = {
                    Text(
                        stringResource(
                            R.string.v462c_driving_mode,
                        ),
                    )
                },
                modifier = Modifier.heightIn(min = 48.dp),
            )
            if (drivingMode) {
                val drivingHeight = PodcastSleepDrivingPolicy
                    .DRIVING_BUTTON_HEIGHT_DP.dp
                val backLabel = stringResource(
                    R.string.podcast_jump_back, 15,
                )
                val forwardLabel = stringResource(
                    R.string.podcast_jump_forward, 30,
                )
                val nextLabel = stringResource(
                    if (hasNextEpisode) {
                        R.string.v462c_next_episode
                    } else {
                        R.string.v462c_no_next_episode
                    },
                )
                val drivingPlayPauseLabel = stringResource(
                    if (isPlaying) {
                        R.string.content_pause
                    } else {
                        R.string.content_play
                    },
                )
                MediaLtr {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement
                        .spacedBy(
                            PodcastSleepDrivingPolicy
                                .DRIVING_GAP_DP.dp,
                        ),
                    verticalAlignment = Alignment
                        .CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = {
                            onJump(
                                PodcastSleepDrivingPolicy
                                    .DRIVING_BACK_MS,
                            )
                        },
                        enabled = durationMs > 0,
                        contentPadding = PaddingValues(
                            horizontal = 2.dp,
                        ),
                        modifier = Modifier.weight(1f)
                            .height(drivingHeight)
                            .semantics {
                                contentDescription = backLabel
                            },
                    ) {
                        Text(
                            "-15s",
                            style = MaterialTheme.typography
                                .titleMedium,
                        )
                    }
                    FilledIconButton(
                        onClick = onTogglePlayPause,
                        modifier = Modifier.weight(1.4f)
                            .height(drivingHeight)
                            .semantics {
                                contentDescription =
                                    drivingPlayPauseLabel
                            },
                        colors = IconButtonDefaults
                            .filledIconButtonColors(
                                containerColor = MaterialTheme
                                    .colorScheme.primary,
                                contentColor = MaterialTheme
                                    .colorScheme.onPrimary,
                            ),
                    ) {
                        Icon(
                            imageVector = if (isPlaying) {
                                Icons.Filled.Pause
                            } else {
                                Icons.Filled.PlayArrow
                            },
                            contentDescription = null,
                            modifier = Modifier.size(56.dp),
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            onJump(
                                PodcastSleepDrivingPolicy
                                    .DRIVING_FORWARD_MS,
                            )
                        },
                        enabled = durationMs > 0,
                        contentPadding = PaddingValues(
                            horizontal = 2.dp,
                        ),
                        modifier = Modifier.weight(1f)
                            .height(drivingHeight)
                            .semantics {
                                contentDescription =
                                    forwardLabel
                            },
                    ) {
                        Text(
                            "+30s",
                            style = MaterialTheme.typography
                                .titleMedium,
                        )
                    }
                    OutlinedButton(
                        onClick = onNextEpisode,
                        enabled = hasNextEpisode,
                        contentPadding = PaddingValues(
                            horizontal = 2.dp,
                        ),
                        modifier = Modifier.weight(1.2f)
                            .height(drivingHeight)
                            .semantics {
                                contentDescription = nextLabel
                            },
                    ) {
                        Column(
                            horizontalAlignment = Alignment
                                .CenterHorizontally,
                        ) {
                            Icon(
                                imageVector = Icons.Filled
                                    .SkipNext,
                                contentDescription = null,
                                modifier = Modifier.size(32.dp),
                            )
                            Text(
                                text = stringResource(
                                    R.string
                                        .v462c_next_episode,
                                ),
                                style = MaterialTheme
                                    .typography.titleMedium,
                                maxLines = 1,
                            )
                        }
                    }
                }
                }
                if (!hasNextEpisode) {
                    Text(
                        text = stringResource(
                            R.string.v462c_no_next_episode,
                        ),
                        style = MaterialTheme.typography
                            .bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
            }

            // Pause/Play + Stop. Stop is the only way to end the
            // stream (besides the notification's Stop button) — it is
            // a full button, not a small icon, so it is easy to hit.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(
                    24.dp,
                    Alignment.CenterHorizontally,
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Buffering truth (v4.47 Core 8), same
                // pattern as Now Playing v4.36: spinner
                // in the same big button, TalkBack state
                // says buffering, the action name stays
                // Pause and the tap still pauses.
                val bufferingLabel = stringResource(
                    R.string.playback_buffering,
                )
                // Resume truth (v4.48 Core 9): a podcast
                // paused part-way names Resume, because
                // the tap continues there; Play only
                // before it has really started. Same
                // policy as Preview; buffering stays the
                // state, never the action name.
                val playPauseLabel = stringResource(
                    when (
                        PlaybackLabelPolicy.playPauseLabel(
                            isPlaying, positionMs,
                        )
                    ) {
                        PlayPauseLabelKind.PAUSE ->
                            R.string.content_pause
                        PlayPauseLabelKind.RESUME ->
                            R.string.content_resume
                        PlayPauseLabelKind.PLAY ->
                            R.string.content_play
                    },
                )
                FilledIconButton(
                    onClick = onTogglePlayPause,
                    modifier = Modifier
                        .size(72.dp)
                        .semantics {
                            contentDescription = playPauseLabel
                            if (isBuffering) {
                                stateDescription =
                                    bufferingLabel
                            }
                        },
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                ) {
                    if (isBuffering) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(40.dp),
                            color = MaterialTheme.colorScheme
                                .onPrimary,
                            strokeWidth = 4.dp,
                        )
                    } else {
                        Icon(
                            imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(48.dp),
                        )
                    }
                }
                OutlinedButton(
                    onClick = onStop,
                    modifier = Modifier.height(56.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Stop,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = stringResource(R.string.pc_stop),
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
            // Buffering announcement (v4.47 Core 8):
            // always composed so TalkBack speaks the
            // change; empty when not buffering.
            LiveStatusText(
                text = if (isBuffering) {
                    stringResource(R.string.playback_buffering)
                } else {
                    ""
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PodcastEpisodeCard(
    episode: PodcastEpisode,
    onPlay: () -> Unit,
    onWatch: () -> Unit = {},
    onDownload: () -> Unit,
    onDownloadNowAnyway: () -> Unit,
    onCancelDownload: () -> Unit,
    onTogglePlayed: () -> Unit,
    onDeleteDownload: () -> Unit,
    onChangeCategory: (PodcastCategory) -> Unit = {},
    /**
     * Back to Automatic (v4.47 Core 7): clears the
     * manual pick so Gemini/local sorts again.
     * Wired to the ViewModel back-to-Auto method.
     */
    onResetCategoryToAuto: () -> Unit = {},
    /** Add / remove this episode in Up Next (v4.62 A). */
    onToggleUpNext: () -> Unit = {},
) {
    var showCategoryDialog by remember { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = episode.title.ifBlank { episode.url },
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = episode.show.ifBlank {
                    stringResource(R.string.pc_episode_unknown_show)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // Category pill (v4.46 Core 8): stored
            // category, else local classify for display
            // (legacy rows) — never Songs. The user can
            // change it; MANUAL is never overwritten.
            val displayCategory = PodcastCategoryPlanner
                .displayCategory(episode)
            val displayCategoryLabel =
                podcastCategoryLabel(displayCategory)
            // Pill TalkBack names the source (v4.47
            // Core 7): your own pick, Gemini, or the
            // phone itself. A legacy row with no stored
            // category shows the phone's local guess,
            // so it honestly reads as phone-sorted.
            val pillA11y = stringResource(
                when {
                    episode.categorySource ==
                        PodcastCategorySource.MANUAL ->
                        R.string.v447c_pill_a11y_manual
                    episode.categorySource ==
                        PodcastCategorySource.GEMINI ->
                        R.string.v447c_pill_a11y_gemini
                    episode.category == null ||
                        episode.categorySource ==
                        PodcastCategorySource.LOCAL ->
                        R.string.v447c_pill_a11y_local
                    else -> R.string.v447c_pill_a11y_none
                },
                displayCategoryLabel,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement =
                    Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(
                            MaterialTheme.colorScheme
                                .secondaryContainer,
                        )
                        .semantics(mergeDescendants = true) {
                            contentDescription = pillA11y
                        }
                        .padding(
                            horizontal = 10.dp, vertical = 4.dp,
                        ),
                ) {
                    Text(
                        text = displayCategoryLabel,
                        style = MaterialTheme.typography
                            .labelMedium,
                        color = MaterialTheme.colorScheme
                            .onSecondaryContainer,
                    )
                }
                TextButton(
                    onClick = { showCategoryDialog = true },
                ) {
                    Text(
                        stringResource(
                            R.string.v446c_manual_change,
                        ),
                    )
                }
            }
            if (showCategoryDialog) {
                ResponsiveAlertDialog(
                    onDismissRequest = {
                        showCategoryDialog = false
                    },
                    title = {
                        Text(
                            stringResource(
                                R.string
                                    .v446c_manual_dialog_title,
                            ),
                        )
                    },
                    text = {
                        Column(
                            verticalArrangement =
                                Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.v446c_manual_note,
                                ),
                                style = MaterialTheme
                                    .typography.bodySmall,
                                color = MaterialTheme
                                    .colorScheme
                                    .onSurfaceVariant,
                            )
                            // Khudkaar (v4.47 Core 7): back
                            // to Gemini/local sorting. It
                            // reads selected whenever the
                            // category is not a manual
                            // pick, and tapping it always
                            // fires and closes — no
                            // same-tap lock, even when it
                            // is already automatic.
                            val isAuto = episode
                                .categorySource !=
                                PodcastCategorySource.MANUAL
                            Row(
                                verticalAlignment =
                                    Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .selectable(
                                        selected = isAuto,
                                        role = Role.RadioButton,
                                    ) {
                                        onResetCategoryToAuto()
                                        showCategoryDialog = false
                                    }
                                    .padding(vertical = 6.dp),
                            ) {
                                RadioButton(
                                    selected = isAuto,
                                    onClick = null,
                                )
                                Column(
                                    modifier = Modifier
                                        .padding(start = 8.dp),
                                ) {
                                    Text(
                                        text = stringResource(
                                            R.string
                                                .v447c_auto_category,
                                        ),
                                    )
                                    Text(
                                        text = stringResource(
                                            R.string
                                                .v447c_auto_category_note,
                                        ),
                                        style = MaterialTheme
                                            .typography.bodySmall,
                                        color = MaterialTheme
                                            .colorScheme
                                            .onSurfaceVariant,
                                    )
                                }
                            }
                            PodcastCategory.entries
                                .forEach { category ->
                                    // Only a manual pick
                                    // reads selected here
                                    // (v4.47 Core 7): when
                                    // automatic, Khudkaar
                                    // above is the one
                                    // selected radio. Tapping
                                    // the current category
                                    // still fires and closes
                                    // — no same-tap lock.
                                    val isManualPick =
                                        !isAuto &&
                                            category ==
                                            displayCategory
                                    Row(
                                        verticalAlignment =
                                            Alignment
                                                .CenterVertically,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .selectable(
                                                selected =
                                                    isManualPick,
                                                role =
                                                    Role.RadioButton,
                                            ) {
                                                onChangeCategory(
                                                    category,
                                                )
                                                showCategoryDialog =
                                                    false
                                            }
                                            .padding(
                                                vertical = 6.dp,
                                            ),
                                    ) {
                                        RadioButton(
                                            selected =
                                                isManualPick,
                                            onClick = null,
                                        )
                                        Text(
                                            text =
                                                podcastCategoryLabel(
                                                    category,
                                                ),
                                            modifier = Modifier
                                                .padding(start = 8.dp),
                                        )
                                    }
                                }
                        }
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                showCategoryDialog = false
                            },
                        ) {
                            Text(
                                stringResource(
                                    R.string.library_cancel,
                                ),
                            )
                        }
                    },
                )
            }
            // Cap-held (v3.85): the auto cap is holding this
            // episode, so say that instead of a plain "not
            // downloaded" — it will queue itself when a slot
            // frees. The planner decides visibility, so a
            // stale marker never shows the label.
            val statusText = when {
                PodcastEpisodePlanner.showCapHeldLabel(episode) ->
                    stringResource(R.string.podcast_cap_held)
                else -> when (episode.status) {
                    PodcastDownloadStatus.NOT_DOWNLOADED ->
                        stringResource(
                            R.string.pc_status_not_downloaded,
                        )
                    PodcastDownloadStatus.QUEUED ->
                        stringResource(R.string.pc_status_queued)
                    PodcastDownloadStatus.WAITING_WIFI ->
                        stringResource(
                            R.string.pc_status_waiting_wifi,
                        )
                    PodcastDownloadStatus.WAITING_BUDGET ->
                        stringResource(
                            R.string.pc_status_waiting_budget,
                        )
                    PodcastDownloadStatus.WAITING_SCHEDULE ->
                        stringResource(
                            R.string.pc_status_waiting_schedule,
                        )
                    PodcastDownloadStatus.DOWNLOADING ->
                        if (episode.progressPercent >= 0) {
                            stringResource(
                                R.string.pc_status_downloading,
                                episode.progressPercent,
                            )
                        } else {
                            stringResource(
                                R.string
                                    .pc_status_downloading_unknown,
                            )
                        }
                    PodcastDownloadStatus.DOWNLOADED ->
                        stringResource(
                            R.string.pc_status_downloaded,
                            formatFileSize(episode.sizeBytes),
                        )
                    PodcastDownloadStatus.FAILED ->
                        stringResource(R.string.pc_status_failed)
                }
            }
            // Auto-queued cue (v3.85): only while auto work
            // is queued / waiting / downloading — never on a
            // failed, downloaded or not-downloaded row.
            val autoQueuedCue = if (
                PodcastEpisodePlanner.showAutoQueuedCue(episode)
            ) {
                " • " + stringResource(
                    R.string.podcast_auto_queued,
                )
            } else {
                ""
            }
            // Charging-only cue (v4.58 slice C): the
            // row says why this auto episode waits.
            val chargingCue = if (
                PodcastEpisodePlanner
                    .showChargingOnlyCue(episode)
            ) {
                " • " + stringResource(
                    R.string.podcast_auto_charging_only,
                )
            } else {
                ""
            }
            val resumeMs = PodcastEpisodePlanner
                .resumePositionMs(episode)
            Text(
                text = statusText + autoQueuedCue +
                    chargingCue + " • " +
                    stringResource(
                    if (episode.played) {
                        R.string.pc_played
                    } else {
                        R.string.pc_unplayed
                    },
                ) + if (resumeMs > 0) {
                    " • " + stringResource(
                        R.string.pc_episode_resume_at,
                        formatDurationMillis(resumeMs),
                    )
                } else {
                    ""
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // Duration chip + progress + remaining
            // (v4.57), display only from the real stored
            // duration/position: unknown duration shows
            // nothing here, never a made-up number.
            if (episode.durationMs > 0L) {
                val progressFraction = PodcastEpisodePlanner
                    .progressFraction(episode)
                val progressPercent = PodcastEpisodePlanner
                    .progressPercent(episode)
                val remainingMs = PodcastEpisodePlanner
                    .remainingMs(episode)
                FlowRow(
                    horizontalArrangement =
                        Arrangement.spacedBy(8.dp),
                    verticalArrangement =
                        Arrangement.spacedBy(4.dp),
                ) {
                    val durationLabel = stringResource(
                        R.string.v457_episode_duration,
                        formatDurationMillis(episode.durationMs),
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(
                                MaterialTheme.colorScheme
                                    .secondaryContainer,
                            )
                            .semantics(mergeDescendants = true) {
                                contentDescription = durationLabel
                            }
                            .padding(
                                horizontal = 10.dp,
                                vertical = 4.dp,
                            ),
                    ) {
                        Text(
                            text = durationLabel,
                            style = MaterialTheme.typography
                                .labelMedium,
                            color = MaterialTheme.colorScheme
                                .onSecondaryContainer,
                        )
                    }
                    if (remainingMs != null &&
                        !episode.played
                    ) {
                        Text(
                            text = stringResource(
                                R.string.v457_episode_remaining,
                                formatDurationMillis(remainingMs),
                            ),
                            style = MaterialTheme.typography
                                .bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                if (progressFraction != null &&
                    progressPercent != null &&
                    remainingMs != null
                ) {
                    val progressA11y = stringResource(
                        R.string.v457_episode_progress_a11y,
                        progressPercent,
                        formatSpokenDurationMillis(remainingMs),
                    )
                    MediaLtr {
                        LinearProgressIndicator(
                            progress = { progressFraction },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clearAndSetSemantics {
                                    contentDescription =
                                        progressA11y
                                },
                            color = MaterialTheme.colorScheme
                                .primary,
                            trackColor = MaterialTheme
                                .colorScheme.outlineVariant,
                        )
                    }
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Button(onClick = onPlay) {
                    Text(stringResource(R.string.pc_play))
                }
                Button(onClick = onWatch) {
                    Text(
                        stringResource(
                            R.string.v456_video_watch_episode,
                        ),
                    )
                }
                when (episode.status) {
                    // Scheduler-held (v2.74): manual override or
                    // cancel; the episode stays a podcast either way.
                    PodcastDownloadStatus.WAITING_SCHEDULE -> {
                        Button(onClick = onDownloadNowAnyway) {
                            Text(
                                stringResource(
                                    R.string.download_now_anyway,
                                ),
                            )
                        }
                        OutlinedButton(onClick = onCancelDownload) {
                            Text(
                                stringResource(
                                    R.string.pc_cancel_download,
                                ),
                            )
                        }
                    }
                    PodcastDownloadStatus.QUEUED,
                    PodcastDownloadStatus.WAITING_WIFI,
                    PodcastDownloadStatus.WAITING_BUDGET,
                    PodcastDownloadStatus.DOWNLOADING,
                    -> OutlinedButton(onClick = onCancelDownload) {
                        Text(
                            stringResource(R.string.pc_cancel_download),
                        )
                    }
                    PodcastDownloadStatus.DOWNLOADED ->
                        OutlinedButton(onClick = onDeleteDownload) {
                            Text(
                                stringResource(
                                    R.string.pc_delete_download,
                                ),
                            )
                        }
                    else -> OutlinedButton(onClick = onDownload) {
                        Text(
                            stringResource(R.string.pc_download_episode),
                        )
                    }
                }
                OutlinedButton(onClick = onTogglePlayed) {
                    Text(
                        stringResource(
                            if (episode.played) {
                                R.string.pc_mark_unplayed
                            } else {
                                R.string.pc_mark_played
                            },
                        ),
                    )
                }
                // Up Next toggle (v4.62 slice A): a
                // played episode gets no Add button —
                // suni hui khud nahi aati, and only
                // the user's tap on an unplayed row
                // ever adds one. Remove here is not
                // a delete.
                if (!episode.played) {
                    OutlinedButton(onClick = onToggleUpNext) {
                        Text(
                            stringResource(
                                if (PodcastUpNextPlanner
                                        .isQueued(episode)
                                ) {
                                    R.string
                                        .v462a_upnext_remove
                                } else {
                                    R.string.v462a_upnext_add
                                },
                            ),
                        )
                    }
                }
            }
        }
    }
}



/**
 * Podcast Up Next card (v4.62 slice A): drag the
 * handle (or use the up/down arrows, same path)
 * to reorder, pin important episodes on top, and
 * see the bacha kul waqt before starting. Order
 * and pin are already persisted on each episode
 * row by the manager, so this card is display +
 * callbacks only — a restart restores it exactly.
 * Pinned rows stay in the top segment; a drag
 * stops at the pin line instead of crossing it.
 * Played episodes are never listed here and never
 * re-enter alone. Remove is not a delete: the
 * episode, its download and its place in the list
 * below stay untouched. Stacked rows and wrapping
 * control rows keep 360dp / RTL / large font
 * clear; every control is a 48dp target.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PodcastUpNextCard(
    episodes: List<PodcastEpisode>,
    onPlay: (PodcastEpisode) -> Unit,
    onRemove: (PodcastEpisode) -> Unit,
    onSetPinned: (PodcastEpisode, Boolean) -> Unit,
    onMoveBy: (PodcastEpisode, Int) -> Unit,
) {
    val summary = remember(episodes) {
        PodcastUpNextPlanner.summary(episodes)
    }
    val density = LocalDensity.current
    val dragStepPx = with(density) { 56.dp.toPx() }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(
                    R.string.v462a_upnext_title,
                ),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(
                    R.string.v462a_upnext_note,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme
                    .onSurfaceVariant,
            )
            if (summary.items.isEmpty()) {
                Text(
                    text = stringResource(
                        R.string.v462a_upnext_empty,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            } else {
                Text(
                    text = stringResource(
                        R.string.v462a_upnext_summary,
                        summary.items.size,
                        formatDurationMillis(
                            summary.totalRemainingMs,
                        ),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
                )
                if (summary.pinnedCount > 0) {
                    Text(
                        text = stringResource(
                            R.string
                                .v462a_upnext_pinned_count,
                            summary.pinnedCount,
                        ),
                        style = MaterialTheme.typography
                            .bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
                if (summary.unknownDurationCount > 0) {
                    Text(
                        text = stringResource(
                            R.string.v462a_upnext_unknown,
                            summary.unknownDurationCount,
                        ),
                        style = MaterialTheme.typography
                            .bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
                summary.items.forEachIndexed { index, item ->
                    val episode = item.episode
                    val title = episode.title
                        .ifBlank { episode.id }
                    val show = episode.show.ifBlank {
                        stringResource(
                            R.string
                                .pc_episode_unknown_show,
                        )
                    }
                    val rowA11y = if (item.remainingMs != null) {
                        stringResource(
                            R.string.v462a_upnext_row_a11y,
                            title, show, index + 1,
                            summary.items.size,
                            formatDurationMillis(
                                item.remainingMs,
                            ),
                        )
                    } else {
                        stringResource(
                            R.string
                                .v462a_upnext_row_a11y_unknown,
                            title, show, index + 1,
                            summary.items.size,
                        )
                    }
                    val canUp = PodcastUpNextPlanner
                        .canMoveBy(episodes, episode.id, -1)
                    val canDown = PodcastUpNextPlanner
                        .canMoveBy(episodes, episode.id, 1)
                    Column(
                        verticalArrangement =
                            Arrangement.spacedBy(4.dp),
                        modifier = Modifier.fillMaxWidth()
                            .semantics {
                                contentDescription = rowA11y
                            }
                            .padding(vertical = 4.dp),
                    ) {
                        Row(
                            verticalAlignment =
                                Alignment.CenterVertically,
                            horizontalArrangement =
                                Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = stringResource(
                                    R.string
                                        .v462a_upnext_position,
                                    index + 1,
                                    summary.items.size,
                                ),
                                style = MaterialTheme
                                    .typography.labelMedium,
                                color = MaterialTheme
                                    .colorScheme
                                    .onSurfaceVariant,
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(
                                    text = title,
                                    style = MaterialTheme
                                        .typography.bodyLarge,
                                    maxLines = 2,
                                    overflow =
                                        TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = show + if (
                                        episode.upNextPinned
                                    ) {
                                        " • " + stringResource(
                                            R.string
                                                .v462a_upnext_pinned_badge,
                                        )
                                    } else {
                                        ""
                                    } + if (
                                        item.remainingMs != null
                                    ) {
                                        " • " +
                                            formatDurationMillis(
                                                item.remainingMs,
                                            )
                                    } else {
                                        ""
                                    },
                                    style = MaterialTheme
                                        .typography.bodySmall,
                                    color = MaterialTheme
                                        .colorScheme
                                        .onSurfaceVariant,
                                    maxLines = 2,
                                    overflow =
                                        TextOverflow.Ellipsis,
                                )
                            }
                            // Drag handle: each 56dp of
                            // travel swaps one place
                            // through the same moveBy
                            // path as the arrows, so
                            // the pin segment and the
                            // saved order stay one
                            // truth. Keyed by episode
                            // id so a reorder under
                            // the finger never cancels
                            // the gesture.
                            val dragAccum = remember(
                                episode.id,
                            ) { mutableFloatStateOf(0f) }
                            Icon(
                                imageVector =
                                    Icons.Filled.DragHandle,
                                contentDescription =
                                    stringResource(
                                        R.string
                                            .v462a_upnext_drag,
                                    ),
                                modifier = Modifier
                                    .size(48.dp)
                                    .padding(12.dp)
                                    .pointerInput(episode.id) {
                                        detectVerticalDragGestures(
                                            onDragEnd = {
                                                dragAccum.floatValue = 0f
                                            },
                                            onDragCancel = {
                                                dragAccum.floatValue = 0f
                                            },
                                        ) { change, dragAmount ->
                                            change.consume()
                                            dragAccum.floatValue += dragAmount
                                            while (
                                                dragAccum.floatValue >=
                                                dragStepPx
                                            ) {
                                                onMoveBy(
                                                    episode, 1,
                                                )
                                                dragAccum.floatValue -=
                                                    dragStepPx
                                            }
                                            while (
                                                dragAccum.floatValue <=
                                                -dragStepPx
                                            ) {
                                                onMoveBy(
                                                    episode, -1,
                                                )
                                                dragAccum.floatValue +=
                                                    dragStepPx
                                            }
                                        }
                                    },
                            )
                        }
                        FlowRow(
                            horizontalArrangement =
                                Arrangement.spacedBy(4.dp),
                            verticalArrangement =
                                Arrangement.spacedBy(4.dp),
                        ) {
                            TextButton(
                                onClick = { onPlay(episode) },
                                modifier = Modifier
                                    .heightIn(min = 48.dp),
                            ) {
                                Text(
                                    stringResource(
                                        R.string
                                            .v462a_upnext_play,
                                    ),
                                )
                            }
                            IconButton(
                                onClick = {
                                    onMoveBy(episode, -1)
                                },
                                enabled = canUp,
                                modifier = Modifier
                                    .size(48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled
                                        .KeyboardArrowUp,
                                    contentDescription =
                                        stringResource(
                                            R.string
                                                .v462a_upnext_move_up,
                                        ),
                                )
                            }
                            IconButton(
                                onClick = {
                                    onMoveBy(episode, 1)
                                },
                                enabled = canDown,
                                modifier = Modifier
                                    .size(48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled
                                        .KeyboardArrowDown,
                                    contentDescription =
                                        stringResource(
                                            R.string
                                                .v462a_upnext_move_down,
                                        ),
                                )
                            }
                            TextButton(
                                onClick = {
                                    onSetPinned(
                                        episode,
                                        !episode.upNextPinned,
                                    )
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp),
                            ) {
                                Icon(
                                    imageVector =
                                        Icons.Filled.PushPin,
                                    contentDescription = null,
                                    modifier = Modifier
                                        .size(18.dp),
                                )
                                Text(
                                    text = stringResource(
                                        if (episode
                                                .upNextPinned
                                        ) {
                                            R.string
                                                .v462a_upnext_unpin
                                        } else {
                                            R.string
                                                .v462a_upnext_pin
                                        },
                                    ),
                                    modifier = Modifier
                                        .padding(start = 4.dp),
                                )
                            }
                            TextButton(
                                onClick = {
                                    onRemove(episode)
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp),
                            ) {
                                Text(
                                    stringResource(
                                        R.string
                                            .v462a_upnext_remove,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}


/**
 * Catch-up pack card (v4.59 slice C): 15 / 30 / 60
 * minute chips over the oldest unplayed episodes,
 * planned locally by [PodcastCatchupPlanner] from the
 * rows already on the phone — no network, no Gemini,
 * no store; the chip choice is rememberSaveable only,
 * so rotation keeps it and nothing is persisted.
 * Summary says the packed total and the time left;
 * oversize, not-fitted and unknown-length counts are
 * each said plainly when they happen. A row tap plays
 * through the caller's existing playEpisode path and
 * carries an Offline / Stream badge from the real
 * downloaded-file truth. There is deliberately no
 * download, delete or mark-played action here, and
 * episodes stay podcast-only. FlowRows and stacked
 * row text keep 360dp / RTL / large font clear; each
 * chip and row is one TalkBack stop.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PodcastCatchupCard(
    episodes: List<PodcastEpisode>,
    isOfflinePlayable: (PodcastEpisode) -> Boolean,
    onPlay: (PodcastEpisode) -> Unit,
) {
    var budgetMinutes by rememberSaveable {
        mutableStateOf(PodcastCatchupBudget.THIRTY.minutes)
    }
    val budget = PodcastCatchupBudget
        .fromMinutes(budgetMinutes)
    val plan = remember(episodes, budget) {
        PodcastCatchupPlanner.plan(episodes, budget)
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(
                    R.string.v459c_catchup_title,
                ),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(
                    R.string.v459c_catchup_note,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme
                    .onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement =
                    Arrangement.spacedBy(8.dp),
                verticalArrangement =
                    Arrangement.spacedBy(4.dp),
            ) {
                PodcastCatchupBudget.entries.forEach { choice ->
                    val selected = choice == budget
                    val chipA11y = stringResource(
                        if (selected) {
                            R.string
                                .v459c_catchup_chip_a11y_selected
                        } else {
                            R.string
                                .v459c_catchup_chip_a11y_not_selected
                        },
                        choice.minutes,
                    )
                    FilterChip(
                        selected = selected,
                        onClick = {
                            budgetMinutes = choice.minutes
                        },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .semantics {
                                contentDescription = chipA11y
                            },
                        label = {
                            Text(
                                stringResource(
                                    R.string.v459c_catchup_chip,
                                    choice.minutes,
                                ),
                            )
                        },
                    )
                }
            }
            Text(
                text = stringResource(
                    R.string.v459c_catchup_summary,
                    plan.packedCount,
                    formatDurationMillis(
                        plan.totalRemainingMs,
                    ),
                    formatDurationMillis(
                        plan.remainingBudgetMs,
                    ),
                    budget.minutes,
                ),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                },
            )
            if (plan.items.isEmpty()) {
                Text(
                    text = stringResource(
                        R.string.v459c_catchup_empty,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            }
            if (plan.oversizeCount > 0) {
                Text(
                    text = stringResource(
                        R.string.v459c_catchup_oversize,
                        plan.oversizeCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            }
            if (plan.notFittedCount > 0) {
                Text(
                    text = stringResource(
                        R.string.v459c_catchup_not_fitted,
                        plan.notFittedCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            }
            if (plan.unknownDurationCount > 0) {
                Text(
                    text = stringResource(
                        R.string.v459c_catchup_unknown,
                        plan.unknownDurationCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            }
            plan.items.forEach { item ->
                val episode = item.episode
                val offline = isOfflinePlayable(episode)
                val badge = stringResource(
                    if (offline) {
                        R.string.v459c_catchup_badge_offline
                    } else {
                        R.string.v459c_catchup_badge_stream
                    },
                )
                val show = episode.show.ifBlank {
                    stringResource(
                        R.string.pc_episode_unknown_show,
                    )
                }
                val remaining = formatDurationMillis(
                    item.remainingMs,
                )
                val rowA11y = stringResource(
                    R.string.v459c_catchup_row_a11y,
                    episode.title.ifBlank { episode.id },
                    show,
                    remaining,
                    badge,
                )
                Column(
                    verticalArrangement =
                        Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable { onPlay(episode) }
                        .semantics(mergeDescendants = true) {
                            contentDescription = rowA11y
                            role = Role.Button
                        }
                        .padding(vertical = 6.dp),
                ) {
                    Text(
                        text = episode.title
                            .ifBlank { episode.id },
                        style = MaterialTheme.typography
                            .bodyLarge,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    FlowRow(
                        horizontalArrangement =
                            Arrangement.spacedBy(8.dp),
                        verticalArrangement =
                            Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = show,
                            style = MaterialTheme.typography
                                .bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                        Text(
                            text = stringResource(
                                R.string
                                    .v457_episode_remaining,
                                remaining,
                            ),
                            style = MaterialTheme.typography
                                .bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(
                                    MaterialTheme.colorScheme
                                        .secondaryContainer,
                                )
                                .padding(
                                    horizontal = 10.dp,
                                    vertical = 4.dp,
                                ),
                        ) {
                            Text(
                                text = badge,
                                style = MaterialTheme
                                    .typography.labelMedium,
                                color = MaterialTheme
                                    .colorScheme
                                    .onSecondaryContainer,
                            )
                        }
                    }
                }
            }
            Text(
                text = stringResource(
                    R.string.v459c_catchup_tap_note,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme
                    .onSurfaceVariant,
            )
        }
    }
}

/** Salees EN/UR label for a podcast category (v4.46). */
@Composable
private fun podcastCategoryLabel(
    category: PodcastCategory,
): String = stringResource(
    when (category) {
        PodcastCategory.MUSIC -> R.string.v446c_cat_music
        PodcastCategory.PODCAST -> R.string.v446c_cat_podcast
        PodcastCategory.ISP -> R.string.v446c_cat_isp
        PodcastCategory.BUSINESS -> R.string.v446c_cat_business
        PodcastCategory.NEWS -> R.string.v446c_cat_news
        PodcastCategory.OTHERS -> R.string.v446c_cat_others
    },
)

/**
 * Collapsible card header (v4.47 Enh1): title plus a
 * chevron, the whole row one TalkBack stop that says
 * open/closed and what a tap does. The summary line
 * under it stays visible while the card is closed.
 */
@Composable
private fun PodcastCollapsibleHeader(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val a11y = stringResource(
        if (expanded) {
            R.string.v447c_card_expanded_a11y
        } else {
            R.string.v447c_card_collapsed_a11y
        },
        title,
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onToggle() }
            .semantics(mergeDescendants = true) {
                contentDescription = a11y
                heading()
            }
            .padding(vertical = 4.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = if (expanded) {
                Icons.Filled.KeyboardArrowUp
            } else {
                Icons.Filled.KeyboardArrowDown
            },
            contentDescription = null,
        )
    }
}

/**
 * Category interest section (v4.46 Core 9, v4.47
 * Enh1/Enh2/Enh4): collapsed by default with a
 * one-line summary (top field, or the honest empty
 * line); opened, it shows percent + bar per category,
 * the note and the reset that restarts only the
 * interest count — episodes and library are never
 * deleted. Percent text comes from the locale string
 * (EN "45%", UR "45 فیصد"), and each row is one merged
 * TalkBack stop.
 */
@Composable
private fun PodcastCategoryInterestCard(
    percents: Map<PodcastCategory, Int>,
    topCategory: PodcastCategory?,
    onReset: () -> Unit,
) {
    var showResetConfirm by remember { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PodcastCollapsibleHeader(
                title = stringResource(
                    R.string.v446c_interest_title,
                ),
                expanded = expanded,
                onToggle = { expanded = !expanded },
            )
            // Summary line, always visible (v4.47 Enh1).
            Text(
                text = if (topCategory == null) {
                    stringResource(
                        R.string.v447c_interest_summary_none,
                    )
                } else {
                    stringResource(
                        R.string.v446c_interest_top,
                        podcastCategoryLabel(topCategory),
                    )
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (topCategory == null) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
            if (expanded) {
                if (topCategory == null) {
                    Text(
                        text = stringResource(
                            R.string.v446c_interest_empty,
                        ),
                        style = MaterialTheme.typography
                            .bodyMedium,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                } else {
                    PodcastCategory.entries.forEach { category ->
                        val percent =
                            (percents[category] ?: 0)
                                .coerceIn(0, 100)
                        val label =
                            podcastCategoryLabel(category)
                        val a11y = stringResource(
                            R.string
                                .v446c_interest_percent_a11y,
                            label, percent,
                        )
                        Column(
                            verticalArrangement =
                                Arrangement.spacedBy(2.dp),
                            modifier = Modifier.semantics(
                                mergeDescendants = true,
                            ) {
                                contentDescription = a11y
                            },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth(),
                                horizontalArrangement =
                                    Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme
                                        .typography.bodySmall,
                                )
                                Text(
                                    // Locale percent
                                    // (v4.47 Enh4), never a
                                    // hard-coded "%".
                                    text = stringResource(
                                        R.string
                                            .v447c_interest_percent,
                                        percent,
                                    ),
                                    style = MaterialTheme
                                        .typography.bodySmall,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(
                                        MaterialTheme.colorScheme
                                            .surfaceVariant,
                                    ),
                            ) {
                                if (percent > 0) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(
                                                percent / 100f,
                                            )
                                            .height(8.dp)
                                            .clip(
                                                RoundedCornerShape(
                                                    50,
                                                ),
                                            )
                                            .background(
                                                MaterialTheme
                                                    .colorScheme
                                                    .primary,
                                            ),
                                    )
                                }
                            }
                        }
                    }
                }
                Text(
                    text = stringResource(
                        R.string.v446c_interest_note,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = { showResetConfirm = true },
                ) {
                    Text(
                        stringResource(
                            R.string.v446c_interest_reset,
                        ),
                    )
                }
            }
        }
    }
    if (showResetConfirm) {
        ResponsiveAlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = {
                Text(
                    stringResource(
                        R.string.v446c_interest_reset_title,
                    ),
                )
            },
            text = {
                Text(
                    stringResource(
                        R.string.v446c_interest_reset_body,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onReset()
                        showResetConfirm = false
                    },
                ) {
                    Text(
                        stringResource(
                            R.string.v446c_interest_reset_yes,
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showResetConfirm = false },
                ) {
                    Text(stringResource(R.string.library_cancel))
                }
            },
        )
    }
}

/**
 * Classify failure kinds the UI speaks (v4.47 Core
 * 6). Slice B expands PodcastCategoryClassifyUiFailure
 * with the new values; the UI maps by enum NAME so it
 * compiles before and after that expansion and every
 * new value lands on its own salees sentence instead
 * of a generic one. Unknown names read UNKNOWN.
 */
internal enum class ClassifyFailureKind {
    NO_KEY,
    INVALID_KEY,

    /** Permission refused (v4.50 Enh 3), its own line. */
    PERMISSION_DENIED,
    RATE_LIMITED,
    WAITING_WIFI,
    AUTO_OFF,
    MODEL_NOT_FOUND,
    BAD_ANSWER,
    NETWORK,
    NOTHING_LEFT,
    UNKNOWN,
}

internal fun classifyFailureKind(
    failureName: String,
): ClassifyFailureKind = when (
    failureName.trim().uppercase()
) {
    "NO_KEY" -> ClassifyFailureKind.NO_KEY
    "INVALID_KEY" -> ClassifyFailureKind.INVALID_KEY
    "PERMISSION_DENIED", "PERMISSION" ->
        ClassifyFailureKind.PERMISSION_DENIED
    "RATE_LIMITED", "RATE_LIMIT", "QUOTA",
    "QUOTA_EXCEEDED",
    -> ClassifyFailureKind.RATE_LIMITED
    "WAITING_WIFI", "WIFI", "WIFI_WAIT", "NO_WIFI",
    "WAITING_FOR_WIFI",
    -> ClassifyFailureKind.WAITING_WIFI
    "AUTO_OFF", "AUTO_DISABLED", "CLASSIFY_OFF",
    "AUTOMATIC_OFF",
    -> ClassifyFailureKind.AUTO_OFF
    "MODEL_NOT_FOUND", "MODEL", "MODEL_UNAVAILABLE",
    -> ClassifyFailureKind.MODEL_NOT_FOUND
    "BAD_ANSWER", "INVALID_RESPONSE", "BAD_RESPONSE",
    -> ClassifyFailureKind.BAD_ANSWER
    "NETWORK", "NETWORK_ERROR", "NO_NETWORK",
    -> ClassifyFailureKind.NETWORK
    "NOTHING_LEFT", "NOTHING_TO_CLASSIFY", "ALL_DONE",
    "EMPTY",
    -> ClassifyFailureKind.NOTHING_LEFT
    else -> ClassifyFailureKind.UNKNOWN
}

/** Each failure its own sentence (v4.47 Core 6). */
internal fun classifyFailureMessageRes(
    kind: ClassifyFailureKind,
): Int = when (kind) {
    ClassifyFailureKind.NO_KEY ->
        R.string.v446c_classify_no_key
    ClassifyFailureKind.INVALID_KEY ->
        R.string.v446b_classify_failed_invalid_key
    ClassifyFailureKind.PERMISSION_DENIED ->
        R.string.v450b_classify_failed_permission_denied
    ClassifyFailureKind.RATE_LIMITED ->
        R.string.v446b_classify_failed_rate_limited
    ClassifyFailureKind.WAITING_WIFI ->
        R.string.v446b_classify_failed_waiting_wifi
    ClassifyFailureKind.AUTO_OFF ->
        R.string.v446b_classify_failed_auto_off
    ClassifyFailureKind.MODEL_NOT_FOUND ->
        R.string.v446b_classify_failed_model_not_found
    ClassifyFailureKind.BAD_ANSWER ->
        R.string.v446c_classify_failed_bad_answer
    ClassifyFailureKind.NETWORK ->
        R.string.v446c_classify_failed_network
    ClassifyFailureKind.NOTHING_LEFT ->
        R.string.v446b_classify_nothing_left
    ClassifyFailureKind.UNKNOWN ->
        R.string.v446c_classify_failed_unknown
}

/** Key problems offer the settings path (v4.47 Core 6). */
internal fun classifyFailureNeedsSettings(
    kind: ClassifyFailureKind,
): Boolean = kind == ClassifyFailureKind.NO_KEY ||
    kind == ClassifyFailureKind.INVALID_KEY ||
    // A permission refusal is fixed at the key too
    // (v4.50 Enh 3): offer the same settings path.
    kind == ClassifyFailureKind.PERMISSION_DENIED

/**
 * Pauses and "nothing left" are information, not
 * errors (v4.47 Core 6): they never wear error red.
 */
internal fun classifyFailureIsInfo(
    kind: ClassifyFailureKind,
): Boolean = kind == ClassifyFailureKind.NOTHING_LEFT ||
    kind == ClassifyFailureKind.WAITING_WIFI ||
    kind == ClassifyFailureKind.AUTO_OFF

/**
 * Gemini classify card (v4.46 Core 6 UI, v4.47 Core
 * 6 + Enh1/Enh2): collapsed by default with the
 * truthful status as its summary line — no key or a
 * wrong key (with the settings path), running with
 * the real done/total, done count, nothing-left, or
 * each failure's own salees reason with retry. Done
 * and Failed announce politely. Local categories
 * stay on failure; nothing is ever deleted here.
 */
@Composable
private fun PodcastCategoryClassifyCard(
    state: PodcastCategoryClassifyState,
    onClassify: () -> Unit,
    onOpenAiKeySettings: () -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val failureKind = (state as?
        PodcastCategoryClassifyState.Failed)
        ?.let { classifyFailureKind(it.failure.name) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PodcastCollapsibleHeader(
                title = stringResource(
                    R.string.v446c_classify_title,
                ),
                expanded = expanded,
                onToggle = { expanded = !expanded },
            )
            // Status summary, always visible (v4.47
            // Enh1); Done/Failed polite liveRegion
            // (v4.47 Enh2).
            when (state) {
                is PodcastCategoryClassifyState.Idle -> Text(
                    text = stringResource(
                        R.string.v447c_classify_summary_idle,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
                is PodcastCategoryClassifyState.NoKey -> Text(
                    text = stringResource(
                        R.string.v446c_classify_no_key,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                is PodcastCategoryClassifyState.Running -> Row(
                    verticalAlignment =
                        Alignment.CenterVertically,
                    horizontalArrangement =
                        Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                    )
                    Column(
                        verticalArrangement =
                        Arrangement.spacedBy(4.dp),
                    ) {
                    Text(
                        // Real done/total (v4.47 Core 6);
                        // a total the engine has not
                        // counted yet reads as plain
                        // running, never "0 of 0".
                        text = if (state.total > 0) {
                            stringResource(
                                R.string.v446c_classify_running,
                                state.done.coerceIn(
                                    0, state.total,
                                ),
                                state.total,
                            )
                        } else {
                            stringResource(
                                R.string
                                    .v446b_classify_running,
                            )
                        },
                        style = MaterialTheme.typography
                            .bodyMedium,
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                    )
                    // Pending manual sach (v4.52
                    // Enh 4): the saved tap is said
                    // out loud, never silently held.
                    if (state.pendingManual) {
                        Text(
                            text = stringResource(
                                R.string
                                    .v452b_classify_pending_manual,
                            ),
                            style = MaterialTheme
                                .typography.bodyMedium,
                            modifier = Modifier.semantics {
                                liveRegion =
                                    LiveRegionMode.Polite
                            },
                        )
                    }
                    }
                }
                is PodcastCategoryClassifyState.Done -> Text(
                    // Done(0) is "nothing left", said
                    // plainly instead of "0 classified".
                    text = if (state.remainingCount > 0) {
                        // v4.51 Core 4: a capped run says
                        // how many remain; the button
                        // below continues whenever tapped.
                        stringResource(
                            R.string
                                .v451b_classify_done_remaining,
                            state.classifiedCount,
                            state.remainingCount,
                        )
                    } else if (state.classifiedCount > 0) {
                        stringResource(
                            R.string.v446c_classify_done,
                            state.classifiedCount,
                        )
                    } else {
                        stringResource(
                            R.string
                                .v446b_classify_nothing_left,
                        )
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
                )
                is PodcastCategoryClassifyState
                    .NothingLeft -> Text(
                    text = stringResource(
                        R.string
                            .v446b_classify_nothing_left,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                    modifier = Modifier.semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
                )
                is PodcastCategoryClassifyState.Failed -> Text(
                    text = stringResource(
                        classifyFailureMessageRes(
                            failureKind
                                ?: ClassifyFailureKind.UNKNOWN,
                        ),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (
                        failureKind != null &&
                        classifyFailureIsInfo(failureKind)
                    ) {
                        MaterialTheme.colorScheme
                            .onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                    modifier = Modifier.semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
                )
            }
            if (expanded) {
                Text(
                    text = stringResource(
                        R.string.v446c_classify_note,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
                if (state is
                    PodcastCategoryClassifyState.NoKey ||
                    (failureKind != null &&
                        classifyFailureNeedsSettings(failureKind))
                ) {
                    OutlinedButton(
                        onClick = onOpenAiKeySettings,
                    ) {
                        Text(
                            stringResource(
                                R.string
                                    .v446c_classify_open_settings,
                            ),
                        )
                    }
                }
                // During an AUTOMATIC run the button
                // stays usable (v4.52 Enh 4): the tap
                // queues as pending manual and runs
                // when the automatic run ends. During
                // a manual run, or once a tap is
                // already pending, it rests.
                val runningState = state as?
                    PodcastCategoryClassifyState.Running
                Button(
                    onClick = onClassify,
                    enabled = runningState == null ||
                        (!runningState.manualRun &&
                            !runningState.pendingManual),
                ) {
                    Text(
                        stringResource(
                            if (state is
                                PodcastCategoryClassifyState
                                    .Failed &&
                                failureKind !=
                                ClassifyFailureKind
                                    .NOTHING_LEFT
                            ) {
                                R.string.v446c_classify_retry
                            } else {
                                R.string.v446c_classify_button
                            },
                        ),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PodcastSubscriptionCard(
    subscription: PodcastSubscription,
    checkingThis: Boolean,
    checkEnabled: Boolean,
    onCheckNow: () -> Unit,
    onAutoDownload: (Boolean) -> Unit,
    onAutoWifiOnly: (Boolean) -> Unit,
    onAutoChargingOnly: (Boolean) -> Unit,
    onAutoMaxQueue: (Int) -> Unit,
    onRemove: () -> Unit,
    showPref: PodcastShowPref = PodcastShowPref(),
    onShowPrefChanged: (PodcastShowPref) -> Unit = {},
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = subscription.title.ifBlank { subscription.url },
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (subscription.lastCheckedMs == 0L) {
                    stringResource(R.string.pc_subs_never_checked)
                } else {
                    stringResource(
                        R.string.pc_subs_last_checked,
                        java.text.DateFormat.getDateTimeInstance(
                            java.text.DateFormat.SHORT,
                            java.text.DateFormat.SHORT,
                            EffectiveAppLanguage.locale(),
                        ).format(
                            java.util.Date(subscription.lastCheckedMs),
                        ),
                    )
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (subscription.lastNewCount > 0) {
                Text(
                    text = stringResource(
                        R.string.pc_subs_new_found,
                        subscription.lastNewCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            subscription.lastError?.let { error ->
                Text(
                    text = stringResource(
                        R.string.pc_subs_check_failed, error,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            // Backoff badge (v3.73): amber dot + exact streak
            // and delay while a failed feed waits; no polling.
            val backoff = PodcastSubscriptionPlanner.backoffState(
                subscription,
                System.currentTimeMillis(),
            )
            if (backoff.backingOff && !checkingThis) {
                val badgeText = stringResource(
                    R.string.pc_subs_backing_off,
                    backoff.streak,
                    backoff.delayHours,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement =
                        Arrangement.spacedBy(8.dp),
                    modifier = Modifier.semantics {
                        contentDescription = badgeText
                    },
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFF59E0B)),
                    )
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
            }
            // Honest next-check truth (v3.46): failure retries
            // after an hour, success after roughly 12 hours;
            // Android may still delay the background moment.
            val nowMs = System.currentTimeMillis()
            val nextMs = PodcastSubscriptionPlanner
                .nextCheckMs(subscription, nowMs)
            Text(
                text = when {
                    checkingThis -> stringResource(
                        R.string.pc_subs_checking,
                    )
                    nextMs <= nowMs -> stringResource(
                        R.string.pc_subs_check_due,
                    )
                    !subscription.lastError.isNullOrBlank() ->
                        stringResource(
                            R.string.pc_subs_retry_at,
                            java.text.DateFormat
                                .getDateTimeInstance(
                                    java.text.DateFormat.SHORT,
                                    java.text.DateFormat.SHORT,
                                    EffectiveAppLanguage
                                        .locale(),
                                ).format(java.util.Date(nextMs)),
                        )
                    else -> stringResource(
                        R.string.pc_subs_next_check,
                        java.text.DateFormat.getDateTimeInstance(
                            java.text.DateFormat.SHORT,
                            java.text.DateFormat.SHORT,
                            EffectiveAppLanguage.locale(),
                        ).format(java.util.Date(nextMs)),
                    )
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) {}
                    .toggleable(
                        value = subscription.autoDownload,
                        role = Role.Switch,
                        onValueChange = onAutoDownload,
                    )
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(
                        R.string.pc_subs_auto_download,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = subscription.autoDownload,
                    onCheckedChange = null,
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) {}
                    .toggleable(
                        value = subscription.autoWifiOnly,
                        enabled = subscription.autoDownload,
                        role = Role.Switch,
                        onValueChange = onAutoWifiOnly,
                    )
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.pc_subs_auto_wifi),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = subscription.autoWifiOnly,
                    onCheckedChange = null,
                    enabled = subscription.autoDownload,
                )
            }
            // Charging-only (v4.58 slice C): same
            // switch shape as Wi-Fi-only; a manual
            // Download tap is always exempt.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) {}
                    .toggleable(
                        value = subscription.autoChargingOnly,
                        enabled = subscription.autoDownload,
                        role = Role.Switch,
                        onValueChange = onAutoChargingOnly,
                    )
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(
                        R.string.pc_subs_auto_charging,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = subscription.autoChargingOnly,
                    onCheckedChange = null,
                    enabled = subscription.autoDownload,
                )
            }
            // Per-show queue choice (v4.58 slice C):
            // 1 / 3 / 5 radio chips; lowering never
            // cancels queued episodes.
            Text(
                text = stringResource(
                    R.string.pc_subs_auto_max_queue,
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = stringResource(
                    R.string.pc_subs_auto_max_desc,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme
                    .onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                PodcastSubscriptionPlanner
                    .AUTO_MAX_QUEUE_CHOICES.forEach { choice ->
                        val optionLabel = stringResource(
                            R.string.pc_subs_auto_max_option,
                            choice,
                        )
                        FilterChip(
                            selected =
                                subscription.autoMaxQueue ==
                                    choice,
                            onClick = { onAutoMaxQueue(choice) },
                            label = { Text(choice.toString()) },
                            modifier = Modifier.semantics {
                                contentDescription = optionLabel
                            },
                        )
                    }
            }
            // Per-show playback (v4.59 slice A): speed,
            // intro/outro skip and volume gain for this
            // show only, phone-only. FlowRow chips wrap at
            // 360dp and in RTL; every chip carries a
            // TalkBack label naming the show and value.
            val showName = subscription.title
                .ifBlank { subscription.url }
            Text(
                text = stringResource(
                    R.string.v459a_show_prefs_title,
                ),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(
                    R.string.v459a_show_prefs_desc,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme
                    .onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.v459a_show_speed),
                style = MaterialTheme.typography.bodyMedium,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val defaultLabel = stringResource(
                    R.string.v459a_show_speed_default_option,
                    showName,
                )
                FilterChip(
                    selected = showPref.speed == null,
                    onClick = {
                        onShowPrefChanged(
                            showPref.copy(speed = null),
                        )
                    },
                    label = {
                        Text(
                            stringResource(
                                R.string
                                    .v459a_show_speed_default,
                            ),
                        )
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics {
                            contentDescription = defaultLabel
                        },
                )
                SavedPodcast.SPEEDS.forEach { option ->
                    val optionLabel = stringResource(
                        R.string.v459a_show_speed_option,
                        showName, formatSpeed(option),
                    )
                    FilterChip(
                        selected = showPref.speed == option,
                        onClick = {
                            onShowPrefChanged(
                                showPref.copy(speed = option),
                            )
                        },
                        label = { Text(formatSpeed(option)) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .semantics {
                                contentDescription = optionLabel
                            },
                    )
                }
            }
            Text(
                text = stringResource(R.string.v459a_show_intro),
                style = MaterialTheme.typography.bodyMedium,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                PodcastShowPrefPolicy.SKIP_SEC_CHOICES
                    .forEach { sec ->
                        val optionLabel = if (sec == 0) {
                            stringResource(
                                R.string
                                    .v459a_show_intro_off_option,
                                showName,
                            )
                        } else {
                            stringResource(
                                R.string
                                    .v459a_show_intro_option,
                                showName, sec,
                            )
                        }
                        FilterChip(
                            selected = showPref.introSec == sec,
                            onClick = {
                                onShowPrefChanged(
                                    showPref.copy(introSec = sec),
                                )
                            },
                            label = {
                                Text(
                                    if (sec == 0) {
                                        stringResource(
                                            R.string
                                                .v459a_show_skip_off,
                                        )
                                    } else {
                                        stringResource(
                                            R.string
                                                .v459a_show_skip_seconds,
                                            sec,
                                        )
                                    },
                                )
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics {
                                    contentDescription =
                                        optionLabel
                                },
                        )
                    }
            }
            Text(
                text = stringResource(R.string.v459a_show_outro),
                style = MaterialTheme.typography.bodyMedium,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                PodcastShowPrefPolicy.SKIP_SEC_CHOICES
                    .forEach { sec ->
                        val optionLabel = if (sec == 0) {
                            stringResource(
                                R.string
                                    .v459a_show_outro_off_option,
                                showName,
                            )
                        } else {
                            stringResource(
                                R.string
                                    .v459a_show_outro_option,
                                showName, sec,
                            )
                        }
                        FilterChip(
                            selected = showPref.outroSec == sec,
                            onClick = {
                                onShowPrefChanged(
                                    showPref.copy(outroSec = sec),
                                )
                            },
                            label = {
                                Text(
                                    if (sec == 0) {
                                        stringResource(
                                            R.string
                                                .v459a_show_skip_off,
                                        )
                                    } else {
                                        stringResource(
                                            R.string
                                                .v459a_show_skip_seconds,
                                            sec,
                                        )
                                    },
                                )
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics {
                                    contentDescription =
                                        optionLabel
                                },
                        )
                    }
            }
            Text(
                text = stringResource(R.string.v459a_show_gain),
                style = MaterialTheme.typography.bodyMedium,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                PodcastShowPrefPolicy.GAIN_CHOICES
                    .forEach { db ->
                        val dbText = if (
                            db == db.toInt().toFloat()
                        ) {
                            db.toInt().toString()
                        } else {
                            db.toString()
                        }
                        val optionLabel = if (db == 0f) {
                            stringResource(
                                R.string
                                    .v459a_show_gain_off_option,
                                showName,
                            )
                        } else {
                            stringResource(
                                R.string
                                    .v459a_show_gain_option,
                                showName, dbText,
                            )
                        }
                        FilterChip(
                            selected = showPref.gainDb == db,
                            onClick = {
                                onShowPrefChanged(
                                    showPref.copy(gainDb = db),
                                )
                            },
                            label = {
                                Text(
                                    if (db == 0f) {
                                        stringResource(
                                            R.string
                                                .v459a_show_gain_off,
                                        )
                                    } else {
                                        stringResource(
                                            R.string
                                                .v459a_show_gain_value,
                                            dbText,
                                        )
                                    },
                                )
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics {
                                    contentDescription =
                                        optionLabel
                                },
                        )
                    }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                OutlinedButton(
                    onClick = onCheckNow,
                    enabled = checkEnabled,
                ) {
                    Text(
                        stringResource(
                            if (checkingThis) {
                                R.string.pc_subs_checking
                            } else {
                                R.string.pc_subs_check_now
                            },
                        ),
                    )
                }
                OutlinedButton(onClick = onRemove) {
                    Text(stringResource(R.string.pc_subs_remove))
                }
            }
        }
    }
}

/**
 * Transcript panel state (v4.61 slice A). Every state
 * carries its episode id: a late caption answer for an
 * episode the user already left can never show under
 * the new focus episode. Idle is "not asked yet" (the
 * load button), NoCaptions is the episode's own honest
 * "no captions", Failed is a read that did not finish
 * — three different truths, never merged.
 */
private sealed interface PodcastTranscriptUiState {
    val videoId: String?

    data class Idle(override val videoId: String?) :
        PodcastTranscriptUiState

    data class Loading(override val videoId: String) :
        PodcastTranscriptUiState

    data class Ready(
        override val videoId: String,
        val sentences: List<CaptionSentence>,
        /** True for the creator's own manual captions. */
        val manual: Boolean,
    ) : PodcastTranscriptUiState

    data class NoCaptions(override val videoId: String) :
        PodcastTranscriptUiState

    data class Failed(override val videoId: String) :
        PodcastTranscriptUiState
}

/**
 * Episode transcript search panel (v4.61 slice A).
 *
 * Captions load only on the user's tap, through the
 * same fetcher Podcast Urdu uses; the search then runs
 * on this phone only over those real caption sentences
 * ([PodcastTranscriptSearch]) — nothing is stored new,
 * nothing goes to backup or Gemini. A result tap jumps
 * to the exact caption start through the call site's
 * guarded jump (seek inside the sounding episode, else
 * play this episode from there), with the chapters
 * double-tap guard so one tap never starts two
 * resolves. No captions says so plainly and shows no
 * invented transcript. Layout is column based so
 * 360dp, RTL and large fonts never squeeze a row, and
 * every result carries a spoken-time TalkBack label.
 */
@Composable
private fun PodcastTranscriptPanel(
    episodeTitle: String,
    state: PodcastTranscriptUiState,
    focusVideoId: String,
    onLoad: () -> Unit,
    onTapHit: (PodcastTranscriptHit) -> Boolean,
) {
    var query by rememberSaveable(focusVideoId) {
        mutableStateOf("")
    }
    var unavailable by rememberSaveable {
        mutableStateOf(false)
    }
    var lastTapKey by rememberSaveable {
        mutableStateOf<String?>(null)
    }
    var lastTapAtMs by rememberSaveable { mutableStateOf(0L) }
    val ready = (state as? PodcastTranscriptUiState.Ready)
        ?.takeIf { it.videoId == focusVideoId }
    val loading =
        (state as? PodcastTranscriptUiState.Loading)
            ?.takeIf { it.videoId == focusVideoId }
    val noCaptions =
        (state as? PodcastTranscriptUiState.NoCaptions)
            ?.takeIf { it.videoId == focusVideoId }
    val failed = (state as? PodcastTranscriptUiState.Failed)
        ?.takeIf { it.videoId == focusVideoId }
    // Keyed on sentences + query only: the player clock
    // recomposes this panel every tick while playing,
    // and the search must not re-run with it.
    val result = remember(ready?.sentences, query) {
        ready?.let {
            PodcastTranscriptSearch.search(it.sentences, query)
        }
    }
    val highlightBackground =
        MaterialTheme.colorScheme.primaryContainer
    val highlightText =
        MaterialTheme.colorScheme.onPrimaryContainer

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(
                    R.string.v461a_transcript_title,
                ),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            if (episodeTitle.isNotBlank()) {
                Text(
                    text = stringResource(
                        R.string.v461a_transcript_for,
                        episodeTitle,
                    ),
                    style = MaterialTheme.typography
                        .bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = stringResource(
                    R.string.v461a_transcript_privacy,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme
                    .onSurfaceVariant,
            )
            if (unavailable) {
                Text(
                    text = stringResource(
                        R.string
                            .v461a_transcript_unavailable,
                    ),
                    style = MaterialTheme.typography
                        .bodyMedium,
                    modifier = Modifier.semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
                )
            }
            when {
                loading != null -> {
                    Row(
                        horizontalArrangement =
                            Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                        )
                        Text(
                            text = stringResource(
                                R.string
                                    .v461a_transcript_loading,
                            ),
                            style = MaterialTheme.typography
                                .bodyMedium,
                            modifier = Modifier
                                .padding(top = 2.dp),
                        )
                    }
                }
                failed != null -> {
                    Text(
                        text = stringResource(
                            R.string.v461a_transcript_failed,
                        ),
                        style = MaterialTheme.typography
                            .bodyMedium,
                    )
                    OutlinedButton(
                        onClick = onLoad,
                        modifier = Modifier
                            .heightIn(min = 48.dp),
                    ) {
                        Text(
                            stringResource(
                                R.string
                                    .v461a_transcript_retry,
                            ),
                        )
                    }
                }
                noCaptions != null -> {
                    Text(
                        text = stringResource(
                            R.string.v461a_transcript_none,
                        ),
                        style = MaterialTheme.typography
                            .bodyMedium,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
                ready != null -> {
                    Text(
                        text = stringResource(
                            if (ready.manual) {
                                R.string
                                    .v461a_transcript_source_manual
                            } else {
                                R.string
                                    .v461a_transcript_source_auto
                            },
                            ready.sentences.size,
                        ),
                        style = MaterialTheme.typography
                            .bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = {
                            Text(
                                stringResource(
                                    R.string
                                        .v461a_transcript_hint,
                                ),
                            )
                        },
                        singleLine = true,
                        trailingIcon = if (query.isNotEmpty()) {
                            {
                                TextButton(
                                    onClick = { query = "" },
                                    modifier = Modifier
                                        .heightIn(min = 48.dp),
                                ) {
                                    Text(
                                        stringResource(
                                            R.string
                                                .v461a_transcript_clear,
                                        ),
                                    )
                                }
                            }
                        } else {
                            null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (!PodcastTranscriptSearch
                            .searchable(query)
                    ) {
                        Text(
                            text = stringResource(
                                R.string
                                    .v461a_transcript_type_hint,
                                PodcastTranscriptSearch
                                    .MIN_QUERY_CHARS,
                            ),
                            style = MaterialTheme.typography
                                .bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    } else if (result != null &&
                        result.totalMatches == 0
                    ) {
                        Text(
                            text = stringResource(
                                R.string
                                    .v461a_transcript_no_results,
                                PodcastTranscriptSearch
                                    .cleanQuery(query),
                            ),
                            style = MaterialTheme.typography
                                .bodyMedium,
                            modifier = Modifier.semantics {
                                liveRegion =
                                    LiveRegionMode.Polite
                            },
                        )
                    } else if (result != null) {
                        Text(
                            text = stringResource(
                                R.string
                                    .v461a_transcript_results,
                                result.totalMatches,
                            ),
                            style = MaterialTheme.typography
                                .bodyMedium,
                            modifier = Modifier.semantics {
                                liveRegion =
                                    LiveRegionMode.Polite
                            },
                        )
                        if (result.truncated) {
                            Text(
                                text = stringResource(
                                    R.string
                                        .v461a_transcript_truncated,
                                    result.hits.size,
                                ),
                                style = MaterialTheme
                                    .typography.bodySmall,
                                color = MaterialTheme
                                    .colorScheme
                                    .onSurfaceVariant,
                            )
                        }
                        result.hits.forEach { hit ->
                            val rowLabel = stringResource(
                                R.string
                                    .v461a_transcript_row_a11y,
                                formatSpokenDurationMillis(
                                    hit.startMs,
                                ),
                                hit.text,
                            )
                            OutlinedButton(
                                onClick = {
                                    val nowMs = System
                                        .currentTimeMillis()
                                    val tapKey =
                                        focusVideoId + ":" +
                                            hit.sentenceIndex +
                                            ":" + hit.startMs
                                    if (PodcastChapterPolicy
                                            .tapAllowed(
                                                lastTapKey,
                                                lastTapAtMs,
                                                tapKey,
                                                nowMs,
                                            )
                                    ) {
                                        lastTapKey = tapKey
                                        lastTapAtMs = nowMs
                                        unavailable =
                                            !onTapHit(hit)
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .semantics {
                                        contentDescription =
                                            rowLabel
                                    },
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth(),
                                    verticalArrangement =
                                        Arrangement
                                            .spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = "▶ " +
                                            formatDurationMillis(
                                                hit.startMs,
                                            ),
                                        style = MaterialTheme
                                            .typography
                                            .titleSmall,
                                        color = MaterialTheme
                                            .colorScheme.primary,
                                    )
                                    Text(
                                        text = buildAnnotatedString {
                                            append(
                                                hit.text.substring(
                                                    0,
                                                    hit.matchStart,
                                                ),
                                            )
                                            withStyle(
                                                SpanStyle(
                                                    fontWeight =
                                                        FontWeight
                                                            .Bold,
                                                    background =
                                                        highlightBackground,
                                                    color =
                                                        highlightText,
                                                ),
                                            ) {
                                                append(
                                                    hit.text
                                                        .substring(
                                                            hit.matchStart,
                                                            hit.matchEnd,
                                                        ),
                                                )
                                            }
                                            append(
                                                hit.text.substring(
                                                    hit.matchEnd,
                                                ),
                                            )
                                        },
                                        style = MaterialTheme
                                            .typography
                                            .bodyMedium,
                                    )
                                }
                            }
                        }
                    }
                }
                else -> {
                    Text(
                        text = stringResource(
                            R.string.v461a_transcript_intro,
                        ),
                        style = MaterialTheme.typography
                            .bodyMedium,
                    )
                    OutlinedButton(
                        onClick = onLoad,
                        modifier = Modifier
                            .heightIn(min = 48.dp),
                    ) {
                        Text(
                            stringResource(
                                R.string
                                    .v461a_transcript_load,
                            ),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Chapters panel state (v4.60 slice A). Every state
 * carries its episode id: a late answer for an episode
 * the user already left can never show under the new
 * focus episode. Ready with an empty list is the
 * maker's own "no chapters", not a failure.
 */
private sealed interface PodcastChaptersUiState {
    data class Loading(val videoId: String?) :
        PodcastChaptersUiState

    data class Ready(
        val videoId: String,
        val chapters: List<PodcastChapter>,
        /** Saved chapters shown; refresh just failed. */
        val refreshFailed: Boolean,
    ) : PodcastChaptersUiState

    data class Failed(val videoId: String) :
        PodcastChaptersUiState
}

/**
 * Resume recap lines (v4.60 slice A): the chapter left
 * in (or plainly before the first, or plainly none),
 * the real remaining time in the chapter and episode,
 * and the next chapter. Only real values print — an
 * unknown remainder prints nothing, and a chapter is
 * never named that the episode does not have. While
 * playing ([leftOff] false) the "left off" lines stay
 * off; the panel's now-playing badge carries that.
 */
@Composable
private fun PodcastResumeRecapLines(
    recap: PodcastResumeRecap,
    leftOff: Boolean,
) {
    if (leftOff) {
        val chapter = recap.chapter
        when {
            chapter != null && recap.chapterIndex != null ->
                Text(
                    text = stringResource(
                        R.string.v460a_recap_chapter,
                        recap.chapterIndex,
                        recap.chapterCount,
                        chapter.title,
                    ),
                    style = MaterialTheme.typography
                        .bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            recap.chapterCount > 0 &&
                recap.nextChapter != null ->
                Text(
                    text = stringResource(
                        R.string.v460a_recap_before_first,
                        formatDurationMillis(
                            recap.nextChapter.startMs,
                        ),
                        recap.nextChapter.title,
                    ),
                    style = MaterialTheme.typography
                        .bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            recap.chapterCount == 0 ->
                Text(
                    text = stringResource(
                        R.string.v460a_recap_no_chapters,
                    ),
                    style = MaterialTheme.typography
                        .bodyMedium,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
        }
    }
    recap.remainingChapterMs?.let { remaining ->
        Text(
            text = stringResource(
                R.string.v460a_recap_remaining_chapter,
                formatDurationMillis(remaining),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme
                .onSurfaceVariant,
        )
    }
    recap.remainingEpisodeMs?.let { remaining ->
        Text(
            text = stringResource(
                R.string.v460a_recap_remaining_episode,
                formatDurationMillis(remaining),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme
                .onSurfaceVariant,
        )
    }
    if (leftOff && recap.chapter != null) {
        recap.nextChapter?.let { next ->
            Text(
                text = stringResource(
                    R.string.v460a_recap_next,
                    formatDurationMillis(next.startMs),
                    next.title,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme
                    .onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Episode chapters panel (v4.60 slice A).
 *
 * The episode's own chapters in timeline order; a tap
 * is guarded by [PodcastChapterPolicy.tapAction] at
 * the call site (seek only inside the sounding
 * episode; otherwise play this episode from the
 * chapter), with a double-tap guard so one tap can
 * never start two resolves. Loading, no-chapters and
 * failed are three different honest states; saved
 * chapters stay visible when a refresh fails. Layout
 * is column/flow based so 360dp, RTL and large fonts
 * never squeeze a row, and every chapter carries a
 * spoken-time TalkBack label.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PodcastChaptersPanel(
    episodeTitle: String,
    state: PodcastChaptersUiState,
    focusVideoId: String,
    recap: PodcastResumeRecap?,
    isLoadedFocus: Boolean,
    isPlaying: Boolean,
    onRetry: () -> Unit,
    onTapChapter: (PodcastChapter) -> Boolean,
) {
    var unavailable by rememberSaveable {
        mutableStateOf(false)
    }
    var lastTapKey by rememberSaveable {
        mutableStateOf<String?>(null)
    }
    var lastTapAtMs by rememberSaveable { mutableStateOf(0L) }
    val ready = (state as? PodcastChaptersUiState.Ready)
        ?.takeIf { it.videoId == focusVideoId }
    val failed = (state as? PodcastChaptersUiState.Failed)
        ?.takeIf { it.videoId == focusVideoId }
    val chapters = ready?.chapters.orEmpty()
    val currentStartMs = recap?.chapter?.startMs

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(
                    R.string.v460a_chapters_title,
                    chapters.size,
                ),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            if (episodeTitle.isNotBlank()) {
                Text(
                    text = stringResource(
                        R.string.v460a_chapters_for,
                        episodeTitle,
                    ),
                    style = MaterialTheme.typography
                        .bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = stringResource(
                    R.string.v460a_chapters_privacy,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme
                    .onSurfaceVariant,
            )
            if (unavailable) {
                Text(
                    text = stringResource(
                        R.string.v460a_chapters_unavailable,
                    ),
                    style = MaterialTheme.typography
                        .bodyMedium,
                    modifier = Modifier.semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
                )
            }
            when {
                ready == null && failed == null -> {
                    FlowRow(
                        horizontalArrangement =
                            Arrangement.spacedBy(8.dp),
                        verticalArrangement =
                            Arrangement.spacedBy(4.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                        )
                        Text(
                            text = stringResource(
                                R.string
                                    .v460a_chapters_loading,
                            ),
                            style = MaterialTheme.typography
                                .bodyMedium,
                            modifier = Modifier
                                .padding(top = 2.dp),
                        )
                    }
                }
                failed != null -> {
                    Text(
                        text = stringResource(
                            R.string.v460a_chapters_failed,
                        ),
                        style = MaterialTheme.typography
                            .bodyMedium,
                    )
                    OutlinedButton(
                        onClick = onRetry,
                        modifier = Modifier
                            .heightIn(min = 48.dp),
                    ) {
                        Text(
                            stringResource(
                                R.string.v460a_chapters_retry,
                            ),
                        )
                    }
                }
                chapters.isEmpty() -> {
                    Text(
                        text = stringResource(
                            R.string.v460a_chapters_none,
                        ),
                        style = MaterialTheme.typography
                            .bodyMedium,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                    if (recap != null && !isLoadedFocus) {
                        PodcastResumeRecapLines(
                            recap = recap,
                            leftOff = false,
                        )
                    }
                }
                else -> {
                    if (ready?.refreshFailed == true) {
                        Text(
                            text = stringResource(
                                R.string
                                    .v460a_chapters_failed_cached,
                            ),
                            style = MaterialTheme.typography
                                .bodyMedium,
                        )
                        OutlinedButton(
                            onClick = onRetry,
                            modifier = Modifier
                                .heightIn(min = 48.dp),
                        ) {
                            Text(
                                stringResource(
                                    R.string
                                        .v460a_chapters_retry,
                                ),
                            )
                        }
                    }
                    if (recap != null) {
                        PodcastResumeRecapLines(
                            recap = recap,
                            leftOff = !isLoadedFocus,
                        )
                    }
                    Text(
                        text = stringResource(
                            R.string.v460a_chapters_tap_note,
                        ),
                        style = MaterialTheme.typography
                            .bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                    chapters.forEachIndexed { index, chapter ->
                        val isCurrent = isLoadedFocus &&
                            chapter.startMs == currentStartMs
                        val spokenTime =
                            formatSpokenDurationMillis(
                                chapter.startMs,
                            )
                        val rowLabel = if (
                            isCurrent && isPlaying
                        ) {
                            stringResource(
                                R.string
                                    .v460a_chapter_now_a11y,
                                index + 1, chapters.size,
                                spokenTime, chapter.title,
                            )
                        } else {
                            stringResource(
                                R.string
                                    .v460a_chapter_row_a11y,
                                index + 1, chapters.size,
                                spokenTime, chapter.title,
                            )
                        }
                        Column(
                            verticalArrangement =
                                Arrangement.spacedBy(2.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            FlowRow(
                                horizontalArrangement =
                                    Arrangement.spacedBy(8.dp),
                                verticalArrangement =
                                    Arrangement.spacedBy(4.dp),
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        val nowMs = System
                                            .currentTimeMillis()
                                        val tapKey =
                                            focusVideoId + ":" +
                                                chapter.startMs
                                        if (PodcastChapterPolicy
                                                .tapAllowed(
                                                    lastTapKey,
                                                    lastTapAtMs,
                                                    tapKey,
                                                    nowMs,
                                                )
                                        ) {
                                            lastTapKey = tapKey
                                            lastTapAtMs = nowMs
                                            unavailable =
                                                !onTapChapter(
                                                    chapter,
                                                )
                                        }
                                    },
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .semantics {
                                            contentDescription =
                                                rowLabel
                                        },
                                ) {
                                    Text(
                                        "▶ " +
                                            formatDurationMillis(
                                                chapter.startMs,
                                            ),
                                    )
                                }
                                Text(
                                    text = chapter.title,
                                    style = MaterialTheme
                                        .typography.titleSmall,
                                    modifier = Modifier
                                        .padding(top = 12.dp),
                                )
                            }
                            if (isCurrent && isPlaying) {
                                Text(
                                    text = stringResource(
                                        R.string
                                            .v460a_chapter_now,
                                    ),
                                    style = MaterialTheme
                                        .typography.bodySmall,
                                    color = MaterialTheme
                                        .colorScheme.primary,
                                    modifier = Modifier
                                        .semantics {
                                            liveRegion =
                                                LiveRegionMode
                                                    .Polite
                                        },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Episode notes timeline panel (v4.58 slice A).
 *
 * Notes only: the header count is the note count, rows are
 * in timeline order, and a timestamp tap is guarded by
 * [PodcastNotePolicy.tapAction] at the call site (seek only
 * inside the sounding episode; otherwise play this episode
 * from the note). Adding needs this episode loaded so the
 * note lands at the exact moment being heard; otherwise a
 * clear hint says to play it first. Edit keeps the note in
 * its episode; delete always asks first and deletes only
 * the note. Layout is column/flow based so 360dp, RTL and
 * large fonts never squeeze a row, and every action carries
 * a spoken-time TalkBack label.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PodcastNotesPanel(
    episodeTitle: String,
    notes: List<PodcastNote>,
    canAddAtCurrent: Boolean,
    currentPositionMs: Long,
    onAdd: (
        positionMs: Long, title: String, note: String,
    ) -> Pair<PodcastNoteWriteResult, Int>,
    onEdit: (
        noteId: String, positionMs: Long,
        title: String, note: String,
    ) -> PodcastNoteWriteResult,
    onDelete: (noteId: String) -> PodcastNoteWriteResult,
    onTapNote: (PodcastNote) -> Boolean,
) {
    var messageRes by rememberSaveable { mutableStateOf(0) }
    var messageArg by rememberSaveable { mutableStateOf("") }
    // Editor: adding (editingId null) or editing one note.
    var editorOpen by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable {
        mutableStateOf<String?>(null)
    }
    var editorTime by rememberSaveable { mutableStateOf("") }
    var editorTitle by rememberSaveable { mutableStateOf("") }
    var editorNote by rememberSaveable { mutableStateOf("") }
    var editorErrorRes by rememberSaveable { mutableStateOf(0) }
    var saving by rememberSaveable { mutableStateOf(false) }
    var deleteTargetId by rememberSaveable {
        mutableStateOf<String?>(null)
    }

    fun showResult(
        result: PodcastNoteWriteResult,
        savedPositionMs: Long,
    ): Boolean = when (result) {
        PodcastNoteWriteResult.SAVED -> {
            messageRes = R.string.v458a_note_saved
            messageArg = formatDurationMillis(savedPositionMs)
            true
        }
        PodcastNoteWriteResult.DUPLICATE -> {
            editorErrorRes = R.string.v458a_note_duplicate
            false
        }
        PodcastNoteWriteResult.CAP_REACHED -> {
            editorErrorRes = R.string.v458a_note_cap
            false
        }
        PodcastNoteWriteResult.EMPTY -> {
            editorErrorRes = R.string.v458a_note_empty
            false
        }
        PodcastNoteWriteResult.NOT_FOUND,
        PodcastNoteWriteResult.INVALID_EPISODE,
        -> {
            messageRes = R.string.v458a_note_not_found
            messageArg = ""
            true
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(
                    R.string.v458a_notes_title,
                    PodcastNotePolicy.noteCount(notes),
                ),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            if (episodeTitle.isNotBlank()) {
                Text(
                    text = stringResource(
                        R.string.v458a_notes_for, episodeTitle,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = stringResource(
                    R.string.v458a_notes_privacy,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme
                    .onSurfaceVariant,
            )
            if (messageRes != 0) {
                Text(
                    text = if (messageArg.isBlank()) {
                        stringResource(messageRes)
                    } else {
                        stringResource(messageRes, messageArg)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
                )
            }
            FlowRow(
                horizontalArrangement =
                    Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Button(
                    onClick = {
                        editingId = null
                        editorTime = PodcastNotePolicy
                            .formatTimestamp(currentPositionMs)
                        editorTitle = ""
                        editorNote = ""
                        editorErrorRes = 0
                        saving = false
                        editorOpen = true
                    },
                    enabled = canAddAtCurrent,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            R.string.v458a_notes_add_at,
                            formatDurationMillis(
                                currentPositionMs,
                            ),
                        ),
                    )
                }
            }
            if (!canAddAtCurrent) {
                Text(
                    text = stringResource(
                        R.string.v458a_notes_add_hint,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            }
            if (notes.isEmpty()) {
                Text(
                    text = stringResource(
                        R.string.v458a_notes_empty,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            }
            PodcastNotePolicy.sorted(notes).forEach { note ->
                val displayTitle = note.title.ifBlank {
                    stringResource(R.string.v458a_note_untitled)
                }
                val spokenTime =
                    formatSpokenDurationMillis(note.positionMs)
                Column(
                    verticalArrangement =
                        Arrangement.spacedBy(2.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    FlowRow(
                        horizontalArrangement =
                            Arrangement.spacedBy(8.dp),
                        verticalArrangement =
                            Arrangement.spacedBy(4.dp),
                    ) {
                        val goLabel = stringResource(
                            R.string.v458a_note_go_a11y,
                            spokenTime, displayTitle,
                        )
                        OutlinedButton(
                            onClick = {
                                if (!onTapNote(note)) {
                                    messageRes = R.string
                                        .v458a_note_unavailable
                                    messageArg = ""
                                }
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics {
                                    contentDescription = goLabel
                                },
                        ) {
                            Text(
                                "▶ " + formatDurationMillis(
                                    note.positionMs,
                                ),
                            )
                        }
                        Text(
                            text = displayTitle,
                            style = MaterialTheme.typography
                                .titleSmall,
                            modifier = Modifier
                                .padding(top = 12.dp),
                        )
                    }
                    if (note.note.isNotBlank()) {
                        Text(
                            text = note.note,
                            style = MaterialTheme.typography
                                .bodyMedium,
                        )
                    }
                    FlowRow(
                        horizontalArrangement =
                            Arrangement.spacedBy(8.dp),
                        verticalArrangement =
                            Arrangement.spacedBy(4.dp),
                    ) {
                        val editLabel = stringResource(
                            R.string.v458a_note_edit_a11y,
                            spokenTime, displayTitle,
                        )
                        TextButton(
                            onClick = {
                                editingId = note.id
                                editorTime = PodcastNotePolicy
                                    .formatTimestamp(
                                        note.positionMs,
                                    )
                                editorTitle = note.title
                                editorNote = note.note
                                editorErrorRes = 0
                                saving = false
                                editorOpen = true
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics {
                                    contentDescription =
                                        editLabel
                                },
                        ) {
                            Text(
                                stringResource(
                                    R.string.v458a_note_edit,
                                ),
                            )
                        }
                        val deleteLabel = stringResource(
                            R.string.v458a_note_delete_a11y,
                            spokenTime, displayTitle,
                        )
                        TextButton(
                            onClick = {
                                deleteTargetId = note.id
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics {
                                    contentDescription =
                                        deleteLabel
                                },
                        ) {
                            Text(
                                stringResource(
                                    R.string.v458a_note_delete,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    if (editorOpen) {
        AlertDialog(
            onDismissRequest = { editorOpen = false },
            title = {
                Text(
                    stringResource(
                        if (editingId == null) {
                            R.string.v458a_note_add_title
                        } else {
                            R.string.v458a_note_edit_title
                        },
                    ),
                )
            },
            text = {
                Column(
                    verticalArrangement =
                        Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = editorTime,
                        onValueChange = { editorTime = it },
                        label = {
                            Text(
                                stringResource(
                                    R.string
                                        .v458a_note_time_hint,
                                ),
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = editorTitle,
                        onValueChange = { editorTitle = it },
                        label = {
                            Text(
                                stringResource(
                                    R.string
                                        .v458a_note_title_hint,
                                ),
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = editorNote,
                        onValueChange = { editorNote = it },
                        label = {
                            Text(
                                stringResource(
                                    R.string
                                        .v458a_note_text_hint,
                                ),
                            )
                        },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (editorErrorRes != 0) {
                        Text(
                            text = if (
                                editorErrorRes ==
                                R.string.v458a_note_cap
                            ) {
                                stringResource(
                                    editorErrorRes,
                                    PodcastNotePolicy
                                        .MAX_PER_EPISODE,
                                )
                            } else {
                                stringResource(editorErrorRes)
                            },
                            style = MaterialTheme.typography
                                .bodyMedium,
                            color = MaterialTheme.colorScheme
                                .error,
                            modifier = Modifier.semantics {
                                liveRegion =
                                    LiveRegionMode.Polite
                            },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (saving) return@TextButton
                        val position = PodcastNotePolicy
                            .parseTimestamp(editorTime)
                        if (position == null) {
                            editorErrorRes = R.string
                                .v458a_note_time_invalid
                            return@TextButton
                        }
                        saving = true
                        val result = if (editingId == null) {
                            onAdd(
                                position, editorTitle,
                                editorNote,
                            ).first
                        } else {
                            onEdit(
                                editingId!!, position,
                                editorTitle, editorNote,
                            )
                        }
                        saving = false
                        if (showResult(result, position)) {
                            editorOpen = false
                        }
                    },
                    enabled = !saving,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            R.string.v458a_note_save,
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { editorOpen = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            R.string.v458a_note_cancel,
                        ),
                    )
                }
            },
        )
    }

    val deleteTarget = notes.firstOrNull {
        it.id == deleteTargetId
    }
    if (deleteTarget != null) {
        AlertDialog(
            onDismissRequest = { deleteTargetId = null },
            title = {
                Text(
                    stringResource(
                        R.string.v458a_note_delete_title,
                    ),
                )
            },
            text = {
                Text(
                    stringResource(
                        R.string.v458a_note_delete_body,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val result = onDelete(deleteTarget.id)
                        deleteTargetId = null
                        if (result ==
                            PodcastNoteWriteResult.SAVED
                        ) {
                            messageRes =
                                R.string.v458a_note_deleted
                            messageArg = ""
                        } else {
                            messageRes =
                                R.string.v458a_note_not_found
                            messageArg = ""
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            R.string
                                .v458a_note_delete_confirm,
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { deleteTargetId = null },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            R.string.v458a_note_cancel,
                        ),
                    )
                }
            },
        )
    }
}


/**
 * Offline integrity card (v4.60 slice C): check
 * button, honest all-OK line, the separate repair
 * queue and kept old copies. One column, wrapping
 * text and FlowRow buttons, so 360dp Urdu/English
 * never collides; every action is a confirm dialog
 * owned by the screen, never a single tap.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PodcastRepairCard(
    repairQueue: List<PodcastRepairItem>,
    repairBackups: List<PodcastRepairBackup>,
    scanning: Boolean,
    hasDownloaded: Boolean,
    onCheckNow: () -> Unit,
    onRepair: (PodcastRepairItem) -> Unit,
    onDeleteBackup: (PodcastRepairBackup) -> Unit,
    onRestoreBackup: (PodcastRepairBackup) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.pc_repair_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.pc_repair_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme
                    .onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement =
                    Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                OutlinedButton(
                    onClick = onCheckNow,
                    enabled = !scanning,
                ) {
                    Text(
                        stringResource(
                            if (scanning) {
                                R.string.pc_repair_checking
                            } else {
                                R.string.pc_repair_check_now
                            },
                        ),
                    )
                }
            }
            if (hasDownloaded && repairQueue.isEmpty() &&
                !scanning
            ) {
                Text(
                    text = stringResource(
                        R.string.pc_repair_all_ok,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (repairQueue.isNotEmpty()) {
                Text(
                    text = stringResource(
                        R.string.pc_repair_queue_title,
                        repairQueue.size,
                    ),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.error,
                )
                repairQueue.forEach { item ->
                    Column(
                        verticalArrangement =
                            Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = item.title,
                            style = MaterialTheme.typography
                                .bodyMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (item.show.isNotBlank()) {
                            Text(
                                text = item.show,
                                style = MaterialTheme.typography
                                    .bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = stringResource(
                                podcastRepairReasonRes(
                                    item.reason,
                                ),
                            ),
                            style = MaterialTheme.typography
                                .bodySmall,
                        )
                        Text(
                            text = stringResource(
                                R.string.pc_repair_item_sizes,
                                formatFileSize(
                                    item.storedSizeBytes,
                                ),
                                if (item.actualSizeBytes < 0L) {
                                    formatFileSize(0L)
                                } else {
                                    formatFileSize(
                                        item.actualSizeBytes,
                                    )
                                },
                            ),
                            style = MaterialTheme.typography
                                .bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement =
                                Arrangement.spacedBy(8.dp),
                            verticalArrangement =
                                Arrangement.spacedBy(4.dp),
                        ) {
                            Button(
                                onClick = { onRepair(item) },
                            ) {
                                Text(
                                    stringResource(
                                        R.string.pc_repair_button,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
            repairBackups.forEach { backup ->
                Column(
                    verticalArrangement =
                        Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(
                            R.string.pc_repair_backup_title,
                            formatFileSize(backup.sizeBytes),
                        ),
                        style = MaterialTheme.typography
                            .titleSmall,
                    )
                    Text(
                        text = backup.title,
                        style = MaterialTheme.typography
                            .bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(
                            if (backup.replacementVerified) {
                                R.string
                                    .pc_repair_backup_verified
                            } else {
                                R.string
                                    .pc_repair_backup_waiting
                            },
                        ),
                        style = MaterialTheme.typography
                            .bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement =
                            Arrangement.spacedBy(8.dp),
                        verticalArrangement =
                            Arrangement.spacedBy(4.dp),
                    ) {
                        if (backup.canDelete) {
                            OutlinedButton(
                                onClick = {
                                    onDeleteBackup(backup)
                                },
                            ) {
                                Text(
                                    stringResource(
                                        R.string
                                            .pc_repair_backup_delete,
                                    ),
                                )
                            }
                        }
                        if (!backup.replacementVerified) {
                            OutlinedButton(
                                onClick = {
                                    onRestoreBackup(backup)
                                },
                            ) {
                                Text(
                                    stringResource(
                                        R.string
                                            .pc_repair_backup_restore,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Salees reason line per repair verdict (EN/UR). */
private fun podcastRepairReasonRes(
    reason: PodcastRepairReason,
): Int = when (reason) {
    PodcastRepairReason.MISSING_FILE ->
        R.string.pc_repair_reason_missing
    PodcastRepairReason.UNSAFE_NAME ->
        R.string.pc_repair_reason_unsafe
    PodcastRepairReason.EMPTY_FILE ->
        R.string.pc_repair_reason_empty
    PodcastRepairReason.TOO_SMALL ->
        R.string.pc_repair_reason_too_small
    PodcastRepairReason.UNPLAYABLE ->
        R.string.pc_repair_reason_unplayable
    PodcastRepairReason.NO_AUDIO ->
        R.string.pc_repair_reason_no_audio
    PodcastRepairReason.TRUNCATED ->
        R.string.pc_repair_reason_truncated
    PodcastRepairReason.SIZE_SHRUNK ->
        R.string.pc_repair_reason_shrunk
    PodcastRepairReason.WRONG_DURATION ->
        R.string.pc_repair_reason_wrong_duration
}

/** "1x", "1.25x", "1.5x", "2x" — no trailing ".0". */
private fun formatSpeed(speed: Float): String =
    if (speed == speed.toInt().toFloat()) {
        "${speed.toInt()}x"
    } else {
        "${speed}x"
    }

// Resume point storage lives in SavedPodcastStore
// (v4.41), shared with the playback service's periodic
// save; these keep the screen's call sites unchanged.
private const val PODCAST_PREFS = SavedPodcastStore.PREFS

/** Do not bother saving a point this close to the start. */
private const val SAVE_MIN_POSITION_MS = 5_000L

/** While playing, refresh the saved point after this much movement. */
private const val SAVE_EVERY_MS = 5_000L

private fun readSavedPodcast(prefs: SharedPreferences): SavedPodcast? =
    SavedPodcastStore.read(prefs)

private fun writeSavedPodcast(prefs: SharedPreferences, saved: SavedPodcast) =
    SavedPodcastStore.write(prefs, saved)

private fun clearSavedPodcast(prefs: SharedPreferences) =
    SavedPodcastStore.clear(prefs)
