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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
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
    // v4.31: draft state is keyed to this track, so a
    // half-written Naat note can never be saved onto
    // the next Song after a track change.
    trackId: Long = 0L,
    bookmarks: List<TrackBookmark>,
    positionMs: Long,
    durationMs: Long = 0L,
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
        onResult: (Boolean) -> Unit,
    ) -> Unit,
    onDeleteBookmark: (TrackBookmark) -> Unit,
    // Results, not fire-and-forget (v4.50 Enh5):
    // a failed jump/loop/chapter says so in the
    // live-region message instead of a dead tap.
    onJumpToBookmark: (TrackBookmark) -> Boolean,
    onLoopBookmark: (TrackBookmark) -> Boolean,
    onPreviousChapter: () -> Boolean,
    onNextChapter: () -> Boolean,
    onSetLoopPointA: () -> Unit,
    onSetLoopPointB: () -> Boolean,
    onClearLoop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    // Editor state (v4.30 saveable): rotation/process
    // death must not lose a half-written bookmark draft.
    // editingId 0 = not editing; the row is re-found in
    // the live list, so a deleted row closes the editor.
    var adding by rememberSaveable(trackId) {
        mutableStateOf(false)
    }
    var editingId by rememberSaveable(trackId) {
        mutableStateOf(0L)
    }
    val editing = bookmarks.firstOrNull { it.id == editingId }
    // Delete asks first (v4.30): one tap used to remove
    // the bookmark with no confirm and no undo.
    var deleteTargetId by rememberSaveable { mutableStateOf(0L) }
    val deleteTarget = bookmarks
        .firstOrNull { it.id == deleteTargetId }
    var editorTime by rememberSaveable(trackId) {
        mutableStateOf("")
    }
    var editorTitle by rememberSaveable(trackId) {
        mutableStateOf("")
    }
    var editorNote by rememberSaveable(trackId) {
        mutableStateOf("")
    }
    var editorKindName by rememberSaveable(trackId) {
        mutableStateOf(BookmarkKind.BOOKMARK.name)
    }
    // v4.31 dirty baseline (time/title/note/kind):
    // edit-over-draft and cancel-dirty ask first
    // instead of silently wiping typed words.
    var editorBaseline by rememberSaveable(trackId) {
        mutableStateOf("")
    }
    var pendingEditId by rememberSaveable(trackId) {
        mutableStateOf(0L)
    }
    var confirmDiscard by rememberSaveable(trackId) {
        mutableStateOf(false)
    }
    fun baselineOf(
        time: String,
        title: String,
        note: String,
        kindName: String,
    ): String = listOf(time, title, note, kindName)
        .joinToString("\u0001")
    fun editorDirty(): Boolean =
        (adding || editingId != 0L) &&
            baselineOf(
                editorTime, editorTitle, editorNote,
                editorKindName,
            ) != editorBaseline
    val editorKind = BookmarkKind.entries.firstOrNull {
        it.name == editorKindName
    } ?: BookmarkKind.BOOKMARK
    var saveBusy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val duplicateMessage = stringResource(R.string.bookmarks_duplicate)
    val loopInvalidMessage =
        stringResource(R.string.bookmarks_loop_invalid)
    val jumpFailedMessage =
        stringResource(R.string.v450c_bookmarks_jump_failed)
    val loopFailedMessage =
        stringResource(R.string.v450c_bookmarks_loop_failed)
    val chapterFailedMessage = stringResource(
        R.string.v450c_bookmarks_chapter_failed,
    )
    val noChaptersReason = stringResource(
        R.string.v450c_bookmarks_no_chapters_reason,
    )
    val timeInvalidMessage =
        stringResource(R.string.bookmarks_time_invalid)
    val timeTooLongMessage = stringResource(
        R.string.bookmarks_time_too_long,
        BookmarkPolicy.formatTimestamp(durationMs),
    )

    fun openAdd() {
        // v4.31: dirty includes a hand-set time/kind,
        // not only typed words.
        val hasDraft = editorDirty() ||
            editorTitle.isNotBlank() ||
            editorNote.isNotBlank()
        adding = true
        editingId = 0L
        if (!hasDraft) {
            editorTime =
                BookmarkPolicy.formatTimestamp(positionMs)
            editorTitle = ""
            editorNote = ""
            editorKindName = BookmarkKind.BOOKMARK.name
            editorBaseline = baselineOf(
                editorTime, "", "",
                BookmarkKind.BOOKMARK.name,
            )
        }
        message = null
    }

    fun openEdit(bookmark: TrackBookmark) {
        // v4.31: never clobber a dirty draft silently.
        if (editorDirty() && editingId != bookmark.id) {
            pendingEditId = bookmark.id
            return
        }
        adding = false
        editingId = bookmark.id
        editorTime = BookmarkPolicy.formatTimestamp(bookmark.positionMs)
        editorTitle = bookmark.title
        editorNote = bookmark.note
        editorKindName = bookmark.bookmarkKind.name
        editorBaseline = baselineOf(
            editorTime, editorTitle, editorNote,
            editorKindName,
        )
        message = null
    }

    fun closeEditor() {
        adding = false
        editingId = 0L
        editorTitle = ""
        editorNote = ""
        editorBaseline = ""
        pendingEditId = 0L
        confirmDiscard = false
    }

    val expandedLabel = stringResource(R.string.bookmarks_expanded)
    val collapsedLabel = stringResource(R.string.bookmarks_collapsed)
    Column(modifier = modifier.fillMaxWidth()) {
        TextButton(
            onClick = { expanded = !expanded },
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .heightIn(min = 48.dp)
                .semantics {
                    stateDescription = if (expanded) {
                        expandedLabel
                    } else {
                        collapsedLabel
                    }
                },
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
                modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                },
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

            // Chapter navigation + add. Chips live
            // only with a real chapter target
            // (v4.50 Enh5); with no chapters the
            // reason sits under them, seen and spoken.
            val chapterNav = BookmarkPolicy.chapterNavState(
                bookmarks, positionMs,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilterChip(
                    selected = false,
                    enabled = chapterNav.previousEnabled,
                    onClick = {
                        message = if (onPreviousChapter()) {
                            null
                        } else {
                            chapterFailedMessage
                        }
                    },
                    label = {
                        Text(
                            stringResource(
                                R.string.bookmarks_prev_chapter,
                            ),
                        )
                    },
                    modifier = Modifier.semantics {
                        if (!chapterNav.hasChapters) {
                            stateDescription = noChaptersReason
                        }
                    },
                )
                FilterChip(
                    selected = false,
                    enabled = chapterNav.nextEnabled,
                    onClick = {
                        message = if (onNextChapter()) {
                            null
                        } else {
                            chapterFailedMessage
                        }
                    },
                    label = {
                        Text(
                            stringResource(
                                R.string.bookmarks_next_chapter,
                            ),
                        )
                    },
                    modifier = Modifier.semantics {
                        if (!chapterNav.hasChapters) {
                            stateDescription = noChaptersReason
                        }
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

            if (!chapterNav.hasChapters) {
                Text(
                    text = noChaptersReason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                )
            }

            if (message != null) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = message.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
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
                            onClick = { editorKindName = kind.name },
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
                val parsedTime =
                    BookmarkPolicy.parseTimestamp(editorTime)
                val timeError = editorTime.isNotBlank() &&
                    (parsedTime == null ||
                        (durationMs > 0 && parsedTime > durationMs))
                OutlinedTextField(
                    value = editorTime,
                    onValueChange = { editorTime = it },
                    label = {
                        Text(stringResource(R.string.bookmarks_time_hint))
                    },
                    singleLine = true,
                    isError = timeError,
                    supportingText = if (timeError) {
                        {
                            Text(
                                if (parsedTime == null) {
                                    timeInvalidMessage
                                } else {
                                    timeTooLongMessage
                                },
                            )
                        }
                    } else {
                        null
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Next,
                    ),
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
                    supportingText = {
                        Text(
                            stringResource(
                                R.string.bookmarks_char_count,
                                editorTitle.length,
                                BookmarkPolicy.MAX_TITLE_LENGTH,
                            ),
                        )
                    },
                    keyboardOptions = KeyboardOptions(
                        imeAction = ImeAction.Next,
                    ),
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
                    keyboardOptions = KeyboardOptions(
                        imeAction = ImeAction.Done,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        enabled = !saveBusy,
                        onClick = {
                            if (saveBusy) return@Button
                            val parsed =
                                BookmarkPolicy.parseTimestamp(editorTime)
                            if (parsed == null) {
                                message = timeInvalidMessage
                                return@Button
                            }
                            if (durationMs > 0 && parsed > durationMs) {
                                message = timeTooLongMessage
                                return@Button
                            }
                            saveBusy = true
                            val target = editing
                            if (target != null) {
                                onUpdateBookmark(
                                    target, parsed, editorTitle,
                                    editorNote, editorKind,
                                ) { updated ->
                                    saveBusy = false
                                    if (updated) {
                                        closeEditor()
                                        message = null
                                    } else {
                                        message = duplicateMessage
                                    }
                                }
                            } else {
                                onAddBookmark(
                                    parsed, editorTitle,
                                    editorNote, editorKind,
                                ) { added ->
                                    saveBusy = false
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
                    TextButton(
                        onClick = {
                            if (editorDirty()) {
                                confirmDiscard = true
                            } else {
                                closeEditor()
                            }
                        },
                    ) {
                        Text(stringResource(R.string.library_cancel))
                    }
                }
            }

            // v4.31 discard confirms (dirty draft).
            if (confirmDiscard || pendingEditId != 0L) {
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = {
                        confirmDiscard = false
                        pendingEditId = 0L
                    },
                    title = {
                        Text(
                            stringResource(
                                R.string
                                    .bookmarks_discard_title,
                            ),
                        )
                    },
                    text = {
                        Text(
                            stringResource(
                                R.string
                                    .bookmarks_discard_desc,
                            ),
                        )
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                val target = bookmarks
                                    .firstOrNull {
                                        it.id == pendingEditId
                                    }
                                closeEditor()
                                if (target != null) {
                                    openEdit(target)
                                }
                            },
                        ) {
                            Text(
                                stringResource(
                                    R.string
                                        .bookmarks_discard_yes,
                                ),
                            )
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = {
                                confirmDiscard = false
                                pendingEditId = 0L
                            },
                        ) {
                            Text(
                                stringResource(
                                    R.string.library_cancel,
                                ),
                            )
                        }
                    },
                )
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
              key(bookmark.id) {
                // v4.29: title/note full width, actions on
                // their own wrapping row — at 360dp and large
                // font the four buttons no longer crush the
                // bookmark text into a sliver.
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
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
                    val bookmarkLabel = BookmarkPolicy
                        .formatTimestamp(bookmark.positionMs)
                    // Named labels keep the bidi-isolated
                    // user title (v4.29).
                    val isolatedBookmarkTitle =
                        LibrarySearchText.bidiIsolate(
                            bookmark.title,
                        )
                    val goLabel = stringResource(
                        R.string.bookmarks_action_named,
                        stringResource(R.string.bookmarks_go),
                        bookmarkLabel, isolatedBookmarkTitle,
                    )
                    val loopLabel = stringResource(
                        R.string.bookmarks_action_named,
                        stringResource(R.string.bookmarks_loop),
                        bookmarkLabel, isolatedBookmarkTitle,
                    )
                    val editLabel = stringResource(
                        R.string.bookmarks_action_named,
                        stringResource(R.string.bookmarks_edit),
                        bookmarkLabel, isolatedBookmarkTitle,
                    )
                    val deleteLabel = stringResource(
                        R.string.bookmarks_action_named,
                        stringResource(R.string.content_delete),
                        bookmarkLabel, isolatedBookmarkTitle,
                    )
                    FlowRow(
                        horizontalArrangement =
                            Arrangement.spacedBy(4.dp),
                        verticalArrangement =
                            Arrangement.spacedBy(4.dp),
                    ) {
                    TextButton(
                        onClick = {
                            message = if (
                                onJumpToBookmark(bookmark)
                            ) {
                                null
                            } else {
                                jumpFailedMessage
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                            .semantics {
                                contentDescription = goLabel
                            },
                    ) {
                        Text(stringResource(R.string.bookmarks_go))
                    }
                    TextButton(
                        onClick = {
                            message = if (
                                onLoopBookmark(bookmark)
                            ) {
                                null
                            } else {
                                loopFailedMessage
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                            .semantics {
                                contentDescription = loopLabel
                            },
                    ) {
                        Text(stringResource(R.string.bookmarks_loop))
                    }
                    TextButton(
                        onClick = { openEdit(bookmark) },
                        modifier = Modifier.heightIn(min = 48.dp)
                            .semantics {
                                contentDescription = editLabel
                            },
                    ) {
                        Text(stringResource(R.string.bookmarks_edit))
                    }
                    TextButton(
                        onClick = { deleteTargetId = bookmark.id },
                        modifier = Modifier.heightIn(min = 48.dp)
                            .semantics {
                                contentDescription = deleteLabel
                            },
                    ) {
                        Text(stringResource(R.string.content_delete))
                    }
                    }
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
    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTargetId = 0L },
            title = {
                Text(
                    stringResource(
                        R.string.bookmarks_delete_title,
                    ),
                )
            },
            text = {
                Text(
                    stringResource(
                        R.string.bookmarks_delete_body,
                        BookmarkPolicy.formatTimestamp(
                            target.positionMs,
                        ),
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    deleteTargetId = 0L
                    if (editingId == target.id) closeEditor()
                    onDeleteBookmark(target)
                }) {
                    Text(stringResource(R.string.content_delete))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { deleteTargetId = 0L },
                ) {
                    Text(stringResource(R.string.library_cancel))
                }
            },
        )
    }
}
