package com.offerpk.musicdownloader.download

import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Environment
import com.farimarwat.commons.VideoInfo
import com.farimarwat.commons.YoutubeDLRequest
import com.farimarwat.library.YoutubeDL
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ExactCategoryCopyPolicy
import com.offerpk.musicdownloader.data.RedownloadProtection
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.SongRepository
import com.offerpk.musicdownloader.update.UpdateChecker
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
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

/** One downloaded TikTok song: the mp3 in the app's TikTok folder. */
data class DownloadedSong(
    val file: File,
    val displayName: String,
    val sizeBytes: Long,
    val modifiedAt: Long,
)

/**
 * Downloads the SONG in a TikTok as an mp3 on the device with yt-dlp
 * (youtubedl-boom-lite) — the same downloader the YouTube tab uses.
 * No server, no account: the phone does the work, the mp3 lands in the
 * app's own MusicDownloader/TikTok folder, a copy is published to the
 * public Music/MusicDownloader folder (see [MediaStorePublisher]), and
 * the TikTok tab lists the private file. Since v3.12 the song also
 * gets a main-library row (see [TikTokLibrary]) in its
 * Songs/Naat/Qawwali section, so it favourites, playlists, resumes
 * and plays in the car like a YouTube download; songs downloaded
 * before v3.12 are backfilled once. The sub-folder matters:
 * YouTube downloads live directly in MusicDownloader, so listing that
 * shared folder by ".mp3" alone put YouTube songs in the TikTok list.
 * Tapping a song opens it in the phone's audio player. The video itself
 * is never downloaded.
 *
 * Quality, honestly: TikTok serves a native audio format that is
 * already mp3 at 128 kbps / 44.1 kHz / stereo, so `-x --audio-format
 * mp3` downloads it directly with NO re-encode — the mp3 is TikTok's
 * own audio quality, and the UI must never claim more (no 192 kbps).
 * A TikTok with no native audio format falls back to extracting the
 * audio from the best video's audio track and converting it to mp3 at
 * 128K with the lite ffmpeg (matching source quality, not upconverted).
 * Verified on desktop yt-dlp 2026.12.06 against a real TikTok:
 * "Not converting audio; file is already in target format mp3".
 *
 * yt-dlp prints an impersonation warning for TikTok ("no impersonate
 * target is available") — the download still succeeds. If the bundled
 * yt-dlp version ever behaves differently on-device, the exact error
 * surfaces in Error.details; do not silently switch libraries.
 *
 * Public TikToks download with no account; a login wall can
 * be passed with the user's own imported cookies (v3.31),
 * and transient blocks retry with bounded backoff.
 *
 * Display name: the video title. yt-dlp's `track` field is not a
 * music title on TikTok (it is often just "original music" in another
 * language), so it is not used.
 */
class TikTokAudioEngine(
    private val context: Context,
    private val downloadEngine: DownloadEngine,
    private val repository: SongRepository,
) {
    private val _state = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val state: StateFlow<DownloadState> = _state.asStateFlow()

    /** Engine readiness lives on the YouTube engine — YoutubeDL.init runs once. */
    val engineReady: StateFlow<Boolean> = downloadEngine.engineReady
    val ytdlpVersion: StateFlow<String?> = downloadEngine.ytdlpVersion

    private val _songs = MutableStateFlow<List<DownloadedSong>>(emptyList())
    val songs: StateFlow<List<DownloadedSong>> = _songs.asStateFlow()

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
                        details = errorDetails(error.message, null),
                    )
                }
            },
    )

    /**
     * The shared MusicDownloader folder. YouTube downloads still live
     * here directly; TikTok downloads used to as well (see
     * [migrateLegacySongs]).
     */
    /**
     * Legacy shared folder, external only: migration reads
     * it exactly as before (R1) and never treats an
     * internal file as legacy. Null when this phone has no
     * external app folder — then there is nothing to migrate.
     */
    private val legacyMusicDir: File?
        get() = context.getExternalFilesDir(
            Environment.DIRECTORY_MUSIC,
        )?.let { File(it, "MusicDownloader") }

    /**
     * Save folder chosen by write probe (R1, v3.52), shared
     * SaveFolderPolicy: external TikTok folder normally,
     * internal when external is absent/unwritable. Before,
     * mkdirs() failure was ignored and every download died
     * writing there, reported as "storage full".
     */
    private val chosenChoice by lazy {
        SaveFolderPolicy.chooseSaveDir(
            external = legacyMusicDir?.let { File(it, "TikTok") },
            internal = File(
                context.filesDir, "downloads/TikTok",
            ),
        )
    }

    /** Rescue override (R1): internal folder took over. */
    @Volatile private var musicDirOverride: File? = null

    init {
        // Scan once at app start (off the main thread) so the
        // one-time v3.12 library backfill runs even if the
        // user never opens the TikTok tab. This launch must
        // stay after [chosenChoice] is declared: the IO thread
        // can run refreshSongs() before the constructor
        // finishes, and reading the lazy delegate before its
        // field is assigned crashed app start with an NPE
        // (update-proof, v3.88).
        scope.launch { refreshSongs() }
    }

    val musicDir: File
        get() = (musicDirOverride ?: chosenChoice.dir)
            .apply { if (!exists()) mkdirs() }

    private fun currentKind(): SaveFolderPolicy.SaveDirKind =
        if (musicDirOverride != null) {
            SaveFolderPolicy.SaveDirKind.INTERNAL
        } else {
            chosenChoice.kind
        }

    private fun internalDir(): File =
        File(context.filesDir, "downloads/TikTok")

    private fun rescueDir(): File? {
        val internal = internalDir()
        if (internal.absolutePath == musicDir.absolutePath) {
            return null
        }
        val allowed = SaveFolderPolicy.rescueDecision(
            currentKind = currentKind(),
            internalWritable =
                SaveFolderPolicy.isWritableDir(internal),
            internalFreeBytes =
                SaveFolderPolicy.freeBytesIn(context, internal),
            rescueTried = false,
        )
        return if (allowed) internal else null
    }

    private fun applyRescue(dir: File) {
        musicDirOverride = dir
        SaveFolderPolicy.recordSaveEvent(
            context, OWNER, currentKind(),
            SaveFolderPolicy.freeBytesIn(context, dir), "rescue",
        )
    }

    private fun saveEvidenceLine(
        category: ContentCategory?,
    ): String {
        val version = runCatching {
            UpdateChecker.installedVersionName(context)
        }.getOrDefault("unknown")
        return SaveFolderPolicy.evidenceLine(
            appVersion = version,
            engine = OWNER,
            kind = currentKind(),
            freeBytes = SaveFolderPolicy.freeBytesIn(context, musicDir),
            rescueUsed = musicDirOverride != null,
            category = category,
        )
    }

    private fun errorDetails(
        raw: String?,
        category: ContentCategory?,
    ): String = buildErrorDetails(
        header = YtdlpUpdatePolicy.errorDetailsHeader(
            downloadEngine.ytdlpVersion.value, OWNER,
        ),
        evidence = saveEvidenceLine(category),
        raw = raw,
        maxChars = DETAILS_MAX_CHARS,
    )

    /**
     * Move TikTok songs downloaded before the sub-folder existed out of
     * the shared folder. Identification is by the file name this engine
     * has always written, "<title>-<videoId>.mp3", where a TikTok video
     * id is a long run of digits (19 today). A YouTube download can
     * never match: DownloadEngine names it "<videoId>.<ext>" with an
     * 11-character id, far shorter than a hyphen plus 15+ digits. So
     * only files this engine wrote are moved; everything else in the
     * shared folder is left exactly as it is.
     *
     * Safe by construction: a file is moved only if no file of that
     * name is already in the TikTok folder (never overwritten, never
     * deleted), and renameTo within the same folder tree either moves
     * it whole or leaves it in place to be retried on the next refresh.
     */
    private fun migrateLegacySongs() {
        val legacy = legacyMusicDir ?: return
        val targetDir = musicDir
        legacy.listFiles()
            ?.filter { it.isFile && LEGACY_TIKTOK_FILE.matches(it.name) }
            ?.forEach { legacy ->
                val target = File(targetDir, legacy.name)
                if (!target.exists()) {
                    legacy.renameTo(target)
                }
            }
    }

    /** Re-scan the TikTok folder — the list is the folder, no new table. */
    /** TikTok folder plus its Songs/Naat/Qawwali subfolders. */
    private fun songDirs(): List<File> {
        val bases = listOfNotNull(
            musicDir,
            legacyMusicDir?.let { File(it, "TikTok") },
            internalDir(),
        ).distinctBy { it.absolutePath }
        return bases + bases.flatMap { base ->
            ContentCategory.entries.map { File(base, it.folder) }
        }
    }

    @Synchronized
    fun refreshSongs() {
        migrateLegacySongs()
        val files = songDirs()
            .flatMap { dir -> dir.listFiles()?.toList().orEmpty() }
            .filter { it.isFile && it.extension.lowercase() == "mp3" }
            .sortedByDescending { it.lastModified() }
        _songs.value = files.map {
            DownloadedSong(
                file = it,
                displayName = displayNameFor(it),
                sizeBytes = it.length(),
                modifiedAt = it.lastModified(),
            )
        }
        maybeBackfillLibrary(files)
    }

    /** One backfill at a time; the prefs flag makes it once ever. */
    private val backfillRunning = AtomicBoolean(false)

    /**
     * One-time backfill (v3.12): TikTok songs downloaded
     * before this version get their main-library row, in the
     * section their folder (or title) says, dated by the
     * file's own modified time. Rows the library already
     * knows — live or trashed — are never duplicated or
     * resurrected (see [TikTokLibrary.planBackfill]), and the
     * done flag is written only after every planned row is
     * in, so a failure simply retries on the next refresh.
     * Fresh downloads always insert their own row, so once
     * is enough: a song the user later removes from the
     * library is never silently re-added from its file.
     */
    private fun maybeBackfillLibrary(files: List<File>) {
        val prefs = context.getSharedPreferences(
            LIBRARY_PREFS, Context.MODE_PRIVATE,
        )
        if (prefs.getBoolean(KEY_BACKFILL_DONE, false)) return
        if (!backfillRunning.compareAndSet(false, true)) return
        scope.launch {
            try {
                val known = repository.getAllSongsOnce() +
                    repository.getTrashedSongsOnce()
                val plan = TikTokLibrary.planBackfill(
                    entries = files.map { file ->
                        TikTokLibrary.Entry(
                            path = file.absolutePath,
                            fileName = file.name,
                            parentFolder =
                                file.parentFile?.name ?: "",
                            sizeBytes = file.length(),
                            modifiedAt = file.lastModified(),
                        )
                    },
                    knownVideoIds = known.map { it.videoId }
                        .toSet(),
                    knownPaths = known.map { it.filePath }
                        .toSet(),
                )
                plan.forEach { planned ->
                    repository.addSong(
                        Song(
                            videoId = planned.videoId,
                            title = MetadataCleaner.cleanTitle(
                                planned.title,
                            ),
                            uploader =
                                TikTokLibrary.UPLOADER_FALLBACK,
                            durationSec = probeDurationSec(
                                planned.entry.path,
                            ),
                            filePath = planned.entry.path,
                            thumbnailPath = null,
                            dateAdded = planned.entry.modifiedAt
                                .takeIf { it > 0L }
                                ?: System.currentTimeMillis(),
                            qualityLabel =
                                TikTokLibrary.QUALITY_LABEL,
                            sourceHash = sourceHashFor(
                                "tiktok:${planned.videoId}",
                            ),
                            category = planned.category.name,
                        ),
                    )
                }
                prefs.edit()
                    .putBoolean(KEY_BACKFILL_DONE, true)
                    .apply()
            } catch (_: Exception) {
                // Flag stays unset: next refresh retries, and
                // rows already inserted are skipped as known.
            } finally {
                backfillRunning.set(false)
            }
        }
    }

    /** File's own duration in seconds; 0 when unreadable. */
    private fun probeDurationSec(path: String): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_DURATION,
            )?.toLongOrNull()?.div(1000L) ?: 0L
        } catch (_: Exception) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * Delete one downloaded song (v3.12): when a main-library
     * row points at this file, the song moves to the 30-day
     * trash exactly like a Library delete — favourite,
     * playlists and bookmarks restorable, permanent deletion
     * only from trash with confirmation. Only a file with no
     * library row (backfill not run yet, or a name carrying
     * no TikTok id) is removed directly, by its own path.
     * The caller has already shown the confirmation.
     */
    fun deleteSong(song: DownloadedSong) {
        scope.launch {
            val row = repository.getAllSongsOnce()
                .firstOrNull {
                    it.filePath == song.file.absolutePath
                }
            if (row != null) {
                repository.trashSong(
                    row,
                    File(context.filesDir, "trash"),
                )
            } else {
                deleteDownloadedFile(song.file)
            }
            refreshSongs()
        }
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
                    songDirs(), activeDownloadStartedAtMs,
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
     * [category] (share-sheet chip) routes the mp3 into
     * TikTok/<Category> privately and Music/MusicDownloader/<Category>
     * publicly, so Naat/Qawwali never mix into Songs in external
     * players or the car. Null keeps the legacy TikTok folder/root.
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
        // Fixed-quality snapshot (v3.40): this engine always
        // extracts MP3 128K; the snapshot records exactly
        // that so the queue card can show it honestly.
        val encodedOptions = QueueDownloadOptions
            .decodeSnapshot(options)
            ?.takeIf {
                it.source == QueueDownloadOptions.Source.TIKTOK
            }?.encode()
            ?: QueueDownloadOptions.tiktokSnapshot().encode()
        if (!downloadEngine.engineReady.value) {
            // v4.44: Error never over a waiting job.
            WaitingSlot.publishUnlessOccupied(
                _state, { DownloadQueue.isBusy(OWNER) },
                DownloadState.Error(downloadEngine.engineNotReadyMessage(),),
            )
            return ShareDownloadOutcome.NOT_STARTED
        }
        val url = extractTikTokUrl(rawUrl.trim())
        if (url == null) {
            // v4.44: Error never over a waiting job.
            WaitingSlot.publishUnlessOccupied(
                _state, { DownloadQueue.isBusy(OWNER) },
                DownloadState.Error(context.getString(R.string.err_not_tiktok_link),),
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
                    heldOutcome = downloadEngine.saveHeldLink(
                        OWNER, url, category, encodedOptions,
                        heldGate = DownloadQueueUx.HeldGate.SCHEDULE, wifiOnly = wifiOnly, aiOrigin = aiOrigin, manualAsk = manualAsk, retryCount = retryCount, heldLabel = cleanHeldLabel).outcome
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
                heldOutcome = downloadEngine.saveHeldLink(
                    OWNER, url, category, encodedOptions,
                    heldGate = DownloadQueueUx.HeldGate.WIFI, wifiOnly = wifiOnly, aiOrigin = aiOrigin, manualAsk = manualAsk, retryCount = retryCount, heldLabel = cleanHeldLabel).outcome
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
                heldOutcome = downloadEngine.saveHeldLink(
                    OWNER, url, category, encodedOptions,
                    heldGate = DownloadQueueUx.HeldGate.BUDGET, wifiOnly = wifiOnly, aiOrigin = aiOrigin, manualAsk = manualAsk, retryCount = retryCount, heldLabel = cleanHeldLabel).outcome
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
                label = "TikTok download",
                state = _state,
                cleanupDirs = songDirs(),
                start = { task ->
                    // v4.34 start-time gate recheck,
                    // grant read live from the task.
                    downloadEngine.gateGuardOrThrow(task)
                    beginDownload(url, category, task = task)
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
        attempt: Int = 0,
        photoRetryDone: Boolean = false,
        shortResolved: Boolean = false,
        task: DownloadQueue.Task? = null,
    ) {
        // v4.39: exact running-task identity for the
        // active Wi-Fi park (first attempt only;
        // retries are the same task).
        if (attempt == 0 && task != null) {
            activeTaskRef = task
        }
        if (attempt == 0 && !photoRetryDone &&
            !shortResolved
        ) {
            downloadEngine.resetUsageTracker(OWNER)
        }
        val gen = gate.begin()
        if (attempt == 0 && !photoRetryDone) {
            activeDownloadStartedAtMs =
                System.currentTimeMillis()
        }
        _state.value = DownloadState.FetchingInfo(url)
        // Short link (v3.67): vt/vm/tiktok.com/t wrappers are
        // resolved here first with a bounded, TikTok-hosts-only
        // redirect walk (see TikTokLink), so a photo/slideshow
        // post reaches yt-dlp in its /video/ form instead of
        // dying as "Unsupported URL" blamed on the user's link.
        // The queue slot stays held (FetchingInfo) and a cancel
        // during the walk invalidates [gen], so a late result
        // never starts a download the user already stopped.
        if (!shortResolved && TikTokLink.isShortLink(url)) {
            scope.launch(
                DownloadQueueGuard.GenerationElement(gen),
            ) {
                val outcome = TikTokLink.resolveShortLink(url) {
                    fetchRedirectHeaders(it)
                }
                if (!gate.isCurrent(gen)) return@launch
                when (outcome) {
                    is TikTokLink.ResolveOutcome.Canonical ->
                        beginDownload(
                            outcome.url, category, attempt,
                            photoRetryDone, shortResolved = true,
                        )
                    // Resolver could not settle it: yt-dlp gets
                    // the original short link, as before v3.67,
                    // and the photo retry below still guards it.
                    TikTokLink.ResolveOutcome.Fallback ->
                        beginDownload(
                            url, category, attempt,
                            photoRetryDone, shortResolved = true,
                        )
                    // The chain tried to leave TikTok or redirect
                    // forever: stopped, and said plainly — the
                    // link is never followed off TikTok and the
                    // user is never told it was not a TikTok link.
                    TikTokLink.ResolveOutcome.Blocked ->
                        _state.value = DownloadState.Error(
                            message = context.getString(
                                R.string.err_tt_redirect_blocked,
                            ),
                            details = errorDetails(
                                "tiktok short-link redirect " +
                                    "blocked (off-host, downgrade " +
                                    "or over the hop cap)",
                                category,
                            ),
                        )
                }
            }
            return
        }
        val infoRequest = downloadEngine.applyCookies(
            YoutubeDLRequest(url), url,
        )
            .addOption("--no-playlist")
            .withNetworkTimeouts(NetworkTimeouts.Kind.METADATA)
        // v4.12: hard info cap like YouTube — a trickling
        // server must not hold the queue slot forever.
        scope.launch(
            DownloadQueueGuard.GenerationElement(gen),
        ) {
            val (info, rawError) = downloadEngine
                .fetchInfoBounded(infoRequest, url)
            if (!gate.isCurrent(gen)) return@launch
            if (info != null) {
                startDownload(
                    url, info, gen, category, attempt,
                    photoRetryDone = photoRetryDone,
                )
            } else {
                val raw = rawError ?: ""
                if (!maybePhotoRetry(
                        raw, category, attempt, photoRetryDone,
                    ) &&
                    !maybeRetry(
                        raw, url, category, attempt, gen,
                        photoRetryDone,
                    )
                ) {
                    _state.value = DownloadState.Error(
                        message = friendlyErrorMessage(raw),
                        details = errorDetails(raw, category),
                    )
                }
            }
        }
    }

    /**
     * Header-only fetch for the short-link walk (v3.67): status
     * and Location only, body never read, redirects never
     * followed by the connection itself. No cookies, no
     * Authorization, no account material of any kind is sent —
     * the imported-cookies path stays with yt-dlp exactly as
     * before. Only TikTokLink-validated https TikTok URLs ever
     * reach here; anything else is refused before connecting.
     * Null means the request itself failed (offline, timeout),
     * which the resolver treats as "let yt-dlp try".
     */
    private fun fetchRedirectHeaders(
        url: String,
    ): TikTokLink.RedirectResponse? {
        val parsed = runCatching { URL(url) }.getOrNull()
            ?: return null
        if (parsed.protocol != "https" ||
            !TikTokLink.isTikTokHost(parsed.host)
        ) {
            return null
        }
        var connection: HttpURLConnection? = null
        return try {
            connection = (parsed.openConnection()
                as HttpURLConnection).apply {
                connectTimeout = REDIRECT_TIMEOUT_MS
                readTimeout = REDIRECT_TIMEOUT_MS
                requestMethod = "GET"
                instanceFollowRedirects = false
                useCaches = false
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 13) " +
                        "MusicDownloader",
                )
                setRequestProperty("Accept", "*/*")
            }
            TikTokLink.RedirectResponse(
                status = connection.responseCode,
                location = connection.getHeaderField("Location"),
            )
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * The one photo-post retry (v3.67): yt-dlp said
     * "Unsupported URL" naming a resolved /photo/ post, so the
     * same user/ID is tried once as /video/, which carries the
     * song. Already-spent or unnamed photo posts return false
     * and the real cause is reported — never a retry loop.
     */
    private fun maybePhotoRetry(
        raw: String,
        category: ContentCategory?,
        attempt: Int,
        photoRetryDone: Boolean,
    ): Boolean {
        val retryUrl = TikTokLink.photoRetryUrl(raw, photoRetryDone)
            ?: return false
        _state.value = DownloadState.FetchingInfo(retryUrl)
        beginDownload(
            retryUrl, category, attempt,
            photoRetryDone = true, shortResolved = true,
        )
        return true
    }

    /**
     * Anti-block retry (v3.31): TikTok used to get exactly
     * one attempt, so one 403/429/network blip failed the
     * download. Now a retryable failure waits out the
     * bounded backoff (state stays FetchingInfo, so the
     * queue slot is held honestly) and tries again; a
     * cancel during the wait invalidates [gen] and the
     * retry never starts. Login/private/storage never
     * retry — same answer every time.
     */
    private fun maybeRetry(
        raw: String,
        url: String,
        category: ContentCategory?,
        attempt: Int,
        gen: Int,
        photoRetryDone: Boolean = false,
    ): Boolean {
        // "Unsupported URL" (v3.67) fails identically on every
        // retry of the same form — it used to burn two generic
        // retries before blaming the link. The photo retry is
        // its only cure; otherwise the real cause is reported
        // at once.
        if (TikTokLink.isUnsupportedUrlError(raw)) return false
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
                beginDownload(
                    url, category, attempt + 1,
                    photoRetryDone, shortResolved = true,
                )
            }
        }
        return true
    }

    private fun maybeRescue(
        raw: String,
        url: String,
        info: VideoInfo,
        gen: Int,
        category: ContentCategory?,
        attempt: Int,
        saveRescueTried: Boolean,
        photoRetryDone: Boolean = false,
    ): Boolean {
        val rescue = rescueDir()
        if (!shouldRescueSaveFolder(
                classifyDownloadError(raw),
                saveRescueTried,
                rescue != null,
            )
        ) {
            return false
        }
        applyRescue(rescue!!)
        startDownload(
            url, info, gen, category, attempt,
            saveRescueTried = true,
            photoRetryDone = photoRetryDone,
        )
        return true
    }

    private fun startDownload(
        url: String,
        info: VideoInfo,
        gen: Int,
        category: ContentCategory?,
        attempt: Int = 0,
        saveRescueTried: Boolean = false,
        photoRetryDone: Boolean = false,
    ) {
        var free = SaveFolderPolicy.freeBytesIn(context, musicDir)
        if (free in 0 until SaveFolderPolicy.MIN_FREE_BYTES) {
            val rescue = rescueDir()
            if (rescue != null) {
                applyRescue(rescue)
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
                        category,
                    ),
                )
            }
            return
        }
        val targetDir = category
            ?.let {
                SaveFolderPolicy.categoryDir(musicDir, it)
                    .apply { mkdirs() }
            }
            ?: musicDir
        val title = info.fulltitle ?: info.title ?: "TikTok song"
        val request = downloadEngine.applyCookies(
            YoutubeDLRequest(url), url,
        )
            .addOption("--no-playlist")
            // Best audio only (no video downloaded): TikTok's native
            // audio format is already mp3, so this is a direct download
            // with no re-encode. Without a native audio format, -x
            // extracts the audio and converts it to mp3 at 128K.
            .addOption("-f", "bestaudio/best")
            .addOption("-x")
            // Resume a kept .part from a failed/crashed attempt
            // instead of restarting from zero (see DownloadQueue).
            .addOption("--continue")
            .addOption("--audio-format", "mp3")
            .addOption("--audio-quality", "128K")
            // Naam/artist aur tasveer mp3 ke ANDAR embed karo, taake
            // phone ke doosre player mein bhi dikhay. Format yahan
            // hamesha mp3 hai, jo thumbnail embed support karta hai,
            // is liye koi guard nahi chahiye. Thumbnail jpg mein
            // convert karo — webp cover mp3 mein embed nahi hota.
            // --write-thumbnail jaan boojh kar nahi: alag .jpg folder
            // mein nahi chhorni, tasveer sirf file ke andar jaye.
            // Audio stream copy rehta hai (re-encode nahi); sirf
            // tags/cover likhne ke liye file dobara likhi jati hai.
            .addOption("--embed-metadata")
            .addOption("--embed-thumbnail")
            .addOption("--convert-thumbnails", "jpg")
            // Deterministic name: <title>-<videoId>.mp3 — the list shows the title.
            .addOption("-o", File(targetDir, "%(title).80B-%(id)s.%(ext)s").absolutePath)
        // v4.50 Core 2+3: seed usage from this job's
        // kept .part (fresh first tick counts whole,
        // resumed only beyond kept) and register the
        // exact output identity for the cancel sweep.
        downloadEngine.seedUsageTracker(
            OWNER,
            songDirs(),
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
                        // code 0 does not prove the mp3 is whole.
                        // Missing or corrupt is an Error (retry
                        // downloads fresh; the corrupt file is
                        // quarantined, never deleted), never a Done
                        // over a broken song in the list.
                        val file = findDownloaded(info.id)
                        val integrity = file?.let {
                            DownloadIntegrity.verify(
                                it,
                                expectedDurationSec = info.duration.toLong(),
                                isVideo = false,
                            )
                        }
                        when {
                            file == null || integrity == null -> {
                                refreshSongs()
                                if (gate.isCurrent(gen)) {
                                    _state.value = DownloadState.Error(
message = context.getString(
                                            R.string.err_file_missing_song,
                                        ),
                                        details = errorDetails(
                                            "integrity=MISSING",
                                            category,
                                        ),
                                    )
                                }
                            }
                            !integrity.ok -> {
                                DownloadIntegrity.quarantine(file)
                                refreshSongs()
                                if (gate.isCurrent(gen)) {
                                    _state.value = DownloadState.Error(
                                        message = context.getString(
                                            integrity.userMessageRes(isVideo = false),
                                        ),
                                        details = errorDetails(
                                            integrity.details(),
                                            category,
                                        ),
                                    )
                                }
                            }
                            else -> {
                                // Main library (v3.12): resolve
                                // the section (explicit chip,
                                // else the existing row's
                                // Naat/Qawwali, else classify —
                                // see TikTokLibrary), keep the
                                // private file in that section
                                // folder, publish the public
                                // copy there too, then merge
                                // the library row so favourite,
                                // playlists, bookmarks and
                                // stats survive a re-download
                                // (v2.94 protection).
                                val videoId = info.id
                                    ?.takeIf { it.isNotBlank() }
                                val existingCopies =
                                    videoId?.let {
                                        repository
                                            .getSongsByVideoId(it)
                                    }.orEmpty()
                                val soleNonSongs =
                                    existingCopies
                                        .filter {
                                            it.category != "SONGS"
                                        }
                                        .takeIf {
                                            it.size == 1 &&
                                                existingCopies
                                                    .size == 1
                                        }?.first()
                                val resolvedCategory =
                                    TikTokLibrary.resolveCategory(
                                        explicit = category,
                                        existingCategoryName =
                                            soleNonSongs?.category,
                                        title = title,
                                        uploader = info.uploader
                                            ?: "",
                                    )
                                val existing =
                                    ExactCategoryCopyPolicy
                                        .exactCopy(
                                            existingCopies,
                                            resolvedCategory.name,
                                        )
                                val sourceLength = file.length()
                                val finalFile =
                                    moveToCategoryFolder(
                                        file,
                                        resolvedCategory,
                                    )
                                val safeMoveSizeMatch =
                                    finalFile.isFile &&
                                        finalFile.length() ==
                                        sourceLength
                                // Publish a copy to public
                                // Music/MusicDownloader/<section>
                                // so other players see the song
                                // in its section and
                                // uninstalling does not delete
                                // it. The private file stays:
                                // this tab's tap-to-play and
                                // the library row open it
                                // through the app folder.
                                // Publish failure changes
                                // nothing: the private song is
                                // listed and plays as before.
                                publishDownloaded(
                                    finalFile,
                                    title,
                                    resolvedCategory,
                                )
                                // Stale wrong-category copies
                                // (v2.99): move (never delete)
                                // an earlier copy from another
                                // category folder to
                                // MovedDuplicates so section
                                // folders never mix. v4.13:
                                // another live section copy is
                                // intentional and stays.
                                if (!ExactCategoryCopyPolicy
                                        .hasOtherLiveCategory(
                                            existingCopies,
                                            resolvedCategory.name,
                                        )
                                ) {
                                CategoryCopyGuard
                                    .relocatePrivateCopies(
                                        categoryDirs =
                                            ContentCategory.entries
                                                .map {
                                                    File(
                                                        musicDir,
                                                        it.folder,
                                                    )
                                                },
                                        correctDir = File(
                                            musicDir,
                                            resolvedCategory.folder,
                                        ),
                                        quarantineDir = File(
                                            musicDir,
                                            CategoryCopyGuard
                                                .QUARANTINE_FOLDER,
                                        ),
                                        idToken = info.id ?: "",
                                        keepPath =
                                            finalFile.absolutePath,
                                    )
                                MediaStorePublisher
                                    .relocateStaleCategoryCopies(
                                        context = context,
                                        isVideo = false,
                                        idToken = info.id ?: "",
                                        correctSubfolder =
                                            resolvedCategory.folder,
                                        categoryFolders =
                                            ContentCategory.entries
                                                .map { it.folder },
                                        keepPath = null,
                                    )
                                }
                                // The library row itself. A
                                // failure here is said plainly
                                // — never a Done over a song
                                // the main Library cannot see;
                                // the file stays in the TikTok
                                // list and a retry merges.
                                val libraryError = if (
                                    videoId != null &&
                                    gate.isCurrent(gen)
                                ) {
                                    runCatching {
                                        repository.addSong(
                                            RedownloadProtection
                                                .merge(
                                                    existing = existing,
                                                    fresh =
                                                        RedownloadProtection
                                                            .Downloaded(
                                                                videoId =
                                                                    videoId,
                                                                title =
                                                                    MetadataCleaner
                                                                        .cleanTitle(
                                                                            title,
                                                                        ),
                                                                uploader =
                                                                    info.uploader
                                                                        ?.takeIf {
                                                                            it.isNotBlank()
                                                                        }
                                                                        ?.let {
                                                                            MetadataCleaner
                                                                                .cleanArtist(
                                                                                    it,
                                                                                )
                                                                        }
                                                                        ?: TikTokLibrary
                                                                            .UPLOADER_FALLBACK,
                                                                durationSec =
                                                                    info.duration
                                                                        .toLong()
                                                                        .takeIf {
                                                                            it > 0L
                                                                        }
                                                                        ?: integrity
                                                                            .durationSec,
                                                                filePath =
                                                                    finalFile
                                                                        .absolutePath,
                                                                thumbnailPath =
                                                                    null,
                                                                qualityLabel =
                                                                    TikTokLibrary
                                                                        .QUALITY_LABEL,
                                                                sourceHash =
                                                                    sourceHashFor(
                                                                        "tiktok:$videoId",
                                                                    ),
                                                                category =
                                                                    resolvedCategory
                                                                        .name,
                                                            ),
                                                    now = System
                                                        .currentTimeMillis(),
                                                ),
                                        )
                                    }.exceptionOrNull()
                                } else {
                                    null
                                }
                                val doneError = if (
                                    libraryError == null &&
                                    videoId == null
                                ) {
                                    // Blank id (v3.94): no
                                    // library row, never Done.
                                    IllegalStateException(
                                        "tiktok blank id: " +
                                            "no library row",
                                    )
                                } else if (
                                    libraryError == null &&
                                    videoId != null
                                ) {
                                    SaveFolderPolicy.doneGate(
                                        fileExists =
                                            finalFile.isFile,
                                        fileLength =
                                            finalFile.length(),
                                        integrityOk = true,
                                        safeMoveSizeMatch =
                                            safeMoveSizeMatch,
                                        libraryRowPresent =
                                            ExactCategoryCopyPolicy
                                                .exactCopy(
                                                    repository
                                                        .getSongsByVideoId(
                                                            videoId,
                                                        ),
                                                    resolvedCategory
                                                        .name,
                                                ) != null,
                                    )?.let {
                                        IllegalStateException(
                                            "doneGate=$it " +
                                                saveEvidenceLine(
                                                    resolvedCategory,
                                                ),
                                        )
                                    }
                                } else {
                                    null
                                }
                                val finalLibraryError =
                                    libraryError ?: doneError
                                downloadEngine.flushUsage(
                                    OWNER, finalFile.length(),
                                )
                                refreshSongs()
                                if (gate.isCurrent(gen)) {
                                    _state.value = if (
                                        finalLibraryError == null
                                    ) {
                                        DownloadState.Done(title)
                                    } else {
                                        DownloadState.Error(
                                            message = context
                                                .getString(
                                                    R.string
                                                        .tt_library_failed,
                                                ),
                                            details =
                                                "library=" +
                                                    (finalLibraryError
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
                    if (!maybePhotoRetry(
                            raw, category, attempt,
                            photoRetryDone,
                        ) && !maybeRescue(
                            raw, url, info, gen, category,
                            attempt, saveRescueTried,
                            photoRetryDone,
                        ) && !maybeRetry(
                            raw, url, category, attempt, gen,
                            photoRetryDone,
                        )
                    ) {
                        _state.value = DownloadState.Error(
                            message = friendlyErrorMessage(raw),
                            details = errorDetails(raw, category),
                        )
                    }
                }
            },
            onError = { error ->
                finishAttempt(attemptLease)
                if (!gate.isCurrent(gen)) return@download
                val raw = error.message ?: ""
                if (!maybePhotoRetry(
                        raw, category, attempt, photoRetryDone,
                    ) && !maybeRescue(
                            raw, url, info, gen, category,
                            attempt, saveRescueTried,
                            photoRetryDone,
                        ) && !maybeRetry(
                            raw, url, category, attempt, gen,
                            photoRetryDone,
                        )
                    ) {
                    _state.value = DownloadState.Error(
                        message = friendlyError(error),
                        details = errorDetails(raw, category),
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
     * Copy the just-downloaded mp3 (named <title>-<videoId>.mp3) into
     * the public music library. Best-effort only: any failure leaves
     * the private file as the one this tab lists and plays.
     */
    /** The just-downloaded mp3, named <title>-<videoId>.mp3. */
    private fun findDownloaded(videoId: String?): File? {
        if (videoId.isNullOrBlank()) return null
        return songDirs()
            .flatMap { dir -> dir.listFiles()?.toList().orEmpty() }
            .filter {
                it.isFile && it.extension.lowercase() == "mp3" &&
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
            context, file, isVideo = false, title = title,
            subfolder = category?.folder,
        )
        if (published == null) {
            PendingPublish.record(
                context,
                PendingPublish.Entry(
                    privatePath = file.absolutePath,
                    isVideo = false,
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
                context, OWNER, currentKind(),
                SaveFolderPolicy.freeBytesIn(context, musicDir),
                "publish-failed",
                detail = MediaStorePublisher
                    .lastFailureEvidence,
            )
        }
    }

    /**
     * Keep the private file in its section folder (v3.12) so
     * the TikTok list, the library row and folder browsers
     * all agree on the section. Copy, verify the copy is
     * byte-complete, only then remove the source — a failed
     * copy keeps the verified original and the row points at
     * it, so the song is never lost to a half-finished move.
     * Replacing an older same-name copy is the re-download
     * itself (same TikTok id in the name).
     */
    private fun moveToCategoryFolder(
        file: File,
        category: ContentCategory,
    ): File {
        val dir = SaveFolderPolicy.categoryDir(musicDir, category)
            .apply { mkdirs() }
        // v3.37: temp-copy + verify + rename — a failed copy
        // never truncates/deletes the previous copy.
        return CategoryCopyGuard.safeMove(file, File(dir, file.name))
    }

    private fun friendlyError(error: Throwable): String =
        friendlyErrorMessage(error.message ?: "")

    private fun friendlyErrorMessage(raw: String): String {
        val base = friendlyDownloadErrorMessage(
            raw = raw,
            privateNeedle = "video is private",
            loginMessage = context.getString(R.string.err_tt_login),
unsupportedUrlMessage = context.getString(R.string.err_tt_unsupported),
            unavailableMessage = context.getString(R.string.err_tt_unavailable),
            rateLimitMessage = context.getString(R.string.err_tt_rate_limit),
            unableToDownloadMessage = context.getString(R.string.err_could_not_download_song),
            blankMessage = context.getString(R.string.err_download_generic),
            fallbackMessage = context.getString(R.string.err_download_generic),
            storageMessage = context.getString(R.string.err_download_storage),
            savePathMessage = context.getString(R.string.err_download_save_path),
            engineBrokenMessage = context.getString(R.string.err_download_engine_broken),
        )
        return if (AntiBlockPolicy.cookieHintApplies(
                classifyDownloadError(raw),
                downloadEngine.hasCookiesFor(CookiePlatform.TIKTOK),
            )
        ) {
            base + " " + context.getString(R.string.err_cookie_hint)
        } else {
            base
        }
    }

    companion object {
        private const val OWNER = "tiktok"

        /** One-time v3.12 library backfill flag. */
        private const val LIBRARY_PREFS = "tiktok_library"
        private const val KEY_BACKFILL_DONE = "backfill_v312_done"

        /** Raw-log cap for Error.details (the "Details" view). */
        private const val DETAILS_MAX_CHARS = 1000

        /** Per-hop timeout for the short-link redirect walk. */
        private const val REDIRECT_TIMEOUT_MS = 8_000

        /** "<title>-<15-to-20-digit TikTok video id>.mp3" — see migrateLegacySongs. */
        private val LEGACY_TIKTOK_FILE =
            Regex(""".*-\d{15,20}\.mp3""", RegexOption.IGNORE_CASE)
    }
}

/** "30km WiFi+ 2km WiFi-7711652147909250318.mp3" -> "30km WiFi+ 2km WiFi". */
private fun displayNameFor(file: File): String =
    file.nameWithoutExtension.replace(Regex("-\\d+$"), "")

/** Delete [file] by its own path; already-gone counts as deleted. */
private fun deleteDownloadedFile(file: File): Boolean =
    !file.exists() || file.delete()
