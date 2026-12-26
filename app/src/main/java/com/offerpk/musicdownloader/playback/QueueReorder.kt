package com.offerpk.musicdownloader.playback

/**
 * One step of a queue drag: the queue index the dragged track ends
 * up at, the drag offset left over after any swaps, and the
 * (from, to) moves to apply, in order, through the same
 * moveQueueItem path the up/down arrows use.
 */
data class QueueDragStep(
    val newIndex: Int,
    val remainingOffsetPx: Float,
    val moves: List<Pair<Int, Int>>,
)

/**
 * Pure drag-to-reorder maths for the Up Next list.
 *
 * [draggingIndex] is a queue index (not an Up Next position);
 * [firstMovableIndex] is the first index after the playing track
 * and [lastMovableIndex] the last queue index, so a drag can never
 * move a track into, or past, the playing track — the current
 * track and everything already played stay exactly where they are.
 *
 * While the finger has travelled more than half a row past a
 * neighbour, swap with that neighbour and take one row height off
 * the offset, so the dragged row stays under the finger. At either
 * end of the movable range the offset is clamped to half a row, so
 * the row cannot be dragged away from the list.
 */
fun queueDragStep(
    draggingIndex: Int,
    offsetPx: Float,
    rowHeightPx: Int,
    firstMovableIndex: Int,
    lastMovableIndex: Int,
): QueueDragStep {
    if (rowHeightPx <= 0 ||
        draggingIndex !in firstMovableIndex..lastMovableIndex
    ) {
        return QueueDragStep(draggingIndex, 0f, emptyList())
    }
    var index = draggingIndex
    var offset = offsetPx
    val moves = mutableListOf<Pair<Int, Int>>()
    val halfRow = rowHeightPx / 2f
    while (offset > halfRow && index < lastMovableIndex) {
        moves += index to index + 1
        index++
        offset -= rowHeightPx
    }
    while (offset < -halfRow && index > firstMovableIndex) {
        moves += index to index - 1
        index--
        offset += rowHeightPx
    }
    if (index == lastMovableIndex) offset = offset.coerceAtMost(halfRow)
    if (index == firstMovableIndex) offset = offset.coerceAtLeast(-halfRow)
    return QueueDragStep(index, offset, moves)
}

/**
 * Edge auto-scroll speed (px per frame) for a queue drag.
 *
 * While the centre of the dragged row sits inside the top or bottom
 * [edgeZonePx] of the list viewport, the list scrolls that way so a
 * long Up Next queue can be reordered past the visible rows without
 * letting go. The speed grows with how deep into the edge zone the
 * row is — gentle at the zone boundary, [maxSpeedPxPerFrame] at (or
 * past) the viewport edge — and is zero in the middle of the list.
 *
 * Sign convention matches LazyListState.scrollBy: positive reveals
 * later tracks (scroll down), negative reveals earlier ones. The
 * caller adds the amount actually scrolled to the drag offset and
 * runs it through [queueDragStep], so auto-scroll swaps go through
 * exactly the same clamped path as finger movement: the playing
 * track and played history can never be crossed, and at either end
 * of the queue the scroll simply runs out.
 */
/**
 * Drop-tick policy for a queue drag (v3.74).
 *
 * Drag start and every swap already tick; the drop ticks
 * too when the row lands in a new place (v3.72). But a
 * fast drag's final swap can land a few milliseconds
 * before the finger lifts, and then swap-tick + drop-tick
 * arrive as one doubled buzz that reads as a glitch, not
 * as two events. The drop tick is therefore suppressed
 * when the last tick (start or swap) is younger than
 * [DUPLICATE_TICK_WINDOW_MS]; a drop at or past the
 * window still confirms exactly as before. A drop back
 * at the start index never ticks, and a cancel never
 * reaches this policy.
 */
object QueueDropTickPolicy {

    /** Ticks closer than this read as one duplicated buzz. */
    const val DUPLICATE_TICK_WINDOW_MS: Long = 120L

    /**
     * True when dropping at [endIndex] (drag began at
     * [startIndex]) should tick, given the last tick at
     * [lastTickAtMs] (null = none this drag) and now
     * [nowMs], both on the same monotonic clock. A clock
     * reading before the last tick is treated as inside
     * the window (suppress), never as a long gap.
     */
    fun shouldTickOnDrop(
        startIndex: Int?,
        endIndex: Int?,
        lastTickAtMs: Long?,
        nowMs: Long,
    ): Boolean {
        if (startIndex == null || endIndex == null) return false
        if (endIndex == startIndex) return false
        if (lastTickAtMs == null) return true
        return nowMs - lastTickAtMs >= DUPLICATE_TICK_WINDOW_MS
    }
}

fun queueAutoScrollSpeedPxPerFrame(
    draggedCentreYPx: Float,
    viewportStartPx: Int,
    viewportEndPx: Int,
    edgeZonePx: Float,
    maxSpeedPxPerFrame: Float,
): Float {
    val viewportHeightPx = viewportEndPx - viewportStartPx
    if (viewportHeightPx <= 0 || edgeZonePx <= 0f ||
        maxSpeedPxPerFrame <= 0f
    ) {
        return 0f
    }
    // On a short viewport the two zones would overlap and even the
    // middle would scroll; cap each zone at half the viewport.
    val zonePx = minOf(edgeZonePx, viewportHeightPx / 2f)
    val topPenetration =
        (viewportStartPx + zonePx - draggedCentreYPx) / zonePx
    if (topPenetration > 0f) {
        return -maxSpeedPxPerFrame * topPenetration.coerceAtMost(1f)
    }
    val bottomPenetration =
        (draggedCentreYPx - (viewportEndPx - zonePx)) / zonePx
    if (bottomPenetration > 0f) {
        return maxSpeedPxPerFrame * bottomPenetration.coerceAtMost(1f)
    }
    return 0f
}

/**
 * Play-intent truth for a queue rebuild (v3.75): shuffle
 * toggle and Stop Auto-DJ rebuild the live queue, and the
 * rebuild must preserve what the user wants, not what the
 * player momentarily reports. Buffering or audio-focus
 * paused means isPlaying=false while playWhenReady=true —
 * rebuilding from isPlaying paused the music by itself.
 * An ended queue never restarts from an edit.
 */
object QueueRebuildPolicy {
    fun autoPlay(playWhenReady: Boolean, playbackEnded: Boolean): Boolean =
        playWhenReady && !playbackEnded
}
