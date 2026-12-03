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
) {
    /** The video page, for downloading or resolving a preview stream. */
    val watchUrl: String
        get() = "https://www.youtube.com/watch?v=$videoId"
}
