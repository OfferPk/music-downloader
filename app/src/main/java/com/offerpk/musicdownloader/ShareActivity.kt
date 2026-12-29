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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.download.ShareDownloadOutcome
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
    // same link twice.
    private val startGate = ShareStartGate()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as MusicApp

        val subject =
            intent?.getStringExtra(Intent.EXTRA_SUBJECT)?.trim().orEmpty()
        val text = intent?.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
            .ifEmpty { subject }
        val shared = extractSharedDownload(text, subject)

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

        setContent {
            MusicDownloaderTheme {
                ShareSheet(
                    shared = shared,
                    hasNetwork = hasNetwork(),
                    engineReady = app.downloadEngine.engineReady
                        .collectAsState().value,
                    initialFormat = app.settings.downloadQuality,
                    onFormatChange = { app.settings.downloadQuality = it },
                    onDownload = { category ->
                        shared?.let { startDownload(it, category) }
                    },
                    onDismiss = { finish() },
                )
            }
        }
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
    ) {
        if (!startGate.tryBegin()) return
        if (!hasNetwork()) {
            Toast.makeText(
                this,
                R.string.share_no_network,
                Toast.LENGTH_LONG,
            ).show()
            finish()
            return
        }
        // No "started" toast yet (v3.16): nothing has started
        // until the engine answers with the real outcome below.
        lifecycleScope.launch {
            val ready = withTimeoutOrNull(ENGINE_WAIT_MS) {
                app.downloadEngine.engineReady.first { it }
            }
            if (ready == null) {
                Toast.makeText(
                    this@ShareActivity,
                    R.string.share_engine_failed,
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
                    app.downloadEngine.download(shared.url, category = category)
                ShareSource.FACEBOOK ->
                    app.facebookVideoEngine.download(shared.url, category)
                // TikTok keeps its own engine and its own folder,
                // with the category as a subfolder inside it.
                ShareSource.TIKTOK ->
                    app.tiktokAudioEngine.download(shared.url, category)
                ShareSource.INSTAGRAM, ShareSource.WEB ->
                    app.downloadEngine.downloadSharedAudio(
                        shared.url,
                        shared.source.label,
                        category,
                    )
            }
            // Say exactly what happened (v3.16): queued, already
            // queued, waiting for Wi-Fi/budget/schedule, saved
            // behind another job, duplicate check running, paused
            // without saving, or not started.
            Toast.makeText(
                this@ShareActivity,
                shareOutcomeMessage(outcome),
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

    private fun hasNetwork(): Boolean {
        val manager =
            getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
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
    onFormatChange: (String) -> Unit,
    onDownload: (ContentCategory?) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var format by remember { mutableStateOf(initialFormat) }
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
                    SingleChoiceSegmentedButtonRow(
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        SegmentedButton(
                            selected = format == SettingsStore.QUALITY_MP3_128,
                            onClick = {
                                format = SettingsStore.QUALITY_MP3_128
                                onFormatChange(format)
                            },
                            shape = SegmentedButtonDefaults.itemShape(
                                index = 0,
                                count = 3,
                            ),
                        ) { Text("128k") }
                        SegmentedButton(
                            selected = format == SettingsStore.QUALITY_MP3_320,
                            onClick = {
                                format = SettingsStore.QUALITY_MP3_320
                                onFormatChange(format)
                            },
                            shape = SegmentedButtonDefaults.itemShape(
                                index = 1,
                                count = 3,
                            ),
                        ) { Text("320k") }
                        SegmentedButton(
                            selected = format == SettingsStore.QUALITY_M4A_BEST,
                            onClick = {
                                format = SettingsStore.QUALITY_M4A_BEST
                                onFormatChange(format)
                            },
                            shape = SegmentedButtonDefaults.itemShape(
                                index = 2,
                                count = 3,
                            ),
                        ) { Text("M4A") }
                    }
                }
            }

            if (!hasNetwork) {
                Text(
                    text = stringResource(R.string.share_no_network),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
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
                        )
                    },
                    enabled = hasNetwork && engineReady && !started,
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
