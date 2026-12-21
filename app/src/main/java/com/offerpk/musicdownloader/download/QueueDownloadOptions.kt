package com.offerpk.musicdownloader.download

/**
 * Per-job quality snapshot for YouTube/shared-audio and TikTok
 * queue jobs (v3.40).
 *
 * YouTube quality used to be read from the global setting when
 * the download finally started, so changing MP3 128k/320k/M4A
 * while a job sat queued, gate-held, failed or saved for restore
 * silently changed that job too — the same fault Facebook mode/
 * quality had before v3.38. The snapshot is taken at submit
 * time, rides with the job through queue/held/failed/pending
 * storage (the existing opaque options field), and is what the
 * engine actually downloads with. TikTok audio is fixed at
 * MP3 128K by its engine; its snapshot records exactly that,
 * never a higher number.
 *
 * Pure logic only; engines do the work.
 */
object QueueDownloadOptions {

    enum class Quality(
        val settingValue: String,
        val audioFormat: String,
        val bitrate: String,
        val libraryLabel: String,
    ) {
        MP3_128("mp3_128", "mp3", "128K", "128k MP3"),
        MP3_320("mp3_320", "mp3", "320K", "320k MP3"),
        M4A_BEST("m4a_best", "m4a", "0", "M4A"),
    }

    enum class Source(val prefix: String) {
        YOUTUBE("yt"),
        SHARED("shared"),
        TIKTOK("tt"),
    }

    data class Snapshot(val source: Source, val quality: Quality) {
        fun encode(): String = "${source.prefix}:${quality.settingValue}"
    }

    /** Snapshot for a new YouTube/shared job from the setting. */
    fun snapshot(source: Source, settingValue: String?): Snapshot =
        Snapshot(
            source,
            Quality.entries.firstOrNull {
                it.settingValue == settingValue
            } ?: Quality.MP3_320,
        )

    /** TikTok's engine always extracts MP3 at 128K. */
    fun tiktokSnapshot(): Snapshot =
        Snapshot(Source.TIKTOK, Quality.MP3_128)

    /** Strict decode: anything malformed is null, never a guess. */
    fun decodeSnapshot(encoded: String?): Snapshot? {
        val parts = encoded?.split(":") ?: return null
        if (parts.size != 2) return null
        val source = Source.entries.firstOrNull {
            it.prefix == parts[0]
        } ?: return null
        val quality = Quality.entries.firstOrNull {
            it.settingValue == parts[1]
        } ?: return null
        // A TikTok snapshot claiming anything but its fixed
        // 128K extraction is corrupt, not a choice to honour.
        if (source == Source.TIKTOK &&
            quality != Quality.MP3_128
        ) return null
        return Snapshot(source, quality)
    }

    /** Queue-card label for one job's own snapshot (v3.40). */
    enum class QueueLabel {
        YOUTUBE_MP3_128, YOUTUBE_MP3_320, YOUTUBE_M4A_BEST,
        SHARED_MP3_128, SHARED_MP3_320, SHARED_M4A_BEST,
        TIKTOK_MP3_128,
    }

    /**
     * Only a job whose owner matches its snapshot source gets a
     * label; a missing/corrupt/mismatched snapshot is null —
     * the card never guesses a quality. Old jobs saved before
     * v3.40 have no snapshot and honestly show no label until
     * retried, when a fresh snapshot is taken.
     */
    fun queueLabel(owner: String, options: String?): QueueLabel? {
        val snap = decodeSnapshot(options) ?: return null
        return when (snap.source) {
            Source.YOUTUBE -> {
                if (owner != "youtube") return null
                when (snap.quality) {
                    Quality.MP3_128 -> QueueLabel.YOUTUBE_MP3_128
                    Quality.MP3_320 -> QueueLabel.YOUTUBE_MP3_320
                    Quality.M4A_BEST -> QueueLabel.YOUTUBE_M4A_BEST
                }
            }
            Source.SHARED -> {
                if (owner != "youtube") return null
                when (snap.quality) {
                    Quality.MP3_128 -> QueueLabel.SHARED_MP3_128
                    Quality.MP3_320 -> QueueLabel.SHARED_MP3_320
                    Quality.M4A_BEST -> QueueLabel.SHARED_M4A_BEST
                }
            }
            Source.TIKTOK -> {
                if (owner != "tiktok") return null
                QueueLabel.TIKTOK_MP3_128
            }
        }
    }
}
