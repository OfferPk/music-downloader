package com.offerpk.musicdownloader.download

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.SettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Playlist batch-preview dialog state (v4.59).
 * Loading and Error are first-class: before this a
 * slow preview showed nothing and a failed preview
 * showed an empty list that looked like an empty
 * playlist. [initialCategory] is the hard section
 * lock the dialog opens with (batch choice, else
 * Songs); the dialog selector may move the whole
 * batch, never split it.
 */
sealed interface PlaylistPreviewState {
    data object Idle : PlaylistPreviewState

    data class Loading(
        val url: String,
        val initialCategory: ContentCategory,
    ) : PlaylistPreviewState

    data class Ready(
        val url: String,
        val initialCategory: ContentCategory,
        val preview: DownloadEngine.PlaylistPreview,
    ) : PlaylistPreviewState

    data class Error(
        val url: String,
        val initialCategory: ContentCategory,
        val message: String?,
    ) : PlaylistPreviewState
}

/** Confirm-queue progress/result for the dialog. */
sealed interface PlaylistQueueState {
    data object Idle : PlaylistQueueState

    data class Queueing(
        val done: Int,
        val total: Int,
    ) : PlaylistQueueState

    data class Done(
        val tally: PlaylistPreviewPolicy.QueueTally,
        val category: ContentCategory,
    ) : PlaylistQueueState
}

/**
 * Link Doctor preflight state (v4.60 slice B).
 * Ready carries the inspection even when its
 * metadata read failed, so the owned/queued marks
 * still show beside the error and Retry.
 */
sealed interface LinkDoctorState {
    data object Idle : LinkDoctorState

    data class Loading(val url: String) : LinkDoctorState

    data class Ready(
        val url: String,
        val inspection: DownloadEngine.LinkDoctorInspection,
    ) : LinkDoctorState
}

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

    /**
     * Save & Download from the metadata preview (v4.63
     * slice B): the confirmed edit is persisted FIRST
     * (videoId + exact section), then the job is submitted
     * into that same section — so a gate-held, failed or
     * retried job still lands with the user's title /
     * artist / album, and no other section can receive it.
     */
    fun downloadWithMetadata(
        url: String,
        edit: SongsMetadataPreview.EditedMetadata,
    ) {
        settings.pendingEditedMetadata =
            SongsMetadataPreview.upsert(
                settings.pendingEditedMetadata,
                edit,
                System.currentTimeMillis(),
            )
        engine.download(
            url, category = edit.section, manualAsk = true,
            heldLabel = edit.title,
        )
    }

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
        MutableStateFlow<PlaylistPreviewState>(
            PlaylistPreviewState.Idle,
        )
    val playlistPreview: StateFlow<PlaylistPreviewState> =
        _playlistPreview.asStateFlow()

    private var previewJob: Job? = null

    /**
     * Open the batch preview for [url] locked to
     * [initialCategory] (v4.59). A newer preview
     * cancels the older fetch, so a slow first
     * playlist can never overwrite a second one.
     */
    fun previewPlaylist(
        url: String,
        initialCategory: ContentCategory =
            ContentCategory.SONGS,
    ) {
        previewJob?.cancel()
        _playlistQueue.value = PlaylistQueueState.Idle
        _playlistPreview.value =
            PlaylistPreviewState.Loading(url, initialCategory)
        previewJob = viewModelScope.launch {
            try {
                val preview = engine.previewPlaylist(url)
                _playlistPreview.value =
                    PlaylistPreviewState.Ready(
                        url, initialCategory, preview,
                    )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _playlistPreview.value =
                    PlaylistPreviewState.Error(
                        url, initialCategory, e.message,
                    )
            }
        }
    }

    /** Retry the failed preview exactly as asked. */
    fun retryPlaylistPreview() {
        val error = _playlistPreview.value as?
            PlaylistPreviewState.Error ?: return
        previewPlaylist(error.url, error.initialCategory)
    }

    fun clearPlaylistPreview() {
        previewJob?.cancel()
        previewJob = null
        _playlistPreview.value = PlaylistPreviewState.Idle
        _playlistQueue.value = PlaylistQueueState.Idle
    }

    private val _playlistQueue =
        MutableStateFlow<PlaylistQueueState>(
            PlaylistQueueState.Idle,
        )
    val playlistQueue: StateFlow<PlaylistQueueState> =
        _playlistQueue.asStateFlow()

    private var queueJob: Job? = null

    /**
     * Queue the confirmed preview songs (v4.59):
     * straight through the engine in chunks, all in
     * the one locked [category] — never re-parsed
     * as pasted text, so the paste intake's
     * 200-link cap cannot silently drop the rest,
     * and never auto-classified per title, so
     * sections cannot mix. Every outcome is tallied
     * (accepted / already queued / waiting / held /
     * refused) for the dialog result line. A second
     * confirm while queueing is a no-op.
     */
    fun queuePlaylistPreview(
        entries: List<DownloadEngine.PlaylistEntry>,
        category: ContentCategory,
    ) {
        if (queueJob?.isActive == true) return
        if (entries.isEmpty()) return
        _playlistQueue.value =
            PlaylistQueueState.Queueing(0, entries.size)
        queueJob = viewModelScope.launch {
            var tally = PlaylistPreviewPolicy.QueueTally()
            var done = 0
            for (chunk in PlaylistPreviewPolicy
                .queueChunks(entries)) {
                for (entry in chunk) {
                    tally += engine.download(
                        "https://www.youtube.com/watch?v=" +
                            entry.videoId,
                        category = category,
                        manualAsk = true,
                        heldLabel = entry.title,
                    )
                    done++
                }
                _playlistQueue.value =
                    PlaylistQueueState.Queueing(
                        done, entries.size,
                    )
                // Let the dialog paint progress and
                // the duplicate checks start between
                // chunks instead of freezing on 2,000.
                yield()
            }
            _playlistQueue.value =
                PlaylistQueueState.Done(tally, category)
        }
    }
    private val _linkDoctor =
        MutableStateFlow<LinkDoctorState>(
            LinkDoctorState.Idle,
        )
    val linkDoctor: StateFlow<LinkDoctorState> =
        _linkDoctor.asStateFlow()

    private var linkDoctorJob: Job? = null

    /**
     * Run the read-only Link Doctor check for [url]
     * (v4.60 slice B). A newer check cancels the
     * older read, so a slow first link can never
     * overwrite the card for a second one. Nothing
     * here queues or blocks a download.
     */
    fun inspectLink(url: String) {
        linkDoctorJob?.cancel()
        _linkDoctor.value = LinkDoctorState.Loading(url)
        linkDoctorJob = viewModelScope.launch {
            try {
                val inspection = engine.inspectLink(url)
                _linkDoctor.value =
                    LinkDoctorState.Ready(url, inspection)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _linkDoctor.value = LinkDoctorState.Ready(
                    url,
                    DownloadEngine.LinkDoctorInspection(
                        metadata = null,
                        ownedSections = emptySet(),
                        queuedSections = emptySet(),
                        error = e.message,
                    ),
                )
            }
        }
    }

    /** Retry the doctor check exactly as asked. */
    fun retryLinkDoctor() {
        val ready = _linkDoctor.value as?
            LinkDoctorState.Ready ?: return
        inspectLink(ready.url)
    }

    fun clearLinkDoctor() {
        linkDoctorJob?.cancel()
        linkDoctorJob = null
        _linkDoctor.value = LinkDoctorState.Idle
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
