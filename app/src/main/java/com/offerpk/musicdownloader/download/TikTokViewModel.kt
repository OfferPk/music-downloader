package com.offerpk.musicdownloader.download

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.StateFlow

class TikTokViewModel(
    private val engine: TikTokAudioEngine,
) : ViewModel() {
    val state: StateFlow<DownloadState> = engine.state
    val engineReady: StateFlow<Boolean> = engine.engineReady
    val ytdlpVersion: StateFlow<String?> = engine.ytdlpVersion
    val songs: StateFlow<List<DownloadedSong>> = engine.songs

    init {
        engine.refreshSongs()
    }

    fun download(url: String) = engine.download(url)
    fun cancel() = engine.cancelCurrent()
    fun clearState() = engine.reset()
    fun refreshSongs() = engine.refreshSongs()
}
