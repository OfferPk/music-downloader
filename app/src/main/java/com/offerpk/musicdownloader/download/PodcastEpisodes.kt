package com.offerpk.musicdownloader.download

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Podcast episode manager state (v2.61).
 *
 * This is deliberately separate from the Songs / Naat / Qawwali
 * library: an episode is never a [com.offerpk.musicdownloader.data.Song],
 * never enters a category queue, and its downloaded file lives in a
 * podcast-only folder. The planner below is pure (no Android, no
 * file system) so queue order, Wi-Fi gating, resume points,
 * played/unplayed, per-show storage and delete safety can all be
 * unit-tested without a device.
 */
enum class PodcastDownloadStatus {
    NOT_DOWNLOADED,
    QUEUED,
    WAITING_WIFI,
    DOWNLOADING,
    DOWNLOADED,
    FAILED,
}

data class PodcastEpisode(
    /** YouTube video id — the stable identity of the episode. */
    val id: String,
    val url: String,
    val title: String,
    /** Channel / show name; blank until resolved. */
    val show: String = "",
    val durationMs: Long = 0L,
    /** Per-episode resume point. */
    val positionMs: Long = 0L,
    val played: Boolean = false,
    val status: PodcastDownloadStatus = PodcastDownloadStatus.NOT_DOWNLOADED,
    /** File name inside the podcast-only folder, never a path. */
    val fileName: String? = null,
    val sizeBytes: Long = 0L,
    /** 0..100 while downloading, -1 when unknown. */
    val progressPercent: Int = -1,
    val addedAtMs: Long = 0L,
)

object PodcastEpisodePlanner {

    /** Below this a resume offer is pointless — start over. */
    const val RESUME_MIN_POSITION_MS = 10_000L

    /** This close to the end counts as finished / played. */
    const val FINISHED_MARGIN_MS = 10_000L

    /**
     * Add or refresh an episode. Refreshing (e.g. the title/show
     * becomes known when streaming starts) must never lose the
     * resume point, played flag or a finished download.
     */
    fun upsert(
        episodes: List<PodcastEpisode>,
        incoming: PodcastEpisode,
    ): List<PodcastEpisode> {
        val existing = episodes.firstOrNull { it.id == incoming.id }
            ?: return episodes + incoming
        return episodes.map { episode ->
            if (episode.id != incoming.id) {
                episode
            } else {
                episode.copy(
                    url = incoming.url.ifBlank { episode.url },
                    title = incoming.title.ifBlank { episode.title },
                    show = incoming.show.ifBlank { episode.show },
                    durationMs = if (incoming.durationMs > 0) {
                        incoming.durationMs
                    } else {
                        episode.durationMs
                    },
                )
            }
        }
    }

    /**
     * Queue an episode for download. Download-only-on-Wi-Fi is
     * respected here, in one place: with the setting on and a
     * metered connection the episode waits ([WAITING_WIFI]) and is
     * never started. Already downloaded / queued / downloading
     * episodes are left exactly as they are (no double queueing).
     */
    fun enqueue(
        episodes: List<PodcastEpisode>,
        id: String,
        wifiOnly: Boolean,
        metered: Boolean,
    ): List<PodcastEpisode> = episodes.map { episode ->
        if (episode.id != id) {
            episode
        } else {
            when (episode.status) {
                PodcastDownloadStatus.DOWNLOADED,
                PodcastDownloadStatus.QUEUED,
                PodcastDownloadStatus.DOWNLOADING,
                -> episode
                else -> episode.copy(
                    status = if (wifiOnly && metered) {
                        PodcastDownloadStatus.WAITING_WIFI
                    } else {
                        PodcastDownloadStatus.QUEUED
                    },
                    progressPercent = -1,
                )
            }
        }
    }

    /**
     * The next episode the podcast download queue may start, in
     * the order episodes were added. Null while Wi-Fi-only blocks
     * metered data, or when another episode is already downloading
     * (the podcast queue runs one at a time and never touches the
     * Songs/Naat/Qawwali queues).
     */
    fun nextToDownload(
        episodes: List<PodcastEpisode>,
        wifiOnly: Boolean,
        metered: Boolean,
    ): PodcastEpisode? {
        if (episodes.any {
                it.status == PodcastDownloadStatus.DOWNLOADING
            }
        ) {
            return null
        }
        if (wifiOnly && metered) return null
        return episodes.firstOrNull {
            it.status == PodcastDownloadStatus.QUEUED ||
                it.status == PodcastDownloadStatus.WAITING_WIFI
        }
    }

    fun markDownloading(
        episodes: List<PodcastEpisode>,
        id: String,
    ): List<PodcastEpisode> = update(episodes, id) {
        it.copy(
            status = PodcastDownloadStatus.DOWNLOADING,
            progressPercent = -1,
        )
    }

    fun markProgress(
        episodes: List<PodcastEpisode>,
        id: String,
        percent: Int,
    ): List<PodcastEpisode> = update(episodes, id) {
        if (it.status != PodcastDownloadStatus.DOWNLOADING) {
            it
        } else {
            it.copy(progressPercent = percent.coerceIn(-1, 100))
        }
    }

    fun markDownloaded(
        episodes: List<PodcastEpisode>,
        id: String,
        fileName: String,
        sizeBytes: Long,
        title: String = "",
        show: String = "",
        durationMs: Long = 0L,
    ): List<PodcastEpisode> = update(episodes, id) {
        it.copy(
            status = PodcastDownloadStatus.DOWNLOADED,
            fileName = fileName,
            sizeBytes = sizeBytes.coerceAtLeast(0L),
            progressPercent = 100,
            title = title.ifBlank { it.title },
            show = show.ifBlank { it.show },
            durationMs = if (durationMs > 0) durationMs else it.durationMs,
        )
    }

    fun markFailed(
        episodes: List<PodcastEpisode>,
        id: String,
    ): List<PodcastEpisode> = update(episodes, id) {
        it.copy(
            status = PodcastDownloadStatus.FAILED,
            progressPercent = -1,
        )
    }

    /** Remove from the download queue without deleting anything. */
    fun dequeue(
        episodes: List<PodcastEpisode>,
        id: String,
    ): List<PodcastEpisode> = update(episodes, id) {
        when (it.status) {
            PodcastDownloadStatus.QUEUED,
            PodcastDownloadStatus.WAITING_WIFI,
            PodcastDownloadStatus.DOWNLOADING,
            PodcastDownloadStatus.FAILED,
            -> it.copy(
                status = PodcastDownloadStatus.NOT_DOWNLOADED,
                progressPercent = -1,
            )
            else -> it
        }
    }

    /**
     * Save where listening stopped. Reaching (nearly) the end marks
     * the episode played and clears the resume point; seeking back
     * into a played episode makes it unplayed again.
     */
    fun updatePosition(
        episodes: List<PodcastEpisode>,
        id: String,
        positionMs: Long,
        durationMs: Long,
    ): List<PodcastEpisode> = update(episodes, id) { episode ->
        val duration = if (durationMs > 0) durationMs else episode.durationMs
        val position = positionMs.coerceAtLeast(0L).let {
            if (duration > 0) it.coerceAtMost(duration) else it
        }
        val finished = duration > 0 &&
            position >= duration - FINISHED_MARGIN_MS
        episode.copy(
            durationMs = duration,
            positionMs = if (finished) 0L else position,
            played = finished,
        )
    }

    /** Where Play should start: 0 for played / barely started. */
    fun resumePositionMs(episode: PodcastEpisode): Long = when {
        episode.played -> 0L
        episode.positionMs < RESUME_MIN_POSITION_MS -> 0L
        episode.durationMs > 0 &&
            episode.positionMs >= episode.durationMs - FINISHED_MARGIN_MS ->
            0L
        else -> episode.positionMs
    }

    fun setPlayed(
        episodes: List<PodcastEpisode>,
        id: String,
        played: Boolean,
    ): List<PodcastEpisode> = update(episodes, id) {
        it.copy(
            played = played,
            // Marking unplayed starts again from the beginning;
            // marking played drops the resume point too.
            positionMs = 0L,
        )
    }

    /** Downloaded bytes per show (blank show grouped as-is). */
    fun storageByShow(
        episodes: List<PodcastEpisode>,
    ): List<Pair<String, Long>> =
        episodes
            .filter {
                it.status == PodcastDownloadStatus.DOWNLOADED &&
                    it.sizeBytes > 0
            }
            .groupBy { it.show.trim() }
            .map { (show, list) -> show to list.sumOf { it.sizeBytes } }
            .sortedByDescending { it.second }

    fun totalDownloadedBytes(episodes: List<PodcastEpisode>): Long =
        episodes
            .filter { it.status == PodcastDownloadStatus.DOWNLOADED }
            .sumOf { it.sizeBytes.coerceAtLeast(0L) }

    /**
     * Delete safety: only a downloaded episode, only with explicit
     * confirmation, and only a plain file name inside the podcast
     * folder — never a path, so a library song can never be named
     * here. Returns the file name that may be deleted, or null.
     */
    fun deletableFileName(
        episode: PodcastEpisode,
        confirmed: Boolean,
    ): String? {
        if (!confirmed) return null
        if (episode.status != PodcastDownloadStatus.DOWNLOADED) return null
        val name = episode.fileName ?: return null
        return name.takeIf { isSafePodcastFileName(it) }
    }

    fun isSafePodcastFileName(name: String): Boolean =
        name.isNotBlank() &&
            !name.contains('/') &&
            !name.contains('\\') &&
            !name.contains("..") &&
            name.startsWith(PODCAST_FILE_PREFIX)

    /** After a confirmed delete: episode stays, download is gone. */
    fun markDownloadDeleted(
        episodes: List<PodcastEpisode>,
        id: String,
    ): List<PodcastEpisode> = update(episodes, id) {
        it.copy(
            status = PodcastDownloadStatus.NOT_DOWNLOADED,
            fileName = null,
            sizeBytes = 0L,
            progressPercent = -1,
        )
    }

    /**
     * On process restart a DOWNLOADING episode is not really
     * downloading any more: put it back in the queue (the partial
     * file is kept, so yt-dlp --continue resumes it) instead of
     * showing a stuck status forever.
     */
    fun restoreAfterRestart(
        episodes: List<PodcastEpisode>,
    ): List<PodcastEpisode> = episodes.map { episode ->
        if (episode.status == PodcastDownloadStatus.DOWNLOADING) {
            episode.copy(
                status = PodcastDownloadStatus.QUEUED,
                progressPercent = -1,
            )
        } else {
            episode
        }
    }

    const val PODCAST_FILE_PREFIX = "podcast-"

    private fun update(
        episodes: List<PodcastEpisode>,
        id: String,
        change: (PodcastEpisode) -> PodcastEpisode,
    ): List<PodcastEpisode> =
        episodes.map { if (it.id == id) change(it) else it }
}

/**
 * Plain-text persistence for episodes (SharedPreferences string).
 * URL-encoded tab-separated fields, one episode per line — no JSON
 * library, no database, and therefore no migration at all. Unknown
 * or corrupt lines are skipped, never a crash.
 */
object PodcastEpisodeStoreCodec {

    fun encode(episodes: List<PodcastEpisode>): String =
        episodes.joinToString("\n") { episode ->
            listOf(
                episode.id,
                episode.url,
                episode.title,
                episode.show,
                episode.durationMs.toString(),
                episode.positionMs.toString(),
                episode.played.toString(),
                episode.status.name,
                episode.fileName ?: "",
                episode.sizeBytes.toString(),
                episode.addedAtMs.toString(),
            ).joinToString("\t") { field ->
                URLEncoder.encode(field, "UTF-8")
            }
        }

    fun decode(raw: String?): List<PodcastEpisode> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.lineSequence().mapNotNull { line ->
            runCatching {
                val fields = line.split("\t").map {
                    URLDecoder.decode(it, "UTF-8")
                }
                if (fields.size < 11 || fields[0].isBlank()) {
                    return@mapNotNull null
                }
                PodcastEpisode(
                    id = fields[0],
                    url = fields[1],
                    title = fields[2],
                    show = fields[3],
                    durationMs = fields[4].toLongOrNull() ?: 0L,
                    positionMs = fields[5].toLongOrNull() ?: 0L,
                    played = fields[6].toBoolean(),
                    status = runCatching {
                        PodcastDownloadStatus.valueOf(fields[7])
                    }.getOrDefault(
                        PodcastDownloadStatus.NOT_DOWNLOADED,
                    ),
                    fileName = fields[8].takeIf { it.isNotBlank() },
                    sizeBytes = fields[9].toLongOrNull() ?: 0L,
                    addedAtMs = fields[10].toLongOrNull() ?: 0L,
                )
            }.getOrNull()
        }.toList()
    }
}
