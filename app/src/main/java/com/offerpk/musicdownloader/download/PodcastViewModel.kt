package com.offerpk.musicdownloader.download

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.PlaybackException
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.ai.AiAutoNetworkKind
import com.offerpk.musicdownloader.ai.AiNetworkPolicy
import com.offerpk.musicdownloader.ai.GeminiKeyStore
import com.offerpk.musicdownloader.ai.GeminiPodcastClient
import com.offerpk.musicdownloader.ai.PodcastAutoRecheckBus
import com.offerpk.musicdownloader.ai.PodcastCategoryAiPolicy
import com.offerpk.musicdownloader.ai.PodcastCategoryAiService
import com.offerpk.musicdownloader.ai.PodcastCategoryAutoDecision
import com.offerpk.musicdownloader.ai.PodcastCategoryClassifyFailure
import com.offerpk.musicdownloader.ai.PodcastCategoryClassifyStatus
import com.offerpk.musicdownloader.ai.PodcastClassifyAttemptStore
import com.offerpk.musicdownloader.ai.PodcastClassifyLedger
import com.offerpk.musicdownloader.diagnostics.SecretScrub
import com.offerpk.musicdownloader.playback.PreviewTrack
import com.offerpk.musicdownloader.playback.StreamKind
import com.offerpk.musicdownloader.playback.StreamRecoveryPolicy
import com.offerpk.musicdownloader.playback.StreamRecoveryTracker
import com.offerpk.musicdownloader.search.SearchEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.io.File
import kotlinx.coroutines.launch

sealed interface PodcastState {
    data object Idle : PodcastState
    data class Resolving(val url: String) : PodcastState
    data class Playing(val track: PreviewTrack) : PodcastState
    /**
     * Short plain-language [message] for the user; the raw yt-dlp log
     * (if any) rides in [details] and is shown only behind a
     * "Details" toggle — never dumped as the main message.
     */
    data class Error(val message: String, val details: String? = null) : PodcastState
}

/**
 * Why a Gemini category classify could not finish
 * (v4.46; v4.47 Core 6 har wajah alag). Every cause
 * keeps its own value so slice C can show its own
 * salees line for each: no key saved is not an
 * invalid key, a rate limit is not a network fault,
 * waiting for Wi-Fi is not auto-off, and a model
 * that was not found is not an unknown error.
 */
enum class PodcastCategoryClassifyUiFailure {
    NO_KEY,
    INVALID_KEY,

    /** Permission refused (v4.50 Enh 3), its own line. */
    PERMISSION_DENIED,
    RATE_LIMITED,
    WAITING_WIFI,
    AUTO_OFF,
    MODEL_NOT_FOUND,
    NETWORK,
    BAD_ANSWER,
    UNKNOWN,
}

/**
 * Gemini category-classify status (v4.46 Core 6,
 * v4.47 Core 6 status sach), slice B contract as
 * used by the slice C UI:
 * [PodcastViewModel.categoryClassifyState] +
 * [PodcastViewModel.classifyCategoriesWithGemini].
 * The UI shows every state truthfully — no key with
 * the settings path, running with the real
 * done/total of the run, done with the applied
 * count and how many eligible episodes remain,
 * nothing-left as its own state (never a fake
 * "done 0"), or the failure reason with how many
 * remain and a retry button. The key itself never
 * appears here, in logs or in backup.
 */
sealed interface PodcastCategoryClassifyState {
    data object Idle : PodcastCategoryClassifyState
    data object NoKey : PodcastCategoryClassifyState
    data class Running(
        val done: Int,
        val total: Int,

        /**
         * The user's own tap is running (v4.52
         * Enh 4); an automatic run instead leaves
         * the button usable to queue a manual tap.
         */
        val manualRun: Boolean = false,

        /**
         * A manual tap is saved behind this
         * automatic run and runs by itself when it
         * ends, gate-fail included (v4.52 Enh 4).
         */
        val pendingManual: Boolean = false,
    ) : PodcastCategoryClassifyState
    data class Done(
        val classifiedCount: Int,
        val remainingCount: Int,
    ) : PodcastCategoryClassifyState
    data object NothingLeft : PodcastCategoryClassifyState
    data class Failed(
        val failure: PodcastCategoryClassifyUiFailure,
        val remainingCount: Int,
    ) : PodcastCategoryClassifyState
}

/** A resolved podcast, waiting for MainActivity to hand it to the player. */
data class PodcastPlayRequest(
    val track: PreviewTrack,
    val startPositionMs: Long,
    /** Podcast-internal field name (v4.47), never a library category. */
    val podcastCategory: String? = null,
)

/**
 * The last podcast the user was listening to, saved on the phone
 * (SharedPreferences, written by PodcastScreen) so reopening the
 * tab can offer to resume where they left off. Only the link,
 * title, position and speed are kept — never any audio.
 */
data class SavedPodcast(
    val url: String,
    val title: String,
    val positionMs: Long,
    val durationMs: Long,
    val speed: Float,
) {
    /**
     * Worth offering a resume for: far enough in that starting
     * over would lose something, and not so close to the end that
     * it is effectively finished.
     */
    fun isResumable(): Boolean =
        url.isNotBlank() &&
            positionMs >= RESUME_MIN_POSITION_MS &&
            (durationMs <= 0 || positionMs < durationMs - RESUME_END_MARGIN_MS)

    companion object {
        /** Speeds offered on the podcast tab. */
        val SPEEDS = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)

        /** Below this, a resume offer is pointless — just start over. */
        const val RESUME_MIN_POSITION_MS = 10_000L

        /** This close to the end counts as finished. */
        const val RESUME_END_MARGIN_MS = 10_000L
    }
}

/**
 * The single saved-podcast slot's storage (v4.41):
 * one owner for the prefs name/keys, shared by the
 * podcast screen and the playback service's periodic
 * save, so the two can never drift onto different
 * keys. Only link, title, position, duration and
 * speed — never audio, never a stream URL.
 */
object SavedPodcastStore {

    const val PREFS = "podcast-resume"
    private const val KEY_URL = "url"
    private const val KEY_TITLE = "title"
    private const val KEY_POSITION_MS = "position_ms"
    private const val KEY_DURATION_MS = "duration_ms"
    const val KEY_SPEED = "speed"

    fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun read(prefs: android.content.SharedPreferences):
        SavedPodcast? {
        val url = prefs.getString(KEY_URL, null)
            ?.takeIf { it.isNotBlank() } ?: return null
        return SavedPodcast(
            url = url,
            title = prefs.getString(KEY_TITLE, "") ?: "",
            positionMs = prefs.getLong(KEY_POSITION_MS, 0L),
            durationMs = prefs.getLong(KEY_DURATION_MS, 0L),
            // A corrupt/old saved speed snaps to a chip.
            speed = StreamRecoveryPolicy.sanitizeSpeed(
                prefs.getFloat(KEY_SPEED, 1f), SavedPodcast.SPEEDS,
            ),
        )
    }

    fun write(
        prefs: android.content.SharedPreferences,
        saved: SavedPodcast,
    ) {
        // KEY_SPEED is the GLOBAL podcast speed (v4.59
        // slice A): only an explicit global chip choice
        // writes it. A resume-point save must not promote
        // a per-show speed into the global fallback for
        // every other show, so [SavedPodcast.speed] is
        // carried in memory only here.
        prefs.edit()
            .putString(KEY_URL, saved.url)
            .putString(KEY_TITLE, saved.title)
            .putLong(KEY_POSITION_MS, saved.positionMs)
            .putLong(KEY_DURATION_MS, saved.durationMs)
            .apply()
    }

    fun clear(prefs: android.content.SharedPreferences) {
        // Speed survives start-over (v4.03); only the
        // resume point goes.
        prefs.edit()
            .remove(KEY_URL).remove(KEY_TITLE)
            .remove(KEY_POSITION_MS).remove(KEY_DURATION_MS)
            .apply()
    }
}

/**
 * Podcast: stream a YouTube video's audio in the background, without
 * downloading anything. The user pastes a link, the stream URL is
 * resolved on the device with yt-dlp (the same downloader the rest of
 * the app uses), and the audio plays through the existing foreground
 * playback service — it keeps playing with the screen off, in the
 * background, and across tab switches, until the user stops it.
 *
 * Stream URLs expire after a few hours (YouTube time-limits them), so
 * a long podcast can die mid-play with an HTTP 403 — possibly more
 * than once in one sitting. Each expiry incident is re-resolved and
 * playback resumes where it stopped (see StreamRecoveryTracker: a
 * new recovery needs real progress or time since the last, so a
 * dead stream can never spin a retry loop); anything else fails
 * with a plain error and a Play button — never a silent stop.
 *
 * A new link while one plays stops the old stream and starts the new
 * one (the player holds one item; handing it a new track replaces
 * the old one). Nothing is ever added to the Library and no episode
 * ever enters a Songs/Naat/Qawwali queue.
 *
 * Episode manager (v2.61, foreground downloads v2.62): episodes
 * the user adds are kept in [episodes] with per-episode resume
 * position and played/unplayed state. Downloading is explicit and
 * runs in [PodcastDownloadManager]'s app-scoped one-at-a-time
 * podcast queue (separate from the song download queue) under the
 * foreground download service, so it keeps progressing in the
 * background; it respects Download-only-on-Wi-Fi and saves only
 * into the podcast-only folder — never the library. This
 * ViewModel only delegates episode work to the manager, so
 * clearing it can never stop a download. A downloaded episode
 * plays from its local file; anything else streams as before.
 */
class PodcastViewModel(
    private val context: Context,
    private val searchEngine: SearchEngine,
    private val downloadEngine: DownloadEngine,
) : ViewModel() {
    private val _state = MutableStateFlow<PodcastState>(PodcastState.Idle)
    val state: StateFlow<PodcastState> = _state.asStateFlow()

    private val _playRequest = MutableStateFlow<PodcastPlayRequest?>(null)
    val playRequest: StateFlow<PodcastPlayRequest?> = _playRequest.asStateFlow()

    /** Engine readiness lives on the YouTube engine — YoutubeDL.init runs once. */
    val engineReady: StateFlow<Boolean> = downloadEngine.engineReady
    val ytdlpVersion: StateFlow<String?> = downloadEngine.ytdlpVersion

    private var resolveJob: Job? = null
    private var currentVideoId: String? = null
    private var currentTrack: PreviewTrack? = null

    // ---- Episode manager: owned by PodcastDownloadManager ----
    // (app-scoped, foreground-service backed since v2.62; this
    // ViewModel is a thin delegate so the queue outlives the UI.)

    init {
        PodcastDownloadManager.init(context, downloadEngine)
    }

    val episodes: StateFlow<List<PodcastEpisode>> =
        PodcastDownloadManager.episodes

    val episodeError: StateFlow<String?> =
        PodcastDownloadManager.episodeError

    fun clearEpisodeError() =
        PodcastDownloadManager.clearEpisodeError()

    fun addEpisode(rawUrl: String): String? =
        PodcastDownloadManager.addEpisode(rawUrl)

    fun addAndDownloadEpisode(rawUrl: String) =
        PodcastDownloadManager.addAndDownloadEpisode(rawUrl)

    fun queueEpisodeDownload(id: String) =
        PodcastDownloadManager.queueEpisodeDownload(id)

    /** True while the podcast scheduler window is closed. */
    fun scheduleBlockedNow(): Boolean =
        downloadEngine.scheduleStatus(ScheduleKind.PODCAST)
            .decision == ScheduleDecision.WAIT

    /** Why the podcast scheduler holds work (v4.24). */
    fun scheduleReasonNow(): ScheduleWaitReason? =
        downloadEngine.scheduleStatus(ScheduleKind.PODCAST)
            .reason

    /** Manual override: start this episode despite the scheduler. */
    fun downloadEpisodeNowAnyway(id: String) =
        PodcastDownloadManager.queueEpisodeDownload(
            id, manualOverride = true,
        )

    fun refreshEpisodeQueue() =
        PodcastDownloadManager.refreshEpisodeQueue()

    fun cancelEpisodeDownload(id: String) =
        PodcastDownloadManager.cancelEpisodeDownload(id)

    fun deleteDownloadedEpisode(id: String, confirmed: Boolean) =
        PodcastDownloadManager.deleteDownloadedEpisode(id, confirmed)

    fun setEpisodePlayed(id: String, played: Boolean) =
        PodcastDownloadManager.setEpisodePlayed(id, played)

    // Podcast Up Next (v4.62 slice A): thin
    // delegates; the manager owns persistence.
    fun addEpisodeToUpNext(id: String) =
        PodcastDownloadManager.addEpisodeToUpNext(id)

    fun removeEpisodeFromUpNext(id: String) =
        PodcastDownloadManager.removeEpisodeFromUpNext(id)

    fun setEpisodeUpNextPinned(id: String, pinned: Boolean) =
        PodcastDownloadManager.setEpisodeUpNextPinned(
            id, pinned,
        )

    fun moveEpisodeInUpNextBy(id: String, delta: Int) =
        PodcastDownloadManager.moveEpisodeInUpNextBy(
            id, delta,
        )

    // ---- Gemini category classify (v4.46 Core 5/6;
    // v4.47 slice B Core 4/5/6/7) ----
    // The user's own key, read via GeminiKeyStore only;
    // episode title + show only ever leave the phone,
    // scrubbed of links/emails/phones/domains/tokens.
    // No key / failure keeps the local category and a
    // truthful status; MANUAL/GEMINI are never
    // overwritten and an answer lands only on a
    // fingerprint match. Attempted/cooldown state
    // persists phone-only (noBackupFilesDir) as
    // fingerprint + time + failure count, so a cold
    // start never re-spends key quota; a manual retry
    // is always allowed.

    private val categoryAiService = PodcastCategoryAiService(
        readKey = { GeminiKeyStore(context).read() },
        generate = { key, prompt ->
            GeminiPodcastClient.classifyCategories(key, prompt)
        },
    )

    private val _podcastCategoryClassifyStatus =
        MutableStateFlow<PodcastCategoryClassifyStatus>(
            PodcastCategoryClassifyStatus.Idle,
        )

    /**
     * Classify status for the UI: idle / no-key /
     * running(done,total) / done(applied,remaining) /
     * nothing-left / failed(reason,remaining).
     */
    val podcastCategoryClassifyStatus:
        StateFlow<PodcastCategoryClassifyStatus> =
        _podcastCategoryClassifyStatus.asStateFlow()

    private var classifyJob: Job? = null

    /** Is the in-flight classify run the user's tap? */
    private var classifyRunManual: Boolean = false

    /**
     * Manual tap saved during an automatic run
     * (v4.52 Enh 4): it runs by itself the moment
     * that run ends — gate-fail, failure, no-key or
     * done — instead of being silently dropped.
     */
    private var pendingManualClassify: Boolean = false

    /**
     * Running status with the pending-manual sach
     * carried through every progress tick, so a
     * saved tap never flickers away (v4.52 Enh 4).
     */
    private fun setClassifyRunning(
        done: Int,
        total: Int,
        manual: Boolean,
    ) {
        _podcastCategoryClassifyStatus.value =
            PodcastCategoryClassifyStatus.Running(
                done = done,
                total = total,
                manualRun = manual,
                pendingManual = pendingManualClassify,
            )
    }

    /**
     * Clock clamp normalise (v4.52 Enh 3): a
     * future-stamped ledger loads/waits clamped to
     * now and persists in that form, so the
     * cooldown really ends one window later.
     */
    private fun clampClassifyLedger() {
        val clamped = PodcastCategoryAiPolicy
            .clampedLedger(
                classifyLedger,
                System.currentTimeMillis(),
            )
        if (clamped !== classifyLedger) {
            classifyLedger = clamped
            persistClassifyLedger()
        }
    }

    /**
     * Attempted/cooldown ledger store (v4.47 Core 4):
     * noBackupFilesDir like the key store, so it is
     * outside cloud backup, device transfer and the
     * app JSON backup. Fingerprint + time + count
     * only — never title, key, interest or history.
     */
    private val classifyAttemptStore =
        PodcastClassifyAttemptStore(
            File(context.noBackupFilesDir, "ai"),
        )

    /**
     * Ledger as loaded at cold start and kept current
     * in memory; every change is persisted at once.
     * The file is short fingerprint lines, so the
     * one read here is cheap and the auto trigger's
     * first decision already honours past attempts.
     */
    private var classifyLedger: PodcastClassifyLedger =
        classifyAttemptStore.read()

    private fun persistClassifyLedger() {
        // Synchronous on purpose: the bounded ledger
        // file is tiny, and ordered writes guarantee a
        // newer ledger can never be overwritten by an
        // older one racing it on another thread.
        classifyAttemptStore.write(classifyLedger)
    }

    // Auto-trigger emission guard: progress ticks emit
    // often, so an unchanged eligible set is re-checked
    // at most once a minute (key presence is a file
    // stat; the cooldown retry still gets its chance).
    private var lastAutoEligibleSignature: Int? = null
    private var lastAutoCheckAtMs: Long = 0L

    /** Pending cooldown/backoff/omitted recheck (Core 2). */
    private var recheckJob: Job? = null

    /** Network callbacks can burst; recheck at most 1/3s. */
    private var lastNetworkRecheckAtMs: Long = 0L

    /**
     * Omitted-retry burst guard (v4.48 Core 1): rows
     * Gemini omitted from the last answered batch are
     * not re-asked before this time, however often
     * episodes emit meanwhile. A genuinely new
     * eligible row is not held by it.
     */
    private var omittedFingerprints: Set<String> =
        emptySet()
    private var omittedRetryNotBeforeMs: Long = 0L

    private var networkCallback:
        ConnectivityManager.NetworkCallback? = null

    init {
        viewModelScope.launch {
            episodes.collect { current ->
                maybeAutoClassifyWithGemini(current)
            }
        }
        // v4.48 Core 2 recheck triggers. Each only
        // means "look again": every gate (key, auto
        // switch, Wi-Fi-only, backoff, cooldown, caps)
        // decides exactly as before.
        viewModelScope.launch {
            var first = true
            PodcastAutoRecheckBus.requests.collect {
                // Key saved / auto switch on / Wi-Fi
                // gate loosened on the settings screen.
                if (first) {
                    first = false
                } else {
                    recheckAutoClassify()
                }
            }
        }
        registerNetworkRecheck()
    }

    /**
     * Wi-Fi wapas (v4.48 Core 2): a network becoming
     * available or its capabilities changing (captive
     * sign-in completing, metered flipping) re-runs
     * the gate check, so a WAITING_WIFI classify does
     * not sit until the next episodes emission. The
     * callback only rings the bell; AiNetworkPolicy
     * still decides validated-unmetered truth.
     */
    private fun registerNetworkRecheck() {
        val manager = context.getSystemService(
            ConnectivityManager::class.java,
        ) ?: return
        val callback =
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    onNetworkMaybeBack()
                }

                override fun onCapabilitiesChanged(
                    network: Network,
                    capabilities:
                    android.net.NetworkCapabilities,
                ) {
                    onNetworkMaybeBack()
                }
            }
        runCatching {
            manager.registerDefaultNetworkCallback(callback)
            networkCallback = callback
        }
    }

    private fun onNetworkMaybeBack() {
        val now = System.currentTimeMillis()
        if (now - lastNetworkRecheckAtMs <
            NETWORK_RECHECK_MIN_MS
        ) {
            return
        }
        lastNetworkRecheckAtMs = now
        // Callback thread: hop to the ViewModel scope
        // before touching classify state.
        viewModelScope.launch { recheckAutoClassify() }
    }

    override fun onCleared() {
        networkCallback?.let { callback ->
            runCatching {
                context.getSystemService(
                    ConnectivityManager::class.java,
                )?.unregisterNetworkCallback(callback)
            }
        }
        networkCallback = null
        super.onCleared()
    }

    /**
     * Look again now (v4.48 Core 2): bypasses only
     * the unchanged-set emission guard, never a gate.
     */
    fun recheckAutoClassify() {
        lastAutoEligibleSignature = null
        maybeAutoClassifyWithGemini(episodes.value)
    }

    /** One pending recheck; a newer schedule replaces it. */
    private fun scheduleRecheck(delayMs: Long) {
        recheckJob?.cancel()
        recheckJob = viewModelScope.launch {
            delay(delayMs.coerceAtLeast(0L))
            recheckAutoClassify()
        }
    }

    /**
     * Schedule the recheck for when the failure
     * cooldown / 429 backoff ends (v4.48 Core 2), if
     * either gate is holding. Eligible rows only —
     * nothing to retry schedules nothing.
     */
    private fun scheduleGateRecheck() {
        if (eligibleEpisodes().isEmpty()) return
        val delayMs = PodcastCategoryAiPolicy
            .nextAutoRecheckDelayMs(
                ledger = classifyLedger,
                backoffUntilMs =
                GeminiPodcastClient.rateLimitedUntilMs(),
                nowMs = System.currentTimeMillis(),
            ) ?: return
        scheduleRecheck(delayMs)
    }

    /** Eligible episodes right now (NONE/LOCAL only). */
    private fun eligibleEpisodes(): List<PodcastEpisode> =
        episodes.value.filter {
            PodcastCategoryAiPolicy.isEligible(it)
        }

    /**
     * Manual classify / retry tap. A manual tap is the
     * user's own choice, so it is always allowed: the
     * attempted ledger, the failure cooldown and the
     * automatic-traffic switches (auto-network off,
     * Wi-Fi-only on captive or metered data) never
     * block it. The shared 429 backoff still answers
     * truthfully through the service result.
     */
    fun classifyWithGemini() {
        launchClassifyWithGemini(manual = true)
    }

    private fun launchClassifyWithGemini(manual: Boolean) {
        if (classifyJob?.isActive == true) {
            // Pending manual (v4.52 Enh 4): a tap
            // during an automatic run is saved, not
            // dropped — it runs by itself when the
            // automatic run ends, gate-fail included
            // (the manual run is not gate-bound). A
            // tap during a manual run is already
            // being served and queues nothing.
            if (manual &&
                PodcastCategoryAiPolicy.pendingManualTap(
                    running = true,
                    runningManual = classifyRunManual,
                ) == PodcastCategoryAiPolicy
                    .PendingManualTap.QUEUE
            ) {
                pendingManualClassify = true
                val status =
                    _podcastCategoryClassifyStatus.value
                if (status is
                    PodcastCategoryClassifyStatus.Running
                ) {
                    _podcastCategoryClassifyStatus.value =
                        status.copy(pendingManual = true)
                }
            }
            return
        }
        classifyRunManual = manual
        classifyJob = viewModelScope.launch {
            var cancelled = false
            try {
                runClassifyWithGemini(manual)
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            } finally {
                val runPending = PodcastCategoryAiPolicy
                    .shouldRunPendingManual(
                        pendingManual =
                        pendingManualClassify,
                        finishedManual = manual,
                        cancelled = cancelled,
                    )
                pendingManualClassify = false
                classifyJob = null
                // A complete Done (nothing remaining)
                // already served the tap: running the
                // pending manual would only overwrite
                // the Done sach with NothingLeft.
                val doneComplete =
                    (_podcastCategoryClassifyStatus.value
                        as? PodcastCategoryClassifyStatus
                        .Done)?.remaining == 0
                if (runPending && !doneComplete &&
                    viewModelScope.isActive
                ) {
                    launchClassifyWithGemini(manual = true)
                }
            }
        }
    }

    /**
     * One classify run, draining the eligible backlog
     * batch by batch (at most
     * [PodcastCategoryAiPolicy.MAX_BATCH] per Gemini
     * call) so Running(done,total) is the real
     * progress of this run and Done reports the real
     * applied + remaining counts. The run stops at
     * the first failure / no-key with that exact
     * reason; rows already applied stay applied.
     * Auto runs skip ledger-exhausted fingerprints;
     * manual runs ask about every eligible row. A
     * fingerprint is never asked twice in one run, so
     * a partial answer can never loop. One run asks
     * at most [PodcastCategoryAiPolicy
     * .MAX_BATCHES_PER_RUN] batches (v4.51 Core 4),
     * auto or manual: a restore/subscribe backlog
     * cannot burn the key quota on one trigger. The
     * remaining backlog is reported in Done, an auto
     * run's backlog is picked up at the next paced
     * recheck, and a manual retry tap is always
     * available for the rest.
     */
    private suspend fun runClassifyWithGemini(manual: Boolean) {
        var total = eligibleEpisodes().size
        if (total == 0) {
            if (manual) {
                _podcastCategoryClassifyStatus.value =
                    PodcastCategoryClassifyStatus.NothingLeft
            }
            return
        }
        var done = 0
        var appliedTotal = 0
        var batchesAsked = 0
        var cappedBacklog = false
        val triedThisRun = mutableSetOf<String>()
        setClassifyRunning(0, total, manual)
        try {
            while (true) {
                val candidates = eligibleEpisodes()
                    .filter { episode ->
                        val fingerprint =
                            PodcastCategoryAiPolicy
                                .fingerprintOf(episode)
                        fingerprint !in triedThisRun &&
                            (manual ||
                                classifyLedger
                                    .attempts[fingerprint]
                                    ?.autoExhausted != true)
                    }
                val batch = PodcastCategoryAiPolicy
                    .selectBatch(candidates)
                if (batch.isEmpty()) break
                if (!PodcastCategoryAiPolicy
                        .runMayAskAnotherBatch(batchesAsked)
                ) {
                    // v4.51 Core 4 run cap: stop here,
                    // report the remaining backlog in
                    // Done below, never burn more quota
                    // on this trigger.
                    cappedBacklog = true
                    break
                }
                if (!manual) {
                    // Gate recheck before EVERY batch
                    // (v4.49 Core 3): Wi-Fi lost or the
                    // auto switch turned off mid-run
                    // stops the next Gemini call, not
                    // just the first. Automatic traffic
                    // follows the existing AI network
                    // rule: auto switch + validated
                    // unmetered Wi-Fi when Wi-Fi-only
                    // is on (captive Wi-Fi never
                    // counts). A closed gate reports
                    // its own truthful reason, counts
                    // NO ledger failure (Gemini was not
                    // asked), and a recheck is timed;
                    // the network/settings bells ring
                    // sooner when the gate opens.
                    val gateFailure =
                        PodcastCategoryAiPolicy
                            .autoGateFailure(
                                AiNetworkPolicy.decide(
                                    context,
                                    AiAutoNetworkKind.PODCAST,
                                    manual = false,
                                ),
                            )
                    if (gateFailure != null) {
                        _podcastCategoryClassifyStatus
                            .value =
                            PodcastCategoryClassifyStatus
                                .Failed(
                                    reason = gateFailure,
                                    remaining =
                                    eligibleEpisodes()
                                        .size,
                                )
                        scheduleRecheck(AUTO_RECHECK_MS)
                        return
                    }
                }
                val batchItems = PodcastCategoryAiPolicy
                    .batchItems(batch)
                val fingerprints =
                    batchItems.map { it.fingerprint }
                triedThisRun += fingerprints
                // One representative per fingerprint
                // (v4.49 Core 2) still processes every
                // duplicate episode carrying it, so
                // progress counts episodes, not calls.
                val batchEpisodeCount = candidates.count {
                    PodcastCategoryAiPolicy
                        .fingerprintOf(it) in fingerprints
                }
                // Episodes arriving mid-run join this
                // run's total, so done can never pass
                // total and the progress stays sach.
                if (done + batchEpisodeCount > total) {
                    total = done + batchEpisodeCount
                }
                setClassifyRunning(done, total, manual)
                batchesAsked++
                when (
                    val result =
                        categoryAiService.classify(batch)
                ) {
                    is PodcastCategoryAiService.Result
                        .NoKey -> {
                        // Not marked attempted: saving a
                        // key later must classify these
                        // rows.
                        _podcastCategoryClassifyStatus.value =
                            PodcastCategoryClassifyStatus
                                .NoKey
                        return
                    }
                    is PodcastCategoryAiService.Result
                        .AlreadyRunning -> {
                        // Single-flight: the run in
                        // flight owns the status;
                        // nothing queued.
                        return
                    }
                    is PodcastCategoryAiService.Result
                        .Answered -> {
                        appliedTotal +=
                            PodcastDownloadManager
                                .applyGeminiPodcastCategoriesGuarded(
                                    batchItems,
                                    result.results,
                                )
                        // v4.48 Core 1 partial sach: only
                        // rows Gemini actually answered
                        // are marked answered; omitted
                        // rows stay eligible for the
                        // bounded automatic retry, and a
                        // manual run's omissions eat none
                        // of that cap.
                        val answeredFingerprints =
                            result.results.keys
                                .mapNotNull { index ->
                                    batchItems
                                        .getOrNull(index)
                                        ?.fingerprint
                                }
                        classifyLedger =
                            PodcastCategoryAiPolicy
                                .ledgerAfterAnswered(
                                    classifyLedger,
                                    answeredFingerprints,
                                    fingerprints -
                                        answeredFingerprints
                                            .toSet(),
                                    System
                                        .currentTimeMillis(),
                                    manual = manual,
                                )
                        persistClassifyLedger()
                        done += batchEpisodeCount
                        setClassifyRunning(done, total, manual)
                    }
                    is PodcastCategoryAiService.Result
                        .Failed -> {
                        classifyLedger =
                            PodcastCategoryAiPolicy
                                .ledgerAfterFailed(
                                    classifyLedger,
                                    fingerprints,
                                    System
                                        .currentTimeMillis(),
                                    // Manual failure never
                                    // eats the auto cap
                                    // (v4.48 Core 1); a
                                    // config failure
                                    // (key/permission/
                                    // model/429) burns no
                                    // cap either, only
                                    // the cooldown
                                    // (v4.52 Core 4).
                                    manual = manual,
                                    reason = result.reason,
                                )
                        persistClassifyLedger()
                        _podcastCategoryClassifyStatus
                            .value =
                            PodcastCategoryClassifyStatus
                                .Failed(
                                    reason = result.reason,
                                    remaining =
                                    eligibleEpisodes()
                                        .size,
                                )
                        // Cooldown/backoff end recheck
                        // (v4.48 Core 2): no episodes
                        // emission is needed for the
                        // automatic retry to get its
                        // bounded chance.
                        scheduleGateRecheck()
                        return
                    }
                }
            }
            val remainingEligible = eligibleEpisodes()
            _podcastCategoryClassifyStatus.value =
                PodcastCategoryClassifyStatus.Done(
                    count = appliedTotal,
                    remaining = remainingEligible.size,
                )
            // Omitted rows (v4.48 Core 1) get their
            // bounded automatic retry after the recheck
            // window — never an immediate re-ask burst,
            // never silently forgotten. Exhausted rows
            // schedule nothing.
            val retryable = remainingEligible.filter {
                episode ->
                classifyLedger.attempts[
                    PodcastCategoryAiPolicy
                        .fingerprintOf(episode),
                ]?.autoExhausted != true
            }
            // A capped AUTO backlog joins the same
            // paced recheck (v4.51 Core 4): emissions
            // of the same set cannot immediately start
            // the next run and defeat the cap, and the
            // scheduled recheck picks the backlog up.
            // A capped MANUAL run schedules nothing —
            // Done shows the remaining count and the
            // retry tap stays available.
            val omittedRetryable = retryable.any {
                PodcastCategoryAiPolicy.fingerprintOf(it) in
                    triedThisRun
            }
            if (retryable.isNotEmpty() &&
                (omittedRetryable ||
                    (cappedBacklog && !manual))
            ) {
                omittedFingerprints = retryable.map {
                    PodcastCategoryAiPolicy.fingerprintOf(it)
                }.toSet()
                omittedRetryNotBeforeMs =
                    System.currentTimeMillis() +
                        AUTO_RECHECK_MS
                scheduleRecheck(AUTO_RECHECK_MS)
            }
        } catch (e: CancellationException) {
            if (_podcastCategoryClassifyStatus.value is
                PodcastCategoryClassifyStatus.Running
            ) {
                _podcastCategoryClassifyStatus.value =
                    PodcastCategoryClassifyStatus.Idle
            }
            throw e
        }
    }

    /**
     * Bounded auto trigger: when unclassified/local-only
     * episodes arrive and a key is present, classify
     * without a tap — but never in a loop and never in
     * a retry storm (see [PodcastCategoryAiPolicy
     * .autoDecisionForFingerprints] over the persisted
     * ledger, so a cold start honours attempts and
     * cooldown from before the restart). No-key and
     * network-gated states still land in the status,
     * truthfully, each with its own reason.
     */
    private fun maybeAutoClassifyWithGemini(
        current: List<PodcastEpisode>,
    ) {
        if (classifyJob?.isActive == true) return
        clampClassifyLedger()
        val eligible = current.filter {
            PodcastCategoryAiPolicy.isEligible(it)
        }
        if (eligible.isEmpty()) return
        val eligibleFingerprints = eligible.map {
            PodcastCategoryAiPolicy.fingerprintOf(it)
        }
        val now = System.currentTimeMillis()
        if (now < omittedRetryNotBeforeMs &&
            eligibleFingerprints.all {
                it in omittedFingerprints
            }
        ) {
            // Only omitted rows waiting out their
            // bounded-retry window: the scheduled
            // recheck owns the retry, emissions do not
            // burst it.
            scheduleRecheck(omittedRetryNotBeforeMs - now)
            return
        }
        val signature = eligibleFingerprints.sorted()
            .hashCode() * 31 +
            classifyLedger.attempts.size
        if (signature == lastAutoEligibleSignature &&
            now - lastAutoCheckAtMs < AUTO_RECHECK_MS
        ) {
            return
        }
        lastAutoEligibleSignature = signature
        lastAutoCheckAtMs = now
        val networkDecision = AiNetworkPolicy.decide(
            context, AiAutoNetworkKind.PODCAST, manual = false,
        )
        val decision = PodcastCategoryAiPolicy
            .autoDecisionForFingerprints(
                eligibleFingerprints = eligibleFingerprints,
                ledger = classifyLedger,
                hasKey = GeminiKeyStore(context).hasKey(),
                running = false,
                networkAllowed =
                AiNetworkPolicy.mayUseNetwork(networkDecision),
                backoffUntilMs =
                GeminiPodcastClient.rateLimitedUntilMs(),
                nowMs = now,
            )
        when (decision) {
            PodcastCategoryAutoDecision.RUN ->
                launchClassifyWithGemini(manual = false)
            PodcastCategoryAutoDecision.NO_KEY ->
                _podcastCategoryClassifyStatus.value =
                    PodcastCategoryClassifyStatus.NoKey
            PodcastCategoryAutoDecision.NETWORK_GATED ->
                _podcastCategoryClassifyStatus.value =
                    PodcastCategoryClassifyStatus.Failed(
                        reason = PodcastCategoryAiPolicy
                            .autoGateFailure(networkDecision)
                            ?: PodcastCategoryClassifyFailure
                                .WAITING_WIFI,
                        remaining = eligible.size,
                    )
            PodcastCategoryAutoDecision.BACKOFF,
            PodcastCategoryAutoDecision.COOLDOWN,
            -> {
                // Status stands; the recheck is timed
                // for the gate's end (v4.48 Core 2) so
                // the retry needs no new emission.
                scheduleGateRecheck()
            }
            else -> {
                // Already-attempted: the status from
                // the attempt itself stands.
            }
        }
    }

    // ---- Categories + interest (v4.46 slice C) ----

    /** Manual category pick; MANUAL, never overwritten. */
    fun setEpisodeCategory(id: String, category: PodcastCategory) =
        PodcastDownloadManager.setEpisodeCategory(id, category)

    /**
     * Back to Auto (v4.47 Core 7 engine): release the
     * MANUAL pick, return the row to LOCAL/NONE so
     * Gemini classify is eligible again, and forget
     * its attempted-ledger entry so the auto trigger
     * may ask about it afresh. Works after a
     * same-category tap exactly the same — a tap
     * never locks the row. The episodes emission
     * re-runs the bounded auto trigger.
     */
    fun clearEpisodeCategoryToAuto(id: String) {
        val fingerprint = PodcastDownloadManager
            .clearEpisodeCategoryToAuto(id) ?: return
        classifyLedger = PodcastCategoryAiPolicy
            .ledgerAfterForget(classifyLedger, fingerprint)
        persistClassifyLedger()
        // Let the next emission re-check at once
        // instead of waiting out the recheck window.
        lastAutoEligibleSignature = null
    }

    /**
     * UI classify state, mapped from slice B status
     * (v4.47 Core 6): real running done/total, done
     * applied + remaining, nothing-left as its own
     * state, and every failure reason mapped to its
     * own UiFailure value — nothing collapsed.
     */
    val categoryClassifyState:
        StateFlow<PodcastCategoryClassifyState> =
        podcastCategoryClassifyStatus.map { status ->
            when (status) {
                PodcastCategoryClassifyStatus.Idle ->
                    PodcastCategoryClassifyState.Idle
                PodcastCategoryClassifyStatus.NoKey ->
                    PodcastCategoryClassifyState.NoKey
                is PodcastCategoryClassifyStatus.Running ->
                    PodcastCategoryClassifyState.Running(
                        status.done, status.total,
                        manualRun = status.manualRun,
                        pendingManual =
                        status.pendingManual,
                    )
                is PodcastCategoryClassifyStatus.Done ->
                    PodcastCategoryClassifyState.Done(
                        status.count, status.remaining,
                    )
                PodcastCategoryClassifyStatus.NothingLeft ->
                    PodcastCategoryClassifyState.NothingLeft
                is PodcastCategoryClassifyStatus.Failed ->
                    PodcastCategoryClassifyState.Failed(
                        failure = when (status.reason) {
                            PodcastCategoryClassifyFailure
                                .INVALID_KEY ->
                                PodcastCategoryClassifyUiFailure
                                    .INVALID_KEY
                            PodcastCategoryClassifyFailure
                                .PERMISSION_DENIED ->
                                PodcastCategoryClassifyUiFailure
                                    .PERMISSION_DENIED
                            PodcastCategoryClassifyFailure
                                .RATE_LIMITED ->
                                PodcastCategoryClassifyUiFailure
                                    .RATE_LIMITED
                            PodcastCategoryClassifyFailure
                                .WAITING_WIFI ->
                                PodcastCategoryClassifyUiFailure
                                    .WAITING_WIFI
                            PodcastCategoryClassifyFailure
                                .AUTO_OFF ->
                                PodcastCategoryClassifyUiFailure
                                    .AUTO_OFF
                            PodcastCategoryClassifyFailure
                                .MODEL_NOT_FOUND ->
                                PodcastCategoryClassifyUiFailure
                                    .MODEL_NOT_FOUND
                            PodcastCategoryClassifyFailure
                                .INVALID_RESPONSE,
                            // Truncated (v4.48 Core 1)
                            // keeps its own engine truth
                            // and the existing bad-answer
                            // salees line; no new string.
                            PodcastCategoryClassifyFailure
                                .TRUNCATED ->
                                PodcastCategoryClassifyUiFailure
                                    .BAD_ANSWER
                            PodcastCategoryClassifyFailure
                                .NETWORK ->
                                PodcastCategoryClassifyUiFailure
                                    .NETWORK
                            PodcastCategoryClassifyFailure
                                .UNKNOWN ->
                                PodcastCategoryClassifyUiFailure
                                    .UNKNOWN
                        },
                        remainingCount = status.remaining,
                    )
            }
        }.stateIn(
            viewModelScope, SharingStarted.Eagerly,
            PodcastCategoryClassifyState.Idle,
        )

    /** Manual Gemini classify tap (slice B engine). */
    fun classifyCategoriesWithGemini() = classifyWithGemini()

    /**
     * Category interest (v4.47 Core 1-3): phone-only
     * no-backup accrual ledger. Seeded once from the
     * v4.46 hisaab (legacy baseline folded in and its
     * old SharedPreferences key cleared by the store),
     * then only really-played steps move it. Taste
     * never enters backup, transfer or a Gemini prompt.
     */
    private val interestStore =
        PodcastInterestLedgerStore(context)
    private val _categoryInterestWeights =
        MutableStateFlow<Map<PodcastCategory, Double>>(
            PodcastCategory.entries.associateWith { 0.0 },
        )
    val categoryInterestWeights:
        StateFlow<Map<PodcastCategory, Double>> =
        _categoryInterestWeights.asStateFlow()

    /**
     * Per-show listening minutes for the priority
     * Wi-Fi queue card order (v4.63 slice C), from
     * the same phone-only ledger, refreshed with the
     * category weights. Display ordering only; the
     * scores never leave the phone.
     */
    private val _wifiShowScores =
        MutableStateFlow<Map<String, Double>>(emptyMap())
    val wifiShowScores: StateFlow<Map<String, Double>> =
        _wifiShowScores.asStateFlow()

    /** Global Wi-Fi-only truth for the queue card. */
    fun wifiOnlyNow(): Boolean =
        downloadEngine.wifiOnlyEnabled()

    init {
        // Manager init (above) loaded episodes
        // synchronously, so the one-time seed sees the
        // real list — never an empty pre-load list.
        runCatching {
            interestStore.migrateLegacyBaseline(
                episodes.value,
                System.currentTimeMillis(),
            )
        }
        refreshCategoryInterestWeights()
        viewModelScope.launch {
            episodes.collect {
                refreshCategoryInterestWeights()
            }
        }
    }

    private fun refreshCategoryInterestWeights() {
        val now = System.currentTimeMillis()
        val state = runCatching { interestStore.load() }
            .getOrNull()
        _categoryInterestWeights.value = runCatching {
            PodcastInterestLedgerPolicy.weights(
                state ?: PodcastInterestLedgerState(),
                episodes.value, now,
            )
        }.getOrElse {
            PodcastCategory.entries.associateWith { 0.0 }
        }
        _wifiShowScores.value = if (state == null) {
            emptyMap()
        } else {
            runCatching {
                PodcastWifiPriorityQueue.showScores(
                    episodes.value, state, now,
                )
            }.getOrNull() ?: emptyMap()
        }
    }

    /** Reset deletes no episode; only interest restarts. */
    fun resetCategoryInterest() {
        runCatching {
            interestStore.reset(System.currentTimeMillis())
        }
        refreshCategoryInterestWeights()
    }

    // ---- Subscriptions (v2.84): PodcastSubscriptionManager ----

    init {
        PodcastSubscriptionManager.init(context, searchEngine, downloadEngine)
    }

    val subscriptions: StateFlow<List<PodcastSubscription>> =
        PodcastSubscriptionManager.subscriptions

    val subscriptionChecking: StateFlow<Boolean> =
        PodcastSubscriptionManager.checking

    val subscriptionCheckProgress:
        StateFlow<PodcastSubscriptionManager.CheckProgress?> =
        PodcastSubscriptionManager.checkProgress

    /**
     * False when the pasted link is not a channel/playlist.
     * A good link checks only itself at once (baseline seed),
     * never every other subscription again.
     */
    fun subscribe(
        rawUrl: String,
    ): PodcastSubscribeOutcome {
        val outcome = PodcastSubscriptionManager
            .subscribeOutcome(rawUrl)
        if (outcome == PodcastSubscribeOutcome.ADDED ||
            outcome ==
            PodcastSubscribeOutcome.ALREADY_SUBSCRIBED
        ) {
            PodcastSubscriptionPlanner
                .normalizeSubscriptionUrl(rawUrl)
                ?.let { checkSubscriptionNow(it) }
        }
        return outcome
    }

    fun unsubscribe(url: String) =
        PodcastSubscriptionManager.unsubscribe(url)

    fun setSubscriptionAutoDownload(url: String, enabled: Boolean) =
        PodcastSubscriptionManager.setAutoDownload(url, enabled)

    fun setSubscriptionAutoWifiOnly(url: String, enabled: Boolean) =
        PodcastSubscriptionManager.setAutoWifiOnly(url, enabled)

    fun setSubscriptionAutoChargingOnly(
        url: String,
        enabled: Boolean,
    ) = PodcastSubscriptionManager
        .setAutoChargingOnly(url, enabled)

    fun setSubscriptionAutoMaxQueue(url: String, choice: Int) =
        PodcastSubscriptionManager.setAutoMaxQueue(url, choice)

    /**
     * Backlog prefetch trigger (v4.37): the toggle
     * turning on asks at once; the manager re-reads
     * the opt-in setting and every gate decides.
     */
    fun runBacklogPrefetch() =
        PodcastSubscriptionManager.runBacklogPrefetch()

    /** Manual check now (background checks run ~every 12 hours). */
    fun checkSubscriptionsNow() {
        viewModelScope.launch {
            PodcastSubscriptionManager.checkNow()
        }
    }

    /** Check exactly one subscription from its own card. */
    fun checkSubscriptionNow(url: String) {
        viewModelScope.launch {
            PodcastSubscriptionManager.checkOneNow(url)
        }
    }

    /**
     * Played cleanup: only ever after explicit
     * confirmation of the review selection
     * (v4.58 slice C), revalidated at confirm.
     */
    fun cleanupPlayedEpisodes(
        confirmed: Boolean,
        selectedIds: Set<String>? = null,
    ): Int = PodcastSubscriptionManager
        .cleanupPlayed(confirmed, selectedIds)

    // v4.60 slice C: offline integrity repair queue.
    // Scan is read-only; repair/restore/delete each
    // need the user's explicit confirmation in the UI.
    val repairQueue: StateFlow<List<PodcastRepairItem>> =
        PodcastDownloadManager.repairQueue
    val repairBackups: StateFlow<List<PodcastRepairBackup>> =
        PodcastDownloadManager.repairBackups
    val repairScanning: StateFlow<Boolean> =
        PodcastDownloadManager.repairScanning

    fun scanOfflineIntegrity(force: Boolean = false) =
        PodcastDownloadManager.scanOfflineIntegrity(force)

    fun startEpisodeRepair(
        id: String,
        confirmed: Boolean,
    ): Boolean = PodcastDownloadManager
        .startEpisodeRepair(id, confirmed)

    fun restoreRepairBackup(
        id: String,
        confirmed: Boolean,
    ): Boolean = PodcastDownloadManager
        .restoreRepairBackup(id, confirmed)

    fun deleteRepairBackup(
        backupFileName: String,
        confirmed: Boolean,
    ): Boolean = PodcastDownloadManager
        .deleteRepairBackup(backupFileName, confirmed)

    fun updateEpisodePosition(
        id: String,
        positionMs: Long,
        durationMs: Long,
        force: Boolean = false,
    ) = PodcastDownloadManager.updateEpisodePosition(
        id, positionMs, durationMs, force,
    )

    /**
     * Really downloaded and playable offline (v4.49
     * Core 4): DOWNLOADED status, safe file name and
     * the file present in the podcast folder. The
     * daily pick's offline fallback pool and its
     * Listen route both read this one truth.
     */
    fun isDownloadedEpisodePlayable(
        episode: PodcastEpisode,
    ): Boolean = PodcastEpisodePlanner.isOfflinePlayable(
        episode,
    ) { name ->
        File(downloadEngine.podcastDir, name).isFile
    }

    /**
     * Play an episode from its resume point: the downloaded file
     * when there is one (offline), otherwise the usual stream.
     * Either way it is a single podcast item — never a library
     * queue, so Songs/Naat/Qawwali stay untouched.
     */
    fun playEpisode(episode: PodcastEpisode) =
        playEpisodeAt(
            episode,
            PodcastEpisodePlanner.resumePositionMs(episode),
        )

    /**
     * Play an episode from an exact point (v4.58 note
     * timeline tap): same single-podcast path as
     * [playEpisode] — downloaded file offline, otherwise
     * stream — only the start point is the caller's (a
     * note's timestamp), clamped by the player request
     * path exactly like a resume point. Never a library
     * queue; sections stay untouched.
     */
    fun playEpisodeAt(
        episode: PodcastEpisode,
        startPositionMs: Long,
    ) {
        val resumeMs = startPositionMs.coerceAtLeast(0L)
        val file = episode.fileName
            ?.takeIf { isDownloadedEpisodePlayable(episode) }
            ?.let { File(downloadEngine.podcastDir, it) }
            ?.takeIf { it.isFile }
        if (file == null) {
            play(episode.url, resumeMs)
            return
        }
        resolveJob?.cancel()
        currentVideoId = episode.id
        val track = PreviewTrack(
            videoId = episode.id,
            title = episode.title.ifBlank { episode.id },
            artist = episode.show,
            thumbnailUrl = null,
            durationSec = episode.durationMs / 1000L,
            streamUrl = Uri.fromFile(file).toString(),
        )
        currentTrack = track
        recovery.reset()
        _state.value = PodcastState.Playing(track)
        _playRequest.value = PodcastPlayRequest(
            track, resumeMs, episode.category?.name,
        )
    }

    /** Expired-URL recoveries for the current stream, once per incident. */
    private val recovery = StreamRecoveryTracker()

    /**
     * Resolve the link and ask the player to stream it.
     * [startPositionMs] resumes a saved podcast where the user
     * left off; 0 starts from the beginning.
     */
    fun play(rawUrl: String, startPositionMs: Long = 0L) {
        val url = rawUrl.trim()
        val videoId = extractYouTubeVideoId(url)
        if (videoId == null) {
            _state.value = PodcastState.Error(
context.getString(R.string.err_not_youtube_podcast_link),
            )
            return
        }
        if (!downloadEngine.engineReady.value) {
            _state.value = PodcastState.Error(
                downloadEngine.engineNotReadyMessage(),
            )
            return
        }
        resolveJob?.cancel()
        currentVideoId = videoId
        currentTrack = null
        recovery.reset()
        _state.value = PodcastState.Resolving(url)
        resolveJob = viewModelScope.launch {
            searchEngine.resolveTrack(videoId)
                .onSuccess { track ->
                    currentTrack = track
                    PodcastDownloadManager.upsertResolved(
                        PodcastEpisode(
                            id = track.videoId,
                            url = track.watchUrl,
                            title = track.title,
                            show = track.artist,
                            durationMs = track.durationSec * 1000L,
                            addedAtMs = System.currentTimeMillis(),
                        ),
                    )
                    _state.value = PodcastState.Playing(track)
                    _playRequest.value = PodcastPlayRequest(
                        track,
                        StreamRecoveryPolicy.clampSeek(
                            startPositionMs,
                            track.durationSec * 1000L,
                        ),
                        episodes.value.firstOrNull {
                            it.id == track.videoId
                        }?.category?.name,
                    )
                }
                .onFailure { error ->
                    _state.value = PodcastState.Error(
                        message = friendlyError(error),
                        details = SecretScrub.scrub(error.message ?: "")
                            .take(DETAILS_MAX_CHARS).takeIf { it.isNotBlank() },
                    )
                }
        }
    }

    fun clearPlayRequest() {
        _playRequest.value = null
    }

    /**
     * The player reported an error while a podcast was playing.
     * [positionMs] is where playback stopped. Only an expired /
     * invalid stream URL is retried, once per incident — any other
     * error (no internet, a removed video) fails plainly instead of
     * looping or silently pretending to still play. Called from
     * MainActivity, which watches the player's error flow.
     */
    fun onPlayerError(error: PlaybackException, positionMs: Long) {
        val track = currentTrack ?: return
        if (_state.value !is PodcastState.Playing) return
        // Any player error ends the "Playing" claim: recover an
        // expired URL, otherwise say plainly what happened. (Before,
        // a non-403 error returned silently and the tab kept showing
        // a playing podcast that had actually stopped.)
        if (!recovery.shouldRetry(
                error.errorCode, positionMs, System.currentTimeMillis(),
            )
        ) {
            _state.value = PodcastState.Error(
                StreamRecoveryPolicy.errorMessage(
                    error.errorCode, StreamKind.PODCAST,
                ).resolve(context),
            )
            return
        }
        val videoId = currentVideoId ?: return
        val resumeMs = StreamRecoveryPolicy.clampSeek(
            positionMs, track.durationSec * 1000L,
        )
        _state.value = PodcastState.Resolving(track.watchUrl)
        resolveJob?.cancel()
        resolveJob = viewModelScope.launch {
            searchEngine.resolveTrack(videoId)
                .onSuccess { newTrack ->
                    currentTrack = newTrack
                    _state.value = PodcastState.Playing(newTrack)
                    _playRequest.value = PodcastPlayRequest(
                        newTrack,
                        StreamRecoveryPolicy.clampSeek(
                            resumeMs, newTrack.durationSec * 1000L,
                        ),
                        episodes.value.firstOrNull {
                            it.id == newTrack.videoId
                        }?.category?.name,
                    )
                }
                .onFailure { err ->
                    _state.value = PodcastState.Error(
                        message = friendlyError(err),
                        details = SecretScrub.scrub(err.message ?: "")
                            .take(DETAILS_MAX_CHARS).takeIf { it.isNotBlank() },
                    )
                }
        }
    }

    /**
     * The stream stopped outside the app (Stop from the notification,
     * or the service going away) while this screen still thought it
     * was playing. Back to idle — the saved link + position stay, so
     * the tab can offer to resume instead of starting over.
     */
    fun onStoppedExternally() {
        resolveJob?.cancel()
        currentVideoId = null
        currentTrack = null
        recovery.reset()
        _state.value = PodcastState.Idle
    }

    /** Stop: back to idle. The saved resume point stays for next time. */
    fun clear() {
        resolveJob?.cancel()
        currentVideoId = null
        currentTrack = null
        recovery.reset()
        _playRequest.value = null
        _state.value = PodcastState.Idle
    }

    fun clearError() {
        if (_state.value is PodcastState.Error) _state.value = PodcastState.Idle
    }

    private fun friendlyError(error: Throwable): String {
        val raw = error.message ?: ""
        val lower = raw.lowercase()
        return context.getString(
            when {
                "age" in lower && ("confirm" in lower || "sign in" in lower) ->
                    R.string.err_age_restricted_play
                "private video" in lower -> R.string.err_video_private
                "video unavailable" in lower -> R.string.err_video_unavailable
                SearchEngine.NO_AUDIO_STREAM in lower ||
                    "no audio stream found" in lower ->
                    R.string.err_no_audio_stream_video
                "403" in raw || "410" in raw -> R.string.err_stream_link_expired
                "timed out" in lower || "timeout" in lower ->
                    R.string.err_timed_out_try_again
                "unknownhost" in lower || "unable to resolve host" in lower ||
                    "network is unreachable" in lower ->
                    R.string.err_no_internet_try_again
                "429" in raw -> R.string.err_yt_rate_limit
                "unable to download" in lower -> R.string.err_could_not_play_video
                raw.isBlank() -> R.string.err_could_not_play_video
                // Generic failure: one short line in the user's own
                // words. The raw yt-dlp log rides in Error.details,
                // behind a "Details" toggle — never as the message.
                else -> R.string.err_play_generic
            },
        )
    }

    companion object {
        /** Raw-log cap for Error.details (the "Details" view). */
        private const val DETAILS_MAX_CHARS = 1000

        /** Unchanged eligible set: auto re-check at most 1/min. */
        private const val AUTO_RECHECK_MS = 60_000L

        /** Network-callback recheck burst guard. */
        private const val NETWORK_RECHECK_MIN_MS = 3_000L
    }
}
