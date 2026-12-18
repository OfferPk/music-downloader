package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.offerpk.musicdownloader.R
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.download.DownloadQueue
import com.offerpk.musicdownloader.download.DownloadQueueUx
import com.offerpk.musicdownloader.download.DownloadState

/**
 * Downloads / Queue screen (v2.49): a summary with the estimated
 * total size, a clear Wi-Fi-waiting card, Active / Queued sections,
 * Failed jobs grouped by source with per-group retry and
 * clear-failed, then Completed / Cancelled. Grouping, de-duping
 * and size estimates live in [DownloadQueueUx] so they are tested;
 * this screen only renders and forwards taps. Retry keeps each
 * job's category chip choice via the snapshot it hands back.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DownloadsQueueScreen(
    onRetry: (DownloadQueue.Snapshot) -> Unit,
    onCancelOwner: (String) -> Unit,
    modifier: Modifier = Modifier,
    wifiWaiting: DownloadState.QueuedForWifi? = null,
    onDownloadNowAnyway: (String, ContentCategory?) -> Unit = { _, _ -> },
    onCancelWifiWaiting: () -> Unit = {},
    budgetWaiting: DownloadState.QueuedForBudget? = null,
    scheduleWaiting: DownloadState.QueuedForSchedule? = null,
) {
    val snapshots by DownloadQueue.snapshots.collectAsState()
    val active = snapshots.filter { it.status == DownloadQueue.JobStatus.ACTIVE }
    val queued = snapshots.filter { it.status == DownloadQueue.JobStatus.QUEUED }
    val failed = snapshots.filter { it.status == DownloadQueue.JobStatus.FAILED }
    val finished = snapshots.filter {
        it.status == DownloadQueue.JobStatus.DONE ||
            it.status == DownloadQueue.JobStatus.CANCELLED
    }
    val jobs = snapshots.map { job ->
        val downloading = job.state as? DownloadState.Downloading
        DownloadQueueUx.Job(
            owner = job.owner,
            url = job.url,
            status = job.status,
            category = job.category,
            percent = downloading?.percent ?: -1f,
            downloadedBytes = downloading?.downloadedBytes ?: 0L,
        )
    }
    val summary = DownloadQueueUx.summarize(jobs)
    val failedGroups = DownloadQueueUx.failedGroups(jobs)
    val retryableCount = failedGroups.values.sumOf { it.size }

    // Section titles / labels are read here (composable scope); the
    // local section() below runs in LazyListScope, not composable.
    val activeTitle = stringResource(R.string.downloads_active)
    val queuedTitle = stringResource(R.string.downloads_queued)
    val failedTitle = stringResource(R.string.downloads_failed)
    val finishedTitle = stringResource(R.string.downloads_finished)
    val ownerLabels = mapOf(
        "youtube" to stringResource(R.string.downloads_owner_youtube),
        "facebook" to stringResource(R.string.downloads_owner_facebook),
        "tiktok" to stringResource(R.string.downloads_owner_tiktok),
    )
    val statusLabels = mapOf(
        DownloadQueue.JobStatus.ACTIVE to activeTitle,
        DownloadQueue.JobStatus.QUEUED to queuedTitle,
        DownloadQueue.JobStatus.FAILED to failedTitle,
        DownloadQueue.JobStatus.DONE to
            stringResource(R.string.downloads_done),
        DownloadQueue.JobStatus.CANCELLED to
            stringResource(R.string.downloads_cancelled),
    )

    fun retrySnapshots(targets: List<DownloadQueue.Snapshot>) {
        if (targets.isEmpty()) return
        // Drop the stale failed rows first so a second tap (or the
        // same link in two groups) can never enqueue it twice.
        DownloadQueue.removeHistoryForRetry(targets)
        targets.forEach(onRetry)
    }

    fun snapshotsFor(group: List<DownloadQueueUx.Job>): List<DownloadQueue.Snapshot> =
        group.mapNotNull { wanted ->
            failed.firstOrNull {
                it.owner == wanted.owner && it.url == wanted.url
            }
        }

    // Read here (composable scope); section() below runs in
    // LazyListScope and cannot read composition locals.
    val queueColumns = ResponsiveLayout.gridColumns(
        LocalConfiguration.current.screenWidthDp,
    )
    LazyColumn(
        modifier = modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(
                stringResource(R.string.downloads_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
        }
        if (snapshots.isEmpty() && wifiWaiting == null &&
            budgetWaiting == null && scheduleWaiting == null
        ) {
            item { Text(stringResource(R.string.downloads_empty)) }
        }
        if (active.isNotEmpty() || queued.isNotEmpty()) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            stringResource(
                                R.string.downloads_summary_counts,
                                summary.activeCount,
                                summary.queuedCount,
                            ),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        val estimated = summary.estimatedTotalBytes
                        if (estimated != null) {
                            Text(
                                stringResource(
                                    R.string.downloads_estimated_total,
                                    formatFileSize(estimated),
                                    formatFileSize(summary.downloadedBytes),
                                    formatFileSize(
                                        summary.estimatedRemainingBytes ?: 0L,
                                    ),
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        if (summary.unknownSizeCount > 0) {
                            Text(
                                stringResource(
                                    R.string.downloads_estimated_unknown,
                                    summary.unknownSizeCount,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
        if (wifiWaiting != null) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            stringResource(R.string.queued_wifi_title),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            wifiWaiting.url,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            stringResource(
                                R.string.downloads_wifi_waiting_body,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(onClick = {
                                onDownloadNowAnyway(
                                    wifiWaiting.url,
                                    wifiWaiting.category,
                                )
                            }) {
                                Text(
                                    stringResource(
                                        R.string.download_now_anyway,
                                    ),
                                )
                            }
                            OutlinedButton(onClick = onCancelWifiWaiting) {
                                Text(
                                    stringResource(
                                        R.string.downloads_wifi_cancel,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
        if (budgetWaiting != null) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            stringResource(R.string.queued_budget_title),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            budgetWaiting.url,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            stringResource(
                                R.string.downloads_budget_waiting_body,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(onClick = {
                                onDownloadNowAnyway(
                                    budgetWaiting.url,
                                    budgetWaiting.category,
                                )
                            }) {
                                Text(
                                    stringResource(
                                        R.string.download_now_anyway,
                                    ),
                                )
                            }
                            OutlinedButton(onClick = onCancelWifiWaiting) {
                                Text(
                                    stringResource(
                                        R.string.downloads_wifi_cancel,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
        if (scheduleWaiting != null) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            stringResource(
                                R.string.queued_schedule_title,
                            ),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            scheduleWaiting.url,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            stringResource(
                                R.string
                                    .downloads_schedule_waiting_body,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        FlowRow(
                            horizontalArrangement =
                                Arrangement.spacedBy(8.dp),
                            verticalArrangement =
                                Arrangement.spacedBy(8.dp),
                        ) {
                            Button(onClick = {
                                onDownloadNowAnyway(
                                    scheduleWaiting.url,
                                    scheduleWaiting.category,
                                )
                            }) {
                                Text(
                                    stringResource(
                                        R.string.download_now_anyway,
                                    ),
                                )
                            }
                            OutlinedButton(
                                onClick = onCancelWifiWaiting,
                            ) {
                                Text(
                                    stringResource(
                                        R.string.downloads_wifi_cancel,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
        fun section(
            title: String,
            sectionJobs: List<DownloadQueue.Snapshot>,
            showTitle: Boolean = true,
        ) {
            if (sectionJobs.isEmpty()) return
            if (showTitle) {
                item {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                }
            }
            // v2.66: queue cards form a responsive grid (1 column
            // on a phone, 2-3 on a tablet); section order and
            // TalkBack order are unchanged.
            val rows = ResponsiveLayout.gridRows(sectionJobs, queueColumns)
            itemsIndexed(
                rows,
                key = { i, row ->
                    "$title-$i-" + row.joinToString("|") { "${it.owner}-${it.url}" }
                },
            ) { _, row ->
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
              ) {
               row.forEach { job ->
                Card(modifier = Modifier.weight(1f)) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = when (val s = job.state) {
                                is DownloadState.Downloading -> s.title
                                is DownloadState.Done -> s.title
                                else -> job.label
                            },
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            text = "${statusLabels[job.status]} · ${job.url}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        (job.state as? DownloadState.Error)?.let { error ->
                            if (job.status == DownloadQueue.JobStatus.FAILED) {
                                Text(
                                    error.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                        val downloading = job.state as? DownloadState.Downloading
                        if (job.status == DownloadQueue.JobStatus.ACTIVE &&
                            downloading != null
                        ) {
                            if (downloading.percent >= 0) {
                                LinearProgressIndicator(
                                    progress = { downloading.percent / 100f },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Text("${downloading.percent.toInt()}%")
                            }
                            val estimated = DownloadQueueUx.estimateTotalBytes(
                                downloading.downloadedBytes,
                                downloading.percent,
                            )
                            Text(
                                text = when {
                                    estimated != null -> stringResource(
                                        R.string.downloads_downloaded_of,
                                        formatFileSize(
                                            downloading.downloadedBytes,
                                        ),
                                        formatFileSize(estimated),
                                    )
                                    downloading.downloadedBytes > 0 -> stringResource(
                                        R.string.downloads_downloaded_so_far,
                                        formatFileSize(
                                            downloading.downloadedBytes,
                                        ),
                                    )
                                    else -> stringResource(
                                        R.string.downloads_size_unknown,
                                    )
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (job.status == DownloadQueue.JobStatus.QUEUED) {
                            Text(
                                stringResource(R.string.downloads_size_unknown),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (job.status == DownloadQueue.JobStatus.ACTIVE ||
                                job.status == DownloadQueue.JobStatus.QUEUED
                            ) {
                                OutlinedButton(onClick = {
                                    if (job.status == DownloadQueue.JobStatus.QUEUED) {
                                        DownloadQueue.removeQueued(job.url)
                                    } else {
                                        onCancelOwner(job.owner)
                                    }
                                }) { Text(stringResource(R.string.downloads_pause_cancel)) }
                            }
                            if (job.status == DownloadQueue.JobStatus.FAILED ||
                                job.status == DownloadQueue.JobStatus.CANCELLED
                            ) {
                                Button(onClick = { retrySnapshots(listOf(job)) }) {
                                    Text(stringResource(R.string.downloads_retry))
                                }
                            }
                        }
                    }
                }
               }
               repeat(queueColumns - row.size) {
                   Spacer(modifier = Modifier.weight(1f))
               }
              }
            }
        }
        section(activeTitle, active)
        section(queuedTitle, queued)
        if (failed.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        failedTitle,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    // Grouped retry: one row per source, plus
                    // retry-all and clear-failed for the whole list.
                    failedGroups.forEach { (owner, group) ->
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                stringResource(
                                    R.string.downloads_failed_group,
                                    ownerLabels[owner] ?: owner,
                                    group.size,
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            OutlinedButton(onClick = {
                                retrySnapshots(snapshotsFor(group))
                            }) {
                                Text(
                                    stringResource(
                                        R.string.downloads_retry_group,
                                        ownerLabels[owner] ?: owner,
                                        group.size,
                                    ),
                                )
                            }
                            TextButton(onClick = {
                                DownloadQueue.clearFailed(owner)
                            }) {
                                Text(
                                    stringResource(
                                        R.string.downloads_clear_group,
                                    ),
                                )
                            }
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (retryableCount > 0) {
                            Button(onClick = {
                                retrySnapshots(
                                    snapshotsFor(
                                        DownloadQueueUx.retryableFailed(jobs),
                                    ),
                                )
                            }) {
                                Text(
                                    stringResource(
                                        R.string.downloads_retry_all_failed,
                                        retryableCount,
                                    ),
                                )
                            }
                        }
                        TextButton(onClick = { DownloadQueue.clearFailed() }) {
                            Text(
                                stringResource(
                                    R.string.downloads_clear_failed,
                                    failed.size,
                                ),
                            )
                        }
                    }
                }
            }
        }
        section(failedTitle, failed, showTitle = false)
        section(finishedTitle, finished)
        if (finished.any { it.status == DownloadQueue.JobStatus.DONE }) {
            item {
                TextButton(onClick = { DownloadQueue.clearCompleted() }) {
                    Text(
                        stringResource(
                            R.string.downloads_clear_completed,
                            finished.count {
                                it.status == DownloadQueue.JobStatus.DONE
                            },
                        ),
                    )
                }
            }
        }
    }
}
