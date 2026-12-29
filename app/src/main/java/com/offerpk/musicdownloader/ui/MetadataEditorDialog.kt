package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.BulkMetadataPlanner
import com.offerpk.musicdownloader.data.MetadataConsistency
import com.offerpk.musicdownloader.data.MetadataDraft
import com.offerpk.musicdownloader.data.MetadataEditor
import com.offerpk.musicdownloader.data.MetadataError
import com.offerpk.musicdownloader.data.MetadataField
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.TrackMetadata
import java.io.File

/**
 * v4.39: buttons keep a 48dp floor and grow with a
 * large font instead of clipping their label.
 */
private val metadataButtonModifier = Modifier.heightIn(min = 48.dp)

/**
 * Metadata editor dialog (v2.69): title / artist / album / year /
 * genre for one track, with a preview step before anything is
 * saved. The preview lists every old -> new change and says
 * plainly whether the file tag will be written (mp3), or only
 * the library values will change (other formats / missing
 * file) — confirming that preview is the consent the
 * consistency rule needs for a library-only edit. Saving itself
 * (tag first, database second, abort on tag failure) lives in
 * LibraryViewModel; this dialog never touches a file.
 */
@Composable
internal fun MetadataEditorDialog(
    song: Song,
    initial: TrackMetadata,
    onSave: (previous: TrackMetadata, new: TrackMetadata) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember(song.id) {
        mutableStateOf(MetadataDraft.from(initial))
    }
    var showPreview by remember(song.id) { mutableStateOf(false) }
    var showErrors by remember(song.id) { mutableStateOf(false) }
    val validation = remember(draft) { MetadataEditor.validate(draft) }
    val changes = validation.metadata?.let {
        MetadataEditor.preview(initial, it)
    }.orEmpty()
    val fileExists = remember(song.filePath) { File(song.filePath).isFile }
    val tagSupported = MetadataConsistency.tagWriteSupported(song.filePath)

    ResponsiveAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (showPreview) {
                        R.string.metadata_preview_title
                    } else {
                        R.string.metadata_title
                    },
                ),
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!showPreview) {
                    MetadataTextField(
                        label = stringResource(R.string.metadata_field_title),
                        value = draft.title,
                        onValueChange = {
                            draft = draft.copy(title = it)
                            showErrors = false
                        },
                    )
                    MetadataTextField(
                        label = stringResource(R.string.metadata_field_artist),
                        value = draft.artist,
                        onValueChange = {
                            draft = draft.copy(artist = it)
                            showErrors = false
                        },
                    )
                    MetadataTextField(
                        label = stringResource(R.string.metadata_field_album),
                        value = draft.album,
                        onValueChange = {
                            draft = draft.copy(album = it)
                            showErrors = false
                        },
                    )
                    MetadataTextField(
                        label = stringResource(R.string.metadata_field_year),
                        value = draft.year,
                        onValueChange = {
                            draft = draft.copy(year = it)
                            showErrors = false
                        },
                        keyboardType = KeyboardType.Number,
                    )
                    MetadataTextField(
                        label = stringResource(R.string.metadata_field_genre),
                        value = draft.genre,
                        onValueChange = {
                            draft = draft.copy(genre = it)
                            showErrors = false
                        },
                    )
                    if (showErrors) {
                        validation.errors.forEach { error ->
                            Text(
                                text = metadataErrorText(error),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                } else {
                    // v4.39: preview old -> new lines and
                    // the tag note are selectable/copyable.
                    SelectionContainer {
                    Column(
                        verticalArrangement =
                            Arrangement.spacedBy(10.dp),
                    ) {
                    if (changes.isEmpty()) {
                        Text(stringResource(R.string.metadata_no_changes))
                    } else {
                        changes.forEach { change ->
                            Text(
                                text = stringResource(
                                    R.string.metadata_change_line,
                                    metadataFieldLabel(change.field),
                                    change.oldValue
                                        ?: stringResource(
                                            R.string.metadata_empty_value,
                                        ),
                                    change.newValue
                                        ?: stringResource(
                                            R.string.metadata_empty_value,
                                        ),
                                ),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                    }
                    Text(
                        text = stringResource(
                            when {
                                !fileExists ->
                                    R.string.metadata_tag_note_missing
                                tagSupported ->
                                    R.string.metadata_tag_note_mp3
                                else ->
                                    R.string.metadata_tag_note_library_only
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    }
                    }
                }
            }
        },
        confirmButton = {
            if (!showPreview) {
                TextButton(
                    modifier = metadataButtonModifier,
                    onClick = {
                        if (validation.isValid) {
                            showPreview = true
                        } else {
                            showErrors = true
                        }
                    },
                ) {
                    Text(stringResource(R.string.metadata_preview))
                }
            } else {
                TextButton(
                    modifier = metadataButtonModifier,
                    onClick = {
                        val new = validation.metadata ?: return@TextButton
                        onSave(initial, new)
                        onDismiss()
                    },
                    enabled = changes.isNotEmpty(),
                ) {
                    Text(stringResource(R.string.metadata_save))
                }
            }
        },
        dismissButton = {
            if (showPreview) {
                TextButton(modifier = metadataButtonModifier, onClick = { showPreview = false }) {
                    Text(stringResource(R.string.metadata_back))
                }
            } else {
                TextButton(modifier = metadataButtonModifier, onClick = onDismiss) {
                    Text(stringResource(R.string.library_cancel))
                }
            }
        },
    )
}

/**
 * Bulk artist/album correction (v2.69). Nothing applies from
 * this dialog without the explicit confirm button, which shows
 * exactly how many selected tracks will change; blank fields
 * mean "leave as it is", so a bulk edit can never clear a
 * value by accident.
 */
@Composable
internal fun BulkMetadataDialog(
    selected: List<Song>,
    onConfirm: (artist: String?, album: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var artist by remember { mutableStateOf("") }
    var album by remember { mutableStateOf("") }
    val plan = remember(selected, artist, album) {
        BulkMetadataPlanner.plan(
            selected,
            artist.ifBlank { null },
            album.ifBlank { null },
        )
    }
    val libraryOnlyCount = remember(plan, selected) {
        val byId = selected.associateBy { it.id }
        plan.toChange.count { change ->
            val path = byId[change.songId]?.filePath.orEmpty()
            !MetadataConsistency.tagWriteSupported(path) ||
                !File(path).isFile
        }
    }
    ResponsiveAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.bulk_metadata_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    stringResource(
                        R.string.bulk_metadata_body,
                        selected.size,
                    ),
                )
                MetadataTextField(
                    label = stringResource(R.string.metadata_field_artist),
                    value = artist,
                    onValueChange = { artist = it },
                )
                MetadataTextField(
                    label = stringResource(R.string.metadata_field_album),
                    value = album,
                    onValueChange = { album = it },
                )
                if (artist.isNotBlank() || album.isNotBlank()) {
                    SelectionContainer {
                    Column(
                        verticalArrangement =
                            Arrangement.spacedBy(10.dp),
                    ) {
                    Text(
                        stringResource(
                            R.string.bulk_metadata_preview,
                            plan.toChange.size,
                            plan.unchangedCount,
                        ),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    if (libraryOnlyCount > 0) {
                        Text(
                            stringResource(
                                R.string.bulk_metadata_library_only_note,
                                libraryOnlyCount,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    plan.errors.forEach { error ->
                        Text(
                            text = metadataErrorText(error),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                modifier = metadataButtonModifier,
                onClick = {
                    onConfirm(artist.ifBlank { null }, album.ifBlank { null })
                    onDismiss()
                },
                enabled = plan.isValid && plan.requiresConfirmation,
            ) {
                Text(
                    stringResource(
                        R.string.bulk_metadata_confirm,
                        plan.toChange.size,
                    ),
                )
            }
        },
        dismissButton = {
            TextButton(modifier = metadataButtonModifier, onClick = onDismiss) {
                Text(stringResource(R.string.library_cancel))
            }
        },
    )
}

@Composable
private fun MetadataTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            keyboardType = keyboardType,
            imeAction = ImeAction.Next,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun metadataFieldLabel(field: MetadataField): String =
    stringResource(
        when (field) {
            MetadataField.TITLE -> R.string.metadata_field_title
            MetadataField.ARTIST -> R.string.metadata_field_artist
            MetadataField.ALBUM -> R.string.metadata_field_album
            MetadataField.YEAR -> R.string.metadata_field_year
            MetadataField.GENRE -> R.string.metadata_field_genre
        },
    )

@Composable
private fun metadataErrorText(error: MetadataError): String =
    stringResource(
        when (error) {
            MetadataError.TITLE_BLANK -> R.string.metadata_error_title_blank
            MetadataError.ARTIST_BLANK -> R.string.metadata_error_artist_blank
            MetadataError.TITLE_TOO_LONG,
            MetadataError.ARTIST_TOO_LONG,
            MetadataError.ALBUM_TOO_LONG,
            MetadataError.GENRE_TOO_LONG,
            -> R.string.metadata_error_too_long
            MetadataError.YEAR_NOT_A_YEAR -> R.string.metadata_error_year_invalid
            MetadataError.YEAR_OUT_OF_RANGE -> R.string.metadata_error_year_range
            MetadataError.CONTROL_CHARACTERS -> R.string.metadata_error_control
        },
    )
