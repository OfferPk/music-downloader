package com.offerpk.musicdownloader.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AssistChip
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
import androidx.compose.material3.Text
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.MusicApp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.download.PodcastState
import com.offerpk.musicdownloader.download.PodcastViewModel
import com.offerpk.musicdownloader.download.SavedPodcast
import com.offerpk.musicdownloader.playback.PlayerController
import com.offerpk.musicdownloader.playback.PreviewTrack
import com.offerpk.musicdownloader.playback.StreamRecoveryPolicy
import kotlin.math.abs

/**
 * Podcast: paste a YouTube link and its audio streams in the
 * background — nothing is downloaded and nothing is added to the
 * Library. It keeps playing with the screen off, in the background,
 * and across tab switches, until the user taps Stop here or on the
 * notification. Switching tabs never stops it; starting a local
 * song or a preview does (the player holds one thing at a time).
 *
 * Long podcasts get speed control (1x / 1.25x / 1.5x / 2x) and
 * ±15s / ±30s jump buttons. The last link, position and speed are
 * saved in SharedPreferences (never any audio) so reopening this
 * tab offers to resume where the user left off instead of
 * starting the podcast over.
 */
@Composable
fun PodcastScreen(
    viewModel: PodcastViewModel,
    playerViewModel: PlayerViewModel,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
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

    // Speed / jump transport. PlayerViewModel does not expose
    // setPlaybackSpeed/seekBy, and this tab may not change it, so
    // the screen holds its own PlayerController on the same
    // playback session (Media3 allows several controllers) purely
    // for speed and ±jump. Play/pause/stop/seek-bar still go
    // through PlayerViewModel as before. If PlayerViewModel grows
    // speed forwarding later, this second controller can go.
    val app = context.applicationContext as? MusicApp
    val transport = remember(app) {
        app?.let { PlayerController(it, it.repository) }
    }
    DisposableEffect(transport) {
        transport?.connect()
        onDispose { transport?.disconnect() }
    }
    // transport never changes for a given app, so this conditional
    // collect is stable across recompositions.
    val speed: Float = if (transport != null) {
        val collected by transport.playbackSpeed.collectAsState()
        collected
    } else {
        1f
    }

    var url by rememberSaveable { mutableStateOf(savedPodcast?.url ?: "") }

    val resolving = state is PodcastState.Resolving
    val playingTrack = (state as? PodcastState.Playing)?.track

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

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.pc_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() },
        )

        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text(stringResource(R.string.pc_hint)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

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

        // Status.
        when (val s = state) {
            PodcastState.Idle -> {
                Text(
                    text = if (ytdlpVersion != null) {
                        "${stringResource(R.string.download_ready)} (yt-dlp $ytdlpVersion)"
                    } else {
                        stringResource(R.string.download_ready)
                    },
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

        // The honest bit, always visible: this tab streams, it never
        // downloads. No offline play, no file, no Library entry —
        // only the link, position and speed are kept for resume.
        // (Hardcoded for now: R.string.pc_streaming_note still says
        // "nothing is saved", which the resume point made untrue.
        // Move this text into strings.xml with the next strings pass.)
        Card(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "This tab streams — it never downloads. The audio " +
                    "plays from YouTube while you listen, with the screen " +
                    "off and in the background, until you tap Stop here or " +
                    "on the notification. No audio is saved to this phone, " +
                    "nothing is added to your Library, and there is no " +
                    "offline play for podcasts. Only the link, your " +
                    "position and speed are remembered on this phone so " +
                    "you can resume where you left off. Works with watch, " +
                    "youtu.be, shorts and live links.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(16.dp),
            )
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
                AssistChip(
                    onClick = { },
                    label = { Text(stringResource(R.string.pc_streaming_chip)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Cloud,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                )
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
            var sliderPosition by remember { mutableStateOf<Float?>(null) }
            val sliderValue = sliderPosition ?: positionMs.toFloat()
            val sliderRange = 0f..durationMs.toFloat().coerceAtLeast(1f)
            val seekLabel = stringResource(R.string.content_seek)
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
                },
            )
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = formatDurationMillis(positionMs),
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

            // Jump back / forward — the buttons a long podcast
            // needs when something was missed or is worth skipping.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(-30_000L, -15_000L, 15_000L, 30_000L).forEach { deltaMs ->
                    OutlinedButton(
                        onClick = { onJump(deltaMs) },
                        enabled = durationMs > 0,
                        contentPadding = PaddingValues(horizontal = 4.dp),
                        modifier = Modifier.weight(1f),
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

/** "1x", "1.25x", "1.5x", "2x" — no trailing ".0". */
private fun formatSpeed(speed: Float): String =
    if (speed == speed.toInt().toFloat()) {
        "${speed.toInt()}x"
    } else {
        "${speed}x"
    }

// Resume point storage. SharedPreferences only, on-device: the
// link, title, position, duration and speed of the last podcast.
// No audio is ever stored.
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
    prefs.edit().clear().apply()
}
