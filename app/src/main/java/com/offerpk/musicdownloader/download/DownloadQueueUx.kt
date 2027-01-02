package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import kotlin.math.roundToLong

/**
 * Pure queue-screen logic (v2.49): grouped retry selection, size
 * estimates and the pending-downloads persistence format. Kept free
 * of Android types so every rule is unit-testable; the screen and
 * [com.offerpk.musicdownloader.MusicApp] only map their state in.
 */
/**
 * Persisted AI origin of one queue job (v4.43): the
 * exact AI entry (videoId + category) that queued
 * it. This is what lets Remove / AI-off cancel
 * exactly that job and lets Wi-Fi-only tighten
 * exactly the AI jobs already queued, without ever
 * touching a manual copy of the same song. It rides
 * the live task, the pending mirror, the held store
 * and failed history; it is queue state only and
 * never enters a backup.
 */
data class AiJobOrigin(
    val videoId: String,
    val category: ContentCategory,
) {
    companion object {
        /** Clean origin or null — never guess one. */
        fun of(
            videoId: String?,
            category: ContentCategory?,
        ): AiJobOrigin? {
            val id = videoId?.trim().orEmpty()
            if (category == null ||
                !id.matches(Regex("[A-Za-z0-9_-]{6,128}"))
            ) {
                return null
            }
            return AiJobOrigin(id, category)
        }
    }
}

object DownloadQueueUx {

    /** One queue row reduced to what the UX rules need. */
    data class Job(
        val owner: String,
        val url: String,
        val status: DownloadQueue.JobStatus,
        val category: ContentCategory? = null,
        /** Per-job options snapshot (v3.38), opaque here. */
        val options: String? = null,
        /** Only meaningful for ACTIVE jobs; queued rows share the
         * engine's state flow, so their percent/bytes would really
         * describe the active job and must never be counted. */
        val percent: Float = -1f,
        val downloadedBytes: Long = 0L,
        /** v4.32: explicit gate-bypass grant, if any. */
        val gateOverride: Boolean = false,
        val gateOverrideAtMs: Long = 0L,
        /** v4.36: QUEUED card that is really backoff. */
        val retryWaiting: Boolean = false,
        /** v4.40: per-job Wi-Fi-only (automatic AI). */
        val wifiOnly: Boolean = false,
    )

    /**
     * Move-to-front eligibility (v4.36): only a job
     * really in line — QUEUED and not in auto-retry
     * backoff — may move, and only its exact pair
     * (owner+url+category+options) counts. An active,
     * failed or backoff card, or the other variant
     * of the same link, is never the target.
     */
    fun canMoveToFront(job: Job): Boolean =
        job.status == DownloadQueue.JobStatus.QUEUED &&
            !job.retryWaiting

    fun moveToFrontTarget(
        jobs: List<Job>,
        owner: String,
        url: String,
        category: ContentCategory?,
        options: String?,
    ): Job? = jobs.firstOrNull {
        canMoveToFront(it) &&
            it.owner == owner && it.url == url &&
            it.category == category && it.options == options
    }

    /**
     * Move-to-front button visibility (v4.38): the job
     * already first in line has nowhere to move, so its
     * button hides instead of offering a no-op tap.
     * [position] is the 1-based place in line; null
     * (place not numbered) keeps the button, matching
     * the pre-v4.38 behaviour for unnumbered cards.
     */
    fun showMoveToFront(job: Job, position: Int?): Boolean =
        canMoveToFront(job) && position != 1

    /**
     * Podcast move-to-front visibility (v4.38): only a
     * really-queued episode that is not already the
     * first queued episode. [queuedIndex] counts QUEUED
     * episodes only — waiting episodes ahead in saved
     * order are gate-held, not a place in this line.
     */
    fun showPodcastMoveToFront(
        isQueued: Boolean,
        queuedIndex: Int,
    ): Boolean = isQueued && queuedIndex > 0

    /**
     * Queue category filter (v4.38), display-only: it
     * hides cards, never jobs. Bulk actions and their
     * counts always stay on the whole list, so a filter
     * can never shrink what Cancel-all / Retry-all /
     * Clear really touches. Podcast is its own filter,
     * never folded into a song category.
     */
    enum class CategoryFilter {
        ALL, SONGS, NAAT, QAWWALI, AUTO, PODCAST,
    }

    /** Does a song-engine card show under [filter]? */
    fun matchesFilter(
        filter: CategoryFilter,
        category: ContentCategory?,
    ): Boolean = when (filter) {
        CategoryFilter.ALL -> true
        CategoryFilter.SONGS ->
            category == ContentCategory.SONGS
        CategoryFilter.NAAT ->
            category == ContentCategory.NAAT
        CategoryFilter.QAWWALI ->
            category == ContentCategory.QAWWALI
        CategoryFilter.AUTO -> category == null
        CategoryFilter.PODCAST -> false
    }

    /** Does a podcast card show under [filter]? */
    fun matchesPodcastFilter(
        filter: CategoryFilter,
    ): Boolean =
        filter == CategoryFilter.ALL ||
            filter == CategoryFilter.PODCAST

    /**
     * Chip counts (v4.38): how many cards each filter
     * would show. [categories] is every song-engine
     * card on screen (snapshot + waiting + held);
     * [podcastCount] is the podcast cards. ALL is the
     * sum, so the chips always add up to the screen.
     */
    fun filterCounts(
        categories: List<ContentCategory?>,
        podcastCount: Int,
    ): Map<CategoryFilter, Int> {
        val counts = CategoryFilter.entries.associateWith {
            filter ->
            when (filter) {
                CategoryFilter.ALL ->
                    categories.size + podcastCount
                CategoryFilter.PODCAST -> podcastCount
                else -> categories.count {
                    matchesFilter(filter, it)
                }
            }
        }
        return counts
    }

    /** Active-download bar truth (v4.38). */
    enum class ActiveProgress { DETERMINATE, INDETERMINATE }

    /**
     * An active job whose percent is not known yet
     * (-1 / NaN) gets an indeterminate bar — never a
     * frozen 0% bar that looks stuck, and never a
     * made-up percent. A known percent (even past
     * 100 from a noisy tick) is determinate; the
     * caller clamps the fraction.
     */
    fun activeProgress(percent: Float): ActiveProgress =
        if (percent.isNaN() || percent < 0f) {
            ActiveProgress.INDETERMINATE
        } else {
            ActiveProgress.DETERMINATE
        }

    data class Summary(
        val activeCount: Int,
        val queuedCount: Int,
        val failedCount: Int,
        /** Bytes already downloaded by active jobs. */
        val downloadedBytes: Long,
        /**
         * Estimated total size of the active jobs whose percent is
         * known, or null when no active job can be estimated yet.
         * Queued / starting jobs are counted in [unknownSizeCount]
         * instead of being guessed at.
         */
        val estimatedTotalBytes: Long?,
        val unknownSizeCount: Int,
        /** Downloaded bytes of estimable jobs only (v3.75). */
        val estimableDownloadedBytes: Long = 0L,
    ) {
        /**
         * Estimated bytes still to come for the estimable
         * jobs. Unknown-size jobs' bytes never subtract
         * here (v3.75) — that understated the remainder.
         */
        val estimatedRemainingBytes: Long?
            get() = estimatedTotalBytes?.let {
                (it - estimableDownloadedBytes).coerceAtLeast(0L)
            }
    }

    /** Saturating add: extreme bytes never wrap negative. */
    fun saturatingAdd(a: Long, b: Long): Long {
        val x = a.coerceAtLeast(0L)
        val y = b.coerceAtLeast(0L)
        return if (Long.MAX_VALUE - x < y) Long.MAX_VALUE else x + y
    }

    /**
     * Total size implied by [downloadedBytes] at [percent], or null
     * when it cannot be known yet (percent unknown / not started /
     * no bytes yet). A finished percent returns the bytes as-is.
     * Tiny percents are treated as unknown: 1 KB at 0.01% would
     * "estimate" 10 MB from noise in the first progress tick.
     */
    fun estimateTotalBytes(downloadedBytes: Long, percent: Float): Long? {
        if (downloadedBytes <= 0L || percent.isNaN()) return null
        if (percent >= 100f) return downloadedBytes
        if (percent < MIN_ESTIMATE_PERCENT) return null
        val estimate = (downloadedBytes * 100.0 / percent).roundToLong()
        return estimate.coerceAtLeast(downloadedBytes)
    }

    private const val MIN_ESTIMATE_PERCENT = 0.5f

    fun summarize(jobs: List<Job>): Summary {
        val active = jobs.filter { it.status == DownloadQueue.JobStatus.ACTIVE }
        val queued = jobs.count { it.status == DownloadQueue.JobStatus.QUEUED }
        var downloaded = 0L
        var estimableDownloaded = 0L
        var estimated: Long? = null
        var unknown = queued
        for (job in active) {
            downloaded = saturatingAdd(
                downloaded, job.downloadedBytes,
            )
            val total = estimateTotalBytes(job.downloadedBytes, job.percent)
            if (total == null) {
                unknown++
            } else {
                estimableDownloaded = saturatingAdd(
                    estimableDownloaded, job.downloadedBytes,
                )
                estimated = saturatingAdd(estimated ?: 0L, total)
            }
        }
        return Summary(
            activeCount = active.size,
            queuedCount = queued,
            failedCount = jobs.count {
                it.status == DownloadQueue.JobStatus.FAILED
            },
            downloadedBytes = downloaded,
            estimatedTotalBytes = estimated,
            unknownSizeCount = unknown,
            estimableDownloadedBytes = estimableDownloaded,
        )
    }

    /**
     * Failed jobs grouped by owner ("youtube" / "facebook" /
     * "tiktok"), in first-seen owner order. Each group is already
     * de-duplicated by URL, so a link that failed twice retries
     * once, and a link that is active/queued again (retried by
     * hand, auto-retry, restore) is never enqueued a second time.
     */
    fun failedGroups(jobs: List<Job>): Map<String, List<Job>> {
        // v4.28: busy is pair identity — a live Songs
        // variant must not hide a failed Naat variant.
        val busy = jobs.filter {
            it.status == DownloadQueue.JobStatus.ACTIVE ||
                it.status == DownloadQueue.JobStatus.QUEUED
        }.map {
            listOf(it.owner, it.url, it.category?.name, it.options)
        }.toSet()
        // Pair identity (v3.39): the same link failed as
        // Naat/Audio and as Songs/Video-480 is two jobs, not
        // one — dedupe on owner+url+category+options, while
        // the busy check stays owner+url because enqueue
        // itself refuses a second live copy of one link.
        val seen = mutableSetOf<List<String?>>()
        val groups = linkedMapOf<String, MutableList<Job>>()
        for (job in jobs) {
            if (job.status != DownloadQueue.JobStatus.FAILED) continue
            if (job.url.isBlank()) continue
            val key = listOf(
                job.owner, job.url,
                job.category?.name, job.options,
            )
            if (key in busy || !seen.add(key)) continue
            groups.getOrPut(job.owner) { mutableListOf() }.add(job)
        }
        return groups
    }

    /** Every retryable failed job, grouped order preserved. */
    fun retryableFailed(jobs: List<Job>): List<Job> =
        failedGroups(jobs).values.flatten()

    /**
     * Failed jobs by explicit category (v4.00), plus a null
     * Auto bucket. Pair identity and busy-link rules are the
     * same as [failedGroups]: retrying Naat can never touch
     * a Songs row for the same link, and the other pair row
     * stays in history for later.
     */
    fun failedByCategory(
        jobs: List<Job>,
    ): Map<ContentCategory?, List<Job>> {
        val grouped = linkedMapOf<ContentCategory?, MutableList<Job>>()
        failedGroups(jobs).values.flatten().forEach { job ->
            grouped.getOrPut(job.category) { mutableListOf() }.add(job)
        }
        val ordered = linkedMapOf<ContentCategory?, List<Job>>()
        ContentCategory.entries.forEach { category ->
            grouped[category]?.let { ordered[category] = it }
        }
        grouped[null]?.let { ordered[null] = it }
        return ordered
    }

    /**
     * Which of [targets] may enqueue right now (v3.44).
     * Enqueue refuses a second live copy of one owner+link, so
     * submitting both pair variants of a failed link (Naat/
     * Audio and Songs/Video) used to lose the second one: its
     * history row was dropped first, then enqueue refused it.
     * Only the first variant per owner+link goes now; the
     * other keeps its history row and can retry after. A
     * target whose link is already active/queued (in [busy])
     * also stays, instead of its row being dropped for a
     * retry that never starts.
     */
    fun retryNowSelection(
        targets: List<Job>,
        busy: Set<Pair<String, String>>,
    ): List<Job> {
        // v4.28: pair identity; busy set stays owner+url
        // for legacy callers, but two pair variants of
        // one link may both retry (enqueue dedupes pair).
        val seen = mutableSetOf<List<String?>>()
        return targets.filter { job ->
            job.url.isNotBlank() &&
                seen.add(
                    listOf(
                        job.owner, job.url,
                        job.category?.name, job.options,
                    ),
                )
        }
    }

    /**
     * Repair variant retry busy truth (v4.49 Enh 2):
     * the variant submit is refused as already-queued
     * when the EXACT pair — owner + variant link
     * (canonical, so a youtu.be copy of a watch link
     * still counts) + category + options — is already
     * ACTIVE or QUEUED. The caller must then keep the
     * failed history row and say so, instead of
     * dropping the row for a submit that adds nothing.
     * A busy copy in another category/options is a
     * different job and never blocks this retry:
     * categories never mix.
     */
    fun variantRetryBusy(
        jobs: List<Job>,
        owner: String,
        variantUrl: String,
        category: ContentCategory?,
        options: String?,
    ): Boolean = variantUrl.isNotBlank() && jobs.any {
        (it.status == DownloadQueue.JobStatus.ACTIVE ||
            it.status == DownloadQueue.JobStatus.QUEUED) &&
            it.owner == owner &&
            QueueDedupe.canonicalUrlKey(it.url) ==
            QueueDedupe.canonicalUrlKey(variantUrl) &&
            it.category == category &&
            it.options == options
    }

    // ---- Playlist entry cap (v4.48 Core 5) ----

    /**
     * Most distinct playlist entries one share takes.
     * Entries past it are refused and COUNTED in the
     * summary — the old silent take(2000) dropped the
     * remainder without a word, so a 2,500-song
     * playlist reported itself as 2,000.
     */
    const val MAX_PLAYLIST_ENTRIES = 2000

    /** Kept entries plus the exact refused remainder. */
    data class PlaylistCapResult<T>(
        val kept: List<T>,
        /** Distinct entries the playlist really had. */
        val totalDistinct: Int,
        /** Distinct entries past the cap, not taken. */
        val refusedBeyondCap: Int,
    )

    /**
     * Cap already-distinct [entries] at [cap] (v4.48):
     * the first [cap] in playlist order are kept,
     * every later distinct entry is counted refused —
     * never silently cut, and the count is what the
     * summary names. A non-positive cap refuses all
     * (counted), never crashes.
     */
    fun <T> capPlaylistEntries(
        entries: List<T>,
        cap: Int = MAX_PLAYLIST_ENTRIES,
    ): PlaylistCapResult<T> {
        val kept = entries.take(cap.coerceAtLeast(0))
        return PlaylistCapResult(
            kept = kept,
            totalDistinct = entries.size,
            refusedBeyondCap = entries.size - kept.size,
        )
    }

    // ---- Pending-downloads persistence format ----
    // One job per line: "owner|CATEGORY|url" (category may be
    // empty). The legacy "owner|url" line still decodes, so an
    // upgrade never loses a queued job saved by an older version.

    /**
     * Why a held link is waiting (v4.36), for the
     * queue card's reason line. Null on a job saved
     * behind a running/held job with no gate of its
     * own, and on every line saved before v4.36 —
     * the card then says only that it is saved and
     * waiting, never an invented reason.
     */
    enum class HeldGate {
        WIFI, BUDGET, SCHEDULE;

        companion object {
            /** Gate truth from the shared evaluator. */
            fun fromBlock(
                block: DownloadGatePolicy.Block,
            ): HeldGate = when (block) {
                DownloadGatePolicy.Block.WIFI -> WIFI
                DownloadGatePolicy.Block.BUDGET -> BUDGET
                DownloadGatePolicy.Block.SCHEDULE -> SCHEDULE
            }

            /** Unknown token reads as no reason, kept. */
            fun parse(token: String): HeldGate? =
                entries.firstOrNull { it.name == token }
        }
    }

    data class PendingJob(
        val owner: String,
        val url: String,
        val category: ContentCategory? = null,
        /**
         * Per-job options snapshot (v3.38), e.g. Facebook
         * mode:quality chosen at submit time. Opaque to the
         * queue; only the owning engine parses it.
         */
        val options: String? = null,
        /**
         * v4.32: the user explicitly tapped Download Now
         * Anyway / Start Now for THIS job, so its gate
         * bypass survives process death for 48 hours.
         * Automatic drain/Wi-Fi release never sets this.
         */
        val gateOverride: Boolean = false,
        /** When the explicit grant was made (epoch ms). */
        val gateOverrideAtMs: Long = 0L,
        /**
         * v4.36 held reason + since-when, optional:
         * set when a park/submit save knows the gate
         * that held this link. Display truth only —
         * gates re-evaluate at drain/start exactly as
         * before, and an old line without them still
         * decodes and drains unchanged.
         */
        val heldGate: HeldGate? = null,
        /** When this link was first held (epoch ms). */
        val heldAtMs: Long = 0L,
        /**
         * v4.40: this job itself is Wi-Fi-only (an
         * automatic AI pick made while the AI Wi-Fi
         * rule was on), whatever the global Wi-Fi
         * Only setting says later. A live explicit
         * grant still exempts it; a manual job never
         * carries it. Rides queue, pending mirror
         * and held store so the promise survives
         * queueing, parking and process death.
         */
        val wifiOnly: Boolean = false,
        /** v4.43: AI entry that queued this job, if any. */
        val aiOrigin: AiJobOrigin? = null,
        /**
         * v4.43: the user also asked for this exact job
         * by hand (manual submit / Download Now Anyway
         * / Start Now / retry). A manual ask makes the
         * job untouchable by AI Remove / AI-off /
         * Wi-Fi tightening — the manual copy is theirs.
         */
        val manualAsk: Boolean = false,
        /**
         * v4.45: auto-retry backoff truth. [retryAtMs]
         * is when the backoff timer fires (0 = not in
         * backoff); [retryCount] is how many auto
         * retries this failure run has already spent,
         * so the cap stays 3 in total across process
         * death instead of resetting per launch. Both
         * optional: every older line decodes them as 0.
         */
        val retryAtMs: Long = 0L,
        val retryCount: Int = 0,
        /**
         * v4.57: known title at submit time (a
         * Search result's title), display state
         * only. Null on every line saved before
         * v4.57 and on any job whose title was
         * never known — the card then falls back
         * to the URL, never a guessed name. The
         * label is NOT identity: pair keys, merge
         * compatibility, remove and card keys all
         * ignore it, so the same pair with two
         * labels is still one job. Cleaned and
         * capped by [HeldJobLabel] at every
         * encode/decode boundary.
         */
        val heldLabel: String? = null,
    )

    /** Explicit grants live 48 hours, then gates apply. */
    const val GATE_OVERRIDE_TTL_MS: Long =
        48L * 60L * 60L * 1000L

    /**
     * True only for a live explicit grant (v4.32): flag
     * set, timestamp real, not future-dated beyond a
     * small clock skew, and inside the 48-hour window.
     * An expired grant restores GATED — the job itself
     * is always kept, never dropped for expiring.
     */
    fun effectiveGateOverride(
        job: PendingJob,
        nowMs: Long,
    ): Boolean = effectiveGateOverride(
        job.gateOverride, job.gateOverrideAtMs, nowMs,
    )

    /**
     * Same live-grant rule for a queued task's own
     * flag+timestamp (v4.34 start-time recheck): the
     * grant is read from the task when its turn comes,
     * so an explicit tap that upgraded the queued copy
     * counts, and a grant that expired while queued
     * no longer bypasses — the job is gated, kept.
     */
    fun effectiveGateOverride(
        gateOverride: Boolean,
        gateOverrideAtMs: Long,
        nowMs: Long,
    ): Boolean {
        if (!gateOverride || gateOverrideAtMs <= 0L) {
            return false
        }
        val age = nowMs - gateOverrideAtMs
        return age >= -5L * 60L * 1000L &&
            age <= GATE_OVERRIDE_TTL_MS
    }

    /** Same job with an expired grant cleared (kept). */
    fun withExpiredOverrideCleared(
        job: PendingJob,
        nowMs: Long,
    ): PendingJob =
        if (effectiveGateOverride(job, nowMs)) {
            job
        } else {
            job.copy(gateOverride = false, gateOverrideAtMs = 0L)
        }

    /**
     * Merge two compatible copies of one job (v4.32):
     * known category/options win, and an explicit grant
     * on either copy wins over no grant — a gated mirror
     * line can never erase the user's explicit tap.
     */
    fun mergePendingCopies(
        a: PendingJob,
        b: PendingJob,
    ): PendingJob {
        val grant = when {
            a.gateOverride && b.gateOverride ->
                if (a.gateOverrideAtMs >= b.gateOverrideAtMs) a else b
            a.gateOverride -> a
            else -> b
        }
        // v4.36 held truth merge: the earliest known
        // held-since wins (a re-save must not reset
        // the waiting age), and its gate wins with
        // it; a copy with no timestamp never erases
        // a known reason.
        val held = when {
            a.heldAtMs > 0L && b.heldAtMs > 0L ->
                if (a.heldAtMs <= b.heldAtMs) a else b
            a.heldAtMs > 0L -> a
            b.heldAtMs > 0L -> b
            else -> null
        }
        return PendingJob(
            owner = a.owner,
            url = a.url,
            category = a.category ?: b.category,
            options = a.options ?: b.options,
            gateOverride = grant.gateOverride,
            gateOverrideAtMs = grant.gateOverrideAtMs,
            heldGate = held?.heldGate
                ?: a.heldGate ?: b.heldGate,
            heldAtMs = held?.heldAtMs ?: 0L,
            // v4.40: stricter copy wins — a mirror
            // without the flag never loosens the job.
            wifiOnly = a.wifiOnly || b.wifiOnly,
            // v4.43: an AI origin on either copy is
            // kept (a mirror without it never erases
            // the tag), and a manual ask on either
            // copy protects the merged job forever.
            aiOrigin = a.aiOrigin ?: b.aiOrigin,
            manualAsk = a.manualAsk || b.manualAsk,
            // v4.45: the further-along failure run
            // wins — a plain mirror copy must never
            // reset the spent-retry count (cap is 3
            // in total), and its timer rides with it.
            // Equal counts keep the later timer, so a
            // backoff is never shortened by a merge.
            retryCount = maxOf(a.retryCount, b.retryCount),
            retryAtMs = when {
                a.retryCount > b.retryCount -> a.retryAtMs
                b.retryCount > a.retryCount -> b.retryAtMs
                else -> maxOf(a.retryAtMs, b.retryAtMs)
            },
            // v4.57: a known title on either copy
            // survives the merge (first known wins);
            // a plain mirror copy never erases it,
            // and it never splits one pair into two.
            heldLabel = HeldJobLabel.clean(a.heldLabel)
                ?: HeldJobLabel.clean(b.heldLabel),
        )
    }

    /**
     * Stamp a park/submit save with its held reason
     * (v4.36). An already-stamped job keeps its
     * first held-since (age truth); the gate updates
     * to the latest known blocker. A non-positive
     * [atMs] stamps nothing.
     */
    fun withHeldReason(
        job: PendingJob,
        gate: HeldGate?,
        atMs: Long,
    ): PendingJob = job.copy(
        heldGate = gate ?: job.heldGate,
        heldAtMs = when {
            job.heldAtMs > 0L -> job.heldAtMs
            atMs > 0L -> atMs
            else -> 0L
        },
    )

    /** How long a held link has waited, display only. */
    sealed interface HeldAge {
        data object JustNow : HeldAge
        data class Minutes(val minutes: Long) : HeldAge
        data class HoursMinutes(
            val hours: Long,
            val minutes: Long,
        ) : HeldAge
        data class DaysHours(
            val days: Long,
            val hours: Long,
        ) : HeldAge
    }

    /**
     * Waiting age for the held card (v4.36): how
     * long it has waited so far, never an ETA or a
     * promise of when it will start. Null when the
     * held-since is unknown (pre-v4.36 line) or
     * future-dated beyond a small clock skew — the
     * card then shows the reason alone.
     */
    fun heldAge(nowMs: Long, heldAtMs: Long): HeldAge? {
        if (heldAtMs <= 0L) return null
        val ageMs = nowMs - heldAtMs
        if (ageMs < -5L * 60L * 1000L) return null
        val minutes = (ageMs.coerceAtLeast(0L) / 60_000L)
        return when {
            minutes < 1L -> HeldAge.JustNow
            minutes < 60L -> HeldAge.Minutes(minutes)
            minutes < 24L * 60L -> HeldAge.HoursMinutes(
                hours = minutes / 60L,
                minutes = minutes % 60L,
            )
            else -> HeldAge.DaysHours(
                days = minutes / (24L * 60L),
                hours = (minutes % (24L * 60L)) / 60L,
            )
        }
    }

    /**
     * Encode active/queued (and Wi-Fi-waiting) jobs for prefs.
     * Blank URLs are dropped and owner+URL duplicates collapse to
     * one line, so a job can never restore twice.
     */
    fun encodePending(jobs: List<PendingJob>): String =
        // v4.02 pair identity, same rule as held: same link as
        // Songs and Naat (or two option snapshots) is two jobs
        // and both survive process death. Only compatible
        // copies collapse, known category/options winning.
        mergeCompatibleCopies(jobs)
            .joinToString("\n") { encodeLine(it) }

    /**
     * Compatible copies collapsed, order kept (v4.48
     * Enh 2): the mirror encode used to scan the whole
     * kept list for every job — O(n²) on the main
     * thread at queue-cap sizes, jank on every mirror
     * write. Compatible copies must share owner+link,
     * so candidates live in one bucket per owner+link
     * and only that bucket is searched, in kept order:
     * the first compatible copy found is exactly the
     * one the full scan found, merges (grant-wins,
     * held truth, retry truth) are unchanged, and no
     * job is dropped to buy the speed — the queue cap
     * stays where it was.
     */
    private fun mergeCompatibleCopies(
        jobs: List<PendingJob>,
    ): List<PendingJob> {
        val kept = mutableListOf<PendingJob>()
        val buckets =
            HashMap<Pair<String, String>, MutableList<Int>>()
        for (job in jobs) {
            if (!isPersistable(job)) continue
            val bucket = buckets.getOrPut(job.owner to job.url) {
                mutableListOf()
            }
            val index = bucket.firstOrNull { candidate ->
                compatibleCopies(kept[candidate], job)
            }
            if (index == null) {
                bucket.add(kept.size)
                kept.add(job)
            } else {
                // v4.32 override-wins merge; score no
                // longer decides alone or a known-half
                // gated copy could erase the grant.
                kept[index] = mergePendingCopies(kept[index], job)
            }
        }
        return kept
    }

    /**
     * v4.15: a line-breaking owner/url can never round-trip
     * in the one-job-per-line format; persisting it would
     * resurrect as a different (wrong) job after death.
     * The live job is untouched — only persistence skips it.
     */
    private fun isPersistable(job: PendingJob): Boolean =
        job.url.isNotBlank() && job.owner.isNotBlank() &&
            '|' !in job.owner &&
            job.owner.none { it == '\n' || it == '\r' } &&
            job.url.none { it == '\n' || it == '\r' } &&
            // v4.42: a token-bearing link never persists
            // in the pending mirror or the held store,
            // whichever path handed it here. The live
            // job is untouched; only the saved copy —
            // which would outlive the share — is refused.
            !SensitiveLinkPolicy
                .hasCredentialsOrSensitiveParams(job.url)

    /** One pending/held line; plain lines stay byte-identical. */
    private fun encodeLine(job: PendingJob): String {
        val options = job.options
            ?.takeIf {
                it.isNotBlank() && '|' !in it &&
                    '\n' !in it && '\r' !in it
            }
        val labelField =
            HeldJobLabel.encodeField(job.heldLabel)
        return when {
            labelField != null ->
                // v4.57 v8 pending/held line: every
                // v7 field plus the known title as
                // one URL-safe Base64 field before
                // the url (url stays last, pipes in
                // it survive; pipes/newlines in the
                // title ride inside the encoding).
                // A job with no known label keeps
                // its exact older line below,
                // byte-identical, and every older
                // line still decodes with no label.
                "v8|${job.owner}|" +
                    "${job.category?.name.orEmpty()}|" +
                    "${options.orEmpty()}|" +
                    "${if (job.gateOverride) 1 else 0}|" +
                    "${job.gateOverrideAtMs}|" +
                    "${job.heldGate?.name.orEmpty()}|" +
                    "${job.heldAtMs.coerceAtLeast(0L)}|" +
                    "${if (job.wifiOnly) 1 else 0}|" +
                    "${job.aiOrigin?.videoId.orEmpty()}|" +
                    "${job.aiOrigin?.category?.name.orEmpty()}|" +
                    "${if (job.manualAsk) 1 else 0}|" +
                    "${job.retryAtMs.coerceAtLeast(0L)}|" +
                    "${job.retryCount.coerceAtLeast(0)}|" +
                    "$labelField|" +
                    job.url
            job.retryAtMs > 0L || job.retryCount > 0 ->
                // v4.45 v7 pending line: v6 fields plus
                // auto-retry backoff (fire time + spent
                // count); url last. A job with no retry
                // truth keeps its exact older line
                // below, byte-identical.
                "v7|${job.owner}|" +
                    "${job.category?.name.orEmpty()}|" +
                    "${options.orEmpty()}|" +
                    "${if (job.gateOverride) 1 else 0}|" +
                    "${job.gateOverrideAtMs}|" +
                    "${job.heldGate?.name.orEmpty()}|" +
                    "${job.heldAtMs.coerceAtLeast(0L)}|" +
                    "${if (job.wifiOnly) 1 else 0}|" +
                    "${job.aiOrigin?.videoId.orEmpty()}|" +
                    "${job.aiOrigin?.category?.name.orEmpty()}|" +
                    "${if (job.manualAsk) 1 else 0}|" +
                    "${job.retryAtMs.coerceAtLeast(0L)}|" +
                    "${job.retryCount.coerceAtLeast(0)}|" +
                    job.url
            job.aiOrigin != null || job.manualAsk ->
                // v4.43 v6 pending line: v5 fields plus
                // AI origin (videoId+category) and the
                // manual-ask flag; url last. A job with
                // neither keeps its exact older line
                // below, byte-identical.
                "v6|${job.owner}|" +
                    "${job.category?.name.orEmpty()}|" +
                    "${options.orEmpty()}|" +
                    "${if (job.gateOverride) 1 else 0}|" +
                    "${job.gateOverrideAtMs}|" +
                    "${job.heldGate?.name.orEmpty()}|" +
                    "${job.heldAtMs.coerceAtLeast(0L)}|" +
                    "${if (job.wifiOnly) 1 else 0}|" +
                    "${job.aiOrigin?.videoId.orEmpty()}|" +
                    "${job.aiOrigin?.category?.name.orEmpty()}|" +
                    "${if (job.manualAsk) 1 else 0}|" +
                    job.url
            job.wifiOnly ->
                // v4.40 v5 pending line: v4 fields plus
                // the per-job Wi-Fi-only flag; url last.
                // A job without the flag keeps its exact
                // older line below, byte-identical.
                "v5|${job.owner}|" +
                    "${job.category?.name.orEmpty()}|" +
                    "${options.orEmpty()}|" +
                    "${if (job.gateOverride) 1 else 0}|" +
                    "${job.gateOverrideAtMs}|" +
                    "${job.heldGate?.name.orEmpty()}|" +
                    "${job.heldAtMs.coerceAtLeast(0L)}|1|" +
                    job.url
            job.heldGate != null || job.heldAtMs > 0L ->
                // v4.36 v4 pending line: v3 fields plus
                // held gate + held-since; url stays
                // last so pipes in it survive. A job
                // with no held truth keeps its exact
                // v3/v2/plain line below, byte-identical.
                "v4|${job.owner}|" +
                    "${job.category?.name.orEmpty()}|" +
                    "${options.orEmpty()}|" +
                    "${if (job.gateOverride) 1 else 0}|" +
                    "${job.gateOverrideAtMs}|" +
                    "${job.heldGate?.name.orEmpty()}|" +
                    "${job.heldAtMs.coerceAtLeast(0L)}|" +
                    job.url
            job.gateOverride ->
                // v4.32 v3 pending line carries the
                // explicit grant + its timestamp; the
                // url stays last so pipes in it survive.
                "v3|${job.owner}|" +
                    "${job.category?.name.orEmpty()}|" +
                    "${options.orEmpty()}|1|" +
                    "${job.gateOverrideAtMs}|${job.url}"
            options == null ->
                "${job.owner}|${job.category?.name.orEmpty()}|${job.url}"
            else ->
                // v2 line carries the snapshot.
                "v2|${job.owner}|${job.category?.name.orEmpty()}|" +
                    "$options|${job.url}"
        }
    }

    /**
     * Encode held-overflow links (v3.44). Unlike the pending
     * mirror — where duplicates are the same live job seen
     * twice — every held line is a separate ask the user
     * made, so the same link held as Naat/Audio and as
     * Songs/Video is two jobs and both persist. Only
     * compatible copies collapse: when one copy does not
     * know the category (or the snapshot) the known half
     * wins and one download satisfies both asks; when both
     * copies know a half and disagree, both lines stay.
     */
    fun encodeHeld(jobs: List<PendingJob>): String =
        // Same bucketed merge as the pending mirror
        // (v4.48 Enh 2): identical kept list, O(n).
        mergeCompatibleCopies(jobs)
            .joinToString("\n") { encodeLine(it) }

    /**
     * The only owners a persisted pending/failed/held
     * line may name (v4.33): the three engines that
     * write these formats. Anything else is corruption
     * or a foreign line — restore used to fall through
     * to the YouTube engine for an unknown owner and
     * could download the wrong thing, so the line
     * drops instead. Podcast episodes persist in their
     * own store and never ride this format.
     */
    val KNOWN_OWNERS: Set<String> =
        setOf("youtube", "facebook", "tiktok")

    fun isKnownOwner(owner: String): Boolean =
        owner in KNOWN_OWNERS

    /** Decoded jobs plus the corrupt lines found (v4.37). */
    data class DecodedPending(
        val jobs: List<PendingJob>,
        /**
         * Non-blank lines that yielded no job: unknown
         * owner, unknown category, blank url/owner, or a
         * shape no version ever wrote. Exact pair
         * duplicates are valid asks and collapse — they
         * are never counted corrupt. The lines
         * themselves stay out of every later encode
         * (they cannot round-trip), so the count is
         * surfaced to the user instead of the loss
         * staying silent.
         */
        val corruptLines: List<String>,
    )

    fun decodePending(saved: String): List<PendingJob> =
        decodePendingWithReport(saved).jobs

    /**
     * True only when a saved job is actually held by
     * the download scheduler (v4.42). The wake arming
     * used to treat ANY non-blank pending/held text as
     * schedule-held, so a Wi-Fi-held, budget-held or
     * plain active/queued job kept a WorkManager wake
     * loop alive every 15 minutes for a window that
     * was never holding it. The mirror now stamps the
     * waiting gate (MusicApp), and held overflow lines
     * already carry it, so only a real SCHEDULE stamp
     * arms the wake. A legacy line with no stamp does
     * not arm it; the mirror rewrite on next launch
     * stamps a genuinely schedule-held job before the
     * sync that follows the write.
     */
    fun hasScheduleHeldJob(
        pendingText: String,
        heldText: String,
    ): Boolean =
        decodePending(pendingText).any {
            it.heldGate == HeldGate.SCHEDULE
        } || decodePending(heldText).any {
            it.heldGate == HeldGate.SCHEDULE
        }

    /**
     * [decodePending] with the corrupt lines named
     * (v4.37). Pure: counting/noticing is the caller's
     * job, deduped by [corruptLineKey] so decoding the
     * same saved text again never double-counts.
     */
    fun decodePendingWithReport(
        saved: String,
    ): DecodedPending {
        val corrupt = mutableListOf<String>()
        val decoded = mutableListOf<PendingJob>()
        for (line in saved.lineSequence()) {
            if (line.isBlank()) continue
            val job = decodePendingLine(line)
            if (job == null || !isKnownOwner(job.owner)) {
                corrupt.add(line)
            } else {
                decoded.add(job)
            }
        }
        // v4.33 decode integrity: exact pair-identity
        // duplicates collapse to one job — a corrupt
        // saved text must not restore the same pair
        // twice. Distinct category/options variants
        // are different jobs and always survive; when
        // duplicates disagree on the explicit grant,
        // the grant wins (mergePendingCopies), exactly
        // as encode does. (Unknown-owner lines drop in
        // the loop above and are counted corrupt.)
        // v4.48 Enh 2: exact-pair index instead of a
        // full scan per line — same first-copy merge,
        // O(n) at held-store sizes.
        val kept = mutableListOf<PendingJob>()
        val indexByPair =
            HashMap<List<String?>, Int>()
        for (job in decoded) {
            val key = listOf(
                job.owner, job.url,
                job.category?.name, job.options,
            )
            val index = indexByPair[key]
            if (index == null) {
                indexByPair[key] = kept.size
                kept.add(job)
            } else {
                kept[index] =
                    mergePendingCopies(kept[index], job)
            }
        }
        return DecodedPending(kept, corrupt)
    }

    /**
     * Stable key for one corrupt line (v4.37): a
     * truncated SHA-256 of the exact line, so the
     * notice store can remember "already counted"
     * without keeping the line itself (which may
     * carry a link) anywhere.
     */
    fun corruptLineKey(line: String): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(line.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(16)

    /** Dismissible corrupt-line notice state (v4.37). */
    data class CorruptNotice(
        /** Corrupt lines counted since last dismiss. */
        val count: Int = 0,
        /**
         * Keys already counted, oldest first. Kept
         * across dismiss so the same lines still
         * sitting in the store never recount; a NEW
         * corrupt line still counts. Bounded: the
         * oldest keys fall off past the cap, so a
         * line identical to one counted long ago
         * could count once more — never a valid job.
         */
        val seenKeys: List<String> = emptyList(),
    )

    const val MAX_CORRUPT_SEEN_KEYS = 2000

    /**
     * Fold newly seen corrupt lines into the notice
     * (v4.37): only keys never counted before raise
     * the count, so decoding the same pending/held
     * text at every load/refresh is truthful.
     */
    fun mergeCorruptNotice(
        notice: CorruptNotice,
        corruptLines: List<String>,
    ): CorruptNotice {
        if (corruptLines.isEmpty()) return notice
        val seen = notice.seenKeys.toMutableList()
        val known = seen.toHashSet()
        var added = 0
        for (line in corruptLines) {
            val key = corruptLineKey(line)
            if (known.add(key)) {
                seen.add(key)
                added++
            }
        }
        if (added == 0) return notice
        val bounded = if (seen.size > MAX_CORRUPT_SEEN_KEYS) {
            seen.takeLast(MAX_CORRUPT_SEEN_KEYS)
        } else {
            seen
        }
        return CorruptNotice(
            count = notice.count + added,
            seenKeys = bounded,
        )
    }

    /** One pending/held line, or null when corrupt. */
    private fun decodePendingLine(
        line: String,
    ): PendingJob? {

        if (line.startsWith("v8|")) {
            // v4.57 pending/held v8: v7 fields plus
            // the known-title field; url last.
            // Same fail-closed category rule as
            // v7. A malformed/oversized label
            // field loses only the label (display
            // metadata) — the job is kept, exactly
            // like a bad held-gate token in v4.
            val p = line.split("|", limit = 16)
            if (p.size < 16 || p[1].isBlank() ||
                p[15].isBlank() ||
                (p[2].isNotBlank() &&
                    ContentCategory.entries.none {
                        it.name == p[2]
                    })
            ) {
                return null
            }
            val grant = p[4] == "1"
            return PendingJob(
                owner = p[1],
                url = p[15],
                category = ContentCategory.entries
                    .firstOrNull { it.name == p[2] },
                options = p[3].takeIf { it.isNotBlank() },
                gateOverride = grant,
                gateOverrideAtMs = if (grant) {
                    p[5].toLongOrNull()
                        ?.takeIf { it > 0L } ?: 0L
                } else {
                    0L
                },
                heldGate = HeldGate.parse(p[6]),
                heldAtMs = p[7].toLongOrNull()
                    ?.takeIf { it > 0L } ?: 0L,
                wifiOnly = p[8] == "1",
                aiOrigin = AiJobOrigin.of(
                    p[9],
                    ContentCategory.entries
                        .firstOrNull { it.name == p[10] },
                ),
                manualAsk = p[11] == "1",
                retryAtMs = p[12].toLongOrNull()
                    ?.takeIf { it > 0L } ?: 0L,
                retryCount = p[13].toIntOrNull()
                    ?.coerceIn(0, MAX_RETRY_COUNT_SANITY)
                    ?: 0,
                heldLabel =
                    HeldJobLabel.decodeField(p[14]),
            )
        }
        if (line.startsWith("v7|")) {
            // v4.45 pending v7: v6 fields plus retry
            // fire time + spent count; url last. Same
            // fail-closed category rule as v6; a bad
            // retry field only loses the backoff truth
            // (0), never the job itself.
            val p = line.split("|", limit = 15)
            if (p.size < 15 || p[1].isBlank() ||
                p[14].isBlank() ||
                (p[2].isNotBlank() &&
                    ContentCategory.entries.none {
                        it.name == p[2]
                    })
            ) {
                return null
            }
            val grant = p[4] == "1"
            return PendingJob(
                owner = p[1],
                url = p[14],
                category = ContentCategory.entries
                    .firstOrNull { it.name == p[2] },
                options = p[3].takeIf { it.isNotBlank() },
                gateOverride = grant,
                gateOverrideAtMs = if (grant) {
                    p[5].toLongOrNull()
                        ?.takeIf { it > 0L } ?: 0L
                } else {
                    0L
                },
                heldGate = HeldGate.parse(p[6]),
                heldAtMs = p[7].toLongOrNull()
                    ?.takeIf { it > 0L } ?: 0L,
                wifiOnly = p[8] == "1",
                aiOrigin = AiJobOrigin.of(
                    p[9],
                    ContentCategory.entries
                        .firstOrNull { it.name == p[10] },
                ),
                manualAsk = p[11] == "1",
                retryAtMs = p[12].toLongOrNull()
                    ?.takeIf { it > 0L } ?: 0L,
                retryCount = p[13].toIntOrNull()
                    ?.coerceIn(0, MAX_RETRY_COUNT_SANITY)
                    ?: 0,
            )
        }
        if (line.startsWith("v6|")) {
            // v4.43 pending v6: v5 fields plus AI
            // origin + manual ask; url last. Category
            // fails closed as in v5; a malformed origin
            // pair drops only the tag, never the job.
            val p = line.split("|", limit = 13)
            if (p.size < 13 || p[1].isBlank() ||
                p[12].isBlank() ||
                (p[2].isNotBlank() &&
                    ContentCategory.entries.none {
                        it.name == p[2]
                    })
            ) {
                return null
            }
            val grant = p[4] == "1"
            return PendingJob(
                owner = p[1],
                url = p[12],
                category = ContentCategory.entries
                    .firstOrNull { it.name == p[2] },
                options = p[3].takeIf { it.isNotBlank() },
                gateOverride = grant,
                gateOverrideAtMs = if (grant) {
                    p[5].toLongOrNull()
                        ?.takeIf { it > 0L } ?: 0L
                } else {
                    0L
                },
                heldGate = HeldGate.parse(p[6]),
                heldAtMs = p[7].toLongOrNull()
                    ?.takeIf { it > 0L } ?: 0L,
                wifiOnly = p[8] == "1",
                aiOrigin = AiJobOrigin.of(
                    p[9],
                    ContentCategory.entries
                        .firstOrNull { it.name == p[10] },
                ),
                manualAsk = p[11] == "1",
            )
        }
        if (line.startsWith("v5|")) {
            // v4.40 pending v5: owner|cat|options|
            // grant|grantAtMs|heldGate|heldAtMs|
            // wifiOnly|url (url last). Same fail-
            // closed category rule as v4.
            val p = line.split("|", limit = 10)
            if (p.size < 10 || p[1].isBlank() ||
                p[9].isBlank() ||
                (p[2].isNotBlank() &&
                    ContentCategory.entries.none {
                        it.name == p[2]
                    })
            ) {
                return null
            }
            val grant = p[4] == "1"
            return PendingJob(
                owner = p[1],
                url = p[9],
                category = ContentCategory.entries
                    .firstOrNull { it.name == p[2] },
                options = p[3].takeIf { it.isNotBlank() },
                gateOverride = grant,
                gateOverrideAtMs = if (grant) {
                    p[5].toLongOrNull()
                        ?.takeIf { it > 0L } ?: 0L
                } else {
                    0L
                },
                heldGate = HeldGate.parse(p[6]),
                heldAtMs = p[7].toLongOrNull()
                    ?.takeIf { it > 0L } ?: 0L,
                wifiOnly = p[8] == "1",
            )
        }
        if (line.startsWith("v4|")) {
            // v4.36 pending v4: owner|cat|options|
            // grant|grantAtMs|heldGate|heldAtMs|url
            // (url last). Category fails closed as
            // in v3; an unknown held-gate token or
            // a bad held-since only loses the
            // display reason — the job itself is
            // never dropped for display metadata.
            val p = line.split("|", limit = 9)
            if (p.size < 9 || p[1].isBlank() ||
                p[8].isBlank() ||
                (p[2].isNotBlank() &&
                    ContentCategory.entries.none {
                        it.name == p[2]
                    })
            ) {
                return null
            }
            val grant = p[4] == "1"
            return PendingJob(
                owner = p[1],
                url = p[8],
                category = ContentCategory.entries
                    .firstOrNull { it.name == p[2] },
                options = p[3].takeIf { it.isNotBlank() },
                gateOverride = grant,
                gateOverrideAtMs = if (grant) {
                    p[5].toLongOrNull()
                        ?.takeIf { it > 0L } ?: 0L
                } else {
                    0L
                },
                heldGate = HeldGate.parse(p[6]),
                heldAtMs = p[7].toLongOrNull()
                    ?.takeIf { it > 0L } ?: 0L,
            )
        }
        if (line.startsWith("v3|")) {
            // v4.32 pending v3: owner|cat|options|
            // grant|grantAtMs|url (url last). Legacy
            // lines below decode grant=false.
            val p = line.split("|", limit = 7)
            if (p.size < 7 || p[1].isBlank() ||
                p[6].isBlank() ||
                (p[2].isNotBlank() &&
                    ContentCategory.entries.none {
                        it.name == p[2]
                    })
            ) {
                return null
            }
            val grant = p[4] == "1"
            return PendingJob(
                owner = p[1],
                url = p[6],
                category = ContentCategory.entries
                    .firstOrNull { it.name == p[2] },
                options = p[3].takeIf { it.isNotBlank() },
                gateOverride = grant,
                gateOverrideAtMs = if (grant) {
                    p[5].toLongOrNull()
                        ?.takeIf { it > 0L } ?: 0L
                } else {
                    0L
                },
            )
        }
        if (line.startsWith("v2|")) {
            val p = line.split("|", limit = 5)
            if (p.size < 5 || p[1].isBlank() ||
                p[4].isBlank()
            ) {
                return null
            }
            // v4.15: an explicit unknown category fails
            // closed — never auto-classify a job whose
            // section was stated (Naat must not become
            // Songs because a future enum is unknown).
            if (p[2].isNotBlank() &&
                ContentCategory.entries.none {
                    it.name == p[2]
                }
            ) {
                return null
            }
            return PendingJob(
                owner = p[1],
                url = p[4],
                category = ContentCategory.entries
                    .firstOrNull { it.name == p[2] },
                options = p[3].takeIf { it.isNotBlank() },
            )
        }
        val parts = line.split("|", limit = 3)
        // A line with no owner is corrupt; restoring it as a
        // YouTube job (the old else-branch) could download
        // the wrong thing. Drop only that line (v2.95).
        if (parts[0].isBlank()) return null
        // v4.15: enum-shaped unknown category in the
        // category slot fails closed instead of being
        // re-read as a legacy URL. A legacy url segment
        // (contains : / . etc.) never matches this shape.
        if (parts.size == 3 &&
            parts[1].matches(Regex("[A-Z][A-Z0-9_]*")) &&
            ContentCategory.entries.none {
                it.name == parts[1]
            }
        ) {
            return null
        }
        return when {
            parts.size == 3 &&
                (parts[1].isEmpty() ||
                    ContentCategory.entries.any { it.name == parts[1] }) ->
                // New-format line: a blank URL is corrupt and
                // the line drops. It must never fall through
                // to the legacy branch, which would resurrect
                // it as a job whose URL is "CATEGORY|" (v3.30
                // regression test caught exactly that).
                if (parts[2].isBlank()) {
                    null
                } else {
                    PendingJob(
                        parts[0],
                        parts[2],
                        ContentCategory.entries
                            .firstOrNull { it.name == parts[1] },
                    )
                }
            parts.size >= 2 && parts[1].isNotBlank() ->
                PendingJob(parts[0], line.substringAfter("|"), null)
            else -> null
        }
    }

    /**
     * Pending lines to persist while saved jobs from the last
     * process have not been restored yet (v3.37): the mirror
     * collector now starts immediately — before the engine is
     * ready — so jobs queued in this process survive a death
     * even when engine init failed, but its first emission
     * (empty queue) must never erase the not-yet-restored
     * saved lines. Duplicates collapse and an explicit
     * category still wins, exactly as [encodePending].
     */
    fun mergePendingMirror(
        notYetRestored: List<PendingJob>,
        current: List<PendingJob>,
    ): String = encodePending(notYetRestored + current)

    // ---- Held-links overflow store (v2.95) ----
    // Each engine's state can hold only ONE gate-held job
    // (Wi-Fi / budget / schedule). A second link arriving while
    // one is held — or while the engine is busy — used to be
    // silently dropped. Overflow links are appended here (same
    // line format as pending) and drained through the engine
    // when its gates open, or restored on next launch.

    /**
     * Two copies one download satisfies (v3.44/v4.22):
     * same owner+link, no disagreeing known half, and
     * never cross-paired halves — (Naat, no options) +
     * (no category, Video) are two asks, not one
     * invented (Naat, Video).
     */
    private fun compatibleCopies(
        other: PendingJob,
        job: PendingJob,
    ): Boolean =
        other.owner == job.owner && other.url == job.url &&
            (other.category == null ||
                job.category == null ||
                other.category == job.category) &&
            (other.options == null ||
                job.options == null ||
                other.options == job.options) &&
            !(other.category != null && other.options == null &&
                job.category == null && job.options != null) &&
            !(job.category != null && job.options == null &&
                other.category == null &&
                other.options != null)

    /**
     * Honest held-store cap (v4.37): at most this many
     * saved held links. A NEW ask beyond the cap is
     * refused visibly; a link already saved is never
     * evicted to make room, and re-asking for a saved
     * link still merges at the cap.
     */
    const val MAX_HELD = 1000

    /** Outcome of one held save, batch or single. */
    data class HeldSaveResult(
        /** New saved text (one encode for the batch). */
        val text: String,
        /** Asks now saved (new lines + merges). */
        val saved: Int,
        /** Asks refused because the store is full. */
        val refused: Int,
        /** Saved held links after this save. */
        val totalHeld: Int,
    ) {
        /** Truthful share outcome for a single ask. */
        val outcome: ShareDownloadOutcome
            get() = if (refused > 0) {
                ShareDownloadOutcome.HELD_REFUSED_FULL
            } else {
                ShareDownloadOutcome.HELD_SAVED
            }
    }

    /**
     * Batch held save (v4.37): one decode, one encode,
     * one write for the whole list — a gate-held
     * playlist remainder used to re-decode/re-encode/
     * re-commit the store per song. Cap truth: asks
     * are taken in order; a compatible copy of an
     * already-saved link merges without consuming a
     * slot (even at the cap, even when the store is
     * already over it from before the cap existed);
     * a new distinct ask past [cap] is refused and
     * counted, never silently dropped and never
     * evicting an older saved link. Unpersistable
     * asks (blank/line-breaking) count as refused —
     * they cannot be saved truthfully either.
     */
    fun addHeldBatch(
        saved: String,
        jobs: List<PendingJob>,
        nowMs: Long = System.currentTimeMillis(),
        cap: Int = MAX_HELD,
    ): HeldSaveResult {
        val kept = decodePending(saved).toMutableList()
        // v4.48 Enh 2: owner+link buckets over the
        // saved list, so a batch against a full held
        // store is O(saved + batch), not their product.
        // Bucket order is kept order, so the merge
        // target is the same first compatible copy the
        // full scan chose; cap/refused truth unchanged.
        val buckets =
            HashMap<Pair<String, String>, MutableList<Int>>()
        kept.forEachIndexed { index, job ->
            buckets.getOrPut(job.owner to job.url) {
                mutableListOf()
            }.add(index)
        }
        var savedCount = 0
        var refused = 0
        for (job in jobs) {
            if (!isPersistable(job)) {
                refused++
                continue
            }
            val stamped =
                withHeldReason(job, job.heldGate, nowMs)
            val bucket = buckets.getOrPut(
                stamped.owner to stamped.url,
            ) { mutableListOf() }
            val index = bucket.firstOrNull { candidate ->
                compatibleCopies(kept[candidate], stamped)
            }
            when {
                index != null -> {
                    kept[index] =
                        mergePendingCopies(kept[index], stamped)
                    savedCount++
                }
                kept.size < cap -> {
                    bucket.add(kept.size)
                    kept.add(stamped)
                    savedCount++
                }
                else -> refused++
            }
        }
        val text = encodeHeld(kept)
        return HeldSaveResult(
            text = text,
            saved = savedCount,
            refused = refused,
            // Lines actually written: encode may merge
            // compatible legacy copies, so this — not
            // kept.size — is the truthful total.
            totalHeld = text.lineSequence()
                .count { it.isNotBlank() },
        )
    }

    /**
     * Saved held lines with [job] added; pair variants
     * stay. The save stamps held-since (v4.36) so the
     * card can show the waiting age even when the
     * caller does not know a gate; a job already
     * stamped — or already saved — keeps its first
     * held-since through the merge, never reset.
     */
    fun addHeld(
        saved: String,
        job: PendingJob,
        nowMs: Long = System.currentTimeMillis(),
    ): String = addHeldBatch(saved, listOf(job), nowMs).text

    /**
     * Saved held lines with exactly [job]'s pair removed
     * (v3.44, queue-screen Cancel on one overflow card).
     * The same link held with another category/snapshot is a
     * different job and stays saved.
     */
    fun removeHeld(saved: String, job: PendingJob): String {
        val all = decodePending(saved).toMutableList()
        val index = all.indexOfFirst {
            // Grant fields never block a cancel (v4.32).
            it.owner == job.owner && it.url == job.url &&
                it.category == job.category &&
                it.options == job.options
        }
        if (index >= 0) all.removeAt(index)
        return encodeHeld(all)
    }

    /**
     * Split saved held lines into [owner]'s jobs (to submit now)
     * and the remaining saved text for the other engines.
     */
    fun takeHeld(
        saved: String,
        owner: String,
    ): Pair<List<PendingJob>, String> {
        val all = decodePending(saved)
        return all.filter { it.owner == owner } to
            encodeHeld(all.filter { it.owner != owner })
    }

    /** What a held-drain submit means for the saved line. */
    enum class HeldDrainAction {
        /** Job is live/owned elsewhere: remove the line. */
        REMOVE_HELD,

        /** Job did not start: the saved line stays. */
        KEEP_HELD,
    }

    /**
     * Held-drain outcome truth (v4.33). The drain now
     * submits one saved link at a time and removes
     * only that line when the job really went live:
     * - QUEUED / CHECKING_DUPLICATE: accepted (the
     *   duplicate check re-saves to held itself if it
     *   finds the song already owned while busy).
     * - ALREADY_QUEUED: the exact pair is already live,
     *   so the saved line is a duplicate copy. It is
     *   removed and NEVER saved back — saving it back
     *   resurrected the job after the user cancelled
     *   the live copy.
     * - WAITING_WIFI/BUDGET/SCHEDULE: the engine's
     *   waiting state owns the job now (and the pending
     *   mirror persists it); keeping the held line too
     *   would resurrect it after a waiting-cancel.
     * - HELD_SAVED: the submit itself saved/merged the
     *   link back into the held store, so the line
     *   already present is that save — keep it.
     * - PAUSED_NOT_SAVED / NOT_STARTED: nothing owns
     *   the job; the saved line is the only copy.
     */
    fun heldDrainAction(
        outcome: ShareDownloadOutcome,
    ): HeldDrainAction = when (outcome) {
        ShareDownloadOutcome.QUEUED,
        ShareDownloadOutcome.CHECKING_DUPLICATE,
        ShareDownloadOutcome.ALREADY_QUEUED,
        ShareDownloadOutcome.WAITING_WIFI,
        ShareDownloadOutcome.WAITING_BUDGET,
        ShareDownloadOutcome.WAITING_SCHEDULE,
        -> HeldDrainAction.REMOVE_HELD
        ShareDownloadOutcome.HELD_SAVED,
        // v4.37: the store was full, nothing started;
        // a saved line for this job (drain re-submit)
        // is still the only copy, so it stays.
        ShareDownloadOutcome.HELD_REFUSED_FULL,
        ShareDownloadOutcome.PAUSED_NOT_SAVED,
        ShareDownloadOutcome.NOT_STARTED,
        -> HeldDrainAction.KEEP_HELD
    }

    // ---- Queue position + retry countdown (v4.37) ----

    /**
     * 1-based place in line for each job, aligned with
     * [jobs] (v4.37, podcast position policy reused):
     * only a QUEUED job that is really in line gets a
     * number, in list order. Active, failed, finished
     * and auto-retry-backoff jobs get null — a backoff
     * wait is a timer, not a place, so numbering it
     * would promise an order the queue does not keep.
     */
    fun queuePositions(jobs: List<Job>): List<Int?> {
        var next = 0
        return jobs.map { job ->
            if (job.status == DownloadQueue.JobStatus.QUEUED &&
                !job.retryWaiting
            ) {
                ++next
            } else {
                null
            }
        }
    }

    /** How long until an auto-retry timer fires. */
    sealed interface RetryCountdown {
        /** Timer reached; requeue is imminent. */
        data object DueNow : RetryCountdown
        data class Seconds(val seconds: Long) : RetryCountdown
        data class MinutesSeconds(
            val minutes: Long,
            val seconds: Long,
        ) : RetryCountdown
    }

    /**
     * Retry countdown truth (v4.37): null when the
     * retry time is unknown (never invented), DueNow
     * once it is reached, otherwise the remaining
     * wait rounded UP to whole seconds so the card
     * never promises "0s" while still waiting.
     */
    fun retryCountdown(
        nowMs: Long,
        retryAtMs: Long,
    ): RetryCountdown? {
        if (retryAtMs <= 0L) return null
        val remainingMs = retryAtMs - nowMs
        if (remainingMs <= 0L) return RetryCountdown.DueNow
        val seconds = (remainingMs + 999L) / 1000L
        return if (seconds < 60L) {
            RetryCountdown.Seconds(seconds)
        } else {
            RetryCountdown.MinutesSeconds(
                minutes = seconds / 60L,
                seconds = seconds % 60L,
            )
        }
    }

    /** Auto-retry cap: 3 retries per failure run, total. */
    const val MAX_AUTO_RETRIES = 3

    /** Sanity bound for a persisted retry count. */
    const val MAX_RETRY_COUNT_SANITY = 999

    /** A backoff further out than this is corrupt time. */
    const val MAX_RETRY_WAIT_MS: Long =
        48L * 60L * 60L * 1000L

    /** What restore does with a saved backoff job. */
    enum class RetryRestoreAction {
        /** No live backoff: submit through the gates. */
        SUBMIT_NOW,

        /** Backoff still running: re-arm its timer. */
        TIMER,

        /**
         * Keep only as failed history, never start:
         * auto-retry is off now, the spent count is
         * past the cap, or the saved fire time is
         * corrupt. The link stays manually retryable.
         */
        FAILED_HISTORY,
    }

    /**
     * Auto-retry restore truth (v4.45 Core 3). A saved
     * job whose backoff already elapsed submits now
     * (gates re-check as always) with its spent count
     * carried, so the next failure continues the same
     * run toward the cap of 3. A future fire time with
     * auto-retry still on re-arms the timer for the
     * remaining wait — process death never shortens a
     * backoff (a Retry-After promise included). With
     * auto-retry turned off meanwhile, the job must not
     * start by itself: failed history only.
     */
    fun retryRestoreAction(
        job: PendingJob,
        nowMs: Long,
        autoRetryOn: Boolean,
        hasLiveGrant: Boolean = false,
    ): RetryRestoreAction = when {
        // An explicit Download Now Anyway tap is the
        // user's own override of the backoff too.
        hasLiveGrant -> RetryRestoreAction.SUBMIT_NOW
        job.retryAtMs <= 0L -> RetryRestoreAction.SUBMIT_NOW
        job.retryAtMs <= nowMs ->
            RetryRestoreAction.SUBMIT_NOW
        !autoRetryOn -> RetryRestoreAction.FAILED_HISTORY
        job.retryCount > MAX_AUTO_RETRIES ->
            RetryRestoreAction.FAILED_HISTORY
        job.retryAtMs - nowMs > MAX_RETRY_WAIT_MS ->
            RetryRestoreAction.FAILED_HISTORY
        else -> RetryRestoreAction.TIMER
    }

    // ---- Failed-jobs persistence (v2.95) ----
    // Failed history used to live only in memory: process death
    // erased every failed link, so there was nothing left to
    // retry after a restart. Failed jobs now persist (owner,
    // category, url, plain message) and restore into history.
    // Format: "owner|CATEGORY|message|url" — the message is
    // flattened (no pipes/newlines) and capped, it is display
    // text only, and the url stays last so a url containing a
    // pipe still round-trips; retry needs owner+url+category.

    data class FailedJob(
        val owner: String,
        val url: String,
        val category: ContentCategory? = null,
        val message: String = "",
        /** Per-job options snapshot (v3.38), opaque here. */
        val options: String? = null,
        /** v4.17: title shown after restart, not owner. */
        val label: String = "",
        /** v4.32: explicit grant rides into history. */
        val gateOverride: Boolean = false,
        val gateOverrideAtMs: Long = 0L,
        /** v4.40: per-job Wi-Fi-only rides into retry. */
        val wifiOnly: Boolean = false,
        /** v4.43: AI origin + manual ask ride into retry. */
        val aiOrigin: AiJobOrigin? = null,
        val manualAsk: Boolean = false,
        /** v4.43: when it failed (mark-spend truth). */
        val finishedAtMs: Long = 0L,
    )

    /** Encode outcome with exact cap loss (v4.24). */
    data class EncodedFailed(
        val text: String,
        val kept: Int,
        val dropped: Int,
    )

    fun encodeFailed(jobs: List<FailedJob>): String =
        encodeFailedWithReport(jobs).text

    fun encodeFailedWithReport(
        jobs: List<FailedJob>,
    ): EncodedFailed {
        // Pair identity (v3.44): the same link failed as
        // Naat/Audio and as Songs/Video is two history rows;
        // owner+url dedupe used to drop one of them from
        // persistence, so a restart lost that retry.
        val seen = mutableSetOf<List<String?>>()
        val eligible = jobs.filter {
            // v4.16: line-breaking owner/url never persists
            // (it would resurrect as a wrong job); the live
            // history row is untouched.
            it.url.isNotBlank() && it.owner.isNotBlank() &&
                '|' !in it.owner &&
                it.owner.none { c -> c == '\n' || c == '\r' } &&
                it.url.none { c -> c == '\n' || c == '\r' } &&
                // v4.42: failed history is persistence
                // too — a token-bearing link never lands
                // in prefs through the retry list.
                !SensitiveLinkPolicy
                    .hasCredentialsOrSensitiveParams(it.url) &&
                seen.add(
                    listOf(
                        it.owner, it.url,
                        it.category?.name, it.options,
                    ),
                )
        }
        val keptJobs = eligible.take(MAX_FAILED_PERSISTED)
        val text = keptJobs.joinToString("\n") { job ->
            val message = job.message
                .replace('|', '/')
                .replace('\n', ' ')
                .replace('\r', ' ')
                .take(MAX_FAILED_MESSAGE_CHARS)
            val options = job.options
                ?.takeIf {
                it.isNotBlank() && '|' !in it &&
                    '\n' !in it && '\r' !in it
            }
            val label = job.label.replace('|', '/')
                .replace('\n', ' ').replace('\r', ' ')
                .take(MAX_FAILED_MESSAGE_CHARS)
            // v4.43 v6 adds AI origin, manual ask and
            // finish time; without origin/manual the
            // exact older line stays byte-identical.
            if (job.aiOrigin != null || job.manualAsk) {
                "v6|${job.owner}|" +
                    "${job.category?.name.orEmpty()}|" +
                    "${options.orEmpty()}|$message|$label|" +
                    "${if (job.gateOverride) 1 else 0}|" +
                    "${job.gateOverrideAtMs}|" +
                    "${if (job.wifiOnly) 1 else 0}|" +
                    "${job.aiOrigin?.videoId.orEmpty()}|" +
                    "${job.aiOrigin?.category?.name.orEmpty()}|" +
                    "${if (job.manualAsk) 1 else 0}|" +
                    "${job.finishedAtMs.coerceAtLeast(0L)}|" +
                    job.url
            } else if (job.wifiOnly) {
                "v5|${job.owner}|" +
                    "${job.category?.name.orEmpty()}|" +
                    "${options.orEmpty()}|$message|$label|" +
                    "${if (job.gateOverride) 1 else 0}|" +
                    "${job.gateOverrideAtMs}|1|${job.url}"
            } else {
                "v4|${job.owner}|" +
                    "${job.category?.name.orEmpty()}|" +
                    "${options.orEmpty()}|$message|$label|" +
                    "${if (job.gateOverride) 1 else 0}|" +
                    "${job.gateOverrideAtMs}|${job.url}"
            }
        }
        return EncodedFailed(
            text = text,
            kept = keptJobs.size,
            dropped = eligible.size - keptJobs.size,
        )
    }

    fun decodeFailed(saved: String): List<FailedJob> {
        val decoded = saved.lineSequence().mapNotNull { line ->
            if (line.startsWith("v6|")) {
                val p = line.split("|", limit = 14)
                if (p.size < 14 || p[1].isBlank() ||
                    p[13].isBlank() ||
                    (p[2].isNotBlank() &&
                        ContentCategory.entries.none {
                            it.name == p[2]
                        })
                ) {
                    return@mapNotNull null
                }
                val grant = p[6] == "1"
                return@mapNotNull FailedJob(
                    owner = p[1], url = p[13],
                    category = ContentCategory.entries
                        .firstOrNull { it.name == p[2] },
                    message = p[4],
                    options = p[3].takeIf { it.isNotBlank() },
                    label = p[5],
                    gateOverride = grant,
                    gateOverrideAtMs = if (grant) {
                        p[7].toLongOrNull()
                            ?.takeIf { it > 0L } ?: 0L
                    } else {
                        0L
                    },
                    wifiOnly = p[8] == "1",
                    aiOrigin = AiJobOrigin.of(
                        p[9],
                        ContentCategory.entries
                            .firstOrNull { it.name == p[10] },
                    ),
                    manualAsk = p[11] == "1",
                    finishedAtMs = p[12].toLongOrNull()
                        ?.takeIf { it > 0L } ?: 0L,
                )
            }
            if (line.startsWith("v5|")) {
                val p = line.split("|", limit = 10)
                if (p.size < 10 || p[1].isBlank() ||
                    p[9].isBlank() ||
                    (p[2].isNotBlank() &&
                        ContentCategory.entries.none {
                            it.name == p[2]
                        })
                ) {
                    return@mapNotNull null
                }
                val grant = p[6] == "1"
                return@mapNotNull FailedJob(
                    owner = p[1], url = p[9],
                    category = ContentCategory.entries
                        .firstOrNull { it.name == p[2] },
                    message = p[4],
                    options = p[3].takeIf { it.isNotBlank() },
                    label = p[5],
                    gateOverride = grant,
                    gateOverrideAtMs = if (grant) {
                        p[7].toLongOrNull()
                            ?.takeIf { it > 0L } ?: 0L
                    } else {
                        0L
                    },
                    wifiOnly = p[8] == "1",
                )
            }
            if (line.startsWith("v4|")) {
                val p = line.split("|", limit = 9)
                if (p.size < 9 || p[1].isBlank() ||
                    p[8].isBlank() ||
                    (p[2].isNotBlank() &&
                        ContentCategory.entries.none {
                            it.name == p[2]
                        })
                ) {
                    return@mapNotNull null
                }
                val grant = p[6] == "1"
                return@mapNotNull FailedJob(
                    owner = p[1], url = p[8],
                    category = ContentCategory.entries
                        .firstOrNull { it.name == p[2] },
                    message = p[4],
                    options = p[3].takeIf { it.isNotBlank() },
                    label = p[5],
                    gateOverride = grant,
                    gateOverrideAtMs = if (grant) {
                        p[7].toLongOrNull()
                            ?.takeIf { it > 0L } ?: 0L
                    } else {
                        0L
                    },
                )
            }
            if (line.startsWith("v3|")) {
                val p = line.split("|", limit = 7)
                if (p.size < 7 || p[1].isBlank() ||
                    p[6].isBlank() ||
                    (p[2].isNotBlank() &&
                        ContentCategory.entries.none {
                            it.name == p[2]
                        })
                ) {
                    return@mapNotNull null
                }
                return@mapNotNull FailedJob(
                    owner = p[1], url = p[6],
                    category = ContentCategory.entries
                        .firstOrNull { it.name == p[2] },
                    message = p[4],
                    options = p[3].takeIf { it.isNotBlank() },
                    label = p[5],
                )
            }
            if (line.startsWith("v2|")) {
                val p = line.split("|", limit = 6)
                if (p.size < 6 || p[1].isBlank() ||
                    p[5].isBlank()
                ) {
                    return@mapNotNull null
                }
                // v4.16: explicit unknown category fails
                // closed, same rule as pending — a failed
                // Naat must not retry as Auto/Songs.
                if (p[2].isNotBlank() &&
                    ContentCategory.entries.none {
                        it.name == p[2]
                    }
                ) {
                    return@mapNotNull null
                }
                return@mapNotNull FailedJob(
                    owner = p[1],
                    url = p[5],
                    category = ContentCategory.entries
                        .firstOrNull { it.name == p[2] },
                    message = p[4],
                    options = p[3].takeIf { it.isNotBlank() },
                )
            }
            val parts = line.split("|", limit = 4)
            if (parts.size < 4 || parts[0].isBlank() ||
                parts[3].isBlank()
            ) {
                return@mapNotNull null
            }
            if (parts[1].isNotBlank() &&
                ContentCategory.entries.none {
                    it.name == parts[1]
                }
            ) {
                return@mapNotNull null
            }
            FailedJob(
                owner = parts[0],
                url = parts[3],
                category = ContentCategory.entries
                    .firstOrNull { it.name == parts[1] },
                message = parts[2],
            )
        }
        // v4.33 decode integrity, same rule as pending:
        // unknown-owner rows drop instead of retrying
        // through the wrong engine, and exact
        // pair-identity duplicates collapse (first —
        // newest — row wins) before the cap, so corrupt
        // duplicates cannot eat the persisted budget.
        // Distinct category/options variants survive.
        val seen = mutableSetOf<List<String?>>()
        return decoded
            .filter { job ->
                isKnownOwner(job.owner) && seen.add(
                    listOf(
                        job.owner, job.url,
                        job.category?.name, job.options,
                    ),
                )
            }
            .take(MAX_FAILED_PERSISTED)
            .toList()
    }

    /**
     * History trim order (v4.24): oldest done/cancelled
     * evict before any failed retry row. [statuses] is
     * newest-first, matching DownloadQueue history.
     * Returns indexes to keep, newest-first.
     */
    fun trimHistoryIndexes(
        statuses: List<DownloadQueue.JobStatus>,
        max: Int,
    ): List<Int> {
        if (max <= 0) return emptyList()
        val keep = statuses.indices.toMutableSet()
        while (keep.size > max) {
            // Oldest = largest index; failed evict last.
            val evict = keep.filter {
                statuses[it] != DownloadQueue.JobStatus.FAILED
            }.maxOrNull() ?: keep.maxOrNull() ?: break
            keep.remove(evict)
        }
        return keep.sorted()
    }

    // v4.24: 50 silently dropped retryable failed links;
    // 500 keeps a whole failed batch retryable after a
    // restart while prefs/UI stay bounded.
    const val MAX_FAILED_PERSISTED = 500
    private const val MAX_FAILED_MESSAGE_CHARS = 200
}
