package com.offerpk.musicdownloader.ui

import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.EffectiveAppLanguage
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.offerpk.musicdownloader.data.LrcParser
import com.offerpk.musicdownloader.data.LyricsAlternateKind
import com.offerpk.musicdownloader.data.LyricsAlternateLanguage
import com.offerpk.musicdownloader.data.LyricsAlternateRejection
import com.offerpk.musicdownloader.data.LyricsTranslation
import com.offerpk.musicdownloader.data.LyricsDisplay
import com.offerpk.musicdownloader.data.LyricsDisplayPolicy
import com.offerpk.musicdownloader.data.LyricsOffset
import com.offerpk.musicdownloader.data.LyricsRepository
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.TrackLyrics
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * v4.39: buttons keep a 48dp floor and grow with a
 * large font instead of clipping their label.
 */
private val lyricsButtonModifier = Modifier.heightIn(min = 48.dp)

/**
 * Pure decisions behind the lyrics TalkBack
 * announcements (v4.35): opt-in, default off. When on,
 * each synced line is announced politely as it becomes
 * active — a live region only, never a focus move or
 * trap, so TalkBack focus stays wherever the user put
 * it and every control keeps working as before.
 *
 * Only a playing track announces (a paused seek is
 * silent until play), the same line never announces
 * twice in a row, and a blank/instrumental line says
 * nothing. [lastAnnouncedIndex] -2 means nothing has
 * announced yet for this song, so the line already
 * active when the sheet opens is announced once.
 */
internal object LyricsTalkBackPolicy {

    /** Sentinel: nothing announced yet for this song. */
    const val NOTHING_ANNOUNCED: Int = -2

    fun announcement(
        enabled: Boolean,
        isPlaying: Boolean,
        activeIndex: Int,
        lastAnnouncedIndex: Int,
        lineText: String?,
    ): String? {
        if (!enabled || !isPlaying) return null
        if (activeIndex < 0) return null
        if (activeIndex == lastAnnouncedIndex) return null
        val text = lineText?.trim().orEmpty()
        return text.takeIf { it.isNotBlank() }
    }
}

/**
 * Synced/plain lyrics sheet. Cached in Room, so after one fetch it
 * works 100% offline. Tap a synced line to seek there; in tap-to-sync
 * mode, tap the line being sung now to save this song's timing
 * profile. A song without its own profile follows the all-songs
 * default offset. Unsynced lyrics fall back to plain text with no
 * timing controls (see [LyricsDisplayPolicy]).
 *
 * Translation/transliteration (v2.83): the user's own pasted alternate
 * text, in their chosen language (English / Roman Urdu), cached
 * offline in the same row and shown under each original line. The
 * app never invents a translation and the original is never changed;
 * an alternate whose checksum no longer matches the original is
 * stripped with a note, not shown against the wrong words.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LyricsSheet(
    song: Song,
    positionMs: Long,
    repository: LyricsRepository,
    settings: SettingsStore,
    isPlaying: Boolean = false,
    playbackSpeed: Float = 1f,
    onSeek: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var lyrics by remember(song.id) { mutableStateOf<TrackLyrics?>(null) }
    var loading by remember(song.id) { mutableStateOf(true) }
    var fontSize by rememberSaveable {
        mutableStateOf(settings.lyricsFontSizeSp)
    }
    var showPaste by rememberSaveable(song.id) { mutableStateOf(false) }
    var pasteText by rememberSaveable(song.id) { mutableStateOf("") }
    var globalOffsetMs by remember(song.id) {
        mutableLongStateOf(settings.lyricsGlobalOffsetMs)
    }
    var syncMode by remember(song.id) { mutableStateOf(false) }
    var syncSavedOffsetMs by remember(song.id) {
        mutableStateOf<Long?>(null)
    }
    var showAlternateDialog by rememberSaveable(song.id) { mutableStateOf(false) }
    var alternateText by rememberSaveable(song.id) { mutableStateOf("") }
    var alternateKindName by rememberSaveable(song.id) {
        mutableStateOf(LyricsAlternateKind.TRANSLATION.name)
    }
    val alternateKind: LyricsAlternateKind = runCatching {
        LyricsAlternateKind.valueOf(alternateKindName)
    }.getOrDefault(LyricsAlternateKind.TRANSLATION)
    var alternateLanguageName by rememberSaveable(song.id) {
        mutableStateOf(
            (settings.lyricsAlternateLanguageTag?.let {
                LyricsAlternateLanguage.fromTag(it)
            } ?: LyricsAlternateLanguage.defaultForUiLanguage(
                EffectiveAppLanguage.locale().language,
            )).name,
        )
    }
    val alternateLanguage: LyricsAlternateLanguage =
        runCatching {
            LyricsAlternateLanguage.valueOf(alternateLanguageName)
        }.getOrDefault(
            LyricsAlternateLanguage.defaultForUiLanguage(
                EffectiveAppLanguage.locale().language,
            ),
        )
    var alternateVisible by rememberSaveable(song.id) {
        mutableStateOf(settings.lyricsAlternateVisible)
    }
    var alternateError by remember(song.id) {
        mutableStateOf<LyricsAlternateRejection?>(null)
    }
    var staleAlternateRemoved by remember(song.id) { mutableStateOf(false) }
    // TalkBack line announcements (v4.35): opt-in,
    // default off, remembered across songs.
    var talkBackAnnounce by rememberSaveable {
        mutableStateOf(settings.lyricsTalkBackAnnounce)
    }

    // The player reports position twice a second; between reports the
    // highlight is projected at the current speed so a speed change
    // never makes the active line lag or jump. The offset itself is
    // media-time and is not scaled by speed.
    var displayPositionMs by remember(song.id) {
        mutableLongStateOf(positionMs)
    }
    var anchorPositionMs by remember(song.id) {
        mutableLongStateOf(positionMs)
    }
    var anchorElapsedMs by remember(song.id) {
        mutableLongStateOf(SystemClock.elapsedRealtime())
    }
    LaunchedEffect(positionMs) {
        anchorPositionMs = positionMs
        anchorElapsedMs = SystemClock.elapsedRealtime()
        displayPositionMs = positionMs
    }
    LaunchedEffect(isPlaying, playbackSpeed) {
        // Re-anchor at what is on screen: changing speed must not
        // send the highlight back to the last polled position.
        anchorPositionMs = displayPositionMs
        anchorElapsedMs = SystemClock.elapsedRealtime()
        if (!isPlaying) return@LaunchedEffect
        while (true) {
            delay(100L)
            displayPositionMs = LyricsOffset.projectedPosition(
                anchorPositionMs,
                SystemClock.elapsedRealtime() - anchorElapsedMs,
                playbackSpeed,
            )
        }
    }

    LaunchedEffect(song.id) {
        lyrics = repository.cached(song.id)
        if (lyrics == null) lyrics = repository.fetchAndCache(song)
        // Stale alternate: the original changed since the translation
        // was pasted, so strip it (original untouched) and say so,
        // instead of showing it against words it does not belong to.
        val loaded = lyrics
        if (loaded != null && loaded.alternate() != null &&
            loaded.currentAlternate() == null
        ) {
            val stripped = loaded.stripStaleAlternate()
            lyrics = stripped
            staleAlternateRemoved = true
            repository.save(stripped, clearAlternate = true)
        }
        loading = false
    }

    fun saveSongProfile(offsetMs: Long) {
        val current = lyrics ?: return
        val updated = current.copy(
            offsetMs = LyricsOffset.clamp(offsetMs),
            hasOffsetProfile = true,
        )
        lyrics = updated
        scope.launch { repository.save(updated) }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            // v4.40: whole sheet scrolls — short
            // screens / large fonts no longer clip
            // the controls below the lyrics.
            modifier = Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(R.string.lyrics_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(stringResource(R.string.lyrics_size_small) to 14, stringResource(R.string.lyrics_size_medium) to 16, stringResource(R.string.lyrics_size_large) to 20, stringResource(R.string.lyrics_size_xlarge) to 24)
                    .forEach { (label, size) ->
                        FilterChip(
                            modifier = lyricsButtonModifier,
                            selected = fontSize == size,
                            onClick = {
                                fontSize = size
                                // v4.30: remembered next time.
                                settings.lyricsFontSizeSp = size
                            },
                            label = { Text(label) },
                        )
                    }
                TextButton(modifier = lyricsButtonModifier, onClick = {
                    loading = true
                    scope.launch {
                        lyrics = repository.fetchAndCache(song)
                        loading = false
                    }
                }) { Text(stringResource(R.string.lyrics_refresh)) }
                TextButton(modifier = lyricsButtonModifier, onClick = {
                    pasteText = lyrics?.plainLyrics ?: lyrics?.syncedLrc ?: ""
                    showPaste = true
                }) { Text(stringResource(R.string.lyrics_paste_edit)) }
                // TalkBack announcements opt-in (v4.35),
                // default off.
                FilterChip(
                    modifier = lyricsButtonModifier,
                    selected = talkBackAnnounce,
                    onClick = {
                        talkBackAnnounce = !talkBackAnnounce
                        settings.lyricsTalkBackAnnounce =
                            talkBackAnnounce
                    },
                    label = {
                        Text(
                            stringResource(
                                R.string.lyrics_talkback_label,
                            ),
                        )
                    },
                )
            }
            if (talkBackAnnounce) {
                Text(
                    stringResource(R.string.lyrics_talkback_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            }

            if (lyrics?.isCustom == true) {
                Text(
                    stringResource(R.string.lyrics_custom_saved),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            val current = lyrics
            val display = remember(current?.syncedLrc, current?.plainLyrics) {
                if (current == null) {
                    LyricsDisplay.NONE
                } else {
                    LyricsDisplayPolicy.decide(
                        current.syncedLrc, current.plainLyrics,
                    )
                }
            }
            val alternate = current?.currentAlternate()
            if (!loading && current != null &&
                display != LyricsDisplay.NONE
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (alternate != null) {
                        FilterChip(
                            modifier = lyricsButtonModifier,
                            selected = alternateVisible,
                            onClick = {
                                alternateVisible = !alternateVisible
                                settings.lyricsAlternateVisible =
                                    alternateVisible
                            },
                            label = {
                                Text(
                                    stringResource(
                                        R.string.lyrics_alternate_show,
                                    ),
                                )
                            },
                        )
                    }
                    TextButton(modifier = lyricsButtonModifier, onClick = {
                        alternateText = alternate?.text ?: ""
                        alternateKindName = (alternate?.kind
                            ?: LyricsAlternateKind.TRANSLATION).name
                        alternateLanguageName = (alternate?.language
                            ?: alternateLanguage).name
                        alternateError = null
                        showAlternateDialog = true
                    }) {
                        Text(
                            stringResource(
                                if (alternate != null) {
                                    R.string.lyrics_alternate_edit
                                } else {
                                    R.string.lyrics_alternate_add
                                },
                            ),
                        )
                    }
                }
                if (alternate != null) {
                    Text(
                        stringResource(
                            R.string.lyrics_alternate_saved_note,
                            stringResource(
                                if (alternate.kind ==
                                    LyricsAlternateKind.TRANSLITERATION
                                ) {
                                    R.string
                                        .lyrics_alternate_kind_transliteration
                                } else {
                                    R.string
                                        .lyrics_alternate_kind_translation
                                },
                            ),
                            stringResource(
                                when (alternate.language) {
                                    LyricsAlternateLanguage.ROMAN_URDU ->
                                        R.string
                                            .lyrics_alternate_language_roman_urdu
                                    LyricsAlternateLanguage.URDU_SCRIPT ->
                                        R.string
                                            .lyrics_alternate_language_urdu_script
                                    LyricsAlternateLanguage.ENGLISH ->
                                        R.string
                                            .lyrics_alternate_language_english
                                },
                            ),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (staleAlternateRemoved) {
                    Text(
                        stringResource(R.string.lyrics_alternate_stale_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            when {
                loading -> Text(stringResource(R.string.lyrics_looking))
                current != null && display == LyricsDisplay.SYNCED -> {
                    val lines = remember(current.syncedLrc) {
                        LrcParser.parse(current.syncedLrc.orEmpty())
                    }
                    val offsetMs = LyricsOffset.resolve(
                        current.hasOffsetProfile,
                        current.offsetMs,
                        globalOffsetMs,
                    )
                    val active = LrcParser.activeIndex(
                        lines,
                        LyricsOffset.effectivePosition(
                            displayPositionMs, offsetMs,
                        ),
                    )
                    val listState = rememberLazyListState()
                    var followPaused by rememberSaveable(song.id) {
                        mutableStateOf(false)
                    }
                    var autoScrolling by remember(song.id) {
                        mutableStateOf(false)
                    }
                    LaunchedEffect(listState.isScrollInProgress) {
                        if (listState.isScrollInProgress &&
                            !autoScrolling
                        ) {
                            followPaused = true
                        }
                    }
                    LaunchedEffect(active, followPaused) {
                        if (active >= 0 && !syncMode &&
                            !followPaused
                        ) {
                            autoScrolling = true
                            try {
                                listState.animateScrollToItem(
                                    maxOf(0, active - 2),
                                )
                            } finally {
                                autoScrolling = false
                            }
                        }
                    }
                    // TalkBack announcements (v4.35): a
                    // polite live region speaks each line
                    // as it becomes active. Focus is never
                    // moved or trapped — this node is not
                    // focusable, it only announces. Tap-
                    // to-sync suppresses it (the user is
                    // listening for the line themselves).
                    var lastAnnouncedIndex by remember(song.id) {
                        mutableStateOf(
                            LyricsTalkBackPolicy.NOTHING_ANNOUNCED,
                        )
                    }
                    var announcedLine by remember(song.id) {
                        mutableStateOf("")
                    }
                    LaunchedEffect(
                        active,
                        talkBackAnnounce,
                        isPlaying,
                        syncMode,
                    ) {
                        if (!talkBackAnnounce) {
                            lastAnnouncedIndex =
                                LyricsTalkBackPolicy
                                    .NOTHING_ANNOUNCED
                            announcedLine = ""
                            return@LaunchedEffect
                        }
                        val toAnnounce =
                            LyricsTalkBackPolicy.announcement(
                                enabled = !syncMode,
                                isPlaying = isPlaying,
                                activeIndex = active,
                                lastAnnouncedIndex =
                                    lastAnnouncedIndex,
                                lineText =
                                    lines.getOrNull(active)?.text,
                            )
                        if (toAnnounce != null) {
                            // A repeated chorus line has the
                            // same words as the last one; an
                            // invisible marker on alternate
                            // lines makes the live region
                            // change so TalkBack speaks it
                            // again. It is never pronounced.
                            announcedLine = if (active % 2 == 0) {
                                toAnnounce
                            } else {
                                toAnnounce + "\u200B"
                            }
                            lastAnnouncedIndex = active
                        }
                    }
                    if (talkBackAnnounce &&
                        announcedLine.isNotBlank()
                    ) {
                        Text(
                            text = announcedLine,
                            modifier = Modifier
                                .size(1.dp)
                                .alpha(0f)
                                .semantics {
                                    liveRegion =
                                        LiveRegionMode.Polite
                                    contentDescription =
                                        announcedLine
                                },
                        )
                    }
                    if (followPaused) {
                        FilterChip(
                            modifier = lyricsButtonModifier,
                            selected = false,
                            onClick = { followPaused = false },
                            label = {
                                Text(
                                    stringResource(
                                        R.string.lyrics_follow,
                                    ),
                                )
                            },
                        )
                    }
                    // This song's profile (or the default it follows).
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.padding(top = 12.dp)) {
                            Text(
                                stringResource(
                                    R.string.lyrics_timing_song,
                                    formatOffset(offsetMs),
                                ),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                stringResource(
                                    if (current.hasOffsetProfile) {
                                        R.string.lyrics_timing_using_song
                                    } else {
                                        R.string.lyrics_timing_using_default
                                    },
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                            )
                        }
                        val songEarlierDesc = stringResource(
                            R.string.lyrics_song_earlier_desc,
                        )
                        TextButton(
                            onClick = {
                                saveSongProfile(
                                    LyricsOffset.adjust(offsetMs, 1),
                                )
                            },
                            modifier = lyricsButtonModifier.semantics {
                                contentDescription = songEarlierDesc
                            },
                        ) { Text(stringResource(R.string.lyrics_timing_earlier)) }
                        val songLaterDesc = stringResource(
                            R.string.lyrics_song_later_desc,
                        )
                        TextButton(
                            onClick = {
                                saveSongProfile(
                                    LyricsOffset.adjust(offsetMs, -1),
                                )
                            },
                            modifier = lyricsButtonModifier.semantics {
                                contentDescription = songLaterDesc
                            },
                        ) { Text(stringResource(R.string.lyrics_timing_later)) }
                        if (current.hasOffsetProfile) {
                            val songResetDesc = stringResource(
                                R.string.lyrics_song_reset_desc,
                            )
                            TextButton(
                                onClick = {
                                    // Clear this song's profile: it
                                    // follows the all-songs default
                                    // again. Lyrics are untouched.
                                    val updated = current.copy(
                                        offsetMs = 0L,
                                        hasOffsetProfile = false,
                                    )
                                    lyrics = updated
                                    syncSavedOffsetMs = null
                                    scope.launch {
                                        repository.save(updated)
                                    }
                                },
                                modifier = lyricsButtonModifier.semantics {
                                    contentDescription = songResetDesc
                                },
                            ) {
                                Text(stringResource(R.string.lyrics_timing_reset))
                            }
                        }
                    }
                    // All-songs default profile.
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            stringResource(
                                R.string.lyrics_timing_default,
                                formatOffset(globalOffsetMs),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                        val defaultEarlierDesc = stringResource(
                            R.string.lyrics_default_earlier_desc,
                        )
                        TextButton(
                            onClick = {
                                globalOffsetMs = LyricsOffset.adjust(
                                    globalOffsetMs, 1,
                                )
                                settings.lyricsGlobalOffsetMs =
                                    globalOffsetMs
                            },
                            modifier = lyricsButtonModifier.semantics {
                                contentDescription = defaultEarlierDesc
                            },
                        ) { Text(stringResource(R.string.lyrics_timing_earlier)) }
                        val defaultLaterDesc = stringResource(
                            R.string.lyrics_default_later_desc,
                        )
                        TextButton(
                            onClick = {
                                globalOffsetMs = LyricsOffset.adjust(
                                    globalOffsetMs, -1,
                                )
                                settings.lyricsGlobalOffsetMs =
                                    globalOffsetMs
                            },
                            modifier = lyricsButtonModifier.semantics {
                                contentDescription = defaultLaterDesc
                            },
                        ) { Text(stringResource(R.string.lyrics_timing_later)) }
                        if (globalOffsetMs != 0L) {
                            val defaultResetDesc = stringResource(
                                R.string.lyrics_default_reset_desc,
                            )
                            TextButton(
                                onClick = {
                                    globalOffsetMs = 0L
                                    settings.lyricsGlobalOffsetMs = 0L
                                },
                                modifier = lyricsButtonModifier.semantics {
                                    contentDescription = defaultResetDesc
                                },
                            ) {
                                Text(stringResource(R.string.lyrics_timing_reset))
                            }
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            modifier = lyricsButtonModifier,
                            selected = syncMode,
                            onClick = {
                                syncMode = !syncMode
                                if (syncMode) syncSavedOffsetMs = null
                            },
                            label = {
                                Text(stringResource(R.string.lyrics_sync_tap))
                            },
                        )
                        if (syncMode) {
                            Text(
                                stringResource(R.string.lyrics_sync_tap_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                                modifier = Modifier.padding(top = 12.dp),
                            )
                        }
                    }
                    syncSavedOffsetMs?.let { saved ->
                        Text(
                            stringResource(
                                R.string.lyrics_sync_saved,
                                formatOffset(saved),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                    // Original lines keep their timing/tap behaviour;
                    // the user's alternate line (when shown) sits
                    // under its original, smaller and muted, and is
                    // never tappable. Extra alternate lines trail at
                    // the end instead of being dropped.
                    val activeLineLabel = stringResource(
                        R.string.lyrics_active_line,
                    )
                    val pairs = remember(lines, alternate, alternateVisible) {
                        LyricsTranslation.pairLines(
                            lines.map { it.text },
                            if (alternateVisible) alternate?.text else null,
                        )
                    }
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                    ) {
                        itemsIndexed(pairs) { index, pair ->
                            val line = lines.getOrNull(index)
                            Column(modifier = Modifier.fillMaxWidth()) {
                                if (line != null) {
                                    val lineLabel = stringResource(
                                        if (syncMode) {
                                            R.string.lyrics_line_sync
                                        } else {
                                            R.string.lyrics_line_seek
                                        },
                                        line.text,
                                    )
                                    Text(
                                        text = line.text.ifBlank { "♪" },
                                        fontSize = fontSize.sp,
                                        lineHeight = lyricsLineHeightSp(
                                            fontSize, line.text,
                                        ).sp,
                                        fontWeight = if (index == active) {
                                            FontWeight.ExtraBold
                                        } else {
                                            FontWeight.Normal
                                        },
                                        color = if (index == active) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme
                                                .onSurfaceVariant
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .clickable(
                                                role = Role.Button,
                                            ) {
                                                if (syncMode) {
                                                    val synced = LyricsOffset
                                                        .tapToSyncOffset(
                                                            line.timeMs,
                                                            displayPositionMs,
                                                        )
                                                    saveSongProfile(synced)
                                                    syncSavedOffsetMs = synced
                                                    syncMode = false
                                                } else {
                                                    onSeek(
                                                        LyricsOffset
                                                            .seekTarget(
                                                                line.timeMs,
                                                                offsetMs,
                                                            ),
                                                    )
                                                }
                                            }
                                            .semantics {
                                                contentDescription = lineLabel
                                                if (index == active) {
                                                    stateDescription =
                                                        activeLineLabel
                                                }
                                            }
                                            .padding(vertical = 6.dp),
                                    )
                                }
                                if (pair.alternate.isNotBlank()) {
                                    val alternateLabel = stringResource(
                                        R.string.lyrics_alternate_line_desc,
                                        pair.alternate,
                                    )
                                    // v4.39: alternate line is
                                    // selectable/copyable; the
                                    // original keeps tap-to-seek.
                                    SelectionContainer {
                                    Text(
                                        text = pair.alternate,
                                        fontSize = (fontSize - 2).sp,
                                        lineHeight = lyricsLineHeightSp(
                                            fontSize - 2, pair.alternate,
                                        ).sp,
                                        fontWeight = if (index == active) {
                                            FontWeight.SemiBold
                                        } else {
                                            FontWeight.Normal
                                        },
                                        color = MaterialTheme.colorScheme
                                            .onSurfaceVariant,
                                        modifier = Modifier.fillMaxWidth()
                                            .semantics {
                                                contentDescription =
                                                    alternateLabel
                                            }
                                            .padding(
                                                start = 12.dp,
                                                bottom = 6.dp,
                                            ),
                                    )
                                    }
                                }
                            }
                        }
                    }
                }
                current != null && display == LyricsDisplay.PLAIN -> {
                    // Unsynced fallback: plain text, no timing
                    // controls that could not work anyway. With a
                    // visible alternate, lines interleave original /
                    // alternate; without one the plain text is shown
                    // exactly as saved.
                    Text(
                        stringResource(R.string.lyrics_unsynced_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (alternate != null && alternateVisible) {
                        val pairs = remember(current.plainLyrics, alternate) {
                            LyricsTranslation.pairLines(
                                current.plainLyrics.orEmpty().lines(),
                                alternate.text,
                            )
                        }
                        // v4.39: plain lyrics selectable.
                        SelectionContainer {
                        Column(
                            modifier = Modifier.fillMaxWidth()
                                .heightIn(max = 420.dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            pairs.forEach { pair ->
                                if (pair.original.isNotBlank()) {
                                    Text(
                                        text = pair.original,
                                        fontSize = fontSize.sp,
                                        lineHeight = lyricsLineHeightSp(
                                            fontSize, pair.original,
                                        ).sp,
                                        modifier = Modifier.fillMaxWidth()
                                            .padding(vertical = 2.dp),
                                    )
                                }
                                if (pair.alternate.isNotBlank()) {
                                    val alternateLabel = stringResource(
                                        R.string.lyrics_alternate_line_desc,
                                        pair.alternate,
                                    )
                                    Text(
                                        text = pair.alternate,
                                        fontSize = (fontSize - 2).sp,
                                        lineHeight = lyricsLineHeightSp(
                                            fontSize - 2, pair.alternate,
                                        ).sp,
                                        color = MaterialTheme.colorScheme
                                            .onSurfaceVariant,
                                        modifier = Modifier.fillMaxWidth()
                                            .semantics {
                                                contentDescription =
                                                    alternateLabel
                                            }
                                            .padding(
                                                start = 12.dp,
                                                bottom = 4.dp,
                                            ),
                                    )
                                }
                            }
                        }
                        }
                    } else {
                        SelectionContainer {
                        Text(
                            text = current.plainLyrics.orEmpty(),
                            fontSize = fontSize.sp,
                            lineHeight = lyricsLineHeightSp(
                                fontSize,
                                current.plainLyrics.orEmpty(),
                            ).sp,
                            modifier = Modifier.fillMaxWidth()
                                .heightIn(max = 420.dp)
                                .verticalScroll(rememberScrollState()),
                        )
                        }
                    }
                }
                else -> Text(stringResource(R.string.lyrics_none))
            }
        }
    }

    if (showPaste) {
        ResponsiveAlertDialog(
            onDismissRequest = { showPaste = false },
            title = { Text(stringResource(R.string.lyrics_paste_title)) },
            text = {
                OutlinedTextField(
                    value = pasteText,
                    onValueChange = { pasteText = it },
                    label = {
                        Text(
                            stringResource(
                                R.string.lyrics_paste_title,
                            ),
                        )
                    },
                    minLines = 6,
                    maxLines = 12,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(modifier = lyricsButtonModifier, onClick = {
                    // Blank paste must not wipe lyrics already saved.
                    if (pasteText.isNotBlank()) {
                        val isSynced = pasteText.contains(
                            Regex("""\[\d+:\d{2}"""),
                        )
                        scope.launch {
                            val saved = TrackLyrics(
                                songId = song.id,
                                syncedLrc = if (isSynced) pasteText else null,
                                plainLyrics = if (isSynced) null else pasteText,
                                // User's own words: Refresh and backup
                                // import must never replace them.
                                isCustom = true,
                                offsetMs = lyrics?.offsetMs ?: 0L,
                                hasOffsetProfile =
                                    lyrics?.hasOffsetProfile ?: false,
                                // Keep the user's translation with the
                                // row; save() strips it only if the
                                // pasted original is different words.
                                alternateLyrics = lyrics?.alternateLyrics,
                                alternateKind = lyrics?.alternateKind,
                                alternateLanguage =
                                    lyrics?.alternateLanguage,
                                alternateOriginalChecksum =
                                    lyrics?.alternateOriginalChecksum,
                            ).stripStaleAlternate()
                            repository.save(saved)
                            if (saved.alternate() == null &&
                                lyrics?.alternate() != null
                            ) {
                                staleAlternateRemoved = true
                            }
                            lyrics = saved
                        }
                    }
                    showPaste = false
                }) { Text(stringResource(R.string.lyrics_save)) }
            },
            dismissButton = {
                TextButton(modifier = lyricsButtonModifier, onClick = { showPaste = false }) { Text(stringResource(R.string.library_cancel)) }
            },
        )
    }

    if (showAlternateDialog) {
        ResponsiveAlertDialog(
            onDismissRequest = { showAlternateDialog = false },
            title = {
                Text(stringResource(R.string.lyrics_alternate_dialog_title))
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // Honest limit, in the user's language: no fake
                    // translation is generated here.
                    Text(
                        stringResource(R.string.lyrics_alternate_honest_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            modifier = lyricsButtonModifier,
                            selected = alternateKind ==
                                LyricsAlternateKind.TRANSLATION,
                            onClick = {
                                alternateKindName =
                                    LyricsAlternateKind.TRANSLATION.name
                            },
                            label = {
                                Text(
                                    stringResource(
                                        R.string
                                            .lyrics_alternate_kind_translation,
                                    ),
                                )
                            },
                        )
                        FilterChip(
                            modifier = lyricsButtonModifier,
                            selected = alternateKind ==
                                LyricsAlternateKind.TRANSLITERATION,
                            onClick = {
                                alternateKindName =
                                    LyricsAlternateKind.TRANSLITERATION.name
                            },
                            label = {
                                Text(
                                    stringResource(
                                        R.string
                                            .lyrics_alternate_kind_transliteration,
                                    ),
                                )
                            },
                        )
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            modifier = lyricsButtonModifier,
                            selected = alternateLanguage ==
                                LyricsAlternateLanguage.ENGLISH,
                            onClick = {
                                alternateLanguageName =
                                    LyricsAlternateLanguage.ENGLISH.name
                            },
                            label = {
                                Text(
                                    stringResource(
                                        R.string
                                            .lyrics_alternate_language_english,
                                    ),
                                )
                            },
                        )
                        FilterChip(
                            modifier = lyricsButtonModifier,
                            selected = alternateLanguage ==
                                LyricsAlternateLanguage.ROMAN_URDU,
                            onClick = {
                                alternateLanguageName =
                                    LyricsAlternateLanguage.ROMAN_URDU.name
                            },
                            label = {
                                Text(
                                    stringResource(
                                        R.string
                                            .lyrics_alternate_language_roman_urdu,
                                    ),
                                )
                            },
                        )
                        FilterChip(
                            modifier = lyricsButtonModifier,
                            selected = alternateLanguage ==
                                LyricsAlternateLanguage.URDU_SCRIPT,
                            onClick = {
                                alternateLanguageName =
                                    LyricsAlternateLanguage.URDU_SCRIPT.name
                            },
                            label = {
                                Text(
                                    stringResource(
                                        R.string
                                            .lyrics_alternate_language_urdu_script,
                                    ),
                                )
                            },
                        )
                    }
                    Text(
                        stringResource(R.string.lyrics_alternate_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        label = {
                            Text(
                                stringResource(
                                    R.string.lyrics_alternate_hint,
                                ),
                            )
                        },
                        value = alternateText,
                        onValueChange = {
                            alternateText = it
                            alternateError = null
                        },
                        minLines = 6,
                        maxLines = 12,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    alternateError?.let { error ->
                        Text(
                            stringResource(
                                when (error) {
                                    LyricsAlternateRejection.BLANK ->
                                        R.string.lyrics_alternate_error_blank
                                    LyricsAlternateRejection.TOO_LONG ->
                                        R.string
                                            .lyrics_alternate_error_too_long
                                    LyricsAlternateRejection
                                        .SAME_AS_ORIGINAL ->
                                        R.string.lyrics_alternate_error_same
                                },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (lyrics?.currentAlternate() != null) {
                        TextButton(modifier = lyricsButtonModifier, onClick = {
                            // Removes only the alternate; the
                            // original lyrics and timing stay.
                            val currentRow = lyrics ?: return@TextButton
                            val cleared = currentRow.withAlternate(null)
                            lyrics = cleared
                            scope.launch {
                                repository.save(
                                    cleared, clearAlternate = true,
                                )
                            }
                            showAlternateDialog = false
                        }) {
                            Text(
                                stringResource(
                                    R.string.lyrics_alternate_clear,
                                ),
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(modifier = lyricsButtonModifier, onClick = {
                    val currentRow = lyrics
                    if (currentRow == null) {
                        showAlternateDialog = false
                        return@TextButton
                    }
                    val original = LyricsTranslation.originalText(
                        currentRow.syncedLrc, currentRow.plainLyrics,
                    )
                    val built = LyricsTranslation.build(
                        alternateText, alternateKind,
                        alternateLanguage, original,
                    )
                    if (built == null) {
                        // Refused (blank / too long / original pasted
                        // back): keep the dialog open and keep any
                        // alternate already saved.
                        alternateError = LyricsTranslation.rejectionFor(
                            alternateText, original,
                        )
                    } else {
                        val saved = currentRow.withAlternate(built)
                        lyrics = saved
                        alternateVisible = true
                        settings.lyricsAlternateVisible = true
                        settings.lyricsAlternateLanguageTag =
                            alternateLanguage.tag
                        staleAlternateRemoved = false
                        scope.launch { repository.save(saved) }
                        showAlternateDialog = false
                    }
                }) { Text(stringResource(R.string.lyrics_save)) }
            },
            dismissButton = {
                TextButton(modifier = lyricsButtonModifier, onClick = { showAlternateDialog = false }) {
                    Text(stringResource(R.string.library_cancel))
                }
            },
        )
    }
}

/** Signed seconds label for a timing offset, e.g. "+1.5s" / "-0.5s". */
private fun formatOffset(offsetMs: Long): String {
    val sign = if (offsetMs < 0) "-" else "+"
    val absMs = kotlin.math.abs(offsetMs)
    return "$sign${absMs / 1000}.${(absMs % 1000) / 100}s"
}

/** Nastaliq needs taller lines or glyphs clip (v4.07). Pure. */
internal fun lyricsLineHeightSp(fontSize: Int, text: String): Float {
    val urdu = text.any { it.code in 0x0600..0x06FF }
    return fontSize * if (urdu) 1.6f else 1.35f
}
