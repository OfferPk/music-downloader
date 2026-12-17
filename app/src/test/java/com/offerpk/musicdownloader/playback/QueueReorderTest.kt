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

    // Edge auto-scroll (v2.26): viewport 0..1000, 100px edge zones,
    // fastest 10px per frame.
    private fun autoScroll(centreY: Float) = queueAutoScrollSpeedPxPerFrame(
        draggedCentreYPx = centreY,
        viewportStartPx = 0,
        viewportEndPx = 1000,
        edgeZonePx = 100f,
        maxSpeedPxPerFrame = 10f,
    )

    @Test fun autoScrollStillInMiddleAndAtZoneBoundary() {
        assertEquals(0f, autoScroll(500f), 0.001f)
        assertEquals(0f, autoScroll(100f), 0.001f)
        assertEquals(0f, autoScroll(900f), 0.001f)
    }

    @Test fun autoScrollSpeedGrowsTowardsBottomEdge() {
        // Halfway into the bottom zone: half speed, scrolling down.
        assertEquals(5f, autoScroll(950f), 0.001f)
        assertEquals(10f, autoScroll(1000f), 0.001f)
        // Past the edge (finger dragged off the list): still capped.
        assertEquals(10f, autoScroll(1200f), 0.001f)
    }

    @Test fun autoScrollSpeedGrowsTowardsTopEdge() {
        assertEquals(-5f, autoScroll(50f), 0.001f)
        assertEquals(-10f, autoScroll(0f), 0.001f)
        assertEquals(-10f, autoScroll(-200f), 0.001f)
    }

    @Test fun autoScrollZonesCapAtHalfAShortViewport() {
        // Viewport only 120px tall: zones cap at 60px, so the exact
        // middle stays still instead of both zones overlapping.
        fun speed(centreY: Float) = queueAutoScrollSpeedPxPerFrame(
            draggedCentreYPx = centreY,
            viewportStartPx = 0,
            viewportEndPx = 120,
            edgeZonePx = 100f,
            maxSpeedPxPerFrame = 10f,
        )
        assertEquals(0f, speed(60f), 0.001f)
        assertEquals(-5f, speed(30f), 0.001f)
        assertEquals(5f, speed(90f), 0.001f)
    }

    @Test fun autoScrollOffWhenUnmeasured() {
        assertEquals(
            0f,
            queueAutoScrollSpeedPxPerFrame(950f, 0, 0, 100f, 10f),
            0.001f,
        )
        assertEquals(
            0f,
            queueAutoScrollSpeedPxPerFrame(950f, 0, 1000, 0f, 10f),
            0.001f,
        )
        assertEquals(
            0f,
            queueAutoScrollSpeedPxPerFrame(950f, 0, 1000, 100f, 0f),
            0.001f,
        )
    }

    @Test fun autoScrollFramesSwapThroughSameClampedPath() {
        // Simulate the UI loop: each frame the list scrolls 30px and
        // that amount is added to the drag offset. Holding the row
        // at the bottom edge must walk it to the queue end in order
        // and stop there, offset clamped to half a row.
        var index = 3
        var offset = 0f
        val moves = mutableListOf<Pair<Int, Int>>()
        repeat(20) {
            val s = step(index, offset + 30f)
            index = s.newIndex
            offset = s.remainingOffsetPx
            moves += s.moves
        }
        assertEquals(5, index)
        assertEquals(50f, offset)
        assertEquals(listOf(3 to 4, 4 to 5), moves)
    }

    @Test fun autoScrollUpFramesStopAfterPlayingTrack() {
        // Same simulation upwards: the row walks to the first Up
        // Next slot and can never cross into the playing track (1)
        // or the played history before it.
        var index = 4
        var offset = 0f
        val moves = mutableListOf<Pair<Int, Int>>()
        repeat(20) {
            val s = step(index, offset - 30f)
            index = s.newIndex
            offset = s.remainingOffsetPx
            moves += s.moves
        }
        assertEquals(2, index)
        assertEquals(-50f, offset)
        assertEquals(listOf(4 to 3, 3 to 2), moves)
    }
}
