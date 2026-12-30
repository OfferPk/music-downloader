package com.offerpk.musicdownloader.download

/**
 * Shared charging truth (v4.52 Core 9): a phone is
 * charging only while it is actually plugged in AND
 * the battery status says charging or full. A FULL
 * status read after unplugging (stale sticky intent,
 * some OEMs keep reporting it) is NOT charging — the
 * five old copies each read only the status, so a
 * require-charging schedule / prefetch gate could
 * start on battery believing the charger was there.
 * Pure ints mirroring BatteryManager (EXTRA_PLUGGED:
 * 0 = unplugged, 1 = AC, 2 = USB, 4 = wireless,
 * 8 = dock; EXTRA_STATUS: 2 = charging, 5 = full),
 * so every caller feeds the same two extras into
 * this one rule and it unit-tests without Android.
 * An unreadable intent (plugged 0, status -1) reads
 * not charging: gates that wait for a charger wait,
 * never start on a guess.
 */
object ChargingPolicy {

    const val STATUS_CHARGING: Int = 2
    const val STATUS_FULL: Int = 5

    fun isCharging(plugged: Int, status: Int): Boolean =
        plugged != 0 &&
            (status == STATUS_CHARGING ||
                status == STATUS_FULL)
}
