package com.offerpk.musicdownloader.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class QueueReorderTest {
    // Queue of 6, playing index 1: movable range is 2..5.
    private fun step(index: Int, offset: Float) =
        queueDragStep(index, offset, rowHeightPx = 100, firstMovableIndex = 2, lastMovableIndex = 5)

    @Test fun smallDragDoesNotSwap() {
        val s = step(3, 49f)
        assertEquals(3, s.newIndex)
        assertEquals(49f, s.remainingOffsetPx)
        assertEquals(emptyList<Pair<Int, Int>>(), s.moves)
    }

    @Test fun dragDownPastHalfRowSwapsOnce() {
        val s = step(3, 60f)
        assertEquals(4, s.newIndex)
        assertEquals(-40f, s.remainingOffsetPx)
        assertEquals(listOf(3 to 4), s.moves)
    }

    @Test fun dragUpPastHalfRowSwapsOnce() {
        val s = step(3, -60f)
        assertEquals(2, s.newIndex)
        assertEquals(40f, s.remainingOffsetPx)
        assertEquals(listOf(3 to 2), s.moves)
    }

    @Test fun fastDragSwapsSeveralRowsInOrder() {
        val s = step(2, 260f)
        assertEquals(5, s.newIndex)
        assertEquals(listOf(2 to 3, 3 to 4, 4 to 5), s.moves)
    }

    @Test fun dragUpCannotCrossPlayingTrack() {
        // First movable track dragged far up: no move into index 1
        // (the playing track), offset clamped to half a row.
        val s = step(2, -500f)
        assertEquals(2, s.newIndex)
        assertEquals(-50f, s.remainingOffsetPx)
        assertEquals(emptyList<Pair<Int, Int>>(), s.moves)
    }

    @Test fun dragDownStopsAtQueueEnd() {
        val s = step(5, 500f)
        assertEquals(5, s.newIndex)
        assertEquals(50f, s.remainingOffsetPx)
        assertEquals(emptyList<Pair<Int, Int>>(), s.moves)
    }

    @Test fun playingOrPlayedTrackNeverMoves() {
        assertEquals(emptyList<Pair<Int, Int>>(), step(1, 300f).moves)
        assertEquals(emptyList<Pair<Int, Int>>(), step(0, 300f).moves)
    }

    @Test fun unmeasuredRowDoesNotSwap() {
        val s = queueDragStep(3, 300f, rowHeightPx = 0, firstMovableIndex = 2, lastMovableIndex = 5)
        assertEquals(3, s.newIndex)
        assertEquals(emptyList<Pair<Int, Int>>(), s.moves)
    }
}
