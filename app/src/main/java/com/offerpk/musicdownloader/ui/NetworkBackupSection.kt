package com.offerpk.musicdownloader.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.net.ConnectivityManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.offerpk.musicdownloader.MusicApp
import com.offerpk.musicdownloader.data.EffectiveAppLanguage
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.ai.AiDailySongsWork
import com.offerpk.musicdownloader.download.PodcastDownloadManager
import com.offerpk.musicdownloader.download.PodcastSubscriptionManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import com.offerpk.musicdownloader.data.AutoBackupFrequency
import com.offerpk.musicdownloader.data.AutoBackupPlan
import com.offerpk.musicdownloader.data.AutoBackupScheduler
import com.offerpk.musicdownloader.data.AutoBackupStatus
import com.offerpk.musicdownloader.data.BackupException
import com.offerpk.musicdownloader.data.autoBackupFolderPending
import com.offerpk.musicdownloader.data.BackupImportPolicy
import com.offerpk.musicdownloader.data.BackupExportReadBackPolicy
import com.offerpk.musicdownloader.data.BackupFormat
import com.offerpk.musicdownloader.data.BackupErrorCode
import com.offerpk.musicdownloader.data.BackupManager
import com.offerpk.musicdownloader.data.backupErrorCodeOf
import com.offerpk.musicdownloader.data.BoundedTextReader
import com.offerpk.musicdownloader.data.BackupPreview
import com.offerpk.musicdownloader.data.EncryptedBackupCrypto
import com.offerpk.musicdownloader.data.RestoreJournalStore
import com.offerpk.musicdownloader.data.RestoreUndoJournal
import com.offerpk.musicdownloader.data.EncryptedBackupError
import com.offerpk.musicdownloader.data.EncryptedBackupException
import com.offerpk.musicdownloader.data.EncryptedBackupFormat
import com.offerpk.musicdownloader.ai.AiGeminiIdeasPolicy
import com.offerpk.musicdownloader.ai.AiRemovedVideoPolicy
import com.offerpk.musicdownloader.ai.AiSongEntry
import com.offerpk.musicdownloader.ai.AiSongStatus
import com.offerpk.musicdownloader.ai.AiSongsStore
import com.offerpk.musicdownloader.ai.AiGeminiIdeasStore
import com.offerpk.musicdownloader.data.BackupMissingDownloadOutcomes
import com.offerpk.musicdownloader.data.BackupMissingDownloadPlan
import com.offerpk.musicdownloader.data.BackupMissingDownloadPlanner
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ImportResult
import com.offerpk.musicdownloader.data.JournalSnapshotRecovery
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.diagnostics.ErrorHistoryStore
import com.offerpk.musicdownloader.download.BudgetAction
import com.offerpk.musicdownloader.download.BudgetDecision
import com.offerpk.musicdownloader.download.ChargingPolicy
import com.offerpk.musicdownloader.download.DownloadDataSaver
import com.offerpk.musicdownloader.download.DownloadQueue
import com.offerpk.musicdownloader.download.DownloadScheduleWork
import com.offerpk.musicdownloader.download.DownloadScheduler
import com.offerpk.musicdownloader.download.ScheduleConfig
import com.offerpk.musicdownloader.download.ScheduleDecision
import com.offerpk.musicdownloader.download.ScheduleKind
import com.offerpk.musicdownloader.download.ScheduleScope
import com.offerpk.musicdownloader.download.ScheduleWaitReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.withContext

/**
 * Missing-songs download offer callback (v4.34), provided
 * by MainActivity: it owns the download engine and the
 * pending AI-tag marks, this section owns the dialogs.
 * A CompositionLocal carries it past DownloadScreen
 * without widening that screen's parameter list. Null
 * (no provider) hides the offer entirely — the summary
 * then only reports the missing count, as before.
 * The handler runs off the UI thread and must hand each
 * item to the engine in its own category with no gate
 * override; the returned outcomes are counted truthfully.
 */
val LocalBackupMissingDownload =
    compositionLocalOf<
        ((BackupMissingDownloadPlan) ->
            BackupMissingDownloadOutcomes)?,
        > { null }

/**
 * Smart network controls + playlist backup/restore (SAF, no extra
 * storage permission). Import merges, never overwrites.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun NetworkBackupSection(
    settings: SettingsStore,
    backupManager: BackupManager?,
    modifier: Modifier = Modifier,
    /** Exact-landing anchors from DownloadScreen (v3.84). */
    anchors: Map<DownloadAnchor, BringIntoViewRequester> =
        emptyMap(),
    /**
     * TalkBack focus requesters for the same anchors
     * (v3.86). Before this only scroll requesters were
     * passed, so 6 of 11 hub landings scrolled but focus
     * silently went nowhere.
     */
    anchorFocus: Map<DownloadAnchor, FocusRequester> =
        emptyMap(),
) {
    fun anchorModifier(
        anchor: DownloadAnchor,
        focusable: Boolean = true,
    ): Modifier {
        var modifier: Modifier = Modifier
        anchors[anchor]?.let {
            modifier = modifier.bringIntoViewRequester(it)
        }
        anchorFocus[anchor]?.let {
            modifier = modifier.focusRequester(it)
            // Headings need focusable(); the Export button
            // is already focusable and must not gain a
            // second stop. Focus only — the encrypted
            // dialog still opens only on the button tap.
            if (focusable) modifier = modifier.focusable()
        }
        return modifier
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var wifiOnly by remember { mutableStateOf(settings.wifiOnlyDownloads) }
    var maxConcurrent by remember {
        mutableStateOf(settings.maxConcurrentDownloads)
    }
    var autoRetry by remember { mutableStateOf(settings.autoRetryDownloads) }
    // Data saver (v2.67) state, refreshed from settings on change.
    var globalSpeed by remember {
        mutableStateOf(settings.downloadGlobalSpeedLimitKbPerSec)
    }
    var perDownloadSpeed by remember {
        mutableStateOf(settings.downloadPerDownloadSpeedLimitKbPerSec)
    }
    var dailyBudgetMb by remember {
        mutableStateOf(settings.mobileDailyBudgetMb)
    }
    var monthlyBudgetMb by remember {
        mutableStateOf(settings.mobileMonthlyBudgetMb)
    }
    var budgetAction by remember {
        mutableStateOf(
            DownloadDataSaver.parseBudgetAction(settings.budgetAction),
        )
    }
    var wifiUnlimited by remember {
        mutableStateOf(settings.wifiUnlimitedDataSaver)
    }
    // Download scheduler (v2.74) state; every change saves at
    // once and re-arms (or cancels) the WorkManager wake-up.
    var schedule by remember {
        mutableStateOf(settings.downloadScheduleConfig())
    }
    fun saveSchedule(config: ScheduleConfig) {
        schedule = config.sanitized()
        settings.saveDownloadScheduleConfig(schedule)
        runCatching { DownloadScheduleWork.sync(context) }
        // v4.18: opening the gate must poke held jobs now,
        // not wait for a network change or app restart.
        runCatching {
            (context.applicationContext as? MusicApp)
                ?.onScheduleWake()
        }
    }
    fun pokeHeldDownloads() {
        runCatching {
            (context.applicationContext as? MusicApp)
                ?.onScheduleWake()
        }
    }
    var summary by remember { mutableStateOf<String?>(null) }
    // Restore preview + undo (v3.08): a picked file is previewed
    // first and only imported after explicit confirmation; the
    // undo journal of the last restore is offered in the summary
    // and from the Backup section until it is used.
    var pendingRestore by remember {
        mutableStateOf<Pair<BackupPreview, String>?>(null)
    }
    var summaryUndoJournal by remember {
        mutableStateOf<RestoreUndoJournal?>(null)
    }
    // Missing-songs download offer (v4.34): the plan is
    // bound to the exact summary text it was computed
    // for, so an error/undo summary can never inherit a
    // stale offer. Computed off-thread after import
    // (tombstone store read); the button appears only
    // when the plan lands and still matches.
    val missingDownloadHandler =
        LocalBackupMissingDownload.current
    var summaryMissingPlan by remember {
        mutableStateOf<
            Pair<String, BackupMissingDownloadPlan>?,
            >(null)
    }
    var showMissingConfirm by remember {
        mutableStateOf(false)
    }
    var missingDownloadBusy by remember {
        mutableStateOf(false)
    }
    var missingOutcome by remember {
        mutableStateOf<BackupMissingDownloadOutcomes?>(null)
    }
    // Decode-valid only (v3.85): Undo is offered when the
    // journal file actually decodes, not when a string is
    // merely non-blank; a surviving in-progress marker shows
    // the interrupted-restore banner. Both are read off the
    // UI thread (journal file IO + legacy migration).
    var undoAvailable by remember { mutableStateOf(false) }
    // v4.44: this restore's journal did not land, so
    // the older journal still on disk is NOT this
    // restore's undo and the banner must not present
    // it as such for the rest of this session.
    var suppressStaleUndoBanner by remember {
        mutableStateOf(false)
    }
    var interruptedRestore by remember {
        mutableStateOf<RestoreJournalStore.InProgress?>(null)
    }
    var snapshotRecovery by remember {
        mutableStateOf<JournalSnapshotRecovery?>(null)
    }
    // Interrupted export (v3.89): surviving marker means
    // the last manual export may not have finished.
    var interruptedExport by remember {
        mutableStateOf<RestoreJournalStore.ExportInProgress?>(
            null,
        )
    }
    var showUndoConfirm by remember { mutableStateOf(false) }
    fun refreshJournalUi() {
        val manager = backupManager ?: return
        scope.launch {
            val state = withContext(Dispatchers.IO) {
                manager.restoreJournalState()
            }
            undoAvailable = state?.undoAvailable == true &&
                !suppressStaleUndoBanner
            interruptedRestore = state?.inProgress
            interruptedExport = withContext(Dispatchers.IO) {
                manager.exportInProgress()
            }
            snapshotRecovery = if (state?.inProgress != null) {
                manager.restoreSnapshotRecovery()
            } else {
                null
            }
        }
    }
    LaunchedEffect(backupManager) { refreshJournalUi() }
    // Auto-backup (v2.59) state, refreshed from settings on change.
    var autoFrequency by remember {
        mutableStateOf(
            AutoBackupPlan.parseFrequency(settings.autoBackupFrequency),
        )
    }
    var autoFolderName by remember {
        mutableStateOf(settings.autoBackupFolderName)
    }
    var autoKeep by remember { mutableStateOf(settings.autoBackupKeep) }
    var autoRefresh by remember { mutableStateOf(0) }
    val autoFolderUri = settings.autoBackupFolderUri
    val autoPermissionLost = autoRefresh.let {
        autoFolderUri.isNotBlank() &&
            !AutoBackupScheduler.hasPersistedWritePermission(
                context, autoFolderUri,
            )
    }
    val folderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            // Persist read+write so the scheduled worker can write
            // there later, with the app closed. If persisting fails,
            // the permission-lost warning below says so plainly.
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri, AutoBackupScheduler.PICKER_FLAGS,
                )
            }
            settings.autoBackupFolderUri = uri.toString()
            val name = runCatching {
                DocumentFile.fromTreeUri(context, uri)?.name
            }.getOrNull().orEmpty()
            settings.autoBackupFolderName = name
            autoFolderName = name
            autoRefresh++
            AutoBackupScheduler.sync(context)
        }
    }

    // Encrypted backup (v2.71) is manual-only: the password lives
    // in this one pending CharArray between the password dialog and
    // the file picker returning, is wiped right after that single
    // export, and is never stored in settings or anywhere else.
    // Automatic backup below therefore stays plain — Settings says
    // so plainly instead of pretending otherwise.
    var showExportDialog by remember { mutableStateOf(false) }
    // Export busy guard (v3.87): picker launch through
    // serialization/write, a second export cannot start.
    var exportBusy by remember { mutableStateOf(false) }
    // Import/undo busy (v4.42): one restore or undo at
    // a time in the UI; the process-wide backup mutex
    // is the backstop (auto-backup worker included),
    // this state is what the user sees and what stops
    // a double tap queueing a second import/undo.
    var restoreBusy by remember { mutableStateOf(false) }
    var pendingExportPassword by remember {
        mutableStateOf<CharArray?>(null)
    }
    var pendingExportOperationId by remember {
        mutableStateOf<Long?>(null)
    }
    var pendingEncryptedText by remember { mutableStateOf<String?>(null) }
    var pendingEncryptedSize by remember { mutableStateOf(0L) }
    DisposableEffect(Unit) {
        onDispose { pendingExportPassword?.fill('\u0000') }
    }

    fun encryptedErrorText(error: EncryptedBackupError): String =
        when (error) {
            EncryptedBackupError.WRONG_PASSWORD_OR_TAMPERED ->
                context.getString(
                    R.string.backup_encrypted_wrong_password,
                )
            EncryptedBackupError.UNSUPPORTED ->
                context.getString(R.string.backup_encrypted_unsupported)
            EncryptedBackupError.PASSWORD_TOO_SHORT ->
                context.getString(
                    R.string.backup_encrypted_too_short,
                    EncryptedBackupFormat.MIN_PASSWORD_LENGTH,
                )
            EncryptedBackupError.MALFORMED ->
                context.getString(R.string.backup_encrypted_malformed)
        }

    fun refreshSettingsUi() {
        wifiOnly = settings.wifiOnlyDownloads
        maxConcurrent = settings.maxConcurrentDownloads
        autoRetry = settings.autoRetryDownloads
        globalSpeed =
            settings.downloadGlobalSpeedLimitKbPerSec
        perDownloadSpeed =
            settings.downloadPerDownloadSpeedLimitKbPerSec
        dailyBudgetMb = settings.mobileDailyBudgetMb
        monthlyBudgetMb = settings.mobileMonthlyBudgetMb
        budgetAction = DownloadDataSaver
            .parseBudgetAction(settings.budgetAction)
        wifiUnlimited = settings.wifiUnlimitedDataSaver
        DownloadQueue.maxConcurrent = settings.maxConcurrentDownloads
        DownloadQueue.autoRetry = settings.autoRetryDownloads
        schedule = settings.downloadScheduleConfig()
        autoFrequency = AutoBackupPlan.parseFrequency(
            settings.autoBackupFrequency,
        )
        autoKeep = settings.autoBackupKeep
        refreshJournalUi()
        runCatching { DownloadScheduleWork.sync(context) }
        runCatching { AutoBackupScheduler.sync(context) }
        // v4.29: restore/undo can flip the AI switches;
        // periodic AI work must follow at once (cancelled
        // when restored off, re-armed with fresh Wi-Fi
        // constraints when restored on), not next launch.
        runCatching {
            AiDailySongsWork.sync(
                context, updateExisting = true,
            )
        }
        // v4.40: restored/undone restrictions apply
        // live — a podcast episode the restored
        // Wi-Fi rule now forbids pauses first, then
        // held downloads re-check their gates.
        runCatching {
            PodcastDownloadManager.pauseActiveIfMetered()
        }
        // v4.44: a restore/undo that leaves the
        // backlog-prefetch opt-in ON triggers prefetch
        // now, not at the next podcast check. The
        // opt-in, battery and Wi-Fi gates are read
        // fresh inside runBacklogPrefetch; manual
        // downloads are untouched.
        if (settings.podcastBacklogPrefetchEnabled) {
            runCatching {
                PodcastSubscriptionManager
                    .runBacklogPrefetch()
            }
        }
        // v4.44: a restore/undo may have changed the app
        // language; the home-screen widget re-renders in
        // it at once instead of keeping the old language
        // until the next track change.
        runCatching {
            com.offerpk.musicdownloader.widget
                .NowPlayingWidgetBridge.forceRender(context)
        }
        pokeHeldDownloads()
    }

    fun showImportSummary(result: ImportResult) {
        // Journal truth first (v4.44), before the
        // journal-UI refresh can read the older
        // on-disk journal and offer it as this
        // restore's undo.
        suppressStaleUndoBanner =
            result.undoJournalNotSaved
        summaryUndoJournal = result.undoJournal
        // Restored preferences take effect now, not next launch:
        // refresh the switches above and the download queue.
        refreshSettingsUi()
        summaryMissingPlan = null
        val summaryText = listOf(
            context.getString(
                R.string.backup_summary_playlists,
                result.librariesCreated,
            ),
            context.getString(
                R.string.backup_summary_songs,
                result.songsLinkedToLibraries,
            ),
            context.getString(
                R.string.backup_summary_favourites,
                result.favouritesRestored,
            ),
            context.getString(
                R.string.backup_summary_categories,
                result.categoriesRestored,
                result.categoryConflictsKept,
            ) + if (result.categoryMoveFailures > 0) {
                "\n" + context.getString(
                    R.string.backup_summary_category_move_failed,
                    result.categoryMoveFailures,
                )
            } else {
                ""
            },
            context.getString(
                R.string.backup_summary_lyrics,
                result.lyricsRestored,
                result.lyricsKeptExisting,
            ),
            context.getString(
                R.string.backup_summary_bookmarks,
                result.bookmarksRestored,
            ),
            // v4.36: filled-in song details were restored
            // but counted in no summary line at all.
            context.getString(
                R.string.backup_summary_metadata,
                result.metadataRestored,
            ),
            context.getString(
                R.string.backup_summary_podcast_subscriptions,
                result.podcastSubscriptionsRestored,
            ) + if (result.podcastSubscriptionsRestricted > 0) {
                "\n" + context.getString(
                    R.string
                        .backup_summary_podcast_restricted,
                    result.podcastSubscriptionsRestricted,
                )
            } else {
                ""
            },
            context.getString(
                R.string.backup_summary_settings,
                result.settingsRestored,
            ),
            context.getString(
                R.string.backup_summary_missing,
                result.missingSongs.size,
            ) + if (result.lyricsForMissingSongs > 0) {
                context.getString(
                    R.string.backup_summary_missing_lyrics,
                    result.lyricsForMissingSongs,
                )
            } else {
                ""
            } + if (result.bookmarksForMissingSongs > 0) {
                context.getString(
                    R.string.backup_summary_missing_bookmarks,
                    result.bookmarksForMissingSongs,
                )
            } else {
                ""
            },
        ).joinToString("\n") + if (
            // v4.36: a restored frequency with no folder
            // (or a lost folder permission) on THIS phone
            // means automatic backup cannot run yet — say
            // so in the summary, not only further down.
            autoBackupFolderPending(
                frequency = settings.autoBackupFrequency,
                folderUri = settings.autoBackupFolderUri,
                permissionLost =
                    settings.autoBackupFolderUri.isNotBlank() &&
                        !AutoBackupScheduler
                            .hasPersistedWritePermission(
                                context,
                                settings.autoBackupFolderUri,
                            ),
            )
        ) {
            "\n" + context.getString(
                R.string.backup_auto_backup_folder_pending,
            )
        } else {
            ""
        } + if (result.undoJournalNotSaved) {
            // v4.44: say it plainly — the undo was not
            // saved. With a journal in hand it can
            // still be undone from this summary now;
            // without one, the older undo could not be
            // cleared and is hidden, not relabelled.
            "\n" + context.getString(
                if (result.undoJournal != null) {
                    R.string.backup_summary_undo_not_saved
                } else {
                    R.string
                        .backup_summary_undo_not_cleared
                },
            )
        } else {
            ""
        }
        summary = summaryText
        // v4.34 offer plan: eligibility is pure, the
        // tombstone read is not. Category-scoped check
        // against this phone's AI tombstones — a song
        // removed here as an AI song is excluded from
        // the bulk offer and counted, never silently
        // brought back. Manual links stay untouched.
        val missing = result.missingSongs
        if (missing.isNotEmpty() &&
            missingDownloadHandler != null
        ) {
            scope.launch {
                val plan = withContext(Dispatchers.IO) {
                    // Fail closed (v4.42): loadChecked
                    // keeps unreadable apart from empty.
                    // A record that cannot be read (or a
                    // load that throws) holds the whole
                    // bulk offer — a removed AI song must
                    // never come back because its removal
                    // record was unreadable.
                    val ideas = runCatching {
                        AiGeminiIdeasStore(
                            context.applicationContext,
                        ).loadChecked()
                    }.getOrNull()
                    val tombstones =
                        ideas?.tombstones ?: emptyList()
                    // v4.35: a blank-title backup row can
                    // never match a tombstone (no videoId
                    // on a tombstone), so the videoId
                    // records decide too — user-REMOVED
                    // AI entries in the same section
                    // (cleanup-removed never counts) and
                    // dismissed Review rows. A removed
                    // song is never offered back in bulk.
                    val songsState = runCatching {
                        AiSongsStore(
                            context.applicationContext,
                        ).loadChecked()
                    }.getOrNull()
                    val removedUserKeys = runCatching {
                        songsState?.entries.orEmpty()
                            .filter {
                                it.status ==
                                    AiSongStatus.REMOVED &&
                                    it.removedReason ==
                                    AiSongEntry.REASON_USER
                            }
                            .map {
                                it.videoId.trim() to
                                    it.category
                            }.toSet()
                    }.getOrDefault(emptySet())
                    val removalRecordReadable =
                        ideas != null && songsState != null
                    val dismissed =
                        ideas?.dismissedReviewIds
                            ?: emptyList()
                    val planned =
                        BackupMissingDownloadPlanner.plan(
                            missing,
                            removalRecordReadable =
                                removalRecordReadable,
                        ) { song, category ->
                            AiGeminiIdeasPolicy
                                .isTombstoned(
                                    song.title,
                                    song.uploader,
                                    song.durationSec,
                                    tombstones,
                                    category,
                                ) ||
                                AiRemovedVideoPolicy
                                    .isUserRemoved(
                                        song.videoId,
                                        category,
                                        removedUserKeys,
                                        dismissed,
                                    )
                        }
                    // Label fallback (v4.35): a blank
                    // backup title labels by uploader,
                    // else videoId — never blank, never
                    // an invented name.
                    planned.copy(
                        items = planned.items.map { item ->
                            item.copy(
                                title = AiRemovedVideoPolicy
                                    .label(
                                        item.title,
                                        item.uploader,
                                        item.videoId,
                                    ),
                            )
                        },
                    )
                }
                if (summary == summaryText) {
                    summaryMissingPlan = summaryText to plan
                }
            }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        // Take ownership of the pending password either way: wiped
        // after this one export, or right now if the picker was
        // cancelled. It is never kept for a later export.
        val password = pendingExportPassword
        pendingExportPassword = null
        val operationId = pendingExportOperationId
        pendingExportOperationId = null
        if (uri != null && backupManager != null) {
            scope.launch {
                try {
                    // Encrypted intent is on disk in the
                    // marker (v3.90): if the password was
                    // lost (process death/recreation while
                    // the picker was open), abort — never
                    // silently write a plain backup into
                    // the encrypted-named file.
                    val marker = withContext(Dispatchers.IO) {
                        backupManager.exportInProgress()
                    }
                    if (marker?.kind ==
                        RestoreJournalStore.ExportKind.ENCRYPTED &&
                        password == null
                    ) {
                        summary = context.getString(
                            R.string
                                .backup_export_encrypted_password_lost,
                        )
                        interruptedExport = marker
                        return@launch
                    }
                    val exportResult = if (password == null) {
                        // v3.97: JSON build + SHA-256 off Main.
                        withContext(Dispatchers.Default) {
                            backupManager
                                .exportJsonWithResult()
                        }
                    } else {
                        // PBKDF2 is deliberately slow; off the UI thread.
                        withContext(Dispatchers.Default) {
                            backupManager
                                .exportEncryptedJsonWithResult(
                                    password,
                                )
                        }
                    }
                    val text = exportResult.json
                    withContext(Dispatchers.IO) {
                        val stream = context.contentResolver
                            .openOutputStream(uri)
                            ?: throw IllegalStateException(
                                "could not open file",
                            )
                        stream.use {
                            it.write(text.toByteArray(Charsets.UTF_8))
                        }
                        val written = context.contentResolver
                            .openInputStream(uri)?.use { input ->
                                BoundedTextReader.read(
                                    input,
                                    BackupImportPolicy
                                        .MAX_FILE_BYTES,
                                )
                            }
                        val parseable = runCatching {
                            if (password == null) {
                                BackupFormat.parse(written ?: "")
                            } else {
                                BackupFormat.parse(
                                    EncryptedBackupCrypto.decrypt(
                                        written ?: "", password,
                                    ),
                                )
                            }
                        }.isSuccess
                        if (!BackupExportReadBackPolicy.verify(
                                text, written, parseable,
                            )
                        ) {
                            throw IllegalStateException(
                                "backup read-back mismatch",
                            )
                        }
                    }
                    withContext(Dispatchers.IO) {
                        backupManager.clearExportInProgress(
                            operationId ?: marker?.operationId,
                        )
                    }
                    interruptedExport = null
                    Toast.makeText(
                        context,
                        if (password == null) {
                            R.string.backup_saved
                        } else {
                            R.string.backup_encrypted_saved
                        },
                        Toast.LENGTH_SHORT,
                    ).show()
                    // Dropped-count truth (v4.44): rows
                    // whose section was unknown were
                    // left out of this backup and
                    // counted, never carried as legacy.
                    // They stay on the phone; say so.
                    if (exportResult
                            .droppedUnknownCategorySongs > 0 ||
                        exportResult
                            .droppedUnknownCategoryBookmarks > 0
                    ) {
                        summary = listOfNotNull(
                            exportResult
                                .droppedUnknownCategorySongs
                                .takeIf { it > 0 }?.let {
                                    context.getString(
                                        R.string
                                            .backup_export_unknown_category_dropped,
                                        it,
                                    )
                                },
                            exportResult
                                .droppedUnknownCategoryBookmarks
                                .takeIf { it > 0 }?.let {
                                    context.getString(
                                        R.string
                                            .backup_export_unknown_bookmarks_dropped,
                                        it,
                                    )
                                },
                        ).joinToString("\n")
                        summaryUndoJournal = null
                        summaryMissingPlan = null
                    }
                } catch (e: CancellationException) {
                    // Cancellation is not a backup
                    // failure (v4.41): rethrow, never
                    // show it as an error summary.
                    throw e
                } catch (e: Exception) {
                    // Marker stays (v3.89): banner offers a
                    // fresh export; the partial file is the
                    // user's, never deleted here. Diagnostic
                    // ring gets a fixed code only — no URI,
                    // path, password or exception text.
                    runCatching {
                        ErrorHistoryStore.record(
                            context, "backup",
                            "export_failed", null,
                        )
                    }
                    interruptedExport = withContext(
                        Dispatchers.IO,
                    ) { backupManager.exportInProgress() }
                    summary = backupExportErrorText(context, e)
                } finally {
                    password?.fill('\u0000')
                    exportBusy = false
                }
            }
        } else {
            // Picker cancelled: no export started, marker
            // goes (v3.89).
            password?.fill('\u0000')
            exportBusy = false
            interruptedExport = null
            backupManager?.let { manager ->
                scope.launch(Dispatchers.IO) {
                    manager.clearExportInProgress(operationId)
                }
            }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null && backupManager != null) {
            val manager = backupManager
            scope.launch {
                try {
                    // Bounded read (v3.75): a huge picked file
                    // stops at the cap instead of filling
                    // memory before the size check.
                    val text = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)
                            ?.use { stream ->
                                BoundedTextReader.read(
                                    stream,
                                    BackupImportPolicy.MAX_FILE_BYTES,
                                )
                            } ?: ""
                    }
                    // File size for the preview (v3.08): the
                    // provider's SIZE when it offers one, else the
                    // bytes actually read.
                    val fileSize = runCatching {
                        context.contentResolver.query(
                            uri,
                            arrayOf(
                                android.provider.OpenableColumns.SIZE,
                            ),
                            null, null, null,
                        )?.use { cursor ->
                            if (cursor.moveToFirst()) {
                                cursor.getLong(0)
                            } else {
                                -1L
                            }
                        } ?: -1L
                    }.getOrDefault(-1L).takeIf { it > 0L }
                        ?: BoundedTextReader.utf8Length(text)
                    if (EncryptedBackupFormat.isEncrypted(text)) {
                        // Check the envelope is intact and supported
                        // before asking for a password, so a damaged
                        // or newer file gets its real error at once.
                        try {
                            EncryptedBackupFormat.parseHeader(text)
                            pendingEncryptedSize = fileSize
                            pendingEncryptedText = text
                        } catch (e: EncryptedBackupException) {
                            summary = encryptedErrorText(e.error)
                        }
                    } else {
                        // Plain backup (v3.08): preview first,
                        // import only after explicit confirmation.
                        pendingRestore = withContext(
                            Dispatchers.Default,
                        ) {
                            manager.previewJson(text, fileSize)
                        } to text
                    }
                } catch (e: BoundedTextReader.TooLargeException) {
                    summary = context.getString(
                        R.string.backup_too_large,
                    )
                } catch (e: CancellationException) {
                    // Cancellation is not a backup
                    // failure (v4.41): rethrow, never
                    // show it as an error summary.
                    throw e
                } catch (e: Exception) {
                    summary = backupErrorText(context, e)
                }
            }
        }
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            stringResource(R.string.network_backup_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = anchorModifier(DownloadAnchor.WIFI)
                .semantics { heading() },
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.network_wifi_only))
                Text(
                    stringResource(R.string.network_wifi_only_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val wifiOnlyLabel = stringResource(R.string.network_wifi_only)
            Switch(
                checked = wifiOnly,
                onCheckedChange = {
                    wifiOnly = it
                    settings.wifiOnlyDownloads = it
                    // v4.39: poke both ways — off releases
                    // held jobs, on re-checks the active
                    // Wi-Fi park for a running download.
                    pokeHeldDownloads()
                },
                modifier = Modifier.semantics {
                    contentDescription = wifiOnlyLabel
                },
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.network_auto_retry))
                Text(
                    stringResource(R.string.network_auto_retry_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val autoRetryLabel = stringResource(R.string.network_auto_retry)
            Switch(
                checked = autoRetry,
                onCheckedChange = {
                    autoRetry = it
                    settings.autoRetryDownloads = it
                    DownloadQueue.autoRetry = it
                },
                modifier = Modifier.semantics {
                    contentDescription = autoRetryLabel
                },
            )
        }
        Text(stringResource(R.string.network_max_concurrent))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(1, 2, 3).forEach { value ->
                FilterChip(
                    selected = maxConcurrent == value,
                    onClick = {
                        maxConcurrent = value
                        settings.maxConcurrentDownloads = value
                        DownloadQueue.maxConcurrent = value
                    },
                    label = { Text(value.toString()) },
                    modifier = Modifier.semantics {
                        contentDescription = context.getString(
                            R.string.a11y_max_concurrent,
                            value,
                        )
                    },
                )
            }
        }

        // ---- Download data saver (v2.67) ---------------------------
        Text(
            stringResource(R.string.data_saver_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = anchorModifier(DownloadAnchor.DATA_SAVER)
                .semantics { heading() },
        )
        Text(
            stringResource(R.string.data_saver_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(stringResource(R.string.data_saver_global_speed))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DownloadDataSaver.SPEED_CHOICES_KB_PER_SEC.forEach { value ->
                val label = if (value == 0) {
                    stringResource(R.string.data_saver_unlimited)
                } else {
                    stringResource(R.string.data_saver_speed_value, value)
                }
                FilterChip(
                    selected = globalSpeed == value,
                    onClick = {
                        globalSpeed = value
                        settings.downloadGlobalSpeedLimitKbPerSec = value
                    },
                    label = { Text(label) },
                    modifier = Modifier.semantics {
                        contentDescription = context.getString(
                            R.string.data_saver_a11y_choice, label,
                        )
                    },
                )
            }
        }
        Text(stringResource(R.string.data_saver_per_download_speed))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DownloadDataSaver.SPEED_CHOICES_KB_PER_SEC.forEach { value ->
                val label = if (value == 0) {
                    stringResource(R.string.data_saver_unlimited)
                } else {
                    stringResource(R.string.data_saver_speed_value, value)
                }
                FilterChip(
                    selected = perDownloadSpeed == value,
                    onClick = {
                        perDownloadSpeed = value
                        settings.downloadPerDownloadSpeedLimitKbPerSec =
                            value
                    },
                    label = { Text(label) },
                    modifier = Modifier.semantics {
                        contentDescription = context.getString(
                            R.string.data_saver_a11y_choice, label,
                        )
                    },
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.data_saver_wifi_unlimited))
                Text(
                    stringResource(
                        R.string.data_saver_wifi_unlimited_desc,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val wifiUnlimitedLabel =
                stringResource(R.string.data_saver_wifi_unlimited)
            Switch(
                checked = wifiUnlimited,
                onCheckedChange = {
                    wifiUnlimited = it
                    settings.wifiUnlimitedDataSaver = it
                    pokeHeldDownloads()
                },
                modifier = Modifier.semantics {
                    contentDescription = wifiUnlimitedLabel
                },
            )
        }
        Text(stringResource(R.string.data_saver_daily_budget))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DownloadDataSaver.DAILY_BUDGET_MB_CHOICES.forEach { value ->
                val label = if (value == 0) {
                    stringResource(R.string.data_saver_unlimited)
                } else {
                    stringResource(R.string.data_saver_budget_value, value)
                }
                FilterChip(
                    selected = dailyBudgetMb == value,
                    onClick = {
                        dailyBudgetMb = value
                        settings.mobileDailyBudgetMb = value
                        pokeHeldDownloads()
                    },
                    label = { Text(label) },
                    modifier = Modifier.semantics {
                        contentDescription = context.getString(
                            R.string.data_saver_a11y_choice, label,
                        )
                    },
                )
            }
        }
        Text(stringResource(R.string.data_saver_monthly_budget))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DownloadDataSaver.MONTHLY_BUDGET_MB_CHOICES.forEach { value ->
                val label = if (value == 0) {
                    stringResource(R.string.data_saver_unlimited)
                } else {
                    stringResource(R.string.data_saver_budget_value, value)
                }
                FilterChip(
                    selected = monthlyBudgetMb == value,
                    onClick = {
                        monthlyBudgetMb = value
                        settings.mobileMonthlyBudgetMb = value
                        pokeHeldDownloads()
                    },
                    label = { Text(label) },
                    modifier = Modifier.semantics {
                        contentDescription = context.getString(
                            R.string.data_saver_a11y_choice, label,
                        )
                    },
                )
            }
        }
        Text(stringResource(R.string.data_saver_budget_action))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(
                BudgetAction.WARN_ONLY to
                    R.string.data_saver_action_warn,
                BudgetAction.PAUSE_AT_LIMIT to
                    R.string.data_saver_action_pause,
            ).forEach { (action, labelRes) ->
                val label = stringResource(labelRes)
                FilterChip(
                    selected = budgetAction == action,
                    onClick = {
                        budgetAction = action
                        settings.budgetAction = action.name
                        pokeHeldDownloads()
                    },
                    label = { Text(label) },
                    modifier = Modifier.semantics {
                        contentDescription = context.getString(
                            R.string.data_saver_a11y_choice, label,
                        )
                    },
                )
            }
        }
        // Measured usage (progress bytes, approximate) — labelled
        // measured, never mixed with the queue screen's estimate.
        // v4.51: still-buffered measured bytes included, so
        // the figure and the budget standing below match
        // what the gate itself sees.
        val usage = settings.dataUsageLedgerWithPending()
        Text(
            stringResource(
                R.string.data_saver_usage_measured,
                formatFileSize(usage.dayBytes),
                formatFileSize(usage.monthBytes),
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            stringResource(R.string.data_saver_usage_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val meteredNow = remember {
            runCatching {
                context.getSystemService(ConnectivityManager::class.java)
                    ?.isActiveNetworkMetered == true
            }.getOrDefault(false)
        }
        val budgetStatus = DownloadDataSaver.evaluateBudget(
            metered = meteredNow,
            wifiUnlimited = wifiUnlimited,
            dailyUsedBytes = usage.dayBytes,
            monthlyUsedBytes = usage.monthBytes,
            dailyBudgetMb = dailyBudgetMb,
            monthlyBudgetMb = monthlyBudgetMb,
            action = budgetAction,
        )
        when (budgetStatus.decision) {
            BudgetDecision.WARN -> Text(
                stringResource(R.string.data_saver_budget_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                },
            )
            BudgetDecision.PAUSE -> Text(
                stringResource(R.string.data_saver_budget_paused),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                },
            )
            BudgetDecision.ALLOW -> Unit
        }
        // ---- Download scheduler (v2.74) ----------------------------
        Text(
            stringResource(R.string.scheduler_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = anchorModifier(DownloadAnchor.SCHEDULE)
                .semantics { heading() },
        )
        Text(
            stringResource(R.string.scheduler_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.scheduler_enable))
                Text(
                    stringResource(R.string.scheduler_enable_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val schedulerLabel =
                stringResource(R.string.scheduler_enable)
            Switch(
                checked = schedule.enabled,
                onCheckedChange = {
                    saveSchedule(schedule.copy(enabled = it))
                },
                modifier = Modifier.semantics {
                    contentDescription = schedulerLabel
                },
            )
        }
        if (schedule.enabled) {
            SchedulerTimeRow(
                label = stringResource(R.string.scheduler_window_start),
                minute = schedule.windowStartMinute,
                onChange = {
                    saveSchedule(schedule.copy(windowStartMinute = it))
                },
            )
            SchedulerTimeRow(
                label = stringResource(R.string.scheduler_window_end),
                minute = schedule.windowEndMinute,
                onChange = {
                    saveSchedule(schedule.copy(windowEndMinute = it))
                },
            )
            Text(
                stringResource(R.string.scheduler_window_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.scheduler_quiet_enable),
                    )
                    Text(
                        stringResource(
                            R.string.scheduler_quiet_enable_desc,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
                val quietLabel =
                    stringResource(R.string.scheduler_quiet_enable)
                Switch(
                    checked = schedule.quietEnabled,
                    onCheckedChange = {
                        saveSchedule(
                            schedule.copy(quietEnabled = it),
                        )
                    },
                    modifier = Modifier.semantics {
                        contentDescription = quietLabel
                    },
                )
            }
            if (schedule.quietEnabled) {
                SchedulerTimeRow(
                    label = stringResource(
                        R.string.scheduler_quiet_start,
                    ),
                    minute = schedule.quietStartMinute,
                    onChange = {
                        saveSchedule(
                            schedule.copy(quietStartMinute = it),
                        )
                    },
                )
                SchedulerTimeRow(
                    label = stringResource(R.string.scheduler_quiet_end),
                    minute = schedule.quietEndMinute,
                    onChange = {
                        saveSchedule(
                            schedule.copy(quietEndMinute = it),
                        )
                    },
                )
                Text(
                    stringResource(
                        R.string.scheduler_quiet_equal_note,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.scheduler_require_wifi),
                    )
                    Text(
                        stringResource(
                            R.string.scheduler_require_wifi_desc,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
                val wifiLabel =
                    stringResource(R.string.scheduler_require_wifi)
                Switch(
                    checked = schedule.requireWifi,
                    onCheckedChange = {
                        saveSchedule(schedule.copy(requireWifi = it))
                    },
                    modifier = Modifier.semantics {
                        contentDescription = wifiLabel
                    },
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        stringResource(
                            R.string.scheduler_require_charging,
                        ),
                    )
                    Text(
                        stringResource(
                            R.string.scheduler_require_charging_desc,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
                val chargingLabel = stringResource(
                    R.string.scheduler_require_charging,
                )
                Switch(
                    checked = schedule.requireCharging,
                    onCheckedChange = {
                        saveSchedule(
                            schedule.copy(requireCharging = it),
                        )
                    },
                    modifier = Modifier.semantics {
                        contentDescription = chargingLabel
                    },
                )
            }
            Text(stringResource(R.string.scheduler_scope))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    ScheduleScope.SONGS to
                        R.string.scheduler_scope_songs,
                    ScheduleScope.PODCASTS to
                        R.string.scheduler_scope_podcasts,
                    ScheduleScope.BOTH to
                        R.string.scheduler_scope_both,
                ).forEach { (scope, labelRes) ->
                    val label = stringResource(labelRes)
                    FilterChip(
                        selected = schedule.scope == scope,
                        onClick = {
                            saveSchedule(schedule.copy(scope = scope))
                        },
                        label = { Text(label) },
                        modifier = Modifier.semantics {
                            contentDescription = context.getString(
                                R.string.scheduler_a11y_choice, label,
                            )
                        },
                    )
                }
            }
            Text(
                stringResource(R.string.scheduler_scope_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // Live standing for songs, from the same pure policy
            // the engines use (time rules + this connection; the
            // charger is read by the engine at start time).
            val chargingNow = remember(schedule) {
                runCatching {
                    val intent = context.registerReceiver(
                        null,
                        android.content.IntentFilter(
                            android.content.Intent
                                .ACTION_BATTERY_CHANGED,
                        ),
                    )
                    // v4.52 Core 9: shared truth —
                    // FULL unplugged is not charging.
                    ChargingPolicy.isCharging(
                        plugged = intent?.getIntExtra(
                            android.os.BatteryManager
                                .EXTRA_PLUGGED, 0,
                        ) ?: 0,
                        status = intent?.getIntExtra(
                            android.os.BatteryManager
                                .EXTRA_STATUS, -1,
                        ) ?: -1,
                    )
                }.getOrDefault(false)
            }
            val nowCal = java.util.Calendar.getInstance()
            val scheduleStatus = DownloadScheduler.evaluate(
                config = schedule,
                kind = ScheduleKind.SONG,
                minuteOfDay = nowCal.get(
                    java.util.Calendar.HOUR_OF_DAY,
                ) * 60 + nowCal.get(java.util.Calendar.MINUTE),
                unmeteredInternet = !meteredNow,
                charging = chargingNow,
            )
            Text(
                text = if (
                    scheduleStatus.decision == ScheduleDecision.WAIT
                ) {
                    stringResource(
                        R.string.scheduler_status_now,
                        stringResource(
                            when (scheduleStatus.reason) {
                                ScheduleWaitReason.QUIET_HOURS ->
                                    R.string
                                        .queued_schedule_reason_quiet
                                ScheduleWaitReason.WAITING_WIFI ->
                                    R.string
                                        .queued_schedule_reason_wifi
                                ScheduleWaitReason.WAITING_CHARGING ->
                                    R.string
                                        .queued_schedule_reason_charging
                                ScheduleWaitReason.NEVER_ALLOWED ->
                                    R.string
                                        .queued_schedule_reason_never
                                else -> R.string
                                    .queued_schedule_reason_window
                            },
                            DownloadScheduler.formatMinute(
                                if (
                                    scheduleStatus.reason ==
                                    ScheduleWaitReason.QUIET_HOURS
                                ) {
                                    schedule.quietStartMinute
                                } else {
                                    schedule.windowStartMinute
                                },
                            ),
                            DownloadScheduler.formatMinute(
                                if (
                                    scheduleStatus.reason ==
                                    ScheduleWaitReason.QUIET_HOURS
                                ) {
                                    schedule.quietEndMinute
                                } else {
                                    schedule.windowEndMinute
                                },
                            ),
                        ),
                    )
                } else {
                    stringResource(R.string.scheduler_status_open)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                },
            )
        }
        Text(
            stringResource(R.string.backup_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = anchorModifier(DownloadAnchor.BACKUP)
                .semantics { heading() },
        )
        Text(
            stringResource(R.string.backup_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                enabled = backupManager != null && !exportBusy &&
                    !restoreBusy,
                onClick = { showExportDialog = true },
                modifier = anchorModifier(
                    DownloadAnchor.ENCRYPTED_BACKUP,
                    focusable = false,
                ),
            ) {
                Text(
                    stringResource(
                        if (exportBusy) {
                            R.string.backup_exporting
                        } else {
                            R.string.backup_export
                        },
                    ),
                )
            }
            OutlinedButton(
                enabled = backupManager != null && !restoreBusy,
                onClick = {
                    importLauncher.launch(arrayOf("application/json", "*/*"))
                },
            ) { Text(stringResource(R.string.backup_import)) }
        }
        if (restoreBusy) {
            Text(
                stringResource(R.string.backup_restore_working),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                },
            )
        }
        if (interruptedExport != null && backupManager != null) {
            // Interrupted export (v3.89): honest "may not
            // have finished", one-tap fresh export, dismiss
            // clears only the marker. Encrypted retry asks
            // the password again — it was never stored.
            Text(
                stringResource(
                    R.string.backup_export_interrupted,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    enabled = !exportBusy,
                    onClick = {
                        if (interruptedExport?.kind ==
                            RestoreJournalStore
                                .ExportKind.ENCRYPTED
                        ) {
                            showExportDialog = true
                        } else {
                            exportBusy = true
                            val opId =
                                System.currentTimeMillis()
                            pendingExportOperationId = opId
                            scope.launch {
                                // Marker truth (v3.91): if the
                                // in-progress marker cannot land,
                                // the picker never opens — a plain
                                // backup must never land in an
                                // encrypted name after process death.
                                val marked = withContext(
                                    Dispatchers.IO,
                                ) {
                                    backupManager
                                        ?.markExportInProgress(
                                            encrypted = false,
                                            startedAtMs = opId,
                                        ) == true
                                }
                                if (!marked) {
                                    pendingExportOperationId = null
                                    exportBusy = false
                                    Toast.makeText(
                                        context,
                                        R.string
                                            .backup_export_marker_failed,
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                } else {
                                    exportLauncher.launch(
                                        "music-downloader-backup.json",
                                    )
                                }
                            }
                        }
                    },
                ) {
                    Text(
                        stringResource(
                            R.string.backup_export_retry,
                        ),
                    )
                }
                TextButton(
                    onClick = {
                        interruptedExport = null
                        backupManager?.let { manager ->
                            scope.launch(Dispatchers.IO) {
                                manager.clearExportInProgress()
                            }
                        }
                    },
                ) {
                    Text(
                        stringResource(
                            R.string
                                .backup_export_interrupted_dismiss,
                        ),
                    )
                }
            }
        }
        if (interruptedRestore != null && backupManager != null) {
            // Interrupted restore (v3.85): tell the truth, offer
            // no automatic rollback/delete. Dismissing clears
            // only the marker; re-importing the same backup
            // finishes the merge safely.
            Text(
                stringResource(R.string.backup_restore_interrupted),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                },
            )
            snapshotRecovery?.let { recovery ->
                Text(
                    stringResource(
                        R.string
                            .backup_interrupted_snapshot_counts,
                        recovery.total,
                        recovery.alreadyTarget,
                        recovery.stillSource,
                        recovery.changed,
                        recovery.missing,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
                )
            }
            val dismissDesc = stringResource(
                R.string.backup_restore_dismiss_desc,
            )
            TextButton(
                modifier = Modifier.semantics {
                    contentDescription = dismissDesc
                },
                onClick = {
                    interruptedRestore = null
                    snapshotRecovery = null
                    backupManager?.let { manager ->
                        scope.launch(Dispatchers.IO) {
                            manager.clearInterruptedRestore()
                        }
                    }
                },
            ) {
                Text(
                    stringResource(
                        R.string.backup_restore_interrupted_dismiss,
                    ),
                )
            }
        }
        if (undoAvailable && backupManager != null) {
            OutlinedButton(
                enabled = !restoreBusy,
                onClick = { showUndoConfirm = true },
            ) {
                Text(stringResource(R.string.backup_undo_last))
            }
        }
        Text(
            stringResource(R.string.auto_backup_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = anchorModifier(DownloadAnchor.AUTO_BACKUP)
                .semantics { heading() },
        )
        Text(
            stringResource(R.string.auto_backup_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(R.string.auto_backup_plain_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                AutoBackupFrequency.OFF to R.string.auto_backup_off,
                AutoBackupFrequency.DAILY to R.string.auto_backup_daily,
                AutoBackupFrequency.WEEKLY to R.string.auto_backup_weekly,
            ).forEach { (frequency, labelRes) ->
                val label = stringResource(labelRes)
                FilterChip(
                    selected = autoFrequency == frequency,
                    onClick = {
                        autoFrequency = frequency
                        settings.autoBackupFrequency = frequency.name
                        AutoBackupScheduler.sync(context)
                        autoRefresh++
                    },
                    label = { Text(label) },
                    modifier = Modifier.semantics {
                        contentDescription = context.getString(
                            R.string.a11y_auto_backup_frequency, label,
                        )
                    },
                )
            }
        }
        Text(
            if (autoFolderName.isBlank()) {
                stringResource(R.string.auto_backup_folder_none)
            } else {
                stringResource(
                    R.string.auto_backup_folder_chosen, autoFolderName,
                )
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (
            autoFrequency != AutoBackupFrequency.OFF &&
            autoFolderUri.isBlank()
        ) {
            Text(
                stringResource(R.string.auto_backup_need_folder),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                },
            )
        }
        if (autoPermissionLost) {
            Text(
                stringResource(R.string.auto_backup_permission_lost),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                },
            )
        }
        Text(stringResource(R.string.auto_backup_keep))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AutoBackupPlan.KEEP_CHOICES.forEach { value ->
                FilterChip(
                    selected = autoKeep == value,
                    onClick = {
                        autoKeep = value
                        settings.autoBackupKeep = value
                    },
                    label = {
                        Text(
                            stringResource(
                                R.string.auto_backup_keep_count, value,
                            ),
                        )
                    },
                    modifier = Modifier.semantics {
                        contentDescription = context.getString(
                            R.string.a11y_auto_backup_keep, value,
                        )
                    },
                )
            }
        }
        val lastSuccess = settings.autoBackupLastSuccessAt
        Text(
            if (lastSuccess <= 0L) {
                stringResource(R.string.auto_backup_last_never)
            } else {
                stringResource(
                    R.string.auto_backup_last_at,
                    DateFormat.getDateTimeInstance(
                        DateFormat.DEFAULT,
                        DateFormat.DEFAULT,
                        EffectiveAppLanguage.locale(),
                    )
                        .format(Date(lastSuccess)),
                )
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        when (AutoBackupPlan.parseStatus(settings.autoBackupLastStatus)) {
            AutoBackupStatus.SUCCESS -> Text(
                stringResource(R.string.auto_backup_status_success),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            AutoBackupStatus.FAILED -> Text(
                stringResource(R.string.auto_backup_status_failed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            // PERMISSION_LOST is the warning above; NEVER needs no line.
            else -> Unit
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { folderLauncher.launch(null) }) {
                Text(stringResource(R.string.auto_backup_choose_folder))
            }
            OutlinedButton(
                enabled = autoFrequency != AutoBackupFrequency.OFF &&
                    autoFolderUri.isNotBlank() && !autoPermissionLost,
                onClick = {
                    AutoBackupScheduler.runNow(context)
                    Toast.makeText(
                        context,
                        R.string.auto_backup_started,
                        Toast.LENGTH_SHORT,
                    ).show()
                },
            ) { Text(stringResource(R.string.auto_backup_run_now)) }
        }
    }

    if (showExportDialog) {
        var password by remember { mutableStateOf("") }
        var confirm by remember { mutableStateOf("") }
        var error by remember { mutableStateOf<String?>(null) }
        ResponsiveAlertDialog(
            onDismissRequest = { showExportDialog = false },
            title = { Text(stringResource(R.string.backup_export)) },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        stringResource(R.string.backup_encrypted_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = {
                            password = it
                            error = null
                        },
                        label = {
                            Text(
                                stringResource(
                                    R.string.backup_encrypted_password,
                                ),
                            )
                        },
                        singleLine = true,
                        visualTransformation =
                            PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = confirm,
                        onValueChange = {
                            confirm = it
                            error = null
                        },
                        label = {
                            Text(
                                stringResource(
                                    R.string
                                        .backup_encrypted_password_confirm,
                                ),
                            )
                        },
                        singleLine = true,
                        visualTransformation =
                            PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    error?.let { message ->
                        Text(
                            message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics {
                                liveRegion = LiveRegionMode.Polite
                            },
                        )
                    }
                    Button(
                        enabled = !exportBusy,
                        onClick = {
                            when {
                                password.length <
                                    EncryptedBackupFormat
                                        .MIN_PASSWORD_LENGTH ->
                                    error = context.getString(
                                        R.string
                                            .backup_encrypted_too_short,
                                        EncryptedBackupFormat
                                            .MIN_PASSWORD_LENGTH,
                                    )
                                password != confirm ->
                                    error = context.getString(
                                        R.string
                                            .backup_encrypted_mismatch,
                                    )
                                else -> {
                                    pendingExportPassword =
                                        password.toCharArray()
                                    password = ""
                                    confirm = ""
                                    showExportDialog = false
                                    exportBusy = true
                                    // Marker before picker
                                    // (v3.89): kind only,
                                    // password never stored.
                                    val opId =
                                        System.currentTimeMillis()
                                    pendingExportOperationId = opId
                                    scope.launch {
                                        // Marker truth (v3.91): if the
                                        // in-progress marker cannot land,
                                        // the picker never opens — a plain
                                        // backup must never land in an
                                        // encrypted name after process death.
                                        val marked = withContext(
                                            Dispatchers.IO,
                                        ) {
                                            backupManager
                                                ?.markExportInProgress(
                                                    encrypted = true,
                                                    startedAtMs = opId,
                                                ) == true
                                        }
                                        if (!marked) {
                                        pendingExportPassword
                                            ?.fill('\u0000')
                                        pendingExportPassword = null
                                            pendingExportOperationId = null
                                            exportBusy = false
                                            Toast.makeText(
                                                context,
                                                R.string
                                                    .backup_export_marker_failed,
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        } else {
                                            exportLauncher.launch(
                                                "music-downloader-backup" +
                                                    "-encrypted.json",
                                            )
                                        }
                                    }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            stringResource(
                                R.string.backup_export_encrypted,
                            ),
                        )
                    }
                    OutlinedButton(
                        enabled = !exportBusy,
                        onClick = {
                            pendingExportPassword?.fill('\u0000')
                            pendingExportPassword = null
                            password = ""
                            confirm = ""
                            showExportDialog = false
                            exportBusy = true
                            val opId =
                                System.currentTimeMillis()
                            pendingExportOperationId = opId
                            scope.launch {
                                // Marker truth (v3.91): if the
                                // in-progress marker cannot land,
                                // the picker never opens — a plain
                                // backup must never land in an
                                // encrypted name after process death.
                                val marked = withContext(
                                    Dispatchers.IO,
                                ) {
                                    backupManager
                                        ?.markExportInProgress(
                                            encrypted = false,
                                            startedAtMs = opId,
                                        ) == true
                                }
                                if (!marked) {
                                    pendingExportOperationId = null
                                    exportBusy = false
                                    Toast.makeText(
                                        context,
                                        R.string
                                            .backup_export_marker_failed,
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                } else {
                                    exportLauncher.launch(
                                        "music-downloader-backup.json",
                                    )
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            stringResource(R.string.backup_export_plain),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showExportDialog = false }) {
                    Text(stringResource(R.string.update_cancel))
                }
            },
        )
    }

    pendingEncryptedText?.let { envelopeText ->
        var password by remember(envelopeText) { mutableStateOf("") }
        var error by remember(envelopeText) {
            mutableStateOf<String?>(null)
        }
        var busy by remember(envelopeText) { mutableStateOf(false) }
        ResponsiveAlertDialog(
            onDismissRequest = {
                if (!busy) pendingEncryptedText = null
            },
            title = {
                Text(
                    stringResource(
                        R.string.backup_encrypted_import_title,
                    ),
                )
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        stringResource(
                            R.string.backup_encrypted_import_note,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = {
                            password = it
                            error = null
                        },
                        label = {
                            Text(
                                stringResource(
                                    R.string.backup_encrypted_password,
                                ),
                            )
                        },
                        singleLine = true,
                        enabled = !busy,
                        visualTransformation =
                            PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (busy) {
                        Text(
                            stringResource(
                                R.string.backup_encrypted_working,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color =
                                MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.semantics {
                                liveRegion = LiveRegionMode.Polite
                            },
                        )
                    }
                    error?.let { message ->
                        Text(
                            message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics {
                                liveRegion = LiveRegionMode.Polite
                            },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && password.isNotEmpty() &&
                        backupManager != null,
                    onClick = {
                        val manager = backupManager
                            ?: return@TextButton
                        val attempt = password.toCharArray()
                        password = ""
                        busy = true
                        error = null
                        scope.launch {
                            try {
                                // Unlock to a preview (v3.08):
                                // nothing is imported until the
                                // user confirms what is inside.
                                val plainText = withContext(
                                    Dispatchers.Default,
                                ) {
                                    EncryptedBackupCrypto.decrypt(
                                        envelopeText, attempt,
                                    )
                                }
                                val preview = withContext(
                                    Dispatchers.Default,
                                ) {
                                    manager.previewJson(
                                        plainText,
                                        pendingEncryptedSize,
                                    )
                                }
                                pendingEncryptedText = null
                                pendingRestore = preview to plainText
                            } catch (e: EncryptedBackupException) {
                                if (
                                    e.error ==
                                    EncryptedBackupError
                                        .WRONG_PASSWORD_OR_TAMPERED
                                ) {
                                    // Stay open for another try;
                                    // nothing was imported.
                                    error = context.getString(
                                        R.string
                                            .backup_encrypted_wrong_password,
                                    )
                                } else {
                                    pendingEncryptedText = null
                                    summary =
                                        encryptedErrorText(e.error)
                                }
                            } catch (e: CancellationException) {
                                // Cancellation is not a backup
                                // failure (v4.41): rethrow, never
                                // show it as an error summary.
                                throw e
                            } catch (e: Exception) {
                                pendingEncryptedText = null
                                summary = backupErrorText(context, e)
                            } finally {
                                attempt.fill('\u0000')
                                busy = false
                            }
                        }
                    },
                ) {
                    Text(
                        stringResource(
                            R.string.backup_encrypted_unlock_preview,
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !busy,
                    onClick = { pendingEncryptedText = null },
                ) {
                    Text(stringResource(R.string.update_cancel))
                }
            },
        )
    }

    summary?.let { text ->
        ResponsiveAlertDialog(
            onDismissRequest = {
                summary = null
                summaryMissingPlan = null
            },
            title = { Text(stringResource(R.string.backup_restore_summary)) },
            text = {
                Column(
                    verticalArrangement =
                        Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text,
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                    )
                    // v4.34 opt-in offer: only for the
                    // summary this plan was computed from,
                    // only when something is honestly
                    // downloadable. Exclusions are said
                    // here too when nothing can be offered,
                    // so a missing count with no button is
                    // never a silent dead end.
                    val plan = summaryMissingPlan
                        ?.takeIf { it.first == text }
                        ?.second
                    if (plan != null && plan.total > 0) {
                        Button(
                            enabled = !missingDownloadBusy,
                            onClick = {
                                showMissingConfirm = true
                            },
                        ) {
                            Text(
                                stringResource(
                                    R.string
                                        .backup_missing_download_offer,
                                    plan.total,
                                ),
                            )
                        }
                    } else if (plan != null &&
                        plan.excludedCount > 0
                    ) {
                        MissingExclusionLines(plan)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        summary = null
                        summaryMissingPlan = null
                    },
                ) { Text(stringResource(R.string.update_ok)) }
            },
            dismissButton = {
                val journal = summaryUndoJournal
                if (journal != null && backupManager != null) {
                    TextButton(
                        // v4.34: no undo mid-batch while the
                        // missing downloads are being handed
                        // to the engine. v4.42: nor while an
                        // import/undo is already running.
                        enabled = !missingDownloadBusy &&
                            !restoreBusy,
                        onClick = {
                            val manager = backupManager
                            summary = null
                            summaryUndoJournal = null
                            summaryMissingPlan = null
                            restoreBusy = true
                            scope.launch {
                                try {
                                    val result =
                                        manager.undoRestore(journal)
                                    refreshSettingsUi()
                                    summary = context.getString(
                                        R.string.backup_undo_summary,
                                        result.songsRestored,
                                        result.lyricsRestored,
                                        result.bookmarksRemoved,
                                        result.librariesRemoved,
                                        result.linksRemoved,
                                        result.settingsRestored,
                                        result.keptNewerChanges,
                                    ) + if (
                                        result
                                            .podcastTogglesRestored > 0
                                    ) {
                                        "\n" + context.getString(
                                            R.string
                                                .backup_undo_summary_podcast_toggles,
                                            result
                                                .podcastTogglesRestored,
                                        )
                                    } else {
                                        ""
                                    } + if (result.artworkRestored > 0) {
                                        "\n" + context.getString(
                                            R.string
                                                .backup_undo_summary_artwork,
                                            result.artworkRestored,
                                        )
                                    } else {
                                        ""
                                    }
                                } catch (e: CancellationException) {
                                    // Cancellation is not a backup
                                    // failure (v4.41): rethrow, never
                                    // show it as an error summary.
                                    throw e
                                } catch (e: Exception) {
                                    summary = backupErrorText(context, e)
                                } finally {
                                    restoreBusy = false
                                }
                            }
                        },
                    ) { Text(stringResource(R.string.backup_undo)) }
                }
            },
        )
    }

    // Missing-download confirm (v4.34): exact count,
    // per-section counts, every exclusion said plainly,
    // and the honest limits before anything is queued.
    // Nothing downloads from the summary button alone.
    val confirmPlan = if (showMissingConfirm) {
        summaryMissingPlan?.second
    } else {
        null
    }
    confirmPlan?.let { plan ->
        ResponsiveAlertDialog(
            onDismissRequest = { showMissingConfirm = false },
            title = {
                Text(
                    stringResource(
                        R.string.backup_missing_download_title,
                    ),
                )
            },
            text = {
                Column(
                    verticalArrangement =
                        Arrangement.spacedBy(6.dp),
                    modifier = Modifier.semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
                ) {
                    Text(
                        stringResource(
                            R.string
                                .backup_missing_download_count,
                            plan.total,
                        ),
                    )
                    ContentCategory.entries.forEach { category ->
                        val count = plan.countFor(category)
                        if (count > 0) {
                            Text(
                                stringResource(
                                    R.string
                                        .backup_missing_download_category,
                                    stringResource(
                                        category.labelRes,
                                    ),
                                    count,
                                ),
                            )
                        }
                    }
                    MissingExclusionLines(plan)
                    if (plan.aiTagCount > 0) {
                        Text(
                            stringResource(
                                R.string
                                    .backup_missing_download_ai_tag,
                                plan.aiTagCount,
                            ),
                        )
                    }
                    Text(
                        stringResource(
                            R.string
                                .backup_missing_download_truth,
                        ),
                        style = MaterialTheme.typography
                            .bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = missingDownloadHandler != null &&
                        !missingDownloadBusy,
                    onClick = {
                        val handler = missingDownloadHandler
                            ?: return@TextButton
                        // One tap, one batch: busy guards
                        // the double-tap, and the offer is
                        // spent once confirmed.
                        missingDownloadBusy = true
                        showMissingConfirm = false
                        scope.launch {
                            try {
                                val outcomes = withContext(
                                    Dispatchers.Default,
                                ) {
                                    handler(plan)
                                }
                                summary = null
                                summaryMissingPlan = null
                                missingOutcome = outcomes
                            } catch (e: CancellationException) {
                                // Cancellation is not a backup
                                // failure (v4.41): rethrow, never
                                // show it as an error summary.
                                throw e
                            } catch (e: Exception) {
                                summaryMissingPlan = null
                                summary = context.getString(
                                    R.string
                                        .backup_failed_plain,
                                )
                            } finally {
                                missingDownloadBusy = false
                            }
                        }
                    },
                ) {
                    Text(
                        stringResource(
                            R.string
                                .backup_missing_download_start,
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !missingDownloadBusy,
                    onClick = { showMissingConfirm = false },
                ) {
                    Text(stringResource(R.string.update_cancel))
                }
            },
        )
    }

    // Missing-download outcome (v4.34): queued / held /
    // already / not-started, exactly as the engine
    // answered. Held by a gate is said as held, never
    // folded into "queued".
    missingOutcome?.let { outcomes ->
        ResponsiveAlertDialog(
            onDismissRequest = { missingOutcome = null },
            title = {
                Text(
                    stringResource(
                        R.string
                            .backup_missing_download_outcome_title,
                    ),
                )
            },
            text = {
                Column(
                    verticalArrangement =
                        Arrangement.spacedBy(6.dp),
                    modifier = Modifier.semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
                ) {
                    if (outcomes.queued > 0) {
                        Text(
                            stringResource(
                                R.string
                                    .backup_missing_download_outcome_queued,
                                outcomes.queued,
                            ),
                        )
                    }
                    if (outcomes.held > 0) {
                        Text(
                            stringResource(
                                R.string
                                    .backup_missing_download_outcome_held,
                                outcomes.held,
                            ),
                        )
                    }
                    if (outcomes.already > 0) {
                        Text(
                            stringResource(
                                R.string
                                    .backup_missing_download_outcome_already,
                                outcomes.already,
                            ),
                        )
                    }
                    if (outcomes.notStarted > 0) {
                        Text(
                            stringResource(
                                R.string
                                    .backup_missing_download_outcome_not_started,
                                outcomes.notStarted,
                            ),
                        )
                    }
                    Text(
                        stringResource(
                            R.string
                                .backup_missing_download_reimport_note,
                        ),
                        style = MaterialTheme.typography
                            .bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { missingOutcome = null },
                ) {
                    Text(stringResource(R.string.update_ok))
                }
            },
        )
    }

    // Restore preview (v3.08): size, date and exact counts before
    // anything changes; cancel leaves the phone untouched.
    pendingRestore?.let { (preview, restoreText) ->
        ResponsiveAlertDialog(
            onDismissRequest = { pendingRestore = null },
            title = {
                Text(stringResource(R.string.backup_preview_title))
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        stringResource(R.string.backup_preview_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                    Text(
                        stringResource(
                            if (preview.integrityVerified) {
                                R.string.backup_integrity_verified
                            } else {
                                R.string.backup_integrity_legacy
                            },
                        ),
                    )
                    Text(
                        stringResource(
                            R.string.backup_preview_size,
                            formatFileSize(preview.fileSizeBytes),
                        ),
                    )
                    Text(
                        if (preview.exportedAt > 0L) {
                            stringResource(
                                R.string.backup_preview_exported,
                                DateFormat.getDateTimeInstance(
                        DateFormat.DEFAULT,
                        DateFormat.DEFAULT,
                        EffectiveAppLanguage.locale(),
                    )
                                    .format(Date(preview.exportedAt)),
                            )
                        } else {
                            stringResource(
                                R.string
                                    .backup_preview_exported_unknown,
                            )
                        },
                    )
                    Text(
                        stringResource(
                            R.string.backup_preview_songs,
                            preview.totalSongs,
                            preview.presentSongs,
                            preview.missingSongs,
                        ),
                    )
                    if (preview
                            .droppedUnknownCategorySongs > 0
                    ) {
                        Text(
                            stringResource(
                                R.string
                                    .backup_preview_unknown_category,
                                preview
                                    .droppedUnknownCategorySongs,
                            ),
                            color = MaterialTheme.colorScheme
                                .error,
                        )
                    }
                    if (preview
                            .droppedUnknownCategoryBookmarks > 0
                    ) {
                        Text(
                            stringResource(
                                R.string
                                    .backup_preview_unknown_bookmarks,
                                preview
                                    .droppedUnknownCategoryBookmarks,
                            ),
                            color = MaterialTheme.colorScheme
                                .error,
                        )
                    }
                    Text(
                        stringResource(
                            R.string.backup_preview_favourites,
                            preview.favouritesToRestore,
                        ),
                    )
                    Text(
                        stringResource(
                            R.string.backup_preview_categories,
                            preview.categoriesToApply,
                            preview.categoryConflictsKept,
                        ),
                    )
                    Text(
                        stringResource(
                            R.string.backup_preview_lyrics,
                            preview.lyricsToRestore,
                            preview.lyricsKeptExisting,
                        ),
                    )
                    Text(
                        stringResource(
                            R.string.backup_preview_bookmarks,
                            preview.bookmarksToAdd,
                        ),
                    )
                    // v4.36: fill-only details are a real
                    // change; the preview counts them with
                    // the import's own policies.
                    Text(
                        stringResource(
                            R.string.backup_preview_metadata,
                            preview.metadataToRestore,
                        ),
                    )
                    if (preview.lyricsForMissingSongs > 0) {
                        Text(
                            stringResource(
                                R.string
                                    .backup_preview_missing_lyrics,
                                preview.lyricsForMissingSongs,
                            ),
                        )
                    }
                    if (preview.bookmarksForMissingSongs > 0) {
                        Text(
                            stringResource(
                                R.string
                                    .backup_preview_missing_bookmarks,
                                preview.bookmarksForMissingSongs,
                            ),
                        )
                    }
                    Text(
                        stringResource(
                            R.string
                                .backup_preview_podcast_subscriptions,
                            preview.podcastSubscriptionsToAdd,
                        ),
                    )
                    if (preview.podcastSubscriptionsToAdd > 0 ||
                        preview
                            .podcastSubscriptionsToRestrict > 0
                    ) {
                        // Undo disclosure (v3.75, restrict
                        // case v4.43): subscriptions are
                        // never removed by undo, and a
                        // restrict-only restore still
                        // offers undo for the toggles.
                        Text(
                            stringResource(
                                R.string
                                    .backup_preview_podcast_undo_note,
                            ),
                        )
                    }
                    if (preview.podcastSubscriptionsOverflow > 0) {
                        Text(
                            stringResource(
                                R.string
                                    .backup_preview_podcast_overflow,
                                preview
                                    .podcastSubscriptionsOverflow,
                            ),
                            color = MaterialTheme.colorScheme
                                .error,
                        )
                    }
                    if (preview.podcastAutoDownloadToAdd > 0) {
                        Text(
                            stringResource(
                                R.string
                                    .backup_preview_podcast_auto_download,
                                preview.podcastAutoDownloadToAdd,
                            ),
                        )
                    }
                    if (preview.podcastSubscriptionsToRestrict > 0) {
                        // Restrictive merge truth (v4.42):
                        // existing subscriptions tightened,
                        // queued auto episodes dequeued —
                        // said before confirming, not after.
                        Text(
                            stringResource(
                                R.string
                                    .backup_preview_podcast_restricted,
                                preview
                                    .podcastSubscriptionsToRestrict,
                            ),
                        )
                    }
                    if (preview.duplicateSongRowsMerged > 0 ||
                        preview.duplicateLibraryRowsMerged > 0
                    ) {
                        Text(
                            stringResource(
                                R.string
                                    .backup_preview_duplicates_merged,
                                preview.duplicateSongRowsMerged,
                                preview
                                    .duplicateLibraryRowsMerged,
                            ),
                        )
                    }
                    if (preview.smartPlaylistsOverflow > 0) {
                        Text(
                            stringResource(
                                R.string
                                    .backup_preview_smart_overflow,
                                preview.smartPlaylistsOverflow,
                            ),
                        )
                    }
                    if (preview.radioFavouritesOverflow > 0) {
                        Text(
                            stringResource(
                                R.string
                                    .backup_preview_radio_overflow,
                                preview.radioFavouritesOverflow,
                            ),
                        )
                    }
                    Text(
                        stringResource(
                            R.string.backup_preview_playlists,
                            preview.totalLibraries,
                            preview.librariesToCreate,
                            preview.linksToAdd,
                        ),
                    )
                    Text(
                        stringResource(
                            R.string.backup_preview_settings,
                            preview.settingsPresent,
                            preview.settingsThatWillChange,
                        ),
                    )
                    // v4.36: frequency travels, the folder
                    // never does — if automatic backup will
                    // be on but this phone has no folder (or
                    // lost its permission), say a folder
                    // still needs choosing before confirming.
                    if (preview.autoBackupOnAfterRestore &&
                        (autoFolderUri.isBlank() ||
                            autoPermissionLost)
                    ) {
                        Text(
                            stringResource(
                                R.string
                                    .backup_auto_backup_folder_pending,
                            ),
                            color = MaterialTheme.colorScheme
                                .error,
                            modifier = Modifier.semantics {
                                liveRegion =
                                    LiveRegionMode.Polite
                            },
                        )
                    }
                    if (preview.changesNothing) {
                        Text(
                            stringResource(
                                R.string.backup_preview_nothing,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = backupManager != null &&
                        !restoreBusy,
                    onClick = {
                        val manager = backupManager
                            ?: return@TextButton
                        if (restoreBusy) return@TextButton
                        pendingRestore = null
                        restoreBusy = true
                        scope.launch {
                            try {
                                val result = withContext(
                                    Dispatchers.Default,
                                ) {
                                    manager.importJson(restoreText)
                                }
                                showImportSummary(result)
                            } catch (e: CancellationException) {
                                // Cancellation is not a backup
                                // failure (v4.41): rethrow, never
                                // show it as an error summary.
                                throw e
                            } catch (e: Exception) {
                                summary = backupErrorText(context, e)
                            } finally {
                                restoreBusy = false
                            }
                        }
                    },
                ) {
                    Text(
                        stringResource(R.string.backup_preview_confirm),
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRestore = null }) {
                    Text(stringResource(R.string.update_cancel))
                }
            },
        )
    }

    if (showUndoConfirm) {
        ResponsiveAlertDialog(
            onDismissRequest = { showUndoConfirm = false },
            title = { Text(stringResource(R.string.backup_undo_title)) },
            text = {
                Text(
                    stringResource(R.string.backup_undo_note),
                    modifier = Modifier.semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
                )
            },
            confirmButton = {
                TextButton(
                    enabled = backupManager != null &&
                        !restoreBusy,
                    onClick = {
                        val manager = backupManager
                            ?: return@TextButton
                        if (restoreBusy) return@TextButton
                        showUndoConfirm = false
                        restoreBusy = true
                        scope.launch {
                            try {
                                val journal = manager.pendingUndoJournal()
                                if (journal != null) {
                                    val result =
                                        manager.undoRestore(journal)
                                    refreshSettingsUi()
                                    summaryUndoJournal = null
                                    summary = context.getString(
                                        R.string.backup_undo_summary,
                                        result.songsRestored,
                                        result.lyricsRestored,
                                        result.bookmarksRemoved,
                                        result.librariesRemoved,
                                        result.linksRemoved,
                                        result.settingsRestored,
                                        result.keptNewerChanges,
                                    ) + if (
                                        result
                                            .podcastTogglesRestored > 0
                                    ) {
                                        "\n" + context.getString(
                                            R.string
                                                .backup_undo_summary_podcast_toggles,
                                            result
                                                .podcastTogglesRestored,
                                        )
                                    } else {
                                        ""
                                    } + if (result.artworkRestored > 0) {
                                        "\n" + context.getString(
                                            R.string
                                                .backup_undo_summary_artwork,
                                            result.artworkRestored,
                                        )
                                    } else {
                                        ""
                                    }
                                } else {
                                    undoAvailable = false
                                }
                            } catch (e: CancellationException) {
                                // Cancellation is not a backup
                                // failure (v4.41): rethrow, never
                                // show it as an error summary.
                                throw e
                            } catch (e: Exception) {
                                summary = backupErrorText(context, e)
                            } finally {
                                restoreBusy = false
                            }
                        }
                    },
                ) {
                    Text(stringResource(R.string.backup_undo_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showUndoConfirm = false }) {
                    Text(stringResource(R.string.update_cancel))
                }
            },
        )
    }
}

/**
 * One scheduler time (window/quiet start or end) with steppers:
 * -1h, -15m, the time, +15m, +1h. Wraps past midnight, matching
 * [DownloadScheduler.sanitizeMinute].
 */
/**
 * The three honest exclusion lines of the missing-
 * download offer (v4.34), shared by the summary (when
 * nothing can be offered) and the confirm dialog.
 * Only non-zero buckets speak.
 */
@Composable
private fun MissingExclusionLines(
    plan: BackupMissingDownloadPlan,
) {
    if (plan.notDownloadableCount > 0) {
        Text(
            stringResource(
                R.string
                    .backup_missing_download_not_downloadable,
                plan.notDownloadableCount,
            ),
        )
    }
    if (plan.tombstonedCount > 0) {
        Text(
            stringResource(
                R.string.backup_missing_download_tombstoned,
                plan.tombstonedCount,
            ),
        )
    }
    if (plan.heldUnreadableCount > 0) {
        // Fail-closed reason (v4.42): the removed-AI
        // record could not be read, so these are held,
        // never offered on a guess.
        Text(
            stringResource(
                R.string
                    .backup_missing_download_held_unreadable,
                plan.heldUnreadableCount,
            ),
        )
    }
    if (plan.unknownCategoryCount > 0) {
        Text(
            stringResource(
                R.string
                    .backup_missing_download_unknown_category,
                plan.unknownCategoryCount,
            ),
        )
    }
}

/**
 * v4.33: backup failures show localized text chosen by
 * the typed [BackupErrorCode], never the raw English
 * exception message (v4.01 covered corrupt only; too-large,
 * newer-version, invalid, verification and generic now
 * map the same way). The raw message stays in
 * diagnostics/code only.
 */
private fun backupErrorText(
    context: android.content.Context,
    e: Exception,
): String = when (backupErrorCodeOf(e)) {
    BackupErrorCode.TOO_LARGE ->
        context.getString(R.string.backup_too_large)
    BackupErrorCode.NEWER_VERSION ->
        context.getString(R.string.backup_newer_version)
    BackupErrorCode.INVALID_FILE ->
        context.getString(R.string.backup_invalid_file)
    BackupErrorCode.CORRUPT ->
        context.getString(R.string.backup_corrupt_toast)
    BackupErrorCode.VERIFICATION_FAILED ->
        context.getString(R.string.backup_verification_failed)
    // v4.36: the exact over-cap count, never a generic
    // failure — and nothing was deleted to make room.
    BackupErrorCode.PODCAST_SUBSCRIPTIONS_OVER_CAP ->
        context.getString(
            R.string.backup_podcast_subscriptions_over_cap,
            (e as? BackupException)?.detailCount ?: 500,
        )
    BackupErrorCode.GENERIC ->
        context.getString(R.string.backup_failed_plain)
}

/** Export twin of [backupErrorText]: same typed mapping. */
private fun backupExportErrorText(
    context: android.content.Context,
    e: Exception,
): String = when (backupErrorCodeOf(e)) {
    BackupErrorCode.TOO_LARGE ->
        context.getString(R.string.backup_export_too_large)
    BackupErrorCode.VERIFICATION_FAILED ->
        context.getString(R.string.backup_verification_failed)
    BackupErrorCode.PODCAST_SUBSCRIPTIONS_OVER_CAP ->
        context.getString(
            R.string.backup_podcast_subscriptions_over_cap,
            (e as? BackupException)?.detailCount ?: 500,
        )
    else -> context.getString(R.string.backup_export_failed_plain)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SchedulerTimeRow(
    label: String,
    minute: Int,
    onChange: (Int) -> Unit,
) {
    val context = LocalContext.current
    val timeText = DownloadScheduler.formatMinute(minute)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = "$label · $timeText",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.semantics {
                contentDescription = context.getString(
                    R.string.scheduler_a11y_time, label, timeText,
                )
            },
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(
                -60 to R.string.scheduler_minus_60,
                -15 to R.string.scheduler_minus_15,
                15 to R.string.scheduler_plus_15,
                60 to R.string.scheduler_plus_60,
            ).forEach { (delta, labelRes) ->
                val deltaLabel = stringResource(labelRes)
                OutlinedButton(
                    onClick = {
                        onChange(
                            DownloadScheduler.sanitizeMinute(
                                minute + delta,
                            ),
                        )
                    },
                    modifier = Modifier.semantics {
                        contentDescription = "$label $deltaLabel"
                    },
                ) { Text(deltaLabel) }
            }
        }
    }
}
