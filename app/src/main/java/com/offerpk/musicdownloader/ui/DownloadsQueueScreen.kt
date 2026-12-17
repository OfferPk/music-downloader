package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.res.stringResource
import com.offerpk.musicdownloader.R
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.download.DownloadQueue
import com.offerpk.musicdownloader.download.DownloadState

/**
 * Downloads / Queue screen: Active, Queued and Failed/Completed
 * sections over the shared background pipeline, with per-item
 * progress and Cancel / Retry / Clear actions.
 */
@Composable
fun DownloadsQueueScreen(
    onRetry: (DownloadQueue.Snapshot) -> Unit,
    onCancelOwner: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val snapshots by DownloadQueue.snapshots.collectAsState()
    val active = snapshots.filter { it.status == DownloadQueue.JobStatus.ACTIVE }
    val queued = snapshots.filter { it.status == DownloadQueue.JobStatus.QUEUED }
    val finished = snapshots.filter {
        it.status == DownloadQueue.JobStatus.DONE ||
            it.status == DownloadQueue.JobStatus.FAILED ||
            it.status == DownloadQueue.JobStatus.CANCELLED
    }
    // Section titles are read here (composable scope); the local
    // section() below runs in LazyListScope, which is not composable.
    val activeTitle = stringResource(R.string.downloads_active)
    val queuedTitle = stringResource(R.string.downloads_queued)
    val finishedTitle = stringResource(R.string.downloads_failed_completed)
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
        if (snapshots.isEmpty()) {
            item { Text(stringResource(R.string.downloads_empty)) }
        }
        fun section(title: String, jobs: List<DownloadQueue.Snapshot>) {
            if (jobs.isEmpty()) return
            item {
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            itemsIndexed(jobs, key = { i, j -> "$title-$i-${j.url}" }) { _, job ->
                Card(modifier = Modifier.fillMaxWidth()) {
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
                            text = "${job.status.name} · ${job.url}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                        val downloading = job.state as? DownloadState.Downloading
                        if (downloading != null && downloading.percent >= 0) {
                            LinearProgressIndicator(
                                progress = { downloading.percent / 100f },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text("${downloading.percent.toInt()}%")
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                                Button(onClick = { onRetry(job) }) { Text(stringResource(R.string.downloads_retry)) }
                            }
                        }
                    }
                }
            }
        }
        section(activeTitle, active)
        section(queuedTitle, queued)
        section(finishedTitle, finished)
        if (finished.isNotEmpty()) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = {
                        finished.filter {
                            it.status == DownloadQueue.JobStatus.FAILED
                        }.forEach(onRetry)
                    }) { Text(stringResource(R.string.downloads_retry_all_failed)) }
                    TextButton(onClick = { DownloadQueue.clearCompleted() }) {
                        Text(stringResource(R.string.downloads_clear_completed))
                    }
                }
            }
        }
    }
}
