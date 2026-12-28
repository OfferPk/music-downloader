package com.offerpk.musicdownloader.download

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Orphan extractor users (v4.24).
 *
 * yt-dlp getInfo/update calls report through callbacks and
 * hand back no process handle. A timeout or watchdog can
 * stop WAITING, but the process may still be using the
 * extractor binary and its cookie lease. Counting that
 * orphan until its actual callback is what stops an
 * update swapping the binary mid-use, or a lease being
 * deleted under a running process.
 */
object ExtractorUsers {

    private val activeUsers = AtomicInteger(0)
    private val abandonedInfo = AtomicInteger(0)
    private val orphanUpdates = AtomicInteger(0)

    /**
     * One getInfo call. [abandon] marks the caller stopped
     * waiting (timeout/cancel); only then does it count as
     * an orphan user. [finish] is the actual callback and
     * releases the count exactly once.
     */
    class ProcessHandle internal constructor() {
        private val abandoned = AtomicBoolean(false)
        private val finished = AtomicBoolean(false)

        init {
            // Active from the start (v4.24): an update
            // must not race a search/preview/caption
            // process merely because nobody abandoned it.
            activeUsers.incrementAndGet()
        }

        fun abandon() {
            if (!finished.get() &&
                abandoned.compareAndSet(false, true)
            ) {
                abandonedInfo.incrementAndGet()
                if (finished.get() &&
                    abandoned.compareAndSet(true, false)
                ) {
                    abandonedInfo.decrementAndGet()
                }
            }
        }

        fun finish() {
            if (finished.compareAndSet(false, true)) {
                activeUsers.decrementAndGet()
                if (abandoned.compareAndSet(true, false)) {
                    abandonedInfo.decrementAndGet()
                }
            }
        }
    }

    fun beginInfo(): ProcessHandle = ProcessHandle()

    /** Same orphan truth for a cancelled download process. */
    fun beginProcess(): ProcessHandle = ProcessHandle()

    fun activeCount(): Int = activeUsers.get().coerceAtLeast(0)

    /** Register a watchdog-abandoned update; returns release. */
    fun beginOrphanUpdate(): () -> Unit {
        orphanUpdates.incrementAndGet()
        val released = AtomicBoolean(false)
        return {
            if (released.compareAndSet(false, true)) {
                orphanUpdates.decrementAndGet()
            }
        }
    }

    fun abandonedInfoCount(): Int =
        abandonedInfo.get().coerceAtLeast(0)

    fun orphanUpdateCount(): Int =
        orphanUpdates.get().coerceAtLeast(0)

    /** Users an extractor update must never race. */
    fun orphanCount(): Int =
        abandonedInfoCount() + orphanUpdateCount()
}
