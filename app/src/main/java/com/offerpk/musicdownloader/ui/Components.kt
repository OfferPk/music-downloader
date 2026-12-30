package com.offerpk.musicdownloader.ui

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.EffectiveAppLanguage
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.CustomArtwork
import com.offerpk.musicdownloader.data.ListeningLedgerPolicy
import com.offerpk.musicdownloader.data.ListeningLedgerStore
import com.offerpk.musicdownloader.data.ListeningTotals
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.effectiveArtworkPath
import com.offerpk.musicdownloader.search.SearchResult
import com.offerpk.musicdownloader.search.SearchResultStats
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object RowActionPolicy {
    fun removeInline(widthDp: Int): Boolean = widthDp >= 400
}

/**
 * Row text with the search match painted behind it
 * (v4.35). The string content is byte-for-byte the
 * stored title/artist — only a [SpanStyle] background
 * is added — so TalkBack reads exactly what it read
 * before. No query / no match in this field returns
 * the plain text untouched.
 */
private fun highlightedRowText(
    text: String,
    searchQuery: String,
    highlightColor: androidx.compose.ui.graphics.Color,
): AnnotatedString {
    if (searchQuery.isBlank() || text.isEmpty()) {
        return AnnotatedString(text)
    }
    val ranges = LibrarySearchText.highlightRanges(
        text, searchQuery,
    )
    if (ranges.isEmpty()) return AnnotatedString(text)
    return buildAnnotatedString {
        append(text)
        for (range in ranges) {
            addStyle(
                SpanStyle(background = highlightColor),
                range.start,
                range.endExclusive,
            )
        }
    }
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
    /**
     * Go-To-Artist from the Song Info sheet (v4.33): lands
     * on this artist's group inside the song's own section.
     * Null hides that button; the Info sheet itself is
     * always available from the row menu.
     */
    onGoToArtist: ((Song) -> Unit)? = null,
    /**
     * Active library search (v4.35): matched letters in
     * the title/artist are painted with a background.
     * Default empty keeps every other caller (queue,
     * radio, …) exactly as before. Paint only — the text
     * itself, and every TalkBack label, is unchanged.
     */
    searchQuery: String = "",
    /**
     * Queue move-to-next (v4.36): when set, the row menu
     * offers moving this already-queued row to play next
     * (a relocate, never a duplicate insert like
     * [onPlayNext]). Null hides it, so library rows are
     * untouched; [moveToNextEnabled] is false while the
     * row already is the next track.
     */
    onMoveToNext: (() -> Unit)? = null,
    moveToNextEnabled: Boolean = true,
    /**
     * Mixed-list identity (v4.50 Core 10): true only
     * when the shown list really mixes sections
     * (MixedSectionLabelPolicy). The row then wears
     * its section pill — unknown named unknown,
     * never Songs — and speaks the section in the
     * merged TalkBack label. Default false keeps
     * one-section rows exactly as before.
     */
    showSectionPill: Boolean = false,
    /**
     * Ledger plays + listened time (v4.55), set
     * only by the Smart Most / Recently lists. It
     * joins the meta line below the title — the
     * title keeps its own two lines, so at 360dp
     * the title is never cut for it. Null (every
     * other caller) keeps the row as before.
     */
    listeningMeta: String? = null,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var showMenu by remember { mutableStateOf(false) }
    var showSongInfo by remember { mutableStateOf(false) }
    // v4.35 match highlight, memoised per row text +
    // query + theme colour; ranges are capped/merged in
    // LibrarySearchText, so this stays cheap while
    // scrolling a long searched list.
    val highlightColor =
        MaterialTheme.colorScheme.secondaryContainer
    val highlightedTitle = remember(
        song.title, searchQuery, highlightColor,
    ) {
        highlightedRowText(song.title, searchQuery, highlightColor)
    }
    // v4.40: unknown artist reads in the app
    // language here too; stored value untouched.
    val unknownArtist =
        stringResource(R.string.library_unknown_artist)
    val shownUploader = displayArtist(
        song.uploader, unknownArtist,
    )
    val highlightedUploader = remember(
        shownUploader, searchQuery, highlightColor,
    ) {
        highlightedRowText(
            shownUploader, searchQuery, highlightColor,
        )
    }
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
    // Merged main-stop label (v4.41): title, artist,
    // meta, number and AI tag in one TalkBack stop;
    // heart/delete/remove/menu stay separate buttons.
    val metaText = listOfNotNull(
        // Ledger meta first (v4.55) so it survives
        // the meta line's ellipsis at 360dp.
        listeningMeta?.takeIf { it.isNotBlank() },
        song.durationSec.takeIf { it > 0 }
            ?.let { formatDuration(it) },
        song.album?.takeIf { it.isNotBlank() },
        song.qualityLabel,
    ).joinToString(" • ")
    val mergedMainLabel = RowMergedLabel.join(
        listOf(
            RowMergedLabel.userText(song.title),
            if (showSectionPill) {
                stringResource(
                    ContentCategory
                        .labelResOrUnknown(song.category),
                )
            } else {
                null
            },
            RowMergedLabel.userText(shownUploader),
            song.durationSec.takeIf { it > 0 }
                ?.let { formatDuration(it) },
            listeningMeta?.takeIf { it.isNotBlank() },
            RowMergedLabel.userText(song.album),
            song.qualityLabel,
            libraryNumber?.takeIf { it > 0 }?.let {
                stringResource(R.string.library_song_number, it)
            },
            if (isAiDownload) {
                stringResource(R.string.ai_download_tag)
            } else {
                null
            },
        ),
    )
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
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Main stop (v4.41): artwork + texts merged
        // into one TalkBack stop carrying the click;
        // the buttons after it stay separate stops.
        Row(
            modifier = Modifier
                .weight(1f)
                .then(
                    if (selectionMode) {
                        Modifier.toggleable(
                            value = isSelected,
                            role = Role.Checkbox,
                            onValueChange = { onTap() },
                        )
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
                .semantics(mergeDescendants = true) {
                    contentDescription = if (selectionMode) {
                        selectionLabel
                    } else {
                        mergedMainLabel
                    }
                    if (isCurrent) {
                        stateDescription = nowPlayingLabel
                    }
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
        if (selectionMode) {
            // Visual only (v3.99): the row is the one toggle.
            Checkbox(
                checked = isSelected,
                onCheckedChange = null,
                modifier = Modifier
                    .size(ResponsiveLayout.touchTargetDp(48).dp)
                    .clearAndSetSemantics {},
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
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 10.dp),
        ) {
            Text(
                text = highlightedTitle,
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
                        // v4.34: decoration only — TalkBack
                        // must not read the glyph aloud; the
                        // current-song state is spoken by the
                        // row's own state description.
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
                if (isAiDownload) {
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
                            ),
                    )
                }
                Text(
                    text = highlightedUploader,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (showSectionPill) {
                    // Section pill (v4.50 Core 10) on
                    // the meta line, so at 360dp the
                    // artist line keeps its room; the
                    // section is also spoken in the
                    // merged label above.
                    CategoryPill(song.category)
                }
                Text(
                    // v4.12: unknown duration is not "0:00".
                    text = metaText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
        }
        } // main stop ends; buttons below stay separate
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
        // v4.33: the menu always exists — Song Info (and
        // favourite / share / Audio FX) belong to every row,
        // including queue rows that hide delete.
        if (!selectionMode) {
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
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(
                                    R.string.song_info_menu,
                                ),
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.Info,
                                contentDescription = null,
                            )
                        },
                        onClick = {
                            showMenu = false
                            showSongInfo = true
                        },
                    )
                    if (onPlayNext != null) DropdownMenuItem(
                        text = { Text(stringResource(R.string.queue_play_next)) },
                        onClick = { showMenu = false; onPlayNext(song) },
                    )
                    if (onMoveToNext != null) DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(
                                    R.string.queue_move_to_next,
                                ),
                            )
                        },
                        enabled = moveToNextEnabled,
                        onClick = {
                            showMenu = false
                            onMoveToNext()
                        },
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
        if (showSongInfo) {
            SongInfoSheet(
                song = song,
                isAiDownload = isAiDownload,
                onGoToArtist = onGoToArtist?.let { go ->
                    { target: Song ->
                        showSongInfo = false
                        go(target)
                    }
                },
                onDismiss = { showSongInfo = false },
            )
        }
        HorizontalDivider(
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.12f),
            modifier = Modifier.padding(start = 74.dp, end = 12.dp),
        )
    }
}

/**
 * Pure Song Info decisions (v4.33): what may honestly be
 * shown. A value that is not really known is hidden, never
 * guessed — the download quality label is not a bitrate,
 * and a content:// reference is not a file path.
 */
internal object SongInfoPolicy {

    /** Go-To-Artist is possible only in a known section. */
    fun canGoToArtist(song: Song): Boolean =
        ContentCategory.parseStrict(song.category) != null &&
            LibraryBrowseLogic.keyOf(
                song, LibraryBrowseDimension.ARTIST,
            ).isNotEmpty()

    /** Why Go-To-Artist is off, for the reason line. */
    fun goToArtistBlockedByCategory(song: Song): Boolean =
        ContentCategory.parseStrict(song.category) == null

    /**
     * "Folder/name.mp3" for a real path; for content:// the
     * decoded file name only when the reference truly
     * carries one, else null (row hidden). The raw
     * reference itself is never presented as a path.
     */
    fun fileDisplay(filePath: String): String? {
        val path = filePath.trim()
        if (path.isEmpty()) return null
        if (path.startsWith("content://", ignoreCase = true)) {
            val decoded = percentDecode(
                path.substringAfterLast('/'),
            )
            val name = decoded.substringAfterLast('/')
                .substringAfterLast(':').trim()
            return name.takeIf {
                it.contains('.') &&
                    !it.substringBeforeLast('.')
                        .all { ch -> ch.isDigit() }
            }
        }
        val clean = path.removePrefix("file://")
            .substringBefore('?').trimEnd('/')
        val name = clean.substringAfterLast('/')
        if (name.isEmpty()) return null
        val folder = clean.substringBeforeLast('/', "")
            .substringAfterLast('/')
        return if (folder.isEmpty()) name else "$folder/$name"
    }

    /** Uppercase extension ("MP3"), null when there is none. */
    fun formatLabel(filePath: String): String? {
        val name = fileDisplay(filePath) ?: return null
        val ext = name.substringAfterLast('.', "")
            .trim().uppercase()
        return ext.takeIf {
            it.length in 2..5 && it.all { ch ->
                ch.isLetterOrDigit()
            }
        }
    }

    /** Probed bitrate in kbps; null when not really probed. */
    fun bitrateKbps(bitrateBps: Long?): Int? =
        bitrateBps?.takeIf { it > 0L }
            ?.let { ((it + 500L) / 1000L).toInt() }
            ?.takeIf { it > 0 }

    /** Probed sample rate in Hz; null when not probed. */
    fun sampleRateHz(sampleRate: Int?): Int? =
        sampleRate?.takeIf { it > 0 }

    /** Friendly codec name from a probed MIME type. */
    fun codecLabel(mimeType: String?): String? {
        val mime = mimeType?.trim()?.lowercase()
            ?.substringBefore(';')?.trim().orEmpty()
        if (mime.isEmpty()) return null
        return when (mime) {
            "audio/mpeg", "audio/mp3" -> "MP3"
            "audio/mp4a-latm", "audio/aac", "audio/x-m4a",
            "audio/mp4" -> "AAC"
            "audio/opus" -> "Opus"
            "audio/vorbis", "audio/ogg" -> "Vorbis"
            "audio/flac", "audio/x-flac" -> "FLAC"
            "audio/amr", "audio/amr-wb" -> "AMR"
            "audio/wav", "audio/x-wav", "audio/wave" -> "WAV"
            else -> mime.removePrefix("audio/")
                .takeIf { it.isNotEmpty() && '/' !in it }
                ?.uppercase()
        }
    }

    private fun percentDecode(text: String): String {
        if ('%' !in text) return text
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val hex = if (text[i] == '%' && i + 2 < text.length) {
                text.substring(i + 1, i + 3).toIntOrNull(16)
            } else {
                null
            }
            if (hex != null) {
                out.append(hex.toChar())
                i += 3
            } else {
                out.append(text[i])
                i++
            }
        }
        return out.toString()
    }
}

/** Real probe result; every field null when not measured. */
internal data class SongFileProbe(
    val sizeBytes: Long? = null,
    val bitrateBps: Long? = null,
    val codecMime: String? = null,
    val sampleRateHz: Int? = null,
)

/**
 * Probe the actual file (v4.33): size, bitrate, codec and
 * sample rate from the media itself, on IO. Any failure
 * leaves that field null and its row hidden — nothing is
 * inferred from the quality label or the file name.
 */
private fun probeSongFile(
    context: android.content.Context,
    filePath: String,
): SongFileProbe {
    val path = filePath.trim()
    val isContent = path.startsWith(
        "content://", ignoreCase = true,
    )
    val uri = if (isContent ||
        path.startsWith("file://", ignoreCase = true)
    ) {
        runCatching { Uri.parse(path) }.getOrNull()
    } else {
        null
    }
    var sizeBytes: Long? = null
    if (uri != null && isContent) {
        sizeBytes = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.SIZE),
                null, null, null,
            )?.use { cursor ->
                if (cursor.moveToFirst() &&
                    !cursor.isNull(0)
                ) {
                    cursor.getLong(0).takeIf { it > 0L }
                } else {
                    null
                }
            }
        }.getOrNull()
    } else {
        sizeBytes = runCatching {
            File(path.removePrefix("file://"))
                .takeIf { it.isFile }
                ?.length()?.takeIf { it > 0L }
        }.getOrNull()
    }
    var bitrateBps: Long? = null
    var codecMime: String? = null
    val retriever = MediaMetadataRetriever()
    try {
        if (uri != null) {
            retriever.setDataSource(context, uri)
        } else {
            retriever.setDataSource(path)
        }
        bitrateBps = retriever.extractMetadata(
            MediaMetadataRetriever.METADATA_KEY_BITRATE,
        )?.toLongOrNull()?.takeIf { it > 0L }
        codecMime = retriever.extractMetadata(
            MediaMetadataRetriever.METADATA_KEY_MIMETYPE,
        )?.takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        // Unreadable file: probed rows simply stay hidden.
    } finally {
        runCatching { retriever.release() }
    }
    var sampleRateHz: Int? = null
    val extractor = MediaExtractor()
    try {
        if (uri != null) {
            extractor.setDataSource(context, uri, null)
        } else {
            extractor.setDataSource(path)
        }
        for (index in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(index)
            val mime = format.getString(MediaFormat.KEY_MIME)
            if (mime?.startsWith("audio/") == true) {
                if (codecMime == null) codecMime = mime
                sampleRateHz = runCatching {
                    format.getInteger(
                        MediaFormat.KEY_SAMPLE_RATE,
                    )
                }.getOrNull()?.takeIf { it > 0 }
                break
            }
        }
    } catch (_: Exception) {
        // Same honesty rule: no sample rate, no row.
    } finally {
        runCatching { extractor.release() }
    }
    return SongFileProbe(
        sizeBytes = sizeBytes,
        bitrateBps = bitrateBps,
        codecMime = codecMime,
        sampleRateHz = sampleRateHz,
    )
}

/**
 * Song Info sheet (v4.33): the track's real details —
 * stored metadata, listening history and probed file
 * facts. Unknown values are hidden, the sheet scrolls,
 * and every row wraps at 360dp instead of cutting.
 * Go-To-Artist lands in the song's own section only;
 * an unknown category keeps the button disabled with
 * the reason shown.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongInfoSheet(
    song: Song,
    isAiDownload: Boolean = false,
    onGoToArtist: ((Song) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var probe by remember(song.id, song.filePath) {
        mutableStateOf<SongFileProbe?>(null)
    }
    LaunchedEffect(song.id, song.filePath) {
        probe = withContext(Dispatchers.IO) {
            probeSongFile(context, song.filePath)
        }
    }
    // This song's listening ledger totals (v4.55):
    // real recorded time only, this song in its own
    // section. Null while loading or on any failure
    // — the rows then simply stay hidden, exactly
    // like an unknown probed value.
    var ledgerTotals by remember(song.id) {
        mutableStateOf<ListeningTotals?>(null)
    }
    LaunchedEffect(song.id) {
        ledgerTotals = withContext(Dispatchers.IO) {
            runCatching {
                val records =
                    ListeningLedgerStore(context).records()
                ListeningLedgerPolicy.totals(
                    ListeningHistoryReportPolicy.forSong(
                        records,
                        song.id,
                        ContentCategory
                            .parseStrict(song.category),
                    ),
                )
            }.getOrNull()
        }
    }
    val dateFormat = remember {
        java.text.DateFormat.getDateInstance(
            java.text.DateFormat.MEDIUM,
            EffectiveAppLanguage.locale(),
        )
    }
    // Last played carries date AND time (v4.55).
    val dateTimeFormat = remember {
        java.text.DateFormat.getDateTimeInstance(
            java.text.DateFormat.MEDIUM,
            java.text.DateFormat.SHORT,
            EffectiveAppLanguage.locale(),
        )
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.song_info_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SongArtwork(
                    thumbnailPath = song.effectiveArtworkPath(),
                    modifier = Modifier.size(56.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = song.title,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    // v4.39: unknown artist shows localized,
                    // stored value unchanged.
                    run {
                        Text(
                            text = displayArtist(
                                song.uploader, stringResource(R.string.library_unknown_artist),
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                }
            }
            if (onGoToArtist != null) {
                val canGo = SongInfoPolicy.canGoToArtist(song)
                val goLabel = stringResource(
                    R.string.song_info_go_artist_a11y,
                    LibrarySearchText.bidiIsolate(song.uploader),
                    ContentCategory.parseStrict(song.category)
                        ?.let { stringResource(it.labelRes) }
                        ?: stringResource(
                            R.string.song_info_category_unknown,
                        ),
                )
                Button(
                    onClick = { onGoToArtist(song) },
                    enabled = canGo,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .semantics {
                            contentDescription = goLabel
                        },
                ) {
                    Icon(
                        imageVector = Icons.Filled.Person,
                        contentDescription = null,
                    )
                    Text(
                        text = stringResource(
                            R.string.song_info_go_artist,
                        ),
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
                if (!canGo) {
                    Text(
                        text = stringResource(
                            if (SongInfoPolicy
                                    .goToArtistBlockedByCategory(song)
                            ) {
                                R.string
                                    .song_info_go_artist_unknown_category
                            } else {
                                R.string.song_info_go_artist_no_artist
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
            }
            SongInfoRow(
                label = stringResource(
                    R.string.song_info_field_artist,
                ),
                value = song.uploader.takeIf { it.isNotBlank() },
            )
            SongInfoRow(
                label = stringResource(
                    R.string.song_info_field_album,
                ),
                value = song.album?.takeIf { it.isNotBlank() },
            )
            SongInfoRow(
                label = stringResource(
                    R.string.song_info_field_year,
                ),
                value = song.releaseYear
                    ?.takeIf { it > 0 }?.toString(),
            )
            SongInfoRow(
                label = stringResource(
                    R.string.song_info_field_genre,
                ),
                value = song.genre?.takeIf { it.isNotBlank() },
            )
            SongInfoRow(
                label = stringResource(
                    R.string.song_info_field_category,
                ),
                value = ContentCategory
                    .parseStrict(song.category)
                    ?.let { stringResource(it.labelRes) }
                    ?: stringResource(
                        R.string.song_info_category_unknown,
                    ),
            )
            if (isAiDownload || song.isAiDownload) {
                SongInfoRow(
                    label = stringResource(
                        R.string.song_info_field_source,
                    ),
                    value = stringResource(
                        R.string.ai_download_tag,
                    ),
                )
            }
            SongInfoRow(
                label = stringResource(
                    R.string.song_info_field_duration,
                ),
                value = song.durationSec.takeIf { it > 0L }
                    ?.let { formatDuration(it) },
            )
            SongInfoRow(
                label = stringResource(
                    R.string.song_info_field_play_count,
                ),
                value = song.playCount
                    .coerceAtLeast(0).toString(),
            )
            // Ledger rows (v4.55): each hidden while
            // its real recorded time is zero — the
            // same honesty rule as every row here.
            SongInfoRow(
                label = stringResource(
                    R.string.song_info_field_listened_total,
                ),
                value = ledgerTotals?.listenedMs
                    ?.takeIf { it > 0L }
                    ?.let { formatTotalDuration(it / 1000L) },
            )
            SongInfoRow(
                label = stringResource(
                    R.string.song_info_field_listened_app,
                ),
                value = ledgerTotals?.appMs
                    ?.takeIf { it > 0L }
                    ?.let { formatTotalDuration(it / 1000L) },
            )
            SongInfoRow(
                label = stringResource(
                    R.string.song_info_field_listened_car,
                ),
                value = ledgerTotals?.carMs
                    ?.takeIf { it > 0L }
                    ?.let { formatTotalDuration(it / 1000L) },
            )
            SongInfoRow(
                label = stringResource(
                    R.string.song_info_field_listened_unknown,
                ),
                value = ledgerTotals?.unknownMs
                    ?.takeIf { it > 0L }
                    ?.let { formatTotalDuration(it / 1000L) },
            )
            SongInfoRow(
                label = stringResource(
                    R.string.song_info_field_last_played,
                ),
                value = song.lastPlayedAt
                    ?.takeIf { it > 0L }
                    ?.let {
                        dateTimeFormat.format(java.util.Date(it))
                    },
            )
            SongInfoRow(
                label = stringResource(
                    R.string.song_info_field_date_added,
                ),
                value = song.dateAdded.takeIf { it > 0L }
                    ?.let { dateFormat.format(java.util.Date(it)) },
            )
            SongInfoRow(
                label = stringResource(
                    R.string.song_info_field_file,
                ),
                value = SongInfoPolicy.fileDisplay(song.filePath),
            )
            SongInfoRow(
                label = stringResource(
                    R.string.song_info_field_format,
                ),
                value = SongInfoPolicy.formatLabel(song.filePath),
            )
            SongInfoRow(
                label = stringResource(
                    R.string.song_info_field_file_size,
                ),
                value = probe?.sizeBytes
                    ?.let { formatFileSize(it) },
            )
            SongInfoRow(
                label = stringResource(
                    R.string.song_info_field_bitrate,
                ),
                value = SongInfoPolicy
                    .bitrateKbps(probe?.bitrateBps)
                    ?.let {
                        stringResource(
                            R.string.song_info_bitrate_value, it,
                        )
                    },
            )
            SongInfoRow(
                label = stringResource(
                    R.string.song_info_field_codec,
                ),
                value = SongInfoPolicy.codecLabel(probe?.codecMime),
            )
            SongInfoRow(
                label = stringResource(
                    R.string.song_info_field_sample_rate,
                ),
                value = SongInfoPolicy
                    .sampleRateHz(probe?.sampleRateHz)
                    ?.let {
                        stringResource(
                            R.string.song_info_sample_rate_value, it,
                        )
                    },
            )
            // The download badge under its own honest label —
            // it is never presented as the probed bitrate.
            SongInfoRow(
                label = stringResource(
                    R.string.song_info_field_quality,
                ),
                value = song.qualityLabel
                    ?.takeIf { it.isNotBlank() },
            )
        }
    }
}

/** One label/value pair; hidden when the value is unknown. */
@Composable
private fun SongInfoRow(label: String, value: String?) {
    if (value.isNullOrBlank()) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyLarge,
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
 * Category pill (v4.27, unknown truth v4.43): strict
 * parse only — a known section names itself, an unknown
 * stored value shows the unknown pill ("Section
 * unknown" / "حصہ معلوم نہیں") on the error container,
 * never a false Songs badge and never silently absent.
 * Non-clickable, so TalkBack reads a label, not a
 * broken button. One line with ellipsis keeps it inside
 * a 360dp row beside the AI badge.
 */
@Composable
fun CategoryPill(
    categoryName: String?,
    modifier: Modifier = Modifier,
) {
    val category = ContentCategory.parseStrict(categoryName)
    val label = stringResource(
        category?.labelRes ?: R.string.category_unknown,
    )
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = if (category == null) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer
        },
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .background(
                if (category == null) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.secondaryContainer
                },
                RoundedCornerShape(50),
            )
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .semantics { contentDescription = label },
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

/** What a finished mini-player swipe means (v4.35). */
internal enum class MiniPlayerSwipe { NEXT, PREVIOUS, NONE }

/**
 * Pure decisions behind the mini-player horizontal
 * swipe (v4.35): swipe the artwork/title area for
 * Next/Previous, reusing the very same callbacks the
 * buttons use, so the queue — and its one-category
 * isolation — is exactly the buttons' queue.
 *
 * Direction is decided by reading direction: in LTR a
 * left swipe is Next and a right swipe Previous; in
 * RTL (Urdu) it mirrors, right is Next and left is
 * Previous, the same way a pager turns. The bar's
 * layout itself stays MediaLtr (artwork left, controls
 * right, v4.24) — only the gesture mirrors, and the
 * labelled Next/Previous buttons stay where they are
 * for TalkBack and for anyone who does not swipe.
 *
 * A swipe must travel [THRESHOLD_DP] and stay
 * horizontal: once the vertical travel passes
 * 1/[DIRECTION_LOCK_RATIO] of the horizontal, the
 * gesture is a scroll/diagonal and means nothing, so
 * a tap or a page scroll starting on the bar can
 * never skip a track by accident.
 */
internal object MiniPlayerSwipePolicy {

    /** Travel needed before a swipe counts, in dp. */
    const val THRESHOLD_DP: Float = 56f

    /** Horizontal must beat vertical by this factor. */
    const val DIRECTION_LOCK_RATIO: Float = 1.5f

    fun decide(
        totalDxPx: Float,
        totalDyPx: Float,
        thresholdPx: Float,
        isRtl: Boolean,
        hasNext: Boolean,
        hasPrevious: Boolean,
    ): MiniPlayerSwipe {
        val absDx = kotlin.math.abs(totalDxPx)
        if (absDx < thresholdPx) return MiniPlayerSwipe.NONE
        if (absDx <
            kotlin.math.abs(totalDyPx) * DIRECTION_LOCK_RATIO
        ) {
            return MiniPlayerSwipe.NONE
        }
        // Reading-direction space: negative is "forward"
        // (left in LTR, right in RTL).
        val forward = if (isRtl) totalDxPx > 0f else totalDxPx < 0f
        return when {
            forward && hasNext -> MiniPlayerSwipe.NEXT
            !forward && hasPrevious -> MiniPlayerSwipe.PREVIOUS
            else -> MiniPlayerSwipe.NONE
        }
    }
}

/**
 * Mini-player progress truth (v4.38): a known duration
 * gives a clamped fraction; an unknown duration (0 or
 * negative — a stream that has not reported its length)
 * or a negative position gives null, and the bar hides
 * instead of sitting at a fake 0%. Pure, so the rule is
 * unit-tested without a player.
 */
internal object MiniProgressPolicy {
    fun fraction(positionMs: Long, durationMs: Long): Float? {
        if (durationMs <= 0L || positionMs < 0L) return null
        return (positionMs.toFloat() / durationMs)
            .coerceIn(0f, 1f)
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
    // Sleep countdown pill (v4.34), display-only: it lives
    // inside the title column, so the 48dp controls never
    // shrink at 360dp; the title/uploader ellipsize instead.
    sleepRemainingMs: Long? = null,
    sleepEndOfTrack: Boolean = false,
    // v4.40: finish-track truth on the pill.
    sleepFinishTrack: Boolean = false,
    /**
     * Buffering truth (v4.36): the play button shows a
     * spinner and a TalkBack buffering state, and a tap
     * still pauses — buffering never eats the pause.
     */
    isBuffering: Boolean = false,
    /**
     * Transport truth (v4.36), from
     * TransportAvailabilityPolicy: a Next/Previous that
     * can do nothing reads disabled (alpha + semantics)
     * instead of looking live, and the swipe obeys the
     * same answers. Defaults keep older callers live.
     */
    hasNext: Boolean = true,
    /** Previous does something: go back or restart. */
    previousEnabled: Boolean = true,
    /** Previous tap restarts this track (v4.36). */
    previousRestarts: Boolean = false,
    /**
     * AI tag (v4.36): same AiTagPolicy answer the Library
     * and Now Playing show, so an AI song is marked here
     * too. Default false keeps older callers untouched.
     */
    isAiDownload: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        // v4.24: mini progress fills left-to-right in Urdu RTL.
        // v4.38: the track is outlineVariant so the unfilled
        // part is actually visible against the surfaceVariant
        // ground (it used to be the same colour and vanished),
        // and an unknown duration hides the bar — a same-height
        // spacer keeps the layout from jumping when the length
        // arrives. Still decorative for TalkBack (v4.22).
        val miniFraction = MiniProgressPolicy.fraction(
            positionMs, durationMs,
        )
        if (miniFraction != null) {
            MediaLtr {
                LinearProgressIndicator(
                    progress = { miniFraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clearAndSetSemantics {},
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme
                        .outlineVariant,
                )
            }
        } else {
            Spacer(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp),
            )
        }
        val openLabel = stringResource(R.string.mini_player_open, LibrarySearchText.bidiIsolate(song.title))
        // One merged TalkBack stop for the main area
        // (v4.42): title, artist, section (unknown named
        // unknown, never Songs), AI tag and sleep state
        // in a single name; transport buttons stay their
        // own stops outside this area.
        val miniArtist = displayArtist(
            song.uploader,
            stringResource(R.string.library_unknown_artist),
        )
        val miniCategoryLabel = stringResource(
            ContentCategory.labelResOrUnknown(song.category),
        )
        val miniAiLabel = if (isAiDownload) {
            stringResource(R.string.ai_download_tag)
        } else {
            null
        }
        // Sleep label truth (v4.50 Enh2): the
        // end-of-track watcher publishes remaining
        // time for the fade, but its label names the
        // mode, never a countdown.
        val miniSleepKind = SleepLabelPolicy.kind(
            endOfTrack = sleepEndOfTrack,
            remainingMs = sleepRemainingMs,
            finishTrack = sleepFinishTrack,
        )
        val miniSleepLabel = when (miniSleepKind) {
            SleepLabelPolicy.Kind.END_OF_TRACK ->
                stringResource(
                    R.string.v450c_sleep_end_of_track_label,
                )
            SleepLabelPolicy.Kind.COMBINED ->
                stringResource(
                    R.string.sleep_combined_label,
                    formatDurationMillis(
                        sleepRemainingMs ?: 0L,
                    ),
                )
            SleepLabelPolicy.Kind.DURATION ->
                stringResource(
                    R.string.sleep_in,
                    formatDurationMillis(
                        sleepRemainingMs ?: 0L,
                    ),
                )
            SleepLabelPolicy.Kind.NONE -> null
        }
        val miniMergedLabel = listOfNotNull(
            openLabel,
            miniArtist,
            miniCategoryLabel,
            miniAiLabel,
            miniSleepLabel,
        ).joinToString(", ")
        // Swipe direction follows the app's reading
        // direction (v4.35), read here before MediaLtr
        // forces the bar's layout LTR below.
        val isRtl = LocalLayoutDirection.current ==
            LayoutDirection.Rtl
        val swipeThresholdPx = with(LocalDensity.current) {
            MiniPlayerSwipePolicy.THRESHOLD_DP.dp.toPx()
        }
        val latestNext by rememberUpdatedState(onNext)
        val latestPrevious by rememberUpdatedState(onPrevious)
        val latestHasNext by rememberUpdatedState(hasNext)
        val latestHasPrevious by
            rememberUpdatedState(previousEnabled)
        // v4.24: artwork left, Next then Play right; labels unchanged.
        MediaLtr {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Artwork + title are the tap/swipe area
            // (v4.35): tap opens Now Playing as before, a
            // horizontal swipe skips through the same
            // onNext/onPrevious the buttons call. The
            // buttons themselves sit outside this area,
            // so a swipe can never land on Play/Next/
            // Previous and TalkBack keeps its labelled
            // buttons exactly as they were.
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = openLabel,
                        onClick = onTap,
                    )
                    .pointerInput(isRtl, swipeThresholdPx) {
                        var totalDx = 0f
                        var totalDy = 0f
                        detectHorizontalDragGestures(
                            onDragStart = {
                                totalDx = 0f
                                totalDy = 0f
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                totalDx += dragAmount
                                totalDy +=
                                    change.positionChange().y
                                change.consume()
                            },
                            onDragEnd = {
                                when (
                                    MiniPlayerSwipePolicy.decide(
                                        totalDxPx = totalDx,
                                        totalDyPx = totalDy,
                                        thresholdPx =
                                            swipeThresholdPx,
                                        isRtl = isRtl,
                                        // v4.36: the swipe
                                        // obeys the same
                                        // transport truth
                                        // as the buttons.
                                        hasNext = latestHasNext &&
                                            latestNext != null,
                                        hasPrevious =
                                            latestHasPrevious &&
                                                latestPrevious !=
                                                null,
                                    )
                                ) {
                                    MiniPlayerSwipe.NEXT ->
                                        latestNext?.invoke()
                                    MiniPlayerSwipe.PREVIOUS ->
                                        latestPrevious?.invoke()
                                    MiniPlayerSwipe.NONE -> Unit
                                }
                                totalDx = 0f
                                totalDy = 0f
                            },
                            onDragCancel = {
                                totalDx = 0f
                                totalDy = 0f
                            },
                        )
                    }
                    .semantics(mergeDescendants = true) {
                        contentDescription = miniMergedLabel
                    },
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
                // 360dp hardening (v4.37): below 400dp the
                // category/AI pills get their own line under
                // the title/uploader instead of squeezing
                // the uploader to nothing. The pills stay
                // visible either way; controls never shrink.
                val narrowMini =
                    LocalConfiguration.current.screenWidthDp < 400
                @Composable
                fun CategoryAiPills() {
                    CategoryPill(song.category)
                    if (isAiDownload) {
                        // Spoken in the merged main-area
                        // label (v4.42), not its own stop.
                        Text(
                            text = stringResource(
                                R.string.ai_badge,
                            ),
                            style = MaterialTheme.typography
                                .labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme
                                .onSecondaryContainer,
                            maxLines = 1,
                            modifier = Modifier
                                .background(
                                    color = MaterialTheme
                                        .colorScheme
                                        .secondaryContainer,
                                    shape =
                                    RoundedCornerShape(50),
                                )
                                .padding(
                                    horizontal = 7.dp,
                                    vertical = 1.dp,
                                ),
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement =
                    Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = displayArtist(
                            song.uploader, stringResource(R.string.library_unknown_artist),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(
                            1f, fill = false,
                        ),
                    )
                    if (!narrowMini) CategoryAiPills()
                }
                if (narrowMini) {
                    Row(
                        verticalAlignment =
                            Alignment.CenterVertically,
                        horizontalArrangement =
                            Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(top = 2.dp),
                    ) {
                        CategoryAiPills()
                    }
                }
                // Sleep pill (v4.34): Bedtime + mm:ss while a
                // timer is armed, end-of-track wording while
                // that mode waits for the track length.
                // Display-only — no click of its own; TalkBack
                // reuses the sleep_in wording.
                if (sleepRemainingMs != null || sleepEndOfTrack) {
                    // Spoken inside the merged main-area
                    // label above (v4.42), not a separate
                    // TalkBack stop.
                    Row(
                        verticalAlignment =
                            Alignment.CenterVertically,
                        horizontalArrangement =
                            Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .background(
                                MaterialTheme.colorScheme
                                    .secondaryContainer,
                                RoundedCornerShape(50),
                            )
                            .padding(
                                horizontal = 8.dp, vertical = 2.dp,
                            ),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Bedtime,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme
                                .onSecondaryContainer,
                        )
                        Text(
                            text = when (miniSleepKind) {
                                SleepLabelPolicy.Kind
                                    .END_OF_TRACK ->
                                    stringResource(
                                        R.string
                                            .v450c_sleep_end_of_track_label,
                                    )
                                SleepLabelPolicy.Kind
                                    .COMBINED ->
                                    SleepTimerPolicy
                                        .formatMmSs(
                                            sleepRemainingMs
                                                ?: 0L,
                                        ) + " · " +
                                        stringResource(
                                            R.string
                                                .sleep_finish_track_short,
                                        )
                                else ->
                                    SleepTimerPolicy
                                        .formatMmSs(
                                            sleepRemainingMs
                                                ?: 0L,
                                        )
                            },
                            style = MaterialTheme.typography
                                .labelSmall,
                            color = MaterialTheme.colorScheme
                                .onSecondaryContainer,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            }
            // v4.32 Previous beside Next; title
            // ellipsizes, controls keep 48dp at 360dp.
            // Outside the swipe area (v4.35) on purpose.
            if (onPrevious != null) {
                val previousState = stringResource(
                    when {
                        !previousEnabled ->
                            R.string.playback_no_previous
                        previousRestarts ->
                            R.string
                                .playback_previous_restart
                        else -> R.string.content_previous
                    },
                )
                IconButton(
                    onClick = onPrevious,
                    enabled = previousEnabled,
                    modifier = Modifier
                        .size(48.dp)
                        .semantics {
                            stateDescription = previousState
                        },
                ) {
                    Icon(
                        imageVector = Icons.Filled.SkipPrevious,
                        contentDescription = stringResource(
                            R.string.content_previous,
                        ),
                        tint = MaterialTheme.colorScheme
                            .onSurface.copy(
                                alpha = if (previousEnabled) {
                                    1f
                                } else {
                                    0.38f
                                },
                            ),
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
            if (onNext != null) {
                val nextState = stringResource(
                    if (hasNext) {
                        R.string.content_next
                    } else {
                        R.string.playback_no_next
                    },
                )
                IconButton(
                    onClick = onNext,
                    enabled = hasNext,
                    modifier = Modifier
                        .size(48.dp)
                        .semantics {
                            stateDescription = nextState
                        },
                ) {
                    Icon(
                        imageVector = Icons.Filled.SkipNext,
                        contentDescription = stringResource(
                            R.string.content_next,
                        ),
                        tint = MaterialTheme.colorScheme
                            .onSurface.copy(
                                alpha = if (hasNext) {
                                    1f
                                } else {
                                    0.38f
                                },
                            ),
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
            // Buffering (v4.36): spinner inside the same
            // button, TalkBack state says buffering, and
            // the tap still pauses — never a dead spinner.
            val bufferingLabel = stringResource(
                R.string.playback_buffering,
            )
            // Resume-label truth (v4.49 Enh5): paused
            // under one second is Play, at or past it
            // Resume — the same policy Preview/Podcast
            // already read.
            val playPauseLabel = stringResource(
                when (
                    PlaybackLabelPolicy.playPauseLabel(
                        isPlaying, positionMs,
                    )
                ) {
                    PlayPauseLabelKind.PAUSE ->
                        R.string.content_pause
                    PlayPauseLabelKind.RESUME ->
                        R.string.content_resume
                    PlayPauseLabelKind.PLAY ->
                        R.string.content_play
                },
            )
            FilledIconButton(
                onClick = onTogglePlayPause,
                modifier = Modifier
                    .size(48.dp)
                    .semantics {
                        // Action name survives buffering
                        // (v4.42): Pause/Resume is the
                        // name, buffering only the state.
                        contentDescription = playPauseLabel
                        if (isBuffering) {
                            stateDescription = bufferingLabel
                        }
                    },
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
                if (isBuffering) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        color = MaterialTheme.colorScheme
                            .onPrimary,
                        strokeWidth = 2.5.dp,
                    )
                } else {
                    Icon(
                        imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(28.dp),
                    )
                }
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
    // Trending rows prove the song is loved: "artist • 350M views • 3:15".
    // Unknown view counts omit the segment entirely (never "0 views").
    val viewsText = if (showViews) {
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
    val counts = if (showStats) {
        buildList {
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
    } else {
        emptyList()
    }
    val uploadText = if (showStats) {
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
                .getDateInstance(
                    java.text.DateFormat.MEDIUM,
                    EffectiveAppLanguage.locale(),
                )
                .format(java.util.Date(uploadedMs))
            "$ageText • $dateText"
        }
    } else {
        null
    }
    // Merged main-stop label (v4.41): title, artist,
    // duration, stats, badges and downloaded state in
    // one TalkBack stop; preview/download buttons and
    // their loading live regions stay separate.
    val mergedMainLabel = RowMergedLabel.join(
        listOf(
            RowMergedLabel.userText(result.title),
            RowMergedLabel.userText(result.artist),
            viewsText,
            result.durationSec.takeIf { it > 0 }
                ?.let { formatDuration(it) },
            counts.joinToString(" • ")
                .takeIf { it.isNotEmpty() },
            uploadText,
        ) + badges.map { RowMergedLabel.userText(it) } +
            listOf(
                if (isDownloaded) {
                    stringResource(R.string.search_downloaded)
                } else {
                    null
                },
            ),
    )
    Column(modifier = modifier.fillMaxWidth()) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clickable(
                    role = Role.Button,
                    onClickLabel = searchRowLabel,
                    onClick = onTap,
                )
                .semantics(mergeDescendants = true) {
                    contentDescription = mergedMainLabel
                },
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
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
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
            uploadText?.let { text ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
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
        } // main stop ends; buttons below stay separate
        if (isDownloaded) {
            Icon(
                imageVector = Icons.Filled.CheckCircle,
                // Spoken inside the merged main label.
                contentDescription = null,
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
    style: androidx.compose.ui.text.TextStyle? = null,
) {
    Text(
        text = text,
        style = style ?: MaterialTheme.typography.bodyMedium,
        color = if (assertive) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        // Empty host collapses to 1dp (v4.42, the Search
        // pattern) while the live-region semantics node
        // stays composed, so TalkBack still hears the
        // change and the layout does not jump.
        modifier = (
            if (text.isEmpty()) {
                Modifier.heightIn(max = 1.dp).then(modifier)
            } else {
                modifier
            }
            ).semantics {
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
