package com.offerpk.musicdownloader

import android.app.Application
import android.content.Context
import android.os.Build
import com.offerpk.musicdownloader.data.AutoBackupScheduler
import com.offerpk.musicdownloader.data.SharedFileGuard
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.LibraryRepository
import com.offerpk.musicdownloader.data.MusicDatabase
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.data.SongRepository
import com.offerpk.musicdownloader.data.TrackBookmarkRepository
import com.offerpk.musicdownloader.download.DownloadEngine
import com.offerpk.musicdownloader.download.DownloadQueue
import com.offerpk.musicdownloader.download.DownloadQueueUx
import com.offerpk.musicdownloader.download.DownloadScheduleWork
import com.offerpk.musicdownloader.download.DownloadState
import com.offerpk.musicdownloader.download.PodcastDownloadManager
import com.offerpk.musicdownloader.download.PodcastSubscriptionManager
import com.offerpk.musicdownloader.download.StorageSafety
import com.offerpk.musicdownloader.download.ThumbnailCache
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.offerpk.musicdownloader.download.FacebookVideoEngine
import com.offerpk.musicdownloader.download.TikTokAudioEngine
import com.offerpk.musicdownloader.download.WifiOnlyGate
import com.offerpk.musicdownloader.download.restoreOutcomeRetains
import com.offerpk.musicdownloader.update.UpdateViewModel
import com.offerpk.musicdownloader.playback.BluetoothReceiver
import com.offerpk.musicdownloader.playback.LoudnessAnalysisManager
import com.offerpk.musicdownloader.search.SearchEngine
import com.offerpk.musicdownloader.widget.NowPlayingWidgetBridge
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MusicApp : Application(), ImageLoaderFactory {
    // v4.32 in-app language, applied before any UI.
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(
            com.offerpk.musicdownloader.data
                .AppLanguageContext.wrap(newBase),
        )
    }

    lateinit var database: MusicDatabase
        private set
    lateinit var repository: SongRepository
        private set
    lateinit var libraryRepository: LibraryRepository
        private set
    lateinit var bookmarkRepository: TrackBookmarkRepository
        private set
    lateinit var settings: SettingsStore
        private set
    lateinit var downloadEngine: DownloadEngine
        private set
    lateinit var facebookVideoEngine: FacebookVideoEngine
        private set
    lateinit var tiktokAudioEngine: TikTokAudioEngine
        private set
    lateinit var searchEngine: SearchEngine
        private set

    /**
     * Background loudness measurement (v2.72). App-scoped so it
     * keeps working with the screen off; it does nothing at all
     * while normalisation is off.
     */
    lateinit var loudnessAnalysis: LoudnessAnalysisManager
        private set

    /** Background Auto-DJ tempo scan (v3.60); runs only when
     * the user asks from the Auto-DJ screen. */
    lateinit var autoDjAnalysis: com.offerpk.musicdownloader
        .playback.AutoDjAnalysisManager
        private set

    /** Played-artist run per category (v3.73, phone-only). */
    lateinit var autoDjHistory: com.offerpk.musicdownloader
        .playback.AutoDjHistoryStore
        private set

    private val bluetoothReceiver = BluetoothReceiver()

    override fun onCreate() {
        super.onCreate()
        // StrictMode (v3.90): debuggable builds only,
        // log-only — main-thread disk/network surfaces
        // in development, shipped APK unaffected.
        if (applicationInfo.flags and
            android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        ) {
            android.os.StrictMode.setThreadPolicy(
                android.os.StrictMode.ThreadPolicy.Builder()
                    .detectDiskReads().detectDiskWrites()
                    .detectNetwork().penaltyLog().build(),
            )
            android.os.StrictMode.setVmPolicy(
                android.os.StrictMode.VmPolicy.Builder()
                    .detectLeakedClosableObjects()
                    .penaltyLog().build(),
            )
        }
        // A fresh process has no live playback session yet, so a
        // Now Playing widget face left over from a previous
        // process is stale: clear it to the empty state. A
        // session that starts next publishes its real state.
        runCatching { NowPlayingWidgetBridge.clearStaleOnProcessStart(this) }
        database = MusicDatabase.getInstance(this)
        repository = SongRepository(database.songDao())
        libraryRepository = LibraryRepository(database.libraryDao())
        bookmarkRepository =
            TrackBookmarkRepository(database.trackBookmarkDao())
        settings = SettingsStore(this)
        // v4.31: Gemini 429 backoff survives process
        // death (timestamp only, never key/taste).
        // Hook first (v4.52 Enh 3): a future-stamped
        // deadline clamps on restore and the clamped
        // form is what persists.
        com.offerpk.musicdownloader.ai.GeminiPodcastClient
            .onRateLimitChanged = { until ->
                settings.geminiRateLimitedUntilMs = until
            }
        com.offerpk.musicdownloader.ai.GeminiPodcastClient
            .restoreRateLimit(
                settings.geminiRateLimitedUntilMs,
            )
        loudnessAnalysis = LoudnessAnalysisManager(repository, settings)
        autoDjAnalysis = com.offerpk.musicdownloader.playback
            .AutoDjAnalysisManager(repository)
        autoDjHistory = com.offerpk.musicdownloader.playback
            .AutoDjHistoryStore(this)
        downloadEngine = DownloadEngine(this, settings, repository)
        downloadEngine.init()
        // Podcast episode queue (v2.62): app-scoped and foreground-
        // service backed, so episodes keep downloading in the
        // background. Init also re-queues an episode a process
        // death interrupted; it restarts (partial resumed) once the
        // engine is ready, Wi-Fi gate respected, without the user
        // having to open the Podcast tab.
        PodcastDownloadManager.init(this, downloadEngine)
        facebookVideoEngine =
            FacebookVideoEngine(this, downloadEngine, repository)
        tiktokAudioEngine =
            TikTokAudioEngine(this, downloadEngine, repository)
        searchEngine = SearchEngine(this)
        // Podcast subscriptions (v2.84): saved channels/playlists
        // plus the ~12-hour background check (WorkManager; the
        // phone picks the exact moment — no live push is claimed).
        PodcastSubscriptionManager.init(
            this, searchEngine, downloadEngine,
        )
        // Cap-held boot promotion (v3.85): episodes the auto
        // cap held in a previous process promote now if a
        // slot is free, instead of waiting for the next
        // download to finish or the next subscription check.
        // Safe at boot: subscriptions and episodes are both
        // loaded above, promotion re-checks each show's auto
        // toggle / Wi-Fi rule and every global gate, stale
        // markers clear instead of queueing, and queueing
        // before the engine is ready only parks the episode
        // in the podcast queue until it is.
        runCatching {
            PodcastSubscriptionManager.promoteCapHeld()
        }
        // Sweep only week-old partials (plus week-old quarantined
        // corrupt files and day-old orphan auto-sort/trim temps)
        // from every download folder, category subfolders and the
        // Ringtones clip folder (trim temps land there) included.
        // A fresher .part is kept on purpose:
        // restorePendingDownloads re-enqueues the interrupted job
        // and yt-dlp --continue resumes it instead of restarting
        // from zero. Finished songs/videos/clips never match.
        DownloadQueue.cleanStalePartFiles(
            listOf(
                downloadEngine.musicDir,
                facebookVideoEngine.videoDir,
                facebookVideoEngine.audioDir,
                tiktokAudioEngine.musicDir,
                File(
                    getExternalFilesDir(
                        android.os.Environment.DIRECTORY_MUSIC,
                    ),
                    "Ringtones",
                ),
            ) + ContentCategory.entries.flatMap { category ->
                listOf(
                    File(downloadEngine.musicDir, category.folder),
                    File(facebookVideoEngine.videoDir, category.folder),
                    File(facebookVideoEngine.audioDir, category.folder),
                    File(tiktokAudioEngine.musicDir, category.folder),
                )
            },
        )
        // Cache limit: trim app cache back to the cap, oldest
        // first, off the main thread. Cache roots only — library
        // audio/video is never a cache file and never touched.
        // Then sweep orphan thumbnails: covers no library row
        // references any more, only once they are past the grace
        // period. The referenced set is read fresh here; if that
        // read fails the sweep is skipped entirely — cleanup
        // never runs against an unknown referenced set.
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            // v4.32 AI tag backfill: rows whose AI entry
            // still exists gain the durable column.
            // Idempotent, set-true only, exact
            // videoId+category; failure never blocks
            // app opening.
            runCatching {
                val entries = com.offerpk.musicdownloader
                    .ai.AiSongsStore(this@MusicApp)
                    .load().entries
                repository.markAiDownloads(
                    com.offerpk.musicdownloader.ai
                        .AiTagPolicy.taggedKeys(entries),
                )
            }
            // Move-journal boot prune (v3.85): old batches
            // leave the journal file itself, not just the
            // in-memory view. Persists only when pruning
            // changed something; a corrupt journal is never
            // overwritten. Entries only — no audio, no rows.
            runCatching {
                com.offerpk.musicdownloader.data
                    .MoveJournalStore(this@MusicApp)
                    .pruneOnBoot()
            }
            // Snapshot metadata cleanup (v3.86): only
            // completed/acknowledged snapshots older than
            // 7 days; in-progress/corrupt never age-delete.
            runCatching {
                settings.restoreJournalStore
                    .cleanupOldSnapshots()
            }
            // Pending public publishes (R1): one bounded
            // retry pass; success/missing clears only the
            // entry, nothing is ever deleted. Boot guard
            // (v3.89): while a move/restore snapshot is
            // IN_PROGRESS, skip this boot — re-publishing
            // into the old category folder could resurrect
            // a public copy in the wrong section. Entries
            // stay parked for the next boot.
            runCatching {
                if (!settings.restoreJournalStore
                        .anySnapshotInProgress()
                ) {
                    com.offerpk.musicdownloader.download
                        .PendingPublish
                        .reconcileOnce(this@MusicApp)
                }
            }
            // Shared playlist M3U cache (v3.89): titles +
            // paths, gone after 24 hours. Cache folder
            // only; audio never matches.
            runCatching {
                com.offerpk.musicdownloader.data
                    .PlaylistShareCacheCleanup
                    .clean(cacheDir, System.currentTimeMillis())
            }
            runCatching {
                StorageSafety.trimCache(
                    listOfNotNull(cacheDir, externalCacheDir),
                )
            }
            runCatching {
                // v3.27: trashed rows included — their covers
                // are still referenced and restorable, never
                // orphans for the automatic sweep.
                val referenced = SharedFileGuard.referencedCoverPaths(
                    repository.getAllSongsIncludingTrashedOnce(),
                )
                ThumbnailCache.cleanOrphans(
                    listOf(downloadEngine.musicDir),
                    referenced,
                )
            }
        }
        DownloadQueue.maxConcurrent = settings.maxConcurrentDownloads
        DownloadQueue.autoRetry = settings.autoRetryDownloads
        // Failed links survive process death (v2.95): restore
        // them into queue history so they stay retryable.
        DownloadQueue.initPersistence(settings)
        // Keep the auto-backup schedule matching Settings (also
        // re-arms it after an app update). A scheduling failure must
        // never stop the app opening; manual backup still works.
        runCatching { AutoBackupScheduler.sync(this) }
        // Download scheduler (v2.74): re-arm the window wake-up
        // after reboot/update; held jobs restore below through
        // their gates, category unchanged.
        runCatching { DownloadScheduleWork.sync(this) }
        // AI daily songs (v3.63): periodic work plus a due-check
        // on app open; guards inside decide if anything runs.
        runCatching {
            com.offerpk.musicdownloader.ai.AiDailySongsWork.sync(this)
        }
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            // Daily trigger (v3.71): wait for the engine
            // to actually be ready (bounded), instead of a
            // fixed 5s guess that recorded engine_not_ready
            // and skipped the day until the next open. If
            // the engine never readies, the periodic worker
            // and the next app open re-check; status stays
            // truthful either way.
            val ready = kotlinx.coroutines.withTimeoutOrNull(
                90_000L,
            ) {
                downloadEngine.engineReady.first { it }
                true
            } ?: false
            if (ready) {
                runCatching {
                    com.offerpk.musicdownloader.ai
                        .AiDailySongsManager
                        .runIfDue(this@MusicApp)
                }
            }
        }
        restorePendingDownloads()
        registerBluetoothReceiver()
        // Measure any not-yet-measured downloads in the
        // background (no-op while normalisation is off).
        loudnessAnalysis.requestScan()
    }

    /**
     * Artwork cache limits (v2.42): remote thumbnails (search /
     * discover) get a bounded Coil disk + memory cache instead
     * of Coil's defaults, so cover art can never quietly grow
     * past its slice of the overall cache cap. The directory is
     * Coil's own default (`image_cache`), so existing cached
     * artwork is reused, not orphaned. Local song covers are
     * files in the music folder and are not part of this cache.
     */
    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(
                        ThumbnailCache.ARTWORK_MEMORY_CACHE_PERCENT,
                    )
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(cacheDir, "image_cache"))
                    .maxSizeBytes(
                        ThumbnailCache.ARTWORK_DISK_CACHE_LIMIT_BYTES,
                    )
                    .build()
            }
            .build()

    /**
     * Dynamic receiver (the app process must be alive — open the app once
     * after install; it then stays cached). A manifest receiver cannot
     * receive this broadcast on modern Android.
     */
    /**
     * Queue persistence: active/queued and Wi-Fi-waiting jobs are mirrored to prefs;
     * after process death they are re-enqueued on next launch once
     * the engine is ready (foreground-service rules prevent silent
     * background resume, so this runs when the app opens).
     */
    private fun restorePendingDownloads() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val saved = settings.pendingDownloads
        // v3.37: saved jobs not yet re-submitted. The mirror
        // collector below starts at once (it used to wait for
        // engineReady inside the restore coroutine, so when
        // engine init failed, jobs queued in this process were
        // never mirrored and a process death lost them); until
        // restore submits these, every mirror write merges
        // them in so the empty first emission cannot erase
        // them from prefs.
        val savedJobs = DownloadQueueUx.decodePending(saved)
        val notYetRestored =
            java.util.concurrent.atomic.AtomicReference(savedJobs)
        // Mirror truth (v4.44/v4.45): active/queued/
        // backoff snapshots plus each engine's waiting
        // job, exact identity from the job itself.
        fun currentMirrorJobs(
            snapshots: List<DownloadQueue.Snapshot> =
                DownloadQueue.snapshots.value,
            engineState: DownloadState =
                downloadEngine.state.value,
            tiktokState: DownloadState =
                tiktokAudioEngine.state.value,
            facebookState: DownloadState =
                facebookVideoEngine.state.value,
        ): List<DownloadQueueUx.PendingJob> {
            val pending = snapshots
                .filter {
                    it.status ==
                        DownloadQueue.JobStatus.ACTIVE ||
                        it.status ==
                            DownloadQueue.JobStatus.QUEUED
                }
                .map {
                    DownloadQueueUx.PendingJob(
                        it.owner, it.url, it.category,
                        it.options,
                        it.gateOverride,
                        it.gateOverrideAtMs,
                        wifiOnly = it.wifiOnly,
                        aiOrigin = it.aiOrigin,
                        manualAsk = it.manualAsk,
                        // v4.45: backoff fire time +
                        // spent count ride the mirror,
                        // so death during backoff
                        // re-arms the same timer and
                        // the cap stays 3 in total.
                        retryAtMs = it.retryAtMs,
                        retryCount = it.retryCount,
                        // v4.57: known title rides the
                        // mirror; identity ignores it.
                        heldLabel = it.heldLabel,
                    )
                }
            fun waitingJob(
                owner: String,
                state: DownloadState,
            ): DownloadQueueUx.PendingJob? =
                com.offerpk.musicdownloader.download
                    .WaitingJobs.jobFor(owner, state)
                    ?.toPendingJob()
            return pending + listOfNotNull(
                waitingJob("youtube", engineState),
                waitingJob("tiktok", tiktokState),
                waitingJob("facebook", facebookState),
            )
        }
        // Prune retained restore jobs (v4.39) once the
        // same pair is visible queued/waiting.
        fun pruneRetained(
            current: List<DownloadQueueUx.PendingJob>,
        ) {
            val retainedNow = notYetRestored.get()
            if (retainedNow.isEmpty()) return
            val stillRetained = retainedNow.filter { job ->
                current.none { live ->
                    live.owner == job.owner &&
                        live.url == job.url &&
                        live.category == job.category &&
                        live.options == job.options
                }
            }
            if (stillRetained.size != retainedNow.size) {
                notYetRestored.set(stillRetained)
            }
        }
        // Immediate mirror write (v4.45): a backoff
        // timer firing or a failed-history restore
        // changes what the mirror must hold even when
        // no flow emits a new list.
        fun writeMirrorNow() {
            val current = currentMirrorJobs()
            pruneRetained(current)
            settings.pendingDownloads =
                DownloadQueueUx.mergePendingMirror(
                    notYetRestored.get(), current,
                )
            runCatching {
                DownloadScheduleWork.sync(this@MusicApp)
            }
        }
        scope.launch {
            downloadEngine.engineReady.first { it }
            // Format lives in DownloadQueueUx (unit-tested): new
            // owner|CATEGORY|url lines and legacy owner|url lines
            // both restore, so an upgrade loses no queued job. A
            // Wi-Fi-waiting job restores through download(), which
            // re-applies the Wi-Fi gate or starts it on Wi-Fi.
            fun submitRestored(
                pending: DownloadQueueUx.PendingJob,
                // v4.45: future only for a backoff timer
                // restore; the queue holds it visible
                // retry-waiting until the timer fires.
                retryAtMs: Long = 0L,
            ): com.offerpk.musicdownloader.download
                .ShareDownloadOutcome {
                // v4.32: a live explicit grant (48h)
                // bypasses gates on restore with its
                // ORIGINAL timestamp; an expired grant
                // restores gated and the job is kept.
                val grant = DownloadQueueUx
                    .effectiveGateOverride(
                        pending, System.currentTimeMillis(),
                    )
                val outcome = when (pending.owner) {
                    "facebook" -> facebookVideoEngine.download(
                        pending.url, pending.category,
                        options = pending.options,
                        explicitGateOverride = grant,
                        gateOverrideAtMs =
                            pending.gateOverrideAtMs,
                        wifiOnly = pending.wifiOnly,
                        aiOrigin = pending.aiOrigin,
                        manualAsk = pending.manualAsk,
                        retryCount = pending.retryCount,
                        retryAtMs = retryAtMs,
                        heldLabel = pending.heldLabel,
                    )
                    "tiktok" -> tiktokAudioEngine.download(
                        pending.url, pending.category,
                        options = pending.options,
                        explicitGateOverride = grant,
                        gateOverrideAtMs =
                            pending.gateOverrideAtMs,
                        wifiOnly = pending.wifiOnly,
                        aiOrigin = pending.aiOrigin,
                        manualAsk = pending.manualAsk,
                        retryCount = pending.retryCount,
                        retryAtMs = retryAtMs,
                        heldLabel = pending.heldLabel,
                    )
                    // Instagram/web links ride the youtube
                    // owner (v2.97 Wi-Fi hold): route them back
                    // to the shared-audio path, which re-applies
                    // the Wi-Fi gate or starts on Wi-Fi.
                    else -> if (
                        WifiOnlyGate.isSharedAudioUrl(pending.url)
                    ) {
                        downloadEngine.downloadSharedAudio(
                            pending.url,
                            WifiOnlyGate.sharedSourceLabel(
                                pending.url,
                            ),
                            pending.category,
                            options = pending.options,
                            explicitGateOverride = grant,
                            gateOverrideAtMs =
                                pending.gateOverrideAtMs,
                            wifiOnly = pending.wifiOnly,
                            aiOrigin = pending.aiOrigin,
                            manualAsk = pending.manualAsk,
                            retryCount = pending.retryCount,
                            retryAtMs = retryAtMs,
                            heldLabel = pending.heldLabel,
                        )
                    } else {
                        downloadEngine.download(
                            pending.url,
                            category = pending.category,
                            options = pending.options,
                            explicitGateOverride = grant,
                            gateOverrideAtMs =
                                pending.gateOverrideAtMs,
                            wifiOnly = pending.wifiOnly,
                            // v4.43: identity restored
                            // exactly; restore mints
                            // no manual ask.
                            aiOrigin = pending.aiOrigin,
                            manualAsk = pending.manualAsk,
                            retryCount = pending.retryCount,
                            retryAtMs = retryAtMs,
                            heldLabel = pending.heldLabel,
                        )
                    }
                }
                // v4.33: ALREADY_QUEUED means this exact
                // pair is already live; saving it back to
                // the held store would resurrect the ask
                // after the user cancels the live copy.
                return outcome
            }
            // Per-job isolation (v4.39): one saved job
            // throwing must not strand every job behind
            // it, and a job that only reached
            // CHECKING_DUPLICATE / NOT_STARTED (or threw)
            // stays in notYetRestored — its mirror line
            // survives process death — until it is
            // visible queued/waiting and the mirror
            // collector prunes the retained copy.
            val retained = mutableListOf<
                DownloadQueueUx.PendingJob>()
            // v4.45 Core 3: a saved auto-retry backoff
            // restores as its timer (auto-retry on), as
            // failed history only (off — never starts
            // by itself), or submits now (elapsed /
            // live grant) with the spent count carried.
            fun restoreAsFailedHistory(
                job: DownloadQueueUx.PendingJob,
            ) {
                runCatching {
                    DownloadQueue.restoreRetryAsFailed(
                        job,
                        getString(
                            com.offerpk.musicdownloader.R
                                .string.err_download_generic,
                        ),
                    )
                }
            }
            for (job in savedJobs) {
                val action = DownloadQueueUx
                    .retryRestoreAction(
                        job,
                        System.currentTimeMillis(),
                        settings.autoRetryDownloads,
                        hasLiveGrant = DownloadQueueUx
                            .effectiveGateOverride(
                                job,
                                System.currentTimeMillis(),
                            ),
                    )
                when (action) {
                    DownloadQueueUx.RetryRestoreAction
                        .TIMER -> {
                        // Queue retry-waiting owns the
                        // timer now (visible, cancellable);
                        // mirror re-writes its line.
                        val outcome = try {
                            submitRestored(
                                job,
                                retryAtMs = job.retryAtMs,
                            )
                        } catch (_: Exception) {
                            null
                        }
                        if (outcome == null ||
                            restoreOutcomeRetains(outcome)
                        ) {
                            retained.add(job)
                        }
                    }
                    DownloadQueueUx.RetryRestoreAction
                        .FAILED_HISTORY ->
                        restoreAsFailedHistory(job)
                    DownloadQueueUx.RetryRestoreAction
                        .SUBMIT_NOW -> {
                        val outcome = try {
                            submitRestored(job)
                        } catch (_: Exception) {
                            null
                        }
                        if (outcome == null ||
                            restoreOutcomeRetains(outcome)
                        ) {
                            retained.add(job)
                        }
                    }
                }
            }
            notYetRestored.set(retained)
            // Drop failed-history lines from the mirror
            // at once; timer lines stay retained.
            writeMirrorNow()
            // Held overflow links (v2.95): saved behind another
            // held/running job. Each link re-enters
            // through its engine's gates; one that still
            // cannot run keeps its saved line — never
            // silently dropped.
            // v4.33 one-by-one, never clear-then-submit:
            // an exception mid-restore keeps this link
            // and every link behind it saved.
            for (held in downloadEngine.heldJobs.value) {
                val action = DownloadQueueUx
                    .retryRestoreAction(
                        held,
                        System.currentTimeMillis(),
                        settings.autoRetryDownloads,
                        hasLiveGrant = DownloadQueueUx
                            .effectiveGateOverride(
                                held,
                                System.currentTimeMillis(),
                            ),
                    )
                when (action) {
                    DownloadQueueUx.RetryRestoreAction
                        .TIMER -> {
                        val outcome = try {
                            submitRestored(
                                held,
                                retryAtMs = held.retryAtMs,
                            )
                        } catch (_: Exception) {
                            null
                        }
                        if (outcome != null &&
                            DownloadQueueUx
                                .heldDrainAction(outcome) ==
                                DownloadQueueUx
                                    .HeldDrainAction
                                    .REMOVE_HELD
                        ) {
                            runCatching {
                                downloadEngine
                                    .removeHeldLink(
                                        held,
                                        spendMark = false,
                                    )
                            }
                        }
                    }
                    DownloadQueueUx.RetryRestoreAction
                        .FAILED_HISTORY -> {
                        restoreAsFailedHistory(held)
                        runCatching {
                            downloadEngine.removeHeldLink(
                                held, spendMark = false,
                            )
                        }
                    }
                    DownloadQueueUx.RetryRestoreAction
                        .SUBMIT_NOW -> {
                        val outcome = try {
                            submitRestored(held)
                        } catch (e: Exception) {
                            // v4.39 isolation: this link
                            // keeps its saved line; links
                            // behind it still get their
                            // restore chance.
                            continue
                        }
                        if (DownloadQueueUx.heldDrainAction(
                                outcome,
                            ) == DownloadQueueUx
                                .HeldDrainAction.REMOVE_HELD
                        ) {
                            runCatching {
                                downloadEngine
                                    .removeHeldLink(
                                        held,
                                        spendMark = false,
                                    )
                            }
                        }
                    }
                }
            }
        }
        scope.launch {
            // Mirror active/queued jobs AND a Wi-Fi-waiting job to
            // prefs. Combining both flows matters: a snapshots-only
            // collector would erase the waiting job's line on its
            // next emission, and clearing failed/completed history
            // (v2.49) must never touch these pending lines.
            combine(
                DownloadQueue.snapshots,
                downloadEngine.state,
                tiktokAudioEngine.state,
                facebookVideoEngine.state,
            ) { snapshots, engineState, tiktokState, facebookState ->
                val current = currentMirrorJobs(
                    snapshots, engineState,
                    tiktokState, facebookState,
                )
                pruneRetained(current)
                DownloadQueueUx.mergePendingMirror(
                    notYetRestored.get(),
                    current,
                )
            // v4.04: progress ticks re-emit snapshots many
            // times a second. Only an actual pending-list
            // change may synchronous-commit prefs and
            // re-enqueue WorkManager; identical mirrors are
            // dropped here.
            }.distinctUntilChanged().collect { encoded ->
                settings.pendingDownloads = encoded
                // Keep the scheduler wake-up matched to the jobs
                // actually held (v2.74); sync cancels it when
                // nothing is waiting.
                runCatching {
                    DownloadScheduleWork.sync(this@MusicApp)
                }
            }
        }
    }

    /**
     * Scheduler wake (v2.74), called by DownloadScheduleWorker:
     * every queue re-checks its gates. Songs keep their category,
     * podcasts stay in the podcast queue; a wake that is early
     * for any rule simply keeps the job waiting.
     */
    fun onScheduleWake() {
        downloadEngine.onScheduleWake()
        tiktokAudioEngine.onScheduleWake()
        facebookVideoEngine.onScheduleWake()
        PodcastDownloadManager.refreshEpisodeQueue()
        // v4.45: a gate-parked updater transfer wakes
        // on Wi-Fi too, scheduler on or off. After a
        // Later dismiss the park flag is cleared and
        // nothing pokes it. The shared instance is
        // the same one the activity adopts.
        if (settings.updateGateParked &&
            settings.updateDownloadId != -1L &&
            settings.updateDownloadId != 0L &&
            // v4.53 Core 2: a Later-snoozed version
            // is never poked awake.
            !settings.updateLaterSnoozed(
                settings.updateDownloadVersionCode,
                System.currentTimeMillis(),
            )
        ) {
            runCatching {
                UpdateViewModel.shared(this, settings)
                    .onGateWake()
            }
        }
    }

    /**
     * Foreground-service re-arm (v4.34): called when
     * the app returns to the foreground. If either
     * download queue still has work but Android stopped
     * the service while the app was away, bring it back
     * so the running download is protected again. Both
     * queues idle = nothing starts. Coordinator wiring:
     * MainActivity ON_RESUME calls this (one line).
     */
    fun rearmDownloadForegroundService() {
        if (!DownloadQueue.shouldRearmForeground(
                songQueueActive =
                    DownloadQueue.status.value != null,
                podcastQueueActive =
                    PodcastDownloadManager.status.value != null,
                // v4.39: updater lane alone re-arms too.
                updaterLaneActive =
                    UpdateViewModel.laneStatus.value != null,
            )
        ) {
            return
        }
        try {
            androidx.core.content.ContextCompat
                .startForegroundService(
                    this,
                    android.content.Intent(
                        this,
                        com.offerpk.musicdownloader.download
                            .DownloadService::class.java,
                    ),
                )
        } catch (_: Exception) {
            // Refused (background rules): the download
            // still runs in-process, exactly like the
            // queue's own service start fallback.
        }
    }

    private fun registerBluetoothReceiver() {
        val filter = BluetoothReceiver.intentFilter()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(bluetoothReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(bluetoothReceiver, filter)
        }
    }
}
