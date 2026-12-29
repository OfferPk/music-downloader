package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import kotlin.math.roundToLong

/**
 * Pure queue-screen logic (v2.49): grouped retry selection, size
 * estimates and the pending-downloads persistence format. Kept free
 * of Android types so every rule is unit-testable; the screen and
 * [com.offerpk.musicdownloader.MusicApp] only map their state in.
 */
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
    fun encodePending(jobs: List<PendingJob>): String {
        // v4.02 pair identity, same rule as held: same link as
        // Songs and Naat (or two option snapshots) is two jobs
        // and both survive process death. Only compatible
        // copies collapse, known category/options winning.
        val kept = mutableListOf<PendingJob>()
        for (job in jobs) {
            if (!isPersistable(job)) continue
            val index = kept.indexOfFirst { other ->
                other.owner == job.owner && other.url == job.url &&
                    (other.category == null || job.category == null ||
                        other.category == job.category) &&
                    (other.options == null || job.options == null ||
                        other.options == job.options) &&
                    // Never cross-pair halves from two copies.
                    !(other.category != null && other.options == null &&
                        job.category == null && job.options != null) &&
                    !(job.category != null && job.options == null &&
                        other.category == null &&
                        other.options != null)
            }
            if (index < 0) {
                kept.add(job)
            } else {
                // v4.32 override-wins merge; score no
                // longer decides alone or a known-half
                // gated copy could erase the grant.
                kept[index] = mergePendingCopies(kept[index], job)
            }
        }
        return kept.joinToString("\n") { encodeLine(it) }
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
            job.url.none { it == '\n' || it == '\r' }

    /** One pending/held line; plain lines stay byte-identical. */
    private fun encodeLine(job: PendingJob): String {
        val options = job.options
            ?.takeIf {
                it.isNotBlank() && '|' !in it &&
                    '\n' !in it && '\r' !in it
            }
        return when {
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
    fun encodeHeld(jobs: List<PendingJob>): String {
        val kept = mutableListOf<PendingJob>()
        for (job in jobs) {
            if (!isPersistable(job)) continue
            val index = kept.indexOfFirst { other ->
                other.owner == job.owner && other.url == job.url &&
                    (other.category == null ||
                        job.category == null ||
                        other.category == job.category) &&
                    (other.options == null ||
                        job.options == null ||
                        other.options == job.options) &&
                    // v4.22: never cross-pair halves (same
                    // guard as encodePending) — (Naat, no
                    // options) + (no category, Video) are two
                    // asks, not one invented (Naat, Video).
                    !(other.category != null && other.options == null &&
                        job.category == null && job.options != null) &&
                    !(job.category != null && job.options == null &&
                        other.category == null &&
                        other.options != null)
            }
            if (index < 0) {
                kept.add(job)
            } else {
                kept[index] =
                    mergePendingCopies(kept[index], job)
            }
        }
        return kept.joinToString("\n") { encodeLine(it) }
    }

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

    fun decodePending(saved: String): List<PendingJob> {
        val decoded = saved.lineSequence().mapNotNull { line ->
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
                    return@mapNotNull null
                }
                val grant = p[4] == "1"
                return@mapNotNull PendingJob(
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
                    return@mapNotNull null
                }
                val grant = p[4] == "1"
                return@mapNotNull PendingJob(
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
                    return@mapNotNull null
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
                    return@mapNotNull null
                }
                return@mapNotNull PendingJob(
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
            if (parts[0].isBlank()) return@mapNotNull null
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
                return@mapNotNull null
            }
            when {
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
        // v4.33 decode integrity: an unknown-owner line
        // drops (never restores through the wrong
        // engine), and exact pair-identity duplicates
        // collapse to one job — a corrupt saved text
        // must not restore the same pair twice. Distinct
        // category/options variants are different jobs
        // and always survive; when duplicates disagree
        // on the explicit grant, the grant wins
        // (mergePendingCopies), exactly as encode does.
        val kept = mutableListOf<PendingJob>()
        for (job in decoded) {
            if (!isKnownOwner(job.owner)) continue
            val index = kept.indexOfFirst {
                it.owner == job.owner && it.url == job.url &&
                    it.category == job.category &&
                    it.options == job.options
            }
            if (index < 0) {
                kept.add(job)
            } else {
                kept[index] =
                    mergePendingCopies(kept[index], job)
            }
        }
        return kept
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
    ): String = encodeHeld(
        decodePending(saved) +
            withHeldReason(job, job.heldGate, nowMs),
    )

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
        ShareDownloadOutcome.PAUSED_NOT_SAVED,
        ShareDownloadOutcome.NOT_STARTED,
        -> HeldDrainAction.KEEP_HELD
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
            // v4.32 v4 carries the explicit grant too;
            // v3/v2/legacy still decode grant=false.
            "v4|${job.owner}|${job.category?.name.orEmpty()}|" +
                "${options.orEmpty()}|$message|$label|" +
                "${if (job.gateOverride) 1 else 0}|" +
                "${job.gateOverrideAtMs}|${job.url}"
        }
        return EncodedFailed(
            text = text,
            kept = keptJobs.size,
            dropped = eligible.size - keptJobs.size,
        )
    }

    fun decodeFailed(saved: String): List<FailedJob> {
        val decoded = saved.lineSequence().mapNotNull { line ->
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
