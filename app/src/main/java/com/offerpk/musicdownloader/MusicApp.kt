package com.offerpk.musicdownloader

import android.app.Application
import android.content.Context
import android.os.Build
import com.offerpk.musicdownloader.data.LibraryRepository
import com.offerpk.musicdownloader.data.MusicDatabase
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.data.SongRepository
import com.offerpk.musicdownloader.download.DownloadEngine
import com.offerpk.musicdownloader.download.DownloadQueue
import com.offerpk.musicdownloader.download.FacebookVideoEngine
import com.offerpk.musicdownloader.download.TikTokAudioEngine
import com.offerpk.musicdownloader.playback.BluetoothReceiver
import com.offerpk.musicdownloader.search.SearchEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MusicApp : Application() {
    lateinit var database: MusicDatabase
        private set
    lateinit var repository: SongRepository
        private set
    lateinit var libraryRepository: LibraryRepository
        private set
    lateinit var settings: SettingsStore
        private set
    lateinit var downloadEngine: DownloadEngine
        private set
    lateinit var facebookVideoEngine: FacebookVideoEngine
        private set
    lateinit var tiktokAudioEngine: TikTokAudioEngine
        private set
    lateinit var searchEngine: SearchEngine
        private set

    private val bluetoothReceiver = BluetoothReceiver()

    override fun onCreate() {
        super.onCreate()
        database = MusicDatabase.getInstance(this)
        repository = SongRepository(database.songDao())
        libraryRepository = LibraryRepository(database.libraryDao())
        settings = SettingsStore(this)
        downloadEngine = DownloadEngine(this, settings, repository)
        downloadEngine.init()
        facebookVideoEngine = FacebookVideoEngine(this, downloadEngine)
        tiktokAudioEngine = TikTokAudioEngine(this, downloadEngine)
        searchEngine = SearchEngine()
        // Half-written files from a download that died with the
        // process last time — clear them before anything new starts.
        DownloadQueue.cleanStalePartFiles(
            listOf(
                downloadEngine.musicDir,
                facebookVideoEngine.videoDir,
                tiktokAudioEngine.musicDir,
            ),
        )
        DownloadQueue.maxConcurrent = settings.maxConcurrentDownloads
        DownloadQueue.autoRetry = settings.autoRetryDownloads
        restorePendingDownloads()
        registerBluetoothReceiver()
    }

    /**
     * Dynamic receiver (the app process must be alive — open the app once
     * after install; it then stays cached). A manifest receiver cannot
     * receive this broadcast on modern Android.
     */
    /**
     * Queue persistence: active/queued jobs are mirrored to prefs;
     * after process death they are re-enqueued on next launch once
     * the engine is ready (foreground-service rules prevent silent
     * background resume, so this runs when the app opens).
     */
    private fun restorePendingDownloads() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val saved = settings.pendingDownloads
        scope.launch {
            downloadEngine.engineReady.first { it }
            saved.lineSequence().mapNotNull { line ->
                val parts = line.split("|", limit = 2)
                if (parts.size == 2 && parts[1].isNotBlank()) parts else null
            }.forEach { (owner, url) ->
                when (owner) {
                    "facebook" -> facebookVideoEngine.download(url)
                    "tiktok" -> tiktokAudioEngine.download(url)
                    else -> downloadEngine.download(url)
                }
            }
            DownloadQueue.snapshots.collect { snapshots ->
                settings.pendingDownloads = snapshots
                    .filter {
                        it.status == DownloadQueue.JobStatus.ACTIVE ||
                            it.status == DownloadQueue.JobStatus.QUEUED
                    }
                    .joinToString("\n") { "${it.owner}|${it.url}" }
            }
        }
    }

    private fun registerBluetoothReceiver() {
        val filter = BluetoothReceiver.intentFilter()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(bluetoothReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(bluetoothReceiver, filter)
        }
    }
}
