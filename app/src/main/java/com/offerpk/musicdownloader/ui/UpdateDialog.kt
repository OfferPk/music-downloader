package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.update.LatestRelease
import com.offerpk.musicdownloader.update.UpdateState
import java.io.File

/**
 * The update prompt, shown over whatever tab is open. Only the states
 * that need the user's attention appear here; Idle / Checking /
 * UpToDate are silent (or a one-line status in Settings).
 */
@Composable
fun UpdateDialog(
    state: UpdateState,
    installedVersionName: String,
    onDownload: (LatestRelease) -> Unit,
    onInstall: (File) -> Unit,
    onOpenUnknownSources: () -> Unit,
    onCancelDownload: () -> Unit,
    onDismiss: () -> Unit,
) {
    when (val s = state) {
        is UpdateState.Available -> AlertDialog(
            onDismissRequest = onDismiss,
            title = {
                Text(stringResource(R.string.update_title, s.release.versionName))
            },
            text = {
                Text(
                    stringResource(
                        R.string.update_body,
                        installedVersionName,
                        s.release.versionName,
                    ),
                )
            },
            confirmButton = {
                Button(onClick = { onDownload(s.release) }) {
                    Text(stringResource(R.string.update_download_install))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.update_later))
                }
            },
        )
        is UpdateState.Downloading -> AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.update_downloading_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    LinearProgressIndicator(
                        progress = { s.percent / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = "${s.percent}%",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = onCancelDownload) {
                    Text(stringResource(R.string.update_cancel))
                }
            },
        )
        is UpdateState.ReadyToInstall -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.update_ready_title)) },
            text = { Text(stringResource(R.string.update_ready_body)) },
            confirmButton = {
                Button(onClick = { onInstall(s.file) }) {
                    Text(stringResource(R.string.update_install))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.update_later))
                }
            },
        )
        is UpdateState.NeedsPermission -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.update_permission_title)) },
            text = { Text(stringResource(R.string.update_permission_body)) },
            confirmButton = {
                Button(onClick = onOpenUnknownSources) {
                    Text(stringResource(R.string.update_open_settings))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.update_later))
                }
            },
        )
        is UpdateState.Failed -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.update_failed_title)) },
            text = { Text(s.message) },
            confirmButton = {
                Button(onClick = onDismiss) {
                    Text(stringResource(R.string.update_ok))
                }
            },
        )
        else -> {
            // Idle, Checking, UpToDate: nothing to show.
        }
    }
}

/** One-line status for the Settings row, driven by the same state. */
@Composable
fun updateStatusText(state: UpdateState, installedVersionName: String): String {
    return when (state) {
        UpdateState.Idle -> stringResource(
            R.string.settings_updates_version,
            installedVersionName,
        )
        UpdateState.Checking -> stringResource(R.string.settings_updates_checking)
        UpdateState.UpToDate -> stringResource(
            R.string.settings_updates_uptodate,
            installedVersionName,
        )
        is UpdateState.Available -> stringResource(
            R.string.settings_updates_available,
            state.release.versionName,
        )
        is UpdateState.Downloading -> stringResource(
            R.string.settings_updates_downloading,
            state.percent,
        )
        is UpdateState.ReadyToInstall -> stringResource(R.string.settings_updates_ready)
        is UpdateState.NeedsPermission -> stringResource(R.string.settings_updates_permission)
        is UpdateState.Failed -> state.message
    }
}
