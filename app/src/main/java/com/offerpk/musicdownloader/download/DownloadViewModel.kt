package com.offerpk.musicdownloader.download

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import com.offerpk.musicdownloader.data.ContentCategory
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
    val ytdlpUpdateState: StateFlow<YtdlpUpdateState> =
        engine.ytdlpUpdateState

    /** Manual downloader (yt-dlp) update, ignores the clocks. */
    fun updateYtdlpNow() = engine.updateYtdlpNow()

    /** Preview 403 recovery: update engine, retry song. */
    fun updateEngineAndRetry(
        url: String,
        category: ContentCategory? = null,
        options: String? = null,
        heldLabel: String? = null,
    ) = engine.updateEngineAndRetry(
        url, category, options, heldLabel,
    )

    /** Imported login cookies summary — counts only (v3.31). */
    val cookieSummary: StateFlow<CookieSummary> =
        engine.cookieSummary

    fun refreshCookieSummary() =
        engine.refreshCookieSummaryAsync()

    fun importCookiesAsync(
        uri: android.net.Uri,
        onResult: (Boolean) -> Unit,
    ) = engine.importCookiesAsync(uri, onResult)

    fun clearCookiesAsync(onResult: (Boolean) -> Unit) =
        engine.clearCookiesAsync(onResult)

    private val _audioFormat = MutableStateFlow(settings.audioFormat)
    val audioFormat: StateFlow<String> = _audioFormat.asStateFlow()

    fun download(
        url: String,
        category: ContentCategory? = null,
        // v4.57: known Search title, display only.
        heldLabel: String? = null,
    ) =
        // Manual submit (v4.43): protected from AI
        // remove/off/Wi-Fi tightening.
        engine.download(
            url, category = category, manualAsk = true,
            heldLabel = heldLabel,
        )
    fun downloadAnyway(
        url: String,
        category: ContentCategory? = null,
        options: String? = null,
        // v4.41: no grant is minted here; only a
        // grant the job already held may ride along.
        gateOverride: Boolean = false,
        gateOverrideAtMs: Long = 0L,
        wifiOnly: Boolean = false,
        aiOrigin: AiJobOrigin? = null,
        manualAsk: Boolean = true,
        heldLabel: String? = null,
    ) = engine.downloadAnyway(
        url, category, options,
        gateOverride = gateOverride,
        gateOverrideAtMs = gateOverrideAtMs,
        wifiOnly = wifiOnly,
        aiOrigin = aiOrigin,
        manualAsk = manualAsk,
        heldLabel = heldLabel,
    )

    /** Exact waiting job only (v4.44). */
    fun downloadNowAnyway(job: WaitingJobs.Job) =
        engine.downloadNowAnyway(job)

    /** Saved held-overflow links, live for the queue screen. */
    val heldJobs: StateFlow<List<DownloadQueueUx.PendingJob>> =
        engine.heldJobs

    fun startHeldLink(job: DownloadQueueUx.PendingJob) =
        engine.startHeldLink(job)

    fun removeHeldLink(job: DownloadQueueUx.PendingJob) =
        // Queue-screen Cancel tap (v4.45): the
        // user's own terminal cancel.
        engine.removeHeldLink(job, userCancel = true)

    /** Bulk-cancel saved held links only (v4.37). */
    fun cancelAllHeldLinks(): Int =
        engine.cancelAllHeldLinks()

    fun cancelWaiting(job: WaitingJobs.Job) =
        engine.cancelWaiting(job)

    fun cancelActiveOnly(
        identity: DownloadQueue.ActiveIdentity? = null,
    ) = engine.cancelActiveOnly(identity)

    private val _playlistPreview =
        MutableStateFlow<List<DownloadEngine.PlaylistEntry>?>(null)
    val playlistPreview: StateFlow<List<DownloadEngine.PlaylistEntry>?> =
        _playlistPreview.asStateFlow()

    fun previewPlaylist(url: String) {
        viewModelScope.launch {
            _playlistPreview.value = runCatching {
                engine.previewPlaylist(url)
            }.getOrDefault(emptyList())
        }
    }

    fun clearPlaylistPreview() {
        _playlistPreview.value = null
    }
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
        refreshSectionQualities()
    }

    /**
     * Per-section quality (v4.58 slice B): Songs /
     * Naat / Qawwali each read their own key, seeded
     * from the global quality until set apart. Setting
     * one section writes only that section's key.
     */
    private val _sectionQualities = MutableStateFlow(
        ContentCategory.entries.associateWith {
            settings.qualityForCategory(it)
        },
    )
    val sectionQualities:
        StateFlow<Map<ContentCategory, String>> =
        _sectionQualities.asStateFlow()

    fun setSectionQuality(
        category: ContentCategory,
        quality: String,
    ) {
        settings.setQualityForCategory(category, quality)
        refreshSectionQualities()
    }

    /** Re-read global + section qualities (reset/undo). */
    fun refreshQualities() {
        _quality.value = settings.downloadQuality
        _audioFormat.value = settings.audioFormat
        refreshSectionQualities()
    }

    private fun refreshSectionQualities() {
        _sectionQualities.value =
            ContentCategory.entries.associateWith {
                settings.qualityForCategory(it)
            }
    }
}
