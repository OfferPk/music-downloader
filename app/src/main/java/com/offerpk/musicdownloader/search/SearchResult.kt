package com.offerpk.musicdownloader.search

/**
 * One YouTube search result. This is NOT a downloaded song — it has no
 * file and no gallery entry until the user downloads it. The thumbnail
 * is a remote URL (YouTube's image server), loaded on demand.
 */
data class SearchResult(
    /** YouTube video id (11 chars). */
    val videoId: String,
    val title: String,
    val artist: String,
    /** Seconds, or 0 when YouTube did not report one. */
    val durationSec: Long,
    /** Remote thumbnail URL, or null when there is none. */
    val thumbnailUrl: String?,
    /** View count from the search result, or null when YouTube did
     *  not report one (unknown — never 0). Used by Discover's
     *  "New & trending" to show only songs people actually watch. */
    val viewCount: Long? = null,
    /** Like count fetched after search, or null when YouTube did
     *  not report one (unknown — never guessed, never 0). */
    val likeCount: Long? = null,
    /** Upload instant (epoch millis) fetched after search, or
     *  null when YouTube did not report one. */
    val uploadDateMs: Long? = null,
    /** v4.32: YouTube's own order; -1 = unknown (legacy). */
    val originalIndex: Int = -1,
    /** v4.61 slice C: feed description, cleaned and
     *  capped on the phone (links/e-mails stripped)
     *  for local podcast topic/guest search; blank
     *  when the listing reported none. Never sent
     *  anywhere. */
    val description: String = "",
) {
    /** The video page, for downloading or resolving a preview stream. */
    val watchUrl: String
        get() = "https://www.youtube.com/watch?v=$videoId"
}
