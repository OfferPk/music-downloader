package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.download.DownloadState
import com.offerpk.musicdownloader.download.DownloadViewModel
import com.offerpk.musicdownloader.search.DiscoverViewModel
import com.offerpk.musicdownloader.search.SearchViewModel

/**
 * Recommendations built from the user's own library + YouTube search.
 * Nothing about the music leaves the phone — the header says so
 * plainly. Tap a song to preview it, download it to keep it.
 */
@Composable
fun DiscoverScreen(
    viewModel: DiscoverViewModel,
    searchViewModel: SearchViewModel,
    downloadViewModel: DownloadViewModel,
    downloadedVideoIds: Set<String>,
    onPlayDownloaded: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val sections by viewModel.sections.collectAsState()
    val isRefreshing by viewModel.isRefreshing.collectAsState()
    val previewLoadingId by searchViewModel.previewLoadingId.collectAsState()
    val downloadState by downloadViewModel.state.collectAsState()

    LaunchedEffect(Unit) { viewModel.loadIfNeeded() }

    // Sections that have nothing to show yet are hidden; the screen is
    // empty only when every search came back with nothing.
    val visibleSections = sections.filter { it.loading || it.items.isNotEmpty() }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.discover_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = { viewModel.refresh() },
                enabled = !isRefreshing,
                modifier = Modifier.padding(4.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = stringResource(R.string.discover_refresh),
                )
            }
        }

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(
                text = stringResource(R.string.discover_how),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(16.dp),
            )
        }

        if (visibleSections.isEmpty() && !isRefreshing) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = stringResource(R.string.discover_error),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Button(onClick = { viewModel.refresh() }) {
                        Text(stringResource(R.string.search_retry))
                    }
                }
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
            visibleSections.forEach { section ->
                item(key = "header-${section.title}") {
                    Column(modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp)) {
                        Text(
                            text = section.title,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        section.subtitle?.let { subtitle ->
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (section.loading) {
                    item(key = "loading-${section.title}") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator()
                        }
                    }
                } else {
                    section.items.forEach { result ->
                        item(key = "${section.title}-${result.videoId}") {
                            val downloaded = result.videoId in downloadedVideoIds
                            SearchResultRow(
                                result = result,
                                isDownloaded = downloaded,
                                isDownloading = downloadState is DownloadState.Downloading ||
                                    downloadState is DownloadState.FetchingInfo,
                                isPreviewLoading = previewLoadingId == result.videoId,
                                onTap = {
                                    if (downloaded) onPlayDownloaded(result.videoId)
                                    else searchViewModel.preview(result)
                                },
                                onPreview = { searchViewModel.preview(result) },
                                onDownload = { downloadViewModel.download(result.watchUrl) },
                            )
                        }
                    }
                }
            }
            }
        }
    }
}
