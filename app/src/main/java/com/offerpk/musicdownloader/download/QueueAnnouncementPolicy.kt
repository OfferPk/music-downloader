package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory

/**
 * TalkBack announcements for queue terminal transitions
 * (v4.00). Pure snapshot diffing: restored/initial rows are
 * silent, progress never speaks, rapid completions coalesce
 * by category, and failures stay separate/assertive so an
 * error is never swallowed by a success summary.
 */
object QueueAnnouncementPolicy {

    data class Event(
        val doneByCategory: Map<ContentCategory?, Int> = emptyMap(),
        val failedByCategory: Map<ContentCategory?, Int> = emptyMap(),
    ) {
        val isEmpty: Boolean
            get() = doneByCategory.isEmpty() &&
                failedByCategory.isEmpty()
    }

    private fun key(job: DownloadQueueUx.Job): List<String?> =
        listOf(job.owner, job.url, job.category?.name, job.options)

    fun diff(
        previous: List<DownloadQueueUx.Job>?,
        current: List<DownloadQueueUx.Job>,
    ): Event {
        // First composition / restored history: no speech.
        if (previous == null) return Event()
        val before = previous.associateBy(::key)
        val done = linkedMapOf<ContentCategory?, Int>()
        val failed = linkedMapOf<ContentCategory?, Int>()
        val seen = mutableSetOf<List<String?>>()
        for (job in current) {
            if (job.url.isBlank() || !seen.add(key(job))) continue
            val old = before[key(job)] ?: continue
            if (old.status == job.status) continue
            when (job.status) {
                DownloadQueue.JobStatus.DONE ->
                    done[job.category] =
                        (done[job.category] ?: 0) + 1
                DownloadQueue.JobStatus.FAILED ->
                    failed[job.category] =
                        (failed[job.category] ?: 0) + 1
                else -> Unit
            }
        }
        return Event(done, failed)
    }
}
