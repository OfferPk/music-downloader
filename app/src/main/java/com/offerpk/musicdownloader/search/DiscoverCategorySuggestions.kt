package com.offerpk.musicdownloader.search

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ContentCategoryClassifier
import com.offerpk.musicdownloader.data.Song

/**
 * Separate Discover suggestions per category (v3.14).
 *
 * Before this, Discover mixed the three isolated libraries into
 * one set of sections: the top artists and favourites were picked
 * across Songs + Naat + Qawwali together, every artist was
 * searched as "<artist> songs" (so a naat khawan's section offered
 * songs), and the single trending row could carry a naat or a
 * qawwali among the songs. Playback never mixed, but the
 * suggestions did.
 *
 * Now every section belongs to exactly one category:
 *  - the top artist and the newest favourite are picked inside
 *    each category the library actually has, and searched with
 *    that category's own word ("<artist> naat", never "songs");
 *  - trending is one row per category — Songs always, Naat and
 *    Qawwali when the library holds any — with its own query;
 *  - every suggested item must classify into its section's
 *    category (see [filterDiscoverItemsForCategory]), so a naat
 *    can never appear in a Songs row or the other way round.
 *
 * A category the user has none of gets no artist/favourite/
 * trending row: Discover never pushes a section the library
 * shows no interest in. Pure and side-effect free so the plan
 * can be unit-tested without the network.
 */

/** What one Discover section is built from. */
enum class DiscoverSeedKind { ARTIST, FAVOURITE, TRENDING }

/** One planned Discover section: its category, heading and query. */
data class DiscoverSuggestionSeed(
    val category: ContentCategory,
    val kind: DiscoverSeedKind,
    /** Artist (ARTIST) or liked title (FAVOURITE); the UI
     *  builds the heading from string resources (v3.98) so
     *  Urdu mode never shows an English heading. */
    val titleArg: String? = null,
    /** Uploader for FAVOURITE; null = category name subtitle. */
    val subtitle: String? = null,
    val query: String,
)

private const val DISCOVER_UNKNOWN_ARTIST = "Unknown artist"

/** The search word that keeps an artist search in its category. */
internal fun discoverCategoryQueryWord(category: ContentCategory): String =
    when (category) {
        ContentCategory.SONGS -> "songs"
        ContentCategory.NAAT -> "naat"
        ContentCategory.QAWWALI -> "qawwali"
    }

/**
 * Plan every Discover section from the library, category by
 * category (Songs, then Naat, then Qawwali). Trashed rows never
 * seed a suggestion. Ties are broken deterministically (newest
 * track, then name) so the plan is stable between refreshes.
 */
internal fun planDiscoverSuggestionSeeds(
    songs: List<Song>,
): List<DiscoverSuggestionSeed> {
    val live = songs.filter { it.trashedAt == null }
    val seeds = mutableListOf<DiscoverSuggestionSeed>()
    for (category in ContentCategory.entries) {
        // v4.43 strict: an unknown stored category seeds
        // nothing — never Songs by default. The row stays
        // in the library untouched; it simply earns no
        // artist/favourite/trending-interest section here.
        val inCategory = live.filter {
            ContentCategory.parseStrict(it.category) == category
        }
        if (inCategory.isNotEmpty()) {
            topDiscoverArtist(inCategory)?.let { artist ->
                seeds.add(
                    DiscoverSuggestionSeed(
                        category = category,
                        kind = DiscoverSeedKind.ARTIST,
                        titleArg = artist,
                        subtitle = null,
                        query = "$artist " +
                            discoverCategoryQueryWord(category),
                    ),
                )
            }
            inCategory.filter { it.isFavourite }
                .maxWithOrNull(
                    compareBy<Song> { it.dateAdded }
                        .thenBy { it.title.lowercase() },
                )
                ?.let { favourite ->
                    val suffix = when (category) {
                        ContentCategory.SONGS -> ""
                        else -> " " + discoverCategoryQueryWord(category)
                    }
                    seeds.add(
                        DiscoverSuggestionSeed(
                            category = category,
                            kind = DiscoverSeedKind.FAVOURITE,
                            titleArg = favourite.title,
                            subtitle = favourite.uploader,
                            query = "${favourite.title} " +
                                "${favourite.uploader}$suffix",
                        ),
                    )
                }
        }
        // Trending: Songs always (an empty library still gets the
        // songs row, as before); Naat/Qawwali only when the
        // library holds some, each with its own query and row.
        if (category == ContentCategory.SONGS || inCategory.isNotEmpty()) {
            seeds.add(
                DiscoverSuggestionSeed(
                    category = category,
                    kind = DiscoverSeedKind.TRENDING,
                    titleArg = null,
                    subtitle = null,
                    query = when (category) {
                        ContentCategory.SONGS -> "trending songs"
                        ContentCategory.NAAT -> "trending naat sharif"
                        ContentCategory.QAWWALI -> "trending qawwali"
                    },
                ),
            )
        }
    }
    return seeds
}

/** Most-held artist in one category; blank/unknown never seeds. */
private fun topDiscoverArtist(songs: List<Song>): String? =
    songs.filter {
        it.uploader.isNotBlank() && it.uploader != DISCOVER_UNKNOWN_ARTIST
    }
        .groupBy { it.uploader }
        .entries
        .maxWithOrNull(
            compareBy<Map.Entry<String, List<Song>>> { it.value.size }
                .thenBy { entry ->
                    entry.value.maxOf { it.dateAdded }
                }
                .thenByDescending { it.key.lowercase() },
        )
        ?.key

/**
 * Keep only the items that belong to [category] — the same
 * classifier that files downloads. This is the hard wall between
 * the sections: a result the classifier calls Naat is dropped
 * from a Songs row even if the search returned it, and a plain
 * song is dropped from a Naat/Qawwali row.
 */
internal fun filterDiscoverItemsForCategory(
    items: List<SearchResult>,
    category: ContentCategory,
    classify: (SearchResult) -> ContentCategory = { item ->
        ContentCategoryClassifier.classify(item.title, item.artist)
    },
): List<SearchResult> = items.filter { classify(it) == category }
