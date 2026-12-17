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
