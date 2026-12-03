package com.offerpk.musicdownloader

import android.app.Application
import android.content.Context
import android.os.Build
import com.offerpk.musicdownloader.data.MusicDatabase
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.data.SongRepository
import com.offerpk.musicdownloader.download.DownloadEngine
import com.offerpk.musicdownloader.playback.BluetoothReceiver

class MusicApp : Application() {
    lateinit var database: MusicDatabase
        private set
    lateinit var repository: SongRepository
        private set
    lateinit var settings: SettingsStore
        private set
    lateinit var downloadEngine: DownloadEngine
        private set

    private val bluetoothReceiver = BluetoothReceiver()

    override fun onCreate() {
        super.onCreate()
        database = MusicDatabase.getInstance(this)
        repository = SongRepository(database.songDao())
        settings = SettingsStore(this)
        downloadEngine = DownloadEngine(this, settings, repository)
        downloadEngine.init()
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
