package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.88 voice media search: the queue is always the top
 * hit's own section — Songs/Naat/Qawwali never mix, and a
 * filler-only or unmatched query queues nothing.
 */
class MediaSearchPolicyTest {

    private fun song(id: Long, category: String, title: String) = Song(
        id = id,
        videoId = "video$id",
        title = title,
        uploader = "Artist",
        durationSec = 180,
        filePath = "/tmp/$id.mp3",
        thumbnailPath = null,
        isFavourite = false,
        dateAdded = id * 1000,
        favoritedAt = null,
        category = category,
    )

    private val mixed = listOf(
        song(1, "SONGS", "Dil Diyan Gallan"),
        song(2, "NAAT", "Ya Nabi Salam Alaika"),
        song(3, "QAWWALI", "Tumhe Dillagi"),
        song(4, "SONGS", "Gallan Goodiyaan"),
        song(5, "NAAT", "Mustafa Jane Rehmat"),
        song(6, "QAWWALI", "Dillagi Live"),
    )

    @Test fun naatHintQueuesNaatOnly() {
        val queue = MediaSearchPolicy.queueForSearch(
            mixed, "play naat Ya Nabi", seed = 7L,
        )
        assertEquals(2L, queue.first().id)
        assertEquals(setOf("NAAT"), queue.map { it.category }.toSet())
    }

    @Test fun topHitSectionScopesQueueWithoutHint() {
        val queue = MediaSearchPolicy.queueForSearch(
            mixed, "Tumhe Dillagi", seed = 7L,
        )
        assertEquals(3L, queue.first().id)
        assertEquals(setOf("QAWWALI"), queue.map { it.category }.toSet())
    }

    @Test fun noMatchQueuesNothing() {
        assertTrue(
            MediaSearchPolicy.queueForSearch(
                mixed, "play zzzqqq", seed = 7L,
            ).isEmpty(),
        )
    }

    @Test fun fillerOnlyQueuesNothing() {
        assertTrue(
            MediaSearchPolicy.queueForSearch(
                mixed, "play music", seed = 7L,
            ).isEmpty(),
        )
    }

    @Test fun queryExtrasPrecedence() {
        assertEquals(
            "dil diyan",
            MediaSearchPolicy.queryFromExtras(" dil diyan ", "T", "A"),
        )
        assertEquals(
            "Title Artist",
            MediaSearchPolicy.queryFromExtras(" ", "Title", "Artist"),
        )
        assertEquals(
            "Title",
            MediaSearchPolicy.queryFromExtras(null, "Title", null),
        )
        assertNull(MediaSearchPolicy.queryFromExtras(null, " ", null))
        assertNull(MediaSearchPolicy.queryFromExtras("", null, null))
    }
}
