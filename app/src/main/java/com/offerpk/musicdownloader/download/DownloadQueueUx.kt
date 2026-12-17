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
        /** Only meaningful for ACTIVE jobs; queued rows share the
         * engine's state flow, so their percent/bytes would really
         * describe the active job and must never be counted. */
        val percent: Float = -1f,
        val downloadedBytes: Long = 0L,
    )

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
    ) {
        /** Estimated bytes still to come for the estimable jobs. */
        val estimatedRemainingBytes: Long?
            get() = estimatedTotalBytes?.let {
                (it - downloadedBytes).coerceAtLeast(0L)
            }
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
        var estimated: Long? = null
        var unknown = queued
        for (job in active) {
            downloaded += job.downloadedBytes.coerceAtLeast(0L)
            val total = estimateTotalBytes(job.downloadedBytes, job.percent)
            if (total == null) {
                unknown++
            } else {
                estimated = (estimated ?: 0L) + total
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
        val busy = jobs.filter {
            it.status == DownloadQueue.JobStatus.ACTIVE ||
                it.status == DownloadQueue.JobStatus.QUEUED
        }.map { it.owner to it.url }.toSet()
        val seen = mutableSetOf<Pair<String, String>>()
        val groups = linkedMapOf<String, MutableList<Job>>()
        for (job in jobs) {
            if (job.status != DownloadQueue.JobStatus.FAILED) continue
            if (job.url.isBlank()) continue
            val key = job.owner to job.url
            if (key in busy || !seen.add(key)) continue
            groups.getOrPut(job.owner) { mutableListOf() }.add(job)
        }
        return groups
    }

    /** Every retryable failed job, grouped order preserved. */
    fun retryableFailed(jobs: List<Job>): List<Job> =
        failedGroups(jobs).values.flatten()

    // ---- Pending-downloads persistence format ----
    // One job per line: "owner|CATEGORY|url" (category may be
    // empty). The legacy "owner|url" line still decodes, so an
    // upgrade never loses a queued job saved by an older version.

    data class PendingJob(
        val owner: String,
        val url: String,
        val category: ContentCategory? = null,
    )

    /**
     * Encode active/queued (and Wi-Fi-waiting) jobs for prefs.
     * Blank URLs are dropped and owner+URL duplicates collapse to
     * one line, so a job can never restore twice.
     */
    fun encodePending(jobs: List<PendingJob>): String {
        val seen = mutableSetOf<Pair<String, String>>()
        return jobs.filter { it.url.isNotBlank() && seen.add(it.owner to it.url) }
            .joinToString("\n") {
                "${it.owner}|${it.category?.name.orEmpty()}|${it.url}"
            }
    }

    fun decodePending(saved: String): List<PendingJob> =
        saved.lineSequence().mapNotNull { line ->
            val parts = line.split("|", limit = 3)
            when {
                parts.size == 3 &&
                    (parts[1].isEmpty() ||
                        ContentCategory.entries.any { it.name == parts[1] }) &&
                    parts[2].isNotBlank() ->
                    PendingJob(
                        parts[0],
                        parts[2],
                        ContentCategory.entries
                            .firstOrNull { it.name == parts[1] },
                    )
                parts.size >= 2 && parts[1].isNotBlank() ->
                    PendingJob(parts[0], line.substringAfter("|"), null)
                else -> null
            }
        }.toList()
}
