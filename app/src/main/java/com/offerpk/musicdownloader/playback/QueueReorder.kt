package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.ui.LibrarySearchText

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
 * Dragged-row height truth (v4.53 Extra): row
 * heights are measured per queue index, but the
 * dragged row's index changes with every swap —
 * reading the height by the current index then
 * reads a neighbour's height, and rows of
 * different heights (section pill, long title)
 * make the drag jump or swap early/late. The
 * height is captured once at drag start and
 * used for the whole drag, finger and
 * auto-scroll alike. A capture that was not
 * measured yet (null / non-positive) falls back
 * to the current measurement, which the caller
 * then keeps as the capture.
 */
object QueueDragHeightPolicy {

    /** Height to run this drag step with, in px. */
    fun heightFor(
        capturedPx: Int?,
        measuredAtCurrentIndexPx: Int?,
    ): Int? = capturedPx?.takeIf { it > 0 }
        ?: measuredAtCurrentIndexPx?.takeIf { it > 0 }

    /**
     * The capture to keep after a step: the first
     * positive height wins and never changes
     * mid-drag, whatever later indexes measure.
     */
    fun capture(
        capturedPx: Int?,
        measuredPx: Int?,
    ): Int? = capturedPx?.takeIf { it > 0 }
        ?: measuredPx?.takeIf { it > 0 }
}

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

/**
 * Stale-identity guard for an Up Next edit (v3.78).
 *
 * The shown queue can lag the live player: an external
 * controller (car, Bluetooth, another surface) may have
 * added, removed, reordered or replaced tracks, or playback
 * may have advanced past the row the user is about to move
 * or remove, before the timeline sync rebuilds what is
 * shown. Applying the edit by shown index then would move
 * or remove a different track than the one on screen.
 *
 * An edit is therefore allowed only when the live player
 * still holds exactly the shown queue — same item count
 * and the same song ids in the same order, the identity
 * check exitTaggedQueueForEdit already used — and every
 * edited index is still strictly after the player's own
 * current index (never the possibly stale shown one).
 * The caller refuses the edit and schedules a queue sync
 * from the timeline when this says no, so the screen is
 * rebuilt from the player instead of edited blind.
 */
object QueueEditGuardPolicy {

    /** True when the live player holds exactly the shown queue. */
    fun identityMatches(
        liveMediaItemCount: Int,
        liveIds: List<Long?>,
        shownQueueIds: List<Long>,
    ): Boolean =
        liveMediaItemCount == shownQueueIds.size &&
            liveIds.size == shownQueueIds.size &&
            liveIds.zip(shownQueueIds).all { (live, shown) ->
                live == shown
            }

    /**
     * True when moving [from] to [to] (whole-queue indices)
     * still edits the queue the user sees: identity matches
     * and both ends are upcoming in the live player.
     */
    fun canMove(
        liveMediaItemCount: Int,
        liveIds: List<Long?>,
        shownQueueIds: List<Long>,
        liveCurrentIndex: Int,
        from: Int,
        to: Int,
    ): Boolean =
        identityMatches(
            liveMediaItemCount, liveIds, shownQueueIds,
        ) &&
            from in shownQueueIds.indices &&
            to in shownQueueIds.indices &&
            from != to &&
            from > liveCurrentIndex &&
            to > liveCurrentIndex

    /**
     * True when removing [index] (a whole-queue index) still
     * edits the queue the user sees: identity matches and
     * the row is still upcoming in the live player — the
     * playing track and played history are never removed
     * from Up Next.
     */
    fun canRemove(
        liveMediaItemCount: Int,
        liveIds: List<Long?>,
        shownQueueIds: List<Long>,
        liveCurrentIndex: Int,
        index: Int,
    ): Boolean =
        identityMatches(
            liveMediaItemCount, liveIds, shownQueueIds,
        ) &&
            index in shownQueueIds.indices &&
            index > liveCurrentIndex

    /**
     * True when inserting after the shown current track
     * (Play Next / Add to Queue, v3.79) still edits the
     * queue the user sees: identity matches and the shown
     * current index is the player's own, so the insert
     * lands after the track really playing — never after
     * a stale row an external controller moved past.
     */
    fun canInsert(
        liveMediaItemCount: Int,
        liveIds: List<Long?>,
        shownQueueIds: List<Long>,
        liveCurrentIndex: Int,
        shownCurrentIndex: Int,
    ): Boolean =
        identityMatches(
            liveMediaItemCount, liveIds, shownQueueIds,
        ) &&
            shownCurrentIndex in shownQueueIds.indices &&
            liveCurrentIndex == shownCurrentIndex

    /**
     * True when clearing everything after the current
     * track (v3.79) cannot touch the live current track:
     * identity matches, shown current is live current,
     * and something upcoming really exists.
     */
    fun canClearUpcoming(
        liveMediaItemCount: Int,
        liveIds: List<Long?>,
        shownQueueIds: List<Long>,
        liveCurrentIndex: Int,
        shownCurrentIndex: Int,
    ): Boolean =
        canInsert(
            liveMediaItemCount, liveIds, shownQueueIds,
            liveCurrentIndex, shownCurrentIndex,
        ) && shownQueueIds.size > shownCurrentIndex + 1

    /**
     * True when jumping to [index] (v3.79) seeks to the
     * track shown at that row: identity matches and the
     * row exists in the shown (hence live) queue.
     */
    fun canJump(
        liveMediaItemCount: Int,
        liveIds: List<Long?>,
        shownQueueIds: List<Long>,
        index: Int,
    ): Boolean =
        identityMatches(
            liveMediaItemCount, liveIds, shownQueueIds,
        ) && index in shownQueueIds.indices

    /**
     * Shown current index after a successful upcoming edit:
     * the player's own index when it reports one, otherwise
     * the previous shown index unchanged (never a negative
     * index, and never a guessed jump to 0 that would
     * re-label the playing track).
     */
    fun currentIndexAfterEdit(
        liveCurrentIndex: Int,
        previousCurrentIndex: Int,
    ): Int =
        if (liveCurrentIndex >= 0) {
            liveCurrentIndex
        } else {
            previousCurrentIndex.coerceAtLeast(0)
        }
}

/**
 * Queue Remove undo (v4.43): removing an Up Next row
 * announces what left and how many remain, and Undo puts
 * the exact occurrence back at the exact index it left.
 * The snapshot is the queue ids right after the removal
 * plus the removed id/index/current index; undo is only
 * allowed while the live and shown queues still equal
 * that snapshot and the slot is still upcoming — any
 * edit, advance or external change since refuses the
 * undo instead of inserting a duplicate copy in the
 * wrong place. Nothing here deletes a file or a library
 * row; it only re-inserts a queue item.
 */
object QueueRemoveUndoPolicy {

    data class Snapshot(
        val removedSongId: Long,
        val removedIndex: Int,
        val currentIndex: Int,
        /** Queue ids immediately after the removal. */
        val idsAfterRemoval: List<Long>,
        /** Up Next rows left after the removal. */
        val remainingUpcoming: Int,
    )

    /**
     * Snapshot for a removal the caller is about to make
     * (or just made) from [queueIds] at [removedIndex],
     * or null when that row is not upcoming.
     */
    fun snapshot(
        queueIds: List<Long>,
        currentIndex: Int,
        removedIndex: Int,
    ): Snapshot? {
        if (removedIndex !in queueIds.indices ||
            removedIndex <= currentIndex
        ) {
            return null
        }
        val after = queueIds.toMutableList()
            .apply { removeAt(removedIndex) }
        return Snapshot(
            removedSongId = queueIds[removedIndex],
            removedIndex = removedIndex,
            currentIndex = currentIndex,
            idsAfterRemoval = after,
            remainingUpcoming = (after.size - currentIndex - 1)
                .coerceAtLeast(0),
        )
    }

    /** True when Undo may re-insert at the same index. */
    fun canUndo(
        snapshot: Snapshot,
        liveMediaItemCount: Int,
        liveIds: List<Long?>,
        shownQueueIds: List<Long>,
        liveCurrentIndex: Int,
    ): Boolean =
        QueueEditGuardPolicy.identityMatches(
            liveMediaItemCount, liveIds, shownQueueIds,
        ) &&
            shownQueueIds == snapshot.idsAfterRemoval &&
            liveCurrentIndex == snapshot.currentIndex &&
            snapshot.removedIndex > liveCurrentIndex &&
            snapshot.removedIndex <= shownQueueIds.size

    /** Queue ids after a successful undo (pure mirror). */
    fun idsAfterUndo(snapshot: Snapshot): List<Long> =
        snapshot.idsAfterRemoval.toMutableList().apply {
            add(snapshot.removedIndex, snapshot.removedSongId)
        }
}

/**
 * External-add boundary (v3.79): a song may be added
 * behind the live queue only when that queue is empty
 * or every live item is a known library song. A stream
 * (podcast/radio/preview) or unknown item has no
 * category, so adding a Songs/Naat/Qawwali track behind
 * it would build exactly the mixed queue Chief forbade.
 */
object ExternalAddPolicy {
    fun mayAddBehind(
        liveMediaIds: List<String>,
        knownSongIds: Set<Long>,
    ): Boolean =
        liveMediaIds.all { id ->
            id.toLongOrNull()?.let { it in knownSongIds } == true
        }
}

/**
 * One Up Next row as displayed (v3.78): the track plus its
 * real whole-queue index, so a filtered row still taps,
 * moves and removes by its true position in the queue,
 * never by its position among the search results.
 */
data class QueueDisplayRow<T>(
    val queueIndex: Int,
    val item: T,
)

/**
 * Up Next search/filter policy (v3.78).
 *
 * Display only: filtering reads the upcoming tracks of
 * the queue already playing and returns the matching rows
 * in queue order, each carrying its real queue index. It
 * never touches the queue itself, never looks outside
 * this queue (no library tracks are pulled in, so Songs,
 * Naat and Qawwali queues can never mix through search),
 * and a blank query returns every upcoming row exactly
 * as before. While a search is active, drag-to-reorder
 * is off — neighbours are hidden, so a drag would swap
 * past tracks the user cannot see — while the up/down
 * arrows keep working by real queue index.
 */
object QueueSearchPolicy {

    /** True when [query] really filters (not blank/whitespace). */
    fun isActive(query: String): Boolean = query.isNotBlank()

    /** Drag reorder only with no search hiding neighbours. */
    fun dragEnabled(query: String): Boolean = !isActive(query)

    /**
     * Rows to display for [upcoming] (the tracks after
     * [currentIndex]) under [query]. [searchableFields]
     * gives the text a track is found by (title, artist,
     * album, genre). Every whitespace-separated word of
     * the query must appear somewhere in those fields,
     * case-insensitively, so "ali album" finds the track
     * whose artist and album together carry both words.
     */
    fun <T> displayRows(
        upcoming: List<T>,
        currentIndex: Int,
        query: String,
        searchableFields: (T) -> List<String?>,
    ): List<QueueDisplayRow<T>> {
        val rows = upcoming.mapIndexed { offset, item ->
            QueueDisplayRow(
                queueIndex = currentIndex + 1 + offset,
                item = item,
            )
        }
        if (!isActive(query)) return rows
        // v4.02: same Urdu normalization as Library search.
        val words = LibrarySearchText.tokens(query)
        if (words.isEmpty()) return rows
        return rows.filter { row ->
            val haystack = LibrarySearchText.normalize(
                searchableFields(row.item)
                    .filterNotNull()
                    .joinToString(separator = " "),
            )
            val haystackWords = haystack.split(' ')
                .filter { it.isNotEmpty() }
            words.all { word ->
                // v4.24: alias word-prefix here too.
                LibrarySearchText.matchesToken(
                    word, haystackWords,
                )
            } || LibrarySearchText.compactMatches(
                // v4.29: joined typing, like Library /
                // Browse / Radio — "dilse" finds "Dil Se",
                // "دلنشین" finds "دل نشین". Word-boundary
                // anchored, so mid-word false positives
                // stay excluded and the real queue index
                // on the row is unchanged.
                words, haystackWords,
            )
        }
    }

    /**
     * True when the row at real [queueIndex] can move one
     * step up in the real queue: it is not already the
     * first upcoming track, whatever the filter shows.
     */
    fun canMoveUp(queueIndex: Int, currentIndex: Int): Boolean =
        queueIndex > currentIndex + 1

    /**
     * True when the row at real [queueIndex] can move one
     * step down in the real queue: it is upcoming and not
     * already the last of the full [upcomingSize] tracks,
     * whatever the filter shows.
     */
    fun canMoveDown(
        queueIndex: Int,
        currentIndex: Int,
        upcomingSize: Int,
    ): Boolean =
        upcomingSize > 0 &&
            queueIndex > currentIndex &&
            queueIndex < currentIndex + upcomingSize
}
