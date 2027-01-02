package com.offerpk.musicdownloader

import androidx.activity.enableEdgeToEdge
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.compose.foundation.layout.heightIn
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ContentCategoryClassifier
import com.offerpk.musicdownloader.data.Library
import com.offerpk.musicdownloader.download.DownloadState
import com.offerpk.musicdownloader.download.DownloadViewModel
import com.offerpk.musicdownloader.download.FacebookViewModel
import com.offerpk.musicdownloader.download.PodcastQueueJobs
import com.offerpk.musicdownloader.download.PodcastSubscriptionPlanner
import com.offerpk.musicdownloader.download.PodcastState
import com.offerpk.musicdownloader.download.PodcastViewModel
import com.offerpk.musicdownloader.download.ShareDownloadOutcome
import com.offerpk.musicdownloader.download.TikTokViewModel
import com.offerpk.musicdownloader.download.WaitingJobs
import com.offerpk.musicdownloader.download.extractFacebookUrl
import com.offerpk.musicdownloader.download.extractTikTokUrl
import com.offerpk.musicdownloader.download.extractYouTubeUrl
import com.offerpk.musicdownloader.playback.BluetoothReceiver
import com.offerpk.musicdownloader.playback.PlayerController
import com.offerpk.musicdownloader.playback.StreamKind
import com.offerpk.musicdownloader.playback.StreamRecoveryPolicy
import com.offerpk.musicdownloader.podcast.PodcastLanguage
import com.offerpk.musicdownloader.podcast.PodcastUrduController
import com.offerpk.musicdownloader.playback.CarConnectSettings
import com.offerpk.musicdownloader.playback.CarStreamFacePolicy
import com.offerpk.musicdownloader.playback.CarStreamKind
import com.offerpk.musicdownloader.playback.EXTRA_OPEN_CAR_MODE
import com.offerpk.musicdownloader.playback.EXTRA_OPEN_NOW_PLAYING
import com.offerpk.musicdownloader.playback.EXTRA_PLAYBACK_TAP_DESTINATION
import com.offerpk.musicdownloader.playback.PlaybackTapDestination
import com.offerpk.musicdownloader.playback.PlaybackTapRoutingPolicy
import com.offerpk.musicdownloader.widget.NowPlayingWidgetBridge
import com.offerpk.musicdownloader.widget.WidgetCategory
import com.offerpk.musicdownloader.data.EXTRA_OPEN_DESTINATION
import com.offerpk.musicdownloader.data.NotificationDestination
import com.offerpk.musicdownloader.data.NotificationDestinationPolicy
import com.offerpk.musicdownloader.playback.carOpenOnLaunch
import com.offerpk.musicdownloader.search.DiscoverViewModel
import com.offerpk.musicdownloader.search.SearchResultsPolicy
import com.offerpk.musicdownloader.search.SearchUiState
import com.offerpk.musicdownloader.search.SearchViewModel
import com.offerpk.musicdownloader.ui.Default100ActionResult
import com.offerpk.musicdownloader.ui.DiagnosticsScreen
import com.offerpk.musicdownloader.ui.DiscoverScreen
import com.offerpk.musicdownloader.ui.DownloadScreen
import com.offerpk.musicdownloader.ui.DownloadsQueueScreen
import com.offerpk.musicdownloader.ui.EqualizerScreen
import com.offerpk.musicdownloader.ui.TrimmerScreen
import com.offerpk.musicdownloader.ui.FacebookScreen
import com.offerpk.musicdownloader.ui.PodcastScreen
import com.offerpk.musicdownloader.ui.TikTokScreen
import com.offerpk.musicdownloader.ui.LibraryDetailScreen
import com.offerpk.musicdownloader.ui.LibraryHealthScreen
import com.offerpk.musicdownloader.ui.StorageAnalyzerScreen
import com.offerpk.musicdownloader.ui.LibraryScreen
import com.offerpk.musicdownloader.ui.LyricsSheet
import com.offerpk.musicdownloader.ui.CarModeScreen
import com.offerpk.musicdownloader.ui.LibraryViewModel
import com.offerpk.musicdownloader.ui.MainBottomBar
import com.offerpk.musicdownloader.ui.MusicDownloaderTheme
import com.offerpk.musicdownloader.ui.ThemeStudioConfig
import com.offerpk.musicdownloader.ui.NowPlayingScreen
import com.offerpk.musicdownloader.ui.AmbientMixerHolder
import com.offerpk.musicdownloader.ui.ToolsNewTab
import com.offerpk.musicdownloader.ui.ToolsStudioNewScreen
import com.offerpk.musicdownloader.ui.PlayerViewModel
import com.offerpk.musicdownloader.ui.PreviewScreen
import com.offerpk.musicdownloader.ui.SearchScreen
import com.offerpk.musicdownloader.ui.BatteryGuideDialog
import com.offerpk.musicdownloader.ui.BatteryGuidePolicy
import com.offerpk.musicdownloader.ui.Tab
import com.offerpk.musicdownloader.ui.isIgnoringBatteryOptimizations
import com.offerpk.musicdownloader.ui.openBatterySettings
import com.offerpk.musicdownloader.ui.AiNavRouting
import com.offerpk.musicdownloader.ui.PodcastUrduDriverAction
import com.offerpk.musicdownloader.ui.PodcastUrduDriverPolicy
import com.offerpk.musicdownloader.ui.LibraryLandingRequest
import com.offerpk.musicdownloader.ui.DownloadAnchor
import com.offerpk.musicdownloader.ui.DownloadAnchors
import com.offerpk.musicdownloader.ui.ToolsDestination
import com.offerpk.musicdownloader.ui.ToolsStudioScreen
import com.offerpk.musicdownloader.ui.VoiceFeedback
import com.offerpk.musicdownloader.ui.namedPlayDenialFeedback
import com.offerpk.musicdownloader.playback.VoiceCommand
import com.offerpk.musicdownloader.playback.VoiceParseResult
import com.offerpk.musicdownloader.playback.VoicePlaybackPolicy
import com.offerpk.musicdownloader.playback.VoiceRefusal
import com.offerpk.musicdownloader.ui.UpdateDialog
import com.offerpk.musicdownloader.update.UpdateState
import com.offerpk.musicdownloader.update.UpdateViewModel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    // v4.32 in-app language, applied before any UI.
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(
            com.offerpk.musicdownloader.data
                .AppLanguageContext.wrap(newBase),
        )
    }

    private lateinit var app: MusicApp
    private lateinit var factory: AppViewModelFactory

    // A share (ACTION_SEND): the link to prefill, which tab it belongs
    // to, and whether the download should start by itself (only when a
    // real YouTube, Facebook or TikTok URL was found in the shared text).
    private var sharedLink by mutableStateOf<String?>(null)
    private var sharedTab by mutableStateOf<Tab?>(null)
    private var sharedAutoDownload by mutableStateOf(false)

    // A launcher long-press shortcut (Songs / Naat / Qawwali /
    // Download): where to land. Navigation only -- a shortcut never
    // starts playback. Null when this launch was not a shortcut.
    private var shortcutTarget by mutableStateOf<ShortcutTarget?>(null)

    // Car Bluetooth connected with "open Car Mode" explicitly on:
    // land on the dashboard. Navigation only — whether music
    // also starts is the separate auto-play setting's decision.
    private var openCarModeRequest by mutableStateOf(false)

    // Notification / lock-screen / live-widget body tap
    // (v4.44, routed v4.49 Core 10): land on the live
    // session's own face — Now Playing, Podcast tab,
    // radio section or preview screen — with a nonce so
    // the same destination tapped twice lands twice.
    // Navigation only — playback is never started,
    // stopped or switched by this.
    private var openPlaybackTapRequest by
        mutableStateOf<Pair<PlaybackTapDestination, Int>?>(null)
    private var openPlaybackTapNonce = 0

    // Notification destination (v4.45): the screen the
    // tapped notification is about, with a nonce so the
    // same destination tapped twice lands twice. Unknown
    // values never reach here (generic open). Navigation
    // only — never starts playback or a download.
    private var openDestinationRequest by
        mutableStateOf<Pair<NotificationDestination, Int>?>(null)
    private var openDestinationNonce = 0

    private val bluetoothPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            // Asked once, whatever the answer: a denial must not turn
            // into a prompt on every launch. Denied simply means
            // Bluetooth auto-play does not start by itself; everything
            // else keeps working, and the permission can still be
            // granted later from system Settings.
            app.settings.bluetoothPermissionAsked = true
        }

    // Guards the Bluetooth ask below: it can be reached both from
    // onCreate and from the notification result (e.g. the process died
    // with the notification dialog up), but must launch only once.
    private var bluetoothPermissionRequested = false

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            // Denied: playback still works, only the media notification /
            // lock-screen controls stay hidden. Bluetooth is asked next,
            // once this dialog has settled, so the two never overlap.
            requestBluetoothPermissionIfNeeded()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // v3.80 edge-to-edge: overlays pad safeDrawing.
        enableEdgeToEdge()
        app = application as MusicApp
        factory = AppViewModelFactory(app)
        handleShareIntent(intent)
        handleShortcutIntent(intent)
        handleCarModeIntent(intent)
        handleNowPlayingIntent(intent)
        handleDestinationIntent(intent)
        requestNotificationPermissionOnce()
        setContent {
            // Theme Studio (v2.81): read once from settings, then
            // every change in Settings applies live and is saved.
            var themeConfig by remember {
                mutableStateOf(
                    ThemeStudioConfig.decode(app.settings.themeStudioRaw),
                )
            }
            MusicDownloaderTheme(config = themeConfig) {
                MainScreen(
                    themeConfig = themeConfig,
                    onThemeConfigChange = { updated ->
                        themeConfig = updated
                        app.settings.themeStudioRaw = updated.encode()
                    },
                    app = app,
                    factory = factory,
                    sharedLink = sharedLink,
                    sharedTab = sharedTab,
                    sharedAutoDownload = sharedAutoDownload,
                    onSharedLinkConsumed = {
                        sharedLink = null
                        sharedTab = null
                        sharedAutoDownload = false
                    },
                    shortcutTarget = shortcutTarget,
                    onShortcutConsumed = { shortcutTarget = null },
                    openCarModeRequest = openCarModeRequest,
                    onCarModeRequestConsumed = {
                        openCarModeRequest = false
                    },
                    openPlaybackTapRequest =
                        openPlaybackTapRequest,
                    onPlaybackTapRequestConsumed = {
                        openPlaybackTapRequest = null
                    },
                    openDestinationRequest =
                        openDestinationRequest,
                    onDestinationRequestConsumed = {
                        openDestinationRequest = null
                    },
                )
            }
        }
    }

    // singleTop: a share while the app is already running arrives here
    // instead of stacking a second activity on top.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
        handleShortcutIntent(intent)
        handleCarModeIntent(intent)
        handleNowPlayingIntent(intent)
        handleDestinationIntent(intent)
    }

    /**
     * A notification destination (v4.45), cold start and
     * onNewIntent alike: parse exact, unknown = generic
     * open (no request), known = land once and consume.
     */
    private fun handleDestinationIntent(intent: Intent?) {
        val destination = NotificationDestinationPolicy.parse(
            intent?.getStringExtra(EXTRA_OPEN_DESTINATION),
        ) ?: return
        openDestinationNonce++
        openDestinationRequest =
            destination to openDestinationNonce
    }

    /** A car-connect open request: show the dashboard, play nothing. */
    private fun handleCarModeIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_CAR_MODE, false) == true) {
            openCarModeRequest = true
        }
    }

    /**
     * A session-activity / live-widget open request:
     * land on that session's own face, play nothing.
     * The destination extra (v4.49) names the face; a
     * request without one (an older pending intent)
     * keeps the v4.44 Now Playing landing, reconciled
     * against the live session in MainScreen so a
     * stream still never hits the "no song" dead-end.
     * The empty widget never sends this extra, so it
     * still opens the app only.
     */
    private fun handleNowPlayingIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(
                EXTRA_OPEN_NOW_PLAYING, false,
            ) == true
        ) {
            val destination = PlaybackTapRoutingPolicy
                .parseExtra(
                    intent.getStringExtra(
                        EXTRA_PLAYBACK_TAP_DESTINATION,
                    ),
                ) ?: PlaybackTapDestination.NOW_PLAYING
            openPlaybackTapNonce++
            openPlaybackTapRequest =
                destination to openPlaybackTapNonce
        }
    }

    /**
     * A share (ACTION_SEND, text/plain): the shared text holds the video
     * link (sometimes with the title on the line above it). A real
     * YouTube, Facebook or TikTok URL starts downloading by itself on
     * its own tab — sharing to a downloader is explicit intent.
     * Anything else just lands in the Download link field for the user
     * to fix. When the text holds more than one kind of link, the one
     * that appears first wins.
     */
    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        if (intent.type != "text/plain") return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        if (text.isEmpty()) return
        val youTubeUrl = extractYouTubeUrl(text)
        val facebookUrl = extractFacebookUrl(text)
        val tikTokUrl = extractTikTokUrl(text)
        val first = listOfNotNull(
            youTubeUrl?.let { Triple(it, Tab.DOWNLOAD, text.indexOfFirstYouTube()) },
            facebookUrl?.let { Triple(it, Tab.FACEBOOK, text.indexOfFirstFacebook()) },
            tikTokUrl?.let { Triple(it, Tab.TIKTOK, text.indexOfFirstTikTok()) },
        ).minByOrNull { it.third }
        if (first != null) {
            sharedTab = first.second
            sharedLink = first.first
            sharedAutoDownload = true
        } else {
            sharedTab = Tab.DOWNLOAD
            sharedLink = text
            sharedAutoDownload = false
        }
    }

    /**
     * A launcher shortcut: remember where it should land and let
     * MainScreen navigate there. An unknown target parses to HOME
     * (the normal Download tab); a non-shortcut intent parses to
     * null and changes nothing. Nothing here touches playback.
     */
    private fun handleShortcutIntent(intent: Intent?) {
        val target = AppShortcut.parse(
            intent?.action,
            intent?.getStringExtra(AppShortcut.EXTRA_TARGET),
        ) ?: return
        shortcutTarget = target
    }

    private fun String.indexOfFirstYouTube(): Int {
        val idx = indexOf("youtube.com", ignoreCase = true)
            .takeIf { it >= 0 } ?: indexOf("youtu.be", ignoreCase = true)
        return if (idx < 0) Int.MAX_VALUE else idx
    }

    private fun String.indexOfFirstFacebook(): Int {
        val idx = indexOf("facebook.com", ignoreCase = true)
            .takeIf { it >= 0 } ?: indexOf("fb.watch", ignoreCase = true)
        return if (idx < 0) Int.MAX_VALUE else idx
    }

    private fun String.indexOfFirstTikTok(): Int {
        val idx = indexOf("tiktok.com", ignoreCase = true)
        return if (idx < 0) Int.MAX_VALUE else idx
    }

    /**
     * POST_NOTIFICATIONS is a runtime permission on Android 13+; without
     * it the media notification and lock-screen controls never show.
     * Asked only once ever (remembered in SharedPreferences) so a "no"
     * is respected on every later launch — playback works either way.
     * When there is nothing to ask (older Android, already granted, or
     * already asked once), Bluetooth is asked straight away instead.
     */
    private fun requestNotificationPermissionOnce() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            requestBluetoothPermissionIfNeeded()
            return
        }
        val prefs = getSharedPreferences(PERMISSION_PREFS, Context.MODE_PRIVATE)
        val alreadyGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (alreadyGranted || prefs.getBoolean(KEY_NOTIFICATION_PERMISSION_ASKED, false)) {
            requestBluetoothPermissionIfNeeded()
            return
        }
        // Remember before launching: if the process dies with the dialog
        // up, the next launch must not ask again.
        prefs.edit().putBoolean(KEY_NOTIFICATION_PERMISSION_ASKED, true).apply()
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    /**
     * BLUETOOTH_CONNECT is a runtime permission on Android 12+. Ask at
     * most once, and only while a car-connect feature (auto-play or
     * open Car Mode) is explicitly switched on: if the user said no
     * (or turned both off), never nag again on later launches.
     */
    private fun requestBluetoothPermissionIfNeeded() {
        if (bluetoothPermissionRequested) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (!app.settings.bluetoothAutoplay &&
            !app.settings.carModeOpenOnBluetooth
        ) return
        if (app.settings.bluetoothPermissionAsked) return
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.BLUETOOTH_CONNECT,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            bluetoothPermissionRequested = true
            bluetoothPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        }
    }

    private companion object {
        const val PERMISSION_PREFS = "permission_requests"
        const val KEY_NOTIFICATION_PERMISSION_ASKED = "notification_permission_asked"
    }
}

@Composable
private fun MainScreen(
    themeConfig: ThemeStudioConfig = ThemeStudioConfig.DEFAULT,
    onThemeConfigChange: (ThemeStudioConfig) -> Unit = {},
    app: MusicApp,
    factory: AppViewModelFactory,
    sharedLink: String?,
    sharedTab: Tab?,
    sharedAutoDownload: Boolean,
    onSharedLinkConsumed: () -> Unit,
    shortcutTarget: ShortcutTarget?,
    onShortcutConsumed: () -> Unit,
    openCarModeRequest: Boolean,
    onCarModeRequestConsumed: () -> Unit,
    openPlaybackTapRequest:
        Pair<PlaybackTapDestination, Int>? = null,
    onPlaybackTapRequestConsumed: () -> Unit = {},
    openDestinationRequest:
        Pair<NotificationDestination, Int>? = null,
    onDestinationRequestConsumed: () -> Unit = {},
) {
    val libraryViewModel: LibraryViewModel = viewModel(factory = factory)
    val downloadViewModel: DownloadViewModel = viewModel(factory = factory)
    val facebookViewModel: FacebookViewModel = viewModel(factory = factory)
    val tiktokViewModel: TikTokViewModel = viewModel(factory = factory)
    val podcastViewModel: PodcastViewModel = viewModel(factory = factory)
    val playerViewModel: PlayerViewModel = viewModel(factory = factory)

    // Podcast Urdu single controller (v3.71 core 8): owned
    // here, above the tab switch and every overlay return
    // below, so leaving the Podcast tab or backgrounding the
    // app never shuts Urdu down or strands the ducked
    // original volume. The Podcast screen only observes and
    // commands this one instance. Shutdown happens only when
    // this root composition itself goes away (activity end).
    val podcastTransport = remember(app) {
        PlayerController(app, app.repository)
    }
    val podcastUrduController = remember(app, podcastTransport) {
        PodcastUrduController(app) { volume ->
            podcastTransport.setVolume(volume)
        }
    }
    DisposableEffect(podcastTransport, podcastUrduController) {
        podcastTransport.connect()
        onDispose {
            podcastUrduController.shutdown()
            podcastTransport.disconnect()
        }
    }
    // Urdu driver loop: reads the saved language/volume and
    // the player clock from flows (never lifecycle-collected
    // UI state), so pause, seek, speed, stop, language change
    // and a song taking over all land here on any tab and in
    // the background. Decision is pure (PodcastUrduDriverPolicy);
    // a Fallback stays bound, so it is never retried in a loop.
    LaunchedEffect(podcastUrduController) {
        while (true) {
            val track = (podcastViewModel.state.value
                as? PodcastState.Playing)?.track
            when (PodcastUrduDriverPolicy.decide(
                urduChosen = app.settings.podcastLanguage ==
                    PodcastLanguage.URDU,
                playingVideoId = track?.videoId,
                podcastStreamActive =
                    playerViewModel.podcast.value != null,
                playerPodcastVideoId =
                    playerViewModel.podcast.value?.videoId,
                activeVideoId = podcastUrduController.activeVideoId,
            )) {
                PodcastUrduDriverAction.START_AND_TICK -> {
                    if (track != null) {
                        podcastUrduController.start(
                            track.videoId,
                            app.settings.podcastUrduOriginalVolume,
                        )
                    }
                    podcastUrduController.onTick(
                        playerViewModel.positionMs.value,
                        playerViewModel.isPlaying.value,
                        playerViewModel.playbackSpeed.value,
                    )
                }
                PodcastUrduDriverAction.TICK -> {
                    podcastUrduController.setVolumeChoice(
                        app.settings.podcastUrduOriginalVolume,
                    )
                    podcastUrduController.onTick(
                        playerViewModel.positionMs.value,
                        playerViewModel.isPlaying.value,
                        playerViewModel.playbackSpeed.value,
                    )
                }
                PodcastUrduDriverAction.STOP ->
                    podcastUrduController.stop()
                PodcastUrduDriverAction.IDLE -> Unit
            }
            delay(250L)
        }
    }
    val searchViewModel: SearchViewModel = viewModel(factory = factory)
    val discoverViewModel: DiscoverViewModel = viewModel(factory = factory)
    val updateViewModel: UpdateViewModel = viewModel(factory = factory)
    // UI-only state is collected lifecycle-aware: collection pauses
    // while the app is in the background and resumes with the latest
    // value on return. The flows below that stay on plain
    // collectAsState() drive background machinery — a podcast or
    // preview request resolving, a player error mid-stream (its
    // recovery reads positionMs), the player connection, and the
    // external-stop sync must all keep working with the app
    // backgrounded, so pausing them would change behaviour.
    val updateState by updateViewModel.state.collectAsStateWithLifecycle()
    val updateDownloadHidden by
        updateViewModel.downloadDialogHidden.collectAsStateWithLifecycle()

    val songs by libraryViewModel.songs.collectAsStateWithLifecycle()
    val trashedSongs by libraryViewModel.trashedSongs
        .collectAsStateWithLifecycle()
    val favourites by libraryViewModel.favourites.collectAsStateWithLifecycle()
    val libraries by libraryViewModel.libraries.collectAsStateWithLifecycle()
    val autoSortRunning by libraryViewModel.autoSortRunning
        .collectAsStateWithLifecycle()
    val autoSortResult by libraryViewModel.autoSortResult
        .collectAsStateWithLifecycle()
    val canUndoMove by libraryViewModel.canUndoMove
        .collectAsStateWithLifecycle()
    val moveUndoRunning by libraryViewModel.moveUndoRunning
        .collectAsStateWithLifecycle()
    val moveUndoMessage by libraryViewModel.moveUndoMessage
        .collectAsStateWithLifecycle()
    val playlistMessage by libraryViewModel.playlistMessage
        .collectAsStateWithLifecycle()
    val bulkMessage by libraryViewModel.bulkMessage
        .collectAsStateWithLifecycle()
    val bulkRunning by libraryViewModel.bulkRunning
        .collectAsStateWithLifecycle()
    val metadataMessage by libraryViewModel.metadataMessage
        .collectAsStateWithLifecycle()
    val metadataRunning by libraryViewModel.metadataRunning
        .collectAsStateWithLifecycle()
    val canUndoMetadata by libraryViewModel.canUndoMetadata
        .collectAsStateWithLifecycle()
    val missingFileSongIds by libraryViewModel.missingFileSongIds
        .collectAsStateWithLifecycle()
    val duplicateReview by libraryViewModel.duplicateReview
        .collectAsStateWithLifecycle()
    val duplicateMessage by libraryViewModel.duplicateMessage
        .collectAsStateWithLifecycle()
    val movedDuplicates by libraryViewModel.movedDuplicates
        .collectAsStateWithLifecycle()
    val movedMessage by libraryViewModel.movedMessage
        .collectAsStateWithLifecycle()
    val relinkState by libraryViewModel.relink
        .collectAsStateWithLifecycle()
    val relinkMessage by libraryViewModel.relinkMessage
        .collectAsStateWithLifecycle()
    val renameState by libraryViewModel.publicRename
        .collectAsStateWithLifecycle()
    val renameMessage by libraryViewModel.publicRenameMessage
        .collectAsStateWithLifecycle()
    val currentSong by playerViewModel.currentSong.collectAsStateWithLifecycle()
    val isPlaying by playerViewModel.isPlaying.collectAsStateWithLifecycle()
    val positionMs by playerViewModel.positionMs.collectAsState()
    val playbackSpeed by playerViewModel.playbackSpeed.collectAsState()
    val durationMs by playerViewModel.durationMs.collectAsStateWithLifecycle()
    // Repeat counting lives in PlaybackService (accurate screen-locked
    // / in the car); the UI only observes the badge it publishes.
    val queue by playerViewModel.queue.collectAsStateWithLifecycle()
    val currentIndex by playerViewModel.currentIndex.collectAsStateWithLifecycle()
    val repeatAll by playerViewModel.repeatAll.collectAsStateWithLifecycle()
    val repeatMode by playerViewModel.repeatMode.collectAsStateWithLifecycle()
    val playbackStateNow by playerViewModel.playbackState
        .collectAsStateWithLifecycle()
    // v4.36: same AI-tag answer as the Library, for
    // Now Playing + mini player pills.
    val aiTaggedKeysNow = remember(songs) {
        com.offerpk.musicdownloader.ai.AiTagPolicy.taggedKeys(
            com.offerpk.musicdownloader.ai
                .AiSongsStore(app).load().entries,
        )
    }
    val shuffleEnabled by playerViewModel.shuffleEnabled.collectAsStateWithLifecycle()
    val transportNow = com.offerpk.musicdownloader.playback
        .TransportAvailabilityPolicy.availability(
            queueSize = queue.size,
            currentIndex = currentIndex,
            repeatMode = repeatMode,
            shuffleEnabled = shuffleEnabled,
            positionMs = positionMs,
        )
    val surround8dEnabled by playerViewModel.surround8dEnabled.collectAsStateWithLifecycle()
    val sleepTimerMinutes by playerViewModel.sleepTimerMinutes.collectAsStateWithLifecycle()
    val sleepRemainingMs by playerViewModel.sleepRemainingMs.collectAsStateWithLifecycle()
    val sleepEndOfTrack by playerViewModel.sleepEndOfTrack.collectAsStateWithLifecycle()
    val sleepFinishTrack by playerViewModel.sleepFinishTrack.collectAsStateWithLifecycle()
    // Ambient sleep fade (v4.41): one trigger when
    // the remaining time enters the window, restore
    // on extend/cancel/handover — never a restart
    // per tick, never ambient dying under a timer
    // that no longer ends.
    var ambientFadeTriggered by remember {
        mutableStateOf(false)
    }
    var ambientPreviousRemaining by remember {
        mutableStateOf<Long?>(null)
    }
    LaunchedEffect(sleepRemainingMs) {
        val decision = com.offerpk.musicdownloader
            .playback.AmbientSleepFadePolicy.decide(
                previousRemainingMs =
                    ambientPreviousRemaining,
                remainingMs = sleepRemainingMs,
                triggered = ambientFadeTriggered,
            )
        ambientFadeTriggered = decision.triggered
        ambientPreviousRemaining = sleepRemainingMs
        when (decision.action) {
            com.offerpk.musicdownloader.playback
                .AmbientSleepFadePolicy.Action.START_FADE ->
                sleepRemainingMs?.let { remaining ->
                    AmbientMixerHolder.mixer
                        .fadeOutAndStop(remaining)
                }
            com.offerpk.musicdownloader.playback
                .AmbientSleepFadePolicy.Action.RESTORE ->
                AmbientMixerHolder.mixer
                    .cancelSleepFadeAndRestore()
            com.offerpk.musicdownloader.playback
                .AmbientSleepFadePolicy.Action.NONE -> Unit
        }
    }
    val bookmarks by playerViewModel.bookmarks.collectAsStateWithLifecycle()
    val queueHistory by playerViewModel.queueHistory
        .collectAsStateWithLifecycle()
    val abLoop by playerViewModel.abLoop.collectAsStateWithLifecycle()
    val pendingLoopStartMs by playerViewModel.pendingLoopStartMs
        .collectAsStateWithLifecycle()
    val isConnected by playerViewModel.isConnected.collectAsState()
    val preview by playerViewModel.preview.collectAsStateWithLifecycle()
    val podcast by playerViewModel.podcast.collectAsState()
    val podcastState by podcastViewModel.state.collectAsState()
    val podcastPlayRequest by podcastViewModel.playRequest.collectAsState()
    val playerError by playerViewModel.playerError.collectAsState()
    val radioStation by playerViewModel.radio.collectAsState()
    val previewRequest by searchViewModel.previewRequest.collectAsState()
    val previewError by searchViewModel.previewError.collectAsState()
    val previewRecovering by searchViewModel.previewRecovering
        .collectAsState()
    val searchState by searchViewModel.state.collectAsStateWithLifecycle()
    val downloadState by downloadViewModel.state.collectAsStateWithLifecycle()
    val heldJobs by downloadViewModel.heldJobs.collectAsStateWithLifecycle()
    val podcastEpisodes by podcastViewModel.episodes
        .collectAsStateWithLifecycle()
    val podcastWifiShowScores by podcastViewModel
        .wifiShowScores.collectAsStateWithLifecycle()
    val podcastSubscriptions by podcastViewModel.subscriptions
        .collectAsStateWithLifecycle()
    val subscriptionChecking by podcastViewModel
        .subscriptionChecking.collectAsStateWithLifecycle()
    val subscriptionProgress by podcastViewModel
        .subscriptionCheckProgress.collectAsStateWithLifecycle()
    val facebookState by facebookViewModel.state.collectAsStateWithLifecycle()
    val tiktokState by tiktokViewModel.state.collectAsStateWithLifecycle()

    var tab by rememberSaveable { mutableStateOf(Tab.DOWNLOAD) }
    var showCarMode by rememberSaveable { mutableStateOf(false) }
    // Car-connect switches shown on the dashboard (hoisted:
    // hooks must not sit inside the showCarMode branch below).
    var carOpenOnConnect by rememberSaveable {
        mutableStateOf(app.settings.carModeOpenOnBluetooth)
    }
    var carAutoPlay by rememberSaveable {
        mutableStateOf(app.settings.bluetoothAutoplay)
    }
    var showNowPlaying by rememberSaveable { mutableStateOf(false) }
    // Sleep dim opt-in (v4.35), default off in settings.
    var sleepDimEnabled by remember {
        mutableStateOf(app.settings.sleepDimEnabled)
    }
    var showLyrics by rememberSaveable { mutableStateOf(false) }
    var showDownloads by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(showDownloads) {
        if (showDownloads) podcastViewModel.refreshEpisodeQueue()
    }

    // Missing backup songs download offer (v4.34): each
    // item goes to the YouTube engine in its own backup
    // category with no gate override — Wi-Fi, budget and
    // schedule hold exactly as for a manual link, and the
    // outcomes are counted as the engine answered.
    // AI items leave a pending tag mark BEFORE
    // submit (v4.45): one timestamp for every mark,
    // so a fast failure's terminal spend can never
    // miss it and leave a stale mark for a later
    // manual download to inherit. Non-accepted
    // outcomes' marks are spent synchronously in
    // this same call; an accepted mark waits and
    // the landing effect below applies it to the
    // exact pair.
    val backupMissingDownloadHandler = remember(app) {
        { plan: com.offerpk.musicdownloader.data
            .BackupMissingDownloadPlan ->
            val nowMs = System.currentTimeMillis()
            val aiPairs = plan.items
                .filter { it.isAiDownload }
                .map { it.videoId to it.category.name }
            val marksStore = com.offerpk.musicdownloader
                .data.PendingAiTagMarksStore(app)
            val markResult = marksStore.add(
                com.offerpk.musicdownloader.data
                    .PendingAiTagMarksPolicy
                    .preSubmitMarks(aiPairs, nowMs),
            )
            // v4.37 backup truth: a failed mark write
            // is recorded (counts only), never claimed
            // as saved.
            if (!markResult.writeOk) {
                com.offerpk.musicdownloader.diagnostics
                    .ErrorHistoryStore.record(
                        app,
                        "backup",
                        "AI tag marks could not be saved",
                        markResult.summaryLine,
                    )
            }
            val outcomes = plan.items.map { item ->
                item to app.downloadEngine.download(
                    item.watchUrl,
                    category = item.category,
                    // User-confirmed bulk offer: manual
                    // ask, no AI origin (v4.43).
                    manualAsk = true,
                )
            }
            // Synchronous spend (v4.45): marks for
            // outcomes the engine did not accept end
            // right here, at/after their one
            // pre-submit timestamp; accepted marks
            // and the other category stay untouched.
            val acceptedPairs = outcomes
                .filter { (item, outcome) ->
                    item.isAiDownload &&
                        com.offerpk.musicdownloader.data
                            .BackupMissingDownloadOutcomes
                            .accepted(outcome)
                }
                .map { (item, _) ->
                    item.videoId to item.category.name
                }
            val spendPairs = com.offerpk.musicdownloader
                .data.PendingAiTagMarksPolicy
                .pairsToSpendAfterSubmit(
                    aiPairs, acceptedPairs,
                )
            if (spendPairs.isNotEmpty()) {
                marksStore.spend(
                    spendPairs,
                    terminalAtMs = maxOf(
                        nowMs, System.currentTimeMillis(),
                    ),
                )
            }
            com.offerpk.musicdownloader.data
                .BackupMissingDownloadOutcomes
                .count(outcomes.map { it.second })
        }
    }
    // Pending AI-tag landing (v4.34): when a marked
    // (videoId, category) pair appears in the library,
    // restore its AI tag on that exact row and spend the
    // mark. Mark first, remove after — a failed write
    // keeps the mark for the next library change. Runs
    // on the first songs emission too, so a download
    // that landed while the app was closed still tags.
    LaunchedEffect(songs) {
        val presentPairs = songs
            .map { it.videoId to it.category }
            .toSet()
        if (presentPairs.isEmpty()) return@LaunchedEffect
        kotlinx.coroutines.withContext(
            kotlinx.coroutines.Dispatchers.IO,
        ) {
            val store = com.offerpk.musicdownloader.data
                .PendingAiTagMarksStore(app)
            val landed = com.offerpk.musicdownloader.data
                .PendingAiTagMarksPolicy
                .landed(store.load(), presentPairs)
            if (landed.isNotEmpty()) {
                val pairs = landed.map { it.pair }.toSet()
                app.repository.markAiDownloads(pairs)
                store.remove(pairs)
            }
        }
    }

    // One routing for batch and paste-auto downloads (v3.62):
    // only READY links queue, the category choice is preserved,
    // Auto keeps the title-hint Naat/Qawwali signal, and every
    // platform goes to its existing engine unchanged. A manual
    // batch opens Downloads as before; a pasted single link
    // stays on its screen with a clear started message.
    fun routeIntake(
        intake: com.offerpk.musicdownloader.download.BatchIntakeResult,
        openDownloads: Boolean,
    ) {
        intake.readyItems.forEach { item ->
            val url = item.normalizedUrl ?: return@forEach
            // v4.44: explicit batch category unchanged;
            // otherwise only unambiguous segmented-hint
            // evidence routes — conflicting Naat/Qawwali
            // evidence is null (real title classifies).
            val category = intake.category ?:
                com.offerpk.musicdownloader.download
                    .BatchLinkIntake.hintCategory(item.titleHint)
            when (item.platform) {
                com.offerpk.musicdownloader.download
                    .BatchPlatform.TIKTOK ->
                    tiktokViewModel.download(url, category)
                com.offerpk.musicdownloader.download
                    .BatchPlatform.FACEBOOK ->
                    facebookViewModel.download(url, category)
                com.offerpk.musicdownloader.download
                    .BatchPlatform.INSTAGRAM ->
                    app.downloadEngine.downloadSharedAudio(
                        url, "Instagram", category,
                    )
                com.offerpk.musicdownloader.download
                    .BatchPlatform.WEB ->
                    app.downloadEngine.downloadSharedAudio(
                        url, "Web link", category,
                    )
                else -> downloadViewModel.download(url, category)
            }
        }
        if (openDownloads) showDownloads = true
    }
    // Default 100 (v3.67): the video a Default-list preview
    // resolved to, so Download on that preview lands in Songs
    // for certain. Cleared when the preview closes.
    var default100PreviewVideoId by remember {
        mutableStateOf<String?>(null)
    }

    /**
     * Resolve one Default 100 entry through the existing search
     * engine. Only a certain title+artist match is accepted
     * (Default100Policy.pickBestMatch); no match means nothing
     * is previewed or downloaded on a guess. The download itself
     * then rides the existing engine with category Songs, so
     * quality, Wi-Fi, budget and schedule gates all apply.
     */
    suspend fun resolveDefault100(
        entry: com.offerpk.musicdownloader.data.Default100Entry,
    ): Pair<
        com.offerpk.musicdownloader.search.SearchResult?,
        Default100ActionResult,
        > {
        val results = app.searchEngine
            .search(entry.searchQuery, 10)
            .getOrElse {
                return null to Default100ActionResult.FAILED
            }
        val picked = com.offerpk.musicdownloader.data
            .Default100Policy.pickBestMatch(
                entry,
                results.map {
                    com.offerpk.musicdownloader.data
                        .Default100Candidate(
                            it.videoId, it.title, it.artist,
                            it.durationSec,
                        )
                },
            ) ?: return null to Default100ActionResult.NO_MATCH
        val result = results.firstOrNull {
            it.videoId == picked.videoId
        } ?: return null to Default100ActionResult.NO_MATCH
        return result to Default100ActionResult.STARTED
    }

    suspend fun default100Preview(
        entry: com.offerpk.musicdownloader.data.Default100Entry,
    ): Default100ActionResult {
        val (result, outcome) = resolveDefault100(entry)
        if (result == null) return outcome
        default100PreviewVideoId = result.videoId
        searchViewModel.preview(result)
        return Default100ActionResult.STARTED
    }

    suspend fun default100Download(
        entry: com.offerpk.musicdownloader.data.Default100Entry,
    ): Default100ActionResult {
        // Duplicate block first: already in the Library (Songs)
        // means Play, never a second download.
        val already = com.offerpk.musicdownloader.data
            .Default100Policy.libraryMatch(entry, songs)
        if (already != null) {
            return Default100ActionResult.ALREADY
        }
        val (result, outcome) = resolveDefault100(entry)
        if (result == null) return outcome
        // Bulk Stop race (v3.74): resolving is the slow part
        // and enqueueing is instant, so a Stop tapped while
        // the search ran must land HERE, before anything is
        // queued — never queue a song after the user stopped
        // the run. CancellationException reaches the batch
        // controller, which counts this entry not-checked;
        // downloads queued before Stop are untouched.
        currentCoroutineContext().ensureActive()
        return when (
            downloadViewModel.download(
                result.watchUrl,
                ContentCategory.SONGS,
                heldLabel = result.title,
            )
        ) {
            ShareDownloadOutcome.QUEUED,
            ShareDownloadOutcome.CHECKING_DUPLICATE,
            -> Default100ActionResult.STARTED
            ShareDownloadOutcome.WAITING_WIFI,
            ShareDownloadOutcome.WAITING_BUDGET,
            ShareDownloadOutcome.WAITING_SCHEDULE,
            ShareDownloadOutcome.HELD_SAVED,
            -> Default100ActionResult.WAITING
            ShareDownloadOutcome.ALREADY_QUEUED ->
                Default100ActionResult.ALREADY
            ShareDownloadOutcome.PAUSED_NOT_SAVED,
            ShareDownloadOutcome.HELD_REFUSED_FULL,
            ShareDownloadOutcome.NOT_STARTED,
            -> Default100ActionResult.FAILED
        }
    }

    var showDiagnostics by rememberSaveable { mutableStateOf(false) }
    var showLibraryHealth by rememberSaveable { mutableStateOf(false) }
    var showStorageAnalyzer by rememberSaveable { mutableStateOf(false) }
    // Tools & Studio hub (v3.32): one more door to the
    // existing tools/settings; nothing moves or is removed.
    var showToolsHub by rememberSaveable { mutableStateOf(false) }
    // Back-to-hub (v3.71): an overlay opened FROM the Tools
    // hub returns to the hub on Back (button or system),
    // instead of dropping the user on the tab underneath.
    // Overlays opened anywhere else keep their old Back.
    var overlayReturnToHub by rememberSaveable {
        mutableStateOf(false)
    }
    // Back-to-hub card focus (v3.86): remember the card
    // that opened the overlay; explicit returns focus it
    // again, fresh hub opens never jump focus.
    var lastHubEntryId by rememberSaveable {
        mutableStateOf<String?>(null)
    }
    var hubFocusNonce by rememberSaveable {
        mutableIntStateOf(0)
    }
    var hubFocusPending by rememberSaveable {
        mutableStateOf(false)
    }
    fun returnToHub() {
        hubFocusPending = true
        hubFocusNonce++
        showToolsHub = true
    }
    fun returnToHubIfNeeded() {
        if (overlayReturnToHub) {
            overlayReturnToHub = false
            returnToHub()
        }
    }
    var showAiHome by rememberSaveable { mutableStateOf(false) }
    // Exact-landing requests (v3.70 NAV): each deep link
    // carries a growing nonce; the target screen lands
    // exactly (scroll anchor / filter+section / language)
    // once and consumes it. Navigation only — landing
    // never starts playback or a download.
    var geminiSettingsRequest by rememberSaveable {
        mutableIntStateOf(0)
    }
    var libraryLandingRequest by remember {
        mutableStateOf<LibraryLandingRequest?>(null)
    }
    var libraryLandingNonce by rememberSaveable {
        mutableIntStateOf(0)
    }
    var podcastUrduRequest by rememberSaveable {
        mutableIntStateOf(0)
    }
    // Exact Download anchor + back-to-hub (v3.84): a hub
    // DOWNLOAD_TAB entry lands on its card; Back (system
    // or the on-screen door) returns to the hub only for
    // that landing. A bottom-tab tap clears the flag, so
    // ordinary Back keeps its old behaviour.
    var downloadAnchorRequest by remember {
        mutableStateOf<Pair<DownloadAnchor, Int>?>(null)
    }
    var downloadAnchorNonce by rememberSaveable {
        mutableIntStateOf(0)
    }
    var tabReturnToHub by rememberSaveable {
        mutableStateOf(false)
    }
    // Hoisted Tools hub state (v3.85): search + scroll
    // survive hub close/reopen and overlay branches.
    val toolsQueryState = rememberSaveable {
        mutableStateOf("")
    }
    val toolsListState = rememberSaveable(
        saver = androidx.compose.foundation.lazy
            .LazyListState.Saver,
    ) { androidx.compose.foundation.lazy.LazyListState() }
    // One clear for every non-hub route (v3.85): flag AND
    // pending anchor, so no ghost scroll / stale back door.
    fun clearHubLanding() {
        tabReturnToHub = false
        downloadAnchorRequest = null
    }
    BackHandler(
        enabled = tabReturnToHub && tab == Tab.DOWNLOAD &&
            !showToolsHub,
    ) {
        tabReturnToHub = false
        returnToHub()
    }
    fun openGeminiSettings() {
        clearHubLanding()
        showAiHome = false
        showToolsHub = false
        tab = Tab.DOWNLOAD
        geminiSettingsRequest++
    }
    fun openAiDownloads() {
        showAiHome = false
        showToolsHub = false
        libraryLandingNonce++
        libraryLandingRequest = LibraryLandingRequest(
            AiNavRouting.aiDownloadsLanding(),
            libraryLandingNonce,
        )
        tab = Tab.LIBRARY
    }
    fun openDefault100() {
        showAiHome = false
        showToolsHub = false
        libraryLandingNonce++
        libraryLandingRequest = LibraryLandingRequest(
            AiNavRouting.default100Landing(),
            libraryLandingNonce,
        )
        tab = Tab.LIBRARY
    }
    fun openLibraryLanding(
        landing: com.offerpk.musicdownloader.ui.LibraryLanding,
    ) {
        showAiHome = false
        showToolsHub = false
        libraryLandingNonce++
        libraryLandingRequest = LibraryLandingRequest(
            landing, libraryLandingNonce,
        )
        tab = Tab.LIBRARY
    }
    fun openPodcastUrdu() {
        showAiHome = false
        showToolsHub = false
        // Language is set by the Podcast screen's landing
        // (and persisted there); nothing auto-plays.
        podcastUrduRequest++
        tab = Tab.PODCAST
    }
    var toolsNewTab by rememberSaveable { mutableStateOf<String?>(null) }
    // Where Back from a Tools-new screen lands: the hub when it
    // was opened from there, the tab underneath when the World
    // Radio card (v3.67) opened it directly.
    var toolsNewReturnToHub by rememberSaveable { mutableStateOf(true) }
    // Battery guide (v3.33, Gemini P6): shown exactly once,
    // only while the phone restricts the app. Either button
    // marks it seen forever; the Download-tab card remains.
    var showBatteryGuide by rememberSaveable {
        mutableStateOf(false)
    }
    LaunchedEffect(Unit) {
        val ignoring = isIgnoringBatteryOptimizations(app)
        val seen = app.settings.batteryGuideSeen
        when {
            BatteryGuidePolicy.shouldShowGuide(seen, ignoring) ->
                showBatteryGuide = true
            BatteryGuidePolicy.shouldMarkSeenSilently(
                seen,
                ignoring,
            ) -> app.settings.batteryGuideSeen = true
        }
    }
    val repeatState by playerViewModel.repeatState.collectAsState()
    var showEqualizer by rememberSaveable { mutableStateOf(false) }
    var trimSong by remember { mutableStateOf<com.offerpk.musicdownloader.data.Song?>(null) }
    // Playback speed per section (Songs / Naat / Qawwali), read
    // from settings; the service applies each section's own speed
    // when its tracks play.
    var categorySpeeds by remember {
        mutableStateOf(
            ContentCategory.entries.associateWith {
                app.settings.speedForCategory(it)
            },
        )
    }
    var openLibraryId by rememberSaveable { mutableStateOf<Long?>(null) }
    // Section a launcher shortcut asked the Library to open; the
    // Library consumes it once, then the chips are the user's again.
    var librarySectionRequest by rememberSaveable {
        mutableStateOf<ContentCategory?>(null)
    }
    // Voice control asked for the favourites list (with or
    // without a named section); the Library consumes it once.
    var libraryFavouritesRequest by rememberSaveable {
        mutableStateOf(false)
    }
    // Section the Library is showing right now
    // (v4.52 Core 7), reported by the Library
    // itself: a library voice named play scopes
    // named > shown > playing.
    var libraryShownSection by remember {
        mutableStateOf<ContentCategory?>(null)
    }
    // Level "awaz band" muted from (v4.52 Core 8),
    // restored by "awaz kholo". -1 = none saved.
    var voiceMutedVolume by rememberSaveable {
        mutableStateOf(-1)
    }
    // A cold start from a shortcut must not auto-resume the last
    // track: the shortcut only navigates, and resuming could play
    // a different section than the one just opened.
    var shortcutSeen by rememberSaveable {
        mutableStateOf(shortcutTarget != null)
    }
    val scope = rememberCoroutineScope()

    // A share: bring its own tab forward (and leave the Now Playing
    // screen — the download itself is started by that tab's screen).
    // A preview keeps playing: sharing must not stop the audio.
    LaunchedEffect(sharedLink) {
        if (sharedLink != null) {
            tab = sharedTab ?: Tab.DOWNLOAD
            showNowPlaying = false
            showCarMode = false
        }
    }

    // A launcher shortcut: land on its section / tab and leave any
    // overlay screen. Navigation only -- playback (including a
    // queue already playing) is never started, stopped or switched,
    // so Songs / Naat / Qawwali stay isolated.
    LaunchedEffect(shortcutTarget) {
        val target = shortcutTarget ?: return@LaunchedEffect
        shortcutSeen = true
        val category = AppShortcut.categoryFor(target)
        if (category != null) {
            librarySectionRequest = category
            tab = Tab.LIBRARY
        } else {
            // Download shortcut, and HOME (unknown shortcut): the
            // normal home tab.
            tab = Tab.DOWNLOAD
        }
        showNowPlaying = false
        showCarMode = false
        showDownloads = false
        showDiagnostics = false
        showLibraryHealth = false
        showStorageAnalyzer = false
        showEqualizer = false
        showToolsHub = false
        showAiHome = false
        // v3.76: a Tools-new screen (Remix/Radio/Ambient/
        // Auto-DJ) or a hub-return flag left over from
        // before the shortcut must not resurface on top of
        // the shortcut landing, or Back from the next
        // overlay would return to a hub never opened.
        toolsNewTab = null
        overlayReturnToHub = false
        openLibraryId = null
        onShortcutConsumed()
    }

    // A car-connect open request (explicit setting only): land on
    // the dashboard and leave overlays. Playback is untouched —
    // auto-play, if also explicitly on, is the service's job.
    LaunchedEffect(openCarModeRequest) {
        if (!openCarModeRequest) return@LaunchedEffect
        showCarMode = true
        showNowPlaying = false
        showDownloads = false
        showDiagnostics = false
        showLibraryHealth = false
        showStorageAnalyzer = false
        showEqualizer = false
        showToolsHub = false
        showAiHome = false
        openLibraryId = null
        onCarModeRequestConsumed()
    }

    // A notification / live-widget open request (v4.44,
    // routed v4.49 Core 10): land on the live session's
    // own face and leave the car dashboard. Playback is
    // untouched. A library song opens Now Playing, a
    // podcast the Podcast tab, live radio the radio
    // section; a live preview keeps its own screen (it
    // is the player for that stream, and closing it must
    // not reveal a stale Now Playing underneath). The
    // destination is reconciled with what is live now,
    // so a stale tap after another face took over still
    // lands truthfully — never the "no song" dead-end.
    LaunchedEffect(openPlaybackTapRequest) {
        val request = openPlaybackTapRequest
            ?: return@LaunchedEffect
        val destination = PlaybackTapRoutingPolicy
            .reconcile(
                destination = request.first,
                hasSong = currentSong != null,
                hasPodcast = podcast != null,
                hasRadio = radioStation != null,
                hasPreview = preview != null,
            )
        when (destination) {
            PlaybackTapDestination.NOW_PLAYING,
            PlaybackTapDestination.PREVIEW -> {
                showCarMode = false
                if (preview == null) {
                    showNowPlaying = true
                }
            }
            PlaybackTapDestination.PODCAST -> {
                showCarMode = false
                showNowPlaying = false
                showDownloads = false
                showDiagnostics = false
                showLibraryHealth = false
                showStorageAnalyzer = false
                showEqualizer = false
                showToolsHub = false
                showAiHome = false
                toolsNewTab = null
                overlayReturnToHub = false
                tabReturnToHub = false
                openLibraryId = null
                tab = Tab.PODCAST
            }
            PlaybackTapDestination.RADIO -> {
                showCarMode = false
                showNowPlaying = false
                showDownloads = false
                showDiagnostics = false
                showLibraryHealth = false
                showStorageAnalyzer = false
                showEqualizer = false
                showToolsHub = false
                showAiHome = false
                overlayReturnToHub = false
                tabReturnToHub = false
                openLibraryId = null
                // Direct landing, like the World Radio
                // card: Back returns to the tab beneath.
                toolsNewReturnToHub = false
                toolsNewTab = ToolsNewTab.RADIO.name
            }
            // No provable face: open the app as it is,
            // claim no player, disturb nothing.
            PlaybackTapDestination.APP -> Unit
        }
        onPlaybackTapRequestConsumed()
    }

    // Notification destination landing (v4.45): each lane
    // opens its own screen — downloads queue, Podcast tab,
    // update settings card, library goals card, auto-backup
    // settings card. Overlays close so the landing is what
    // shows; playback and downloads are never started.
    LaunchedEffect(openDestinationRequest) {
        val request = openDestinationRequest
            ?: return@LaunchedEffect
        showCarMode = false
        showNowPlaying = false
        showDownloads = false
        showDiagnostics = false
        showLibraryHealth = false
        showStorageAnalyzer = false
        showEqualizer = false
        showToolsHub = false
        showAiHome = false
        toolsNewTab = null
        overlayReturnToHub = false
        tabReturnToHub = false
        openLibraryId = null
        when (request.first) {
            NotificationDestination.DOWNLOADS_QUEUE ->
                showDownloads = true
            NotificationDestination.PODCAST_TAB ->
                tab = Tab.PODCAST
            NotificationDestination.UPDATE_SETTINGS -> {
                tab = Tab.DOWNLOAD
                downloadAnchorNonce++
                downloadAnchorRequest =
                    DownloadAnchor.UPDATE to downloadAnchorNonce
            }
            NotificationDestination.BACKUP_SETTINGS -> {
                tab = Tab.DOWNLOAD
                downloadAnchorNonce++
                downloadAnchorRequest =
                    DownloadAnchor.AUTO_BACKUP to
                        downloadAnchorNonce
            }
            NotificationDestination.LIBRARY_GOALS -> {
                libraryLandingNonce++
                libraryLandingRequest = LibraryLandingRequest(
                    AiNavRouting.listeningGoalsLanding(),
                    libraryLandingNonce,
                )
                tab = Tab.LIBRARY
            }
        }
        onDestinationRequestConsumed()
    }

    // Opened while already connected to the car (or the
    // background activity start was refused): with the explicit
    // "open Car Mode on connect" setting on, the dashboard opens
    // once per launch. This never starts music by itself.
    var carLaunchChecked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (carLaunchChecked) return@LaunchedEffect
        carLaunchChecked = true
        if (carOpenOnLaunch(
                settings = CarConnectSettings(
                    openCarModeOnConnect =
                        app.settings.carModeOpenOnBluetooth,
                    autoPlayOnConnect = app.settings.bluetoothAutoplay,
                ),
                isCarConnected = isCarConnected(app),
                alreadyOpenedThisLaunch = false,
            )
        ) {
            showCarMode = true
        }
    }

    val downloadedVideoIds = remember(songs) { songs.map { it.videoId }.toSet() }
    val downloadedCategoriesByVideoId = remember(songs) {
        SearchResultsPolicy.downloadedCategories(songs)
    }

    // A resolved preview: hand it to the player, then clear the request.
    LaunchedEffect(previewRequest) {
        val request = previewRequest
        if (request != null) {
            // startPositionMs resumes a re-resolved preview whose
            // stream link expired mid-play, where it stopped.
            playerViewModel.playPreview(
                request.track, request.startPositionMs,
            )
            searchViewModel.clearPreviewRequest()
        }
    }

    // A preview stream that failed before any preview screen
    // opened (e.g. from the Default 100 list in Library): say it
    // plainly instead of leaving the tap silent. While a preview
    // is open its own screen shows the error, so no toast then.
    LaunchedEffect(previewError) {
        val error = previewError
        if (error != null && tab == Tab.LIBRARY && preview == null) {
            Toast.makeText(app, error, Toast.LENGTH_LONG).show()
            searchViewModel.clearPreviewError()
        }
    }

    // A resolved podcast: hand it to the player, then clear the
    // request. Waits for the player to be connected — the effect
    // re-runs when the connection lands, so a request that arrives
    // early still plays. Switching tabs never touches this: the
    // podcast keeps playing in the background until it is stopped.
    LaunchedEffect(podcastPlayRequest, isConnected) {
        val request = podcastPlayRequest ?: return@LaunchedEffect
        if (!isConnected) return@LaunchedEffect
        playerViewModel.playPodcast(
            request.track, request.startPositionMs,
            request.podcastCategory,
        )
        podcastViewModel.clearPlayRequest()
    }

    // A player error while a stream plays: route it to whichever
    // stream owns it — preview first, else podcast. Each re-resolves
    // an expired stream URL once per incident and resumes, or fails
    // plainly on its own screen; a library song's error belongs to
    // neither and is left to the queue's own handling. positionMs is
    // where playback stopped (polled every 500 ms while playing,
    // frozen once the error hit).
    // Radio (v3.78) used to fall through here in silence: a
    // network loss stopped the station with no word at all. It
    // now gets the same plain EN/UR reason (no internet / timed
    // out / stopped) as a toast; the service has already paused
    // it and republished the notification face, and pressing
    // Play again stays the user's choice.
    LaunchedEffect(playerError) {
        val error = playerError ?: return@LaunchedEffect
        if (preview != null) {
            searchViewModel.onPlayerError(error, positionMs)
        } else if (podcast != null) {
            podcastViewModel.onPlayerError(error, positionMs)
        } else if (radioStation != null) {
            Toast.makeText(
                app,
                StreamRecoveryPolicy.errorMessage(
                    error.errorCode, StreamKind.RADIO,
                ).resolve(app),
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    // The stream stopped outside the app (Stop from the notification,
    // or the service going away) while the tab still thought it was
    // playing: back to idle. The in-app Stop button clears the tab
    // itself, so this only fires for outside stops — the remembered
    // flag tells a stream that has not started yet (podcast still
    // null) apart from one that just ended.
    var podcastWasPlaying by remember { mutableStateOf(false) }
    LaunchedEffect(podcast) {
        if (podcast != null) {
            podcastWasPlaying = true
        } else if (podcastWasPlaying) {
            podcastWasPlaying = false
            if (podcastState is PodcastState.Playing) {
                podcastViewModel.onStoppedExternally()
            }
        }
    }

    // In-app updates: silent check on launch (at most once every 6 hours;
    // a failed check stays silent). The dialog below shows only when a
    // newer version is actually available.
    var updateCheckedOnce by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!updateCheckedOnce) {
            updateCheckedOnce = true
            updateViewModel.checkOnLaunch()
        }
    }

    // v2.3: when the user comes back from Android's "Install unknown
    // apps" settings, re-check the live install permission. Before this
    // nothing ran on return, so the "Allow installs from this app"
    // dialog stayed stuck on screen even after the toggle was turned ON.
    // onReturnedFromSettings() only acts while the permission dialog is
    // showing, so this is a no-op on every other resume.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                // v4.37: drain summary posts only while
                // the app is not in the foreground.
                com.offerpk.musicdownloader.download
                    .AppForeground.isForeground = true
                updateViewModel.onAppResumed()
                app.rearmDownloadForegroundService()
            }
            if (event == Lifecycle.Event.ON_PAUSE) {
                com.offerpk.musicdownloader.download
                    .AppForeground.isForeground = false
                // v4.52 Enh 1: flush buffered measured
                // usage from BOTH engines on ON_PAUSE
                // (download engine here, updater inside
                // onAppPaused), each with its terminal
                // commit — a background process kill
                // must not lose bytes behind the
                // batching buffer. Exactly-once: the
                // accumulators drain, so the later
                // terminal flush writes nothing twice.
                app.downloadEngine.flushUsageAccumulator()
                updateViewModel.onAppPaused()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    UpdateDialog(
        // A hidden download keeps running without the dialog; it
        // reappears by itself only when ready or failed.
        state = if (updateDownloadHidden &&
            (updateState is UpdateState.Downloading ||
                updateState is UpdateState.Installing)
        ) {
            UpdateState.Idle
        } else {
            updateState
        },
        installedVersionName = updateViewModel.installedVersionName,
        onDownload = { updateViewModel.downloadUpdate(it) },
        onInstall = { updateViewModel.installUpdate(it) },
        onOpenUnknownSources = { updateViewModel.openUnknownSourcesSettings(app) },
        onCancelDownload = { updateViewModel.cancelDownload() },
        onRetry = { updateViewModel.retry() },
        onManualInstall = { updateViewModel.manualInstall() },
        // Exact manual label / duplicate hide (v4.36).
        manualAction = updateViewModel.currentManualAction(),
        showManualButton = updateViewModel.showManualButton(),
        onDismiss = { updateViewModel.dismiss() },
    )

    // Session restore once per launch (v2.57): reopen the app after
    // process death / force-stop / reboot and the last queue, track,
    // position, repeat, shuffle and section come back paused — the
    // music never starts by itself. Only the user's explicit
    // auto-resume setting (or opening the app already connected to
    // the car with Bluetooth auto-play explicitly switched on)
    // also presses play.
    // Only when the
    // player is truly idle, though: if something is already playing, or a
    // queue / preview / podcast is already loaded (paused counts — the
    // service outlives the activity), resuming would restart that queue
    // from the saved point and throw away what the user is hearing.
    // durationMs is part of the check because the controller refresh sets
    // it synchronously on connect, while the queue/current-song flows are
    // rebuilt from the database a moment later — a paused queue can still
    // look empty here, but its duration is already known.
    var resumedOnce by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(isConnected, songs, shortcutSeen) {
        if (!isConnected || resumedOnce || shortcutSeen || songs.isEmpty()) return@LaunchedEffect
        // One decision per launch, whatever it is: later song-list changes
        // (a download finishing, a settings toggle mid-session) must not
        // start the music on their own.
        resumedOnce = true
        if (isPlaying || currentSong != null || queue.isNotEmpty() ||
            preview != null || podcast != null || durationMs > 0L
        ) {
            return@LaunchedEffect
        }
        val autoPlay = app.settings.autoResume ||
            (app.settings.bluetoothAutoplay && isCarConnected(app))
        playerViewModel.restoreSession(songs, autoPlay)
    }

    // Playing a downloaded song from Search / Discover.
    fun playDownloaded(
        videoId: String,
        category: ContentCategory,
    ) {
        val copies = songs.filter { it.videoId == videoId }
        val song = copies.firstOrNull {
            it.category == category.name
        }
        if (song == null) {
            Toast.makeText(
                app,
                R.string.exact_copy_not_in_section,
                Toast.LENGTH_LONG,
            ).show()
            return
        }
        playerViewModel.playSong(song, songs)
        showNowPlaying = true
    }

    // Voice control (v2.86). The parser's command set is closed
    // and non-destructive: transport, section / favourites
    // navigation (never auto-play, never a mixed queue), and
    // marking the playing track favourite (set only, idempotent).
    // Every outcome returns the confirmation the button speaks
    // back as a toast and a TalkBack live region.
    var voiceWasPlaying by remember { mutableStateOf(false) }
    // Ducked-resume outcome of a resolved named
    // play (v4.53 Core 10): the handler knows
    // found / ambiguous / fallback, the parse
    // result alone does not. Null = no named
    // outcome this listen; read and cleared by
    // onVoiceListeningEnd, cleared at start.
    var voiceDuckedResumeOverride by remember {
        mutableStateOf<Boolean?>(null)
    }
    fun handleVoiceResult(
        result: VoiceParseResult,
        shownSection: ContentCategory? = null,
    ): VoiceFeedback = when (result) {
        is VoiceParseResult.Refused -> VoiceFeedback(
            when (result.reason) {
                VoiceRefusal.DESTRUCTIVE ->
                    R.string.voice_refused_destructive
                VoiceRefusal.NEGATED ->
                    R.string.voice_refused_negated
                VoiceRefusal.UNSUPPORTED ->
                    R.string.v450c_voice_unsupported
            },
        )
        VoiceParseResult.Unknown ->
            VoiceFeedback(R.string.voice_unknown)
        is VoiceParseResult.Command -> when (
            val command = result.command
        ) {
            VoiceCommand.Play ->
                if (currentSong == null && queue.isEmpty()) {
                    VoiceFeedback(R.string.voice_nothing_playing)
                } else {
                    playerViewModel.play()
                    VoiceFeedback(R.string.voice_done_play)
                }
            VoiceCommand.Pause ->
                if (currentSong == null && queue.isEmpty()) {
                    VoiceFeedback(R.string.voice_nothing_playing)
                } else {
                    playerViewModel.pause()
                    VoiceFeedback(R.string.voice_done_pause)
                }
            VoiceCommand.Next ->
                if (queue.isEmpty()) {
                    VoiceFeedback(R.string.voice_nothing_playing)
                } else {
                    playerViewModel.next()
                    VoiceFeedback(R.string.voice_done_next)
                }
            VoiceCommand.Previous ->
                if (queue.isEmpty()) {
                    VoiceFeedback(R.string.voice_nothing_playing)
                } else {
                    playerViewModel.previous()
                    VoiceFeedback(R.string.voice_done_previous)
                }
            is VoiceCommand.OpenSection -> {
                librarySectionRequest = command.category
                libraryFavouritesRequest = false
                tab = Tab.LIBRARY
                VoiceFeedback(
                    R.string.voice_done_section,
                    argumentRes = command.category.labelRes,
                )
            }
            VoiceCommand.OpenFavourites -> {
                libraryFavouritesRequest = true
                tab = Tab.LIBRARY
                VoiceFeedback(R.string.voice_done_favourites)
            }
            is VoiceCommand.OpenSectionFavourites -> {
                librarySectionRequest = command.category
                libraryFavouritesRequest = true
                tab = Tab.LIBRARY
                VoiceFeedback(
                    R.string.voice_done_section_favourites,
                    argumentRes = command.category.labelRes,
                )
            }
            is VoiceCommand.StartAutoDj -> {
                // Voice Auto-DJ outside Car Mode (v4.45):
                // the named section, else the playing
                // track's own strict section. Pool is that
                // section only (unknown never pooled); an
                // empty / unnamed section answers with the
                // reason instead of starting nothing quietly.
                val target = command.category
                    ?: com.offerpk.musicdownloader.data
                        .ContentCategory.parseStrict(
                            currentSong?.category,
                        )
                val pool = target?.let { section ->
                    com.offerpk.musicdownloader.playback
                        .CarAutoDjPolicy.pool(songs, section)
                }.orEmpty()
                if (target == null) {
                    VoiceFeedback(
                        R.string.v445c_voice_autodj_no_section,
                    )
                } else if (pool.isEmpty()) {
                    VoiceFeedback(
                        R.string.v445c_car_autodj_empty_reason,
                        argumentRes = target.labelRes,
                    )
                } else {
                    playerViewModel.startAutoDjFromPool(pool)
                    VoiceFeedback(
                        R.string.v445c_voice_autodj_started,
                        argumentRes = target.labelRes,
                    )
                }
            }
            // Named content / switches (v4.50 Core 8):
            // podcast/radio only open their screen —
            // the library song underneath is never
            // resumed as a guessed Play — and shuffle /
            // repeat / sleep do exactly what was named,
            // with the resulting state spoken back.
            VoiceCommand.OpenPodcast -> {
                showCarMode = false
                toolsNewTab = null
                tab = Tab.PODCAST
                VoiceFeedback(
                    R.string.v450c_voice_open_podcast,
                )
            }
            VoiceCommand.OpenRadio -> {
                showCarMode = false
                toolsNewReturnToHub = false
                toolsNewTab = ToolsNewTab.RADIO.name
                VoiceFeedback(
                    R.string.v450c_voice_open_radio,
                )
            }
            is VoiceCommand.SetShuffle -> {
                val nowOn = if (command.enabled == null) {
                    playerViewModel.toggleShuffle()
                    playerViewModel.shuffleEnabled.value
                } else {
                    playerViewModel.setShuffleNamed(
                        command.enabled,
                    )
                }
                VoiceFeedback(
                    if (nowOn) {
                        R.string.v450c_voice_shuffle_on
                    } else {
                        R.string.v450c_voice_shuffle_off
                    },
                )
            }
            is VoiceCommand.SetRepeat -> {
                val mode = command.mode
                val streamLive = podcast != null ||
                    radioStation != null || preview != null
                val applied = if (mode == null) {
                    if (streamLive) {
                        false
                    } else {
                        playerViewModel.cycleRepeatMode()
                        true
                    }
                } else {
                    playerViewModel.setRepeatModeNamed(
                        when (mode) {
                            com.offerpk.musicdownloader
                                .playback.VoiceRepeatMode
                                .OFF ->
                                androidx.media3.common
                                    .Player.REPEAT_MODE_OFF
                            com.offerpk.musicdownloader
                                .playback.VoiceRepeatMode
                                .ALL ->
                                androidx.media3.common
                                    .Player.REPEAT_MODE_ALL
                            com.offerpk.musicdownloader
                                .playback.VoiceRepeatMode
                                .ONE ->
                                androidx.media3.common
                                    .Player.REPEAT_MODE_ONE
                        },
                    )
                }
                if (!applied) {
                    VoiceFeedback(
                        R.string
                            .v450c_voice_repeat_stream_refused,
                    )
                } else {
                    VoiceFeedback(
                        when (
                            playerViewModel.repeatMode.value
                        ) {
                            androidx.media3.common.Player
                                .REPEAT_MODE_ALL ->
                                R.string
                                    .v450c_voice_repeat_all
                            androidx.media3.common.Player
                                .REPEAT_MODE_ONE ->
                                R.string
                                    .v450c_voice_repeat_one
                            else ->
                                R.string
                                    .v450c_voice_repeat_off
                        },
                    )
                }
            }
            is VoiceCommand.SleepTimer -> when {
                command.cancel -> {
                    playerViewModel.cancelSleepTimer()
                    VoiceFeedback(
                        R.string.v450c_voice_sleep_off,
                    )
                }
                command.endOfTrack -> {
                    playerViewModel.setSleepEndOfTrack()
                    VoiceFeedback(
                        R.string
                            .v450c_voice_sleep_end_of_track,
                    )
                }
                else -> {
                    val minutes = command.minutes ?: 0
                    playerViewModel.setSleepTimer(minutes)
                    VoiceFeedback(
                        R.string.v450c_voice_sleep_minutes,
                        argument = minutes.toString(),
                    )
                }
            }
            is VoiceCommand.PlayNamed -> {
                // Named play (v4.51 Core 7, v4.52
                // Core 6/7): exact-full first, then
                // stripped, then cross-script alias,
                // inside one section only — named >
                // shown (Library) > playing strict.
                // A negated candidate may play an
                // exact-full title only; no exact
                // title keeps the negation refusal.
                // Any denial names the section
                // searched, and the loaded track is
                // never resumed as if it were the
                // named one.
                // A hijack candidate (v4.53 Core 10,
                // "Next Level chalao") is exact-only
                // too: unique exact plays, ambiguous
                // exact denies with NO fallback, and
                // no exact runs the original command
                // unchanged through this same handler.
                val scope = com.offerpk.musicdownloader
                    .playback.VoiceNamedPlayPolicy.scopeFor(
                        named = command.category,
                        shown = shownSection,
                        playingCategory =
                            currentSong?.category,
                    )
                when (
                    val found = com.offerpk
                        .musicdownloader.playback
                        .VoiceNamedPlayPolicy.resolve(
                            songs,
                            command.query,
                            scope,
                            exactOnly = command.negated ||
                                command.fallback != null,
                        )
                ) {
                    is com.offerpk.musicdownloader.playback
                        .VoiceNamedPlayPolicy.Result.Found -> {
                        voiceDuckedResumeOverride =
                            VoicePlaybackPolicy
                                .shouldResumeDuckedAfterNamed(
                                    found = true,
                                    ambiguous = false,
                                    fallback = command.fallback,
                                    negated = command.negated,
                                    wasPlayingBeforeListening =
                                        true,
                                )
                        playerViewModel.playSong(
                            found.song, songs,
                        )
                        VoiceFeedback(
                            R.string
                                .v451c_voice_named_playing,
                            found.song.title,
                        )
                    }
                    is com.offerpk.musicdownloader.playback
                        .VoiceNamedPlayPolicy.Result
                        .Ambiguous -> {
                        // Denial truth (v4.53 Core 10):
                        // no fallback, and the ducked
                        // track never resumes under it.
                        voiceDuckedResumeOverride =
                            VoicePlaybackPolicy
                                .shouldResumeDuckedAfterNamed(
                                    found = false,
                                    ambiguous = true,
                                    fallback = command.fallback,
                                    negated = command.negated,
                                    wasPlayingBeforeListening =
                                        true,
                                )
                        namedPlayDenialFeedback(
                            command.query, scope,
                            ambiguous = true,
                        )
                    }
                    com.offerpk.musicdownloader.playback
                        .VoiceNamedPlayPolicy.Result
                        .NotFound -> {
                        voiceDuckedResumeOverride =
                            VoicePlaybackPolicy
                                .shouldResumeDuckedAfterNamed(
                                    found = false,
                                    ambiguous = false,
                                    fallback = command.fallback,
                                    negated = command.negated,
                                    wasPlayingBeforeListening =
                                        true,
                                )
                        when {
                            command.fallback != null ->
                                handleVoiceResult(
                                    command.fallback,
                                    shownSection,
                                )
                            command.negated -> VoiceFeedback(
                                R.string
                                    .voice_refused_negated,
                            )
                            else -> namedPlayDenialFeedback(
                                command.query, scope,
                                ambiguous = false,
                            )
                        }
                    }
                }
            }
            is VoiceCommand.SeekBy -> {
                // Voice seek (v4.51 Core 9): library
                // track with a known duration only,
                // clamped by SeekSkipPolicy exactly
                // like the Car buttons. A stream or
                // an unknown duration is refused out
                // loud, never seeked blind.
                val streamLive = podcast != null ||
                    radioStation != null || preview != null
                if (currentSong == null || streamLive ||
                    durationMs <= 0L
                ) {
                    VoiceFeedback(
                        R.string
                            .v451c_voice_seek_unavailable,
                    )
                } else {
                    playerViewModel.seekTo(
                        com.offerpk.musicdownloader
                            .playback.SeekSkipPolicy.target(
                                positionMs,
                                durationMs,
                                command.deltaMs,
                            ),
                    )
                    VoiceFeedback(
                        if (command.deltaMs < 0L) {
                            R.string.v451c_voice_seek_back
                        } else {
                            R.string
                                .v451c_voice_seek_forward
                        },
                        argument = (
                            kotlin.math.abs(command.deltaMs) /
                                1_000L
                            ).toString(),
                    )
                }
            }
            is VoiceCommand.Volume -> {
                // Voice volume (v4.51 Core 9): one
                // music-stream step through
                // AudioManager, with the limit spoken
                // when the phone is already at its
                // loudest / quietest.
                val audio = app.getSystemService(
                    Context.AUDIO_SERVICE,
                ) as? AudioManager
                if (audio == null) {
                    VoiceFeedback(
                        R.string.v451c_voice_volume_at_max,
                    )
                } else {
                    val current = audio.getStreamVolume(
                        AudioManager.STREAM_MUSIC,
                    )
                    val max = audio.getStreamMaxVolume(
                        AudioManager.STREAM_MUSIC,
                    )
                    when (
                        com.offerpk.musicdownloader
                            .playback.VolumeStepPolicy
                            .decide(current, max, command.up)
                    ) {
                        com.offerpk.musicdownloader.playback
                            .VolumeStepPolicy.Outcome
                            .AT_MAX -> VoiceFeedback(
                            R.string
                                .v451c_voice_volume_at_max,
                        )
                        com.offerpk.musicdownloader.playback
                            .VolumeStepPolicy.Outcome
                            .AT_MIN -> VoiceFeedback(
                            R.string
                                .v451c_voice_volume_at_min,
                        )
                        com.offerpk.musicdownloader.playback
                            .VolumeStepPolicy.Outcome
                            .STEPPED -> {
                            audio.adjustStreamVolume(
                                AudioManager.STREAM_MUSIC,
                                if (command.up) {
                                    AudioManager
                                        .ADJUST_RAISE
                                } else {
                                    AudioManager
                                        .ADJUST_LOWER
                                },
                                0,
                            )
                            VoiceFeedback(
                                if (command.up) {
                                    R.string
                                        .v451c_voice_volume_up
                                } else {
                                    R.string
                                        .v451c_voice_volume_down
                                },
                            )
                        }
                    }
                }
            }
            is VoiceCommand.Mute -> {
                // Mute / restore (v4.52 Core 8):
                // "awaz band karo" remembers the
                // level and mutes; "awaz kholo"
                // restores exactly that level.
                // Playback itself is untouched.
                val audio = app.getSystemService(
                    Context.AUDIO_SERVICE,
                ) as? AudioManager
                if (audio == null) {
                    VoiceFeedback(
                        R.string.v451c_voice_volume_at_min,
                    )
                } else {
                    val decision = com.offerpk
                        .musicdownloader.playback
                        .MutePolicy.decide(
                            current = audio.getStreamVolume(
                                AudioManager.STREAM_MUSIC,
                            ),
                            max = audio
                                .getStreamMaxVolume(
                                    AudioManager
                                        .STREAM_MUSIC,
                                ),
                            saved = voiceMutedVolume
                                .takeIf { it >= 0 },
                            muted = command.muted,
                        )
                    decision.saveVolume?.let {
                        voiceMutedVolume = it
                    }
                    if (decision.clearSaved) {
                        voiceMutedVolume = -1
                    }
                    decision.targetVolume?.let { target ->
                        audio.setStreamVolume(
                            AudioManager.STREAM_MUSIC,
                            target,
                            0,
                        )
                    }
                    VoiceFeedback(
                        when (decision.outcome) {
                            com.offerpk.musicdownloader
                                .playback.MutePolicy
                                .Outcome.MUTED ->
                                R.string.v452c_voice_muted
                            com.offerpk.musicdownloader
                                .playback.MutePolicy
                                .Outcome.ALREADY_MUTED ->
                                R.string
                                    .v452c_voice_already_muted
                            com.offerpk.musicdownloader
                                .playback.MutePolicy
                                .Outcome.RESTORED ->
                                R.string.v452c_voice_unmuted
                            com.offerpk.musicdownloader
                                .playback.MutePolicy
                                .Outcome.ALREADY_ON ->
                                R.string
                                    .v452c_voice_already_unmuted
                            com.offerpk.musicdownloader
                                .playback.MutePolicy
                                .Outcome.UNAVAILABLE ->
                                R.string
                                    .v451c_voice_volume_at_min
                        },
                    )
                }
            }
            VoiceCommand.FavouriteCurrent -> {
                val playing = currentSong
                if (playing == null) {
                    VoiceFeedback(R.string.voice_nothing_playing)
                } else {
                    // Fresh row: the playing copy may predate a
                    // favourite toggle elsewhere.
                    val fresh = songs.firstOrNull {
                        it.id == playing.id
                    } ?: playing
                    if (fresh.isFavourite) {
                        VoiceFeedback(
                            R.string.voice_done_favourite_already,
                        )
                    } else {
                        libraryViewModel.toggleFavourite(fresh)
                        VoiceFeedback(
                            R.string.voice_done_favourite_added,
                        )
                    }
                }
            }
        }
    }
    // Duck the music while the microphone listens so the speech
    // service hears the user, not the song; restore it after,
    // unless the command itself was Pause.
    val onVoiceListeningStart: () -> Unit = {
        voiceWasPlaying = isPlaying
        voiceDuckedResumeOverride = null
        if (isPlaying) playerViewModel.pause()
    }
    val onVoiceListeningEnd: (VoiceParseResult?) -> Unit = { result ->
        // A resolved named play reports its own
        // ducked truth (v4.53 Core 10); every
        // other result reads the parse policy.
        val resume = voiceDuckedResumeOverride
            ?.let { it && voiceWasPlaying }
            ?: VoicePlaybackPolicy.shouldResumeDucked(
                result,
                voiceWasPlaying,
            )
        if (resume) {
            playerViewModel.play()
        }
        voiceDuckedResumeOverride = null
        voiceWasPlaying = false
    }

    if (showCarMode) {
        BackHandler {
            showCarMode = false
            returnToHubIfNeeded()
        }
        Surface(
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.fillMaxSize()
                .safeDrawingPadding()
                .imePadding(),
        ) {
            // Stream face (v4.49 Core 10): a live
            // podcast / radio / preview names itself
            // in Car Mode instead of "Nothing is
            // playing yet"; the widget bridge is the
            // fallback before the flows sync.
            val widgetState =
                NowPlayingWidgetBridge.currentState()
            val carStreamFace = CarStreamFacePolicy.face(
                hasCurrentSong = currentSong != null,
                podcastName = podcast?.title,
                podcastSubtitle = podcast?.artist,
                radioName = radioStation?.name,
                radioSubtitle = radioStation?.country,
                previewName = preview?.title,
                previewSubtitle = preview?.artist,
                widgetKind = when (widgetState?.category) {
                    WidgetCategory.PODCAST ->
                        CarStreamKind.PODCAST
                    WidgetCategory.RADIO ->
                        CarStreamKind.RADIO
                    WidgetCategory.PREVIEW ->
                        CarStreamKind.PREVIEW
                    else -> null
                },
                widgetName = widgetState?.title,
                widgetSubtitle = widgetState?.artist,
            )
            CarModeScreen(
                songs = songs,
                currentSong = currentSong,
                isPlaying = isPlaying,
                streamFace = carStreamFace,
                positionMs = positionMs,
                // Car seek (v4.51 Core 9): duration
                // truth plus the SeekSkipPolicy-
                // clamped ±10s jump, library only.
                durationMs = durationMs,
                onSeekBy = { deltaMs ->
                    if (currentSong != null &&
                        durationMs > 0L
                    ) {
                        playerViewModel.seekTo(
                            com.offerpk.musicdownloader
                                .playback.SeekSkipPolicy
                                .target(
                                    positionMs,
                                    durationMs,
                                    deltaMs,
                                ),
                        )
                    }
                },
                aiTaggedKeys = aiTaggedKeysNow,
                openOnConnect = carOpenOnConnect,
                autoPlayOnConnect = carAutoPlay,
                onOpenOnConnectChange = {
                    carOpenOnConnect = it
                    app.settings.carModeOpenOnBluetooth = it
                },
                onAutoPlayOnConnectChange = {
                    carAutoPlay = it
                    app.settings.bluetoothAutoplay = it
                },
                onPlayQueue = { queue ->
                    // The queue is already section-only (built by
                    // carQueueSongs from the shown list); play it
                    // exactly as shown, tapped track first.
                    queue.firstOrNull()?.let { first ->
                        // Exact shown order (v3.75): shuffle
                        // never reorders the car list, and
                        // tapping the current track pauses.
                        playerViewModel.playExactOrder(
                            first,
                            queue,
                        )
                    }
                },
                onTogglePlayPause = {
                    playerViewModel.togglePlayPause()
                },
                onNext = { playerViewModel.next() },
                onPrevious = { playerViewModel.previous() },
                // Transport truth (v4.42): the same
                // availability + buffering state the
                // Mini Player below already reads.
                hasNext = transportNow.hasNext,
                previousEnabled = transportNow.previousEnabled,
                previousRestarts = transportNow.previousRestarts,
                isBuffering = com.offerpk.musicdownloader
                    .playback.PlayIntentPolicy
                    .isBuffering(playbackStateNow),
                onExit = {
                    showCarMode = false
                    returnToHubIfNeeded()
                },
                // Car repeat (v3.74): same state and cycle
                // as Now Playing — persisted, counted-repeat
                // fallback handled inside cycleRepeatMode.
                repeatMode = repeatMode,
                onCycleRepeat = {
                    playerViewModel.cycleRepeatMode()
                },
                // Shuffle state (v4.48 Core 10): shown in
                // Car Mode with the exact-order truth;
                // the standing choice itself is unchanged.
                shuffleEnabled = shuffleEnabled,
                onAutoDj = { pool ->
                    playerViewModel.startAutoDjFromPool(pool)
                },
                // Car set-only favourite (v4.52
                // Extra): fresh row truth, set only,
                // never an unfavourite.
                isCurrentFavourite = currentSong?.let {
                    playing ->
                    songs.firstOrNull {
                        it.id == playing.id
                    }?.isFavourite ?: playing.isFavourite
                } ?: false,
                onFavouriteCurrent = {
                    currentSong?.let { playing ->
                        val fresh = songs.firstOrNull {
                            it.id == playing.id
                        } ?: playing
                        if (!fresh.isFavourite) {
                            libraryViewModel
                                .toggleFavourite(fresh)
                        }
                    }
                },
                onVoiceResult = { handleVoiceResult(it) },
                onVoiceListeningStart = onVoiceListeningStart,
                onVoiceListeningEnd = onVoiceListeningEnd,
                onVoiceDuckedResumeOverride = {
                    voiceDuckedResumeOverride = it
                },
            )
        }
        return
    }

    if (preview != null) {
        BackHandler {
            default100PreviewVideoId = null
            playerViewModel.stopPreview()
            searchViewModel.clearPreviewSession()
        }
        val track = preview!!
        // Previous/Next preview: step through the current search
        // results. A preview opened from Discover (or after a new
        // search) has no neighbour in this list, so the buttons hide.
        val searchResults = (searchState as? SearchUiState.Results)?.results.orEmpty()
        val previewIndex = searchResults.indexOfFirst { it.videoId == track.videoId }
        val previousResult = if (previewIndex > 0) searchResults[previewIndex - 1] else null
        val nextResult = if (previewIndex >= 0) searchResults.getOrNull(previewIndex + 1) else null
        Surface(
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.fillMaxSize(),
        ) {
            PreviewScreen(
                track = track,
                isPlaying = isPlaying,
                positionMs = positionMs,
                durationMs = durationMs,
                isDownloaded = run {
                    val intended =
                        if (track.videoId ==
                            default100PreviewVideoId
                        ) {
                            ContentCategory.SONGS
                        } else {
                            ContentCategoryClassifier.classify(
                                track.title, track.artist,
                            )
                        }
                    intended in
                        downloadedCategoriesByVideoId[
                            track.videoId
                        ].orEmpty()
                },
                otherDownloadedCategories =
                    downloadedCategoriesByVideoId[track.videoId]
                        .orEmpty()
                        .filter {
                            it != if (
                                track.videoId ==
                                default100PreviewVideoId
                            ) {
                                ContentCategory.SONGS
                            } else {
                                ContentCategoryClassifier.classify(
                                    track.title, track.artist,
                                )
                            }
                        },
                intendedCategory =
                    if (track.videoId ==
                        default100PreviewVideoId
                    ) {
                        ContentCategory.SONGS
                    } else {
                        ContentCategoryClassifier.classify(
                            track.title, track.artist,
                        )
                    },
                downloadState = downloadState,
                onTogglePlayPause = { playerViewModel.togglePlayPause() },
                onSeek = { playerViewModel.seekTo(it) },
                onDownload = {
                    // A Default 100 preview downloads into Songs
                    // for certain; every other preview keeps the
                    // existing auto-category behaviour.
                    if (track.videoId == default100PreviewVideoId) {
                        downloadViewModel.download(
                            track.watchUrl,
                            ContentCategory.SONGS,
                            heldLabel = track.title,
                        )
                    } else {
                        downloadViewModel.download(
                            track.watchUrl,
                            heldLabel = track.title,
                        )
                    }
                },
                onBack = {
                    default100PreviewVideoId = null
                    playerViewModel.stopPreview()
                    searchViewModel.clearPreviewSession()
                },
                // Buffering truth (v4.48 Core 8): the
                // same playback state Car Mode and the
                // Mini Player already read.
                isBuffering = com.offerpk.musicdownloader
                    .playback.PlayIntentPolicy
                    .isBuffering(playbackStateNow),
                errorMessage = previewError,
                isRecovering = previewRecovering,
                onRetry = { searchViewModel.retryPreview() },
                onUpdateEngineRetry = {
                    // v4.43: the preview's intended
                    // category rides the retry (Default
                    // 100 = Songs, else classified) —
                    // never a category-less download.
                    downloadViewModel.updateEngineAndRetry(
                        track.watchUrl,
                        if (track.videoId ==
                            default100PreviewVideoId
                        ) {
                            ContentCategory.SONGS
                        } else {
                            ContentCategoryClassifier.classify(
                                track.title, track.artist,
                            )
                        },
                        heldLabel = track.title,
                    )
                },
                onPrevious = previousResult?.let { result -> { searchViewModel.preview(result) } },
                onNext = nextResult?.let { result -> { searchViewModel.preview(result) } },
            )
        }
        return
    }

    if (showNowPlaying) {
        BackHandler {
            if (showLyrics) {
                showLyrics = false
            } else {
                showNowPlaying = false
                returnToHubIfNeeded()
            }
        }
        // Queue history rows follow the library as it is now
        // (deleted tracks counted/skipped on each row).
        LaunchedEffect(songs) {
            playerViewModel.refreshQueueHistory(songs)
            playerViewModel.refreshDisplayFromLibrary(songs)
        }
        // 8D chip must never show a stale state (the toggle can
        // also change from a song-row Audio FX dialog).
        LaunchedEffect(Unit) {
            playerViewModel.refreshSurround8d()
        }
        Surface(
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.fillMaxSize().imePadding(),
        ) {
            NowPlayingScreen(
                song = currentSong,
                isPlaying = isPlaying,
                positionMs = positionMs,
                durationMs = durationMs,
                repeatAll = repeatAll,
                queue = queue,
                currentIndex = currentIndex,
                playbackState = playbackStateNow,
                aiTaggedKeys = aiTaggedKeysNow,
                onTogglePlayPause = { playerViewModel.togglePlayPause() },
                onNext = { playerViewModel.next() },
                onPrevious = { playerViewModel.previous() },
                categorySpeed = currentSong?.let { song ->
                    com.offerpk.musicdownloader.data
                        .ContentCategory.entries
                        .firstOrNull { it.name == song.category }
                        ?.let { categorySpeeds[it] }
                } ?: 1f,
                onCycleCategorySpeed = {
                    // v4.32: only THIS song's category
                    // speed changes and saves; other
                    // sections and podcast/preview keep
                    // their own speed untouched.
                    val category = currentSong?.let { song ->
                        com.offerpk.musicdownloader.data
                            .ContentCategory.entries
                            .firstOrNull {
                                it.name == song.category
                            }
                    }
                    if (category != null) {
                        val next = com.offerpk
                            .musicdownloader.playback
                            .AudioFxPolicy.nextMusicSpeed(
                                categorySpeeds[category] ?: 1f,
                            )
                        categorySpeeds =
                            categorySpeeds + (category to next)
                        app.settings.setSpeedForCategory(
                            category, next,
                        )
                        playerViewModel.setSpeed(next)
                    }
                },
                onSeek = { playerViewModel.seekTo(it) },
                onToggleRepeatAll = { playerViewModel.toggleRepeatAll() },
                onToggleFavourite = { libraryViewModel.toggleFavourite(it) },
                onSongTap = { playerViewModel.playSong(it, songs) },
                onQueueTap = { playerViewModel.jumpToQueueIndex(it) },
                onMoveQueueItem = { from, to -> playerViewModel.moveQueueItem(from, to) },
                onRemoveQueueItem = { playerViewModel.removeQueueItem(it) },
                onRestoreQueueItem = { song, snapshot ->
                    playerViewModel.restoreQueueItem(song, snapshot)
                },
                onClearUpcoming = { playerViewModel.clearUpcoming() },
                onPruneQueueDuplicates = {
                    playerViewModel.pruneUpcomingDuplicates()
                },
                onAutoDj = {
                    playerViewModel.startAutoDjFromPool(queue)
                },
                repeatMode = repeatMode,
                shuffleEnabled = shuffleEnabled,
                onToggleShuffle = { playerViewModel.toggleShuffle() },
                sleepTimerMinutes = sleepTimerMinutes,
                sleepRemainingMs = sleepRemainingMs,
                sleepEndOfTrack = sleepEndOfTrack,
                onShowLyrics = { showLyrics = true },
                onSetSleepTimer = { playerViewModel.setSleepTimer(it) },
                onSleepEndOfTrack = { playerViewModel.setSleepEndOfTrack() },
                sleepFinishTrack = sleepFinishTrack,
                onSetSleepFinishTrack = {
                    playerViewModel.setSleepFinishTrack(it)
                },
                onExtendSleepTimer = { playerViewModel.extendSleepTimer(10) },
                sleepDimEnabled = sleepDimEnabled,
                onSetSleepDim = {
                    sleepDimEnabled = it
                    app.settings.sleepDimEnabled = it
                },
                bookmarks = bookmarks,
                abLoop = abLoop,
                pendingLoopStartMs = pendingLoopStartMs,
                onAddBookmark = { pos, title, note, kind, result ->
                    playerViewModel.addBookmark(pos, title, note, kind, result)
                },
                onUpdateBookmark = { mark, pos, title, note, kind, result ->
                    playerViewModel.updateBookmark(
                        mark, pos, title, note, kind, result,
                    )
                },
                onDeleteBookmark = { playerViewModel.deleteBookmark(it) },
                onJumpToBookmark = { playerViewModel.jumpToBookmark(it) },
                onLoopBookmark = { playerViewModel.loopBookmark(it) },
                onPreviousChapter = { playerViewModel.previousChapter() },
                onNextChapter = { playerViewModel.nextChapter() },
                onSetLoopPointA = { playerViewModel.setLoopPointA() },
                onSetLoopPointB = { playerViewModel.setLoopPointB() },
                onClearLoop = { playerViewModel.clearLoop() },
                queueHistory = queueHistory,
                onRestoreQueueHistory = { entry ->
                    playerViewModel.restoreQueueHistory(entry, songs)
                },
                onClearQueueHistory = {
                    playerViewModel.clearQueueHistory(songs)
                },
                libraries = libraries,
                playlistMessage = playlistMessage,
                onSaveQueueAsNewPlaylist = { name, queueSongs ->
                    libraryViewModel.createLibraryWithSongs(
                        name, queueSongs,
                    )
                },
                onAddQueueToPlaylist = { libraryId, queueSongs ->
                    libraryViewModel.addSongsToLibrary(
                        libraryId, queueSongs,
                    )
                },
                surround8dEnabled = surround8dEnabled,
                onSetSurround8d = {
                    playerViewModel.setSurround8d(it)
                },
                onResetOriginalSound = {
                    // v4.54 hotfix: neutral sound in one tap —
                    // 8D off, this section back to 1x live and
                    // saved; other sections untouched.
                    playerViewModel.setSurround8d(false)
                    val category = currentSong?.let { song ->
                        com.offerpk.musicdownloader.data
                            .ContentCategory.entries
                            .firstOrNull {
                                it.name == song.category
                            }
                    }
                    if (category != null) {
                        categorySpeeds =
                            categorySpeeds + (category to 1f)
                        app.settings.setSpeedForCategory(
                            category, 1f,
                        )
                    }
                    playerViewModel.setSpeed(1f)
                },
                onBack = {
                    showNowPlaying = false
                    returnToHubIfNeeded()
                },
                onGoToArtist = { song ->
                    // v4.33: artist group in the song's own
                    // section; unknown category never lands.
                    com.offerpk.musicdownloader.ui.AiNavRouting
                        .artistLanding(song)
                        ?.let { landing ->
                            showNowPlaying = false
                            openLibraryLanding(landing)
                        }
                },
            )
            val lyricsSong = currentSong
            if (showLyrics && lyricsSong != null) {
                LyricsSheet(
                    song = lyricsSong,
                    positionMs = positionMs,
                    repository = com.offerpk.musicdownloader.data
                        .LyricsRepository(app.database.lyricsDao()),
                    settings = app.settings,
                    isPlaying = isPlaying,
                    playbackSpeed = playbackSpeed,
                    onSeek = { playerViewModel.seekTo(it) },
                    onDismiss = { showLyrics = false },
                )
            }
        }
        return
    }

    // Library detail screen state (hoisted: hooks must not sit inside
    // a conditional branch).
    var detailLibrary by remember { mutableStateOf<Library?>(null) }
    LaunchedEffect(openLibraryId, libraries) {
        // Live libraries flow first, so a cover/rename change is
        // reflected on the open detail screen immediately.
        detailLibrary = openLibraryId?.let { id ->
            libraries.firstOrNull { it.library.id == id }?.library
                ?: libraryViewModel.libraryById(id)
        }
    }
    val detailSongs by remember(openLibraryId) {
        openLibraryId?.let { libraryViewModel.librarySongs(it) }
            ?: kotlinx.coroutines.flow.flowOf(emptyList())
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val detailLibraryId = openLibraryId
    val libraryForDetail = detailLibrary
    if (detailLibraryId != null && libraryForDetail != null) {
        BackHandler { openLibraryId = null }
        Surface(
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.fillMaxSize()
                .safeDrawingPadding()
                .imePadding(),
        ) {
            // v4.12: per-library state (selection, picker,
            // sort) must never leak into another library.
            androidx.compose.runtime.key(detailLibraryId) {
            LibraryDetailScreen(
            library = libraryForDetail,
            songs = detailSongs,
            allSongs = songs,
            currentSongId = currentSong?.id,
            onPlay = { playerViewModel.playSongs(it) },
            onSongTap = { song, shown ->
                // Intentional playlist: tapped track first, then
                // the rest of this library exactly as shown (sort
                // applied, mixed categories kept on purpose), so a
                // tap and the Play button queue the same list.
                playerViewModel.playFromIntentionalList(song, shown)
                showNowPlaying = true
            },
            onToggleFavourite = { libraryViewModel.toggleFavourite(it) },
            onRemoveFromLibrary = {
                libraryViewModel.removeSongFromLibrary(detailLibraryId, it)
            },
            onAddSongs = { libraryViewModel.addSongsToLibrary(detailLibraryId, it) },
            onImportM3u = {
                libraryViewModel.importM3uIntoLibrary(detailLibraryId, it)
            },
            onRename = { libraryViewModel.renameLibrary(libraryForDetail, it) },
            onApplyLibraryArtwork = { uri ->
                libraryViewModel.applyLibraryArtwork(libraryForDetail, uri)
            },
            onApplySongArtwork = { song, uri ->
                libraryViewModel.applySongArtwork(song, uri)
            },
            onDelete = {
                libraryViewModel.deleteLibrary(libraryForDetail)
                openLibraryId = null
            },
            onBack = { openLibraryId = null },
            onGoToArtist = { song ->
                com.offerpk.musicdownloader.ui.AiNavRouting
                    .artistLanding(song)?.let { landing ->
                        openLibraryId = null
                        openLibraryLanding(landing)
                    }
            },
            playlistMessage = playlistMessage,
            shuffleEnabled = shuffleEnabled,
            )
            }
        }
        return
    }

    trimSong?.let { song ->
        BackHandler { trimSong = null }
        Surface(
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.fillMaxSize()
                .safeDrawingPadding()
                .imePadding(),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                androidx.compose.material3.TextButton(
                    onClick = { trimSong = null },
                ) { androidx.compose.material3.Text(stringResource(R.string.common_back_arrow)) }
                TrimmerScreen(song = song)
            }
        }
        return
    }
    if (showEqualizer) {
        BackHandler {
            showEqualizer = false
            returnToHubIfNeeded()
        }
        Surface(
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.fillMaxSize()
                .safeDrawingPadding()
                .imePadding(),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                androidx.compose.material3.TextButton(
                    onClick = {
                        showEqualizer = false
                        returnToHubIfNeeded()
                    },
                ) { androidx.compose.material3.Text(stringResource(R.string.common_back_arrow)) }
                EqualizerScreen(
                    settings = app.settings,
                    speeds = categorySpeeds,
                    // v4.33: speed chips open on the playing
                    // song's section (preview/podcast have no
                    // section, so they keep the default).
                    initialSpeedCategory =
                        if (preview == null && podcast == null) {
                            com.offerpk.musicdownloader.data
                                .ContentCategory.parseStrict(
                                    currentSong?.category,
                                )
                        } else {
                            null
                        },
                    onSpeedChange = { category, value ->
                        categorySpeeds = categorySpeeds + (category to value)
                        app.settings.setSpeedForCategory(category, value)
                        // Apply live only when that very section is
                        // playing; setting Naat speed must not change
                        // a Songs track (or a preview/podcast) now.
                        if (preview == null && podcast == null &&
                            currentSong?.category == category.name
                        ) {
                            playerViewModel.setSpeed(value)
                        }
                    },
                    onApply = { playerViewModel.applyEqualizer() },
                )
            }
        }
        return
    }
    if (showDownloads) {
        BackHandler {
            showDownloads = false
            returnToHubIfNeeded()
        }
        Surface(
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.fillMaxSize()
                .safeDrawingPadding()
                .imePadding(),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                androidx.compose.material3.TextButton(
                    onClick = {
                        showDownloads = false
                        returnToHubIfNeeded()
                    },
                ) { androidx.compose.material3.Text(stringResource(R.string.common_back_arrow)) }
                DownloadsQueueScreen(
                    // v4.62 slice B: confirmed delete of one
                    // failed Songs job's incomplete file.
                    // Only identity-proven .part files in the
                    // music folder go; a busy copy, an
                    // unprovable link or a finished song
                    // deletes nothing.
                    onDeleteSongsPartial = { job ->
                        val recovery = com.offerpk
                            .musicdownloader.download
                            .SongsFailedRecovery
                        val identity = recovery
                            .partialIdentityOf(job.owner, job.url)
                        val busy = com.offerpk.musicdownloader
                            .download.DownloadQueue
                            .snapshots.value.any {
                                it !== job &&
                                    (it.status == com.offerpk
                                        .musicdownloader.download
                                        .DownloadQueue.JobStatus
                                        .ACTIVE ||
                                        it.status == com.offerpk
                                            .musicdownloader
                                            .download.DownloadQueue
                                            .JobStatus.QUEUED) &&
                                    recovery.sameSong(
                                        job.url, it.url,
                                    )
                            }
                        if (identity == null || busy ||
                            job.category != com.offerpk
                                .musicdownloader.data
                                .ContentCategory.SONGS
                        ) {
                            0
                        } else {
                            // A YouTube song partial sits in
                            // the music folder root as
                            // <videoId>.<ext>.part; finished
                            // songs move into Songs/.
                            val dir =
                                app.downloadEngine.musicDir
                            var removed = 0
                            dir.listFiles()?.forEach { file ->
                                if (file.isFile &&
                                    recovery.canDeletePartial(
                                        confirmed = true,
                                        fileName = file.name,
                                        identity = identity,
                                        duplicate = com.offerpk
                                            .musicdownloader
                                            .download
                                            .SongsFailedRecovery
                                            .Duplicate.NONE,
                                    ) &&
                                    runCatching { file.delete() }
                                        .getOrDefault(false)
                                ) {
                                    removed++
                                }
                            }
                            removed
                        }
                    },
                    onRetry = { job ->
                        // Retry keeps the job's category chip
                        // choice. v4.32: a still-live explicit
                        // grant rides along; retry itself
                        // grants nothing new (v4.31 gates).
                        // v4.41: every owner also carries
                        // the job's own Wi-Fi flag, and the
                        // YouTube path no longer mints a
                        // fresh grant inside downloadAnyway.
                        val retryGrant = com.offerpk
                            .musicdownloader.download
                            .DownloadQueueUx
                            .effectiveGateOverride(
                                com.offerpk.musicdownloader
                                    .download.DownloadQueueUx
                                    .PendingJob(
                                        job.owner, job.url,
                                        job.category, job.options,
                                        job.gateOverride,
                                        job.gateOverrideAtMs,
                                    ),
                                System.currentTimeMillis(),
                            )
                        when (job.owner) {
                            "facebook" -> facebookViewModel.download(
                                job.url, job.category, job.options,
                                retryGrant, job.gateOverrideAtMs,
                                wifiOnly = job.wifiOnly,
                                aiOrigin = job.aiOrigin,
                                manualAsk = true,
                                heldLabel = job.heldLabel,
                            )
                            "tiktok" -> tiktokViewModel.download(
                                job.url, job.category, job.options,
                                retryGrant, job.gateOverrideAtMs,
                                wifiOnly = job.wifiOnly,
                                aiOrigin = job.aiOrigin,
                                manualAsk = true,
                                heldLabel = job.heldLabel,
                            )
                            // v4.31: a failed Instagram/web job
                            // retries on the shared-audio path
                            // (ig-/web- prefix, own snapshot,
                            // gates rechecked) — downloadAnyway
                            // rebuilt it as a YouTube job and
                            // bypassed every gate.
                            else -> if (
                                com.offerpk.musicdownloader
                                    .download.WifiOnlyGate
                                    .isSharedAudioUrl(job.url)
                            ) {
                                app.downloadEngine
                                    .downloadSharedAudio(
                                        job.url,
                                        com.offerpk
                                            .musicdownloader
                                            .download.WifiOnlyGate
                                            .sharedSourceLabel(
                                                job.url,
                                            ),
                                        job.category,
                                        options = job.options,
                                        explicitGateOverride =
                                            retryGrant,
                                        gateOverrideAtMs =
                                            job.gateOverrideAtMs,
                                        wifiOnly = job.wifiOnly,
                                        aiOrigin = job.aiOrigin,
                                        manualAsk = true,
                                        heldLabel = job.heldLabel,
                                    )
                            } else {
                                downloadViewModel
                                    .downloadAnyway(
                                        job.url, job.category,
                                        job.options,
                                        gateOverride = retryGrant,
                                        gateOverrideAtMs =
                                            job.gateOverrideAtMs,
                                        wifiOnly = job.wifiOnly,
                                        aiOrigin = job.aiOrigin,
                                        manualAsk = true,
                                        heldLabel = job.heldLabel,
                                    )
                            }
                        }
                    },
                    // Active card only (v3.44): cancelling the
                    // running job must not drop that owner's
                    // queued jobs behind it.
                    onCancelOwner = { job ->
                        // v4.43 cancel identity: owner +
                        // pair + generation of THIS card;
                        // a stale/double tap never
                        // cancels the next job.
                        val identity = com.offerpk
                            .musicdownloader.download
                            .DownloadQueue.ActiveIdentity(
                                job.owner, job.url,
                                job.category, job.options,
                                job.generation,
                            )
                        when (job.owner) {
                            "facebook" ->
                                facebookViewModel
                                    .cancelActiveOnly(identity)
                            "tiktok" ->
                                tiktokViewModel
                                    .cancelActiveOnly(identity)
                            else ->
                                downloadViewModel
                                    .cancelActiveOnly(identity)
                        }
                    },
                    // Held jobs from every engine (v3.43), each
                    // action routed to its own engine with its
                    // own category + options snapshot.
                    waitingJobs = WaitingJobs.fromStates(
                        downloadState, facebookState, tiktokState,
                    ),
                    onDownloadWaitingNow = { waiting ->
                        when (waiting.owner) {
                            "facebook" ->
                                facebookViewModel.downloadNowAnyway(waiting)
                            "tiktok" ->
                                tiktokViewModel.downloadNowAnyway(waiting)
                            else ->
                                downloadViewModel.downloadNowAnyway(waiting)
                        }
                    },
                    onCancelWaiting = { waiting ->
                        // v4.43: the tap names this exact
                        // waiting job (owner+URL+category
                        // +options+gate); mismatch no-op.
                        when (waiting.owner) {
                            "facebook" ->
                                facebookViewModel
                                    .cancelWaiting(waiting)
                            "tiktok" ->
                                tiktokViewModel
                                    .cancelWaiting(waiting)
                            else ->
                                downloadViewModel
                                    .cancelWaiting(waiting)
                        }
                    },
                    // Saved held-overflow links (v3.44), each
                    // routed to its own engine/pair.
                    heldJobs = heldJobs,
                    onStartHeld = { held ->
                        when (held.owner) {
                            "facebook" ->
                                facebookViewModel.startHeldLink(held)
                            "tiktok" ->
                                tiktokViewModel.startHeldLink(held)
                            else ->
                                downloadViewModel.startHeldLink(held)
                        }
                    },
                    onCancelHeld = { held ->
                        downloadViewModel.removeHeldLink(held)
                    },
                    // Bulk held cancel (v4.37): held
                    // store only, waiting/active/queued
                    // untouched.
                    onCancelAllHeld = {
                        downloadViewModel.cancelAllHeldLinks()
                    },
                    // Podcast queue work (v3.45): each action
                    // names its own episode; anyway beats the
                    // scheduler only, retry re-checks every
                    // gate, cancel keeps the partial file.
                    podcastJobs = PodcastQueueJobs.fromEpisodes(
                        podcastEpisodes,
                        scheduleBlocked = podcastViewModel
                            .scheduleBlockedNow(),
                        scheduleReason = podcastViewModel
                            .scheduleReasonNow(),
                        // v4.63 slice C: card position is
                        // the real start order (pin, then
                        // zyada-suna show on Wi-Fi).
                        showScores = podcastWifiShowScores,
                        globalWifiOnly = podcastViewModel
                            .wifiOnlyNow(),
                        nowMs = System.currentTimeMillis(),
                    ),
                    onPodcastDownloadNowAnyway = { id ->
                        podcastViewModel.downloadEpisodeNowAnyway(id)
                    },
                    onPodcastCancel = { id ->
                        podcastViewModel.cancelEpisodeDownload(id)
                    },
                    onPodcastRetry = { id ->
                        podcastViewModel.queueEpisodeDownload(id)
                    },
                    // Cap-held cancel: marker only (v4.36).
                    onPodcastCancelCapHeld = { id ->
                        com.offerpk.musicdownloader.download
                            .PodcastDownloadManager
                            .clearCapHeld(setOf(id))
                    },
                    // Failed dismiss: status returns to
                    // not-downloaded, partial kept.
                    onPodcastDismissFailed = { id ->
                        podcastViewModel.cancelEpisodeDownload(id)
                    },
                    onPodcastDismissAllFailed = {
                        podcastEpisodes.filter {
                            it.status == com.offerpk
                                .musicdownloader.download
                                .PodcastDownloadStatus.FAILED
                        }.forEach { episode ->
                            podcastViewModel
                                .cancelEpisodeDownload(episode.id)
                        }
                    },
                    subscriptionSummary =
                        PodcastSubscriptionPlanner.checkSummary(
                            podcastSubscriptions,
                            System.currentTimeMillis(),
                        ),
                    subscriptionChecking = subscriptionChecking,
                    subscriptionCheckingLabel =
                        subscriptionProgress?.let { progress ->
                            val name = progress.title
                                .ifBlank { progress.url }
                            "$name (${progress.index}/" +
                                "${progress.total})"
                        },
                    onCheckSubscriptions = {
                        podcastViewModel.checkSubscriptionsNow()
                    },
                )
            }
        }
        return
    }


    if (showDiagnostics) {
        BackHandler {
            showDiagnostics = false
            returnToHubIfNeeded()
        }
        Surface(
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.fillMaxSize()
                .safeDrawingPadding()
                .imePadding(),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                androidx.compose.material3.TextButton(
                    onClick = {
                        showDiagnostics = false
                        returnToHubIfNeeded()
                    },
                ) { androidx.compose.material3.Text(stringResource(R.string.common_back_arrow)) }
                DiagnosticsScreen(
                    engineReady = downloadViewModel.engineReady,
                    ytdlpVersion = downloadViewModel.ytdlpVersion,
                    librarySongCount = songs.size,
                    heldSavedCount = heldJobs.size,
                    podcastCounts = PodcastQueueJobs.counts(
                        PodcastQueueJobs.fromEpisodes(podcastEpisodes),
                    ),
                    subscriptionSummary =
                        PodcastSubscriptionPlanner.checkSummary(
                            podcastSubscriptions,
                            System.currentTimeMillis(),
                        ),
                    // Radio primitives only (v3.76): active,
                    // declared bitrate/codec, error code —
                    // station name/url/uuid/tags stay here.
                    radioActive = radioStation != null,
                    radioDeclaredBitrateKbps =
                        radioStation?.bitrate ?: 0,
                    radioCodec = radioStation?.codec.orEmpty(),
                    radioErrorCode =
                        if (radioStation != null) {
                            playerError?.errorCode
                        } else {
                            null
                        },
                    playbackState = playerViewModel.playbackState,
                )
            }
        }
        return
    }

    if (showLibraryHealth) {
        BackHandler {
            showLibraryHealth = false
            returnToHubIfNeeded()
        }
        Surface(
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.fillMaxSize()
                .safeDrawingPadding()
                .imePadding(),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                androidx.compose.material3.TextButton(
                    onClick = {
                        showLibraryHealth = false
                        returnToHubIfNeeded()
                    },
                ) { androidx.compose.material3.Text(stringResource(R.string.common_back_arrow)) }
                LibraryHealthScreen(
                    songs = songs,
                    missingFileSongIds = missingFileSongIds,
                    loadLyrics = {
                        com.offerpk.musicdownloader.data
                            .LyricsRepository(app.database.lyricsDao())
                            .all()
                    },
                    onRefreshMissing = {
                        libraryViewModel.refreshMissingFiles()
                    },
                    onCleanupBroken = {
                        libraryViewModel.cleanupBrokenEntries()
                    },
                    duplicateReview = duplicateReview,
                    duplicateMessage = duplicateMessage,
                    playlistNames = libraries.associate {
                        it.library.id to it.library.name
                    },
                    onScanDuplicates = {
                        libraryViewModel.scanDuplicates()
                    },
                    onCancelDuplicateScan = {
                        libraryViewModel.cancelDuplicateScan()
                    },
                    // Preview one copy only: a single-song queue,
                    // so previewing a cross-section group can
                    // never mix Songs / Naat / Qawwali playback.
                    onPreviewSong = { song ->
                        playerViewModel.playSong(song, listOf(song))
                    },
                    onApplyDuplicateMerge = { group, keepId, options ->
                        libraryViewModel.applyDuplicateMerge(
                            group, keepId, options,
                        )
                    },
                    movedState = movedDuplicates,
                    movedMessage = movedMessage,
                    onScanMoved = {
                        libraryViewModel.scanMovedDuplicates()
                    },
                    // Only the confirmation dialog calls this.
                    onDeleteMoved = { selectedIds ->
                        libraryViewModel
                            .deleteMovedDuplicates(selectedIds)
                    },
                    relinkState = relinkState,
                    relinkMessage = relinkMessage,
                    onScanRelink = {
                        libraryViewModel.scanRelink()
                    },
                    // Only the confirmation dialogs call these.
                    onApplyRelink = { selectedIds ->
                        libraryViewModel.applyRelink(selectedIds)
                    },
                    onImportOrphans = { selectedPaths ->
                        libraryViewModel
                            .importOrphans(selectedPaths)
                    },
                    renameState = renameState,
                    renameMessage = renameMessage,
                    onScanRename = {
                        libraryViewModel.scanPublicRename()
                    },
                    // Only the confirmation dialog calls this.
                    onApplyRename = { selectedIds ->
                        libraryViewModel
                            .applyPublicRename(selectedIds)
                    },
                    trashedSongs = trashedSongs,
                    onRestoreTrashed = { song ->
                        libraryViewModel.restoreTrashedSong(song)
                    },
                    // Only the trash confirmation dialogs call
                    // this, with the exact list shown (v3.09).
                    onDeleteTrashedPermanently = { chosen ->
                        libraryViewModel
                            .deleteTrashedPermanently(chosen)
                    },
                )
            }
        }
        return
    }

    if (showStorageAnalyzer) {
        BackHandler {
            showStorageAnalyzer = false
            returnToHubIfNeeded()
        }
        Surface(
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.fillMaxSize()
                .safeDrawingPadding()
                .imePadding(),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                androidx.compose.material3.TextButton(
                    onClick = {
                        showStorageAnalyzer = false
                        returnToHubIfNeeded()
                    },
                ) { androidx.compose.material3.Text(stringResource(R.string.common_back_arrow)) }
                StorageAnalyzerScreen(
                    songs = songs,
                    // App cache roots only: downloaded audio is
                    // never inside them and never a cache entry.
                    cacheRoots = listOfNotNull(
                        app.cacheDir, app.externalCacheDir,
                    ),
                    podcastDir = app.downloadEngine.podcastDir,
                    // Only the tracks ticked in the analyzer,
                    // through the existing delete path.
                    onDeleteSongs = { chosen ->
                        chosen.forEach {
                            libraryViewModel.deleteSong(it)
                        }
                    },
                )
            }
        }
        return
    }

    toolsNewTab?.let { tabName ->
        BackHandler {
            toolsNewTab = null
            if (toolsNewReturnToHub) {
                returnToHub()
            } else {
                showToolsHub = false
            }
        }
        Surface(
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.fillMaxSize()
                .safeDrawingPadding()
                .imePadding(),
        ) {
            ToolsStudioNewScreen(
                tab = ToolsNewTab.valueOf(tabName),
                songs = songs,
                settings = app.settings,
                repository = app.repository,
                playerViewModel = playerViewModel,
                onBack = {
                    toolsNewTab = null
                    if (toolsNewReturnToHub) {
                        returnToHub()
                    } else {
                        showToolsHub = false
                    }
                },
                libraries = libraries,
                libraryRepository = app.libraryRepository,
                autoDjAnalysis = app.autoDjAnalysis,
                onSavePlaylist = { name, mixSongs ->
                    libraryViewModel.createLibraryWithSongs(name, mixSongs)
                },
            )
        }
        return
    }

    if (showAiHome) {
        // Back (button or system) returns to the Tools hub
        // it was opened from, never out of the app (v3.70).
        BackHandler {
            showAiHome = false
            returnToHub()
        }
        Surface(
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.fillMaxSize()
                .safeDrawingPadding()
                .imePadding(),
        ) {
            Column(
                modifier = Modifier.fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
            ) {
                androidx.compose.material3.TextButton(
                    onClick = {
                        showAiHome = false
                        returnToHub()
                    },
                ) {
                    androidx.compose.material3.Text(
                        stringResource(R.string.common_back_arrow),
                    )
                }
                com.offerpk.musicdownloader.ui.AiHomeSection(
                    settings = app.settings,
                    onOpenSettings = { openGeminiSettings() },
                    onOpenDownloads = { openAiDownloads() },
                    onOpenDefault100 = { openDefault100() },
                    onOpenPodcastUrdu = { openPodcastUrdu() },
                )
            }
        }
        return
    }

    if (showToolsHub) {
        BackHandler { showToolsHub = false }
        // Live AI status for the hub's AI row, read fresh
        // each time the hub opens (v3.70).
        val aiTodayCount = remember(showToolsHub) {
            com.offerpk.musicdownloader.ai.AiSongsPolicy
                .dailyCountToday(
                    com.offerpk.musicdownloader.ai
                        .AiSongsStore(app).load().entries,
                    com.offerpk.musicdownloader.ai
                        .PodcastAiPolicy.today(),
                )
        }
        val aiHasKey = remember(showToolsHub) {
            com.offerpk.musicdownloader.ai
                .GeminiKeyStore(app).hasKey()
        }
        val aiStatusText = stringResource(
            R.string.ai_home_status,
            stringResource(
                if (app.settings.aiDailySongsEnabled) {
                    R.string.ai_home_on
                } else {
                    R.string.ai_home_off
                },
            ),
            aiTodayCount,
            stringResource(
                if (aiHasKey) {
                    R.string.ai_home_key_saved
                } else {
                    R.string.ai_home_key_none
                },
            ),
        )
        Surface(
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.fillMaxSize()
                .safeDrawingPadding()
                .imePadding(),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                androidx.compose.material3.TextButton(
                    onClick = { showToolsHub = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { androidx.compose.material3.Text(stringResource(R.string.common_back_arrow)) }
                ToolsStudioScreen(
                    hoistedQuery = toolsQueryState,
                    hoistedListState = toolsListState,
                    focusEntryId = if (hubFocusPending) {
                        lastHubEntryId
                    } else {
                        null
                    },
                    focusNonce = hubFocusNonce,
                    onFocusConsumed = {
                        hubFocusPending = false
                    },
                    aiStatusText = aiStatusText,
                    hasCurrentSong = currentSong != null,
                    onOpen = { entry ->
                        lastHubEntryId = entry.id
                        hubFocusPending = false
                        val destination = entry.destination
                        // Navigation only: playback is never
                        // started, stopped or switched, so
                        // Songs / Naat / Qawwali stay isolated.
                        showToolsHub = false
                        toolsNewReturnToHub = true
                        // Overlays opened from here return to
                        // the hub on Back (v3.71); tab landings
                        // are destinations, not overlays.
                        overlayReturnToHub = when (destination) {
                            ToolsDestination.EQUALIZER,
                            ToolsDestination.DOWNLOADS_QUEUE,
                            ToolsDestination.DIAGNOSTICS,
                            ToolsDestination.LIBRARY_HEALTH,
                            ToolsDestination.STORAGE_ANALYZER,
                            ToolsDestination.CAR_MODE -> true
                            // Now Playing only opens as an
                            // overlay when a song is current;
                            // otherwise this lands on Library.
                            ToolsDestination
                                .NOW_PLAYING_OR_LIBRARY,
                            ToolsDestination.NOW_PLAYING_8D ->
                                currentSong != null
                            else -> false
                        }
                        when (destination) {
                            ToolsDestination.EQUALIZER ->
                                showEqualizer = true
                            ToolsDestination.DOWNLOADS_QUEUE ->
                                showDownloads = true
                            ToolsDestination.DIAGNOSTICS ->
                                showDiagnostics = true
                            ToolsDestination.LIBRARY_HEALTH ->
                                showLibraryHealth = true
                            ToolsDestination.STORAGE_ANALYZER ->
                                showStorageAnalyzer = true
                            ToolsDestination.CAR_MODE ->
                                showCarMode = true
                            ToolsDestination.DOWNLOAD_TAB -> {
                                tab = Tab.DOWNLOAD
                                val anchor = DownloadAnchors
                                    .forEntry(entry)
                                if (anchor != null) {
                                    downloadAnchorNonce++
                                    downloadAnchorRequest =
                                        anchor to
                                            downloadAnchorNonce
                                    tabReturnToHub = true
                                }
                            }
                            ToolsDestination.LIBRARY_TAB ->
                                if (entry.id == "smart") {
                                    openLibraryLanding(
                                        AiNavRouting.smartLanding(),
                                    )
                                } else {
                                    tab = Tab.LIBRARY
                                }
                            ToolsDestination.REMIX_LAB ->
                                toolsNewTab = ToolsNewTab.REMIX.name
                            ToolsDestination.LIVE_RADIO ->
                                toolsNewTab = ToolsNewTab.RADIO.name
                            ToolsDestination.AMBIENT_MIXER ->
                                toolsNewTab = ToolsNewTab.AMBIENT.name
                            ToolsDestination.AUTO_DJ ->
                                toolsNewTab = ToolsNewTab.AUTO_DJ.name
                            ToolsDestination.AI_HOME ->
                                showAiHome = true
                            ToolsDestination.PODCAST_TAB ->
                                openPodcastUrdu()
                            ToolsDestination.DEFAULT100 ->
                                openDefault100()
                            ToolsDestination.NOW_PLAYING_OR_LIBRARY ->
                                if (currentSong != null) {
                                    showNowPlaying = true
                                } else {
                                    tab = Tab.LIBRARY
                                }
                            ToolsDestination.LIBRARY_NAAT ->
                                openLibraryLanding(
                                    AiNavRouting.sectionLanding(
                                        ContentCategory.NAAT,
                                    ),
                                )
                            ToolsDestination.LIBRARY_QAWWALI ->
                                openLibraryLanding(
                                    AiNavRouting.sectionLanding(
                                        ContentCategory.QAWWALI,
                                    ),
                                )
                            ToolsDestination.LIBRARY_FAVOURITES ->
                                openLibraryLanding(
                                    AiNavRouting
                                        .favouritesLanding(),
                                )
                            ToolsDestination.LIBRARY_PLAYLISTS ->
                                openLibraryLanding(
                                    AiNavRouting
                                        .playlistsLanding(),
                                )
                            ToolsDestination.NOW_PLAYING_8D ->
                                if (currentSong != null) {
                                    // 8D toggle lives in Now
                                    // Playing; Back returns here.
                                    showNowPlaying = true
                                } else {
                                    tab = Tab.LIBRARY
                                }
                            ToolsDestination.PODCAST_PLAIN -> {
                                // Plain Podcast tab: language
                                // choice is left exactly as saved.
                                tab = Tab.PODCAST
                            }
                        }
                    },
                )
            }
        }
        return
    }

    if (showBatteryGuide) {
        BatteryGuideDialog(
            onOpenSettings = {
                app.settings.batteryGuideSeen = true
                showBatteryGuide = false
                if (!openBatterySettings(app)) {
                    Toast.makeText(
                        app,
                        R.string.battery_guide_open_failed,
                        Toast.LENGTH_LONG,
                    ).show()
                }
            },
            onDismiss = {
                app.settings.batteryGuideSeen = true
                showBatteryGuide = false
            },
        )
    }

    Scaffold(
        bottomBar = {
            MainBottomBar(
                tab = tab,
                onTabSelected = {
                    // Same-tab re-tap is not leaving (v3.85).
                    if (it != tab) clearHubLanding()
                    tab = it
                },
                currentSong = currentSong,
                isPlaying = isPlaying,
                positionMs = positionMs,
                durationMs = durationMs,
                onTogglePlayPause = { playerViewModel.togglePlayPause() },
                onNext = { playerViewModel.next() },
                onPrevious = { playerViewModel.previous() },
                onMiniPlayerTap = {
                    overlayReturnToHub = false
                    showNowPlaying = true
                },
                sleepRemainingMs = sleepRemainingMs,
                sleepEndOfTrack = sleepEndOfTrack,
                sleepFinishTrack = sleepFinishTrack,
                isBuffering = com.offerpk.musicdownloader
                    .playback.PlayIntentPolicy
                    .isBuffering(playbackStateNow),
                hasNext = transportNow.hasNext,
                previousEnabled = transportNow.previousEnabled,
                previousRestarts = transportNow.previousRestarts,
                isAiDownload = currentSong?.let { song ->
                    com.offerpk.musicdownloader.ai.AiTagPolicy
                        .isAiDownload(song, aiTaggedKeysNow)
                } ?: false,
            )
        },
    ) { padding ->
        when (tab) {
            // v4.34: the missing-download callback rides a
            // CompositionLocal to NetworkBackupSection,
            // past DownloadScreen unchanged.
            Tab.DOWNLOAD -> androidx.compose.runtime
                .CompositionLocalProvider(
                    com.offerpk.musicdownloader.ui
                        .LocalBackupMissingDownload provides
                        backupMissingDownloadHandler,
                ) {
                    DownloadScreen(
                viewModel = downloadViewModel,
                updateViewModel = updateViewModel,
                settings = app.settings,
                themeConfig = themeConfig,
                onThemeConfigChange = onThemeConfigChange,
                sharedLink = if (sharedTab == Tab.DOWNLOAD) sharedLink else null,
                autoDownloadShared = sharedAutoDownload,
                onSharedLinkConsumed = onSharedLinkConsumed,
                onOpenLibrary = { tab = Tab.LIBRARY },
                onPlaySongId = { id ->
                    songs.firstOrNull { it.id == id }?.let { song ->
                        playerViewModel.playSong(song, songs)
                        showNowPlaying = true
                    }
                },
                onCleanupBroken = { libraryViewModel.cleanupBrokenEntries() },
                onOpenDownloads = {
                    overlayReturnToHub = false
                    showDownloads = true
                },
                onOpenDiagnostics = {
                    overlayReturnToHub = false
                    showDiagnostics = true
                },
                onOpenToolsHub = { showToolsHub = true },
                onOpenWorldRadio = {
                    toolsNewReturnToHub = false
                    toolsNewTab = ToolsNewTab.RADIO.name
                },
                backupManager = com.offerpk.musicdownloader.data.BackupManager(
                    app.repository, app.libraryRepository,
                    com.offerpk.musicdownloader.data.LyricsRepository(
                        app.database.lyricsDao(),
                    ),
                    app.settings,
                    com.offerpk.musicdownloader.data.CustomArtworkStore
                        .directory(app),
                    app.bookmarkRepository,
                    podcastSubscriptionsProvider = {
                        com.offerpk.musicdownloader.download
                            .PodcastSubscriptionManager
                            .backupSnapshot()
                    },
                    podcastSubscriptionsRestorer = { restored ->
                        com.offerpk.musicdownloader.download
                            .PodcastSubscriptionManager
                            .restoreFromBackup(restored)
                    },
                    // Undo put-back for restore-tightened
                    // toggles (v4.43); never unsubscribes.
                    podcastToggleRestorer =
                        { url, auto, wifi, charging, maxQueue ->
                            com.offerpk.musicdownloader
                                .download
                                .PodcastSubscriptionManager
                                .restoreToggleUndo(
                                    url, auto, wifi,
                                    charging, maxQueue,
                                )
                        },
                    // Restore category moves use the safe
                    // mover: file folder + AI sync (v3.85).
                    podcastSpeedProvider = {
                        val prefs = app.getSharedPreferences(
                            "podcast-resume",
                            android.content.Context.MODE_PRIVATE,
                        )
                        if (prefs.contains("speed")) {
                            prefs.getFloat("speed", 1f)
                        } else {
                            null
                        }
                    },
                    podcastSpeedRestorer = { speed ->
                        app.getSharedPreferences(
                            "podcast-resume",
                            android.content.Context.MODE_PRIVATE,
                        ).edit().putFloat("speed", speed)
                            .apply()
                    },
                    // Facebook tab choice (v4.53 Core 4)
                    // through its engine owner, strict
                    // enum names both ways.
                    facebookOptionsProvider = {
                        app.facebookVideoEngine.mode.value
                            .name to
                            app.facebookVideoEngine
                                .videoQuality.value.name
                    },
                    facebookOptionsRestorer =
                        { mode, quality ->
                            var written = false
                            mode?.let { name ->
                                com.offerpk
                                    .musicdownloader.download
                                    .FacebookDownloadOptions
                                    .Mode.entries
                                    .firstOrNull {
                                        it.name == name
                                    }?.let {
                                        app.facebookVideoEngine
                                            .setMode(it)
                                        written = true
                                    }
                            }
                            quality?.let { name ->
                                com.offerpk
                                    .musicdownloader.download
                                    .FacebookDownloadOptions
                                    .VideoQuality.entries
                                    .firstOrNull {
                                        it.name == name
                                    }?.let {
                                        app.facebookVideoEngine
                                            .setVideoQuality(it)
                                        written = true
                                    }
                            }
                            written
                        },
                    categoryMoveHook = { songId, from, to ->
                        libraryViewModel
                            .moveCategoryForRestore(
                                songId, from, to,
                            )
                    },
                ),
                onBatchDownload = { intake ->
                    routeIntake(intake, openDownloads = true)
                },
                onPasteAutoDownload = { intake ->
                    routeIntake(intake, openDownloads = false)
                },
                geminiSettingsRequest = geminiSettingsRequest,
                onGeminiSettingsRequestConsumed = {
                    geminiSettingsRequest = 0
                },
                downloadAnchorRequest = downloadAnchorRequest,
                onDownloadAnchorConsumed = {
                    downloadAnchorRequest = null
                },
                showBackToHub = tabReturnToHub,
                onBackToHub = {
                    tabReturnToHub = false
                    returnToHub()
                },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                    )
                }
            Tab.FACEBOOK -> FacebookScreen(
                viewModel = facebookViewModel,
                sharedLink = if (sharedTab == Tab.FACEBOOK) sharedLink else null,
                autoDownloadShared = sharedAutoDownload,
                onSharedLinkConsumed = onSharedLinkConsumed,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            )
            Tab.TIKTOK -> TikTokScreen(
                viewModel = tiktokViewModel,
                sharedLink = if (sharedTab == Tab.TIKTOK) sharedLink else null,
                autoDownloadShared = sharedAutoDownload,
                onSharedLinkConsumed = onSharedLinkConsumed,
                onPasteAutoDownload = { intake ->
                    routeIntake(intake, openDownloads = false)
                },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            )
            Tab.PODCAST -> PodcastScreen(
                viewModel = podcastViewModel,
                playerViewModel = playerViewModel,
                urduController = podcastUrduController,
                transport = podcastTransport,
                urduLandingRequest = podcastUrduRequest,
                onUrduLandingRequestConsumed = {
                    podcastUrduRequest = 0
                },
                onOpenAiKeySettings = { openGeminiSettings() },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            )
            Tab.SEARCH -> SearchScreen(
                viewModel = searchViewModel,
                downloadViewModel = downloadViewModel,
                downloadedVideoIds = downloadedVideoIds,
                downloadedSongs = songs,
                aiTaggedKeys = aiTaggedKeysNow,
                onPlayDownloaded = { id, category ->
                    playDownloaded(id, category)
                },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            )
            Tab.LIBRARY -> LibraryScreen(
                initialSort = com.offerpk.musicdownloader.ui
                    .LibrarySort.parse(
                        app.settings.librarySortName,
                    ),
                onSortChange = { choice ->
                    app.settings.librarySortName = choice.name
                },
                songs = songs,
                favourites = favourites,
                libraries = libraries,
                currentSongId = currentSong?.id,
                onPlayAll = { shown -> playerViewModel.playAll(shown) },
                shuffleEnabled = shuffleEnabled,
                onSongTap = { song, shown, intentional ->
                    if (intentional) {
                        // Section favourites list: queue that list.
                        playerViewModel.playFromIntentionalList(song, shown)
                    } else {
                        // Section list (incl. library search): queue
                        // the song's whole section, favourites first.
                        playerViewModel.playSong(song, songs)
                    }
                    showNowPlaying = true
                },
                onPlayAiQueue = { queue ->
                    // Refusal is never silent (v3.87): a
                    // mixed/unknown queue shows why and
                    // Now Playing does not open on nothing.
                    if (playerViewModel.playAiQueue(queue)) {
                        showNowPlaying = true
                    } else {
                        Toast.makeText(
                            app,
                            R.string.queue_category_mismatch,
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                },
                onToggleFavourite = { libraryViewModel.toggleFavourite(it) },
                onDelete = { libraryViewModel.deleteSong(it) },
                onCreateLibrary = { libraryViewModel.createLibrary(it) },
                onCreateLibraryWithSong = { name, song ->
                    libraryViewModel.createLibraryWithSong(name, song)
                },
                onLibraryTap = { openLibraryId = it.id },
                onPlayLibrary = { library ->
                    scope.launch {
                        val list = libraryViewModel.librarySongs(library.id).first()
                        playerViewModel.playSongs(list)
                    }
                },
                onAddSongToLibrary = { libraryId, song ->
                    libraryViewModel.addSongToLibrary(libraryId, song)
                },
                onPlayNext = { song ->
                    if (!playerViewModel.playNext(song)) {
                        Toast.makeText(
                            app,
                            R.string.queue_category_mismatch,
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                },
                onAddToQueue = { song ->
                    if (!playerViewModel.addToQueue(song)) {
                        Toast.makeText(
                            app,
                            R.string.queue_category_mismatch,
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                },
                onTrim = { trimSong = it },
                onMoveCategory = { song, cat ->
                    libraryViewModel.moveCategory(song, cat)
                },
                onCopyPublic = { song ->
                    libraryViewModel.copyToPublic(song)
                },
                publicCopyRunning = libraryViewModel
                    .publicCopyRunning
                    .collectAsStateWithLifecycle().value,
                moveSnapshotBanner = libraryViewModel
                    .moveSnapshotBanner
                    .collectAsStateWithLifecycle().value,
                onAcknowledgeMoveSnapshot = {
                    libraryViewModel.acknowledgeMoveSnapshot()
                },
                repeatState = repeatState,
                onRepeatTarget = { playerViewModel.setRepeatTarget(it) },
                onAutoSortExisting = {
                    libraryViewModel.autoSortExisting()
                },
                autoSortRunning = autoSortRunning,
                autoSortResult = autoSortResult,
                canUndoMove = canUndoMove,
                moveUndoRunning = moveUndoRunning,
                moveUndoMessage = moveUndoMessage,
                moveUndoFocusNonce = libraryViewModel
                    .moveUndoFocusNonce
                    .collectAsStateWithLifecycle().value,
                moveAnnouncementNonce = libraryViewModel
                    .moveAnnouncementNonce
                    .collectAsStateWithLifecycle().value,
                bulkAnnouncementNonce = libraryViewModel
                    .bulkAnnouncementNonce
                    .collectAsStateWithLifecycle().value,
                autoSortAnnouncementNonce = libraryViewModel
                    .autoSortAnnouncementNonce
                    .collectAsStateWithLifecycle().value,
                onUndoMove = { libraryViewModel.undoLastMove() },
                onRefreshMoveUndo = {
                    libraryViewModel.refreshMoveUndo()
                    libraryViewModel
                        .refreshMoveSnapshotBanner()
                },
                playlistMessage = playlistMessage,
                onOpenLibraryHealth = {
                    overlayReturnToHub = false
                    showLibraryHealth = true
                },
                onOpenStorageAnalyzer = {
                    overlayReturnToHub = false
                    showStorageAnalyzer = true
                },
                onOpenCarMode = {
                    overlayReturnToHub = false
                    showCarMode = true
                },
                onOpenToolsHub = { showToolsHub = true },
                onOpenWorldRadio = {
                    toolsNewReturnToHub = false
                    toolsNewTab = ToolsNewTab.RADIO.name
                },
                onAddImportedSong = { song ->
                    libraryViewModel.addImportedSong(song)
                },
                onBulkSetFavourite = { selected, favourite ->
                    libraryViewModel.bulkSetFavourite(selected, favourite)
                },
                onBulkMoveCategory = { selected, cat ->
                    libraryViewModel.bulkMoveCategory(selected, cat)
                },
                // Missing re-download (v4.36): own
                // category, ordinary gates, no override
                // — same routing as the backup offer.
                onBulkRedownloadMissing = { items ->
                    items.map { item ->
                        app.downloadEngine.download(
                            item.watchUrl,
                            category = item.category,
                            manualAsk = true,
                        )
                    }
                },
                onAddSongsToLibrary = { libraryId, selected ->
                    libraryViewModel.addSongsToLibrary(libraryId, selected)
                },
                onCreateLibraryWithSongs = { name, selected ->
                    libraryViewModel.createLibraryWithSongs(name, selected)
                },
                onApplySongArtwork = { song, uri ->
                    libraryViewModel.applySongArtwork(song, uri)
                },
                bulkMessage = bulkMessage,
                bulkRunning = bulkRunning,
                onLoadEditorMetadata = { song ->
                    libraryViewModel.loadEditorMetadata(song)
                },
                onSaveMetadata = { song, previous, new ->
                    libraryViewModel.saveMetadata(song, previous, new)
                },
                onBulkUpdateMetadata = { selected, artist, album ->
                    libraryViewModel.bulkUpdateMetadata(
                        selected, artist, album,
                    )
                },
                metadataMessage = metadataMessage,
                metadataRunning = metadataRunning,
                canUndoMetadata = canUndoMetadata,
                onUndoMetadata = { libraryViewModel.undoLastMetadata() },
                requestedSection = librarySectionRequest,
                onRequestedSectionConsumed = { librarySectionRequest = null },
                requestedFavourites = libraryFavouritesRequest,
                onRequestedFavouritesConsumed = {
                    libraryFavouritesRequest = false
                },
                landingRequest = libraryLandingRequest,
                onLandingRequestConsumed = {
                    libraryLandingRequest = null
                },
                onVoiceResult = {
                    handleVoiceResult(
                        it, libraryShownSection,
                    )
                },
                onVoiceListeningStart = onVoiceListeningStart,
                onVoiceListeningEnd = onVoiceListeningEnd,
                onShownSectionChange = {
                    libraryShownSection = it
                },
                onDefault100Preview = { entry ->
                    default100Preview(entry)
                },
                onDefault100Download = { entry ->
                    default100Download(entry)
                },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            )
            Tab.DISCOVER -> DiscoverScreen(
                viewModel = discoverViewModel,
                searchViewModel = searchViewModel,
                downloadViewModel = downloadViewModel,
                downloadedCategoriesByVideoId =
                    downloadedCategoriesByVideoId,
                onPlayDownloaded = { id, category ->
                    playDownloaded(id, category)
                },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            )
        }
    }
}

/**
 * True when a car (not just any A2DP device — earbuds and speakers
 * count too) is connected right now.
 */
private fun isCarConnected(context: Context): Boolean =
    BluetoothReceiver.isCarAudioConnected(context)
