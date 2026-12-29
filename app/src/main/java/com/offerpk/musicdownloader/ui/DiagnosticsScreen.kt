package com.offerpk.musicdownloader.ui

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.ai.AiIndexStore
import com.offerpk.musicdownloader.ai.AiSongStatus
import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.ai.AiSongsStore
import com.offerpk.musicdownloader.ai.GeminiKeyStore
import com.offerpk.musicdownloader.ai.PodcastAiPolicy
import com.offerpk.musicdownloader.data.MusicDatabase
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.diagnostics.DiagnosticsReport
import com.offerpk.musicdownloader.diagnostics.SecretScrub
import com.offerpk.musicdownloader.diagnostics.DownloadHealth
import com.offerpk.musicdownloader.diagnostics.ErrorHistoryStore
import com.offerpk.musicdownloader.download.DownloadQueue
import com.offerpk.musicdownloader.download.PodcastQueueJobs
import com.offerpk.musicdownloader.download.PodcastSubscriptionPlanner
import com.offerpk.musicdownloader.download.StorageSafety
import com.offerpk.musicdownloader.download.YtdlpUpdatePolicy
import com.offerpk.musicdownloader.playback.CacheHealthPolicy
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.update.SignerIdentity
import com.offerpk.musicdownloader.update.UpdateChecker
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/**
 * Diagnostics (v2.45, error history v2.46): app version, storage,
 * download-queue state and the persistent download-error history
 * on one screen, with a copyable report for support. The download
 * health score (v2.89) sits on top: engine, network, storage and
 * queue checks from measured signals only — a check that is not
 * known yet is excluded, never guessed — and every deduction
 * names the next step. The report is
 * built by [DiagnosticsReport], which includes only counts, sizes,
 * versions and sanitized error text — never titles, links, file
 * paths, account details or tokens. The history itself was scrubbed
 * before storage, is capped, expires, and can be cleared here;
 * nothing else on this screen changes or deletes anything.
 */
@Composable
fun DiagnosticsScreen(
    engineReady: StateFlow<Boolean>,
    ytdlpVersion: StateFlow<String?>,
    librarySongCount: Int,
    modifier: Modifier = Modifier,
    heldSavedCount: Int = 0,
    podcastCounts: PodcastQueueJobs.Counts = PodcastQueueJobs.Counts(),
    subscriptionSummary: PodcastSubscriptionPlanner.CheckSummary =
        PodcastSubscriptionPlanner.CheckSummary(),
    /**
     * Live radio facts (v3.76), primitives only: whether a
     * station is active, its declared bitrate/codec and the
     * player error code. Station name/url/uuid/tags never
     * reach this screen. [playbackState] is the read-only
     * raw player state flow.
     */
    radioActive: Boolean = false,
    radioDeclaredBitrateKbps: Int = 0,
    radioCodec: String = "",
    radioErrorCode: Int? = null,
    playbackState: StateFlow<Int>? = null,
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val snapshots by DownloadQueue.snapshots.collectAsState()
    val errorHistory by ErrorHistoryStore.entries.collectAsState()
    val ready by engineReady.collectAsState()
    val ytdlp by ytdlpVersion.collectAsState()
    // Engine checking grace (v4.36): elapsed since this
    // screen opened, ticking once past the grace window
    // so a still-unready engine flips to the honest
    // not-ready (and the score starts counting it).
    val screenOpenedAtMs = remember {
        System.currentTimeMillis()
    }
    var graceTick by remember { mutableStateOf(0) }
    LaunchedEffect(ready) {
        if (!ready) {
            kotlinx.coroutines.delay(
                com.offerpk.musicdownloader.diagnostics
                    .DiagnosticsEnginePolicy.GRACE_MS,
            )
            graceTick++
        }
    }
    val engineState = remember(ready, graceTick) {
        com.offerpk.musicdownloader.diagnostics
            .DiagnosticsEnginePolicy.state(
                engineReady = ready,
                elapsedMs = System.currentTimeMillis() -
                    screenOpenedAtMs,
            )
    }
    val fallbackState = remember {
        kotlinx.coroutines.flow.MutableStateFlow(-1)
    }
    val playerState by (playbackState ?: fallbackState)
        .collectAsState()

    val versionName = remember {
        runCatching { UpdateChecker.installedVersionName(context) }
            .getOrDefault("")
    }
    val versionCode = remember {
        runCatching { UpdateChecker.installedVersionCode(context) }
            .getOrDefault(0L)
    }
    // Signing identity proof (v3.47): the short digest on
    // this phone next to the pinned one every published
    // build carries, so a screenshot settles whether
    // updates can install over this copy.
    val signerDigests = remember {
        runCatching { SignerIdentity.installedDigests(context) }
            .getOrDefault(emptySet())
    }
    // Last update-install outcome (v3.49): the exact system
    // reason when an install was refused, so one screenshot
    // settles why the version did or did not change.
    var refresh by rememberSaveable { mutableStateOf(0) }
    // Snapshot time captured once per refresh (v3.81), never
    // per recomposition, so Copy and Share agree.
    val generatedAtMs = remember(refresh) {
        System.currentTimeMillis()
    }
    val lastInstallResult = remember(refresh) {
        runCatching { SettingsStore(context).lastInstallResult }
            .getOrDefault("")
    }
    // Last save rescue / publish failure (R1): engine,
    // folder kind, free MB, time — never a path or title.
    val lastSaveRecord = remember(refresh) {
        runCatching { SettingsStore(context).lastSaveRecord }
            .getOrDefault("")
    }
    // Auto-backup status (v4.36): frequency/status/times
    // and folder-chosen only — the folder name, URI and
    // path are never read into state here.
    val autoBackup = remember(refresh) {
        runCatching {
            val settings = SettingsStore(context)
            DiagnosticsReport.AutoBackupLine(
                frequency = DiagnosticsReport
                    .autoBackupFrequencyCode(
                        settings.autoBackupFrequency,
                    ),
                status = DiagnosticsReport
                    .autoBackupStatusCode(
                        settings.autoBackupLastStatus,
                    ),
                folderChosen =
                settings.autoBackupFolderUri.isNotBlank(),
                lastSuccessAtMs =
                settings.autoBackupLastSuccessAt,
                lastAttemptAtMs =
                settings.autoBackupLastAttemptAt,
                prunedCount = com.offerpk.musicdownloader
                    .data.AutoBackupPlan
                    .pruneOutcomeFromStatus(
                        settings.autoBackupLastStatus,
                    )?.pruned ?: -1,
                pruneFailedCount = com.offerpk
                    .musicdownloader.data.AutoBackupPlan
                    .pruneOutcomeFromStatus(
                        settings.autoBackupLastStatus,
                    )?.failures ?: -1,
            )
        }.getOrDefault(DiagnosticsReport.AutoBackupLine())
    }

    var copied by rememberSaveable { mutableStateOf(false) }
    var shareFailed by rememberSaveable { mutableStateOf(false) }
    // AI / radio saved counts (v3.76): numbers, flags and
    // allowlist codes only, loaded off the main thread.
    var aiCounts by remember {
        mutableStateOf<DiagnosticsReport.AiCounts?>(null)
    }
    var radioSaved by remember {
        mutableStateOf<DiagnosticsReport.RadioCounts?>(null)
    }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    var summary by remember {
        mutableStateOf<StorageSafety.Summary?>(null)
    }
    var deviceFree by remember { mutableStateOf<Long?>(null) }
    var deviceTotal by remember { mutableStateOf<Long?>(null) }
    var networkState by remember {
        mutableStateOf(DownloadHealth.NetworkState.UNKNOWN)
    }
    var dbIntegrity by remember { mutableStateOf("unknown") }
    val snapshotRecovery = remember(refresh) {
        runCatching { SettingsStore(context).lastSnapshotRecovery }
            .getOrNull()
    }

    LaunchedEffect(refresh) {
        copied = false
        shareFailed = false
        confirmClear = false
        // AI + radio saved counts (v3.76): read-only loads,
        // counts/flags/codes only — no key, title, station
        // name/url/uuid/tags or cache key is ever read into
        // state here, and no network probe is made.
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val settings = SettingsStore(context)
                val aiState = AiSongsStore(context).load()
                val today = PodcastAiPolicy.today()
                val keyState = GeminiKeyStore(context)
                    .keyState()
                val ai = DiagnosticsReport.AiCounts(
                    dailyEnabled =
                        settings.aiDailySongsEnabled,
                    // v4.32 truthful state: corrupt key
                    // is unreadable, never "saved".
                    keySaved = keyState ==
                        com.offerpk.musicdownloader.ai
                            .GeminiKeyStore.KeyState.READABLE,
                    keyState = when (keyState) {
                        com.offerpk.musicdownloader.ai
                            .GeminiKeyStore.KeyState.READABLE ->
                            DiagnosticsReport.AiKeyState.SAVED
                        com.offerpk.musicdownloader.ai
                            .GeminiKeyStore.KeyState
                            .UNREADABLE ->
                            DiagnosticsReport.AiKeyState
                                .UNREADABLE
                        com.offerpk.musicdownloader.ai
                            .GeminiKeyStore.KeyState.MISSING ->
                            DiagnosticsReport.AiKeyState
                                .MISSING
                    },
                    todayCount = AiSongsPolicy.dailyCountToday(
                        aiState.entries, today,
                    ),
                    todayRemaining =
                        AiSongsPolicy.remainingToday(
                            aiState.entries, today,
                        ),
                    queued = aiState.entries.count {
                        it.status == AiSongStatus.QUEUED
                    },
                    downloaded = aiState.entries.count {
                        it.status == AiSongStatus.DOWNLOADED
                    },
                    removed = aiState.entries.count {
                        it.status == AiSongStatus.REMOVED
                    },
                    failed = aiState.entries.count {
                        it.status == AiSongStatus.FAILED
                    },
                    indexCacheEntries =
                        AiIndexStore(context).cached().size,
                    lastStatus =
                        DiagnosticsReport.aiLastStatusCode(
                            aiState.lastStatus,
                        ),
                )
                val favourites = RadioBrowser.decodeStations(
                    settings.radioFavouritesRaw,
                )
                val cache = RadioBrowser.decodeCache(
                    settings.radioCacheRaw,
                )
                val newestSavedAt = cache.maxOfOrNull {
                    it.savedAtMs
                } ?: 0L
                val radio = DiagnosticsReport.RadioCounts(
                    favourites = favourites.size,
                    cacheEntries = cache.size,
                    cacheStations = cache.sumOf {
                        it.stations.size
                    },
                    cacheAgeDays = RadioBrowser.cacheAgeDays(
                        newestSavedAt,
                        System.currentTimeMillis(),
                    )?.toInt() ?: -1,
                )
                ai to radio
            }.getOrDefault(
                DiagnosticsReport.AiCounts() to
                    DiagnosticsReport.RadioCounts(),
            )
        }
        aiCounts = loaded.first
        radioSaved = loaded.second
        networkState = probeNetworkState(context)
        withContext(Dispatchers.IO) {
            runCatching { ErrorHistoryStore.load(context) }
        }
        // DB integrity (v3.73): read-only quick_check on IO,
        // status word only — no rows, titles or paths.
        dbIntegrity = withContext(Dispatchers.IO) {
            runCatching {
                MusicDatabase.getInstance(context)
                    .openHelper.readableDatabase
                    .query("PRAGMA quick_check(1)").use { cursor ->
                        if (cursor.moveToFirst() &&
                            cursor.getString(0) == "ok"
                        ) {
                            "ok"
                        } else {
                            "problem"
                        }
                    }
            }.getOrDefault("unknown")
        }
        val scanned = withContext(Dispatchers.IO) {
            val musicRoot = context.getExternalFilesDir(
                Environment.DIRECTORY_MUSIC,
            )
            val music = File(musicRoot, "MusicDownloader")
            val videos = File(
                context.getExternalFilesDir(
                    Environment.DIRECTORY_MOVIES,
                ),
                "MusicDownloader",
            )
            // Same roots and order as the storage manager, so the
            // two screens always agree (TikTok claims its subtree
            // inside the music folder first).
            val result = StorageSafety.scan(
                listOf(
                    File(music, "TikTok") to
                        StorageSafety.Bucket.TIKTOK,
                    music to StorageSafety.Bucket.LIBRARY,
                    // App-private fallback (v3.53) + legacy
                    // internal base: rescue songs counted.
                    File(context.filesDir, "downloads") to
                        StorageSafety.Bucket.LIBRARY,
                    File(context.filesDir, "MusicDownloader") to
                        StorageSafety.Bucket.LIBRARY,
                    File(musicRoot, "Ringtones") to
                        StorageSafety.Bucket.LIBRARY,
                    videos to StorageSafety.Bucket.VIDEO,
                    context.cacheDir to StorageSafety.Bucket.CACHE,
                ) + listOfNotNull(context.externalCacheDir).map {
                    it to StorageSafety.Bucket.CACHE
                },
            )
            val stat = runCatching {
                StatFs(context.filesDir.absolutePath)
            }.getOrNull()
            Triple(
                result,
                stat?.availableBytes,
                stat?.totalBytes,
            )
        }
        summary = scanned.first
        deviceFree = scanned.second
        deviceTotal = scanned.third
    }

    val queueCounts = DiagnosticsReport.queueCounts(
        snapshots.map { it.status.name },
        heldSaved = heldSavedCount,
        podcastDownloading = podcastCounts.downloading,
        podcastQueued = podcastCounts.queued,
        podcastWaiting = podcastCounts.waiting,
        podcastFailed = podcastCounts.failed,
        subscriptionTotal = subscriptionSummary.total,
        subscriptionFailed = subscriptionSummary.failed,
        subscriptionDue = subscriptionSummary.due,
        subscriptionNever = subscriptionSummary.never,
    )
    val activeOwners = snapshots
        .filter { it.status == DownloadQueue.JobStatus.ACTIVE }
        .map { it.owner }
    // Persistent history (v2.46): scrubbed before storage, capped
    // and expiring, so it survives process death and Clear really
    // empties the list. The copyable report carries the newest few.
    val errors = DiagnosticsReport.cleanErrors(
        errorHistory.map { entry ->
            DiagnosticsReport.ErrorEntry(
                owner = entry.owner,
                message = entry.message,
                details = entry.details,
                timestampMs = entry.timestampMs,
                count = entry.count,
            )
        },
    )

    val currentSummary = summary
    // Health score from measured signals only: storage fields stay
    // null until the scan really measured them, so that check is
    // excluded (not zero) while scanning. Counts only — no titles,
    // links or paths can enter the score or the report.
    val health = DownloadHealth.evaluate(
        DownloadHealth.Input(
            // Checking excludes the engine check (v4.36):
            // no false deduction while init is running.
            engineReady = com.offerpk.musicdownloader
                .diagnostics.DiagnosticsEnginePolicy
                .healthEngineReady(engineState),
            network = networkState,
            deviceFreeBytes = if (currentSummary == null) {
                null
            } else {
                deviceFree
            },
            deviceTotalBytes = if (currentSummary == null) {
                null
            } else {
                deviceTotal
            },
            cacheBytes = currentSummary
                ?.total(StorageSafety.Bucket.CACHE)?.bytes,
            cacheLimitBytes = StorageSafety.CACHE_LIMIT_BYTES,
            leftoverCount = currentSummary?.let {
                it.total(StorageSafety.Bucket.PARTIAL).count +
                    it.total(StorageSafety.Bucket.QUARANTINE).count +
                    it.total(StorageSafety.Bucket.ORPHAN_TEMP).count
            },
            leftoverBytes = currentSummary?.let {
                it.total(StorageSafety.Bucket.PARTIAL).bytes +
                    it.total(StorageSafety.Bucket.QUARANTINE).bytes +
                    it.total(StorageSafety.Bucket.ORPHAN_TEMP).bytes
            },
            activeJobs = queueCounts.active,
            queuedJobs = queueCounts.queued,
            failedJobs = queueCounts.failed,
            recentErrorEntries = errorHistory.size,
            recentErrorOccurrences = errorHistory.sumOf {
                it.count.coerceIn(1, 999)
            },
        ),
    )
    val radioCounts = radioSaved?.copy(
        active = radioActive,
        state = DiagnosticsReport.radioPlaybackState(
            playerState ?: -1,
        ),
        declaredBitrateKbps =
            if (radioActive) radioDeclaredBitrateKbps else 0,
        codec = if (radioActive) {
            DiagnosticsReport.radioCodec(radioCodec)
        } else {
            DiagnosticsReport.RadioCodec.UNKNOWN
        },
        errorCode = if (radioActive) radioErrorCode else null,
    )
    val report = if (currentSummary == null ||
        aiCounts == null || radioCounts == null
    ) {
        null
    } else {
        DiagnosticsReport.build(
            DiagnosticsReport.Input(
                versionName = versionName,
                versionCode = versionCode,
                androidRelease = Build.VERSION.RELEASE ?: "",
                androidSdk = Build.VERSION.SDK_INT,
                engineReady = ready,
                engineChecking = engineState ==
                    com.offerpk.musicdownloader.diagnostics
                        .DiagnosticsEnginePolicy.State
                        .CHECKING,
                autoBackup = autoBackup,
                ytdlpVersion = ytdlp,
                librarySongCount = librarySongCount,
                storage = StorageSafety.Bucket.entries.map { bucket ->
                    val total = currentSummary.total(bucket)
                    DiagnosticsReport.StorageLine(
                        bucket = bucket.name.lowercase(),
                        count = total.count,
                        bytes = total.bytes,
                    )
                },
                deviceFreeBytes = deviceFree,
                deviceTotalBytes = deviceTotal,
                queue = queueCounts,
                activeOwners = activeOwners,
                errors = errors,
                health = health,
                saveRecord = lastSaveRecord.ifBlank { null },
                cacheBytes = currentSummary
                    .total(StorageSafety.Bucket.CACHE).bytes,
                cacheLimitBytes = StorageSafety.CACHE_LIMIT_BYTES,
                dbIntegrity = dbIntegrity,
                snapshotRecoveryCode = snapshotRecovery?.first,
                snapshotRecoveryAtMs = snapshotRecovery?.second ?: 0L,
                ai = aiCounts,
                radio = radioCounts,
                generatedAtMs = generatedAtMs,
                generatedZoneId =
                    java.util.TimeZone.getDefault().id,
            ),
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.diagnostics_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = stringResource(R.string.diagnostics_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        DiagnosticsCard(
            title = stringResource(R.string.dl_health_title),
        ) {
            val percent = health.percent
            if (percent == null) {
                Text(stringResource(R.string.dl_health_checking))
            } else {
                Text(
                    text = stringResource(
                        R.string.dl_health_score,
                        percent,
                        health.earned,
                        health.maxKnown,
                        health.knownChecks,
                        health.totalChecks,
                    ),
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(
                    text = healthGradeText(health.grade),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Text(
                text = stringResource(R.string.dl_health_basis),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            health.sections.forEach { section ->
                val name = healthSectionText(section.section)
                val score = section.score
                Text(
                    if (score == null) {
                        stringResource(
                            R.string.dl_health_section_unknown,
                            name,
                        )
                    } else {
                        stringResource(
                            R.string.dl_health_section_score,
                            name,
                            score,
                            section.max,
                        )
                    },
                )
            }
            if (health.issues.isEmpty()) {
                if (health.knownChecks == health.totalChecks) {
                    Text(stringResource(R.string.dl_health_no_issues))
                }
            } else {
                health.issues.forEach { issue ->
                    Text(
                        text = healthIssueText(issue),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }

        DiagnosticsCard(title = stringResource(R.string.diagnostics_app)) {
            Text(
                stringResource(
                    R.string.diagnostics_version,
                    versionName,
                    versionCode,
                ),
            )
            Text(
                stringResource(
                    R.string.diagnostics_android,
                    Build.VERSION.RELEASE ?: "",
                    Build.VERSION.SDK_INT,
                ),
            )
            Text(
                stringResource(
                    when (engineState) {
                        com.offerpk.musicdownloader
                            .diagnostics
                            .DiagnosticsEnginePolicy
                            .State.READY ->
                            R.string.diagnostics_engine_ready
                        com.offerpk.musicdownloader
                            .diagnostics
                            .DiagnosticsEnginePolicy
                            .State.CHECKING ->
                            R.string
                                .diagnostics_engine_checking
                        com.offerpk.musicdownloader
                            .diagnostics
                            .DiagnosticsEnginePolicy
                            .State.NOT_READY ->
                            R.string
                                .diagnostics_engine_not_ready
                    },
                ),
            )
            // Auto-backup status line (v4.36): frequency,
            // outcome and last success — never a folder
            // name, URI or path.
            Text(
                text = stringResource(
                    R.string.diagnostics_auto_backup_line,
                    stringResource(
                        when (autoBackup.frequency) {
                            DiagnosticsReport
                                .AutoBackupFrequencyCode
                                .DAILY ->
                                R.string.auto_backup_daily
                            DiagnosticsReport
                                .AutoBackupFrequencyCode
                                .WEEKLY ->
                                R.string.auto_backup_weekly
                            DiagnosticsReport
                                .AutoBackupFrequencyCode
                                .OFF -> R.string.auto_backup_off
                        },
                    ),
                    stringResource(
                        when (autoBackup.status) {
                            DiagnosticsReport
                                .AutoBackupStatusCode
                                .SUCCESS ->
                                R.string
                                    .auto_backup_status_success
                            DiagnosticsReport
                                .AutoBackupStatusCode
                                .FAILED ->
                                R.string
                                    .auto_backup_status_failed
                            DiagnosticsReport
                                .AutoBackupStatusCode
                                .PERMISSION_LOST ->
                                R.string
                                    .auto_backup_permission_lost
                            DiagnosticsReport
                                .AutoBackupStatusCode
                                .NEVER ->
                                R.string
                                    .auto_backup_last_never
                        },
                    ),
                    if (autoBackup.lastSuccessAtMs > 0L) {
                        stringResource(
                            R.string.auto_backup_last_at,
                            DiagnosticsReport.formatErrorTime(
                                autoBackup.lastSuccessAtMs,
                            ),
                        )
                    } else {
                        stringResource(
                            R.string.auto_backup_last_never,
                        )
                    },
                ),
            )
            // Version always shown (v3.48): unknown or stale
            // is said plainly, never silently omitted — a
            // stale extractor is the first thing to check
            // when downloads fail while preview plays.
            val safeYtdlp =
                DiagnosticsReport.safeVersion(ytdlp)
            if (safeYtdlp != null) {
                Text(
                    stringResource(
                        R.string.diagnostics_ytdlp, safeYtdlp,
                    ),
                )
                if (YtdlpUpdatePolicy.isVersionStale(
                        safeYtdlp,
                        System.currentTimeMillis(),
                    )
                ) {
                    Text(
                        stringResource(
                            R.string.diagnostics_ytdlp_stale,
                        ),
                    )
                }
            } else {
                Text(
                    stringResource(
                        R.string.diagnostics_ytdlp_unknown,
                    ),
                )
            }
            Text(
                stringResource(
                    if (SignerIdentity.matchesPinned(signerDigests)) {
                        R.string.diagnostics_signer_match
                    } else {
                        R.string.diagnostics_signer_mismatch
                    },
                    SignerIdentity.short(
                        signerDigests.firstOrNull(),
                    ).ifEmpty { "?" },
                    SignerIdentity.short(
                        SignerIdentity.PINNED_CERT_SHA256,
                    ),
                ),
            )
            if (lastInstallResult.isNotBlank()) {
                Text(
                    stringResource(
                        R.string.diagnostics_last_install,
                        SecretScrub.scrub(lastInstallResult),
                    ),
                )
            }
            if (lastSaveRecord.isNotBlank()) {
                Text(
                    stringResource(
                        R.string.diagnostics_last_save,
                        SecretScrub.scrub(lastSaveRecord),
                    ),
                )
            }
            Text(
                stringResource(
                    R.string.diagnostics_library_songs,
                    librarySongCount,
                ),
            )
            // Chief's screenshot (v3.47): no storage option
            // in App permissions is correct on Android 10+ —
            // say so here instead of leaving him to guess.
            Text(
                stringResource(
                    R.string.diagnostics_storage_permission,
                ),
            )
        }

        DiagnosticsCard(
            title = stringResource(R.string.storage_title),
        ) {
            if (currentSummary == null) {
                Text(stringResource(R.string.storage_scanning))
            } else {
                fun mb(bytes: Long): String =
                    DiagnosticsReport.formatBytes(bytes)
                Text(
                    stringResource(
                        R.string.storage_breakdown,
                        mb(
                            currentSummary
                                .total(StorageSafety.Bucket.LIBRARY).bytes,
                        ),
                        mb(
                            currentSummary
                                .total(StorageSafety.Bucket.TIKTOK).bytes,
                        ),
                        mb(
                            currentSummary
                                .total(StorageSafety.Bucket.VIDEO).bytes,
                        ),
                        mb(
                            currentSummary
                                .total(StorageSafety.Bucket.CACHE).bytes,
                        ),
                    ),
                )
                // Read-only cache health (v3.72): size against
                // the existing limit. Diagnostic only — this
                // line deletes nothing and plans no eviction.
                val cacheHealth = CacheHealthPolicy.health(
                    currentSummary
                        .total(StorageSafety.Bucket.CACHE).bytes,
                    StorageSafety.CACHE_LIMIT_BYTES,
                )
                val cachePercent = cacheHealth.percentOfLimit
                Text(
                    if (cachePercent == null) {
                        stringResource(
                            R.string.diagnostics_cache_unknown,
                            mb(cacheHealth.cacheBytes),
                        )
                    } else {
                        stringResource(
                            R.string.diagnostics_cache_health,
                            mb(cacheHealth.cacheBytes),
                            mb(cacheHealth.limitBytes),
                            cachePercent,
                        )
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(
                        when (dbIntegrity) {
                            "ok" -> R.string.diagnostics_db_ok
                            "problem" ->
                                R.string.diagnostics_db_problem
                            else -> R.string.diagnostics_db_unknown
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val partial =
                    currentSummary.total(StorageSafety.Bucket.PARTIAL)
                val quarantined =
                    currentSummary.total(StorageSafety.Bucket.QUARANTINE)
                val temps =
                    currentSummary.total(StorageSafety.Bucket.ORPHAN_TEMP)
                Text(
                    stringResource(
                        R.string.storage_leftovers,
                        partial.count,
                        mb(partial.bytes),
                        quarantined.count,
                        mb(quarantined.bytes),
                        temps.count,
                        mb(temps.bytes),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (deviceFree != null && deviceTotal != null) {
                    Text(
                        stringResource(
                            R.string.diagnostics_device_free,
                            mb(deviceFree ?: 0L),
                            mb(deviceTotal ?: 0L),
                        ),
                    )
                }
            }
        }

        DiagnosticsCard(
            title = stringResource(R.string.diagnostics_queue),
        ) {
            Text(
                stringResource(
                    R.string.diagnostics_queue_counts,
                    queueCounts.active,
                    queueCounts.queued,
                    queueCounts.done,
                    queueCounts.failed,
                    queueCounts.cancelled,
                    queueCounts.heldSaved,
                ),
            )
            if (podcastCounts.total > 0) {
                Text(
                    stringResource(
                        R.string.diagnostics_podcast_queue_counts,
                        queueCounts.podcastDownloading,
                        queueCounts.podcastQueued,
                        queueCounts.podcastWaiting,
                        queueCounts.podcastFailed,
                    ),
                )
            }
            if (subscriptionSummary.total > 0) {
                Text(
                    stringResource(
                        R.string.diagnostics_subs_counts,
                        queueCounts.subscriptionTotal,
                        queueCounts.subscriptionFailed,
                        queueCounts.subscriptionDue,
                        queueCounts.subscriptionNever,
                    ),
                )
            }
            val owners = activeOwners
                .map { DiagnosticsReport.safeOwner(it) }
                .distinct()
            Text(
                stringResource(
                    R.string.diagnostics_active_engines,
                    if (owners.isEmpty()) {
                        stringResource(R.string.diagnostics_none)
                    } else {
                        owners.joinToString(", ")
                    },
                ),
            )
        }

        DiagnosticsCard(
            title = stringResource(R.string.diagnostics_ai_title),
        ) {
            val ai = aiCounts
            if (ai == null) {
                Text(stringResource(R.string.diagnostics_loading))
            } else {
                Text(
                    stringResource(
                        R.string.diagnostics_ai_daily,
                        stringResource(
                            if (ai.dailyEnabled) {
                                R.string.ai_home_on
                            } else {
                                R.string.ai_home_off
                            },
                        ),
                        stringResource(
                            when (ai.keyState) {
                                DiagnosticsReport.AiKeyState
                                    .SAVED ->
                                    R.string.ai_home_key_saved
                                DiagnosticsReport.AiKeyState
                                    .UNREADABLE ->
                                    R.string
                                        .diagnostics_key_unreadable
                                DiagnosticsReport.AiKeyState
                                    .MISSING ->
                                    R.string.ai_home_key_none
                            },
                        ),
                        ai.todayCount,
                        ai.todayRemaining,
                    ),
                )
                Text(
                    stringResource(
                        R.string.diagnostics_ai_entries,
                        ai.queued,
                        ai.downloaded,
                        ai.removed,
                        ai.failed,
                        ai.indexCacheEntries,
                    ),
                )
                Text(
                    stringResource(
                        R.string.diagnostics_ai_last_status,
                        ai.lastStatus.name.lowercase(),
                    ),
                )
            }
        }

        DiagnosticsCard(
            title = stringResource(
                R.string.diagnostics_radio_title,
            ),
        ) {
            val radio = radioCounts
            if (radio == null) {
                Text(stringResource(R.string.diagnostics_loading))
            } else {
                Text(
                    stringResource(
                        R.string.diagnostics_radio_live,
                        stringResource(
                            if (radio.active) {
                                R.string.diagnostics_radio_active
                            } else {
                                R.string.diagnostics_radio_inactive
                            },
                        ),
                        radio.state.name.lowercase(),
                        radio.declaredBitrateKbps
                            .coerceIn(0, 1024),
                        radio.codec.name,
                        radio.errorCode?.toString()
                            ?: stringResource(
                                R.string.diagnostics_none,
                            ),
                    ),
                )
                Text(
                    if (radio.cacheAgeDays >= 0) {
                        stringResource(
                            R.string.diagnostics_radio_saved,
                            radio.favourites,
                            radio.cacheEntries,
                            radio.cacheStations,
                            radio.cacheAgeDays,
                        )
                    } else {
                        stringResource(
                            R.string
                                .diagnostics_radio_saved_unknown_age,
                            radio.favourites,
                            radio.cacheEntries,
                            radio.cacheStations,
                        )
                    },
                )
            }
        }

        DiagnosticsCard(
            title = stringResource(R.string.diagnostics_last_errors),
        ) {
            Text(
                text = stringResource(
                    R.string.diagnostics_history_note,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (errorHistory.isEmpty()) {
                Text(stringResource(R.string.diagnostics_no_errors))
            } else {
                errorHistory.forEach { entry ->
                    Text(
                        text = "[${entry.owner}] ${entry.message}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    entry.details?.let { details ->
                        Text(
                            text = details,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                    val time = DiagnosticsReport.formatErrorTime(
                        entry.timestampMs,
                    )
                    Text(
                        text = if (entry.count > 1) {
                            stringResource(
                                R.string.diagnostics_error_meta_count,
                                time,
                                entry.count,
                            )
                        } else {
                            stringResource(
                                R.string.diagnostics_error_meta,
                                time,
                            )
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
                // Two taps to clear, so a stray touch cannot wipe
                // the history a support report still needs.
                OutlinedButton(
                    onClick = {
                        if (confirmClear) {
                            ErrorHistoryStore.clear(context)
                            confirmClear = false
                            copied = false
                        } else {
                            confirmClear = true
                        }
                    },
                ) {
                    Text(
                        stringResource(
                            if (confirmClear) {
                                R.string.diagnostics_clear_confirm
                            } else {
                                R.string.diagnostics_clear_history
                            },
                        ),
                    )
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = {
                    report?.let {
                        clipboardManager.setText(AnnotatedString(it))
                        copied = true
                        shareFailed = false
                    }
                },
                enabled = report != null,
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.diagnostics_copy))
            }
            OutlinedButton(
                onClick = {
                    // Same sanitized text as Copy (v3.73):
                    // one report string, text only, no file.
                    report?.let { text ->
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, text)
                            putExtra(
                                Intent.EXTRA_SUBJECT,
                                context.getString(
                                    R.string
                                        .diagnostics_share_subject,
                                ),
                            )
                        }
                        runCatching {
                            context.startActivity(
                                Intent.createChooser(
                                    send,
                                    context.getString(
                                        R.string.diagnostics_share,
                                    ),
                                ),
                            )
                        }.onFailure {
                            shareFailed = true
                            copied = false
                            Toast.makeText(
                                context,
                                R.string.diagnostics_share_failed,
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                    }
                },
                enabled = report != null,
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.diagnostics_share))
            }
        }
        OutlinedButton(
            onClick = { refresh++ },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.diagnostics_refresh))
        }
        // Always-present polite status node (v3.76): copy
        // success and share failure are announced to
        // TalkBack, not only shown / toasted.
        Text(
            text = when {
                copied -> stringResource(
                    R.string.diagnostics_copied,
                )
                shareFailed -> stringResource(
                    R.string.diagnostics_share_failed,
                )
                else -> ""
            },
            style = MaterialTheme.typography.bodyMedium,
            color = if (shareFailed) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.primary
            },
            modifier = Modifier.semantics {
                liveRegion = LiveRegionMode.Polite
            },
        )
    }
}

/**
 * Current network state from Android itself (ACCESS_NETWORK_STATE
 * is already declared): no active network = offline, internet
 * without validation = limited (captive portal / no real route),
 * validated but metered = mobile data, validated unmetered =
 * Wi-Fi-like. Any probe failure is UNKNOWN, which the score
 * excludes instead of guessing.
 */
private fun probeNetworkState(
    context: Context,
): DownloadHealth.NetworkState = try {
    val manager = context.getSystemService(
        ConnectivityManager::class.java,
    )
    val network = manager?.activeNetwork
    when {
        manager == null -> DownloadHealth.NetworkState.UNKNOWN
        network == null -> DownloadHealth.NetworkState.OFFLINE
        else -> {
            val caps = manager.getNetworkCapabilities(network)
            when {
                caps == null -> DownloadHealth.NetworkState.UNKNOWN
                !caps.hasCapability(
                    NetworkCapabilities.NET_CAPABILITY_INTERNET,
                ) -> DownloadHealth.NetworkState.OFFLINE
                !caps.hasCapability(
                    NetworkCapabilities.NET_CAPABILITY_VALIDATED,
                ) -> DownloadHealth.NetworkState.LIMITED
                !caps.hasCapability(
                    NetworkCapabilities.NET_CAPABILITY_NOT_METERED,
                ) -> DownloadHealth.NetworkState.METERED
                else -> DownloadHealth.NetworkState.UNMETERED
            }
        }
    }
} catch (_: Exception) {
    DownloadHealth.NetworkState.UNKNOWN
}

@Composable
private fun healthGradeText(grade: DownloadHealth.Grade): String =
    stringResource(
        when (grade) {
            DownloadHealth.Grade.EXCELLENT ->
                R.string.dl_health_grade_excellent
            DownloadHealth.Grade.GOOD -> R.string.dl_health_grade_good
            DownloadHealth.Grade.FAIR -> R.string.dl_health_grade_fair
            DownloadHealth.Grade.POOR -> R.string.dl_health_grade_poor
            DownloadHealth.Grade.CRITICAL ->
                R.string.dl_health_grade_critical
            DownloadHealth.Grade.UNKNOWN ->
                R.string.dl_health_grade_unknown
        },
    )

@Composable
private fun healthSectionText(
    section: DownloadHealth.Section,
): String = stringResource(
    when (section) {
        DownloadHealth.Section.ENGINE -> R.string.dl_health_section_engine
        DownloadHealth.Section.NETWORK ->
            R.string.dl_health_section_network
        DownloadHealth.Section.STORAGE ->
            R.string.dl_health_section_storage
        DownloadHealth.Section.QUEUE -> R.string.dl_health_section_queue
    },
)

/** Problem + next step for one deduction, EN / Roman Urdu. */
@Composable
private fun healthIssueText(issue: DownloadHealth.Issue): String {
    val bytes = DiagnosticsReport.formatBytes(issue.detailBytes)
    return when (issue.code) {
        DownloadHealth.IssueCode.ENGINE_NOT_READY ->
            stringResource(R.string.dl_health_issue_engine_not_ready)
        DownloadHealth.IssueCode.NETWORK_OFFLINE ->
            stringResource(R.string.dl_health_issue_network_offline)
        DownloadHealth.IssueCode.NETWORK_LIMITED ->
            stringResource(R.string.dl_health_issue_network_limited)
        DownloadHealth.IssueCode.NETWORK_METERED ->
            stringResource(R.string.dl_health_issue_network_metered)
        DownloadHealth.IssueCode.STORAGE_CRITICAL ->
            stringResource(
                R.string.dl_health_issue_storage_critical,
                bytes,
            )
        DownloadHealth.IssueCode.STORAGE_LOW ->
            stringResource(R.string.dl_health_issue_storage_low, bytes)
        DownloadHealth.IssueCode.STORAGE_TIGHT ->
            stringResource(R.string.dl_health_issue_storage_tight, bytes)
        DownloadHealth.IssueCode.CACHE_OVER_LIMIT ->
            stringResource(
                R.string.dl_health_issue_cache_over_limit,
                bytes,
            )
        DownloadHealth.IssueCode.LEFTOVER_FILES ->
            stringResource(
                R.string.dl_health_issue_leftover_files,
                issue.detailCount,
                bytes,
            )
        DownloadHealth.IssueCode.QUEUE_FAILED ->
            stringResource(
                R.string.dl_health_issue_queue_failed,
                issue.detailCount,
            )
        DownloadHealth.IssueCode.QUEUE_BACKLOG ->
            stringResource(
                R.string.dl_health_issue_queue_backlog,
                issue.detailCount,
            )
        DownloadHealth.IssueCode.REPEATED_ERRORS ->
            stringResource(
                R.string.dl_health_issue_repeated_errors,
                issue.detailCount,
            )
    }
}

@Composable
private fun DiagnosticsCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            content()
        }
    }
}
