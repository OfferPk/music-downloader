package com.offerpk.musicdownloader.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.offerpk.musicdownloader.MusicApp
import com.offerpk.musicdownloader.data.EffectiveAppLanguage
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.download.PodcastDownloadStatus
import com.offerpk.musicdownloader.download.PodcastEpisode
import com.offerpk.musicdownloader.download.PodcastEpisodeFilter
import com.offerpk.musicdownloader.download.PodcastEpisodeFilterPlanner
import com.offerpk.musicdownloader.download.PodcastEpisodePlanner
import com.offerpk.musicdownloader.download.PodcastState
import com.offerpk.musicdownloader.download.PodcastSubscription
import com.offerpk.musicdownloader.download.PodcastSubscriptionPlanner
import com.offerpk.musicdownloader.download.PodcastViewModel
import com.offerpk.musicdownloader.download.SavedPodcast
import com.offerpk.musicdownloader.playback.PlayerController
import com.offerpk.musicdownloader.playback.PreviewTrack
import com.offerpk.musicdownloader.playback.StreamRecoveryPolicy
import com.offerpk.musicdownloader.podcast.PodcastLanguage
import com.offerpk.musicdownloader.podcast.PodcastOriginalVolume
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
) {
    val state by viewModel.state.collectAsState()
    val episodes by viewModel.episodes.collectAsState()
    val subscriptions by viewModel.subscriptions.collectAsState()
    val subscriptionChecking by viewModel.subscriptionChecking
        .collectAsState()
    val subscriptionProgress by viewModel
        .subscriptionCheckProgress.collectAsState()
    val episodeError by viewModel.episodeError.collectAsState()
    val ready by viewModel.engineReady.collectAsState()
    val ytdlpVersion by viewModel.ytdlpVersion.collectAsState()
    val isPlaying by playerViewModel.isPlaying.collectAsState()
    val positionMs by playerViewModel.positionMs.collectAsState()
    val durationMs by playerViewModel.durationMs.collectAsState()

    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current

    // Resume point (link + position + speed) in SharedPreferences.
    val prefs = remember {
        context.getSharedPreferences(PODCAST_PREFS, Context.MODE_PRIVATE)
    }
    var savedPodcast by remember { mutableStateOf(readSavedPodcast(prefs)) }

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
    var episodeToDelete by remember {
        mutableStateOf<PodcastEpisode?>(null)
    }
    var subscriptionUrl by rememberSaveable { mutableStateOf("") }
    var subscriptionBadLink by remember { mutableStateOf(false) }
    var subscriptionCapReached by remember {
        mutableStateOf(false)
    }
    var cleanupConfirm by remember { mutableStateOf(false) }
    var unsubscribeConfirmUrl by remember { mutableStateOf<String?>(null) }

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
    DisposableEffect(Unit) {
        onDispose {
            val track = latestTrack
            if (track != null && latestPositionMs >= SAVE_MIN_POSITION_MS &&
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
        item(key = "ai") {
            PodcastAiCard(
                episodes = episodes,
                subscriptions = subscriptions,
                engineReady = ready,
                onListen = { viewModel.play(it) },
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
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Button(
                                onClick = {
                                    url = saved.url
                                    transport?.setPlaybackSpeed(saved.speed)
                                    viewModel.play(saved.url, saved.positionMs)
                                },
                                enabled = ready && !resolving,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(stringResource(R.string.pc_resume))
                            }
                            OutlinedButton(
                                onClick = {
                                    clearSavedPodcast(prefs)
                                    savedPodcast = null
                                },
                                modifier = Modifier.weight(1f),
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
                    PodcastNowPlayingCard(
                        track = track,
                        isPlaying = isPlaying,
                        positionMs = positionMs,
                        durationMs = durationMs,
                        speed = speed,
                        onTogglePlayPause = { playerViewModel.togglePlayPause() },
                        onSeek = { target ->
                            playerViewModel.seekTo(target)
                            // Persist the seek at once: leaving the tab
                            // or the app dying right after a jump must
                            // resume from the jumped-to point, not the
                            // last periodic save.
                            val clamped = StreamRecoveryPolicy.clampSeek(
                                target, durationMs,
                            )
                            if (clamped >= SAVE_MIN_POSITION_MS &&
                                !(durationMs > 0 &&
                                    clamped >=
                                    durationMs -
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
                            }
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
                        },
                        onSpeedSelected = { selected ->
                            transport?.setPlaybackSpeed(selected)
                            // Keep the saved speed in step, so a later
                            // resume comes back at this speed.
                            prefs.edit().putFloat(
                                KEY_SPEED,
                                StreamRecoveryPolicy.sanitizeSpeed(
                                    selected, SavedPodcast.SPEEDS,
                                ),
                            ).apply()
                            savedPodcast = savedPodcast?.copy(speed = selected)
                        },
                        onStop = {
                            // Save the resume point before stopping, so
                            // reopening the tab offers to continue here.
                            if (positionMs >= SAVE_MIN_POSITION_MS &&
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
        item(key = "episodesTitle") {
            // Episode manager: queue/status, resume, played state,
            // storage per show. Separate from the library by design.
            Text(
                text = stringResource(R.string.pc_episodes_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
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
            val visibleEpisodes = PodcastEpisodeFilterPlanner
                .filter(episodes, episodeFilter)
            if (visibleEpisodes.isEmpty()) {
                item(key = "episodeFilterEmpty") {
                    Text(
                        text = stringResource(
                            R.string.pc_filter_empty,
                        ),
                        style = MaterialTheme.typography
                            .bodyMedium,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
            }
            items(
                visibleEpisodes,
                key = { episode -> episode.id },
            ) { episode ->
                PodcastEpisodeCard(
                    episode = episode,
                    onPlay = {
                        prefs.getFloat(KEY_SPEED, 1f).let { saved ->
                            transport?.setPlaybackSpeed(
                                StreamRecoveryPolicy.sanitizeSpeed(
                                    saved, SavedPodcast.SPEEDS,
                                ),
                            )
                        }
                        viewModel.playEpisode(episode)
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
                )
            }
        }
        val episodeStorage = PodcastEpisodePlanner
            .storageByShow(episodes)
        if (episodeStorage.isNotEmpty()) item(
            key = "episodeStorage",
        ) {
            val storage = episodeStorage
            if (storage.isNotEmpty()) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = stringResource(
                                R.string.pc_storage_title,
                            ),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        storage.forEach { (show, bytes) ->
                            Text(
                                text = stringResource(
                                    R.string.pc_storage_show,
                                    show.ifBlank {
                                        stringResource(
                                            R.string
                                                .pc_episode_unknown_show,
                                        )
                                    },
                                    formatFileSize(bytes),
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        Text(
                            text = stringResource(
                                R.string.pc_storage_total,
                                formatFileSize(
                                    PodcastEpisodePlanner
                                        .totalDownloadedBytes(episodes),
                                ),
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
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
                    onRemove = {
                        unsubscribeConfirmUrl = subscription.url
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
                    onClick = { cleanupConfirm = true },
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
                        Text(
                            stringResource(
                                R.string.pc_cleanup_confirm_body,
                                cleanupCandidates.size,
                                formatFileSize(
                                    PodcastSubscriptionPlanner
                                        .playedCleanupBytes(episodes),
                                ),
                            ),
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                viewModel.cleanupPlayedEpisodes(
                                    confirmed = true,
                                )
                                cleanupConfirm = false
                            },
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
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    speed: Float,
    onTogglePlayPause: () -> Unit,
    onSeek: (Long) -> Unit,
    onJump: (Long) -> Unit,
    onSpeedSelected: (Float) -> Unit,
    onStop: () -> Unit,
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
                text = track.artist,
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
            val sliderValue = sliderPosition ?: positionMs.toFloat()
            val sliderRange = 0f..durationMs.toFloat().coerceAtLeast(1f)
            val seekLabel = stringResource(R.string.content_seek)
            val seekBackLabel = stringResource(
                R.string.podcast_skip_back_15,
            )
            val seekForwardLabel = stringResource(
                R.string.podcast_skip_forward_15,
            )
            val remainingMs = SeekBarPolicy.remainingMs(
                sliderValue.toLong(), durationMs,
            )
            val seekState = if (remainingMs != null) {
                stringResource(
                    R.string.slider_time_remaining_state,
                    formatSpokenDurationMillis(sliderValue.toLong()),
                    formatSpokenDurationMillis(durationMs),
                    formatSpokenDurationMillis(remainingMs),
                )
            } else {
                stringResource(
                    R.string.slider_time_state,
                    formatSpokenDurationMillis(sliderValue.toLong()),
                    formatSpokenDurationMillis(durationMs),
                )
            }
            MediaLtr {
            Slider(
                value = sliderValue.coerceIn(sliderRange),
                onValueChange = { sliderPosition = it },
                onValueChangeFinished = {
                    onSeek((sliderPosition ?: 0f).toLong())
                    sliderPosition = null
                },
                valueRange = sliderRange,
                enabled = durationMs > 0,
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
                        sliderValue.toLong(),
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
                FilledIconButton(
                    onClick = onTogglePlayPause,
                    modifier = Modifier.size(72.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = stringResource(
                            if (isPlaying) R.string.content_pause else R.string.content_play,
                        ),
                        modifier = Modifier.size(48.dp),
                    )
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
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PodcastEpisodeCard(
    episode: PodcastEpisode,
    onPlay: () -> Unit,
    onDownload: () -> Unit,
    onDownloadNowAnyway: () -> Unit,
    onCancelDownload: () -> Unit,
    onTogglePlayed: () -> Unit,
    onDeleteDownload: () -> Unit,
) {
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
            val resumeMs = PodcastEpisodePlanner
                .resumePositionMs(episode)
            Text(
                text = statusText + autoQueuedCue + " • " +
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
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Button(onClick = onPlay) {
                    Text(stringResource(R.string.pc_play))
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
    onRemove: () -> Unit,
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

/** "1x", "1.25x", "1.5x", "2x" — no trailing ".0". */
private fun formatSpeed(speed: Float): String =
    if (speed == speed.toInt().toFloat()) {
        "${speed.toInt()}x"
    } else {
        "${speed}x"
    }

// Resume point storage. SharedPreferences only, on-device: the
// link, title, position, duration and speed of the last podcast.
// (Downloaded episode audio lives in the podcast-only folder and
// is tracked by PodcastViewModel, not here.)
private const val PODCAST_PREFS = "podcast-resume"
private const val KEY_URL = "url"
private const val KEY_TITLE = "title"
private const val KEY_POSITION_MS = "position_ms"
private const val KEY_DURATION_MS = "duration_ms"
private const val KEY_SPEED = "speed"

/** Do not bother saving a point this close to the start. */
private const val SAVE_MIN_POSITION_MS = 5_000L

/** While playing, refresh the saved point after this much movement. */
private const val SAVE_EVERY_MS = 5_000L

private fun readSavedPodcast(prefs: SharedPreferences): SavedPodcast? {
    val url = prefs.getString(KEY_URL, null)?.takeIf { it.isNotBlank() }
        ?: return null
    return SavedPodcast(
        url = url,
        title = prefs.getString(KEY_TITLE, "") ?: "",
        positionMs = prefs.getLong(KEY_POSITION_MS, 0L),
        durationMs = prefs.getLong(KEY_DURATION_MS, 0L),
        // A corrupt/old saved speed snaps to an offered chip value.
        speed = StreamRecoveryPolicy.sanitizeSpeed(
            prefs.getFloat(KEY_SPEED, 1f), SavedPodcast.SPEEDS,
        ),
    )
}

private fun writeSavedPodcast(prefs: SharedPreferences, saved: SavedPodcast) {
    prefs.edit()
        .putString(KEY_URL, saved.url)
        .putString(KEY_TITLE, saved.title)
        .putLong(KEY_POSITION_MS, saved.positionMs)
        .putLong(KEY_DURATION_MS, saved.durationMs)
        .putFloat(KEY_SPEED, saved.speed)
        .apply()
}

private fun clearSavedPodcast(prefs: SharedPreferences) {
    // Speed survives start-over (v4.03); only resume point goes.
    prefs.edit()
        .remove(KEY_URL).remove(KEY_TITLE)
        .remove(KEY_POSITION_MS).remove(KEY_DURATION_MS)
        .apply()
}
