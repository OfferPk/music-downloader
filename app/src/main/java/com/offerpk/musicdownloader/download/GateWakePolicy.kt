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

    /**
     * Why the updater transfer is gate-parked (v4.50
     * Core 1). Persisted beside the park flag so the
     * wake arming survives process death with the
     * reason intact: a budget-only park must arm the
     * daily/monthly boundary wake and must NOT arm the
     * UNMETERED Wi-Fi wake — on validated Wi-Fi with
     * Wi-Fi-unlimited off, that wake's 60-second
     * backstop refired forever into a still-PAUSE
     * budget (the v4.49 gap). [UNKNOWN] is a legacy
     * park saved before the reason existed (or a park
     * whose gate opened in the race): it arms like
     * before, both wakes, and the first wake re-parks
     * with the true reason if a gate still blocks.
     */
    enum class UpdaterParkReason {
        WIFI, BUDGET, BOTH, UNKNOWN;

        /** Persisted form (device prefs only). */
        fun encode(): String = when (this) {
            WIFI -> "wifi"
            BUDGET -> "budget"
            BOTH -> "both"
            UNKNOWN -> ""
        }

        companion object {
            /** Legacy/blank/garbage reads as [UNKNOWN]. */
            fun decode(raw: String?): UpdaterParkReason =
                when (raw?.trim()?.lowercase()) {
                    "wifi" -> WIFI
                    "budget" -> BUDGET
                    "both" -> BOTH
                    else -> UNKNOWN
                }
        }
    }

    /**
     * The park reason from the two gate truths at park
     * time (v4.50 Core 1). Neither blocking is the
     * race where the gate opened between the pause
     * decision and the park: [UpdaterParkReason.UNKNOWN]
     * keeps the legacy both-wakes arming, and the wake
     * simply resumes the auto transfer.
     */
    fun updaterParkReason(
        wifiBlocked: Boolean,
        budgetPaused: Boolean,
    ): UpdaterParkReason = when {
        wifiBlocked && budgetPaused ->
            UpdaterParkReason.BOTH
        wifiBlocked -> UpdaterParkReason.WIFI
        budgetPaused -> UpdaterParkReason.BUDGET
        else -> UpdaterParkReason.UNKNOWN
    }

    /**
     * UNMETERED Wi-Fi wake for the parked updater
     * (v4.50 Core 1): every reason except a proven
     * budget-only park whose budget still pauses and
     * whose Wi-Fi gate is open. That park on validated
     * Wi-Fi would otherwise refire the 60-second
     * backstop into a still-PAUSE budget forever; its
     * release is the boundary wake below. Two live
     * truths re-arm it for a budget park: the Wi-Fi
     * gate has since closed ([wifiBlockedNow] — Wi-Fi
     * arrival is now a real release step), or the
     * budget no longer pauses ([budgetPausedNow]
     * false — settings raised/removed it, so the gate
     * is open and the bounded backstop resumes the
     * transfer and clears the park; no loop, because
     * a resumed transfer disarms). Defaults keep the
     * parked-reason-only reading.
     */
    fun updaterWifiWakeNeeded(
        gateParked: Boolean,
        hasPendingRecord: Boolean,
        reason: UpdaterParkReason,
        wifiBlockedNow: Boolean = false,
        budgetPausedNow: Boolean = true,
    ): Boolean = updaterWakeNeeded(
        gateParked, hasPendingRecord,
    ) && (reason != UpdaterParkReason.BUDGET ||
        wifiBlockedNow || !budgetPausedNow)

    /**
     * Budget-boundary wake for the parked updater
     * (v4.50 Core 1): a budget/both/legacy park arms
     * the daily-midnight or month-start boundary wake
     * (the caller still requires a budget actually
     * full, and [budgetBoundaryDelayMs] picks the
     * releasing boundary). A proven Wi-Fi-only park
     * does not: when Wi-Fi arrives its wake re-checks
     * the budget and re-parks as budget/both if the
     * budget has filled meanwhile.
     */
    fun updaterBudgetWakeNeeded(
        gateParked: Boolean,
        hasPendingRecord: Boolean,
        reason: UpdaterParkReason,
    ): Boolean = updaterWakeNeeded(
        gateParked, hasPendingRecord,
    ) && reason != UpdaterParkReason.WIFI

    /**
     * True while a podcast episode waits on the Wi-Fi
     * gate (v4.51 Core 1). Episodes stay in the podcast
     * queue; this only names the held truth the wake
     * arming reads, exactly like the WAITING_BUDGET
     * reading the boundary wake already used.
     */
    fun hasWifiWaitingEpisode(
        statuses: List<PodcastDownloadStatus>,
    ): Boolean = statuses.any {
        it == PodcastDownloadStatus.WAITING_WIFI
    }

    /**
     * UNMETERED Wi-Fi wake for a WAITING_WIFI episode
     * (v4.51 Core 1): process death/reboot used to
     * strand it until the app was opened by hand,
     * while songs and the updater already woke on
     * Wi-Fi. The wake only pokes the podcast queue,
     * which re-checks Wi-Fi, budget, schedule and
     * storage before starting — it can never bypass a
     * gate. One suppression, mirroring the updater's
     * v4.50 budget-park rule: on a proven unmetered
     * connection ([meteredNow] false, fail-closed
     * reading) whose budget still pauses, Wi-Fi is
     * already here and is not the blocker — arming
     * would refire the 60-second validated backstop
     * into a still-PAUSE budget forever. That episode
     * instead arms the budget-boundary wake (the
     * caller ORs [hasWifiWaitingEpisode] there), and
     * the boundary wake re-checks every gate. While
     * metered (or captive/unknown, which reads
     * metered), Wi-Fi arrival is a real release step
     * even with the budget full — unmetered may also
     * release the budget itself — so the wake arms.
     */
    fun podcastWifiWakeNeeded(
        statuses: List<PodcastDownloadStatus>,
        budgetPausedNow: Boolean,
        meteredNow: Boolean,
        scheduleBlockedNow: Boolean = false,
    ): Boolean = hasWifiWaitingEpisode(statuses) &&
        !(!meteredNow &&
            (budgetPausedNow || scheduleBlockedNow))

    /**
     * Song Wi-Fi wake with the validated-Wi-Fi loop
     * closed (v4.52 Core 1). A WIFI-stamp / Wi-Fi-only
     * held job arms the UNMETERED wake exactly as
     * before while Wi-Fi is absent or captive — its
     * arrival is a real release step. But on proven
     * validated Wi-Fi ([validatedWifiNow]) Wi-Fi is
     * already here: if the budget still pauses or the
     * schedule still waits, Wi-Fi is not the blocker
     * and the 60-second validated backstop would
     * refire into that same blocker forever (the song
     * twin of the updater v4.50 / podcast v4.51
     * budget loop). Suppress then: the budget
     * boundary wake carries a budget-held job
     * (anyUngrantedHeldJob) and the schedule wake
     * carries a schedule-held one
     * ([wifiHeldNeedsScheduleWake]). With neither
     * blocker the bounded backstop still arms, so a
     * transient hold (engine unpacking, storage)
     * releases without a manual open. A live grant
     * exempts its job throughout, as before.
     */
    fun songWifiWakeNeeded(
        jobs: List<DownloadQueueUx.PendingJob>,
        nowMs: Long,
        wifiBlockedNow: Boolean,
        validatedWifiNow: Boolean,
        budgetPausedNow: Boolean,
        scheduleBlockedNow: Boolean,
    ): Boolean {
        val wifiHeld = needsWifiWake(jobs, nowMs) ||
            (wifiBlockedNow &&
                anyUngrantedHeldJob(jobs, nowMs))
        if (!wifiHeld) return false
        return !(validatedWifiNow &&
            (budgetPausedNow || scheduleBlockedNow))
    }

    /**
     * Schedule wake for a WIFI-stamp held job (v4.52
     * Core 1): the stamp names the first gate that
     * held the job, not the only one. When the
     * schedule also waits — outside the window, quiet
     * hours, or waiting for the charger — the window
     * opening is a real release step, so the schedule
     * wake arms for it too; before, only a SCHEDULE
     * stamp armed it and a WIFI-stamp job on validated
     * Wi-Fi (Wi-Fi wake suppressed above) had no wake
     * left at all after process death. A schedule
     * wait for Wi-Fi itself does not arm here: the
     * UNMETERED Wi-Fi wake already covers that
     * arrival, and arming both only duplicated it.
     * NEVER_ALLOWED still arms nothing the caller can
     * use (wakeDelaySeconds returns null and the wake
     * is cancelled), exactly as for a SCHEDULE stamp.
     */
    fun wifiHeldNeedsScheduleWake(
        jobs: List<DownloadQueueUx.PendingJob>,
        nowMs: Long,
        scheduleStatus: ScheduleStatus,
    ): Boolean =
        needsWifiWake(jobs, nowMs) &&
            scheduleStatus.decision ==
            ScheduleDecision.WAIT &&
            scheduleStatus.reason !=
            ScheduleWaitReason.WAITING_WIFI

    /**
     * One episode as the wake arming sees it (v4.52
     * Core 2): its queue status plus whether the
     * Wi-Fi gate blocks it right now (global
     * Wi-Fi-only, or its own auto/forced rule, on a
     * metered connection — computed by the caller,
     * which owns the live network reading).
     */
    data class PodcastWakeEpisode(
        val status: PodcastDownloadStatus,
        val wifiGated: Boolean,
    )

    /**
     * Podcast Wi-Fi wake for a stranded stamp (v4.52
     * Core 2): an episode stamped WAITING_SCHEDULE or
     * WAITING_BUDGET (or plain QUEUED) that is ALSO
     * Wi-Fi-blocked used to arm no Wi-Fi wake — only
     * WAITING_WIFI did — so after process death the
     * schedule/budget wake fired into metered data,
     * the episode stayed held, and nothing woke it
     * when Wi-Fi later arrived. Now any queued /
     * gate-waiting episode the Wi-Fi gate blocks
     * arms the UNMETERED wake; the poke re-checks
     * every gate, so it can never bypass one. The
     * v4.51 suppression is kept whole: on proven
     * unmetered Wi-Fi whose budget still pauses (or
     * whose schedule still waits) Wi-Fi is not the
     * blocker, the 60-second backstop must not loop,
     * and the boundary / schedule wake carries the
     * episode instead. While metered, Wi-Fi arrival
     * may release the budget too, so it arms even
     * with the budget full.
     */
    fun podcastStrandedWifiWakeNeeded(
        episodes: List<PodcastWakeEpisode>,
        budgetPausedNow: Boolean,
        meteredNow: Boolean,
        scheduleBlockedNow: Boolean = false,
    ): Boolean {
        val wifiHeld = episodes.any { episode ->
            (episode.status ==
                PodcastDownloadStatus.QUEUED ||
                episode.status ==
                PodcastDownloadStatus.WAITING_WIFI ||
                episode.status ==
                PodcastDownloadStatus.WAITING_BUDGET ||
                episode.status ==
                PodcastDownloadStatus.WAITING_SCHEDULE) &&
                (episode.status ==
                    PodcastDownloadStatus.WAITING_WIFI ||
                    episode.wifiGated)
        }
        if (!wifiHeld) return false
        return !(!meteredNow &&
            (budgetPausedNow || scheduleBlockedNow))
    }
}
