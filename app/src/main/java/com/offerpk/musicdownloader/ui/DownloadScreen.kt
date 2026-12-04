package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.download.DownloadState
import com.offerpk.musicdownloader.download.DownloadViewModel
import com.offerpk.musicdownloader.update.UpdateState
import com.offerpk.musicdownloader.update.UpdateViewModel

@Composable
fun DownloadScreen(
    viewModel: DownloadViewModel,
    updateViewModel: UpdateViewModel,
    settings: SettingsStore,
    sharedLink: String? = null,
    autoDownloadShared: Boolean = false,
    onSharedLinkConsumed: () -> Unit = {},
    onOpenLibrary: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    val ready by viewModel.engineReady.collectAsState()
    val ytdlpVersion by viewModel.ytdlpVersion.collectAsState()
    val format by viewModel.audioFormat.collectAsState()
    val updateState by updateViewModel.state.collectAsState()

    var url by rememberSaveable { mutableStateOf("") }
    val clipboardManager = LocalClipboardManager.current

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
    var autoResume by rememberSaveable { mutableStateOf(settings.autoResume) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.download_title),
            style = MaterialTheme.typography.headlineSmall,
        )

        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text(stringResource(R.string.download_hint)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(
                onClick = {
                    val pasted = clipboardManager.getText()?.text?.trim().orEmpty()
                    if (pasted.isNotEmpty()) url = pasted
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
                onClick = { viewModel.download(url) },
                enabled = url.isNotBlank() && ready &&
                    state !is DownloadState.Downloading &&
                    state !is DownloadState.FetchingInfo,
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.download_button))
            }
        }

        // Format choice.
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.download_format),
                style = MaterialTheme.typography.labelLarge,
            )
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = format == SettingsStore.FORMAT_MP3,
                    onClick = { viewModel.setAudioFormat(SettingsStore.FORMAT_MP3) },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                ) { Text("MP3") }
                SegmentedButton(
                    selected = format == SettingsStore.FORMAT_M4A,
                    onClick = { viewModel.setAudioFormat(SettingsStore.FORMAT_M4A) },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                ) { Text("M4A") }
            }
        }

        // Status.
        when (val s = state) {
            DownloadState.Preparing -> StatusCard(
                icon = { CircularProgressIndicator(modifier = Modifier.size(24.dp)) },
                text = stringResource(R.string.download_preparing),
            )
            is DownloadState.FetchingInfo -> StatusCard(
                icon = { CircularProgressIndicator(modifier = Modifier.size(24.dp)) },
                text = stringResource(R.string.download_fetching),
            )
            is DownloadState.Downloading -> {
                // Same Card shell as every other status — before this the
                // downloading state was a bare column.
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = s.title,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = if (s.percent >= 0) "${s.percent.toInt()}%" else "…",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        if (s.percent >= 0) {
                            LinearProgressIndicator(
                                progress = { s.percent / 100f },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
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
        SettingRow(
            title = stringResource(R.string.settings_bt_autoplay),
            description = stringResource(R.string.settings_bt_autoplay_desc),
            checked = btAutoplay,
            onCheckedChange = {
                btAutoplay = it
                settings.bluetoothAutoplay = it
            },
        )
        SettingRow(
            title = stringResource(R.string.settings_auto_resume),
            description = stringResource(R.string.settings_auto_resume_desc),
            checked = autoResume,
            onCheckedChange = {
                autoResume = it
                settings.autoResume = it
            },
        )
        Text(
            text = stringResource(R.string.settings_bt_permission),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // App updates — the in-app refresh: check for a new version
        // yourself, or let the app check quietly on launch.
        Text(
            text = stringResource(R.string.settings_updates_title),
            style = MaterialTheme.typography.titleMedium,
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
private fun StatusCard(
    icon: @Composable () -> Unit,
    text: String,
    details: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    var showDetails by rememberSaveable { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                icon()
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                if (actionLabel != null && onAction != null) {
                    OutlinedButton(onClick = onAction) { Text(actionLabel) }
                }
            }
            // The raw downloader log, only behind a "Details" toggle —
            // the short message above is what the user reads first.
            if (details != null) {
                TextButton(onClick = { showDetails = !showDetails }) {
                    Text(
                        stringResource(
                            if (showDetails) {
                                R.string.download_error_hide_details
                            } else {
                                R.string.download_error_details
                            },
                        ),
                    )
                }
                if (showDetails) {
                    Text(
                        text = details,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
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
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
