package com.offerpk.musicdownloader.download

/**
 * YouTube player clients, tried in order whenever yt-dlp talks to
 * YouTube (downloads, search, preview streams).
 *
 * Why a list, not one client: YouTube sometimes answers a client
 * with formats that have no URL at all — its SABR-only streaming
 * experiment (yt-dlp issue 12482). The attempt then fails with
 * "Requested format is not available" even though the video is fine,
 * and retrying the same link later may work (the experiment varies
 * per session). When one client fails that way, the next client is
 * tried instead of failing the download.
 *
 * Order: "android" first — Android clients do not need the JavaScript
 * runtime the web client now requires, so they dodge YouTube's
 * bot-check most often. "tv_embedded" second — it still returns
 * format URLs when android/web/ios come back empty (verified on a
 * real link with the bundled yt-dlp 2026.10.26). No extractor args
 * (null) last — yt-dlp's own default tries its full client list and
 * merges the formats.
 *
 * "android_music" is deliberately NOT here: yt-dlp no longer
 * supports that client ("Skipping unsupported client
 * \"android_music\"") and passing it only adds a warning.
 */
object YoutubeClients {
    /** null = pass no --extractor-args; yt-dlp uses its own default. */
    val ORDERED: List<String?> = listOf("android", "tv_embedded", null)

    /** The --extractor-args value for [client], or null for the default. */
    fun extractorArgs(client: String?): String? =
        client?.let { "youtube:player_client=$it" }

    /**
     * True when the error text looks like a player-client / format
     * problem that another client may fix — worth retrying with the
     * next client. Anything else (private video, age-restricted,
     * rate-limit, no internet) fails immediately, never retried.
     */
    fun isClientRelatedError(raw: String): Boolean {
        val lower = raw.lowercase()
        return listOf(
            "unsupported client",
            "missing a url",
            "sabr",
            "requested format is not available",
            "format is not available",
            "no video formats found",
            "unable to extract",
            // The app's own message when getInfo returns no usable
            // audio URL (formats came back without URLs — the SABR
            // signature above, seen from the other side).
            "no audio stream found",
        ).any { it in lower }
    }
}
