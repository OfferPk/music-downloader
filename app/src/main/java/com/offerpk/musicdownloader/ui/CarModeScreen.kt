package com.offerpk.musicdownloader.ui

import android.content.Context
import android.media.AudioManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.EffectiveAppLanguage
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.playback.CarControlSizes
import com.offerpk.musicdownloader.playback.CarDashboardState
import com.offerpk.musicdownloader.playback.CarLabels
import com.offerpk.musicdownloader.playback.CarLayoutPolicy
import com.offerpk.musicdownloader.playback.CarSeekPolicy
import com.offerpk.musicdownloader.playback.SeekSkipPolicy
import com.offerpk.musicdownloader.playback.CarListKind
import com.offerpk.musicdownloader.playback.CarTabLayoutPolicy
import com.offerpk.musicdownloader.playback.CarStreamFace
import com.offerpk.musicdownloader.playback.CarStreamKind
import com.offerpk.musicdownloader.playback.CarTrackAction
import com.offerpk.musicdownloader.playback.CarTrackActionPolicy
import com.offerpk.musicdownloader.playback.carQueueSongs
import com.offerpk.musicdownloader.playback.carSectionCounts
import com.offerpk.musicdownloader.playback.carVisibleSongs
import com.offerpk.musicdownloader.playback.initialCarState

/**
 * TalkBack name (v4.39): the app language the user
 * chose decides — Urdu script aap-form in an Urdu app
 * even on an English phone, English in an English app
 * even on an Urdu phone. Roman Urdu is internal voice
 * matching only and is never spoken or shown.
 */
private fun carTalkBack(
    label: com.offerpk.musicdownloader.playback.CarLabel,
): String =
    if (EffectiveAppLanguage.isUrdu()) {
        label.urduScript
    } else {
        label.english
    }

/**
 * Car mode dashboard (v2.75): the phone companion to Android
 * Auto. One section at a time (Songs / Naat / Qawwali tabs), that
 * section's Favourites / Recent / All list, and transport
 * controls big enough for a thumb. There is deliberately no
 * search box and no typing anywhere on this screen — the warning
 * at the top says so — and every control carries a voice-safe
 * label naming its section, with the Urdu-script line
 * under it (Roman Urdu is voice matching only, v4.39). Opening this screen never starts playback; the
 * Bluetooth switches at the bottom are explicit opt-ins, set
 * before driving.
 */
@Composable
fun CarModeScreen(
    songs: List<Song>,
    currentSong: Song?,
    isPlaying: Boolean,
    openOnConnect: Boolean,
    autoPlayOnConnect: Boolean,
    onOpenOnConnectChange: (Boolean) -> Unit,
    onAutoPlayOnConnectChange: (Boolean) -> Unit,
    /** Tapped track plus its section-only car queue. */
    onPlayQueue: (List<Song>) -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onExit: () -> Unit,
    /**
     * Transport truth (v4.42), the same
     * TransportAvailabilityPolicy answer Now Playing
     * and the Mini Player read: an unavailable
     * Next/Previous is disabled (visual + semantics),
     * a restarting Previous is named as a restart, and
     * buffering shows on the play button without
     * losing its Pause/Resume action name. Defaults
     * keep older callers live, as before.
     */
    hasNext: Boolean = true,
    previousEnabled: Boolean = true,
    previousRestarts: Boolean = false,
    isBuffering: Boolean = false,
    /**
     * Repeat state + cycle (v3.74): the exact Now Playing
     * semantics — off -> all -> one -> off, persisted,
     * and a running counted repeat only has its fallback
     * changed. The caller owns that logic; this screen
     * only shows the state on one big button.
     */
    repeatMode: Int = Player.REPEAT_MODE_OFF,
    onCycleRepeat: () -> Unit = {},
    /**
     * Shuffle state (v4.48 Core 10): shown, never
     * hidden — but read-only here, because a Car list
     * tap always plays the exact order shown
     * (playExactOrder) whatever this standing choice
     * says. The card names both truths together so
     * the driver is never misled either way.
     */
    shuffleEnabled: Boolean = false,
    /**
     * Stream face (v4.49 Core 10): the live podcast /
     * radio / preview naming itself with one big
     * pause/resume target, instead of "Nothing is
     * playing yet" over a sounding stream. Null when
     * no stream is live; a current library song still
     * wins over it. The Play-list button stays below
     * it, clearly labelled, so switching to the shown
     * library list is always a deliberate tap.
     */
    streamFace: CarStreamFace? = null,
    /**
     * Live position for the Resume-label truth
     * (v4.49 Enh5): paused under one second reads
     * Play, at or past it Resume — transport, stream
     * face and the current track row alike.
     */
    positionMs: Long = 0L,
    /**
     * AI tag keys (v4.50 Core 9): the same
     * AiTagPolicy answer the Library shows, so a
     * Car row and the now-playing card mark an AI
     * download too. Empty keeps the durable song
     * column as the only signal, as before.
     */
    aiTaggedKeys: Set<Pair<String, String>> = emptySet(),
    /**
     * Car seek (v4.51 Core 9): live duration plus the
     * ±10s jump. The caller clamps through
     * SeekSkipPolicy; a stream face or an unknown
     * duration disables the buttons with the reason
     * shown, never a blind seek.
     */
    durationMs: Long = 0L,
    onSeekBy: (Long) -> Unit = {},
    /**
     * Set-only favourite on the card (v4.52
     * Extra): fresh favourite truth for the
     * playing library track plus the set-only
     * action. Already favourite shows disabled;
     * nothing here can unfavourite.
     */
    isCurrentFavourite: Boolean = false,
    onFavouriteCurrent: () -> Unit = {},
    /** One-tap Auto-DJ for the shown section (v3.60). */
    onAutoDj: (List<Song>) -> Unit = {},
    /** Voice control (v2.86): result, ducking start and end. */
    onVoiceResult: (com.offerpk.musicdownloader.playback
        .VoiceParseResult) -> VoiceFeedback = {
        VoiceFeedback(R.string.voice_unknown)
    },
    onVoiceListeningStart: () -> Unit = {},
    onVoiceListeningEnd: (com.offerpk.musicdownloader.playback
        .VoiceParseResult?) -> Unit = {},
    /**
     * Ducked-resume outcome of a named play
     * resolved here (v4.53 Core 10): true means
     * resume the ducked track if one was
     * playing. The caller owns the player and
     * the was-playing truth.
     */
    onVoiceDuckedResumeOverride: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    // Playable-only (v3.79): missing-file tracks are not
    // shown or counted, and one-tap Auto-DJ plans only
    // tracks that can really play — same truth as
    // Android Auto. Reference imports stay playable.
    // v4.44: the file checks run on IO, never the main
    // thread. While a recheck runs, the previous playable
    // list stays on screen; before the first check lands
    // the screen says it is checking instead of claiming
    // an empty library.
    val librarySongs = songs
    var playableSongs by remember {
        mutableStateOf<List<Song>?>(null)
    }
    LaunchedEffect(librarySongs) {
        playableSongs = kotlinx.coroutines.withContext(
            kotlinx.coroutines.Dispatchers.IO,
        ) {
            librarySongs.filter { song ->
                com.offerpk.musicdownloader.data
                    .LibraryImportPlanner
                    .isReferencePath(song.filePath) ||
                    java.io.File(song.filePath).let {
                        it.isFile && it.length() > 0L
                    }
            }
        }
    }
    val checkingTracks = playableSongs == null
    val songs = playableSongs ?: emptyList()
    // Null until the user picks: the opening section/list
    // follows the playable library once it lands, exactly
    // as the synchronous check used to decide it.
    var sectionName by rememberSaveable {
        mutableStateOf<String?>(null)
    }
    var listKindName by rememberSaveable {
        mutableStateOf<String?>(null)
    }
    // Decided once, when the first check lands: a later
    // library change must not move the dashboard to a
    // different section under the driver.
    val initialState = remember(playableSongs != null) {
        playableSongs?.let {
            initialCarState(it, currentSong?.category)
        }
    }
    val state = CarDashboardState(
        // Strict (v4.51): a restored name that is not
        // a known section falls through to the opening
        // section instead of reading as Songs.
        section = sectionName?.let {
            ContentCategory.parseStrict(it)
        } ?: initialState?.section
            ?: ContentCategory.entries.firstOrNull {
                it.name == currentSong?.category
            } ?: ContentCategory.SONGS,
        listKind = CarListKind.entries
            .firstOrNull { it.name == listKindName }
            ?: initialState?.listKind
            ?: CarListKind.FAVOURITES,
    )
    val visible = remember(songs, state) {
        carVisibleSongs(songs, state)
    }
    val counts = remember(songs, state.section) {
        carSectionCounts(songs, state.section)
    }
    val categoryLabels = mapOf(
        ContentCategory.SONGS to
            stringResource(ContentCategory.SONGS.labelRes),
        ContentCategory.NAAT to
            stringResource(ContentCategory.NAAT.labelRes),
        ContentCategory.QAWWALI to
            stringResource(ContentCategory.QAWWALI.labelRes),
    )
    // v4.40: tab fit for 360dp / large fonts.
    val tabSizes = CarTabLayoutPolicy.sizes(
        LocalConfiguration.current.screenWidthDp,
        LocalDensity.current.fontScale,
    )
    val tabPadding = PaddingValues(
        horizontal = tabSizes.contentPaddingDp.dp,
        vertical = 8.dp,
    )
    val sectionTotals = remember(songs) {
        ContentCategory.entries.associateWith { category ->
            carSectionCounts(songs, category).all
        }
    }
    // Landscape / short height (v4.41): transport
    // directly under the header; portrait order —
    // 360dp included — is exactly as before. Targets
    // stay >=72dp in both orders.
    val configuration = LocalConfiguration.current
    val transportFirst = CarLayoutPolicy.transportFirst(
        configuration.screenWidthDp,
        configuration.screenHeightDp,
    )
    val nowPlayingCard: @Composable () -> Unit = {
        CarNowPlayingCard(
            currentSong = currentSong,
            isPlaying = isPlaying,
            playListLabel = CarLabels.playList(
                state.section,
                state.listKind,
            ),
            canPlayList = visible.isNotEmpty(),
            onPlayList = {
                visible.firstOrNull()?.let { first ->
                    onPlayQueue(
                        carQueueSongs(songs, state, first),
                    )
                }
            },
            onTogglePlayPause = onTogglePlayPause,
            onNext = onNext,
            onPrevious = onPrevious,
            hasNext = hasNext,
            previousEnabled = previousEnabled,
            previousRestarts = previousRestarts,
            isBuffering = isBuffering,
            repeatMode = repeatMode,
            onCycleRepeat = onCycleRepeat,
            shuffleEnabled = shuffleEnabled,
            streamFace = streamFace,
            positionMs = positionMs,
            durationMs = durationMs,
            onSeekBy = onSeekBy,
            isCurrentFavourite = isCurrentFavourite,
            onFavouriteCurrent = onFavouriteCurrent,
            isAiDownload = currentSong?.let { song ->
                com.offerpk.musicdownloader.ai.AiTagPolicy
                    .isAiDownload(song, aiTaggedKeys)
            } ?: false,
        )
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.DirectionsCar,
                    contentDescription = null,
                    modifier = Modifier.size(40.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.car_title),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.semantics { heading() },
                    )
                    if (!EffectiveAppLanguage.isUrdu()) {
                        Text(
                            text = CarLabels.title.urduScript,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                }
                val exitLabel = stringResource(R.string.car_exit)
                OutlinedButton(
                    onClick = onExit,
                    modifier = Modifier
                        .heightIn(
                            min = CarControlSizes.MIN_TOUCH_DP.dp,
                        )
                        .semantics { contentDescription = exitLabel },
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = null,
                    )
                    Text(
                        text = exitLabel,
                        fontSize = 18.sp,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        }

        if (transportFirst) {
            item { nowPlayingCard() }
        }

        item {
            // No typing while driving: this screen has no text
            // field at all, and says why up front.
            Card(
                colors = CardDefaults.cardColors(
                    containerColor =
                        MaterialTheme.colorScheme.errorContainer,
                    contentColor =
                        MaterialTheme.colorScheme.onErrorContainer,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.WarningAmber,
                        contentDescription = null,
                        modifier = Modifier.size(36.dp),
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.car_warning),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        if (!EffectiveAppLanguage.isUrdu()) {
                            Text(
                                text = CarLabels.warning.urduScript,
                                style = MaterialTheme.typography
                                    .bodyLarge,
                            )
                        }
                    }
                }
            }
        }

        item {
            // One-tap Auto-DJ for this section: big target, no
            // typing, the mix stays inside the section.
            // Truth (v4.45): while the playable check runs
            // or this section is empty the button is
            // disabled and says why, on screen and to
            // TalkBack — never a live-looking dead tap.
            val autoDjPool = com.offerpk.musicdownloader
                .playback.CarAutoDjPolicy
                .pool(songs, state.section)
            val autoDjReason = com.offerpk.musicdownloader
                .playback.CarAutoDjPolicy.disabledReason(
                    checkingTracks = checkingTracks,
                    poolSize = autoDjPool.size,
                )
            val autoDjReasonText = autoDjReason?.let { reason ->
                stringResource(
                    when (reason) {
                        com.offerpk.musicdownloader.playback
                            .CarAutoDjPolicy
                            .DisabledReason.CHECKING ->
                            R.string
                                .v445c_car_autodj_checking_reason
                        com.offerpk.musicdownloader.playback
                            .CarAutoDjPolicy
                            .DisabledReason.EMPTY_SECTION ->
                            R.string
                                .v445c_car_autodj_empty_reason
                    },
                    stringResource(
                        sectionStringRes(state.section),
                    ),
                )
            }
            val autoDjLabel = stringResource(
                R.string.autodj_one_tap,
            ) + " — " + stringResource(
                sectionStringRes(state.section),
            ) + (autoDjReasonText?.let { ". $it" } ?: "")
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { onAutoDj(autoDjPool) },
                    enabled = autoDjReason == null,
                    modifier = Modifier.fillMaxWidth()
                        .heightIn(
                            min = CarControlSizes.MIN_TOUCH_DP.dp,
                        )
                        .semantics {
                            contentDescription = autoDjLabel
                        },
                ) {
                    Text(
                        text = stringResource(
                            R.string.autodj_one_tap,
                        ),
                        fontSize = 20.sp,
                    )
                }
                if (autoDjReasonText != null) {
                    Text(
                        text = autoDjReasonText,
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

        item {
            // Voice control: the biggest target on the screen.
            // Section and favourites commands switch this
            // dashboard's own tabs (navigation only, playback
            // untouched, sections never mixed); transport and
            // favourite-marking go to the caller's handler.
            VoiceCommandButton(
                onResult = { result ->
                    val command = (result as?
                        com.offerpk.musicdownloader.playback
                            .VoiceParseResult.Command)?.command
                    when (command) {
                        is com.offerpk.musicdownloader.playback
                            .VoiceCommand.OpenSection -> {
                            sectionName = command.category.name
                            VoiceFeedback(
                                R.string.voice_done_section,
                                categoryLabels.getValue(command.category),
                            )
                        }
                        com.offerpk.musicdownloader.playback
                            .VoiceCommand.OpenFavourites -> {
                            listKindName = CarListKind.FAVOURITES.name
                            VoiceFeedback(
                                R.string.voice_done_favourites,
                            )
                        }
                        is com.offerpk.musicdownloader.playback
                            .VoiceCommand.OpenSectionFavourites -> {
                            sectionName = command.category.name
                            listKindName = CarListKind.FAVOURITES.name
                            VoiceFeedback(
                                R.string
                                    .voice_done_section_favourites,
                                categoryLabels.getValue(command.category),
                            )
                        }
                        is com.offerpk.musicdownloader.playback
                            .VoiceCommand.StartAutoDj -> {
                            // Voice Auto-DJ (v4.45): the named
                            // section, else the shown one;
                            // pool strict, unknown out. When
                            // it cannot start the driver hears
                            // the same reason the button shows.
                            val target = command.category
                                ?: state.section
                            if (command.category != null) {
                                sectionName = target.name
                            }
                            val pool = com.offerpk
                                .musicdownloader.playback
                                .CarAutoDjPolicy
                                .pool(songs, target)
                            val reason = com.offerpk
                                .musicdownloader.playback
                                .CarAutoDjPolicy.disabledReason(
                                    checkingTracks =
                                        checkingTracks,
                                    poolSize = pool.size,
                                )
                            when (reason) {
                                null -> {
                                    onAutoDj(pool)
                                    VoiceFeedback(
                                        R.string
                                            .v445c_voice_autodj_started,
                                        categoryLabels
                                            .getValue(target),
                                    )
                                }
                                com.offerpk.musicdownloader
                                    .playback.CarAutoDjPolicy
                                    .DisabledReason.CHECKING ->
                                    VoiceFeedback(
                                        R.string
                                            .v445c_car_autodj_checking_reason,
                                        categoryLabels
                                            .getValue(target),
                                    )
                                com.offerpk.musicdownloader
                                    .playback.CarAutoDjPolicy
                                    .DisabledReason.EMPTY_SECTION ->
                                    VoiceFeedback(
                                        R.string
                                            .v445c_car_autodj_empty_reason,
                                        categoryLabels
                                            .getValue(target),
                                    )
                            }
                        }
                        is com.offerpk.musicdownloader.playback
                            .VoiceCommand.PlayNamed -> {
                            // Named play (v4.51 Core 7):
                            // resolved inside the named
                            // section, else the shown
                            // one — exact unique match
                            // or a spoken denial, never
                            // a plain resume of the
                            // wrong track. Unknown rows
                            // are never candidates.
                            // A hijack candidate (v4.53
                            // Core 10) is exact-only in
                            // this shown/named scope:
                            // ambiguous denies with no
                            // fallback, no exact runs
                            // the original command.
                            val scope = com.offerpk
                                .musicdownloader.playback
                                .VoiceNamedPlayPolicy
                                .scopeFor(
                                    named = command.category,
                                    shown = state.section,
                                    playingCategory =
                                        currentSong?.category,
                                ) ?: state.section
                            // Ducked truth (v4.53
                            // Core 10) reported to the
                            // player owner per outcome.
                            fun reportDucked(
                                found: Boolean,
                                ambiguous: Boolean,
                            ) {
                                onVoiceDuckedResumeOverride(
                                    com.offerpk
                                        .musicdownloader
                                        .playback
                                        .VoicePlaybackPolicy
                                        .shouldResumeDuckedAfterNamed(
                                            found = found,
                                            ambiguous =
                                                ambiguous,
                                            fallback =
                                                command.fallback,
                                            negated =
                                                command.negated,
                                            wasPlayingBeforeListening =
                                                true,
                                        ),
                                )
                            }
                            when (
                                val found = com.offerpk
                                    .musicdownloader.playback
                                    .VoiceNamedPlayPolicy
                                    .resolve(
                                        songs,
                                        command.query,
                                        scope,
                                        exactOnly =
                                            command.negated ||
                                                command.fallback !=
                                                null,
                                    )
                            ) {
                                is com.offerpk
                                    .musicdownloader.playback
                                    .VoiceNamedPlayPolicy
                                    .Result.Found -> {
                                    reportDucked(
                                        found = true,
                                        ambiguous = false,
                                    )
                                    val song = found.song
                                    val section =
                                        ContentCategory
                                            .parseStrict(
                                                song.category,
                                            ) ?: scope
                                    sectionName =
                                        section.name
                                    val queue =
                                        carQueueSongs(
                                            songs,
                                            CarDashboardState(
                                                section =
                                                    section,
                                                listKind =
                                                    if (section ==
                                                        state.section
                                                    ) {
                                                        state
                                                            .listKind
                                                    } else {
                                                        CarListKind
                                                            .ALL
                                                    },
                                            ),
                                            song,
                                        ).ifEmpty {
                                            listOf(song)
                                        }
                                    onPlayQueue(queue)
                                    VoiceFeedback(
                                        R.string
                                            .v451c_voice_named_playing,
                                        song.title,
                                    )
                                }
                                is com.offerpk
                                    .musicdownloader.playback
                                    .VoiceNamedPlayPolicy
                                    .Result.Ambiguous -> {
                                    // No fallback on an
                                    // ambiguous exact
                                    // title, and no ducked
                                    // resume under it.
                                    reportDucked(
                                        found = false,
                                        ambiguous = true,
                                    )
                                    namedPlayDenialFeedback(
                                        command.query, scope,
                                        ambiguous = true,
                                    )
                                }
                                com.offerpk
                                    .musicdownloader.playback
                                    .VoiceNamedPlayPolicy
                                    .Result.NotFound -> {
                                    reportDucked(
                                        found = false,
                                        ambiguous = false,
                                    )
                                    val fallback =
                                        command.fallback
                                    val fallbackCommand =
                                        (fallback as? com
                                            .offerpk
                                            .musicdownloader
                                            .playback
                                            .VoiceParseResult
                                            .Command)?.command
                                    when {
                                        // Section /
                                        // favourites
                                        // fallbacks
                                        // switch this
                                        // dashboard, as
                                        // the bare
                                        // commands do
                                        // above; every
                                        // other original
                                        // command runs
                                        // through the
                                        // caller's
                                        // handler
                                        // unchanged.
                                        fallbackCommand is
                                            com.offerpk
                                                .musicdownloader
                                                .playback
                                                .VoiceCommand
                                                .OpenSection -> {
                                            sectionName =
                                                fallbackCommand
                                                    .category
                                                    .name
                                            VoiceFeedback(
                                                R.string
                                                    .voice_done_section,
                                                categoryLabels
                                                    .getValue(
                                                        fallbackCommand
                                                            .category,
                                                    ),
                                            )
                                        }
                                        fallbackCommand ==
                                            com.offerpk
                                                .musicdownloader
                                                .playback
                                                .VoiceCommand
                                                .OpenFavourites -> {
                                            listKindName =
                                                CarListKind
                                                    .FAVOURITES
                                                    .name
                                            VoiceFeedback(
                                                R.string
                                                    .voice_done_favourites,
                                            )
                                        }
                                        fallbackCommand is
                                            com.offerpk
                                                .musicdownloader
                                                .playback
                                                .VoiceCommand
                                                .OpenSectionFavourites -> {
                                            sectionName =
                                                fallbackCommand
                                                    .category
                                                    .name
                                            listKindName =
                                                CarListKind
                                                    .FAVOURITES
                                                    .name
                                            VoiceFeedback(
                                                R.string
                                                    .voice_done_section_favourites,
                                                categoryLabels
                                                    .getValue(
                                                        fallbackCommand
                                                            .category,
                                                    ),
                                            )
                                        }
                                        fallback != null ->
                                            onVoiceResult(
                                                fallback,
                                            )
                                        command.negated ->
                                            VoiceFeedback(
                                                R.string
                                                    .voice_refused_negated,
                                            )
                                        else ->
                                            namedPlayDenialFeedback(
                                                command.query,
                                                scope,
                                                ambiguous =
                                                    false,
                                            )
                                    }
                                }
                            }
                        }
                        else -> onVoiceResult(result)
                    }
                },
                onListeningStart = onVoiceListeningStart,
                onListeningEnd = onVoiceListeningEnd,
                big = true,
            )
        }

        item {
            // Section tabs: Songs / Naat / Qawwali, always apart.
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                ContentCategory.entries.forEach { category ->
                    val selected = state.section == category
                    val label = CarLabels.sectionTab(category)
                    val count = sectionTotals[category] ?: 0
                    val tabModifier = Modifier
                        .weight(1f)
                        .heightIn(
                            min = CarControlSizes.SECTION_TAB_HEIGHT_DP.dp,
                        )
                        .semantics {
                            this.selected = selected
                            // Count inside the merged name
                            // (v3.74): TalkBack hears section
                            // and how many tracks, one stop.
                            contentDescription = if (checkingTracks) {
                                carTalkBack(label)
                            } else {
                                carTalkBack(label) + ", " + count
                            }
                        }
                    val tabContent: @Composable () -> Unit = {
                        Column(
                            horizontalAlignment =
                                Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = stringResource(
                                    sectionStringRes(category),
                                ),
                                fontSize =
                                    tabSizes.sectionFontSp.sp,
                                lineHeight = 30.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                text = if (checkingTracks) {
                                    "…"
                                } else {
                                    stringResource(
                                        R.string.auto_track_count,
                                        count,
                                    )
                                },
                                fontSize =
                                    tabSizes.sectionCountSp.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                    if (selected) {
                        Button(
                            onClick = { sectionName = category.name },
                            modifier = tabModifier,
                            contentPadding = tabPadding,
                        ) { tabContent() }
                    } else {
                        OutlinedButton(
                            onClick = { sectionName = category.name },
                            modifier = tabModifier,
                            contentPadding = tabPadding,
                        ) { tabContent() }
                    }
                }
            }
        }

        item {
            // This section's Favourites / Recent / All.
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                CarListKind.entries.forEach { kind ->
                    val selected = state.listKind == kind
                    val label = CarLabels.listName(state.section, kind)
                    val tabModifier = Modifier
                        .weight(1f)
                        .heightIn(min = CarControlSizes.LIST_TAB_HEIGHT_DP.dp)
                        .semantics {
                            this.selected = selected
                            contentDescription = if (checkingTracks) {
                                carTalkBack(label)
                            } else {
                                carTalkBack(label) +
                                    ", " + counts.countFor(kind)
                            }
                        }
                    val tabContent: @Composable () -> Unit = {
                        Column(
                            horizontalAlignment =
                                Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = stringResource(
                                    listKindStringRes(kind),
                                ),
                                fontSize =
                                    tabSizes.listFontSp.sp,
                                lineHeight = 26.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                text = if (checkingTracks) {
                                    "…"
                                } else {
                                    "${counts.countFor(kind)}"
                                },
                                fontSize =
                                    tabSizes.listCountSp.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                    if (selected) {
                        Button(
                            onClick = { listKindName = kind.name },
                            modifier = tabModifier,
                            contentPadding = tabPadding,
                        ) { tabContent() }
                    } else {
                        OutlinedButton(
                            onClick = { listKindName = kind.name },
                            modifier = tabModifier,
                            contentPadding = tabPadding,
                        ) { tabContent() }
                    }
                }
            }
        }

        if (!transportFirst) {
            item { nowPlayingCard() }
        }

        if (checkingTracks) {
            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement =
                        Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .heightIn(
                            min = CarControlSizes
                                .MIN_TOUCH_DP.dp,
                        )
                        .semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(32.dp),
                    )
                    Text(
                        text = stringResource(
                            R.string.car_checking_tracks,
                        ),
                        style = MaterialTheme.typography
                            .titleMedium,
                    )
                }
            }
        } else if (visible.isEmpty()) {
            item {
                Text(
                    text = stringResource(
                        R.string.car_empty_list,
                        stringResource(
                            listKindStringRes(state.listKind),
                        ),
                        stringResource(
                            sectionStringRes(state.section),
                        ),
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
            }
        }

        items(visible, key = { it.id }) { song ->
            val isCurrent = song.id == currentSong?.id
            // Label = action (v4.41): current+playing
            // pauses, current+paused resumes, any other
            // track plays — never "Play" for a restart.
            // Position truth (v4.49 Enh5): the current
            // track paused under one second reads Play,
            // not Resume; the tap itself still toggles
            // the same session either way.
            val trackAction = CarTrackActionPolicy.action(
                isCurrent, isPlaying,
            )
            val trackLabel = if (isCurrent) {
                when (
                    PlaybackLabelPolicy.playPauseLabel(
                        isPlaying, positionMs,
                    )
                ) {
                    PlayPauseLabelKind.PAUSE ->
                        CarLabels.pauseTrack(
                            state.section, song.title,
                        )
                    PlayPauseLabelKind.RESUME ->
                        CarLabels.resumeTrack(
                            state.section, song.title,
                        )
                    PlayPauseLabelKind.PLAY ->
                        CarLabels.playTrack(
                            state.section, song.title,
                        )
                }
            } else {
                CarTrackActionPolicy.label(
                    trackAction, state.section, song.title,
                )
            }
            val favouriteSuffix = if (song.isFavourite) {
                ", " + stringResource(R.string.content_favourite)
            } else {
                ""
            }
            // AI mark (v4.50 Core 9): pill on the row
            // and the same words in the merged TalkBack
            // label; non-AI rows read exactly as before.
            val songIsAi = com.offerpk.musicdownloader.ai
                .AiTagPolicy.isAiDownload(song, aiTaggedKeys)
            val aiSuffix = if (songIsAi) {
                ", " + stringResource(R.string.ai_download_tag)
            } else {
                ""
            }
            Surface(
                color = if (isCurrent) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
                contentColor = if (isCurrent) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                shape = MaterialTheme.shapes.large,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(
                        min = CarControlSizes.TRACK_ROW_MIN_HEIGHT_DP.dp,
                    )
                    .semantics(mergeDescendants = true) {
                        contentDescription =
                            carTalkBack(trackLabel) +
                                favouriteSuffix + aiSuffix
                        this.selected = isCurrent
                    }
                    .clickable(role = Role.Button) {
                        if (trackAction ==
                            CarTrackAction.PLAY
                        ) {
                            onPlayQueue(
                                carQueueSongs(songs, state, song),
                            )
                        } else {
                            onTogglePlayPause()
                        }
                    },
            ) {
                Row(
                    modifier = Modifier.padding(
                        horizontal = 16.dp,
                        vertical = 12.dp,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = if (
                            trackAction == CarTrackAction.PAUSE
                        ) {
                            Icons.Filled.Pause
                        } else {
                            Icons.Filled.PlayArrow
                        },
                        contentDescription = null,
                        modifier = Modifier.size(36.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = song.title,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            verticalAlignment =
                                Alignment.CenterVertically,
                            horizontalArrangement =
                                Arrangement.spacedBy(6.dp),
                        ) {
                            if (songIsAi) {
                                Text(
                                    text = stringResource(
                                        R.string.ai_badge,
                                    ),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme
                                        .colorScheme
                                        .onSecondaryContainer,
                                    maxLines = 1,
                                    modifier = Modifier
                                        .background(
                                            color = MaterialTheme
                                                .colorScheme
                                                .secondaryContainer,
                                            shape =
                                                RoundedCornerShape(50),
                                        )
                                        .padding(
                                            horizontal = 7.dp,
                                            vertical = 1.dp,
                                        ),
                                )
                            }
                            Text(
                                text = displayArtist(song.uploader, stringResource(R.string.library_unknown_artist)),
                                fontSize = 15.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(
                                    1f, fill = false,
                                ),
                            )
                        }
                        if (isCurrent) {
                            Text(
                                text = stringResource(
                                    R.string.car_now_playing,
                                ),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                    if (song.isFavourite) {
                        Icon(
                            imageVector = Icons.Filled.Favorite,
                            // Spoken inside the merged row
                            // label above (v4.41), not a
                            // separate TalkBack stop.
                            contentDescription = null,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }
            }
        }

        item {
            // Explicit Bluetooth choices, set before driving.
            // Both default off; connecting a car alone neither
            // opens this screen nor starts the music.
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(
                            R.string.car_bluetooth_title,
                        ),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = stringResource(
                            R.string.car_bluetooth_note,
                        ),
                        style = MaterialTheme.typography.bodyLarge,
                        color =
                            MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    CarSwitchRow(
                        title = stringResource(
                            R.string.settings_car_open,
                        ),
                        urduScript =
                            CarLabels.openOnConnect.urduScript,
                        checked = openOnConnect,
                        onCheckedChange = onOpenOnConnectChange,
                    )
                    CarSwitchRow(
                        title = stringResource(
                            R.string.settings_bt_autoplay,
                        ),
                        urduScript =
                            CarLabels.autoPlayOnConnect.urduScript,
                        checked = autoPlayOnConnect,
                        onCheckedChange = onAutoPlayOnConnectChange,
                    )
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun CarNowPlayingCard(
    currentSong: Song?,
    isPlaying: Boolean,
    playListLabel: com.offerpk.musicdownloader.playback.CarLabel,
    canPlayList: Boolean,
    onPlayList: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    hasNext: Boolean = true,
    previousEnabled: Boolean = true,
    previousRestarts: Boolean = false,
    isBuffering: Boolean = false,
    repeatMode: Int = Player.REPEAT_MODE_OFF,
    onCycleRepeat: () -> Unit = {},
    shuffleEnabled: Boolean = false,
    streamFace: CarStreamFace? = null,
    positionMs: Long = 0L,
    /** Car seek (v4.51 Core 9): duration + ±10s jump. */
    durationMs: Long = 0L,
    onSeekBy: (Long) -> Unit = {},
    /** Set-only favourite (v4.52 Extra). */
    isCurrentFavourite: Boolean = false,
    onFavouriteCurrent: () -> Unit = {},
    /** AI mark for the playing track (v4.50 Core 9). */
    isAiDownload: Boolean = false,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (currentSong != null) {
                Text(
                    text = stringResource(R.string.car_now_playing),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = currentSong.title,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    // Unknown section named as unknown
                    // (v4.42), never presented as Songs.
                    text = stringResource(
                        ContentCategory.parseStrict(
                            currentSong.category,
                        )?.let { sectionStringRes(it) }
                            ?: R.string
                                .song_info_category_unknown,
                    ) + if (isAiDownload) {
                        // AI mark on the card too
                        // (v4.50 Core 9): "Naat · AI ·
                        // Artist"; non-AI unchanged.
                        " · " + stringResource(
                            R.string.ai_badge,
                        )
                    } else {
                        ""
                    } + " · " + displayArtist(
                        currentSong.uploader, stringResource(R.string.library_unknown_artist),
                    ),
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // v4.24: transport order only; card labels stay RTL.
                MediaLtr {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val previousLabel = stringResource(
                        when {
                            !previousEnabled ->
                                R.string.playback_no_previous
                            previousRestarts ->
                                R.string
                                    .playback_previous_restart
                            else -> R.string.car_previous
                        },
                    )
                    FilledIconButton(
                        onClick = onPrevious,
                        enabled = previousEnabled,
                        colors = IconButtonDefaults
                            .filledIconButtonColors(
                                disabledContainerColor =
                                    MaterialTheme.colorScheme
                                        .surfaceVariant
                                        .copy(alpha = 0.38f),
                                disabledContentColor =
                                    MaterialTheme.colorScheme
                                        .onSurface
                                        .copy(alpha = 0.38f),
                            ),
                        modifier = Modifier
                            .size(
                                CarControlSizes.TRANSPORT_BUTTON_DP.dp,
                            )
                            .semantics {
                                contentDescription = previousLabel
                            },
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SkipPrevious,
                            contentDescription = null,
                            modifier = Modifier.size(
                                CarControlSizes.TRANSPORT_ICON_DP.dp,
                            ),
                        )
                    }
                    // Paused current track = Resume past
                    // one second, Play under it (v4.41,
                    // position truth v4.49 Enh5).
                    val playPauseLabel = stringResource(
                        when (
                            PlaybackLabelPolicy
                                .playPauseLabel(
                                    isPlaying, positionMs,
                                )
                        ) {
                            PlayPauseLabelKind.PAUSE ->
                                R.string.car_pause
                            PlayPauseLabelKind.RESUME ->
                                R.string.car_resume
                            PlayPauseLabelKind.PLAY ->
                                R.string.car_play
                        },
                    )
                    val bufferingLabel = stringResource(
                        R.string.playback_buffering,
                    )
                    FilledIconButton(
                        onClick = onTogglePlayPause,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor =
                                MaterialTheme.colorScheme.primary,
                            contentColor =
                                MaterialTheme.colorScheme.onPrimary,
                        ),
                        modifier = Modifier
                            .size(CarControlSizes.PLAY_BUTTON_DP.dp)
                            .semantics {
                                // Action name survives
                                // buffering (v4.42): Pause/
                                // Resume stays the name,
                                // buffering is the state.
                                contentDescription = playPauseLabel
                                if (isBuffering) {
                                    stateDescription =
                                        bufferingLabel
                                }
                            },
                    ) {
                        if (isBuffering) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(
                                    CarControlSizes
                                        .PLAY_ICON_DP.dp,
                                ),
                                color = MaterialTheme
                                    .colorScheme.onPrimary,
                                strokeWidth = 5.dp,
                            )
                        } else {
                            Icon(
                                imageVector = if (isPlaying) {
                                    Icons.Filled.Pause
                                } else {
                                    Icons.Filled.PlayArrow
                                },
                                contentDescription = null,
                                modifier = Modifier.size(
                                    CarControlSizes
                                        .PLAY_ICON_DP.dp,
                                ),
                            )
                        }
                    }
                    val nextLabel = stringResource(
                        if (hasNext) {
                            R.string.car_next
                        } else {
                            R.string.playback_no_next
                        },
                    )
                    FilledIconButton(
                        onClick = onNext,
                        enabled = hasNext,
                        colors = IconButtonDefaults
                            .filledIconButtonColors(
                                disabledContainerColor =
                                    MaterialTheme.colorScheme
                                        .surfaceVariant
                                        .copy(alpha = 0.38f),
                                disabledContentColor =
                                    MaterialTheme.colorScheme
                                        .onSurface
                                        .copy(alpha = 0.38f),
                            ),
                        modifier = Modifier
                            .size(
                                CarControlSizes.TRANSPORT_BUTTON_DP.dp,
                            )
                            .semantics {
                                contentDescription = nextLabel
                            },
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SkipNext,
                            contentDescription = null,
                            modifier = Modifier.size(
                                CarControlSizes.TRANSPORT_ICON_DP.dp,
                            ),
                        )
                    }
                }
                }
                // Car seek (v4.51 Core 9): two large
                // ±10s targets under the transport.
                CarSeekRow(
                    hasLibrarySong = true,
                    hasStreamFace = false,
                    durationMs = durationMs,
                    onSeekBy = onSeekBy,
                )
                // Elapsed / remaining truth (v4.52
                // Extra): elapsed on the start side,
                // "-remaining" once the length is
                // known, "--:--" while it is not.
                MediaLtr {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment =
                            Alignment.CenterVertically,
                    ) {
                        Text(
                            text = formatDurationMillis(
                                positionMs,
                            ),
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = SeekBarPolicy
                                .endTimeLabel(
                                    positionMs, durationMs,
                                ) {
                                    formatDurationMillis(it)
                                },
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme
                                .colorScheme
                                .onSurfaceVariant,
                        )
                    }
                }
                // Set-only favourite (v4.52 Extra):
                // one big target that only ever
                // adds; already favourite is shown
                // disabled, never an unfavourite.
                val favouriteLabel = if (
                    isCurrentFavourite
                ) {
                    stringResource(
                        R.string
                            .v452c_car_favourite_already,
                    )
                } else {
                    "♡ " + stringResource(
                        R.string.queue_favourite,
                    )
                }
                OutlinedButton(
                    onClick = onFavouriteCurrent,
                    enabled = !isCurrentFavourite,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(
                            min = CarControlSizes
                                .MIN_TOUCH_DP.dp,
                        )
                        .semantics {
                            contentDescription =
                                favouriteLabel
                            selected = isCurrentFavourite
                        },
                ) {
                    Icon(
                        imageVector = Icons.Filled.Favorite,
                        contentDescription = null,
                        modifier = Modifier.size(32.dp),
                    )
                    Text(
                        text = favouriteLabel,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .padding(start = 8.dp),
                    )
                }
                // Volume -/+ row (v4.52 Extra): one
                // music-stream step each way, the
                // limit end disabled by the same
                // VolumeStepPolicy voice uses.
                CarVolumeRow()
            } else if (streamFace != null) {
                // Stream face (v4.49 Core 10): the live
                // podcast / radio / preview names itself
                // — name, Podcast / Live Radio / Preview
                // label, one big pause/resume target —
                // never "Nothing is playing yet" over a
                // sounding stream. The Play-list button
                // stays below, clearly labelled, so the
                // library list only takes over on a
                // deliberate tap. Full-width targets
                // (>=72dp) hold at 360dp and landscape.
                val streamKindLabel = stringResource(
                    when (streamFace.kind) {
                        CarStreamKind.PODCAST ->
                            R.string.widget_category_podcast
                        CarStreamKind.RADIO ->
                            R.string.v449c_widget_category_radio
                        CarStreamKind.PREVIEW ->
                            R.string.widget_category_preview
                    },
                )
                val streamName = streamFace.name.ifBlank {
                    stringResource(
                        R.string.widget_unknown_title,
                    )
                }
                Text(
                    text = streamKindLabel,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = streamName,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (streamFace.subtitle != null) {
                    Text(
                        text = streamFace.subtitle,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val streamActionLabel = stringResource(
                    when (
                        PlaybackLabelPolicy.playPauseLabel(
                            isPlaying, positionMs,
                        )
                    ) {
                        PlayPauseLabelKind.PAUSE ->
                            R.string.car_pause
                        PlayPauseLabelKind.RESUME ->
                            R.string.car_resume
                        PlayPauseLabelKind.PLAY ->
                            R.string.car_play
                    },
                )
                val streamBufferingLabel = stringResource(
                    R.string.playback_buffering,
                )
                Button(
                    onClick = onTogglePlayPause,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(
                            min = CarControlSizes
                                .PLAY_BUTTON_DP.dp,
                        )
                        .semantics {
                            // Action + kind + name in one
                            // TalkBack stop; buffering is
                            // the state, never the name.
                            contentDescription =
                                streamActionLabel + " — " +
                                    streamKindLabel + ": " +
                                    streamName
                            if (isBuffering) {
                                stateDescription =
                                    streamBufferingLabel
                            }
                        },
                ) {
                    if (isBuffering) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(40.dp),
                            color = MaterialTheme
                                .colorScheme.onPrimary,
                            strokeWidth = 5.dp,
                        )
                    } else {
                        Icon(
                            imageVector = if (isPlaying) {
                                Icons.Filled.Pause
                            } else {
                                Icons.Filled.PlayArrow
                            },
                            contentDescription = null,
                            modifier = Modifier.size(40.dp),
                        )
                    }
                    Text(
                        text = streamActionLabel,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 12.dp),
                    )
                }
                // Car seek on a stream (v4.51 Core 9):
                // shown disabled with the reason, so
                // the driver hears why instead of
                // tapping a dead-looking button.
                CarSeekRow(
                    hasLibrarySong = false,
                    hasStreamFace = true,
                    durationMs = durationMs,
                    onSeekBy = onSeekBy,
                )
                CarPlayListButton(
                    playListLabel = playListLabel,
                    canPlayList = canPlayList,
                    onPlayList = onPlayList,
                )
            } else {
                Text(
                    text = stringResource(R.string.car_nothing_playing),
                    style = MaterialTheme.typography.titleLarge,
                )
                CarPlayListButton(
                    playListLabel = playListLabel,
                    canPlayList = canPlayList,
                    onPlayList = onPlayList,
                )
            }
            // Repeat (v3.74): one full-width 72dp button
            // under the transport — Car Mode had no repeat
            // control at all, so the driver had to leave
            // this screen to change it. Same cycle as Now
            // Playing (off -> all -> one -> off) through
            // the caller's existing handler, state named
            // in full, filled while a repeat is active.
            // Shown even with nothing playing: repeat is a
            // standing choice the next queue inherits.
            val repeatLabel = CarLabels.repeat(repeatMode)
            val repeatText = stringResource(
                when (repeatMode) {
                    Player.REPEAT_MODE_ONE ->
                        R.string.now_playing_repeat_one
                    Player.REPEAT_MODE_ALL ->
                        R.string.now_playing_repeat_all
                    else -> R.string.now_playing_repeat_off
                },
            )
            val repeatModifier = Modifier
                .fillMaxWidth()
                .heightIn(
                    min = CarControlSizes.REPEAT_BUTTON_HEIGHT_DP.dp,
                )
                .semantics {
                    contentDescription = carTalkBack(repeatLabel)
                    selected =
                        repeatMode != Player.REPEAT_MODE_OFF
                }
            val repeatContent: @Composable () -> Unit = {
                Icon(
                    imageVector = if (
                        repeatMode == Player.REPEAT_MODE_ONE
                    ) {
                        Icons.Filled.RepeatOne
                    } else {
                        Icons.Filled.Repeat
                    },
                    contentDescription = null,
                    modifier = Modifier.size(36.dp),
                )
                Column(
                    modifier = Modifier.padding(start = 12.dp),
                ) {
                    Text(
                        text = repeatText,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    if (!EffectiveAppLanguage.isUrdu()) {
                        Text(
                            text = repeatLabel.urduScript,
                            fontSize = 15.sp,
                        )
                    }
                }
            }
            if (repeatMode != Player.REPEAT_MODE_OFF) {
                Button(
                    onClick = onCycleRepeat,
                    modifier = repeatModifier,
                ) { repeatContent() }
            } else {
                OutlinedButton(
                    onClick = onCycleRepeat,
                    modifier = repeatModifier,
                ) { repeatContent() }
            }
            // Shuffle state (v4.48 Core 10): visible at
            // a glance, with the exact-order truth
            // beside it. Read-only on purpose — a Car
            // list tap plays the order shown whatever
            // shuffle says (playExactOrder), so a toggle
            // here would promise a reordering this
            // screen deliberately never does. One
            // merged TalkBack stop; the icon is silent.
            val shuffleStateText = stringResource(
                if (shuffleEnabled) {
                    R.string.v448c_car_shuffle_on
                } else {
                    R.string.v448c_car_shuffle_off
                },
            )
            val shuffleExactText = stringResource(
                R.string.v448c_car_shuffle_exact_order,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(
                        min = CarControlSizes
                            .MIN_TOUCH_DP.dp,
                    )
                    .semantics(mergeDescendants = true) {
                        contentDescription =
                            shuffleStateText + ". " +
                                shuffleExactText
                        stateDescription =
                            shuffleStateText
                    }
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement =
                    Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Shuffle,
                    contentDescription = null,
                    modifier = Modifier.size(36.dp),
                    tint = if (shuffleEnabled) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme
                            .onSurfaceVariant
                    },
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = shuffleStateText,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = shuffleExactText,
                        style = MaterialTheme.typography
                            .bodyLarge,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * Car ±10s seek row (v4.51 Core 9): two large
 * thumb targets, media order LTR in RTL too, each
 * named in full for TalkBack. Disabled — visually
 * and in semantics, with the reason under them —
 * on a stream or an unknown duration, by
 * [CarSeekPolicy]; the jump itself is the caller's
 * SeekSkipPolicy clamp.
 */
@Composable
private fun CarSeekRow(
    hasLibrarySong: Boolean,
    hasStreamFace: Boolean,
    durationMs: Long,
    onSeekBy: (Long) -> Unit,
) {
    val reason = CarSeekPolicy.disabledReason(
        hasLibrarySong, hasStreamFace, durationMs,
    )
    val backLabel = stringResource(
        R.string.now_playing_skip_back_10,
    )
    val forwardLabel = stringResource(
        R.string.now_playing_skip_forward_10,
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MediaLtr {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement =
                    Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        onSeekBy(-SeekSkipPolicy.SKIP_MS)
                    },
                    enabled = reason == null,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(
                            min = CarControlSizes
                                .MIN_TOUCH_DP.dp,
                        )
                        .semantics {
                            contentDescription = backLabel
                        },
                ) {
                    Icon(
                        imageVector = Icons.Filled.Replay10,
                        contentDescription = null,
                        modifier = Modifier.size(36.dp),
                    )
                    Text(
                        // Localized visible label
                        // (v4.52 Extra), not a bare
                        // "-10s" in an Urdu app.
                        text = backLabel,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .padding(start = 8.dp),
                    )
                }
                OutlinedButton(
                    onClick = {
                        onSeekBy(SeekSkipPolicy.SKIP_MS)
                    },
                    enabled = reason == null,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(
                            min = CarControlSizes
                                .MIN_TOUCH_DP.dp,
                        )
                        .semantics {
                            contentDescription = forwardLabel
                        },
                ) {
                    Icon(
                        imageVector = Icons.Filled.Forward10,
                        contentDescription = null,
                        modifier = Modifier.size(36.dp),
                    )
                    Text(
                        text = forwardLabel,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .padding(start = 8.dp),
                    )
                }
            }
        }
        if (reason != null) {
            Text(
                text = stringResource(
                    when (reason) {
                        CarSeekPolicy.DisabledReason.STREAM ->
                            R.string
                                .v451c_car_seek_stream_reason
                        CarSeekPolicy.DisabledReason
                            .UNKNOWN_DURATION ->
                            R.string
                                .v451c_car_seek_unknown_reason
                    },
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

/**
 * Car volume -/+ row (v4.52 Extra): two large
 * thumb targets stepping the music stream,
 * media order LTR in RTL too, each named in
 * full for TalkBack. The end the phone is
 * already at is disabled by [com.offerpk
 * .musicdownloader.playback.VolumeStepPolicy],
 * the same truth voice volume speaks.
 */
@Composable
private fun CarVolumeRow() {
    val context = LocalContext.current
    val audio = remember(context) {
        context.getSystemService(
            Context.AUDIO_SERVICE,
        ) as? AudioManager
    }
    var level by remember(audio) {
        mutableStateOf(
            audio?.getStreamVolume(
                AudioManager.STREAM_MUSIC,
            ) ?: 0,
        )
    }
    val max = audio?.getStreamMaxVolume(
        AudioManager.STREAM_MUSIC,
    ) ?: 0
    val downLabel = stringResource(
        R.string.v452c_car_volume_down,
    )
    val upLabel = stringResource(
        R.string.v452c_car_volume_up,
    )
    fun step(up: Boolean) {
        val manager = audio ?: return
        val outcome = com.offerpk.musicdownloader
            .playback.VolumeStepPolicy.decide(
                level, max, up,
            )
        if (outcome == com.offerpk.musicdownloader
                .playback.VolumeStepPolicy.Outcome
                .STEPPED
        ) {
            manager.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                if (up) {
                    AudioManager.ADJUST_RAISE
                } else {
                    AudioManager.ADJUST_LOWER
                },
                0,
            )
            level = manager.getStreamVolume(
                AudioManager.STREAM_MUSIC,
            )
        }
    }
    MediaLtr {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement =
                Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(
                onClick = { step(up = false) },
                enabled = com.offerpk.musicdownloader
                    .playback.VolumeStepPolicy.decide(
                        level, max, up = false,
                    ) == com.offerpk.musicdownloader
                    .playback.VolumeStepPolicy.Outcome
                    .STEPPED,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(
                        min = CarControlSizes
                            .MIN_TOUCH_DP.dp,
                    )
                    .semantics {
                        contentDescription = downLabel
                    },
            ) {
                Text(
                    text = downLabel,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            OutlinedButton(
                onClick = { step(up = true) },
                enabled = com.offerpk.musicdownloader
                    .playback.VolumeStepPolicy.decide(
                        level, max, up = true,
                    ) == com.offerpk.musicdownloader
                    .playback.VolumeStepPolicy.Outcome
                    .STEPPED,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(
                        min = CarControlSizes
                            .MIN_TOUCH_DP.dp,
                    )
                    .semantics {
                        contentDescription = upLabel
                    },
            ) {
                Text(
                    text = upLabel,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

/**
 * The big Play-list button (v4.49 Core 10): one shared
 * face for the nothing-playing card and the stream
 * face, always labelled with the exact section list it
 * plays ("Play Songs favourites"), so it can never be
 * mistaken for the stream's pause/resume above it.
 */
@Composable
private fun CarPlayListButton(
    playListLabel: com.offerpk.musicdownloader.playback.CarLabel,
    canPlayList: Boolean,
    onPlayList: () -> Unit,
) {
    Button(
        onClick = onPlayList,
        enabled = canPlayList,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = CarControlSizes.PLAY_BUTTON_DP.dp)
            .semantics {
                contentDescription = carTalkBack(playListLabel)
            },
    ) {
        Icon(
            imageVector = Icons.Filled.PlayArrow,
            contentDescription = null,
            modifier = Modifier.size(40.dp),
        )
        Column(
            modifier = Modifier.padding(start = 12.dp),
        ) {
            Text(
                text = carTalkBack(playListLabel),
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
            )
            if (!EffectiveAppLanguage.isUrdu()) {
                Text(
                    text = playListLabel.urduScript,
                    fontSize = 15.sp,
                )
            }
        }
    }
}

@Composable
private fun CarSwitchRow(
    title: String,
    urduScript: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    // v3.72: the whole 72dp row is the touch target, not
    // just the small switch thumb — a glance-and-tap anywhere
    // on the row toggles, and the switch itself is display
    // only so one tap can never toggle twice.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = CarControlSizes.MIN_TOUCH_DP.dp)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .semantics {
                // TalkBack: localized title, plus the
                // Urdu-script line only in an English app
                // (in Urdu the title already says it).
                contentDescription = if (
                    EffectiveAppLanguage.isUrdu()
                ) {
                    title
                } else {
                    title + ". " + urduScript
                }
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
            )
            if (!EffectiveAppLanguage.isUrdu()) {
                Text(
                    text = urduScript,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
        )
    }
}

private fun sectionStringRes(category: ContentCategory): Int =
    when (category) {
        ContentCategory.SONGS -> R.string.auto_section_songs
        ContentCategory.NAAT -> R.string.auto_section_naat
        ContentCategory.QAWWALI -> R.string.auto_section_qawwali
    }

private fun listKindStringRes(kind: CarListKind): Int = when (kind) {
    CarListKind.FAVOURITES -> R.string.car_list_favourites
    CarListKind.RECENT -> R.string.car_list_recent
    CarListKind.ALL -> R.string.car_list_all
}
