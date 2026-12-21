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
    blankMessage: String,
    fallbackMessage: String,
    storageMessage: String = fallbackMessage,
    engineBrokenMessage: String = fallbackMessage,
): String {
    val lower = raw.lowercase()
    return when {
        // A full/unwritable disk is not a connection problem
        // and not a login problem (v3.21): name it first.
        isStorageFailure(lower) -> storageMessage
        // The engine bundle itself is broken/missing
        // (v3.36): not the song, not the network.
        EngineInitPolicy.isEngineBrokenError(raw) ->
            engineBrokenMessage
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
        raw.isBlank() -> blankMessage
        else -> fallbackMessage
    }
}

/**
 * What actually stopped a YouTube download (v2.91), read from
 * yt-dlp's own words. Babar's phone report: preview played and
 * the net was fine, yet the error blamed the connection — the
 * old mapping had one generic "check your connection" line for
 * everything it did not recognise. Now each real cause gets
 * its own plain message, and only a genuine network failure
 * mentions the connection.
 */
internal enum class DownloadErrorKind {
    AGE_RESTRICTED,
    LOGIN_REQUIRED,
    PLAYLIST_PRIVATE,
    PRIVATE_VIDEO,
    VIDEO_UNAVAILABLE,
    RATE_LIMITED,
    BOT_CHECK,
    FORBIDDEN,
    FORMAT_UNAVAILABLE,
    POSTPROCESSING,
    STORAGE,
    ENGINE_BROKEN,
    NETWORK,
    GENERIC,
}

/**
 * True when yt-dlp's words say the disk stopped the
 * download: full, read-only, permission, already-exists.
 * Babar's report (twice): preview played, net was fine,
 * yet the error said "could not finish" — these words were
 * falling through to GENERIC, and every player client was
 * retried against the same full disk.
 */
internal fun isStorageFailure(lowerRaw: String): Boolean =
    listOf(
        "no space left", "errno 28", "enospc", "disk full",
        "not enough space", "insufficient storage",
        "read-only file system", "errno 30", "erofs",
        "permission denied", "errno 13", "eacces",
        "unable to write", "cannot write", "could not write",
        "file exists", "errno 17", "eexist",
    ).any { it in lowerRaw }

internal fun classifyDownloadError(raw: String): DownloadErrorKind {
    val lower = raw.lowercase()
    return when {
        "age" in lower &&
            ("confirm" in lower || "sign in" in lower) ->
            DownloadErrorKind.AGE_RESTRICTED
        // A login wall (v3.31): private/friends-only content
        // or a platform demanding an account. Imported
        // cookies are the way through; retrying bare fails
        // the same way. Checked before BOT_CHECK's broader
        // "sign in" so the message names the real fix.
        "login required" in lower ||
            "log in to" in lower ||
            "sign in to view" in lower ||
            "sign in to confirm your age" in lower ||
            "--cookies" in lower ||
            "cookies from your browser" in lower ->
            DownloadErrorKind.LOGIN_REQUIRED
        "playlist does not exist" in lower ||
            ("playlist" in lower && "private" in lower) ->
            DownloadErrorKind.PLAYLIST_PRIVATE
        "private video" in lower ->
            DownloadErrorKind.PRIVATE_VIDEO
        "video unavailable" in lower ||
            "this video is not available" in lower ||
            "removed by the uploader" in lower ->
            DownloadErrorKind.VIDEO_UNAVAILABLE
        "429" in raw || "too many requests" in lower ->
            DownloadErrorKind.RATE_LIMITED
        "not a bot" in lower ||
            ("sign in" in lower && "confirm" in lower) ->
            DownloadErrorKind.BOT_CHECK
        "403" in raw || "forbidden" in lower ->
            DownloadErrorKind.FORBIDDEN
        "requested format is not available" in lower ||
            "no video formats found" in lower ||
            "format is not available" in lower ||
            "sabr" in lower ->
            DownloadErrorKind.FORMAT_UNAVAILABLE
        // Before POSTPROCESSING and NETWORK: a full disk
        // during conversion is storage, never a connection
        // drop and never a reason to retry conversion.
        isStorageFailure(lower) ->
            DownloadErrorKind.STORAGE
        // Before POSTPROCESSING/NETWORK (v3.36): a broken
        // engine bundle mentions ffmpeg/python and used to
        // be retried through every client and fallback,
        // failing identically each time.
        EngineInitPolicy.isEngineBrokenError(raw) ->
            DownloadErrorKind.ENGINE_BROKEN
        "postprocessing" in lower || "ffmpeg" in lower ||
            "conversion failed" in lower ||
            "atomicparsley" in lower || "mutagen" in lower ->
            DownloadErrorKind.POSTPROCESSING
        // Only these words are a real connection problem.
        "timed out" in lower || "timeout" in lower ||
            "connection" in lower || "network" in lower ||
            "name resolution" in lower ||
            "temporary failure" in lower ||
            "unable to download webpage" in lower ||
            "eof occurred" in lower || "ssl" in lower ->
            DownloadErrorKind.NETWORK
        else -> DownloadErrorKind.GENERIC
    }
}

/**
 * True when trying the next YouTube player client (or the
 * plain no-embed attempt) could still succeed. A private,
 * removed or age-restricted video and a rate limit fail the
 * same way on every client, and a dead connection is not a
 * client problem — those stop at once with their real reason.
 */
internal fun shouldRetryDownload(raw: String): Boolean =
    when (classifyDownloadError(raw)) {
        DownloadErrorKind.AGE_RESTRICTED,
        DownloadErrorKind.LOGIN_REQUIRED,
        DownloadErrorKind.PLAYLIST_PRIVATE,
        DownloadErrorKind.PRIVATE_VIDEO,
        DownloadErrorKind.VIDEO_UNAVAILABLE,
        DownloadErrorKind.RATE_LIMITED,
        DownloadErrorKind.NETWORK,
        // Every client writes to the same disk: retrying
        // them against a full disk only wastes data.
        DownloadErrorKind.STORAGE,
        // Every client runs the same broken engine (v3.36);
        // re-initialising it is the fix, not another client.
        DownloadErrorKind.ENGINE_BROKEN,
        -> false
        else -> raw.isNotBlank()
    }
