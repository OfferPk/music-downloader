package com.offerpk.musicdownloader.download

import com.farimarwat.commons.YoutubeDLRequest

/**
 * Bounded network waits for every yt-dlp call (v3.07).
 *
 * Audit: no request anywhere set --socket-timeout, and no
 * search/info coroutine had a hard cap. A connection that
 * stalls without dropping (weak signal, captive portal, a
 * server that accepts and then goes quiet) therefore hung
 * the search spinner, the preview/podcast resolve, or the
 * single download slot effectively forever — the queue
 * behind it never moved and the only way out was killing
 * the app. yt-dlp's own retry defaults then multiplied the
 * stall.
 *
 * Two layers, deliberately different:
 *  - Socket inactivity timeout + bounded retries on the
 *    yt-dlp request itself. This bounds a STALLED transfer
 *    without punishing a slow-but-moving one: a big file on
 *    slow mobile data may take as long as it keeps flowing,
 *    and --continue resume still applies after a failure.
 *  - A hard wall-clock cap only on metadata calls (search,
 *    listing, stats, stream resolve, info fetch) where the
 *    user is staring at a spinner and the answer is small.
 *    Downloads get no total cap.
 */
object NetworkTimeouts {

    enum class Kind { METADATA, DOWNLOAD }

    /** Stable marker; friendly-error mapping keys on "timeout". */
    const val TIMEOUT_MARKER = "network-timeout"

    /** Seconds of socket inactivity before yt-dlp gives up. */
    fun socketTimeoutSec(kind: Kind): Int = when (kind) {
        Kind.METADATA -> 20
        Kind.DOWNLOAD -> 30
    }

    /** Extractor (page/API) retries inside one yt-dlp run. */
    fun extractorRetries(kind: Kind): Int = when (kind) {
        Kind.METADATA -> 1
        Kind.DOWNLOAD -> 2
    }

    /** Whole-download retries inside one yt-dlp run. */
    fun downloadRetries(kind: Kind): Int = when (kind) {
        Kind.METADATA -> 0
        Kind.DOWNLOAD -> 3
    }

    /** Per-fragment retries (DASH/HLS pieces) for downloads. */
    fun fragmentRetries(kind: Kind): Int = when (kind) {
        Kind.METADATA -> 0
        Kind.DOWNLOAD -> 5
    }

    /** The yt-dlp options for [kind], in a stable order. */
    fun options(kind: Kind): List<Pair<String, String>> {
        val out = mutableListOf(
            "--socket-timeout" to socketTimeoutSec(kind).toString(),
            "--extractor-retries" to
                extractorRetries(kind).toString(),
        )
        if (kind == Kind.DOWNLOAD) {
            out += "--retries" to downloadRetries(kind).toString()
            out += "--fragment-retries" to
                fragmentRetries(kind).toString()
        }
        return out
    }

    // Hard wall-clock caps for metadata calls (ms). Each is
    // comfortably above socket-timeout x (1 + extractor
    // retries) so a merely slow answer still lands, and far
    // below "spinner forever".
    const val SEARCH_ATTEMPT_CAP_MS: Long = 75_000L
    const val STATS_BATCH_CAP_MS: Long = 75_000L
    const val RESOLVE_CAP_MS: Long = 75_000L
    const val INFO_CAP_MS: Long = 90_000L
    const val PLAYLIST_CAP_MS: Long = 120_000L
}

/** Apply the bounded waits for [kind] to this request. */
fun YoutubeDLRequest.withNetworkTimeouts(
    kind: NetworkTimeouts.Kind,
): YoutubeDLRequest {
    NetworkTimeouts.options(kind).forEach { (name, value) ->
        addOption(name, value)
    }
    return this
}
