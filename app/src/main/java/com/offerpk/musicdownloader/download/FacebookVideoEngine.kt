package com.offerpk.musicdownloader.download

import android.content.Context
import android.os.Environment
import com.farimarwat.commons.VideoInfo
import com.farimarwat.commons.YoutubeDLRequest
import com.farimarwat.library.YoutubeDL
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ExactCategoryCopyPolicy
import com.offerpk.musicdownloader.data.RedownloadProtection
import com.offerpk.musicdownloader.data.SongRepository
import com.offerpk.musicdownloader.update.UpdateChecker
import java.io.File
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** One downloaded Facebook video: the mp4 in the app's Movies folder. */
data class DownloadedVideo(
    val file: File,
    val displayName: String,
    val sizeBytes: Long,
    val modifiedAt: Long,
)

/**
 * Downloads PUBLIC Facebook videos on the device with yt-dlp
 * (youtubedl-boom-lite) — the same downloader the YouTube tab uses.
 * No server, no account: the phone does the work, the mp4 lands in the
 * app's own Movies folder, a copy is published to the public
 * Movies/MusicDownloader folder (see [MediaStorePublisher]), and the
 * Facebook tab lists the private file. Tapping a
 * video opens it in the phone's video player.
 *
 * Playable everywhere, not just "best": Facebook's best mp4 is often
 * AV1, which many Android phones cannot decode at all (the system
 * player just says "Can't play video"). So the format strings prefer
 * H.264 (avc1) mp4 first and only fall back to best mp4 last — an
 * H.264 + AAC mp4 plays on every phone. Verified on desktop yt-dlp
 * 2026.12.06 against a real reel: the H.264 selector downloads an
 * H.264 video + AAC audio mp4. A file downloaded by v2.6 in AV1 stays
 * unplayable; re-downloading it after v2.7 overwrites it with the
 * H.264 file (same output name).
 *
 * The lite ffmpeg merges and remuxes (the library README's "Full or
 * lite?" table lists merge/remux as supported in lite). If merging
 * ever fails, one retry downloads the best single-file mp4 instead,
 * which needs no merging.
 *
 * Audio-only + quality (v3.13, see [FacebookDownloadOptions]):
 * the user picks Video (Best/720p/480p, H.264 first at every
 * cap) or Audio only — best audio extracted to MP3 at
 * Facebook's own ~128 kbps, added to the main library in its
 * Songs/Naat/Qawwali section like a TikTok song (v3.12). The
 * The choice is remembered for the next submission, and each
 * submitted job keeps its own snapshot (v3.38): changing the
 * tab choice later never changes a queued, gate-held, failed
 * or restored job. Shares and batch items snapshot the choice
 * at the moment they are submitted.
 *
 * Public videos only: a video that needs login (private, friends-only,
 * or a short share link that hits Facebook's login wall) fails with a
 * plain message — there is no cookie import in v2.6. A short fb.watch
 * or /share/ link sometimes needs opening in a browser first, which
 * expands it to the full watch or reel link; the error message says so.
 */
class FacebookVideoEngine(
    private val context: Context,
    private val downloadEngine: DownloadEngine,
    private val repository: SongRepository,
) {
    private val _state = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val state: StateFlow<DownloadState> = _state.asStateFlow()

    /** Engine readiness lives on the YouTube engine — YoutubeDL.init runs once. */
    val engineReady: StateFlow<Boolean> = downloadEngine.engineReady
    val ytdlpVersion: StateFlow<String?> = downloadEngine.ytdlpVersion

    private val _videos = MutableStateFlow<List<DownloadedVideo>>(emptyList())
    val videos: StateFlow<List<DownloadedVideo>> = _videos.asStateFlow()

    private val prefs
        get() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Remembered download choice (v3.13). */
    private val _mode = MutableStateFlow(
        FacebookDownloadOptions.modeFromName(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_MODE, null),
        ),
    )
    val mode: StateFlow<FacebookDownloadOptions.Mode> =
        _mode.asStateFlow()

    private val _videoQuality = MutableStateFlow(
        FacebookDownloadOptions.qualityFromName(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_QUALITY, null),
        ),
    )
    val videoQuality:
        StateFlow<FacebookDownloadOptions.VideoQuality> =
        _videoQuality.asStateFlow()

    fun setMode(mode: FacebookDownloadOptions.Mode) {
        _mode.value = mode
        prefs.edit().putString(KEY_MODE, mode.name).commit()
    }

    fun setVideoQuality(
        quality: FacebookDownloadOptions.VideoQuality,
    ) {
        _videoQuality.value = quality
        prefs.edit().putString(KEY_QUALITY, quality.name).commit()
    }

    @Volatile
    private var currentJob: Job? = null

    /** Running queue task identity (v4.39 Wi-Fi park). */
    @Volatile
    private var activeTaskRef: DownloadQueue.Task? = null

    /**
     * The live attempt's cookie request + orphan handle
     * (v4.24): one holder, so cancel always abandons the
     * exact pair its callback will finish/release, and a
     * newer attempt never inherits an older orphan's lease.
     */
    private class AttemptLease(
        val request: YoutubeDLRequest,
        val orphan: ExtractorUsers.ProcessHandle,
    )

    @Volatile
    private var currentAttempt: AttemptLease? = null

    /** When the running download started (v3.36 cancel scope). */
    @Volatile
    private var activeDownloadStartedAtMs = 0L

    /**
     * Stale yt-dlp callbacks after a cancel are ignored, and
     * job registration is atomic against cancel (v2.98): a
     * cancel landing between the getInfo callback and the
     * job being stored used to orphan the download.
     */
    private val gate = DownloadQueueGuard.CancelGate()

    /** For the MediaStore publish copy after a download (IO work). */
    // v4.12 terminal guarantee: a finish-path exception
    // ends as Error, never a stuck non-terminal state
    // (and never an uncaught crash).
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO +
            CoroutineExceptionHandler { context, error ->
                val gen = context[
                    DownloadQueueGuard.GenerationElement.Key
                ]?.generation
                if (DownloadQueueGuard.exceptionMayPublish(
                        gen, gate.currentGeneration(),
                        _state.value,
                    )
                ) {
                    _state.value = DownloadState.Error(
                        message = friendlyError(error),
                        details = errorDetails(error.message, false, null),
                    )
                }
            },
    )

    /**
     * Save folders chosen by write probe (R1, v3.52): the
     * external app folder normally, internal storage when
     * external is absent or unwritable — the same shared
     * SaveFolderPolicy YouTube uses. Before, mkdirs()
     * failure was ignored (and a null external folder built
     * a silent relative path), so every download died
     * writing there and read as "storage full".
     */
    private val chosenVideoChoice by lazy {
        SaveFolderPolicy.chooseSaveDir(
            external = context.getExternalFilesDir(
                Environment.DIRECTORY_MOVIES,
            )?.let { File(it, "MusicDownloader") },
            internal = File(
                context.filesDir, "downloads/Movies",
            ),
        )
    }
    private val chosenAudioChoice by lazy {
        SaveFolderPolicy.chooseSaveDir(
            external = context.getExternalFilesDir(
                Environment.DIRECTORY_MUSIC,
            )?.let { File(File(it, "MusicDownloader"), "Facebook") },
            internal = File(
                context.filesDir, "downloads/Facebook",
            ),
        )
    }

    /** Rescue overrides (R1): internal folder took over. */
    @Volatile private var videoDirOverride: File? = null
    @Volatile private var audioDirOverride: File? = null

    /** App-owned Movies folder — no storage permission needed on Android 10+. */
    val videoDir: File
        get() = (videoDirOverride ?: chosenVideoChoice.dir)
            .apply { if (!exists()) mkdirs() }

    /**
     * Every base a video may sit in (chosen, external,
     * internal) so a rescued internal video still lists
     * after a restart, plus section subfolders.
     */
    private fun videoDirs(): List<File> {
        val bases = listOfNotNull(
            videoDir,
            context.getExternalFilesDir(
                Environment.DIRECTORY_MOVIES,
            )?.let { File(it, "MusicDownloader") },
            File(context.filesDir, "downloads/Movies"),
            // Legacy internal base (pre-v3.53 rescue files
            // still list; nothing is moved or deleted).
            File(context.filesDir, "MusicDownloader/Movies"),
        ).distinctBy { it.absolutePath }
        return bases + bases.flatMap { base ->
            ContentCategory.entries.map { File(base, it.folder) }
        }
    }

    /**
     * Audio-only downloads live with the music, in their own
     * Facebook folder plus section subfolders (v3.13) — the
     * library row points at the section file, exactly like a
     * TikTok song.
     */
    val audioDir: File
        get() = (audioDirOverride ?: chosenAudioChoice.dir)
            .apply { if (!exists()) mkdirs() }

    private fun audioDirs(): List<File> {
        val bases = listOfNotNull(
            audioDir,
            context.getExternalFilesDir(
                Environment.DIRECTORY_MUSIC,
            )?.let { File(File(it, "MusicDownloader"), "Facebook") },
            File(context.filesDir, "downloads/Facebook"),
            File(context.filesDir, "MusicDownloader/Facebook"),
        ).distinctBy { it.absolutePath }
        return bases + bases.flatMap { base ->
            ContentCategory.entries.map { File(base, it.folder) }
        }
    }

    private fun currentKind(
        audioOnly: Boolean,
    ): SaveFolderPolicy.SaveDirKind = when {
        audioOnly && audioDirOverride != null ->
            SaveFolderPolicy.SaveDirKind.INTERNAL
        !audioOnly && videoDirOverride != null ->
            SaveFolderPolicy.SaveDirKind.INTERNAL
        audioOnly -> chosenAudioChoice.kind
        else -> chosenVideoChoice.kind
    }

    private fun internalDir(audioOnly: Boolean): File =
        if (audioOnly) {
            File(context.filesDir, "downloads/Facebook")
        } else {
            File(context.filesDir, "downloads/Movies")
        }

    /** The internal rescue folder, when it can take the file. */
    private fun rescueDir(audioOnly: Boolean): File? {
        val internal = internalDir(audioOnly)
        val current = if (audioOnly) audioDir else videoDir
        if (internal.absolutePath == current.absolutePath) {
            return null
        }
        val allowed = SaveFolderPolicy.rescueDecision(
            currentKind = currentKind(audioOnly),
            internalWritable =
                SaveFolderPolicy.isWritableDir(internal),
            internalFreeBytes =
                SaveFolderPolicy.freeBytesIn(context, internal),
            rescueTried = false,
        )
        return if (allowed) internal else null
    }

    private fun applyRescue(audioOnly: Boolean, dir: File) {
        if (audioOnly) audioDirOverride = dir
        else videoDirOverride = dir
        SaveFolderPolicy.recordSaveEvent(
            context, OWNER, currentKind(audioOnly),
            SaveFolderPolicy.freeBytesIn(context, dir), "rescue",
        )
    }

    /** Evidence line for Details, identical shape to YouTube. */
    private fun saveEvidenceLine(
        audioOnly: Boolean,
        category: ContentCategory?,
    ): String {
        val version = runCatching {
            UpdateChecker.installedVersionName(context)
        }.getOrDefault("unknown")
        val dir = if (audioOnly) audioDir else videoDir
        return SaveFolderPolicy.evidenceLine(
            appVersion = version,
            engine = OWNER,
            kind = currentKind(audioOnly),
            freeBytes = SaveFolderPolicy.freeBytesIn(context, dir),
            rescueUsed = if (audioOnly) {
                audioDirOverride != null
            } else {
                videoDirOverride != null
            },
            category = category,
        )
    }

    private fun errorDetails(
        raw: String?,
        audioOnly: Boolean,
        category: ContentCategory?,
    ): String = buildErrorDetails(
        header = YtdlpUpdatePolicy.errorDetailsHeader(
            downloadEngine.ytdlpVersion.value, OWNER,
        ),
        evidence = saveEvidenceLine(audioOnly, category),
        raw = raw,
        maxChars = DETAILS_MAX_CHARS,
    )

    /** Re-scan the Movies folder — the list is the folder, no new table. */
    fun refreshVideos() {
        val files = videoDirs()
            .flatMap { dir -> dir.listFiles()?.toList().orEmpty() }
            .filter { it.isFile && it.extension.lowercase() == "mp4" }
            .sortedByDescending { it.lastModified() }
        _videos.value = files.map {
            DownloadedVideo(
                file = it,
                displayName = displayNameFor(it),
                sizeBytes = it.length(),
                modifiedAt = it.lastModified(),
            )
        }
    }

    /**
     * Delete one downloaded video's file and refresh the list. The
     * file is deleted by its own path, whatever folder it sits in —
     * the path is never rebuilt from [videoDir]. A file that is
     * already gone counts as deleted; the refresh drops it from the
     * list either way.
     */
    fun deleteVideo(video: DownloadedVideo): Boolean {
        val deleted = deleteDownloadedFile(video.file)
        refreshVideos()
        return deleted
    }

    fun reset() {
        // Clear only the exact state the user dismissed
        // (v2.98): never a running download (the queue reads
        // Idle as "finished"), and never a newer state another
        // thread just set — the old check-then-write could
        // Idle a brand-new download and orphan its process.
        DownloadQueueGuard.resetStateIfUnchanged(_state)
    }

    /** Take the current attempt out of the slot (cancel side). */
    private fun takeCurrentAttempt(): AttemptLease? {
        val attempt = currentAttempt
        currentAttempt = null
        return attempt
    }

    /**
     * Actual process end (callback or synchronous throw):
     * finish the orphan and release THIS attempt's lease.
     * The identity check means an old orphan's callback can
     * never clear a newer attempt's slot. Both steps are
     * idempotent (finish is a CAS; lease release removes
     * the request from the lease map exactly once).
     */
    private fun finishAttempt(attempt: AttemptLease) {
        attempt.orphan.finish()
        downloadEngine.releaseCookies(attempt.request)
        if (currentAttempt === attempt) {
            currentAttempt = null
        }
    }

    /**
     * Start the yt-dlp process for [attempt]. A synchronous
     * throw means no callback will ever arrive, so finish +
     * release here and rethrow (existing error handling
     * unchanged); a started process finishes in its
     * onEndProcess/onError callback instead.
     */
    private inline fun <T> startAttemptProcess(
        attempt: AttemptLease,
        start: () -> T,
    ): T = try {
        start()
    } catch (error: Throwable) {
        finishAttempt(attempt)
        throw error
    }

    fun cancelCurrent() {
        // v4.44: waiting-only cancel goes through the
        // exact waiting cancel (held drain), never a
        // bare Idle deleting the waiting job.
        val waitingJob = WaitingJobs.jobFor(OWNER, _state.value)
        if (waitingJob != null &&
            !DownloadQueue.isBusy(OWNER)
        ) {
            cancelWaiting(waitingJob)
            return
        }
        if (!DownloadQueue.cancel(OWNER)) {
            // Invalidate + take the job atomically (v2.98),
            // then cancel it outside the gate lock.
            val (job, attempt) = gate.invalidateAndTake {
                val taken = currentJob
                currentJob = null
                taken to takeCurrentAttempt()
            }
            job?.cancel()
            // The process may still be running: abandon the
            // orphan + its lease to the actual callback
            // instead of releasing the lease under it (v4.24).
            attempt?.orphan?.abandon()
            _state.value = DownloadState.Idle
            // Explicit cancel: THIS download's partials go
            // at once (v3.36 — other kept resume bytes in
            // the same folders survive). v4.14: no active
            // job means no sweep — a stale start time must
            // not delete an earlier kept resume .part.
            // v4.15: only a genuinely active job earns
            // the sweep; a completed job's stale timing
            // must not delete kept resume bytes.
            if (job?.isActive == true &&
                activeDownloadStartedAtMs > 0L
            ) {
                // v4.50 Core 3: exact registered output
                // identity only, never time-window alone.
                DownloadQueue.cleanPartFilesSince(
                    videoDirs() + audioDirs(),
                    activeDownloadStartedAtMs,
                    activeTaskRef?.outputIdentitySnapshot()
                        ?: emptySet(),
                )
            }
            activeDownloadStartedAtMs = 0L
        }
    }

    /** Queue callback: cancel the download that is actually running. */
    private fun cancelActiveDownload() {
        activeTaskRef = null
        downloadEngine.flushUsageAccumulator()
        val (job, attempt) = gate.invalidateAndTake {
            val taken = currentJob
            currentJob = null
            taken to takeCurrentAttempt()
        }
        job?.cancel()
        // Same orphan rule as cancelCurrent (v4.24): the
        // lease is released by the actual callback, never
        // here while the process may still be running.
        attempt?.orphan?.abandon()
        _state.value = DownloadState.Idle
    }

    /**
     * Park the running job for Wi-Fi (v4.39 queue
     * callback): stop the transfer WITHOUT the cancel
     * path — no Idle, no .part sweep, no history row —
     * and publish QueuedForWifi with the task's exact
     * url/category/options; the waiting release
     * auto-resumes it on unmetered. False when [task]
     * is not this engine's running job.
     */
    private fun parkActiveDownloadForWifi(
        task: DownloadQueue.Task,
    ): Boolean {
        val observed: DownloadState
        synchronized(this) {
            if (activeTaskRef !== task) return false
            val state = _state.value
            if (state !is DownloadState.FetchingInfo &&
                state !is DownloadState.Downloading &&
                state !== DownloadState.Preparing
            ) {
                return false
            }
            observed = state
            activeTaskRef = null
        }
        val (job, attempt) = gate.invalidateAndTake {
            val taken = currentJob
            currentJob = null
            taken to takeCurrentAttempt()
        }
        job?.cancel()
        attempt?.orphan?.abandon()
        activeDownloadStartedAtMs = 0L
        // Terminal usage flush (v4.39).
        downloadEngine.flushUsageAccumulator()
        // v4.42 CAS over the exact running state; a
        // newer waiting job is never overwritten —
        // this job overflows to the held store.
        val parked = DownloadState.QueuedForWifi(
            task.url, task.category, task.options,
            task.wifiOnly, task.aiOrigin, task.manualAsk,
            task.retryCount,
            heldLabel = task.heldLabel,
        )
        if (!_state.compareAndSet(observed, parked)) {
            downloadEngine.saveHeldLink(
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
        watchForBudgetRelease()
        return true
    }

    /**
     * [category] (share-sheet chip) routes the mp4 into
     * MusicDownloader/<Category> privately and
     * Movies/MusicDownloader/<Category> publicly. Null keeps the
     * legacy folder/root.
     */
    fun download(
        rawUrl: String,
        category: ContentCategory? = null,
        ignoreBudgetGate: Boolean = false,
        ignoreScheduleGate: Boolean = false,
        ignoreWifiGate: Boolean = false,
        options: String? = null,
        explicitGateOverride: Boolean = false,
        gateOverrideAtMs: Long = 0L,
        // v4.40: per-job Wi-Fi-only (held restore).
        wifiOnly: Boolean = false,
        // v4.44: origin/manual ask ride this engine's
        // jobs exactly (waiting/held/queue/spill).
        aiOrigin: AiJobOrigin? = null,
        manualAsk: Boolean = false,
        // v4.45: spent auto retries carried on restore /
        // drain / waiting release; fresh taps pass 0.
        retryCount: Int = 0,
        // v4.45: restored backoff fire time; future =
        // queue retry-waiting, gates re-check at start.
        retryAtMs: Long = 0L,
        // v4.57: known title, display state only;
        // never identity, never guessed.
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
        // Snapshot THIS job's choice at submit time (v3.38).
        // A restored/retried job passes its saved snapshot; a
        // fresh submission snapshots the remembered tab choice.
        // Either way the job never reads the global choice at
        // start time again, and a saved snapshot never changes
        // the remembered tab choice.
        val snapshot = FacebookDownloadOptions
            .decodeSnapshot(options)
            ?: FacebookDownloadOptions.snapshot(
                _mode.value, _videoQuality.value,
            )
        val encodedOptions = snapshot.encode()
        if (!downloadEngine.engineReady.value) {
            // v4.44: Error never over a waiting job.
            WaitingSlot.publishUnlessOccupied(
                _state, { DownloadQueue.isBusy(OWNER) },
                DownloadState.Error(downloadEngine.engineNotReadyMessage(),),
            )
            return ShareDownloadOutcome.NOT_STARTED
        }
        val url = extractFacebookUrl(rawUrl.trim())
        if (url == null) {
            // v4.44: Error never over a waiting job.
            WaitingSlot.publishUnlessOccupied(
                _state, { DownloadQueue.isBusy(OWNER) },
                DownloadState.Error(context.getString(R.string.err_not_facebook_link),),
            )
            return ShareDownloadOutcome.NOT_STARTED
        }
        // v4.42 sensitive-link policy (normalised URL
        // is already clean; belt-and-braces so a token
        // can never queue or persist from here either).
        if (SensitiveLinkPolicy
                .hasCredentialsOrSensitiveParams(url)
        ) {
            // v4.44: Error never over a waiting job.
            WaitingSlot.publishUnlessOccupied(
                _state, { DownloadQueue.isBusy(OWNER) },
                DownloadState.Error(context.getString(R.string.err_sensitive_link),),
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
            if (cleanHeldLabel != null) {
                DownloadQueue.markHeldLabel(
                    OWNER, url, category, encodedOptions,
                    cleanHeldLabel,
                )
            }
            return ShareDownloadOutcome.ALREADY_QUEUED
        }
        // Download scheduler (v2.74): same window/quiet/Wi-Fi/
        // charging rules as the YouTube engine, category kept.
        // Download Now Anyway is the manual override.
        if (!backoffRestore && !ignoreScheduleGate &&
            !explicitGateOverride) {
            val schedule =
                downloadEngine.scheduleStatus(ScheduleKind.SONG)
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
                    heldOutcome = downloadEngine.saveHeldLink(OWNER, url, category, encodedOptions, heldGate = DownloadQueueUx.HeldGate.SCHEDULE, wifiOnly = wifiOnly, aiOrigin = aiOrigin, manualAsk = manualAsk, retryCount = retryCount, heldLabel = cleanHeldLabel).outcome
                }
                watchForBudgetRelease()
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
        // Wi-Fi Only (v2.97): this source used to spend mobile
        // data even with Wi-Fi Only on — only YouTube was gated.
        // Hold like the budget gate: not queued, no data spent,
        // auto-start on unmetered Wi-Fi, Download Now Anyway is
        // the manual override, overflow links saved (v2.95).
        if (WifiOnlyGate.shouldHold(
                wifiOnlyEnabled = downloadEngine.wifiOnlyEnabled() ||
                    wifiOnly,
                metered = downloadEngine.isMetered(),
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
                heldOutcome = downloadEngine.saveHeldLink(OWNER, url, category, encodedOptions, heldGate = DownloadQueueUx.HeldGate.WIFI, wifiOnly = wifiOnly, aiOrigin = aiOrigin, manualAsk = manualAsk, retryCount = retryCount, heldLabel = cleanHeldLabel).outcome
            }
            watchForBudgetRelease()
            return if (held) {
                ShareDownloadOutcome.WAITING_WIFI
            } else {
                heldOutcome
            }
        }
        // Data saver (v2.67): budget used up + pause action holds
        // the job like the YouTube Wi-Fi gate — not queued, no data
        // spent — until unmetered Wi-Fi releases it or the user
        // taps Download Now Anyway. WARN starts with a warning.
        if (!backoffRestore && !ignoreBudgetGate &&
            !explicitGateOverride &&
            downloadEngine.budgetDecisionOrWarn() ==
            BudgetDecision.PAUSE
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
                heldOutcome = downloadEngine.saveHeldLink(OWNER, url, category, encodedOptions, heldGate = DownloadQueueUx.HeldGate.BUDGET, wifiOnly = wifiOnly, aiOrigin = aiOrigin, manualAsk = manualAsk, retryCount = retryCount, heldLabel = cleanHeldLabel).outcome
            }
            watchForBudgetRelease()
            return if (held) {
                ShareDownloadOutcome.WAITING_BUDGET
            } else {
                heldOutcome
            }
        }
        // v4.31: usage reset at job start, not submit.
        // v4.44 ungated enqueue under the slot lock:
        // a different waiting job spills exact to held
        // first; the same pair claims + merges flags;
        // spill refused = no enqueue over the waiting
        // job. Already-queued merges flags in place.
        val result = WaitingSlot.withSlotLock {
            val prep = WaitingSlot.prepareEnqueue(
                _state, OWNER, url, category,
                encodedOptions,
            ) { job ->
                downloadEngine.saveHeldLinks(
                    listOf(job.toPendingJob()),
                ).refused == 0
            }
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
                label = "Facebook download",
                state = _state,
                cleanupDirs = videoDirs() + audioDirs(),
                start = { task ->
                    // v4.34 start-time gate recheck,
                    // grant read live from the task.
                    downloadEngine.gateGuardOrThrow(task)
                    beginDownload(url, category, snapshot, task = task)
                },
                gateCheck = { task ->
                    downloadEngine.gateBlockNow(task.wifiOnly)
                },
                onGateBlocked = { task, block ->
                    downloadEngine.parkGateBlocked(
                        task, block, OWNER,
                        flow = _state,
                        watch = { watchForBudgetRelease() },
                    )
                },
                cancelActive = { cancelActiveDownload() },
                parkActiveForWifi = { task ->
                    parkActiveDownloadForWifi(task)
                },
                onRemovedFromQueue = {
                    // Queued-cancel isolation (v2.96): only
                    // reset the shared engine state when no
                    // other job of this engine is running or
                    // queued — an unconditional Idle here was
                    // read by the queue as the RUNNING download
                    // being cancelled.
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
        return if (added) {
            ShareDownloadOutcome.QUEUED
        } else {
            ShareDownloadOutcome.ALREADY_QUEUED
        }
    }

    /** Explicit override from the Wi-Fi/budget/schedule card. */
    fun downloadNowAnyway(job: WaitingJobs.Job) {
        // v4.44 exact identity (see DownloadEngine):
        // owner + URL + category + options + gate +
        // flags must still match the slot; mismatch
        // is a full no-op, no mixed start, no drain.
        if (!WaitingSlot.claimForStartJob(_state, OWNER, job)) {
            return
        }
        download(
            job.url, job.category,
            ignoreBudgetGate = true,
            ignoreScheduleGate = true,
            ignoreWifiGate = true,
            options = job.options,
            explicitGateOverride = true,
            wifiOnly = job.wifiOnly,
            aiOrigin = job.aiOrigin,
            manualAsk = true,
            heldLabel = job.heldLabel,
        )
        // Overflow links behind this job start too when
        // every gate is open now (v3.44); otherwise saved.
        drainHeldLinks()
    }

    /**
     * Start one saved overflow link now (v3.44, explicit
     * tap): own category/snapshot, gates bypassed for this
     * job only, another held job's slot untouched.
     * v4.49 Core 7: the saved line follows the shared
     * [DownloadQueueUx.heldDrainAction] policy, exactly
     * like DownloadEngine — already-queued / waiting-
     * owned remove the stale copy (with already-queued
     * feedback), held-again / refused / not-started keep
     * it as the only copy.
     */
    fun startHeldLink(job: DownloadQueueUx.PendingJob): Boolean {
        if (job.owner != OWNER) return false
        val outcome = download(
            job.url, job.category,
            ignoreBudgetGate = true,
            ignoreScheduleGate = true,
            ignoreWifiGate = true,
            options = job.options,
            // v4.32 explicit Start Now tap.
            explicitGateOverride = true,
            // v4.41: job's own Wi-Fi flag rides
            // along under the live grant.
            wifiOnly = job.wifiOnly,
            aiOrigin = job.aiOrigin,
            manualAsk = true,
            heldLabel = job.heldLabel,
        )
        val accepted = DownloadQueueUx.heldDrainAction(
            outcome,
        ) == DownloadQueueUx.HeldDrainAction.REMOVE_HELD
        if (accepted) {
            // Job is live/owned: only its saved line
            // goes, its AI-tag mark is not spent.
            downloadEngine.removeHeldLink(
                job, spendMark = false,
            )
        }
        if (outcome ==
            ShareDownloadOutcome.ALREADY_QUEUED
        ) {
            downloadEngine.toastAlreadyQueued()
        }
        return accepted
    }

    /** Cancel the gate-held job, then re-check overflow. */
    fun cancelWaiting(job: WaitingJobs.Job) {
        // v4.42: clear only the exact waiting job
        // observed; overflow drains only when this
        // call really freed the slot. v4.43: when the
        // tap names a job (queue card), owner + URL +
        // category + options + gate must still match
        // the slot — a stale/double tap is a no-op and
        // never cancels the next waiting job.
        // v4.44: only the exact named job cancels.
        val cancelled = WaitingSlot.cancelJob(_state, OWNER, job)
        if (cancelled) {
            drainHeldLinks()
        }
    }

    /** Cancel only the running download; queued stay. */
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

    /** Scheduler wake (v2.74): re-check a held job's gates. */
    fun onScheduleWake() = maybeStartBudgetWaiting()

    @Volatile
    private var budgetWatcherRegistered = false

    private fun watchForBudgetRelease() {
        if (budgetWatcherRegistered) return
        budgetWatcherRegistered = true
        downloadEngine.watchForNetworkChange {
            maybeStartBudgetWaiting()
        }
    }

    private fun maybeStartBudgetWaiting() {
        // v4.42 exact-state CAS (see DownloadEngine):
        // transitions and the start claim act only on
        // THIS captured waiting job; a cancel or a
        // newer waiting job wins over a stale caller.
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
                drainHeldLinks()
                return
            }
        }
        // Scheduler first (v2.74): no held job starts while the
        // window/quiet/Wi-Fi/charging rules say wait.
        val schedule =
            downloadEngine.scheduleStatus(ScheduleKind.SONG)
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
        // Wi-Fi Only (v2.97): still metered, keep waiting —
        // the network watcher calls back when Wi-Fi arrives.
        if (downloadEngine.wifiOnlyBlocked()) return
        // v4.40: per-job AI Wi-Fi flag holds too.
        if (waitingWifiOnly && downloadEngine.isMetered()) {
            return
        }
        if (downloadEngine.budgetStatus().decision ==
            BudgetDecision.PAUSE
        ) {
            if (captured is DownloadState.QueuedForSchedule ||
                captured is DownloadState.QueuedForWifi
            ) {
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
        // Claim the exact captured job; a cancelled or
        // replaced job fails the CAS and nothing starts.
        if (!WaitingSlot.claimForStart(_state, captured)) {
            return
        }
        run {
            download(
                waitingUrl, waitingCategory,
                ignoreBudgetGate = true,
                // Scheduler rules were checked just above.
                ignoreScheduleGate = true,
                ignoreWifiGate = true,
                options = waitingOptions,
                wifiOnly = waitingWifiOnly,
                aiOrigin = waitingOrigin,
                manualAsk = waitingManualAsk,
                retryCount = waitingRetryCount,
                heldLabel = waitingHeldLabel,
            )
        }
        // Release overflow links saved behind this job (v2.95).
        drainHeldLinks()
    }

    /**
     * Submit saved overflow links (v2.95), per job
     * (v4.45): a closed gate keeps every link saved
     * except a live explicit grant, which submits
     * with its grant carried for the next wake.
     */
    private fun drainHeldLinks() {
        // Engine not ready: links stay saved (v3.44).
        if (!downloadEngine.engineReady.value) return
        // v4.45 Core 4: per-job drain, no blanket
        // early-return (see DownloadEngine): a live
        // grant submits behind a closed gate, every
        // other link keeps its saved line.
        val gatesOpen =
            downloadEngine.scheduleStatus(ScheduleKind.SONG)
                .decision != ScheduleDecision.WAIT &&
                !downloadEngine.wifiOnlyBlocked() &&
                downloadEngine.budgetStatus().decision !=
                    BudgetDecision.PAUSE
        val metered = downloadEngine.isMetered()
        // v4.33 one-by-one, never clear-then-submit
        // (same fix as DownloadEngine): each link is
        // submitted while its saved line still exists;
        // only that line is removed when the job is
        // live/owned. ALREADY_QUEUED never saves back,
        // so cancelling the live copy cannot resurrect
        // this ask on the next wake.
        val mine = downloadEngine.heldJobs.value
            .filter { it.owner == OWNER }
        for (held in mine) {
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
            val ignoreGates = gatesOpen
            val outcome = try {
                download(
                    held.url, held.category,
                    ignoreBudgetGate = ignoreGates,
                    ignoreScheduleGate = ignoreGates,
                    ignoreWifiGate = ignoreGates,
                    options = held.options,
                    explicitGateOverride = carryGrant,
                    gateOverrideAtMs = held.gateOverrideAtMs,
                    wifiOnly = held.wifiOnly,
                    aiOrigin = held.aiOrigin,
                    manualAsk = held.manualAsk,
                    retryCount = held.retryCount,
                    heldLabel = held.heldLabel,
                )
            } catch (e: Exception) {
                return
            }
            if (DownloadQueueUx.heldDrainAction(outcome) ==
                DownloadQueueUx.HeldDrainAction.REMOVE_HELD
            ) {
                runCatching {
                    downloadEngine.removeHeldLink(held)
                }
            }
        }
    }

    private fun beginDownload(
        url: String,
        category: ContentCategory?,
        snapshot: FacebookDownloadOptions.Snapshot,
        attempt: Int = 0,
        task: DownloadQueue.Task? = null,
    ) {
        // v4.39: exact running-task identity for the
        // active Wi-Fi park (first attempt only;
        // retries are the same task).
        if (attempt == 0 && task != null) {
            activeTaskRef = task
        }
        if (attempt == 0) {
            downloadEngine.resetUsageTracker(OWNER)
        }
        val gen = gate.begin()
        if (attempt == 0) {
            activeDownloadStartedAtMs =
                System.currentTimeMillis()
        }
        // This job's own snapshot from submit time (v3.38):
        // the remembered tab choice may have changed since,
        // and that must never change this job.
        val mode = snapshot.mode
        val quality = snapshot.quality
        _state.value = DownloadState.FetchingInfo(url)
        val infoRequest = downloadEngine.applyCookies(
            YoutubeDLRequest(url), url,
        )
            .addOption("--no-playlist")
            .withNetworkTimeouts(NetworkTimeouts.Kind.METADATA)
        // v4.12: hard info cap like YouTube.
        scope.launch(
            DownloadQueueGuard.GenerationElement(gen),
        ) {
            val (info, rawError) = downloadEngine
                .fetchInfoBounded(infoRequest, url)
            if (!gate.isCurrent(gen)) return@launch
            if (info != null) {
                startDownload(
                    url, info, merged = true, gen = gen,
                    category = category, mode = mode,
                    quality = quality, attempt = attempt,
                )
            } else {
                val raw = rawError ?: ""
                if (!maybeRetry(
                        raw, url, category, snapshot,
                        attempt, gen,
                    )
                ) {
                    _state.value = DownloadState.Error(
                        message = friendlyErrorMessage(raw),
                        details = errorDetails(
                            raw,
                            snapshot.mode ==
                                FacebookDownloadOptions.Mode.AUDIO,
                            category,
                        ),
                    )
                }
            }
        }
    }

    /**
     * Anti-block retry (v3.31): Facebook used to get
     * exactly one attempt, so one 403/429/network blip
     * failed the download. A retryable failure now waits
     * out the bounded backoff (state stays FetchingInfo,
     * holding the queue slot honestly) and tries again;
     * cancel during the wait invalidates [gen]. The
     * merge-fallback retry is separate and does not
     * consume an anti-block attempt. Login/private/
     * storage never retry.
     */
    private fun maybeRetry(
        raw: String,
        url: String,
        category: ContentCategory?,
        snapshot: FacebookDownloadOptions.Snapshot,
        attempt: Int,
        gen: Int,
    ): Boolean {
        val delayMs = AntiBlockPolicy.retryDelayMs(
            classifyDownloadError(raw),
            attempt = attempt + 1,
            retryAfterSec = AntiBlockPolicy.parseRetryAfterSec(raw),
        ) ?: return false
        _state.value = DownloadState.FetchingInfo(url)
        scope.launch(
            DownloadQueueGuard.GenerationElement(gen),
        ) {
            delay(delayMs)
            if (gate.isCurrent(gen)) {
                beginDownload(url, category, snapshot, attempt + 1)
            }
        }
        return true
    }

    /**
     * Save-folder rescue (R1): STORAGE/SAVE_PATH earns one
     * try in the internal folder, category subfolder riding
     * along, before the failure is reported. Nothing is
     * deleted; partials in the old folder stay for resume.
     */
    private fun maybeRescue(
        raw: String,
        url: String,
        info: VideoInfo,
        merged: Boolean,
        gen: Int,
        category: ContentCategory?,
        mode: FacebookDownloadOptions.Mode,
        quality: FacebookDownloadOptions.VideoQuality,
        attempt: Int,
        saveRescueTried: Boolean,
    ): Boolean {
        val audioOnly =
            mode == FacebookDownloadOptions.Mode.AUDIO
        val rescue = rescueDir(audioOnly)
        if (!shouldRescueSaveFolder(
                classifyDownloadError(raw),
                saveRescueTried,
                rescue != null,
            )
        ) {
            return false
        }
        applyRescue(audioOnly, rescue!!)
        startDownload(
            url, info, merged = merged, gen = gen,
            category = category, mode = mode,
            quality = quality, attempt = attempt,
            saveRescueTried = true,
        )
        return true
    }

    private fun startDownload(
        url: String,
        info: VideoInfo,
        merged: Boolean,
        gen: Int,
        category: ContentCategory?,
        mode: FacebookDownloadOptions.Mode,
        quality: FacebookDownloadOptions.VideoQuality,
        attempt: Int = 0,
        saveRescueTried: Boolean = false,
    ) {
        val audioOnly =
            mode == FacebookDownloadOptions.Mode.AUDIO
        // Free-space preflight (R1): a full chosen folder
        // switches to the internal rescue folder instead of
        // failing; only when neither can take the file does
        // the true storage message show, with evidence.
        var free = SaveFolderPolicy.freeBytesIn(
            context, if (audioOnly) audioDir else videoDir,
        )
        if (SaveFolderPolicy.isStorageFull(free)) {
            val rescue = rescueDir(audioOnly)
            if (rescue != null) {
                applyRescue(audioOnly, rescue)
                free = SaveFolderPolicy.freeBytesIn(context, rescue)
            }
        }
        if (SaveFolderPolicy.isStorageFull(free)) {
            if (gate.isCurrent(gen)) {
                _state.value = DownloadState.Error(
                    message = context.getString(
                        R.string.err_download_storage,
                    ),
                    details = errorDetails(
                        "storage freeBytes=$free neededAtLeast=" +
                            SaveFolderPolicy.MIN_FREE_BYTES,
                        audioOnly, category,
                    ),
                )
            }
            return
        }
        var baseDir = if (audioOnly) audioDir else videoDir
        var targetDir = category
            ?.let { File(baseDir, it.folder).apply { mkdirs() } }
            ?: baseDir
        // v4.53 Core 3: Facebook audio is a fixed
        // 128k MP3 extraction, so its size estimates
        // honestly from duration. A download that
        // provably cannot fit (kept .part already
        // subtracted) stops before the transfer with
        // needed-vs-free truth; the internal rescue
        // folder earns it first when it fits there.
        // Video mode (unknown size) and unknown/live
        // duration skip. Nothing is deleted; the
        // kept .part stays for the retry.
        if (audioOnly) {
            fun estimateBlockIn(
                base: File,
                target: File,
            ): SaveFolderPolicy.StorageEstimate? {
                val kept = target.listFiles()
                    ?.filter { it.isFile }
                    ?.map { it.name to it.length() }
                    .orEmpty()
                return SaveFolderPolicy.estimateBlock(
                    durationSec = info.duration.toLong(),
                    bitrateKbps = SaveFolderPolicy
                        .bitrateKbps(
                            FacebookDownloadOptions
                                .AUDIO_BITRATE,
                        ) ?: 0,
                    keptPartBytes = DownloadIntegrity
                        .keptPartialSeedBytes(
                            kept,
                            info.id?.takeIf {
                                it.isNotBlank()
                            }?.let {
                                DownloadIntegrity
                                    .OutputIdentity
                                    .suffixId(it)
                            },
                        ),
                    freeBytes = SaveFolderPolicy
                        .freeBytesIn(context, base),
                )
            }
            val estimateBlock =
                estimateBlockIn(baseDir, targetDir)
            if (estimateBlock != null) {
                val rescue = rescueDir(audioOnly = true)
                val rescueTarget = rescue?.let { dir ->
                    category?.let {
                        File(dir, it.folder)
                            .apply { mkdirs() }
                    } ?: dir
                }
                if (rescue != null &&
                    rescueTarget != null &&
                    estimateBlockIn(
                        rescue, rescueTarget,
                    ) == null
                ) {
                    applyRescue(
                        audioOnly = true, rescue,
                    )
                    baseDir = rescue
                    targetDir = rescueTarget
                } else {
                    if (gate.isCurrent(gen)) {
                        _state.value = DownloadState.Error(
                            message = context.getString(
                                R.string
                                    .err_download_storage_estimate,
                                com.offerpk
                                    .musicdownloader.update
                                    .UpdateLogic.formatBytes(
                                        estimateBlock
                                            .neededBytes,
                                    ),
                                com.offerpk
                                    .musicdownloader.update
                                    .UpdateLogic.formatBytes(
                                        estimateBlock
                                            .freeBytes,
                                    ),
                            ),
                            details = errorDetails(
                                SaveFolderPolicy
                                    .ESTIMATE_MARKER +
                                    " neededBytes=" +
                                    estimateBlock
                                        .neededBytes +
                                    " freeBytes=" +
                                    estimateBlock
                                        .freeBytes,
                                audioOnly, category,
                            ),
                        )
                    }
                    return
                }
            }
        }
        val title = info.fulltitle ?: info.title
            ?: if (audioOnly) "Facebook song" else "Facebook video"
        val request = downloadEngine.applyCookies(
            YoutubeDLRequest(url), url,
        )
            .addOption("--no-playlist")
            // Resume a kept .part from a failed/crashed attempt
            // instead of restarting from zero (see DownloadQueue).
            .addOption("--continue")
            .apply {
                if (audioOnly) {
                    // Best audio only, no video downloaded:
                    // extracted to MP3 at Facebook's own
                    // ~128 kbps (never upconverted), name and
                    // cover embedded like a TikTok song.
                    addOption(
                        "-f",
                        FacebookDownloadOptions.AUDIO_FORMAT,
                    )
                    addOption("-x")
                    addOption("--audio-format", "mp3")
                    addOption(
                        "--audio-quality",
                        FacebookDownloadOptions.AUDIO_BITRATE,
                    )
                    addOption("--embed-metadata")
                    addOption("--embed-thumbnail")
                    addOption("--convert-thumbnails", "jpg")
                } else {
                    addOption(
                        "-f",
                        if (merged) {
                            FacebookDownloadOptions
                                .mergedFormat(quality)
                        } else {
                            FacebookDownloadOptions
                                .progressiveFormat(quality)
                        },
                    )
                    if (merged) {
                        addOption("--merge-output-format", "mp4")
                    }
                }
            }
            // Deterministic name: <title>-<videoId>.<ext>.
            .addOption("-o", File(targetDir, "%(title).80B-%(id)s.%(ext)s").absolutePath)
        // v4.50 Core 2+3: seed usage from this job's
        // kept .part (fresh first tick counts whole,
        // resumed only beyond kept) and register the
        // exact output identity for the cancel sweep.
        downloadEngine.seedUsageTracker(
            OWNER,
            videoDirs() + audioDirs(),
            info.id?.takeIf { it.isNotBlank() }?.let {
                DownloadIntegrity.OutputIdentity.suffixId(it)
            },
            activeTaskRef,
        )
        request.withNetworkTimeouts(NetworkTimeouts.Kind.DOWNLOAD)
        val attemptLease = AttemptLease(
            request, ExtractorUsers.beginProcess(),
        )
        currentAttempt = attemptLease
        try {
            downloadEngine.applyDataSaverSpeedLimit(request)
        } catch (error: Throwable) {
            // No process will start: finish + release now.
            finishAttempt(attemptLease)
            throw error
        }
        val job = startAttemptProcess(attemptLease) { YoutubeDL.download(
            request = request,
            progressCallBack = { percent, bytes, status ->
                // Called on a background thread; StateFlow is thread-safe.
                if (gate.isCurrent(gen)) {
                    downloadEngine.recordProgressUsage(OWNER, bytes)
                    _state.value = DownloadState.Downloading(title, percent, bytes, status)
                }
            },
            onStartProcess = { },
            onEndProcess = { response ->
                finishAttempt(attemptLease)
                if (!gate.isCurrent(gen)) return@download
                if (response.exitCode == 0) {
                    scope.launch(
                        DownloadQueueGuard.GenerationElement(gen),
                    ) {
                        // Integrity gate before publish/Done: exit
                        // code 0 does not prove the mp4 is whole (a
                        // bad merge can leave an unreadable file).
                        // Missing or corrupt is an Error (retry
                        // downloads fresh; the corrupt file is
                        // quarantined, never deleted), never a Done
                        // over a broken video in the list.
                        val file = findDownloaded(info.id, mode)
                        val integrity = file?.let {
                            DownloadIntegrity.verify(
                                it,
                                expectedDurationSec = info.duration.toLong(),
                                isVideo = !audioOnly,
                            )
                        }
                        when {
                            file == null || integrity == null -> {
                                refreshVideos()
                                if (gate.isCurrent(gen)) {
                                    _state.value = DownloadState.Error(
message = context.getString(
                                            if (audioOnly) {
                                                R.string
                                                    .err_file_missing_song
                                            } else {
                                                R.string
                                                    .err_file_missing_video
                                            },
                                        ),
                                        details = errorDetails(
                                            "integrity=MISSING",
                                            audioOnly, category,
                                        ),
                                    )
                                }
                            }
                            !integrity.ok -> {
                                DownloadIntegrity.quarantine(file)
                                refreshVideos()
                                if (gate.isCurrent(gen)) {
                                    _state.value = DownloadState.Error(
                                        message = context.getString(
                                            integrity.userMessageRes(
                                                isVideo = !audioOnly,
                                            ),
                                        ),
                                        details = errorDetails(
                                            integrity.details(),
                                            audioOnly, category,
                                        ),
                                    )
                                }
                            }
                            else -> {
                                // Audio-only (v3.13): section
                                // folder, public copy there,
                                // main-library row — then Done
                                // says Library, not the video
                                // list. A library failure is
                                // said plainly, never a Done
                                // over a song the Library
                                // cannot see.
                                val libraryError = if (audioOnly) {
                                    finishAudio(
                                        file, title, info,
                                        category, gen,
                                        integrity.durationSec,
                                    )
                                } else {
                                    null
                                }
                                if (!audioOnly) {
                                // Publish a copy to public
                                // Movies/MusicDownloader so other
                                // players see the video and
                                // uninstalling does not delete it. The
                                // private file stays: this tab's
                                // tap-to-play opens it through the
                                // FileProvider, whose configured roots
                                // cover only the app folder
                                // (res/xml/file_paths.xml) — moving
                                // the file would crash that tap.
                                // Publish failure changes nothing: the
                                // private video is listed and plays
                                // as before.
                                publishDownloaded(file, title, category)
                                // Stale wrong-category copies
                                // (v2.99): move (never delete) an
                                // earlier copy from another
                                // category folder to
                                // MovedDuplicates so section
                                // folders never mix. Only when
                                // this download had a category.
                                if (category != null) {
                                    CategoryCopyGuard
                                        .relocatePrivateCopies(
                                            categoryDirs =
                                                ContentCategory.entries
                                                    .map {
                                                        File(
                                                            videoDir,
                                                            it.folder,
                                                        )
                                                    },
                                            correctDir = File(
                                                videoDir,
                                                category.folder,
                                            ),
                                            quarantineDir = File(
                                                videoDir,
                                                CategoryCopyGuard
                                                    .QUARANTINE_FOLDER,
                                            ),
                                            idToken = info.id ?: "",
                                            keepPath = file.absolutePath,
                                        )
                                    MediaStorePublisher
                                        .relocateStaleCategoryCopies(
                                            context = context,
                                            isVideo = true,
                                            idToken = info.id ?: "",
                                            correctSubfolder =
                                                category.folder,
                                            categoryFolders =
                                                ContentCategory.entries
                                                    .map { it.folder },
                                            keepPath = null,
                                        )
                                }
                                }
                                downloadEngine.flushUsage(
                                    OWNER, file.length(),
                                )
                                refreshVideos()
                                if (gate.isCurrent(gen)) {
                                    _state.value = if (
                                        libraryError == null
                                    ) {
                                        DownloadState.Done(
                                            title,
                                            audioOnly = audioOnly,
                                        )
                                    } else {
                                        DownloadState.Error(
                                            message = context
                                                .getString(
                                                    R.string
                                                        .fb_library_failed,
                                                ),
                                            details =
                                                "library=" +
                                                    (libraryError
                                                        .message ?: "")
                                                        .take(
                                                            DETAILS_MAX_CHARS,
                                                        ),
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    val raw = response.err ?: ""
                    if (!audioOnly && merged &&
                        isMergeRelatedError(raw)
                    ) {
                        // The merge step failed — one retry with the best
                        // single-file mp4, which needs no merging.
                        startDownload(
                            url, info, merged = false, gen = gen,
                            category = category, mode = mode,
                            quality = quality, attempt = attempt,
                        )
                    } else if (!maybeRescue(
                            raw, url, info, merged, gen,
                            category, mode, quality, attempt,
                            saveRescueTried,
                        ) && !maybeRetry(
                            raw, url, category,
                            FacebookDownloadOptions.snapshot(
                                mode, quality,
                            ),
                            attempt, gen,
                        )
                    ) {
                        _state.value = DownloadState.Error(
                            message = friendlyErrorMessage(raw),
                            details = errorDetails(
                                raw, audioOnly, category,
                            ),
                        )
                    }
                }
            },
            onError = { error ->
                finishAttempt(attemptLease)
                if (!gate.isCurrent(gen)) return@download
                val raw = error.message ?: ""
                if (!audioOnly && merged &&
                    isMergeRelatedError(raw)
                ) {
                    startDownload(
                        url, info, merged = false, gen = gen,
                        category = category, mode = mode,
                        quality = quality, attempt = attempt,
                    )
                } else if (!maybeRescue(
                        raw, url, info, merged, gen,
                        category, mode, quality, attempt,
                        saveRescueTried,
                    ) && !maybeRetry(
                        raw, url, category,
                            FacebookDownloadOptions.snapshot(
                                mode, quality,
                            ),
                            attempt, gen,
                    )
                ) {
                    _state.value = DownloadState.Error(
                        message = friendlyError(error),
                        details = errorDetails(
                            raw, audioOnly, category,
                        ),
                    )
                }
            },
        ) }
        // Register atomically against cancel (v2.98): if a
        // cancel landed while yt-dlp was starting, this job
        // is refused and cancelled here instead of running
        // orphaned past its own cancellation.
        if (!gate.registerIfCurrent(gen, job) { currentJob = it }) {
            job.cancel()
            // Refused after start: the process may still
            // run, so abandon THIS attempt (never release
            // its lease here, never touch a newer attempt's
            // slot); its callback finishes + releases (v4.24).
            attemptLease.orphan.abandon()
            if (currentAttempt === attemptLease) {
                currentAttempt = null
            }
        }
    }

    /**
     * Copy the just-downloaded mp4 (named <title>-<videoId>.mp4) into
     * the public video library. Best-effort only: any failure leaves
     * the private file as the one this tab lists and plays.
     */
    /** The just-downloaded file, named <title>-<videoId>.<ext>. */
    private fun findDownloaded(
        videoId: String?,
        mode: FacebookDownloadOptions.Mode,
    ): File? {
        if (videoId.isNullOrBlank()) return null
        val audioOnly =
            mode == FacebookDownloadOptions.Mode.AUDIO
        val dirs = if (audioOnly) audioDirs() else videoDirs()
        val extension = if (audioOnly) "mp3" else "mp4"
        return dirs
            .flatMap { dir -> dir.listFiles()?.toList().orEmpty() }
            .filter {
                it.isFile &&
                    it.extension.lowercase() == extension &&
                    it.nameWithoutExtension.endsWith("-$videoId")
            }
            // Newest wins: a re-download in another category folder
            // must not hand back the older copy.
            .maxByOrNull { it.lastModified() }
    }

    private fun publishDownloaded(
        file: File,
        title: String,
        category: ContentCategory?,
    ) {
        val published = MediaStorePublisher.publish(
            context, file, isVideo = true, title = title,
            subfolder = category?.folder,
        )
        if (published == null) {
            // Recorded + retried at next start (R1), never
            // silent; the private video stays listed/playing.
            PendingPublish.record(
                context,
                PendingPublish.Entry(
                    privatePath = file.absolutePath,
                    isVideo = true,
                    categoryFolder = category?.folder,
                    engine = OWNER,
                    atMs = System.currentTimeMillis(),
                    // v4.50 Enh 4: retry under the same
                    // titled name/title as this publish.
                    displayName = file.name,
                    title = title,
                ),
            )
            SaveFolderPolicy.recordSaveEvent(
                context, OWNER, currentKind(audioOnly = false),
                SaveFolderPolicy.freeBytesIn(context, videoDir),
                "publish-failed",
                detail = MediaStorePublisher
                    .lastFailureEvidence,
            )
        }
    }

    /**
     * Finish an audio-only download (v3.13): resolve the
     * section (explicit chip, else the existing row's
     * Naat/Qawwali, else classify — the v3.12 rules), keep
     * the private mp3 in that section folder, publish the
     * public copy there, move stale wrong-section copies to
     * MovedDuplicates (never delete), and merge the
     * main-library row so favourite/playlists/bookmarks/
     * stats survive a re-download. Returns the library
     * failure, or null when the row is in (or the job was
     * cancelled meanwhile and nothing was claimed).
     */
    private suspend fun finishAudio(
        file: File,
        title: String,
        info: VideoInfo,
        category: ContentCategory?,
        gen: Int,
        integrityDurationSec: Long,
    ): Throwable? {
        val facebookId = info.id?.takeIf { it.isNotBlank() }
            ?: return IllegalStateException(
                "facebook blank id: no library row",
            )
        val libraryId =
            FacebookDownloadOptions.libraryVideoId(facebookId)
        val existingCopies =
            repository.getSongsByVideoId(libraryId)
        val soleNonSongs = existingCopies
            .filter { it.category != "SONGS" }
            .takeIf { it.size == 1 && existingCopies.size == 1 }
            ?.first()
        val resolvedCategory = TikTokLibrary.resolveCategory(
            explicit = category,
            existingCategoryName = soleNonSongs?.category,
            title = title,
            uploader = info.uploader ?: "",
        )
        val existing = ExactCategoryCopyPolicy.exactCopy(
            existingCopies, resolvedCategory.name,
        )
        val sectionDir = SaveFolderPolicy.categoryDir(
            audioDir, resolvedCategory,
        ).apply { mkdirs() }
        val sourceLength = file.length()
        val finalFile = moveToFolder(file, sectionDir)
        val safeMoveSizeMatch = finalFile.isFile &&
            finalFile.length() == sourceLength
        val published = MediaStorePublisher.publish(
            context, finalFile, isVideo = false, title = title,
            subfolder = resolvedCategory.folder,
        )
        if (published == null) {
            PendingPublish.record(
                context,
                PendingPublish.Entry(
                    privatePath = finalFile.absolutePath,
                    isVideo = false,
                    categoryFolder = resolvedCategory.folder,
                    engine = OWNER,
                    atMs = System.currentTimeMillis(),
                    // v4.50 Enh 4: retry under the same
                    // titled name/title/artist.
                    displayName = finalFile.name,
                    title = title,
                    artist = info.uploader,
                ),
            )
            SaveFolderPolicy.recordSaveEvent(
                context, OWNER, currentKind(audioOnly = true),
                SaveFolderPolicy.freeBytesIn(context, audioDir),
                "publish-failed",
                detail = MediaStorePublisher
                    .lastFailureEvidence,
            )
        }
        if (!ExactCategoryCopyPolicy.hasOtherLiveCategory(
                existingCopies, resolvedCategory.name,
            )
        ) {
            CategoryCopyGuard.relocatePrivateCopies(
                categoryDirs = ContentCategory.entries.map {
                    File(audioDir, it.folder)
                },
                correctDir = sectionDir,
                quarantineDir = File(
                    audioDir,
                    CategoryCopyGuard.QUARANTINE_FOLDER,
                ),
                idToken = facebookId,
                keepPath = finalFile.absolutePath,
            )
            MediaStorePublisher.relocateStaleCategoryCopies(
                context = context,
                isVideo = false,
                idToken = facebookId,
                correctSubfolder = resolvedCategory.folder,
                categoryFolders =
                    ContentCategory.entries.map { it.folder },
                keepPath = null,
            )
        }
        if (!gate.isCurrent(gen)) return null
        val addError = runCatching {
            repository.addSong(
                RedownloadProtection.merge(
                    existing = existing,
                    fresh = RedownloadProtection.Downloaded(
                        videoId = libraryId,
                        title = MetadataCleaner.cleanTitle(title),
                        uploader = info.uploader
                            ?.takeIf { it.isNotBlank() }
                            ?.let { MetadataCleaner.cleanArtist(it) }
                            ?: "Facebook",
                        durationSec = info.duration.toLong()
                            .takeIf { it > 0L }
                            ?: integrityDurationSec,
                        filePath = finalFile.absolutePath,
                        thumbnailPath = null,
                        qualityLabel =
                            FacebookDownloadOptions
                                .AUDIO_QUALITY_LABEL,
                        sourceHash =
                            sourceHashFor("facebook:$facebookId"),
                        category = resolvedCategory.name,
                    ),
                    now = System.currentTimeMillis(),
                ),
            )
        }.exceptionOrNull()
        if (addError != null) return addError
        // Done gate (R1): file/size/move/row proven, else
        // the true reason; file and row stay, never deleted.
        val doneBlock = SaveFolderPolicy.doneGate(
            fileExists = finalFile.isFile,
            fileLength = finalFile.length(),
            integrityOk = true,
            safeMoveSizeMatch = safeMoveSizeMatch,
            libraryRowPresent = ExactCategoryCopyPolicy
                .exactCopy(
                    repository.getSongsByVideoId(libraryId),
                    resolvedCategory.name,
                ) != null,
        )
        return doneBlock?.let {
            IllegalStateException(
                "doneGate=$it " +
                    saveEvidenceLine(true, resolvedCategory),
            )
        }
    }

    /**
     * Copy-verify-delete move into [dir]; a failed copy keeps
     * the verified original, so the song is never lost to a
     * half-finished move.
     */
    private fun moveToFolder(file: File, dir: File): File {
        // v3.37: temp-copy + verify + rename — a failed copy
        // never truncates/deletes the previous copy.
        return CategoryCopyGuard.safeMove(file, File(dir, file.name))
    }

    private fun isMergeRelatedError(raw: String): Boolean {
        val lower = raw.lowercase()
        return listOf("ffmpeg", "merge", "remux", "postprocessing", "merger")
            .any { it in lower }
    }

    private fun friendlyError(error: Throwable): String =
        friendlyErrorMessage(error.message ?: "")

    private fun friendlyErrorMessage(raw: String): String {
        val base = friendlyDownloadErrorMessage(
            raw = raw,
            privateNeedle = "private video",
            loginMessage = context.getString(R.string.err_fb_login),
unsupportedUrlMessage = context.getString(R.string.err_fb_unsupported),
            unavailableMessage = context.getString(R.string.err_video_unavailable),
            rateLimitMessage = context.getString(R.string.err_fb_rate_limit),
            unableToDownloadMessage = context.getString(R.string.err_could_not_download_video),
            blankMessage = context.getString(R.string.err_download_generic),
            fallbackMessage = context.getString(R.string.err_download_generic),
            storageMessage = context.getString(R.string.err_download_storage),
            savePathMessage = context.getString(R.string.err_download_save_path),
            engineBrokenMessage = context.getString(R.string.err_download_engine_broken),
        )
        return if (AntiBlockPolicy.cookieHintApplies(
                classifyDownloadError(raw),
                downloadEngine.hasCookiesFor(CookiePlatform.FACEBOOK),
            )
        ) {
            base + " " + context.getString(R.string.err_cookie_hint)
        } else {
            base
        }
    }

    companion object {
        private const val OWNER = "facebook"

        /** Raw-log cap for Error.details (the "Details" view). */
        private const val DETAILS_MAX_CHARS = 1000

        /** Remembered mode/quality choice (v3.13). */
        private const val PREFS = "facebook_download"
        private const val KEY_MODE = "mode"
        private const val KEY_QUALITY = "video_quality"
    }
}

/** "What to do during the haze-10154383743583686.mp4" -> "What to do during the haze". */
private fun displayNameFor(file: File): String =
    file.nameWithoutExtension.replace(Regex("-\\d+$"), "")

/** Delete [file] by its own path; already-gone counts as deleted. */
private fun deleteDownloadedFile(file: File): Boolean =
    !file.exists() || file.delete()

/**
 * Delete one downloaded video and refresh the list, for the Facebook
 * tab. FacebookViewModel does not expose the engine's delete yet, so
 * this bridge lives with the engine and uses only the ViewModel's
 * public refresh — the file is removed by its own path, whatever
 * folder it is in.
 */
fun FacebookViewModel.deleteVideo(video: DownloadedVideo): Boolean {
    val deleted = deleteDownloadedFile(video.file)
    refreshVideos()
    return deleted
}
