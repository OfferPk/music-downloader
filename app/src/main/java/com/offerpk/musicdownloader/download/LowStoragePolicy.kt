package com.offerpk.musicdownloader.download

/** Bulk low-storage warning (v4.03): warn+confirm only,
 * unknown measurement never warns/blocks. */
object LowStoragePolicy {
    const val WARN_BYTES = 150L * 1024 * 1024
    fun shouldWarn(freeBytes: Long, itemCount: Int): Boolean =
        itemCount >= 2 && freeBytes in 0 until WARN_BYTES
    fun freeMb(freeBytes: Long): Long =
        (freeBytes.coerceAtLeast(0L) / (1024 * 1024))

    /**
     * Podcast auto-download storage halt (v4.34): below
     * 500 MiB free, subscription auto-downloads stop
     * queueing/promoting/starting so a filling phone is
     * never pushed over the edge by background work the
     * user did not just ask for. A manual episode tap
     * is the user's own choice and always proceeds
     * (the measured storage-full floor still guards the
     * actual write). Unknown free space (-1) NEVER
     * halts: an unmeasurable volume must not silently
     * stop auto-downloads forever.
     */
    const val AUTO_HALT_BYTES = 500L * 1024 * 1024

    fun haltAuto(freeBytes: Long): Boolean =
        freeBytes in 0 until AUTO_HALT_BYTES
}
