package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.download.DownloadState
import com.offerpk.musicdownloader.download.downloadStateIsForTrack
import com.offerpk.musicdownloader.playback.PreviewTrack
import com.offerpk.musicdownloader.playback.SeekSkipPolicy

/**
 * Listen before you download. The song streams from YouTube — it is
 * NOT saved and does not appear in the gallery. The chip says so
 * plainly. The Download button saves it like a normal download.
 *
 * Visibility (v2.2): this screen is shown outside the Scaffold, so
 * there is no Surface above it — Compose's default content colour is
 * BLACK, which is invisible on this dark screen. Every text and icon
 * here therefore carries an explicit light colour (onSurface /
 * onSurfaceVariant / onPrimary); never rely on the inherited default.
 * The Download button is pinned at the bottom of the screen (the
 * middle scrolls instead), so it can never slide under the system
 * navigation bar on a short phone screen.
 */
@Composable
fun PreviewScreen(
    track: PreviewTrack,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    isDownloaded: Boolean,
    otherDownloadedCategories: List<ContentCategory> = emptyList(),
    intendedCategory: ContentCategory = ContentCategory.SONGS,
    downloadState: DownloadState,
    onTogglePlayPause: () -> Unit,
    onSeek: (Long) -> Unit,
    onDownload: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** Skip to the previous search result. Null hides the button. */
    onPrevious: (() -> Unit)? = null,
    /** Skip to the next search result. Null hides the button. */
    onNext: (() -> Unit)? = null,
    /**
     * Buffering truth (v4.48 Core 8): STATE_BUFFERING
     * shows the spinner in the play button, a TalkBack
     * buffering state and a live announcement — the
     * same pattern as Now Playing / Podcast. The action
     * name (Pause / Resume / Play) never changes.
     */
    isBuffering: Boolean = false,
    /** Plain stream error to show, or null. Never a raw log. */
    errorMessage: String? = null,
    /** True while an expired stream link is being re-resolved. */
    isRecovering: Boolean = false,
    /** Retry after [errorMessage]. Null hides the button. */
    onRetry: (() -> Unit)? = null,
    /** Update engine then retry download (v3.54 403). */
    onUpdateEngineRetry: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.content_back),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = stringResource(R.string.preview_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 8.dp, end = 8.dp)
                    .semantics { heading() },
            )
            // Non-clickable status pill (v4.10): a disabled
            // chip read as a broken button to TalkBack.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(
                        MaterialTheme.colorScheme.surfaceVariant,
                    )
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Cloud,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.size(6.dp))
                Text(
                    text = stringResource(
                        R.string.preview_streaming,
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }

        // Scrollable middle: on a short screen the artwork / controls
        // scroll, while the Download button below stays pinned in view.
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(modifier = Modifier.height(12.dp))

            RemoteArtwork(
                thumbnailUrl = track.thumbnailUrl,
                modifier = Modifier
                    .size(216.dp)
                    .clip(RoundedCornerShape(16.dp)),
            )

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = track.title,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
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

            Spacer(modifier = Modifier.height(12.dp))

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
                R.string.now_playing_skip_back_10,
            )
            val seekForwardLabel = stringResource(
                R.string.now_playing_skip_forward_10,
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
                    // to the same 10s step as the skip
                    // buttons, never a huge slice.
                    setProgress { requested ->
                        onSeek(
                            SeekBarPolicy.accessibilityTargetMs(
                                requested, positionMs, durationMs,
                                stepMs = 10_000L,
                            ),
                        )
                        true
                    }
                    customActions = listOf(
                        CustomAccessibilityAction(
                            seekBackLabel,
                        ) {
                            onSeek(
                                SeekSkipPolicy.back(
                                    positionMs, durationMs,
                                ),
                            )
                            true
                        },
                        CustomAccessibilityAction(
                            seekForwardLabel,
                        ) {
                            onSeek(
                                SeekSkipPolicy.forward(
                                    positionMs, durationMs,
                                ),
                            )
                            true
                        },
                    )
                },
            )
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(
                    // v4.21: drag target, not stale position.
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
            Spacer(modifier = Modifier.height(8.dp))

            // Big transport controls: Previous / Play-Pause / Next.
            // Previous/Next sit on a light circular background so the
            // white icon reads on the dark screen at a glance (driving);
            // Play/Pause is the filled green circle, dark icon on green.
            // v4.24: Previous / Play / Next keep media order in Urdu RTL.
            MediaLtr {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(
                    24.dp,
                    Alignment.CenterHorizontally,
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onPrevious != null) {
                    FilledIconButton(
                        onClick = onPrevious,
                        modifier = Modifier.size(64.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SkipPrevious,
                            contentDescription = stringResource(R.string.content_previous),
                            modifier = Modifier.size(44.dp),
                        )
                    }
                }
                // Buffering + Resume truth (v4.48 Core
                // 8/9): spinner in the same big button,
                // TalkBack state says buffering, and the
                // action name stays Pause while playing
                // (tap pauses), Resume over a track
                // paused part-way, Play only before it
                // has really started.
                val bufferingLabel = stringResource(
                    R.string.playback_buffering,
                )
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
                        .size(76.dp)
                        .semantics {
                            contentDescription =
                                playPauseLabel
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
                            color = MaterialTheme
                                .colorScheme.onPrimary,
                            strokeWidth = 4.dp,
                        )
                    } else {
                        Icon(
                            imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(52.dp),
                        )
                    }
                }
                if (onNext != null) {
                    FilledIconButton(
                        onClick = onNext,
                        modifier = Modifier.size(64.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SkipNext,
                            contentDescription = stringResource(R.string.content_next),
                            modifier = Modifier.size(44.dp),
                        )
                    }
                }
            }
            }

            // Buffering announcement (v4.48 Core 8):
            // always composed so TalkBack speaks the
            // change; empty (collapsed) when the stream
            // is not buffering, so nothing jumps.
            LiveStatusText(
                text = if (isBuffering) {
                    stringResource(
                        R.string.playback_buffering,
                    )
                } else {
                    ""
                },
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(modifier = Modifier.height(8.dp))

            // Visible ±10s (v4.40): the slider's
            // TalkBack actions alone left sighted
            // users dragging. Own centred row so the
            // 64/76/64 transport never shrinks at
            // 360dp; media order stays LTR in Urdu.
            MediaLtr {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement =
                        Arrangement.spacedBy(
                            24.dp,
                            Alignment.CenterHorizontally,
                        ),
                    verticalAlignment =
                        Alignment.CenterVertically,
                ) {
                    FilledIconButton(
                        onClick = {
                            onSeek(
                                SeekSkipPolicy.back(
                                    positionMs, durationMs,
                                ),
                            )
                        },
                        enabled = durationMs > 0,
                        modifier = Modifier.size(56.dp),
                        colors = IconButtonDefaults
                            .filledIconButtonColors(
                                containerColor =
                                    MaterialTheme.colorScheme
                                        .surfaceVariant,
                                contentColor =
                                    MaterialTheme.colorScheme
                                        .onSurface,
                            ),
                    ) {
                        Icon(
                            imageVector =
                                Icons.Filled.Replay10,
                            contentDescription = stringResource(
                                R.string
                                    .now_playing_skip_back_10,
                            ),
                            modifier = Modifier.size(36.dp),
                        )
                    }
                    FilledIconButton(
                        onClick = {
                            onSeek(
                                SeekSkipPolicy.forward(
                                    positionMs, durationMs,
                                ),
                            )
                        },
                        enabled = durationMs > 0,
                        modifier = Modifier.size(56.dp),
                        colors = IconButtonDefaults
                            .filledIconButtonColors(
                                containerColor =
                                    MaterialTheme.colorScheme
                                        .surfaceVariant,
                                contentColor =
                                    MaterialTheme.colorScheme
                                        .onSurface,
                            ),
                    ) {
                        Icon(
                            imageVector =
                                Icons.Filled.Forward10,
                            contentDescription = stringResource(
                                R.string
                                    .now_playing_skip_forward_10,
                            ),
                            modifier = Modifier.size(36.dp),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Stream trouble, in plain words, where the user is
            // looking — a dead preview must never just sit paused
            // with no explanation.
            if (isRecovering) {
                Text(
                    text = stringResource(R.string.preview_stream_reconnecting),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp)
                        .semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                )
                Spacer(modifier = Modifier.height(8.dp))
            } else if (errorMessage != null) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp)
                        .semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                )
                if (onRetry != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(onClick = onRetry) {
                        Text(stringResource(R.string.preview_try_again))
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }
        }

        // Pinned at the bottom: always fully visible, never under the
        // navigation bar, on any screen height.
        if (!isDownloaded &&
            otherDownloadedCategories.isNotEmpty()
        ) {
            val otherLabels = mutableListOf<String>()
            for (category in otherDownloadedCategories) {
                otherLabels += stringResource(category.labelRes)
            }
            Text(
                text = stringResource(
                    R.string.preview_downloaded_other_category,
                    otherLabels.joinToString(", "),
                    stringResource(intendedCategory.labelRes),
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
            )
        }
        if (isDownloaded) {
            Text(
                text = stringResource(R.string.preview_already_downloaded),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 16.dp),
            )
        } else {
            Button(
                onClick = onDownload,
                enabled = downloadState !is DownloadState.Downloading &&
                    downloadState !is DownloadState.FetchingInfo,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
            ) {
                Text(stringResource(R.string.preview_download_button))
            }
            // v4.10: only this track's state shows here.
            when (val s = downloadState.takeIf {
                downloadStateIsForTrack(it, track.videoId)
            }) {
                // In the pinned bottom area, in normal flow:
                // percent + bar under the Download button, so
                // the play/pause controls above stay fully
                // visible and tappable while downloading.
                is DownloadState.Downloading -> DownloadProgressBar(
                    title = "${stringResource(
                        R.string.search_downloading,
                    )} ${s.title}",
                    percent = s.percent,
                    modifier = Modifier.padding(top = 12.dp),
                )
                is DownloadState.Done -> Text(
                    text = stringResource(R.string.download_done),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                )
                is DownloadState.Error -> Column(
                    horizontalAlignment =
                        Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = s.message,
                        style =
                            MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                            .semantics {
                                liveRegion =
                                    LiveRegionMode.Assertive
                            },
                    )
                    if (s.showUpdateEngineRetry &&
                        onUpdateEngineRetry != null
                    ) {
                        Spacer(
                            modifier = Modifier.height(8.dp),
                        )
                        Button(
                            onClick = onUpdateEngineRetry,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp),
                        ) {
                            Text(
                                stringResource(
                                    R.string
                                        .preview_update_engine_retry,
                                ),
                            )
                        }
                    }
                }
                else -> Unit
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}
