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
        registerBluetoothReceiver()
    }

    /**
     * Dynamic receiver (the app process must be alive — open the app once
     * after install; it then stays cached). A manifest receiver cannot
     * receive this broadcast on modern Android.
     */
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
