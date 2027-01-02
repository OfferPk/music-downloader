package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.MetadataError
import com.offerpk.musicdownloader.download.SongsMetadataPreview
import com.offerpk.musicdownloader.search.SearchResult

/**
 * Pre-download metadata preview (v4.63 slice B): the real
 * title / artist / cover the source reported, the section
 * this download will land in, and an album field that
 * starts blank because the source reports none — nothing
 * here is invented. The user may correct title / artist,
 * add an album, or move the download to another section
 * explicitly; Save & Download then submits into exactly
 * the section shown. Cancel downloads nothing and saves
 * nothing. The cover shown is the source thumbnail that
 * the download itself will embed/save, never a stock image.
 */
@Composable
internal fun SongsMetadataPreviewDialog(
    result: SearchResult,
    initialSection: ContentCategory,
    onSaveAndDownload: (SongsMetadataPreview.EditedMetadata) -> Unit,
    onDismiss: () -> Unit,
) {
    var title by remember(result.videoId) {
        mutableStateOf(result.title)
    }
    var artist by remember(result.videoId) {
        mutableStateOf(result.artist)
    }
    var album by remember(result.videoId) { mutableStateOf("") }
    var section by remember(result.videoId, initialSection) {
        mutableStateOf(initialSection)
    }
    var showErrors by remember(result.videoId) {
        mutableStateOf(false)
    }
    val (edit, validation) = remember(
        result.videoId, section, title, artist, album,
    ) {
        SongsMetadataPreview.validate(
            videoId = result.videoId,
            section = section,
            title = title,
            artist = artist,
            album = album,
            nowMs = System.currentTimeMillis(),
        )
    }

    ResponsiveAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(R.string.songs_metadata_preview_title))
        },
        text = {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Real source cover, or an honest empty box —
                // never a placeholder picture pretending to be
                // this song's cover.
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(160.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (!result.thumbnailUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = result.thumbnailUrl,
                            contentDescription = stringResource(
                                R.string.songs_metadata_preview_cover,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(160.dp),
                            contentScale = ContentScale.Crop,
                        )
                    } else {
                        Text(
                            text = stringResource(
                                R.string
                                    .songs_metadata_preview_no_cover,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                }
                OutlinedTextField(
                    value = title,
                    onValueChange = {
                        title = it
                        showErrors = false
                    },
                    label = {
                        Text(
                            stringResource(
                                R.string.metadata_field_title,
                            ),
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = artist,
                    onValueChange = {
                        artist = it
                        showErrors = false
                    },
                    label = {
                        Text(
                            stringResource(
                                R.string.metadata_field_artist,
                            ),
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = album,
                    onValueChange = {
                        album = it
                        showErrors = false
                    },
                    label = {
                        Text(
                            stringResource(
                                R.string.metadata_field_album,
                            ),
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = stringResource(
                        R.string.songs_metadata_preview_section,
                    ),
                    style = MaterialTheme.typography.titleSmall,
                )
                // One explicit section, three equal chips: at
                // 360dp each keeps its full label on one line.
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement =
                        Arrangement.spacedBy(8.dp),
                ) {
                    ContentCategory.entries.forEach { option ->
                        FilterChip(
                            selected = section == option,
                            onClick = { section = option },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                            label = {
                                Text(
                                    text = stringResource(
                                        option.labelRes,
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                        )
                    }
                }
                Text(
                    text = stringResource(
                        R.string.songs_metadata_preview_note,
                        stringResource(section.labelRes),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
                if (showErrors && validation.errors.isNotEmpty()) {
                    validation.errors.forEach { error ->
                        Text(
                            text = stringResource(
                                when (error) {
                                    MetadataError.TITLE_BLANK ->
                                        R.string
                                            .metadata_error_title_blank
                                    MetadataError.ARTIST_BLANK ->
                                        R.string
                                            .metadata_error_artist_blank
                                    MetadataError.TITLE_TOO_LONG,
                                    MetadataError.ARTIST_TOO_LONG,
                                    MetadataError.ALBUM_TOO_LONG,
                                    MetadataError.GENRE_TOO_LONG ->
                                        R.string
                                            .metadata_error_too_long
                                    MetadataError.YEAR_NOT_A_YEAR ->
                                        R.string
                                            .metadata_error_year_invalid
                                    MetadataError.YEAR_OUT_OF_RANGE ->
                                        R.string
                                            .metadata_error_year_range
                                    MetadataError.CONTROL_CHARACTERS ->
                                        R.string
                                            .metadata_error_control
                                },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                modifier = Modifier.heightIn(min = 48.dp),
                onClick = {
                    val confirmed = edit
                    if (confirmed == null) {
                        showErrors = true
                    } else {
                        onSaveAndDownload(confirmed)
                        onDismiss()
                    }
                },
            ) {
                Text(
                    stringResource(
                        R.string.songs_metadata_preview_save_download,
                    ),
                )
            }
        },
        dismissButton = {
            TextButton(
                modifier = Modifier.heightIn(min = 48.dp),
                onClick = onDismiss,
            ) {
                Text(stringResource(R.string.library_cancel))
            }
        },
    )
}
