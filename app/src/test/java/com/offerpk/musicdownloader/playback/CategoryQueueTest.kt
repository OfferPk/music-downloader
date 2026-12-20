package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Category queue isolation: section queues never mix Songs /
 * Naat / Qawwali; intentional lists (custom libraries) keep
 * exactly their tracks.
 */
class CategoryQueueTest {

    private fun song(
        id: Long,
        category: String,
        favourite: Boolean = false,
    ) = Song(
        id = id,
        videoId = "video$id",
        title = "Track $id",
        uploader = "Artist",
        durationSec = 180,
        filePath = "/tmp/$id.mp3",
        thumbnailPath = null,
        isFavourite = favourite,
        category = category,
    )

    private val mixed = listOf(
        song(1, "SONGS"),
        song(2, "NAAT", favourite = true),
        song(3, "QAWWALI"),
        song(4, "SONGS", favourite = true),
        song(5, "NAAT"),
        song(6, "QAWWALI", favourite = true),
    )

    @Test fun lazyQueueFromMixedLibraryIsOneSection() {
        val queue = buildLazyQueue(mixed)
        assertEquals(setOf("SONGS"), queue.map { it.category }.toSet())
        assertEquals(setOf(1L, 4L), queue.map { it.id }.toSet())
    }

    @Test fun lazyQueueStartSongScopesToItsSection() {
        val queue = buildLazyQueue(mixed, startSong = mixed[1])
        assertEquals(2L, queue.first().id)
        assertEquals(setOf("NAAT"), queue.map { it.category }.toSet())
        assertEquals(setOf(2L, 5L), queue.map { it.id }.toSet())
    }

    @Test fun orderedQueueFavouritesFirstWithinSection() {
        val queue = buildOrderedSectionQueue(mixed, startSong = mixed[4])
        assertEquals(listOf(5L, 2L), queue.map { it.id })
    }

    @Test fun defaultQueueResumesSavedSection() {
        val queue = buildDefaultSectionQueue(mixed, preferredSongId = 3L)
        assertEquals(3L, queue.first().id)
        assertEquals(setOf("QAWWALI"), queue.map { it.category }.toSet())
    }

    @Test fun defaultQueueDeletedResumeFallsBackToSongs() {
        val queue = buildDefaultSectionQueue(mixed, preferredSongId = 99L)
        assertEquals(setOf("SONGS"), queue.map { it.category }.toSet())
    }

    @Test fun defaultQueueNoSongsUsesFirstSectionOnly() {
        val naatOnly = mixed.filter { it.category != "SONGS" }
        val queue = buildDefaultSectionQueue(naatOnly, preferredSongId = null)
        assertEquals(setOf("NAAT"), queue.map { it.category }.toSet())
    }

    @Test fun defaultQueueEmptyLibraryIsEmpty() {
        assertTrue(buildDefaultSectionQueue(emptyList(), 1L).isEmpty())
        assertEquals(null, defaultQueueCategory(emptyList(), 1L))
    }

    @Test fun intentionalListKeepsMixedTracksAndOrder() {
        val queue = buildIntentionalListQueue(
            mixed, startSong = mixed[2], shuffle = false,
        )
        assertEquals(listOf(3L, 1L, 2L, 4L, 5L, 6L), queue.map { it.id })
    }

    @Test fun intentionalListShuffleKeepsEveryTrackOnce() {
        val queue = buildIntentionalListQueue(
            mixed, startSong = mixed[0], shuffle = true,
        )
        assertEquals(1L, queue.first().id)
        assertEquals(mixed.map { it.id }.toSet(), queue.map { it.id }.toSet())
        assertEquals(mixed.size, queue.size)
    }

    @Test fun insertGuardBlocksCrossSection() {
        val songsQueue = listOf(mixed[0], mixed[3])
        assertTrue(canInsertIntoQueue(songsQueue, song(7, "SONGS")))
        assertFalse(canInsertIntoQueue(songsQueue, song(8, "NAAT")))
        assertFalse(canInsertIntoQueue(songsQueue, song(9, "QAWWALI")))
    }

    @Test fun insertGuardAllowsEmptyAndIntentionalMixed() {
        assertTrue(canInsertIntoQueue(emptyList(), mixed[1]))
        assertTrue(canInsertIntoQueue(mixed, song(7, "NAAT")))
    }

    @Test fun externalQueueScopedToStartSection() {
        val scoped = scopeExternalQueue(mixed, startIndex = 1, intentional = false)
        assertEquals(listOf(2L, 5L), scoped.map { it.id })
    }

    @Test fun sectionQueuesKeepDuplicateStartCopies() {
        // The start song appears twice in the list: only its own
        // occurrence moves to the front, the other copy stays
        // queued (the old id filter dropped both, v3.34).
        val first = song(1, "SONGS")
        val second = song(1, "SONGS")
        val other = song(4, "SONGS")
        val list = listOf(first, other, second)
        val ordered = buildOrderedSectionQueue(list, startSong = first)
        assertEquals(3, ordered.size)
        assertEquals(listOf(1L, 4L, 1L), ordered.map { it.id })
        val lazy = buildLazyQueue(
            list, startSong = first, smartShuffleEnabled = false,
            seed = 7L,
        )
        assertEquals(3, lazy.size)
        assertEquals(1L, lazy.first().id)
        assertEquals(2, lazy.count { it.id == 1L })
    }

    @Test fun intentionalListLiftsTappedDuplicateOccurrence() {
        val first = song(1, "SONGS")
        val middle = song(2, "NAAT")
        val tapped = song(1, "SONGS")
        val queue = buildIntentionalListQueue(
            listOf(first, middle, tapped),
            startSong = tapped, shuffle = false,
        )
        // The tapped copy leads; the earlier copy keeps its
        // place after the middle track.
        assertTrue(queue[0] === tapped)
        assertTrue(queue[1] === first)
        assertTrue(queue[2] === middle)
    }

    @Test fun externalQueueStartIndexClampsToNearestEnd() {
        // Past-the-end start scopes to the LAST track's section
        // (the car start index clamps the same way), never
        // silently to the first track's.
        assertEquals(
            listOf(3L, 6L),
            scopeExternalQueue(mixed, startIndex = 99, intentional = false)
                .map { it.id },
        )
        assertEquals(
            listOf(1L, 4L),
            scopeExternalQueue(mixed, startIndex = -5, intentional = false)
                .map { it.id },
        )
    }

    @Test fun externalQueueScopesByRequestedListAlignment() {
        // Requested [deleted, Naat, Songs], start = Songs (index
        // 2 of the request). Indexing the resolved list with 2
        // used to scope to Naat; the requested alignment scopes
        // to Songs, the track actually asked to start.
        val resolved = listOf(mixed[1], mixed[0])
        assertEquals(
            listOf(1L),
            scopeExternalQueueForRequest(
                resolved, listOf(99L, 2L, 1L),
                startIndex = 2, intentional = false,
            ).map { it.id },
        )
        // Start track itself deleted: the next surviving
        // requested track decides the section.
        assertEquals(
            listOf(2L),
            scopeExternalQueueForRequest(
                resolved, listOf(99L, 2L, 1L),
                startIndex = 0, intentional = false,
            ).map { it.id },
        )
        // Intentional lists pass through untouched.
        assertEquals(
            listOf(2L, 1L),
            scopeExternalQueueForRequest(
                resolved, listOf(99L, 2L, 1L),
                startIndex = 2, intentional = true,
            ).map { it.id },
        )
    }

    @Test fun externalIntentionalQueueUntouched() {
        val scoped = scopeExternalQueue(mixed, startIndex = 1, intentional = true)
        assertEquals(mixed.map { it.id }, scoped.map { it.id })
    }
}
