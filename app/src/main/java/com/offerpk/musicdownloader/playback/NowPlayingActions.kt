package com.offerpk.musicdownloader.playback

/**
 * Ten-second skip for the Now Playing screen (v3.20). The
 * target never leaves the track: back from the first seconds
 * lands on 0, forward past the end lands on the end (the
 * player then advances exactly as a natural finish would).
 * An unknown duration (stream still loading) clamps only at
 * zero — inventing an end would cut the track short.
 */
object SeekSkipPolicy {
    const val SKIP_MS: Long = 10_000L

    fun target(
        positionMs: Long,
        durationMs: Long,
        deltaMs: Long,
    ): Long {
        val raw = positionMs.coerceAtLeast(0L) + deltaMs
        val floored = raw.coerceAtLeast(0L)
        return if (durationMs > 0L) {
            floored.coerceAtMost(durationMs)
        } else {
            floored
        }
    }

    fun back(positionMs: Long, durationMs: Long): Long =
        target(positionMs, durationMs, -SKIP_MS)

    fun forward(positionMs: Long, durationMs: Long): Long =
        target(positionMs, durationMs, SKIP_MS)
}

/**
 * Saving the playing queue as a playlist (v3.20): the current
 * track plus everything still coming, in queue order. Tracks
 * already played are not saved (they are history, not the
 * queue the user is looking at), repeats inside the queue are
 * kept once at their first place, and an out-of-range index
 * (queue cleared under the screen) saves nothing rather than
 * guessing. The queue is one section by construction, and a
 * custom playlist is the one place the user may mix sections
 * on purpose — saving never moves, copies or deletes audio.
 */
object QueuePlaylistPlanner {

    fun songIds(queueIds: List<Long>, currentIndex: Int): List<Long> {
        if (queueIds.isEmpty()) return emptyList()
        if (currentIndex !in queueIds.indices) return emptyList()
        return queueIds.drop(currentIndex)
            .filter { it > 0L }
            .distinct()
    }
}
