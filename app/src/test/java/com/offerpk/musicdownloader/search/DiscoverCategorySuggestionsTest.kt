package com.offerpk.musicdownloader.search

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoverCategorySuggestionsTest {

    private fun song(
        id: String,
        title: String = "Title $id",
        uploader: String = "Artist $id",
        category: ContentCategory = ContentCategory.SONGS,
        favourite: Boolean = false,
        dateAdded: Long = 1_000L,
        trashedAt: Long? = null,
    ) = Song(
        videoId = id,
        title = title,
        uploader = uploader,
        durationSec = 200L,
        filePath = "/tmp/$id.mp3",
        thumbnailPath = null,
        isFavourite = favourite,
        dateAdded = dateAdded,
        category = category.name,
        trashedAt = trashedAt,
    )

    private fun result(
        id: String,
        title: String,
        artist: String = "Someone",
        views: Long? = 2_000_000L,
    ) = SearchResult(
        videoId = id,
        title = title,
        artist = artist,
        durationSec = 200L,
        thumbnailUrl = null,
        viewCount = views,
    )

    @Test fun emptyLibraryOnlySongsTrending() {
        val seeds = planDiscoverSuggestionSeeds(emptyList())
        assertEquals(1, seeds.size)
        assertEquals(ContentCategory.SONGS, seeds[0].category)
        assertEquals(DiscoverSeedKind.TRENDING, seeds[0].kind)
        assertEquals("New & trending", seeds[0].title)
    }

    @Test fun naatSectionsAreSeparateAndSearchedAsNaat() {
        val seeds = planDiscoverSuggestionSeeds(
            listOf(
                song("s1", uploader = "Atif Aslam"),
                song(
                    "n1", title = "Madina Madina",
                    uploader = "Owais Raza Qadri",
                    category = ContentCategory.NAAT,
                    favourite = true, dateAdded = 2_000L,
                ),
                song(
                    "n2", title = "Ya Nabi Salam",
                    uploader = "Owais Raza Qadri",
                    category = ContentCategory.NAAT,
                ),
            ),
        )
        val naat = seeds.filter { it.category == ContentCategory.NAAT }
        assertEquals(3, naat.size)
        val artist = naat.first { it.kind == DiscoverSeedKind.ARTIST }
        assertEquals("Owais Raza Qadri naat", artist.query)
        val favourite = naat.first { it.kind == DiscoverSeedKind.FAVOURITE }
        assertTrue(favourite.query.endsWith(" naat"))
        val trending = naat.first { it.kind == DiscoverSeedKind.TRENDING }
        assertEquals("New & trending Naat", trending.title)
        assertEquals("trending naat sharif", trending.query)
        // The songs artist row is its own, searched as songs.
        val songsArtist = seeds.first {
            it.category == ContentCategory.SONGS &&
                it.kind == DiscoverSeedKind.ARTIST
        }
        assertEquals("Atif Aslam songs", songsArtist.query)
        // No qawwali in the library: no qawwali row is pushed.
        assertTrue(seeds.none { it.category == ContentCategory.QAWWALI })
    }

    @Test fun qawwaliArtistCountedOnlyInsideQawwali() {
        val seeds = planDiscoverSuggestionSeeds(
            listOf(
                song("s1", uploader = "Shared Voice"),
                song("s2", uploader = "Song Singer"),
                song("s3", uploader = "Song Singer"),
                song(
                    "q1", uploader = "Shared Voice",
                    category = ContentCategory.QAWWALI,
                ),
                song(
                    "q2", uploader = "Shared Voice",
                    category = ContentCategory.QAWWALI,
                ),
                song(
                    "q3", uploader = "Shared Voice",
                    category = ContentCategory.QAWWALI,
                ),
            ),
        )
        val songsArtist = seeds.first {
            it.category == ContentCategory.SONGS &&
                it.kind == DiscoverSeedKind.ARTIST
        }
        // Shared Voice has 3 qawwali but only 1 song: the Songs
        // row belongs to the singer with 2 songs.
        assertEquals("Song Singer songs", songsArtist.query)
        val qawwaliArtist = seeds.first {
            it.category == ContentCategory.QAWWALI &&
                it.kind == DiscoverSeedKind.ARTIST
        }
        assertEquals("Shared Voice qawwali", qawwaliArtist.query)
        assertTrue(
            seeds.any {
                it.category == ContentCategory.QAWWALI &&
                    it.kind == DiscoverSeedKind.TRENDING &&
                    it.query == "trending qawwali"
            },
        )
    }

    @Test fun trashedAndUnknownNeverSeed() {
        val seeds = planDiscoverSuggestionSeeds(
            listOf(
                song(
                    "n1", uploader = "Owais Raza Qadri",
                    category = ContentCategory.NAAT,
                    favourite = true, trashedAt = 5_000L,
                ),
                song("s1", uploader = "Unknown artist"),
                song("s2", uploader = "  "),
            ),
        )
        // Only trashed naat: no naat row at all.
        assertTrue(seeds.none { it.category == ContentCategory.NAAT })
        // Unknown/blank uploaders seed no artist row.
        assertTrue(seeds.none { it.kind == DiscoverSeedKind.ARTIST })
        assertEquals(1, seeds.size)
    }

    @Test fun newestFavouritePerCategory() {
        val seeds = planDiscoverSuggestionSeeds(
            listOf(
                song(
                    "n1", title = "Old Naat", uploader = "Khawan A",
                    category = ContentCategory.NAAT,
                    favourite = true, dateAdded = 1_000L,
                ),
                song(
                    "n2", title = "New Naat", uploader = "Khawan B",
                    category = ContentCategory.NAAT,
                    favourite = true, dateAdded = 9_000L,
                ),
                song(
                    "s1", title = "Fav Song", uploader = "Singer",
                    favourite = true, dateAdded = 5_000L,
                ),
            ),
        )
        val naatFav = seeds.first {
            it.category == ContentCategory.NAAT &&
                it.kind == DiscoverSeedKind.FAVOURITE
        }
        assertEquals("Because you liked New Naat", naatFav.title)
        val songFav = seeds.first {
            it.category == ContentCategory.SONGS &&
                it.kind == DiscoverSeedKind.FAVOURITE
        }
        assertEquals("Fav Song Singer", songFav.query)
    }

    @Test fun itemFilterIsAHardCategoryWall() {
        val items = listOf(
            result("a", "Dil Diyan Gallan"),
            result("b", "Naat Sharif - Madina Madina"),
            result("c", "Qawwali Night Live"),
        )
        assertEquals(
            listOf("a"),
            filterDiscoverItemsForCategory(
                items, ContentCategory.SONGS,
            ).map { it.videoId },
        )
        assertEquals(
            listOf("b"),
            filterDiscoverItemsForCategory(
                items, ContentCategory.NAAT,
            ).map { it.videoId },
        )
        assertEquals(
            listOf("c"),
            filterDiscoverItemsForCategory(
                items, ContentCategory.QAWWALI,
            ).map { it.videoId },
        )
    }

    @Test fun trendingRowsNeverMixCategories() {
        val items = listOf(
            result("a", "Trending Hindi Song", views = 5_000_000L),
            result("b", "Naat Sharif", views = 9_000_000L),
            result("c", "Best Qawwali", views = 8_000_000L),
            result("d", "Small Naat", views = 10L),
        )
        assertEquals(
            listOf("a"),
            filterTrendingResults(
                items, hindiUrduOnly = false,
                category = ContentCategory.SONGS,
            ).map { it.videoId },
        )
        assertEquals(
            listOf("b"),
            filterTrendingResults(
                items, hindiUrduOnly = false,
                category = ContentCategory.NAAT,
            ).map { it.videoId },
        )
        assertEquals(
            listOf("c"),
            filterTrendingResults(
                items, hindiUrduOnly = true,
                category = ContentCategory.QAWWALI,
            ).map { it.videoId },
        )
    }

    @Test fun artistTieBreakIsDeterministic() {
        val seeds = planDiscoverSuggestionSeeds(
            listOf(
                song("s1", uploader = "Beta", dateAdded = 1_000L),
                song("s2", uploader = "Alpha", dateAdded = 2_000L),
            ),
        )
        val artist = seeds.first { it.kind == DiscoverSeedKind.ARTIST }
        // Equal counts: the artist with the newest track wins,
        // the same on every refresh.
        assertEquals("Alpha songs", artist.query)
    }
}
