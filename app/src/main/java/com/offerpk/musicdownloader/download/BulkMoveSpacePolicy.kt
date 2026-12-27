package com.offerpk.musicdownloader.download

/**
 * Measured free-space gate for category moves (v4.01).
 * Sequential temp-copy peak is the largest single file,
 * never the batch total and never a blanket buffer:
 * same-volume rename needs no extra space, and a small
 * move on a nearly-full phone must not be refused.
 * Unknown/negative readings proceed — "unknown" is never
 * reported as full (false storage-full history).
 */
object BulkMoveSpacePolicy {

    /** True unless measured free space is below [fileBytes]. */
    fun canCopy(fileBytes: Long, measuredFreeBytes: Long): Boolean =
        measuredFreeBytes < 0L || measuredFreeBytes >= fileBytes

    /** Largest existing file size, 0 when none. */
    fun largestFileBytes(sizes: List<Long>): Long =
        sizes.filter { it > 0L }.maxOrNull() ?: 0L

    /** Bulk gate: peak need is the largest single file. */
    fun canBulkMove(
        fileSizes: List<Long>,
        measuredFreeBytes: Long,
    ): Boolean = canCopy(largestFileBytes(fileSizes), measuredFreeBytes)
}
