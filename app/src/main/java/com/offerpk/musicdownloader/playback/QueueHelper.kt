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
fun sectionSongs(songs: List<Song>, category: String): List<Song> {
    // v3.98 strict: a corrupt/blank/PODCAST category never
    // forms its own section queue (parseStrict, v3.70 line).
    val strict = ContentCategory.parseStrict(category)
        ?: return emptyList()
    return songs.filter {
        ContentCategory.parseStrict(it.category) == strict
    }
}

/**
 * The category a default/resume queue belongs to: the saved track's
 * section when it still exists, otherwise Songs when there are any,
 * otherwise the first track's section. Null for an empty library.
 * A deleted Naat resume point therefore falls back to Songs, never
 * to a mixed queue and never silently into another section's music
 * when Songs exist.
 */
fun defaultQueueCategory(songs: List<Song>, preferredSongId: Long?): String? {
    songs.firstOrNull { it.id == preferredSongId }?.let {
        ContentCategory.parseStrict(it.category)?.let { c ->
            return c.name
        }
    }
    if (songs.any { it.category == ContentCategory.SONGS.name }) {
        return ContentCategory.SONGS.name
    }
    return songs.firstNotNullOfOrNull {
        ContentCategory.parseStrict(it.category)?.name
    }
}

/**
 * One shuffled tier of a queue. Smart Shuffle (v2.82, the default)
 * spreads artists and balances categories (see [smartShuffle]);
 * with it off this is the plain shuffle from before. [seed] makes
 * either flavour deterministic. [previous] is the track playing
 * just before this tier, so its artist is not repeated at the seam.
 */
private fun shuffleTier(
    songs: List<Song>,
    smartShuffleEnabled: Boolean,
    seed: Long?,
    previous: Song?,
): List<Song> = if (smartShuffleEnabled) {
    smartShuffle(songs, seed = seed, previous = previous)
} else {
    seededShuffle(songs, seed)
}

/**
 * The lazy queue: favourites first (shuffled), then everything else
 * (shuffled), repeating forever — the user never has to pick the
 * next song. Strictly one section: the scope is [startSong]'s
 * category, or the first track's category when there is no start
 * track, and every other category is dropped even if the caller
 * handed over the whole mixed library. With [startSong], that song
 * plays first and the rest of its section follows. Shuffling is
 * Smart Shuffle unless [smartShuffleEnabled] is off; a non-null
 * [seed] makes the whole queue deterministic (the two tiers use
 * derived seeds, and the seam between them avoids repeating the
 * artist that ends the favourites tier).
 */
fun buildLazyQueue(
    songs: List<Song>,
    startSong: Song? = null,
    smartShuffleEnabled: Boolean = true,
    seed: Long? = null,
): List<Song> {
    val category = ContentCategory.parseStrict(startSong?.category)?.name
        ?: songs.firstNotNullOfOrNull {
            ContentCategory.parseStrict(it.category)?.name
        }
        ?: return emptyList()
    val section = withoutStartOccurrence(
        sectionSongs(songs, category), startSong,
    )
    val favourites = shuffleTier(
        section.filter { it.isFavourite },
        smartShuffleEnabled, seed, previous = startSong,
    )
    val rest = shuffleTier(
        section.filter { !it.isFavourite },
        smartShuffleEnabled, seed?.let { it * 31 + 17 },
        previous = favourites.lastOrNull() ?: startSong,
    )
    val start = startSong?.takeIf {
        ContentCategory.parseStrict(it.category)?.name == category
    }
    return (start?.let { listOf(it) } ?: emptyList()) + favourites + rest
}

/**
 * [section] with only the start track's own occurrence removed.
 * Duplicate entries of the same song keep their other copies in
 * the queue (the old id filter dropped every copy, so a queue
 * built from a list holding the start song twice silently lost
 * a track). The exact object wins when present; otherwise the
 * first entry with the start id is the occurrence replaced by
 * [startSong] at the front. A null start removes nothing.
 */
private fun withoutStartOccurrence(
    section: List<Song>,
    startSong: Song?,
): List<Song> {
    if (startSong == null) return section
    var index = section.indexOfFirst { it === startSong }
    if (index < 0) index = section.indexOfFirst { it.id == startSong.id }
    if (index < 0) return section
    return section.filterIndexed { i, _ -> i != index }
}

/** [buildLazyQueue] without shuffle: favourites first, library order. */
fun buildOrderedSectionQueue(
    songs: List<Song>,
    startSong: Song? = null,
): List<Song> {
    val category = ContentCategory.parseStrict(startSong?.category)?.name
        ?: songs.firstNotNullOfOrNull {
            ContentCategory.parseStrict(it.category)?.name
        }
        ?: return emptyList()
    val section = withoutStartOccurrence(
        sectionSongs(songs, category), startSong,
    )
    val favourites = section.filter { it.isFavourite }
    val rest = section.filter { !it.isFavourite }
    val start = startSong?.takeIf {
        ContentCategory.parseStrict(it.category)?.name == category
    }
    return (start?.let { listOf(it) } ?: emptyList()) + favourites + rest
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
    smartShuffleEnabled: Boolean = true,
    seed: Long? = null,
): List<Song> {
    val category = defaultQueueCategory(songs, preferredSongId)
        ?: return emptyList()
    val start = songs.firstOrNull {
        it.id == preferredSongId && it.category == category
    }
    return buildLazyQueue(
        sectionSongs(songs, category), startSong = start,
        smartShuffleEnabled = smartShuffleEnabled, seed = seed,
    )
}

/**
 * An intentional list exactly as the user assembled/opened it (a
 * custom library, or the section favourites list): no category
 * filtering. [startSong] plays first; the remaining tracks keep
 * list order, or shuffle when [shuffle] is on — Smart Shuffle by
 * default, which is where its category balance matters: a mixed
 * playlist's Songs / Naat / Qawwali stay proportionally spread
 * instead of clumping, without dropping or adding any track.
 * Only the tapped occurrence is lifted out, so duplicate entries
 * survive. A non-null [seed] makes the shuffle deterministic.
 */
fun buildIntentionalListQueue(
    songs: List<Song>,
    startSong: Song? = null,
    shuffle: Boolean,
    smartShuffleEnabled: Boolean = true,
    seed: Long? = null,
): List<Song> {
    if (startSong == null) {
        return if (shuffle) {
            shuffleTier(songs, smartShuffleEnabled, seed, previous = null)
        } else {
            songs
        }
    }
    // The exact tapped occurrence wins over an earlier copy of
    // the same song; id matching is the fallback when the start
    // object came from elsewhere (a fresh library read).
    var startIndex = songs.indexOfFirst { it === startSong }
    if (startIndex < 0) {
        startIndex = songs.indexOfFirst { it.id == startSong.id }
    }
    if (startIndex < 0) {
        val rest = if (shuffle) {
            shuffleTier(songs, smartShuffleEnabled, seed, previous = startSong)
        } else {
            songs
        }
        return listOf(startSong) + rest
    }
    val rest = songs.filterIndexed { index, _ -> index != startIndex }
    return listOf(songs[startIndex]) +
        if (shuffle) {
            shuffleTier(rest, smartShuffleEnabled, seed, previous = songs[startIndex])
        } else {
            rest
        }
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
    return canInsertCategory(
        queue.map { it.category },
        song.category,
    )
}

/**
 * Strict insert boundary (v3.95): only strict-parsed
 * categories count. Two or more = the user's intentional
 * mixed list, preserved. One = only that section. Zero
 * (blank/PODCAST/corrupt only) refuses everything, so a
 * corrupt row can never launder a queue into "mixed".
 */
/** Sequential external-add filter (v4.03): first strict
 * candidate sets boundary on empty/corrupt queue; later
 * different section refused. Mixed intentional preserved. */
fun externalAddKeptIndices(
    currentCategories: List<String?>,
    candidateCategories: List<String?>,
): List<Int> {
    val boundary = currentCategories.mapNotNull {
        com.offerpk.musicdownloader.data.ContentCategory.parseStrict(it)
    }.toMutableSet()
    val kept = mutableListOf<Int>()
    candidateCategories.forEachIndexed { index, raw ->
        val wanted = com.offerpk.musicdownloader.data
            .ContentCategory.parseStrict(raw) ?: return@forEachIndexed
        if (boundary.isEmpty() || boundary.size > 1 || wanted in boundary) {
            kept += index
            boundary += wanted
        }
    }
    return kept
}

fun canInsertCategory(
    queueCategories: List<String?>,
    songCategory: String?,
): Boolean {
    val categories = queueCategories.mapNotNull {
        com.offerpk.musicdownloader.data.ContentCategory
            .parseStrict(it)
    }.toSet()
    val wanted = com.offerpk.musicdownloader.data
        .ContentCategory.parseStrict(songCategory)
        ?: return false
    return categories.size > 1 || wanted in categories
}

/**
 * Scope an externally supplied queue (Android Auto / another
 * controller) to the start track's section, unless it is tagged
 * intentional (a custom library the user opened in the car).
 * Returns the kept tracks; the start track is always kept. An
 * out-of-range [startIndex] from a head unit clamps to the
 * nearest end — the same clamp [carQueueStartIndex] applies —
 * instead of silently scoping to the first track's section
 * while the start index lands in another.
 */
fun scopeExternalQueue(
    songs: List<Song>,
    startIndex: Int,
    intentional: Boolean,
): List<Song> {
    if (intentional || songs.isEmpty()) return songs
    val start = songs[startIndex.coerceIn(0, songs.lastIndex)]
    return sectionSongs(songs, start.category)
}

/**
 * [scopeExternalQueue] for a request whose items did not all
 * resolve: [requestedIds] is the list as sent (null for a
 * non-song item, an id that no longer resolves for a deleted
 * track), [resolved] only the tracks that survived, and
 * [startIndex] indexes the REQUESTED list. Indexing the
 * resolved list with it scoped the queue to the wrong section
 * whenever an item before the start track had dropped out.
 * The section is the requested start track's; when that track
 * itself is gone, the next surviving requested track decides
 * (the same skip-forward the start index then takes), wrapping
 * to the first survivor. Intentional lists pass through.
 */
fun scopeExternalQueueForRequest(
    resolved: List<Song>,
    requestedIds: List<Long?>,
    startIndex: Int,
    intentional: Boolean,
): List<Song> {
    if (intentional || resolved.isEmpty()) return resolved
    if (requestedIds.isEmpty()) {
        return scopeExternalQueue(resolved, startIndex, intentional)
    }
    val resolvedIds = resolved.map { it.id }.toSet()
    val start = startIndex.coerceIn(0, requestedIds.lastIndex)
    val decidingId = (start..requestedIds.lastIndex)
        .firstNotNullOfOrNull { requestedIds[it]?.takeIf { id ->
            id in resolvedIds
        } }
        ?: requestedIds.firstOrNull { it != null && it in resolvedIds }
    val deciding = resolved.firstOrNull { it.id == decidingId }
        ?: resolved.first()
    return sectionSongs(resolved, deciding.category)
}
