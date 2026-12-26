package com.offerpk.musicdownloader.data

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Shared category-mover gate (v3.86).
 *
 * Single move, bulk move, auto-sort, undo-last-move and
 * the restore hook used to carry separate running flags,
 * so two of them could move files / rewrite the journal
 * at the same time from stale [Song] objects. Every mover
 * now takes this one process-wide mutex for its whole
 * operation; [withLock] always releases on exception or
 * cancellation, so the gate can never deadlock shut.
 */
object CategoryMoveGate {

    private val mutex = Mutex()

    suspend fun <T> withMoveLock(block: suspend () -> T): T =
        mutex.withLock { block() }

    /** Test/diagnostic seam: is a move holding the gate? */
    fun isLocked(): Boolean = mutex.isLocked
}

/** Fresh-row validation decision for one planned move. */
enum class FreshMoveDecision {
    /** Fresh row matches the plan; move it. */
    PROCEED,

    /** Fresh row is already in the target section. */
    ALREADY_TARGET,

    /** Row is gone or trashed; nothing to move. */
    FAILED_MISSING,

    /** Row identity changed since the plan was made. */
    FAILED_IDENTITY,

    /**
     * Fresh category is neither the expected source nor
     * the target (or is unreadable): someone changed it
     * after the plan, so the stale plan must not force it.
     */
    FAILED_CHANGED,
}

object FreshMovePolicy {

    /**
     * Decide from the row re-read inside the move lock.
     * [expectedFrom] is set for restore/undo plans where
     * the source section is part of the contract; manual /
     * bulk / auto-sort pass null and the fresh row is the
     * authoritative source.
     */
    fun decide(
        expectedVideoId: String,
        expectedFrom: ContentCategory?,
        target: ContentCategory,
        fresh: Song?,
    ): FreshMoveDecision {
        if (fresh == null || fresh.trashedAt != null) {
            return FreshMoveDecision.FAILED_MISSING
        }
        if (fresh.videoId != expectedVideoId) {
            return FreshMoveDecision.FAILED_IDENTITY
        }
        val freshCategory =
            ContentCategory.parseStrict(fresh.category)
                ?: return FreshMoveDecision.FAILED_CHANGED
        if (freshCategory == target) {
            return FreshMoveDecision.ALREADY_TARGET
        }
        if (expectedFrom != null &&
            freshCategory != expectedFrom
        ) {
            return FreshMoveDecision.FAILED_CHANGED
        }
        return FreshMoveDecision.PROCEED
    }
}
