package com.offerpk.musicdownloader.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.ai.AiTagPolicy
import com.offerpk.musicdownloader.data.AbLoop
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.BookmarkKind
import com.offerpk.musicdownloader.data.LibraryWithCount
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.TrackBookmark
import com.offerpk.musicdownloader.data.effectiveArtworkPath
import com.offerpk.musicdownloader.playback.PlayIntentPolicy
import com.offerpk.musicdownloader.playback.QueueMoveToNextPolicy
import com.offerpk.musicdownloader.playback.TransportAvailabilityPolicy
import com.offerpk.musicdownloader.playback.QueueHistoryEntry
import com.offerpk.musicdownloader.playback.QueueDuplicatePlanner
import com.offerpk.musicdownloader.playback.QueuePlaylistPlanner
import com.offerpk.musicdownloader.playback.SeekSkipPolicy
import com.offerpk.musicdownloader.playback.QueueHistorySummary
import com.offerpk.musicdownloader.playback.QueueDragHeightPolicy
import com.offerpk.musicdownloader.playback.QueueDropTickPolicy
import com.offerpk.musicdownloader.playback.QueueSearchPolicy
import com.offerpk.musicdownloader.playback.QueueSyncPolicy
import com.offerpk.musicdownloader.playback.QueueRemoveUndoPolicy
import com.offerpk.musicdownloader.playback.queueAutoScrollSpeedPxPerFrame
import com.offerpk.musicdownloader.playback.queueDragStep
import kotlinx.coroutines.delay


/**
 * Secondary Now Playing toggle (shuffle / repeat / favourite /
 * sleep), v3.56: an exact 48dp round tap target with a 24dp
 * glyph that button padding can never squeeze, centred in an
 * equal-weight cell so the four buttons spread evenly. The
 * active state is a full primary-green circle (never a pill
 * clipped by the screen edge — the row now always has clear
 * space below it); the caller tints the active glyph white
 * and the inactive glyph light. Behaviour is the caller's;
 * this is layout only.
 */
@Composable
private fun SecondaryToggleButton(
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    stateLabel: String? = null,
    content: @Composable () -> Unit,
) {
    val onStateLabel = stringResource(R.string.toggle_on_state)
    val offStateLabel = stringResource(R.string.toggle_off_state)
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        IconButton(
            onClick = onClick,
            modifier = Modifier
                .semantics {
                    selected = active
                    stateDescription = stateLabel ?: if (active) {
                        onStateLabel
                    } else {
                        offStateLabel
                    }
                }
                .size(ResponsiveLayout.SECONDARY_BUTTON_DP.dp)
                .then(
                    if (active) {
                        Modifier.background(
                            MaterialTheme.colorScheme.primary,
                            RoundedCornerShape(50),
                        )
                    } else {
                        Modifier
                    },
                ),
        ) {
            content()
        }
    }
}

/**
 * A successful Up Next reorder waiting to be shown and
 * announced (v3.76): the moved track's title and its new
 * 1-based position of the Up Next total, from
 * [QueueSyncPolicy.moveAnnouncement].
 */
private data class QueueMovedAnnouncement(
    val title: String,
    val position: Int,
    val total: Int,
)

/**
 * One Up Next removal awaiting possible Undo (v4.43):
 * the removed track, its exact snapshot, and whether it
 * has already been put back (restored line replaces the
 * removed line; a second Undo is never offered).
 */
private data class QueueRemovedAnnouncement(
    val song: Song,
    val snapshot: QueueRemoveUndoPolicy.Snapshot,
    val restored: Boolean = false,
)

/**
 * Big controls for the car: artwork, seek bar, huge play/pause, and the
 * queue that is coming next. Playback here is always offline — the file
 * is on the phone.
 *
 * Visibility (v2.2): this screen is shown outside the Scaffold, so
 * there is no Surface above it — Compose's default content colour is
 * BLACK, which is invisible on this dark screen. Every text and icon
 * here therefore carries an explicit light colour; never rely on the
 * inherited default.
 */
/**
 * Pure decisions behind the sleep dim (v4.35): while a
 * sleep timer is armed and Now Playing has not been
 * touched for [IDLE_MS], the window brightness drops
 * to [DIM_BRIGHTNESS] — window brightness only, never
 * a keep-screen-on flag, so the phone still sleeps
 * exactly as it would have. Opt-in, default off.
 * Any touch, leaving Now Playing, switching the
 * setting off or the timer ending restores the exact
 * brightness that was there before (including -1,
 * "follow the system").
 */
internal object SleepDimPolicy {

    /** No-touch time before the window dims. */
    const val IDLE_MS: Long = 30_000L

    /** Dimmed window brightness (0..1), barely lit. */
    const val DIM_BRIGHTNESS: Float = 0.01f

    fun shouldDim(
        enabled: Boolean,
        sleepActive: Boolean,
        msSinceTouch: Long,
    ): Boolean =
        enabled && sleepActive && msSinceTouch >= IDLE_MS

    /**
     * The brightness to write: the dim level while
     * dimmed, else the saved original untouched. An
     * original outside -1..1 (never valid) restores to
     * -1, the system default, rather than a guess.
     */
    fun brightnessToApply(
        dimmed: Boolean,
        originalBrightness: Float,
    ): Float = if (dimmed) {
        DIM_BRIGHTNESS
    } else if (originalBrightness in -1f..1f) {
        originalBrightness
    } else {
        -1f
    }
}

/**
 * Imperative half of the sleep dim (v4.35): remembers
 * the window brightness from before the dim so every
 * exit path — touch, leaving the screen, timer end,
 * setting off — writes back exactly that value. No
 * keep-screen-on flag is ever set; only
 * LayoutParams.screenBrightness changes.
 */
private class SleepDimState {
    var lastTouchMs: Long = SystemClock.elapsedRealtime()
    private var originalBrightness: Float = -1f
    private var dimmed: Boolean = false

    fun dim(activity: Activity?) {
        val window = activity?.window ?: return
        if (dimmed) return
        originalBrightness = window.attributes.screenBrightness
        dimmed = true
        val attrs = window.attributes
        attrs.screenBrightness =
            SleepDimPolicy.brightnessToApply(
                dimmed = true,
                originalBrightness = originalBrightness,
            )
        window.attributes = attrs
    }

    fun restore(activity: Activity?) {
        if (!dimmed) return
        dimmed = false
        val window = activity?.window ?: return
        val attrs = window.attributes
        attrs.screenBrightness =
            SleepDimPolicy.brightnessToApply(
                dimmed = false,
                originalBrightness = originalBrightness,
            )
        window.attributes = attrs
    }
}

/** The Activity behind a (possibly wrapped) context. */
private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return current as? Activity
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NowPlayingScreen(
    song: Song?,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    repeatAll: Boolean,
    queue: List<Song>,
    currentIndex: Int,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSeek: (Long) -> Unit,
    onToggleRepeatAll: () -> Unit,
    onToggleFavourite: (Song) -> Unit,
    onSongTap: (Song) -> Unit,
    onBack: () -> Unit,
    // Repeat mode (off / all / one); defaults to the older repeatAll
    // flag until the caller passes the real mode.
    repeatMode: Int = if (repeatAll) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_OFF,
    shuffleEnabled: Boolean = true,
    onToggleShuffle: () -> Unit = {},
    sleepTimerMinutes: Int? = null,
    onSetSleepTimer: (Int?) -> Unit = {},
    onQueueTap: (Int) -> Boolean = { true },
    onShowLyrics: () -> Unit = {},
    onMoveQueueItem: (Int, Int) -> Boolean = { _, _ -> false },
    onRemoveQueueItem: (Int) -> Boolean = { false },
    // Undo one Up Next removal at its exact index (v4.43).
    onRestoreQueueItem: (
        Song, QueueRemoveUndoPolicy.Snapshot,
    ) -> Boolean = { _, _ -> false },
    onClearUpcoming: () -> Boolean = { false },
    // Up Next duplicate prune (v4.35): returns true count.
    onPruneQueueDuplicates: () -> Int = { 0 },
    onAutoDj: () -> Unit = {},
    sleepRemainingMs: Long? = null,
    sleepEndOfTrack: Boolean = false,
    onSleepEndOfTrack: () -> Unit = {},
    sleepFinishTrack: Boolean = false,
    onSetSleepFinishTrack: (Boolean) -> Unit = {},
    // Extend an armed duration timer by 10 minutes (v4.34).
    onExtendSleepTimer: () -> Unit = {},
    // Sleep dim opt-in (v4.35): window brightness only
    // while a sleep timer is armed and untouched for
    // 30s. Defaults keep older call sites inert (off).
    sleepDimEnabled: Boolean = false,
    onSetSleepDim: (Boolean) -> Unit = {},
    // Bookmarks/chapters/notes + A-B loop (v2.79); defaults keep
    // older call sites working with an empty, inert panel.
    bookmarks: List<TrackBookmark> = emptyList(),
    abLoop: AbLoop? = null,
    pendingLoopStartMs: Long? = null,
    onAddBookmark: (
        Long, String, String, BookmarkKind, (Boolean) -> Unit,
    ) -> Unit = { _, _, _, _, result -> result(false) },
    onUpdateBookmark: (
        TrackBookmark, Long, String, String, BookmarkKind,
        (Boolean) -> Unit,
    ) -> Unit = { _, _, _, _, _, result -> result(false) },
    onDeleteBookmark: (TrackBookmark) -> Unit = {},
    onJumpToBookmark: (TrackBookmark) -> Boolean = { false },
    onLoopBookmark: (TrackBookmark) -> Boolean = { false },
    onPreviousChapter: () -> Boolean = { false },
    onNextChapter: () -> Boolean = { false },
    onSetLoopPointA: () -> Unit = {},
    onSetLoopPointB: () -> Boolean = { false },
    onClearLoop: () -> Unit = {},
    // Queue history (v2.88): recently played queues, restored
    // paused; defaults keep older call sites inert.
    queueHistory: List<QueueHistorySummary> = emptyList(),
    onRestoreQueueHistory: (QueueHistoryEntry) -> Unit = {},
    onClearQueueHistory: () -> Unit = {},
    // Save queue as playlist (v3.20): existing playlists to
    // add to, the outcome line, and the two save paths.
    // Defaults keep older call sites inert.
    libraries: List<LibraryWithCount> = emptyList(),
    playlistMessage: String? = null,
    onSaveQueueAsNewPlaylist: (String, List<Song>) -> Unit =
        { _, _ -> },
    onAddQueueToPlaylist: (Long, List<Song>) -> Unit =
        { _, _ -> },
    // 8D Bass player toggle (v3.67); defaults keep older call
    // sites inert with the chip showing off.
    surround8dEnabled: Boolean = false,
    onSetSurround8d: (Boolean) -> Unit = {},
    // Queue sync (v3.76): true while the shown queue is
    // rebuilding from the live timeline; the Up Next header
    // shows its progress line from this. Defaults keep older
    // call sites inert (no indicator, normal speed).
    queueUpdating: Boolean = false,
    // Current playback speed, for the queue-remaining header
    // (time left is divided by it).
    playbackSpeed: Float = 1f,
    // v4.32 per-category speed chip.
    categorySpeed: Float = 1f,
    onCycleCategorySpeed: () -> Unit = {},
    // v4.54 hotfix: one-tap back to neutral sound (8D off
    // + this section 1x) whenever either is non-neutral, so
    // a saved effect can never hide as a "bug" again.
    onResetOriginalSound: () -> Unit = {},
    // v4.33 Go-To-Artist: artist name tap / Info sheet land
    // on the artist group in the song's own section.
    onGoToArtist: (Song) -> Unit = {},
    /**
     * Raw player state (v4.36): STATE_BUFFERING shows the
     * spinner + TalkBack buffering state on the play
     * button while a tap still pauses. Default READY
     * keeps older callers exactly as before.
     */
    playbackState: Int = Player.STATE_READY,
    /**
     * AI tag keys (v4.36): the same AiTagPolicy answer
     * the Library shows, for the header pill, the Song
     * Info sheet and every Up Next row. Empty keeps the
     * durable song column as the only signal, as before.
     */
    aiTaggedKeys: Set<Pair<String, String>> = emptySet(),
    modifier: Modifier = Modifier,
) {
    // v2.66: artwork/spacers follow the window so landscape and
    // large-font keep the seek bar + transport controls on screen;
    // on a tablet the column stops stretching at 840dp.
    val configuration = LocalConfiguration.current
    val fontScale = LocalDensity.current.fontScale
    val artworkDp = ResponsiveLayout.artworkSizeDp(
        configuration.screenWidthDp,
        configuration.screenHeightDp,
        fontScale,
    )
    // v3.56: spacers cap at 16dp here; the old 24dp x3 was
    // part of what pushed the secondary row off the bottom.
    val spacerDp = minOf(
        ResponsiveLayout.sectionSpacerDp(
            configuration.screenHeightDp,
        ),
        16,
    )
    // Sleep dim (v4.35): opt-in window-brightness dim
    // while a sleep timer is armed and this screen has
    // not been touched for 30s. Touch (observed below,
    // never consumed), leaving the screen, switching
    // it off and the timer ending all restore the
    // exact previous brightness. No keep-screen-on
    // flag is set anywhere for this.
    val sleepActive = sleepTimerMinutes != null ||
        sleepEndOfTrack || sleepRemainingMs != null
    val dimContext = LocalContext.current
    val dimActivity = remember(dimContext) {
        dimContext.findActivity()
    }
    val dimActivityState = rememberUpdatedState(dimActivity)
    val dimState = remember { SleepDimState() }
    DisposableEffect(dimActivity) {
        onDispose { dimState.restore(dimActivity) }
    }
    LaunchedEffect(sleepDimEnabled, sleepActive, dimActivity) {
        if (!sleepDimEnabled || !sleepActive) {
            dimState.restore(dimActivity)
            return@LaunchedEffect
        }
        // Arming the timer / switching dim on is itself
        // an interaction: the idle count starts here.
        dimState.lastTouchMs = SystemClock.elapsedRealtime()
        while (true) {
            delay(1_000L)
            if (SleepDimPolicy.shouldDim(
                    enabled = true,
                    sleepActive = true,
                    msSinceTouch =
                        SystemClock.elapsedRealtime() -
                            dimState.lastTouchMs,
                )
            ) {
                dimState.dim(dimActivity)
            }
        }
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(
                            PointerEventPass.Initial,
                        )
                        dimState.lastTouchMs =
                            SystemClock.elapsedRealtime()
                        dimState.restore(
                            dimActivityState.value,
                        )
                    }
                }
            },
        contentAlignment = Alignment.TopCenter,
    ) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .widthIn(
                max = (
                    ResponsiveLayout.contentMaxWidthDp(
                        configuration.screenWidthDp,
                    ) ?: Int.MAX_VALUE
                    ).dp,
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            // v3.56 scroll fallback: on a short window or at
            // large font the whole screen scrolls instead of
            // crushing or clipping the bottom controls. The
            // queue list below keeps its own bounded height.
            .verticalScroll(rememberScrollState())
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
                text = stringResource(R.string.now_playing),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(start = 8.dp),
            )
            Spacer(modifier = Modifier.weight(1f))
            // v4.11: non-clickable pill, not a disabled
            // chip — TalkBack must not read a broken button
            // (same fix Preview got in v4.10).
            Row(
                modifier = Modifier
                    .background(
                        color = MaterialTheme.colorScheme
                            .surfaceVariant,
                        shape = RoundedCornerShape(50),
                    )
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.CloudOff,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    stringResource(R.string.now_playing_offline),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }

        Spacer(modifier = Modifier.height(spacerDp.dp))

        if (song == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = stringResource(R.string.now_playing_no_song),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.now_playing_no_song_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            return
        }

        SongArtwork(
            thumbnailPath = song.effectiveArtworkPath(),
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .widthIn(max = artworkDp.dp)
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(20.dp)),
        )

        Spacer(modifier = Modifier.height(spacerDp.dp))

        // Song Info sheet (v4.33), opened from beside the
        // artist name below.
        var showSongInfo by remember(song.id) {
            mutableStateOf(false)
        }
        Text(
            text = song.title,
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { heading() },
        )
        // v4.33: artist name taps through to the artist's
        // group in this song's own section; the info button
        // beside it opens the Song Info sheet. An unknown
        // category (or blank artist) leaves the name plain —
        // never a button that lands in a guessed section.
        val artistCategory =
            ContentCategory.parseStrict(song.category)
        val canGoToArtist = SongInfoPolicy.canGoToArtist(song)
        val goArtistLabel = stringResource(
            R.string.song_info_go_artist_a11y,
            LibrarySearchText.bidiIsolate(song.uploader),
            artistCategory?.let { stringResource(it.labelRes) }
                ?: stringResource(
                    R.string.song_info_category_unknown,
                ),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Text(
                text = displayArtist(song.uploader, stringResource(R.string.library_unknown_artist)),
                style = MaterialTheme.typography.bodyLarge,
                color = if (canGoToArtist) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .then(
                        if (canGoToArtist) {
                            Modifier.clickable(
                                role = Role.Button,
                                onClickLabel = goArtistLabel,
                                onClick = { onGoToArtist(song) },
                            )
                        } else {
                            Modifier
                        },
                    )
                    .padding(horizontal = 8.dp, vertical = 12.dp),
            )
            IconButton(
                onClick = { showSongInfo = true },
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Info,
                    contentDescription = stringResource(
                        R.string.song_info_open_a11y,
                        LibrarySearchText.bidiIsolate(song.title),
                    ),
                    tint = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            }
        }
        // v4.27: section scope is visible; unknown
        // category shows no pill (never false Songs).
        // v4.36: the AI pill beside it uses the same
        // AiTagPolicy answer as Library / queue / mini.
        val songIsAiDownload = AiTagPolicy.isAiDownload(
            song, aiTaggedKeys,
        )
        Row(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CategoryPill(song.category)
            if (songIsAiDownload) {
                val aiLabel = stringResource(
                    R.string.ai_download_tag,
                )
                Text(
                    text = stringResource(R.string.ai_badge),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme
                        .onSecondaryContainer,
                    maxLines = 1,
                    modifier = Modifier
                        .background(
                            color = MaterialTheme.colorScheme
                                .secondaryContainer,
                            shape = RoundedCornerShape(50),
                        )
                        .padding(
                            horizontal = 7.dp, vertical = 1.dp,
                        )
                        .semantics {
                            contentDescription = aiLabel
                        },
                )
            }
        }

        Spacer(modifier = Modifier.height(spacerDp.dp))

        var showSleepTimer by remember { mutableStateOf(false) }
        var showSkipBoost by remember { mutableStateOf(false) }
        var showSaveQueue by remember { mutableStateOf(false) }
        var showClearQueue by remember { mutableStateOf(false) }
        var showPruneDuplicates by remember {
            mutableStateOf(false)
        }
        // Queue edit refused (v3.75): shown, never silent.
        // Keyed by song so a refusal/announcement for one
        // track never lingers over the next (v3.76).
        var queueEditRefused by remember(song.id) {
            mutableStateOf(false)
        }
        // Successful reorder announcement (v3.76): visible
        // text in a polite live region, so TalkBack speaks
        // the new Up Next position for drag, arrows and the
        // drag handle's custom actions alike. A refused or
        // no-move attempt clears it (the refused line speaks
        // instead); QueueSyncPolicy decides.
        var queueMovedAnnouncement by remember(song.id) {
            mutableStateOf<QueueMovedAnnouncement?>(null)
        }
        // Queue Remove announcement + Undo (v4.43): polite
        // live region naming what left and how many remain,
        // with an Undo that restores the exact occurrence.
        // Keyed by song like the move announcement, so it
        // never lingers over the next track.
        var queueRemovedAnnouncement by remember(song.id) {
            mutableStateOf<QueueRemovedAnnouncement?>(null)
        }
        // Up Next search (v3.78): display filter only, keyed
        // by song so a new track's queue never opens hidden
        // behind the previous track's search. The queue
        // itself, its order and its section are untouched —
        // filtering only reads this queue's upcoming rows.
        var queueSearchQuery by rememberSaveable(song.id) {
            mutableStateOf("")
        }
        BackHandler(enabled = queueSearchQuery.isNotEmpty()) {
            queueSearchQuery = ""
        }
        fun announceQueueMove(
            title: String,
            success: Boolean,
            fromQueueIndex: Int,
            toQueueIndex: Int,
            moveCurrentIndex: Int,
            moveUpcomingSize: Int,
        ) {
            queueMovedAnnouncement = QueueSyncPolicy
                .moveAnnouncement(
                    success = success,
                    fromQueueIndex = fromQueueIndex,
                    toQueueIndex = toQueueIndex,
                    currentIndex = moveCurrentIndex,
                    upcomingSize = moveUpcomingSize,
                )
                ?.let { announcement ->
                    QueueMovedAnnouncement(
                        title = title,
                        position = announcement.position,
                        total = announcement.total,
                    )
                }
        }
        var newPlaylistName by rememberSaveable { mutableStateOf("") }

        // Seek bar. Drag state is keyed by song (v3.51) so a
        // drag left over from the previous track can never
        // pin this track's thumb, and SeekBarPolicy keeps the
        // thumb at the start while the duration is unknown
        // instead of coerced to the end of a 0..1 range.
        var sliderPosition by remember(song.id) {
            mutableStateOf<Float?>(null)
        }
        val sliderRange = 0f..SeekBarPolicy.rangeEnd(durationMs)
        val seekLabel = stringResource(R.string.content_seek)
        val seekBackLabel = stringResource(
            R.string.now_playing_skip_back_10,
        )
        val seekForwardLabel = stringResource(
            R.string.now_playing_skip_forward_10,
        )
        val effectivePositionMs = sliderPosition?.let {
            SeekBarPolicy.dragTargetMs(it, durationMs)
        } ?: positionMs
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
            // Unknown duration (v4.52 Enh5): say so
            // plainly for TalkBack, exactly like
            // Preview / Podcast, instead of
            // "0:10 of 0:00".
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
                // v4.15: fine seek for TalkBack — the
                // default slider jump is a large slice of
                // the track; +-10s matches the buttons.
                setProgress { requested ->
                    onSeek(
                        SeekBarPolicy.accessibilityTargetMs(
                            requested, positionMs, durationMs,
                        ),
                    )
                    true
                }
                customActions = listOf(
                    CustomAccessibilityAction(seekBackLabel) {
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
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                // While dragging, the left label is the exact
                // target time (v3.51) so the seek lands where
                // the eye expects; otherwise elapsed time.
                text = sliderPosition?.let {
                    formatDurationMillis(
                        SeekBarPolicy.dragTargetMs(it, durationMs),
                    )
                } ?: formatDurationMillis(positionMs),
                style = MaterialTheme.typography.bodyMedium,
                color = if (sliderPosition != null) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            Spacer(modifier = Modifier.weight(1f))
            Text(
                // Remaining time once known ("-2:34");
                // "--:--" while unknown (v4.52 Enh5),
                // never a made-up "0:00".
                text = SeekBarPolicy.endTimeLabel(
                    effectivePositionMs, durationMs,
                ) { formatDurationMillis(it) },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Transport row (v3.56): 10s-back / Previous /
        // Play-Pause / Next / 10s-forward in one centred row
        // with equal gaps (SpaceBetween over the full width;
        // total 288dp, see ResponsiveLayout.transportRowWidthDp,
        // so at 360dp the gaps are an even 6dp, zero overlap).
        // Previous/Next sit on a light circular background so
        // the icon reads on the dark screen at a glance
        // (driving); Play/Pause is the filled green circle.
        // Seek behaviour is unchanged: SeekSkipPolicy clamps
        // the 10s jumps to the track, as before.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = {
                    onSeek(
                        SeekSkipPolicy.back(positionMs, durationMs),
                    )
                },
                enabled = durationMs > 0,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Replay10,
                    contentDescription = stringResource(
                        R.string.now_playing_skip_back_10,
                    ),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(24.dp),
                )
            }
            // Transport truth (v4.36): Next/Previous read
            // disabled (alpha + semantics) when they can
            // do nothing — repeat ALL wraps, repeat ONE
            // invents no next, shuffle is order-only, and
            // Previous past 3s (or at the first track past
            // zero) restarts instead of going back.
            // While the queue is still syncing its size is
            // not known yet: never flash a false disabled.
            val transport = if (queueUpdating) {
                TransportAvailabilityPolicy.Availability(
                    hasNext = true,
                    hasPrevious = true,
                    previousRestarts = false,
                )
            } else {
                TransportAvailabilityPolicy.availability(
                    queueSize = queue.size,
                    currentIndex = currentIndex,
                    repeatMode = repeatMode,
                    shuffleEnabled = shuffleEnabled,
                    positionMs = positionMs,
                )
            }
            val previousState = stringResource(
                when {
                    !transport.previousEnabled ->
                        R.string.playback_no_previous
                    transport.previousRestarts ->
                        R.string.playback_previous_restart
                    else -> R.string.content_previous
                },
            )
            FilledIconButton(
                onClick = onPrevious,
                enabled = transport.previousEnabled,
                modifier = Modifier
                    .size(56.dp)
                    .semantics {
                        stateDescription = previousState
                    },
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    disabledContainerColor = MaterialTheme
                        .colorScheme.surfaceVariant
                        .copy(alpha = 0.38f),
                    disabledContentColor = MaterialTheme
                        .colorScheme.onSurface
                        .copy(alpha = 0.38f),
                ),
            ) {
                Icon(
                    imageVector = Icons.Filled.SkipPrevious,
                    contentDescription = stringResource(R.string.content_previous),
                    modifier = Modifier.size(32.dp),
                )
            }
            // Buffering (v4.36): spinner in the same big
            // button, TalkBack state says buffering, tap
            // still pauses.
            val isBuffering = PlayIntentPolicy
                .isBuffering(playbackState)
            val bufferingLabel = stringResource(
                R.string.playback_buffering,
            )
            // Resume-label truth (v4.49 Enh5): paused
            // under one second is Play, at or past it
            // Resume — the same policy Preview/Podcast
            // already read.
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
                    .size(80.dp)
                    .semantics {
                        // Action name survives buffering
                        // (v4.42): Pause/Resume is the
                        // name, buffering only the state
                        // — the spinner never eats it.
                        contentDescription = playPauseLabel
                        if (isBuffering) {
                            stateDescription = bufferingLabel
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
            val nextState = stringResource(
                if (transport.hasNext) {
                    R.string.content_next
                } else {
                    R.string.playback_no_next
                },
            )
            FilledIconButton(
                onClick = onNext,
                enabled = transport.hasNext,
                modifier = Modifier
                    .size(56.dp)
                    .semantics {
                        stateDescription = nextState
                    },
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    disabledContainerColor = MaterialTheme
                        .colorScheme.surfaceVariant
                        .copy(alpha = 0.38f),
                    disabledContentColor = MaterialTheme
                        .colorScheme.onSurface
                        .copy(alpha = 0.38f),
                ),
            ) {
                Icon(
                    imageVector = Icons.Filled.SkipNext,
                    contentDescription = stringResource(R.string.content_next),
                    modifier = Modifier.size(32.dp),
                )
            }
            IconButton(
                onClick = {
                    onSeek(
                        SeekSkipPolicy.forward(
                            positionMs, durationMs,
                        ),
                    )
                },
                enabled = durationMs > 0,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Forward10,
                    contentDescription = stringResource(
                        R.string.now_playing_skip_forward_10,
                    ),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(24.dp),
                )
            }
        }

        }
        // Buffering announcement (v4.36): always composed
        // so TalkBack reliably speaks the change; empty
        // (invisible) whenever playback is not buffering.
        LiveStatusText(
            text = if (PlayIntentPolicy.isBuffering(
                    playbackState,
                )
            ) {
                stringResource(R.string.playback_buffering)
            } else {
                ""
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
        )
        // Clear 18dp between transport and secondary rows
        // (v3.56): the secondary row can never touch the big
        // Pause button or the navigation bar again.
        Spacer(
            modifier = Modifier.height(
                ResponsiveLayout.TRANSPORT_SECONDARY_GAP_DP.dp,
            ),
        )

        // Shuffle / repeat (off -> all -> one) / favourite / sleep timer.
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SecondaryToggleButton(
                active = shuffleEnabled,
                onClick = onToggleShuffle,
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = Icons.Filled.Shuffle,
                    contentDescription = stringResource(R.string.now_playing_shuffle),
                    tint = if (shuffleEnabled) MaterialTheme.colorScheme.onPrimary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                        .copy(alpha = 0.8f),
                    modifier = Modifier.size(
                        ResponsiveLayout.SECONDARY_ICON_DP.dp,
                    ),
                )
            }
            SecondaryToggleButton(
                active = repeatMode != Player.REPEAT_MODE_OFF,
                onClick = onToggleRepeatAll,
                modifier = Modifier.weight(1f),
                stateLabel = stringResource(
                    when (repeatMode) {
                        Player.REPEAT_MODE_ONE ->
                            R.string.a11y_repeat_one_next_off
                        Player.REPEAT_MODE_ALL ->
                            R.string.a11y_repeat_all_next_one
                        else -> R.string.a11y_repeat_off_next_all
                    },
                ),
            ) {
                Icon(
                    imageVector = if (repeatMode == Player.REPEAT_MODE_ONE) {
                        Icons.Filled.RepeatOne
                    } else {
                        Icons.Filled.Repeat
                    },
                    contentDescription = when (repeatMode) {
                        Player.REPEAT_MODE_ONE ->
                            stringResource(R.string.now_playing_repeat_one)
                        Player.REPEAT_MODE_ALL ->
                            stringResource(R.string.now_playing_repeat_all)
                        else -> stringResource(R.string.now_playing_repeat_off)
                    },
                    tint = if (repeatMode != Player.REPEAT_MODE_OFF) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                            .copy(alpha = 0.8f)
                    },
                    modifier = Modifier.size(
                        ResponsiveLayout.SECONDARY_ICON_DP.dp,
                    ),
                )
            }
            SecondaryToggleButton(
                active = song.isFavourite,
                onClick = { onToggleFavourite(song) },
                modifier = Modifier.weight(1f),
                stateLabel = stringResource(
                    if (song.isFavourite) {
                        R.string.a11y_favourite_on_remove
                    } else {
                        R.string.a11y_favourite_off_add
                    },
                ),
            ) {
                Icon(
                    imageVector = if (song.isFavourite) Icons.Filled.Favorite
                    else Icons.Filled.FavoriteBorder,
                    contentDescription = stringResource(
                        if (song.isFavourite) R.string.content_favourite
                        else R.string.content_not_favourite,
                    ),
                    tint = if (song.isFavourite) MaterialTheme.colorScheme.onPrimary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                        .copy(alpha = 0.8f),
                    modifier = Modifier.size(
                        ResponsiveLayout.SECONDARY_ICON_DP.dp,
                    ),
                )
            }
            SecondaryToggleButton(
                active = sleepTimerMinutes != null || sleepEndOfTrack,
                onClick = { showSleepTimer = !showSleepTimer },
                modifier = Modifier.weight(1f),
                // v4.26: TalkBack hears what the sleep
                // toggle is set to, not only on/off.
                // Sleep label truth (v4.50 Enh2):
                // end-of-track names itself even
                // while the watcher publishes the
                // track's remaining time; duration
                // and combined keep their countdown.
                stateLabel = when (
                    SleepLabelPolicy.kind(
                        endOfTrack = sleepEndOfTrack,
                        remainingMs = sleepRemainingMs,
                        finishTrack = sleepFinishTrack,
                        timerMinutes = sleepTimerMinutes,
                    )
                ) {
                    SleepLabelPolicy.Kind.END_OF_TRACK ->
                        stringResource(
                            R.string
                                .v450c_sleep_end_of_track_label,
                        )
                    SleepLabelPolicy.Kind.COMBINED ->
                        stringResource(
                            R.string.sleep_combined_label,
                            formatDurationMillis(
                                sleepRemainingMs
                                    ?: (sleepTimerMinutes
                                        ?: 0) * 60_000L,
                            ),
                        )
                    SleepLabelPolicy.Kind.DURATION ->
                        stringResource(
                            R.string.sleep_in,
                            formatDurationMillis(
                                sleepRemainingMs
                                    ?: (sleepTimerMinutes
                                        ?: 0) * 60_000L,
                            ),
                        )
                    SleepLabelPolicy.Kind.NONE -> null
                },
            ) {
                Icon(
                    imageVector = Icons.Filled.Bedtime,
                    contentDescription = stringResource(R.string.content_sleep_timer),
                    tint = if (sleepTimerMinutes != null ||
                        sleepEndOfTrack
                    ) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                            .copy(alpha = 0.8f)
                    },
                    modifier = Modifier.size(
                        ResponsiveLayout.SECONDARY_ICON_DP.dp,
                    ),
                )
            }
        }

        // Lyrics for the playing track (synced highlight, timing
        // profiles, plain fallback) — a full-width labelled button,
        // easy to hit and to find with a screen reader.
        androidx.compose.material3.TextButton(
            onClick = onShowLyrics,
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .heightIn(min = 48.dp),
        ) {
            Text(
                text = stringResource(R.string.lyrics_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        // Audio FX row (v3.67): the 8D Bass toggle chip sits
        // beside the Audio FX button, below the transport and
        // the four secondary buttons, so at 360dp nothing
        // overlaps and no button shrinks — chip + button are
        // ~230dp together inside the 312dp content width, and
        // the row wraps instead of clipping at large font.
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(
                8.dp,
                Alignment.CenterHorizontally,
            ),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val resetA11y = stringResource(
                R.string.audio_original_reset_a11y,
            )
            FilterChip(
                selected = surround8dEnabled,
                onClick = { onSetSurround8d(!surround8dEnabled) },
                label = {
                    Text(stringResource(R.string.surround_8d_title))
                },
                modifier = Modifier.heightIn(min = 48.dp),
            )
            // v4.33 speed chip truth: the label names the
            // section whose speed this is, TalkBack hears
            // section + speed + action, and an unknown
            // category disables the chip (reason below)
            // instead of silently cycling a guessed section.
            val speedCategory =
                ContentCategory.parseStrict(song.category)
            val speedChipLabel = if (speedCategory != null) {
                stringResource(
                    R.string.now_playing_speed_chip_a11y,
                    stringResource(speedCategory.labelRes),
                    formatSpeedLabel(categorySpeed),
                )
            } else {
                stringResource(
                    R.string.now_playing_speed_unknown_category,
                )
            }
            FilterChip(
                selected = categorySpeed != 1f,
                onClick = onCycleCategorySpeed,
                enabled = speedCategory != null,
                label = {
                    Text(
                        stringResource(
                            R.string.now_playing_speed_chip,
                            formatSpeedLabel(categorySpeed),
                        ),
                    )
                },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .semantics {
                        contentDescription = speedChipLabel
                    },
            )
            if (surround8dEnabled || categorySpeed != 1f) {
                FilterChip(
                    selected = false,
                    onClick = onResetOriginalSound,
                    label = {
                        Text(
                            stringResource(
                                R.string.audio_original_reset,
                            ),
                        )
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics {
                            contentDescription = resetA11y
                        },
                )
            }
            androidx.compose.material3.TextButton(
                onClick = { showSkipBoost = true },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    text = stringResource(R.string.v359_audio_fx),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        if (ContentCategory.parseStrict(song.category) == null) {
            Text(
                text = stringResource(
                    R.string.now_playing_speed_unknown_category,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (surround8dEnabled) {
            Text(
                text = stringResource(
                    R.string.surround_8d_headphone_note,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (showSkipBoost) {
            SkipBoostDialog(
                song = song,
                positionMs = positionMs,
                surround8dEnabled = surround8dEnabled,
                onSetSurround8d = onSetSurround8d,
            ) {
                showSkipBoost = false
            }
        }
        if (showSongInfo) {
            SongInfoSheet(
                song = song,
                isAiDownload = AiTagPolicy.isAiDownload(
                    song, aiTaggedKeys,
                ),
                onGoToArtist = { target ->
                    showSongInfo = false
                    onGoToArtist(target)
                },
                onDismiss = { showSongInfo = false },
            )
        }

        // Bookmarks / chapters / notes + A-B repeat (v2.79): seeks
        // and loops stay inside this track and section only.
        key(song.id) {
        BookmarksPanel(
            trackId = song.id,
            bookmarks = bookmarks,
            positionMs = positionMs,
            durationMs = durationMs,
            abLoop = abLoop,
            pendingLoopStartMs = pendingLoopStartMs,
            onAddBookmark = onAddBookmark,
            onUpdateBookmark = onUpdateBookmark,
            onDeleteBookmark = onDeleteBookmark,
            onJumpToBookmark = onJumpToBookmark,
            onLoopBookmark = onLoopBookmark,
            onPreviousChapter = onPreviousChapter,
            onNextChapter = onNextChapter,
            onSetLoopPointA = onSetLoopPointA,
            onSetLoopPointB = onSetLoopPointB,
            onClearLoop = onClearLoop,
        )
        }

        // Sleep timer choices: pause playback after 15 / 30 / 60 minutes.
        // FlowRow (v2.66): chips wrap to a second line at large font
        // or in landscape instead of clipping off the edge.
        if (showSleepTimer) {
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(
                    8.dp,
                    Alignment.CenterHorizontally,
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.sleep_label),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                listOf(15, 30, 45, 60).forEach { minutes ->
                    FilterChip(
                        selected = sleepTimerMinutes == minutes,
                        onClick = { onSetSleepTimer(minutes) },
                        label = { Text(stringResource(R.string.sleep_minutes, minutes)) },
                    )
                }
                // +10 min (v4.34): only while a duration
                // timer is armed — remaining + 10, capped;
                // end-of-track mode has no fixed remainder.
                if (sleepTimerMinutes != null && !sleepEndOfTrack &&
                    (sleepRemainingMs == null ||
                        sleepRemainingMs < 1440L * 60_000L)
                ) {
                    FilterChip(
                        selected = false,
                        onClick = onExtendSleepTimer,
                        label = {
                            Text(
                                stringResource(
                                    R.string.sleep_extend_10,
                                ),
                            )
                        },
                    )
                }
                if (sleepTimerMinutes != null && !sleepEndOfTrack) {
                    FilterChip(
                        selected = sleepFinishTrack,
                        onClick = {
                            onSetSleepFinishTrack(!sleepFinishTrack)
                        },
                        label = {
                            Text(
                                stringResource(
                                    R.string.sleep_finish_track,
                                ),
                            )
                        },
                    )
                }
                FilterChip(
                    selected = sleepEndOfTrack,
                    onClick = { onSleepEndOfTrack() },
                    label = { Text(stringResource(R.string.sleep_end_of_track)) },
                )
                FilterChip(
                    selected = sleepTimerMinutes == null && !sleepEndOfTrack,
                    onClick = { onSetSleepTimer(null) },
                    label = { Text(stringResource(R.string.library_cancel)) },
                )
            }
        }

        if (showSleepTimer) {
            var customMinutes by rememberSaveable {
                mutableStateOf("")
            }
            val customValid =
                SleepTimerPolicy.validCustomMinutes(customMinutes)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(
                    8.dp,
                    Alignment.CenterHorizontally,
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.material3.OutlinedTextField(
                    value = customMinutes,
                    onValueChange = {
                        customMinutes = it.filter { c ->
                            c.isDigit() ||
                                c in '۰'..'۹' || c in '٠'..'٩'
                        }.take(4)
                    },
                    isError = customMinutes.isNotEmpty() &&
                        customValid == null,
                    supportingText = {
                        if (customMinutes.isNotEmpty() &&
                            customValid == null
                        ) {
                            Text(
                                stringResource(
                                    R.string.sleep_custom_invalid,
                                ),
                            )
                        }
                    },
                    label = { Text(stringResource(R.string.sleep_custom_min)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                    ),
                    modifier = Modifier.weight(1f),
                )
                androidx.compose.material3.Button(
                    onClick = {
                        customValid?.let { onSetSleepTimer(it) }
                    },
                    enabled = customValid != null,
                ) { Text(stringResource(R.string.sleep_set)) }
            }
        }

        if (showSleepTimer) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.sleep_fade_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            // Sleep dim opt-in (v4.35), default off: the
            // window dims after 30s untouched while a
            // timer is armed; any touch brings it back.
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
            ) {
                FilterChip(
                    selected = sleepDimEnabled,
                    onClick = { onSetSleepDim(!sleepDimEnabled) },
                    label = {
                        Text(
                            stringResource(R.string.sleep_dim_label),
                        )
                    },
                )
            }
            Text(
                text = stringResource(R.string.sleep_dim_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        val sleepLineKind = SleepLabelPolicy.kind(
            endOfTrack = sleepEndOfTrack,
            remainingMs = sleepRemainingMs,
            finishTrack = sleepFinishTrack,
        )
        if (sleepLineKind != SleepLabelPolicy.Kind.NONE) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = when (sleepLineKind) {
                    SleepLabelPolicy.Kind.END_OF_TRACK ->
                        stringResource(
                            R.string
                                .v450c_sleep_end_of_track_label,
                        )
                    SleepLabelPolicy.Kind.COMBINED ->
                        stringResource(
                            R.string.sleep_combined_label,
                            formatDurationMillis(
                                sleepRemainingMs ?: 0L,
                            ),
                        )
                    else -> stringResource(
                        R.string.sleep_in,
                        formatDurationMillis(
                            sleepRemainingMs ?: 0L,
                        ),
                    )
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Up next (the lazy queue keeps going on its own).
        // Shown while a queue sync is still running even if
        // nothing is upcoming yet, so the updating line is
        // never hidden behind an empty list (v3.76).
        val upcoming = queue.drop(currentIndex + 1)
        // v4.43: also shown when the last upcoming row was
        // just removed, so its announcement + Undo never
        // vanish with the empty list.
        if (upcoming.isNotEmpty() || queueUpdating ||
            queueRemovedAnnouncement != null
        ) {
            Text(
                text = stringResource(R.string.now_playing_up_next),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            // Up Next search (v3.78), under the header:
            // display filter only. Each shown row keeps its
            // real queue index (QueueSearchPolicy), so tap,
            // arrows and remove act on the true position;
            // the queue, remaining time, save and clear all
            // still use the full upcoming list, and nothing
            // outside this queue is ever pulled in, so
            // sections never mix through search.
            val queueSearchActive =
                QueueSearchPolicy.isActive(queueSearchQuery)
            val displayRows = QueueSearchPolicy.displayRows(
                upcoming = upcoming,
                currentIndex = currentIndex,
                query = queueSearchQuery,
            ) { track ->
                listOf(
                    track.title,
                    track.uploader,
                    track.album,
                    track.genre,
                )
            }
            if (upcoming.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                val focusManager = LocalFocusManager.current
                OutlinedTextField(
                    value = queueSearchQuery,
                    onValueChange = { queueSearchQuery = it },
                    label = {
                        Text(
                            stringResource(
                                R.string.queue_search_hint,
                            ),
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Search,
                            contentDescription = null,
                        )
                    },
                    trailingIcon = if (
                        queueSearchQuery.isNotEmpty()
                    ) {
                        {
                            IconButton(
                                onClick = {
                                    queueSearchQuery = ""
                                },
                                modifier = Modifier.size(48.dp),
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
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        imeAction = ImeAction.Search,
                    ),
                    keyboardActions = KeyboardActions(
                        onSearch = { focusManager.clearFocus() },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (queueSearchActive &&
                    displayRows.isNotEmpty()
                ) {
                    // Filtered count against the full
                    // upcoming total, announced politely —
                    // the total never shrinks to the
                    // filtered count.
                    Text(
                        text = stringResource(
                            R.string.queue_search_results,
                            displayRows.size,
                            upcoming.size,
                        ),
                        style =
                            MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                        modifier = Modifier
                            .padding(top = 4.dp)
                            .semantics {
                                liveRegion =
                                    LiveRegionMode.Polite
                            },
                    )
                }
            }
            // Time left in the queue at the current speed
            // (v3.76): current track's remainder plus the
            // upcoming durations, "~" when any duration is
            // unknown, hidden under repeat-one.
            QueueSyncPolicy.remaining(
                currentPositionMs = positionMs,
                currentDurationMs = durationMs,
                upcomingDurationSec =
                    upcoming.map { it.durationSec },
                playbackSpeed = playbackSpeed,
                repeatOne =
                    repeatMode == Player.REPEAT_MODE_ONE,
            )?.let { remaining ->
                Text(
                    text = stringResource(
                        if (remaining.approximate) {
                            R.string.queue_remaining_approx
                        } else {
                            R.string.queue_remaining
                        },
                        formatTotalDuration(remaining.totalSeconds),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color =
                        MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            if (queueUpdating) {
                Text(
                    text = stringResource(R.string.queue_updating),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                )
                Spacer(modifier = Modifier.height(4.dp))
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            if (upcoming.isNotEmpty()) FlowRow(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(
                        if (queueSearchActive) {
                            R.string.queue_search_drag_off
                        } else {
                            R.string.queue_hint
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                )
                androidx.compose.material3.TextButton(
                    onClick = { showSaveQueue = true },
                ) {
                    Icon(
                        imageVector = Icons.Filled.QueueMusic,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.size(4.dp))
                    Text(
                        stringResource(
                            R.string.queue_save_playlist,
                        ),
                    )
                }
                androidx.compose.material3.TextButton(onClick = onAutoDj) {
                    Text(stringResource(R.string.autodj_one_tap))
                }
                androidx.compose.material3.TextButton(
                    onClick = { showClearQueue = true },
                ) {
                    Text(stringResource(R.string.queue_clear))
                }
                if (showClearQueue) {
                    val upcomingCount =
                        (queue.size - currentIndex - 1)
                            .coerceAtLeast(0)
                    AlertDialog(
                        onDismissRequest = {
                            showClearQueue = false
                        },
                        title = {
                            Text(
                                stringResource(
                                    R.string.queue_clear,
                                ),
                            )
                        },
                        text = {
                            Text(
                                stringResource(
                                    R.string.queue_clear_confirm,
                                    upcomingCount,
                                ),
                            )
                        },
                        confirmButton = {
                            androidx.compose.material3
                                .TextButton(
                                    onClick = {
                                        showClearQueue = false
                                        val cleared =
                                            onClearUpcoming()
                                        queueEditRefused =
                                            !cleared
                                        if (cleared) {
                                            queueMovedAnnouncement =
                                                null
                                        }
                                    },
                                ) {
                                    Text(
                                        stringResource(
                                            R.string.queue_clear,
                                        ),
                                    )
                                }
                        },
                        dismissButton = {
                            androidx.compose.material3
                                .TextButton(
                                    onClick = {
                                        showClearQueue = false
                                    },
                                ) {
                                    Text(
                                        stringResource(
                                            R.string.queue_history_cancel,
                                        ),
                                    )
                                }
                        },
                    )
                }
            }
            // Duplicate prune (v4.35): only later copies in
            // Up Next leave; the playing song, the history
            // and the first upcoming copy always stay, and
            // saved playlists/files are never touched. The
            // confirm states the exact count first.
            val duplicatePruneCount = remember(
                queue, currentIndex,
            ) {
                QueueDuplicatePlanner.pruneCount(
                    queue.map { it.id }, currentIndex,
                )
            }
            if (duplicatePruneCount > 0) {
                androidx.compose.material3.TextButton(
                    onClick = { showPruneDuplicates = true },
                ) {
                    Text(
                        stringResource(
                            R.string.queue_remove_duplicates,
                        ),
                    )
                }
            }
            if (showPruneDuplicates) {
                AlertDialog(
                    onDismissRequest = {
                        showPruneDuplicates = false
                    },
                    title = {
                        Text(
                            stringResource(
                                R.string
                                    .queue_remove_duplicates,
                            ),
                        )
                    },
                    text = {
                        Text(
                            stringResource(
                                R.string
                                    .queue_remove_duplicates_confirm,
                                duplicatePruneCount,
                            ),
                        )
                    },
                    confirmButton = {
                        androidx.compose.material3.TextButton(
                            onClick = {
                                showPruneDuplicates = false
                                val removed =
                                    onPruneQueueDuplicates()
                                queueEditRefused =
                                    removed <
                                        duplicatePruneCount
                                if (removed > 0) {
                                    queueMovedAnnouncement =
                                        null
                                }
                            },
                        ) {
                            Text(
                                stringResource(
                                    R.string
                                        .queue_remove_duplicates,
                                ),
                            )
                        }
                    },
                    dismissButton = {
                        androidx.compose.material3.TextButton(
                            onClick = {
                                showPruneDuplicates = false
                            },
                        ) {
                            Text(
                                stringResource(
                                    R.string
                                        .queue_history_cancel,
                                ),
                            )
                        }
                    },
                )
            }
            if (queueEditRefused) {
                Text(
                    text = stringResource(
                        R.string.queue_edit_refused,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .padding(bottom = 8.dp)
                        .semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                )
            }
            playlistMessage?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(bottom = 8.dp)
                        .semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                )
            }
            queueMovedAnnouncement?.let { announcement ->
                Text(
                    text = stringResource(
                        R.string.queue_moved_position,
                        // v4.29: bidi-isolated user title.
                        LibrarySearchText.bidiIsolate(
                            announcement.title,
                        ),
                        announcement.position,
                        announcement.total,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(bottom = 8.dp)
                        .semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                )
            }
            queueRemovedAnnouncement?.let { announcement ->
                // v4.43: "X removed, N left" in a polite live
                // region, Undo beside it (48dp, wraps under
                // the text at 360dp instead of squeezing).
                // After a successful undo the restored line
                // replaces it and Undo is gone; a refused
                // undo shows the refused line and clears
                // this, never a false "back" claim.
                FlowRow(
                    horizontalArrangement =
                    Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(bottom = 8.dp),
                ) {
                    Text(
                        text = if (announcement.restored) {
                            stringResource(
                                R.string
                                    .queue_restored_announcement,
                                LibrarySearchText.bidiIsolate(
                                    announcement.song.title,
                                ),
                            )
                        } else {
                            stringResource(
                                R.string
                                    .queue_removed_announcement,
                                LibrarySearchText.bidiIsolate(
                                    announcement.song.title,
                                ),
                                announcement.snapshot
                                    .remainingUpcoming,
                            )
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .align(Alignment.CenterVertically)
                            .semantics {
                                liveRegion = LiveRegionMode.Polite
                            },
                    )
                    if (!announcement.restored) {
                        val undoLabel = stringResource(
                            R.string.queue_remove_undo_named,
                            LibrarySearchText.bidiIsolate(
                                announcement.song.title,
                            ),
                        )
                        androidx.compose.material3.TextButton(
                            onClick = {
                                val restored =
                                    onRestoreQueueItem(
                                        announcement.song,
                                        announcement.snapshot,
                                    )
                                queueEditRefused = !restored
                                queueRemovedAnnouncement =
                                    if (restored) {
                                        announcement.copy(
                                            restored = true,
                                        )
                                    } else {
                                        null
                                    }
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics {
                                    contentDescription = undoLabel
                                },
                        ) {
                            Text(
                                stringResource(
                                    R.string.queue_remove_undo,
                                ),
                            )
                        }
                    }
                }
            }
            if (showSaveQueue) {
                // The songs that would be saved: current plus
                // upcoming, in order, repeats once
                // (QueuePlaylistPlanner). Recomputed at open
                // time from the live queue, so what the dialog
                // counts is what gets saved.
                val saveIds = QueuePlaylistPlanner.songIds(
                    queue.map { it.id }, currentIndex,
                )
                val byId = queue.associateBy { it.id }
                val saveSongs = saveIds.mapNotNull { byId[it] }
                AlertDialog(
                    onDismissRequest = { showSaveQueue = false },
                    title = {
                        Text(
                            stringResource(
                                R.string.queue_save_playlist,
                            ),
                        )
                    },
                    text = {
                        Column(
                            modifier = Modifier.verticalScroll(
                                rememberScrollState(),
                            ),
                        ) {
                            Text(
                                stringResource(
                                    R.string.queue_save_body,
                                    saveSongs.size,
                                ),
                                style = MaterialTheme
                                    .typography.bodyMedium,
                            )
                            Spacer(
                                modifier = Modifier.height(12.dp),
                            )
                            androidx.compose.material3
                                .OutlinedTextField(
                                    value = newPlaylistName,
                                    onValueChange = {
                                        newPlaylistName = it
                                    },
                                    label = {
                                        Text(
                                            stringResource(
                                                R.string
                                                    .library_new_library_name_hint,
                                            ),
                                        )
                                    },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            if (libraries.isNotEmpty()) {
                                Spacer(
                                    modifier = Modifier.height(12.dp),
                                )
                                Text(
                                    stringResource(
                                        R.string
                                            .queue_save_existing,
                                    ),
                                    style = MaterialTheme
                                        .typography.titleSmall,
                                )
                                libraries.forEach { item ->
                                    androidx.compose.material3
                                        .TextButton(
                                            onClick = {
                                                showSaveQueue = false
                                                onAddQueueToPlaylist(
                                                    item.library.id,
                                                    saveSongs,
                                                )
                                            },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = 48.dp),
                                        ) {
                                            Text(
                                                text = stringResource(
                                                    R.string
                                                        .queue_save_to,
                                                    item.library.name,
                                                    item.songCount,
                                                ),
                                                modifier = Modifier
                                                    .fillMaxWidth(),
                                            )
                                        }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        androidx.compose.material3.TextButton(
                            onClick = {
                                showSaveQueue = false
                                onSaveQueueAsNewPlaylist(
                                    newPlaylistName.trim(),
                                    saveSongs,
                                )
                                newPlaylistName = ""
                            },
                            enabled = newPlaylistName.isNotBlank() &&
                                saveSongs.isNotEmpty(),
                        ) {
                            Text(
                                stringResource(
                                    R.string.queue_save_new,
                                ),
                            )
                        }
                    },
                    dismissButton = {
                        androidx.compose.material3.TextButton(
                            onClick = { showSaveQueue = false },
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
            // Drag-to-reorder (v2.21): drag the handle on the right of
            // a row; each swap goes through onMoveQueueItem, the same
            // path as the arrows, which stay for accessibility (and
            // the handle itself offers Move up/down custom actions).
            // While Up Next search is active the drag gesture is
            // off (v3.78, QueueSearchPolicy.dragEnabled): hidden
            // neighbours would be swapped past unseen. Arrows and
            // the handle's custom actions keep moving by real
            // queue index, and the move announcement still counts
            // the full upcoming total, never the filtered count.
            // Only Up Next rows move — queueDragStep clamps the drag
            // to after the playing track, so the current song, the
            // played history and the Songs/Naat/Qawwali section of
            // the queue are never disturbed. Holding the dragged
            // row at the top/bottom edge auto-scrolls the list
            // (v2.26), so a long queue reorders past the visible
            // rows without letting go.
            var draggingQueueIndex by remember { mutableStateOf<Int?>(null) }
            // Where the drag started, so dropping the row in a
            // new place can confirm with a haptic tick (v3.72;
            // drag start and each swap already ticked, the
            // drop itself was silent).
            var dragStartQueueIndex by remember {
                mutableStateOf<Int?>(null)
            }
            // Last haptic tick this drag (start or swap), so
            // a drop landing within the duplicate window of
            // the final swap does not buzz twice (v3.74,
            // QueueDropTickPolicy).
            var lastQueueTickAtMs by remember {
                mutableStateOf<Long?>(null)
            }
            val queueListState = rememberLazyListState()
            var dragOffsetY by remember { mutableFloatStateOf(0f) }
            var queueRowHeightsPx by remember { mutableStateOf<Map<Int, Int>>(emptyMap()) }
            // Dragged row's height captured at drag
            // start (v4.53 Extra): the index-keyed
            // map above would hand back a
            // neighbour's height after the first
            // swap. Cleared with every drag end.
            var capturedDragRowHeightPx by remember {
                mutableStateOf<Int?>(null)
            }
            val haptics = LocalHapticFeedback.current
            // Latest values for the drag gesture, whose pointerInput
            // must not restart (and cancel the drag) when the queue
            // reorders underneath the finger.
            val latestCurrentIndex by rememberUpdatedState(currentIndex)
            val latestUpcomingSize by rememberUpdatedState(upcoming.size)
            val latestOnMoveQueueItem by rememberUpdatedState(onMoveQueueItem)
            val latestDisplayRows by
                rememberUpdatedState(displayRows)
            val latestQueueSearchActive by
                rememberUpdatedState(queueSearchActive)
            // A search starting mid-drag (or left over from
            // before it) ends the drag where it stands: the
            // swaps already applied stay, nothing new moves
            // past hidden rows.
            LaunchedEffect(queueSearchActive) {
                if (queueSearchActive &&
                    draggingQueueIndex != null
                ) {
                    draggingQueueIndex = null
                    dragStartQueueIndex = null
                    lastQueueTickAtMs = null
                    capturedDragRowHeightPx = null
                    dragOffsetY = 0f
                }
            }
            // Latest queue for the drop announcement's title:
            // the drag gesture outlives recompositions, so the
            // row's own song would be stale by drop time.
            val latestQueue by rememberUpdatedState(queue)
            // Announce a finished drag once, at its final
            // position (v3.76) — never per swap, which would
            // spam the live region. Start == end (dragged
            // away and back, or refused throughout) announces
            // nothing through the policy. A cancelled drag
            // keeps the swaps already applied, so it
            // announces the same final position.
            fun announceDragDrop() {
                val start = dragStartQueueIndex ?: return
                val end = draggingQueueIndex ?: return
                val title = latestQueue.getOrNull(end)?.title
                if (title == null) {
                    queueMovedAnnouncement = null
                    return
                }
                announceQueueMove(
                    title = title,
                    success = true,
                    fromQueueIndex = start,
                    toQueueIndex = end,
                    moveCurrentIndex = latestCurrentIndex,
                    moveUpcomingSize = latestUpcomingSize,
                )
            }
            // Stable row identity across reorders (occurrence number
            // keeps duplicate queue entries unique), so neighbours
            // animate into the vacated slot instead of jumping.
            // Keyed by real queue index over the full upcoming
            // list (v3.78), so a row keeps its identity whether
            // search shows it among all rows or among matches.
            // Upcoming duplicate counts for the (xN) badge
            // (v4.35): Up Next only — a repeat in the
            // history or the playing song never badges.
            val upcomingDuplicateCounts = remember(
                queue, currentIndex,
            ) {
                QueueDuplicatePlanner.duplicateCounts(
                    queue.map { it.id }, currentIndex,
                )
            }
            val upcomingKeyByQueueIndex =
                remember(upcoming, currentIndex) {
                    val seen = mutableMapOf<Long, Int>()
                    upcoming.mapIndexed { offset, track ->
                        val occurrence = seen[track.id] ?: 0
                        seen[track.id] = occurrence + 1
                        (currentIndex + 1 + offset) to
                            (track.id to occurrence)
                    }.toMap()
                }
            // Edge auto-scroll (v2.26): while a row is held in the
            // top/bottom edge zone, scroll the list under the
            // finger a little each frame. The amount actually
            // scrolled is added to the drag offset and run through
            // queueDragStep, so the row stays under the finger and
            // swaps exactly as if the finger had moved — same
            // clamp after the playing track, same onMoveQueueItem
            // path as the arrows and TalkBack custom actions. At
            // either end of the queue scrollBy consumes nothing
            // and the drag simply rests there. Keyed on "is
            // dragging" only, so index changes mid-drag never
            // restart the loop; dropping the row cancels it.
            val queueDensity = LocalDensity.current
            val autoScrollEdgePx = with(queueDensity) { 80.dp.toPx() }
            val autoScrollMaxSpeedPx = with(queueDensity) { 8.dp.toPx() }
            LaunchedEffect(draggingQueueIndex != null) {
                if (draggingQueueIndex == null) return@LaunchedEffect
                while (true) {
                    withFrameNanos { }
                    val dragging = draggingQueueIndex ?: break
                    if (latestQueueSearchActive ||
                        dragging !in (latestCurrentIndex + 1)..
                        (latestCurrentIndex + latestUpcomingSize)
                    ) {
                        // The playing track moved under the drag
                        // (track ended, queue cleared): drop the
                        // row where it is instead of scrolling a
                        // track that is no longer Up Next.
                        draggingQueueIndex = null
                        dragStartQueueIndex = null
                        lastQueueTickAtMs = null
                        capturedDragRowHeightPx = null
                        dragOffsetY = 0f
                        break
                    }
                    // Captured height (v4.53 Extra),
                    // never the neighbour now sitting
                    // at the dragged index.
                    val draggedRowHeightPx =
                        QueueDragHeightPolicy.heightFor(
                            capturedDragRowHeightPx,
                            queueRowHeightsPx[dragging],
                        ) ?: continue
                    capturedDragRowHeightPx =
                        QueueDragHeightPolicy.capture(
                            capturedDragRowHeightPx,
                            draggedRowHeightPx,
                        )
                    val layout = queueListState.layoutInfo
                    // Display position of the dragged row,
                    // found by its real queue index (v3.78)
                    // rather than assuming display and queue
                    // positions are the same number.
                    val displayIndex = latestDisplayRows
                        .indexOfFirst {
                            it.queueIndex == dragging
                        }
                    if (displayIndex < 0) continue
                    val item = layout.visibleItemsInfo.firstOrNull {
                        it.index == displayIndex
                    } ?: continue
                    val centreY =
                        item.offset + item.size / 2f + dragOffsetY
                    val speed = queueAutoScrollSpeedPxPerFrame(
                        draggedCentreYPx = centreY,
                        viewportStartPx = layout.viewportStartOffset,
                        viewportEndPx = layout.viewportEndOffset,
                        edgeZonePx = autoScrollEdgePx,
                        maxSpeedPxPerFrame = autoScrollMaxSpeedPx,
                    )
                    if (speed == 0f) continue
                    val scrolled = queueListState.scrollBy(speed)
                    if (scrolled == 0f) continue
                    val step = queueDragStep(
                        draggingIndex = dragging,
                        offsetPx = dragOffsetY + scrolled,
                        rowHeightPx = draggedRowHeightPx,
                        firstMovableIndex = latestCurrentIndex + 1,
                        lastMovableIndex =
                            latestCurrentIndex + latestUpcomingSize,
                    )
                    // Honest drag (v3.75): index and tick
                    // advance only for moves that really
                    // happened; a refused edit leaves the
                    // row where the queue still has it.
                    var applied = 0
                    for ((from, to) in step.moves) {
                        if (!latestOnMoveQueueItem(from, to)) break
                        applied++
                    }
                    if (applied > 0) {
                        haptics.performHapticFeedback(
                            HapticFeedbackType.TextHandleMove,
                        )
                        lastQueueTickAtMs =
                            android.os.SystemClock.elapsedRealtime()
                        draggingQueueIndex =
                            step.moves[applied - 1].second
                    }
                    if (applied < step.moves.size) {
                        queueEditRefused = true
                        dragOffsetY = 0f
                    } else {
                        draggingQueueIndex = step.newIndex
                        dragOffsetY = step.remainingOffsetPx
                    }
                }
            }
            val edgeFadeColor = MaterialTheme.colorScheme.primary
            LazyColumn(
                state = queueListState,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .drawWithContent {
                        drawContent()
                        // While dragging, tint the edge the list
                        // can still auto-scroll towards.
                        if (draggingQueueIndex != null) {
                            val fadePx = autoScrollEdgePx / 2f
                            if (queueListState.canScrollBackward) {
                                drawRect(
                                    brush = Brush.verticalGradient(
                                        colors = listOf(
                                            edgeFadeColor
                                                .copy(alpha = 0.20f),
                                            Color.Transparent,
                                        ),
                                        startY = 0f,
                                        endY = fadePx,
                                    ),
                                    size = Size(size.width, fadePx),
                                )
                            }
                            if (queueListState.canScrollForward) {
                                drawRect(
                                    brush = Brush.verticalGradient(
                                        colors = listOf(
                                            Color.Transparent,
                                            edgeFadeColor
                                                .copy(alpha = 0.20f),
                                        ),
                                        startY = size.height - fadePx,
                                        endY = size.height,
                                    ),
                                    topLeft = Offset(
                                        0f, size.height - fadePx,
                                    ),
                                    size = Size(size.width, fadePx),
                                )
                            }
                        }
                    },
                // The list must not scroll away under a drag;
                // only the edge auto-scroll above moves it.
                userScrollEnabled = draggingQueueIndex == null,
            ) {
                if (queueSearchActive && displayRows.isEmpty()) {
                    // Clear no-results state (v3.78): the
                    // queue is unchanged and still holds
                    // every upcoming track — only the
                    // display filter found nothing.
                    item(key = "queue-search-no-results") {
                        Text(
                            text = stringResource(
                                R.string
                                    .queue_search_no_results,
                                queueSearchQuery.trim(),
                                upcoming.size,
                            ),
                            style = MaterialTheme
                                .typography.bodyMedium,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 16.dp)
                                .semantics {
                                    liveRegion =
                                        LiveRegionMode.Polite
                                },
                        )
                    }
                }
                itemsIndexed(
                    displayRows,
                    key = { _, row ->
                        upcomingKeyByQueueIndex[row.queueIndex]
                            ?: row.queueIndex
                    },
                ) { _, row ->
                    // Real whole-queue index (v3.78): tap,
                    // arrows, remove and drag all act on
                    // this, never on the row's position
                    // among search results.
                    val queueIndex = row.queueIndex
                    val nextSong = row.item
                    val canMoveUp = QueueSearchPolicy
                        .canMoveUp(queueIndex, currentIndex)
                    val canMoveDown = QueueSearchPolicy
                        .canMoveDown(
                            queueIndex,
                            currentIndex,
                            upcoming.size,
                        )
                    val isDragging = draggingQueueIndex == queueIndex
                    val latestQueueIndex by
                        rememberUpdatedState(queueIndex)
                    // v4.29: bidi-isolated user titles in
                    // every queue TalkBack sentence.
                    val isolatedTitle =
                        LibrarySearchText.bidiIsolate(
                            nextSong.title,
                        )
                    val moveUpLabel =
                        stringResource(
                            R.string.queue_move_up, isolatedTitle,
                        )
                    val moveDownLabel =
                        stringResource(
                            R.string.queue_move_down, isolatedTitle,
                        )
                    val dragLabel =
                        stringResource(
                            R.string.queue_drag_handle,
                            isolatedTitle,
                        )
                    val moveToNextLabel = stringResource(
                        R.string.queue_move_to_next_named,
                        isolatedTitle,
                    )
                    val canMoveToNext = QueueMoveToNextPolicy
                        .canMoveToNext(
                            queueIndex, currentIndex,
                            queue.size,
                        )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onSizeChanged { if (queueRowHeightsPx[queueIndex] != it.height) queueRowHeightsPx = queueRowHeightsPx + (queueIndex to it.height) }
                            .then(
                                if (isDragging) {
                                    Modifier
                                        .zIndex(1f)
                                        .graphicsLayer {
                                            translationY = dragOffsetY
                                            scaleX = 1.02f
                                            scaleY = 1.02f
                                            shadowElevation = 16f
                                            shape = RoundedCornerShape(12.dp)
                                        }
                                        .background(
                                            MaterialTheme.colorScheme.surfaceVariant,
                                            RoundedCornerShape(12.dp),
                                        )
                                } else {
                                    Modifier.animateItem()
                                },
                            ),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            SongRow(
                                song = nextSong,
                                isCurrent = false,
                                showDelete = false,
                                onTap = {
                                    queueEditRefused =
                                        !onQueueTap(queueIndex)
                                },
                                onToggleFavourite = { onToggleFavourite(nextSong) },
                                onDelete = { },
                                // Same AiTagPolicy answer as
                                // Library/header/mini (v4.36),
                                // not only the durable column.
                                isAiDownload = AiTagPolicy
                                    .isAiDownload(
                                        nextSong, aiTaggedKeys,
                                    ),
                                // Mixed queue identity
                                // (v4.50 Core 10): an
                                // intentional mixed
                                // playlist names each
                                // row's section.
                                showSectionPill =
                                    MixedSectionLabelPolicy
                                        .showSectionPill(
                                            queue.map {
                                                it.category
                                            },
                                        ),
                                onGoToArtist = onGoToArtist,
                                // Queue search highlight
                                // (v4.36): matched letters
                                // painted, text unchanged.
                                searchQuery = queueSearchQuery,
                                // Move-to-next menu (v4.36):
                                // relocate this row to play
                                // next through the same
                                // guarded move as arrows/drag;
                                // disabled while already next.
                                onMoveToNext = {
                                    val target =
                                        QueueMoveToNextPolicy
                                            .targetIndex(
                                                queueIndex,
                                                currentIndex,
                                                queue.size,
                                            )
                                    if (target != null) {
                                        val moved =
                                            onMoveQueueItem(
                                                queueIndex, target,
                                            )
                                        queueEditRefused = !moved
                                        announceQueueMove(
                                            title = nextSong.title,
                                            success = moved,
                                            fromQueueIndex =
                                            queueIndex,
                                            toQueueIndex = target,
                                            moveCurrentIndex =
                                            currentIndex,
                                            moveUpcomingSize =
                                            upcoming.size,
                                        )
                                    }
                                },
                                moveToNextEnabled =
                                QueueMoveToNextPolicy
                                    .canMoveToNext(
                                        queueIndex,
                                        currentIndex,
                                        queue.size,
                                    ),
                            )
                            // 360dp (v4.37): queue actions wrap
                            // to a second line instead of
                            // squeezing off the edge.
                            FlowRow(
                                modifier = Modifier.padding(start = 84.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                IconButton(
                                    onClick = {
                                        val moved = onMoveQueueItem(
                                            queueIndex,
                                            queueIndex - 1,
                                        )
                                        queueEditRefused = !moved
                                        announceQueueMove(
                                            title = nextSong.title,
                                            success = moved,
                                            fromQueueIndex = queueIndex,
                                            toQueueIndex =
                                                queueIndex - 1,
                                            moveCurrentIndex =
                                                currentIndex,
                                            moveUpcomingSize =
                                                upcoming.size,
                                        )
                                    },
                                    enabled = canMoveUp,
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.KeyboardArrowUp,
                                        contentDescription = moveUpLabel,
                                        tint = if (canMoveUp) {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                                .copy(alpha = 0.38f)
                                        },
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        val moved = onMoveQueueItem(
                                            queueIndex,
                                            queueIndex + 1,
                                        )
                                        queueEditRefused = !moved
                                        announceQueueMove(
                                            title = nextSong.title,
                                            success = moved,
                                            fromQueueIndex = queueIndex,
                                            toQueueIndex =
                                                queueIndex + 1,
                                            moveCurrentIndex =
                                                currentIndex,
                                            moveUpcomingSize =
                                                upcoming.size,
                                        )
                                    },
                                    enabled = canMoveDown,
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.KeyboardArrowDown,
                                        contentDescription = moveDownLabel,
                                        tint = if (canMoveDown) {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                                .copy(alpha = 0.38f)
                                        },
                                    )
                                }
                                val removeLabel = stringResource(
                                    R.string.queue_remove_named,
                                    isolatedTitle,
                                )
                                androidx.compose.material3.TextButton(
                                    modifier = Modifier.semantics {
                                        contentDescription =
                                            removeLabel
                                    },
                                    onClick = {
                                        // Snapshot before removal
                                        // (v4.43) so Undo restores
                                        // this exact occurrence at
                                        // this exact index.
                                        val snapshot =
                                            QueueRemoveUndoPolicy
                                                .snapshot(
                                                    queueIds = queue
                                                        .map { it.id },
                                                    currentIndex =
                                                    currentIndex,
                                                    removedIndex =
                                                    queueIndex,
                                                )
                                        val removed =
                                            onRemoveQueueItem(queueIndex)
                                        queueEditRefused = !removed
                                        // Positions shifted: an old
                                        // move announcement would
                                        // now state a wrong total.
                                        if (removed) {
                                            queueMovedAnnouncement = null
                                            queueRemovedAnnouncement =
                                                snapshot?.let {
                                                    QueueRemovedAnnouncement(
                                                        song = nextSong,
                                                        snapshot = it,
                                                    )
                                                }
                                        }
                                    },
                                ) { Text(stringResource(R.string.queue_remove)) }
                                val duplicateCount =
                                    upcomingDuplicateCounts[
                                        nextSong.id
                                    ] ?: 0
                                if (duplicateCount > 1) {
                                    val badgeLabel =
                                        stringResource(
                                            R.string
                                                .queue_duplicate_badge_desc,
                                            duplicateCount,
                                        )
                                    Text(
                                        text = stringResource(
                                            R.string
                                                .queue_duplicate_badge,
                                            duplicateCount,
                                        ),
                                        style = MaterialTheme
                                            .typography.labelMedium,
                                        color = MaterialTheme
                                            .colorScheme.primary,
                                        modifier = Modifier
                                            .background(
                                                MaterialTheme
                                                    .colorScheme
                                                    .secondaryContainer,
                                                RoundedCornerShape(
                                                    50,
                                                ),
                                            )
                                            .padding(
                                                horizontal = 8.dp,
                                                vertical = 2.dp,
                                            )
                                            .semantics {
                                                contentDescription =
                                                    badgeLabel
                                            },
                                    )
                                }
                            }
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(48.dp)
                                .semantics(mergeDescendants = true) {
                                    contentDescription = dragLabel
                                    customActions = buildList {
                                        if (canMoveToNext) {
                                            add(
                                                CustomAccessibilityAction(
                                                    moveToNextLabel,
                                                ) {
                                                    val target =
                                                        currentIndex + 1
                                                    val moved =
                                                        onMoveQueueItem(
                                                            queueIndex,
                                                            target,
                                                        )
                                                    queueEditRefused =
                                                        !moved
                                                    announceQueueMove(
                                                        title =
                                                        nextSong.title,
                                                        success = moved,
                                                        fromQueueIndex =
                                                        queueIndex,
                                                        toQueueIndex =
                                                        target,
                                                        moveCurrentIndex =
                                                        currentIndex,
                                                        moveUpcomingSize =
                                                        upcoming.size,
                                                    )
                                                    moved
                                                },
                                            )
                                        }
                                        if (canMoveUp) {
                                            add(
                                                CustomAccessibilityAction(
                                                    moveUpLabel,
                                                ) {
                                                    val moved =
                                                        onMoveQueueItem(
                                                            queueIndex,
                                                            queueIndex - 1,
                                                        )
                                                    queueEditRefused =
                                                        !moved
                                                    announceQueueMove(
                                                        title =
                                                            nextSong.title,
                                                        success = moved,
                                                        fromQueueIndex =
                                                            queueIndex,
                                                        toQueueIndex =
                                                            queueIndex - 1,
                                                        moveCurrentIndex =
                                                            currentIndex,
                                                        moveUpcomingSize =
                                                            upcoming.size,
                                                    )
                                                    moved
                                                },
                                            )
                                        }
                                        if (canMoveDown) {
                                            add(
                                                CustomAccessibilityAction(
                                                    moveDownLabel,
                                                ) {
                                                    val moved =
                                                        onMoveQueueItem(
                                                            queueIndex,
                                                            queueIndex + 1,
                                                        )
                                                    queueEditRefused =
                                                        !moved
                                                    announceQueueMove(
                                                        title =
                                                            nextSong.title,
                                                        success = moved,
                                                        fromQueueIndex =
                                                            queueIndex,
                                                        toQueueIndex =
                                                            queueIndex + 1,
                                                        moveCurrentIndex =
                                                            currentIndex,
                                                        moveUpcomingSize =
                                                            upcoming.size,
                                                    )
                                                    moved
                                                },
                                            )
                                        }
                                    }
                                }
                                // Drag gesture off while
                                // search hides neighbours
                                // (v3.78); the custom actions
                                // above still move by real
                                // queue index.
                                .then(
                                    if (QueueSearchPolicy
                                            .dragEnabled(
                                                queueSearchQuery,
                                            )
                                    ) {
                                        Modifier.pointerInput(Unit) {
                                    detectVerticalDragGestures(
                                        onDragStart = {
                                            draggingQueueIndex =
                                                latestQueueIndex
                                            dragStartQueueIndex =
                                                draggingQueueIndex
                                            // Capture this
                                            // row's height
                                            // now (v4.53
                                            // Extra); the
                                            // whole drag
                                            // runs on it.
                                            capturedDragRowHeightPx =
                                                QueueDragHeightPolicy
                                                    .capture(
                                                        null,
                                                        queueRowHeightsPx[
                                                            latestQueueIndex
                                                        ],
                                                    )
                                            dragOffsetY = 0f
                                            haptics.performHapticFeedback(
                                                HapticFeedbackType.LongPress,
                                            )
                                            lastQueueTickAtMs =
                                                android.os.SystemClock
                                                    .elapsedRealtime()
                                        },
                                        onDragEnd = {
                                            // Drop confirms a move
                                            // (v3.72) unless the
                                            // final swap ticked
                                            // within the duplicate
                                            // window (v3.74).
                                            if (QueueDropTickPolicy
                                                    .shouldTickOnDrop(
                                                        startIndex =
                                                        dragStartQueueIndex,
                                                        endIndex =
                                                        draggingQueueIndex,
                                                        lastTickAtMs =
                                                        lastQueueTickAtMs,
                                                        nowMs =
                                                        android.os
                                                            .SystemClock
                                                            .elapsedRealtime(),
                                                    )
                                            ) {
                                                haptics
                                                    .performHapticFeedback(
                                                        HapticFeedbackType
                                                            .TextHandleMove,
                                                    )
                                            }
                                            announceDragDrop()
                                            draggingQueueIndex = null
                                            dragStartQueueIndex = null
                                            lastQueueTickAtMs = null
                                            capturedDragRowHeightPx = null
                                            dragOffsetY = 0f
                                        },
                                        onDragCancel = {
                                            announceDragDrop()
                                            draggingQueueIndex = null
                                            dragStartQueueIndex = null
                                            lastQueueTickAtMs = null
                                            capturedDragRowHeightPx = null
                                            dragOffsetY = 0f
                                        },
                                        onVerticalDrag = { change, dragAmount ->
                                            change.consume()
                                            val dragging = draggingQueueIndex
                                                ?: return@detectVerticalDragGestures
                                            // Captured height
                                            // (v4.53 Extra):
                                            // swaps change
                                            // the index, not
                                            // the row.
                                            val rowHeightPx =
                                                QueueDragHeightPolicy
                                                    .heightFor(
                                                        capturedDragRowHeightPx,
                                                        queueRowHeightsPx[
                                                            dragging
                                                        ],
                                                    )
                                                    ?: return@detectVerticalDragGestures
                                            capturedDragRowHeightPx =
                                                QueueDragHeightPolicy
                                                    .capture(
                                                        capturedDragRowHeightPx,
                                                        rowHeightPx,
                                                    )
                                            val step = queueDragStep(
                                                draggingIndex = dragging,
                                                offsetPx = dragOffsetY + dragAmount,
                                                rowHeightPx = rowHeightPx,
                                                firstMovableIndex =
                                                    latestCurrentIndex + 1,
                                                lastMovableIndex =
                                                    latestCurrentIndex +
                                                        latestUpcomingSize,
                                            )
                                            var applied = 0
                                            for ((from, to) in step.moves) {
                                                if (!latestOnMoveQueueItem(
                                                        from, to,
                                                    )
                                                ) {
                                                    break
                                                }
                                                applied++
                                            }
                                            if (applied > 0) {
                                                haptics.performHapticFeedback(
                                                    HapticFeedbackType.TextHandleMove,
                                                )
                                                lastQueueTickAtMs =
                                                    android.os.SystemClock
                                                        .elapsedRealtime()
                                                draggingQueueIndex =
                                                    step.moves[applied - 1]
                                                        .second
                                            }
                                            if (applied < step.moves.size) {
                                                queueEditRefused = true
                                                dragOffsetY = 0f
                                            } else {
                                                draggingQueueIndex =
                                                    step.newIndex
                                                dragOffsetY =
                                                    step.remainingOffsetPx
                                            }
                                        },
                                    )
                                        }
                                    } else {
                                        Modifier
                                    },
                                ),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.DragHandle,
                                contentDescription = null,
                                tint = when {
                                    isDragging ->
                                        MaterialTheme
                                            .colorScheme.primary
                                    queueSearchActive ->
                                        MaterialTheme.colorScheme
                                            .onSurfaceVariant
                                            .copy(alpha = 0.38f)
                                    else ->
                                        MaterialTheme.colorScheme
                                            .onSurfaceVariant
                                },
                            )
                        }
                    }
                }
            }
        }

        // Queue history (v2.88): recently played one-section
        // queues, newest first. Restoring loads the queue
        // paused at the track and position it was left at —
        // it never starts playing by itself. Deleted tracks
        // are skipped and counted on the row. Clearing asks
        // first and removes only this list, never songs or
        // audio files.
        if (queueHistory.isNotEmpty()) {
            var showClearHistory by remember {
                mutableStateOf(false)
            }
            Spacer(modifier = Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(
                        R.string.queue_history_title,
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                androidx.compose.material3.TextButton(
                    onClick = { showClearHistory = true },
                ) {
                    Text(
                        stringResource(
                            R.string.queue_history_clear,
                        ),
                    )
                }
            }
            Text(
                text = stringResource(R.string.queue_history_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                queueHistory.forEach { summary ->
                    Row(
                        verticalAlignment =
                            Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = summary.currentTitle
                                    ?: stringResource(
                                        R.string
                                            .queue_history_all_deleted,
                                    ),
                                style = MaterialTheme.typography
                                    .bodyMedium,
                                color = MaterialTheme.colorScheme
                                    .onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = stringResource(
                                    R.string.queue_history_tracks,
                                    summary.survivingCount,
                                    // Unknown queue section
                                    // named unknown (v4.42),
                                    // never Songs.
                                    stringResource(
                                        ContentCategory
                                            .labelResOrUnknown(
                                                summary.entry
                                                    .category,
                                            ),
                                    ),
                                ),
                                style = MaterialTheme.typography
                                    .bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                            )
                            if (summary.skippedCount > 0) {
                                Text(
                                    text = stringResource(
                                        R.string
                                            .queue_history_skipped,
                                        summary.skippedCount,
                                    ),
                                    style = MaterialTheme
                                        .typography.bodySmall,
                                    color = MaterialTheme
                                        .colorScheme
                                        .onSurfaceVariant,
                                )
                            }
                        }
                        androidx.compose.material3.TextButton(
                            onClick = {
                                onRestoreQueueHistory(
                                    summary.entry,
                                )
                            },
                            enabled = summary.survivingCount > 0,
                        ) {
                            Text(
                                stringResource(
                                    R.string
                                        .queue_history_restore,
                                ),
                            )
                        }
                    }
                }
            }
            if (showClearHistory) {
                AlertDialog(
                    onDismissRequest = {
                        showClearHistory = false
                    },
                    title = {
                        Text(
                            stringResource(
                                R.string
                                    .queue_history_clear_title,
                            ),
                        )
                    },
                    text = {
                        Text(
                            stringResource(
                                R.string
                                    .queue_history_clear_body,
                            ),
                        )
                    },
                    confirmButton = {
                        androidx.compose.material3.TextButton(
                            onClick = {
                                showClearHistory = false
                                onClearQueueHistory()
                            },
                        ) {
                            Text(
                                stringResource(
                                    R.string.queue_history_clear,
                                ),
                            )
                        }
                    },
                    dismissButton = {
                        androidx.compose.material3.TextButton(
                            onClick = {
                                showClearHistory = false
                            },
                        ) {
                            Text(
                                stringResource(
                                    R.string.queue_history_cancel,
                                ),
                            )
                        }
                    },
                )
            }
        }

        // v3.56: clear 16dp above the navigation bar at the
        // end of the scroll content, so the last control is
        // never glued to the bar.
        Spacer(modifier = Modifier.height(16.dp))
    }
    }
}


/** "1", "1.25", "0.5" — no trailing zeros (v4.32). */
internal fun formatSpeedLabel(speed: Float): String =
    if (speed == speed.toInt().toFloat()) {
        speed.toInt().toString()
    } else {
        speed.toString().trimEnd('0').trimEnd('.')
    }
