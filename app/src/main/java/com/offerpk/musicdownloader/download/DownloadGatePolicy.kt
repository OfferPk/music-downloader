package com.offerpk.musicdownloader.download

/**
 * Shared download-gate evaluator (v4.34): ONE pure
 * decision every engine (YouTube, shared audio,
 * Facebook, TikTok) and the playlist per-entry recheck
 * ask, in the same order as submit — schedule, then
 * Wi-Fi Only, then data-saver budget pause.
 *
 * Before this, each engine re-implemented the three
 * checks at submit time only, and a job that waited in
 * the queue behind another download started on whatever
 * network existed when its turn came: Wi-Fi dropping to
 * metered data while it queued spent mobile data with
 * Wi-Fi Only on. The queue now re-asks here at start
 * time (see DownloadQueue.Task.gateCheck).
 */
object DownloadGatePolicy {

    /** Which gate blocks a start right now. */
    enum class Block { SCHEDULE, WIFI, BUDGET }

    /**
     * The blocking gate, or null when the job may start.
     * A live explicit Download Now Anyway grant
     * ([overrideLive], expiry already checked by the
     * caller through
     * [DownloadQueueUx.effectiveGateOverride]) beats
     * every gate; an expired grant is simply not live,
     * so the job is gated again and kept — never
     * dropped for expiring.
     */
    fun block(
        scheduleWait: Boolean,
        wifiOnlyEnabled: Boolean,
        metered: Boolean,
        budgetPause: Boolean,
        overrideLive: Boolean = false,
    ): Block? {
        if (overrideLive) return null
        return when {
            scheduleWait -> Block.SCHEDULE
            WifiOnlyGate.shouldHold(
                wifiOnlyEnabled = wifiOnlyEnabled,
                metered = metered,
                ignoreGate = false,
            ) -> Block.WIFI
            budgetPause -> Block.BUDGET
            else -> null
        }
    }
}

/**
 * Pure queue-start selection (v4.34): scan pending jobs
 * in queue order; a gate-blocked job is ejected back to
 * held (never cancelled, never dropped), and the first
 * eligible job whose engine is free is claimed. Jobs
 * behind the claimed one are not scanned this round —
 * they recheck when their own start comes, so a gate
 * that closes later still catches them, and a gate that
 * opens meanwhile never ejects them needlessly.
 *
 * No slot (parallel cap reached) means no scan at all:
 * a running download is never killed, only the next
 * start waits for its recheck.
 */
object QueueGateSelection {

    data class Candidate(
        val owner: String,
        /** Blocking gate, null = eligible (or live grant). */
        val block: DownloadGatePolicy.Block?,
        /**
         * False when the job has no held home to eject
         * to: it is neither ejected nor started while
         * blocked, so it can never be lost.
         */
        val ejectable: Boolean = true,
    )

    data class Result(
        /** Indices into the candidate list to eject, in order. */
        val ejectIndices: List<Int>,
        /** Index to claim and start, or null. */
        val claimIndex: Int?,
    )

    fun select(
        candidates: List<Candidate>,
        busyOwners: Set<String>,
        slotAvailable: Boolean,
    ): Result {
        if (!slotAvailable) return Result(emptyList(), null)
        val eject = mutableListOf<Int>()
        candidates.forEachIndexed { index, candidate ->
            when {
                candidate.block != null && candidate.ejectable ->
                    eject.add(index)
                candidate.block != null ->
                    // Blocked with nowhere held to go:
                    // skip it, keep scanning behind it.
                    Unit
                candidate.owner !in busyOwners ->
                    return Result(eject, index)
                else ->
                    // Eligible but its engine is busy:
                    // a later engine's job may still run.
                    Unit
            }
        }
        return Result(eject, null)
    }
}
