package com.offerpk.musicdownloader.data

/**
 * Notification tap destinations (v4.45): every notification
 * lands on the screen it is about, instead of dumping the
 * user on whatever tab was last open. Navigation only —
 * a destination never starts playback or a download, and
 * an unknown/absent value is a plain generic open.
 *
 * Each destination owns a distinct PendingIntent request
 * code: PendingIntent identity ignores extras, so sharing
 * one code would let the newest notification overwrite
 * another lane's destination.
 */
const val EXTRA_OPEN_DESTINATION =
    "com.offerpk.musicdownloader.extra.OPEN_DESTINATION"

enum class NotificationDestination(val requestCode: Int) {
    DOWNLOADS_QUEUE(44501),
    PODCAST_TAB(44502),
    UPDATE_SETTINGS(44503),
    LIBRARY_GOALS(44504),
    BACKUP_SETTINGS(44505),
}

object NotificationDestinationPolicy {

    /** Exact name only; anything else is a generic open. */
    fun parse(raw: String?): NotificationDestination? =
        NotificationDestination.entries.firstOrNull {
            it.name == raw?.trim()
        }

    /**
     * Which lane a shared download-service notification
     * belongs to (v4.45): a lone updater lane opens update
     * settings, a lone podcast lane opens the Podcast tab,
     * and anything involving the song queue (alone or
     * mixed) opens the downloads queue where every lane's
     * cards live. No lane at all is a generic open.
     */
    fun forDownloadLanes(
        songsPresent: Boolean,
        podcastPresent: Boolean,
        updaterPresent: Boolean,
    ): NotificationDestination? = when {
        songsPresent ->
            NotificationDestination.DOWNLOADS_QUEUE
        podcastPresent && updaterPresent ->
            NotificationDestination.DOWNLOADS_QUEUE
        podcastPresent ->
            NotificationDestination.PODCAST_TAB
        updaterPresent ->
            NotificationDestination.UPDATE_SETTINGS
        else -> null
    }
}
