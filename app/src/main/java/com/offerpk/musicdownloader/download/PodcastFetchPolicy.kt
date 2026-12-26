package com.offerpk.musicdownloader.download

/**
 * Subscription listing shape (v3.81). A channel /videos page is
 * newest-first, so the first N are the newest. A curated
 * playlist grows at the end, so the last N are the newest
 * additions and must be reversed back to newest-first. The
 * client-side cap also guarantees applyCheck never receives
 * more than the fetch limit, whatever yt-dlp returns.
 */
object PodcastFetchPolicy {

    fun isPlaylistUrl(url: String): Boolean {
        val lower = url.lowercase()
        if ("/playlist" in lower) return true
        // list= on a watch URL is a playlist context; a plain
        // channel/handle URL never carries it.
        return "list=" in lower &&
            ("/watch" in lower || "playlist" in lower)
    }

    fun <T> capAndOrder(
        url: String,
        results: List<T>,
        maxResults: Int,
    ): List<T> {
        val cap = maxResults.coerceAtLeast(1)
        return if (isPlaylistUrl(url)) {
            results.takeLast(cap).asReversed()
        } else {
            results.take(cap)
        }
    }
}
