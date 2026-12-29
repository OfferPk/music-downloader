package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory

/**
 * One honest queue-card label for every source (v3.41).
 *
 * Facebook cards showed the saved mode/quality but not the
 * category, while YouTube/TikTok cards showed both — so a
 * queued Facebook naat looked the same as a queued Facebook
 * song. Jobs saved before per-job snapshots existed showed
 * nothing at all, even though their owner and category are
 * known exactly. This combines the two existing snapshot
 * decoders: a valid snapshot gives its quality label, a
 * missing/corrupt/mismatched snapshot gives owner only —
 * quality is never guessed — and the job's own category
 * (null = Auto) always rides along. Unknown owners get no
 * label rather than a wrong one.
 */
object QueueCardLabel {

    enum class Kind {
        FACEBOOK_AUDIO,
        FACEBOOK_VIDEO_BEST,
        FACEBOOK_VIDEO_720,
        FACEBOOK_VIDEO_480,
        YOUTUBE_MP3_128,
        YOUTUBE_MP3_320,
        YOUTUBE_M4A_BEST,
        SHARED_MP3_128,
        SHARED_MP3_320,
        SHARED_M4A_BEST,
        TIKTOK_MP3_128,
        OWNER_ONLY,
    }

    data class Label(
        val kind: Kind,
        /** Null means Auto routing, shown as such. */
        val category: ContentCategory?,
    )

    /**
     * Category pill on a held / queue / podcast card
     * (v4.38): the pill names the card's own section so
     * Songs, Naat and Qawwali work is recognisable at a
     * glance and never mixed. Podcast is its own pill,
     * deliberately NOT a [ContentCategory] — an episode
     * is never a song section. Auto (no section chosen
     * yet) is a neutral pill; an unknown owner gets no
     * pill at all rather than a guessed section.
     */
    enum class Pill { SONGS, NAAT, QAWWALI, AUTO, PODCAST }

    /** Pill for a song-engine card; null = unknown. */
    fun pill(
        owner: String,
        category: ContentCategory?,
    ): Pill? {
        if (owner !in knownOwners) return null
        return when (category) {
            ContentCategory.SONGS -> Pill.SONGS
            ContentCategory.NAAT -> Pill.NAAT
            ContentCategory.QAWWALI -> Pill.QAWWALI
            null -> Pill.AUTO
        }
    }

    /** Pill for a podcast card: always its own. */
    fun podcastPill(): Pill = Pill.PODCAST

    private val knownOwners = setOf("youtube", "facebook", "tiktok")

    fun label(
        owner: String,
        options: String?,
        category: ContentCategory?,
    ): Label? {
        if (owner !in knownOwners) return null
        val kind = when (
            FacebookDownloadOptions.queueLabel(owner, options)
        ) {
            FacebookDownloadOptions.QueueLabel.AUDIO ->
                Kind.FACEBOOK_AUDIO
            FacebookDownloadOptions.QueueLabel.VIDEO_BEST ->
                Kind.FACEBOOK_VIDEO_BEST
            FacebookDownloadOptions.QueueLabel.VIDEO_720 ->
                Kind.FACEBOOK_VIDEO_720
            FacebookDownloadOptions.QueueLabel.VIDEO_480 ->
                Kind.FACEBOOK_VIDEO_480
            null -> when (
                QueueDownloadOptions.queueLabel(owner, options)
            ) {
                QueueDownloadOptions.QueueLabel.YOUTUBE_MP3_128 ->
                    Kind.YOUTUBE_MP3_128
                QueueDownloadOptions.QueueLabel.YOUTUBE_MP3_320 ->
                    Kind.YOUTUBE_MP3_320
                QueueDownloadOptions.QueueLabel.YOUTUBE_M4A_BEST ->
                    Kind.YOUTUBE_M4A_BEST
                QueueDownloadOptions.QueueLabel.SHARED_MP3_128 ->
                    Kind.SHARED_MP3_128
                QueueDownloadOptions.QueueLabel.SHARED_MP3_320 ->
                    Kind.SHARED_MP3_320
                QueueDownloadOptions.QueueLabel.SHARED_M4A_BEST ->
                    Kind.SHARED_M4A_BEST
                QueueDownloadOptions.QueueLabel.TIKTOK_MP3_128 ->
                    Kind.TIKTOK_MP3_128
                null -> Kind.OWNER_ONLY
            }
        }
        return Label(kind, category)
    }
}
