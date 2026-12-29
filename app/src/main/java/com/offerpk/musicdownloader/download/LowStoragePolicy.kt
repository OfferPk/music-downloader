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

    /**
     * Manual-download low-storage warning (v4.35): below
     * 200 MiB free on the save-folder volume, a manual
     * download still starts (the measured 50 MiB floor
     * guards the actual write) but the user is told once,
     * so a filling phone is no surprise mid-download.
     * Unknown free space (-1) never warns. A batch (a
     * playlist, a bulk missing-songs offer) warns at most
     * once per [MANUAL_WARN_COOLDOWN_MS] — never a toast
     * per song. A clock reading before the last warning
     * counts as inside the cooldown, never as a reason
     * to warn again.
     */
    const val MANUAL_WARN_BYTES = 200L * 1024 * 1024
    const val MANUAL_WARN_COOLDOWN_MS = 10L * 60L * 1000L

    fun shouldWarnManual(
        freeBytes: Long,
        lastWarnedAtMs: Long,
        nowMs: Long,
    ): Boolean {
        if (freeBytes !in 0 until MANUAL_WARN_BYTES) {
            return false
        }
        if (lastWarnedAtMs <= 0L) return true
        return nowMs - lastWarnedAtMs >=
            MANUAL_WARN_COOLDOWN_MS
    }
}
