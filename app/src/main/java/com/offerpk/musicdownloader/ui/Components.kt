package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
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
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.CustomArtwork
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.effectiveArtworkPath
import com.offerpk.musicdownloader.search.SearchResult
import com.offerpk.musicdownloader.search.SearchResultStats
import java.io.File

internal object RowActionPolicy {
    fun removeInline(widthDp: Int): Boolean = widthDp >= 400
}

/**
 * One row in the library: artwork, title, artist + length, heart, delete.
 *
 * Multi-select (v2.53): long-press enters selection mode when
 * [onLongPress] is set. In selection mode the row shows a checkbox
 * and hides the favourite / delete / menu buttons, so a bulk
 * selection can never delete anything by accident — there is no
 * bulk delete. Tap then toggles selection (the caller routes it).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SongRow(
    song: Song,
    isCurrent: Boolean,
    onTap: () -> Unit,
    onToggleFavourite: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    showDelete: Boolean = true,
    /** When set, a "more" button offers "Add to library…". */
    onAddToLibrary: ((Song) -> Unit)? = null,
    /** When set, a remove button takes the song out of its library (file stays). */
    onRemoveFromLibrary: ((Song) -> Unit)? = null,
    onPlayNext: ((Song) -> Unit)? = null,
    onAddToQueue: ((Song) -> Unit)? = null,
    onShareFile: ((Song) -> Unit)? = null,
    onTrim: ((Song) -> Unit)? = null,
    /** When set, the menu offers the custom cover manager. */
    onCustomArtwork: ((Song) -> Unit)? = null,
    /** When set, the menu offers the metadata editor (v2.69). */
    onEditMetadata: ((Song) -> Unit)? = null,
    onMoveCategory: ((Song, com.offerpk.musicdownloader.data.ContentCategory) -> Unit)? = null,
    /** When set, the menu offers a public-folder copy (v3.84). */
    onCopyPublic: ((Song) -> Unit)? = null,
    /** Public copy for this song is running (v3.87). */
    copyPublicRunning: Boolean = false,
    /** Multi-select: long-press handler; null disables long-press. */
    onLongPress: (() -> Unit)? = null,
    selectionMode: Boolean = false,
    isSelected: Boolean = false,
    /**
     * Small unique library number (v3.61), shown as a badge on
     * the artwork corner. Null (every non-Library caller) keeps
     * the row exactly as before.
     */
    libraryNumber: Int? = null,
    /**
     * AI-downloaded song (v3.65): a clear AI pill on the
     * artist line, so an AI song is recognisable in the main
     * Library list too, not only in the AI Downloads section.
     * Default false keeps every other caller untouched.
     */
    isAiDownload: Boolean = false,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var showMenu by remember { mutableStateOf(false) }
    // One TalkBack stop for the whole selection row (v3.99).
    val selectionLabel = if (selectionMode) {
        stringResource(
            if (isSelected) {
                R.string.bulk_deselect_track
            } else {
                R.string.bulk_select_track
            },
            LibrarySearchText.bidiIsolate(song.title),
        )
    } else {
        ""
    }
    val nowPlayingLabel = stringResource(R.string.a11y_now_playing)
    val rowPlayLabel = stringResource(R.string.a11y_row_play, LibrarySearchText.bidiIsolate(song.title))
    val rowSelectLabel = stringResource(R.string.a11y_row_select, LibrarySearchText.bidiIsolate(song.title))
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    var showSkipBoost by remember { mutableStateOf(false) }
    // A hairline under each row (inset to the text column) so dense
    // lists stay scannable while scrolling fast in the car.
    Column(modifier = modifier.fillMaxWidth()) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (selectionMode && isSelected) {
                    Modifier.background(
                        MaterialTheme.colorScheme.primaryContainer,
                    )
                } else {
                    Modifier
                },
            )
            .then(
                if (selectionMode) {
                    Modifier
                        .toggleable(
                            value = isSelected,
                            role = Role.Checkbox,
                            onValueChange = { onTap() },
                        )
                        .semantics {
                            contentDescription = selectionLabel
                        }
                } else if (onLongPress != null) {
                    Modifier.combinedClickable(
                        role = Role.Button,
                        onClickLabel = rowPlayLabel,
                        onLongClickLabel = rowSelectLabel,
                        onClick = onTap,
                        onLongClick = onLongPress,
                    )
                } else {
                    Modifier.clickable(
                        role = Role.Button,
                        onClickLabel = rowPlayLabel,
                        onClick = onTap,
                    )
                },
            )
            .then(
                if (isCurrent) {
                    Modifier.semantics {
                        stateDescription = nowPlayingLabel
                    }
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selectionMode) {
            // Visual only (v3.99): the row is the one toggle.
            Checkbox(
                checked = isSelected,
                onCheckedChange = null,
                modifier = Modifier
                    .size(ResponsiveLayout.touchTargetDp(48).dp),
            )
        }
        // The number badge sits on the artwork corner (v3.61)
        // instead of taking its own column, so at 360dp the
        // title/artist column and the heart/delete/menu buttons
        // keep every dp they had — nothing is cut for the number.
        Box {
            SongArtwork(
                thumbnailPath = song.effectiveArtworkPath(),
                modifier = Modifier.size(52.dp),
            )
            if (libraryNumber != null && libraryNumber > 0) {
                val numberLabel = stringResource(
                    R.string.library_song_number,
                    libraryNumber,
                )
                Text(
                    text = libraryNumber.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimary,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .background(
                            color = MaterialTheme.colorScheme.primary,
                            shape = RoundedCornerShape(
                                topStart = 8.dp,
                                bottomEnd = 8.dp,
                            ),
                        )
                        .widthIn(min = 20.dp)
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                        .semantics { contentDescription = numberLabel },
                )
            }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 10.dp),
        ) {
            Text(
                text = song.title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = if (isCurrent) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface,
                // Two lines so a large system font wraps instead
                // of clipping the title to a few characters.
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            // Artist on its own line (v3.51): before, uploader,
            // length, album and quality shared one ellipsised
            // string in a ~104dp column at 360dp wide, so the
            // artist was cut first. Now the artist always gets
            // a full line and the meta details get the next.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (isCurrent) {
                    Text(
                        text = "▶",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (isAiDownload) {
                    val aiLabel = stringResource(
                        R.string.ai_download_tag,
                    )
                    Text(
                        text = stringResource(R.string.ai_badge),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme
                            .onSecondaryContainer,
                        maxLines = 1,
                        modifier = Modifier
                            .background(
                                color = MaterialTheme.colorScheme
                                    .secondaryContainer,
                                shape = RoundedCornerShape(50),
                            )
                            .padding(
                                horizontal = 7.dp,
                                vertical = 1.dp,
                            )
                            .semantics {
                                contentDescription = aiLabel
                            },
                    )
                }
                Text(
                    text = song.uploader,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
            Text(
                // v4.12: unknown duration is not "0:00".
                text = listOfNotNull(
                    song.durationSec.takeIf { it > 0 }
                        ?.let { formatDuration(it) },
                    song.album?.takeIf { it.isNotBlank() },
                    song.qualityLabel,
                ).joinToString(" • "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!selectionMode) IconButton(onClick = onToggleFavourite, modifier = Modifier.size(48.dp)) {
            Icon(
                imageVector = if (song.isFavourite) Icons.Filled.Favorite
                else Icons.Filled.FavoriteBorder,
                // Action label, not just state (v4.10).
                contentDescription =
                    LibrarySearchText.bidiIsolate(song.title) +
                    ". " +
                    stringResource(
                        if (song.isFavourite) {
                            R.string.a11y_favourite_on_remove
                        } else {
                            R.string.a11y_favourite_off_add
                        },
                    ),
                tint = if (song.isFavourite) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(26.dp),
            )
        }
        // v4.06: narrow phone title keeps room; delete
        // stays in the menu with same confirm path.
        if (showDelete && !selectionMode &&
            LocalConfiguration.current.screenWidthDp >= 400
        ) {
            IconButton(onClick = onDelete, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = stringResource(
                        R.string.content_delete_song,
                        LibrarySearchText.bidiIsolate(song.title),
                    ),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (onRemoveFromLibrary != null && !selectionMode &&
            RowActionPolicy.removeInline(screenWidthDp)
        ) {
            IconButton(onClick = { onRemoveFromLibrary(song) }, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = Icons.Filled.RemoveCircleOutline,
                    contentDescription = stringResource(
                        R.string.library_remove_from_library_song,
                        LibrarySearchText.bidiIsolate(song.title),
                    ),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(26.dp),
                )
            }
        }
        if (!selectionMode && (onAddToLibrary != null || onPlayNext != null || onAddToQueue != null || onCustomArtwork != null || onEditMetadata != null || onRemoveFromLibrary != null || showDelete || onTrim != null || onMoveCategory != null || onCopyPublic != null)) {
            Box {
                IconButton(onClick = { showMenu = true }, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.Filled.MoreVert,
                        contentDescription = stringResource(
                            R.string.content_more_options_song,
                            LibrarySearchText.bidiIsolate(
                                song.title,
                            ),
                        ),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false },
                ) {
                    if (onPlayNext != null) DropdownMenuItem(
                        text = { Text(stringResource(R.string.queue_play_next)) },
                        onClick = { showMenu = false; onPlayNext(song) },
                    )
                    if (onAddToQueue != null) DropdownMenuItem(
                        text = { Text(stringResource(R.string.queue_add)) },
                        onClick = { showMenu = false; onAddToQueue(song) },
                    )
                    if (onAddToLibrary != null) DropdownMenuItem(
                        text = { Text(stringResource(R.string.library_add_to_library)) },
                        onClick = {
                            showMenu = false
                            onAddToLibrary(song)
                        },
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(
                                    if (song.isFavourite) R.string.queue_unfavourite
                                    else R.string.queue_favourite,
                                ),
                            )
                        },
                        onClick = { showMenu = false; onToggleFavourite() },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.queue_share_file)) },
                        onClick = {
                            showMenu = false
                            if (onShareFile != null) onShareFile(song)
                            else shareSongFile(context, song)
                        },
                    )
                    if (onCustomArtwork != null) DropdownMenuItem(
                        text = { Text(stringResource(R.string.artwork_menu)) },
                        onClick = { showMenu = false; onCustomArtwork(song) },
                    )
                    if (onEditMetadata != null) DropdownMenuItem(
                        text = { Text(stringResource(R.string.metadata_menu)) },
                        onClick = { showMenu = false; onEditMetadata(song) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.v359_menu)) },
                        onClick = { showMenu = false; showSkipBoost = true },
                    )
                    if (onTrim != null) DropdownMenuItem(
                        text = { Text(stringResource(R.string.menu_trim_ringtone)) },
                        onClick = { showMenu = false; onTrim(song) },
                    )
                    if (onCopyPublic != null) DropdownMenuItem(
                        enabled = !copyPublicRunning,
                        text = {
                            Text(
                                stringResource(
                                    if (copyPublicRunning) {
                                        R.string.copy_public_copying
                                    } else {
                                        R.string.menu_copy_public
                                    },
                                ),
                            )
                        },
                        onClick = {
                            showMenu = false
                            onCopyPublic(song)
                        },
                    )
                    if (onMoveCategory != null) {
                        com.offerpk.musicdownloader.data.ContentCategory.entries
                            .filter { it.name != song.category }
                            .forEach { cat ->
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.menu_move_to_category, stringResource(cat.labelRes))) },
                                    onClick = {
                                        showMenu = false
                                        onMoveCategory(song, cat)
                                    },
                                )
                            }
                    }
                    if (onRemoveFromLibrary != null &&
                        !RowActionPolicy.removeInline(screenWidthDp)
                    ) DropdownMenuItem(
                        text = { Text(stringResource(R.string.library_remove_from_library)) },
                        onClick = { showMenu = false; onRemoveFromLibrary(song) },
                    )
                    if (showDelete) DropdownMenuItem(
                        text = { Text(stringResource(R.string.content_delete)) },
                        onClick = { showMenu = false; onDelete() },
                    )
                }
            }
        }
    }
        if (showSkipBoost) {
            SkipBoostDialog(song = song, positionMs = null) { showSkipBoost = false }
        }
        HorizontalDivider(
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.12f),
            modifier = Modifier.padding(start = 74.dp, end = 12.dp),
        )
    }
}

/** Thumbnail, or a music-note placeholder when there is none. */
@Composable
fun SongArtwork(
    thumbnailPath: String?,
    modifier: Modifier = Modifier,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val artworkFile = remember(thumbnailPath) {
        thumbnailPath?.let { File(it) }?.takeIf { it.isFile }
    }
    BoxWithConstraints(
        modifier = modifier
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.primaryContainer)
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant,
                shape = MaterialTheme.shapes.medium,
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (artworkFile != null) {
            // Path + mtime + size cache key: a replaced custom
            // cover can never be served from a stale cache entry.
            val cacheKey = remember(artworkFile) {
                CustomArtwork.cacheKey(
                    artworkFile.absolutePath,
                    artworkFile.lastModified(),
                    artworkFile.length(),
                )
            }
            AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(artworkFile)
                    .memoryCacheKey(cacheKey)
                    .diskCacheKey(cacheKey)
                    .crossfade(false)
                    .build(),
                contentDescription = null, // decorative; adjacent title is the label
                modifier = Modifier.matchParentSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            // Placeholder note scales with the box (v3.51): the
            // default 24dp glyph looked lost in the 280dp Now
            // Playing artwork. 45% of the smaller side, capped
            // so list rows stay tidy.
            Icon(
                imageVector = Icons.Filled.MusicNote,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer
                    .copy(alpha = 0.65f),
                modifier = Modifier.size(
                    ResponsiveLayout.artworkPlaceholderIconDp(
                        maxWidth.value.toInt(),
                        maxHeight.value.toInt(),
                    ).dp,
                ),
            )
        }
    }
}

/**
 * Category pill (v4.27): strict parse only — an unknown
 * category shows no pill, never a false Songs badge.
 * Non-clickable, so TalkBack reads a label, not a
 * broken button.
 */
@Composable
fun CategoryPill(
    categoryName: String?,
    modifier: Modifier = Modifier,
) {
    val category = ContentCategory.parseStrict(categoryName)
        ?: return
    Text(
        text = stringResource(category.labelRes),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSecondaryContainer,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .background(
                MaterialTheme.colorScheme.secondaryContainer,
                RoundedCornerShape(50),
            )
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

/**
 * Shared switch row (v4.27): the whole row is one
 * toggleable Switch node — label tap works and
 * TalkBack hears title + description + state once.
 */
@Composable
fun SwitchRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
            )
            if (description.isNotBlank()) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            }
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

/**
 * Slim bar above the bottom navigation: what is playing now + play/pause.
 * A 2dp progress bar across the top shows where the song is, and the
 * play/pause button is the same filled green circle as the big player —
 * one "play" treatment everywhere, easy to hit while driving.
 */
@Composable
fun MiniPlayer(
    song: Song,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    onTogglePlayPause: () -> Unit,
    onTap: () -> Unit,
    onNext: (() -> Unit)? = null,
    onPrevious: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        // v4.24: mini progress fills left-to-right in Urdu RTL.
        MediaLtr {
        LinearProgressIndicator(
            progress = {
                if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
                else 0f
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                // v4.22: decorative bar, not a bare-percent
                // TalkBack stop.
                .clearAndSetSemantics {},
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
        )
        }
        val openLabel = stringResource(R.string.mini_player_open, LibrarySearchText.bidiIsolate(song.title))
        // v4.24: artwork left, Next then Play right; labels unchanged.
        MediaLtr {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .clickable(
                    role = Role.Button,
                    onClickLabel = openLabel,
                    onClick = onTap,
                )
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SongArtwork(thumbnailPath = song.effectiveArtworkPath(), modifier = Modifier.size(48.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp),
            ) {
                Text(
                    text = song.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement =
                    Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = song.uploader,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(
                            1f, fill = false,
                        ),
                    )
                    CategoryPill(song.category)
                }
            }
            // v4.32 Previous beside Next; title
            // ellipsizes, controls keep 48dp at 360dp.
            if (onPrevious != null) {
                IconButton(
                    onClick = onPrevious,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.SkipPrevious,
                        contentDescription = stringResource(
                            R.string.content_previous,
                        ),
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
            if (onNext != null) {
                IconButton(
                    onClick = onNext,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.SkipNext,
                        contentDescription = stringResource(
                            R.string.content_next,
                        ),
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
            FilledIconButton(
                onClick = onTogglePlayPause,
                modifier = Modifier.size(48.dp),
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = stringResource(
                        if (isPlaying) R.string.content_pause else R.string.content_play,
                    ),
                    modifier = Modifier.size(28.dp),
                )
            }
        }
        }
    }
}

/** v4.05: remote artwork only from known image hosts. */
object ThumbnailUrlPolicy {
    fun safe(url: String?): String? {
        val value = url?.trim().orEmpty()
        if (!value.startsWith("https://", ignoreCase = true)) {
            return null
        }
        val host = value.substringAfter("://")
            .substringBefore("/").substringBefore("?")
            .substringBefore(":").lowercase()
        if (host.isBlank() || "@" in host) return null
        val allowed = host == "ytimg.com" ||
            host.endsWith(".ytimg.com") ||
            host == "googleusercontent.com" ||
            host.endsWith(".googleusercontent.com") ||
            host == "ggpht.com" || host.endsWith(".ggpht.com")
        return value.takeIf { allowed }
    }
}

/** Remote thumbnail (a YouTube image URL), or a music-note placeholder. */
@Composable
fun RemoteArtwork(
    thumbnailUrl: String?,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(
        modifier = modifier
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.primaryContainer)
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant,
                shape = MaterialTheme.shapes.medium,
            ),
        contentAlignment = Alignment.Center,
    ) {
        val safeThumbnail = ThumbnailUrlPolicy.safe(thumbnailUrl)
        if (safeThumbnail != null) {
            AsyncImage(
                model = safeThumbnail,
                contentDescription = null, // decorative; adjacent title is the label
                modifier = Modifier.matchParentSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            // Placeholder note scales with the box (v3.51): the
            // default 24dp glyph looked lost in the 280dp Now
            // Playing artwork. 45% of the smaller side, capped
            // so list rows stay tidy.
            Icon(
                imageVector = Icons.Filled.MusicNote,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer
                    .copy(alpha = 0.65f),
                modifier = Modifier.size(
                    ResponsiveLayout.artworkPlaceholderIconDp(
                        maxWidth.value.toInt(),
                        maxHeight.value.toInt(),
                    ).dp,
                ),
            )
        }
    }
}

/**
 * Download progress that cannot hide (v2.92, babar's Preview
 * screenshot): the percent is big and always on its own side,
 * the title is one ellipsised line that can never push the
 * percent off a 360px screen, and the bar below fills to
 * exactly that percent. It lives in normal layout flow —
 * never an overlay — so it cannot cover play/pause. Unknown
 * percent (-1, still fetching) shows an indeterminate bar
 * and "…" instead of a made-up number.
 */
@Composable
fun DownloadProgressBar(
    title: String,
    percent: Float,
    modifier: Modifier = Modifier,
) {
    val known = percent >= 0f
    val clamped = percent.coerceIn(0f, 100f)
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.size(12.dp))
            Text(
                text = if (known) "${clamped.toInt()}%" else "…",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                // v4.11: one TalkBack stop (the bar below,
                // quantized); percent text is visual only.
                modifier = Modifier.clearAndSetSemantics { },
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        if (known) {
            LinearProgressIndicator(
                progress = { clamped / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .clip(RoundedCornerShape(50))
                    .semantics {
                        stateDescription =
                            "${(clamped.toInt() / 25) * 25}%"
                    },
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme
                    .surfaceVariant,
            )
        } else {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .clip(RoundedCornerShape(50)),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme
                    .surfaceVariant,
            )
        }
    }
}

/**
 * One YouTube search / recommendation result: thumbnail, title, artist +
 * length, a preview (listen) button and a download button. A song that
 * is already downloaded shows a checkmark instead — tap the row to play
 * the local file.
 */
@Composable
fun SearchResultRow(
    result: SearchResult,
    isDownloaded: Boolean,
    isDownloading: Boolean,
    isPreviewLoading: Boolean,
    onTap: () -> Unit,
    onPreview: () -> Unit,
    onDownload: () -> Unit,
    modifier: Modifier = Modifier,
    /** Discover's trending rows show the view count ("350M views");
     *  the Search tab keeps the default false — visually untouched. */
    showViews: Boolean = false,
    /** Search rows (v2.90): total views, likes and upload age
     *  + date under the subtitle, each only when YouTube
     *  actually reported it. */
    showStats: Boolean = false,
    /** Small pill labels under the subtitle (Discover passes
     *  Downloaded / category badges); empty = no badge row, so
     *  other callers are visually untouched. */
    badges: List<String> = emptyList(),
) {
    // Same hairline divider as SongRow — one list look everywhere.
    val searchRowLabel = stringResource(
        if (isDownloaded) R.string.a11y_search_row_play else R.string.a11y_search_row_preview,
        // v4.29: user title bidi-isolated inside the sentence.
        LibrarySearchText.bidiIsolate(result.title),
    )
    Column(modifier = modifier.fillMaxWidth()) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                role = Role.Button,
                onClickLabel = searchRowLabel,
                onClick = onTap,
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RemoteArtwork(
            thumbnailUrl = result.thumbnailUrl,
            modifier = Modifier.size(56.dp),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp),
        ) {
            Text(
                text = result.title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                // Two lines (v3.51): long titles were cut to a
                // few words at 360dp; the row grows instead.
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            // Trending rows prove the song is loved: "artist • 350M views • 3:15".
            // Unknown view counts omit the segment entirely (never "0 views").
            val viewsText = if (showViews) {
                // Urdu mode says ویوز too (v3.99), not English.
                result.viewCount?.let {
                    stringResource(
                        R.string.search_stats_views, formatViews(it),
                    )
                }
            } else {
                null
            }
            val subtitle = listOfNotNull(
                result.artist,
                viewsText,
                result.durationSec.takeIf { it > 0 }
                    ?.let { formatDuration(it) },
            ).joinToString(" • ")
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (showStats) {
                // "1.2M views • 45K likes" then "6 months old •
                // 19 Jun 2026". Unknown numbers are left out
                // entirely; lines wrap instead of clipping at
                // 360px.
                val counts = buildList {
                    result.viewCount?.let {
                        add(
                            stringResource(
                                R.string.search_stats_views,
                                formatViews(it),
                            ),
                        )
                    }
                    result.likeCount?.let {
                        add(
                            stringResource(
                                R.string.search_stats_likes,
                                formatViews(it),
                            ),
                        )
                    }
                }
                if (counts.isNotEmpty()) {
                    Text(
                        text = counts.joinToString(" • "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                result.uploadDateMs?.let { uploadedMs ->
                    val age = SearchResultStats.age(
                        uploadedMs,
                        System.currentTimeMillis(),
                    )
                    val ageText = when (age.unit) {
                        SearchResultStats.AgeUnit.TODAY ->
                            stringResource(R.string.search_age_today)
                        SearchResultStats.AgeUnit.DAYS ->
                            pluralStringResource(
                                R.plurals.search_age_days,
                                age.count, age.count,
                            )
                        SearchResultStats.AgeUnit.MONTHS ->
                            pluralStringResource(
                                R.plurals.search_age_months,
                                age.count, age.count,
                            )
                        SearchResultStats.AgeUnit.YEARS ->
                            pluralStringResource(
                                R.plurals.search_age_years,
                                age.count, age.count,
                            )
                    }
                    val dateText = java.text.DateFormat
                        .getDateInstance(java.text.DateFormat.MEDIUM)
                        .format(java.util.Date(uploadedMs))
                    Text(
                        text = "$ageText • $dateText",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (badges.isNotEmpty()) {
                // v4.11: FlowRow — the category badge wraps
                // to the next line on 360dp instead of being
                // clipped (category identity must stay seen).
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(
                    modifier = Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    badges.forEach { badge ->
                        Text(
                            text = badge,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier
                                .background(
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    shape = RoundedCornerShape(50),
                                )
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        if (isDownloaded) {
            Icon(
                imageVector = Icons.Filled.CheckCircle,
                contentDescription = stringResource(R.string.search_downloaded),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp),
            )
        } else {
            if (isPreviewLoading) {
                val loadingLabel = stringResource(
                    R.string.a11y_preview_loading,
                    LibrarySearchText.bidiIsolate(result.title),
                )
                CircularProgressIndicator(
                    modifier = Modifier
                        .size(48.dp)
                        .padding(12.dp)
                        .semantics {
                            contentDescription = loadingLabel
                            liveRegion = LiveRegionMode.Polite
                        },
                )
            } else {
                IconButton(onClick = onPreview, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = stringResource(
                            R.string.search_preview_song,
                            LibrarySearchText.bidiIsolate(
                                result.title,
                            ),
                        ),
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
            if (isDownloading) {
                val loadingLabel = stringResource(
                    R.string.a11y_download_loading,
                    LibrarySearchText.bidiIsolate(result.title),
                )
                CircularProgressIndicator(
                    modifier = Modifier
                        .size(48.dp)
                        .padding(12.dp)
                        .semantics {
                            contentDescription = loadingLabel
                            liveRegion = LiveRegionMode.Polite
                        },
                )
            } else {
                IconButton(onClick = onDownload, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.Filled.Download,
                        contentDescription = stringResource(
                            R.string.search_download_song,
                            LibrarySearchText.bidiIsolate(
                                result.title,
                            ),
                        ),
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
        }
    }
        HorizontalDivider(
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.12f),
            modifier = Modifier.padding(start = 84.dp, end = 16.dp),
        )
    }
}

/**
 * One look for every empty / error state in the app: a muted icon, the
 * message, and an optional button. Before this each screen showed a
 * bare centred line of text, each in its own layout.
 */
/**
 * Always-composed live status (v3.81): TalkBack reliably
 * announces text changes only when the node already exists.
 * Empty text renders nothing visible.
 */
@Composable
fun LiveStatusText(
    text: String,
    modifier: Modifier = Modifier,
    assertive: Boolean = false,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (assertive) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        modifier = modifier.semantics {
            liveRegion = if (assertive) {
                LiveRegionMode.Assertive
            } else {
                LiveRegionMode.Polite
            }
        },
    )
}

@Composable
fun EmptyState(
    icon: ImageVector,
    text: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    /** Announce to TalkBack (error / empty-after-search). */
    live: Boolean = false,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(56.dp),
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = if (live) {
                Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                }
            } else {
                Modifier
            },
        )
        if (actionLabel != null && onAction != null) {
            Spacer(modifier = Modifier.height(16.dp))
            Button(onClick = onAction) { Text(actionLabel) }
        }
    }
}

/** Shared status shell for the Download / Facebook / TikTok / Podcast tabs:
 * short message first; the raw downloader log only behind a "Details" toggle. */
@Composable
fun StatusCard(
    icon: @Composable () -> Unit,
    text: String,
    details: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    var showDetails by rememberSaveable { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                icon()
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
                if (actionLabel != null && onAction != null) {
                    OutlinedButton(onClick = onAction) { Text(actionLabel) }
                }
            }
            // The raw downloader log, only behind a "Details" toggle —
            // the short message above is what the user reads first.
            if (details != null) {
                TextButton(onClick = { showDetails = !showDetails }) {
                    Text(
                        stringResource(
                            if (showDetails) {
                                R.string.download_error_hide_details
                            } else {
                                R.string.download_error_details
                            },
                        ),
                    )
                }
                if (showDetails) {
                    Text(
                        text = details,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

// shareSongFile lives in ShareFile.kt (v3.00): the public
// Music/MusicDownloader path a published song carries was not a
// configured FileProvider root, so sharing crashed; see there.

/**
 * AlertDialog with a responsive width cap (v2.66): on a tablet the
 * dialog stops at [ResponsiveLayout.dialogMaxWidthDp] instead of
 * stretching across the screen, and on a phone it keeps a margin
 * so large-font text and buttons never touch the edges. Same
 * slots as Material's AlertDialog; behaviour is unchanged.
 */
@Composable
fun ResponsiveAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
) {
    val widthDp = LocalConfiguration.current.screenWidthDp
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        modifier = modifier
            .padding(horizontal = 16.dp)
            .widthIn(max = ResponsiveLayout.dialogMaxWidthDp(widthDp).dp),
        dismissButton = dismissButton,
        title = title,
        text = text,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    )
}
