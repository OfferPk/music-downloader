package com.offerpk.musicdownloader.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Up Next search (v3.78): display-only filtering whose
 * rows carry their real queue index, drag off while a
 * search hides neighbours, arrows by real position.
 */
class QueueSearchPolicyTest {

    private data class Track(
        val title: String,
        val uploader: String,
        val album: String? = null,
        val genre: String? = null,
    )

    // Playing index 2, so upcoming queue indices are 3..7.
    private val currentIndex = 2
    private val upcoming = listOf(
        Track("Pehla Geet", "Ali Raza", "Album One", "Pop"),
        Track("Doosra Geet", "Sara Khan", "Album Two", "Folk"),
        Track("Teesra Geet", "Ali Raza", "Album Three", "Pop"),
        Track("چوتھا گیت", "Ustad Noor", null, "Classical"),
        Track("Pehla Geet", "Ali Raza", "Album One", "Pop"),
    )

    private fun rows(query: String) =
        QueueSearchPolicy.displayRows(
            upcoming = upcoming,
            currentIndex = currentIndex,
            query = query,
        ) { track ->
            listOf(
                track.title,
                track.uploader,
                track.album,
                track.genre,
            )
        }

    @Test fun blankQueryShowsEveryRowAtRealQueueIndex() {
        for (query in listOf("", "   ")) {
            val result = rows(query)
            assertEquals(upcoming, result.map { it.item })
            assertEquals(
                listOf(3, 4, 5, 6, 7),
                result.map { it.queueIndex },
            )
        }
    }

    @Test fun filteredRowKeepsRealQueueIndexNotDisplayIndex() {
        // Only the third upcoming track matches: it is the
        // first (only) displayed row, but its queue index
        // stays 5, so tap/arrows/remove hit the real row.
        val result = rows("teesra")
        assertEquals(1, result.size)
        assertEquals(5, result.single().queueIndex)
        assertEquals("Teesra Geet", result.single().item.title)
    }

    @Test fun searchIsCaseInsensitiveAcrossFields() {
        assertEquals(
            listOf(3, 5, 7),
            rows("ALI RAZA").map { it.queueIndex },
        )
        assertEquals(
            listOf(4),
            rows("album two").map { it.queueIndex },
        )
        assertEquals(
            listOf(6),
            rows("classical").map { it.queueIndex },
        )
        // Words may come from different fields of one track.
        assertEquals(
            listOf(4),
            rows("sara folk").map { it.queueIndex },
        )
        // A word no single track carries together matches
        // nothing, even though each word exists somewhere.
        assertTrue(rows("sara pop").isEmpty())
    }

    @Test fun urduQueryMatchesUrduTitle() {
        val result = rows("چوتھا")
        assertEquals(listOf(6), result.map { it.queueIndex })
    }

    @Test fun duplicatesKeepDistinctQueueIndices() {
        // Same track queued twice: both rows show, each
        // with its own real index.
        assertEquals(
            listOf(3, 7),
            rows("pehla").map { it.queueIndex },
        )
    }

    @Test fun noMatchIsEmptyAndUpcomingUnchanged() {
        val before = upcoming.toList()
        assertTrue(rows("bilkul nahi milega").isEmpty())
        assertEquals(before, upcoming)
        // Filtering never reorders or trims the real list:
        // a blank query afterwards shows all rows again.
        rows("ali")
        assertEquals(5, rows("").size)
    }

    @Test fun searchOnlyReadsThisQueuesUpcoming() {
        // A track that is not in this queue's upcoming list
        // can never appear, whatever the query — search
        // pulls nothing in from the library or another
        // section, so categories never mix through it.
        val naatUpcoming = listOf(
            Track("Naat Sharif", "Qari Sahib"),
            Track("Hamd Bari", "Qari Sahib"),
        )
        val result = QueueSearchPolicy.displayRows(
            upcoming = naatUpcoming,
            currentIndex = 0,
            query = "pehla geet",
        ) { listOf(it.title, it.uploader) }
        assertTrue(result.isEmpty())
        val own = QueueSearchPolicy.displayRows(
            upcoming = naatUpcoming,
            currentIndex = 0,
            query = "qari",
        ) { listOf(it.title, it.uploader) }
        assertEquals(listOf(1, 2), own.map { it.queueIndex })
    }

    @Test fun dragOffOnlyWhileSearchActive() {
        assertTrue(QueueSearchPolicy.dragEnabled(""))
        assertTrue(QueueSearchPolicy.dragEnabled("   "))
        assertFalse(QueueSearchPolicy.dragEnabled("ali"))
        assertFalse(QueueSearchPolicy.dragEnabled(" ali "))
        assertFalse(QueueSearchPolicy.isActive("  "))
        assertTrue(QueueSearchPolicy.isActive("a"))
    }

    @Test fun arrowsFollowRealPositionNotFilteredPosition() {
        // First upcoming track cannot move up; a later
        // track shown first by a filter still can, because
        // its real neighbour above exists in the queue.
        assertFalse(
            QueueSearchPolicy.canMoveUp(3, currentIndex),
        )
        assertTrue(
            QueueSearchPolicy.canMoveUp(5, currentIndex),
        )
        // Last upcoming track cannot move down; the track
        // before it can, even if a filter hides the last.
        assertFalse(
            QueueSearchPolicy.canMoveDown(
                7, currentIndex, upcoming.size,
            ),
        )
        assertTrue(
            QueueSearchPolicy.canMoveDown(
                6, currentIndex, upcoming.size,
            ),
        )
        // Playing/history rows never move either way.
        assertFalse(
            QueueSearchPolicy.canMoveUp(2, currentIndex),
        )
        assertFalse(
            QueueSearchPolicy.canMoveDown(
                2, currentIndex, upcoming.size,
            ),
        )
        assertFalse(
            QueueSearchPolicy.canMoveDown(3, currentIndex, 0),
        )
    }
}
