package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.offerpk.musicdownloader.data.CustomArtwork
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.effectiveArtworkPath

/**
 * How one custom playlist is ordered on its detail screen.
 * CUSTOM (the stored order) stays the default; the rest
 * mirror the Library sorts one for one (v4.35 parity), so
 * a sort learned in the Library means the same here.
 */
internal enum class PlaylistSort {
    CUSTOM, TITLE, ARTIST, NEWEST, DURATION,
    MOST_PLAYED, RECENTLY_PLAYED, OLDEST, LONGEST,
    ALBUM, YEAR, FAVOURITES_FIRST,
}

/**
 * Pure playlist-polish logic: cover picks, total duration, sort
 * options, the duplicate-in-playlist guard and the share/export
 * text. Kept out of composition so it is unit-testable.
 *
 * Category rule: a custom playlist is assembled by the user on
 * purpose and may mix Songs / Naat / Qawwali. Nothing here filters
 * or regroups by category — sorting only reorders the exact member
 * list, and the queue built from it stays the intentional list.
 * (Category isolation still applies to the section lists and the
 * play-all queues, which never pass through here.)
 */
internal object PlaylistPolish {

    /** Tiles in a cover collage. */
    const val MAX_COVERS = 4

    /** Separator joining cover paths in the library-card query. */
    const val COVER_SEPARATOR = '\u001F'

    /** Total playing time, seconds; bad/negative rows count as 0. */
    fun totalDurationSec(songs: List<Song>): Long =
        songs.sumOf { it.durationSec.coerceAtLeast(0L) }

    /** "3:45" under an hour, "1:03:45" at or over it. */
    fun formatTotalDuration(totalSeconds: Long): String {
        val seconds = totalSeconds.coerceAtLeast(0L)
        if (seconds < 3600L) return formatDuration(seconds)
        val hours = seconds / 3600L
        val minutes = (seconds % 3600L) / 60L
        val rest = seconds % 60L
        return "%d:%02d:%02d".format(hours, minutes, rest)
    }

    /**
     * Up to [MAX_COVERS] distinct artwork paths, in playlist order,
     * skipping songs without a thumbnail. Fewer than four distinct
     * covers is fine — the collage adapts (1 full, 2 halves, 3–4 grid).
     */
    fun coverThumbnailPaths(songs: List<Song>): List<String> =
        songs.mapNotNull { it.effectiveArtworkPath() }
            .distinct()
            .take(MAX_COVERS)

    /** Custom playlist cover wins; otherwise the member collage. */
    fun playlistCoverPaths(
        customArtworkPath: String?,
        songs: List<Song>,
    ): List<String> = CustomArtwork.selectPlaylist(
        customArtworkPath,
        coverThumbnailPaths(songs),
    ) { java.io.File(it).isFile }

    /** Splits the card query's joined cover paths back into a list. */
    fun coverPathsFromConcat(joined: String?): List<String> =
        joined.orEmpty()
            .split(COVER_SEPARATOR)
            .filter { it.isNotBlank() }
            .distinct()
            .take(MAX_COVERS)

    /**
     * The member list in the chosen order. CUSTOM keeps the stored
     * playlist order exactly as the DAO returned it; the other
     * options are view-only sorts and never rewrite positions.
     */
    fun sortSongs(songs: List<Song>, sort: PlaylistSort): List<Song> =
        when (sort) {
            PlaylistSort.CUSTOM -> songs
            // v4.24: Urdu haroof + natural numbers, same
            // order as Library; CUSTOM above is untouched
            // and stable sort keeps custom order on ties.
            PlaylistSort.TITLE -> songs.sortedWith(
                compareBy<Song> { naturalSortKey(it.title) }
                    .thenBy { naturalSortKey(it.uploader) },
            )
            PlaylistSort.ARTIST -> songs.sortedWith(
                compareBy<Song> { naturalSortKey(it.uploader) }
                    .thenBy { naturalSortKey(it.title) },
            )
            PlaylistSort.NEWEST -> songs.sortedWith(
                compareByDescending<Song> { it.dateAdded }
                    .thenBy { naturalSortKey(it.title) },
            )
            // v4.35: unknown duration last, exactly like
            // Library — a 0/negative row is not the
            // shortest song in the playlist.
            PlaylistSort.DURATION -> songs.sortedWith(
                compareBy<Song> {
                    if (it.durationSec > 0L) 0 else 1
                }.thenBy { it.durationSec }
                    .thenBy { naturalSortKey(it.title) },
            )
            // v4.35 parity with LibraryListLogic, comparator
            // for comparator; stable sort keeps the custom
            // order inside every tie.
            PlaylistSort.MOST_PLAYED -> songs.sortedWith(
                compareByDescending<Song> { it.playCount }
                    .thenByDescending { it.lastPlayedAt ?: 0L }
                    .thenByDescending { it.dateAdded },
            )
            PlaylistSort.RECENTLY_PLAYED -> songs.sortedWith(
                compareByDescending<Song> {
                    it.lastPlayedAt ?: 0L
                }.thenByDescending { it.dateAdded },
            )
            PlaylistSort.OLDEST -> songs.sortedWith(
                compareBy<Song> {
                    if (it.dateAdded > 0L) 0 else 1
                }.thenBy { it.dateAdded }
                    .thenBy { it.id },
            )
            PlaylistSort.LONGEST -> songs.sortedWith(
                compareBy<Song> {
                    if (it.durationSec > 0L) 0 else 1
                }.thenByDescending { it.durationSec }
                    .thenBy { naturalSortKey(it.title) }
                    .thenByDescending { it.dateAdded },
            )
            PlaylistSort.ALBUM -> songs.sortedWith(
                compareBy<Song> {
                    if (LibrarySearchText.normalize(
                            it.album.orEmpty(),
                        ).isEmpty()
                    ) {
                        1
                    } else {
                        0
                    }
                }.thenBy { naturalSortKey(it.album.orEmpty()) }
                    .thenBy { naturalSortKey(it.title) }
                    .thenByDescending { it.dateAdded },
            )
            PlaylistSort.YEAR -> songs.sortedWith(
                compareBy<Song> {
                    if ((it.releaseYear ?: 0) > 0) 0 else 1
                }.thenByDescending { it.releaseYear ?: 0 }
                    .thenBy { naturalSortKey(it.title) }
                    .thenByDescending { it.dateAdded },
            )
            PlaylistSort.FAVOURITES_FIRST -> songs.sortedWith(
                compareByDescending<Song> { it.isFavourite }
                    .thenByDescending { it.dateAdded }
                    .thenByDescending { it.id },
            )
        }

    /**
     * Playlist-detail search (v4.35): the same
     * [LibrarySearchText.matches] the Library uses —
     * Urdu-aware, alias-aware, every word in any order —
     * over the already-sorted member list, order kept.
     * No badge-number match here: detail rows wear no
     * badge, so a number stays a plain text search.
     * A blank query returns the list untouched.
     */
    fun searchSongs(songs: List<Song>, query: String): List<Song> {
        val queryTokens = LibrarySearchText.tokens(query)
        if (queryTokens.isEmpty()) return songs
        return songs.filter { song ->
            LibrarySearchText.matches(song, queryTokens)
        }
    }

    /** Result of the duplicate guard over one add batch. */
    data class AddPartition(
        val toAdd: List<Song>,
        val skippedDuplicates: Int,
    )

    /**
     * Splits [candidates] into songs that may be added and duplicates
     * to skip — both songs already in the playlist ([existingIds])
     * and repeats inside the batch itself. First occurrence wins, so
     * the user's pick order is preserved.
     */
    fun partitionNewSongs(
        existingIds: Set<Long>,
        candidates: List<Song>,
    ): AddPartition {
        val seen = existingIds.toMutableSet()
        val toAdd = mutableListOf<Song>()
        var skipped = 0
        for (song in candidates) {
            if (seen.add(song.id)) toAdd += song else skipped++
        }
        return AddPartition(toAdd, skipped)
    }

    /**
     * Share/export text for the playlist: name, count, total time,
     * then a numbered title — artist (duration) list in the order
     * given. File paths and other on-phone details never leave the
     * phone in this text.
     */
    /** Localized export wording, passed in by the UI. */
    data class ExportLabels(
        val defaultName: String,
        val songsWord: String,
        val unknownTitle: String,
    )

    fun exportText(
        playlistName: String,
        songs: List<Song>,
        labels: ExportLabels = ExportLabels(
            defaultName = "Playlist",
            songsWord = "songs",
            unknownTitle = "Unknown title",
        ),
    ): String {
        val name = playlistName.trim()
            .ifBlank { labels.defaultName }
        val total = formatTotalDuration(totalDurationSec(songs))
        return buildString {
            appendLine(name)
            appendLine(
                "${songs.size} ${labels.songsWord} • $total",
            )
            songs.forEachIndexed { index, song ->
                val title = song.title.trim()
                    .ifBlank { labels.unknownTitle }
                val artist = song.uploader.trim()
                append("${index + 1}. $title")
                if (artist.isNotEmpty()) append(" — $artist")
                appendLine(" (${formatDuration(song.durationSec)})")
            }
        }.trimEnd()
    }
}

/**
 * Playlist cover collage from up to four artwork paths: one cover
 * fills the tile, two sit side by side, three or four form a 2×2
 * grid (a missing fourth tile shows the music-note placeholder),
 * and no artwork at all is the plain placeholder.
 */
@Composable
internal fun PlaylistCoverCollage(
    coverPaths: List<String>,
    modifier: Modifier = Modifier,
) {
    val paths = coverPaths.filter { it.isNotBlank() }
        .distinct()
        .take(PlaylistPolish.MAX_COVERS)
    when (paths.size) {
        0, 1 -> SongArtwork(
            thumbnailPath = paths.firstOrNull(),
            modifier = modifier,
        )
        2 -> Row(
            modifier = modifier,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            paths.forEach { path ->
                SongArtwork(
                    thumbnailPath = path,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
        }
        else -> Column(
            modifier = modifier,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            listOf(0, 2).forEach { start ->
                Row(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    SongArtwork(
                        thumbnailPath = paths.getOrNull(start),
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                    SongArtwork(
                        thumbnailPath = paths.getOrNull(start + 1),
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                }
            }
        }
    }
}
