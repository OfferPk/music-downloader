package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song

/**
 * Queue scopes — the category-isolation contract (v2.28 audit).
 *
 * Songs / Naat / Qawwali must never mix in a section-scoped queue:
 * library section taps, Play All, shuffle rebuilds, resume,
 * Bluetooth/car autoplay, Android Auto section/favourites nodes and
 * car search all build through the helpers below, which filter to
 * exactly one category before ordering.
 *
 * The one deliberate exception is an intentional list the user
 * built or opened themselves — a custom library (playlist). Those
 * queues go through [buildIntentionalListQueue] / playSongs and keep
 * exactly the list's tracks, mixed categories included, because the
 * user put them together on purpose. Favourites are section-scoped
 * (Songs favourites, Naat favourites, Qawwali favourites), never one
 * mixed favourites queue.
 */

/** Only [category]'s tracks, in the given order. */
fun sectionSongs(songs: List<Song>, category: String): List<Song> =
    songs.filter { it.category == category }

/**
 * The category a default/resume queue belongs to: the saved track's
 * section when it still exists, otherwise Songs when there are any,
 * otherwise the first track's section. Null for an empty library.
 * A deleted Naat resume point therefore falls back to Songs, never
 * to a mixed queue and never silently into another section's music
 * when Songs exist.
 */
fun defaultQueueCategory(songs: List<Song>, preferredSongId: Long?): String? {
    songs.firstOrNull { it.id == preferredSongId }?.let { return it.category }
    if (songs.any { it.category == ContentCategory.SONGS.name }) {
        return ContentCategory.SONGS.name
    }
    return songs.firstOrNull()?.category
}

/**
 * The lazy queue: favourites first (shuffled), then everything else
 * (shuffled), repeating forever — the user never has to pick the
 * next song. Strictly one section: the scope is [startSong]'s
 * category, or the first track's category when there is no start
 * track, and every other category is dropped even if the caller
 * handed over the whole mixed library. With [startSong], that song
 * plays first and the rest of its section follows.
 */
fun buildLazyQueue(songs: List<Song>, startSong: Song? = null): List<Song> {
    val category = startSong?.category ?: songs.firstOrNull()?.category
        ?: return emptyList()
    val section = sectionSongs(songs, category)
    val favourites = section.filter { it.isFavourite && it.id != startSong?.id }
        .shuffled()
    val rest = section.filter { !it.isFavourite && it.id != startSong?.id }
        .shuffled()
    return (startSong?.let { listOf(it) } ?: emptyList()) + favourites + rest
}

/** [buildLazyQueue] without shuffle: favourites first, library order. */
fun buildOrderedSectionQueue(
    songs: List<Song>,
    startSong: Song? = null,
): List<Song> {
    val category = startSong?.category ?: songs.firstOrNull()?.category
        ?: return emptyList()
    val section = sectionSongs(songs, category)
    val favourites = section.filter { it.isFavourite && it.id != startSong?.id }
    val rest = section.filter { !it.isFavourite && it.id != startSong?.id }
    return (startSong?.let { listOf(it) } ?: emptyList()) + favourites + rest
}

/**
 * Default queue for resume / Bluetooth autoplay / car play with an
 * empty queue: one section only (see [defaultQueueCategory]),
 * favourites first, with the saved track first when it still
 * exists so its saved position applies to index 0.
 */
fun buildDefaultSectionQueue(
    songs: List<Song>,
    preferredSongId: Long?,
): List<Song> {
    val category = defaultQueueCategory(songs, preferredSongId)
        ?: return emptyList()
    val start = songs.firstOrNull {
        it.id == preferredSongId && it.category == category
    }
    return buildLazyQueue(sectionSongs(songs, category), startSong = start)
}

/**
 * An intentional list exactly as the user assembled/opened it (a
 * custom library, or the section favourites list): no category
 * filtering. [startSong] plays first; the remaining tracks keep
 * list order, or shuffle when [shuffle] is on. Only the tapped
 * occurrence is lifted out, so duplicate entries survive.
 */
fun buildIntentionalListQueue(
    songs: List<Song>,
    startSong: Song? = null,
    shuffle: Boolean,
): List<Song> {
    if (startSong == null) {
        return if (shuffle) songs.shuffled() else songs
    }
    val startIndex = songs.indexOfFirst { it.id == startSong.id }
    if (startIndex < 0) {
        val rest = if (shuffle) songs.shuffled() else songs
        return listOf(startSong) + rest
    }
    val rest = songs.filterIndexed { index, _ -> index != startIndex }
    return listOf(songs[startIndex]) +
        if (shuffle) rest.shuffled() else rest
}

/**
 * May [song] be inserted (Play Next / Add to Queue) into [queue]?
 * An empty queue accepts anything (it becomes a one-track queue).
 * A queue that is already intentionally mixed (a custom library)
 * accepts anything. A one-section queue accepts only its own
 * section — inserting a Naat into a playing Songs queue (or the
 * reverse) is exactly the mixing the sections exist to prevent.
 */
fun canInsertIntoQueue(queue: List<Song>, song: Song): Boolean {
    if (queue.isEmpty()) return true
    val categories = queue.map { it.category }.toSet()
    return categories.size > 1 || song.category in categories
}

/**
 * Scope an externally supplied queue (Android Auto / another
 * controller) to the start track's section, unless it is tagged
 * intentional (a custom library the user opened in the car).
 * Returns the kept tracks; the start track is always kept.
 */
fun scopeExternalQueue(
    songs: List<Song>,
    startIndex: Int,
    intentional: Boolean,
): List<Song> {
    if (intentional || songs.isEmpty()) return songs
    val start = songs.getOrNull(startIndex) ?: songs.first()
    return sectionSongs(songs, start.category)
}
