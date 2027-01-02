package com.offerpk.musicdownloader.download

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.net.ConnectivityManager
import android.net.Network
import androidx.core.content.ContextCompat
import com.offerpk.musicdownloader.R
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * App-scoped owner of the podcast episode download queue (v2.62).
 *
 * Before this, the queue lived in PodcastViewModel: leaving the
 * app / swiping it away could kill the process and the episode
 * download with it, with no notification at all. Now the queue
 * lives here, next to [DownloadQueue], and while an episode is
 * downloading (or queued and allowed to start) the existing
 * [DownloadService] foreground service keeps the process alive —
 * the same protection song downloads already had. The ViewModel is
 * now only a thin delegate the UI observes, so the queue keeps
 * progressing in the background and under kill pressure.
 *
 * Isolation is unchanged and deliberate:
 * - episodes are never library Songs, never enter a
 *   Songs / Naat / Qawwali queue, and are never published to
 *   MediaStore; files land only in the podcast-only folder;
 * - Download-only-on-Wi-Fi gates every episode start;
 * - cancel keeps the partial file, so retry / restart resumes it
 *   with yt-dlp --continue instead of starting from zero;
 * - on process restart a DOWNLOADING episode is re-queued
 *   ([PodcastEpisodePlanner.restoreAfterRestart]) and starts again
 *   once the engine is ready, without the user opening the tab.
 *
 * Persistence is the same SharedPreferences string as v2.61
 * ([PodcastEpisodeStoreCodec]) — no database, no migration.
 */
object PodcastDownloadManager {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var engine: DownloadEngine? = null

    private var initialised = false

    /**
     * Cap-slot freed hook (v3.84): set by the subscription
     * manager so cap-held episodes promote when a download
     * finishes, fails or is cancelled. Null = no promotion.
     */
    @Volatile
    var onAutoSlotFreed: (() -> Unit)? = null

    /**
     * Episode-finished hook (v4.37): set by the
     * subscription manager so backlog prefetch can
     * queue the show's next oldest unplayed episode
     * when one finishes (or is marked played). Null =
     * no prefetch; playback itself never queues here.
     */
    @Volatile
    var onEpisodeFinished: (() -> Unit)? = null
    private val downloadGate = PodcastDownloadGate()
    // v4.30 stall watchdog state for the active episode.
    private var stallJob: Job? = null
    // v4.41: Wi-Fi park flap-confirm window (one
    // at a time, like the songs' v4.39 confirm).
    private var parkConfirmJob: Job? = null
    @Volatile
    private var parkConfirmEpisodeId: String? = null
    @Volatile
    private var lastProgressPercent: Int = -1
    @Volatile
    private var lastProgressBytes: Long = -1L
    // v4.31: one lock for every episodes read-modify-
    // write; the subscription worker (IO thread) and UI
    // callbacks (Main) used to overwrite each other's
    // fresh change (cancelled episode back to queued).
    private val episodesLock = Any()
    @Volatile
    private var lastProgressAtMs: Long = 0L
    private var lastPositionSavedId: String? = null
    private var lastPositionSavedMs: Long = -1L

    private val _episodes = MutableStateFlow<List<PodcastEpisode>>(emptyList())
    val episodes: StateFlow<List<PodcastEpisode>> = _episodes.asStateFlow()

    private val _episodeError = MutableStateFlow<String?>(null)
    val episodeError: StateFlow<String?> = _episodeError.asStateFlow()

    private val _status = MutableStateFlow<PodcastForegroundStatus?>(null)

    /**
     * Null when the podcast queue needs no foreground service.
     * [DownloadService] watches this next to [DownloadQueue.status]
     * and stops only when both are null.
     */
    val status: StateFlow<PodcastForegroundStatus?> = _status.asStateFlow()

    private val _storageBanner =
        MutableStateFlow<PodcastStorageBanner?>(null)

    /**
     * Low-storage auto-download banner (v4.34): non-null
     * only while auto work is actually halted below
     * 500 MiB free, with the measured free MB and the
     * halted auto count. UI wiring (PodcastScreen /
     * DownloadsQueueScreen) collects this and shows
     * the banner while it is non-null.
     */
    val storageBanner: StateFlow<PodcastStorageBanner?> =
        _storageBanner.asStateFlow()

    // v4.60 slice C: offline integrity repair queue.
    // A scan only reads downloaded episode files
    // (size + playable probe); broken/incomplete ones
    // wait here, separate from the download queue,
    // until the user confirms a repair. Kept old
    // copies wait in [repairBackups] for their own
    // explicit delete decision — never auto-deleted.
    private val _repairQueue =
        MutableStateFlow<List<PodcastRepairItem>>(emptyList())
    val repairQueue: StateFlow<List<PodcastRepairItem>> =
        _repairQueue.asStateFlow()
    private val _repairBackups =
        MutableStateFlow<List<PodcastRepairBackup>>(emptyList())
    val repairBackups: StateFlow<List<PodcastRepairBackup>> =
        _repairBackups.asStateFlow()
    private val _repairScanning = MutableStateFlow(false)
    val repairScanning: StateFlow<Boolean> =
        _repairScanning.asStateFlow()
    private val repairScanRunning = AtomicBoolean(false)
    @Volatile
    private var lastRepairScanAtMs: Long = 0L
    /** Episodes whose downloaded file a scan verified. */
    private val verifiedOfflineIds: MutableSet<String> =
        Collections.synchronizedSet(mutableSetOf())

    /**
     * Last measured podcast-folder free bytes; -1 =
     * unknown (never halts). Measured on queue/start/
     * refresh, read from cache by [publishStatus] so
     * progress ticks never touch the file system.
     */
    @Volatile
    private var cachedFreeBytes: Long = -1L

    /**
     * Last charging reading (v4.58 slice C), cached
     * so progress-tick status publishing never
     * touches the battery intent; refreshed on
     * queue / wake / start, where the gate reads
     * the fresh truth anyway.
     */
    @Volatile
    private var cachedCharging: Boolean = false

    /** Fresh charging truth (ChargingPolicy). */
    fun isChargingNow(): Boolean {
        val context = appContext ?: return cachedCharging
        val intent = runCatching {
            context.registerReceiver(
                null,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            )
        }.getOrNull()
        cachedCharging = ChargingPolicy.isCharging(
            plugged = intent?.getIntExtra(
                BatteryManager.EXTRA_PLUGGED, 0,
            ) ?: 0,
            status = intent?.getIntExtra(
                BatteryManager.EXTRA_STATUS, -1,
            ) ?: -1,
        )
        return cachedCharging
    }

    /** Measure free space now and refresh banner/FGS. */
    fun refreshStorageFreeBytes(): Long {
        val eng = engine
        val ctx = appContext
        cachedFreeBytes = if (eng != null && ctx != null) {
            SaveFolderPolicy.freeBytesIn(ctx, eng.podcastDir)
        } else {
            -1L
        }
        publishStatus()
        return cachedFreeBytes
    }

    /** True while auto-download is storage-halted now. */
    fun autoStorageHalted(): Boolean =
        LowStoragePolicy.haltAuto(refreshStorageFreeBytes())

    /**
     * Load episodes, re-queue whatever a process death interrupted,
     * and start the queue once the engine is ready. Idempotent:
     * MusicApp calls it at process start, the ViewModel again as a
     * safety net.
     */
    @Synchronized
    fun init(context: Context, downloadEngine: DownloadEngine) {
        if (initialised) return
        initialised = true
        val app = context.applicationContext
        appContext = app
        engine = downloadEngine
        val prefs = app.getSharedPreferences(EPISODE_PREFS, Context.MODE_PRIVATE)
        val restored = PodcastEpisodePlanner.restoreAfterRestart(
            PodcastEpisodeStoreCodec.decode(prefs.getString(KEY_EPISODES, null)),
        )
        _episodes.value = restored
        // Persist the restart re-queue at once, so a second kill
        // before the engine is ready still restores the same queue.
        saveEpisodes(restored)
        // v4.51 Core 1: a WAITING_WIFI episode restored
        // after process death/reboot re-arms its
        // UNMETERED wake here, so Wi-Fi returning starts
        // it (every gate re-checked) without the app
        // being opened by hand. Idempotent with the
        // MusicApp boot sync that follows.
        syncGateWakes()
        // v4.58 slice C: first charging reading, so
        // the foreground truth is right from start.
        isChargingNow()
        // v4.34: first storage reading, so a restored
        // auto queue under 500 MiB free halts (and the
        // banner/FGS truth lands) from process start.
        refreshStorageFreeBytes()
        publishStatus()
        // v4.60 slice C: first offline integrity
        // scan (read-only, IO) so a file broken
        // while the app was away is already in the
        // repair queue when the tab opens.
        scanOfflineIntegrity()
        scope.launch {
            downloadEngine.engineReady.collect { ready ->
                if (ready) refreshEpisodeQueue()
            }
        }
        registerNetworkCallback(app)
    }

    private fun prefs() = appContext?.getSharedPreferences(
        EPISODE_PREFS, Context.MODE_PRIVATE,
    )

    private fun saveEpisodes(
        list: List<PodcastEpisode>,
        commit: Boolean = false,
    ) {
        synchronized(episodesLock) {
            saveEpisodesLocked(list, commit)
        }
    }

    /** Transform-and-save atomically under the lock. */
    private fun updateEpisodes(
        commit: Boolean = false,
        transform: (List<PodcastEpisode>) ->
            List<PodcastEpisode>,
    ): List<PodcastEpisode> = synchronized(episodesLock) {
        val next = transform(_episodes.value)
        saveEpisodesLocked(next, commit)
        next
    }

    private fun saveEpisodesLocked(
        list: List<PodcastEpisode>,
        commit: Boolean,
    ) {
        _episodes.value = list
        val editor = prefs()?.edit()
            ?.putString(KEY_EPISODES, PodcastEpisodeStoreCodec.encode(list))
        // commit() only for the exact pause/error/destroy save
        // (v3.78): the process may be killed next, so the resume
        // point must be on disk, not queued behind apply().
        if (commit) editor?.commit() else editor?.apply()
        publishStatus()
    }

    private fun publishStatus() {
        val eng = engine
        val storageHaltAuto =
            LowStoragePolicy.haltAuto(cachedFreeBytes)
        _storageBanner.value =
            PodcastStorageBannerPolicy.banner(
                _episodes.value, cachedFreeBytes,
            )
        _status.value = PodcastForegroundPolicy.from(
            _episodes.value,
            wifiBlocked = eng?.wifiOnlyBlocked() ?: false,
            budgetPaused = eng?.budgetStatus()?.decision ==
                BudgetDecision.PAUSE,
            scheduleBlocked = eng?.scheduleStatus(
                ScheduleKind.PODCAST,
            )?.decision == ScheduleDecision.WAIT,
            metered = eng?.isMetered() ?: false,
            // v4.34: storage-held auto work alone keeps
            // no foreground service.
            storageHaltAuto = storageHaltAuto,
            // v4.58 slice C: same for charging-held
            // auto work (cached reading; the start
            // gate itself always reads fresh).
            charging = cachedCharging,
        )
    }

    /**
     * Bring the foreground service up while the podcast queue has
     * startable work. Started from the foreground (a tap) this is
     * always allowed; from a background network callback Android
     * 12+ may refuse, in which case the download still runs in the
     * process, just unprotected until the app is opened again —
     * the same fallback [DownloadQueue] uses.
     */
    private fun ensureForegroundService() {
        if (_status.value == null) return
        val context = appContext ?: return
        try {
            ContextCompat.startForegroundService(
                context,
                Intent(context, DownloadService::class.java),
            )
        } catch (_: Exception) {
            // Background start refused; see above.
        }
    }

    /** Unsubscribe: dequeue only that show's queued auto work. */
    fun dequeueSubscription(sourceSubscriptionUrl: String) {
        updateEpisodes { current ->
            PodcastEpisodePlanner.dequeueSubscription(
                current, sourceSubscriptionUrl,)
        }
    }

    /**
     * Keep the WorkManager gate wakes matched to the
     * episodes actually held (v4.51 Core 1): queueing
     * or parking a WAITING_WIFI episode arms the
     * UNMETERED wake, clearing the rule disarms it.
     * The wake only pokes this queue; every gate is
     * re-checked before an episode starts.
     */
    private fun syncGateWakes() {
        appContext?.let {
            runCatching { DownloadScheduleWork.sync(it) }
        }
    }

    /** Wi-Fi-only toggle on: queued episodes take the rule now. */
    fun applyAutoWifiOnly(sourceSubscriptionUrl: String) {
        val eng = engine ?: return
        updateEpisodes { current ->
            PodcastEpisodePlanner.applyAutoWifiOnly(
                current, sourceSubscriptionUrl,
                metered = eng.isMetered(),)
        }
        // v4.51: episodes this rule just held as
        // WAITING_WIFI arm their Wi-Fi wake now.
        syncGateWakes()
        pauseActiveIfMetered()
    }

    /** Wi-Fi rule off (v3.81): waiting episodes may start now. */
    fun clearAutoWifiOnly(sourceSubscriptionUrl: String) {
        updateEpisodes(commit = true) { current ->
            PodcastEpisodePlanner.clearAutoWifiOnly(
                current, sourceSubscriptionUrl,
            )
        }
        // v4.51: nothing Wi-Fi-held by this rule any
        // more — the wake disarms instead of firing
        // once for nothing.
        syncGateWakes()
        refreshEpisodeQueue()
    }

    /**
     * Charging-only toggle on (v4.58 slice C):
     * queued auto episodes of this show take the
     * rule now and arm the existing charging wake;
     * manual work and a running episode are never
     * touched.
     */
    fun applyAutoChargingOnly(sourceSubscriptionUrl: String) {
        updateEpisodes { current ->
            PodcastEpisodePlanner.applyAutoChargingOnly(
                current, sourceSubscriptionUrl,
            )
        }
        syncGateWakes()
    }

    /** Charging rule off (v4.58): flag clears, queue runs. */
    fun clearAutoChargingOnly(sourceSubscriptionUrl: String) {
        updateEpisodes(commit = true) { current ->
            PodcastEpisodePlanner.clearAutoChargingOnly(
                current, sourceSubscriptionUrl,
            )
        }
        syncGateWakes()
        refreshEpisodeQueue()
    }

    /**
     * True while an auto episode waits only for the
     * charger (v4.58 slice C): the charging wake
     * arms for it exactly like WAITING_WIFI arms
     * the UNMETERED wake.
     */
    fun hasChargingWaitingEpisode(): Boolean =
        _episodes.value.any {
            PodcastEpisodePlanner.showChargingOnlyCue(it)
        }

    /** Auto-download off (v3.81): only auto-queued work leaves. */
    fun dequeueAutoQueued(sourceSubscriptionUrl: String) {
        updateEpisodes(commit = true) { current ->
            PodcastEpisodePlanner.dequeueAutoQueued(
                current, sourceSubscriptionUrl,
            )
        }
    }

    /**
     * Wi-Fi dropped mid-download (v3.76): a gated episode
     * pauses as WAITING_WIFI with its partial kept; a manual
     * ungated download is never stopped.
     *
     * v4.41 flap-confirm (songs' v4.39 rule): the
     * first metered reading only arms a short
     * confirm window; the truth is re-read at the
     * end and the episode parks only if it is
     * still the active gated episode on a still-
     * metered connection. A healed roam, the rule
     * turned off, or the episode finishing /
     * being cancelled inside the window means no
     * park. Bounded: at most the confirm delay of
     * metered traffic can flow before the park.
     */
    fun pauseActiveIfMetered() {
        val eng = engine ?: return
        val activeId = downloadGate.active() ?: run {
            cancelParkConfirm()
            return
        }
        val active = _episodes.value.firstOrNull { it.id == activeId }
        if (!PodcastWifiParkPolicy.shouldArm(
                active, eng.wifiOnlyEnabled(), eng.isMetered(),
            )
        ) {
            // Truth healed / ungated: disarm.
            cancelParkConfirm()
            return
        }
        if (parkConfirmJob?.isActive == true &&
            parkConfirmEpisodeId == activeId
        ) {
            return
        }
        cancelParkConfirm()
        parkConfirmEpisodeId = activeId
        parkConfirmJob = scope.launch {
            delay(WifiOnlyGate.PARK_CONFIRM_DELAY_MS)
            val armedId = parkConfirmEpisodeId
            parkConfirmJob = null
            parkConfirmEpisodeId = null
            if (armedId == null) return@launch
            // Re-read the truth at confirm time.
            val episodeNow = _episodes.value
                .firstOrNull { it.id == armedId }
            if (!PodcastWifiParkPolicy.parkConfirmed(
                    armedEpisodeId = armedId,
                    activeEpisodeId = downloadGate.active(),
                    episodeNow = episodeNow,
                    globalWifiOnlyNow =
                        eng.wifiOnlyEnabled(),
                    meteredNow = eng.isMetered(),
                )
            ) {
                return@launch
            }
            stopStallWatchdog()
            downloadGate.invalidate()
            // cancelPodcastDownload flushes buffered
            // usage (v4.41); partial stays for resume.
            eng.cancelPodcastDownload()
            updateEpisodes { current ->
                PodcastEpisodePlanner.pauseForWifi(
                    current, armedId,
                )
            }
            // v4.51 Core 1: the parked WAITING_WIFI
            // episode arms its UNMETERED wake, so a
            // process death before Wi-Fi returns no
            // longer strands it until a manual open.
            syncGateWakes()
        }
    }

    /** Disarm a pending park confirm window. */
    private fun cancelParkConfirm() {
        parkConfirmJob?.cancel()
        parkConfirmJob = null
        parkConfirmEpisodeId = null
    }

    fun clearEpisodeError() {
        _episodeError.value = null
    }

    /** Mark episodes held only by the auto cap (v3.84). */
    fun markCapHeld(ids: Set<String>) {
        if (ids.isEmpty()) return
        updateEpisodes { current ->
            current.map { episode ->
                if (episode.id in ids &&
                    // v4.50 Core 5: a user-deleted
                    // episode takes no cap promise.
                    !episode.userDeleted &&
                    episode.status ==
                    PodcastDownloadStatus.NOT_DOWNLOADED
                ) {
                    episode.copy(capHeld = true)
                } else {
                    episode
                }
            }
        }
    }

    /** Clear stale cap-held markers (auto off / unsubscribed). */
    fun clearCapHeld(ids: Set<String>) {
        if (ids.isEmpty()) return
        updateEpisodes { current ->
            current.map { episode ->
                if (episode.id in ids && episode.capHeld) {
                    episode.copy(capHeld = false)
                } else {
                    episode
                }
            }
        }
    }

    /**
     * Refresh title/show from a resolved stream; never
     * loses state. Category truth on the refresh
     * (v4.47 Core 5): a LOCAL row whose title+show
     * changed is reclassified locally from the new
     * text, the show-inherit suggestion is wired for
     * new/changed/unclassified rows, and MANUAL/GEMINI
     * rows are never touched by either.
     */
    fun upsertResolved(episode: PodcastEpisode) {
        updateEpisodes { current ->
            val before = current.firstOrNull {
                it.id == episode.id
            }
            val merged = PodcastEpisodePlanner
                .upsert(current, episode)
            merged.map { row ->
                if (row.id != episode.id) {
                    row
                } else {
                    com.offerpk.musicdownloader.ai
                        .PodcastCategoryAiPolicy
                        .refreshCategoryOnUpsert(
                            before = before,
                            after = row,
                            allAfter = merged,
                        )
                }
            }
        }
    }

    /**
     * Apply Gemini category answers (v4.46) onto the
     * current rows under the episodes lock, so a MANUAL
     * category set while the call was in flight is
     * re-checked and preserved. Returns how many
     * episodes actually took source=GEMINI. Podcast-
     * internal only: status, file, resume point and
     * playback category are untouched, nothing deleted.
     */
    fun applyGeminiPodcastCategories(
        batchIds: List<String>,
        results: Map<Int, PodcastCategory>,
    ): Int {
        var applied = 0
        updateEpisodes { current ->
            val (next, count) =
                com.offerpk.musicdownloader.ai
                    .PodcastCategoryAiPolicy
                    .applyResults(current, batchIds, results)
            applied = count
            next
        }
        return applied
    }

    /**
     * Fingerprint-guarded apply (v4.47 Core 5): an
     * answer lands only on a row that is still
     * NONE/LOCAL and whose title+show fingerprint
     * still matches what was sent, so a title changed
     * while the call was in flight never receives the
     * old title's category, and MANUAL/GEMINI rows
     * are never overwritten. Returns how many rows
     * actually took source=GEMINI; nothing deleted.
     */
    fun applyGeminiPodcastCategoriesGuarded(
        batch: List<com.offerpk.musicdownloader.ai
            .PodcastClassifyBatchItem>,
        results: Map<Int, PodcastCategory>,
    ): Int {
        var applied = 0
        updateEpisodes { current ->
            val (next, count) =
                com.offerpk.musicdownloader.ai
                    .PodcastCategoryAiPolicy
                    .applyResultsGuarded(current, batch, results)
            applied = count
            next
        }
        return applied
    }

    /**
     * Add the pasted link as an episode (title/show fill in when it
     * streams or downloads). Returns the episode id, or null with
     * [episodeError] set when the link is not a YouTube podcast link.
     */
    fun addEpisode(rawUrl: String): String? {
        val url = rawUrl.trim()
        val videoId = extractYouTubeVideoId(url)
        if (videoId == null) {
            _episodeError.value = appContext?.getString(
                R.string.err_not_youtube_podcast_link,
            )
            return null
        }
        upsertResolved(
            PodcastEpisode(
                id = videoId,
                // v4.43: the pasted raw URL (it may
                // carry token/code/signature params)
                // never persists — canonical only.
                url = PodcastEpisodeUrlPolicy
                    .canonicalUrl(videoId) ?: url,
                title = "",
                addedAtMs = System.currentTimeMillis(),
            ),
        )
        return videoId
    }

    /** Add (if needed) and queue this link for episode download. */
    fun addAndDownloadEpisode(rawUrl: String) {
        val id = addEpisode(rawUrl) ?: return
        queueEpisodeDownload(id)
    }

    /**
     * Queue an episode download (also the retry path for a FAILED
     * episode — its kept partial resumes), respecting
     * Download-only-on-Wi-Fi: on metered data with the setting on
     * it waits instead of starting.
     */
    fun queueEpisodeDownload(
        id: String,
        manualOverride: Boolean = false,
        forceWifiOnly: Boolean = false,
        autoQueued: Boolean = false,
        forceChargingOnly: Boolean = false,
    ) {
        val eng = engine ?: return
        // v4.34 storage halt: subscription auto-queueing
        // and cap-held promotion both arrive here with
        // autoQueued = true. Below 500 MiB free the
        // episode is NOT queued; it parks cap-held so
        // promotion retries when space returns, the
        // banner shows the real reason, and a manual
        // episode behind it still starts. A manual tap
        // (autoQueued = false) never halts here and
        // clears the auto flag in the planner.
        if (autoQueued && autoStorageHalted()) {
            markCapHeld(setOf(id))
            publishStatus()
            startNextEpisodeDownload()
            return
        }
        // Data saver: WARN toasts and starts; PAUSE waits as
        // WAITING_BUDGET until unmetered Wi-Fi releases it.
        // Scheduler (v2.74): outside the window / quiet hours /
        // Wi-Fi / charging waits as WAITING_SCHEDULE in this
        // podcast queue only. Download Now Anyway
        // (manualOverride) beats the scheduler, never the
        // Wi-Fi-only or budget gates.
        val budgetPaused = eng.budgetDecisionOrWarn() ==
            BudgetDecision.PAUSE
        val scheduleBlocked = !manualOverride &&
            eng.scheduleStatus(ScheduleKind.PODCAST).decision ==
            ScheduleDecision.WAIT
        updateEpisodes { current ->
            PodcastEpisodePlanner.enqueue(
                current, id,
                // A subscription's Wi-Fi-only auto rule (v2.84)
                // holds its episodes on metered data even when
                // the global setting is off.
                wifiOnly = eng.wifiOnlyEnabled() || forceWifiOnly,
                metered = eng.isMetered(),
                budgetPaused = budgetPaused,
                scheduleBlocked = scheduleBlocked,
                forceWifiOnly = forceWifiOnly,
                // Download Now Anyway beats the scheduler
                // only (v3.45): a subscription Wi-Fi-only
                // episode stays Wi-Fi-only and waits honestly
                // instead of starting on metered data.
                keepAutoWifiOnly = manualOverride,
                scheduleOverride = manualOverride,
                autoQueued = autoQueued,
                // v4.58 slice C: the show's charging
                // rule rides the auto queue; a manual
                // tap (autoQueued = false, no force)
                // clears it in the planner.
                forceChargingOnly = forceChargingOnly,)
        }
        // v4.45: budget-held episodes arm the boundary
        // wake too, not only schedule-held ones.
        // v4.51 Core 1: a Wi-Fi-held episode arms the
        // UNMETERED wake the same way.
        // v4.52 Core 2: a schedule/budget-stamped (or
        // queued) episode the Wi-Fi gate also blocks
        // arms it too — stranded stamp, no wake left
        // when Wi-Fi arrives after process death.
        if (scheduleBlocked || budgetPaused ||
            hasWifiWaitingEpisode() ||
            hasChargingWaitingEpisode() ||
            GateWakePolicy.podcastStrandedWifiWakeNeeded(
                episodes = episodeWakeStates(
                    meteredNow = eng.isMetered(),
                    globalWifiOnly = eng.wifiOnlyEnabled(),
                ),
                budgetPausedNow = budgetPaused,
                meteredNow = eng.isMetered(),
                scheduleBlockedNow = scheduleBlocked,
            )
        ) {
            syncGateWakes()
        }
        startNextEpisodeDownload(
            manualOverrideId = if (manualOverride) id else null,
        )
    }

    /**
     * Move a waiting episode to the front of the
     * podcast download queue (v4.38). Order only:
     * status and every gate flag stay exactly as they
     * were, and the queue re-check below runs the
     * same Wi-Fi / budget / schedule / storage gates
     * as any other start — moving can make an eligible
     * episode start now, it can never make a held one
     * bypass its hold. Returns true only when the
     * order really changed, so the UI button can give
     * honest feedback (already-first / not queued =
     * false, nothing moved).
     */
    fun moveQueuedEpisodeToFront(id: String): Boolean {
        var changed = false
        updateEpisodes { current ->
            val next = PodcastEpisodePlanner
                .moveQueuedToFront(current, id)
            changed = next !== current
            next
        }
        if (changed) {
            refreshEpisodeQueue()
        }
        return changed
    }

    /** True while an episode waits for the scheduler window. */
    fun hasScheduleWaitingEpisode(): Boolean =
        _episodes.value.any {
            it.status == PodcastDownloadStatus.WAITING_SCHEDULE
        }

    /**
     * True while an episode transfer is actually
     * running (v4.53 Enh 1): the shared speed-cap
     * count reads this beside the queue and the
     * updater, so every denominator counts the
     * podcast exactly once.
     */
    fun hasActiveTransfer(): Boolean =
        _episodes.value.any {
            it.status == PodcastDownloadStatus.DOWNLOADING
        }

    /**
     * True while an episode waits on the data budget
     * (v4.45): the budget-boundary wake arms for it
     * exactly like a BUDGET-stamp song job, scheduler
     * on or off. Episodes stay in the podcast queue.
     */
    fun hasBudgetWaitingEpisode(): Boolean =
        _episodes.value.any {
            it.status == PodcastDownloadStatus.WAITING_BUDGET
        }

    /**
     * True while an episode waits on the Wi-Fi gate
     * (v4.51 Core 1): the UNMETERED wake arms for it
     * exactly like a WIFI-stamp song job, scheduler on
     * or off, so process death cannot strand it.
     * Episodes stay in the podcast queue.
     */
    fun hasWifiWaitingEpisode(): Boolean =
        GateWakePolicy.hasWifiWaitingEpisode(
            _episodes.value.map { it.status },
        )

    /** Episode statuses for the wake policy (v4.51). */
    fun episodeStatuses(): List<PodcastDownloadStatus> =
        _episodes.value.map { it.status }

    /**
     * Episodes as the wake arming sees them (v4.52
     * Core 2): status plus whether the Wi-Fi gate
     * blocks the episode right now — global Wi-Fi-only
     * or its own auto/forced rule, on a metered
     * connection. A WAITING_SCHEDULE / WAITING_BUDGET
     * / QUEUED episode with wifiGated true arms the
     * Wi-Fi wake (stranded stamp); episodes stay in
     * this queue and every gate re-checks on the poke.
     */
    fun episodeWakeStates(
        meteredNow: Boolean,
        globalWifiOnly: Boolean,
    ): List<GateWakePolicy.PodcastWakeEpisode> =
        _episodes.value.map { episode ->
            GateWakePolicy.PodcastWakeEpisode(
                status = episode.status,
                wifiGated = meteredNow &&
                    (globalWifiOnly ||
                        episode.autoWifiOnly ||
                        episode.forcedWifiOnly),
                // v4.58 slice C: charging-held auto
                // work arms the charging wake; manual
                // work never does.
                chargingGated = episode.autoChargingOnly &&
                    episode.autoQueued,
            )
        }

    /**
     * Per-show listening minutes for the priority
     * Wi-Fi queue (v4.63 slice C), read from the
     * phone-only no-backup interest ledger. Read
     * only here: no seeding, no writing, and the
     * scores never leave this ordering decision —
     * never backup, never Gemini. No ledger yet, an
     * unreadable one, or no auto Wi-Fi work waiting
     * all read as empty, so the queue keeps its
     * legacy saved order and never blocks on taste.
     */
    private fun wifiShowScores(
        episodes: List<PodcastEpisode>,
        globalWifiOnly: Boolean,
        nowMs: Long,
    ): Map<String, Double> {
        val context = appContext ?: return emptyMap()
        if (episodes.none {
                PodcastWifiPriorityQueue
                    .isWifiPriorityWork(it, globalWifiOnly)
            }
        ) {
            return emptyMap()
        }
        return runCatching {
            val loaded = PodcastInterestLedgerStore(context)
                .loaded()
            if (loaded.outcome ==
                PodcastInterestLedgerStore
                    .LoadOutcome.PRESENT
            ) {
                PodcastWifiPriorityQueue.showScores(
                    episodes, loaded.state, nowMs,
                )
            } else {
                emptyMap()
            }
        }.getOrNull() ?: emptyMap()
    }

    /** Re-check Wi-Fi gating and start the next queued episode. */
    fun refreshEpisodeQueue() {
        // v4.58 slice C: fresh charging reading on
        // every wake (charger wake included), so a
        // charging-held auto episode starts then.
        isChargingNow()
        // v4.34: fresh storage reading on every wake, so
        // freed space releases the auto halt (and a
        // filling phone raises it) without a restart.
        refreshStorageFreeBytes()
        publishStatus()
        startNextEpisodeDownload()
    }

    private fun startNextEpisodeDownload(
        manualOverrideId: String? = null,
    ) {
        val eng = engine ?: return
        // v4.29: if the window closed while episode 1 was
        // downloading, episode 2 must become WAITING_SCHEDULE
        // and the wake work must be synced before any early
        // return (active gate / engine not ready) can strand
        // it as QUEUED until reopen or a manual tap. An
        // override episode stays startable below.
        val scheduleBlocked =
            eng.scheduleStatus(ScheduleKind.PODCAST).decision ==
                ScheduleDecision.WAIT
        if (scheduleBlocked) {
            val marked = updateEpisodes { current ->
                PodcastEpisodePlanner
                    .markScheduleWaiting(current)
            }
            if (marked.any {
                    it.status ==
                        PodcastDownloadStatus.WAITING_SCHEDULE
                }
            ) {
                appContext?.let {
                    runCatching {
                        DownloadScheduleWork.sync(it)
                    }
                }
            }
        }
        if (downloadGate.active() != null) {
            ensureForegroundService()
            return
        }
        if (!eng.engineReady.value) {
            // Queued work is still startable work: keep the process
            // protected while the engine unpacks, and the
            // engineReady collector above starts it when ready.
            publishStatus()
            ensureForegroundService()
            return
        }
        val next = PodcastEpisodePlanner.nextToDownload(
            _episodes.value,
            wifiOnly = eng.wifiOnlyEnabled(),
            metered = eng.isMetered(),
            budgetPaused = eng.budgetStatus().decision ==
                BudgetDecision.PAUSE,
            scheduleBlocked = scheduleBlocked,
            onlyId = manualOverrideId,
            // v4.34: measured at start time; only auto
            // episodes stop, manual behind them runs,
            // and a running episode is never killed.
            storageHaltAuto = autoStorageHalted(),
            // v4.58 slice C: fresh charging truth at
            // start time; only charging-only auto
            // episodes wait, manual behind them runs,
            // and a running episode is never killed.
            charging = isChargingNow(),
            // v4.63 slice C: pin tartib, then
            // zyada-suna show in the Wi-Fi cohort.
            // A named manual pick (onlyId) still
            // wins; every gate above still holds.
            showScores = if (manualOverrideId == null) {
                wifiShowScores(
                    _episodes.value,
                    eng.wifiOnlyEnabled(),
                    System.currentTimeMillis(),
                )
            } else {
                emptyMap()
            },
            nowMs = System.currentTimeMillis(),
        )
        if (next == null) {
            publishStatus()
            return
        }
        // v4.43: only the canonical URL downloads. A
        // sensitive non-canonical URL on an old row
        // (id that cannot canonicalise) fails honestly
        // and the queue moves on — the raw token link
        // never reaches the extractor.
        val downloadUrl = PodcastEpisodeUrlPolicy
            .downloadUrl(next)
        if (downloadUrl == null) {
            _episodeError.value = appContext?.getString(
                R.string.err_not_youtube_podcast_link,
            )
            updateEpisodes { current ->
                PodcastEpisodePlanner.markFailed(current, next.id)
            }
            startNextEpisodeDownload()
            return
        }
        val token = downloadGate.begin(next.id)
        updateEpisodes { current ->
            PodcastEpisodePlanner.markDownloading(current, next.id)
        }
        ensureForegroundService()
        startStallWatchdog(next.id, token)
        eng.downloadPodcastEpisode(
            url = downloadUrl,
            onProgress = { percent, bytes ->
                if (downloadGate.isCurrent(next.id, token)) {
                    // v4.31: percent OR bytes movement
                    // re-arms the stall window.
                    if (PodcastStallPolicy.moved(
                            lastProgressPercent,
                            lastProgressBytes,
                            percent.toInt(), bytes,
                        )
                    ) {
                        lastProgressPercent = percent.toInt()
                        lastProgressBytes = bytes
                        lastProgressAtMs =
                            System.currentTimeMillis()
                    }
                    // Progress is display-only: update state without
                    // rewriting prefs on every tick.
                    synchronized(episodesLock) {
                        _episodes.value =
                            PodcastEpisodePlanner.markProgress(
                                _episodes.value, next.id,
                                percent.toInt(),
                            )
                    }
                    publishStatus()
                }
            },
            onDone = { result ->
                if (downloadGate.isCurrent(next.id, token)) {
                    cancelParkConfirm()
                    stopStallWatchdog()
                    downloadGate.invalidate()
                    updateEpisodes { current ->
            PodcastEpisodePlanner.markDownloaded(
                            current, next.id,
                            fileName = result.file.name,
                            sizeBytes = result.file.length(),
                            title = result.title,
                            show = result.show,
                            durationMs = result.durationMs,)
        }
                    // v4.60 slice C: verify the landed
                    // file at once — a repair backup
                    // becomes deletable only after this
                    // replacement is scan-clean, and the
                    // backup list refreshes with it.
                    scanOfflineIntegrity(
                        force = true,
                        onlyEpisodeId = next.id,
                    )
                    onAutoSlotFreed?.invoke()
                    startNextEpisodeDownload()
                }
            },
            onError = { message ->
                if (downloadGate.isCurrent(next.id, token)) {
                    cancelParkConfirm()
                    // v4.41: error flushes buffered
                    // usage (engine catch does too;
                    // drain is exactly-once).
                    eng.flushUsageAccumulator()
                    stopStallWatchdog()
                    downloadGate.invalidate()
                    _episodeError.value = message
                    updateEpisodes { current ->
            PodcastEpisodePlanner.markFailed(
                            current, next.id,)
        }
                    // v4.60 slice C: a failed repair
                    // puts the kept old copy back, so
                    // the episode is exactly as it was
                    // before the repair started.
                    restoreRepairBackup(next.id, confirmed = true)
                    onAutoSlotFreed?.invoke()
                    startNextEpisodeDownload()
                }
            },
        )
    }

    /**
     * Stall watchdog (v4.30): if the active episode makes
     * no progress for [PodcastStallPolicy.STALL_TIMEOUT_MS]
     * the attempt is failed honestly — gate invalidated
     * first so the cancelled engine's late callbacks are
     * ignored, partial file kept for resume, queue moves
     * on to the next episode instead of hanging forever.
     */
    private fun startStallWatchdog(id: String, token: Long) {
        stopStallWatchdog()
        lastProgressPercent = -1
        lastProgressBytes = -1L
        lastProgressAtMs = System.currentTimeMillis()
        stallJob = scope.launch {
            while (isActive) {
                delay(30_000L)
                if (!downloadGate.isCurrent(id, token)) {
                    return@launch
                }
                if (PodcastStallPolicy.isStalled(
                        lastProgressAtMs,
                        System.currentTimeMillis(),
                    )
                ) {
                    cancelParkConfirm()
                    downloadGate.invalidate()
                    // v4.41: stall cancel flushes
                    // buffered usage via the engine.
                    engine?.cancelPodcastDownload()
                    _episodeError.value = appContext?.getString(
                        R.string.pc_episode_stalled,
                    )
                    updateEpisodes { current ->
            PodcastEpisodePlanner.markFailed(
                            current, id,)
        }
                    onAutoSlotFreed?.invoke()
                    startNextEpisodeDownload()
                    return@launch
                }
            }
        }
    }

    private fun stopStallWatchdog() {
        stallJob?.cancel()
        stallJob = null
    }

    /**
     * Cancel/remove one episode from the podcast download queue.
     * The partial file is kept, so downloading again resumes it.
     */
    /**
     * Cancel only while [id] is still the ACTIVE
     * episode (v4.43, Core 4): a stale notification
     * tap naming a finished episode is a no-op and
     * never dequeues/cancels the next episode.
     */
    fun cancelActiveEpisodeExact(id: String): Boolean {
        if (downloadGate.active() != id) return false
        cancelEpisodeDownload(id)
        return true
    }

    fun cancelEpisodeDownload(id: String) {
        if (downloadGate.active() == id) {
            cancelParkConfirm()
            stopStallWatchdog()
            // Invalidate first (v3.15): the cancelled attempt's
            // late callbacks can never land on a re-queue.
            downloadGate.invalidate()
            engine?.cancelPodcastDownload()
        }
        updateEpisodes { current ->
            PodcastEpisodePlanner.dequeue(current, id)
        }
        onAutoSlotFreed?.invoke()
        startNextEpisodeDownload()
    }

    /**
     * Cancel the whole podcast queue — the notification's Cancel
     * podcast button. Only podcast episodes leave the queue; the
     * Songs / Naat / Qawwali download queue is untouched, nothing
     * is deleted, and partials stay for a later resume. The
     * foreground service stops itself if the song queue is idle.
     */
    fun cancelAllPodcastDownloads() {
        if (downloadGate.active() != null) {
            cancelParkConfirm()
            stopStallWatchdog()
            downloadGate.invalidate()
            engine?.cancelPodcastDownload()
        }
        updateEpisodes { current ->
            PodcastEpisodePlanner.cancelAllQueued(current)
        }
    }

    /**
     * Delete a downloaded episode file. Only with explicit
     * confirmation from the UI, and only the podcast-folder file
     * the planner names — a library song can never be deleted here.
     * The episode entry, resume point and played state stay.
     */
    /**
     * Returns true only when the download is actually gone
     * (v3.15), so cleanup counts stay honest.
     */
    fun deleteDownloadedEpisode(
        id: String,
        confirmed: Boolean,
        // v4.50 Core 5: a user delete sets the
        // marker prefetch/promotion honour;
        // played-cleanup passes false (separate
        // path, no marker).
        userDeleted: Boolean = true,
    ): Boolean {
        val eng = engine ?: return false
        val episode = _episodes.value.firstOrNull { it.id == id }
            ?: return false
        val fileName = PodcastEpisodePlanner.deletableFileName(
            episode, confirmed,
        ) ?: return false
        val file = File(eng.podcastDir, fileName)
        // Belt and braces: the file must sit directly inside the
        // podcast folder, whatever the stored name says.
        if (file.parentFile?.canonicalPath != eng.podcastDir.canonicalPath) {
            return false
        }
        if (file.exists() && !file.delete()) {
            _episodeError.value = appContext?.getString(
                R.string.pc_episode_delete_failed,
            )
            return false
        }
        updateEpisodes { current ->
            PodcastEpisodePlanner.markDownloadDeleted(
                current, id, userDeleted = userDeleted,
            )
        }
        // v4.60 slice C: the row is no longer
        // downloaded, so it leaves the repair queue;
        // any kept repair backup stays listed for
        // its own explicit decision.
        _repairQueue.value =
            _repairQueue.value.filter { it.episodeId != id }
        verifiedOfflineIds.remove(id)
        refreshRepairBackups()
        return true
    }


    /**
     * Offline integrity scan (v4.60 slice C):
     * read-only local check of every downloaded
     * episode — file size on disk plus the playable
     * probe ([DownloadIntegrity.verify]) against the
     * episode's own duration. Broken/incomplete
     * episodes go to the separate [repairQueue];
     * nothing is deleted, moved, renamed, re-queued
     * or status-changed by a scan, and no episode
     * ever enters a library queue. Runs on IO, one
     * at a time, automatic re-scans throttled;
     * [onlyEpisodeId] re-checks one landed file and
     * merges its verdict (repair replacement proof).
     */
    fun scanOfflineIntegrity(
        force: Boolean = false,
        onlyEpisodeId: String? = null,
    ) {
        val eng = engine ?: return
        val now = System.currentTimeMillis()
        if (onlyEpisodeId == null &&
            !PodcastOfflineIntegrityPolicy.scanDue(
                lastRepairScanAtMs, now, force,
            )
        ) {
            return
        }
        if (!repairScanRunning.compareAndSet(false, true)) {
            return
        }
        _repairScanning.value = true
        scope.launch(Dispatchers.IO) {
            try {
                val snapshot = _episodes.value
                val targets = snapshot.filter { episode ->
                    episode.status ==
                        PodcastDownloadStatus.DOWNLOADED &&
                        (onlyEpisodeId == null ||
                            episode.id == onlyEpisodeId)
                }
                val findings = targets.mapNotNull { episode ->
                    assessDownloaded(eng, episode)
                }
                val current = _episodes.value
                if (onlyEpisodeId == null) {
                    _repairQueue.value =
                        PodcastOfflineIntegrityPolicy
                            .repairQueue(current, findings)
                    val brokenIds = findings
                        .map { it.episodeId }.toSet()
                    synchronized(verifiedOfflineIds) {
                        verifiedOfflineIds.clear()
                        verifiedOfflineIds.addAll(
                            targets.map { it.id }
                                .filter { it !in brokenIds },
                        )
                    }
                    lastRepairScanAtMs =
                        System.currentTimeMillis()
                } else {
                    val finding = findings.firstOrNull()
                    val merged = _repairQueue.value
                        .filter { it.episodeId != onlyEpisodeId } +
                        listOfNotNull(finding)
                    _repairQueue.value =
                        PodcastOfflineIntegrityPolicy
                            .repairQueue(current, merged)
                    if (finding == null &&
                        targets.isNotEmpty()
                    ) {
                        verifiedOfflineIds.add(onlyEpisodeId)
                    } else {
                        verifiedOfflineIds.remove(onlyEpisodeId)
                    }
                }
                _repairBackups.value = computeRepairBackups()
            } finally {
                repairScanRunning.set(false)
                _repairScanning.value = false
            }
        }
    }

    /** One downloaded episode's local verdict. */
    private fun assessDownloaded(
        eng: DownloadEngine,
        episode: PodcastEpisode,
    ): PodcastRepairItem? {
        val name = episode.fileName
        if (name == null ||
            !PodcastEpisodePlanner
                .isSafePodcastFileName(name)
        ) {
            return PodcastOfflineIntegrityPolicy.assess(
                episode, null, null,
            )
        }
        val file = File(eng.podcastDir, name)
        if (!file.isFile) {
            return PodcastOfflineIntegrityPolicy.assess(
                episode, null, null,
            )
        }
        val integrity = DownloadIntegrity.verify(
            file,
            expectedDurationSec = episode.durationMs / 1000L,
            isVideo = false,
        )
        return PodcastOfflineIntegrityPolicy.assess(
            episode, file.length(), integrity.reason,
        )
    }

    /** Kept old copies in the podcast folder, by name. */
    private fun computeRepairBackups(
    ): List<PodcastRepairBackup> {
        val eng = engine ?: return emptyList()
        val files = eng.podcastDir.listFiles() ?: return emptyList()
        val queueIds = _repairQueue.value
            .map { it.episodeId }.toSet()
        return files
            .filter { file ->
                file.isFile &&
                    PodcastOfflineIntegrityPolicy
                        .isRepairBackupName(file.name)
            }
            .mapNotNull { file ->
                val episodeId = PodcastOfflineIntegrityPolicy
                    .backupEpisodeId(file.name)
                    ?: return@mapNotNull null
                val episode = _episodes.value
                    .firstOrNull { it.id == episodeId }
                PodcastRepairBackup(
                    episodeId = episodeId,
                    title = episode?.title
                        ?.ifBlank { episodeId } ?: episodeId,
                    backupFileName = file.name,
                    sizeBytes = file.length(),
                    replacementVerified =
                        episode?.status ==
                        PodcastDownloadStatus.DOWNLOADED &&
                        episodeId in verifiedOfflineIds &&
                        episodeId !in queueIds,
                    canDelete =
                        (episode?.status ==
                            PodcastDownloadStatus.DOWNLOADED &&
                            episodeId in verifiedOfflineIds &&
                            episodeId !in queueIds) ||
                            (episode?.userDeleted == true &&
                                episode?.status ==
                                PodcastDownloadStatus
                                    .NOT_DOWNLOADED),
                )
            }
            .sortedBy { it.backupFileName }
    }

    /** Re-list kept old copies (IO, read-only). */
    fun refreshRepairBackups() {
        if (engine == null) return
        scope.launch(Dispatchers.IO) {
            _repairBackups.value = computeRepairBackups()
        }
    }

    /**
     * Start a confirmed repair (v4.60 slice C): the
     * old file is renamed to a repair backup in the
     * same podcast folder — never deleted — and a
     * fresh copy is queued through the normal manual
     * podcast queue, so Wi-Fi-only, budget, schedule
     * and storage gates all apply exactly as for any
     * manual download. A missing file needs no
     * backup; its kept partial (if any) resumes.
     * Returns false, changing nothing, without
     * confirmation, for a stale/double tap, or when
     * the rename cannot be done safely.
     */
    fun startEpisodeRepair(
        id: String,
        confirmed: Boolean,
    ): Boolean {
        val eng = engine ?: return false
        val episode = _episodes.value
            .firstOrNull { it.id == id }
        val inQueue = _repairQueue.value
            .any { it.episodeId == id }
        if (!PodcastOfflineIntegrityPolicy.canStartRepair(
                episode, inQueue, confirmed,
            )
        ) {
            return false
        }
        val name = episode?.fileName
        if (name != null &&
            PodcastEpisodePlanner
                .isSafePodcastFileName(name)
        ) {
            val file = File(eng.podcastDir, name)
            if (file.isFile) {
                if (file.parentFile?.canonicalPath !=
                    eng.podcastDir.canonicalPath
                ) {
                    return false
                }
                val now = System.currentTimeMillis()
                var counter = 0
                var backup: File? = null
                while (backup == null && counter <= 99) {
                    val candidateName =
                        PodcastOfflineIntegrityPolicy
                            .backupFileName(name, now, counter)
                            ?: return false
                    val candidate = File(
                        eng.podcastDir, candidateName,
                    )
                    if (!candidate.exists()) {
                        backup = candidate
                    }
                    counter++
                }
                val target = backup ?: return false
                if (!file.renameTo(target) ||
                    !target.isFile || file.exists()
                ) {
                    _episodeError.value =
                        appContext?.getString(
                            R.string.pc_repair_failed,
                        )
                    return false
                }
            }
        }
        updateEpisodes { current ->
            PodcastRepairPlanner.prepareRepair(current, id)
        }
        _repairQueue.value =
            _repairQueue.value.filter { it.episodeId != id }
        verifiedOfflineIds.remove(id)
        refreshRepairBackups()
        queueEpisodeDownload(id)
        return true
    }

    /**
     * Put a kept old copy back (v4.60 slice C). The
     * automatic call after a failed replacement
     * passes [confirmed] = true internally — it is
     * undoing our own repair, deleting nothing. A
     * user tap after cancelling a repair must pass
     * its own explicit confirmation. Both files stay
     * untouched when a new final file is in the way
     * or a verified replacement already landed.
     */
    fun restoreRepairBackup(
        id: String,
        confirmed: Boolean,
    ): Boolean {
        if (!confirmed) return false
        val eng = engine ?: return false
        val episode = _episodes.value
            .firstOrNull { it.id == id }
        if (episode?.status ==
            PodcastDownloadStatus.DOWNLOADED ||
            episode?.status ==
            PodcastDownloadStatus.DOWNLOADING
        ) {
            return false
        }
        val backup = eng.podcastDir.listFiles()
            ?.filter { file ->
                file.isFile &&
                    PodcastOfflineIntegrityPolicy
                        .backupEpisodeId(file.name) == id
            }
            ?.maxByOrNull { it.name }
            ?: return false
        val originalName = PodcastOfflineIntegrityPolicy
            .originalFileName(backup.name) ?: return false
        val target = File(eng.podcastDir, originalName)
        val replacementVerified =
            episode?.status ==
                PodcastDownloadStatus.DOWNLOADED &&
                id in verifiedOfflineIds
        if (!PodcastOfflineIntegrityPolicy.canRestoreBackup(
                backupExists = backup.isFile,
                targetExists = target.exists(),
                replacementVerified = replacementVerified,
            )
        ) {
            refreshRepairBackups()
            return false
        }
        if (backup.parentFile?.canonicalPath !=
            eng.podcastDir.canonicalPath ||
            !backup.renameTo(target) || !target.isFile
        ) {
            refreshRepairBackups()
            return false
        }
        updateEpisodes { current ->
            PodcastRepairPlanner.restoreBackup(
                current, id, originalName, target.length(),
            )
        }
        refreshRepairBackups()
        // The restored copy is the broken one: it
        // re-enters the repair queue honestly.
        scanOfflineIntegrity(force = true, onlyEpisodeId = id)
        return true
    }

    /**
     * Delete ONE kept old copy (v4.60 slice C): only
     * with explicit confirmation, only a well-formed
     * repair backup directly inside the podcast
     * folder, and only after the replacement landed
     * and scan-verified — or after the user already
     * explicitly deleted that episode's download.
     * No bulk delete, no wipe, ever.
     */
    fun deleteRepairBackup(
        backupFileName: String,
        confirmed: Boolean,
    ): Boolean {
        val eng = engine ?: return false
        val episodeId = PodcastOfflineIntegrityPolicy
            .backupEpisodeId(backupFileName) ?: return false
        val episode = _episodes.value
            .firstOrNull { it.id == episodeId }
        val replacementVerified =
            episode?.status ==
                PodcastDownloadStatus.DOWNLOADED &&
                episodeId in verifiedOfflineIds &&
                _repairQueue.value
                    .none { it.episodeId == episodeId }
        val userDeletedDownload =
            episode?.userDeleted == true &&
                episode?.status ==
                PodcastDownloadStatus.NOT_DOWNLOADED
        if (!PodcastOfflineIntegrityPolicy.canDeleteBackup(
                confirmed = confirmed,
                backupName = backupFileName,
                replacementVerified = replacementVerified,
                userDeletedDownload = userDeletedDownload,
            )
        ) {
            return false
        }
        val file = File(eng.podcastDir, backupFileName)
        if (file.parentFile?.canonicalPath !=
            eng.podcastDir.canonicalPath || !file.isFile
        ) {
            return false
        }
        if (!file.delete()) {
            _episodeError.value = appContext?.getString(
                R.string.pc_repair_failed,
            )
            return false
        }
        refreshRepairBackups()
        return true
    }

    /**
     * Manual category choice (v4.46 Core 8): the user's
     * own pick is stored as MANUAL and local/Gemini
     * classify must never overwrite it. Only the
     * category fields move — file, position, played
     * state and queue state stay exactly as they are.
     * Tapping the category the row already shows is
     * safe and locks nothing (v4.47 Core 7): the row
     * can always return to Auto through
     * [clearEpisodeCategoryToAuto].
     */
    fun setEpisodeCategory(id: String, category: PodcastCategory) {
        updateEpisodes { current ->
            current.map { episode ->
                if (episode.id == id) {
                    episode.copy(
                        category = category,
                        categorySource =
                            PodcastCategorySource.MANUAL,
                    )
                } else {
                    episode
                }
            }
        }
    }

    /**
     * Back to Auto (v4.47 Core 7): release the MANUAL
     * pick (or any stored source) and return the row
     * to the automatic path — local keyword classify
     * plus the show-inherit suggestion, source
     * LOCAL/NONE, so Gemini classify is eligible
     * again. Only the category fields move; file,
     * position, played and queue state stay, nothing
     * is deleted. Returns the row's title+show
     * fingerprint so the caller can forget its
     * attempted-ledger entry, or null when the id is
     * unknown.
     */
    fun clearEpisodeCategoryToAuto(id: String): String? {
        var fingerprint: String? = null
        updateEpisodes { current ->
            current.map { episode ->
                if (episode.id == id) {
                    fingerprint = com.offerpk.musicdownloader
                        .ai.PodcastCategoryAiPolicy
                        .fingerprintOf(episode)
                    com.offerpk.musicdownloader.ai
                        .PodcastCategoryAiPolicy
                        .autoCategoryFor(episode, current)
                } else {
                    episode
                }
            }
        }
        return fingerprint
    }

    // ---- Podcast Up Next (v4.62 slice A) ----
    // Listening order only, podcast-only, local:
    // every change commits to the existing episode
    // store at once, so a restart / process kill
    // restores the exact queue. Nothing here
    // downloads, deletes or marks anything, and a
    // played episode can never enter by itself.

    fun addEpisodeToUpNext(id: String) {
        updateEpisodes(commit = true) { current ->
            PodcastUpNextPlanner.add(current, id)
        }
    }

    fun removeEpisodeFromUpNext(id: String) {
        updateEpisodes(commit = true) { current ->
            PodcastUpNextPlanner.remove(current, id)
        }
    }

    fun setEpisodeUpNextPinned(id: String, pinned: Boolean) {
        updateEpisodes(commit = true) { current ->
            PodcastUpNextPlanner.setPinned(
                current, id, pinned,
            )
        }
    }

    fun moveEpisodeInUpNext(id: String, toIndex: Int) {
        updateEpisodes(commit = true) { current ->
            PodcastUpNextPlanner.move(current, id, toIndex)
        }
    }

    fun moveEpisodeInUpNextBy(id: String, delta: Int) {
        updateEpisodes(commit = true) { current ->
            PodcastUpNextPlanner.moveBy(current, id, delta)
        }
    }

    fun setEpisodePlayed(id: String, played: Boolean) {
        val wasPlayed = _episodes.value
            .firstOrNull { it.id == id }?.played == true
        updateEpisodes { current ->
            PodcastEpisodePlanner.setPlayed(current, id, played)
        }
        // Marking played is a finish for prefetch
        // purposes (v4.37); unmarking never queues.
        if (played && !wasPlayed) {
            onEpisodeFinished?.invoke()
        }
    }

    /**
     * Save the per-episode resume point while listening (throttled:
     * prefs are rewritten at most every few seconds of movement,
     * plus immediately when the episode finishes).
     *
     * [force] (v3.78) is the playback service's exact save on
     * pause / player error / destroy: it bypasses the throttle
     * and commits to disk at once, so pausing from the
     * notification with the screen off — where no podcast screen
     * is open to save — still lands on the exact second. An id
     * that is not a known episode (an ad-hoc podcast stream)
     * saves nothing, exactly as before.
     */
    /** True when [id] is a known episode row (v4.41). */
    fun isKnownEpisode(id: String): Boolean =
        _episodes.value.any { it.id == id }

    fun updateEpisodePosition(
        id: String,
        positionMs: Long,
        durationMs: Long,
        force: Boolean = false,
    ) {
        val episode = _episodes.value.firstOrNull { it.id == id } ?: return
        // v4.57: one finished truth with the planner,
        // on the effective duration (a Dekho tick can
        // report position before duration is known).
        val finished = PodcastEpisodePlanner.isFinished(
            positionMs,
            if (durationMs > 0) durationMs else episode.durationMs,
        )
        if (!PodcastPositionSavePolicy.shouldSave(
                episodeId = id,
                lastSavedEpisodeId = lastPositionSavedId,
                lastSavedPositionMs = lastPositionSavedMs,
                positionMs = positionMs,
                finished = finished,
                storedPositionMs = episode.positionMs,
                force = force,
            )
        ) {
            return
        }
        lastPositionSavedId = id
        lastPositionSavedMs = positionMs
        updateEpisodes(commit = force) { current ->
            PodcastEpisodePlanner.updatePosition(
                current, id, positionMs, durationMs,
            )
        }
        // First finish transition only (v4.37): backlog
        // prefetch may queue the next oldest unplayed.
        if (finished && !episode.played) {
            onEpisodeFinished?.invoke()
        }
    }

    /**
     * Wi-Fi arriving (or any network change) re-checks the gate, so
     * a WAITING_WIFI episode starts without the user reopening the
     * tab. Registered once; the callback only ever refreshes the
     * podcast queue.
     */
    private fun registerNetworkCallback(context: Context) {
        runCatching {
            val connectivity = context.getSystemService(
                ConnectivityManager::class.java,
            ) ?: return
            connectivity.registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        scope.launch {
                            pauseActiveIfMetered()
                            refreshEpisodeQueue()
                        }
                    }

                    override fun onLost(network: Network) {
                        scope.launch {
                            pauseActiveIfMetered()
                            publishStatus()
                        }
                    }

                    // Same network, metered flag flipped
                    // (hotspot/VPN): re-check both ways.
                    override fun onCapabilitiesChanged(
                        network: Network,
                        capabilities:
                            android.net.NetworkCapabilities,
                    ) {
                        scope.launch {
                            pauseActiveIfMetered()
                            refreshEpisodeQueue()
                        }
                    }
                },
            )
        }
    }

    private const val EPISODE_PREFS = "podcast-episodes"
    private const val KEY_EPISODES = "episodes"
}
