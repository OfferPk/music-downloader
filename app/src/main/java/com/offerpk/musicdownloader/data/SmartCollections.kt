package com.offerpk.musicdownloader.data

/**
 * Listening stats + smart collections (v2.58).
 *
 * Pure ranking/filtering over the songs already in the library —
 * no extra queries and no stored collection rows, so a collection
 * can never go stale or disagree with the library. Every result
 * is scoped to exactly one section ([ContentCategory]): Songs,
 * Naat and Qawwali are ranked and counted separately, and a
 * collection's Play All therefore only ever queues that section.
 *
 * Play history starts at v2.58 ([Song.playCount] /
 * [Song.lastPlayedAt]); older listening was never recorded, so an
 * upgraded library honestly shows everything as never played
 * until it is played again.
 */
enum class SmartCollectionKind {
    RECENTLY_PLAYED,
    MOST_PLAYED,
    NEVER_PLAYED,
    RECENTLY_ADDED,
}

/** One ranked collection for one section, with its totals. */
data class SmartCollection(
    val kind: SmartCollectionKind,
    val category: ContentCategory,
    val songs: List<Song>,
) {
    val count: Int get() = songs.size

    /** Sum of track lengths, seconds; bad/unknown lengths count 0. */
    val totalDurationSec: Long
        get() = songs.sumOf { it.durationSec.coerceAtLeast(0L) }

    /** Sum of play counts; a corrupt negative counts as 0. */
    val totalPlays: Long
        get() = songs.sumOf { it.playCount.coerceAtLeast(0).toLong() }
}

/** Listening totals for one section. */
data class ListeningStats(
    val category: ContentCategory,
    val totalTracks: Int,
    val totalDurationSec: Long,
    val totalPlays: Long,
    val playedTracks: Int,
    val neverPlayedTracks: Int,
    val favouriteTracks: Int,
    /** Most recent play in this section, null if none recorded. */
    val lastPlayedAt: Long?,
)

object SmartCollections {

    /** A track counts as played if either stat says so. */
    fun isPlayed(song: Song): Boolean =
        song.playCount > 0 || (song.lastPlayedAt ?: 0L) > 0L

    /** Only [category]'s tracks — the isolation boundary. */
    fun inSection(songs: List<Song>, category: ContentCategory): List<Song> =
        songs.filter { it.category == category.name }

    fun stats(songs: List<Song>, category: ContentCategory): ListeningStats {
        val section = inSection(songs, category)
        val played = section.count { isPlayed(it) }
        return ListeningStats(
            category = category,
            totalTracks = section.size,
            totalDurationSec = section.sumOf {
                it.durationSec.coerceAtLeast(0L)
            },
            totalPlays = section.sumOf {
                it.playCount.coerceAtLeast(0).toLong()
            },
            playedTracks = played,
            neverPlayedTracks = section.size - played,
            favouriteTracks = section.count { it.isFavourite },
            lastPlayedAt = section.mapNotNull { it.lastPlayedAt }
                .filter { it > 0L }
                .maxOrNull(),
        )
    }

    /** All four collections for [category], in display order. */
    fun collections(
        songs: List<Song>,
        category: ContentCategory,
    ): List<SmartCollection> =
        SmartCollectionKind.entries.map { collection(songs, category, it) }

    fun collection(
        songs: List<Song>,
        category: ContentCategory,
        kind: SmartCollectionKind,
    ): SmartCollection {
        val section = inSection(songs, category)
        val ranked = when (kind) {
            SmartCollectionKind.RECENTLY_PLAYED -> section
                .filter { (it.lastPlayedAt ?: 0L) > 0L }
                .sortedWith(
                    compareByDescending<Song> { it.lastPlayedAt ?: 0L }
                        .thenByDescending { it.playCount }
                        .thenByDescending { it.dateAdded }
                        .thenBy {
                            com.offerpk.musicdownloader.ui
                                .naturalSortKey(it.title)
                        }
                        .thenBy { it.id },
                )
            SmartCollectionKind.MOST_PLAYED -> section
                .filter { it.playCount > 0 }
                .sortedWith(
                    compareByDescending<Song> { it.playCount }
                        .thenByDescending { it.lastPlayedAt ?: 0L }
                        .thenBy {
                            com.offerpk.musicdownloader.ui
                                .naturalSortKey(it.title)
                        }
                        .thenBy { it.id },
                )
            // Oldest first: the tracks waiting longest surface
            // first, which is the point of a never-played list.
            // (Recently Added already covers newest-first.)
            SmartCollectionKind.NEVER_PLAYED -> section
                .filterNot { isPlayed(it) }
                .sortedWith(
                    compareBy<Song> { it.dateAdded }
                        .thenBy {
                            com.offerpk.musicdownloader.ui
                                .naturalSortKey(it.title)
                        }
                        .thenBy { it.id },
                )
            SmartCollectionKind.RECENTLY_ADDED -> section
                .sortedWith(
                    compareByDescending<Song> { it.dateAdded }
                        .thenBy {
                            com.offerpk.musicdownloader.ui
                                .naturalSortKey(it.title)
                        }
                        .thenBy { it.id },
                )
        }
        return SmartCollection(kind = kind, category = category, songs = ranked)
    }
}
