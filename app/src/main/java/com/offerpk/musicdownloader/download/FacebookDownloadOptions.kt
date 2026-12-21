package com.offerpk.musicdownloader.download

/**
 * Facebook audio-only + quality choice (v3.13).
 *
 * The Facebook tab used to download only the video, always
 * at the best H.264 quality — a whole mp4 when the user
 * wanted just the song (a naat or qawwali reel), and the
 * biggest file when mobile data was tight. Now the user
 * picks, and the choice is remembered:
 * - Video at Best / 720p / 480p. H.264 (avc1) mp4 is still
 *   preferred at every cap so the file plays on every
 *   phone; the cap only limits height, it never forces an
 *   unplayable codec for the sake of a number.
 * - Audio only: best audio extracted to MP3 at 128K and
 *   added to the main library in its section, like a
 *   TikTok song (v3.12). Honest quality: Facebook's audio
 *   track is about 128 kbps, so no higher number is ever
 *   claimed or upconverted to.
 *
 * Pure format/choice logic; the engine does the work.
 */
object FacebookDownloadOptions {

    enum class Mode { VIDEO, AUDIO }

    enum class VideoQuality(val maxHeight: Int?) {
        BEST(null),
        P720(720),
        P480(480),
    }

    /** Honest audio label: source quality, never upconverted. */
    const val AUDIO_QUALITY_LABEL = "128k MP3"

    /** yt-dlp --audio-quality for the extraction. */
    const val AUDIO_BITRATE = "128K"

    fun modeFromName(name: String?): Mode =
        Mode.entries.firstOrNull { it.name == name } ?: Mode.VIDEO

    fun qualityFromName(name: String?): VideoQuality =
        VideoQuality.entries.firstOrNull { it.name == name }
            ?: VideoQuality.BEST

    /**
     * The choice made when ONE job was submitted (v3.38).
     * Before this, beginDownload read the remembered global
     * choice at start time, so changing Video/Audio or the
     * quality while a job sat queued, gate-held, failed or
     * saved for restore silently changed that job too. The
     * snapshot rides with the job (queue, held store, failed
     * history, pending mirror) and never changes the
     * remembered tab choice.
     */
    data class Snapshot(val mode: Mode, val quality: VideoQuality) {
        fun encode(): String = "${mode.name}:${quality.name}"
    }

    fun snapshot(mode: Mode, quality: VideoQuality): Snapshot =
        Snapshot(mode, quality)

    /** Queue-card label for one job's snapshot (v3.39). */
    enum class QueueLabel {
        AUDIO, VIDEO_BEST, VIDEO_720, VIDEO_480,
    }

    /**
     * Label shown on the queue card so the saved choice is
     * visible, not just stored. Only a Facebook job with a
     * valid snapshot gets a label; anything else is null —
     * the card never guesses a mode or quality.
     */
    fun queueLabel(owner: String, options: String?): QueueLabel? {
        if (owner != "facebook") return null
        val snap = decodeSnapshot(options) ?: return null
        return when (snap.mode) {
            Mode.AUDIO -> QueueLabel.AUDIO
            Mode.VIDEO -> when (snap.quality) {
                VideoQuality.BEST -> QueueLabel.VIDEO_BEST
                VideoQuality.P720 -> QueueLabel.VIDEO_720
                VideoQuality.P480 -> QueueLabel.VIDEO_480
            }
        }
    }

    /** Strict decode: anything malformed is null, never a guess. */
    fun decodeSnapshot(encoded: String?): Snapshot? {
        val parts = encoded?.split(":") ?: return null
        if (parts.size != 2) return null
        val mode = Mode.entries.firstOrNull { it.name == parts[0] }
            ?: return null
        val quality = VideoQuality.entries
            .firstOrNull { it.name == parts[1] } ?: return null
        return Snapshot(mode, quality)
    }

    /**
     * Merged format: H.264 video + AAC audio into one mp4,
     * height-capped when the user picked 720p/480p. Best
     * single-file H.264 mp4 next, then any mp4, then best —
     * the cap is honoured by every fallback except the very
     * last, which exists so a video with only one tall
     * format still downloads instead of failing outright.
     */
    fun mergedFormat(quality: VideoQuality): String {
        val cap = quality.maxHeight
            ?.let { "[height<=$it]" } ?: ""
        return "bv*[vcodec^=avc1]$cap[ext=mp4]+ba[ext=m4a]/" +
            "b[vcodec^=avc1]$cap[ext=mp4]/" +
            "b$cap[ext=mp4]/best$cap/best"
    }

    /** Single-file format for the merge-failure retry. */
    fun progressiveFormat(quality: VideoQuality): String {
        val cap = quality.maxHeight
            ?.let { "[height<=$it]" } ?: ""
        return "b[vcodec^=avc1]$cap[ext=mp4]/b$cap[ext=mp4]/" +
            "best$cap/best"
    }

    /** Audio-only format: best audio, no video downloaded. */
    const val AUDIO_FORMAT = "bestaudio/best"

    /**
     * Library identity for a Facebook audio song. Facebook
     * and TikTok ids are both long digit runs, so the row
     * id is namespaced — a Facebook song can never merge
     * into, or be mistaken for, a TikTok or YouTube row
     * that happens to share the digits.
     */
    fun libraryVideoId(facebookId: String): String =
        "fb-$facebookId"
}
