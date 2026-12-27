package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.AbLoop
import com.offerpk.musicdownloader.data.BookmarkKind
import com.offerpk.musicdownloader.data.BookmarkPolicy
import com.offerpk.musicdownloader.data.TrackBookmark

/**
 * Bookmarks / chapters / notes + A–B repeat for the playing track
 * (v2.79), shown on Now Playing under the lyrics button.
 *
 * Everything here acts inside the one track already playing: a jump
 * is a seek, the loop seeks back to A of the same track, and
 * deleting removes only the bookmark row — never audio, never
 * another section's track. The panel is height-bounded and scrolls
 * itself so the transport controls stay on screen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BookmarksPanel(
    bookmarks: List<TrackBookmark>,
    positionMs: Long,
    abLoop: AbLoop?,
    pendingLoopStartMs: Long?,
    onAddBookmark: (
        positionMs: Long,
        title: String,
        note: String,
        kind: BookmarkKind,
        onResult: (Boolean) -> Unit,
    ) -> Unit,
    onUpdateBookmark: (
        bookmark: TrackBookmark,
        positionMs: Long,
        title: String,
        note: String,
        kind: BookmarkKind,
    ) -> Unit,
    onDeleteBookmark: (TrackBookmark) -> Unit,
    onJumpToBookmark: (TrackBookmark) -> Unit,
    onLoopBookmark: (TrackBookmark) -> Unit,
    onPreviousChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onSetLoopPointA: () -> Unit,
    onSetLoopPointB: () -> Boolean,
    onClearLoop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    // Editor state: editing == null && !adding means closed.
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<TrackBookmark?>(null) }
    var editorTime by rememberSaveable { mutableStateOf("") }
    var editorTitle by rememberSaveable { mutableStateOf("") }
    var editorNote by rememberSaveable { mutableStateOf("") }
    var editorKind by remember { mutableStateOf(BookmarkKind.BOOKMARK) }
    var message by remember { mutableStateOf<String?>(null) }
    val duplicateMessage = stringResource(R.string.bookmarks_duplicate)
    val loopInvalidMessage =
        stringResource(R.string.bookmarks_loop_invalid)
    val timeInvalidMessage =
        stringResource(R.string.bookmarks_time_invalid)

    fun openAdd() {
        adding = true
        editing = null
        editorTime = BookmarkPolicy.formatTimestamp(positionMs)
        editorTitle = ""
        editorNote = ""
        editorKind = BookmarkKind.BOOKMARK
        message = null
    }

    fun openEdit(bookmark: TrackBookmark) {
        adding = false
        editing = bookmark
        editorTime = BookmarkPolicy.formatTimestamp(bookmark.positionMs)
        editorTitle = bookmark.title
        editorNote = bookmark.note
        editorKind = bookmark.bookmarkKind
        message = null
    }

    fun closeEditor() {
        adding = false
        editing = null
    }

    Column(modifier = modifier.fillMaxWidth()) {
        TextButton(
            onClick = { expanded = !expanded },
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .heightIn(min = 48.dp),
        ) {
            Text(
                text = stringResource(R.string.bookmarks_title) +
                    " (" + stringResource(
                        R.string.bookmarks_count, bookmarks.size,
                    ) + ")",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        if (!expanded) return@Column

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 320.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            // A-B repeat controls.
            Text(
                text = stringResource(R.string.bookmarks_loop_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = when {
                    abLoop != null -> stringResource(
                        R.string.bookmarks_loop_active,
                        BookmarkPolicy.formatTimestamp(abLoop.startMs),
                        BookmarkPolicy.formatTimestamp(abLoop.endMs),
                    )
                    pendingLoopStartMs != null -> stringResource(
                        R.string.bookmarks_loop_pending,
                        BookmarkPolicy.formatTimestamp(pendingLoopStartMs),
                    )
                    else -> stringResource(R.string.bookmarks_loop_hint)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilterChip(
                    selected = pendingLoopStartMs != null,
                    onClick = {
                        message = null
                        onSetLoopPointA()
                    },
                    label = {
                        Text(stringResource(R.string.bookmarks_set_a))
                    },
                )
                FilterChip(
                    selected = abLoop != null,
                    onClick = {
                        message = if (onSetLoopPointB()) {
                            null
                        } else {
                            loopInvalidMessage
                        }
                    },
                    label = {
                        Text(stringResource(R.string.bookmarks_set_b))
                    },
                )
                if (abLoop != null || pendingLoopStartMs != null) {
                    FilterChip(
                        selected = false,
                        onClick = {
                            message = null
                            onClearLoop()
                        },
                        label = {
                            Text(
                                stringResource(
                                    R.string.bookmarks_clear_loop,
                                ),
                            )
                        },
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Chapter navigation + add.
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilterChip(
                    selected = false,
                    onClick = onPreviousChapter,
                    label = {
                        Text(
                            stringResource(
                                R.string.bookmarks_prev_chapter,
                            ),
                        )
                    },
                )
                FilterChip(
                    selected = false,
                    onClick = onNextChapter,
                    label = {
                        Text(
                            stringResource(
                                R.string.bookmarks_next_chapter,
                            ),
                        )
                    },
                )
                FilterChip(
                    selected = adding,
                    onClick = { openAdd() },
                    label = {
                        Text(
                            stringResource(
                                R.string.bookmarks_add,
                                BookmarkPolicy.formatTimestamp(positionMs),
                            ),
                        )
                    },
                )
            }

            if (message != null) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = message.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            // Add / edit editor.
            if (adding || editing != null) {
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    BookmarkKind.entries.forEach { kind ->
                        FilterChip(
                            selected = editorKind == kind,
                            onClick = { editorKind = kind },
                            label = {
                                Text(
                                    stringResource(
                                        when (kind) {
                                            BookmarkKind.BOOKMARK ->
                                                R.string
                                                    .bookmarks_kind_bookmark
                                            BookmarkKind.CHAPTER ->
                                                R.string
                                                    .bookmarks_kind_chapter
                                            BookmarkKind.NOTE ->
                                                R.string.bookmarks_kind_note
                                        },
                                    ),
                                )
                            },
                        )
                    }
                }
                OutlinedTextField(
                    value = editorTime,
                    onValueChange = { editorTime = it },
                    label = {
                        Text(stringResource(R.string.bookmarks_time_hint))
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = editorTitle,
                    onValueChange = {
                        editorTitle = it.take(
                            BookmarkPolicy.MAX_TITLE_LENGTH,
                        )
                    },
                    label = {
                        Text(
                            stringResource(R.string.bookmarks_title_hint),
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = editorNote,
                    onValueChange = {
                        editorNote = it.take(
                            BookmarkPolicy.MAX_NOTE_LENGTH,
                        )
                    },
                    label = {
                        Text(stringResource(R.string.bookmarks_note_hint))
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        onClick = {
                            val parsed =
                                BookmarkPolicy.parseTimestamp(editorTime)
                            if (parsed == null) {
                                message = timeInvalidMessage
                                return@Button
                            }
                            val target = editing
                            if (target != null) {
                                onUpdateBookmark(
                                    target, parsed, editorTitle,
                                    editorNote, editorKind,
                                )
                                closeEditor()
                                message = null
                            } else {
                                onAddBookmark(
                                    parsed, editorTitle,
                                    editorNote, editorKind,
                                ) { added ->
                                    if (added) {
                                        closeEditor()
                                        message = null
                                    } else {
                                        message = duplicateMessage
                                    }
                                }
                            }
                        },
                    ) {
                        Text(stringResource(R.string.bookmarks_save))
                    }
                    TextButton(onClick = { closeEditor() }) {
                        Text(stringResource(R.string.library_cancel))
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (bookmarks.isEmpty()) {
                Text(
                    text = stringResource(R.string.bookmarks_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            BookmarkPolicy.sorted(bookmarks).forEach { bookmark ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = BookmarkPolicy.formatTimestamp(
                                bookmark.positionMs,
                            ) + "  " + stringResource(
                                when (bookmark.bookmarkKind) {
                                    BookmarkKind.BOOKMARK ->
                                        R.string.bookmarks_kind_bookmark
                                    BookmarkKind.CHAPTER ->
                                        R.string.bookmarks_kind_chapter
                                    BookmarkKind.NOTE ->
                                        R.string.bookmarks_kind_note
                                },
                            ) + if (bookmark.title.isNotBlank()) {
                                " — " + bookmark.title
                            } else {
                                ""
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (bookmark.note.isNotBlank()) {
                            Text(
                                text = bookmark.note,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    TextButton(
                        onClick = { onJumpToBookmark(bookmark) },
                    ) {
                        Text(stringResource(R.string.bookmarks_go))
                    }
                    TextButton(
                        onClick = {
                            message = null
                            onLoopBookmark(bookmark)
                        },
                    ) {
                        Text(stringResource(R.string.bookmarks_loop))
                    }
                    TextButton(onClick = { openEdit(bookmark) }) {
                        Text(stringResource(R.string.bookmarks_edit))
                    }
                    TextButton(
                        onClick = { onDeleteBookmark(bookmark) },
                    ) {
                        Text(stringResource(R.string.content_delete))
                    }
                }
            }
            if (bookmarks.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.bookmarks_delete_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
