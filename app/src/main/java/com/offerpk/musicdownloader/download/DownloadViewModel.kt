package com.offerpk.musicdownloader.download

import androidx.lifecycle.ViewModel
import com.offerpk.musicdownloader.data.SettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class DownloadViewModel(
    private val engine: DownloadEngine,
    private val settings: SettingsStore,
) : ViewModel() {
    val state: StateFlow<DownloadState> = engine.state
    val engineReady: StateFlow<Boolean> = engine.engineReady
    val ytdlpVersion: StateFlow<String?> = engine.ytdlpVersion

    private val _audioFormat = MutableStateFlow(settings.audioFormat)
    val audioFormat: StateFlow<String> = _audioFormat.asStateFlow()

    fun download(url: String) = engine.download(url)
    fun downloadAnyway(url: String) = engine.downloadAnyway(url)
    fun cancel() = engine.cancelCurrent()
    fun clearState() = engine.reset()

    fun setAudioFormat(format: String) {
        settings.audioFormat = format
        _audioFormat.value = format
    }

    private val _quality = MutableStateFlow(settings.downloadQuality)
    val quality: StateFlow<String> = _quality.asStateFlow()

    fun setQuality(quality: String) {
        settings.downloadQuality = quality
        _quality.value = quality
        _audioFormat.value = settings.audioFormat
    }
}
