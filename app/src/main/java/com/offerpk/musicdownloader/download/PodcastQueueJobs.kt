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

        /**
         * Held only by the auto-download flood cap
         * (v4.36 card): not queued, not gate-held —
         * the subscription wanted it, the cap was
         * full, and it promotes itself when a slot
         * opens. It is real waiting work, so it gets
         * a card and a count like every other kind;
         * before, this screen could say "empty"
         * while episodes sat cap-held.
         */
        CAP_HELD,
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
         * real start order (v4.63 slice C: pin tartib,
         * then zyada-suna show in the Wi-Fi cohort);
         * null while downloading or failed.
         */
        val position: Int?,
        /** Scheduler truth for a schedule-held job (v4.24). */
        val scheduleReason: ScheduleWaitReason? = null,
        /**
         * Auto Wi-Fi work ordered by show listening
         * (v4.63 slice C): its card says so, and
         * move-to-front is not offered — pinning in
         * Up Next or a manual Download tap is the
         * user's way to put it first.
         */
        val wifiPriority: Boolean = false,
        /** Pinned in Up Next; pin order leads (v4.63 C). */
        val pinned: Boolean = false,
    ) {
        val isWaiting: Boolean
            get() = kind == Kind.WAITING_WIFI ||
                kind == Kind.WAITING_BUDGET ||
                kind == Kind.WAITING_SCHEDULE ||
                kind == Kind.CAP_HELD

        /** Scheduler override only; gates still apply. */
        val canDownloadNowAnyway: Boolean
            get() = kind == Kind.WAITING_SCHEDULE

        val canCancel: Boolean
            get() = kind != Kind.FAILED

        /**
         * Cap-held cancel (v4.36) clears only the
         * cap-held marker: the episode was never
         * queued, so nothing is dequeued, no download
         * is stopped and the row stays listed exactly
         * as before — only the auto promise goes.
         */
        val cancelClearsMarkerOnly: Boolean
            get() = kind == Kind.CAP_HELD

        val canRetry: Boolean
            get() = kind == Kind.FAILED

        /** Failed dismiss (v4.36): card leaves, partial stays. */
        val canDismissFailed: Boolean
            get() = kind == Kind.FAILED
    }

    data class Counts(
        val downloading: Int = 0,
        val queued: Int = 0,
        val waiting: Int = 0,
        val failed: Int = 0,
        /** Of [waiting]: held only by the auto cap. */
        val capHeld: Int = 0,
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
        showScores: Map<String, Double> = emptyMap(),
        globalWifiOnly: Boolean = false,
        nowMs: Long = 0L,
    ): List<Job> {
        val seen = HashSet<String>()
        // v4.63 slice C: position is the real start
        // order, not saved order — pin tartib first,
        // zyada-suna show inside the Wi-Fi cohort.
        // No scores supplied = legacy order exactly
        // (pins still lead: that is the user's order).
        val positionById = PodcastWifiPriorityQueue
            .orderedWaiting(
                episodes, showScores, globalWifiOnly, nowMs,
            )
            .mapIndexed { index, episode ->
                episode.id to index + 1
            }.toMap()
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
                // Cap-held (v4.36): marker set and still
                // not downloaded — the same truth the
                // podcast tab's cap-held label uses. A
                // stale marker on any other status never
                // makes a second card for that episode.
                PodcastDownloadStatus.NOT_DOWNLOADED ->
                    if (episode.capHeld) {
                        Kind.CAP_HELD
                    } else {
                        return@mapNotNull null
                    }
                PodcastDownloadStatus.DOWNLOADED ->
                    return@mapNotNull null
            }
            // One card per episode: a duplicate or blank-id
            // saved row must never double-count or offer an
            // action that names no episode.
            if (episode.id.isBlank() || !seen.add(episode.id)) {
                return@mapNotNull null
            }
            // Cap-held gets no position: promotion order
            // is the promoter's, so a number here would
            // promise an order it does not keep.
            val position = if (
                kind == Kind.QUEUED || kind == Kind.WAITING_WIFI ||
                kind == Kind.WAITING_BUDGET ||
                kind == Kind.WAITING_SCHEDULE
            ) {
                positionById[episode.id]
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
                // v4.45: the card's Wi-Fi-only truth is
                // show rule OR forced promise.
                autoWifiOnly = episode.autoWifiOnly ||
                    episode.forcedWifiOnly,
                position = position,
                scheduleReason = if (
                    kind == Kind.WAITING_SCHEDULE
                ) {
                    scheduleReason
                } else {
                    null
                },
                wifiPriority = position != null &&
                    PodcastWifiPriorityQueue
                        .isWifiPriorityWork(
                            episode, globalWifiOnly,
                        ),
                pinned = position != null &&
                    PodcastWifiPriorityQueue
                        .isPinned(episode),
            )
        }
    }

    fun counts(jobs: List<Job>): Counts = Counts(
        downloading = jobs.count { it.kind == Kind.DOWNLOADING },
        queued = jobs.count { it.kind == Kind.QUEUED },
        waiting = jobs.count { it.isWaiting },
        failed = jobs.count { it.kind == Kind.FAILED },
        capHeld = jobs.count { it.kind == Kind.CAP_HELD },
    )

    /**
     * Cap-held cancel (v4.36): clear only the marker
     * on exactly this episode. Status, row, partial
     * file name and every other episode stay exactly
     * as they were; a non-cap-held episode is
     * untouched, so this can never dequeue real work.
     */
    fun cancelCapHeld(
        episodes: List<PodcastEpisode>,
        id: String,
    ): List<PodcastEpisode> = episodes.map { episode ->
        if (episode.id == id && episode.capHeld &&
            episode.status ==
            PodcastDownloadStatus.NOT_DOWNLOADED
        ) {
            episode.copy(capHeld = false)
        } else {
            episode
        }
    }

    /**
     * Failed dismiss (v4.36), one episode ([id] set)
     * or every failed episode ([id] null): status
     * returns to NOT_DOWNLOADED so the card leaves
     * the queue, and nothing is deleted — fileName
     * and sizeBytes stay, so the kept partial file
     * still resumes a later download instead of
     * starting from zero. Only FAILED rows change;
     * queued / waiting / downloading / downloaded /
     * cap-held rows are untouched, and a stale
     * cap-held marker on a failed row clears with
     * the dismiss so it cannot resurrect as a
     * cap-held card the user never asked for.
     */
    fun dismissFailed(
        episodes: List<PodcastEpisode>,
        id: String? = null,
    ): List<PodcastEpisode> = episodes.map { episode ->
        if (episode.status ==
            PodcastDownloadStatus.FAILED &&
            (id == null || episode.id == id)
        ) {
            episode.copy(
                status =
                    PodcastDownloadStatus.NOT_DOWNLOADED,
                progressPercent = -1,
                scheduleOverride = false,
                autoQueued = false,
                capHeld = false,
            )
        } else {
            episode
        }
    }

    /** How many failed cards a dismiss-all would clear. */
    fun failedCount(jobs: List<Job>): Int =
        jobs.count { it.kind == Kind.FAILED }
}
