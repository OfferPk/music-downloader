package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Smart Shuffle (v2.82): no back-to-back artist while another
 * artist remains, category balance in mixed lists, deterministic
 * seed, and the queue-isolation contract untouched.
 */
class SmartShuffleTest {

    private fun song(
        id: Long,
        artist: String,
        category: String = "SONGS",
        favourite: Boolean = false,
    ) = Song(
        id = id,
        videoId = "video$id",
        title = "Track $id",
        uploader = artist,
        durationSec = 180,
        filePath = "/music/$id.mp3",
        thumbnailPath = null,
        isFavourite = favourite,
        category = category,
    )

    private fun assertNoArtistRepeat(queue: List<Song>) {
        queue.zipWithNext().forEach { (a, b) ->
            assertNotEquals(
                "artist repeated: ${a.uploader} -> ${b.uploader}",
                a.uploader.trim().lowercase(),
                b.uploader.trim().lowercase(),
            )
        }
    }

    @Test fun noBackToBackArtistWhenFeasible() {
        val songs = listOf(
            song(1, "A"), song(2, "A"), song(3, "A"),
            song(4, "B"), song(5, "B"),
            song(6, "C"), song(7, "C"),
        )
        for (seed in 0L..30L) {
            val queue = smartShuffle(songs, seed = seed)
            assertEquals(songs.map { it.id }.toSet(), queue.map { it.id }.toSet())
            assertEquals(songs.size, queue.size)
            assertNoArtistRepeat(queue)
        }
    }

    @Test fun previousArtistNotRepeatedFirst() {
        val songs = listOf(song(1, "A"), song(2, "A"), song(3, "B"), song(4, "C"))
        for (seed in 0L..20L) {
            val queue = smartShuffle(songs, seed = seed, previous = song(9, "A"))
            assertNotEquals("A", queue.first().uploader)
            assertNoArtistRepeat(queue)
        }
    }

    @Test fun repeatOnlyWhenNoOtherArtistLeft() {
        // One artist only: every track still plays, exactly once.
        val solo = listOf(song(1, "A"), song(2, "A"), song(3, "A"))
        val queue = smartShuffle(solo, seed = 5L)
        assertEquals(setOf(1L, 2L, 3L), queue.map { it.id }.toSet())
        // Dominant artist: repeats are unavoidable, but the lone
        // other track is used as a separator in the middle, never
        // wasted at either end.
        val skewed = listOf(
            song(1, "A"), song(2, "A"), song(3, "A"), song(4, "A"),
            song(5, "B"),
        )
        val skewedQueue = smartShuffle(skewed, seed = 5L)
        val separatorAt = skewedQueue.indexOfFirst { it.id == 5L }
        assertTrue("separator wasted at an end: $separatorAt", separatorAt in 1..3)
    }

    @Test fun artistMatchingIgnoresCaseAndSpaces() {
        val songs = listOf(
            song(1, "Nusrat  Fateh Ali"), song(2, "nusrat fateh ali"),
            song(3, "Abida Parveen"), song(4, "Rahat Fateh Ali"),
        )
        for (seed in 0L..20L) {
            val queue = smartShuffle(songs, seed = seed)
            val ids = queue.map { it.id }
            assertTrue(kotlin.math.abs(ids.indexOf(1L) - ids.indexOf(2L)) > 1)
        }
    }

    @Test fun blankArtistsNeverBlockEachOther() {
        val songs = listOf(song(1, ""), song(2, "  "), song(3, ""))
        val queue = smartShuffle(songs, seed = 3L)
        assertEquals(setOf(1L, 2L, 3L), queue.map { it.id }.toSet())
    }

    @Test fun equalCategoriesAlternate() {
        val songs = (1L..6L).map { song(it, "SongArtist$it", "SONGS") } +
            (7L..12L).map { song(it, "NaatArtist$it", "NAAT") }
        for (seed in 0L..20L) {
            val queue = smartShuffle(songs, seed = seed)
            queue.zipWithNext().forEach { (a, b) ->
                assertNotEquals("seed=$seed cats=${queue.map { it.category }} artists=${queue.map { it.uploader }}", a.category, b.category)
            }
            assertEquals(6, queue.count { it.category == "SONGS" })
            assertEquals(6, queue.count { it.category == "NAAT" })
        }
    }

    @Test fun minorityCategorySpreadNotClumpedAtEnd() {
        val songs = (1L..8L).map { song(it, "SongArtist$it", "SONGS") } +
            listOf(song(9, "NaatArtist9", "NAAT"), song(10, "NaatArtist10", "NAAT"))
        val queue = smartShuffle(songs, seed = 7L)
        val naatAt = queue.mapIndexedNotNull { index, s ->
            if (s.category == "NAAT") index else null
        }
        assertEquals(2, naatAt.size)
        assertTrue("first Naat too late: $naatAt", naatAt.first() <= 3)
        assertTrue("Naat clumped: $naatAt", naatAt[1] - naatAt[0] >= 3)
    }

    @Test fun sameSeedSameOrderDifferentSeedDifferentOrder() {
        val songs = (1L..20L).map { song(it, "Artist$it") }
        assertEquals(
            smartShuffle(songs, seed = 42L).map { it.id },
            smartShuffle(songs, seed = 42L).map { it.id },
        )
        assertNotEquals(
            smartShuffle(songs, seed = 42L).map { it.id },
            smartShuffle(songs, seed = 43L).map { it.id },
        )
    }

    @Test fun emptyAndSingleUntouched() {
        assertTrue(smartShuffle(emptyList(), seed = 1L).isEmpty())
        val one = listOf(song(1, "A"))
        assertEquals(one, smartShuffle(one, seed = 1L))
    }

    @Test fun duplicatesSurviveAndSeparate() {
        val dup = song(1, "A")
        val songs = listOf(dup, dup, song(2, "B"), song(3, "C"))
        val queue = smartShuffle(songs, seed = 9L)
        assertEquals(4, queue.size)
        assertEquals(2, queue.count { it.id == 1L })
        assertNoArtistRepeat(queue)
    }

    @Test fun lazyQueueStaysOneSectionWithSmartShuffle() {
        val mixed = listOf(
            song(1, "A", "SONGS"), song(2, "B", "NAAT", favourite = true),
            song(3, "C", "QAWWALI"), song(4, "A", "SONGS", favourite = true),
            song(5, "D", "SONGS"), song(6, "E", "NAAT"),
            song(7, "F", "SONGS", favourite = true), song(8, "G", "SONGS"),
        )
        val queue = buildLazyQueue(mixed, seed = 11L)
        assertEquals(setOf("SONGS"), queue.map { it.category }.toSet())
        assertEquals(setOf(1L, 4L, 5L, 7L, 8L), queue.map { it.id }.toSet())
        // Favourites tier first, then the rest.
        assertEquals(setOf(4L, 7L), queue.take(2).map { it.id }.toSet())
        assertNoArtistRepeat(queue)
        // Deterministic through the queue builder too.
        assertEquals(queue.map { it.id }, buildLazyQueue(mixed, seed = 11L).map { it.id })
    }

    @Test fun lazyQueueStartFirstAndSeamAvoidsArtistRepeat() {
        val songs = listOf(
            song(1, "A", favourite = true), song(2, "B", favourite = true),
            song(3, "A"), song(4, "C"), song(5, "A"),
        )
        for (seed in 0L..20L) {
            val queue = buildLazyQueue(songs, startSong = songs[0], seed = seed)
            assertEquals(1L, queue.first().id)
            assertNoArtistRepeat(queue)
        }
    }

    @Test fun intentionalMixedListBalancedAndComplete() {
        val songs = (1L..4L).map { song(it, "SongArtist$it", "SONGS") } +
            (5L..8L).map { song(it, "NaatArtist$it", "NAAT") } +
            (9L..12L).map { song(it, "QawwaliArtist$it", "QAWWALI") }
        val queue = buildIntentionalListQueue(
            songs, startSong = songs[0], shuffle = true, seed = 13L,
        )
        assertEquals(1L, queue.first().id)
        assertEquals(songs.map { it.id }.toSet(), queue.map { it.id }.toSet())
        // No category runs three in a row in a balanced mix.
        queue.windowed(3).forEach { window ->
            assertTrue(window.map { it.category }.toSet().size > 1)
        }
        assertNoArtistRepeat(queue)
    }

    @Test fun smartOffPlainShuffleStillSeedDeterministic() {
        val songs = (1L..12L).map { song(it, "Artist$it") }
        val a = buildIntentionalListQueue(
            songs, shuffle = true, smartShuffleEnabled = false, seed = 7L,
        )
        val b = buildIntentionalListQueue(
            songs, shuffle = true, smartShuffleEnabled = false, seed = 7L,
        )
        assertEquals(a.map { it.id }, b.map { it.id })
        assertEquals(songs.map { it.id }.toSet(), a.map { it.id }.toSet())
    }

    @Test fun seedParsing() {
        assertEquals(42L, parseSmartShuffleSeed("42"))
        assertEquals(-7L, parseSmartShuffleSeed(" -7 "))
        assertEquals(DEFAULT_SMART_SHUFFLE_SEED, parseSmartShuffleSeed("20261218"))
        assertNull(parseSmartShuffleSeed(""))
        assertNull(parseSmartShuffleSeed("abc"))
        assertNull(parseSmartShuffleSeed("12a"))
        assertNull(parseSmartShuffleSeed("1234567890123456789"))
        assertNull(parseSmartShuffleSeed("-"))
    }
}
