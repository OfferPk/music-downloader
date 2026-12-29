package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Podcasts
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.Song

/**
 * Seven tabs: Download pastes a link — untouched since v1, still the
 * way it works. Facebook downloads a public Facebook video (mp4) the
 * same way. TikTok downloads just the song in a TikTok as an mp3.
 * Podcast streams a YouTube video's audio in the background without
 * downloading anything. Search finds a song by name, lets you listen
 * first, then downloads. Library is your downloaded music + your own
 * named libraries. Discover suggests new songs from what you already
 * have.
 */
enum class Tab { DOWNLOAD, FACEBOOK, TIKTOK, PODCAST, SEARCH, LIBRARY, DISCOVER }

/**
 * Bottom-nav tab label. Seven tabs share one 360dp-wide bar, so each item
 * is only (360 - 6*8)/7 = 44.6dp wide and M3 gives the label just
 * 36.6dp after its 4dp-per-side padding — the default 12sp labelMedium
 * ("Download" = 56.8dp incl. its 0.5sp tracking) wraps mid-word and the
 * second line is cut by the bar's fixed 80dp height (v2.8.1 hotfix,
 * user screenshot 2026-12-09). 8sp is the largest size that fits the
 * longest label: "Download" in Bold measures 35.5dp at 8sp (Roboto
 * advances, measured — Medium is the same width), inside 36.6dp with
 * tracking removed. maxLines = 1 + softWrap = false so a label can
 * never wrap again; colour/weight still come from the M3 item style.
 */
@Composable
private fun NavLabel(text: String, fontSizeSp: Float) {
    Text(
        text = text,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        fontSize = fontSizeSp.sp,
        lineHeight = (fontSizeSp * 1.6f).sp,
        letterSpacing = 0.sp,
    )
}

/** Mini player (when a song is loaded) above the seven-tab bottom nav. */
@Composable
fun MainBottomBar(
    tab: Tab,
    onTabSelected: (Tab) -> Unit,
    currentSong: Song?,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    onTogglePlayPause: () -> Unit,
    onMiniPlayerTap: () -> Unit,
    onNext: (() -> Unit)? = null,
    onPrevious: (() -> Unit)? = null,
    // Sleep countdown for the mini-player pill (v4.34),
    // display-only; defaults keep older call sites working.
    sleepRemainingMs: Long? = null,
    sleepEndOfTrack: Boolean = false,
    sleepFinishTrack: Boolean = false,
    // v4.36 buffering + transport + AI-tag truth,
    // forwarded to the mini player unchanged.
    isBuffering: Boolean = false,
    hasNext: Boolean = true,
    previousEnabled: Boolean = true,
    previousRestarts: Boolean = false,
    isAiDownload: Boolean = false,
) {
    Column {
        if (currentSong != null) {
            MiniPlayer(
                song = currentSong,
                isPlaying = isPlaying,
                positionMs = positionMs,
                durationMs = durationMs,
                onTogglePlayPause = onTogglePlayPause,
                onTap = onMiniPlayerTap,
                onNext = onNext,
                onPrevious = onPrevious,
                sleepRemainingMs = sleepRemainingMs,
                sleepEndOfTrack = sleepEndOfTrack,
                sleepFinishTrack = sleepFinishTrack,
                isBuffering = isBuffering,
                hasNext = hasNext,
                previousEnabled = previousEnabled,
                previousRestarts = previousRestarts,
                isAiDownload = isAiDownload,
            )
        }
        // v2.66: label size follows the window (8sp on a 360dp
        // phone, up to the normal 12sp on a tablet). With a large
        // system font on a narrow phone only the selected label
        // shows, so seven labels never clip or overlap; TalkBack
        // still announces every tab by its content description.
        BoxWithConstraints {
        val navLabelSp = ResponsiveLayout.navLabelSp(
            maxWidth.value.toInt(),
            LocalDensity.current.fontScale,
        )
        val showAllLabels = ResponsiveLayout.showAllNavLabels(
            maxWidth.value.toInt(),
            LocalDensity.current.fontScale,
        )
        // v4.31: compact bar shows one label; it gets
        // the item-width fit, not the seven-label fit.
        val effectiveNavLabelSp = if (showAllLabels) {
            navLabelSp
        } else {
            ResponsiveLayout.selectedNavLabelSp(
                maxWidth.value.toInt(),
                LocalDensity.current.fontScale,
            )
        }
        NavigationBar {
            val tab_downloadLabel = stringResource(R.string.tab_download)
            NavigationBarItem(
                selected = tab == Tab.DOWNLOAD,
                onClick = { onTabSelected(Tab.DOWNLOAD) },
                icon = {
                    Icon(
                        imageVector = Icons.Filled.Download,
                        contentDescription = null,
                    )
                },
                label = { NavLabel(tab_downloadLabel, effectiveNavLabelSp) },
                alwaysShowLabel = showAllLabels,
                modifier = Modifier.semantics {
                    contentDescription = tab_downloadLabel
                },
            )
            val tab_facebookLabel = stringResource(R.string.tab_facebook)
            NavigationBarItem(
                selected = tab == Tab.FACEBOOK,
                onClick = { onTabSelected(Tab.FACEBOOK) },
                icon = {
                    Icon(
                        imageVector = Icons.Filled.Movie,
                        contentDescription = null,
                    )
                },
                label = { NavLabel(tab_facebookLabel, effectiveNavLabelSp) },
                alwaysShowLabel = showAllLabels,
                modifier = Modifier.semantics {
                    contentDescription = tab_facebookLabel
                },
            )
            val tab_tiktokLabel = stringResource(R.string.tab_tiktok)
            NavigationBarItem(
                selected = tab == Tab.TIKTOK,
                onClick = { onTabSelected(Tab.TIKTOK) },
                icon = {
                    Icon(
                        imageVector = Icons.Filled.MusicNote,
                        contentDescription = null,
                    )
                },
                label = { NavLabel(tab_tiktokLabel, effectiveNavLabelSp) },
                alwaysShowLabel = showAllLabels,
                modifier = Modifier.semantics {
                    contentDescription = tab_tiktokLabel
                },
            )
            val tab_podcastLabel = stringResource(R.string.tab_podcast)
            NavigationBarItem(
                selected = tab == Tab.PODCAST,
                onClick = { onTabSelected(Tab.PODCAST) },
                icon = {
                    Icon(
                        imageVector = Icons.Filled.Podcasts,
                        contentDescription = null,
                    )
                },
                label = { NavLabel(tab_podcastLabel, effectiveNavLabelSp) },
                alwaysShowLabel = showAllLabels,
                modifier = Modifier.semantics {
                    contentDescription = tab_podcastLabel
                },
            )
            val tab_searchLabel = stringResource(R.string.tab_search)
            NavigationBarItem(
                selected = tab == Tab.SEARCH,
                onClick = { onTabSelected(Tab.SEARCH) },
                icon = {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = null,
                    )
                },
                label = { NavLabel(tab_searchLabel, effectiveNavLabelSp) },
                alwaysShowLabel = showAllLabels,
                modifier = Modifier.semantics {
                    contentDescription = tab_searchLabel
                },
            )
            val tab_libraryLabel = stringResource(R.string.tab_library)
            NavigationBarItem(
                selected = tab == Tab.LIBRARY,
                onClick = { onTabSelected(Tab.LIBRARY) },
                icon = {
                    Icon(
                        imageVector = Icons.Filled.LibraryMusic,
                        contentDescription = null,
                    )
                },
                label = { NavLabel(tab_libraryLabel, effectiveNavLabelSp) },
                alwaysShowLabel = showAllLabels,
                modifier = Modifier.semantics {
                    contentDescription = tab_libraryLabel
                },
            )
            val tab_discoverLabel = stringResource(R.string.tab_discover)
            NavigationBarItem(
                selected = tab == Tab.DISCOVER,
                onClick = { onTabSelected(Tab.DISCOVER) },
                icon = {
                    Icon(
                        imageVector = Icons.Filled.Explore,
                        contentDescription = null,
                    )
                },
                label = { NavLabel(tab_discoverLabel, effectiveNavLabelSp) },
                alwaysShowLabel = showAllLabels,
                modifier = Modifier.semantics {
                    contentDescription = tab_discoverLabel
                },
            )
        }
        }
    }
}
