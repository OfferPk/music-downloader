package com.offerpk.musicdownloader.download

import java.util.Calendar
import java.util.TimeZone

/**
 * Pure gate-wake decisions (v4.45): which held jobs need a
 * WorkManager wake after process death, and when that wake
 * may fire without looping. The Android side
 * (DownloadScheduleWork) only reads settings/stores and
 * enqueues what this policy decides; every gate is still
 * re-checked by the engines when the wake fires, so a wake
 * can never bypass Wi-Fi, budget or schedule rules. A live
 * explicit Download Now Anyway grant is exempt throughout:
 * that job may start on any network, so no wake is armed
 * for it and the held drain submits it with its grant.
 */
object GateWakePolicy {

    /**
     * True while a saved job really waits on the Wi-Fi gate
     * (v4.45 Core 1): a WIFI-stamped held/waiting line, or a
     * per-job Wi-Fi-only line saved behind another job.
     * A live explicit grant exempts the job — it does not
     * wait for Wi-Fi at all. An expired grant does not: the
     * job is gated again and needs the wake.
     */
    fun needsWifiWake(
        jobs: List<DownloadQueueUx.PendingJob>,
        nowMs: Long,
    ): Boolean = jobs.any { job ->
        (job.heldGate == DownloadQueueUx.HeldGate.WIFI ||
            job.wifiOnly) &&
            !DownloadQueueUx.effectiveGateOverride(job, nowMs)
    }

    /**
     * True while a saved job really waits on the budget
     * gate (v4.45 Core 2). Podcast episodes carry their own
     * WAITING_BUDGET status and are OR-ed in by the caller.
     * A live grant exempts the job exactly as for Wi-Fi.
     */
    fun needsBudgetWake(
        jobs: List<DownloadQueueUx.PendingJob>,
        nowMs: Long,
    ): Boolean = jobs.any { job ->
        job.heldGate == DownloadQueueUx.HeldGate.BUDGET &&
            !DownloadQueueUx.effectiveGateOverride(job, nowMs)
    }

    /**
     * Delay before the UNMETERED Wi-Fi wake may fire
     * (v4.45). No unmetered network yet: zero delay and
     * WorkManager's UNMETERED constraint itself waits for
     * Wi-Fi, at no battery cost. An unmetered network is
     * already present but not validated (captive portal):
     * the constraint is already satisfied, so a zero-delay
     * wake would refire at once and loop — the job stays
     * held and the wake re-arms bounded, 15 minutes out,
     * the same bound the scheduler wake uses. Validated
     * unmetered already present: the release paths handle
     * the live process, so the wake is only a backstop and
     * waits a bounded minute instead of spinning if some
     * other transient hold keeps the job saved.
     */
    fun wifiWakeDelaySeconds(
        unmeteredPresent: Boolean,
        validated: Boolean,
    ): Long = when {
        !unmeteredPresent -> 0L
        !validated -> CAPTIVE_REARM_SECONDS
        else -> VALIDATED_BACKSTOP_SECONDS
    }

    const val CAPTIVE_REARM_SECONDS: Long = 900L
    const val VALIDATED_BACKSTOP_SECONDS: Long = 60L

    /**
     * Milliseconds until the budget boundary that actually
     * releases a PAUSE (v4.45 Core 2), plus a 5-second
     * landing so the gate sees the new period, or null
     * when no budget is full (nothing to wake for).
     *
     * A full monthly budget releases only at month-start:
     * arming for tonight's midnight would wake into a
     * still-PAUSE budget every day until the month turns,
     * so the monthly boundary wins whenever it is full,
     * even if the daily budget is full too (month-start
     * resets both). A daily-only pause releases at the
     * next local midnight. Re-arming after a wake that
     * still finds PAUSE recomputes from the then-current
     * full flags, so it lands on the next correct
     * boundary, never a daily loop.
     */
    fun budgetBoundaryDelayMs(
        nowMs: Long,
        timeZone: TimeZone,
        dailyFull: Boolean,
        monthlyFull: Boolean,
    ): Long? {
        if (!dailyFull && !monthlyFull) return null
        val boundary = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (monthlyFull) {
                set(Calendar.DAY_OF_MONTH, 1)
                add(Calendar.MONTH, 1)
            } else {
                add(Calendar.DAY_OF_MONTH, 1)
            }
        }
        return (boundary.timeInMillis - nowMs +
            BOUNDARY_LANDING_MS).coerceAtLeast(
            BOUNDARY_LANDING_MS,
        )
    }

    const val BOUNDARY_LANDING_MS: Long = 5_000L

    /**
     * Which budgets are actually full right now, from the
     * evaluated status (v4.45). Scope alone cannot say:
     * WARN scope also names a budget that is only at 80%.
     * Full means measured usage reached a non-zero budget.
     * Only a PAUSE decision arms a boundary wake; WARN and
     * ALLOW start downloads already.
     */
    fun fullBudgets(status: BudgetStatus): Pair<Boolean, Boolean> {
        if (status.decision != BudgetDecision.PAUSE) {
            return false to false
        }
        val dailyFull = status.dailyBudgetBytes > 0L &&
            status.dailyUsedBytes >= status.dailyBudgetBytes
        val monthlyFull = status.monthlyBudgetBytes > 0L &&
            status.monthlyUsedBytes >= status.monthlyBudgetBytes
        return dailyFull to monthlyFull
    }

    /**
     * True while any gate-held saved job has no live
     * grant (v4.45): a gate that blocks right now —
     * whatever stamp the line was saved with — is
     * really holding that job, so its wake (Wi-Fi /
     * budget boundary) is worth arming. Active/queued
     * mirror lines carry no held stamp and never arm
     * a wake by themselves.
     */
    fun anyUngrantedHeldJob(
        jobs: List<DownloadQueueUx.PendingJob>,
        nowMs: Long,
    ): Boolean = jobs.any { job ->
        (job.heldGate != null || job.wifiOnly) &&
            !DownloadQueueUx.effectiveGateOverride(job, nowMs)
    }

    /** Held-drain decision for one saved link (v4.45). */
    enum class HeldDrainDecision {
        /** Submit now (gates open, or a live grant). */
        SUBMIT,

        /** Keep the saved line; a gate still holds it. */
        SKIP_KEEP,
    }

    /**
     * Per-job held drain (v4.45 Core 4): the old blanket
     * early-return stranded even a live-grant link behind
     * a closed gate. Now each link decides alone: a live
     * explicit grant submits with its grant carried (the
     * only bypass, exactly as the user tapped it); without
     * one, any closed global gate — or this job's own
     * Wi-Fi-only flag on a metered connection — keeps its
     * saved line untouched while links behind it still
     * drain. An expired grant is no grant: [carryGrant]
     * is the already-checked live-grant truth.
     */
    fun heldDrainDecision(
        gatesOpen: Boolean,
        carryGrant: Boolean,
        wifiOnly: Boolean,
        metered: Boolean,
        retryAtMs: Long = 0L,
        nowMs: Long = 0L,
    ): HeldDrainDecision = when {
        carryGrant -> HeldDrainDecision.SUBMIT
        // v4.45: a backoff still running is never
        // shortened by a drain; its timer submits it.
        retryAtMs > nowMs -> HeldDrainDecision.SKIP_KEEP
        !gatesOpen -> HeldDrainDecision.SKIP_KEEP
        wifiOnly && metered -> HeldDrainDecision.SKIP_KEEP
        else -> HeldDrainDecision.SUBMIT
    }

    /**
     * Updater gate-park wake (v4.45 Core 1): arm only for
     * a transfer the gate actually parked, with its
     * pending record still saved. After a Later dismiss
     * the park is cleared ([gateParked] false), so nothing
     * re-arms and no wake auto-starts what the user put
     * off; the kept .part still resumes on a manual tap.
     */
    fun updaterWakeNeeded(
        gateParked: Boolean,
        hasPendingRecord: Boolean,
    ): Boolean = gateParked && hasPendingRecord
}
