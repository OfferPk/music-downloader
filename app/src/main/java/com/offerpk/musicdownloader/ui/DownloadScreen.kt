package com.offerpk.musicdownloader.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.focusable
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.ai.AiDailySongsWork
import com.offerpk.musicdownloader.data.EffectiveAppLanguage
import com.offerpk.musicdownloader.data.SettingsResetGroup
import com.offerpk.musicdownloader.data.SettingsResetPolicy
import com.offerpk.musicdownloader.data.SettingsResetResyncPolicy
import com.offerpk.musicdownloader.data.SettingsResetStore
import com.offerpk.musicdownloader.download.PodcastSubscriptionManager
import com.offerpk.musicdownloader.download.PodcastDownloadManager
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.data.SharedFileGuard
import com.offerpk.musicdownloader.playback.parseSmartShuffleSeed
import com.offerpk.musicdownloader.download.DownloadState
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.download.BatchIntakeResult
import com.offerpk.musicdownloader.download.BatchLinkIntake
import com.offerpk.musicdownloader.download.BatchLinkReason
import com.offerpk.musicdownloader.download.BatchLinkStatus
import com.offerpk.musicdownloader.download.BatchPlatform
import com.offerpk.musicdownloader.download.DownloadQualityPolicy
import com.offerpk.musicdownloader.download.DownloadViewModel
import com.offerpk.musicdownloader.download.LinkDoctorPolicy
import com.offerpk.musicdownloader.download.LinkDoctorState
import com.offerpk.musicdownloader.download.PasteAutoDownloadDecision
import com.offerpk.musicdownloader.download.PasteAutoDownloadPolicy
import com.offerpk.musicdownloader.download.PlaylistPreviewPolicy
import com.offerpk.musicdownloader.download.PlaylistPreviewState
import com.offerpk.musicdownloader.download.PlaylistQueueState
import com.offerpk.musicdownloader.download.CookiePlatform
import com.offerpk.musicdownloader.download.YtdlpUpdateState
import com.offerpk.musicdownloader.MusicApp
import com.offerpk.musicdownloader.download.StorageSafety
import com.offerpk.musicdownloader.download.ThumbnailCache
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.offerpk.musicdownloader.update.UpdateState
import com.offerpk.musicdownloader.update.UpdateViewModel

@OptIn(
    ExperimentalFoundationApi::class,
    ExperimentalLayoutApi::class,
)
@Composable
fun DownloadScreen(
    viewModel: DownloadViewModel,
    updateViewModel: UpdateViewModel,
    settings: SettingsStore,
    sharedLink: String? = null,
    autoDownloadShared: Boolean = false,
    onSharedLinkConsumed: () -> Unit = {},
    onOpenLibrary: () -> Unit,
    onPlaySongId: (Long) -> Unit = {},
    onCleanupBroken: () -> Unit = {},
    onOpenDownloads: () -> Unit = {},
    onOpenDiagnostics: () -> Unit = {},
    onOpenToolsHub: () -> Unit = {},
    /** World Live Radio front door (v3.67); navigation only. */
    onOpenWorldRadio: () -> Unit = {},
    onBatchDownload: (BatchIntakeResult) -> Unit = {},
    onPasteAutoDownload: (BatchIntakeResult) -> Unit = onBatchDownload,
    backupManager: com.offerpk.musicdownloader.data.BackupManager? = null,
    themeConfig: ThemeStudioConfig = ThemeStudioConfig.DEFAULT,
    onThemeConfigChange: (ThemeStudioConfig) -> Unit = {},
    /**
     * Exact landing (v3.70): a growing nonce asking this
     * screen to scroll the Gemini/AI settings card into
     * view once, then consume the request. 0 = no request.
     * Navigation only; no setting changes by landing.
     */
    geminiSettingsRequest: Int = 0,
    onGeminiSettingsRequestConsumed: () -> Unit = {},
    /** Exact anchor landing (v3.84): anchor + nonce. */
    downloadAnchorRequest: Pair<DownloadAnchor, Int>? = null,
    onDownloadAnchorConsumed: () -> Unit = {},
    /** Back-to-hub door, only after a hub anchor landing. */
    showBackToHub: Boolean = false,
    onBackToHub: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    val ready by viewModel.engineReady.collectAsState()
    val ytdlpVersion by viewModel.ytdlpVersion.collectAsState()
    val ytdlpUpdateState by viewModel.ytdlpUpdateState.collectAsState()
    val cookieSummary by viewModel.cookieSummary.collectAsState()
    // v4.26: expiry/counts refresh when the screen opens,
    // not only when a download happens to ask.
    LaunchedEffect(Unit) { viewModel.refreshCookieSummary() }
    var cookieMessage by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmClearCookies by rememberSaveable { mutableStateOf(false) }
    // v4.30: import/clear run on IO; buttons wait honestly.
    var cookieBusy by rememberSaveable { mutableStateOf(false) }
    val cookieImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null && !cookieBusy) {
            cookieBusy = true
            viewModel.importCookiesAsync(uri) { ok ->
                cookieBusy = false
                cookieMessage = if (ok) "ok" else "bad"
            }
        }
    }
    val quality by viewModel.quality.collectAsState()
    // Per-section quality (v4.58): the selector edits
    // one section at a time; each keeps its own key.
    val sectionQualities by
        viewModel.sectionQualities.collectAsState()
    var qualitySectionName by rememberSaveable {
        mutableStateOf(ContentCategory.SONGS.name)
    }
    val qualitySection = ContentCategory.entries
        .firstOrNull { it.name == qualitySectionName }
        ?: ContentCategory.SONGS
    val sectionQuality = sectionQualities[qualitySection]
        ?: quality
    val updateState by updateViewModel.state.collectAsState()
    val geminiSettingsAnchor = remember { BringIntoViewRequester() }
    val downloadAnchors = remember {
        DownloadAnchor.entries.associateWith {
            BringIntoViewRequester()
        }
    }
    val anchorFocus = remember {
        DownloadAnchor.entries.associateWith { FocusRequester() }
    }
    fun anchorModifier(anchor: DownloadAnchor): Modifier =
        Modifier
            .bringIntoViewRequester(downloadAnchors.getValue(anchor))
            .focusRequester(anchorFocus.getValue(anchor))
            .focusable()
    LaunchedEffect(downloadAnchorRequest) {
        val request = downloadAnchorRequest
        if (request != null) {
            delay(60)
            runCatching {
                downloadAnchors.getValue(request.first)
                    .bringIntoView()
            }
            // TalkBack focus lands on the section too (v3.85);
            // encrypted anchor focuses its Export button only,
            // the password dialog never auto-opens.
            runCatching {
                anchorFocus.getValue(request.first).requestFocus()
            }
            onDownloadAnchorConsumed()
        }
    }
    LaunchedEffect(geminiSettingsRequest) {
        if (geminiSettingsRequest > 0) {
            // Let the card lay out, then land exactly on it.
            delay(60)
            runCatching { geminiSettingsAnchor.bringIntoView() }
            onGeminiSettingsRequestConsumed()
        }
    }

    var url by rememberSaveable { mutableStateOf("") }
    val clipboardManager = LocalClipboardManager.current

    // Batch intake: the one category choice for the whole pasted
    // batch ("AUTO" = classify each link; otherwise Songs/Naat/
    // Qawwali is preserved for every queued link in the batch).
    var batchCategoryName by rememberSaveable { mutableStateOf("AUTO") }
    val batchCategory = ContentCategory.entries
        .firstOrNull { it.name == batchCategoryName }
    val intake = remember(url, batchCategory) {
        BatchLinkIntake.parse(url, batchCategory)
    }
    val showBatchPreview = intake.items.size > 1 || intake.hasProblems ||
        intake.truncatedCount > 0

    // Link Doctor (v4.60 slice B): one ready link gets
    // a preflight card before Download — kind, length,
    // exact-section duplicate mark, format truth and
    // live/upcoming/wrong-section warnings that never
    // block. Multi-link pastes keep the batch card;
    // problem links keep their batch wording.
    val doctorItem = intake.items.singleOrNull()
        ?.takeIf {
            it.status == BatchLinkStatus.READY &&
                it.normalizedUrl != null
        }
    val doctorUrl = doctorItem?.normalizedUrl
    val linkDoctor by viewModel.linkDoctor.collectAsState()
    val doctorInspection = (linkDoctor as?
        LinkDoctorState.Ready)
        ?.takeIf { it.url == doctorUrl }?.inspection
    val doctorChecking = (linkDoctor as?
        LinkDoctorState.Loading)?.url == doctorUrl &&
        doctorUrl != null
    // Auto-check once the link settles, only while no
    // download is running — paste-to-download and the
    // download path itself are never delayed or
    // blocked by the doctor. Playlist links are
    // judged in the playlist preview instead.
    LaunchedEffect(doctorUrl, ready) {
        val target = doctorUrl ?: return@LaunchedEffect
        if (!ready) return@LaunchedEffect
        if (LinkDoctorPolicy.urlKind(target) ==
            LinkDoctorPolicy.Kind.PLAYLIST
        ) return@LaunchedEffect
        delay(800)
        if (state is DownloadState.Downloading ||
            state is DownloadState.FetchingInfo
        ) return@LaunchedEffect
        viewModel.inspectLink(target)
    }

    // Paste-to-download (v3.62): an explicit paste of one complete
    // YouTube/TikTok link queues it by itself — no Download tap.
    // Typing, restored text and opening the screen never start
    // anything; the pure policy decides, the existing routing and
    // engines keep every duplicate/gate/category rule.
    var pasteMessageRes by rememberSaveable { mutableStateOf<Int?>(null) }
    var pendingPaste by remember { mutableStateOf<String?>(null) }
    var pendingNeedsSettle by remember { mutableStateOf(false) }
    var lastPasteKey by remember { mutableStateOf<String?>(null) }
    var lastPasteAtMs by remember { mutableStateOf(0L) }

    fun submitPaste(text: String) {
        when (val decision = PasteAutoDownloadPolicy.decide(
            text = text,
            category = batchCategory,
            lastSubmittedKey = lastPasteKey,
            lastSubmittedAtMs = lastPasteAtMs,
        )) {
            is PasteAutoDownloadDecision.Start -> {
                lastPasteKey =
                    PasteAutoDownloadPolicy.submittedKey(decision)
                lastPasteAtMs = System.currentTimeMillis()
                onPasteAutoDownload(decision.intake)
                pasteMessageRes = R.string.paste_auto_started
            }
            is PasteAutoDownloadDecision.OpenPlaylistPreview -> {
                viewModel.previewPlaylist(
                    decision.url,
                    PlaylistPreviewPolicy
                        .lockedSection(batchCategory),
                )
                pasteMessageRes = null
            }
            PasteAutoDownloadDecision.Duplicate ->
                pasteMessageRes = R.string.share_already_queued
            PasteAutoDownloadDecision.Invalid ->
                pasteMessageRes = R.string.paste_auto_invalid
            PasteAutoDownloadDecision.ManualOnly ->
                pasteMessageRes = R.string.paste_auto_manual
            PasteAutoDownloadDecision.BatchPreview ->
                pasteMessageRes = null
            PasteAutoDownloadDecision.Ignore ->
                pasteMessageRes = null
        }
    }

    // A field paste settles briefly so immediate editing cancels it;
    // a Paste-button paste is explicit and runs at once. Either way
    // an explicit paste waits for the engine, and changing the
    // field before then cancels the pending intent.
    LaunchedEffect(pendingPaste, ready, url) {
        val pending = pendingPaste ?: return@LaunchedEffect
        if (url != pending) {
            pendingPaste = null
            return@LaunchedEffect
        }
        if (pendingNeedsSettle) delay(400)
        if (url != pending) return@LaunchedEffect
        if (!ready) {
            pasteMessageRes = R.string.paste_auto_waiting
            return@LaunchedEffect
        }
        pendingPaste = null
        pendingNeedsSettle = false
        submitPaste(pending)
    }

    // A share from the YouTube app: prefill the link field, and start
    // the download by itself (sharing to a downloader is explicit
    // intent). Waits for the engine to be ready and for a free slot —
    // the effect re-runs when ready/state change, so a share that lands
    // while a download is running starts when that download finishes.
    // A share with no YouTube URL in it is only prefilled, never started.
    LaunchedEffect(sharedLink, ready, state) {
        val shared = sharedLink ?: return@LaunchedEffect
        url = shared
        if (!autoDownloadShared) {
            onSharedLinkConsumed()
            return@LaunchedEffect
        }
        if (!ready) return@LaunchedEffect
        if (state is DownloadState.Downloading ||
            state is DownloadState.FetchingInfo
        ) return@LaunchedEffect
        viewModel.download(shared)
        onSharedLinkConsumed()
    }

    var btAutoplay by rememberSaveable { mutableStateOf(settings.bluetoothAutoplay) }
    var carOpenOnConnect by rememberSaveable {
        mutableStateOf(settings.carModeOpenOnBluetooth)
    }
    var autoResume by rememberSaveable { mutableStateOf(settings.autoResume) }
    var autoStartShare by rememberSaveable {
        mutableStateOf(settings.autoStartShareDownloads)
    }
    var smartShuffle by rememberSaveable {
        mutableStateOf(settings.smartShuffleEnabled)
    }
    var smartShuffleFixedSeed by rememberSaveable {
        mutableStateOf(settings.smartShuffleFixedSeedEnabled)
    }
    var smartShuffleSeedText by rememberSaveable {
        mutableStateOf(settings.smartShuffleSeed.toString())
    }

    // Settings group reset + undo (v4.37): allow-list only
    // (SettingsResetPolicy); the snapshot lives in memory
    // for the undo window, never on disk or in backup.
    val resetContext =
        androidx.compose.ui.platform.LocalContext.current
    var confirmResetGroup by remember {
        mutableStateOf<SettingsResetGroup?>(null)
    }
    var resetBanner by remember {
        mutableStateOf<SettingsResetBanner?>(null)
    }
    // Recompose keys: the AI card and the network/backup
    // section hold their own switch state, so a reset or
    // undo remounts exactly the affected section and it
    // re-reads the stored values. Nothing else remounts.
    var aiSettingsNonce by remember { mutableStateOf(0) }
    var networkSettingsNonce by remember { mutableStateOf(0) }
    LaunchedEffect(resetBanner) {
        if (resetBanner != null) {
            // v4.39: 15s undo window (was 5s inline).
            delay(SettingsResetPolicy.UNDO_WINDOW_MS)
            resetBanner = null
        }
    }

    fun refreshSettingsUi(
        group: SettingsResetGroup,
        snapshot: Map<String, Any?>,
        resetting: Boolean,
    ) {
        // Rows on this screen re-read their stored values.
        btAutoplay = settings.bluetoothAutoplay
        carOpenOnConnect = settings.carModeOpenOnBluetooth
        autoResume = settings.autoResume
        autoStartShare = settings.autoStartShareDownloads
        smartShuffle = settings.smartShuffleEnabled
        smartShuffleFixedSeed =
            settings.smartShuffleFixedSeedEnabled
        smartShuffleSeedText =
            settings.smartShuffleSeed.toString()
        when (group) {
            SettingsResetGroup.DOWNLOADS_NETWORK -> {
                // Quality state lives in the view model;
                // refreshQualities re-reads global + the
                // three section keys without writing, so
                // reset/undo absence stays exact (v4.58).
                viewModel.refreshQualities()
                val materialised = listOf(
                    "audio_format", "download_quality",
                    "download_quality_songs",
                    "download_quality_naat",
                    "download_quality_qawwali",
                ).filter { resetting || it !in snapshot }
                if (materialised.isNotEmpty()) {
                    SettingsResetStore.removeRaw(
                        resetContext, materialised,
                    )
                }
                networkSettingsNonce++
                // v4.40: reset/undo restrictions
                // apply live, same as backup restore.
                runCatching {
                    PodcastDownloadManager
                        .pauseActiveIfMetered()
                }
                runCatching {
                    (resetContext.applicationContext
                        as? com.offerpk.musicdownloader
                            .MusicApp)?.onScheduleWake()
                }
            }
            SettingsResetGroup.AI -> aiSettingsNonce++
            SettingsResetGroup.PODCAST_UI -> {
                // Theme applies live through the caller,
                // which also saves it; absence is restored
                // after, exactly like quality above.
                onThemeConfigChange(
                    if (resetting) {
                        ThemeStudioConfig.DEFAULT
                    } else {
                        ThemeStudioConfig.decode(
                            snapshot["theme_studio_v1"]
                                as? String ?: "",
                        )
                    },
                )
                if (resetting ||
                    "theme_studio_v1" !in snapshot
                ) {
                    SettingsResetStore.removeRaw(
                        resetContext,
                        listOf("theme_studio_v1"),
                    )
                }
            }
            SettingsResetGroup.PLAYBACK -> Unit
        }
        // Worker resync (v4.39): reset/undo rewrote the
        // keys, but the AI daily worker and the podcast
        // prefetch trigger only follow when re-armed.
        // The plan reads the RESULTING settings, so both
        // directions land: AI reset back to on re-arms
        // (fresh Wi-Fi constraint), AI undo back to off
        // cancels, prefetch undo back to on runs the
        // same trigger its toggle runs. Resulting-off
        // prefetch queues nothing new (fresh-read opt-in)
        // and already-queued episodes are never touched.
        val resync = SettingsResetResyncPolicy.plan(
            group = group,
            podcastPrefetchEnabled =
            settings.podcastBacklogPrefetchEnabled,
        )
        if (resync.syncAiWorker) {
            runCatching {
                AiDailySongsWork.sync(
                    resetContext, updateExisting = true,
                )
            }
        }
        if (resync.runPodcastPrefetch) {
            runCatching {
                PodcastSubscriptionManager.runBacklogPrefetch()
            }
        }
    }

    fun resetGroupLabel(group: SettingsResetGroup): String =
        resetContext.getString(
            when (group) {
                SettingsResetGroup.DOWNLOADS_NETWORK ->
                    R.string.settings_reset_downloads
                SettingsResetGroup.AI ->
                    R.string.settings_reset_ai
                SettingsResetGroup.PODCAST_UI ->
                    R.string.settings_reset_podcast_ui
                SettingsResetGroup.PLAYBACK ->
                    R.string.settings_reset_playback
            },
        )

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.download_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            OutlinedButton(onClick = onOpenDownloads) { Text(stringResource(R.string.downloads_title)) }
        }

        // Hoisted reset/undo banner (v4.39): visible at
        // the top of the tab for the full 15s window,
        // wherever the reset was tapped from.
        resetBanner?.let { banner ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = banner.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f).semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
                )
                if (banner.snapshot != null) {
                    OutlinedButton(
                        onClick = {
                            val group = banner.group
                            val snapshot = banner.snapshot
                            if (SettingsResetStore.undo(
                                    resetContext, group, snapshot,
                                )
                            ) {
                                refreshSettingsUi(
                                    group, snapshot,
                                    resetting = false,
                                )
                                resetBanner = SettingsResetBanner(
                                    group = group,
                                    snapshot = null,
                                    message = resetContext
                                        .getString(
                                            R.string
                                                .settings_reset_undone,
                                            resetGroupLabel(group),
                                        ),
                                )
                            } else {
                                resetBanner = SettingsResetBanner(
                                    group = group,
                                    snapshot = null,
                                    message = resetContext
                                        .getString(
                                            R.string
                                                .settings_reset_failed,
                                        ),
                                )
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            stringResource(
                                R.string.settings_reset_undo,
                            ),
                        )
                    }
                }
            }
        }

        // World Live Radio (v3.67): front-door card at the top,
        // one tap straight to the radio screen. Additive only —
        // the Tools & Studio entry below also still opens it.
        WorldRadioEntryCard(onClick = onOpenWorldRadio)

        // Tools & Studio hub (v3.32): one searchable door to
        // every tool and setting. Additive only — every card
        // below stays exactly where it was.
        OutlinedButton(
            onClick = onOpenToolsHub,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.tools_hub_button)) }
        if (showBackToHub) {
            OutlinedButton(
                onClick = onBackToHub,
                modifier = Modifier.fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.tools_back_to_hub))
            }
        }

        OutlinedTextField(
            value = url,
            onValueChange = { newValue ->
                val oldValue = url
                url = newValue
                if (PasteAutoDownloadPolicy.isLinkPaste(
                        oldValue,
                        newValue,
                    )
                ) {
                    pendingPaste = newValue
                    pendingNeedsSettle = true
                } else if (pendingPaste != null &&
                    newValue != pendingPaste
                ) {
                    pendingPaste = null
                    pendingNeedsSettle = false
                }
            },
            label = { Text(stringResource(R.string.download_hint)) },
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri,
                autoCorrectEnabled = false,
                capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.None,
            ),
            singleLine = false,
            minLines = 1,
            maxLines = 4,
            modifier = Modifier.fillMaxWidth(),
        )

        Text(
            text = stringResource(R.string.download_paste_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        pasteMessageRes?.let { messageRes ->
            Text(
                text = stringResource(messageRes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (showBatchPreview) {
            BatchPreviewCard(
                intake = intake,
                batchCategoryName = batchCategoryName,
                onCategorySelected = { batchCategoryName = it },
            )
        }

        if (doctorItem != null && doctorUrl != null &&
            !showBatchPreview
        ) {
            LinkDoctorCard(
                url = doctorUrl,
                titleHint = doctorItem.titleHint,
                chosenSection = batchCategory,
                batchCategoryName = batchCategoryName,
                onCategorySelected = {
                    batchCategoryName = it
                },
                quality = sectionQualities[
                    batchCategory ?: ContentCategory.SONGS,
                ] ?: quality,
                inspection = doctorInspection,
                checking = doctorChecking,
                checkEnabled = ready &&
                    state !is DownloadState.Downloading &&
                    state !is DownloadState.FetchingInfo,
                onCheck = { viewModel.inspectLink(doctorUrl) },
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(
                onClick = {
                    val pasted = clipboardManager.getText()?.text?.trim().orEmpty()
                    if (pasted.isEmpty()) {
                        pasteMessageRes = R.string.paste_clipboard_empty
                    } else {
                        url = pasted
                        pendingPaste = pasted
                        pendingNeedsSettle = false
                    }
                },
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = Icons.Filled.ContentPaste,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.download_paste),
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            Button(
                onClick = {
                    pendingPaste = null
                    pendingNeedsSettle = false
                    when {
                        // Multi-link / mixed paste: only the READY,
                        // deduplicated links queue, with the batch
                        // category choice preserved. Unsupported and
                        // private-looking links are never queued or
                        // opened.
                        intake.items.size > 1 &&
                            intake.readyItems.isNotEmpty() ->
                            onBatchDownload(intake)
                        url.contains("list=") ->
                            viewModel.previewPlaylist(
                                url,
                                PlaylistPreviewPolicy
                                    .lockedSection(
                                        batchCategory,
                                    ),
                            )
                        // Link Doctor section (v4.60): the
                        // section picked on the doctor card
                        // is the section this one download
                        // uses; Auto (null) keeps the old
                        // classify-by-title behaviour, and
                        // no doctor card means no change.
                        else -> viewModel.download(
                            url,
                            if (doctorItem != null) {
                                batchCategory
                            } else {
                                null
                            },
                        )
                    }
                },
                enabled = url.isNotBlank() && ready &&
                    // Links were found but none may queue (all
                    // unsupported / private-looking): say so in the
                    // preview instead of starting a doomed download.
                    !(intake.items.isNotEmpty() &&
                        intake.readyItems.isEmpty()) &&
                    state !is DownloadState.Downloading &&
                    state !is DownloadState.FetchingInfo,
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.download_button))
            }
        }

        // Format choice, per section (v4.58 slice B):
        // Songs / Naat / Qawwali each keep their own
        // quality; the chips pick which section this
        // selector edits, and every option shows its
        // about-MB-per-minute under it. TalkBack reads
        // the estimate with the option name.
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Anchor + heading on the same node (v3.86):
            // TalkBack focus lands on the QUALITY heading
            // itself, not an empty column.
            Text(
                text = stringResource(R.string.download_quality),
                style = MaterialTheme.typography.labelLarge,
                modifier = anchorModifier(DownloadAnchor.QUALITY)
                    .semantics { heading() },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ContentCategory.entries.forEach { section ->
                    androidx.compose.material3.FilterChip(
                        selected = qualitySection == section,
                        onClick = {
                            qualitySectionName = section.name
                        },
                        label = {
                            Text(stringResource(section.labelRes))
                        },
                    )
                }
            }
            val qualityOptions = listOf(
                SettingsStore.QUALITY_MP3_128 to "MP3 128k",
                SettingsStore.QUALITY_MP3_320 to "MP3 320k",
                SettingsStore.QUALITY_M4A_BEST to
                    stringResource(R.string.download_m4a_best),
            )
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier.fillMaxWidth(),
            ) {
                qualityOptions.forEachIndexed { index, option ->
                    val (value, label) = option
                    val estimate = DownloadQualityPolicy
                        .formatMb(
                            DownloadQualityPolicy
                                .mbPerMinute(value),
                        )
                    val optionLabel = stringResource(
                        R.string.v458_quality_option_a11y,
                        label,
                        estimate,
                    )
                    SegmentedButton(
                        selected = sectionQuality == value,
                        onClick = {
                            viewModel.setSectionQuality(
                                qualitySection, value,
                            )
                        },
                        shape = SegmentedButtonDefaults
                            .itemShape(
                                index = index,
                                count = qualityOptions.size,
                            ),
                        modifier = Modifier.semantics {
                            contentDescription = optionLabel
                        },
                    ) { Text(label, maxLines = 1) }
                }
            }
            Row(modifier = Modifier.fillMaxWidth()) {
                qualityOptions.forEach { option ->
                    Text(
                        text = stringResource(
                            R.string
                                .v458_quality_per_minute_short,
                            DownloadQualityPolicy.formatMb(
                                DownloadQualityPolicy
                                    .mbPerMinute(option.first),
                            ),
                        ),
                        style = MaterialTheme.typography
                            .bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                        textAlign = androidx.compose.ui.text
                            .style.TextAlign.Center,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            Text(
                text = stringResource(
                    R.string.v458_quality_per_minute,
                    DownloadQualityPolicy.formatMb(
                        DownloadQualityPolicy
                            .mbPerMinute(sectionQuality),
                    ),
                ) + " · " + stringResource(
                    qualitySection.labelRes,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme
                    .onSurfaceVariant,
            )
            if (sectionQuality ==
                SettingsStore.QUALITY_M4A_BEST
            ) {
                Text(
                    text = stringResource(
                        R.string.v458_quality_m4a_note,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            }
            Text(
                text = stringResource(
                    R.string.v458_quality_section_note,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme
                    .onSurfaceVariant,
            )
        }

        // Status.
        when (val s = state) {
            DownloadState.Preparing -> StatusCard(
                icon = { CircularProgressIndicator(modifier = Modifier.size(24.dp)) },
                text = stringResource(R.string.download_preparing),
            )
            is DownloadState.FetchingInfo -> StatusCard(
                icon = { CircularProgressIndicator(modifier = Modifier.size(24.dp)) },
                // A playlist link first fetches the song list; the
                // count then shows in the Downloading card's title
                // ("Playlist 3/20: …") with the same Cancel button.
                text = if (s.url.contains("list=")) {
                    stringResource(R.string.download_getting_playlist)
                } else {
                    stringResource(R.string.download_fetching)
                },
            )
            is DownloadState.Downloading -> {
                // Same Card shell as every other status — before this the
                // downloading state was a bare column.
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        DownloadProgressBar(
                            title = s.title,
                            percent = s.percent,
                        )
                        OutlinedButton(onClick = { viewModel.cancel() }) {
                            Text(stringResource(R.string.download_cancel))
                        }
                    }
                }
            }
            is DownloadState.Done -> StatusCard(
                icon = {
                    Icon(
                        imageVector = Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                },
                text = "${stringResource(R.string.download_done)}\n${s.title}",
                actionLabel = stringResource(R.string.download_open_library),
                onAction = onOpenLibrary,
            )
            is DownloadState.Error -> StatusCard(
                icon = {
                    Icon(
                        imageVector = Icons.Filled.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                    )
                },
                text = s.message,
                details = s.details,
                actionLabel = stringResource(R.string.library_cancel),
                onAction = { viewModel.clearState() },
            )
            is DownloadState.Duplicate -> {
                // v4.61 cross-section warning: live in
                // another section, not in the picked
                // one. The dialog names that section
                // and offers keep-both / cancel only —
                // keep downloads a separate copy into
                // the picked section (the other copy
                // is never moved or deleted, sections
                // never mix), cancel/dismiss touches
                // nothing. Warning, never a block:
                // keep-both goes straight to the same
                // downloadAnyway path as before.
                val crossSections = s.crossSectionSections
                val chosenSection = s.category
                if (crossSections.isNotEmpty() &&
                    chosenSection != null
                ) {
                    // Fixed three labels, entry order,
                    // so EN/UR names wrap whole at
                    // 360px instead of clipping.
                    val sectionLabels =
                        ContentCategory.entries
                            .associateWith {
                                stringResource(it.labelRes)
                            }
                    val existingNames =
                        ContentCategory.entries
                            .filter { it in crossSections }
                            .joinToString(", ") {
                                sectionLabels.getValue(it)
                            }
                    ResponsiveAlertDialog(
                        onDismissRequest = {
                            viewModel.clearState()
                        },
                        title = {
                            Text(
                                stringResource(
                                    R.string
                                        .v461_cross_title,
                                ),
                            )
                        },
                        text = {
                            Text(
                                stringResource(
                                    R.string
                                        .v461_cross_body,
                                    s.title,
                                    existingNames,
                                    sectionLabels
                                        .getValue(
                                            chosenSection,
                                        ),
                                ),
                            )
                        },
                        confirmButton = {
                            androidx.compose.material3
                                .TextButton(
                                    onClick = {
                                        // v4.41: this tap
                                        // mints no gate
                                        // grant; only the
                                        // job's own live
                                        // grant + Wi-Fi
                                        // flag ride along.
                                        viewModel
                                            .downloadAnyway(
                                                s.url,
                                                s.category,
                                                s.options,
                                                gateOverride =
                                                    s.gateOverride,
                                                gateOverrideAtMs =
                                                    s.gateOverrideAtMs,
                                                wifiOnly =
                                                    s.wifiOnly,
                                                aiOrigin =
                                                    s.aiOrigin,
                                                manualAsk =
                                                    true,
                                                heldLabel =
                                                    s.heldLabel,
                                            )
                                    },
                                ) {
                                    Text(
                                        stringResource(
                                            R.string
                                                .v461_cross_keep,
                                        ),
                                    )
                                }
                        },
                        dismissButton = {
                            androidx.compose.material3
                                .TextButton(
                                    onClick = {
                                        viewModel
                                            .clearState()
                                    },
                                ) {
                                    Text(
                                        stringResource(
                                            R.string
                                                .library_cancel,
                                        ),
                                    )
                                }
                        },
                    )
                } else {
                ResponsiveAlertDialog(
                    onDismissRequest = { viewModel.clearState() },
                    title = { Text(stringResource(R.string.duplicate_title)) },
                    text = {
                        Text(
                            stringResource(R.string.duplicate_body, s.title),
                        )
                    },
                    confirmButton = {
                        androidx.compose.material3.TextButton(
                            onClick = {
                                viewModel.clearState()
                                onPlaySongId(s.songId)
                            },
                        ) { Text(stringResource(R.string.duplicate_play)) }
                    },
                    dismissButton = {
                        Row {
                            androidx.compose.material3.TextButton(
                                onClick = {
                                    // v4.41: duplicate tap
                                    // mints no gate grant;
                                    // only the job's own
                                    // live grant + Wi-Fi
                                    // flag ride along.
                                    viewModel.downloadAnyway(
                                        s.url, s.category, s.options,
                                        gateOverride =
                                            s.gateOverride,
                                        gateOverrideAtMs =
                                            s.gateOverrideAtMs,
                                        wifiOnly = s.wifiOnly,
                                        aiOrigin = s.aiOrigin,
                                        manualAsk = true,
                                        heldLabel = s.heldLabel,
                                    )
                                },
                            ) { Text(stringResource(R.string.duplicate_anyway)) }
                            androidx.compose.material3.TextButton(
                                onClick = { viewModel.clearState() },
                            ) { Text(stringResource(R.string.library_cancel)) }
                        }
                    },
                )
                }
            }
            is DownloadState.QueuedForWifi -> StatusCard(
                icon = {
                    Icon(
                        imageVector = Icons.Filled.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                },
                text = stringResource(R.string.queued_wifi_title),
                actionLabel = stringResource(R.string.library_cancel),
                onAction = {
                    com.offerpk.musicdownloader.download
                        .WaitingJobs.jobFor(
                            "youtube", s,
                        )?.let { viewModel.cancelWaiting(it) }
                },
            )
            is DownloadState.QueuedForBudget -> StatusCard(
                icon = {
                    Icon(
                        imageVector = Icons.Filled.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                },
                text = stringResource(R.string.queued_budget_title),
                actionLabel = stringResource(R.string.library_cancel),
                onAction = {
                    com.offerpk.musicdownloader.download
                        .WaitingJobs.jobFor(
                            "youtube", s,
                        )?.let { viewModel.cancelWaiting(it) }
                },
            )
            is DownloadState.QueuedForSchedule -> StatusCard(
                icon = {
                    Icon(
                        imageVector = Icons.Filled.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                },
                text = stringResource(R.string.queued_schedule_title),
                actionLabel = stringResource(R.string.library_cancel),
                onAction = {
                    com.offerpk.musicdownloader.download
                        .WaitingJobs.jobFor(
                            "youtube", s,
                        )?.let { viewModel.cancelWaiting(it) }
                },
            )
            DownloadState.Idle -> {
                Text(
                    text = if (ytdlpVersion != null) {
                        "${stringResource(R.string.download_ready)} (yt-dlp $ytdlpVersion)"
                    } else {
                        stringResource(R.string.download_ready)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Downloader (yt-dlp) self-update (v3.06): the manual
        // button that never existed. A failed automatic update
        // used to lock retries out for 24 hours in silence;
        // now the state shows here and one tap retries at once.
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = if (ytdlpVersion != null) {
                        stringResource(
                            R.string.download_ytdlp_title_version,
                            ytdlpVersion!!,
                        )
                    } else {
                        stringResource(R.string.download_ytdlp_title)
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = stringResource(
                        R.string.download_ytdlp_desc,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                when (ytdlpUpdateState) {
                    YtdlpUpdateState.Updating -> Text(
                        text = stringResource(
                            R.string.download_ytdlp_updating,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    YtdlpUpdateState.Updated -> Text(
                        text = stringResource(
                            R.string.download_ytdlp_updated,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    YtdlpUpdateState.Failed -> Text(
                        text = stringResource(
                            R.string.download_ytdlp_failed,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    YtdlpUpdateState.Idle -> Unit
                }
                OutlinedButton(
                    onClick = { viewModel.updateYtdlpNow() },
                    // Never while an update is running, the
                    // engine is still preparing, or a download
                    // is using yt-dlp right now.
                    enabled = ready &&
                        ytdlpUpdateState !=
                        YtdlpUpdateState.Updating &&
                        state !is DownloadState.Downloading &&
                        state !is DownloadState.FetchingInfo,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(
                            R.string.download_ytdlp_update_button,
                        ),
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }

                // Optional login cookies (v3.31): only the
                // user's own exported cookies.txt, stored
                // private and outside backup, shown as counts
                // per platform — never names or values.
                Text(
                    text = stringResource(R.string.cookies_title),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = anchorModifier(
                        DownloadAnchor.COOKIES,
                    ).semantics { heading() },
                )
                Text(
                    text = stringResource(R.string.cookies_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = if (cookieSummary.total == 0) {
                        stringResource(R.string.cookies_none)
                    } else {
                        stringResource(
                            R.string.cookies_status,
                            cookieSummary.liveByPlatform[
                                CookiePlatform.YOUTUBE] ?: 0,
                            cookieSummary.liveByPlatform[
                                CookiePlatform.TIKTOK] ?: 0,
                            cookieSummary.liveByPlatform[
                                CookiePlatform.FACEBOOK] ?: 0,
                            cookieSummary.expired,
                        )
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (cookieSummary.soonestExpirySec > 0L) {
                    Text(
                        text = stringResource(
                            R.string.cookies_expiry,
                            java.text.DateFormat.getDateInstance(
                                java.text.DateFormat.MEDIUM,
                                EffectiveAppLanguage.locale(),
                            ).format(
                                java.util.Date(
                                    cookieSummary
                                        .soonestExpirySec * 1000L,
                                ),
                            ),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
                when (cookieMessage) {
                    "ok" -> Text(
                        text = stringResource(
                            R.string.cookies_imported,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    "bad" -> Text(
                        text = stringResource(
                            R.string.cookies_bad_file,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    else -> Unit
                }
                Row(
                    horizontalArrangement =
                        Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            cookieImportLauncher.launch(
                                arrayOf("*/*"),
                            )
                        },
                        enabled = !cookieBusy && state !is
                            DownloadState.Downloading &&
                            state !is DownloadState.FetchingInfo,
                    ) {
                        Text(
                            stringResource(
                                R.string.cookies_import_button,
                            ),
                        )
                    }
                    if (cookieSummary.total > 0) {
                        OutlinedButton(
                            onClick = {
                                confirmClearCookies = true
                            },
                            enabled = !cookieBusy,
                        ) {
                            Text(
                                stringResource(
                                    R.string.cookies_clear_button,
                                ),
                            )
                        }
                    }
                }
            }
        }

        if (confirmClearCookies) {
            ResponsiveAlertDialog(
                onDismissRequest = { confirmClearCookies = false },
                title = {
                    Text(
                        stringResource(R.string.cookies_clear_title),
                    )
                },
                text = {
                    Text(
                        stringResource(R.string.cookies_clear_body),
                    )
                },
                confirmButton = {
                    androidx.compose.material3.TextButton(
                        onClick = {
                            confirmClearCookies = false
                            if (!cookieBusy) {
                                cookieBusy = true
                                viewModel.clearCookiesAsync {
                                    cookieBusy = false
                                    cookieMessage = null
                                }
                            }
                        },
                    ) {
                        Text(
                            stringResource(
                                R.string.cookies_clear_button,
                            ),
                        )
                    }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(
                        onClick = { confirmClearCookies = false },
                    ) {
                        Text(stringResource(R.string.library_cancel))
                    }
                },
            )
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.download_quality_note),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(16.dp),
            )
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.download_offline_note),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(16.dp),
            )
        }

        // Settings.
        Text(
            text = stringResource(R.string.settings_title),
            style = MaterialTheme.typography.titleMedium,
        )
        // App language (v4.32): Phone / Urdu / English,
        // Phone default; saving recreates at once.
        run {
            val languageContext =
                androidx.compose.ui.platform.LocalContext.current
            var appLanguage by remember {
                mutableStateOf(settings.appLanguage)
            }
            Text(
                text = stringResource(
                    R.string.settings_app_language,
                ),
                style = MaterialTheme.typography.titleSmall,
                modifier = anchorModifier(
                    DownloadAnchor.LANGUAGE,
                ).semantics { heading() },
            )
            Text(
                text = stringResource(
                    R.string.settings_app_language_desc,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme
                    .onSurfaceVariant,
            )
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement =
                    Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    com.offerpk.musicdownloader.data
                        .AppLanguage.PHONE to
                        stringResource(
                            R.string.settings_language_phone,
                        ),
                    com.offerpk.musicdownloader.data
                        .AppLanguage.URDU to "اردو",
                    com.offerpk.musicdownloader.data
                        .AppLanguage.ENGLISH to "English",
                ).forEach { (choice, label) ->
                    androidx.compose.material3.FilterChip(
                        selected = appLanguage == choice,
                        onClick = {
                            if (appLanguage != choice) {
                                appLanguage = choice
                                settings.appLanguage = choice
                                // Widget strings follow the
                                // new language at once
                                // (v4.44), not at the next
                                // track change.
                                com.offerpk.musicdownloader
                                    .widget.NowPlayingWidgetBridge
                                    .forceRender(languageContext)
                                (languageContext as?
                                    android.app.Activity)
                                    ?.recreate()
                            }
                        },
                        label = { Text(label) },
                    )
                }
            }
        }
        // AI (v3.63): user's own Gemini key + daily AI songs.
        // The anchor box is the exact landing for AI-home /
        // Tools deep links (v3.70); the card itself is the
        // same card in the same place as always.
        Box(
            modifier = Modifier.bringIntoViewRequester(
                geminiSettingsAnchor,
            ),
        ) {
            // key: an AI group reset/undo remounts the
            // card so its switches re-read stored values.
            key(aiSettingsNonce) {
                GeminiSettingsSection(settings = settings)
            }
        }
        // Theme Studio (v2.81): colours, mode, section accents.
        val themeAnchorLabel =
            stringResource(R.string.theme_studio_title)
        Box(
            modifier = anchorModifier(DownloadAnchor.THEME)
                .semantics {
                    contentDescription = themeAnchorLabel
                    heading()
                },
        ) {
            ThemeStudioSection(
                config = themeConfig,
                onConfigChange = onThemeConfigChange,
            )
        }
        // Smart Shuffle (v2.82): artist spread + category balance,
        // with an optional fixed seed for a repeatable order.
        SettingRow(
            modifier = anchorModifier(
                DownloadAnchor.SMART_SHUFFLE,
            ),
            title = stringResource(R.string.settings_smart_shuffle),
            description = stringResource(R.string.settings_smart_shuffle_desc),
            checked = smartShuffle,
            onCheckedChange = {
                smartShuffle = it
                settings.smartShuffleEnabled = it
            },
        )
        SettingRow(
            title = stringResource(R.string.settings_smart_shuffle_fixed_seed),
            description = stringResource(
                R.string.settings_smart_shuffle_fixed_seed_desc,
            ),
            checked = smartShuffleFixedSeed,
            onCheckedChange = {
                smartShuffleFixedSeed = it
                settings.smartShuffleFixedSeedEnabled = it
            },
        )
        if (smartShuffleFixedSeed) {
            val seedValid = parseSmartShuffleSeed(smartShuffleSeedText) != null
            OutlinedTextField(
                value = smartShuffleSeedText,
                onValueChange = { text ->
                    smartShuffleSeedText = text.take(19)
                    // Only a valid seed is saved; a half-typed one
                    // leaves the last good seed in place.
                    parseSmartShuffleSeed(text)?.let { seed ->
                        settings.smartShuffleSeed = seed
                    }
                },
                label = {
                    Text(stringResource(R.string.settings_smart_shuffle_seed_label))
                },
                supportingText = {
                    Text(
                        stringResource(
                            if (seedValid) {
                                R.string.settings_smart_shuffle_seed_hint
                            } else {
                                R.string.settings_smart_shuffle_seed_invalid
                            },
                        ),
                    )
                },
                isError = !seedValid,
                singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        SettingRow(
            title = stringResource(R.string.settings_car_open),
            description = stringResource(R.string.settings_car_open_desc),
            checked = carOpenOnConnect,
            onCheckedChange = {
                carOpenOnConnect = it
                settings.carModeOpenOnBluetooth = it
            },
        )
        SettingRow(
            title = stringResource(R.string.settings_bt_autoplay),
            description = stringResource(R.string.settings_bt_autoplay_desc),
            checked = btAutoplay,
            onCheckedChange = {
                btAutoplay = it
                settings.bluetoothAutoplay = it
            },
        )
        if (btAutoplay) CarAutoSettingsSection()
        SettingRow(
            modifier = anchorModifier(
                DownloadAnchor.AUTO_RESUME,
            ),
            title = stringResource(R.string.settings_auto_resume),
            description = stringResource(R.string.settings_auto_resume_desc),
            checked = autoResume,
            onCheckedChange = {
                autoResume = it
                settings.autoResume = it
            },
        )
        Text(
            text = stringResource(R.string.settings_session_restore_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SettingRow(
            modifier = anchorModifier(
                DownloadAnchor.AUTO_START_SHARE,
            ),
            title = stringResource(R.string.settings_auto_start_share),
            description = stringResource(R.string.settings_auto_start_share_desc),
            checked = autoStartShare,
            onCheckedChange = {
                autoStartShare = it
                settings.autoStartShareDownloads = it
            },
        )
        Text(
            text = stringResource(R.string.settings_bt_permission),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // Settings group reset (v4.37): one group at a
        // time, allow-list only, honest confirm. The
        // undo banner is hoisted to the top of this tab
        // for 15 seconds (v4.39).
        Text(
            text = stringResource(R.string.settings_reset_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = anchorModifier(
                DownloadAnchor.SETTINGS_RESET,
            ).semantics { heading() },
        )
        Text(
            text = stringResource(R.string.settings_reset_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        androidx.compose.foundation.layout.FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SettingsResetGroup.entries.forEach { group ->
                OutlinedButton(
                    onClick = { confirmResetGroup = group },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(resetGroupLabel(group))
                }
            }
        }
        confirmResetGroup?.let { group ->
            ResponsiveAlertDialog(
                onDismissRequest = { confirmResetGroup = null },
                title = {
                    Text(
                        stringResource(
                            R.string
                                .settings_reset_confirm_title,
                            resetGroupLabel(group),
                        ),
                    )
                },
                text = {
                    Text(
                        stringResource(
                            when (group) {
                                SettingsResetGroup
                                    .DOWNLOADS_NETWORK ->
                                    R.string
                                        .settings_reset_downloads_body
                                SettingsResetGroup.AI ->
                                    R.string
                                        .settings_reset_ai_body
                                SettingsResetGroup.PODCAST_UI ->
                                    R.string
                                        .settings_reset_podcast_ui_body
                                SettingsResetGroup.PLAYBACK ->
                                    R.string
                                        .settings_reset_playback_body
                            },
                        ),
                    )
                },
                confirmButton = {
                    androidx.compose.material3.TextButton(
                        onClick = {
                            confirmResetGroup = null
                            val snapshot = SettingsResetStore
                                .reset(resetContext, group)
                            if (snapshot == null) {
                                resetBanner = SettingsResetBanner(
                                    group = group,
                                    snapshot = null,
                                    message = resetContext
                                        .getString(
                                            R.string
                                                .settings_reset_failed,
                                        ),
                                )
                            } else {
                                refreshSettingsUi(
                                    group, snapshot,
                                    resetting = true,
                                )
                                resetBanner = SettingsResetBanner(
                                    group = group,
                                    snapshot = snapshot,
                                    message = resetContext
                                        .getString(
                                            R.string
                                                .settings_reset_done,
                                            resetGroupLabel(group),
                                        ),
                                )
                            }
                        },
                    ) {
                        Text(
                            stringResource(
                                R.string
                                    .settings_reset_confirm_button,
                            ),
                        )
                    }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(
                        onClick = { confirmResetGroup = null },
                    ) {
                        Text(stringResource(R.string.library_cancel))
                    }
                },
            )
        }

        // Gate-held dialog (v4.42): dismiss/Later hides
        // only, job stays waiting; Cancel goes through
        // cancelWaiting(job) with its overflow drain.
        GateWaitingDialog(
            owner = "youtube",
            state = state,
            onDownloadNowAnyway = { job ->
                viewModel.downloadNowAnyway(job)
            },
            onCancelWaiting = { job ->
                viewModel.cancelWaiting(job)
            },
        )

        // Playlist batch preview (v4.59 slice B):
        // loading and error are shown honestly with
        // Retry, owned/queued songs are marked in the
        // one locked section and start deselected
        // (reselect allowed), the estimate excludes
        // owned/queued bytes, the storage verdict
        // warns but never blocks, cap refusals are
        // named, and confirming queues in chunks
        // straight through the engine — no 200-link
        // reparse trap — with refusal counts shown.
        val previewState by
            viewModel.playlistPreview.collectAsState()
        val queueState by
            viewModel.playlistQueue.collectAsState()
        when (val state = previewState) {
            PlaylistPreviewState.Idle -> Unit
            is PlaylistPreviewState.Loading ->
                ResponsiveAlertDialog(
                    onDismissRequest = {
                        viewModel.clearPlaylistPreview()
                    },
                    title = {
                        Text(
                            stringResource(
                                R.string
                                    .v459_playlist_loading,
                            ),
                        )
                    },
                    text = {
                        Column(
                            verticalArrangement =
                                Arrangement.spacedBy(12.dp),
                        ) {
                            val loadingLabel =
                                stringResource(
                                    R.string
                                        .v459_playlist_loading,
                                )
                            CircularProgressIndicator(
                                modifier = Modifier
                                    .semantics {
                                        contentDescription =
                                            loadingLabel
                                    },
                            )
                            Text(
                                text = stringResource(
                                    R.string
                                        .v459_playlist_loading_note,
                                ),
                                style = MaterialTheme
                                    .typography.bodyMedium,
                                modifier = Modifier
                                    .semantics {
                                        liveRegion =
                                            LiveRegionMode
                                                .Polite
                                    },
                            )
                        }
                    },
                    confirmButton = {
                        androidx.compose.material3
                            .TextButton(
                                onClick = {},
                                enabled = false,
                            ) {
                                Text(
                                    stringResource(
                                        R.string
                                            .v459_playlist_loading,
                                    ),
                                )
                            }
                    },
                    dismissButton = {
                        androidx.compose.material3
                            .TextButton(
                                onClick = {
                                    viewModel
                                        .clearPlaylistPreview()
                                },
                            ) {
                                Text(
                                    stringResource(
                                        R.string
                                            .library_cancel,
                                    ),
                                )
                            }
                    },
                )
            is PlaylistPreviewState.Error ->
                ResponsiveAlertDialog(
                    onDismissRequest = {
                        viewModel.clearPlaylistPreview()
                    },
                    title = {
                        Text(
                            stringResource(
                                R.string
                                    .v459_playlist_error_title,
                            ),
                        )
                    },
                    text = {
                        Column(
                            verticalArrangement =
                                Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(
                                    R.string
                                        .v459_playlist_error,
                                ),
                                style = MaterialTheme
                                    .typography.bodyMedium,
                                modifier = Modifier
                                    .semantics {
                                        liveRegion =
                                            LiveRegionMode
                                                .Polite
                                    },
                            )
                            state.message
                                ?.takeIf { it.isNotBlank() }
                                ?.let { detail ->
                                    Text(
                                        text = detail,
                                        style = MaterialTheme
                                            .typography
                                            .bodySmall,
                                        color = MaterialTheme
                                            .colorScheme
                                            .onSurfaceVariant,
                                    )
                                }
                        }
                    },
                    confirmButton = {
                        androidx.compose.material3
                            .TextButton(
                                onClick = {
                                    viewModel
                                        .retryPlaylistPreview()
                                },
                            ) {
                                Text(
                                    stringResource(
                                        R.string.search_retry,
                                    ),
                                )
                            }
                    },
                    dismissButton = {
                        androidx.compose.material3
                            .TextButton(
                                onClick = {
                                    viewModel
                                        .clearPlaylistPreview()
                                },
                            ) {
                                Text(
                                    stringResource(
                                        R.string
                                            .library_cancel,
                                    ),
                                )
                            }
                    },
                )
            is PlaylistPreviewState.Ready -> {
                val preview = state.preview
                val entries = preview.entries
                var sectionName by rememberSaveable(
                    state.url, state.initialCategory,
                ) {
                    mutableStateOf(
                        state.initialCategory.name,
                    )
                }
                val section = ContentCategory.entries
                    .firstOrNull { it.name == sectionName }
                    ?: state.initialCategory
                val ownedIds = preview.ownedIds(section)
                val queuedIds = preview.queuedIds(section)
                var selected by rememberSaveable(
                    state.url, state.initialCategory,
                ) {
                    mutableStateOf(
                        PlaylistPreviewPolicy
                            .defaultSelected(
                                entries.map { it.videoId },
                                preview.ownedIds(
                                    state.initialCategory,
                                ),
                                preview.queuedIds(
                                    state.initialCategory,
                                ),
                            ),
                    )
                }
                val queueing = queueState is
                    PlaylistQueueState.Queueing
                val queueDone = queueState as?
                    PlaylistQueueState.Done
                val cap = PlaylistPreviewPolicy
                    .capHonesty(
                        preview.totalDistinct,
                        entries.size,
                        preview.refusedBeyondCap,
                    )
                ResponsiveAlertDialog(
                    onDismissRequest = {
                        // Queueing is never abandoned
                        // half-counted by a stray tap.
                        if (!queueing) {
                            viewModel.clearPlaylistPreview()
                        }
                    },
                    title = {
                        Text(
                            stringResource(
                                R.string.playlist_count,
                                cap.totalDistinct,
                            ),
                        )
                    },
                    text = {
                        if (queueDone != null) {
                            Column(
                                verticalArrangement =
                                    Arrangement
                                        .spacedBy(8.dp),
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string
                                            .v459_playlist_queue_result,
                                        stringResource(
                                            queueDone
                                                .category
                                                .labelRes,
                                        ),
                                        queueDone.tally
                                            .accepted,
                                        queueDone.tally
                                            .alreadyQueued,
                                        queueDone.tally
                                            .waiting,
                                        queueDone.tally
                                            .heldSaved,
                                        queueDone.tally
                                            .refused,
                                    ),
                                    style = MaterialTheme
                                        .typography
                                        .bodyMedium,
                                    modifier = Modifier
                                        .semantics {
                                            liveRegion =
                                                LiveRegionMode
                                                    .Polite
                                        },
                                )
                                if (queueDone.tally
                                        .refused > 0
                                ) {
                                    Text(
                                        text = stringResource(
                                            R.string
                                                .v459_playlist_queue_refused,
                                            queueDone.tally
                                                .refused,
                                        ),
                                        style = MaterialTheme
                                            .typography
                                            .bodySmall,
                                        color = MaterialTheme
                                            .colorScheme
                                            .error,
                                    )
                                }
                            }
                        } else if (entries.isEmpty()) {
                            Text(
                                text = stringResource(
                                    R.string
                                        .v459_playlist_empty,
                                ),
                                style = MaterialTheme
                                    .typography.bodyMedium,
                            )
                        } else {
                            Column(
                                verticalArrangement =
                                    Arrangement
                                        .spacedBy(8.dp),
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string
                                            .batch_category_label,
                                    ),
                                    style = MaterialTheme
                                        .typography
                                        .labelLarge,
                                    modifier = Modifier
                                        .semantics {
                                            heading()
                                        },
                                )
                                SingleChoiceSegmentedButtonRow(
                                    modifier = Modifier
                                        .fillMaxWidth(),
                                ) {
                                    ContentCategory.entries
                                        .forEachIndexed {
                                            index, option ->
                                            SegmentedButton(
                                                selected =
                                                    section ==
                                                        option,
                                                onClick = {
                                                    if (!queueing &&
                                                        option !=
                                                        section
                                                    ) {
                                                        sectionName =
                                                            option
                                                                .name
                                                        // Re-mark
                                                        // for the
                                                        // new exact
                                                        // section;
                                                        // selection
                                                        // resets to
                                                        // its new
                                                        // songs.
                                                        selected =
                                                            PlaylistPreviewPolicy
                                                                .defaultSelected(
                                                                    entries
                                                                        .map {
                                                                            it.videoId
                                                                        },
                                                                    preview
                                                                        .ownedIds(
                                                                            option,
                                                                        ),
                                                                    preview
                                                                        .queuedIds(
                                                                            option,
                                                                        ),
                                                                )
                                                    }
                                                },
                                                enabled =
                                                    !queueing,
                                                shape =
                                                    SegmentedButtonDefaults
                                                        .itemShape(
                                                            index =
                                                                index,
                                                            count =
                                                                ContentCategory
                                                                    .entries
                                                                    .size,
                                                        ),
                                            ) {
                                                Text(
                                                    stringResource(
                                                        option
                                                            .labelRes,
                                                    ),
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                }
                                Text(
                                    text = stringResource(
                                        R.string
                                            .v459_playlist_section_note,
                                        stringResource(
                                            section.labelRes,
                                        ),
                                    ),
                                    style = MaterialTheme
                                        .typography
                                        .bodySmall,
                                    color = MaterialTheme
                                        .colorScheme
                                        .onSurfaceVariant,
                                )
                                val counts =
                                    PlaylistPreviewPolicy
                                        .counts(
                                            entries.map {
                                                it.videoId
                                            },
                                            ownedIds,
                                            queuedIds,
                                        )
                                Text(
                                    text = stringResource(
                                        R.string
                                            .v459_playlist_counts,
                                        counts.owned,
                                        counts.queued,
                                        counts.new,
                                        stringResource(
                                            section.labelRes,
                                        ),
                                    ),
                                    style = MaterialTheme
                                        .typography
                                        .bodySmall,
                                    modifier = Modifier
                                        .semantics {
                                            liveRegion =
                                                LiveRegionMode
                                                    .Polite
                                        },
                                )
                                if (cap.hasRefused) {
                                    Text(
                                        text = stringResource(
                                            R.string
                                                .v459_playlist_cap_refused,
                                            cap.totalDistinct,
                                            cap.shown,
                                            cap
                                                .refusedBeyondCap,
                                        ),
                                        style = MaterialTheme
                                            .typography
                                            .bodySmall,
                                        color = MaterialTheme
                                            .colorScheme
                                            .error,
                                    )
                                }
                                // Estimate + storage
                                // verdict (v4.59): the
                                // locked section's own
                                // quality, owned/queued
                                // bytes excluded, warn
                                // but never block.
                                val estimateQuality =
                                    sectionQualities[
                                        section,
                                    ] ?: quality
                                val estimateLabel = when (
                                    estimateQuality
                                ) {
                                    SettingsStore
                                        .QUALITY_MP3_128 ->
                                        "MP3 128k"
                                    SettingsStore
                                        .QUALITY_M4A_BEST ->
                                        stringResource(
                                            R.string
                                                .download_m4a_best,
                                        )
                                    else -> "MP3 320k"
                                }
                                val estimate =
                                    PlaylistPreviewPolicy
                                        .estimate(
                                            estimateQuality,
                                            entries.map {
                                                it.videoId to
                                                    it.durationSec
                                            },
                                            selected,
                                            ownedIds,
                                            queuedIds,
                                        )
                                Text(
                                    text = when {
                                        estimate
                                            .knownCount == 0 ->
                                            stringResource(
                                                R.string
                                                    .v458_playlist_estimate_none,
                                            )
                                        estimate
                                            .unknownCount > 0 ->
                                            stringResource(
                                                R.string
                                                    .v458_playlist_estimate_unknown,
                                                DownloadQualityPolicy
                                                    .formatMb(
                                                        estimate
                                                            .totalMb,
                                                    ),
                                                estimateLabel,
                                                estimate
                                                    .unknownCount,
                                            )
                                        else ->
                                            stringResource(
                                                R.string
                                                    .v458_playlist_estimate,
                                                DownloadQualityPolicy
                                                    .formatMb(
                                                        estimate
                                                            .totalMb,
                                                    ),
                                                estimateLabel,
                                            )
                                    },
                                    style = MaterialTheme
                                        .typography
                                        .bodySmall,
                                    color = MaterialTheme
                                        .colorScheme
                                        .onSurfaceVariant,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .semantics {
                                            liveRegion =
                                                LiveRegionMode
                                                    .Polite
                                        },
                                )
                                val storage =
                                    PlaylistPreviewPolicy
                                        .storageAssessment(
                                            estimate,
                                            preview.freeBytes,
                                        )
                                Text(
                                    text = when (
                                        storage.verdict
                                    ) {
                                        PlaylistPreviewPolicy
                                            .StorageVerdict
                                            .FITS ->
                                            stringResource(
                                                R.string
                                                    .v459_playlist_storage_fits,
                                                PlaylistPreviewPolicy
                                                    .formatSpace(
                                                        storage
                                                            .estimatedBytes,
                                                    ),
                                                PlaylistPreviewPolicy
                                                    .formatSpace(
                                                        storage
                                                            .freeBytes,
                                                    ),
                                            )
                                        PlaylistPreviewPolicy
                                            .StorageVerdict
                                            .TIGHT ->
                                            stringResource(
                                                R.string
                                                    .v459_playlist_storage_tight,
                                                PlaylistPreviewPolicy
                                                    .formatSpace(
                                                        storage
                                                            .estimatedBytes,
                                                    ),
                                                PlaylistPreviewPolicy
                                                    .formatSpace(
                                                        storage
                                                            .freeBytes,
                                                    ),
                                            )
                                        PlaylistPreviewPolicy
                                            .StorageVerdict
                                            .NOT_ENOUGH ->
                                            stringResource(
                                                R.string
                                                    .v459_playlist_storage_not_enough,
                                                PlaylistPreviewPolicy
                                                    .formatSpace(
                                                        storage
                                                            .estimatedBytes,
                                                    ),
                                                PlaylistPreviewPolicy
                                                    .formatSpace(
                                                        storage
                                                            .freeBytes,
                                                    ),
                                            )
                                        PlaylistPreviewPolicy
                                            .StorageVerdict
                                            .UNKNOWN ->
                                            stringResource(
                                                R.string
                                                    .v459_playlist_storage_unknown,
                                            )
                                    },
                                    style = MaterialTheme
                                        .typography
                                        .bodySmall,
                                    color = if (
                                        storage.verdict ==
                                        PlaylistPreviewPolicy
                                            .StorageVerdict
                                            .NOT_ENOUGH
                                    ) {
                                        MaterialTheme
                                            .colorScheme.error
                                    } else {
                                        MaterialTheme
                                            .colorScheme
                                            .onSurfaceVariant
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .semantics {
                                            liveRegion =
                                                LiveRegionMode
                                                    .Polite
                                        },
                                )
                                if (selected.size >
                                    BatchLinkIntake
                                        .MAX_LINKS
                                ) {
                                    Text(
                                        text = stringResource(
                                            R.string
                                                .v459_playlist_queue_all,
                                            selected.size,
                                        ),
                                        style = MaterialTheme
                                            .typography
                                            .bodySmall,
                                        color = MaterialTheme
                                            .colorScheme
                                            .onSurfaceVariant,
                                    )
                                }
                                Row(
                                    horizontalArrangement =
                                        Arrangement
                                            .spacedBy(8.dp),
                                ) {
                                    androidx.compose
                                        .material3
                                        .TextButton(
                                            onClick = {
                                                selected =
                                                    entries
                                                        .map {
                                                            it.videoId
                                                        }
                                                        .toSet()
                                            },
                                            enabled = !queueing,
                                        ) {
                                            Text(
                                                stringResource(
                                                    R.string
                                                        .select_all,
                                                ),
                                            )
                                        }
                                    androidx.compose
                                        .material3
                                        .TextButton(
                                            onClick = {
                                                selected =
                                                    emptySet()
                                            },
                                            enabled = !queueing,
                                        ) {
                                            Text(
                                                stringResource(
                                                    R.string
                                                        .deselect_all,
                                                ),
                                            )
                                        }
                                }
                                (queueState as?
                                    PlaylistQueueState
                                        .Queueing)?.let {
                                    progress ->
                                    Text(
                                        text = stringResource(
                                            R.string
                                                .v459_playlist_queueing,
                                            progress.done,
                                            progress.total,
                                        ),
                                        style = MaterialTheme
                                            .typography
                                            .bodySmall,
                                        modifier = Modifier
                                            .semantics {
                                                liveRegion =
                                                    LiveRegionMode
                                                        .Polite
                                            },
                                    )
                                    LinearProgressIndicator(
                                        progress = {
                                            if (progress
                                                    .total > 0
                                            ) {
                                                progress.done
                                                    .toFloat() /
                                                    progress
                                                        .total
                                            } else {
                                                0f
                                            }
                                        },
                                        modifier = Modifier
                                            .fillMaxWidth(),
                                    )
                                }
                                androidx.compose.foundation
                                    .lazy.LazyColumn(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(
                                                max = 320.dp,
                                            ),
                                    ) {
                                    items(
                                        entries,
                                        key = { it.videoId },
                                    ) { entry ->
                                        val mark =
                                            PlaylistPreviewPolicy
                                                .mark(
                                                    entry.videoId,
                                                    ownedIds,
                                                    queuedIds,
                                                )
                                        val badge = when (
                                            mark
                                        ) {
                                            PlaylistPreviewPolicy
                                                .Mark.OWNED ->
                                                stringResource(
                                                    R.string
                                                        .v459_playlist_badge_owned,
                                                    stringResource(
                                                        section
                                                            .labelRes,
                                                    ),
                                                )
                                            PlaylistPreviewPolicy
                                                .Mark.QUEUED ->
                                                stringResource(
                                                    R.string
                                                        .v459_playlist_badge_queued,
                                                )
                                            PlaylistPreviewPolicy
                                                .Mark.NEW ->
                                                stringResource(
                                                    R.string
                                                        .v459_playlist_badge_new,
                                                )
                                        }
                                        Row(
                                            verticalAlignment =
                                                Alignment
                                                    .CenterVertically,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(
                                                    min = 48.dp,
                                                ),
                                        ) {
                                            val selectLabel =
                                                stringResource(
                                                    R.string
                                                        .v459_playlist_row_a11y,
                                                    entry.title,
                                                    badge,
                                                )
                                            androidx.compose
                                                .material3
                                                .Checkbox(
                                                    checked =
                                                        entry
                                                            .videoId in
                                                            selected,
                                                    onCheckedChange = {
                                                        checked ->
                                                        selected =
                                                            PlaylistPreviewPolicy
                                                                .toggle(
                                                                    selected,
                                                                    entry
                                                                        .videoId,
                                                                    checked,
                                                                )
                                                    },
                                                    enabled =
                                                        !queueing,
                                                    modifier =
                                                        Modifier
                                                            .semantics {
                                                                contentDescription =
                                                                    selectLabel
                                                            },
                                                )
                                            Column(
                                                modifier =
                                                    Modifier
                                                        .weight(1f),
                                            ) {
                                                Text(
                                                    text =
                                                        entry.title +
                                                            if (entry
                                                                    .durationSec >
                                                                0
                                                            ) {
                                                                " · ${entry.durationSec / 60}:" +
                                                                    "%02d"
                                                                        .format(
                                                                            entry
                                                                                .durationSec %
                                                                                60,
                                                                        )
                                                            } else {
                                                                ""
                                                            },
                                                    maxLines = 2,
                                                )
                                                if (mark !=
                                                    PlaylistPreviewPolicy
                                                        .Mark.NEW
                                                ) {
                                                    Surface(
                                                        color =
                                                            MaterialTheme
                                                                .colorScheme
                                                                .secondaryContainer,
                                                        shape =
                                                            RoundedCornerShape(
                                                                50,
                                                            ),
                                                    ) {
                                                        Text(
                                                            text =
                                                                badge,
                                                            style =
                                                                MaterialTheme
                                                                    .typography
                                                                    .labelSmall,
                                                            color =
                                                                MaterialTheme
                                                                    .colorScheme
                                                                    .onSecondaryContainer,
                                                            modifier =
                                                                Modifier
                                                                    .padding(
                                                                        horizontal =
                                                                            8.dp,
                                                                        vertical =
                                                                            2.dp,
                                                                    ),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        if (queueDone != null) {
                            androidx.compose.material3
                                .TextButton(
                                    onClick = {
                                        viewModel
                                            .clearPlaylistPreview()
                                        onOpenDownloads()
                                    },
                                ) {
                                    Text(
                                        stringResource(
                                            R.string
                                                .downloads_title,
                                        ),
                                    )
                                }
                        } else {
                            androidx.compose.material3
                                .TextButton(
                                    // Warn-not-block: the
                                    // storage verdict
                                    // never disables
                                    // this button.
                                    enabled =
                                        selected
                                            .isNotEmpty() &&
                                            !queueing,
                                    onClick = {
                                        val chosen =
                                            entries.filter {
                                                it.videoId in
                                                    selected
                                            }
                                        viewModel
                                            .queuePlaylistPreview(
                                                chosen,
                                                section,
                                            )
                                    },
                                ) {
                                    Text(
                                        stringResource(
                                            R.string
                                                .download_count,
                                            selected.size,
                                        ),
                                    )
                                }
                        }
                    },
                    dismissButton = {
                        androidx.compose.material3
                            .TextButton(
                                onClick = {
                                    if (!queueing) {
                                        viewModel
                                            .clearPlaylistPreview()
                                    }
                                },
                                enabled = !queueing,
                            ) {
                                Text(
                                    stringResource(
                                        if (queueDone !=
                                            null
                                        ) {
                                            R.string
                                                .downloads_done
                                        } else {
                                            R.string
                                                .library_cancel
                                        },
                                    ),
                                )
                            }
                    },
                )
            }
        }

        // Battery guide card (v3.33, Gemini P6): permanent
        // door to the one-time guide's settings, with the
        // phone's live restricted/unrestricted status.
        val batteryAnchorLabel =
            stringResource(R.string.battery_card_title)
        Box(
            modifier = anchorModifier(DownloadAnchor.BATTERY)
                .semantics {
                    contentDescription = batteryAnchorLabel
                    heading()
                },
        ) { BatteryGuideCard() }

        // key: a Downloads group reset/undo remounts the
        // section so its switches re-read stored values;
        // backup state itself is re-read from the store.
        key(networkSettingsNonce) {
            NetworkBackupSection(
                settings = settings,
                backupManager = backupManager,
                anchors = downloadAnchors,
                anchorFocus = anchorFocus,
            )
        }

        StorageManagerSection(onCleanupBroken = onCleanupBroken)

        // Diagnostics: version, storage, queue state and last
        // errors, with a copyable report that carries no personal
        // data or tokens.
        Text(
            text = stringResource(R.string.diagnostics_title),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            text = stringResource(R.string.diagnostics_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(onClick = onOpenDiagnostics) {
            Text(stringResource(R.string.diagnostics_open))
        }

        // App updates — the in-app refresh: check for a new version
        // yourself, or let the app check quietly on launch.
        Text(
            text = stringResource(R.string.settings_updates_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = anchorModifier(DownloadAnchor.UPDATE)
                .semantics { heading() },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.settings_updates_check),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = updateStatusText(
                        updateState,
                        updateViewModel.installedVersionName,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // v4.36: honest last-checked line, only
                // after a real check this session.
                val lastCheck by updateViewModel.lastCheck
                    .collectAsState()
                updateLastCheckText(lastCheck)?.let { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography
                            .bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
                // v4.53 Core 2: Later snooze truth —
                // the paused version and its resume
                // time, never a silent idle row.
                val laterSnooze by updateViewModel
                    .laterSnooze.collectAsState()
                updateLaterSnoozeText(laterSnooze)
                    ?.let { line ->
                        Text(
                            text = line,
                            style = MaterialTheme.typography
                                .bodySmall,
                            color = MaterialTheme
                                .colorScheme
                                .onSurfaceVariant,
                        )
                    }
            }
            IconButton(
                onClick = { updateViewModel.checkManually() },
                enabled = updateState !is UpdateState.Checking &&
                    updateState !is UpdateState.Downloading,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = stringResource(R.string.settings_updates_check),
                    modifier = Modifier.size(28.dp),
                )
            }
        }
        Text(
            text = stringResource(R.string.settings_updates_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SettingRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth()
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

/**
 * Storage & Downloads: accurate sizes + counts for the music
 * library, TikTok folder, Facebook videos and cache, with
 * leftover partial / quarantined / orphan-temp files reported
 * separately (never folded into the library size, never counted
 * twice). The scan and the cache clear run off the main thread;
 * "Freed" is what was actually deleted. Cache clear touches
 * cache contents only — audio/library is never touched — and
 * broken-entry cleanup is confirmed in the dialog and row-only.
 */
@Composable
private fun StorageManagerSection(onCleanupBroken: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var refresh by rememberSaveable { mutableStateOf(0) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmCleanup by rememberSaveable { mutableStateOf(false) }
    var confirmOrphanCleanup by rememberSaveable { mutableStateOf(false) }
    var summary by androidx.compose.runtime.remember {
        mutableStateOf<StorageSafety.Summary?>(null)
    }
    var orphanSummary by androidx.compose.runtime.remember {
        mutableStateOf<ThumbnailCache.Summary?>(null)
    }
    LaunchedEffect(refresh) {
        summary = kotlinx.coroutines.withContext(
            kotlinx.coroutines.Dispatchers.IO,
        ) {
            val musicRoot = context.getExternalFilesDir(
                android.os.Environment.DIRECTORY_MUSIC,
            )
            val music = java.io.File(musicRoot, "MusicDownloader")
            val videos = java.io.File(
                context.getExternalFilesDir(
                    android.os.Environment.DIRECTORY_MOVIES,
                ),
                "MusicDownloader",
            )
            // Orphan thumbnails: covers in the music folder root
            // that no library row references. Shown for manual,
            // confirmed cleanup; anything under an hour old is
            // excluded so an in-progress download is safe. If the
            // library read fails this stays null and no cleanup
            // is offered — never guess the referenced set.
            orphanSummary = runCatching {
                val app = context.applicationContext as? MusicApp
                    ?: return@runCatching null
                // v3.27: trashed rows included, so a restorable
                // song's cover is never offered as an orphan.
                val referenced = SharedFileGuard.referencedCoverPaths(
                    app.repository.getAllSongsIncludingTrashedOnce(),
                )
                ThumbnailCache.summarize(
                    ThumbnailCache.findOrphans(
                        listOf(music),
                        referenced,
                        minAgeMs =
                            ThumbnailCache.ORPHAN_MANUAL_MIN_AGE_MS,
                    ),
                )
            }.getOrNull()
            // TikTok first: it claims its subtree inside the music
            // folder, so its files are never also counted as
            // library. Ringtones clips count with the library;
            // their trim temps classify as orphan temps instead.
            StorageSafety.scan(
                listOf(
                    java.io.File(music, "TikTok") to
                        StorageSafety.Bucket.TIKTOK,
                    music to StorageSafety.Bucket.LIBRARY,
                    java.io.File(musicRoot, "Ringtones") to
                        StorageSafety.Bucket.LIBRARY,
                    videos to StorageSafety.Bucket.VIDEO,
                    context.cacheDir to StorageSafety.Bucket.CACHE,
                ) + listOfNotNull(context.externalCacheDir).map {
                    it to StorageSafety.Bucket.CACHE
                },
            )
        }
    }
    fun mb(bytes: Long): String = formatFileSize(bytes)
    Text(
        text = stringResource(R.string.storage_title),
        style = MaterialTheme.typography.titleMedium,
    )
    val current = summary
    if (current == null) {
        Text(
            text = stringResource(R.string.storage_scanning),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        Text(
            text = stringResource(
                R.string.storage_breakdown,
                mb(current.total(StorageSafety.Bucket.LIBRARY).bytes),
                mb(current.total(StorageSafety.Bucket.TIKTOK).bytes),
                mb(current.total(StorageSafety.Bucket.VIDEO).bytes),
                mb(current.total(StorageSafety.Bucket.CACHE).bytes),
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val partial = current.total(StorageSafety.Bucket.PARTIAL)
        val quarantined =
            current.total(StorageSafety.Bucket.QUARANTINE)
        val temps = current.total(StorageSafety.Bucket.ORPHAN_TEMP)
        Text(
            text = stringResource(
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
    }
    orphanSummary?.let { orphans ->
        Text(
            text = stringResource(
                R.string.storage_orphan_thumbs,
                orphans.count,
                mb(orphans.bytes),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(
            enabled = orphans.count > 0,
            onClick = { confirmOrphanCleanup = true },
        ) { Text(stringResource(R.string.storage_clean_orphan_thumbs)) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(onClick = {
            scope.launch {
                val freed = kotlinx.coroutines.withContext(
                    kotlinx.coroutines.Dispatchers.IO,
                ) {
                    StorageSafety.clearCacheContents(
                        listOfNotNull(
                            context.cacheDir,
                            context.externalCacheDir,
                        ),
                    )
                }
                message = context.getString(
                    R.string.storage_freed, mb(freed),
                )
                refresh++
            }
        }) { Text(stringResource(R.string.storage_clear_cache)) }
        OutlinedButton(onClick = { confirmCleanup = true }) {
            Text(stringResource(R.string.storage_cleanup_broken))
        }
    }
    message?.let {
        Text(
            it,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.semantics {
                liveRegion = LiveRegionMode.Polite
            },
        )
    }
    if (confirmCleanup) {
        ResponsiveAlertDialog(
            onDismissRequest = { confirmCleanup = false },
            title = { Text(stringResource(R.string.storage_cleanup_broken)) },
            text = { Text(stringResource(R.string.storage_cleanup_body)) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    confirmCleanup = false
                    onCleanupBroken()
                    refresh++
                }) { Text(stringResource(R.string.storage_cleanup_confirm)) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = { confirmCleanup = false },
                ) { Text(stringResource(R.string.library_cancel)) }
            },
        )
    }
    if (confirmOrphanCleanup) {
        val orphans = orphanSummary
        ResponsiveAlertDialog(
            onDismissRequest = { confirmOrphanCleanup = false },
            title = {
                Text(stringResource(R.string.storage_clean_orphan_thumbs))
            },
            text = {
                Text(
                    stringResource(
                        R.string.storage_clean_orphan_body,
                        orphans?.count ?: 0,
                        mb(orphans?.bytes ?: 0L),
                    ),
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    confirmOrphanCleanup = false
                    scope.launch {
                        // Referenced covers are re-read at delete
                        // time, not reused from when the dialog
                        // opened, and the scan is redone inside
                        // cleanOrphans. Songs/videos never match.
                        val freed = kotlinx.coroutines.withContext(
                            kotlinx.coroutines.Dispatchers.IO,
                        ) {
                            runCatching {
                                val app = context.applicationContext
                                    as? MusicApp ?: return@runCatching 0L
                                // v3.27: re-read including
                                // trashed rows at delete time.
                                val referenced =
                                    SharedFileGuard.referencedCoverPaths(
                                        app.repository
                                            .getAllSongsIncludingTrashedOnce(),
                                    )
                                ThumbnailCache.cleanOrphans(
                                    listOf(app.downloadEngine.musicDir),
                                    referenced,
                                    confirmed = true,
                                )
                            }.getOrDefault(0L)
                        }
                        message = context.getString(
                    R.string.storage_freed, mb(freed),
                )
                        refresh++
                    }
                }) {
                    Text(
                        stringResource(
                            R.string.storage_clean_orphan_confirm,
                        ),
                    )
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = { confirmOrphanCleanup = false },
                ) { Text(stringResource(R.string.library_cancel)) }
            },
        )
    }
}

/**
 * Link Doctor preflight card (v4.60 slice B): one
 * ready link, judged before Download — kind, length,
 * exact-section duplicate mark, format truth, and
 * live/upcoming/wrong-section warnings. Warnings
 * never block: this card has no say over the
 * Download button, it only tells the truth early.
 * One column, full width, every line wraps, so a
 * 360px phone in English or Urdu shows it whole.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LinkDoctorCard(
    url: String,
    titleHint: String,
    chosenSection: ContentCategory?,
    batchCategoryName: String,
    onCategorySelected: (String) -> Unit,
    quality: String,
    inspection: com.offerpk.musicdownloader.download
        .DownloadEngine.LinkDoctorInspection?,
    checking: Boolean,
    checkEnabled: Boolean,
    onCheck: () -> Unit,
) {
    val report = LinkDoctorPolicy.report(
        url = url,
        chosenSection = chosenSection,
        quality = quality,
        metadata = inspection?.metadata,
        ownedSections = inspection?.ownedSections
            ?: emptySet(),
        queuedSections = inspection?.queuedSections
            ?: emptySet(),
        titleHint = titleHint,
    )
    fun sectionNames(
        sections: Set<ContentCategory>,
    ): String = ContentCategory.entries
        .filter { it in sections }
        .joinToString(", ") { it.name }
    // Localized section names, fixed entry order.
    val sectionLabels = ContentCategory.entries
        .associateWith { stringResource(it.labelRes) }
    fun localizedNames(
        sections: Set<ContentCategory>,
    ): String = ContentCategory.entries
        .filter { it in sections }
        .joinToString(", ") { sectionLabels.getValue(it) }
        .ifEmpty { sectionNames(sections) }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.v460_doctor_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(
                    when (report.kind) {
                        LinkDoctorPolicy.Kind.SINGLE ->
                            R.string.v460_doctor_kind_single
                        LinkDoctorPolicy.Kind.PLAYLIST ->
                            R.string.v460_doctor_kind_playlist
                        LinkDoctorPolicy.Kind.SHORTS ->
                            R.string.v460_doctor_kind_shorts
                        LinkDoctorPolicy.Kind.LIVE ->
                            R.string.v460_doctor_kind_live
                        LinkDoctorPolicy.Kind.UPCOMING ->
                            R.string.v460_doctor_kind_upcoming
                        LinkDoctorPolicy.Kind.UNKNOWN ->
                            R.string.v460_doctor_kind_unknown
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (report.title.isNotBlank()) {
                Text(
                    text = report.title,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (report.kind !=
                LinkDoctorPolicy.Kind.PLAYLIST
            ) {
                val durationText = LinkDoctorPolicy
                    .formatDuration(report.durationSec)
                Text(
                    text = when {
                        durationText != null -> stringResource(
                            R.string.v460_doctor_duration,
                            durationText,
                        )
                        inspection?.metadata != null ->
                            stringResource(
                                R.string
                                    .v460_doctor_duration_unknown,
                            )
                        else -> stringResource(
                            R.string.v460_doctor_not_checked,
                        )
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Text(
                text = stringResource(
                    R.string.v460_doctor_section_label,
                ),
                style = MaterialTheme.typography.labelLarge,
            )
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier.fillMaxWidth(),
            ) {
                val options = listOf(
                    "AUTO" to R.string.batch_category_auto,
                    ContentCategory.SONGS.name to
                        R.string.batch_category_songs,
                    ContentCategory.NAAT.name to
                        R.string.batch_category_naat,
                    ContentCategory.QAWWALI.name to
                        R.string.batch_category_qawwali,
                )
                options.forEachIndexed { index, (name, label) ->
                    SegmentedButton(
                        selected = batchCategoryName == name,
                        onClick = { onCategorySelected(name) },
                        shape = SegmentedButtonDefaults
                            .itemShape(
                                index = index,
                                count = options.size,
                            ),
                    ) { Text(stringResource(label)) }
                }
            }
            report.suggestedSection?.let { suggested ->
                if (suggested != chosenSection) {
                    Text(
                        text = stringResource(
                            R.string.v460_doctor_suggested,
                            sectionLabels.getValue(suggested),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
            }
            if (inspection != null &&
                report.kind != LinkDoctorPolicy.Kind.PLAYLIST
            ) {
                Text(
                    text = if (report.ownedSections
                            .isNotEmpty()
                    ) {
                        stringResource(
                            R.string.v460_doctor_owned_in,
                            localizedNames(
                                report.ownedSections,
                            ),
                        )
                    } else {
                        stringResource(
                            R.string.v460_doctor_owned_none,
                        )
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (report.queuedSections.isNotEmpty()) {
                    Text(
                        text = stringResource(
                            R.string.v460_doctor_queued_in,
                            localizedNames(
                                report.queuedSections,
                            ),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                val bestLabel = report.bestAudioExt
                    ?.uppercase() ?: "AUDIO"
                val bestText = if (report.bestAudioKbps > 0) {
                    stringResource(
                        R.string.v460_doctor_best_kbps,
                        bestLabel,
                        report.bestAudioKbps,
                    )
                } else {
                    bestLabel
                }
                Text(
                    text = when (report.formatVerdict) {
                        LinkDoctorPolicy.FormatVerdict
                            .MP3_FROM_AUDIO -> stringResource(
                            R.string.v460_doctor_format_mp3,
                            bestText,
                        )
                        LinkDoctorPolicy.FormatVerdict
                            .M4A_NATIVE -> stringResource(
                            R.string
                                .v460_doctor_format_m4a_native,
                            bestText,
                        )
                        LinkDoctorPolicy.FormatVerdict
                            .M4A_FALLBACK -> stringResource(
                            R.string
                                .v460_doctor_format_m4a_fallback,
                            bestText,
                        )
                        LinkDoctorPolicy.FormatVerdict
                            .NO_AUDIO -> stringResource(
                            R.string.v460_doctor_format_none,
                        )
                        LinkDoctorPolicy.FormatVerdict
                            .NOT_CHECKED -> stringResource(
                            R.string.v460_doctor_format_unknown,
                        )
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            report.warnings.forEach { warning ->
                val text = when (warning) {
                    LinkDoctorPolicy.Warning.LIVE_NOW ->
                        stringResource(
                            R.string.v460_doctor_warn_live,
                        )
                    LinkDoctorPolicy.Warning.UPCOMING ->
                        stringResource(
                            R.string.v460_doctor_warn_upcoming,
                        )
                    LinkDoctorPolicy.Warning.WAS_LIVE ->
                        stringResource(
                            R.string.v460_doctor_warn_was_live,
                        )
                    LinkDoctorPolicy.Warning.SHORTS ->
                        stringResource(
                            R.string.v460_doctor_warn_shorts,
                        )
                    LinkDoctorPolicy.Warning.PLAYLIST ->
                        stringResource(
                            R.string.v460_doctor_warn_playlist,
                        )
                    LinkDoctorPolicy.Warning
                        .DUPLICATE_IN_SECTION ->
                        stringResource(
                            R.string.v460_doctor_warn_duplicate,
                            chosenSection?.let {
                                sectionLabels.getValue(it)
                            } ?: "",
                        )
                    LinkDoctorPolicy.Warning
                        .OWNED_ELSEWHERE ->
                        stringResource(
                            R.string
                                .v460_doctor_warn_owned_elsewhere,
                            localizedNames(
                                report.ownedElsewhere
                                    .ifEmpty {
                                        report.ownedSections
                                    },
                            ),
                        )
                    LinkDoctorPolicy.Warning
                        .QUEUED_IN_SECTION,
                    LinkDoctorPolicy.Warning
                        .QUEUED_ELSEWHERE,
                    -> stringResource(
                        R.string.v460_doctor_warn_queued,
                        localizedNames(report.queuedSections),
                    )
                    LinkDoctorPolicy.Warning.WRONG_SECTION ->
                        stringResource(
                            R.string
                                .v460_doctor_warn_wrong_section,
                            report.suggestedSection?.let {
                                sectionLabels.getValue(it)
                            } ?: "",
                            chosenSection?.let {
                                sectionLabels.getValue(it)
                            } ?: "",
                        )
                    LinkDoctorPolicy.Warning
                        .CONFLICTING_SECTION ->
                        stringResource(
                            R.string
                                .v460_doctor_warn_conflicting,
                        )
                    LinkDoctorPolicy.Warning.LONG_DURATION ->
                        stringResource(
                            R.string.v460_doctor_warn_long,
                        )
                    // Already said by the format /
                    // length lines above; no repeat.
                    LinkDoctorPolicy.Warning.NO_AUDIO_FORMAT,
                    LinkDoctorPolicy.Warning
                        .DURATION_UNKNOWN,
                    -> null
                }
                if (text != null) {
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            if (inspection?.error != null) {
                Text(
                    text = stringResource(
                        R.string.v460_doctor_check_failed,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (checking) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement =
                        Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(
                            R.string.v460_doctor_checking,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            } else if (report.kind !=
                LinkDoctorPolicy.Kind.PLAYLIST
            ) {
                OutlinedButton(
                    onClick = onCheck,
                    enabled = checkEnabled,
                    modifier = Modifier.fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            if (inspection == null) {
                                R.string
                                    .v460_doctor_check_button
                            } else {
                                R.string
                                    .v460_doctor_retry_button
                            },
                        ),
                    )
                }
            }
            Text(
                text = stringResource(
                    R.string.v460_doctor_never_blocks,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme
                    .onSurfaceVariant,
            )
        }
    }
}

/**
 * Preview of a pasted batch before anything queues: ready counts by
 * platform, duplicates removed, unsupported / private-looking links
 * marked (host + reason only, never clickable, never auto-opened),
 * and the one category choice preserved for the whole batch.
 */
@Composable
private fun BatchPreviewCard(
    intake: BatchIntakeResult,
    batchCategoryName: String,
    onCategorySelected: (String) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.batch_preview_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(
                    R.string.batch_preview_counts,
                    intake.readyCount(BatchPlatform.YOUTUBE),
                    intake.readyCount(BatchPlatform.FACEBOOK),
                    intake.readyCount(BatchPlatform.TIKTOK),
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            val otherReady = intake.readyCount(BatchPlatform.INSTAGRAM) +
                intake.readyCount(BatchPlatform.WEB)
            if (otherReady > 0) {
                Text(
                    text = stringResource(
                        R.string.batch_preview_other, otherReady,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Text(
                text = if (intake.readyItems.isEmpty()) {
                    stringResource(R.string.batch_none_ready)
                } else {
                    stringResource(
                        R.string.batch_ready_count,
                        intake.readyItems.size,
                    )
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            if (intake.duplicateCount > 0) {
                Text(
                    text = stringResource(
                        R.string.batch_duplicates_removed,
                        intake.duplicateCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (intake.unsupportedCount > 0) {
                Text(
                    text = stringResource(
                        R.string.batch_unsupported_count,
                        intake.unsupportedCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (intake.privateLookingCount > 0) {
                Text(
                    text = stringResource(
                        R.string.batch_private_count,
                        intake.privateLookingCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // Problem links: host + reason only, plain text.
            intake.items
                .filter { it.status != BatchLinkStatus.READY }
                .take(5)
                .forEach { item ->
                    val reason = when (item.reason) {
                        BatchLinkReason.DUPLICATE ->
                            R.string.batch_problem_duplicate
                        BatchLinkReason.NOT_A_VIDEO_LINK ->
                            R.string.batch_problem_not_video
                        BatchLinkReason.PRIVATE_PLAYLIST,
                        BatchLinkReason.PRIVATE_OR_LOGIN_LINK,
                        BatchLinkReason.CREDENTIALS_IN_LINK,
                        BatchLinkReason.LOCAL_OR_PRIVATE_HOST,
                        -> R.string.batch_problem_private
                        else -> R.string.batch_problem_unsupported
                    }
                    Text(
                        text = stringResource(
                            reason, item.displayHost,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            if (intake.readyItems.any { it.isPlaylist }) {
                Text(
                    text = stringResource(R.string.batch_playlist_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (intake.truncatedCount > 0) {
                Text(
                    text = stringResource(
                        R.string.batch_truncated, intake.truncatedCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = stringResource(R.string.batch_category_label),
                style = MaterialTheme.typography.labelLarge,
            )
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier.fillMaxWidth(),
            ) {
                val options = listOf(
                    "AUTO" to R.string.batch_category_auto,
                    ContentCategory.SONGS.name to
                        R.string.batch_category_songs,
                    ContentCategory.NAAT.name to
                        R.string.batch_category_naat,
                    ContentCategory.QAWWALI.name to
                        R.string.batch_category_qawwali,
                )
                options.forEachIndexed { index, (name, label) ->
                    SegmentedButton(
                        selected = batchCategoryName == name,
                        onClick = { onCategorySelected(name) },
                        shape = SegmentedButtonDefaults.itemShape(
                            index = index, count = options.size,
                        ),
                    ) { Text(stringResource(label)) }
                }
            }
            Text(
                text = stringResource(R.string.batch_category_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.batch_never_opened),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * One reset/undo banner (v4.37). [snapshot] is non-null
 * only while Undo is offered; it holds raw values of the
 * group's allow-listed keys and lives in memory only.
 */
private data class SettingsResetBanner(
    val group: SettingsResetGroup,
    val snapshot: Map<String, Any?>?,
    val message: String,
)
