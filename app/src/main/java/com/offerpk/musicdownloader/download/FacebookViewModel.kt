package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.StateFlow

class FacebookViewModel(
    private val engine: FacebookVideoEngine,
) : ViewModel() {
    val state: StateFlow<DownloadState> = engine.state
    val engineReady: StateFlow<Boolean> = engine.engineReady
    val ytdlpVersion: StateFlow<String?> = engine.ytdlpVersion
    val videos: StateFlow<List<DownloadedVideo>> = engine.videos
    val mode: StateFlow<FacebookDownloadOptions.Mode> = engine.mode
    val videoQuality:
        StateFlow<FacebookDownloadOptions.VideoQuality> =
        engine.videoQuality

    fun setMode(mode: FacebookDownloadOptions.Mode) =
        engine.setMode(mode)
    fun setVideoQuality(
        quality: FacebookDownloadOptions.VideoQuality,
    ) = engine.setVideoQuality(quality)

    init {
        engine.refreshVideos()
    }

    fun download(
        url: String,
        category: ContentCategory? = null,
        options: String? = null,
        explicitGateOverride: Boolean = false,
        gateOverrideAtMs: Long = 0L,
        // v4.41: retry carries the job's Wi-Fi flag.
        wifiOnly: Boolean = false,
    ) = engine.download(
        url, category, options = options,
        explicitGateOverride = explicitGateOverride,
        gateOverrideAtMs = gateOverrideAtMs,
        wifiOnly = wifiOnly,
    )
    fun downloadNowAnyway(
        url: String,
        category: ContentCategory? = null,
        options: String? = null,
        wifiOnly: Boolean = false,
    ) = engine.downloadNowAnyway(
        url, category, options, wifiOnly = wifiOnly,
    )
    fun cancel() = engine.cancelCurrent()
    fun clearState() = engine.reset()
    fun startHeldLink(job: DownloadQueueUx.PendingJob) =
        engine.startHeldLink(job)
    fun cancelWaiting(job: WaitingJobs.Job? = null) =
        engine.cancelWaiting(job)
    fun cancelActiveOnly(
        identity: DownloadQueue.ActiveIdentity? = null,
    ) = engine.cancelActiveOnly(identity)
    fun refreshVideos() = engine.refreshVideos()
}
