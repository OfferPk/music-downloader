package com.offerpk.musicdownloader.download

/** Bulk low-storage warning (v4.03): warn+confirm only,
 * unknown measurement never warns/blocks. */
object LowStoragePolicy {
    const val WARN_BYTES = 150L * 1024 * 1024
    fun shouldWarn(freeBytes: Long, itemCount: Int): Boolean =
        itemCount >= 2 && freeBytes in 0 until WARN_BYTES
    fun freeMb(freeBytes: Long): Long =
        (freeBytes.coerceAtLeast(0L) / (1024 * 1024))
}
