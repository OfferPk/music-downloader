package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.Default100Catalog
import com.offerpk.musicdownloader.data.Default100Entry
import com.offerpk.musicdownloader.data.Default100Group
import com.offerpk.musicdownloader.data.Default100Policy
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.data.Song
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** What one Preview/Download tap on a Default 100 card did. */
enum class Default100ActionResult {
    /** Preview resolving / download accepted into the queue. */
    STARTED,

    /** Download held by Wi-Fi, budget or schedule gates. */
    WAITING,

    /** Already queued or already in the Library. */
    ALREADY,

    /** No certain search match; nothing was fetched on a guess. */
    NO_MATCH,

    /** Search/download could not be reached at all. */
    FAILED,
}

/**
 * Default 100 segment inside Library (v3.67). Separate from My
 * Library: these 100 entries are a list only — they are not
 * counted in the Songs total, they carry their own 1–100 numbers,
 * and a song joins the Library only when the user downloads it
 * (Songs category, existing gates). Removing an entry hides only
 * that entry, with Undo and a full reset; a downloaded file is
 * never deleted from here. Group chips + search work offline
 * because the list itself is in the app.
 */
@Composable
fun Default100Section(
    songs: List<Song>,
    onPreview: suspend (Default100Entry) -> Default100ActionResult,
    onDownload: suspend (Default100Entry) -> Default100ActionResult,
    /** Play the already-downloaded copy (Songs queue only). */
    onPlayLibrarySong: (Song) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val settings = remember(context) { SettingsStore(context) }
    var hiddenIds by remember {
        mutableStateOf(settings.default100HiddenIds)
    }
    // A backup restore may have changed the hidden set while this
    // screen was away; re-read on entry so the list is truthful.
    LaunchedEffect(Unit) {
        hiddenIds = settings.default100HiddenIds
    }
    var group by rememberSaveable {
        mutableStateOf<Default100Group?>(null)
    }
    var query by rememberSaveable { mutableStateOf("") }
    var lastHidden by remember {
        mutableStateOf<Default100Entry?>(null)
    }
    var message by remember { mutableStateOf<String?>(null) }
    var busyEntryId by remember { mutableStateOf<String?>(null) }
    // Bulk download (v3.72): progress of the running/last run,
    // its job for the Stop button, and the confirm gate — a
    // whole group is up to 100 downloads, never one stray tap.
    var bulkProgress by remember {
        mutableStateOf<Default100BulkProgress?>(null)
    }
    var bulkJob by remember { mutableStateOf<Job?>(null) }
    var bulkConfirm by remember { mutableStateOf(false) }
    val bulkRunning = bulkProgress?.let { !it.finished } == true
    val scope = rememberCoroutineScope()

    fun persistHidden(updated: Set<String>) {
        hiddenIds = updated
        settings.default100HiddenIds = updated
    }

    fun runAction(
        entry: Default100Entry,
        isPreview: Boolean,
    ) {
        if (busyEntryId != null || bulkRunning) return
        busyEntryId = entry.id
        message = null
        scope.launch {
            val result = runCatching {
                if (isPreview) onPreview(entry) else onDownload(entry)
            }.getOrDefault(Default100ActionResult.FAILED)
            busyEntryId = null
            message = context.getString(
                when (result) {
                    Default100ActionResult.STARTED ->
                        if (isPreview) {
                            R.string.default100_preview_started
                        } else {
                            R.string.default100_download_started
                        }
                    Default100ActionResult.WAITING ->
                        R.string.default100_download_waiting
                    Default100ActionResult.ALREADY ->
                        R.string.default100_already
                    Default100ActionResult.NO_MATCH ->
                        R.string.default100_no_match
                    Default100ActionResult.FAILED ->
                        R.string.default100_failed
                },
            )
        }
    }

    val visible = remember(hiddenIds, group, query) {
        Default100Policy.visible(hiddenIds, group, query)
    }
    // Library badge/Play per visible entry, recomputed when the
    // library changes (a finished download lands in [songs]).
    val libraryMatches = remember(songs, visible) {
        visible.associate { entry ->
            entry.id to Default100Policy.libraryMatch(entry, songs)
        }
    }

    val bulkEligible = remember(visible, libraryMatches) {
        Default100BatchController.eligible(
            visible,
            libraryMatches.filterValues { it != null }.keys,
        )
    }

    fun startBulk() {
        if (bulkRunning || busyEntryId != null) return
        val entries = bulkEligible
        if (entries.isEmpty()) return
        message = null
        lastHidden = null
        bulkJob = scope.launch {
            val final = Default100BatchController.run(
                entries = entries,
                action = { entry -> onDownload(entry) },
                onProgress = { bulkProgress = it },
            )
            bulkProgress = final
            message = if (final.cancelled) {
                context.getString(
                    R.string.default100_bulk_cancelled,
                    final.done,
                    final.total,
                    final.started,
                    final.waiting,
                    final.already,
                    final.noMatch,
                    final.failed,
                    final.notChecked,
                )
            } else {
                context.getString(
                    R.string.default100_bulk_done,
                    final.done,
                    final.total,
                    final.started,
                    final.waiting,
                    final.already,
                    final.noMatch,
                    final.failed,
                )
            }
        }
    }

    if (bulkConfirm) {
        AlertDialog(
            onDismissRequest = { bulkConfirm = false },
            title = {
                Text(
                    stringResource(
                        R.string.default100_bulk_confirm_title,
                        bulkEligible.size,
                    ),
                )
            },
            text = {
                Text(
                    stringResource(
                        R.string.default100_bulk_confirm_body,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        bulkConfirm = false
                        startBulk()
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            R.string.default100_bulk_start,
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { bulkConfirm = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(
                            R.string.default100_bulk_not_now,
                        ),
                    )
                }
            },
        )
    }

    Column(modifier = modifier.fillMaxSize()) {
        Text(
            text = stringResource(R.string.default100_title),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier
                .padding(start = 16.dp, end = 16.dp, top = 4.dp)
                .semantics { heading() },
        )
        Text(
            text = stringResource(
                R.string.default100_note,
                Default100Catalog.CATALOG_VERSION,
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(
                start = 16.dp, end = 16.dp, top = 4.dp,
            ),
        )
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = {
                Text(stringResource(R.string.default100_search_hint))
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = null,
                )
            },
            trailingIcon = if (query.isNotEmpty()) {
                {
                    IconButton(onClick = { query = "" }) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(
                                R.string.content_clear_search,
                            ),
                        )
                    }
                }
            } else {
                null
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                imeAction = ImeAction.Search,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 12.dp),
        )
        Row(
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = group == null,
                onClick = { group = null },
                label = {
                    Text(
                        stringResource(
                            R.string.default100_group_all,
                        ) + " (${Default100Catalog.entries.size})",
                    )
                },
                modifier = Modifier.heightIn(min = 48.dp),
            )
            Default100Group.entries.forEach { candidate ->
                FilterChip(
                    selected = group == candidate,
                    onClick = { group = candidate },
                    label = {
                        Text(
                            stringResource(
                                groupLabelRes(candidate),
                            ) + " (" +
                                Default100Catalog
                                    .countIn(candidate) + ")",
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
        if (hiddenIds.isNotEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(
                    start = 16.dp, end = 16.dp,
                ),
            ) {
                Text(
                    text = stringResource(
                        R.string.default100_hidden_count,
                        hiddenIds.size,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = {
                        persistHidden(Default100Policy.reset())
                        lastHidden = null
                        message = context.getString(
                            R.string.default100_reset_done,
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.default100_reset))
                }
            }
        }
        message?.let { text ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(
                    start = 16.dp, end = 16.dp, top = 4.dp,
                ),
            ) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                    modifier = Modifier
                        .weight(1f)
                        .semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                )
                lastHidden?.let { hidden ->
                    TextButton(
                        onClick = {
                            persistHidden(
                                Default100Policy.unhide(
                                    hiddenIds, hidden.id,
                                ),
                            )
                            lastHidden = null
                            message = null
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            stringResource(R.string.default100_undo),
                        )
                    }
                }
            }
        }
        Text(
            text = stringResource(
                R.string.default100_showing, visible.size,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(
                start = 16.dp, end = 16.dp, top = 8.dp,
            ),
        )
        if (bulkRunning) {
            val progress = bulkProgress
            if (progress != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = 16.dp, end = 16.dp, top = 8.dp,
                        ),
                ) {
                    Text(
                        text = stringResource(
                            R.string.default100_bulk_progress,
                            progress.done,
                            progress.total,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                    )
                    LinearProgressIndicator(
                        progress = { progress.fraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp)
                            .semantics {
                                contentDescription =
                                    progress.done.toString() +
                                    "/" + progress.total
                            },
                    )
                    TextButton(
                        onClick = { bulkJob?.cancel() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(
                            stringResource(
                                R.string.default100_bulk_stop,
                            ),
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        } else if (bulkEligible.size >= 2) {
            OutlinedButton(
                onClick = { bulkConfirm = true },
                enabled = busyEntryId == null,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 8.dp)
                    .heightIn(min = 48.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Download,
                    contentDescription = null,
                )
                Text(
                    text = stringResource(
                        R.string.default100_bulk_button,
                        bulkEligible.size,
                    ),
                    modifier = Modifier.padding(start = 6.dp),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
        if (visible.isEmpty()) {
            EmptyState(
                icon = Icons.Filled.Search,
                text = stringResource(R.string.default100_empty),
                actionLabel = stringResource(
                    R.string.content_clear_search,
                ),
                onAction = {
                    query = ""
                    group = null
                },
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(
                    visible,
                    key = { it.id },
                    contentType = { "default100" },
                ) { entry ->
                    Default100Card(
                        entry = entry,
                        number = Default100Catalog.numberOf(entry),
                        librarySong = libraryMatches[entry.id],
                        busy = busyEntryId == entry.id,
                        actionsEnabled = busyEntryId == null && !bulkRunning,
                        onPreview = { runAction(entry, true) },
                        onDownload = { runAction(entry, false) },
                        onPlay = { song -> onPlayLibrarySong(song) },
                        onRemove = {
                            persistHidden(
                                Default100Policy.hide(
                                    hiddenIds, entry.id,
                                ),
                            )
                            lastHidden = entry
                            message = context.getString(
                                R.string.default100_removed,
                            )
                        },
                    )
                }
            }
        }
    }
}

private fun groupLabelRes(group: Default100Group): Int =
    when (group) {
        Default100Group.SIDHU_MOOSE_WALA ->
            R.string.default100_group_sidhu
        Default100Group.GURINDER_GILL ->
            R.string.default100_group_gurinder
        Default100Group.URDU_PAKISTANI ->
            R.string.default100_group_urdu
        Default100Group.INDIAN ->
            R.string.default100_group_indian
    }

@Composable
private fun Default100Card(
    entry: Default100Entry,
    number: Int,
    librarySong: Song?,
    busy: Boolean,
    actionsEnabled: Boolean,
    onPreview: () -> Unit,
    onDownload: () -> Unit,
    onPlay: (Song) -> Unit,
    onRemove: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Number inside this list (1–100), stable even
                // when other entries are hidden.
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(40.dp)
                        .background(
                            color = MaterialTheme.colorScheme
                                .primaryContainer,
                            shape = RoundedCornerShape(12.dp),
                        ),
                ) {
                    Text(
                        text = number.toString(),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme
                            .onPrimaryContainer,
                    )
                }
                // Initials placeholder: no bundled artwork, so
                // the list is complete offline and the APK stays
                // light.
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .padding(start = 8.dp)
                        .size(48.dp)
                        .background(
                            color = MaterialTheme.colorScheme
                                .secondaryContainer,
                            shape = RoundedCornerShape(12.dp),
                        ),
                ) {
                    Text(
                        text = Default100Policy.initials(entry),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme
                            .onSecondaryContainer,
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 12.dp),
                ) {
                    Text(
                        text = entry.title,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = entry.artist,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (entry.year != null) {
                            stringResource(
                                R.string.default100_meta_year,
                                stringResource(
                                    groupLabelRes(entry.group),
                                ),
                                entry.language,
                                entry.year,
                            )
                        } else {
                            stringResource(
                                R.string.default100_meta,
                                stringResource(
                                    groupLabelRes(entry.group),
                                ),
                                entry.language,
                            )
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (librarySong != null) {
                        Text(
                            text = stringResource(
                                R.string.default100_in_library,
                            ),
                            style = MaterialTheme.typography
                                .labelMedium,
                            color = MaterialTheme.colorScheme
                                .onSecondaryContainer,
                            modifier = Modifier
                                .padding(top = 4.dp)
                                .background(
                                    color = MaterialTheme
                                        .colorScheme
                                        .secondaryContainer,
                                    shape = RoundedCornerShape(50),
                                )
                                .padding(
                                    horizontal = 8.dp,
                                    vertical = 2.dp,
                                ),
                        )
                    }
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
            ) {
                if (librarySong != null) {
                    // Already downloaded: Play the local copy and
                    // offer no second download (no duplicate).
                    Button(
                        onClick = { onPlay(librarySong) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .semantics {
                                contentDescription =
                                    entry.title
                            },
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = null,
                        )
                        Text(
                            text = stringResource(
                                R.string.default100_play,
                            ),
                            modifier = Modifier.padding(start = 6.dp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else {
                    OutlinedButton(
                        onClick = onPreview,
                        enabled = actionsEnabled,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        if (busy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = stringResource(
                                    R.string.default100_finding,
                                ),
                                modifier = Modifier
                                    .padding(start = 6.dp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else {
                            Icon(
                                imageVector =
                                    Icons.Filled.PlayArrow,
                                contentDescription = null,
                            )
                            Text(
                                text = stringResource(
                                    R.string.default100_preview,
                                ),
                                modifier = Modifier
                                    .padding(start = 6.dp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Button(
                        onClick = onDownload,
                        enabled = actionsEnabled,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        if (busy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = stringResource(
                                    R.string.default100_finding,
                                ),
                                modifier = Modifier
                                    .padding(start = 6.dp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else {
                            Icon(
                                imageVector =
                                    Icons.Filled.Download,
                                contentDescription = null,
                            )
                            Text(
                                text = stringResource(
                                    R.string.default100_download,
                                ),
                                modifier = Modifier
                                    .padding(start = 6.dp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            // Hides only this list entry — never the downloaded
            // file. Full width so the label never clips at 360px
            // in English or Urdu RTL, 48dp tap target.
            TextButton(
                onClick = onRemove,
                enabled = actionsEnabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(
                    text = stringResource(
                        R.string.default100_remove,
                    ),
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
