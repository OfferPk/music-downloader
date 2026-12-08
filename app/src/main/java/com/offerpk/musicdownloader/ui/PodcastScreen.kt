package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.download.PodcastState
import com.offerpk.musicdownloader.download.PodcastViewModel
import com.offerpk.musicdownloader.playback.PreviewTrack

/**
 * Podcast: paste a YouTube link and its audio streams in the
 * background — nothing is downloaded, nothing is saved, nothing is
 * added to the Library. It keeps playing with the screen off, in the
 * background, and across tab switches, until the user taps Stop here
 * or on the notification. Switching tabs never stops it; starting a
 * local song or a preview does (the player holds one thing at a time).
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

    var url by rememberSaveable { mutableStateOf("") }
    val clipboardManager = LocalClipboardManager.current

    val resolving = state is PodcastState.Resolving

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
                onClick = { viewModel.play(url) },
                enabled = url.isNotBlank() && ready && !resolving,
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.pc_play))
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
            is PodcastState.Resolving -> PcStatusCard(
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
                    onTogglePlayPause = { playerViewModel.togglePlayPause() },
                    onSeek = { playerViewModel.seekTo(it) },
                    onStop = {
                        playerViewModel.stopPodcast()
                        viewModel.clear()
                    },
                )
            }
            is PodcastState.Error -> PcStatusCard(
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
        // downloads. No offline play, no file, no Library entry.
        Card(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.pc_streaming_note),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}

/** The podcast that is streaming now: artwork, title, seek, pause, Stop. */
@Composable
private fun PodcastNowPlayingCard(
    track: PreviewTrack,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    onTogglePlayPause: () -> Unit,
    onSeek: (Long) -> Unit,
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
            Slider(
                value = sliderValue.coerceIn(sliderRange),
                onValueChange = { sliderPosition = it },
                onValueChangeFinished = {
                    onSeek((sliderPosition ?: 0f).toLong())
                    sliderPosition = null
                },
                valueRange = sliderRange,
                enabled = durationMs > 0,
                modifier = Modifier.fillMaxWidth(),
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

// Same shell as TikTokScreen.TtStatusCard — kept local so the TikTok
// tab stays untouched. Short message first; the raw downloader log
// only behind a "Details" toggle.
@Composable
private fun PcStatusCard(
    icon: @Composable () -> Unit,
    text: String,
    details: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    var showDetails by rememberSaveable { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                icon()
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                if (actionLabel != null && onAction != null) {
                    OutlinedButton(onClick = onAction) { Text(actionLabel) }
                }
            }
            if (details != null) {
                TextButton(onClick = { showDetails = !showDetails }) {
                    Text(
                        stringResource(
                            if (showDetails) {
                                R.string.download_error_hide_details
                            } else {
                                R.string.download_error_details
                            },
                        ),
                    )
                }
                if (showDetails) {
                    Text(
                        text = details,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
