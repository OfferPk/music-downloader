package com.offerpk.musicdownloader.ui

import android.content.Intent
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
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.EffectiveAppLanguage
import com.offerpk.musicdownloader.download.DownloadState
import com.offerpk.musicdownloader.download.ScheduleWaitReason
import com.offerpk.musicdownloader.download.DownloadedSong
import com.offerpk.musicdownloader.download.BatchIntakeResult
import com.offerpk.musicdownloader.download.PasteAutoDownloadDecision
import com.offerpk.musicdownloader.download.PasteAutoDownloadPolicy
import com.offerpk.musicdownloader.download.TikTokViewModel
import kotlinx.coroutines.delay
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date

@Composable
fun TikTokScreen(
    viewModel: TikTokViewModel,
    sharedLink: String? = null,
    autoDownloadShared: Boolean = false,
    onSharedLinkConsumed: () -> Unit = {},
    onPasteAutoDownload: (BatchIntakeResult) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    val ready by viewModel.engineReady.collectAsState()
    val ytdlpVersion by viewModel.ytdlpVersion.collectAsState()
    val songs by viewModel.songs.collectAsState()
    val context = LocalContext.current

    var url by rememberSaveable { mutableStateOf("") }
    val clipboardManager = LocalClipboardManager.current
    var songToDelete by remember { mutableStateOf<DownloadedSong?>(null) }

    // Paste-to-download (v3.62): same policy as the Download
    // screen. One complete TikTok (or YouTube) link pasted here
    // queues by itself through the existing routing; typing,
    // restored text and opening the screen start nothing.
    var pasteMessageRes by rememberSaveable { mutableStateOf<Int?>(null) }
    var pendingPaste by remember { mutableStateOf<String?>(null) }
    var pendingNeedsSettle by remember { mutableStateOf(false) }
    var lastPasteKey by remember { mutableStateOf<String?>(null) }
    var lastPasteAtMs by remember { mutableStateOf(0L) }

    fun submitPaste(text: String) {
        when (val decision = PasteAutoDownloadPolicy.decide(
            text = text,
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
            is PasteAutoDownloadDecision.OpenPlaylistPreview ->
                pasteMessageRes = R.string.paste_auto_manual
            PasteAutoDownloadDecision.Duplicate ->
                pasteMessageRes = R.string.share_already_queued
            PasteAutoDownloadDecision.Invalid ->
                pasteMessageRes = R.string.paste_auto_invalid
            PasteAutoDownloadDecision.ManualOnly ->
                pasteMessageRes = R.string.paste_auto_manual
            PasteAutoDownloadDecision.BatchPreview ->
                pasteMessageRes = R.string.paste_auto_manual
            PasteAutoDownloadDecision.Ignore ->
                pasteMessageRes = null
        }
    }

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

    // A share from the TikTok app: prefill the link field, and start
    // the download by itself (same as the Facebook share flow). Waits
    // for the engine to be ready and for a free slot — the effect
    // re-runs when ready/state change, so a share that lands while a
    // download is running starts when that download finishes.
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

    // Re-scan the Music folder whenever the tab is shown — a song
    // deleted outside the app disappears from the list.
    LaunchedEffect(Unit) { viewModel.refreshSongs() }

    fun playSong(file: File) {
        // Guarded (v3.00): a file deleted after the list was built,
        // or outside every configured provider root, used to crash
        // here instead of saying the file cannot be opened.
        val opened = runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file,
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "audio/mpeg")
                clipData = android.content.ClipData.newUri(
                    context.contentResolver,
                    file.name,
                    uri,
                )
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(
                Intent.createChooser(
                    intent,
                    context.getString(R.string.tt_play),
                ),
            )
        }.isSuccess
        if (!opened) {
            android.widget.Toast.makeText(
                context,
                R.string.share_file_failed,
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.tt_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() },
        )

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
            label = { Text(stringResource(R.string.tt_hint)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        pasteMessageRes?.let { messageRes ->
            Text(
                text = stringResource(messageRes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.fillMaxWidth(),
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
                    viewModel.download(url)
                },
                enabled = url.isNotBlank() && ready &&
                    state !is DownloadState.Downloading &&
                    state !is DownloadState.FetchingInfo,
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.download_button))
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
                        Text(
                            text = downloadSizeText(s.downloadedBytes, s.percent),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                text = "${stringResource(R.string.tt_done)}\n${s.title}",
                actionLabel = stringResource(R.string.tt_play),
                onAction = songs.firstOrNull()?.let { song ->
                    { playSong(song.file) }
                },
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
            is DownloadState.Duplicate -> StatusCard(
                icon = {
                    Icon(
                        imageVector = Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                },
                text = "${stringResource(R.string.duplicate_title)}\n" +
                    stringResource(R.string.duplicate_body, s.title),
                actionLabel = stringResource(R.string.library_cancel),
                onAction = { viewModel.clearState() },
            )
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
                onAction = { viewModel.clearState() },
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
                onAction = { viewModel.clearState() },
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
                text = stringResource(R.string.tt_audio_only_note),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(16.dp),
            )
        }

        // Downloaded songs — the Music folder, newest first.
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(R.string.tt_downloaded_title),
                style = MaterialTheme.typography.titleMedium,
            )
            if (songs.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.tt_count_total, songs.size, formatFileSize(songs.sumOf { it.sizeBytes })),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (songs.isEmpty()) {
            Text(
                text = stringResource(R.string.tt_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            songs.forEach { song ->
                SongRow(
                    song = song,
                    onPlay = { playSong(song.file) },
                    onDelete = { songToDelete = song },
                )
            }
        }
    }

    // Wi-Fi Only hold (v2.97): same Download Now Anyway choice
    // the YouTube screen offers; strings already existed.
    (state as? DownloadState.QueuedForWifi)?.let { queued ->
        ResponsiveAlertDialog(
            onDismissRequest = { viewModel.clearState() },
            title = { Text(stringResource(R.string.queued_wifi_title)) },
            text = {
                Text(stringResource(R.string.queued_wifi_body))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.downloadNowAnyway(
                            queued.url, queued.category,
                            wifiOnly = queued.wifiOnly,
                        )
                    },
                ) { Text(stringResource(R.string.download_now_anyway)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { viewModel.clearState() },
                ) { Text(stringResource(R.string.library_cancel)) }
            },
        )
    }

    (state as? DownloadState.QueuedForBudget)?.let { queued ->
        ResponsiveAlertDialog(
            onDismissRequest = { viewModel.clearState() },
            title = { Text(stringResource(R.string.queued_budget_title)) },
            text = {
                Text(stringResource(R.string.queued_budget_body))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.downloadNowAnyway(
                            queued.url, queued.category,
                            wifiOnly = queued.wifiOnly,
                        )
                    },
                ) { Text(stringResource(R.string.download_now_anyway)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { viewModel.clearState() },
                ) { Text(stringResource(R.string.library_cancel)) }
            },
        )
    }

    (state as? DownloadState.QueuedForSchedule)?.let { queued ->
        ResponsiveAlertDialog(
            onDismissRequest = { viewModel.clearState() },
            title = {
                Text(stringResource(R.string.queued_schedule_title))
            },
            text = {
                Text(
                        stringResource(
                            if (queued.reason ==
                                ScheduleWaitReason
                                    .NEVER_ALLOWED
                            ) {
                                R.string
                                    .queued_schedule_reason_never
                            } else {
                                R.string.queued_schedule_body
                            },
                        ),
                    )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.downloadNowAnyway(
                            queued.url, queued.category,
                            wifiOnly = queued.wifiOnly,
                        )
                    },
                ) { Text(stringResource(R.string.download_now_anyway)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { viewModel.clearState() },
                ) { Text(stringResource(R.string.library_cancel)) }
            },
        )
    }

    // Same confirm as the Library delete: the song moves to
    // the 30-day trash (v3.12), never straight to permanent.
    songToDelete?.let { song ->
        ResponsiveAlertDialog(
            onDismissRequest = { songToDelete = null },
            title = { Text(stringResource(R.string.trash_move_title)) },
            text = {
                Text(
                    "${stringResource(R.string.tt_delete_body)}\n" +
                        "${song.displayName} (${formatFileSize(song.sizeBytes)})",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteSong(song)
                    songToDelete = null
                }) { Text(stringResource(R.string.trash_move_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { songToDelete = null }) {
                    Text(stringResource(R.string.library_cancel))
                }
            },
        )
    }
}

/** "12.4 MB downloaded" — with an estimated total once the % is known. */
@Composable
private fun downloadSizeText(downloadedBytes: Long, percent: Float): String {
    val downloaded = formatFileSize(downloadedBytes.coerceAtLeast(0L))
    if (percent <= 0f) return stringResource(
        R.string.dl_size_downloaded, downloaded,
    )
    val total = (downloadedBytes * 100f / percent).toLong()
    return stringResource(
        R.string.dl_size_of_total, downloaded,
        formatFileSize(total),
    )
}

@Composable
private fun SongRow(
    song: DownloadedSong,
    onPlay: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        onClick = onPlay,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.MusicNote,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(40.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = song.displayName,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                )
                Text(
                    text = "${formatFileSize(song.sizeBytes)} • " +
                        SimpleDateFormat(
                            "d MMM yyyy",
                            EffectiveAppLanguage.locale(),
                        )
                            .format(Date(song.modifiedAt)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = stringResource(R.string.content_delete),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

