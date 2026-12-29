package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.layout.Row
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
import com.offerpk.musicdownloader.download.ScheduleWaitReason
import com.offerpk.musicdownloader.download.WaitingSlot

/**
 * Gate-held dialog (v4.42), shared by the YouTube,
 * Facebook and TikTok screens.
 *
 * Before this, the dialog was driven straight by the
 * waiting state and `onDismissRequest = clearState()`:
 * a back-press or outside tap CANCELLED the held job
 * (and bypassed cancelWaiting()'s held-overflow
 * drain), so dismissing a dialog silently deleted a
 * download the user only meant to look away from.
 *
 * Now dismissing — back-press, outside tap, or the
 * Later button — hides the dialog only; the job stays
 * waiting in its slot, visible on the status card and
 * the queue screen, and still auto-starts when its
 * gate opens. Only the explicit Cancel button cancels,
 * through cancelWaiting() so overflow links saved
 * behind it drain. The hide is keyed to the exact
 * waiting job (gate + pair identity): a new job, or
 * the same job held by a different gate, shows its
 * own dialog truthfully.
 */
@Composable
fun GateWaitingDialog(
    state: DownloadState,
    onDownloadNowAnyway: (
        url: String,
        category: com.offerpk.musicdownloader.data.ContentCategory?,
        wifiOnly: Boolean,
    ) -> Unit,
    onCancelWaiting: () -> Unit,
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

    val titleRes: Int
    val bodyRes: Int
    val url: String
    val category:
        com.offerpk.musicdownloader.data.ContentCategory?
    val wifiOnly: Boolean
    when (state) {
        is DownloadState.QueuedForWifi -> {
            titleRes = R.string.queued_wifi_title
            bodyRes = R.string.queued_wifi_body
            url = state.url
            category = state.category
            wifiOnly = state.wifiOnly
        }
        is DownloadState.QueuedForBudget -> {
            titleRes = R.string.queued_budget_title
            bodyRes = R.string.queued_budget_body
            url = state.url
            category = state.category
            wifiOnly = state.wifiOnly
        }
        is DownloadState.QueuedForSchedule -> {
            titleRes = R.string.queued_schedule_title
            bodyRes = if (
                state.reason == ScheduleWaitReason.NEVER_ALLOWED
            ) {
                R.string.queued_schedule_reason_never
            } else {
                R.string.queued_schedule_body
            }
            url = state.url
            category = state.category
            wifiOnly = state.wifiOnly
        }
        else -> return
    }

    ResponsiveAlertDialog(
        // Dismiss = Later: hide only, job stays waiting.
        onDismissRequest = { hiddenKey = key },
        title = { Text(stringResource(titleRes)) },
        text = { Text(stringResource(bodyRes)) },
        confirmButton = {
            TextButton(
                onClick = {
                    onDownloadNowAnyway(url, category, wifiOnly)
                },
            ) {
                Text(stringResource(R.string.download_now_anyway))
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { hiddenKey = key }) {
                    Text(stringResource(R.string.queued_gate_later))
                }
                TextButton(onClick = onCancelWaiting) {
                    Text(stringResource(R.string.library_cancel))
                }
            }
        },
    )
}
