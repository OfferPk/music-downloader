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
        /** v4.45: auto retries spent; cap stays 3. */
        val retryCount: Int = 0,
        /**
         * v4.57: known title at submit time,
         * display state only — never identity.
         * Null when the title was never known;
         * the card falls back to the URL.
         */
        val heldLabel: String? = null,
    ) {
        /** Held-store gate stamp for this exact job. */
        val heldGate: DownloadQueueUx.HeldGate
            get() = when (gate) {
                Gate.WIFI -> DownloadQueueUx.HeldGate.WIFI
                Gate.BUDGET -> DownloadQueueUx.HeldGate.BUDGET
                Gate.SCHEDULE ->
                    DownloadQueueUx.HeldGate.SCHEDULE
            }

        /**
         * Exact held-store line for spilling this job
         * (v4.44): gate stamp, category, options and
         * every flag ride unchanged — a spilled job is
         * the same job, never a plainer copy. No gate
         * grant is minted by the spill.
         */
        fun toPendingJob(): DownloadQueueUx.PendingJob =
            DownloadQueueUx.PendingJob(
                owner, url, category, options,
                heldGate = heldGate,
                wifiOnly = wifiOnly,
                aiOrigin = aiOrigin,
                manualAsk = manualAsk,
                retryCount = retryCount,
                heldLabel = HeldJobLabel.clean(heldLabel),
            )
    }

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
                retryCount = state.retryCount,
                heldLabel =
                    HeldJobLabel.clean(state.heldLabel),
            )
            is DownloadState.QueuedForBudget -> Job(
                owner, Gate.BUDGET, state.url,
                state.category, state.options,
                wifiOnly = state.wifiOnly,
                aiOrigin = state.aiOrigin,
                manualAsk = state.manualAsk,
                retryCount = state.retryCount,
                heldLabel =
                    HeldJobLabel.clean(state.heldLabel),
            )
            is DownloadState.QueuedForSchedule -> Job(
                owner, Gate.SCHEDULE, state.url,
                state.category, state.options,
                scheduleReason = state.reason,
                wifiOnly = state.wifiOnly,
                aiOrigin = state.aiOrigin,
                manualAsk = state.manualAsk,
                retryCount = state.retryCount,
                heldLabel =
                    HeldJobLabel.clean(state.heldLabel),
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
     * Slot occupied (v4.44): a gate-waiting job owns
     * the engine state exactly like a queued/running
     * job. DownloadQueue.isBusy cannot see the waiting
     * slot, so every Error / Duplicate / placeholder /
     * Idle publish guard must ask this — otherwise an
     * ungated second job (or a plain error) overwrote
     * the waiting job and its link was gone.
     */
    fun occupied(
        state: DownloadState,
        queueBusy: Boolean,
    ): Boolean = queueBusy || isWaiting(state)

    /**
     * Same-pair merge (v4.44): a re-submit of the pair
     * already waiting keeps ONE waiting job with the
     * stricter flags — Wi-Fi-only OR, manual ask OR,
     * AI origin preserved (the waiting copy's first).
     * The new claim's gate is the latest gate truth.
     * Null when either state is not waiting or the
     * pairs differ (url/category/options).
     */
    fun mergedWaiting(
        current: DownloadState,
        waiting: DownloadState,
    ): DownloadState? {
        val cur = WaitingJobs.jobFor("", current)
            ?: return null
        val next = WaitingJobs.jobFor("", waiting)
            ?: return null
        if (cur.url != next.url ||
            cur.category != next.category ||
            cur.options != next.options
        ) {
            return null
        }
        val wifiOnly = cur.wifiOnly || next.wifiOnly
        val aiOrigin = cur.aiOrigin ?: next.aiOrigin
        val manualAsk = cur.manualAsk || next.manualAsk
        // v4.45: spent retries never reset by a merge.
        val retryCount = maxOf(cur.retryCount, next.retryCount)
        // v4.57: first known title wins; a re-submit
        // that knows the title fills a waiting job
        // that did not, and a plain re-submit never
        // erases a known one. Display only — the
        // pair identity above ignores the label.
        val heldLabel = cur.heldLabel ?: next.heldLabel
        return when (waiting) {
            is DownloadState.QueuedForWifi -> waiting.copy(
                wifiOnly = wifiOnly,
                aiOrigin = aiOrigin,
                manualAsk = manualAsk,
                retryCount = retryCount,
                heldLabel = heldLabel,
            )
            is DownloadState.QueuedForBudget -> waiting.copy(
                wifiOnly = wifiOnly,
                aiOrigin = aiOrigin,
                manualAsk = manualAsk,
                retryCount = retryCount,
                heldLabel = heldLabel,
            )
            is DownloadState.QueuedForSchedule ->
                waiting.copy(
                    wifiOnly = wifiOnly,
                    aiOrigin = aiOrigin,
                    manualAsk = manualAsk,
                    retryCount = retryCount,
                    heldLabel = heldLabel,
                )
            else -> null
        }
    }

    /**
     * What an ungated enqueue must do with the waiting
     * slot first (v4.44). A second, different job may
     * never publish its placeholder / FetchingInfo over
     * a waiting job: the exact waiting job spills to
     * the held store first ([Spill]), and only then
     * may the slot be claimed. The same pair ungated
     * is that waiting job itself starting ([SamePair]:
     * claim it exactly, merge its stricter flags into
     * the queued task, no held duplicate). [Clear]
     * means nothing waits.
     */
    sealed interface EnqueuePlan {
        data object Clear : EnqueuePlan
        data class SamePair(
            val job: WaitingJobs.Job,
            val state: DownloadState,
        ) : EnqueuePlan
        data class Spill(
            val job: WaitingJobs.Job,
            val state: DownloadState,
        ) : EnqueuePlan
    }

    fun planEnqueue(
        state: DownloadState,
        owner: String,
        url: String,
        category: ContentCategory?,
        options: String?,
    ): EnqueuePlan {
        val job = WaitingJobs.jobFor(owner, state)
            ?: return EnqueuePlan.Clear
        return if (holdsOther(state, url, category, options)) {
            EnqueuePlan.Spill(job, state)
        } else {
            EnqueuePlan.SamePair(job, state)
        }
    }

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
     * Run [block] under the claim lock (v4.44): an
     * ungated enqueue holds it across prepare +
     * placeholder + queue-add, so a gated submit
     * cannot claim the waiting slot in between and
     * then be overwritten by the queued job's start.
     * The gated claim then sees the queue busy and
     * overflows to the held store, kept. Reentrant:
     * [claim]/[prepareEnqueue] inside are safe.
     */
    fun <T> withSlotLock(block: () -> T): T =
        synchronized(claimLock, block)

    /**
     * Publish [next] (Error / Duplicate / Idle) only
     * while the slot is unoccupied, checked and
     * written under the claim lock (v4.44): a waiting
     * job claimed in the race window is never
     * overwritten. False = occupied, nothing written;
     * the caller keeps its link via the held path.
     */
    fun publishUnlessOccupied(
        flow: kotlinx.coroutines.flow.MutableStateFlow<DownloadState>,
        queueBusy: () -> Boolean,
        next: DownloadState,
    ): Boolean = synchronized(claimLock) {
        if (occupied(flow.value, queueBusy())) {
            false
        } else {
            flow.value = next
            true
        }
    }

    /** Outcome of [prepareEnqueue]. */
    sealed interface PrepareResult {
        /**
         * Slot is free for the enqueue. [samePair] is
         * the waiting job this enqueue IS (its stricter
         * flags merge into the queued task), or null
         * when nothing waited / the waiting job spilled
         * to the held store.
         */
        data class Ready(val samePair: WaitingJobs.Job?) :
            PrepareResult

        /**
         * The waiting job could not spill (held store
         * full) or the slot kept changing: the enqueue
         * must NOT proceed — proceeding would overwrite
         * the waiting job. Nothing was deleted.
         */
        data object Refused : PrepareResult
    }

    /**
     * Prepare the waiting slot for an ungated enqueue
     * (v4.44): spill a different waiting job to the
     * held store via [spill] (true = saved) BEFORE
     * claiming the slot, or claim the same-pair
     * waiting job exactly. Bounded re-plan when the
     * slot changes under the CAS; a spilled copy that
     * then loses the CAS stays saved (held merge
     * dedupes), never deleted.
     */
    fun prepareEnqueue(
        flow: kotlinx.coroutines.flow.MutableStateFlow<DownloadState>,
        owner: String,
        url: String,
        category: ContentCategory?,
        options: String?,
        spill: (WaitingJobs.Job) -> Boolean,
    ): PrepareResult {
        repeat(3) {
            when (val plan = planEnqueue(
                flow.value, owner, url, category, options,
            )) {
                EnqueuePlan.Clear ->
                    return PrepareResult.Ready(null)
                is EnqueuePlan.SamePair -> {
                    if (claimForStart(flow, plan.state)) {
                        return PrepareResult.Ready(plan.job)
                    }
                }
                is EnqueuePlan.Spill -> {
                    if (!spill(plan.job)) {
                        return PrepareResult.Refused
                    }
                    if (claimForStart(flow, plan.state)) {
                        return PrepareResult.Ready(null)
                    }
                }
            }
        }
        // Slot kept changing: only proceed if it is
        // genuinely clear now.
        return if (isWaiting(flow.value)) {
            PrepareResult.Refused
        } else {
            PrepareResult.Ready(null)
        }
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
        val current = flow.value
        // v4.44 same-pair re-claim: merge the stricter
        // flags into the one waiting job instead of
        // overflowing a duplicate or dropping the
        // tighter Wi-Fi / manual-ask truth. This holds
        // even while the queue is busy elsewhere — the
        // job stays waiting, nothing starts.
        mergedWaiting(current, waiting)?.let { merged ->
            return@synchronized merged == current ||
                flow.compareAndSet(current, merged)
        }
        if (busy()) return@synchronized false
        if (holdsOther(current, url, category, options)) {
            return@synchronized false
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
    fun dialogKey(state: DownloadState): String? {
        // v4.44: flags are part of the exact identity —
        // a stricter same-pair merge re-shows the dialog
        // truthfully instead of staying hidden.
        val job = WaitingJobs.jobFor("", state) ?: return null
        val flags = "${job.wifiOnly}|${job.manualAsk}|" +
            "${job.aiOrigin}"
        return when (state) {
            is DownloadState.QueuedForWifi ->
                "wifi|$flags|${state.category?.name}|" +
                    "${state.options}|${state.url}"
            is DownloadState.QueuedForBudget ->
                "budget|$flags|${state.category?.name}|" +
                    "${state.options}|${state.url}"
            is DownloadState.QueuedForSchedule ->
                "schedule|${state.reason}|$flags|" +
                    "${state.category?.name}|" +
                    "${state.options}|${state.url}"
            else -> null
        }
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
    ): Boolean {
        if (job.owner != owner) return false
        val current = WaitingJobs.jobFor(owner, state)
            ?: return false
        // v4.57: the known title is display state,
        // never identity — a card tap naming the
        // same gate + pair + flags matches whatever
        // label either copy carries, and a label
        // arriving late can never make Cancel /
        // Download Now Anyway miss its own job.
        return current.copy(heldLabel = null) ==
            job.copy(heldLabel = null)
    }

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

    /**
     * Download Now Anyway identity (v4.44): claim
     * ONLY the exact waiting job the tap named —
     * owner + URL + category + options + gate +
     * Wi-Fi flag + origin/manual ask must still match
     * the slot. Any mismatch (cancelled, replaced,
     * auto-started, another category/options copy)
     * is a no-op: nothing is Idled and no mixed
     * category/options job starts.
     */
    fun claimForStartJob(
        flow: kotlinx.coroutines.flow.MutableStateFlow<DownloadState>,
        owner: String,
        job: WaitingJobs.Job,
    ): Boolean {
        val current = flow.value
        return matchesJob(current, owner, job) &&
            claimForStart(flow, current)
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
