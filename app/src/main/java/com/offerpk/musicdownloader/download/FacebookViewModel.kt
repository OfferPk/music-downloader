package com.offerpk.musicdownloader.download

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.StateFlow

class FacebookViewModel(
    private val engine: FacebookVideoEngine,
) : ViewModel() {
    val state: StateFlow<DownloadState> = engine.state
    val engineReady: StateFlow<Boolean> = engine.engineReady
    val ytdlpVersion: StateFlow<String?> = engine.ytdlpVersion
    val videos: StateFlow<List<DownloadedVideo>> = engine.videos

    init {
        engine.refreshVideos()
    }

    fun download(url: String) = engine.download(url)
    fun cancel() = engine.cancelCurrent()
    fun clearState() = engine.reset()
    fun refreshVideos() = engine.refreshVideos()
}
