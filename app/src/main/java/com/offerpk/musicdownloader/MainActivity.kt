package com.offerpk.musicdownloader

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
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
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.offerpk.musicdownloader.download.DownloadViewModel
import com.offerpk.musicdownloader.ui.DownloadScreen
import com.offerpk.musicdownloader.ui.LibraryScreen
import com.offerpk.musicdownloader.ui.LibraryViewModel
import com.offerpk.musicdownloader.ui.MiniPlayer
import com.offerpk.musicdownloader.ui.MusicDownloaderTheme
import com.offerpk.musicdownloader.ui.NowPlayingScreen
import com.offerpk.musicdownloader.ui.PlayerViewModel

class MainActivity : ComponentActivity() {
    private lateinit var app: MusicApp
    private lateinit var factory: AppViewModelFactory

    private val bluetoothPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            // Denied: Bluetooth auto-play simply does not start by itself.
            // Everything else keeps working.
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as MusicApp
        factory = AppViewModelFactory(app)
        requestBluetoothPermissionIfNeeded()
        setContent {
            MusicDownloaderTheme {
                MainScreen(app = app, factory = factory)
            }
        }
    }

    /** BLUETOOTH_CONNECT is a runtime permission on Android 12+. */
    private fun requestBluetoothPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.BLUETOOTH_CONNECT,
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                bluetoothPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
            }
        }
    }
}

private enum class Tab { DOWNLOAD, LIBRARY }

@Composable
private fun MainScreen(app: MusicApp, factory: AppViewModelFactory) {
    val libraryViewModel: LibraryViewModel = viewModel(factory = factory)
    val downloadViewModel: DownloadViewModel = viewModel(factory = factory)
    val playerViewModel: PlayerViewModel = viewModel(factory = factory)

    val songs by libraryViewModel.songs.collectAsState()
    val favourites by libraryViewModel.favourites.collectAsState()
    val currentSong by playerViewModel.currentSong.collectAsState()
    val isPlaying by playerViewModel.isPlaying.collectAsState()
    val positionMs by playerViewModel.positionMs.collectAsState()
    val durationMs by playerViewModel.durationMs.collectAsState()
    val queue by playerViewModel.queue.collectAsState()
    val currentIndex by playerViewModel.currentIndex.collectAsState()
    val repeatAll by playerViewModel.repeatAll.collectAsState()
    val isConnected by playerViewModel.isConnected.collectAsState()

    var tab by rememberSaveable { mutableStateOf(Tab.DOWNLOAD) }
    var showNowPlaying by rememberSaveable { mutableStateOf(false) }

    // Auto-resume once per launch: reopen the app and pick up where the
    // music left off (also covers opening the app while already connected
    // to the car — e.g. the app was force-stopped earlier).
    var resumedOnce by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(isConnected, songs) {
        if (!isConnected || resumedOnce || songs.isEmpty()) return@LaunchedEffect
        val lastId = app.settings.lastSongId
        if (lastId == -1L) return@LaunchedEffect
        val resume = app.settings.autoResume ||
            (app.settings.bluetoothAutoplay && isCarConnected(app))
        if (!resume) return@LaunchedEffect
        resumedOnce = true
        playerViewModel.resumeLast(songs, lastId, app.settings.lastPositionMs)
    }

    if (showNowPlaying) {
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
        return
    }

    Scaffold(
        bottomBar = {
            Column {
                if (currentSong != null) {
                    MiniPlayer(
                        song = currentSong!!,
                        isPlaying = isPlaying,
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
                        label = { Text(stringResource(R.string.tab_download)) },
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
                        label = { Text(stringResource(R.string.tab_library)) },
                    )
                }
            }
        },
    ) { padding ->
        when (tab) {
            Tab.DOWNLOAD -> DownloadScreen(
                viewModel = downloadViewModel,
                settings = app.settings,
                onOpenLibrary = { tab = Tab.LIBRARY },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            )
            Tab.LIBRARY -> LibraryScreen(
                songs = songs,
                favourites = favourites,
                currentSongId = currentSong?.id,
                onPlayAll = { playerViewModel.playAll(songs) },
                onSongTap = {
                    playerViewModel.playSong(it, songs)
                    showNowPlaying = true
                },
                onToggleFavourite = { libraryViewModel.toggleFavourite(it) },
                onDelete = { libraryViewModel.deleteSong(it) },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            )
        }
    }
}

/** True when an A2DP (car / speaker) device is connected right now. */
@Suppress("DEPRECATION")
private fun isCarConnected(context: Context): Boolean {
    val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    return audioManager?.isBluetoothA2dpOn == true
}
