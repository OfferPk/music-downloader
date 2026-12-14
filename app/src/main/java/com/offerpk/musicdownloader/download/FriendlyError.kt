package com.offerpk.musicdownloader.download

/**
 * Shared friendly-error mapping for the Facebook and TikTok engines:
 * one short line in the user's own words. The raw yt-dlp log rides in
 * Error.details, behind a "Details" toggle — never as the main message.
 * Platform wording stays at the call site; only the matching logic is
 * shared. [privateNeedle] differs per platform ("private video" on
 * Facebook, plain "private" on TikTok).
 */
internal fun friendlyDownloadErrorMessage(
    raw: String,
    privateNeedle: String,
    loginMessage: String,
    unsupportedUrlMessage: String,
    unavailableMessage: String,
    rateLimitMessage: String,
    unableToDownloadMessage: String,
): String {
    val lower = raw.lowercase()
    return when {
        "login" in lower || "cookies" in lower || "log in" in lower ||
            "sign in" in lower || privateNeedle in lower ||
            "only available" in lower ->
            loginMessage
        "unsupported url" in lower ->
            unsupportedUrlMessage
        "video unavailable" in lower || "not found" in lower ->
            unavailableMessage
        "429" in raw ->
            rateLimitMessage
        "unable to download" in lower ->
            unableToDownloadMessage
        raw.isBlank() ->
            "Download failed. Check your connection and try again."
        else -> "Download nahi ho saka — dobara try karein"
    }
}
