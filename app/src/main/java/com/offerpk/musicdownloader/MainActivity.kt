package com.offerpk.musicdownloader

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Podcasts
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.offerpk.musicdownloader.data.Library
import com.offerpk.musicdownloader.download.DownloadViewModel
import com.offerpk.musicdownloader.download.FacebookViewModel
import com.offerpk.musicdownloader.download.PodcastState
import com.offerpk.musicdownloader.download.PodcastViewModel
import com.offerpk.musicdownloader.download.TikTokViewModel
import com.offerpk.musicdownloader.download.extractFacebookUrl
import com.offerpk.musicdownloader.download.extractTikTokUrl
import com.offerpk.musicdownloader.download.extractYouTubeUrl
import com.offerpk.musicdownloader.playback.BluetoothReceiver
import com.offerpk.musicdownloader.playback.PreviewTrack
import com.offerpk.musicdownloader.search.DiscoverViewModel
import com.offerpk.musicdownloader.search.SearchUiState
import com.offerpk.musicdownloader.search.SearchViewModel
import com.offerpk.musicdownloader.ui.DiscoverScreen
import com.offerpk.musicdownloader.ui.DownloadScreen
import com.offerpk.musicdownloader.ui.FacebookScreen
import com.offerpk.musicdownloader.ui.PodcastScreen
import com.offerpk.musicdownloader.ui.TikTokScreen
import com.offerpk.musicdownloader.ui.LibraryDetailScreen
import com.offerpk.musicdownloader.ui.LibraryScreen
import com.offerpk.musicdownloader.ui.LibraryViewModel
import com.offerpk.musicdownloader.ui.MiniPlayer
import com.offerpk.musicdownloader.ui.MusicDownloaderTheme
import com.offerpk.musicdownloader.ui.NowPlayingScreen
import com.offerpk.musicdownloader.ui.PlayerViewModel
import com.offerpk.musicdownloader.ui.PreviewScreen
import com.offerpk.musicdownloader.ui.SearchScreen
import com.offerpk.musicdownloader.ui.UpdateDialog
import com.offerpk.musicdownloader.update.UpdateViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var app: MusicApp
    private lateinit var factory: AppViewModelFactory

    // A share (ACTION_SEND): the link to prefill, which tab it belongs
    // to, and whether the download should start by itself (only when a
    // real YouTube, Facebook or TikTok URL was found in the shared text).
    private var sharedLink by mutableStateOf<String?>(null)
    private var sharedTab by mutableStateOf<Tab?>(null)
    private var sharedAutoDownload by mutableStateOf(false)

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
        app = application as MusicApp
        factory = AppViewModelFactory(app)
        handleShareIntent(intent)
        requestNotificationPermissionOnce()
        setContent {
            MusicDownloaderTheme {
                MainScreen(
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
     * most once, and only while car auto-play is switched on: if the
     * user said no (or turned the feature off), never nag again on
     * later launches.
     */
    private fun requestBluetoothPermissionIfNeeded() {
        if (bluetoothPermissionRequested) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (!app.settings.bluetoothAutoplay) return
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

/**
 * Seven tabs: Download pastes a link — untouched since v1, still the
 * way it works. Facebook downloads a public Facebook video (mp4) the
 * same way. TikTok downloads just the song in a TikTok as an mp3.
 * Podcast streams a YouTube video's audio in the background without
 * downloading anything. Search finds a song by name, lets you listen
 * first, then downloads. Library is your downloaded music + your own
 * named libraries. Discover suggests new songs from what you already
 * have.
 */
private enum class Tab { DOWNLOAD, FACEBOOK, TIKTOK, PODCAST, SEARCH, LIBRARY, DISCOVER }

/**
 * Bottom-nav tab label. Seven tabs share one 360dp-wide bar, so each item
 * is only (360 - 6*8)/7 = 44.6dp wide and M3 gives the label just
 * 36.6dp after its 4dp-per-side padding — the default 12sp labelMedium
 * ("Download" = 56.8dp incl. its 0.5sp tracking) wraps mid-word and the
 * second line is cut by the bar's fixed 80dp height (v2.8.1 hotfix,
 * user screenshot 2026-12-09). 8sp is the largest size that fits the
 * longest label: "Download" in Bold measures 35.5dp at 8sp (Roboto
 * advances, measured — Medium is the same width), inside 36.6dp with
 * tracking removed. maxLines = 1 + softWrap = false so a label can
 * never wrap again; colour/weight still come from the M3 item style.
 */
@Composable
private fun NavLabel(text: String) {
    Text(
        text = text,
        maxLines = 1,
        softWrap = false,
        fontSize = 8.sp,
        letterSpacing = 0.sp,
    )
}

@Composable
private fun MainScreen(
    app: MusicApp,
    factory: AppViewModelFactory,
    sharedLink: String?,
    sharedTab: Tab?,
    sharedAutoDownload: Boolean,
    onSharedLinkConsumed: () -> Unit,
) {
    val libraryViewModel: LibraryViewModel = viewModel(factory = factory)
    val downloadViewModel: DownloadViewModel = viewModel(factory = factory)
    val facebookViewModel: FacebookViewModel = viewModel(factory = factory)
    val tiktokViewModel: TikTokViewModel = viewModel(factory = factory)
    val podcastViewModel: PodcastViewModel = viewModel(factory = factory)
    val playerViewModel: PlayerViewModel = viewModel(factory = factory)
    val searchViewModel: SearchViewModel = viewModel(factory = factory)
    val discoverViewModel: DiscoverViewModel = viewModel(factory = factory)
    val updateViewModel: UpdateViewModel = viewModel(factory = factory)
    val updateState by updateViewModel.state.collectAsState()

    val songs by libraryViewModel.songs.collectAsState()
    val favourites by libraryViewModel.favourites.collectAsState()
    val libraries by libraryViewModel.libraries.collectAsState()
    val currentSong by playerViewModel.currentSong.collectAsState()
    val isPlaying by playerViewModel.isPlaying.collectAsState()
    val positionMs by playerViewModel.positionMs.collectAsState()
    val durationMs by playerViewModel.durationMs.collectAsState()
    val queue by playerViewModel.queue.collectAsState()
    val currentIndex by playerViewModel.currentIndex.collectAsState()
    val repeatAll by playerViewModel.repeatAll.collectAsState()
    val isConnected by playerViewModel.isConnected.collectAsState()
    val preview by playerViewModel.preview.collectAsState()
    val podcast by playerViewModel.podcast.collectAsState()
    val podcastState by podcastViewModel.state.collectAsState()
    val podcastPlayRequest by podcastViewModel.playRequest.collectAsState()
    val playerError by playerViewModel.playerError.collectAsState()
    val previewRequest by searchViewModel.previewRequest.collectAsState()
    val searchState by searchViewModel.state.collectAsState()
    val downloadState by downloadViewModel.state.collectAsState()

    var tab by rememberSaveable { mutableStateOf(Tab.DOWNLOAD) }
    var showNowPlaying by rememberSaveable { mutableStateOf(false) }
    var openLibraryId by rememberSaveable { mutableStateOf<Long?>(null) }
    val scope = rememberCoroutineScope()

    // A share: bring its own tab forward (and leave the Now Playing
    // screen — the download itself is started by that tab's screen).
    // A preview keeps playing: sharing must not stop the audio.
    LaunchedEffect(sharedLink) {
        if (sharedLink != null) {
            tab = sharedTab ?: Tab.DOWNLOAD
            showNowPlaying = false
        }
    }

    val downloadedVideoIds = remember(songs) { songs.map { it.videoId }.toSet() }

    // A resolved preview: hand it to the player, then clear the request.
    LaunchedEffect(previewRequest) {
        val track: PreviewTrack? = previewRequest
        if (track != null) {
            playerViewModel.playPreview(track)
            searchViewModel.clearPreviewRequest()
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
        playerViewModel.playPodcast(request.track, request.startPositionMs)
        podcastViewModel.clearPlayRequest()
    }

    // A player error while a podcast streams: let the podcast tab
    // decide — it re-resolves an expired stream URL once and resumes,
    // or fails plainly. Errors with no podcast playing are ignored
    // there. positionMs is where playback stopped (polled every 500 ms
    // while playing, frozen once the error hit).
    LaunchedEffect(playerError) {
        val error = playerError ?: return@LaunchedEffect
        podcastViewModel.onPlayerError(error, positionMs)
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
                updateViewModel.onReturnedFromSettings()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    UpdateDialog(
        state = updateState,
        installedVersionName = updateViewModel.installedVersionName,
        onDownload = { updateViewModel.downloadUpdate(it) },
        onInstall = { updateViewModel.installUpdate(it) },
        onOpenUnknownSources = { updateViewModel.openUnknownSourcesSettings(app) },
        onCancelDownload = { updateViewModel.cancelDownload() },
        onDismiss = { updateViewModel.dismiss() },
    )

    // Auto-resume once per launch: reopen the app and pick up where the
    // music left off (also covers opening the app while already connected
    // to the car — e.g. the app was force-stopped earlier). Only when the
    // player is truly idle, though: if something is already playing, or a
    // queue / preview / podcast is already loaded (paused counts — the
    // service outlives the activity), resuming would restart that queue
    // from the saved point and throw away what the user is hearing.
    // durationMs is part of the check because the controller refresh sets
    // it synchronously on connect, while the queue/current-song flows are
    // rebuilt from the database a moment later — a paused queue can still
    // look empty here, but its duration is already known.
    var resumedOnce by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(isConnected, songs) {
        if (!isConnected || resumedOnce || songs.isEmpty()) return@LaunchedEffect
        // One decision per launch, whatever it is: later song-list changes
        // (a download finishing, a settings toggle mid-session) must not
        // start the music on their own.
        resumedOnce = true
        if (isPlaying || currentSong != null || queue.isNotEmpty() ||
            preview != null || podcast != null || durationMs > 0L
        ) {
            return@LaunchedEffect
        }
        val lastId = app.settings.lastSongId
        if (lastId == -1L) return@LaunchedEffect
        val resume = app.settings.autoResume ||
            (app.settings.bluetoothAutoplay && isCarConnected(app))
        if (!resume) return@LaunchedEffect
        playerViewModel.resumeLast(songs, lastId, app.settings.lastPositionMs)
    }

    // Playing a downloaded song from Search / Discover.
    fun playDownloaded(videoId: String) {
        val song = songs.firstOrNull { it.videoId == videoId } ?: return
        playerViewModel.playSong(song, songs)
        showNowPlaying = true
    }

    if (preview != null) {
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
                isDownloaded = track.videoId in downloadedVideoIds,
                downloadState = downloadState,
                onTogglePlayPause = { playerViewModel.togglePlayPause() },
                onSeek = { playerViewModel.seekTo(it) },
                onDownload = { downloadViewModel.download(track.watchUrl) },
                onBack = { playerViewModel.stopPreview() },
                onPrevious = previousResult?.let { result -> { searchViewModel.preview(result) } },
                onNext = nextResult?.let { result -> { searchViewModel.preview(result) } },
            )
        }
        return
    }

    if (showNowPlaying) {
        Surface(
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.fillMaxSize(),
        ) {
            NowPlayingScreen(
                song = currentSong,
                isPlaying = isPlaying,
                positionMs = positionMs,
                durationMs = durationMs,
                repeatAll = repeatAll,
                queue = queue,
                currentIndex = currentIndex,
                onTogglePlayPause = { playerViewModel.togglePlayPause() },
                onNext = { playerViewModel.next() },
                onPrevious = { playerViewModel.previous() },
                onSeek = { playerViewModel.seekTo(it) },
                onToggleRepeatAll = { playerViewModel.toggleRepeatAll() },
                onToggleFavourite = { libraryViewModel.toggleFavourite(it) },
                onSongTap = { playerViewModel.playSong(it, songs) },
                onBack = { showNowPlaying = false },
            )
        }
        return
    }

    // Library detail screen state (hoisted: hooks must not sit inside
    // a conditional branch).
    var detailLibrary by remember { mutableStateOf<Library?>(null) }
    LaunchedEffect(openLibraryId) {
        detailLibrary = openLibraryId?.let { libraryViewModel.libraryById(it) }
    }
    val detailSongs by remember(openLibraryId) {
        openLibraryId?.let { libraryViewModel.librarySongs(it) }
            ?: kotlinx.coroutines.flow.flowOf(emptyList())
    }.collectAsState(initial = emptyList())

    val detailLibraryId = openLibraryId
    val libraryForDetail = detailLibrary
    if (detailLibraryId != null && libraryForDetail != null) {
        Surface(
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.fillMaxSize(),
        ) {
            LibraryDetailScreen(
            library = libraryForDetail,
            songs = detailSongs,
            allSongs = songs,
            currentSongId = currentSong?.id,
            onPlay = { playerViewModel.playSongs(it) },
            onSongTap = {
                playerViewModel.playSong(it, detailSongs)
                showNowPlaying = true
            },
            onToggleFavourite = { libraryViewModel.toggleFavourite(it) },
            onRemoveFromLibrary = {
                libraryViewModel.removeSongFromLibrary(detailLibraryId, it)
            },
            onAddSongs = { libraryViewModel.addSongsToLibrary(detailLibraryId, it) },
            onRename = { libraryViewModel.renameLibrary(libraryForDetail, it) },
            onDelete = {
                libraryViewModel.deleteLibrary(libraryForDetail)
                openLibraryId = null
            },
            onBack = { openLibraryId = null },
            )
        }
        return
    }

    Scaffold(
        bottomBar = {
            Column {
                if (currentSong != null) {
                    MiniPlayer(
                        song = currentSong!!,
                        isPlaying = isPlaying,
                        positionMs = positionMs,
                        durationMs = durationMs,
                        onTogglePlayPause = { playerViewModel.togglePlayPause() },
                        onTap = { showNowPlaying = true },
                    )
                }
                NavigationBar {
                    NavigationBarItem(
                        selected = tab == Tab.DOWNLOAD,
                        onClick = { tab = Tab.DOWNLOAD },
                        icon = {
                            Icon(
                                imageVector = Icons.Filled.Download,
                                contentDescription = null,
                            )
                        },
                        label = { NavLabel(stringResource(R.string.tab_download)) },
                    )
                    NavigationBarItem(
                        selected = tab == Tab.FACEBOOK,
                        onClick = { tab = Tab.FACEBOOK },
                        icon = {
                            Icon(
                                imageVector = Icons.Filled.Movie,
                                contentDescription = null,
                            )
                        },
                        label = { NavLabel(stringResource(R.string.tab_facebook)) },
                    )
                    NavigationBarItem(
                        selected = tab == Tab.TIKTOK,
                        onClick = { tab = Tab.TIKTOK },
                        icon = {
                            Icon(
                                imageVector = Icons.Filled.MusicNote,
                                contentDescription = null,
                            )
                        },
                        label = { NavLabel(stringResource(R.string.tab_tiktok)) },
                    )
                    NavigationBarItem(
                        selected = tab == Tab.PODCAST,
                        onClick = { tab = Tab.PODCAST },
                        icon = {
                            Icon(
                                imageVector = Icons.Filled.Podcasts,
                                contentDescription = null,
                            )
                        },
                        label = { NavLabel(stringResource(R.string.tab_podcast)) },
                    )
                    NavigationBarItem(
                        selected = tab == Tab.SEARCH,
                        onClick = { tab = Tab.SEARCH },
                        icon = {
                            Icon(
                                imageVector = Icons.Filled.Search,
                                contentDescription = null,
                            )
                        },
                        label = { NavLabel(stringResource(R.string.tab_search)) },
                    )
                    NavigationBarItem(
                        selected = tab == Tab.LIBRARY,
                        onClick = { tab = Tab.LIBRARY },
                        icon = {
                            Icon(
                                imageVector = Icons.Filled.LibraryMusic,
                                contentDescription = null,
                            )
                        },
                        label = { NavLabel(stringResource(R.string.tab_library)) },
                    )
                    NavigationBarItem(
                        selected = tab == Tab.DISCOVER,
                        onClick = { tab = Tab.DISCOVER },
                        icon = {
                            Icon(
                                imageVector = Icons.Filled.Explore,
                                contentDescription = null,
                            )
                        },
                        label = { NavLabel(stringResource(R.string.tab_discover)) },
                    )
                }
            }
        },
    ) { padding ->
        when (tab) {
            Tab.DOWNLOAD -> DownloadScreen(
                viewModel = downloadViewModel,
                updateViewModel = updateViewModel,
                settings = app.settings,
                sharedLink = if (sharedTab == Tab.DOWNLOAD) sharedLink else null,
                autoDownloadShared = sharedAutoDownload,
                onSharedLinkConsumed = onSharedLinkConsumed,
                onOpenLibrary = { tab = Tab.LIBRARY },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            )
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
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            )
            Tab.PODCAST -> PodcastScreen(
                viewModel = podcastViewModel,
                playerViewModel = playerViewModel,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            )
            Tab.SEARCH -> SearchScreen(
                viewModel = searchViewModel,
                downloadViewModel = downloadViewModel,
                downloadedVideoIds = downloadedVideoIds,
                onPlayDownloaded = { playDownloaded(it) },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            )
            Tab.LIBRARY -> LibraryScreen(
                songs = songs,
                favourites = favourites,
                libraries = libraries,
                currentSongId = currentSong?.id,
                onPlayAll = { playerViewModel.playAll(songs) },
                onSongTap = {
                    playerViewModel.playSong(it, songs)
                    showNowPlaying = true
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
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            )
            Tab.DISCOVER -> DiscoverScreen(
                viewModel = discoverViewModel,
                searchViewModel = searchViewModel,
                downloadViewModel = downloadViewModel,
                downloadedVideoIds = downloadedVideoIds,
                onPlayDownloaded = { playDownloaded(it) },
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
