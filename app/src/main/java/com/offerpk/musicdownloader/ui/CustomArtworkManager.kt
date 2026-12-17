package com.offerpk.musicdownloader.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.offerpk.musicdownloader.R
import kotlinx.coroutines.launch

/**
 * Custom cover manager for one song or playlist.
 *
 * Pick an image, see the exact center-square crop that will be
 * saved, save it, or remove the custom cover to fall back to the
 * original thumbnail / member collage. [onApply] receives the
 * picked image, or null for "remove custom cover", and returns
 * true only when the change really landed.
 */
@Composable
internal fun CustomArtworkDialog(
    title: String,
    currentArtworkPath: String?,
    hasCustomArtwork: Boolean,
    onApply: suspend (Uri?) -> Boolean,
    onDismiss: () -> Unit,
) {
    var pickedUri by remember { mutableStateOf<Uri?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri != null) {
            pickedUri = uri
            failed = false
        }
    }
    val previewDescription = stringResource(R.string.artwork_preview_desc, title)
    val currentDescription = stringResource(R.string.artwork_current_desc, title)

    fun apply(uri: Uri?) {
        if (busy) return
        busy = true
        failed = false
        scope.launch {
            val ok = runCatching { onApply(uri) }.getOrDefault(false)
            busy = false
            if (ok) onDismiss() else failed = true
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.artwork_title, title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(R.string.artwork_note),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(MaterialTheme.shapes.large)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        pickedUri != null -> AsyncImage(
                            model = pickedUri,
                            contentDescription = previewDescription,
                            modifier = Modifier.matchParentSize(),
                            contentScale = ContentScale.Crop,
                        )
                        currentArtworkPath != null -> SongArtwork(
                            thumbnailPath = currentArtworkPath,
                            modifier = Modifier.matchParentSize(),
                        )
                        else -> Text(
                            text = stringResource(R.string.artwork_none),
                            modifier = Modifier.semantics {
                                contentDescription = currentDescription
                            },
                        )
                    }
                    if (busy) CircularProgressIndicator()
                }
                Text(
                    text = stringResource(
                        if (pickedUri != null) {
                            R.string.artwork_preview_note
                        } else if (hasCustomArtwork) {
                            R.string.artwork_custom_active
                        } else {
                            R.string.artwork_original_active
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
                )
                if (failed) {
                    Text(
                        text = stringResource(R.string.artwork_failed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Assertive
                        },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { picker.launch("image/*") },
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.artwork_choose))
                    }
                    if (hasCustomArtwork) {
                        OutlinedButton(
                            onClick = { apply(null) },
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(R.string.artwork_remove))
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { pickedUri?.let { apply(it) } },
                enabled = pickedUri != null && !busy,
            ) {
                Text(stringResource(R.string.artwork_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) {
                Text(stringResource(R.string.library_cancel))
            }
        },
    )
}
