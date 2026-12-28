package com.offerpk.musicdownloader.download

/**
 * Podcast download work for the queue screen (v3.45).
 *
 * Podcast episodes live in their own queue
 * ([PodcastDownloadManager]), outside [DownloadQueue] and
 * outside every engine state, so the queue screen — which
 * read only those — could say "empty" while podcast episodes
 * were queued, held for Wi-Fi / budget / schedule, actively
 * downloading, or failed, with no card, no count and no way
 * to cancel or retry them there. This pure decision collects
 * exactly the episodes that are download work, in saved
 * (download) order, keeping each episode's own identity,
 * gate and subscription Wi-Fi rule together so its card and
 * actions can never land on another episode or a song job.
 *
 * Action honesty mirrors the podcast tab: Download Now
 * Anyway exists only for a schedule-held episode (it beats
 * the scheduler, never the Wi-Fi-only or budget gates), so
 * a Wi-Fi/budget-held episode offers cancel only and its
 * subscription Wi-Fi rule can never be cleared by a tap on
 * this screen. Downloaded / not-downloaded episodes are not
 * queue work and get no card.
 */
object PodcastQueueJobs {

    enum class Kind {
        DOWNLOADING,
        QUEUED,
        WAITING_WIFI,
        WAITING_BUDGET,
        WAITING_SCHEDULE,
        FAILED,
    }

    data class Job(
        val id: String,
        val title: String,
        val show: String,
        val url: String,
        val kind: Kind,
        /** 0..100 while downloading, -1 when unknown. */
        val progressPercent: Int,
        /** Subscription rule: unmetered Wi-Fi only. */
        val autoWifiOnly: Boolean,
        /**
         * 1-based place among queued/waiting episodes in
         * saved order; null while downloading or failed.
         */
        val position: Int?,
        /** Scheduler truth for a schedule-held job (v4.24). */
        val scheduleReason: ScheduleWaitReason? = null,
    ) {
        val isWaiting: Boolean
            get() = kind == Kind.WAITING_WIFI ||
                kind == Kind.WAITING_BUDGET ||
                kind == Kind.WAITING_SCHEDULE

        /** Scheduler override only; gates still apply. */
        val canDownloadNowAnyway: Boolean
            get() = kind == Kind.WAITING_SCHEDULE

        val canCancel: Boolean
            get() = kind != Kind.FAILED

        val canRetry: Boolean
            get() = kind == Kind.FAILED
    }

    data class Counts(
        val downloading: Int = 0,
        val queued: Int = 0,
        val waiting: Int = 0,
        val failed: Int = 0,
    ) {
        val total: Int
            get() = downloading + queued + waiting + failed

        /** Sizes are unknown until an episode lands. */
        val unknownSize: Int
            get() = downloading + queued + waiting
    }

    fun fromEpisodes(
        episodes: List<PodcastEpisode>,
        scheduleBlocked: Boolean = false,
        scheduleReason: ScheduleWaitReason? = null,
    ): List<Job> {
        val seen = HashSet<String>()
        var nextPosition = 0
        return episodes.mapNotNull { episode ->
            val kind = when (episode.status) {
                PodcastDownloadStatus.DOWNLOADING ->
                    Kind.DOWNLOADING
                // Queued before the window closed (v3.83):
                // it is schedule-held now, so it shows as
                // waiting with the override, not plain queued
                // with cancel only. Wi-Fi/budget-held rows
                // keep their own gate label.
                PodcastDownloadStatus.QUEUED ->
                    if (scheduleBlocked &&
                        !episode.scheduleOverride
                    ) {
                        Kind.WAITING_SCHEDULE
                    } else {
                        Kind.QUEUED
                    }
                PodcastDownloadStatus.WAITING_WIFI ->
                    Kind.WAITING_WIFI
                PodcastDownloadStatus.WAITING_BUDGET ->
                    Kind.WAITING_BUDGET
                PodcastDownloadStatus.WAITING_SCHEDULE ->
                    Kind.WAITING_SCHEDULE
                PodcastDownloadStatus.FAILED -> Kind.FAILED
                PodcastDownloadStatus.NOT_DOWNLOADED,
                PodcastDownloadStatus.DOWNLOADED,
                -> return@mapNotNull null
            }
            // One card per episode: a duplicate or blank-id
            // saved row must never double-count or offer an
            // action that names no episode.
            if (episode.id.isBlank() || !seen.add(episode.id)) {
                return@mapNotNull null
            }
            val position = if (
                kind == Kind.QUEUED || kind == Kind.WAITING_WIFI ||
                kind == Kind.WAITING_BUDGET ||
                kind == Kind.WAITING_SCHEDULE
            ) {
                ++nextPosition
            } else {
                null
            }
            Job(
                id = episode.id,
                title = episode.title.ifBlank { episode.url }
                    .ifBlank { episode.id },
                show = episode.show.trim(),
                url = episode.url.trim(),
                kind = kind,
                progressPercent = if (kind == Kind.DOWNLOADING) {
                    episode.progressPercent.coerceIn(-1, 100)
                } else {
                    -1
                },
                autoWifiOnly = episode.autoWifiOnly,
                position = position,
                scheduleReason = if (
                    kind == Kind.WAITING_SCHEDULE
                ) {
                    scheduleReason
                } else {
                    null
                },
            )
        }
    }

    fun counts(jobs: List<Job>): Counts = Counts(
        downloading = jobs.count { it.kind == Kind.DOWNLOADING },
        queued = jobs.count { it.kind == Kind.QUEUED },
        waiting = jobs.count { it.isWaiting },
        failed = jobs.count { it.kind == Kind.FAILED },
    )
}
