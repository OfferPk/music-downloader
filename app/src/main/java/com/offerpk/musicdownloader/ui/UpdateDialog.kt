package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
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
import com.offerpk.musicdownloader.data.EffectiveAppLanguage
import com.offerpk.musicdownloader.update.LatestRelease
import com.offerpk.musicdownloader.update.UpdateCheckResult
import com.offerpk.musicdownloader.update.UpdateLastCheck
import com.offerpk.musicdownloader.update.UpdateLaterSnooze
import com.offerpk.musicdownloader.update.UpdateLogic
import com.offerpk.musicdownloader.update.UpdateManualAction
import com.offerpk.musicdownloader.update.UpdateState
import java.io.File

/**
 * The update prompt, shown over whatever tab is open. Only the states
 * that need the user's attention appear here; Idle / Checking /
 * UpToDate are silent (or a one-line status in Settings).
 *
 * Nothing is ever forced: every state can be left with Later/Hide.
 * Hiding the download dialog does not stop the download — progress
 * stays visible in Settings and this dialog returns when the update
 * is ready to install or has failed.
 */
@Composable
fun UpdateDialog(
    state: UpdateState,
    installedVersionName: String,
    onDownload: (LatestRelease) -> Unit,
    onInstall: (File) -> Unit,
    onOpenUnknownSources: () -> Unit,
    onCancelDownload: () -> Unit,
    onRetry: () -> Unit,
    onManualInstall: () -> Unit = {},
    /**
     * Exact manual route (v4.36): the button label
     * names what the tap really does, and the button
     * hides entirely when Retry already does the
     * same thing. Null/false = no manual button.
     */
    manualAction: UpdateManualAction? = null,
    showManualButton: Boolean = false,
    onDismiss: () -> Unit,
) {
    when (val s = state) {
        is UpdateState.Available -> ResponsiveAlertDialog(
            onDismissRequest = onDismiss,
            title = {
                Text(stringResource(R.string.update_title, s.release.versionName))
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        stringResource(
                            R.string.update_body,
                            installedVersionName,
                            s.release.versionName,
                        ),
                    )
                    // Scanner truth first (v3.99): outside
                    // Play, Android may warn harmful/unknown;
                    // More details > Install anyway, only
                    // for this in-app update, never uninstall.
                    Text(
                        text = stringResource(
                            R.string.update_scanner_note,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    // v3.22: size first, before any tap. The
                    // APK is ~71 MB; nobody should learn that
                    // from their data package at 56%.
                    Text(
                        text = stringResource(
                            R.string.update_size_line,
                            UpdateLogic.formatBytes(
                                s.warning.totalBytes,
                            ),
                        ),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    if (s.warning.alreadyHaveBytes > 0L) {
                        Text(
                            text = stringResource(
                                R.string.update_size_remaining,
                                UpdateLogic.formatBytes(
                                    s.warning.alreadyHaveBytes,
                                ),
                                UpdateLogic.formatBytes(
                                    s.warning.remainingBytes,
                                ),
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    if (s.warning.wifiOnlyConflict) {
                        Text(
                            text = stringResource(
                                R.string.update_size_wifi_only,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    } else if (s.warning.meteredWarning) {
                        Text(
                            text = stringResource(
                                R.string.update_size_metered,
                                UpdateLogic.formatBytes(
                                    s.warning.remainingBytes,
                                ),
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    } else if (s.warning.isLarge) {
                        Text(
                            text = stringResource(
                                R.string.update_size_large,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    if (s.warning.lowSpace) {
                        Text(
                            text = stringResource(
                                R.string.update_size_low_space,
                                UpdateLogic.formatBytes(
                                    s.warning.freeBytes,
                                ),
                                // v4.51: quote download +
                                // install copy, the real
                                // need — not the remainder
                                // alone.
                                UpdateLogic.formatBytes(
                                    s.warning.neededBytes,
                                ),
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    if (s.release.notes.isNotBlank()) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = stringResource(R.string.update_notes_title),
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                text = s.release.notes,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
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
        is UpdateState.Downloading -> ResponsiveAlertDialog(
            // Back / tap-outside hides the dialog; the download keeps
            // going in the background (never a forced wait).
            onDismissRequest = onDismiss,
            title = {
                Text(
                    if (s.versionName.isNotBlank()) {
                        stringResource(
                            R.string.update_downloading_title_version,
                            s.versionName,
                        )
                    } else {
                        stringResource(R.string.update_downloading_title)
                    },
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (s.percent != null) {
                        LinearProgressIndicator(
                            progress = { s.percent / 100f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            text = "${s.percent}% — " +
                                UpdateLogic.progressLabel(s.doneBytes, s.totalBytes),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            text = UpdateLogic.progressLabel(s.doneBytes, s.totalBytes),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    if (s.pausedMessage != null) {
                        Text(
                            text = s.pausedMessage,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    Text(
                        text = stringResource(R.string.update_downloading_hide_note),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            confirmButton = {
                Button(onClick = onDismiss) {
                    Text(stringResource(R.string.update_hide))
                }
            },
            dismissButton = {
                TextButton(onClick = onCancelDownload) {
                    Text(stringResource(R.string.update_cancel))
                }
            },
        )
        is UpdateState.ReadyToInstall -> ResponsiveAlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.update_ready_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        if (s.versionName.isNotBlank()) {
                            stringResource(
                                R.string.update_ready_body_version,
                                s.versionName,
                                installedVersionName,
                            )
                        } else {
                            stringResource(R.string.update_ready_body)
                        },
                    )
                    Text(
                        text = stringResource(
                            R.string.update_scanner_note,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            },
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
        is UpdateState.Installing -> ResponsiveAlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.update_installing_title)) },
            text = {
                Text(
                    if (s.versionName.isNotBlank()) {
                        stringResource(
                            R.string.update_installing_body_version,
                            s.versionName,
                        )
                    } else {
                        stringResource(R.string.update_installing_body)
                    },
                )
            },
            confirmButton = {
                Button(onClick = onDismiss) {
                    Text(stringResource(R.string.update_hide))
                }
            },
        )
        is UpdateState.NeedsPermission -> ResponsiveAlertDialog(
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
        is UpdateState.Failed -> ResponsiveAlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.update_failed_title)) },
            text = {
                Column(
                    verticalArrangement =
                        Arrangement.spacedBy(12.dp),
                ) {
                    Text(s.message)
                    // Manual route (v4.36): exact label
                    // for the exact action, hidden when
                    // Retry duplicates it.
                    if (s.canRetry && showManualButton &&
                        manualAction != null
                    ) {
                        TextButton(onClick = onManualInstall) {
                            Text(
                                stringResource(
                                    when (manualAction) {
                                        UpdateManualAction
                                            .INSTALL_KEPT_FILE ->
                                            R.string
                                                .update_manual_install
                                        UpdateManualAction
                                            .OPEN_DOWNLOAD_LINK ->
                                            R.string
                                                .update_manual_open_link
                                        UpdateManualAction.RECHECK ->
                                            R.string
                                                .update_manual_recheck
                                    },
                                ),
                            )
                        }
                    }
                }
            },
            confirmButton = {
                if (s.canRetry) {
                    Button(onClick = onRetry) {
                        Text(stringResource(R.string.update_retry))
                    }
                } else {
                    Button(onClick = onDismiss) {
                        Text(stringResource(R.string.update_ok))
                    }
                }
            },
            dismissButton = if (s.canRetry) {
                {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.update_later))
                    }
                }
            } else {
                null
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
            UpdateLogic.formatBytes(state.warning.remainingBytes),
        )
        is UpdateState.Downloading -> if (state.percent != null) {
            stringResource(
                R.string.settings_updates_downloading,
                state.percent,
            )
        } else {
            stringResource(R.string.settings_updates_downloading_unknown)
        }
        is UpdateState.ReadyToInstall -> stringResource(R.string.settings_updates_ready)
        is UpdateState.Installing -> stringResource(R.string.settings_updates_installing)
        is UpdateState.NeedsPermission -> stringResource(R.string.settings_updates_permission)
        is UpdateState.Failed -> state.message
    }
}

/**
 * Settings Later-snooze subline (v4.53 Core 2):
 * while a snooze binds, the row names the paused
 * version and when automatic starts may resume,
 * instead of looking idle while a pending update
 * silently waits. Null when no snooze binds.
 */
@Composable
fun updateLaterSnoozeText(
    snooze: UpdateLaterSnooze?,
): String? {
    if (snooze == null) return null
    val whenText = java.text.DateFormat
        .getDateTimeInstance(
            java.text.DateFormat.SHORT,
            java.text.DateFormat.SHORT,
            EffectiveAppLanguage.locale(),
        ).format(java.util.Date(snooze.untilMs))
    return stringResource(
        R.string.settings_updates_later_snoozed,
        snooze.versionName,
        whenText,
    )
}

/**
 * Settings last-checked subline (v4.36): when the
 * last check ran and how it ended, under the update
 * status line. Null before any check is recorded.
 * The result is an enum plus a scrubbed version —
 * a file path, URL or raw failure message can
 * never appear here.
 */
@Composable
fun updateLastCheckText(lastCheck: UpdateLastCheck): String? {
    if (lastCheck.checkedAtMs <= 0L) return null
    val whenText = java.text.DateFormat
        .getDateTimeInstance(
            java.text.DateFormat.SHORT,
            java.text.DateFormat.SHORT,
            EffectiveAppLanguage.locale(),
        ).format(java.util.Date(lastCheck.checkedAtMs))
    return when (lastCheck.result) {
        null -> stringResource(
            R.string.settings_updates_last_checked,
            whenText,
        )
        UpdateCheckResult.UP_TO_DATE -> stringResource(
            R.string.settings_updates_last_checked_uptodate,
            whenText,
        )
        UpdateCheckResult.UPDATE_AVAILABLE ->
            if (lastCheck.versionName.isNotBlank()) {
                stringResource(
                    R.string
                        .settings_updates_last_checked_available,
                    whenText,
                    lastCheck.versionName,
                )
            } else {
                stringResource(
                    R.string.settings_updates_last_checked,
                    whenText,
                )
            }
        UpdateCheckResult.UNREACHABLE_OFFLINE ->
            stringResource(
                R.string.settings_updates_last_checked_offline,
                whenText,
            )
        UpdateCheckResult.UNREACHABLE_SERVER ->
            stringResource(
                R.string.settings_updates_last_checked_server,
                whenText,
            )
    }
}
