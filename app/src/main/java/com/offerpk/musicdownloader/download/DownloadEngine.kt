package com.offerpk.musicdownloader.download

import android.content.Context
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.util.Log
import android.os.Environment
import com.farimarwat.commons.UpdateChannel
import com.farimarwat.commons.YoutubeDLRequest
import com.farimarwat.commons.VideoInfo
import com.farimarwat.library.YoutubeDL
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ContentCategoryClassifier
import com.offerpk.musicdownloader.data.ExactCategoryCopyPolicy
import com.offerpk.musicdownloader.data.MetadataTagWriter
import com.offerpk.musicdownloader.data.TrackMetadata
import com.offerpk.musicdownloader.data.RedownloadProtection
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.diagnostics.SecretScrub
import com.offerpk.musicdownloader.data.SongRepository
import com.offerpk.musicdownloader.update.UpdateChecker
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONException
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** SHA-256 hex of a normalised source id/URL (duplicate detection). */
fun sourceHashFor(normalised: String): String =
    java.security.MessageDigest.getInstance("SHA-256")
        .digest(normalised.trim().lowercase().toByteArray())
        .joinToString("") { "%02x".format(it) }

sealed interface DownloadState {
    data object Idle : DownloadState
    data object Preparing : DownloadState
    data class FetchingInfo(val url: String) : DownloadState
    data class Downloading(
        val title: String,
        /** 0..100, or -1 while unknown. */
        val percent: Float,
        val downloadedBytes: Long,
        val status: String,
        /** Track this progress belongs to (v4.10), if known. */
        val videoId: String? = null,
    ) : DownloadState
    data class Done(
        val title: String,
        /** Facebook audio-only (v3.13): landed in the Library. */
        val audioOnly: Boolean = false,
        /** Track that finished (v4.10), if a single track. */
        val videoId: String? = null,
    ) : DownloadState

    /** Already in the library: UI asks Play / Download anyway / Cancel. */
    /** Wi-Fi Only is on and this connection is metered. */
    data class QueuedForWifi(
        val url: String,
        val category: ContentCategory? = null,
        /** Per-job options snapshot (v3.38), opaque here. */
        val options: String? = null,
        /** v4.40: per-job Wi-Fi-only (automatic AI). */
        val wifiOnly: Boolean = false,
        /** v4.43: AI origin + manual ask of this job. */
        val aiOrigin: AiJobOrigin? = null,
        val manualAsk: Boolean = false,
        /** v4.45: auto retries spent; cap stays 3. */
        val retryCount: Int = 0,
        /**
         * v4.57: known title at submit time (a
         * Search result's title), display state
         * only — never identity, never guessed.
         * Null = card falls back to the URL.
         */
        val heldLabel: String? = null,
    ) : DownloadState

    /**
     * Mobile-data budget used up and the budget action is pause
     * (v2.67): held like [QueuedForWifi] — not in the queue, no
     * foreground service, no data spent — until Wi-Fi/unmetered
     * arrives, the budget period rolls over and the user retries,
     * or the user taps Download Now Anyway.
     */
    data class QueuedForBudget(
        val url: String,
        val category: ContentCategory? = null,
        /** Per-job options snapshot (v3.38), opaque here. */
        val options: String? = null,
        /** v4.40: per-job Wi-Fi-only (automatic AI). */
        val wifiOnly: Boolean = false,
        /** v4.43: AI origin + manual ask of this job. */
        val aiOrigin: AiJobOrigin? = null,
        val manualAsk: Boolean = false,
        /** v4.45: auto retries spent; cap stays 3. */
        val retryCount: Int = 0,
        /**
         * v4.57: known title at submit time (a
         * Search result's title), display state
         * only — never identity, never guessed.
         * Null = card falls back to the URL.
         */
        val heldLabel: String? = null,
    ) : DownloadState

    /**
     * Download scheduler (v2.74): outside the time window, in
     * quiet hours, or waiting for Wi-Fi/charging. Held like
     * [QueuedForWifi] — not in the queue, no foreground service,
     * nothing spent — persisted with its category, woken by
     * WorkManager at the window, or started at once with
     * Download Now Anyway (manual override).
     */
    data class QueuedForSchedule(
        val url: String,
        val category: ContentCategory? = null,
        val reason: ScheduleWaitReason =
            ScheduleWaitReason.OUTSIDE_WINDOW,
        /** Per-job options snapshot (v3.38), opaque here. */
        val options: String? = null,
        /** v4.40: per-job Wi-Fi-only (automatic AI). */
        val wifiOnly: Boolean = false,
        /** v4.43: AI origin + manual ask of this job. */
        val aiOrigin: AiJobOrigin? = null,
        val manualAsk: Boolean = false,
        /** v4.45: auto retries spent; cap stays 3. */
        val retryCount: Int = 0,
        /**
         * v4.57: known title at submit time (a
         * Search result's title), display state
         * only — never identity, never guessed.
         * Null = card falls back to the URL.
         */
        val heldLabel: String? = null,
    ) : DownloadState

    data class Duplicate(
        val title: String,
        val songId: Long,
        val url: String,
        val category: ContentCategory? = null,
        /** Per-job quality snapshot (v3.40), opaque here. */
        val options: String? = null,
        /**
         * v4.41: the job's own Wi-Fi-only flag and any
         * explicit gate grant it already held ride
         * into the dialog. The duplicate tap warns
         * about the duplicate only — it must neither
         * mint a fresh gate grant nor drop the
         * Wi-Fi promise / a still-live grant.
         */
        val wifiOnly: Boolean = false,
        val gateOverride: Boolean = false,
        val gateOverrideAtMs: Long = 0L,
        /** v4.43: AI origin + manual ask ride along. */
        val aiOrigin: AiJobOrigin? = null,
        val manualAsk: Boolean = false,
        /** v4.57: known Search title rides along. */
        val heldLabel: String? = null,
        /**
         * v4.61: non-empty only for the cross-section
         * warning — the song is live in these other
         * section(s) and not live in [category], the
         * section Chief picked. The dialog then names
         * them and offers keep-both / cancel only:
         * keeping downloads a separate copy into
         * [category] (never a move, never a delete,
         * sections never mix), cancelling touches
         * nothing. Empty = the exact-section (or
         * auto) duplicate dialog, unchanged.
         */
        val crossSectionSections:
            List<ContentCategory> = emptyList(),
    ) : DownloadState
    /**
     * Short plain-language [message] for the user; the raw yt-dlp log
     * (if any) rides in [details] and is shown only behind a
     * "Details" toggle — never dumped as the main message.
     */
    data class Error(
        val message: String,
        val details: String? = null,
        /** Preview shows Update Engine & Retry (v3.54). */
        val showUpdateEngineRetry: Boolean = false,
        /** Track that failed (v4.10), if a single track. */
        val videoId: String? = null,
    ) : DownloadState
}

/** YouTube video id from a watch/shorts/youtu.be URL (v4.10). */
fun youtubeVideoIdFromUrl(url: String?): String? {
    val raw = url?.trim().orEmpty()
    if (raw.isEmpty()) return null
    val patterns = listOf(
        Regex("[?&]v=([A-Za-z0-9_-]{6,})"),
        Regex("youtu\\.be/([A-Za-z0-9_-]{6,})"),
        Regex("/(?:shorts|live|embed)/([A-Za-z0-9_-]{6,})"),
    )
    return patterns.firstNotNullOfOrNull { it.find(raw)?.groupValues?.get(1) }
}

/** Track identity a state carries, or null when unkeyed (v4.10). */
fun DownloadState.trackVideoId(): String? = when (this) {
    is DownloadState.Downloading -> videoId
    is DownloadState.Done -> videoId
    is DownloadState.Error -> videoId
    is DownloadState.FetchingInfo -> youtubeVideoIdFromUrl(url)
    else -> null
}

/**
 * True when [state] may be shown for [videoId] (v4.10): a
 * keyed state only for its own track; an unkeyed state
 * (playlist summary, engine-not-ready) cannot be proven to
 * belong elsewhere, so it still shows.
 */
fun downloadStateIsForTrack(
    state: DownloadState,
    videoId: String,
): Boolean {
    val owner = state.trackVideoId() ?: return true
    return owner == videoId
}

/** Row spinner only on the exact downloading track (v4.10). */
fun downloadStateShowsSpinnerFor(
    state: DownloadState,
    videoId: String,
): Boolean =
    (state is DownloadState.Downloading ||
        state is DownloadState.FetchingInfo) &&
        state.trackVideoId() == videoId

/**
 * Downloads YouTube audio on the device with yt-dlp (youtubedl-boom-lite).
 * No server, no account: the phone does the work, the file lands in the
 * app's own music folder, then is published to the public
 * Music/MusicDownloader folder (see [MediaStorePublisher]) so other
 * players see it and uninstalling does not delete it. If publishing
 * fails, the private file is kept and used exactly as before.
 * A playlist link (list= parameter) downloads every song in it one by
 * one, skipping songs that are already in the library.
 *
 * Best quality = YouTube's best audio stream (up to about 160 kbps). There
 * is no lossless audio on YouTube — the UI must never promise it.
 */
class DownloadEngine(
    private val context: Context,
    private val settings: SettingsStore,
    private val repository: SongRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val _state = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val state: StateFlow<DownloadState> = _state.asStateFlow()

    private val _engineReady = MutableStateFlow(false)
    val engineReady: StateFlow<Boolean> = _engineReady.asStateFlow()

    private val _ytdlpVersion = MutableStateFlow<String?>(null)
    val ytdlpVersion: StateFlow<String?> = _ytdlpVersion.asStateFlow()

    private val _ytdlpUpdateState =
        MutableStateFlow<YtdlpUpdateState>(YtdlpUpdateState.Idle)
    val ytdlpUpdateState: StateFlow<YtdlpUpdateState> =
        _ytdlpUpdateState.asStateFlow()

    /**
     * Optional imported login cookies (v3.31): private,
     * no-backup storage, counts-only summary for the UI.
     * TikTok/Facebook/Search ask through here so there is
     * exactly one cookies file and one privacy rule.
     */
    private val cookieStore = CookieStore(context)
    // v4.13: lease bound to its request, released at
    // the terminal callback instead of lingering.
    private val cookieLeases =
        java.util.Collections.synchronizedMap(
            java.util.WeakHashMap<YoutubeDLRequest, File>(),
        )
    // v4.30: EMPTY until the first IO refresh lands —
    // constructing the engine must not read/parse the
    // cookies file on the caller's (main) thread.
    private val _cookieSummary =
        MutableStateFlow(CookieSummary.EMPTY)
    val cookieSummary: StateFlow<CookieSummary> =
        _cookieSummary.asStateFlow()

    init {
        // Held-store notices (v4.37): load persisted
        // counts, then count corrupt pending/held
        // lines NOW — at this load point, before the
        // pending mirror or a held save rewrites either
        // store and the corrupt lines are gone. Dedupe
        // by content key makes every later decode
        // (refresh, drain) recount-proof. Valid lines
        // are untouched; counting only reads.
        HeldStoreNotices.init(context)
        HeldStoreNotices.recordCorruptLines(
            DownloadQueueUx.decodePendingWithReport(
                settings.pendingDownloads,
            ).corruptLines +
                DownloadQueueUx.decodePendingWithReport(
                    settings.heldDownloads,
                ).corruptLines,
        )
        refreshCookieSummaryAsync()
        registerNetworkBadgeCallback()
    }

    // ---- Network badge (v4.34) -----------------------------------
    // Always-registered default-network callback: the
    // badge stays truthful whether or not any download
    // is waiting, unlike the lazy Wi-Fi watcher below
    // which only registers once a job is held.

    private var networkBadgeCallback:
        android.net.ConnectivityManager.NetworkCallback? = null

    private fun registerNetworkBadgeCallback() {
        synchronized(this) {
            if (networkBadgeCallback != null) return
            refreshNetworkBadge()
            val manager = try {
                context.getSystemService(
                    android.net.ConnectivityManager::class.java,
                )
            } catch (_: Exception) {
                null
            } ?: return
            val callback =
                object : android.net.ConnectivityManager
                    .NetworkCallback() {
                    override fun onAvailable(
                        network: android.net.Network,
                    ) {
                        refreshNetworkBadge()
                        onNetworkTruthChanged()
                    }

                    override fun onLost(
                        network: android.net.Network,
                    ) {
                        refreshNetworkBadge()
                        onNetworkTruthChanged()
                    }

                    override fun onCapabilitiesChanged(
                        network: android.net.Network,
                        capabilities: android.net
                            .NetworkCapabilities,
                    ) {
                        refreshNetworkBadge()
                        onNetworkTruthChanged()
                    }
                }
            try {
                manager.registerDefaultNetworkCallback(callback)
                networkBadgeCallback = callback
            } catch (_: Exception) {
                // No callback: the initial reading stands
                // and the next engine start retries. The
                // badge never guesses mobile/offline.
                networkBadgeCallback = null
            }
        }
    }

    /** Re-read the active network into the badge store. */
    fun refreshNetworkBadge() {
        val badge = try {
            val manager = context.getSystemService(
                android.net.ConnectivityManager::class.java,
            )
            val network = manager?.activeNetwork
            val caps = network?.let {
                manager.getNetworkCapabilities(it)
            }
            if (manager == null) {
                NetworkBadge.UNKNOWN
            } else if (network == null) {
                // No network at all: Offline, never Mobile.
                NetworkBadge.OFFLINE
            } else {
                NetworkBadgePolicy.badge(
                    NetworkBadgePolicy.Facts(
                        hasNetwork = true,
                        validatedInternet = caps?.hasCapability(
                            android.net.NetworkCapabilities
                                .NET_CAPABILITY_INTERNET,
                        ) == true && caps.hasCapability(
                            android.net.NetworkCapabilities
                                .NET_CAPABILITY_VALIDATED,
                        ),
                        captivePortal = caps?.hasCapability(
                            android.net.NetworkCapabilities
                                .NET_CAPABILITY_CAPTIVE_PORTAL,
                        ) == true,
                        metered = caps?.hasCapability(
                            android.net.NetworkCapabilities
                                .NET_CAPABILITY_NOT_METERED,
                        ) != true,
                        wifi = caps?.hasTransport(
                            android.net.NetworkCapabilities
                                .TRANSPORT_WIFI,
                        ) == true,
                        cellular = caps?.hasTransport(
                            android.net.NetworkCapabilities
                                .TRANSPORT_CELLULAR,
                        ) == true,
                        ethernet = caps?.hasTransport(
                            android.net.NetworkCapabilities
                                .TRANSPORT_ETHERNET,
                        ) == true,
                    ),
                )
            }
        } catch (_: Exception) {
            NetworkBadge.UNKNOWN
        }
        NetworkBadgeStore.update(badge)
    }

    /**
     * Shared gate evaluator (v4.34): which gate blocks
     * a start right now, schedule → Wi-Fi → budget, for
     * every engine and the playlist recheck. No toast
     * here — a start-time recheck must not warn-spam;
     * the submit path keeps its budget warning.
     */
    fun gateBlockNow(
        jobWifiOnly: Boolean = false,
    ): DownloadGatePolicy.Block? =
        DownloadGatePolicy.block(
            scheduleWait = scheduleStatus(ScheduleKind.SONG)
                .decision == ScheduleDecision.WAIT,
            // v4.40: global rule OR this job's own
            // AI Wi-Fi flag — either holds the start.
            wifiOnlyEnabled = settings.wifiOnlyDownloads ||
                jobWifiOnly,
            metered = isMeteredConnection(),
            budgetPause = budgetStatus().decision ==
                BudgetDecision.PAUSE,
        )

    /** Waiting state naming [block] for one job. */
    fun waitingStateFor(
        block: DownloadGatePolicy.Block,
        url: String,
        category: ContentCategory?,
        options: String?,
        wifiOnly: Boolean = false,
        aiOrigin: AiJobOrigin? = null,
        manualAsk: Boolean = false,
        retryCount: Int = 0,
        heldLabel: String? = null,
    ): DownloadState = when (block) {
        DownloadGatePolicy.Block.SCHEDULE ->
            DownloadState.QueuedForSchedule(
                url, category,
                scheduleStatus(ScheduleKind.SONG).reason
                    ?: ScheduleWaitReason.OUTSIDE_WINDOW,
                options, wifiOnly, aiOrigin, manualAsk, retryCount,
                heldLabel = HeldJobLabel.clean(heldLabel),
            )
        DownloadGatePolicy.Block.WIFI ->
            DownloadState.QueuedForWifi(
                url, category, options, wifiOnly,
                aiOrigin, manualAsk, retryCount,
                heldLabel = HeldJobLabel.clean(heldLabel),
            )
        DownloadGatePolicy.Block.BUDGET ->
            DownloadState.QueuedForBudget(
                url, category, options, wifiOnly,
                aiOrigin, manualAsk, retryCount,
                heldLabel = HeldJobLabel.clean(heldLabel),
            )
    }

    /**
     * Start-hook guard (v4.34): called synchronously
     * from every engine's queue start lambda, before
     * any network work (playlist first fetch included).
     * A live explicit grant read from the task itself
     * starts; anything else re-asks the gates and
     * throws [DownloadQueue.GateBlockedException] so
     * the queue ejects the job back to held — kept,
     * with its own category/options, no grant carried.
     */
    fun gateGuardOrThrow(task: DownloadQueue.Task) {
        if (DownloadQueue.gateOverrideLive(task)) return
        gateBlockNow(task.wifiOnly)?.let { block ->
            throw DownloadQueue.GateBlockedException(block)
        }
    }

    // ---- Active Wi-Fi park (v4.39) ------------------------------
    // Wi-Fi loss under a RUNNING song/Facebook/TikTok/
    // shared download parks it as QueuedForWifi instead
    // of spending metered data. One confirm job at a
    // time: the first metered reading starts the flap
    // window, an unmetered reading cancels it, and at
    // the end the truth is re-read before anything
    // stops. Schedule/budget closings never park a
    // running job — only the Wi-Fi gate does.
    private var wifiParkConfirmJob: Job? = null

    /**
     * Network truth changed (badge callback, waiting
     * watcher, scheduler wake, Wi-Fi Only toggled):
     * arm or disarm the active-park confirm window.
     * Cheap when nothing can park: no confirm job is
     * started while unmetered or Wi-Fi Only is off.
     */
    fun onNetworkTruthChanged() {
        synchronized(this) {
            if (DownloadQueue.activeCount() == 0 ||
                !WifiOnlyGate.shouldParkActive(
                    // v4.40: arm for the global rule or
                    // a running AI job's own flag.
                    wifiOnlyEnabled =
                        settings.wifiOnlyDownloads ||
                        DownloadQueue.hasActiveWifiOnlyJob(),
                    metered = isMeteredConnection(),
                    // Per-job grant exemption is the
                    // queue's call at park time; here a
                    // granted job simply does not park.
                    liveExplicitGrant = false,
                )
            ) {
                wifiParkConfirmJob?.cancel()
                wifiParkConfirmJob = null
                return
            }
            if (wifiParkConfirmJob?.isActive == true) return
            wifiParkConfirmJob = scope.launch {
                delay(WifiOnlyGate.PARK_CONFIRM_DELAY_MS)
                synchronized(this@DownloadEngine) {
                    wifiParkConfirmJob = null
                }
                // Re-read the truth at confirm time: a
                // roam that healed, the setting turned
                // off, or unmetered back — no park.
                if (WifiOnlyGate.parkConfirmed(
                        wifiOnlyEnabled =
                            settings.wifiOnlyDownloads ||
                            DownloadQueue
                                .hasActiveWifiOnlyJob(),
                        metered = isMeteredConnection(),
                        liveExplicitGrant = false,
                    )
                ) {
                    DownloadQueue.parkActiveForWifi(
                        globalWifiOnly =
                            settings.wifiOnlyDownloads,
                    )
                }
            }
        }
    }

    /**
     * Park THIS engine's running job for Wi-Fi
     * (v4.39 queue callback): stop the transfer
     * WITHOUT the cancel path — no Idle (the queue
     * would read cancelled + sweep .part), no history
     * row, .part and measured usage kept — and publish
     * QueuedForWifi with the task's exact
     * url/category/options, so the waiting release
     * auto-resumes the same job on unmetered and the
     * pending mirror persists it across process death.
     * False when [task] is not the running job.
     */
    private fun parkActiveDownloadForWifi(
        task: DownloadQueue.Task,
    ): Boolean {
        synchronized(this) {
            if (activeTaskRef !== task) return false
            val state = _state.value
            if (state !is DownloadState.FetchingInfo &&
                state !is DownloadState.Downloading &&
                state !== DownloadState.Preparing
            ) {
                return false
            }
            activeTaskRef = null
            duplicateCheckEpoch++
            // Late callbacks of the stopped transfer
            // carry the old generation and cannot
            // overwrite the parked state.
            generation++
            activeJob?.cancel()
            activeJob = null
            currentJob?.cancel()
            currentJob = null
            activeDownloadStartedAtMs = 0L
            // Terminal usage flush (v4.39): bytes
            // already measured land in the ledger now,
            // not at some later job's tick.
            flushUsageAccumulator()
            // v4.42: publish over the exact running
            // state observed; if a newer waiting job
            // somehow claimed the slot first, this job
            // overflows to the held store instead of
            // overwriting it (zero deletion).
            val parked = DownloadState.QueuedForWifi(
                task.url, task.category, task.options,
                task.wifiOnly, task.aiOrigin,
                task.manualAsk, task.retryCount,
                heldLabel = task.heldLabel,
            )
            if (!_state.compareAndSet(state, parked)) {
                saveHeldLink(
                    OWNER, task.url, task.category,
                    task.options,
                    heldGate = DownloadQueueUx.HeldGate.WIFI,
                    wifiOnly = task.wifiOnly,
                    aiOrigin = task.aiOrigin,
                    manualAsk = task.manualAsk,
                            retryCount = task.retryCount,
                    heldLabel = task.heldLabel,
                )
            }
        }
        watchForUnmeteredNetwork()
        return true
    }

    /** Import a user-picked cookies.txt; false = not usable. */
    fun importCookies(uri: Uri): Boolean {
        val summary = cookieStore.importFrom(context, uri)
            ?: return false
        _cookieSummary.value = summary
        return true
    }

    /**
     * Import off the UI thread (v4.30): the document read
     * and parse happen on IO; [onResult] runs on the main
     * scope with the same truth as [importCookies].
     */
    fun importCookiesAsync(
        uri: Uri,
        onResult: (Boolean) -> Unit,
    ) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                importCookies(uri)
            }
            onResult(ok)
        }
    }

    /** Delete imported cookies at once (user's explicit tap). */
    fun clearCookies(): Boolean {
        val gone = cookieStore.clear()
        if (gone) _cookieSummary.value = CookieSummary.EMPTY
        return gone
    }

    /** Clear off the UI thread (v4.30). */
    fun clearCookiesAsync(onResult: (Boolean) -> Unit) {
        scope.launch {
            val gone = withContext(Dispatchers.IO) {
                clearCookies()
            }
            onResult(gone)
        }
    }

    /** Fresh counts/date summary (v4.26 screen-open). */
    fun refreshCookieSummary(): CookieSummary {
        val fresh = cookieStore.summary()
        if (fresh != _cookieSummary.value) {
            _cookieSummary.value = fresh
        }
        return fresh
    }

    /** Screen-open refresh off the UI thread (v4.30). */
    fun refreshCookieSummaryAsync() {
        scope.launch {
            withContext(Dispatchers.IO) {
                refreshCookieSummary()
            }
        }
    }

    fun hasCookiesFor(platform: CookiePlatform): Boolean {
        // v4.20: summary was process-lifetime stale; cookies
        // expiring mid-process still claimed live and hid
        // the re-import hint. Fresh parse, counts only.
        return refreshCookieSummary().covers(platform)
    }

    /**
     * Hand yt-dlp the imported cookies for [url] — only
     * when the file holds live cookies for that URL's own
     * platform, so one platform's login is never presented
     * to another. No import = request unchanged.
     */
    fun applyCookies(
        request: YoutubeDLRequest,
        url: String,
    ): YoutubeDLRequest {
        // One lease per request (v4.24): a second call
        // must not add a second --cookies or leak the
        // first lease. Explicit user Clear still ends
        // credentials at once through clearCookies().
        if (cookieLeases.containsKey(request)) return request
        cookieStore.fileForUrl(url)?.let { file ->
            cookieLeases[request] = file
            request.addOption("--cookies", file.absolutePath)
        }
        return request
    }

    /** Release [request]'s cookie lease (v4.13). */
    fun releaseCookies(request: YoutubeDLRequest) {
        cookieStore.releaseLease(cookieLeases.remove(request))
    }

    /**
     * Start one yt-dlp process (v4.29). A synchronous throw
     * means no callback will ever arrive, so finish the
     * extractor user and release the cookie lease here,
     * exactly once, then rethrow. A started process keeps
     * its callback finish/release; cancellation still only
     * abandons the orphan until that actual callback.
     */
    private inline fun <T> startExtractorProcess(
        orphan: ExtractorUsers.ProcessHandle,
        request: YoutubeDLRequest,
        start: () -> T,
    ): T = try {
        start()
    } catch (error: Throwable) {
        orphan.finish()
        releaseCookies(request)
        throw error
    }

    /** One yt-dlp self-update at a time, auto or manual. */
    @Volatile
    private var ytdlpUpdateRunning = false

    /** Generation of the current yt-dlp update (v3.37): a late
     *  callback from an update the watchdog already declared
     *  stuck must not stamp success/failure over the next one. */
    private var ytdlpUpdateGeneration = 0

    /**
     * Watchdog-abandoned update (v4.24): UI/waiters are
     * released at the cap, but this release runs only at
     * the actual callback, so no download or second
     * update races a binary still being replaced.
     */
    private var ytdlpOrphanGeneration = -1
    private var ytdlpOrphanRelease: (() -> Unit)? = null

    /** Completes with the running update's outcome (v3.48),
     *  so a download that starts while the app-open
     *  auto-update is still replacing the extractor can wait
     *  for it (bounded) instead of racing it. */
    private var ytdlpUpdateCompletion:
        kotlinx.coroutines.CompletableDeferred<Boolean>? = null

    /** Engine init/recovery state (v3.36, EngineInitPolicy). */
    @Volatile
    private var initRunning = false
    @Volatile
    private var initFailureKind:
        EngineInitPolicy.FailureKind? = null
    @Volatile
    private var initFailureDetail: String? = null

    /** When the running song/shared download started (v3.36). */
    @Volatile
    private var activeDownloadStartedAtMs = 0L

    /** The yt-dlp process of the song downloading right now. */
    @Volatile
    private var currentJob: Job? = null

    /**
     * Bumped on every start and cancel. yt-dlp callbacks carry the
     * generation they belong to and are ignored once it moves on —
     * without this, cancelling while info is still being fetched let
     * the late callback start the download anyway, on top of whatever
     * the queue had started next.
     */
    @Volatile
    private var generation = 0

    /** Bumped on cancel; kills in-flight duplicate checks. */
    @Volatile
    private var duplicateCheckEpoch = 0

    /** The coroutine running the single download / whole playlist. */
    @Volatile
    private var activeJob: Job? = null

    /**
     * The queue task running right now (v4.39), set at
     * job start: the active Wi-Fi park may only stop
     * THIS exact task — a park racing a finish must
     * never stop the next job on the shared state.
     */
    @Volatile
    private var activeTaskRef: DownloadQueue.Task? = null

    /**
     * App-owned music folder — no storage permission needed
     * on Android 10+. Chosen once by an actual write probe
     * (v3.47): the external app folder normally, internal
     * storage when external is null OR not writable. Before,
     * mkdirs() failure was ignored and every download then
     * died writing there, reported as "storage full" with
     * gigabytes free. Existing library rows keep their
     * absolute paths either way; only new downloads land
     * here, and nothing already saved is moved or deleted.
     */
    /**
     * Rescue override (v3.50): set when the chosen folder
     * proved full/unwritable mid-download and the internal
     * folder took over. Existing library rows keep their
     * absolute paths; only new downloads land here.
     */
    @Volatile
    private var musicDirOverride: File? = null

    val musicDir: File
        get() = (musicDirOverride ?: chosenMusicDir)
            .apply { SaveFolderPolicy.ensureDirectory(this) }

    // Shared probe choice (R1): same order as v3.47,
    // decided by SaveFolderPolicy for all three engines.
    private val chosenChoice: SaveFolderPolicy.SaveDirChoice by lazy {
        SaveFolderPolicy.chooseSaveDir(
            external = context.getExternalFilesDir(
                Environment.DIRECTORY_MUSIC,
            )?.let { File(it, "MusicDownloader") },
            // App-private fallback (v3.53): filesDir/downloads,
            // no runtime storage permission ever.
            internal = File(context.filesDir, "downloads"),
        )
    }

    private val chosenMusicDir: File
        get() = chosenChoice.dir

    /** Kind of the folder new downloads currently land in. */
    private fun currentSaveKind(): SaveFolderPolicy.SaveDirKind =
        if (musicDirOverride != null) {
            SaveFolderPolicy.SaveDirKind.INTERNAL
        } else {
            chosenChoice.kind
        }

    /** Internal app folder: the save rescue target. */
    private fun internalMusicDir(): File =
        File(context.filesDir, "downloads")

    private fun freeBytesIn(dir: File): Long =
        SaveFolderPolicy.freeBytesIn(context, dir)

    /**
     * The other folder, when it can actually take a song
     * (v3.50): different from the current one, writable by
     * probe, and not itself below the free-space floor.
     */
    private fun rescueSaveDir(): File? {
        val internal = internalMusicDir()
        if (internal.absolutePath == musicDir.absolutePath) {
            return null
        }
        val allowed = SaveFolderPolicy.rescueDecision(
            currentKind = currentSaveKind(),
            internalWritable = SaveFolderPolicy.isWritableDir(internal),
            internalFreeBytes = freeBytesIn(internal),
            rescueTried = false,
        )
        return if (allowed) internal else null
    }

    /**
     * External re-probe (R1): a rescue override must not
     * stick for the whole process. Each new download first
     * checks whether the chosen external folder writes
     * again; if it does, the override clears and downloads
     * return there. Existing rows keep absolute paths.
     */
    private fun reprobeExternalAfterRescue() {
        if (musicDirOverride == null) return
        if (chosenChoice.kind !=
            SaveFolderPolicy.SaveDirKind.EXTERNAL
        ) {
            return
        }
        if (SaveFolderPolicy.isWritableDir(chosenChoice.dir) &&
            freeBytesIn(chosenChoice.dir) >= MIN_FREE_BYTES
        ) {
            musicDirOverride = null
        }
    }

    /**
     * Podcast-only folder (v2.61 episode manager), private to the
     * app and far from the Songs/Naat/Qawwali library folders:
     * downloaded episodes are never library songs, never published
     * to MediaStore, and deleting one can only ever name a file in
     * here (see PodcastEpisodePlanner.deletableFileName).
     */
    val podcastDir: File
        get() = File(context.filesDir, "podcasts")
            .apply { if (!exists()) mkdirs() }

    private val _podcastDownloadState =
        MutableStateFlow<DownloadState>(DownloadState.Idle)
    val podcastDownloadState: StateFlow<DownloadState> =
        _podcastDownloadState.asStateFlow()

    @Volatile
    private var podcastGeneration = 0
    @Volatile
    private var podcastJob: Job? = null
    @Volatile
    private var podcastActiveJob: Job? = null

    /**
     * True when Download-only-on-Wi-Fi currently blocks a download
     * (setting on + metered connection). The podcast episode queue
     * checks this before starting each episode, exactly like the
     * song download gate in [download].
     */
    fun wifiOnlyBlocked(): Boolean =
        settings.wifiOnlyDownloads && isMeteredConnection()

    fun wifiOnlyEnabled(): Boolean = settings.wifiOnlyDownloads

    fun isMetered(): Boolean = isMeteredConnection()

    // ---- Download scheduler (v2.74) --------------------------------
    // Policy is pure (DownloadScheduler); this engine feeds it the
    // local minute, the unmetered-internet flag and the charger.
    // The podcast queue asks through here too, so songs and
    // podcasts follow the same rules while staying in their own
    // queues with their own folders/categories.

    /** Scheduler standing for [kind] right now. */
    fun scheduleStatus(kind: ScheduleKind): ScheduleStatus {
        val now = java.util.Calendar.getInstance()
        return DownloadScheduler.evaluate(
            config = settings.downloadScheduleConfig(),
            kind = kind,
            minuteOfDay = now.get(java.util.Calendar.HOUR_OF_DAY) * 60 +
                now.get(java.util.Calendar.MINUTE),
            unmeteredInternet = hasUnmeteredInternet(),
            charging = isCharging(),
        )
    }

    /** True on an unmetered network that can reach the internet. */
    fun hasUnmeteredInternet(): Boolean = try {
        val manager = context.getSystemService(
            android.net.ConnectivityManager::class.java,
        )
        val network = manager?.activeNetwork
        val caps = network?.let { manager.getNetworkCapabilities(it) }
        caps != null &&
            caps.hasCapability(
                android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET,
            ) &&
            caps.hasCapability(
                android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED,
            ) &&
            // v4.19: captive-portal Wi-Fi is not internet.
            caps.hasCapability(
                android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED,
            )
    } catch (_: Exception) {
        false
    }

    /** True while plugged in and charging (or full on the charger). */
    fun isCharging(): Boolean = try {
        val intent = context.registerReceiver(
            null,
            android.content.IntentFilter(
                android.content.Intent.ACTION_BATTERY_CHANGED,
            ),
        )
        // v4.52 Core 9: shared truth — FULL unplugged
        // is not charging (ChargingPolicy).
        ChargingPolicy.isCharging(
            plugged = intent?.getIntExtra(
                android.os.BatteryManager.EXTRA_PLUGGED, 0,
            ) ?: 0,
            status = intent?.getIntExtra(
                android.os.BatteryManager.EXTRA_STATUS, -1,
            ) ?: -1,
        )
    } catch (_: Exception) {
        false
    }

    // ---- Download data saver (v2.67) --------------------------------
    // Policy is pure (DownloadDataSaver); this engine feeds it the
    // metered flag + saved settings, applies yt-dlp's --limit-rate
    // to every download request it builds (YouTube, podcast, shared
    // links; TikTok/Facebook call in here too), and records measured
    // progress bytes into the usage ledger.

    /** Current daily/monthly budget standing on this connection. */
    fun budgetStatus(): BudgetStatus {
        // v4.51 Core 3: still-buffered measured bytes
        // (this engine's and the updater's) count
        // already — the gate must not read a stale
        // ledger while a burst is mid-flight.
        val usage = settings.dataUsageLedgerWithPending()
        return DownloadDataSaver.evaluateBudget(
            metered = isMeteredConnection(),
            wifiUnlimited = settings.wifiUnlimitedDataSaver,
            dailyUsedBytes = usage.dayBytes,
            monthlyUsedBytes = usage.monthBytes,
            dailyBudgetMb = settings.mobileDailyBudgetMb,
            monthlyBudgetMb = settings.mobileMonthlyBudgetMb,
            action = DownloadDataSaver.parseBudgetAction(
                settings.budgetAction,
            ),
        )
    }

    /**
     * Quality a NEW job snapshots at submit time
     * (v4.58 slice B): the known section's own quality
     * (seeded from global until set apart), or the
     * global quality when the section is still unknown
     * (auto-classify) — never a guessed section. Only
     * the snapshot plumbing reads this; the download
     * itself runs from the job's snapshot exactly as
     * before, and queued/held jobs keep theirs.
     */
    private fun submitQuality(
        category: ContentCategory?,
    ): String = DownloadQualityPolicy.snapshotQuality(
        category = category,
        storedSection = category?.let {
            settings.rawQualityForCategory(it)
        },
        global = settings.downloadQuality,
    )

    /** Last manual low-storage warning (v4.35). */
    @Volatile
    private var lastLowStorageWarnAtMs = 0L

    /** Last mobile-data warn toast (v4.58 slice B). */
    @Volatile
    private var lastMobileWarnAtMs = 0L

    /**
     * Mobile-data warn-not-block (v4.58 slice B): a
     * manual job that really queued on a metered
     * connection with Wi-Fi Only off and no budget
     * warning standing earns one plain toast that it
     * uses mobile data — and still starts, always.
     * Nothing is held, paused or re-gated here; the
     * policy ([DownloadDataSaver.shouldWarnMobileData])
     * owns the cooldown so a batch warns once.
     */
    private fun warnMobileDataIfNeeded(
        manual: Boolean,
        jobWifiOnly: Boolean,
    ) {
        val nowMs = System.currentTimeMillis()
        if (!DownloadDataSaver.shouldWarnMobileData(
                manual = manual,
                metered = isMeteredConnection(),
                wifiOnlyEnabled = settings.wifiOnlyDownloads ||
                    jobWifiOnly,
                budgetDecision = budgetStatus().decision,
                lastWarnAtMs = lastMobileWarnAtMs,
                nowMs = nowMs,
            )
        ) {
            return
        }
        lastMobileWarnAtMs = nowMs
        scope.launch {
            android.widget.Toast.makeText(
                context,
                R.string.download_mobile_data_warning,
                android.widget.Toast.LENGTH_LONG,
            ).show()
        }
    }

    /**
     * Last budget WARN toast (v4.49 Enh 1): scope,
     * escalation level and time, so a batch of starts
     * inside the cooldown warns once — a widened
     * scope or a fuller budget still warns at once.
     * Guarded by [budgetWarnLock]; gating is never
     * changed here, only the toast.
     */
    private val budgetWarnLock = Any()
    private var lastBudgetWarnScope: BudgetScope? = null
    private var lastBudgetWarnLevel = 0
    private var lastBudgetWarnAtMs = 0L

    /**
     * Non-blocking low-storage warning for a manual
     * download that really queued (v4.35): measured on
     * the save folder's own volume (musicDir, rescue
     * override included), silent when space is unknown,
     * at most once per cooldown so a batch warns once.
     * The download is never stopped here; the measured
     * 50 MiB storage-full floor still guards the write.
     */
    private fun warnLowStorageIfNeeded() {
        val freeBytes = freeBytesIn(musicDir)
        val nowMs = System.currentTimeMillis()
        if (!LowStoragePolicy.shouldWarnManual(
                freeBytes, lastLowStorageWarnAtMs, nowMs,
            )
        ) {
            return
        }
        lastLowStorageWarnAtMs = nowMs
        val freeMb = LowStoragePolicy.freeMb(freeBytes)
        scope.launch {
            android.widget.Toast.makeText(
                context,
                context.getString(
                    R.string.download_low_storage_warning,
                    freeMb,
                ),
                android.widget.Toast.LENGTH_LONG,
            ).show()
        }
    }

    /**
     * Budget decision for a download about to start; a WARN also
     * tells the user, at the moment it matters, instead of only
     * showing in Settings. v4.49 Enh 1: the toast follows
     * [DownloadDataSaver.shouldWarnBudget] — once per cooldown
     * for the same scope/level, at once on escalation — while
     * the returned decision (the gate) is exactly as before.
     */
    fun budgetDecisionOrWarn(): BudgetDecision {
        val status = budgetStatus()
        val nowMs = System.currentTimeMillis()
        val warn = synchronized(budgetWarnLock) {
            val due = DownloadDataSaver.shouldWarnBudget(
                status = status,
                lastWarnScope = lastBudgetWarnScope,
                lastWarnLevel = lastBudgetWarnLevel,
                lastWarnAtMs = lastBudgetWarnAtMs,
                nowMs = nowMs,
            )
            if (due) {
                lastBudgetWarnScope = status.scope
                lastBudgetWarnLevel =
                    DownloadDataSaver.budgetWarnLevel(status)
                lastBudgetWarnAtMs = nowMs
            }
            due
        }
        if (warn) {
            scope.launch {
                android.widget.Toast.makeText(
                    context,
                    R.string.data_saver_budget_warning,
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
        }
        return status.decision
    }

    /**
     * Held Start Now found the exact pair already live
     * (v4.49 Core 7): the stale held line goes (shared
     * heldDrainAction policy in every engine) and the
     * user is told with the existing already-queued
     * words — never a silent card disappearing.
     */
    internal fun toastAlreadyQueued() {
        scope.launch {
            android.widget.Toast.makeText(
                context,
                R.string.share_already_queued,
                android.widget.Toast.LENGTH_LONG,
            ).show()
        }
    }

    /**
     * Add yt-dlp's `--limit-rate` for the effective per-download
     * cap (smaller of the per-download cap and this download's
     * share of the global cap; no cap on unmetered Wi-Fi when
     * Wi-Fi-unlimited is on). [extraActive] counts a download that
     * is not in [DownloadQueue] (the podcast episode) so the
     * global share stays honest.
     */
    fun applyDataSaverSpeedLimit(
        request: YoutubeDLRequest,
        extraActive: Int = 0,
    ): YoutubeDLRequest {
        val effective = DownloadDataSaver
            .effectivePerDownloadKbPerSec(
                globalKbPerSec =
                    settings.downloadGlobalSpeedLimitKbPerSec,
                perDownloadKbPerSec =
                    settings.downloadPerDownloadSpeedLimitKbPerSec,
                // v4.53 Enh 1: one shared count —
                // queue + podcast + updater. The
                // podcast counts once whether it is
                // this caller (extraActive) or running
                // beside a song; the updater lane
                // counts too, so no denominator can
                // pretend another transfer is absent.
                activeDownloads =
                    DownloadDataSaver
                        .sharedActiveTransferCount(
                            queueActive =
                                DownloadQueue.activeCount(),
                            podcastActive =
                                extraActive > 0 ||
                                    _podcastDownloadState
                                        .value is
                                        DownloadState
                                            .FetchingInfo ||
                                    _podcastDownloadState
                                        .value is
                                        DownloadState
                                            .Downloading,
                            updaterActive =
                                com.offerpk
                                    .musicdownloader.update
                                    .UpdateViewModel
                                    .laneStatus.value != null,
                        ),
                metered = isMeteredConnection(),
                wifiUnlimited = settings.wifiUnlimitedDataSaver,
            )
        DownloadDataSaver.ytDlpLimitRateArg(effective)?.let { arg ->
            request.addOption("--limit-rate", arg)
        }
        return request
    }

    /** Last cumulative progress bytes per owner, for usage deltas. */
    private val usageLastBytes = mutableMapOf<String, Long>()

    /**
     * Owners whose tracker was seeded (v4.50 Core 2)
     * and whose first progress tick has not arrived
     * yet. The seed sits in [usageLastBytes]; the
     * first tick counts only beyond it, and a final
     * flush with no tick counts the tail beyond a
     * real kept-partial seed exactly once. Guarded
     * by the same lock as [usageLastBytes].
     */
    private val usageSeedPending = mutableSetOf<String>()

    /**
     * Ledger write batching (v4.39): recordable deltas
     * buffer 256 KB / 2 s before one prefs write,
     * instead of a write per progress tick per engine.
     * Guarded by the same lock as [usageLastBytes];
     * terminal paths flush it whole (see [flushUsage],
     * the Wi-Fi park, and [resetUsageTracker]).
     */
    // v4.51 Core 3: registered so the budget gate
    // sees this engine's buffered bytes (and the
    // updater's) before they are written. The engine
    // is app-scoped, so it registers for the process
    // life.
    private val usageAccumulator = UsageAccumulator().also {
        PendingUsageRegistry.register(it)
    }

    /**
     * Write whatever the accumulator holds right now
     * (v4.39 terminal flush). Safe any time: an empty
     * accumulator writes nothing, and a second flush
     * can never double-count. v4.51: buckets keep
     * their spend day, and the write commits — park/
     * cancel/error/reset may be the last thing before
     * process death, and the tail must not die with
     * an unflushed apply().
     */
    fun flushUsageAccumulator() {
        val buckets = synchronized(usageLastBytes) {
            usageAccumulator.flush()
        }
        for (bucket in buckets) {
            settings.recordDownloadUsage(
                bucket, commit = true,
            )
        }
    }

    /**
     * A new job for [owner] (v4.50 Core 2): seed the
     * tracker with the job's pre-existing kept .part
     * bytes (0 when fresh), so its first progress tick
     * counts — fresh in full, resumed only beyond the
     * kept bytes. Seeding happens once the output
     * identity is known and before the transfer
     * starts; generation-guarded progress callbacks
     * mean no stale tick from a previous job can land
     * on the seed.
     */
    fun resetUsageTracker(owner: String, seedBytes: Long = 0L) {
        // v4.39: the previous job's buffered bytes are
        // flushed before the baseline resets — a reset
        // must never drop measured usage.
        flushUsageAccumulator()
        synchronized(usageLastBytes) {
            usageLastBytes[owner] = seedBytes.coerceAtLeast(0L)
            usageSeedPending += owner
        }
    }

    /**
     * Seed [owner]'s tracker from this job's kept
     * partials in [dirs] (v4.50 Core 2): only files
     * matching the exact [identity] count, so another
     * job's kept .part never becomes this job's
     * baseline. A null identity (output id unknown)
     * seeds fresh (0). Also registers the identity
     * on [task] for the cancel sweep (Core 3) — the
     * two always travel together, before the transfer.
     */
    fun seedUsageTracker(
        owner: String,
        dirs: List<File>,
        identity: DownloadIntegrity.OutputIdentity?,
        task: DownloadQueue.Task? = null,
    ) {
        if (identity != null) {
            task?.registerOutputIdentity(identity)
        }
        val kept = dirs
            .distinctBy { it.absolutePath }
            .flatMap { dir ->
                dir.listFiles()?.toList().orEmpty()
            }
            .filter { it.isFile }
            .map { it.name to it.length() }
        resetUsageTracker(
            owner,
            DownloadIntegrity.keptPartialSeedBytes(
                kept, identity,
            ),
        )
    }

    /**
     * Record measured bytes from one progress tick. Only the new
     * bytes since the last tick count, and only when this
     * connection counts toward the budget (metered, or Wi-Fi too
     * when Wi-Fi-unlimited is off).
     */
    fun recordProgressUsage(owner: String, downloadedBytes: Long) {
        val recordable = DownloadDataSaver.shouldRecordUsage(
            metered = isMeteredConnection(),
            wifiUnlimited = settings.wifiUnlimitedDataSaver,
        )
        val toWrite = synchronized(usageLastBytes) {
            // v4.50 Core 2: the first tick after seeding
            // counts only beyond the kept .part seed
            // (fresh seed 0 counts whole); later ticks
            // keep the cumulative/drop rules. The
            // baseline never moves backwards on that
            // first tick, so a tick below the seed
            // cannot make the next tick recount kept
            // bytes through the drop rule.
            val seeded = usageSeedPending.remove(owner)
            val delta = if (seeded) {
                DownloadDataSaver.seededFirstTickDelta(
                    usageLastBytes[owner] ?: 0L,
                    downloadedBytes,
                )
            } else {
                DownloadDataSaver.progressDelta(
                    usageLastBytes[owner], downloadedBytes,
                )
            }
            if (downloadedBytes > 0L) {
                usageLastBytes[owner] = if (seeded) {
                    maxOf(
                        usageLastBytes[owner] ?: 0L,
                        downloadedBytes,
                    )
                } else {
                    downloadedBytes
                }
            } else if (seeded) {
                // A zero tick proves nothing; the seed
                // stays pending for the first real tick.
                usageSeedPending += owner
            }
            // v4.39: buffer, don't write per tick. The
            // recordable decision is still made per
            // tick on THIS connection, exactly as
            // before — only the prefs write batches.
            // v4.51: the delta keeps today's keys, so a
            // flush after midnight charges the spend
            // day, not the flush day.
            if (delta > 0L && recordable) {
                val (dayKey, monthKey) =
                    settings.usageKeysNow()
                usageAccumulator.add(
                    delta, System.currentTimeMillis(),
                    dayKey, monthKey,
                )
            } else {
                emptyList()
            }
        }
        for (bucket in toWrite) {
            settings.recordDownloadUsage(bucket)
        }
    }

    /**
     * Close the usage ledger for a finished download
     * (v4.30): count the tail bytes after the last
     * progress tick, then forget the tracker so the
     * next job starts from its own baseline.
     */
    fun flushUsage(owner: String, finalBytes: Long) {
        val recordable = DownloadDataSaver.shouldRecordUsage(
            metered = isMeteredConnection(),
            wifiUnlimited = settings.wifiUnlimitedDataSaver,
        )
        val toWrite = synchronized(usageLastBytes) {
            // v4.50 Core 2: no tick ever arrived on a
            // real kept-partial seed — the finished
            // tail beyond the seed counts once. Fresh
            // seed 0 with no tick counts nothing (the
            // file may already have been complete).
            val seedPending = usageSeedPending.remove(owner)
            val seed = usageLastBytes[owner] ?: 0L
            val delta = DownloadDataSaver.finalFlushDelta(
                usageLastBytes[owner], finalBytes,
                countSeededTail = seedPending && seed > 0L,
            )
            usageLastBytes.remove(owner)
            // Terminal flush (v4.39): the tail delta
            // AND everything still buffered write
            // together; nothing measured is left behind
            // for a later job to inherit. v4.51: the
            // tail is today's bucket, buffered buckets
            // keep their own spend day, and the whole
            // terminal write commits.
            val buckets = usageAccumulator.flush()
                .toMutableList()
            if (delta > 0L && recordable) {
                val (dayKey, monthKey) =
                    settings.usageKeysNow()
                buckets += UsageBucket(
                    delta, dayKey, monthKey,
                )
            }
            buckets
        }
        for (bucket in toWrite) {
            settings.recordDownloadUsage(
                bucket, commit = true,
            )
        }
    }

    /**
     * First start unpacks Python + yt-dlp (a few seconds);
     * later starts are fast. A failed start retries itself
     * a bounded number of times (v3.36): a half-unpacked
     * bundle after an update or a process killed
     * mid-extraction used to leave the engine dead for the
     * whole session, every tap saying "still starting".
     */
    fun init() {
        startInit(publishState = true)
    }

    private fun startInit(
        publishState: Boolean,
        onDone: ((Boolean) -> Unit)? = null,
    ) {
        synchronized(this) {
            if (_engineReady.value) {
                onDone?.invoke(true)
                return
            }
            if (initRunning) {
                onDone?.invoke(false)
                return
            }
            // Never unpack over a watchdog-orphaned
            // update still replacing the binary (v4.24).
            if (ExtractorUsers.orphanUpdateCount() > 0) {
                onDone?.invoke(false)
                return
            }
            initRunning = true
        }
        if (publishState) {
            // v4.44: init state never overwrites a
            // gate-waiting / queued job.
            WaitingSlot.publishUnlessOccupied(
                _state, { DownloadQueue.isBusy(OWNER) },
                DownloadState.Preparing,
            )
        }
        attemptInit(1, publishState, onDone)
    }

    private fun attemptInit(
        attempt: Int,
        publishState: Boolean,
        onDone: ((Boolean) -> Unit)?,
    ) {
        try {
            YoutubeDL.init(
                appContext = context.applicationContext,
                withFfmpeg = true,
                withAria2c = false,
                onSuccess = {
                    initRunning = false
                    initFailureKind = null
                    initFailureDetail = null
                    _engineReady.value = true
                    if (publishState) {
                        WaitingSlot.publishUnlessOccupied(
                            _state,
                            { DownloadQueue.isBusy(OWNER) },
                            DownloadState.Idle,
                        )
                    }
                    _ytdlpVersion.value = runCatching {
                        YoutubeDL.version(
                            context.applicationContext,
                        )
                    }.getOrNull()
                    // No self-update racing a recovery retry
                    // download (v3.36); the daily check runs
                    // on the next normal start.
                    if (publishState) maybeUpdateYtdlp()
                    onDone?.invoke(true)
                },
                onError = { error ->
                    onInitFailure(
                        attempt, publishState, onDone, error,
                    )
                },
            )
        } catch (e: Throwable) {
            // A synchronous throw (missing class/library in a
            // damaged bundle) is an init failure like any
            // other, not an app crash. Throwable, not just
            // Exception (v3.47): NoClassDefFoundError and
            // UnsatisfiedLinkError are Errors, and one escaping
            // here left initRunning stuck true, so every tap
            // said "still starting" for the whole session.
            if (e is kotlinx.coroutines.CancellationException) {
                throw e
            }
            onInitFailure(attempt, publishState, onDone, e)
        }
    }

    private fun onInitFailure(
        attempt: Int,
        publishState: Boolean,
        onDone: ((Boolean) -> Unit)?,
        error: Throwable,
    ) {
        val kind = EngineInitPolicy.classifyInitFailure(
            error.message,
        )
        if (EngineInitPolicy.shouldRetryInit(attempt, kind)) {
            scope.launch {
                delay(
                    EngineInitPolicy.retryBackoffMs(attempt),
                )
                attemptInit(attempt + 1, publishState, onDone)
            }
            return
        }
        initRunning = false
        initFailureKind = kind
        initFailureDetail = error.message
        _engineReady.value = false
        if (publishState) {
            WaitingSlot.publishUnlessOccupied(
                _state, { DownloadQueue.isBusy(OWNER) },
                DownloadState.Error(initFailureMessage()),
            )
        }
        onDone?.invoke(false)
    }

    /** The honest reason init failed, by kind (v3.36). */
    private fun initFailureMessage(): String =
        when (initFailureKind) {
            EngineInitPolicy.FailureKind.STORAGE ->
                context.getString(
                    R.string.err_downloader_start_storage,
                )
            EngineInitPolicy.FailureKind.UNSUPPORTED_ARCH ->
                context.getString(
                    R.string.err_downloader_could_not_start,
                    initFailureDetail ?: context.getString(
                        R.string.err_unknown_error,
                    ),
                )
            else -> context.getString(
                R.string.err_downloader_start_failed,
                initFailureDetail ?: context.getString(
                    R.string.err_unknown_error,
                ),
            )
        }

    /**
     * What a download tap hears while the engine is not
     * ready (v3.36). If init previously FAILED, the tap
     * re-runs it — freeing space then tapping download is
     * now a real recovery, not "still starting" forever.
     */
    fun engineNotReadyMessage(): String {
        if (!_engineReady.value && !initRunning &&
            initFailureKind != null
        ) {
            startInit(publishState = true)
        }
        return context.getString(
            R.string.err_downloader_starting,
        )
    }

    /**
     * Re-initialise a broken engine mid-download and wait
     * for it, bounded (v3.36). State is not published: the
     * queue must not read a recovery Idle as "cancelled".
     */
    private suspend fun recoverEngine(): Boolean {
        if (_engineReady.value && initFailureKind == null) {
            // Engine claims ready but a download just proved
            // the bundle broken: force one fresh init.
            _engineReady.value = false
        }
        val done =
            kotlinx.coroutines.CompletableDeferred<Boolean>()
        startInit(publishState = false) { ok ->
            done.complete(ok)
        }
        return withTimeoutOrNull(ENGINE_RECOVERY_CAP_MS) {
            done.await()
        } ?: false
    }

    fun reset() {
        // Clear only the exact state the user dismissed
        // (v2.98): never a running download (the queue reads
        // Idle as "finished"), and never a newer state another
        // thread just set — the old check-then-write could
        // Idle a brand-new download and orphan its process.
        DownloadQueueGuard.resetStateIfUnchanged(_state)
    }

    fun cancelCurrent() {
        duplicateCheckEpoch++
        // v4.44: a gate-waiting job is not in the queue;
        // cancelling "current" while only it exists must
        // go through the exact waiting cancel (held
        // drain + mark spend), never a bare Idle that
        // silently deletes it.
        val waitingJob = WaitingJobs.jobFor(OWNER, _state.value)
        if (waitingJob != null &&
            !DownloadQueue.isBusy(OWNER)
        ) {
            cancelWaiting(waitingJob)
            return
        }
        if (!DownloadQueue.cancel(OWNER)) {
            generation++
            // v4.15: a completed Job object left in the
            // field is not an active download; treating it
            // as active swept an earlier failure's kept
            // resume .part on a later cancel.
            val hadActive = activeJob?.isActive == true ||
                currentJob?.isActive == true
            activeJob?.cancel()
            activeJob = null
            currentJob?.cancel()
            currentJob = null
            _state.value = DownloadState.Idle
            // Explicit cancel: THIS download's partials go
            // at once (v3.36 — other songs' kept resume
            // bytes in the same folders survive; a failure
            // keeps partials for resume, see DownloadQueue).
            // v4.14: with no active job (duplicate-check
            // window, after a failure) the stale start time
            // must not sweep an earlier song's kept resume
            // .part — zero deletion.
            if (hadActive && activeDownloadStartedAtMs > 0L) {
                // v4.50 Core 3: exact registered output
                // identity only — another failed job's
                // kept .part in the same window survives.
                DownloadQueue.cleanPartFilesSince(
                    downloadDirs(), activeDownloadStartedAtMs,
                    activeTaskRef?.outputIdentitySnapshot()
                        ?: emptySet(),
                )
            }
            activeDownloadStartedAtMs = 0L
        }
    }

    /** Music folder plus its Songs/Naat/Qawwali subfolders. */
    private fun downloadDirs(): List<File> =
        listOf(musicDir) + ContentCategory.entries.map {
            File(musicDir, it.folder)
        }

    /** Queue callback: cancel the download that is actually running. */
    private fun cancelActiveDownload() {
        activeTaskRef = null
        // Terminal usage flush (v4.39).
        flushUsageAccumulator()
        duplicateCheckEpoch++
        generation++
        // Cancelling the coroutine stops a playlist between songs;
        // cancelling the process job stops the song in flight.
        activeJob?.cancel()
        activeJob = null
        currentJob?.cancel()
        currentJob = null
        _state.value = DownloadState.Idle
    }

    /**
     * [category] is the caller's explicit Songs/Naat/Qawwali choice
     * (share-sheet chip); it rides with this download through the
     * queue and decides folder + library category. Null keeps the
     * old behaviour: legacy chip override, existing row, then
     * auto-classify from the real title.
     */
    /**
     * Held-links overflow store (v2.95): this engine's state can
     * hold only one gate-held job. A link that arrives while
     * one is already held — or while a download is running —
     * used to be silently dropped by the gates below. It is
     * saved here instead and drained through [download] when
     * the gates open, or restored on next launch (MusicApp).
     * Facebook/TikTok share the same store via these helpers.
     */
    /**
     * Saved held-overflow links, live for the queue screen
     * (v3.44). They used to be invisible there: the screen
     * could say empty while saved links waited behind a
     * held/running job, with no way to start or cancel one.
     */
    private val _heldJobs = MutableStateFlow(
        DownloadQueueUx.decodePending(settings.heldDownloads),
    )
    val heldJobs: StateFlow<List<DownloadQueueUx.PendingJob>> =
        _heldJobs.asStateFlow()

    private fun refreshHeldJobs() {
        val decoded = DownloadQueueUx
            .decodePendingWithReport(settings.heldDownloads)
        // Deduped by content key (v4.37): refreshing
        // over the same saved text never recounts.
        HeldStoreNotices.recordCorruptLines(
            decoded.corruptLines,
        )
        _heldJobs.value = decoded.jobs
    }

    internal fun saveHeldLink(
        owner: String,
        url: String,
        category: ContentCategory?,
        options: String? = null,
        // v4.32: only a pre-existing explicit grant is
        // carried into the held store; gated saves and
        // automatic releases pass the default false.
        gateOverride: Boolean = false,
        gateOverrideAtMs: Long = 0L,
        // v4.36: why this job waits, for the honest
        // reason + age line on the held card.
        heldGate: DownloadQueueUx.HeldGate? = null,
        // v4.40: per-job Wi-Fi-only rides held too.
        wifiOnly: Boolean = false,
        // v4.43: AI origin + manual ask ride held too.
        aiOrigin: AiJobOrigin? = null,
        manualAsk: Boolean = false,
        // v4.45: spent auto retries ride held too.
        retryCount: Int = 0,
        // v4.57: known title rides held too.
        heldLabel: String? = null,
    ): DownloadQueueUx.HeldSaveResult = saveHeldLinks(
        listOf(
            DownloadQueueUx.PendingJob(
                owner, url, category, options,
                gateOverride, gateOverrideAtMs,
                heldGate = heldGate,
                wifiOnly = wifiOnly,
                aiOrigin = aiOrigin,
                manualAsk = manualAsk,
                retryCount = retryCount,
                heldLabel = HeldJobLabel.clean(heldLabel),
            ),
        ),
    )

    /**
     * Batch held save (v4.37): the whole list in one
     * decode/encode/write under the store lock — a
     * gate-held playlist remainder no longer commits
     * prefs per song. Honest cap: asks beyond
     * [DownloadQueueUx.MAX_HELD] are refused and
     * counted in the result AND in the queue-screen
     * notice; already-saved links are never evicted.
     * Corrupt lines in the current text are counted
     * (deduped) before the rewrite drops them.
     */
    internal fun saveHeldLinks(
        jobs: List<DownloadQueueUx.PendingJob>,
    ): DownloadQueueUx.HeldSaveResult {
        val result = synchronized(this) {
            val before = settings.heldDownloads
            HeldStoreNotices.recordCorruptLines(
                DownloadQueueUx.decodePendingWithReport(before)
                    .corruptLines,
            )
            val result = DownloadQueueUx.addHeldBatch(before, jobs)
            if (result.text != before) {
                settings.heldDownloads = result.text
            }
            HeldStoreNotices.recordHeldRefused(result.refused)
            refreshHeldJobs()
            result
        }
        // v4.45: a newly held link arms its gate wake
        // (Wi-Fi / budget boundary / scheduler) at
        // once, so process death cannot strand it.
        runCatching { DownloadScheduleWork.sync(context) }
        return result
    }

    /**
     * Cancel every saved held-overflow link at once
     * (v4.37, queue screen bulk cancel): held store
     * only — the waiting slot, active and queued jobs
     * are untouched, and nothing is deleted from the
     * library. Returns how many saved links were
     * removed.
     */
    fun cancelAllHeldLinks(): Int {
        val jobs = synchronized(this) {
            val decoded = DownloadQueueUx
                .decodePending(settings.heldDownloads)
            if (decoded.isNotEmpty()) {
                settings.heldDownloads = ""
            }
            refreshHeldJobs()
            decoded
        }
        // Bulk cancel is terminal for every held pair:
        // spend their AI-tag marks (v4.43).
        spendHeldMarks(jobs)
        // v4.45 (Core 7): user-cancelled held AI
        // jobs fail their entries terminally.
        markHeldUserCancelled(jobs)
        runCatching { DownloadScheduleWork.sync(context) }
        return jobs.size
    }

    /** Spend marks for held/waiting pairs (v4.43). */
    private fun spendHeldMarks(
        jobs: List<DownloadQueueUx.PendingJob>,
    ) {
        DownloadQueue.spendAiTagMarkPairs(
            jobs.filter { it.owner == OWNER }
                .mapNotNull { job ->
                    val id = youtubeVideoIdFromUrl(job.url)
                    val category = job.category?.name
                    if (id != null && category != null) {
                        id to category
                    } else {
                        null
                    }
                }.toSet(),
        )
    }

    /**
     * User terminal cancel of held/waiting AI jobs
     * (v4.45, Core 7): fail exactly the eligible
     * AI entries (origin present, no manual ask).
     * AI-off / AI Remove never route here.
     */
    private fun markHeldUserCancelled(
        jobs: List<DownloadQueueUx.PendingJob>,
    ) {
        DownloadQueue.markAiUserCancelled(
            jobs.mapNotNull { job ->
                com.offerpk.musicdownloader.ai
                    .AiSongsPolicy.userCancelOrigin(
                        job.aiOrigin, job.manualAsk,
                    )
            },
            context = context,
        )
    }

    /**
     * Slot occupied (v4.44): queue-busy OR a
     * gate-waiting job owns the state. Every Error /
     * Duplicate / placeholder / Idle publish guard
     * asks this — DownloadQueue.isBusy alone cannot
     * see the waiting slot, so those publishes used
     * to overwrite (delete) the waiting job.
     */
    internal fun slotOccupied(owner: String = OWNER): Boolean =
        WaitingSlot.occupied(
            _state.value, DownloadQueue.isBusy(owner),
        )

    /**
     * Spill the exact waiting [job] to the held store
     * (v4.44) before a second job takes the slot.
     * True when saved (gate stamp/category/options/
     * flags exact); false when the held store refused
     * — the caller must then not enqueue over it.
     */
    internal fun spillWaitingJob(job: WaitingJobs.Job): Boolean =
        saveHeldLinks(listOf(job.toPendingJob())).refused == 0

    /**
     * Eject-to-held parking (v4.34), shared by all
     * engines: the blocked queued job goes to its
     * engine's waiting slot when that slot is free, or
     * to the held store behind the running/held job —
     * exactly the submit-time choice, so the job is
     * never in both places and never dropped. Its own
     * category/options ride from the task; no grant is
     * carried into the held line (an expired grant
     * stays expired). [watch] re-arms that engine's
     * network/schedule release watcher.
     */
    internal fun parkGateBlocked(
        task: DownloadQueue.Task,
        block: DownloadGatePolicy.Block,
        owner: String,
        flow: MutableStateFlow<DownloadState>,
        watch: () -> Unit,
    ) {
        // v4.42 atomic claim: the slot-free check and
        // the waiting write are one locked, CAS-guarded
        // step. Two concurrent gate-ejects can no longer
        // both see the slot free and overwrite the first
        // held job — the loser overflows to the held
        // store below, kept and visible.
        val claimed = WaitingSlot.claim(
            flow,
            waitingStateFor(
                block, task.url, task.category,
                task.options, task.wifiOnly,
                task.aiOrigin, task.manualAsk, task.retryCount,
                heldLabel = task.heldLabel,
            ),
            busy = { DownloadQueue.isBusy(owner) },
            url = task.url,
            category = task.category,
            options = task.options,
        )
        if (!claimed) {
            val result = saveHeldLink(
                owner, task.url, task.category, task.options,
                heldGate =
                    DownloadQueueUx.HeldGate.fromBlock(block),
                wifiOnly = task.wifiOnly,
                aiOrigin = task.aiOrigin,
                manualAsk = task.manualAsk,
                        retryCount = task.retryCount,
                heldLabel = task.heldLabel,
            )
            if (result.refused > 0) {
                // Held store full (v4.37): this job has
                // no saved home, so parking must fail
                // loudly — the queue puts it back at the
                // front of pending (bounded pace) instead
                // of the job vanishing. The refusal is
                // already counted in the queue notice.
                throw IllegalStateException(
                    "held store full: job kept queued",
                )
            }
        }
        watch()
        runCatching { DownloadScheduleWork.sync(context) }
    }

    /** This engine's eject-to-held callback (v4.34). */
    private fun parkYoutubeGateBlocked(
        task: DownloadQueue.Task,
        block: DownloadGatePolicy.Block,
    ) = parkGateBlocked(
        task, block, OWNER,
        flow = _state,
        watch = { watchForUnmeteredNetwork() },
    )

    /** Remove and return [owner]'s saved held links. */
    internal fun takeHeldLinks(
        owner: String,
    ): List<DownloadQueueUx.PendingJob> = synchronized(this) {
        val (mine, rest) = DownloadQueueUx.takeHeld(
            settings.heldDownloads, owner,
        )
        if (mine.isNotEmpty()) settings.heldDownloads = rest
        refreshHeldJobs()
        mine
    }

    /**
     * Remove exactly [job]'s pair from the held store
     * (queue-screen Cancel on one overflow card). The same
     * link held with another category/snapshot stays.
     */
    internal fun removeHeldLink(
        job: DownloadQueueUx.PendingJob,
        // A cancel spends the pair's AI-tag mark
        // (v4.43); a start/drain removal must not —
        // the job is alive, only its saved line goes.
        spendMark: Boolean = true,
        // v4.45 (Core 7): only the user's own held
        // Cancel tap fails the AI entry. Drain,
        // start, AI-off and AI Remove removals keep
        // the default and never fail it here.
        userCancel: Boolean = false,
    ): Boolean {
        val removed = synchronized(this) {
            val before = settings.heldDownloads
            val after = DownloadQueueUx.removeHeld(before, job)
            if (after != before) {
                settings.heldDownloads = after
            }
            refreshHeldJobs()
            after != before
        }
        if (removed && spendMark) spendHeldMarks(listOf(job))
        if (removed && userCancel) {
            markHeldUserCancelled(listOf(job))
        }
        if (removed) {
            runCatching { DownloadScheduleWork.sync(context) }
        }
        return removed
    }

    /** Clear the held store (launch restore submits them). */
    internal fun clearHeldLinks() {
        synchronized(this) {
            settings.heldDownloads = ""
            refreshHeldJobs()
        }
        runCatching { DownloadScheduleWork.sync(context) }
    }

    /**
     * Start one saved overflow link now (v3.44, explicit
     * tap on its queue card): gates are bypassed for this
     * job only, its own category/snapshot ride along, and
     * the held slot of another waiting job is untouched.
     * v4.49 Core 7: the saved line follows the shared
     * [DownloadQueueUx.heldDrainAction] policy — QUEUED /
     * CHECKING_DUPLICATE / ALREADY_QUEUED / waiting-owned
     * remove it (the job is live/owned; keeping the stale
     * copy resurrected it after the live copy was
     * cancelled), HELD_SAVED / HELD_REFUSED_FULL /
     * PAUSED_NOT_SAVED / NOT_STARTED keep it, as the only
     * copy. Already-queued says so with a toast.
     */
    fun startHeldLink(job: DownloadQueueUx.PendingJob): Boolean {
        if (job.owner != OWNER) return false
        val outcome = if (WifiOnlyGate.isSharedAudioUrl(job.url)) {
            downloadSharedAudio(
                job.url,
                WifiOnlyGate.sharedSourceLabel(job.url),
                job.category,
                ignoreWifiGate = true,
                options = job.options,
                ignoreBudgetGate = true,
                ignoreScheduleGate = true,
                // v4.32 explicit Start Now tap: fresh
                // grant, persisted on the queued job.
                explicitGateOverride = true,
                // v4.41: job's own Wi-Fi flag rides
                // along; the live grant exempts it,
                // an expired one re-gates honestly.
                wifiOnly = job.wifiOnly,
                aiOrigin = job.aiOrigin,
                manualAsk = true,
                heldLabel = job.heldLabel,
            )
        } else {
            download(
                job.url,
                ignoreWifiGate = true,
                category = job.category,
                options = job.options,
                ignoreBudgetGate = true,
                ignoreScheduleGate = true,
                // v4.32 held-playlist fix: this explicit
                // tap also exempts per-entry recheck.
                explicitGateOverride = true,
                wifiOnly = job.wifiOnly,
                // v4.43: origin rides; Start Now is a
                // manual ask protecting the job.
                aiOrigin = job.aiOrigin,
                manualAsk = true,
                heldLabel = job.heldLabel,
            )
        }
        val accepted = DownloadQueueUx.heldDrainAction(
            outcome,
        ) == DownloadQueueUx.HeldDrainAction.REMOVE_HELD
        if (accepted) removeHeldLink(job, spendMark = false)
        if (outcome ==
            ShareDownloadOutcome.ALREADY_QUEUED
        ) {
            toastAlreadyQueued()
        }
        return accepted
    }

    /**
     * Cancel this engine's gate-held job (queue screen),
     * then re-check overflow links saved behind it: if the
     * gates are open now they start instead of sitting
     * saved until a network/schedule wake or a restart.
     */
    fun cancelWaiting(job: WaitingJobs.Job) {
        // v4.44: cancel ONLY via the exact job the tap
        // named (WaitingSlot.cancelJob) — owner + URL +
        // category + options + gate + flags must still
        // match the slot. A stale/double tap is a
        // no-op and never cancels the next waiting job;
        // there is no unnamed cancel any more.
        val waiting = _state.value
        val cancelled = WaitingSlot.cancelJob(_state, OWNER, job)
        if (cancelled) {
            // Terminal cancel spends the pair's mark.
            spendWaitingMark(waiting)
            // v4.45 (Core 7): a user-cancelled
            // waiting AI job fails its entry; a
            // manual copy is untouched. (AI-off /
            // Remove cancel the slot directly and
            // never reach this path.)
            DownloadQueue.markAiUserCancelled(
                listOfNotNull(
                    com.offerpk.musicdownloader.ai
                        .AiSongsPolicy.userCancelOrigin(
                            job.aiOrigin, job.manualAsk,
                        ),
                ),
                context = context,
            )
            drainHeldLinks()
        }
    }

    private fun spendWaitingMark(state: DownloadState) {
        val (url, category) = when (state) {
            is DownloadState.QueuedForWifi ->
                state.url to state.category
            is DownloadState.QueuedForBudget ->
                state.url to state.category
            is DownloadState.QueuedForSchedule ->
                state.url to state.category
            else -> return
        }
        val id = youtubeVideoIdFromUrl(url)
        val name = category?.name
        if (id != null && name != null) {
            DownloadQueue.spendAiTagMarkPairs(
                setOf(id to name),
            )
        }
    }

    /**
     * Cancel exactly the queued/waiting/held AND
     * running job(s) one AI entry queued (v4.43;
     * running since v4.50 Core 4), or every queued
     * AI job when [origin] is null (AI-off — the
     * running download stays, as its wording
     * promises). Manual copies (manualAsk) are
     * untouched; nothing is deleted from the
     * library. Returns how many jobs were
     * cancelled.
     */
    fun cancelAiQueued(origin: AiJobOrigin?): Int {
        var cancelled = if (origin != null) {
            DownloadQueue.cancelAiQueued(origin)
        } else {
            DownloadQueue.cancelAllAiQueued()
        }
        // Held overflow copies of the same origin.
        val held = DownloadQueueUx
            .decodePending(settings.heldDownloads)
            .filter { job ->
                job.owner == OWNER && !job.manualAsk &&
                    job.aiOrigin != null &&
                    (origin == null || job.aiOrigin == origin)
            }
        held.forEach { job ->
            if (removeHeldLink(job)) cancelled++
        }
        // The waiting slot copy, exact-state guarded.
        val waiting = _state.value
        val waitingOrigin = when (waiting) {
            is DownloadState.QueuedForWifi ->
                waiting.aiOrigin to waiting.manualAsk
            is DownloadState.QueuedForBudget ->
                waiting.aiOrigin to waiting.manualAsk
            is DownloadState.QueuedForSchedule ->
                waiting.aiOrigin to waiting.manualAsk
            else -> null
        }
        if (waitingOrigin != null &&
            waitingOrigin.first != null &&
            !waitingOrigin.second &&
            (origin == null ||
                waitingOrigin.first == origin) &&
            WaitingSlot.cancelExact(_state, waiting)
        ) {
            cancelled++
            spendWaitingMark(waiting)
            drainHeldLinks()
        }
        return cancelled
    }

    /**
     * Wi-Fi-only turned ON (v4.43): tighten every
     * live AI job retroactively — queued/running in
     * the queue, the waiting slot, and held overflow
     * lines. Manual copies untouched; explicit
     * grants preserved exactly. A running AI job
     * then parks through the active-park confirm.
     */
    fun tightenAiWifiOnly(): Int {
        var tightened = DownloadQueue.tightenAiWifiOnly()
        val waiting = _state.value
        val tightenedWaiting: DownloadState? = when {
            waiting is DownloadState.QueuedForWifi &&
                waiting.aiOrigin != null &&
                !waiting.manualAsk && !waiting.wifiOnly ->
                waiting.copy(wifiOnly = true)
            waiting is DownloadState.QueuedForBudget &&
                waiting.aiOrigin != null &&
                !waiting.manualAsk && !waiting.wifiOnly ->
                waiting.copy(wifiOnly = true)
            waiting is DownloadState.QueuedForSchedule &&
                waiting.aiOrigin != null &&
                !waiting.manualAsk && !waiting.wifiOnly ->
                waiting.copy(wifiOnly = true)
            else -> null
        }
        if (tightenedWaiting != null &&
            WaitingSlot.transition(
                _state, waiting, tightenedWaiting,
            )
        ) {
            tightened++
        }
        synchronized(this) {
            val held = DownloadQueueUx
                .decodePending(settings.heldDownloads)
            var changed = 0
            val mapped = held.map { job ->
                if (job.owner == OWNER &&
                    job.aiOrigin != null &&
                    !job.manualAsk && !job.wifiOnly
                ) {
                    changed++
                    job.copy(wifiOnly = true)
                } else {
                    job
                }
            }
            if (changed > 0) {
                settings.heldDownloads =
                    DownloadQueueUx.encodeHeld(mapped)
                refreshHeldJobs()
                tightened += changed
            }
        }
        // Running AI job parks on metered data.
        onNetworkTruthChanged()
        return tightened
    }

    /**
     * Cancel only the running download (queue screen active
     * card); queued jobs behind it stay. Falls back to the
     * old cancel when nothing runs in the queue.
     */
    fun cancelActiveOnly(
        identity: DownloadQueue.ActiveIdentity? = null,
    ) {
        // v4.43: an identity-named tap cancels only
        // that exact job; mismatch is a no-op, with
        // NO fallback to whatever runs now.
        if (identity != null) {
            if (identity.owner == OWNER) {
                DownloadQueue.cancelActiveExact(identity)
            }
            return
        }
        if (!DownloadQueue.cancelActive(OWNER)) cancelCurrent()
    }

    fun download(
        rawUrl: String,
        ignoreWifiGate: Boolean = false,
        category: ContentCategory? = null,
        ignoreBudgetGate: Boolean = false,
        ignoreScheduleGate: Boolean = false,
        options: String? = null,
        // v4.31: only an explicit Download Now Anyway tap
        // exempts a playlist's per-entry gate recheck; a
        // held-link release (ignore* = true after its own
        // gate check) must recheck again mid-playlist.
        explicitGateOverride: Boolean = false,
        // v4.32: original grant time on restore; 0 on a
        // fresh explicit tap means stamp it now.
        gateOverrideAtMs: Long = 0L,
        // v4.35: the user's own tap (or a bulk offer the
        // user confirmed) earns the low-storage warning;
        // automatic AI downloads pass false.
        manual: Boolean = true,
        // v4.40: per-job Wi-Fi-only (automatic AI
        // pick under the AI Wi-Fi rule). Manual
        // taps pass the default false, untouched.
        wifiOnly: Boolean = false,
        // v4.43: AI entry queueing this job, and
        // whether the user also asked by hand. Both
        // ride queue/waiting/held/mirror exactly.
        aiOrigin: AiJobOrigin? = null,
        manualAsk: Boolean = false,
        // v4.45: spent auto retries carried on restore /
        // drain / waiting release; fresh taps pass 0.
        retryCount: Int = 0,
        // v4.45: restored backoff fire time; future =
        // queue retry-waiting, gates re-check at start.
        retryAtMs: Long = 0L,
        // v4.57: known title at submit time (Search
        // result title), display state only. It
        // rides waiting/held/queue/mirror so the
        // card names the song; never identity,
        // never guessed from the link.
        heldLabel: String? = null,
    ): ShareDownloadOutcome {
        val cleanHeldLabel = HeldJobLabel.clean(heldLabel)
        val grantAtMs = if (explicitGateOverride) {
            gateOverrideAtMs.takeIf { it > 0L }
                ?: System.currentTimeMillis()
        } else {
            0L
        }
        // v4.45: a backoff still running skips the
        // submit-time gate holds and duplicate check;
        // the queue holds it retry-waiting and every
        // gate re-checks at start time. Never a bypass:
        // nothing starts before the timer + gates pass.
        val backoffRestore =
            retryAtMs > System.currentTimeMillis()
        // Quality snapshot (v3.40, per-section v4.58):
        // taken now, at submit time, or restored from
        // the job's own saved snapshot — a later global
        // or section quality change never rewrites this
        // job, and a queued job's quality is unchanged.
        val snapshot = QueueDownloadOptions.decodeSnapshot(options)
            ?.takeIf {
                it.source == QueueDownloadOptions.Source.YOUTUBE
            }
            ?: QueueDownloadOptions.snapshot(
                QueueDownloadOptions.Source.YOUTUBE,
                submitQuality(category),
            )
        val encodedOptions = snapshot.encode()
        if (!_engineReady.value) {
            // v4.44: Error never publishes over a
            // gate-waiting job (slot occupied, atomic).
            WaitingSlot.publishUnlessOccupied(
                _state, { DownloadQueue.isBusy(OWNER) },
                DownloadState.Error(engineNotReadyMessage()),
            )
            return ShareDownloadOutcome.NOT_STARTED
        }
        val url = rawUrl.trim()
        if (url.isEmpty() || !isYouTubeUrl(url)) {
            // While a download is running/queued/waiting, an Error
            // here would look like that job finished or delete the
            // waiting job — ignore the bad call (v4.44).
            WaitingSlot.publishUnlessOccupied(
                _state, { DownloadQueue.isBusy(OWNER) },
                DownloadState.Error(
                    context.getString(
                        R.string.err_not_youtube_download_link,
                    ),
                ),
            )
            return ShareDownloadOutcome.NOT_STARTED
        }
        // v4.42 sensitive-link policy: a token-bearing
        // link never queues, waits or persists (pending
        // mirror / held / failed history). Refused
        // plainly; the plain public link still works.
        if (SensitiveLinkPolicy
                .hasCredentialsOrSensitiveParams(url)
        ) {
            WaitingSlot.publishUnlessOccupied(
                _state, { DownloadQueue.isBusy(OWNER) },
                DownloadState.Error(
                    context.getString(R.string.err_sensitive_link),
                ),
            )
            return ShareDownloadOutcome.NOT_STARTED
        }
        if (DownloadQueue.isQueued(OWNER, url, category, encodedOptions)) {
            // v4.32: explicit tap upgrades the live
            // gated copy instead of duplicating it.
            if (explicitGateOverride) {
                DownloadQueue.upgradeGateOverride(
                    OWNER, url, category, encodedOptions,
                    grantAtMs,
                )
            }
            // v4.40: an AI submit tightens the live
            // copy to Wi-Fi-only in place.
            if (wifiOnly) {
                DownloadQueue.markWifiOnly(
                    OWNER, url, category, encodedOptions,
                )
            }
            // v4.43: origin/manual identity merges
            // into the live copy in place — an AI
            // submit tags it, a manual tap protects it.
            if (aiOrigin != null) {
                DownloadQueue.markAiOrigin(
                    OWNER, url, category, encodedOptions,
                    aiOrigin,
                )
            }
            if (manualAsk) {
                DownloadQueue.markManualAsk(
                    OWNER, url, category, encodedOptions,
                )
            }
            if (retryCount > 0) {
                DownloadQueue.markRetryCount(
                    OWNER, url, category, encodedOptions,
                    retryCount,
                )
            }
            // v4.57: a Search re-submit names the
            // live copy; first known title wins.
            if (cleanHeldLabel != null) {
                DownloadQueue.markHeldLabel(
                    OWNER, url, category, encodedOptions,
                    cleanHeldLabel,
                )
            }
            return ShareDownloadOutcome.ALREADY_QUEUED
        }
        // Download scheduler (v2.74): outside the window / in
        // quiet hours / waiting for Wi-Fi or charging, hold the
        // job (category rides along) instead of starting it.
        // Download Now Anyway is the manual override.
        if (!backoffRestore && !ignoreScheduleGate &&
            !explicitGateOverride) {
            val schedule = scheduleStatus(ScheduleKind.SONG)
            if (schedule.decision == ScheduleDecision.WAIT) {
                // v4.42 atomic waiting-slot claim: check +
                // publish in one locked CAS step; the loser
                // overflows to the held store, never dropped.
                val held = WaitingSlot.claim(
                    _state,
                    DownloadState.QueuedForSchedule(
                        url, category,
                        schedule.reason
                            ?: ScheduleWaitReason.OUTSIDE_WINDOW,
                        encodedOptions, wifiOnly,
                        aiOrigin, manualAsk, retryCount,
                        heldLabel = cleanHeldLabel,
                    ),
                    busy = { DownloadQueue.isBusy(OWNER) },
                    url = url,
                    category = category,
                    options = encodedOptions,
                )
                var heldOutcome =
                    ShareDownloadOutcome.HELD_SAVED
                if (!held) {
                    // Never drop the link (v2.95): another job
                    // holds the waiting slot or is running.
                    heldOutcome = saveHeldLink(OWNER, url, category, encodedOptions, heldGate = DownloadQueueUx.HeldGate.SCHEDULE, wifiOnly = wifiOnly, aiOrigin = aiOrigin, manualAsk = manualAsk, retryCount = retryCount, heldLabel = cleanHeldLabel).outcome
                }
                watchForUnmeteredNetwork()
                runCatching {
                    DownloadScheduleWork.sync(context)
                }
                return if (held) {
                    ShareDownloadOutcome.WAITING_SCHEDULE
                } else {
                    heldOutcome
                }
            }
        }
        // Wi-Fi Only: on a metered connection, hold the download and
        // let the UI offer "Download Now Anyway" instead of silently
        // spending mobile data.
        if (WifiOnlyGate.shouldHold(
                wifiOnlyEnabled = settings.wifiOnlyDownloads ||
                    wifiOnly,
                metered = isMeteredConnection(),
                ignoreGate = ignoreWifiGate ||
                    explicitGateOverride || backoffRestore,
            )
        ) {
            // v4.42 atomic waiting-slot claim: check +
            // publish in one locked CAS step; the loser
            // overflows to the held store, never dropped.
            val held = WaitingSlot.claim(
                _state,
                DownloadState.QueuedForWifi(
                    url, category, encodedOptions, wifiOnly,
                    aiOrigin, manualAsk, retryCount,
                    heldLabel = cleanHeldLabel,
                ),
                busy = { DownloadQueue.isBusy(OWNER) },
                url = url,
                category = category,
                options = encodedOptions,
            )
            var heldOutcome =
                ShareDownloadOutcome.HELD_SAVED
            if (!held) {
                heldOutcome = saveHeldLink(OWNER, url, category, encodedOptions, heldGate = DownloadQueueUx.HeldGate.WIFI, wifiOnly = wifiOnly, aiOrigin = aiOrigin, manualAsk = manualAsk, retryCount = retryCount, heldLabel = cleanHeldLabel).outcome
            }
            watchForUnmeteredNetwork()
            return if (held) {
                ShareDownloadOutcome.WAITING_WIFI
            } else {
                heldOutcome
            }
        }
        // Data saver: the mobile-data budget is used up and the
        // action is pause — hold the job like the Wi-Fi gate does,
        // spending nothing, instead of silently using more data.
        // WARN still starts, with a warning toast.
        if (!backoffRestore && !ignoreBudgetGate &&
            !explicitGateOverride &&
            budgetDecisionOrWarn() == BudgetDecision.PAUSE
        ) {
            // v4.42 atomic waiting-slot claim: check +
            // publish in one locked CAS step; the loser
            // overflows to the held store, never dropped.
            val held = WaitingSlot.claim(
                _state,
                DownloadState.QueuedForBudget(
                    url, category, encodedOptions, wifiOnly,
                    aiOrigin, manualAsk, retryCount,
                    heldLabel = cleanHeldLabel,
                ),
                busy = { DownloadQueue.isBusy(OWNER) },
                url = url,
                category = category,
                options = encodedOptions,
            )
            var heldOutcome =
                ShareDownloadOutcome.HELD_SAVED
            if (!held) {
                heldOutcome = saveHeldLink(OWNER, url, category, encodedOptions, heldGate = DownloadQueueUx.HeldGate.BUDGET, wifiOnly = wifiOnly, aiOrigin = aiOrigin, manualAsk = manualAsk, retryCount = retryCount, heldLabel = cleanHeldLabel).outcome
            }
            watchForUnmeteredNetwork()
            return if (held) {
                ShareDownloadOutcome.WAITING_BUDGET
            } else {
                heldOutcome
            }
        }
        // Duplicate check first (single songs; playlists already
        // skip owned songs). A stale row whose file was deleted
        // outside the app is cleaned so re-download just works.
        val videoId = extractYouTubeVideoId(url)
        if (!backoffRestore && videoId != null &&
            extractYouTubePlaylistId(url) == null) {
            val epochAtStart = duplicateCheckEpoch
            scope.launch {
                // v4.13: explicit Naat/Qawwali copy is not
                // a duplicate of the Songs copy.
                val copies =
                    repository.getSongsByVideoId(videoId)
                val existing = ExactCategoryCopyPolicy
                    .duplicateCopy(copies, category?.name)
                // v4.61: no live copy in the picked
                // section but a live copy in another
                // section is a keep-both / cancel
                // warning naming that section — never a
                // silent second download, never a move
                // or delete. A live exact copy keeps the
                // old duplicate dialog (policy returns
                // null then), so one tap, one warning.
                val crossSection = ExactCategoryCopyPolicy
                    .crossSectionWarning(copies, category) {
                        repository.audioFileExists(it)
                    }
                // v4.12: a cancel during the check must not
                // resurrect the job afterwards.
                if (epochAtStart != duplicateCheckEpoch) {
                    return@launch
                }
                val duplicateState = when {
                    existing != null &&
                        repository
                            .audioFileExists(existing) ->
                        DownloadState.Duplicate(
                            existing.title,
                            existing.id, url,
                            category,
                            encodedOptions,
                            wifiOnly = wifiOnly,
                            gateOverride =
                                explicitGateOverride,
                            gateOverrideAtMs = grantAtMs,
                            aiOrigin = aiOrigin,
                            manualAsk = manualAsk,
                            heldLabel = cleanHeldLabel,
                        )
                    crossSection != null ->
                        DownloadState.Duplicate(
                            crossSection.representative
                                .title,
                            crossSection.representative.id,
                            url,
                            category,
                            encodedOptions,
                            wifiOnly = wifiOnly,
                            gateOverride =
                                explicitGateOverride,
                            gateOverrideAtMs = grantAtMs,
                            aiOrigin = aiOrigin,
                            manualAsk = manualAsk,
                            heldLabel = cleanHeldLabel,
                            crossSectionSections =
                                crossSection
                                    .existingSections,
                        )
                    else -> null
                }
                if (duplicateState == null) {
                    // No live copy anywhere relevant. A
                    // stale row whose file is gone stays
                    // (v2.94): deleting it here
                    // cascade-wiped playlist membership
                    // and bookmarks, and the re-download
                    // then created a fresh row with
                    // favourite/play-count/cover reset.
                    // finishDownload merges into the
                    // exact-section row and points it at
                    // the new file instead; a live
                    // other-section copy is untouched.
                    enqueueDownload(
                        url, category, snapshot,
                        explicitGateOverride, grantAtMs,
                        manual, wifiOnly,
                        aiOrigin, manualAsk, retryCount,
                        retryAtMs,
                        heldLabel = cleanHeldLabel,
                    )
                } else {
                    // v4.44: check + publish under the
                    // slot lock — a waiting job claimed
                    // in the race window is never
                    // overwritten by this dialog; the
                    // held path below keeps this link,
                    // and starting it later re-runs this
                    // same check, warning included.
                    val published = WaitingSlot.withSlotLock {
                        DownloadQueueGuard
                            .duplicateCheckMayPublish(
                                slotOccupied(),
                                epochAtStart,
                                duplicateCheckEpoch,
                            ).also { may ->
                                if (may) {
                                    _state.value =
                                        duplicateState
                                }
                            }
                    }
                    if (!published) {
                        // Busy/waiting: never overwrite
                        // the live or gate-waiting job;
                        // hold the link visibly for
                        // after it finishes (v4.44).
                        saveHeldLink(
                            OWNER, url, category,
                            encodedOptions,
                            explicitGateOverride, grantAtMs,
                            wifiOnly = wifiOnly,
                            aiOrigin = aiOrigin,
                            manualAsk = manualAsk,
                            retryCount = retryCount,
                            heldLabel = cleanHeldLabel,
                        )
                    }
                }
            }
            return ShareDownloadOutcome.CHECKING_DUPLICATE
        }
        return enqueueDownload(
            url, category, snapshot, explicitGateOverride,
            grantAtMs, manual, wifiOnly,
            aiOrigin, manualAsk, retryCount, retryAtMs,
            heldLabel = cleanHeldLabel,
        )
    }

    /** Download anyway from the duplicate dialog (keeps both rows' file). */
    /** User override from the category chips; null = auto-classify. */
    @Volatile
    var nextDownloadCategory: ContentCategory? = null

    fun downloadNowAnyway(job: WaitingJobs.Job) {
        // v4.44 exact identity: the tap names ONE
        // waiting job — owner + URL + category +
        // options + gate + Wi-Fi flag + origin/manual
        // ask must still match the slot, claimed by
        // CAS. Any mismatch (cancelled, replaced,
        // auto-started, another category/options copy)
        // is a full no-op: nothing Idled, no mixed
        // category/options job started, no drain.
        if (!WaitingSlot.claimForStartJob(_state, OWNER, job)) {
            return
        }
        if (WifiOnlyGate.isSharedAudioUrl(job.url)) {
            // Instagram/web link held by the Wi-Fi gate
            // (v2.97): the YouTube path would reject it.
            downloadSharedAudio(
                job.url,
                WifiOnlyGate.sharedSourceLabel(job.url),
                job.category,
                ignoreWifiGate = true,
                options = job.options,
                ignoreBudgetGate = true,
                ignoreScheduleGate = true,
                explicitGateOverride = true,
                wifiOnly = job.wifiOnly,
                aiOrigin = job.aiOrigin,
                manualAsk = true,
                heldLabel = job.heldLabel,
            )
        } else {
            download(
                job.url,
                ignoreWifiGate = true,
                category = job.category,
                options = job.options,
                ignoreBudgetGate = true,
                // Manual override: the explicit tap beats the
                // scheduler window, quiet hours and conditions.
                ignoreScheduleGate = true,
                explicitGateOverride = true,
                wifiOnly = job.wifiOnly,
                aiOrigin = job.aiOrigin,
                manualAsk = true,
                heldLabel = job.heldLabel,
            )
        }
        // Overflow links behind this job (v3.44): if every
        // gate is open now they start too; while a gate
        // still waits they stay saved, exactly as before.
        drainHeldLinks()
    }

    private val wifiWatcherLock = Any()
    private var wifiWatcherRegistered = false
    private var wifiWatcherCallback:
        android.net.ConnectivityManager.NetworkCallback? = null

    /**
     * Wi-Fi waiting (v2.49): a job held by the Wi-Fi Only gate
     * starts by itself once an unmetered connection appears (or
     * the gate is turned off), instead of sitting in QueuedForWifi
     * forever until the user happens to tap Download Now Anyway.
     * The callback is registered once for the process and only
     * ever acts while the state is QueuedForWifi; the state is
     * claimed (reset to Idle) before starting so two network
     * events can never enqueue the same link twice. The waiting
     * job is also persisted (see MusicApp), so after process
     * death it restores through the same gate.
     */
    /**
     * Extra actions to run on every network change (TikTok /
     * Facebook budget-waiting jobs, v2.67). Each engine registers
     * once, guarded by its own flag; actions only ever act while
     * their engine is actually waiting.
     */
    private val networkWatchers = mutableListOf<() -> Unit>()

    fun watchForNetworkChange(action: () -> Unit) {
        synchronized(networkWatchers) { networkWatchers.add(action) }
        watchForUnmeteredNetwork()
    }

    private fun watchForUnmeteredNetwork() {
        // v4.00: claim + register atomically and retain the
        // callback. Two engines racing here used to register
        // duplicate process-lifetime callbacks.
        synchronized(wifiWatcherLock) {
            if (wifiWatcherRegistered) return
            val manager = try {
                context.getSystemService(
                    android.net.ConnectivityManager::class.java,
                )
            } catch (_: Exception) {
                null
            } ?: return
            val callback =
                object : android.net.ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: android.net.Network) {
                        onNetworkChanged()
                    }

                    // v4.39: Wi-Fi loss is the active-park
                    // trigger; without onLost a drop to
                    // no-network never reached the watcher.
                    override fun onLost(network: android.net.Network) {
                        onNetworkChanged()
                    }

                    override fun onCapabilitiesChanged(
                        network: android.net.Network,
                        capabilities: android.net.NetworkCapabilities,
                    ) {
                        onNetworkChanged()
                    }
                }
            try {
                manager.registerDefaultNetworkCallback(callback)
                wifiWatcherCallback = callback
                wifiWatcherRegistered = true
            } catch (_: Exception) {
                // No watcher: the queue screen still offers
                // Download Now Anyway, and the job stays saved
                // for restore. A later call may retry.
                wifiWatcherCallback = null
                wifiWatcherRegistered = false
            }
        }
    }

    private fun onNetworkChanged() {
        // v4.39: arm/disarm the active Wi-Fi park
        // confirm window on every network change.
        onNetworkTruthChanged()
        maybeStartWifiWaiting()
        val actions = synchronized(networkWatchers) {
            networkWatchers.toList()
        }
        actions.forEach { runCatching { it() } }
    }

    /**
     * Scheduler wake (v2.74): re-check every held job against
     * the window/quiet/Wi-Fi/charging rules and the older gates.
     * Safe to call any time; it only acts on a waiting state.
     */
    fun onScheduleWake() {
        // v4.39: a wake (incl. Wi-Fi Only just turned
        // on) also re-checks the active park; schedule
        // closings themselves never park a running job.
        onNetworkTruthChanged()
        maybeStartWifiWaiting()
    }

    private fun maybeStartWifiWaiting() {
        // A job held by the Wi-Fi gate or the budget gate starts
        // by itself once both gates allow it (unmetered Wi-Fi with
        // Wi-Fi-unlimited on releases both at once).
        // v4.42 exact-state CAS: every transition and
        // the final start claim below act only on THIS
        // captured waiting job. A cancel or a newer
        // waiting job in between wins — the stale caller
        // neither resurrects the old job nor Idles the
        // newer one to start the old URL.
        val captured = _state.value
        val waitingUrl: String
        val waitingCategory: ContentCategory?
        val waitingOptions: String?
        val waitingWifiOnly: Boolean
        val waitingOrigin: AiJobOrigin?
        val waitingManualAsk: Boolean
        val waitingRetryCount: Int
        val waitingHeldLabel: String?
        when (val s = captured) {
            is DownloadState.QueuedForWifi -> {
                waitingUrl = s.url
                waitingCategory = s.category
                waitingOptions = s.options
                waitingWifiOnly = s.wifiOnly
                waitingOrigin = s.aiOrigin
                waitingManualAsk = s.manualAsk
                waitingRetryCount = s.retryCount
                waitingHeldLabel = s.heldLabel
            }
            is DownloadState.QueuedForBudget -> {
                waitingUrl = s.url
                waitingCategory = s.category
                waitingOptions = s.options
                waitingWifiOnly = s.wifiOnly
                waitingOrigin = s.aiOrigin
                waitingManualAsk = s.manualAsk
                waitingRetryCount = s.retryCount
                waitingHeldLabel = s.heldLabel
            }
            is DownloadState.QueuedForSchedule -> {
                waitingUrl = s.url
                waitingCategory = s.category
                waitingOptions = s.options
                waitingWifiOnly = s.wifiOnly
                waitingOrigin = s.aiOrigin
                waitingManualAsk = s.manualAsk
                waitingRetryCount = s.retryCount
                waitingHeldLabel = s.heldLabel
            }
            else -> {
                // No job in the waiting slot, but overflow links
                // may be saved (v2.95) — release them if every
                // gate is open now.
                drainHeldLinks()
                return
            }
        }
        // Scheduler (v2.74): no held job starts while the
        // window/quiet/Wi-Fi/charging rules say wait — including
        // a Wi-Fi/budget-held job whose window closed while it
        // waited. It becomes schedule-held, category unchanged,
        // and the card shows the real reason.
        val schedule = scheduleStatus(ScheduleKind.SONG)
        if (schedule.decision == ScheduleDecision.WAIT) {
            WaitingSlot.transition(
                _state, captured,
                DownloadState.QueuedForSchedule(
                    waitingUrl, waitingCategory,
                    schedule.reason
                        ?: ScheduleWaitReason.OUTSIDE_WINDOW,
                    waitingOptions, waitingWifiOnly,
                    waitingOrigin, waitingManualAsk, waitingRetryCount,
                    heldLabel = waitingHeldLabel,
                ),
            )
            runCatching { DownloadScheduleWork.sync(context) }
            return
        }
        // v4.40: the job's own AI Wi-Fi flag holds
        // the release exactly like the global rule.
        if ((settings.wifiOnlyDownloads || waitingWifiOnly) &&
            isMeteredConnection()
        ) {
            return
        }
        if (budgetStatus().decision == BudgetDecision.PAUSE) {
            // Wi-Fi arrived but the budget still pauses (Wi-Fi-
            // unlimited off): show the real reason it is waiting.
            if (captured is DownloadState.QueuedForWifi) {
                WaitingSlot.transition(
                    _state, captured,
                    DownloadState.QueuedForBudget(
                        waitingUrl, waitingCategory,
                        waitingOptions, waitingWifiOnly,
                        waitingOrigin, waitingManualAsk, waitingRetryCount,
                        heldLabel = waitingHeldLabel,
                    ),
                )
            }
            return
        }
        // Claim the exact captured job for starting:
        // only the caller that still owns that state
        // may start it. A cancelled/replaced job fails
        // the CAS and this stale caller starts nothing.
        if (!WaitingSlot.claimForStart(_state, captured)) {
            return
        }
        run {
            if (WifiOnlyGate.isSharedAudioUrl(waitingUrl)) {
                // Instagram/web Wi-Fi-held link (v2.97) starts
                // through the shared-audio path, not YouTube.
                downloadSharedAudio(
                    waitingUrl,
                    WifiOnlyGate.sharedSourceLabel(waitingUrl),
                    waitingCategory,
                    ignoreWifiGate = true,
                    options = waitingOptions,
                    ignoreBudgetGate = true,
                    ignoreScheduleGate = true,
                    wifiOnly = waitingWifiOnly,
                    aiOrigin = waitingOrigin,
                    manualAsk = waitingManualAsk,
                    retryCount = waitingRetryCount,
                    heldLabel = waitingHeldLabel,
                )
            } else download(
                waitingUrl,
                ignoreWifiGate = true,
                category = waitingCategory,
                options = waitingOptions,
                wifiOnly = waitingWifiOnly,
                aiOrigin = waitingOrigin,
                manualAsk = waitingManualAsk,
                retryCount = waitingRetryCount,
                heldLabel = waitingHeldLabel,
                // Already checked above: not PAUSE. Skipping the
                // gate here also avoids a warning toast for a
                // download the user did not just tap.
                ignoreBudgetGate = true,
                // Scheduler rules were checked above too (for a
                // schedule-held job); Wi-Fi/budget-held jobs keep
                // their old release behaviour.
                ignoreScheduleGate = true,
            )
        }
        // The waiting slot is free and gates are open: release
        // any overflow links saved behind this job (v2.95).
        drainHeldLinks()
    }

    /**
     * Submit saved overflow links (v2.95), per job
     * (v4.45): gates open submits all; a closed gate
     * keeps every link saved except a live explicit
     * grant, which submits with its grant carried.
     * The network watcher / gate wakes call back here.
     */
    private fun drainHeldLinks() {
        // Engine not ready (v3.44): links stay saved. Taking
        // them out and submitting into a dead engine used to
        // lose every overflow link on that wake.
        if (!_engineReady.value) return
        // v4.45 Core 4: no blanket early-return. Gate
        // truth is read once, then EACH held link
        // decides alone (GateWakePolicy): a live
        // explicit grant submits with its grant even
        // while a gate is closed; a link without one
        // (expired grant included) keeps its saved
        // line, and links behind it still drain.
        val gatesOpen =
            scheduleStatus(ScheduleKind.SONG).decision !=
                ScheduleDecision.WAIT &&
                !(settings.wifiOnlyDownloads &&
                    isMeteredConnection()) &&
                budgetStatus().decision !=
                    BudgetDecision.PAUSE
        val metered = isMeteredConnection()
        // v4.33 one-by-one, never clear-then-submit: the
        // old take-all cleared every saved line up front,
        // so an exception mid-drain lost the links not
        // yet submitted, and saving ALREADY_QUEUED back
        // resurrected a job after the user cancelled its
        // live copy. Now each link is submitted while
        // its saved line still exists, and only that
        // line is removed when the outcome says the job
        // is live/owned (heldDrainAction). A refused or
        // held-again link simply keeps its line — no
        // save-back copy is ever written, so no duplicate
        // can appear either.
        val mine = DownloadQueueUx
            .decodePending(settings.heldDownloads)
            .filter { it.owner == OWNER }
        for (held in mine) {
            // v4.32: drain never GRANTS a bypass; it
            // only carries a still-live explicit grant
            // the held job already had.
            val carryGrant = DownloadQueueUx
                .effectiveGateOverride(
                    held, System.currentTimeMillis(),
                )
            if (GateWakePolicy.heldDrainDecision(
                    gatesOpen = gatesOpen,
                    carryGrant = carryGrant,
                    wifiOnly = held.wifiOnly,
                    metered = metered,
                    retryAtMs = held.retryAtMs,
                    nowMs = System.currentTimeMillis(),
                ) == GateWakePolicy.HeldDrainDecision
                    .SKIP_KEEP
            ) {
                continue
            }
            // Gates already checked open above: ignore
            // flags avoid a warning toast for a job the
            // user did not just tap. Behind a closed
            // gate only the live grant submits, and it
            // re-checks through download() itself —
            // the grant, not this drain, is the bypass.
            val ignoreGates = gatesOpen
            val outcome = try {
                if (WifiOnlyGate.isSharedAudioUrl(held.url)) {
                    downloadSharedAudio(
                        held.url,
                        WifiOnlyGate.sharedSourceLabel(held.url),
                        held.category,
                        ignoreWifiGate = ignoreGates,
                        options = held.options,
                        ignoreBudgetGate = ignoreGates,
                        ignoreScheduleGate = ignoreGates,
                        explicitGateOverride = carryGrant,
                        gateOverrideAtMs = held.gateOverrideAtMs,
                        wifiOnly = held.wifiOnly,
                        aiOrigin = held.aiOrigin,
                        manualAsk = held.manualAsk,
                        retryCount = held.retryCount,
                        heldLabel = held.heldLabel,
                    )
                } else {
                    download(
                        held.url,
                        ignoreWifiGate = ignoreGates,
                        category = held.category,
                        options = held.options,
                        ignoreBudgetGate = ignoreGates,
                        ignoreScheduleGate = ignoreGates,
                        explicitGateOverride = carryGrant,
                        gateOverrideAtMs = held.gateOverrideAtMs,
                        wifiOnly = held.wifiOnly,
                        aiOrigin = held.aiOrigin,
                        manualAsk = held.manualAsk,
                        retryCount = held.retryCount,
                        heldLabel = held.heldLabel,
                    )
                }
            } catch (e: Exception) {
                // This link and every link behind it keep
                // their saved lines for the next wake;
                // links already submitted stay submitted.
                return
            }
            if (DownloadQueueUx.heldDrainAction(outcome) ==
                DownloadQueueUx.HeldDrainAction.REMOVE_HELD
            ) {
                // Only this pair's line goes. If removal
                // itself fails, the line stays and the
                // next drain sees ALREADY_QUEUED and
                // removes it then — never a duplicate job.
                runCatching {
                    removeHeldLink(held, spendMark = false)
                }
            }
        }
    }

    private fun isMeteredConnection(): Boolean = try {
        val manager = context.getSystemService(
            android.net.ConnectivityManager::class.java,
        )
        // Fail closed (v3.81/v4.20): unknown, offline or
        // captive-portal state must never start a Wi-Fi-only
        // download — it holds and wakes on real internet.
        val caps = manager?.activeNetwork?.let {
            manager.getNetworkCapabilities(it)
        }
        val validated = caps?.hasCapability(
            android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET,
        ) == true && caps.hasCapability(
            android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED,
        )
        WifiOnlyGate.meteredOrUnknown(
            validated,
            manager?.isActiveNetworkMetered ?: true,
        )
    } catch (_: Exception) {
        true
    }

    /**
     * Enqueue past the duplicate check only (v4.41).
     * This path mints NO gate grant by itself: retry
     * and the duplicate dialog pass only a grant the
     * job already held (live-checked at start), and
     * the job's own Wi-Fi flag rides along. The
     * warned Download Now Anyway / Start Now taps
     * keep their explicit grant exactly as before.
     */
    fun downloadAnyway(
        url: String,
        category: ContentCategory? = null,
        options: String? = null,
        gateOverride: Boolean = false,
        gateOverrideAtMs: Long = 0L,
        wifiOnly: Boolean = false,
        // v4.43: origin rides retry/duplicate taps;
        // the tap itself is a manual ask.
        aiOrigin: AiJobOrigin? = null,
        manualAsk: Boolean = true,
        // v4.57: known title rides retry/duplicate.
        heldLabel: String? = null,
    ) {
        // v4.02/v4.44: never Idle over a live or
        // gate-waiting job — the queue reads Idle as
        // that job cancelled and sweeps its .part, and
        // a waiting job would be deleted. The enqueue
        // below spills/claims the waiting job exactly.
        WaitingSlot.publishUnlessOccupied(
            _state, { DownloadQueue.isBusy(OWNER) },
            DownloadState.Idle,
        )
        val snapshot = QueueDownloadOptions.decodeSnapshot(options)
            ?.takeIf {
                it.source == QueueDownloadOptions.Source.YOUTUBE
            }
            ?: QueueDownloadOptions.snapshot(
                QueueDownloadOptions.Source.YOUTUBE,
                submitQuality(category),
            )
        enqueueDownload(
            url, category, snapshot,
            gateOverride = gateOverride,
            gateOverrideAtMs = gateOverrideAtMs,
            wifiOnly = wifiOnly,
            aiOrigin = aiOrigin,
            manualAsk = manualAsk,
            heldLabel = heldLabel,
        )
    }

    private fun enqueueDownload(
        url: String,
        category: ContentCategory?,
        snapshot: QueueDownloadOptions.Snapshot,
        gateOverride: Boolean = false,
        gateOverrideAtMs: Long = 0L,
        manual: Boolean = true,
        wifiOnly: Boolean = false,
        aiOrigin: AiJobOrigin? = null,
        manualAsk: Boolean = false,
        retryCount: Int = 0,
        // v4.45: restored backoff fire time; future =
        // queue retry-waiting, gates re-check at start.
        retryAtMs: Long = 0L,
        // v4.57: known title, display state only.
        heldLabel: String? = null,
    ): ShareDownloadOutcome {
        val cleanHeldLabel = HeldJobLabel.clean(heldLabel)
        // v4.44: the whole submit runs under the slot
        // lock. A different gate-waiting job spills to
        // the held store exact (gate stamp / category /
        // options / wifiOnly / aiOrigin / manualAsk)
        // BEFORE this second job publishes a placeholder
        // or queues — its start can then never overwrite
        // the waiting job. The same pair ungated is that
        // waiting job itself starting: claimed exactly,
        // stricter flags merged into the queued task, no
        // held duplicate. Spill refused (held full) =
        // this enqueue does not proceed over the waiting
        // job; nothing is deleted either way.
        val added = WaitingSlot.withSlotLock {
            val prep = WaitingSlot.prepareEnqueue(
                _state, OWNER, url, category,
                snapshot.encode(),
            ) { spillWaitingJob(it) }
            if (prep is WaitingSlot.PrepareResult.Refused) {
                return@withSlotLock null
            }
            val samePair =
                (prep as WaitingSlot.PrepareResult.Ready)
                    .samePair
            val effWifiOnly = wifiOnly ||
                (samePair?.wifiOnly == true)
            val effAiOrigin = aiOrigin ?: samePair?.aiOrigin
            val effManualAsk = manualAsk ||
                (samePair?.manualAsk == true)
            // v4.57: first known title wins — this
            // submit's, else the waiting copy's.
            val effHeldLabel = cleanHeldLabel
                ?: samePair?.heldLabel
            // v4.02: exact duplicate must not overwrite
            // the live job's progress with a placeholder.
            if (DownloadQueue.isQueued(
                    OWNER, url, category, snapshot.encode(),
                )
            ) {
                if (gateOverride) {
                    DownloadQueue.upgradeGateOverride(
                        OWNER, url, category,
                        snapshot.encode(),
                        gateOverrideAtMs.takeIf { it > 0L }
                            ?: System.currentTimeMillis(),
                    )
                }
                if (effWifiOnly) {
                    DownloadQueue.markWifiOnly(
                        OWNER, url, category,
                        snapshot.encode(),
                    )
                }
                if (effAiOrigin != null) {
                    DownloadQueue.markAiOrigin(
                        OWNER, url, category,
                        snapshot.encode(), effAiOrigin,
                    )
                }
                if (effManualAsk) {
                    DownloadQueue.markManualAsk(
                        OWNER, url, category,
                        snapshot.encode(),
                    )
                }
                if (effHeldLabel != null) {
                    DownloadQueue.markHeldLabel(
                        OWNER, url, category,
                        snapshot.encode(), effHeldLabel,
                    )
                }
                return@withSlotLock false
            }
            // v4.31: usage tracker resets at job START
            // (beginDownload), not submit. v4.12: the
            // queued placeholder must not overwrite a
            // live job's progress on the shared flow.
            if (DownloadQueueGuard
                    .queuedPlaceholderMayPublish(
                        DownloadQueue.isBusy(OWNER),
                    )
            ) {
                _state.value = DownloadState.Downloading(
                    title = context.getString(
                        R.string.download_queued_title,
                    ),
                    percent = -1f,
                    downloadedBytes = 0L,
                    status = context.getString(
                        R.string.download_queued_status,
                    ),
                    videoId = youtubeVideoIdFromUrl(url),
                )
            }
            DownloadQueue.enqueue(
                context,
                DownloadQueue.Task(
                    owner = OWNER,
                    label = "YouTube download",
                    state = _state,
                    cleanupDirs = downloadDirs(),
                    start = { task ->
                        // v4.34: gate recheck before any
                        // network work; the grant is read
                        // live from the task, not captured
                        // at submit.
                        gateGuardOrThrow(task)
                        beginDownload(
                            url, category, snapshot, task,
                        )
                    },
                    gateCheck = { task ->
                        gateBlockNow(task.wifiOnly)
                    },
                    onGateBlocked = { task, block ->
                        parkYoutubeGateBlocked(task, block)
                    },
                    cancelActive = { cancelActiveDownload() },
                    parkActiveForWifi = { task ->
                        parkActiveDownloadForWifi(task)
                    },
                    onRemovedFromQueue = {
                        // Queued-cancel isolation (v2.96)
                        // + v4.44: reset only while no
                        // other job runs/queues and no
                        // gate-waiting job owns the slot.
                        WaitingSlot.publishUnlessOccupied(
                            _state,
                            { DownloadQueue.isBusy(OWNER) },
                            DownloadState.Idle,
                        )
                    },
                    url = url,
                    category = category,
                    options = snapshot.encode(),
                    gateOverride = gateOverride,
                    gateOverrideAtMs = if (gateOverride) {
                        gateOverrideAtMs.takeIf { it > 0L }
                            ?: System.currentTimeMillis()
                    } else {
                        0L
                    },
                    wifiOnly = effWifiOnly,
                    aiOrigin = effAiOrigin,
                    manualAsk = effManualAsk,
                    retryCount = maxOf(
                        retryCount,
                        samePair?.retryCount ?: 0,
                    ),
                    retryAtMs = retryAtMs,
                    heldLabel = effHeldLabel,
                ),
            )
        } ?: return ShareDownloadOutcome.HELD_REFUSED_FULL
        if (added && manual) warnLowStorageIfNeeded()
        if (added) warnMobileDataIfNeeded(manual, wifiOnly)
        return if (added) {
            ShareDownloadOutcome.QUEUED
        } else {
            ShareDownloadOutcome.ALREADY_QUEUED
        }
    }

    /** Result of one downloaded podcast episode. */
    data class PodcastDownloadResult(
        val file: File,
        val title: String,
        val show: String,
        val durationMs: Long,
    )

    /**
     * Download one podcast episode into [podcastDir] only. This is
     * NOT the library path: no Song row, no category, no MediaStore
     * publish, no Songs/Naat/Qawwali folder. The caller
     * (PodcastDownloadManager, foreground-service backed since
     * v2.62) owns the episode queue and runs one episode at a
     * time; this engine call is a single episode.
     * Callbacks run on the main scope.
     */
    fun downloadPodcastEpisode(
        url: String,
        onProgress: (percent: Float, bytes: Long) -> Unit,
        onDone: (PodcastDownloadResult) -> Unit,
        onError: (String) -> Unit,
    ) {
        if (!_engineReady.value) {
            onError(engineNotReadyMessage())
            return
        }
        // v4.43: a sensitive non-canonical episode URL
        // never reaches the extractor (the manager
        // passes canonical watch?v=id only).
        if (SensitiveLinkPolicy
                .hasCredentialsOrSensitiveParams(url)
        ) {
            onError(
                context.getString(R.string.err_sensitive_link),
            )
            return
        }
        // v4.00: podcast episodes get the same measured
        // storage floor as songs. Unknown space never
        // blocks; a truly full phone fails before network
        // work and the episode stays retryable.
        SaveFolderPolicy.ensureDirectory(podcastDir)
        if (SaveFolderPolicy.isStorageFull(
                SaveFolderPolicy.freeBytesIn(context, podcastDir),
            )
        ) {
            _podcastDownloadState.value = DownloadState.Error(
                context.getString(R.string.err_download_storage),
            )
            onError(context.getString(R.string.err_download_storage))
            return
        }
        val gen = ++podcastGeneration
        _podcastDownloadState.value = DownloadState.FetchingInfo(url)
        podcastActiveJob = scope.launch {
            try {
                // Same selector on info and download (v3.47):
                // no -f meant yt-dlp's default video+audio
                // selector, which fails on SABR sessions.
                val info = fetchInfo(
                    applyCookies(
                        YoutubeDLRequest(url)
                            .addOption("--no-playlist")
                            .addOption(
                                "-f",
                                DownloadFormatPolicy.selector(
                                    native = false,
                                    format = settings.audioFormat,
                                ),
                            ),
                        url,
                    ),
                )
                val videoId = info.id?.takeIf { it.isNotBlank() }?.let { SafeIdToken.of(it) }
                    ?: throw DownloadFailure(
                        context.getString(R.string.err_video_unreadable),
                        null,
                    )
                val title = info.fulltitle ?: info.title ?: "Podcast"
                val format = settings.audioFormat
                // v4.53 Core 3: episode estimate
                // preflight in the podcast folder
                // itself (no library rescue — episodes
                // never land in a category folder).
                // M4A best / unknown duration skip.
                // The DownloadFailure lands in the
                // shared catch below: Error state +
                // onError, episode stays retryable.
                storageEstimateOrThrow(
                    durationSec = info.duration.toLong(),
                    bitrateKbps = SaveFolderPolicy
                        .bitrateKbps(qualityBitrate()),
                    identity = DownloadIntegrity
                        .OutputIdentity.prefix(
                            PodcastEpisodePlanner
                                .PODCAST_FILE_PREFIX +
                                videoId,
                        ),
                    dir = podcastDir,
                    allowRescue = false,
                )
                val request = applyDataSaverSpeedLimit(
                    YoutubeDLRequest(url)
                        .addOption("--no-playlist")
                        .addOption(
                            "-f",
                            DownloadFormatPolicy.selector(
                                native = false, format = format,
                            ),
                        )
                        .addOption("-x")
                        // Resume a kept .part instead of restarting.
                        .addOption("--continue")
                        .addOption("--audio-format", format)
                        .addOption("--audio-quality", qualityBitrate())
                        .addOption(
                            "-o",
                            File(
                                podcastDir,
                                PodcastEpisodePlanner.PODCAST_FILE_PREFIX +
                                    "$videoId.%(ext)s",
                            ).absolutePath,
                        ),
                    // The episode is not in DownloadQueue; count it
                    // so the global cap share stays honest.
                    extraActive = 1,
                )
                applyCookies(request, url)
                // v4.50 Core 2: seed from this episode's
                // kept .part so the first tick counts
                // only beyond it (fresh counts whole).
                seedUsageTracker(
                    PODCAST_OWNER,
                    listOf(podcastDir),
                    DownloadIntegrity.OutputIdentity.prefix(
                        PodcastEpisodePlanner
                            .PODCAST_FILE_PREFIX + videoId,
                    ),
                )
                val (exitCode, rawError) = runDownload(
                    request, title, gen,
                    targetState = _podcastDownloadState,
                    isCurrent = { gen == podcastGeneration },
                    onJob = { podcastJob = it },
                    onProgress = onProgress,
                    usageOwner = PODCAST_OWNER,
                )
                if (exitCode != 0) {
                    throw DownloadFailure(
                        friendlyErrorMessage(rawError), rawError,
                    )
                }
                val prefix = PodcastEpisodePlanner.PODCAST_FILE_PREFIX +
                    videoId
                val audioFile = podcastDir.listFiles()
                    ?.filter {
                        it.nameWithoutExtension == prefix &&
                            it.extension.lowercase() in AUDIO_EXTENSIONS
                    }
                    ?.maxWithOrNull(
                        compareBy<File> { it.lastModified() }
                            .thenBy {
                                it.extension.equals(
                                    format, ignoreCase = true,
                                )
                            },
                    )
                    ?: throw DownloadFailure(
                        context.getString(R.string.err_file_missing_song),
                        "podcast integrity=MISSING videoId=$videoId",
                    )
                val integrity = withContext(Dispatchers.IO) {
                    DownloadIntegrity.verify(
                        audioFile,
                        expectedDurationSec = info.duration.toLong(),
                        isVideo = false,
                    )
                }
                if (!integrity.ok) {
                    withContext(Dispatchers.IO) {
                        DownloadIntegrity.quarantine(audioFile)
                    }
                    throw DownloadFailure(
                        context.getString(
                            integrity.userMessageRes(isVideo = false),
                        ),
                        integrity.details(),
                    )
                }
                if (gen != podcastGeneration) {
                    throw CancellationException()
                }
                flushUsage(PODCAST_OWNER, audioFile.length())
                _podcastDownloadState.value = DownloadState.Done(title)
                onDone(
                    PodcastDownloadResult(
                        file = audioFile,
                        title = MetadataCleaner.cleanTitle(title),
                        show = info.uploader?.trim().orEmpty(),
                        durationMs = info.duration.toLong()
                            .takeIf { it > 0L }
                            ?.times(1000L)
                            ?: (integrity.durationSec * 1000L),
                    ),
                )
            } catch (_: CancellationException) {
                // cancelPodcastDownload already reset the state.
                // v4.41: buffered measured usage still
                // lands in the ledger (exactly once).
                flushUsageAccumulator()
            } catch (e: DownloadFailure) {
                flushUsageAccumulator()
                if (gen == podcastGeneration) {
                    _podcastDownloadState.value = e.toErrorState()
                    onError(
                        e.message ?: context.getString(
                            R.string.err_download_generic,
                        ),
                    )
                }
            } catch (e: Throwable) {
                flushUsageAccumulator()
                // v4.24: Error too — terminal, never stuck.
                if (gen == podcastGeneration) {
                    val message = friendlyError(e)
                    _podcastDownloadState.value =
                        DownloadState.Error(
                            message,
                            SecretScrub.scrub(
                                e.message.orEmpty(),
                            ),
                        )
                    onError(message)
                }
            }
        }
    }

    /** Cancel the episode download in flight; partials stay for resume. */
    fun cancelPodcastDownload() {
        // v4.41: cancel/stall keep the partial AND
        // flush buffered measured usage now, not at
        // some later job's reset.
        flushUsageAccumulator()
        podcastGeneration++
        podcastActiveJob?.cancel()
        podcastActiveJob = null
        podcastJob?.cancel()
        podcastJob = null
        _podcastDownloadState.value = DownloadState.Idle
    }

    /**
     * Share-to-download for links that are not YouTube — Instagram
     * reels/posts and generic web media links from a browser. Same
     * queue, same foreground service, same library: yt-dlp extracts
     * the best audio in the saved format and the song lands in the
     * Library like a YouTube download. The library id is prefixed
     * ("ig-…", "web-…") so it can never collide with a YouTube id or
     * another site's id. A link yt-dlp cannot read fails with the
     * usual plain-language error, never a crash.
     */
    fun downloadSharedAudio(
        url: String,
        sourceLabel: String,
        category: ContentCategory? = null,
        ignoreWifiGate: Boolean = false,
        options: String? = null,
        ignoreBudgetGate: Boolean = false,
        ignoreScheduleGate: Boolean = false,
        explicitGateOverride: Boolean = false,
        gateOverrideAtMs: Long = 0L,
        // v4.35: manual tap earns the low-storage warning.
        manual: Boolean = true,
        // v4.40: per-job Wi-Fi-only (held restore).
        wifiOnly: Boolean = false,
        // v4.44: origin/manual ask ride shared jobs
        // exactly like YouTube jobs (waiting/held/queue).
        aiOrigin: AiJobOrigin? = null,
        manualAsk: Boolean = false,
        retryCount: Int = 0,
        // v4.45: restored backoff fire time; future =
        // queue retry-waiting, gates re-check at start.
        retryAtMs: Long = 0L,
        // v4.57: known title, display state only.
        heldLabel: String? = null,
    ): ShareDownloadOutcome {
        val cleanHeldLabel = HeldJobLabel.clean(heldLabel)
        val grantAtMs = if (explicitGateOverride) {
            gateOverrideAtMs.takeIf { it > 0L }
                ?: System.currentTimeMillis()
        } else {
            0L
        }
        // v4.45: a backoff still running skips the
        // submit-time gate holds and duplicate check;
        // the queue holds it retry-waiting and every
        // gate re-checks at start time. Never a bypass:
        // nothing starts before the timer + gates pass.
        val backoffRestore =
            retryAtMs > System.currentTimeMillis()
        // v3.99 belt-and-braces: a private/local link never
        // reaches yt-dlp, whichever path handed it here.
        if (PrivateHostGuard.isPrivateOrLocalUrl(url)) {
            return ShareDownloadOutcome.NOT_STARTED
        }
        // v4.42: same sensitive-link policy on the
        // shared-audio path — never queued or saved.
        // v4.44: Error never over a waiting job.
        if (SensitiveLinkPolicy
                .hasCredentialsOrSensitiveParams(url)
        ) {
            WaitingSlot.publishUnlessOccupied(
                _state, { DownloadQueue.isBusy(OWNER) },
                DownloadState.Error(
                    context.getString(R.string.err_sensitive_link),
                ),
            )
            return ShareDownloadOutcome.NOT_STARTED
        }
        val snapshot = QueueDownloadOptions.decodeSnapshot(options)
            ?.takeIf {
                it.source == QueueDownloadOptions.Source.SHARED
            }
            ?: QueueDownloadOptions.snapshot(
                QueueDownloadOptions.Source.SHARED,
                submitQuality(category),
            )
        val encodedOptions = snapshot.encode()
        if (!_engineReady.value) {
            WaitingSlot.publishUnlessOccupied(
                _state, { DownloadQueue.isBusy(OWNER) },
                DownloadState.Error(engineNotReadyMessage()),
            )
            return ShareDownloadOutcome.NOT_STARTED
        }
        // Already queued exact pair: merge stricter
        // flags in place, never a waiting/held duplicate
        // (v4.44: this check stays before the gates).
        if (DownloadQueue.isQueued(
                OWNER, url, category, encodedOptions,
            )
        ) {
            if (explicitGateOverride) {
                DownloadQueue.upgradeGateOverride(
                    OWNER, url, category, encodedOptions,
                    grantAtMs,
                )
            }
            if (wifiOnly) {
                DownloadQueue.markWifiOnly(
                    OWNER, url, category, encodedOptions,
                )
            }
            if (aiOrigin != null) {
                DownloadQueue.markAiOrigin(
                    OWNER, url, category, encodedOptions,
                    aiOrigin,
                )
            }
            if (manualAsk) {
                DownloadQueue.markManualAsk(
                    OWNER, url, category, encodedOptions,
                )
            }
            if (retryCount > 0) {
                DownloadQueue.markRetryCount(
                    OWNER, url, category, encodedOptions,
                    retryCount,
                )
            }
            // v4.57: a Search re-submit names the
            // live copy; first known title wins.
            if (cleanHeldLabel != null) {
                DownloadQueue.markHeldLabel(
                    OWNER, url, category, encodedOptions,
                    cleanHeldLabel,
                )
            }
            return ShareDownloadOutcome.ALREADY_QUEUED
        }
        // Schedule gate (v3.94): shared links obey the same
        // window/quiet rules as YouTube links; held, never
        // dropped, release routes back here by URL.
        val schedule = scheduleStatus(ScheduleKind.SONG)
        if (!backoffRestore && !ignoreScheduleGate &&
            !explicitGateOverride &&
            schedule.decision == ScheduleDecision.WAIT) {
            val held = WaitingSlot.claim(
                _state,
                DownloadState.QueuedForSchedule(
                    url, category,
                    schedule.reason
                        ?: ScheduleWaitReason.OUTSIDE_WINDOW,
                    encodedOptions, wifiOnly,
                    aiOrigin, manualAsk, retryCount,
                    heldLabel = cleanHeldLabel,
                ),
                busy = { DownloadQueue.isBusy(OWNER) },
                url = url,
                category = category,
                options = encodedOptions,
            )
            var heldOutcome =
                ShareDownloadOutcome.HELD_SAVED
            if (!held) {
                heldOutcome = saveHeldLink(OWNER, url, category, encodedOptions, heldGate = DownloadQueueUx.HeldGate.SCHEDULE, wifiOnly = wifiOnly, aiOrigin = aiOrigin, manualAsk = manualAsk, retryCount = retryCount, heldLabel = cleanHeldLabel).outcome
            }
            watchForUnmeteredNetwork()
            runCatching { DownloadScheduleWork.sync(context) }
            return if (held) {
                ShareDownloadOutcome.WAITING_SCHEDULE
            } else {
                heldOutcome
            }
        }
        // Wi-Fi Only (v2.97): Instagram/web links hold
        // exactly like a YouTube link; overflow behind
        // another held/running job is saved (v2.95).
        if (WifiOnlyGate.shouldHold(
                wifiOnlyEnabled = settings.wifiOnlyDownloads ||
                    wifiOnly,
                metered = isMeteredConnection(),
                ignoreGate = ignoreWifiGate ||
                    explicitGateOverride || backoffRestore,
            )
        ) {
            val held = WaitingSlot.claim(
                _state,
                DownloadState.QueuedForWifi(
                    url, category, encodedOptions, wifiOnly,
                    aiOrigin, manualAsk, retryCount,
                    heldLabel = cleanHeldLabel,
                ),
                busy = { DownloadQueue.isBusy(OWNER) },
                url = url,
                category = category,
                options = encodedOptions,
            )
            var heldOutcome =
                ShareDownloadOutcome.HELD_SAVED
            if (!held) {
                heldOutcome = saveHeldLink(OWNER, url, category, encodedOptions, heldGate = DownloadQueueUx.HeldGate.WIFI, wifiOnly = wifiOnly, aiOrigin = aiOrigin, manualAsk = manualAsk, retryCount = retryCount, heldLabel = cleanHeldLabel).outcome
            }
            watchForUnmeteredNetwork()
            return if (held) {
                ShareDownloadOutcome.WAITING_WIFI
            } else {
                heldOutcome
            }
        }
        // Data saver budget pause (v3.94): held like
        // every other gate.
        if (!backoffRestore && !ignoreBudgetGate &&
            !explicitGateOverride &&
            budgetDecisionOrWarn() == BudgetDecision.PAUSE) {
            val held = WaitingSlot.claim(
                _state,
                DownloadState.QueuedForBudget(
                    url, category, encodedOptions, wifiOnly,
                    aiOrigin, manualAsk, retryCount,
                    heldLabel = cleanHeldLabel,
                ),
                busy = { DownloadQueue.isBusy(OWNER) },
                url = url,
                category = category,
                options = encodedOptions,
            )
            var heldOutcome =
                ShareDownloadOutcome.HELD_SAVED
            if (!held) {
                heldOutcome = saveHeldLink(OWNER, url, category, encodedOptions, heldGate = DownloadQueueUx.HeldGate.BUDGET, wifiOnly = wifiOnly, aiOrigin = aiOrigin, manualAsk = manualAsk, retryCount = retryCount, heldLabel = cleanHeldLabel).outcome
            }
            watchForUnmeteredNetwork()
            return if (held) {
                ShareDownloadOutcome.WAITING_BUDGET
            } else {
                heldOutcome
            }
        }
        // v4.44 ungated enqueue under the slot lock:
        // a different waiting job spills exact to held
        // first; the same pair claims + merges flags.
        val result = WaitingSlot.withSlotLock {
            val prep = WaitingSlot.prepareEnqueue(
                _state, OWNER, url, category,
                encodedOptions,
            ) { spillWaitingJob(it) }
            if (prep is WaitingSlot.PrepareResult.Refused) {
                return@withSlotLock null
            }
            val samePair =
                (prep as WaitingSlot.PrepareResult.Ready)
                    .samePair
            val effWifiOnly = wifiOnly ||
                (samePair?.wifiOnly == true)
            val effAiOrigin = aiOrigin ?: samePair?.aiOrigin
            val effManualAsk = manualAsk ||
                (samePair?.manualAsk == true)
            // v4.57: first known title wins — this
            // submit's, else the waiting copy's.
            val effHeldLabel = cleanHeldLabel
                ?: samePair?.heldLabel
            if (DownloadQueue.isQueued(
                    OWNER, url, category, encodedOptions,
                )
            ) {
                if (explicitGateOverride) {
                    DownloadQueue.upgradeGateOverride(
                        OWNER, url, category,
                        encodedOptions, grantAtMs,
                    )
                }
                if (effWifiOnly) {
                    DownloadQueue.markWifiOnly(
                        OWNER, url, category, encodedOptions,
                    )
                }
                if (effAiOrigin != null) {
                    DownloadQueue.markAiOrigin(
                        OWNER, url, category,
                        encodedOptions, effAiOrigin,
                    )
                }
                if (effManualAsk) {
                    DownloadQueue.markManualAsk(
                        OWNER, url, category, encodedOptions,
                    )
                }
                if (effHeldLabel != null) {
                    DownloadQueue.markHeldLabel(
                        OWNER, url, category, encodedOptions,
                        effHeldLabel,
                    )
                }
                return@withSlotLock false to false
            }
            val placeholderPublished =
                DownloadQueueGuard.queuedPlaceholderMayPublish(
                    DownloadQueue.isBusy(OWNER),
                )
            if (placeholderPublished) {
                _state.value = DownloadState.Downloading(
                    title = context.getString(
                        R.string.download_queued_title,
                    ),
                    percent = -1f,
                    downloadedBytes = 0L,
                    status = context.getString(
                        R.string.download_queued_status,
                    ),
                )
            }
            val added = DownloadQueue.enqueue(
                context,
                DownloadQueue.Task(
                    owner = OWNER,
                    label = "$sourceLabel download",
                    state = _state,
                    cleanupDirs = downloadDirs(),
                    start = { task ->
                        gateGuardOrThrow(task)
                        beginSharedAudioDownload(
                            url, sourceLabel, category,
                            snapshot, task,
                        )
                    },
                    gateCheck = { task ->
                        gateBlockNow(task.wifiOnly)
                    },
                    onGateBlocked = { task, block ->
                        parkYoutubeGateBlocked(task, block)
                    },
                    cancelActive = { cancelActiveDownload() },
                    parkActiveForWifi = { task ->
                        parkActiveDownloadForWifi(task)
                    },
                    onRemovedFromQueue = {
                        WaitingSlot.publishUnlessOccupied(
                            _state,
                            { DownloadQueue.isBusy(OWNER) },
                            DownloadState.Idle,
                        )
                    },
                    url = url,
                    category = category,
                    options = encodedOptions,
                    gateOverride = explicitGateOverride,
                    gateOverrideAtMs = grantAtMs,
                    wifiOnly = effWifiOnly,
                    aiOrigin = effAiOrigin,
                    manualAsk = effManualAsk,
                    retryCount = maxOf(
                        retryCount,
                        samePair?.retryCount ?: 0,
                    ),
                    retryAtMs = retryAtMs,
                    heldLabel = effHeldLabel,
                ),
            )
            added to placeholderPublished
        } ?: return ShareDownloadOutcome.HELD_REFUSED_FULL
        val (added, placeholderPublished) = result
        if (!added && placeholderPublished) {
            WaitingSlot.publishUnlessOccupied(
                _state, { DownloadQueue.isBusy(OWNER) },
                DownloadState.Idle,
            )
        }
        if (added && manual) warnLowStorageIfNeeded()
        if (added) warnMobileDataIfNeeded(manual, wifiOnly)
        return if (added) {
            ShareDownloadOutcome.QUEUED
        } else {
            ShareDownloadOutcome.ALREADY_QUEUED
        }
    }

    /**
     * Storage floor before any fetch (v3.50 rescue +
     * v4.51 Enh 1): a measured free space below the
     * floor first tries the internal rescue folder,
     * and only then fails with the honest storage
     * message — before a single byte of info or audio
     * is fetched, so a full phone spends no data.
     * Unknown free space (-1) never blocks: the write
     * itself decides and its real exception is
     * reported. Nothing is deleted here; a kept .part
     * stays exactly where it was for the retry.
     */
    private fun storagePreflightOrThrow() {
        reprobeExternalAfterRescue()
        var free = freeBytesHere()
        if (SaveFolderPolicy.isStorageFull(free)) {
            // v3.50: a full chosen folder is not the end
            // when the internal folder has room — switch
            // and download there instead of failing every
            // song with the storage message.
            val rescue = rescueSaveDir()
            if (rescue != null) {
                musicDirOverride = rescue
                SaveFolderPolicy.recordSaveEvent(
                    context, OWNER, currentSaveKind(),
                    freeBytesIn(rescue), "rescue",
                )
                free = freeBytesHere()
            }
        }
        if (SaveFolderPolicy.isStorageFull(free)) {
            throw DownloadFailure(
                context.getString(R.string.err_download_storage),
                "storage freeBytes=$free neededAtLeast=$MIN_FREE_BYTES",
            )
        }
    }

    /** Kept .part bytes for one exact output identity. */
    private fun keptPartBytes(
        dirs: List<File>,
        identity: DownloadIntegrity.OutputIdentity?,
    ): Long {
        val kept = dirs
            .distinctBy { it.absolutePath }
            .flatMap { dir ->
                dir.listFiles()?.toList().orEmpty()
            }
            .filter { it.isFile }
            .map { it.name to it.length() }
        return DownloadIntegrity.keptPartialSeedBytes(
            kept, identity,
        )
    }

    /**
     * Storage estimate preflight (v4.53 Core 3):
     * once info names a duration and the job's
     * bitrate is fixed, a download that provably
     * cannot fit (measured free below estimated
     * remainder + margin, kept .part already
     * subtracted) fails BEFORE the transfer with
     * needed-vs-free truth, instead of dying
     * mid-write after spending the data. Unknown
     * duration (live), unknown/native bitrate and
     * unmeasured free space all skip — only
     * proven-impossible blocks. The internal
     * rescue folder earns the download first when
     * the estimate fits there (its own kept .part
     * counted); nothing is deleted either way and
     * the kept .part stays for the retry.
     */
    private fun storageEstimateOrThrow(
        durationSec: Long,
        bitrateKbps: Int?,
        identity: DownloadIntegrity.OutputIdentity?,
        dir: File,
        allowRescue: Boolean = true,
    ) {
        val block = SaveFolderPolicy.estimateBlock(
            durationSec = durationSec,
            bitrateKbps = bitrateKbps ?: 0,
            keptPartBytes = keptPartBytes(
                listOf(dir), identity,
            ),
            freeBytes = freeBytesIn(dir),
        ) ?: return
        if (allowRescue) {
            val rescue = rescueSaveDir()
            if (rescue != null &&
                SaveFolderPolicy.estimateBlock(
                    durationSec = durationSec,
                    bitrateKbps = bitrateKbps ?: 0,
                    keptPartBytes = keptPartBytes(
                        listOf(rescue), identity,
                    ),
                    freeBytes = freeBytesIn(rescue),
                ) == null
            ) {
                musicDirOverride = rescue
                SaveFolderPolicy.recordSaveEvent(
                    context, OWNER, currentSaveKind(),
                    freeBytesIn(rescue), "rescue",
                )
                return
            }
        }
        throw DownloadFailure(
            context.getString(
                R.string.err_download_storage_estimate,
                com.offerpk.musicdownloader.update
                    .UpdateLogic.formatBytes(
                        block.neededBytes,
                    ),
                com.offerpk.musicdownloader.update
                    .UpdateLogic.formatBytes(
                        block.freeBytes,
                    ),
            ),
            SaveFolderPolicy.ESTIMATE_MARKER +
                " neededBytes=${block.neededBytes}" +
                " freeBytes=${block.freeBytes}",
        )
    }

    private fun beginSharedAudioDownload(
        url: String,
        sourceLabel: String,
        category: ContentCategory?,
        snapshot: QueueDownloadOptions.Snapshot,
        task: DownloadQueue.Task,
    ) {
        // v4.39: exact running-task identity for the
        // active Wi-Fi park.
        activeTaskRef = task
        resetUsageTracker(OWNER)
        val gen = ++generation
        activeDownloadStartedAtMs = System.currentTimeMillis()
        // Synchronous (v2.96), like Facebook/TikTok: the queue
        // must see a non-terminal state the moment this task
        // starts, never the previous task's leftover Done.
        _state.value = DownloadState.FetchingInfo(url)
        activeJob = scope.launch {
            try {
                // v4.51 Enh 1: shared audio had no
                // storage floor — it fetched info and
                // audio on a full phone and died
                // mid-write. Same preflight as a song
                // download, before the fetch: rescue
                // folder first, honest retryable
                // storage error after, .part kept,
                // unknown space never blocks.
                storagePreflightOrThrow()
                val info = fetchInfo(
                    applyCookies(
                        YoutubeDLRequest(url)
                            .addOption("--no-playlist")
                            // Same selector as the download
                            // below (v3.47), never the default
                            // video+audio selector.
                            .addOption(
                                "-f",
                                DownloadFormatPolicy.selector(
                                    native = false,
                                    format = snapshot.quality
                                        .audioFormat,
                                ),
                            ),
                        url,
                    ),
                )
                val rawId = info.id?.takeIf { it.isNotBlank() }
                    ?: throw DownloadFailure(
context.getString(R.string.err_link_unreadable),
                        null,
                    )
                val prefix = if (sourceLabel == "Instagram") "ig" else "web"
                val libraryId = "$prefix-${SafeIdToken.of(rawId)}"
                val title = info.fulltitle ?: info.title ?: "$sourceLabel audio"
                // The job's snapshot format/quality (v3.40),
                // not whatever the global setting says now.
                val format = snapshot.quality.audioFormat
                // v4.53 Core 3: same estimate preflight
                // as a song, snapshot bitrate, kept
                // .part subtracted, unknown skips.
                storageEstimateOrThrow(
                    durationSec = info.duration.toLong(),
                    bitrateKbps = SaveFolderPolicy
                        .bitrateKbps(snapshot.quality.bitrate),
                    identity = DownloadIntegrity
                        .OutputIdentity.prefix(libraryId),
                    dir = musicDir,
                )
                val request = YoutubeDLRequest(url)
                    .addOption("--no-playlist")
                    .addOption("-f", "bestaudio/best")
                    .addOption("-x")
                    // Resume a kept .part from a failed/crashed attempt
                    // instead of restarting from zero (see DownloadQueue).
                    .addOption("--continue")
                    .addOption("--audio-format", format)
                    .addOption(
                        "--audio-quality", snapshot.quality.bitrate,
                    )
                    .addOption("--write-thumbnail")
                    .addOption("--convert-thumbnails", "jpg")
                    .apply {
                        if (format.lowercase() in setOf("mp3", "m4a")) {
                            addOption("--embed-metadata")
                            addOption("--embed-thumbnail")
                            addOption(
                                "--replace-in-metadata",
                                "title:(?i)\\s*[\\[(](official\\s+(music\\s+)?video|official\\s+audio|lyrics?|hd|4k)[\\])]:",
                            )
                        }
                    }
                    // Same deterministic name finishDownload looks for.
                    .addOption(
                        "-o",
                        File(musicDir, "$libraryId.%(ext)s").absolutePath,
                    )
                applyDataSaverSpeedLimit(request)
                applyCookies(request, url)
                // v4.50 Core 2+3: seed usage from this
                // job's kept .part and register its exact
                // output identity for the cancel sweep.
                seedUsageTracker(
                    OWNER,
                    downloadDirs(),
                    DownloadIntegrity.OutputIdentity
                        .prefix(libraryId),
                    task,
                )
                val (exitCode, rawError) = runDownload(request, title, gen, url = url)
                if (exitCode != 0) {
                    throw DownloadFailure(friendlyErrorMessage(rawError, url), rawError)
                }
                val doneTitle = finishDownload(
                    libraryId, info, format, gen, category,
                    qualityLabelOverride =
                        snapshot.quality.libraryLabel,
                )
                if (gen == generation) _state.value = DownloadState.Done(doneTitle)
            } catch (_: CancellationException) {
                // cancelCurrent() already put the state back to Idle.
            } catch (e: DownloadFailure) {
                if (gen == generation) _state.value = e.toErrorState()
            } catch (e: Throwable) {
                // v4.07/v4.24: DB/MediaStore/copy/Error failure
                // must end as Error, never leave the queue worker
                // waiting forever on a non-terminal state.
                if (gen == generation) {
                    _state.value = DownloadState.Error(
                        friendlyError(e),
                        SecretScrub.scrub(e.message.orEmpty()),
                    )
                }
            }
        }
    }

    private fun beginDownload(
        url: String,
        category: ContentCategory?,
        snapshot: QueueDownloadOptions.Snapshot,
        task: DownloadQueue.Task,
    ) {
        // v4.39: exact running-task identity for the
        // active Wi-Fi park.
        activeTaskRef = task
        resetUsageTracker(OWNER)
        val gen = ++generation
        activeDownloadStartedAtMs = System.currentTimeMillis()
        // Synchronous (v2.96), like Facebook/TikTok: set before
        // the coroutine launches so the queue never mistakes the
        // previous same-engine task's Done/Error/Idle for this
        // task finishing. The playlist path overwrites this with
        // its own FetchingInfo right after.
        _state.value = DownloadState.FetchingInfo(url)
        // A link carrying list= is a playlist: download all of it.
        // The whole playlist is one queue task, so other engines
        // wait for it and Cancel stops it between songs.
        val playlistId = extractYouTubePlaylistId(url)
        activeJob = scope.launch {
            try {
                if (playlistId != null) {
                    downloadPlaylist(
                        playlistId, gen, category, snapshot,
                        // v4.34: grant liveness is read
                        // from the task at each recheck,
                        // so expiry mid-playlist re-gates
                        // the remaining entries.
                        overrideLive = {
                            DownloadQueue
                                .gateOverrideLive(task)
                        },
                        wifiOnly = task.wifiOnly,
                        manualAsk = task.manualAsk,
                        retryCount = task.retryCount,
                        heldLabel = task.heldLabel,
                    )
                } else {
                    downloadSingle(url, gen, category, snapshot)
                }
            } catch (_: CancellationException) {
                // cancelCurrent() already put the state back to Idle.
            } catch (e: Throwable) {
                // v4.12/v4.24 terminal guarantee: no path leaves
                // the queue waiting on a non-terminal state.
                if (gen == generation) {
                    _state.value = DownloadState.Error(
                        friendlyError(e),
                        SecretScrub.scrub(e.message.orEmpty()),
                    )
                }
            }
        }
    }

    private suspend fun downloadSingle(
        url: String,
        gen: Int,
        category: ContentCategory?,
        snapshot: QueueDownloadOptions.Snapshot,
    ) {
        _state.value = DownloadState.FetchingInfo(url)
        try {
            val title = downloadOne(
                url, progressPrefix = null, gen = gen,
                category = category, snapshot = snapshot,
            )
            if (gen == generation) {
                _state.value = DownloadState.Done(
                    title,
                    videoId = youtubeVideoIdFromUrl(url),
                )
            }
        } catch (e: DownloadFailure) {
            if (gen == generation) {
                _state.value =
                    e.toErrorState(youtubeVideoIdFromUrl(url))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // v4.07/v4.24: see shared path — never stick.
            if (gen == generation) {
                _state.value = DownloadState.Error(
                    friendlyError(e),
                    SecretScrub.scrub(e.message.orEmpty()),
                    videoId = youtubeVideoIdFromUrl(url),
                )
            }
        }
    }

    /**
     * Playlist download: read the entries with yt-dlp's flat playlist
     * (ids + titles only, no per-video fetch), show the count, then
     * download the songs one by one. Songs already in the library are
     * skipped, and one failed song does not stop the rest. Progress
     * rides in the normal Downloading state as "Playlist 3/20: title",
     * so every screen that watches downloads keeps working unchanged.
     */
    /**
     * Which gate blocks a playlist entry right now
     * (v4.31), or null when the entry may start.
     * v4.34: the shared evaluator ([gateBlockNow])
     * decides, schedule → Wi-Fi → budget, exactly
     * like every engine's start hook. v4.37: the
     * block itself is returned so the waiting state
     * and the held cards' reason come from ONE
     * evaluation, never two that could disagree.
     */
    private fun playlistGateBlock(
        wifiOnly: Boolean = false,
    ): DownloadGatePolicy.Block? = gateBlockNow(wifiOnly)

    private suspend fun downloadPlaylist(
        playlistId: String,
        gen: Int,
        category: ContentCategory?,
        snapshot: QueueDownloadOptions.Snapshot,
        overrideLive: () -> Boolean = { false },
        wifiOnly: Boolean = false,
        // v4.43: manual playlist ask protects its
        // held entries; entries get no AI origin
        // (each entry is a different song).
        manualAsk: Boolean = false,
        // v4.45: auto-retry count carries into held
        // playlist entries so the cap stays total.
        retryCount: Int = 0,
        // v4.57: known title of the playlist job
        // itself; each held entry below carries
        // its OWN known entry title instead.
        heldLabel: String? = null,
    ) {
        val playlistUrl = "https://www.youtube.com/playlist?list=$playlistId"
        // v4.34: the FIRST playlist fetch happens only
        // after the gate recheck. The queue start hook
        // already checked synchronously; this closes
        // the gap before the coroutine runs. Blocked:
        // the whole playlist parks in the waiting slot
        // (own category/options, no grant carried, and
        // no duplicate held line — the mirror persists
        // the waiting job) and the queue ends the task
        // as an eject — no history, no .part sweep,
        // nothing fetched.
        if (!overrideLive()) {
            gateBlockNow(wifiOnly)?.let { block ->
                _state.value = waitingStateFor(
                    block, playlistUrl, category,
                    snapshot.encode(), wifiOnly,
                    heldLabel = heldLabel,
                )
                watchForUnmeteredNetwork()
                runCatching {
                    DownloadScheduleWork.sync(context)
                }
                return
            }
        }
        _state.value = DownloadState.FetchingInfo(playlistUrl)
        val fetched = try {
            fetchPlaylistEntries(playlistUrl)
        } catch (e: DownloadFailure) {
            if (gen == generation) _state.value = e.toErrorState()
            return
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (gen == generation) {
                _state.value = DownloadState.Error(
                    friendlyError(e),
                    SecretScrub.scrub(e.message.orEmpty()),
                )
            }
            return
        }
        val entries = fetched.kept
        if (entries.isEmpty()) {
            _state.value = DownloadState.Error(
                context.getString(R.string.err_playlist_empty),
            )
            return
        }
        // v4.48 Core 5: cap-refused entries are named
        // in the queue notice at once (the same notice
        // a full held store raises), so the count is
        // told even when a gate-held remainder owns
        // the state and the summary below never shows,
        // or the playlist is cancelled mid-way. The
        // summary names it again on the normal path.
        HeldStoreNotices.recordHeldRefused(
            fetched.refusedBeyondCap,
        )
        // The count, before the first song starts.
        // v4.48 Core 5: the playlist's real distinct
        // total, not the capped kept count — the
        // summary names the refused remainder.
        _state.value = DownloadState.Downloading(
            title = context.getString(
                R.string.playlist_count_title,
                fetched.totalDistinct,
            ),
            percent = -1f,
            downloadedBytes = 0L,
            status = "",
        )
        var downloaded = 0
        var skipped = 0
        var failed = 0
        var heldRefused = 0
        var gateHeldFrom = -1
        var gateHeldState: DownloadState? = null
        // Failed entries become failed-history rows
        // (v4.37): own category/options snapshot and
        // title label, retryable per song from the
        // queue screen — permanent failures too, with
        // their honest message/diagnosis. Recorded as
        // each failure happens, so cancelling the
        // playlist later cannot erase them; the
        // summary counts below stay exactly as before.
        fun recordEntryFailure(
            entry: PlaylistEntry,
            message: String,
            details: String?,
        ) {
            val url =
                "https://www.youtube.com/watch?v=" +
                    entry.videoId
            DownloadQueue.addFailedHistoryRows(
                listOf(
                    DownloadQueue.Snapshot(
                        owner = OWNER,
                        label = entry.title.ifBlank { url },
                        url = url,
                        status = DownloadQueue
                            .JobStatus.FAILED,
                        state = DownloadState.Error(
                            message.ifBlank {
                                context.getString(
                                    R.string
                                        .err_download_generic,
                                )
                            },
                            details?.let {
                                SecretScrub.scrub(it)
                            },
                            videoId = entry.videoId,
                        ),
                        category = category,
                        options = snapshot.encode(),
                        wifiOnly = wifiOnly,
                        manualAsk = manualAsk,
                        heldLabel = HeldJobLabel.clean(
                            entry.title,
                        ),
                    ),
                ),
            )
        }
        entries.forEachIndexed { index, entry ->
            currentCoroutineContext().ensureActive()
            if (gateHeldFrom >= 0) return@forEachIndexed
            // v4.31: gates recheck before EVERY entry — a
            // playlist is one queue task, so Wi-Fi dropping
            // or the budget filling mid-playlist used to
            // spend metered data on every remaining song.
            // Blocked: remaining entries are held-saved
            // (visible, drain rechecks gates), downloaded
            // songs stay, nothing is dropped. A live
            // explicit Download Now Anyway grant is
            // exempt; expiry mid-playlist re-gates here.
            if (!overrideLive()) {
                val block = playlistGateBlock(wifiOnly)
                if (block != null) {
                    gateHeldFrom = index
                    gateHeldState = waitingStateFor(
                        block,
                        "https://www.youtube.com/watch?v=" +
                            entry.videoId,
                        category,
                        snapshot.encode(), wifiOnly,
                        null, manualAsk,
                        heldLabel = entry.title,
                    )
                    // Batch save (v4.37): one decode/
                    // encode/write for the remainder,
                    // each with the gate reason. The
                    // first blocked entry itself rides
                    // the waiting slot above (mirrored
                    // to pending), so it is not also
                    // held-saved — cancelling the
                    // waiting job can no longer
                    // resurrect it from the held store,
                    // and a cap refusal count names
                    // only songs really not kept.
                    heldRefused = saveHeldLinks(
                        entries.drop(index + 1).map { rest ->
                            DownloadQueueUx.PendingJob(
                                owner = OWNER,
                                url = "https://www." +
                                    "youtube.com/watch?v=" +
                                    rest.videoId,
                                category = category,
                                options = snapshot.encode(),
                                heldGate = DownloadQueueUx
                                    .HeldGate.fromBlock(block),
                                wifiOnly = wifiOnly,
                                manualAsk = manualAsk,
                                retryCount = retryCount,
                                heldLabel = HeldJobLabel
                                    .clean(rest.title),
                            )
                        },
                    ).refused
                    watchForUnmeteredNetwork()
                    runCatching {
                        DownloadScheduleWork.sync(context)
                    }
                    return@forEachIndexed
                }
            }
            // v4.31: each playlist song is its own usage
            // ledger job; flushUsage closed the previous
            // tracker, this reset keeps ticks honest.
            resetUsageTracker(OWNER)
            val prefix = context.getString(
                R.string.playlist_item_prefix,
                index + 1,
                entries.size,
            )
            val alreadyOwned = try {
                // v4.13: exact section + real file only;
                // stale row repairs instead of skipping.
                ExactCategoryCopyPolicy.playlistOwned(
                    repository.getSongsByVideoId(entry.videoId),
                    category?.name,
                ) { repository.audioFileExists(it) }
            } catch (e: Throwable) {
                // v4.12/v4.24: a DB hiccup/Error on one entry
                // that song failed, never kills the playlist.
                if (e is CancellationException) throw e
                failed++
                recordEntryFailure(
                    entry, friendlyError(e), e.message,
                )
                return@forEachIndexed
            }
            if (alreadyOwned) {
                skipped++
                _state.value = DownloadState.Downloading(
                    title = context.getString(
                        R.string.playlist_item_skipped,
                        prefix,
                        entry.title,
                    ),
                    percent = -1f,
                    downloadedBytes = 0L,
                    status = "",
                    videoId = entry.videoId,
                )
                return@forEachIndexed
            }
            _state.value = DownloadState.Downloading(
                title = "$prefix${entry.title}",
                percent = -1f,
                downloadedBytes = 0L,
                status = "",
                videoId = entry.videoId,
            )
            try {
                // An explicit chip category applies to the whole
                // playlist the user shared; null auto-classifies
                // each song from its own title as before.
                downloadOne(
                    "https://www.youtube.com/watch?v=${entry.videoId}",
                    progressPrefix = prefix,
                    gen = gen,
                    category = category,
                    snapshot = snapshot,
                )
                downloaded++
            } catch (e: DownloadFailure) {
                // Private, removed or age-restricted song — count it
                // and move on to the next one. The row
                // keeps the honest diagnosis; the Repair
                // Center decides retryability per cause.
                failed++
                recordEntryFailure(
                    entry,
                    e.message ?: "",
                    e.details,
                )
            } catch (e: Throwable) {
                // v4.12/v4.24: finish-path failure/Error
                // counts this song failed; playlist goes on.
                if (e is CancellationException) throw e
                failed++
                recordEntryFailure(
                    entry, friendlyError(e), e.message,
                )
            }
        }
        // v4.48 Core 5: total is the playlist's real
        // distinct count; refused = held-store refusals
        // plus entries past the playlist cap, named in
        // the summary itself, not only the queue notice.
        // Slice C may give the cap remainder its own
        // string (playlist_summary_cap_refused EN/UR);
        // until then the existing refused wording
        // carries the exact combined count.
        val refusedTotal = heldRefused +
            fetched.refusedBeyondCap
        val summary = context.getString(
            R.string.playlist_summary,
            fetched.totalDistinct,
            downloaded,
        ) + (if (skipped > 0) {
            context.getString(R.string.playlist_summary_skipped, skipped)
        } else {
            ""
        }) + (if (failed > 0) {
            context.getString(R.string.playlist_summary_failed, failed)
        } else {
            ""
        }) + (if (refusedTotal > 0) {
            context.getString(
                R.string.playlist_summary_held_refused,
                refusedTotal,
            )
        } else {
            ""
        })
        if (gen != generation) return
        gateHeldState?.let { held ->
            // Waiting state owns the first blocked
            // entry; the summary (incl. any refused
            // count) is already counted in the queue
            // notice, and downloaded/failed rows above
            // stay visible on the queue screen.
            _state.value = held
            return
        }
        _state.value = if (downloaded == 0 && skipped == 0) {
            DownloadState.Error(
                context.getString(R.string.playlist_summary_error, summary),
            )
        } else {
            DownloadState.Done(summary)
        }
    }

    data class PlaylistEntry(
        val videoId: String,
        val title: String,
        val durationSec: Long = 0L,
    )

    /**
     * One playlist preview with its honest counts
     * (v4.59 slice B): the kept [entries], the
     * playlist's real distinct [totalDistinct], the
     * [refusedBeyondCap] remainder past the playlist
     * cap, exact-section owned/queued videoIds for
     * every section (so the dialog selector re-marks
     * instantly without a refetch and sections never
     * mix), and the save folder's measured
     * [freeBytes] (-1 when unmeasurable) for the
     * storage verdict. Owned means a live row in
     * that exact section whose audio file really
     * exists; a stale row marks nothing and repairs
     * by download, exactly as the playlist run does.
     */
    data class PlaylistPreview(
        val entries: List<PlaylistEntry>,
        val totalDistinct: Int,
        val refusedBeyondCap: Int,
        val ownedIdsByCategory:
            Map<ContentCategory, Set<String>>,
        val queuedIdsByCategory:
            Map<ContentCategory, Set<String>>,
        val freeBytes: Long,
    ) {
        fun ownedIds(
            category: ContentCategory,
        ): Set<String> =
            ownedIdsByCategory[category].orEmpty()

        fun queuedIds(
            category: ContentCategory,
        ): Set<String> =
            queuedIdsByCategory[category].orEmpty()
    }

    /** One failed attempt: plain [message] for the user, raw log in [details]. */
    private class DownloadFailure(
        message: String,
        val details: String?,
        /** Player client that produced this failure (v3.48). */
        val clientLabel: String? = null,
    ) : Exception(message) {
        /** Same failure, tagged with its client for Details. */
        fun withClient(clientIndex: Int): DownloadFailure =
            if (clientLabel != null) {
                this
            } else {
                DownloadFailure(
                    message ?: "",
                    details,
                    YoutubeClients.DOWNLOAD_ORDERED
                        .getOrNull(clientIndex) ?: "default",
                )
            }
    }

    /**
     * One evidence line for Details (v3.50): app version,
     * which save folder, free space there. A screenshot
     * then proves the state instead of inviting a guess
     * about storage. No path, no link, no cookie material.
     */
    private fun saveEvidenceLine(
        category: ContentCategory? = null,
    ): String {
        val version = runCatching {
            UpdateChecker.installedVersionName(context)
        }.getOrDefault("unknown")
        return SaveFolderPolicy.evidenceLine(
            appVersion = version,
            engine = OWNER,
            kind = currentSaveKind(),
            freeBytes = freeBytesIn(musicDir),
            rescueUsed = musicDirOverride != null,
            category = category,
        )
    }

    private fun DownloadFailure.toErrorState(
        videoId: String? = null,
    ): DownloadState.Error =
        DownloadState.Error(
            // Unknown cause: plain "download failed", never
            // a guessed connection blame (v3.36).
            message = message
                ?: context.getString(
                    R.string.err_download_failed_connection,
                ),
            // Cookie material never reaches the Details view.
            // ERROR lines + tail (v3.47): the first 1000
            // chars were warnings; the cause sat at the end
            // and was cut off every time.
            // Version + client first (v3.48), then the real
            // ERROR line: a Details screenshot must prove
            // which extractor failed, not invite a guess.
            showUpdateEngineRetry =
                YoutubeClients.isForbiddenOrSignatureError(
                    details ?: message ?: "",
                ) || classifyDownloadError(
                    details ?: message ?: "",
                ) in setOf(
                    DownloadErrorKind.BOT_CHECK,
                    DownloadErrorKind.FORBIDDEN,
                    DownloadErrorKind.FORMAT_UNAVAILABLE,
                ),
            details = buildErrorDetails(
                header = YtdlpUpdatePolicy.errorDetailsHeader(
                    _ytdlpVersion.value, clientLabel,
                ),
                evidence = saveEvidenceLine(),
                raw = details,
                maxChars = DETAILS_MAX_CHARS,
            ),
            videoId = videoId,
        )

    /**
     * The playlist's entries via `yt-dlp --dump-json --flat-playlist`,
     * the same route SearchEngine uses: getInfo() parses the whole
     * output as ONE video, so the raw JSON lines are read here.
     * Player-client failures retry with the next client, like a
     * single download does.
     */
    /**
     * Playlist preview for the batch dialog (v4.59):
     * entries + real total + refused-beyond-cap +
     * exact-section owned/queued marking + free
     * bytes, in one result. A link with no playlist
     * id previews empty (the dialog says so plainly);
     * a fetch failure throws so the dialog can show
     * the error with Retry instead of an empty list
     * that looks like an empty playlist.
     */
    suspend fun previewPlaylist(
        url: String,
    ): PlaylistPreview {
        val playlistId = extractYouTubePlaylistId(url)
            ?: return PlaylistPreview(
                entries = emptyList(),
                totalDistinct = 0,
                refusedBeyondCap = 0,
                ownedIdsByCategory = emptyMap(),
                queuedIdsByCategory = emptyMap(),
                freeBytes = freeBytesIn(musicDir),
            )
        val fetched = fetchPlaylistEntries(
            "https://www.youtube.com/playlist?list=$playlistId",
        )
        val entries = fetched.kept
        // Owned marking (v4.59): one chunked IN query
        // for every entry, grouped by exact section,
        // file-exists checked per row — the same
        // truth the playlist run skips by
        // (ExactCategoryCopyPolicy.playlistOwned).
        // A DB hiccup marks nothing owned rather than
        // failing the whole preview; the download
        // duplicate check still decides per song.
        val owned = try {
            repository.getSongsByVideoIds(
                entries.map { it.videoId },
            ).filter { repository.audioFileExists(it) }
                .groupBy { it.category }
                .mapNotNull { (categoryName, rows) ->
                    val category = ContentCategory
                        .parseStrict(categoryName)
                        ?: return@mapNotNull null
                    category to rows
                        .map { it.videoId }.toSet()
                }.toMap()
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            emptyMap()
        }
        return PlaylistPreview(
            entries = entries,
            totalDistinct = fetched.totalDistinct,
            refusedBeyondCap = fetched.refusedBeyondCap,
            ownedIdsByCategory = owned,
            queuedIdsByCategory = queuedIdsByCategory(
                entries.map { it.videoId }.toSet(),
            ),
            freeBytes = freeBytesIn(musicDir),
        )
    }

    /**
     * Link Doctor inspection (v4.60 slice B): the
     * metadata read for one link plus the exact
     * sections already holding / queueing it.
     * [metadata] null with [error] null means the
     * read was honestly skipped (playlist link, or a
     * non-YouTube link its own engine judges);
     * [error] set means the read was tried and
     * failed — the owned/queued marks still stand.
     */
    data class LinkDoctorInspection(
        val metadata: LinkDoctorPolicy.Metadata?,
        val ownedSections: Set<ContentCategory>,
        val queuedSections: Set<ContentCategory>,
        val error: String? = null,
    )

    /**
     * Read-only Link Doctor preflight (v4.60 slice
     * B): one bounded metadata read
     * (`--dump-json --no-playlist`, the playlist
     * preview's own route) plus exact-section
     * owned/queued marking. It queues nothing,
     * downloads nothing, never triggers the yt-dlp
     * updater, never touches the download state and
     * never writes a library row — the card warns,
     * the existing download path still decides.
     * Format stream URLs in the dump are read past,
     * never stored or logged.
     */
    suspend fun inspectLink(
        url: String,
    ): LinkDoctorInspection {
        val kind = LinkDoctorPolicy.urlKind(url)
        val videoId = youtubeVideoIdFromUrl(url)
        // Exact-section owned marking, same truth as
        // the playlist preview: live row + real file.
        // A DB hiccup marks nothing rather than
        // failing the whole card.
        val owned = if (videoId == null ||
            kind == LinkDoctorPolicy.Kind.PLAYLIST
        ) {
            emptySet()
        } else {
            try {
                repository.getSongsByVideoIds(
                    listOf(videoId),
                ).filter { repository.audioFileExists(it) }
                    .mapNotNull {
                        ContentCategory.parseStrict(it.category)
                    }.toSet()
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                emptySet()
            }
        }
        val queued = if (videoId == null ||
            kind == LinkDoctorPolicy.Kind.PLAYLIST
        ) {
            emptySet()
        } else {
            queuedIdsByCategory(setOf(videoId)).keys
        }
        fun result(
            metadata: LinkDoctorPolicy.Metadata?,
            error: String? = null,
        ) = LinkDoctorInspection(
            metadata, owned, queued, error,
        )
        // Playlist entries are judged in the playlist
        // preview; other platforms by their own
        // engines. The card says so plainly.
        if (kind == LinkDoctorPolicy.Kind.PLAYLIST ||
            videoId == null
        ) {
            return result(null)
        }
        if (SensitiveLinkPolicy
                .hasCredentialsOrSensitiveParams(url)
        ) {
            return result(
                null,
                context.getString(R.string.err_sensitive_link),
            )
        }
        if (!_engineReady.value) {
            return result(null, engineNotReadyMessage())
        }
        val watchUrl =
            "https://www.youtube.com/watch?v=$videoId"
        var lastFailure: DownloadFailure? = null
        for (client in YoutubeClients.ORDERED) {
            try {
                val metadata = withTimeoutOrNull(
                    NetworkTimeouts.INFO_CAP_MS,
                ) {
                    fetchLinkMetadata(watchUrl, client)
                } ?: throw DownloadFailure(
                    context.getString(
                        R.string.err_timed_out_try_again,
                    ),
                    NetworkTimeouts.TIMEOUT_MARKER,
                )
                return result(metadata)
            } catch (e: CancellationException) {
                throw e
            } catch (e: DownloadFailure) {
                lastFailure = e
                if (!YoutubeClients.isClientRelatedError(
                        e.details ?: e.message ?: "",
                    )
                ) {
                    break
                }
            }
        }
        return result(
            null,
            lastFailure?.message
                ?: context.getString(
                    R.string.err_video_unreadable,
                ),
        )
    }

    /** One bounded metadata dump for [inspectLink]. */
    private suspend fun fetchLinkMetadata(
        watchUrl: String,
        client: String?,
    ): LinkDoctorPolicy.Metadata =
        suspendCancellableCoroutine { cont ->
            val request = applyCookies(
                YoutubeDLRequest(watchUrl), watchUrl,
            )
                .addOption("--dump-json")
                .addOption("--no-playlist")
                .apply {
                    withNetworkTimeouts(
                        NetworkTimeouts.Kind.METADATA,
                    )
                    YoutubeClients.extractorArgs(client)
                        ?.let { args ->
                            addOption(
                                "--extractor-args", args,
                            )
                        }
                }
            val orphan = ExtractorUsers.beginProcess()
            val job = startExtractorProcess(orphan, request) {
                YoutubeDL.download(
                    request = request,
                    onEndProcess = { response ->
                        orphan.finish()
                        releaseCookies(request)
                        if (cont.isActive) {
                            val metadata =
                                parseLinkMetadata(response.out)
                            if (metadata == null) {
                                val raw = response.err ?: ""
                                cont.resumeWithException(
                                    DownloadFailure(
                                        friendlyErrorMessage(
                                            raw, watchUrl,
                                        ),
                                        raw,
                                    ),
                                )
                            } else {
                                cont.resume(metadata)
                            }
                        }
                    },
                    onError = { error ->
                        orphan.finish()
                        releaseCookies(request)
                        if (cont.isActive) {
                            cont.resumeWithException(
                                DownloadFailure(
                                    friendlyError(
                                        error, watchUrl,
                                    ),
                                    error.message,
                                ),
                            )
                        }
                    },
                )
            }
            cont.invokeOnCancellation {
                job.cancel()
                orphan.abandon()
            }
        }

    /**
     * Parse one `--dump-json` object into doctor
     * metadata. Only title / uploader / duration /
     * live state / format shape are kept — stream
     * URLs are never read into the result.
     */
    private fun parseLinkMetadata(
        out: String,
    ): LinkDoctorPolicy.Metadata? {
        val line = out.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("{") }
            ?: return null
        val json = try {
            JSONObject(line)
        } catch (_: JSONException) {
            return null
        }
        val formats =
            mutableListOf<LinkDoctorPolicy.FormatInfo>()
        val array = json.optJSONArray("formats")
        if (array != null) {
            for (i in 0 until array.length()) {
                val format = array.optJSONObject(i)
                    ?: continue
                formats += LinkDoctorPolicy.FormatInfo(
                    ext = format.optString("ext")
                        .takeIf { it.isNotBlank() },
                    acodec = format.optString("acodec")
                        .takeIf { it.isNotBlank() },
                    vcodec = format.optString("vcodec")
                        .takeIf { it.isNotBlank() },
                    abrKbps = format.optDouble("abr", 0.0)
                        .takeIf { it.isFinite() && it > 0.0 }
                        ?: format.optDouble("tbr", 0.0)
                            .takeIf {
                                it.isFinite() && it > 0.0
                            } ?: 0.0,
                )
            }
        }
        val liveStatus = json.optString("live_status")
            .takeIf { it.isNotBlank() }
            ?: if (json.optBoolean("is_live", false)) {
                "is_live"
            } else {
                null
            }
        return LinkDoctorPolicy.Metadata(
            title = json.optString("fulltitle")
                .takeIf { it.isNotBlank() }
                ?: json.optString("title"),
            uploader = json.optString("uploader")
                .takeIf { it.isNotBlank() }
                ?: json.optString("channel"),
            durationSec = json.optDouble("duration", 0.0)
                .takeIf { it.isFinite() && it > 0.0 }
                ?.toLong() ?: 0L,
            liveStatus = liveStatus,
            formats = formats,
        )
    }

    /**
     * Exact-section queued marking for a preview
     * (v4.59): active/queued queue cards, saved held
     * links and the gate-waiting slot, this engine
     * only, category exact — a queued Naat job never
     * marks a Songs preview, and an auto-classify
     * (null-category) job marks no section, matching
     * the queue's own pair identity. Read-only.
     */
    private fun queuedIdsByCategory(
        entryIds: Set<String>,
    ): Map<ContentCategory, Set<String>> {
        if (entryIds.isEmpty()) return emptyMap()
        val byCategory =
            mutableMapOf<ContentCategory, MutableSet<String>>()
        fun mark(url: String?, category: ContentCategory?) {
            val section = category ?: return
            val id = youtubeVideoIdFromUrl(url) ?: return
            if (id in entryIds) {
                byCategory.getOrPut(section) {
                    mutableSetOf()
                } += id
            }
        }
        DownloadQueue.snapshots.value.forEach { row ->
            if (row.owner == OWNER &&
                (row.status ==
                    DownloadQueue.JobStatus.ACTIVE ||
                    row.status ==
                    DownloadQueue.JobStatus.QUEUED)
            ) {
                mark(row.url, row.category)
            }
        }
        _heldJobs.value.forEach { job ->
            if (job.owner == OWNER) {
                mark(job.url, job.category)
            }
        }
        when (val waiting = _state.value) {
            is DownloadState.QueuedForWifi ->
                mark(waiting.url, waiting.category)
            is DownloadState.QueuedForBudget ->
                mark(waiting.url, waiting.category)
            is DownloadState.QueuedForSchedule ->
                mark(waiting.url, waiting.category)
            else -> Unit
        }
        return byCategory
    }

    private suspend fun fetchPlaylistEntries(
        playlistUrl: String,
    ): DownloadQueueUx.PlaylistCapResult<PlaylistEntry> {
        var lastFailure: DownloadFailure? = null
        for (client in YoutubeClients.ORDERED) {
            try {
                return withTimeoutOrNull(
                    NetworkTimeouts.PLAYLIST_CAP_MS,
                ) {
                    fetchPlaylistEntriesWithClient(playlistUrl, client)
                } ?: throw DownloadFailure(
                    context.getString(
                        R.string.err_timed_out_try_again,
                    ),
                    NetworkTimeouts.TIMEOUT_MARKER,
                )
            } catch (e: DownloadFailure) {
                lastFailure = e
                if (!YoutubeClients.isClientRelatedError(e.details ?: e.message ?: "")) {
                    throw e
                }
            }
        }
        throw lastFailure
            ?: DownloadFailure(
                context.getString(R.string.err_playlist_unreadable), null,
            )
    }

    private suspend fun fetchPlaylistEntriesWithClient(
        playlistUrl: String,
        client: String?,
    ): DownloadQueueUx.PlaylistCapResult<PlaylistEntry> =
        suspendCancellableCoroutine { cont ->
        val request = applyCookies(
            YoutubeDLRequest(playlistUrl), playlistUrl,
        )
            .addOption("--dump-json")
            .addOption("--flat-playlist")
            .addOption("--ignore-errors")
            .apply {
                withNetworkTimeouts(NetworkTimeouts.Kind.METADATA)
                YoutubeClients.extractorArgs(client)?.let { args ->
                    addOption("--extractor-args", args)
                }
            }
        val orphan = ExtractorUsers.beginProcess()
        val job = startExtractorProcess(orphan, request) {
            YoutubeDL.download(
            request = request,
            onEndProcess = { response ->
                orphan.finish()
                releaseCookies(request)
                if (cont.isActive) {
                    val entries = parsePlaylistEntries(response.out)
                    if (entries.kept.isEmpty() && response.exitCode != 0) {
                        val raw = response.err ?: ""
                        cont.resumeWithException(
                            DownloadFailure(friendlyErrorMessage(raw, playlistUrl), raw),
                        )
                    } else {
                        cont.resume(entries)
                    }
                }
            },
            onError = { error ->
                orphan.finish()
                releaseCookies(request)
                if (cont.isActive) {
                    cont.resumeWithException(
                        DownloadFailure(friendlyError(error, playlistUrl), error.message),
                    )
                }
            },
            )
        }
        cont.invokeOnCancellation {
            job.cancel()
            // Lease/user release at the actual callback.
            orphan.abandon()
        }
    }

    private fun parsePlaylistEntries(
        out: String,
    ): DownloadQueueUx.PlaylistCapResult<PlaylistEntry> {
        // v4.48 Core 5: distinct entries past the cap
        // are counted refused, never silently cut.
        // Only kept titles are stored; past the cap
        // just the id is remembered for the exact
        // distinct count, so a huge playlist cannot
        // grow title memory without bound. A repeated
        // song is one distinct entry (one download
        // satisfies it), never a refusal.
        val kept = mutableListOf<PlaylistEntry>()
        val seenIds = HashSet<String>()
        var totalDistinct = 0
        for (line in out.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || !trimmed.startsWith("{")) continue
            try {
                val json = JSONObject(trimmed)
                // The playlist container object itself, if present.
                if (json.optString("_type") == "playlist") continue
                val id = json.optString("id").takeIf { VIDEO_ID.matches(it) }
                    ?: continue
                val title = json.optString("title").takeIf { it.isNotBlank() }
                    ?: continue
                // Gone from the playlist — nothing to download.
                if (title == "[Private video]" || title == "[Deleted video]") continue
                if (!seenIds.add(id)) continue
                totalDistinct++
                if (kept.size <
                    DownloadQueueUx.MAX_PLAYLIST_ENTRIES
                ) {
                    kept.add(
                        PlaylistEntry(
                            id, title,
                            json.optLong("duration", 0L),
                        ),
                    )
                }
            } catch (_: JSONException) {
                // One bad line must not kill the whole playlist.
                continue
            }
        }
        return DownloadQueueUx.PlaylistCapResult(
            kept = kept,
            totalDistinct = totalDistinct,
            refusedBeyondCap = totalDistinct - kept.size,
        )
    }

    /**
     * Downloads one video and adds it to the library; returns its
     * title. If a player client fails with a player-client / format
     * error (YouTube's SABR-only experiment — formats with no URL),
     * retry with the next client instead of failing. Any other error
     * (private video, age-restricted, rate-limit, no internet) fails
     * at once. [progressPrefix] (the playlist position) rides in
     * front of the title in progress updates.
     */
    private suspend fun downloadOne(
        url: String,
        progressPrefix: String?,
        gen: Int,
        category: ContentCategory?,
        snapshot: QueueDownloadOptions.Snapshot,
    ): String {
        storagePreflightOrThrow()
        // Fresh extractor before the download (v3.48).
        // v3.47 tried this only when BOTH update stamps
        // were zero, and its update call was refused by
        // the active-download guard anyway (this task is
        // itself active), so the stale bundled extractor
        // ran every attempt. Now: an update already
        // running is waited out (bounded — never race the
        // replacement), and when no update has ever
        // succeeded, or the version is stale/unknown, one
        // bounded update runs first even if a past attempt
        // failed. A clean update failure still lets the
        // download try the old extractor; only an update
        // still running at the cap stops it, with the real
        // reason on screen instead of a guessed one.
        ensureDownloaderFreshBeforeDownload(url, gen)
        var lastFailure: DownloadFailure? = null
        var engineRecovered = false
        var saveRescueTried = false
        // The client that got furthest (info read OK) is the
        // one the last resorts run on (v3.47) — not the
        // default null client, whose web set needs a JS
        // runtime/PO token this app cannot supply.
        var fallbackClientIndex = 0
        var previousRawError: String? = null
        for (clientIndex in
            YoutubeClients.DOWNLOAD_ORDERED.indices) {
            try {
                return attemptDownload(
                    url, clientIndex, progressPrefix, gen,
                    category, snapshot,
                    options = YoutubeClients.attemptOptions(
                        clientIndex, previousRawError,
                        hasCookies =
                            CookiePlatform.forUrl(url)?.let {
                                cookieStore.hasCookiesFor(it)
                            } ?: false,
                    ),
                    onInfoSuccess = {
                        fallbackClientIndex = clientIndex
                    },
                )
            } catch (e: DownloadFailure) {
                lastFailure = e.withClient(clientIndex)
                val raw = e.details ?: e.message ?: ""
                previousRawError = raw
                // Broken engine bundle (v3.36): no client or
                // fallback can succeed, but re-initialising
                // the engine once can. Retry this client on
                // the repaired engine; a second failure is
                // reported with its real engine-broken cause.
                if (!engineRecovered &&
                    classifyDownloadError(raw) ==
                    DownloadErrorKind.ENGINE_BROKEN
                ) {
                    engineRecovered = true
                    if (recoverEngine()) {
                        try {
                            return attemptDownload(
                                url, clientIndex,
                                progressPrefix, gen, category,
                                snapshot,
                            )
                        } catch (e2: DownloadFailure) {
                            lastFailure =
                                e2.withClient(clientIndex)
                            throw lastFailure!!
                        }
                    }
                    throw lastFailure!!
                }
                // v2.91: not only the narrow player-client list
                // retries — a bot check, a 403 or a format the
                // first client cannot serve often works on the
                // next client. Only a cause that fails the same
                // way everywhere stops here (see shouldRetryDownload).
                // Postprocessing (v3.47): same ffmpeg on
                // every client, so stop the client loop and
                // go straight to plain/native below instead
                // of re-downloading per client — and instead
                // of throwing before those fallbacks run.
                // Save-folder rescue (v3.50): the chosen
                // folder stopped the save (full or
                // unwritable). One plain/native try in the
                // internal folder — no conversion, no
                // thumbnail step — before reporting the
                // storage/save-path failure. Nothing is
                // deleted; partials in the old folder stay
                // for resume.
                val rescueDir = rescueSaveDir()
                if (shouldRescueSaveFolder(
                        classifyDownloadError(raw),
                        saveRescueTried,
                        rescueDir != null,
                    ) &&
                    // v4.53 Core 3: an estimate block
                    // already proved the rescue folder
                    // cannot fit it either; the plain/
                    // native rescue try would only
                    // bypass the estimate and die
                    // mid-write. The honest needed-vs-
                    // free failure stands, .part kept.
                    SaveFolderPolicy.ESTIMATE_MARKER !in raw
                ) {
                    saveRescueTried = true
                    musicDirOverride = rescueDir
                    SaveFolderPolicy.recordSaveEvent(
                        context, OWNER, currentSaveKind(),
                        freeBytesIn(rescueDir!!), "rescue",
                    )
                    try {
                        return attemptDownload(
                            url, clientIndex,
                            progressPrefix, gen, category,
                            snapshot,
                            plain = true,
                            native = true,
                        )
                    } catch (e2: DownloadFailure) {
                        throw e2.withClient(clientIndex)
                    }
                }
                if (classifyDownloadError(raw) ==
                    DownloadErrorKind.POSTPROCESSING
                ) {
                    break
                }
                val canRetry = clientIndex + 1 <
                    YoutubeClients.DOWNLOAD_ORDERED.size &&
                    shouldRetryDownload(raw)
                if (!canRetry) throw lastFailure!!
                // Anti-block pause (v3.31): hammering the next
                // client instantly makes a bot-check/429 worse.
                // Bounded, and delay() honours cancellation.
                // v4.29: null means STOP, never "no delay".
                // Past the retry bound, or a server wait
                // longer than the safe in-process cap, the
                // next client/plain/native attempt would
                // hammer the same bot-check/403/429. The
                // queue auto-retry may decide later with
                // its own delay; this attempt ends honestly.
                val retryDelayMs = AntiBlockPolicy.retryDelayMs(
                    classifyDownloadError(raw),
                    attempt = clientIndex + 1,
                    retryAfterSec =
                        AntiBlockPolicy.parseRetryAfterSec(raw),
                ) ?: throw lastFailure!!
                delay(retryDelayMs)
            }
        }
        // Last resorts, in order (v3.21 — Babar reported this
        // fault twice: preview plays, net fine, download
        // "could not finish"):
        //  1. plain: no thumbnail/metadata embedding, in case
        //     embedding or converting the cover broke it;
        //  2. native: no audio conversion at all — the exact
        //     stream preview just played, saved as-is. If
        //     ffmpeg conversion was the failure, this lands
        //     the song instead of another generic error.
        // A storage failure reaches neither: it stopped above
        // with its real name (shouldRetryDownload is false).
        val lastRaw = lastFailure?.details ?: lastFailure?.message ?: ""
        // Update-then-retry (v3.31): every client blocked
        // and yt-dlp not fresh — a player/extractor change
        // is the likely cause, so refresh the downloader
        // once and try again before the plain/native
        // fallbacks. A fresh yt-dlp skips this entirely.
        if (AntiBlockPolicy.shouldUpdateYtdlpFirst(
                classifyDownloadError(lastRaw),
                System.currentTimeMillis(),
                settings.lastYtdlpUpdateCheck,
            )
        ) {
            when (updateYtdlpForBlock()) {
                YtdlpUpdateOutcome.UPDATED -> {
                    try {
                        return attemptDownload(
                            url,
                            fallbackClientIndex,
                            progressPrefix,
                            gen,
                            category,
                            snapshot,
                            onInfoSuccess = { },
                        )
                    } catch (e: DownloadFailure) {
                        lastFailure =
                            e.withClient(fallbackClientIndex)
                        if (!shouldTryPlainFallback(
                                e.details ?: e.message ?: "",
                            )
                        ) throw lastFailure!!
                    }
                }
                // Still replacing the extractor at the cap:
                // plain/native would race it, so stop with
                // the real reason (v3.48).
                YtdlpUpdateOutcome.STILL_RUNNING ->
                    throw downloaderUpdatingFailure(
                        fallbackClientIndex,
                    )
                // Clean failure / another download active:
                // the old extractor is intact, fall through
                // to plain/native as before.
                else -> Unit
            }
        }
        if (shouldTryPlainFallback(
                lastFailure?.details ?: lastFailure?.message ?: "",
            )
        ) {
            try {
                return attemptDownload(
                    url,
                    fallbackClientIndex,
                    progressPrefix,
                    gen,
                    category,
                    snapshot,
                    plain = true,
                )
            } catch (e: DownloadFailure) {
                val raw = e.details ?: e.message ?: ""
                if (!shouldTryPlainFallback(raw)) {
                    throw e.withClient(fallbackClientIndex)
                }
                return attemptDownload(
                    url,
                    fallbackClientIndex,
                    progressPrefix,
                    gen,
                    category,
                    snapshot,
                    plain = true,
                    native = true,
                )
            }
        }
        throw lastFailure ?: DownloadFailure(
            context.getString(R.string.err_download_generic),
            null,
        )
    }

    /**
     * Honest space preflight (v3.21): a song plus its
     * conversion temporary needs headroom; discovering a
     * full disk mid-download produced the generic error
     * Babar kept seeing. Returns free bytes, or -1 unknown.
     */
    private fun freeBytesHere(): Long =
        // mkdirs first, StatFs at filesDir (v3.53): never
        // measure a directory that may not exist yet.
        SaveFolderPolicy.freeBytesIn(context, musicDir)

    private suspend fun attemptDownload(
        url: String,
        clientIndex: Int,
        progressPrefix: String?,
        gen: Int,
        category: ContentCategory?,
        snapshot: QueueDownloadOptions.Snapshot,
        plain: Boolean = false,
        native: Boolean = false,
        options: YoutubeClients.AttemptOptions =
            YoutubeClients.AttemptOptions(
                clearPlayerCache = false,
                forceM4aSelector = false,
                noCheckCertificates = false,
            ),
        onInfoSuccess: () -> Unit = {},
    ): String {
        val client =
            YoutubeClients.DOWNLOAD_ORDERED[clientIndex]
        // Snapshot format (v3.40): the format/quality pair the
        // user had chosen when this job was submitted.
        val format = snapshot.quality.audioFormat
        val selector = DownloadFormatPolicy.selector(
            native || options.forceM4aSelector, format,
        )
        // Fresh extraction every attempt (v3.54): both
        // requests below are built anew from the watch
        // URL, so an expired stream URL from a failed
        // client can never be replayed. Cookies ride
        // normal attempts through applyCookies, but never
        // a no-check-certificates attempt (v4.04 defence
        // in depth); the raw log is scrubbed before
        // Details ever shows it.
        fun requestWithSafeCookies(): YoutubeDLRequest =
            if (options.noCheckCertificates) {
                YoutubeDLRequest(url)
            } else {
                applyCookies(YoutubeDLRequest(url), url)
            }
        fun YoutubeDLRequest.withAttemptOptions():
            YoutubeDLRequest = apply {
            if (options.clearPlayerCache) {
                addOption("--rm-cache-dir")
            }
            if (options.noCheckCertificates) {
                addOption("--no-check-certificates")
            }
        }
        val infoRequest = requestWithSafeCookies()
            .addOption("--no-playlist")
            // Same selector as the download (v3.47): without
            // -f, yt-dlp's default video+audio selector fails
            // on SABR sessions ("Requested format is not
            // available") before the download even starts,
            // while preview — which always sent bestaudio —
            // played fine. That was the reported fault shape.
            .addOption("-f", selector)
            .apply {
                YoutubeClients.extractorArgs(client)?.let { args ->
                    addOption("--extractor-args", args)
                }
            }
            .withAttemptOptions()
        val info = fetchInfo(infoRequest, url)
        onInfoSuccess()
        val videoId = info.id
        if (videoId.isNullOrBlank()) {
            throw DownloadFailure(
                context.getString(R.string.err_video_unreadable), null,
            )
        }
        val title = info.fulltitle ?: info.title ?: "Unknown song"
        // v4.53 Core 3: estimate preflight with the
        // job snapshot's fixed bitrate. Native mode
        // (original stream, unknown size) and M4A
        // best ("0") skip; live/unknown duration
        // skips inside the policy.
        storageEstimateOrThrow(
            durationSec = info.duration.toLong(),
            bitrateKbps = if (native) {
                null
            } else {
                SaveFolderPolicy.bitrateKbps(
                    snapshot.quality.bitrate,
                )
            },
            identity = DownloadIntegrity
                .OutputIdentity.prefix(videoId),
            dir = musicDir,
        )
        val request = requestWithSafeCookies()
            .addOption("--no-playlist")
            .apply {
                YoutubeClients.extractorArgs(client)?.let { args ->
                    addOption("--extractor-args", args)
                }
            }
            .withAttemptOptions()
            // Explicit best-audio format: never leave yt-dlp to
            // pick a video+audio merge for a song download.
            // Native mode (v3.21 last resort) prefers the m4a
            // stream preview plays and skips conversion below.
            .addOption("-f", selector)
            .apply {
                if (!native) {
                    addOption("-x")
                }
            }
            // Resume a kept .part from a failed/crashed attempt
            // instead of restarting from zero (see DownloadQueue).
            .addOption("--continue")
            .apply {
                if (!native) {
                    addOption("--audio-format", format)
                    addOption(
                        "--audio-quality", snapshot.quality.bitrate,
                    )
                }
            }
            .apply {
                if (!plain) {
                    addOption("--write-thumbnail")
                    addOption("--convert-thumbnails", "jpg")
                }
            }
            .apply {
                // Naam/artist aur tasveer file ke ANDAR bhi embed karo,
                // taake doosre player mein khulay to wahan bhi dikhay —
                // sirf app ki library tak mehdood na rahay. Upar wala
                // --write-thumbnail phir bhi rehne do: write+embed dono
                // hon to alag .jpg disk par rehti hai, jo finishDownload
                // library ke liye dhoondta hai; aur jpg mein convert
                // shuda thumbnail hi mp3/m4a cover art ban sakta hai.
                // Guard: thumbnail embed sirf kuch formats mein hota
                // hai (mp3, m4a/mp4, ogg/opus/flac, mkv/mka) — kisi
                // aur format par yt-dlp postprocessing error de kar
                // poora download fail kar deta hai. Settings mein sirf
                // mp3/m4a hain (dono supported), lekin agar kabhi koi
                // aur format aa jaye to bina tag ke download ho jaye,
                // fail na ho.
                // Embed only for a single song, not playlist songs.
                if (!plain &&
                    format.lowercase() in setOf("mp3", "m4a")
                ) {
                    addOption("--embed-metadata")
                    addOption("--embed-thumbnail")
                    // Strip "[Official Video]"-style clutter from the
                    // embedded title tag; the library title is cleaned
                    // the same way in finishDownload.
                    addOption(
                        "--replace-in-metadata",
                        "title:(?i)\\s*[\\[(](official\\s+(music\\s+)?video|official\\s+audio|lyrics?|hd|4k)[\\])]:",
                    )
                }
            }
            // Deterministic name: <videoId>.mp3 / <videoId>.jpg — easy to find again.
            .addOption("-o", File(musicDir, "%(id)s.%(ext)s").absolutePath)
        // v4.50 Core 2+3: seed usage from this song's
        // kept .part (fresh first tick counts whole,
        // resumed only beyond kept) and register the
        // exact output identity on the running task
        // for the cancel sweep. Playlist entries reach
        // here one at a time, so each registers as it
        // begins.
        seedUsageTracker(
            OWNER,
            downloadDirs(),
            DownloadIntegrity.OutputIdentity.prefix(videoId),
            activeTaskRef,
        )
        try {
            applyDataSaverSpeedLimit(request)
        } catch (error: Throwable) {
            // v4.29: setup threw after the cookie lease was
            // taken and before any process/callback existed.
            releaseCookies(request)
            throw error
        }
        val (exitCode, rawError) = runDownload(
            request, (progressPrefix ?: "") + title, gen, url = url,
        )
        if (exitCode != 0) {
            throw DownloadFailure(friendlyErrorMessage(rawError, url), rawError)
        }
        return finishDownload(
            videoId, info, format, gen, category,
            qualityLabelOverride = if (native) {
                context.getString(R.string.quality_original_audio)
            } else {
                snapshot.quality.libraryLabel
            },
        )
    }

    /**
     * Bounded info fetch for TikTok/Facebook (v4.12):
     * same hard cap as YouTube; returns info or raw
     * error text, never hangs the queue slot forever.
     */
    internal suspend fun fetchInfoBounded(
        request: YoutubeDLRequest,
        url: String,
    ): Pair<VideoInfo?, String?> = try {
        fetchInfo(request, url) to null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null to (e.message ?: "")
    }

    private suspend fun fetchInfo(
        request: YoutubeDLRequest,
        url: String? = null,
    ): VideoInfo {
        // Bounded waits (v3.07): socket timeout on the request
        // plus a hard cap, so a stalled info fetch fails with
        // timed-out wording instead of holding the download
        // slot (song or podcast episode) forever. getInfo has
        // no process handle; a late callback is dropped by
        // the isActive guard below.
        request.withNetworkTimeouts(NetworkTimeouts.Kind.METADATA)
        // v4.24: timeout/cancel stops waiting, not the
        // process. The orphan stays an extractor user and
        // keeps its cookie lease until the actual callback.
        val orphan = ExtractorUsers.beginInfo()
        try {
            return withTimeoutOrNull(NetworkTimeouts.INFO_CAP_MS) {
                fetchInfoUnbounded(request, url) {
                    orphan.finish()
                    releaseCookies(request)
                }
            } ?: run {
                orphan.abandon()
                throw DownloadFailure(
                    context.getString(
                        R.string.err_timed_out_try_again,
                    ),
                    NetworkTimeouts.TIMEOUT_MARKER,
                )
            }
        } catch (e: CancellationException) {
            orphan.abandon()
            throw e
        }
    }

    private suspend fun fetchInfoUnbounded(
        request: YoutubeDLRequest,
        url: String? = null,
        onActualCallback: () -> Unit,
    ): VideoInfo =
        suspendCancellableCoroutine { cont ->
            // getInfo hands back no process handle to cancel; the
            // isActive guard drops a late callback, and a cancelled
            // coroutine never goes on to start the download.
            try {
                YoutubeDL.getInfo(
                    request = request,
                    onSuccess = { info ->
                        onActualCallback()
                        if (cont.isActive) cont.resume(info)
                    },
                    onError = { error ->
                        onActualCallback()
                        if (cont.isActive) {
                            cont.resumeWithException(
                                DownloadFailure(
                                    friendlyError(error, url),
                                    error.message,
                                ),
                            )
                        }
                    },
                )
            } catch (e: Throwable) {
                // Synchronous refusal: no callback is coming,
                // so the lease/user release here is truthful.
                onActualCallback()
                throw e
            }
        }

    /** Runs one yt-dlp download; returns its exit code and raw stderr. */
    private suspend fun runDownload(
        request: YoutubeDLRequest,
        progressTitle: String,
        gen: Int,
        targetState: MutableStateFlow<DownloadState> = _state,
        isCurrent: () -> Boolean = { gen == generation },
        onJob: (Job) -> Unit = { currentJob = it },
        onProgress: ((Float, Long) -> Unit)? = null,
        usageOwner: String = OWNER,
        url: String? = null,
    ): Pair<Int, String> = suspendCancellableCoroutine { cont ->
        // Socket-inactivity timeout + bounded retries (v3.07),
        // no total cap: a slow-but-moving download (song or
        // podcast episode) may take as long as it flows, a
        // stalled one fails and --continue resumes it.
        request.withNetworkTimeouts(NetworkTimeouts.Kind.DOWNLOAD)
        val orphan = ExtractorUsers.beginProcess()
        val job = startExtractorProcess(orphan, request) {
            YoutubeDL.download(
            request = request,
            progressCallBack = { percent, bytes, status ->
                // Called on a background thread; StateFlow is thread-safe.
                // The generation guard keeps a late progress tick
                // from reviving the Downloading state after a cancel.
                if (isCurrent()) {
                    // Measured usage for the data-saver budget:
                    // only new progress bytes, only on a counted
                    // connection (see recordProgressUsage).
                    recordProgressUsage(usageOwner, bytes)
                    targetState.value = DownloadState.Downloading(
                        progressTitle, percent, bytes, status,
                        videoId = youtubeVideoIdFromUrl(url),
                    )
                    onProgress?.invoke(percent, bytes)
                }
            },
            onStartProcess = { },
            onEndProcess = { response ->
                orphan.finish()
                releaseCookies(request)
                if (cont.isActive) {
                    cont.resume(response.exitCode to (response.err ?: ""))
                }
            },
            onError = { error ->
                orphan.finish()
                releaseCookies(request)
                if (cont.isActive) {
                    cont.resumeWithException(
                        DownloadFailure(friendlyError(error, url), error.message),
                    )
                }
            },
            )
        }
        onJob(job)
        cont.invokeOnCancellation {
            job.cancel()
            // Lease/user release at the actual callback.
            orphan.abandon()
        }
    }

    /**
     * Publish gate (v4.50 Core 4): fresh tombstone +
     * entry-status recheck for the running job's
     * exact AI origin, read at publish time — a
     * Remove/delete during the download blocks the
     * publish even if its cancel raced the finish.
     * An unreadable AI record fails closed for an
     * AI job (a deleted song must never land on a
     * guess); a manual copy is never gated here.
     */
    private fun aiPublishBlockedNow(
        title: String,
        artist: String,
        durationSec: Long,
    ): Boolean {
        val task = activeTaskRef ?: return false
        val origin = task.aiOrigin ?: return false
        if (task.manualAsk) return false
        val entries = runCatching {
            com.offerpk.musicdownloader.ai
                .AiSongsStore(context).loadChecked()
                ?.entries
        }.getOrNull() ?: return true
        val tombstones = runCatching {
            com.offerpk.musicdownloader.ai
                .AiGeminiIdeasStore(context)
                .loadChecked()?.tombstones
        }.getOrNull() ?: return true
        return com.offerpk.musicdownloader.ai
            .AiSongsPolicy.aiPublishBlocked(
                origin = origin,
                manualAsk = task.manualAsk,
                entries = entries,
                tombstones = tombstones,
                title = title,
                artist = artist,
                durationSec = durationSec,
            )
    }

    /** Adds the downloaded file to the library; returns the song title. */
    private suspend fun finishDownload(
        videoId: String,
        info: VideoInfo,
        format: String,
        gen: Int,
        categoryOverride: ContentCategory?,
        qualityLabelOverride: String? = null,
    ): String {
        val audioFile = findAudioFile(videoId, format)
            ?: throw DownloadFailure(
context.getString(R.string.err_file_missing_song),
                "integrity=MISSING videoId=$videoId",
            )
        // Integrity gate, BEFORE the category move, the public
        // publish and the library insert: exit code 0 does not
        // prove the file is whole. A truncated/unreadable file is
        // quarantined (renamed, never deleted) so it cannot enter
        // the library and a retry downloads fresh instead of
        // yt-dlp reporting "already downloaded" for the corrupt
        // copy. An existing library row is left untouched here;
        // the retry replaces the file and the row together.
        val integrity = withContext(Dispatchers.IO) {
            DownloadIntegrity.verify(
                audioFile,
                expectedDurationSec = info.duration.toLong(),
                isVideo = false,
            )
        }
        if (!integrity.ok) {
            withContext(Dispatchers.IO) {
                DownloadIntegrity.quarantine(audioFile)
            }
            throw DownloadFailure(
                context.getString(integrity.userMessageRes(isVideo = false)),
                integrity.details(),
            )
        }
        // v4.30 data-saver final flush (tail bytes).
        flushUsage(OWNER, audioFile.length())
        // Newest thumbnail wins (jpg breaks ties): on a re-download the
        // old .webp can still be sitting next to the fresh .jpg.
        val thumb = THUMBNAIL_EXTENSIONS
            .map { File(musicDir, "$videoId.$it") }
            .filter { it.exists() }
            .maxWithOrNull(
                compareBy<File> { it.lastModified() }
                    .thenBy { it.extension.lowercase() == "jpg" },
            )
        var title = MetadataCleaner.cleanTitle(
            info.fulltitle ?: info.title ?: audioFile.nameWithoutExtension,
        )
        var uploader = MetadataCleaner.cleanArtist(info.uploader)
        // v4.13: every live copy, exact section only.
        // Explicit chip wins; auto preserves a sole
        // Naat/Qawwali copy, else classifies. Another
        // section's row is never merged or moved.
        val existingCopies =
            repository.getSongsByVideoId(videoId)
        // Strict (v4.51 Core 8): only a known
        // Naat/Qawwali sole copy preserves its
        // section. An unknown-category copy is not
        // "non-Songs" evidence and never reads as
        // Songs through a lenient parse; the
        // classifier decides, as for a fresh title.
        val soleNonSongs = existingCopies
            .filter {
                ContentCategory.parseStrict(it.category)
                    ?.let { known ->
                        known != ContentCategory.SONGS
                    } == true
            }
            .takeIf { it.size == 1 && existingCopies.size == 1 }
            ?.first()
        val category = categoryOverride
            ?: nextDownloadCategory
            ?: soleNonSongs?.let {
                ContentCategory.parseStrict(it.category)
            }
            ?: ContentCategoryClassifier.classify(
                info.fulltitle ?: info.title ?: "",
                info.uploader ?: "",
            )
        val existing = ExactCategoryCopyPolicy.exactCopy(
            existingCopies, category.name,
        )
        if (categoryOverride == null) nextDownloadCategory = null
        // Pre-download edited metadata (v4.63 slice B):
        // exact videoId + exact section only, so an edit
        // confirmed for Songs can never rename the Naat or
        // Qawwali copy, and an auto-classified landing in a
        // different section keeps the source values. The
        // user's confirmed title/artist win over the messy
        // upload values everywhere below (public file name,
        // publish, library row); album is applied to the
        // row after the merge. No edit = source truth,
        // exactly as before.
        val editedMetadata = SongsMetadataPreview.lookup(
            settings.pendingEditedMetadata,
            videoId,
            category,
            System.currentTimeMillis(),
        )
        if (editedMetadata != null) {
            title = editedMetadata.title
            uploader = editedMetadata.artist
        }
        // Publish gate (v4.50 Core 4), BEFORE the
        // category move, the public publish and the
        // library insert: a fresh tombstone/REMOVED
        // verdict for this exact AI origin blocks the
        // landing — the private file stays where it
        // is (zero deletion), no row is added, and
        // the state ends as a cancel, never Done.
        if (aiPublishBlockedNow(
                title, uploader,
                info.duration.toLong(),
            )
        ) {
            if (gen == generation) {
                _state.value = DownloadState.Idle
            }
            throw CancellationException()
        }
        // Category subfolder (Songs/Naat/Qawwali) so car USB/media
        // browsers never mix sections. Move is best-effort.
        val categoryDir = File(musicDir, category.folder).apply { mkdirs() }
        val movedAudio = File(categoryDir, audioFile.name)
        // v3.37: temp-copy + verify + rename (see
        // CategoryCopyGuard.safeMove) — a failed copy can no
        // longer truncate/delete the previous category copy
        // the library row still points at.
        val sourceLength = audioFile.length()
        val finalAudio = CategoryCopyGuard.safeMove(audioFile, movedAudio)
        // Size proof is read BEFORE the tag write below,
        // which legitimately changes the file length.
        val safeMoveSizeMatch =
            finalAudio.isFile && finalAudio.length() == sourceLength
        // Edited metadata into the mp3 tag too (v4.63 slice
        // B), before the public publish so the published
        // copy carries it. The tag writer only replaces the
        // ID3 region and leaves the original untouched on
        // failure; year/genre the download embedded are
        // carried over, never dropped by an edit that never
        // showed them. Best-effort: the library row below
        // is the confirmed save either way, and a non-mp3
        // file is library-only, as in the metadata editor.
        if (editedMetadata != null && finalAudio.isFile) {
            runCatching {
                val embedded =
                    MetadataTagWriter.readMp3Metadata(finalAudio)
                MetadataTagWriter.writeMp3Metadata(
                    finalAudio,
                    TrackMetadata(
                        title = editedMetadata.title,
                        artist = editedMetadata.artist,
                        album = editedMetadata.album
                            ?: embedded?.album,
                        year = embedded?.year,
                        genre = embedded?.genre,
                    ),
                )
            }
        }
        // Publish to public Music/MusicDownloader/<Category> so other
        // players see the song, sections never mix in external
        // browsers, and uninstalling the app does not delete it. On
        // any failure the publisher returns null and the private
        // category file is used — the song is never lost. The
        // public copy is named "<Title> [<videoId>]" (v3.11) so
        // folder browsers and car USB show the song, not a bare
        // id; the private file keeps its deterministic id name.
        // v4.50 Enh 4: one titled display name for the
        // publish AND its pending record, so a retry at
        // next start republishes under the same name
        // instead of the bare private "<videoId>.mp3".
        val publicDisplayName = PublicFileName.displayName(
            title = title,
            idToken = videoId,
            extension = finalAudio.extension,
        )
        val published = withContext(Dispatchers.IO) {
            MediaStorePublisher.publish(
                context, finalAudio, isVideo = false,
                title = title, artist = uploader, subfolder = category.folder,
                displayName = publicDisplayName,
            )
        }
        // Re-download protection (v2.94): merge into the existing
        // row instead of replacing it, so playlist membership,
        // bookmarks/chapters/notes, lyrics, favourite, play
        // count, custom cover and edited metadata all survive.
        // addSong updates an existing row in place (no REPLACE
        // insert, whose cascade delete wiped those references).
        val mergedSong = RedownloadProtection.merge(
            existing = existing,
            fresh = RedownloadProtection.Downloaded(
                videoId = videoId,
                title = title,
                uploader = uploader,
                // Source duration first; the verified file's own
                // duration when the source reported none.
                durationSec = info.duration.toLong().takeIf { it > 0L }
                    ?: integrity.durationSec,
                filePath = (published ?: finalAudio).absolutePath,
                thumbnailPath = thumb?.absolutePath,
                qualityLabel = qualityLabelOverride ?: qualityLabel(),
                sourceHash = sourceHashFor(videoId),
                category = category.name,
            ),
            now = System.currentTimeMillis(),
        )
        // The confirmed pre-download edit wins on the row
        // itself (v4.63 slice B): the merge above keeps an
        // older library edit's title/artist on a re-download,
        // but this edit was confirmed just now for THIS
        // download. Album blank in the preview means "not
        // set", so an existing album is kept, never erased
        // by a field the source never filled.
        val song = if (editedMetadata != null) {
            mergedSong.copy(
                title = editedMetadata.title,
                uploader = editedMetadata.artist,
                album = editedMetadata.album ?: mergedSong.album,
            )
        } else {
            mergedSong
        }
        // Publish not proven (R1): private file stays the
        // library path, the failure is recorded and retried
        // at next app start — never silent, never deleted.
        if (published == null) {
            PendingPublish.record(
                context,
                PendingPublish.Entry(
                    privatePath = finalAudio.absolutePath,
                    isVideo = false,
                    categoryFolder = category.folder,
                    engine = OWNER,
                    atMs = System.currentTimeMillis(),
                    displayName = publicDisplayName,
                    title = title,
                    artist = uploader,
                ),
            )
            SaveFolderPolicy.recordSaveEvent(
                context, OWNER, currentSaveKind(),
                freeBytesIn(musicDir), "publish-failed",
                detail = MediaStorePublisher.lastFailureEvidence,
            )
        }
        // Cancelled while finishing: do not add the song or flip
        // the state over whatever the queue started next.
        if (gen != generation) throw CancellationException()
        // Publish gate recheck (v4.50 Core 4): a
        // Remove/delete that landed during the public
        // publish still keeps the song out of the
        // library; nothing is deleted here either.
        if (aiPublishBlockedNow(
                title, uploader, song.durationSec,
            )
        ) {
            if (gen == generation) {
                _state.value = DownloadState.Idle
            }
            throw CancellationException()
        }
        repository.addSong(song)
        // The edit has landed on the row: consume only its
        // own store line (v4.63 slice B). Other sections'
        // lines for the same video stay for their downloads.
        if (editedMetadata != null) {
            settings.pendingEditedMetadata =
                SongsMetadataPreview.remove(
                    settings.pendingEditedMetadata,
                    videoId,
                    category,
                )
        }
        // Done gate (R1): file, size, integrity, move and
        // library row all proven, else the true reason —
        // the file and row stay, nothing is deleted.
        val doneBlock = SaveFolderPolicy.doneGate(
            fileExists = finalAudio.isFile,
            fileLength = finalAudio.length(),
            integrityOk = integrity.ok,
            safeMoveSizeMatch = safeMoveSizeMatch,
            libraryRowPresent = ExactCategoryCopyPolicy
                .exactCopy(
                    repository.getSongsByVideoId(videoId),
                    category.name,
                ) != null,
        )
        if (doneBlock != null) {
            throw DownloadFailure(
                context.getString(R.string.err_file_missing_song),
                "doneGate=$doneBlock " + saveEvidenceLine(category),
            )
        }
        // Square cover for library/car displays + tell MediaStore so
        // system music apps see the file and its artwork at once.
        // Both are best-effort: a tagging/scan failure never loses
        // the downloaded song or its library row.
        thumb?.let { squareThumbnail(it) }
        MediaScannerConnection.scanFile(
            context,
            arrayOf(finalAudio.absolutePath),
            null,
            null,
        )
        // Only now — new file found and the row points at it — remove
        // leftovers from a previous download in another format. A
        // failed download never reaches here, so the old file stays.
        deleteStaleFiles(videoId, keepAudio = finalAudio, keepThumb = thumb)
        // Library now points at the public file — the private
        // original is only deleted after that, and only
        // behind a hash identity proof (v4.43, Core 1): a
        // same-size older file under the requested name is
        // not proof, and without proof the private copy
        // stays (zero deletion). The row already points at
        // the published path either way.
        if (PendingPublish.privateCopyMayDelete(
                published, finalAudio,
            )
        ) {
            finalAudio.delete()
        }
        // Stale wrong-category copies (v2.99): an earlier copy
        // of this song in another category folder (private, or
        // published public) used to stay there — a Naat in the
        // Songs folder for car USB / folder browsers. Move it
        // (never delete) to MovedDuplicates now that the row
        // points at the correct-category copy.
        // v4.13: another live section copy is intentional;
        // relocation must not quarantine it.
        if (!ExactCategoryCopyPolicy.hasOtherLiveCategory(
                existingCopies, category.name,
            )
        ) {
            withContext(Dispatchers.IO) {
                CategoryCopyGuard.relocatePrivateCopies(
                    categoryDirs = ContentCategory.entries.map {
                        File(musicDir, it.folder)
                    },
                    correctDir = categoryDir,
                    quarantineDir = File(
                        musicDir,
                        CategoryCopyGuard.QUARANTINE_FOLDER,
                    ),
                    idToken = videoId,
                    keepPath = song.filePath,
                )
                MediaStorePublisher
                    .relocateStaleCategoryCopies(
                        context = context,
                        isVideo = false,
                        idToken = videoId,
                        correctSubfolder = category.folder,
                        categoryFolders =
                            ContentCategory.entries.map {
                                it.folder
                            },
                        keepPath = song.filePath,
                    )
            }
        }
        return song.title
    }

    private fun findAudioFile(videoId: String, format: String): File? {
        // Newest match wins, exact format breaks ties. On a format
        // change (mp3 -> m4a) the old file is still in the folder
        // until cleanup, so "first match" could hand back the old
        // file — and cleanup would then delete the new one. yt-dlp
        // may also keep a different container than requested, hence
        // the wider extension set.
        return musicDir.listFiles()
            ?.filter {
                it.nameWithoutExtension == videoId &&
                    it.extension.lowercase() in AUDIO_EXTENSIONS
            }
            ?.maxWithOrNull(
                compareBy<File> { it.lastModified() }
                    .thenBy { it.extension.equals(format, ignoreCase = true) },
            )
    }

    /**
     * Deletes this song's audio/thumbnail files in other formats
     * (e.g. the old .mp3 and .webp after an .m4a re-download).
     * [keepAudio] and [keepThumb] — the files just downloaded and
     * now referenced by the library row — are never deleted.
     * Best effort: a file that cannot be deleted is just a leftover.
     */
    private fun deleteStaleFiles(videoId: String, keepAudio: File, keepThumb: File?) {
        val keepNames = setOfNotNull(keepAudio.name, keepThumb?.name)
        musicDir.listFiles()?.forEach { file ->
            if (file.name in keepNames || file.nameWithoutExtension != videoId) {
                return@forEach
            }
            val extension = file.extension.lowercase()
            val staleAudio = extension in AUDIO_EXTENSIONS
            // Only prune thumbnails when a fresh one is in hand; if
            // none was saved, whatever is there stays untouched.
            val staleThumb = keepThumb != null && extension in THUMBNAIL_EXTENSIONS
            if (staleAudio || staleThumb) file.delete()
        }
    }

    /** yt-dlp --audio-quality value for the saved quality choice. */
    private fun qualityBitrate(): String = when (settings.downloadQuality) {
        SettingsStore.QUALITY_MP3_128 -> "128K"
        SettingsStore.QUALITY_MP3_320 -> "320K"
        else -> "0" // M4A / original best audio
    }

    private fun qualityLabel(): String = when (settings.downloadQuality) {
        SettingsStore.QUALITY_MP3_128 -> "128k MP3"
        SettingsStore.QUALITY_MP3_320 -> "320k MP3"
        else -> "M4A"
    }

    /** Centre-crop the cover to a square (max 600px) in place. */
    private fun squareThumbnail(file: File) {
        try {
            // v4.07: remote thumbnails can declare huge
            // dimensions in a tiny file; bounds-decode first
            // and sample down so decode cannot OOM the app.
            val bounds = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val opts = BitmapFactory.Options().apply {
                inSampleSize = thumbnailSampleSize(
                    bounds.outWidth, bounds.outHeight,
                )
            }
            val bitmap = BitmapFactory.decodeFile(
                file.absolutePath, opts,
            ) ?: return
            val side = minOf(bitmap.width, bitmap.height)
            if (side <= 0) return
            val cropped = Bitmap.createBitmap(
                bitmap,
                (bitmap.width - side) / 2,
                (bitmap.height - side) / 2,
                side,
                side,
            )
            val scaled = if (side > 600) {
                Bitmap.createScaledBitmap(cropped, 600, 600, true)
            } else {
                cropped
            }
            file.outputStream().use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 90, out)
            }
        } catch (e: Exception) {
            Log.w("DownloadEngine", "Square cover failed, keeping original", e)
        }
    }

    /**
     * YouTube changes its player often — check for a newer
     * yt-dlp once a day (v3.06). Only a completed update
     * stamps the 24-hour clock; a failure stamps the short
     * backoff instead, so the next launch after an hour
     * retries by itself instead of being locked out for a
     * day with no way to force it.
     */
    /**
     * Tasks using the extractor right now (v3.48): queue
     * downloads plus a podcast episode, which does not ride
     * the queue — an update must not replace yt-dlp under
     * either.
     */
    private fun extractorUsersCount(): Int =
        DownloadQueue.activeCount() +
            // v4.24: timeout/watchdog orphans still use
            // the binary until their actual callback.
            ExtractorUsers.activeCount() +
            ExtractorUsers.orphanUpdateCount() +
            if (_podcastDownloadState.value is
                DownloadState.FetchingInfo ||
                _podcastDownloadState.value is
                DownloadState.Downloading
            ) {
                1
            } else {
                0
            }

    /**
     * Live gate truth for an extractor update nobody
     * tapped for directly (v4.48 Core 4): schedule
     * window (v4.51), Wi-Fi-only, budget pause and
     * the effective speed cap, read fresh. A song's
     * Download Now Anyway grant is never consulted
     * here — the grant is for that song, and the
     * update must not spend metered data (unmeasured
     * in the usage ledger) under it. Deferring
     * consumes neither update stamp; the manual
     * "Update downloader now" tap never asks here.
     */
    private fun extractorUpdateGateNow(
        jobWifiOnly: Boolean = false,
    ): YtdlpUpdatePolicy.ExtractorUpdateGate {
        val metered = isMeteredConnection()
        val now = java.util.Calendar.getInstance()
        return YtdlpUpdatePolicy.extractorUpdateGate(
            wifiOnlyEnabled = settings.wifiOnlyDownloads ||
                jobWifiOnly,
            metered = metered,
            budgetPaused = budgetStatus().decision ==
                BudgetDecision.PAUSE,
            speedCapKbPerSec = DownloadDataSaver
                .effectivePerDownloadKbPerSec(
                    globalKbPerSec = settings
                        .downloadGlobalSpeedLimitKbPerSec,
                    perDownloadKbPerSec = settings
                        .downloadPerDownloadSpeedLimitKbPerSec,
                    activeDownloads = 1,
                    metered = metered,
                    wifiUnlimited =
                        settings.wifiUnlimitedDataSaver,
                ),
            scheduleWait = DownloadScheduler
                .maintenanceScheduleWait(
                    config = settings
                        .downloadScheduleConfig(),
                    minuteOfDay = now.get(
                        java.util.Calendar.HOUR_OF_DAY,
                    ) * 60 + now.get(
                        java.util.Calendar.MINUTE,
                    ),
                    unmeteredInternet =
                        hasUnmeteredInternet(),
                    charging = isCharging(),
                ),
        )
    }

    private fun maybeUpdateYtdlp() {
        val due = YtdlpUpdatePolicy.autoUpdateDue(
            nowMs = System.currentTimeMillis(),
            lastSuccessMs = settings.lastYtdlpUpdateCheck,
            lastFailureMs = settings.lastYtdlpUpdateFailure,
            failureCount = settings.ytdlpUpdateFailureCount,
            wifiOnlyEnabled = settings.wifiOnlyDownloads,
            metered = isMeteredConnection(),
        )
        // v4.04: Wi-Fi Only + metered leaves both clocks
        // untouched, so the update is still due on Wi-Fi.
        // v4.48 Core 4: budget pause and a live speed
        // cap defer it the same way — no stamp is
        // consumed, the next gate-open launch retries.
        if (due && extractorUpdateGateNow() ==
            YtdlpUpdatePolicy.ExtractorUpdateGate.ALLOW
        ) {
            runYtdlpUpdate()
        }
    }

    /**
     * Manual "Update downloader now" (v3.06): ignores both
     * clocks, still never runs two updates at once. The
     * outcome is shown on the Download screen instead of
     * failing silently like the automatic check used to.
     * v4.48 Core 4: the tap itself is the user's consent
     * to this update's data, so the Wi-Fi/budget/speed
     * gates that bind automatic updates do not bind it.
     */
    fun updateYtdlpNow() {
        runYtdlpUpdate()
    }

    /**
     * Preview's one-tap recovery (v3.54): after every
     * client failed with a 403/signature refusal, update
     * the engine here — no Settings trip — then retry
     * the same song once. Double-tap safe: a running
     * update or download makes this a no-op, and the
     * extractor is never replaced under another task.
     * A clean update failure still retries on the old
     * extractor; only an update still running at the
     * cap stops, with the button offered again.
     */
    fun updateEngineAndRetry(
        url: String,
        category: ContentCategory? = null,
        options: String? = null,
        // v4.57: preview's known Search title.
        heldLabel: String? = null,
    ) {
        // v4.43 (Core 3): intended category/options are
        // explicit (the preview's own routing), and a
        // gate-held waiting job is never overwritten —
        // a different waiting job means this retry is
        // held-saved behind it with its category, the
        // same job already waiting means refuse (gates
        // never bypass), and the updating state lands
        // only by CAS from the exact state observed.
        val encodedOptions = QueueDownloadOptions
            .decodeSnapshot(options)
            ?.takeIf {
                it.source == QueueDownloadOptions.Source.YOUTUBE
            }?.encode()
            ?: QueueDownloadOptions.snapshot(
                QueueDownloadOptions.Source.YOUTUBE,
                submitQuality(category),
            ).encode()
        val captured: DownloadState
        synchronized(this) {
            captured = _state.value
            when (PreviewRetryPolicy.decide(
                state = captured,
                url = url,
                category = category,
                options = encodedOptions,
                updateRunning = ytdlpUpdateRunning,
                extractorBusy = extractorUsersCount() > 0,
            )) {
                PreviewRetryPolicy.Decision.REFUSE -> return
                PreviewRetryPolicy.Decision.HELD_SAVE -> {
                    saveHeldLink(
                        OWNER, url, category, encodedOptions,
                        heldLabel = heldLabel,
                    )
                    return
                }
                PreviewRetryPolicy.Decision.START -> Unit
            }
        }
        val updating = DownloadState.Downloading(
            title = context.getString(
                R.string.download_ytdlp_updating,
            ),
            percent = -1f,
            downloadedBytes = 0L,
            status = "",
            videoId = youtubeVideoIdFromUrl(url),
        )
        if (!_state.compareAndSet(captured, updating)) {
            // A waiting job (or another writer) landed
            // first: it wins; this retry is kept in
            // the held store, never an overwrite.
            if (WaitingSlot.isWaiting(_state.value)) {
                saveHeldLink(
                    OWNER, url, category, encodedOptions,
                    heldLabel = heldLabel,
                )
            }
            return
        }
        scope.launch {
            // Explicit update-and-retry tap: the user
            // asked for this update itself (v4.48).
            when (updateYtdlpForBlock(gateExempt = true)) {
                YtdlpUpdateOutcome.STILL_RUNNING ->
                    // Only over our own updating state;
                    // a newer waiting job is untouched.
                    _state.compareAndSet(
                        updating,
                        DownloadState.Error(
                            context.getString(
                                R.string
                                    .err_downloader_updating_try_again,
                            ),
                            showUpdateEngineRetry = true,
                            videoId = youtubeVideoIdFromUrl(url),
                        ),
                    )
                else -> {
                    // A waiting job claimed the slot
                    // during the update: held-save this
                    // retry behind it instead of letting
                    // download() overwrite the slot.
                    if (!_state.compareAndSet(
                            updating, DownloadState.Idle,
                        )
                    ) {
                        if (WaitingSlot
                                .isWaiting(_state.value)
                        ) {
                            saveHeldLink(
                                OWNER, url, category,
                                encodedOptions,
                                heldLabel = heldLabel,
                            )
                        }
                    } else {
                        download(
                            url, category = category,
                            options = encodedOptions,
                            heldLabel = heldLabel,
                        )
                    }
                }
            }
        }
    }

    /** How a bounded in-download update attempt ended. */
    private enum class YtdlpUpdateOutcome {
        UPDATED, FAILED_CLEAN, BLOCKED, STILL_RUNNING,
    }

    private fun downloaderUpdatingFailure(
        clientIndex: Int,
    ): DownloadFailure = DownloadFailure(
        context.getString(
            R.string.err_downloader_updating_try_again,
        ),
        "yt-dlp update still running at cap; " +
            "download not started on a half-replaced " +
            "extractor",
    ).withClient(clientIndex)

    /**
     * Before a download (v3.48): wait out a running update
     * and, when the extractor is stale/unknown or has
     * never updated, run one bounded update first. Shows
     * the updating state at 360px in the user's language;
     * a clean failure proceeds on the old extractor, an
     * update still running at the cap stops the download
     * with the real reason.
     */
    private suspend fun ensureDownloaderFreshBeforeDownload(
        url: String,
        gen: Int,
    ) {
        val running = synchronized(this) { ytdlpUpdateRunning }
        val version = _ytdlpVersion.value ?: if (
            ExtractorUsers.orphanUpdateCount() > 0
        ) {
            null
        } else {
            runCatching {
                YoutubeDL.version(context.applicationContext)
            }.getOrNull()?.also { _ytdlpVersion.value = it }
        }
        val needs = YtdlpUpdatePolicy
            .needsUpdateBeforeDownload(
                lastSuccessMs = settings.lastYtdlpUpdateCheck,
                version = version,
                nowMs = System.currentTimeMillis(),
            )
        if (!running && !needs &&
            ExtractorUsers.orphanUpdateCount() == 0
        ) {
            return
        }
        // v4.48 Core 4: a gate-closed update is
        // deferred, not run under the song's grant —
        // the download proceeds on the old extractor
        // and no update stamp is consumed, so the
        // next gate-open download retries it. An
        // update already running is still waited out
        // below: racing a half-replaced binary is
        // worse than the bytes already being spent.
        if (!running &&
            ExtractorUsers.orphanUpdateCount() == 0 &&
            extractorUpdateGateNow() !=
            YtdlpUpdatePolicy.ExtractorUpdateGate.ALLOW
        ) {
            return
        }
        if (gen == generation) {
            _state.value = DownloadState.Downloading(
                title = context.getString(
                    R.string.download_ytdlp_updating,
                ),
                percent = -1f,
                downloadedBytes = 0L,
                status = "",
            )
        }
        val cap = if (settings.lastYtdlpUpdateCheck <= 0L) {
            FIRST_DOWNLOAD_UPDATE_CAP_MS
        } else {
            UPDATE_FOR_BLOCK_CAP_MS
        }
        val outcome = updateYtdlpForBlock(cap)
        if (outcome == YtdlpUpdateOutcome.STILL_RUNNING) {
            throw downloaderUpdatingFailure(0)
        }
        if (gen == generation) {
            _state.value = DownloadState.FetchingInfo(url)
        }
    }

    /**
     * Block/first-download refresh (v3.31, fixed v3.48):
     * run one update from inside this download task and
     * wait for it (bounded). This task's own active slot
     * no longer blocks it — only another active download
     * does, because no yt-dlp process of this task runs
     * between attempts. An update already running (the
     * app-open auto-update) is waited out instead of
     * raced; its outcome is the answer, with no second
     * attempt stacked on a clean failure.
     *
     * v4.48 Core 4: starting a NEW update here obeys
     * the Wi-Fi/budget/speed gates ([extractorUpdateGateNow])
     * unless [gateExempt] — only the preview's explicit
     * update-and-retry tap sets that, because there the
     * user asked for the update itself. A gate-closed
     * start is BLOCKED: callers fall through on the old
     * extractor exactly as for another active download,
     * and no stamp is consumed.
     */
    private suspend fun updateYtdlpForBlock(
        capMs: Long = UPDATE_FOR_BLOCK_CAP_MS,
        gateExempt: Boolean = false,
    ): YtdlpUpdateOutcome {
        val existing = synchronized(this) {
            if (ytdlpUpdateRunning) {
                ytdlpUpdateCompletion
            } else {
                null
            }
        }
        if (existing != null) {
            val ok = withTimeoutOrNull(capMs) {
                existing.await()
            } ?: return YtdlpUpdateOutcome.STILL_RUNNING
            return when {
                ok -> YtdlpUpdateOutcome.UPDATED
                // Watchdog released the waiter, but the
                // binary may still be mid-replacement.
                ExtractorUsers.orphanUpdateCount() > 0 ->
                    YtdlpUpdateOutcome.STILL_RUNNING
                else -> YtdlpUpdateOutcome.FAILED_CLEAN
            }
        }
        if (ExtractorUsers.orphanUpdateCount() > 0) {
            return YtdlpUpdateOutcome.STILL_RUNNING
        }
        // v4.48 Core 4 gate (see above): checked only
        // for a new start — an update already running
        // was waited out, never raced or re-gated.
        if (!gateExempt &&
            extractorUpdateGateNow() !=
            YtdlpUpdatePolicy.ExtractorUpdateGate.ALLOW
        ) {
            return YtdlpUpdateOutcome.BLOCKED
        }
        // Another download is using the extractor: do not
        // replace it underneath that task.
        if (!YtdlpUpdatePolicy.canStartForOwnTask(
                alreadyRunning = false,
                activeDownloads = extractorUsersCount(),
                ownTaskActive = true,
            )
        ) {
            return YtdlpUpdateOutcome.BLOCKED
        }
        val done =
            kotlinx.coroutines.CompletableDeferred<Boolean>()
        runYtdlpUpdate(
            onDone = { ok -> done.complete(ok) },
            ownTaskActive = true,
        )
        if (done.isCompleted) {
            // Synchronous completion can only be a refusal
            // at the gate (a real outcome arrives async).
            // If another starter won the race, wait for
            // that update instead of racing it; otherwise
            // this attempt was simply blocked.
            val raced = synchronized(this) {
                if (ytdlpUpdateRunning) {
                    ytdlpUpdateCompletion
                } else {
                    null
                }
            } ?: return YtdlpUpdateOutcome.BLOCKED
            val ok = withTimeoutOrNull(capMs) {
                raced.await()
            } ?: return YtdlpUpdateOutcome.STILL_RUNNING
            return when {
                ok -> YtdlpUpdateOutcome.UPDATED
                ExtractorUsers.orphanUpdateCount() > 0 ->
                    YtdlpUpdateOutcome.STILL_RUNNING
                else -> YtdlpUpdateOutcome.FAILED_CLEAN
            }
        }
        val ok = withTimeoutOrNull(capMs) {
            done.await()
        } ?: return YtdlpUpdateOutcome.STILL_RUNNING
        return when {
            ok -> YtdlpUpdateOutcome.UPDATED
            ExtractorUsers.orphanUpdateCount() > 0 ->
                YtdlpUpdateOutcome.STILL_RUNNING
            else -> YtdlpUpdateOutcome.FAILED_CLEAN
        }
    }

    private fun runYtdlpUpdate(
        onDone: ((Boolean) -> Unit)? = null,
        ownTaskActive: Boolean = false,
    ) {
        val generation: Int
        synchronized(this) {
            // v3.37: never replace the extractor underneath
            // another running download, and never two
            // updates at once. v3.48: the calling task's own
            // slot is not "another download" — between its
            // attempts no yt-dlp process of it is running.
            val allowed = if (ownTaskActive) {
                YtdlpUpdatePolicy.canStartForOwnTask(
                    ytdlpUpdateRunning,
                    extractorUsersCount(),
                    ownTaskActive = true,
                )
            } else {
                YtdlpUpdatePolicy.canStart(
                    ytdlpUpdateRunning,
                    extractorUsersCount(),
                )
            }
            if (!allowed) {
                onDone?.invoke(false)
                return
            }
            ytdlpUpdateRunning = true
            generation = ++ytdlpUpdateGeneration
            ytdlpUpdateCompletion =
                kotlinx.coroutines.CompletableDeferred()
        }
        _ytdlpUpdateState.value = YtdlpUpdateState.Updating

        // Exactly one outcome per generation wins. A
        // callback after the watchdog is ignored for
        // stamps/UI, but it is the actual end of the
        // orphan update and releases its extractor user.
        fun finish(ok: Boolean, watchdog: Boolean = false) {
            var orphanRelease: (() -> Unit)? = null
            val completion = synchronized(this) {
                if (generation != ytdlpUpdateGeneration) {
                    return
                }
                if (!ytdlpUpdateRunning) {
                    if (!watchdog &&
                        generation == ytdlpOrphanGeneration
                    ) {
                        orphanRelease = ytdlpOrphanRelease
                        ytdlpOrphanRelease = null
                        ytdlpOrphanGeneration = -1
                    }
                    orphanRelease?.invoke()
                    return
                }
                ytdlpUpdateRunning = false
                if (watchdog) {
                    ytdlpOrphanGeneration = generation
                    ytdlpOrphanRelease =
                        ExtractorUsers.beginOrphanUpdate()
                }
                ytdlpUpdateCompletion.also {
                    ytdlpUpdateCompletion = null
                }
            }
            completion?.complete(ok)
            if (ok) {
                settings.lastYtdlpUpdateCheck =
                    System.currentTimeMillis()
                settings.lastYtdlpUpdateFailure = 0L
                settings.ytdlpUpdateFailureCount = 0
                _ytdlpVersion.value = runCatching {
                    YoutubeDL.version(
                        context.applicationContext,
                    )
                }.getOrNull()
                _ytdlpUpdateState.value = YtdlpUpdateState.Updated
            } else {
                // The bundled version keeps working, but the
                // failure is no longer silent and no longer
                // consumes the 24 hours.
                settings.lastYtdlpUpdateFailure =
                    System.currentTimeMillis()
                settings.ytdlpUpdateFailureCount =
                    settings.ytdlpUpdateFailureCount + 1
                _ytdlpUpdateState.value = YtdlpUpdateState.Failed
            }
            onDone?.invoke(ok)
        }

        // Watchdog (v3.37, orphan truth v4.24): declare
        // the wait failed after the cap so UI/waiters are
        // not stuck, but keep the orphan extractor user
        // until the actual callback — the next attempt
        // must not race a binary still being replaced.
        scope.launch {
            delay(YtdlpUpdatePolicy.WATCHDOG_MS)
            finish(false, watchdog = true)
        }
        scope.launch {
            try {
                YoutubeDL.updateYoutubeDL(
                    context.applicationContext,
                    UpdateChannel.STABLE,
                    onSuccess = { finish(true) },
                    onError = { finish(false) },
                )
            } catch (e: Throwable) {
                // Throwable (v3.47): a linkage Error from a
                // damaged bundle must still finish the update
                // state instead of sticking it at Updating.
                if (e is kotlinx.coroutines.CancellationException) {
                    throw e
                }
                finish(false)
            }
        }
    }

    private fun isYouTubeUrl(url: String): Boolean =
        hostMatches(url, "youtube.com", "youtu.be")

    private fun friendlyError(
        error: Throwable,
        url: String? = null,
    ): String = friendlyErrorMessage(error.message ?: "", url)

    private fun friendlyErrorMessage(
        raw: String,
        url: String? = null,
    ): String {
        // The real cause in plain words (v2.91): only a genuine
        // network failure mentions the connection. The raw
        // yt-dlp log rides in Error.details, behind "Details".
        if (raw.isBlank()) {
            return context.getString(
                R.string.err_download_generic,
            )
        }
        val base = context.getString(
            when (classifyDownloadError(raw)) {
                DownloadErrorKind.AGE_RESTRICTED ->
                    R.string.err_age_restricted_download
                DownloadErrorKind.LOGIN_REQUIRED ->
                    R.string.err_login_required_download
                DownloadErrorKind.PLAYLIST_PRIVATE ->
                    R.string.err_playlist_private
                DownloadErrorKind.PRIVATE_VIDEO ->
                    R.string.err_video_private
                DownloadErrorKind.VIDEO_UNAVAILABLE ->
                    R.string.err_video_unavailable
                DownloadErrorKind.RATE_LIMITED ->
                    R.string.err_yt_rate_limit_download
                DownloadErrorKind.BOT_CHECK ->
                    R.string.err_yt_bot_download
                DownloadErrorKind.FORBIDDEN ->
                    R.string.err_download_forbidden
                DownloadErrorKind.FORMAT_UNAVAILABLE ->
                    R.string.err_download_format
                DownloadErrorKind.POSTPROCESSING ->
                    R.string.err_download_postprocess
                DownloadErrorKind.STORAGE ->
                    R.string.err_download_storage
                DownloadErrorKind.SAVE_PATH ->
                    R.string.err_download_save_path
                DownloadErrorKind.ENGINE_BROKEN ->
                    R.string.err_download_engine_broken
                DownloadErrorKind.NETWORK ->
                    R.string.err_download_network
                DownloadErrorKind.GENERIC ->
                    R.string.err_download_generic
            },
        )
        // Login/age/bot wall and no cookies for this
        // platform yet: name the optional way through
        // instead of leaving a dead end (v3.31).
        val platform = url?.let { CookiePlatform.forUrl(it) }
        return if (platform != null &&
            AntiBlockPolicy.cookieHintApplies(
                classifyDownloadError(raw),
                hasCookiesFor(platform),
            )
        ) {
            base + " " + context.getString(
                R.string.err_cookie_hint,
            )
        } else {
            base
        }
    }

    companion object {
        /** Power-of-two sample so neither side decodes far
         *  beyond the 600px square cover (v4.07). Pure. */
        internal fun thumbnailSampleSize(
            width: Int, height: Int, target: Int = 600,
        ): Int {
            if (width <= 0 || height <= 0 || target <= 0) return 1
            var sample = 1
            while (width / (sample * 2) >= target &&
                height / (sample * 2) >= target
            ) {
                sample *= 2
            }
            return sample
        }

        private const val OWNER = "youtube"

        /** Free-space floor for a song + conversion temp. */
        private const val MIN_FREE_BYTES: Long =
            SaveFolderPolicy.MIN_FREE_BYTES

        /** Usage-ledger tracker key for podcast episodes. */
        private const val PODCAST_OWNER = "podcast"

        /** Cap on waiting for a broken-engine re-init (v3.36). */
        private const val ENGINE_RECOVERY_CAP_MS: Long = 90_000L

        /** Cap on waiting for a block-triggered yt-dlp update. */
        private const val UPDATE_FOR_BLOCK_CAP_MS: Long = 120_000L

        /** Shorter cap before the very first download (v3.47). */
        private const val FIRST_DOWNLOAD_UPDATE_CAP_MS: Long = 45_000L

        /** Raw-log cap for Error.details (the "Details" view). */
        private const val DETAILS_MAX_CHARS = 1000

        /** Containers yt-dlp may leave for a song's audio file. */
        private val AUDIO_EXTENSIONS = DownloadFormatPolicy.AUDIO_EXTENSIONS

        /** Thumbnail files yt-dlp may leave (converted jpg, or raw webp). */
        private val THUMBNAIL_EXTENSIONS = listOf("jpg", "webp")

        /** A YouTube video id, as it appears in flat-playlist entries. */
        private val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
    }
}
