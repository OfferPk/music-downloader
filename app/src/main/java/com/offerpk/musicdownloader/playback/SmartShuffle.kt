package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.Song
import kotlin.random.Random

/**
 * Smart Shuffle (v2.82) — pure queue ordering, no Android, no I/O.
 *
 * Plain shuffle has two annoyances this fixes:
 *  1. The same artist (the track's uploader) can land back-to-back,
 *     sometimes three times in a row, while other artists wait.
 *  2. In an intentional mixed list (a custom playlist) one category
 *     can clump at the front while another only appears at the end.
 *
 * [smartShuffle] therefore picks the next track greedily:
 *  - a track whose artist just played is skipped while any other
 *    artist remains (a repeat only happens when nothing else is
 *    left, e.g. a one-artist section);
 *  - among the allowed tracks, the artist with the most tracks
 *    still waiting goes first — the classic rearrangement rule, so
 *    a dominant artist is spread through the queue instead of
 *    being stranded in a block at the end;
 *  - ties break toward the category that is furthest below its
 *    fair share of the queue so far, which keeps Songs / Naat /
 *    Qawwali proportionally mixed in an intentional playlist
 *    (in a one-section queue this is a no-op: the section filter
 *    in QueueHelper runs before this, so isolation is untouched);
 *  - remaining ties break randomly.
 *
 * Deterministic seed option: pass [seed] and the same input list
 * (same order, same [previous]) always produces the same output —
 * Settings exposes this as the fixed-seed option. A null seed
 * shuffles freshly every time. The seed never changes *which*
 * tracks are in the queue, only their order: every input track
 * comes out exactly once, duplicates included, and nothing is
 * read from or written to the library or any audio file.
 *
 * Blank uploaders are treated as unknown and never block each
 * other; artist matching ignores case and extra spaces, so
 * "Nusrat  Fateh Ali" and "nusrat fateh ali" count as one artist.
 */

/** Seed used when the fixed-seed option is first switched on. */
const val DEFAULT_SMART_SHUFFLE_SEED: Long = 20261218L

/**
 * Parse a user-typed seed: an optional minus sign and 1–18 digits.
 * Anything else (blank, letters, a number too large for a Long)
 * is null, so Settings can keep the last good seed instead of
 * saving a broken one.
 */
fun parseSmartShuffleSeed(text: String): Long? {
    val trimmed = text.trim().map { ch ->
        when (ch.code) {
            in 0x0660..0x0669 -> '0' + (ch.code - 0x0660)
            in 0x06F0..0x06F9 -> '0' + (ch.code - 0x06F0)
            else -> ch
        }
    }.joinToString("")
    if (!Regex("-?\\d{1,18}").matches(trimmed)) return null
    return trimmed.toLongOrNull()
}

/** Plain shuffle, seeded when [seed] is given (Smart Shuffle off). */
fun seededShuffle(songs: List<Song>, seed: Long?): List<Song> =
    if (seed == null) songs.shuffled() else songs.shuffled(Random(seed))

private fun artistKey(song: Song, occurrence: Int): String {
    val normalised = song.uploader.trim().lowercase()
        .replace(Regex("\\s+"), " ")
    // Unknown artist: unique per occurrence, so two untagged tracks
    // are never forced apart (or together) by a shared blank name.
    return if (normalised.isEmpty()) {
        "\u0000unknown:${song.id}:$occurrence"
    } else {
        normalised
    }
}

private data class SmartEntry(
    val song: Song,
    val artist: String,
    val tieBreak: Double,
)

fun smartShuffle(
    songs: List<Song>,
    seed: Long? = null,
    previous: Song? = null,
): List<Song> {
    if (songs.size <= 1) return songs
    val random = if (seed == null) Random.Default else Random(seed)
    val remaining = songs.mapIndexed { index, song ->
        SmartEntry(song, artistKey(song, index), random.nextDouble())
    }.toMutableList()

    val totalByCategory = songs.groupingBy { it.category }.eachCount()
        .toMutableMap()
    val placedByCategory = mutableMapOf<String, Int>()
    var placedTotal = 0
    if (previous != null) {
        // The track already playing counts toward the balance, so
        // the first shuffled track also avoids its artist/category.
        totalByCategory[previous.category] =
            (totalByCategory[previous.category] ?: 0) + 1
        placedByCategory[previous.category] = 1
        placedTotal = 1
    }
    val grandTotal = songs.size + placedTotal
    var lastArtist = previous?.let {
        val key = artistKey(it, -1)
        if (key.startsWith("\u0000")) null else key
    }
    var lastCategory = previous?.category

    fun categoryDeficit(entry: SmartEntry): Double {
        val fairShare = (totalByCategory[entry.song.category] ?: 0)
            .toDouble() / grandTotal * (placedTotal + 1)
        return fairShare - (placedByCategory[entry.song.category] ?: 0)
    }

    val result = ArrayList<Song>(songs.size)
    while (remaining.isNotEmpty()) {
        val artistWaiting = remaining.groupingBy { it.artist }.eachCount()
        val allowed = remaining.filter { it.artist != lastArtist }
            .ifEmpty { remaining }
        val next = allowed.maxWithOrNull(
            compareBy<SmartEntry>(
                { artistWaiting[it.artist] ?: 0 },
                { categoryDeficit(it) },
                // Deficit tie (e.g. equal categories): do not repeat
                // the category that just played.
                { if (it.song.category == lastCategory) 0 else 1 },
                { it.tieBreak },
            ),
        ) ?: break
        remaining.remove(next)
        result.add(next.song)
        placedByCategory[next.song.category] =
            (placedByCategory[next.song.category] ?: 0) + 1
        placedTotal++
        lastArtist = next.artist
        lastCategory = next.song.category
    }
    return result
}
