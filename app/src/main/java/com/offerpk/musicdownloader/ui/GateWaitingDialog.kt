package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.download.DownloadState
import com.offerpk.musicdownloader.download.HeldJobLabel
import com.offerpk.musicdownloader.download.ScheduleWaitReason
import com.offerpk.musicdownloader.download.WaitingJobs
import com.offerpk.musicdownloader.download.WaitingSlot

/**
 * Gate-held dialog (v4.42), shared by the YouTube,
 * Facebook and TikTok screens.
 *
 * Before this, the dialog was driven straight by the
 * waiting state and `onDismissRequest = clearState()`:
 * a back-press or outside tap CANCELLED the held job
 * (and bypassed cancelWaiting(job)'s held-overflow
 * drain), so dismissing a dialog silently deleted a
 * download the user only meant to look away from.
 *
 * Now dismissing — back-press, outside tap, or the
 * Later button — hides the dialog only; the job stays
 * waiting in its slot, visible on the status card and
 * the queue screen, and still auto-starts when its
 * gate opens. Only the explicit Cancel button cancels,
 * through cancelWaiting(job) so overflow links saved
 * behind it drain. The hide is keyed to the exact
 * waiting job (gate + pair identity): a new job, or
 * the same job held by a different gate, shows its
 * own dialog truthfully.
 */
@Composable
fun GateWaitingDialog(
    owner: String,
    state: DownloadState,
    // v4.44 exact identity: both actions name the
    // ONE waiting job this dialog shows (owner + URL
    // + category + options + gate + flags). A stale
    // tap after that job was cancelled/replaced is a
    // no-op in the engine, never an action on the
    // next waiting job.
    onDownloadNowAnyway: (WaitingJobs.Job) -> Unit,
    onCancelWaiting: (WaitingJobs.Job) -> Unit,
) {
    val key = WaitingSlot.dialogKey(state)
    var hiddenKey by rememberSaveable {
        mutableStateOf<String?>(null)
    }
    // Once nothing waits, forget the hide so the same
    // link held again later shows its dialog afresh.
    LaunchedEffect(key) {
        if (key == null) hiddenKey = null
    }
    if (key == null || key == hiddenKey) return
    val job = WaitingJobs.jobFor(owner, state) ?: return

    val titleRes: Int
    val bodyRes: Int
    when (job.gate) {
        WaitingJobs.Gate.WIFI -> {
            titleRes = R.string.queued_wifi_title
            bodyRes = R.string.queued_wifi_body
        }
        WaitingJobs.Gate.BUDGET -> {
            titleRes = R.string.queued_budget_title
            bodyRes = R.string.queued_budget_body
        }
        WaitingJobs.Gate.SCHEDULE -> {
            titleRes = R.string.queued_schedule_title
            bodyRes = if (
                job.scheduleReason ==
                ScheduleWaitReason.NEVER_ALLOWED
            ) {
                R.string.queued_schedule_reason_never
            } else {
                R.string.queued_schedule_body
            }
        }
    }

    ResponsiveAlertDialog(
        // Dismiss = Later: hide only, job stays waiting.
        onDismissRequest = { hiddenKey = key },
        title = { Text(stringResource(titleRes)) },
        text = {
            Column {
                // v4.57: the known Search title names
                // WHICH song is waiting; no label =
                // gate body alone, never a guess.
                HeldJobLabel.clean(job.heldLabel)?.let {
                    Text(
                        LibrarySearchText.bidiIsolate(it),
                        style = MaterialTheme.typography
                            .titleMedium,
                    )
                }
                Text(stringResource(bodyRes))
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onDownloadNowAnyway(job) },
            ) {
                Text(stringResource(R.string.download_now_anyway))
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { hiddenKey = key }) {
                    Text(stringResource(R.string.queued_gate_later))
                }
                TextButton(
                    onClick = { onCancelWaiting(job) },
                ) {
                    Text(stringResource(R.string.library_cancel))
                }
            }
        },
    )
}
