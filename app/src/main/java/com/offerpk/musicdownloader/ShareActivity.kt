package com.offerpk.musicdownloader

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.download.DownloadQualityPolicy
import com.offerpk.musicdownloader.download.FacebookDownloadOptions
import com.offerpk.musicdownloader.download.QueueDownloadOptions
import com.offerpk.musicdownloader.download.ShareNetworkPolicy
import com.offerpk.musicdownloader.download.ShareDownloadOutcome
import com.offerpk.musicdownloader.download.ShareHeldFallbackPolicy
import com.offerpk.musicdownloader.download.ShareSource
import com.offerpk.musicdownloader.download.ShareStartGate
import com.offerpk.musicdownloader.download.SharedDownload
import com.offerpk.musicdownloader.download.extractSharedDownload
import com.offerpk.musicdownloader.download.preselectedShareCategory
import com.offerpk.musicdownloader.ui.MusicDownloaderTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Share-to-download trampoline: the ACTION_SEND target for TikTok,
 * YouTube, Instagram, Facebook and browser shares.
 *
 * Transparent and excluded from recents, so the user is never ripped
 * out of the app they shared from. With "Auto-start share downloads"
 * on (Settings), the link goes straight into the background queue
 * with a Toast and this activity finishes at once. Otherwise a
 * compact bottom sheet shows the detected source/link and format,
 * and only the Download tap enqueues anything. Either way the
 * download itself runs in the existing queue + foreground service
 * (notification progress, Cancel), and finishing here returns the
 * user to the source app.
 */
class ShareActivity : ComponentActivity() {
    // v4.32 in-app language, applied before any UI.
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(
            com.offerpk.musicdownloader.data
                .AppLanguageContext.wrap(newBase),
        )
    }


    private lateinit var app: MusicApp

    // One tap = one hand-off (v3.16): the sheet stays up while
    // the engine warms up, and a double tap used to enqueue the
    // same link twice. v4.42: a fresh gate per share, because
    // singleTop delivers a second share to onNewIntent — the
    // old one-shot gate (and no onNewIntent at all) silently
    // ignored every share after the first.
    private var startGate = ShareStartGate()

    /** True while a hand-off is waiting on the engine. */
    private var handOffInFlight = false

    /** The share the sheet currently shows (v4.42). */
    private val sheetShared =
        mutableStateOf<SharedDownload?>(null)

    /** Bumped per share so sheet choices reset (v4.42). */
    private val sheetNonce = mutableIntStateOf(0)

    private var contentSet = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as MusicApp
        handleShare(intent)
    }

    /**
     * Second share while this singleTop activity is up
     * (v4.42): the new link replaces the sheet (choices
     * reset), auto-starts in auto-start mode, or — while
     * the first hand-off is still in flight — is saved
     * to the held store. It is never silently ignored.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShare(intent)
    }

    private fun handleShare(intent: Intent?) {
        val subject =
            intent?.getStringExtra(Intent.EXTRA_SUBJECT)?.trim().orEmpty()
        val text = intent?.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
            .ifEmpty { subject }
        val shared = extractSharedDownload(text, subject)

        if (handOffInFlight) {
            // First hand-off still owns the finish(); this
            // link goes to the held store, kept and
            // visible, instead of vanishing.
            if (shared != null) {
                // v4.43: toast follows the HeldSaveResult
                // (full store says so), held reason is
                // the actual blocker.
                val outcome = saveHeldFallback(
                    shared,
                    preselectedShareCategory(shared)
                        .takeIf { it != ContentCategory.SONGS },
                    blocker = if (!hasNetwork()) {
                        ShareHeldFallbackPolicy.Blocker.OFFLINE
                    } else {
                        ShareHeldFallbackPolicy.Blocker
                            .HAND_OFF_IN_FLIGHT
                    },
                )
                Toast.makeText(
                    this,
                    shareOutcomeMessage(outcome),
                    Toast.LENGTH_LONG,
                ).show()
            }
            return
        }
        // Fresh share, fresh one-tap gate and sheet state.
        startGate = ShareStartGate()

        if (shared != null && app.settings.autoStartShareDownloads) {
            // No sheet in auto-start mode. A Naat/Qawwali signal in
            // the caption routes explicitly; a Songs pre-selection
            // means "no signal", so pass null and let the engine
            // auto-classify from the real title (a bare Naat link
            // must not be forced into Songs).
            startDownload(
                shared,
                preselectedShareCategory(shared)
                    .takeIf { it != ContentCategory.SONGS },
            )
            return
        }

        sheetShared.value = shared
        sheetNonce.intValue++
        if (contentSet) return
        contentSet = true
        setContent {
            MusicDownloaderTheme {
                // key(): a new share rebuilds the sheet, so
                // category/format/started choices from the
                // previous link never leak into this one.
                key(sheetNonce.intValue) {
                    ShareSheet(
                        shared = sheetShared.value,
                        hasNetwork = hasNetwork(),
                        engineReady = app.downloadEngine.engineReady
                            .collectAsState().value,
                        initialFormat = app.settings.downloadQuality,
                        sectionQualities =
                            ContentCategory.entries
                                .associateWith {
                                    app.settings
                                        .qualityForCategory(it)
                                },
                        onDownload = { category, format ->
                            val current = sheetShared.value
                            if (current != null) {
                                // v4.43: the format rides
                                // THIS job's options snapshot;
                                // the global setting is
                                // written only if the job is
                                // accepted (see startDownload),
                                // never before the outcome.
                                startDownload(
                                    current, category, format,
                                )
                            }
                        },
                        onDismiss = { finish() },
                    )
                }
            }
        }
    }

    /**
     * Save a shared link straight to the held store
     * (v4.42): used when a hand-off cannot run now
     * (another share in flight, engine never became
     * ready) so the link is kept and visible on the
     * queue screen instead of lost with a toast.
     */
    /**
     * This job's exact options snapshot for the held
     * store (v4.44): category/format chosen on the
     * sheet (or the current engine choice for
     * Facebook/TikTok/auto-start) ride the held line,
     * so the drain starts the job the user asked for
     * — never whatever the global choice became later.
     */
    private fun heldOptionsFor(
        shared: SharedDownload,
        format: String?,
        category: ContentCategory? = null,
    ): String = when (shared.source) {
        // v4.58: no sheet format = the known section's
        // quality (seeded from global); an unknown
        // section keeps the global choice, never a guess.
        ShareSource.YOUTUBE -> QueueDownloadOptions.snapshot(
            QueueDownloadOptions.Source.YOUTUBE,
            format ?: category?.let {
                app.settings.qualityForCategory(it)
            } ?: app.settings.downloadQuality,
        ).encode()
        ShareSource.INSTAGRAM, ShareSource.WEB ->
            QueueDownloadOptions.snapshot(
                QueueDownloadOptions.Source.SHARED,
                format ?: category?.let {
                    app.settings.qualityForCategory(it)
                } ?: app.settings.downloadQuality,
            ).encode()
        ShareSource.FACEBOOK -> FacebookDownloadOptions.snapshot(
            app.facebookVideoEngine.mode.value,
            app.facebookVideoEngine.videoQuality.value,
        ).encode()
        ShareSource.TIKTOK ->
            QueueDownloadOptions.tiktokSnapshot().encode()
    }

    private fun saveHeldFallback(
        shared: SharedDownload,
        category: ContentCategory?,
        blocker: ShareHeldFallbackPolicy.Blocker,
        options: String? = null,
    ): ShareDownloadOutcome {
        val owner = when (shared.source) {
            ShareSource.FACEBOOK -> "facebook"
            ShareSource.TIKTOK -> "tiktok"
            else -> "youtube"
        }
        // v4.43: held reason = actual blocker (WIFI
        // only when truly offline), and the result —
        // saved or refused-full — is what the toast
        // says. Never a blanket "saved".
        val result = app.downloadEngine.saveHeldLink(
            owner, shared.url, category,
            // v4.44: format snapshot always rides held.
            options ?: heldOptionsFor(shared, null, category),
            heldGate = ShareHeldFallbackPolicy
                .heldGate(blocker),
            wifiOnly = ShareHeldFallbackPolicy
                .wifiOnly(blocker),
            // The user's own share tap: protected.
            manualAsk = true,
        )
        return ShareHeldFallbackPolicy.toastOutcome(result)
    }

    /**
     * Enqueue on the right engine and leave. The engine may still be
     * unpacking on a cold start, so wait for it (bounded) instead of
     * dropping the share; the sheet stays up meanwhile, and in
     * auto-start mode the Toast already told the user it is coming.
     */
    private fun startDownload(
        shared: SharedDownload,
        category: ContentCategory?,
        format: String? = null,
    ) {
        if (!startGate.tryBegin()) return
        handOffInFlight = true
        // v4.42 offline share: no more toast-and-finish
        // losing the link. An offline share submits
        // with this job's own Wi-Fi-only flag, so the
        // existing gate paths hold it (waiting slot or
        // held overflow) and it auto-starts when
        // unmetered Wi-Fi returns — gates not bypassed,
        // link not lost, toast says exactly that.
        val offline = !hasNetwork()
        // v4.43: the sheet format is this job's own
        // options snapshot (Facebook/TikTok formats are
        // fixed by their engines); the global quality
        // is written only on an accepted outcome.
        // v4.44: exact snapshot for every source, so
        // category/format survive queue, waiting and
        // the held fallback alike.
        val jobOptions = heldOptionsFor(shared, format, category)
        fun persistGlobalIfAccepted(
            outcome: ShareDownloadOutcome,
        ) {
            // Only sources with a sheet format choice
            // may persist it globally (never FB/TikTok).
            if (format != null &&
                (shared.source == ShareSource.YOUTUBE ||
                    shared.source == ShareSource.INSTAGRAM ||
                    shared.source == ShareSource.WEB) &&
                ShareHeldFallbackPolicy
                    .persistGlobalQuality(outcome)
            ) {
                // v4.58: an explicit section remembers
                // the format in its own key only; the
                // global choice moves only when no
                // section was chosen (auto-classify).
                if (category != null) {
                    app.settings.setQualityForCategory(
                        category, format,
                    )
                } else {
                    app.settings.downloadQuality = format
                }
            }
        }
        // No "started" toast yet (v3.16): nothing has started
        // until the engine answers with the real outcome below.
        // v4.44: hand-off runs on an app scope, not the
        // activity lifecycle — dismissing the sheet
        // during the bounded engine wait must not cancel
        // the hand-off and lose the link; it still
        // queues or held-saves and toasts the truth.
        CoroutineScope(SupervisorJob() + Dispatchers.Main)
            .launch {
            val ready = withTimeoutOrNull(ENGINE_WAIT_MS) {
                app.downloadEngine.engineReady.first { it }
            }
            if (ready == null) {
                // Engine never came up: save the link to
                // the held store (kept, visible, restored
                // on next launch) instead of losing it.
                // v4.43: toast = the actual result, held
                // reason = the actual blocker, global
                // quality only if the save was accepted.
                val outcome = saveHeldFallback(
                    shared, category,
                    blocker = if (offline) {
                        ShareHeldFallbackPolicy.Blocker.OFFLINE
                    } else {
                        ShareHeldFallbackPolicy.Blocker
                            .ENGINE_NOT_READY
                    },
                    options = jobOptions,
                )
                persistGlobalIfAccepted(outcome)
                Toast.makeText(
                    applicationContext,
                    if (offline &&
                        outcome ==
                        ShareDownloadOutcome.HELD_SAVED
                    ) {
                        R.string.share_saved_offline
                    } else {
                        shareOutcomeMessage(outcome)
                    },
                    Toast.LENGTH_LONG,
                ).show()
                finish()
                return@launch
            }
            // The selected chip travels with THIS download through
            // its engine (never a shared "next download" slot), so a
            // queued share cannot be re-routed by another download
            // finishing first. Folder, public subfolder and library
            // category all follow it; sections never mix.
            val outcome = when (shared.source) {
                ShareSource.YOUTUBE ->
                    app.downloadEngine.download(
                        shared.url, category = category,
                        options = jobOptions,
                        wifiOnly = offline,
                        manualAsk = true,
                    )
                ShareSource.FACEBOOK ->
                    app.facebookVideoEngine.download(
                        shared.url, category,
                        options = jobOptions,
                        wifiOnly = offline,
                        manualAsk = true,
                    )
                // TikTok keeps its own engine and its own folder,
                // with the category as a subfolder inside it.
                ShareSource.TIKTOK ->
                    app.tiktokAudioEngine.download(
                        shared.url, category,
                        options = jobOptions,
                        wifiOnly = offline,
                        manualAsk = true,
                    )
                ShareSource.INSTAGRAM, ShareSource.WEB ->
                    app.downloadEngine.downloadSharedAudio(
                        shared.url,
                        shared.source.label,
                        category,
                        options = jobOptions,
                        wifiOnly = offline,
                        manualAsk = true,
                    )
            }
            // v4.43: global quality only on acceptance.
            persistGlobalIfAccepted(outcome)
            // Say exactly what happened (v3.16): queued, already
            // queued, waiting for Wi-Fi/budget/schedule, saved
            // behind another job, duplicate check running, paused
            // without saving, or not started.
            Toast.makeText(
                applicationContext,
                // Offline + held = the honest saved-offline
                // line, not "Wi-Fi Only is on" (it may not
                // be; the job's own flag is holding it).
                if (offline &&
                    (outcome ==
                        ShareDownloadOutcome.WAITING_WIFI ||
                        outcome ==
                        ShareDownloadOutcome.HELD_SAVED)
                ) {
                    R.string.share_saved_offline
                } else {
                    shareOutcomeMessage(outcome)
                },
                if (outcome == ShareDownloadOutcome.QUEUED ||
                    outcome == ShareDownloadOutcome.ALREADY_QUEUED
                ) {
                    Toast.LENGTH_SHORT
                } else {
                    Toast.LENGTH_LONG
                },
            ).show()
            finish()
        }
    }

    private fun hasNetwork(): Boolean = try {
        val manager =
            getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        // v4.44: captive/unvalidated is not online.
        ShareNetworkPolicy.isOnline(
            hasInternet = capabilities.hasCapability(
                NetworkCapabilities.NET_CAPABILITY_INTERNET,
            ),
            validated = capabilities.hasCapability(
                NetworkCapabilities.NET_CAPABILITY_VALIDATED,
            ),
            captivePortal = capabilities.hasCapability(
                NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL,
            ),
        )
    } catch (_: Exception) {
        false
    }

    private companion object {
        const val ENGINE_WAIT_MS = 30_000L
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShareSheet(
    shared: SharedDownload?,
    hasNetwork: Boolean,
    engineReady: Boolean,
    initialFormat: String,
    sectionQualities: Map<ContentCategory, String> =
        emptyMap(),
    // v4.42: format is sheet-local state; it reaches
    // the caller (and the global setting) only through
    // this Download tap, never on a chip tap.
    onDownload: (ContentCategory?, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // v4.58: a Naat/Qawwali signal starts on that
    // section's quality; untouched Songs means the
    // section is still unknown, so the global quality
    // shows. A hand-picked format then stays put.
    var format by remember(shared) {
        mutableStateOf(
            shared?.let { preselectedShareCategory(it) }
                ?.takeIf { it != ContentCategory.SONGS }
                ?.let { sectionQualities[it] }
                ?: initialFormat,
        )
    }
    var formatPicked by remember(shared) {
        mutableStateOf(false)
    }
    // Auto-classified from the shared caption/subject; one tap on
    // another chip overrides it for this download only.
    var category by remember(shared) {
        mutableStateOf(
            shared?.let { preselectedShareCategory(it) }
                ?: ContentCategory.SONGS,
        )
    }
    // Untouched Songs = "no signal yet": the engine auto-classifies
    // from the real title. Tapping any chip (Songs included) or a
    // Naat/Qawwali pre-selection is an explicit routing choice.
    var categoryPicked by remember(shared) { mutableStateOf(false) }
    var started by remember(shared) { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (shared == null) {
                Text(
                    text = stringResource(R.string.share_unsupported_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = stringResource(R.string.share_unsupported_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.library_cancel))
                }
                return@Column
            }

            Text(
                text = stringResource(
                    R.string.share_title,
                    shared.source.label,
                ),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = shared.url,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.share_category),
                    style = MaterialTheme.typography.labelLarge,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ContentCategory.entries.forEach { option ->
                        FilterChip(
                            selected = category == option,
                            onClick = {
                                category = option
                                categoryPicked = true
                                if (!formatPicked) {
                                    sectionQualities[option]
                                        ?.let { format = it }
                                }
                            },
                            label = { Text(stringResource(option.labelRes)) },
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.share_category_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Format: the saved audio format for audio sources;
            // Facebook is a video and TikTok is fixed MP3, so those
            // say so instead of offering a choice that does nothing.
            when (shared.source) {
                ShareSource.FACEBOOK -> Text(
                    text = stringResource(R.string.share_format_video),
                    style = MaterialTheme.typography.bodyMedium,
                )
                ShareSource.TIKTOK -> Text(
                    text = stringResource(R.string.share_format_tiktok),
                    style = MaterialTheme.typography.bodyMedium,
                )
                else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.download_quality),
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.semantics {
                            heading()
                        },
                    )
                    // Per-minute estimate with every
                    // option (v4.58), TalkBack included.
                    val formatOptions = listOf(
                        SettingsStore.QUALITY_MP3_128 to "128k",
                        SettingsStore.QUALITY_MP3_320 to "320k",
                        SettingsStore.QUALITY_M4A_BEST to "M4A",
                    )
                    SingleChoiceSegmentedButtonRow(
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        formatOptions.forEachIndexed {
                                index, option ->
                            val (value, label) = option
                            val optionLabel = stringResource(
                                R.string
                                    .v458_quality_option_a11y,
                                label,
                                DownloadQualityPolicy
                                    .formatMb(
                                        DownloadQualityPolicy
                                            .mbPerMinute(value),
                                    ),
                            )
                            SegmentedButton(
                                selected = format == value,
                                onClick = {
                                    format = value
                                    formatPicked = true
                                },
                                shape = SegmentedButtonDefaults
                                    .itemShape(
                                        index = index,
                                        count =
                                            formatOptions.size,
                                    ),
                                modifier = Modifier.semantics {
                                    contentDescription =
                                        optionLabel
                                },
                            ) { Text(label, maxLines = 1) }
                        }
                    }
                    Row(modifier = Modifier.fillMaxWidth()) {
                        formatOptions.forEach { option ->
                            Text(
                                text = stringResource(
                                    R.string
                                        .v458_quality_per_minute_short,
                                    DownloadQualityPolicy
                                        .formatMb(
                                            DownloadQualityPolicy
                                                .mbPerMinute(
                                                    option.first,
                                                ),
                                        ),
                                ),
                                style = MaterialTheme
                                    .typography.bodySmall,
                                color = MaterialTheme
                                    .colorScheme
                                    .onSurfaceVariant,
                                textAlign = androidx.compose
                                    .ui.text.style.TextAlign
                                    .Center,
                                maxLines = 1,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    if (format ==
                        SettingsStore.QUALITY_M4A_BEST
                    ) {
                        Text(
                            text = stringResource(
                                R.string
                                    .v458_quality_m4a_note,
                            ),
                            style = MaterialTheme.typography
                                .bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                }
            }

            if (!hasNetwork) {
                // Not an error any more (v4.42): Download
                // saves the link for Wi-Fi's return.
                Text(
                    text = stringResource(R.string.share_no_network),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (!engineReady || started) {
                Text(
                    text = stringResource(R.string.download_preparing),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.library_cancel))
                }
                Button(
                    onClick = {
                        started = true
                        onDownload(
                            category.takeIf {
                                categoryPicked ||
                                    it != ContentCategory.SONGS
                            },
                            format,
                        )
                    },
                    // v4.42: offline Download saves the link
                    // through the gate paths; it is not
                    // a dead button any more.
                    // v4.44: engine-not-ready is not a dead
                    // button either — the tap bounded-waits
                    // for the engine and falls back to the
                    // held store (category/format exact),
                    // so Download stays enabled.
                    enabled = !started,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.download_button))
                }
            }
        }
    }
}

/** Toast text for each truthful share outcome (v3.16). */
private fun shareOutcomeMessage(
    outcome: ShareDownloadOutcome,
): Int = when (outcome) {
    ShareDownloadOutcome.QUEUED -> R.string.share_started
    ShareDownloadOutcome.ALREADY_QUEUED ->
        R.string.share_already_queued
    ShareDownloadOutcome.WAITING_WIFI -> R.string.share_waiting_wifi
    ShareDownloadOutcome.WAITING_BUDGET ->
        R.string.share_waiting_budget
    ShareDownloadOutcome.WAITING_SCHEDULE ->
        R.string.share_waiting_schedule
    ShareDownloadOutcome.HELD_SAVED -> R.string.share_held_saved
    ShareDownloadOutcome.HELD_REFUSED_FULL ->
        R.string.share_held_full
    ShareDownloadOutcome.CHECKING_DUPLICATE ->
        R.string.share_checking_duplicate
    ShareDownloadOutcome.PAUSED_NOT_SAVED ->
        R.string.share_paused_not_saved
    ShareDownloadOutcome.NOT_STARTED -> R.string.share_not_started
}
