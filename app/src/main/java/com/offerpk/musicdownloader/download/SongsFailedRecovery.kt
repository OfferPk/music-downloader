package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory

/**
 * Songs-only failed-download recovery plan (v4.62 slice B).
 *
 * Duplicate audit first: the Repair Center ([DownloadRepair])
 * already names the cause in EN/UR, retry already carries the
 * job's section + quality snapshot ([QueueDownloadOptions] /
 * [FacebookDownloadOptions]) and a kept `.part` already resumes
 * via yt-dlp `--continue`. What was missing on a failed Songs
 * card, and only that, lives here:
 * - the retry line says quality AND section stay the same
 *   (or honestly says the old job saved no quality);
 * - a duplicate check before retry: the same song already
 *   done / already busy / already done in Naat or Qawwali
 *   asks for confirmation first — categories never mix and
 *   a second copy is never queued silently;
 * - resume is stated plainly instead of left invisible;
 * - an incomplete (`.part`) file is deleted ONLY after the
 *   user's explicit confirmation, only when its identity is
 *   provable from the link, and never while the same song is
 *   active/queued. Nothing here deletes anything by itself.
 *
 * Pure logic, no Android types: the queue screen renders the
 * plan and MainActivity performs a confirmed partial delete.
 * Naat/Qawwali/auto jobs get no plan — their cards are
 * unchanged.
 */
object SongsFailedRecovery {

    enum class QualityKind {
        MP3_128, MP3_320, M4A_BEST,
        FB_AUDIO_128, FB_VIDEO_BEST, FB_VIDEO_720,
        FB_VIDEO_480, UNKNOWN,
    }

    enum class Duplicate {
        NONE,
        /** Same song already downloaded into Songs. */
        DONE_IN_SONGS,
        /** Same song active/queued right now. */
        ALREADY_BUSY,
        /** Same song already done in Naat/Qawwali. */
        DONE_OTHER_SECTION,
    }

    /** One other queue row, for the duplicate check. */
    data class OtherJob(
        val owner: String,
        val url: String,
        val category: ContentCategory?,
        val status: DownloadQueue.JobStatus,
    )

    data class Plan(
        val quality: QualityKind,
        val duplicate: Duplicate,
        /** Other section holding the song, when relevant. */
        val duplicateSection: ContentCategory?,
        /** A kept `.part` resumes instead of restarting. */
        val resumeEligible: Boolean,
        /**
         * Provable partial identity (YouTube video id), or
         * null when the link cannot prove which `.part` is
         * this song's — then no delete is offered at all.
         */
        val partialIdentity: DownloadIntegrity.OutputIdentity?,
    ) {
        /** Retry needs an explicit duplicate confirmation. */
        val needsDuplicateConfirm: Boolean
            get() = duplicate != Duplicate.NONE

        /** Partial delete is never automatic. */
        val partialDeleteNeedsConfirm: Boolean = true
    }

    /**
     * Plan for one failed job, or null when it is not a
     * Songs job. [others] is every other snapshot row.
     */
    fun plan(
        owner: String,
        url: String,
        category: ContentCategory?,
        options: String?,
        retryable: Boolean,
        others: List<OtherJob>,
    ): Plan? {
        if (category != ContentCategory.SONGS) return null
        var duplicate = Duplicate.NONE
        var section: ContentCategory? = null
        for (other in others) {
            if (!sameSong(url, other.url)) continue
            when (other.status) {
                DownloadQueue.JobStatus.ACTIVE,
                DownloadQueue.JobStatus.QUEUED,
                -> {
                    // Busy wins over done: a copy is on
                    // its way right now.
                    duplicate = Duplicate.ALREADY_BUSY
                    section = other.category
                }
                DownloadQueue.JobStatus.DONE -> {
                    if (duplicate == Duplicate.ALREADY_BUSY) {
                        continue
                    }
                    if (other.category ==
                        ContentCategory.SONGS
                    ) {
                        duplicate = Duplicate.DONE_IN_SONGS
                        section = ContentCategory.SONGS
                    } else if (
                        other.category != null &&
                        duplicate == Duplicate.NONE
                    ) {
                        duplicate =
                            Duplicate.DONE_OTHER_SECTION
                        section = other.category
                    }
                }
                else -> Unit
            }
        }
        return Plan(
            quality = qualityOf(owner, options),
            duplicate = duplicate,
            duplicateSection = section,
            resumeEligible = retryable &&
                owner in RESUME_OWNERS,
            partialIdentity = partialIdentityOf(owner, url),
        )
    }

    private val RESUME_OWNERS =
        setOf("youtube", "facebook", "tiktok")

    /** Saved quality of this job; never a guessed number. */
    fun qualityOf(owner: String, options: String?): QualityKind {
        if (owner == "facebook") {
            val snap = FacebookDownloadOptions
                .decodeSnapshot(options)
                ?: return QualityKind.UNKNOWN
            return when (snap.mode) {
                FacebookDownloadOptions.Mode.AUDIO ->
                    QualityKind.FB_AUDIO_128
                FacebookDownloadOptions.Mode.VIDEO ->
                    when (snap.quality) {
                        FacebookDownloadOptions
                            .VideoQuality.BEST ->
                            QualityKind.FB_VIDEO_BEST
                        FacebookDownloadOptions
                            .VideoQuality.P720 ->
                            QualityKind.FB_VIDEO_720
                        FacebookDownloadOptions
                            .VideoQuality.P480 ->
                            QualityKind.FB_VIDEO_480
                    }
            }
        }
        val snap = QueueDownloadOptions.decodeSnapshot(options)
            ?: return QualityKind.UNKNOWN
        // Owner must match its snapshot source, as on the
        // queue card; a mismatch is corrupt, not a choice.
        val ownerOk = when (snap.source) {
            QueueDownloadOptions.Source.YOUTUBE,
            QueueDownloadOptions.Source.SHARED,
            -> owner == "youtube"
            QueueDownloadOptions.Source.TIKTOK ->
                owner == "tiktok"
        }
        if (!ownerOk) return QualityKind.UNKNOWN
        return when (snap.quality) {
            QueueDownloadOptions.Quality.MP3_128 ->
                QualityKind.MP3_128
            QueueDownloadOptions.Quality.MP3_320 ->
                QualityKind.MP3_320
            QueueDownloadOptions.Quality.M4A_BEST ->
                QualityKind.M4A_BEST
        }
    }

    /**
     * Same public song: equal YouTube video id, or equal
     * cleaned link (tracking parameters ignored). A blank
     * or unreadable link is never "the same" as anything.
     */
    fun sameSong(a: String, b: String): Boolean {
        if (a.isBlank() || b.isBlank()) return false
        val idA = youtubeId(a)
        val idB = youtubeId(b)
        if (idA != null && idB != null) return idA == idB
        return canonical(a) == canonical(b)
    }

    private fun canonical(url: String): String =
        (DownloadRepair.normalizedUrl(url)
            ?: DownloadRepair.cleanedUrl(url))
            .trim().trimEnd('/').lowercase()

    /** YouTube video id from watch/short/shorts/live/embed. */
    fun youtubeId(url: String): String? {
        val normalized = DownloadRepair.normalizedUrl(url)
        val effective = normalized ?: url
        if (DownloadRepair.hostOf(effective) !in
            setOf("youtube.com", "www.youtube.com",
                "m.youtube.com", "music.youtube.com")
        ) {
            return null
        }
        val query = effective.substringBefore('#')
            .substringAfter('?', "")
        val id = query.split('&').firstNotNullOfOrNull { pair ->
            val key = pair.substringBefore('=')
            if (key == "v") {
                pair.substringAfter('=', "")
                    .takeIf { it.isNotBlank() }
            } else {
                null
            }
        } ?: return null
        return id.takeIf { token ->
            token.length >=
                DownloadIntegrity.OutputIdentity
                    .MIN_TOKEN_LENGTH &&
                token.none {
                    it == '/' || it == '\\' ||
                        it.isWhitespace()
                }
        }
    }

    /**
     * Identity of this song's kept `.part`, only where the
     * link proves it: a YouTube song partial is named with
     * the video id as prefix. Facebook/TikTok partials are
     * named from the fetched title+id, which the link alone
     * cannot prove, so no delete is offered for them.
     */
    fun partialIdentityOf(
        owner: String,
        url: String,
    ): DownloadIntegrity.OutputIdentity? {
        if (owner != "youtube") return null
        val id = youtubeId(url) ?: return null
        return DownloadIntegrity.OutputIdentity.prefix(id)
    }

    /**
     * The one gate for deleting an incomplete file: the
     * user confirmed, the name is really a partial of this
     * exact identity, and no copy of the song is busy.
     * Anything unproven deletes nothing.
     */
    fun canDeletePartial(
        confirmed: Boolean,
        fileName: String,
        identity: DownloadIntegrity.OutputIdentity?,
        duplicate: Duplicate,
    ): Boolean =
        confirmed &&
            identity != null &&
            duplicate != Duplicate.ALREADY_BUSY &&
            identity.matchesPartial(fileName)
}
