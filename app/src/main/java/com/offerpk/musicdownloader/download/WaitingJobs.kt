package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory

/**
 * Gate-held jobs for the queue screen (v3.43).
 *
 * Each engine holds at most one Wi-Fi / budget / schedule job
 * outside [DownloadQueue], in its own state. The queue screen
 * used to read only the YouTube engine's state, so a held
 * Facebook or TikTok job was invisible there: the screen could
 * say "empty" while a saved job waited, and there was no
 * Download Now Anyway / Cancel Waiting for it on that screen.
 * This pure decision collects the held job from every engine,
 * keeping each job's own owner, gate, category and options
 * snapshot together so its card, label and actions can never
 * be routed to another engine or another job's choice.
 */
object WaitingJobs {

    enum class Gate { WIFI, BUDGET, SCHEDULE }

    data class Job(
        val owner: String,
        val gate: Gate,
        val url: String,
        val category: ContentCategory?,
        val options: String?,
        /** Scheduler truth for a schedule-held job (v4.24). */
        val scheduleReason: ScheduleWaitReason? = null,
        /** v4.41: the waiting job's own Wi-Fi flag. */
        val wifiOnly: Boolean = false,
        /** v4.43: AI origin + manual ask of this job. */
        val aiOrigin: AiJobOrigin? = null,
        val manualAsk: Boolean = false,
    )

    /**
     * Held jobs in a stable source order (YouTube, Facebook,
     * TikTok). A state that is not gate-held, or a held state
     * with a blank link (nothing honest to show or start),
     * contributes no card.
     */
    fun fromStates(
        youtube: DownloadState,
        facebook: DownloadState,
        tiktok: DownloadState,
    ): List<Job> = listOfNotNull(
        jobOf("youtube", youtube),
        jobOf("facebook", facebook),
        jobOf("tiktok", tiktok),
    )

    /** The held job [state] describes for [owner], or null. */
    fun jobFor(owner: String, state: DownloadState): Job? =
        jobOf(owner, state)

    private fun jobOf(owner: String, state: DownloadState): Job? =
        when (state) {
            is DownloadState.QueuedForWifi -> Job(
                owner, Gate.WIFI, state.url,
                state.category, state.options,
                wifiOnly = state.wifiOnly,
                aiOrigin = state.aiOrigin,
                manualAsk = state.manualAsk,
            )
            is DownloadState.QueuedForBudget -> Job(
                owner, Gate.BUDGET, state.url,
                state.category, state.options,
                wifiOnly = state.wifiOnly,
                aiOrigin = state.aiOrigin,
                manualAsk = state.manualAsk,
            )
            is DownloadState.QueuedForSchedule -> Job(
                owner, Gate.SCHEDULE, state.url,
                state.category, state.options,
                scheduleReason = state.reason,
                wifiOnly = state.wifiOnly,
                aiOrigin = state.aiOrigin,
                manualAsk = state.manualAsk,
            )
            else -> null
        }?.takeIf { it.url.isNotBlank() }
}

/**
 * Atomic waiting-slot claim + exact-state transitions
 * (v4.42). Each engine's state flow holds at most one
 * gate-held job. The old submit/park paths checked
 * "slot free?" and then wrote the waiting state as two
 * separate steps: two gate-ejects (or a submit racing
 * an eject) could both see the slot free and the second
 * write silently overwrote the first held job — the
 * link was gone, not saved anywhere. The release paths
 * had the mirror race: they captured the waiting job,
 * re-read whatever state was current later, and a stale
 * caller could Idle a NEWER waiting job and start the
 * old (already cancelled) URL.
 *
 * Rules now, shared by YouTube/Facebook/TikTok:
 * - [claim] checks busy/other-held and publishes the
 *   waiting state in one locked step, CAS-guarded
 *   against the exact state observed, so a writer
 *   outside the lock (cancel, progress) also wins
 *   instead of being overwritten. False means the
 *   caller must overflow the job to the held store —
 *   never drop it.
 * - [transition] / [claimForStart] only ever move the
 *   EXACT captured waiting state (compareAndSet): a
 *   cancelled job cannot resurrect, and a stale caller
 *   cannot Idle or start over a newer waiting job.
 */
object WaitingSlot {

    private val claimLock = Any()

    /** True while [state] is a gate-held waiting job. */
    fun isWaiting(state: DownloadState): Boolean =
        state is DownloadState.QueuedForWifi ||
            state is DownloadState.QueuedForBudget ||
            state is DownloadState.QueuedForSchedule

    /**
     * Pair identity (v3.99): [state] holds a different
     * job than url+category+options. The same link held
     * as Songs must not be overwritten by its Naat copy;
     * the second variant overflows to the held store.
     */
    fun holdsOther(
        state: DownloadState,
        url: String,
        category: ContentCategory?,
        options: String?,
    ): Boolean = when (state) {
        is DownloadState.QueuedForWifi ->
            state.url != url || state.category != category ||
                state.options != options
        is DownloadState.QueuedForBudget ->
            state.url != url || state.category != category ||
                state.options != options
        is DownloadState.QueuedForSchedule ->
            state.url != url || state.category != category ||
                state.options != options
        else -> false
    }

    /**
     * Claim the waiting slot for [waiting] atomically:
     * only while the owner is not busy in the queue and
     * no different job already waits, and only over the
     * exact state observed inside the lock. True = the
     * job now waits in the slot; false = overflow it to
     * the held store (kept, never dropped).
     */
    fun claim(
        flow: kotlinx.coroutines.flow.MutableStateFlow<DownloadState>,
        waiting: DownloadState,
        busy: () -> Boolean,
        url: String,
        category: ContentCategory?,
        options: String?,
    ): Boolean = synchronized(claimLock) {
        if (busy()) return false
        val current = flow.value
        if (holdsOther(current, url, category, options)) {
            return false
        }
        // CAS against the observed state: a cancel or a
        // newer job landing outside the lock between the
        // read and the write wins; this job overflows.
        flow.compareAndSet(current, waiting)
    }

    /**
     * Move the exact captured waiting state to [next]
     * (gate reason changed while waiting). False when
     * the slot no longer holds that exact job — it was
     * cancelled or replaced, and must not resurrect.
     */
    fun transition(
        flow: kotlinx.coroutines.flow.MutableStateFlow<DownloadState>,
        expected: DownloadState,
        next: DownloadState,
    ): Boolean = flow.compareAndSet(expected, next)

    /**
     * Claim the exact captured waiting job for starting:
     * Idle only that state. Exactly one caller wins;
     * every stale/racing caller gets false and must not
     * start the old URL.
     */
    fun claimForStart(
        flow: kotlinx.coroutines.flow.MutableStateFlow<DownloadState>,
        expected: DownloadState,
    ): Boolean = flow.compareAndSet(expected, DownloadState.Idle)

    /**
     * Cancel only the exact captured waiting job.
     * True when this call cleared it (the caller then
     * drains held overflow); false when it was already
     * gone or replaced — nothing of a newer job's is
     * touched.
     */
    fun cancelExact(
        flow: kotlinx.coroutines.flow.MutableStateFlow<DownloadState>,
        expected: DownloadState,
    ): Boolean = isWaiting(expected) &&
        flow.compareAndSet(expected, DownloadState.Idle)

    /**
     * Stable identity of one waiting job for the gate
     * dialog's "Later" hide (v4.42): gate + pair
     * identity, so hiding one job's dialog never hides
     * the next job's, and a gate-reason change for the
     * same job re-shows the truth. Null when not waiting.
     */
    fun dialogKey(state: DownloadState): String? = when (state) {
        is DownloadState.QueuedForWifi ->
            "wifi|${state.category?.name}|${state.options}|${state.url}"
        is DownloadState.QueuedForBudget ->
            "budget|${state.category?.name}|${state.options}|${state.url}"
        is DownloadState.QueuedForSchedule ->
            "schedule|${state.reason}|${state.category?.name}|" +
                "${state.options}|${state.url}"
        else -> null
    }

    /**
     * Cancel identity (v4.43, Core 4): a queue-card
     * Cancel tap names ONE waiting job — owner + URL +
     * category + options + gate (+ its Wi-Fi flag).
     * The slot must still hold exactly that job; a
     * stale or double tap after the next job took the
     * slot is a no-op, never a cancel of the next job.
     */
    fun matchesJob(
        state: DownloadState,
        owner: String,
        job: WaitingJobs.Job,
    ): Boolean = job.owner == owner &&
        WaitingJobs.jobFor(owner, state) == job

    /**
     * Cancel only the waiting job [job] names, CAS on
     * the exact captured state. False = mismatch or
     * already gone; nothing else is touched.
     */
    fun cancelJob(
        flow: kotlinx.coroutines.flow.MutableStateFlow<DownloadState>,
        owner: String,
        job: WaitingJobs.Job,
    ): Boolean {
        val current = flow.value
        return matchesJob(current, owner, job) &&
            cancelExact(flow, current)
    }
}

/**
 * Preview update-engine-retry decision (v4.43,
 * Core 3). The retry used to write its Downloading
 * state straight over whatever the slot held: a
 * gate-held waiting job vanished, and the retry
 * itself downloaded with no intended category. Now:
 * - a DIFFERENT waiting job holds the slot: the
 *   retry job is held-saved behind it (kept, with
 *   its intended category/options), never an
 *   overwrite;
 * - the SAME job already waits: refuse — it is
 *   already held truthfully and gates are never
 *   bypassed by a retry tap;
 * - update running / extractor busy: refuse
 *   (double-tap safe, as before);
 * - otherwise start, via a CAS transition from the
 *   exact state observed.
 */
object PreviewRetryPolicy {

    enum class Decision { START, REFUSE, HELD_SAVE }

    fun decide(
        state: DownloadState,
        url: String,
        category: ContentCategory?,
        options: String?,
        updateRunning: Boolean,
        extractorBusy: Boolean,
    ): Decision = when {
        // Waiting truth first: another job held means
        // this retry is kept behind it even while the
        // extractor is busy elsewhere.
        WaitingSlot.isWaiting(state) ->
            if (WaitingSlot.holdsOther(
                    state, url, category, options,
                )
            ) {
                Decision.HELD_SAVE
            } else {
                Decision.REFUSE
            }
        updateRunning || extractorBusy -> Decision.REFUSE
        state is DownloadState.Downloading ||
            state is DownloadState.FetchingInfo ||
            state is DownloadState.Preparing ->
            Decision.REFUSE
        else -> Decision.START
    }
}
