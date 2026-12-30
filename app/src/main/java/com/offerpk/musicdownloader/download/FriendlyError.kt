package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.diagnostics.SecretScrub

/**
 * Shared friendly-error mapping for the Facebook and TikTok engines:
 * one short line in the user's own words. The raw yt-dlp log rides in
 * Error.details, behind a "Details" toggle — never as the main message.
 * Platform wording stays at the call site; only the matching logic is
 * shared. [privateNeedle] differs per platform ("private video" on
 * Facebook, "video is private" on TikTok).
 */
/** Login-wall words strong enough to name login (v3.91). */
private val LOGIN_NEEDLES = listOf(
    "login required", "log in to", "sign in to",
    "please log in", "please sign in",
    "use --cookies", "cookies-from-browser",
    "only available for registered users",
    "only available to registered users",
    "this content is only available",
    "private account", "this video is private",
)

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
    savePathMessage: String = fallbackMessage,
    engineBrokenMessage: String = fallbackMessage,
): String {
    val lower = raw.lowercase()
    return when {
        // A truly full disk is not a connection problem and
        // not a login problem (v3.21): name it first. Only
        // the strong needles earn that message (v3.47):
        // "permission denied" from ffmpeg on a fresh install
        // used to read as "storage full" with gigabytes free.
        isStrongStorageFailure(lower) -> storageMessage
        isWeakSaveFailure(lower) &&
            ("ffmpeg" in lower || "postprocessing" in lower) ->
            unableToDownloadMessage
        // v3.50: weak save words are NOT a full disk. This
        // shared Facebook/TikTok path still mapped them to
        // the storage-full message after v3.47 fixed the
        // YouTube path — the same false error Chief kept
        // seeing with gigabytes free.
        isWeakSaveFailure(lower) -> savePathMessage
        // The engine bundle itself is broken/missing
        // (v3.36): not the song, not the network.
        EngineInitPolicy.isEngineBrokenError(raw) ->
            engineBrokenMessage
        // Anchored needles (v3.91): bare login/cookies/
        // 429/not-found substrings blamed the wrong
        // cause — a cookies warning beside a network
        // fail, byte counts containing 429, a thumbnail
        // "not found". Same truth as the YouTube path.
        LOGIN_NEEDLES.any { it in lower } ||
            privateNeedle in lower ->
            loginMessage
        "unsupported url" in lower ->
            unsupportedUrlMessage
        "video unavailable" in lower ||
            "this video is unavailable" in lower ||
            "content isn't available" in lower ||
            "content is not available" in lower ->
            unavailableMessage
        HTTP_429.containsMatchIn(raw) ||
            "too many requests" in lower ->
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
    SAVE_PATH,
    ENGINE_BROKEN,
    NETWORK,
    GENERIC,
}

/** Anchored HTTP status shapes (v3.47), never bare digits. */
private val HTTP_403 = Regex(
    "(?i)http(?: error)?[ :]+403\\b|\\b403 forbidden\\b|" +
        "status(?: code)?[ :]+403\\b",
)
private val HTTP_429 = Regex(
    "(?i)http(?: error)?[ :]+429\\b|\\b429 too many\\b|" +
        "status(?: code)?[ :]+429\\b",
)

/**
 * True when yt-dlp's words say the disk stopped the
 * download: full, read-only, permission, already-exists.
 * Babar's report (twice): preview played, net was fine,
 * yet the error said "could not finish" — these words were
 * falling through to GENERIC, and every player client was
 * retried against the same full disk.
 */
internal fun isStorageFailure(lowerRaw: String): Boolean =
    isStrongStorageFailure(lowerRaw) ||
        isWeakSaveFailure(lowerRaw)

/**
 * ENOSPC wording only (v3.53 hotfix): these alone may say
 * "storage is full", together with a measured available
 * space below 50 MB at preflight. "Disk full" style
 * guesses and read-only wording used to earn the
 * storage-full message on a phone with gigabytes free.
 */
internal fun isStrongStorageFailure(lowerRaw: String): Boolean =
    listOf(
        "no space left", "errno 28", "enospc",
    ).any { it in lowerRaw }

/**
 * Save-path words (v3.47): permission/exists/write failures.
 * On a fresh install these come from ffmpeg exec permission
 * or an unwritable app folder while gigabytes are free, so
 * they must never be reported as a full disk.
 */
internal fun isWeakSaveFailure(lowerRaw: String): Boolean =
    listOf(
        "permission denied", "errno 13", "eacces",
        "unable to write", "cannot write", "could not write",
        "file exists", "errno 17", "eexist",
        // Not ENOSPC (v3.53): a read-only or generally
        // refused save is a save-path failure with its
        // real cause shown, never "storage is full".
        "read-only file system", "errno 30", "erofs",
        "disk full", "not enough space",
        "insufficient storage",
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
            // Narrowed (v3.47): yt-dlp warnings that merely
            // mention cookies used to read as a login wall.
            "use --cookies" in lower ||
            "pass --cookies" in lower ||
            "cookies-from-browser" in lower ||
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
        // Anchored (v3.47): a bare "429"/"403" substring also
        // matches byte counts and ids in unrelated errors and
        // used to reroute postprocessing failures into the
        // client loop.
        HTTP_429.containsMatchIn(raw) ||
            "too many requests" in lower ->
            DownloadErrorKind.RATE_LIMITED
        "not a bot" in lower ||
            ("sign in" in lower && "confirm" in lower) ->
            DownloadErrorKind.BOT_CHECK
        HTTP_403.containsMatchIn(raw) ||
            "forbidden" in lower ||
            // v3.54: signature/nsig/PO-token refusal is a
            // client refusal, never a broken engine —
            // "extraction failed" in its wording used to
            // classify ENGINE_BROKEN and stop the chain.
            "signature" in lower || "nsig" in lower ||
            "po token" in lower ||
            "proof of origin" in lower ->
            DownloadErrorKind.FORBIDDEN
        "requested format is not available" in lower ||
            "no video formats found" in lower ||
            "format is not available" in lower ||
            "sabr" in lower ->
            DownloadErrorKind.FORMAT_UNAVAILABLE
        // Truly full/read-only disk first (v3.47): strong
        // needles only, so conversion dying on a full disk
        // still names storage, never the connection.
        isStrongStorageFailure(lower) ->
            DownloadErrorKind.STORAGE
        // v4.53 Core 3: a proven-impossible storage
        // estimate is a storage failure — every
        // client writes to the same disk, so the
        // client loop and plain/native fallbacks
        // must not retry it.
        SaveFolderPolicy.ESTIMATE_MARKER in lower ->
            DownloadErrorKind.STORAGE
        // Engine-broken next: a broken bundle's wording
        // re-initialises the engine, the one recovery that
        // can fix it.
        EngineInitPolicy.isEngineBrokenError(raw) ->
            DownloadErrorKind.ENGINE_BROKEN
        // Postprocessing BEFORE the weak save needles
        // (v3.47, Chief's fresh install): ffmpeg refused
        // with "permission denied" while gigabytes were
        // free, and the old order called that a full disk
        // and stopped — plain/native fallbacks, which save
        // the song without ffmpeg, never ran.
        "postprocessing" in lower || "ffmpeg" in lower ||
            "conversion failed" in lower ||
            "atomicparsley" in lower || "mutagen" in lower ->
            DownloadErrorKind.POSTPROCESSING
        // Weak save-path words with no conversion context:
        // the folder could not be written. That is not a
        // full disk and must not say so.
        isWeakSaveFailure(lower) ->
            DownloadErrorKind.SAVE_PATH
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
        // Postprocessing (v3.47): every player client runs
        // the same ffmpeg, so the client loop cannot fix a
        // conversion failure — it only re-downloads the
        // song per client. The plain/native fallbacks are
        // the recovery; see shouldTryPlainFallback.
        DownloadErrorKind.POSTPROCESSING -> false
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
        // Same save folder on every client/fallback.
        DownloadErrorKind.SAVE_PATH,
        // Every client runs the same broken engine (v3.36);
        // re-initialising it is the fix, not another client.
        DownloadErrorKind.ENGINE_BROKEN,
        -> false
        else -> raw.isNotBlank()
    }

/**
 * True when the plain (no thumbnail/embed) and native (no
 * conversion) last resorts may still land the song (v3.47).
 * Wider than [shouldRetryDownload]: a postprocessing failure
 * must skip the client loop yet still reach those fallbacks,
 * because dropping conversion is exactly its fix.
 */
/**
 * True when a save failure earns one rescue try in the
 * other app folder (v3.50). Before, STORAGE/SAVE_PATH
 * stopped the client loop at once and no other folder
 * was ever tried, so one unwritable/full chosen folder
 * failed every song forever. One rescue only: a second
 * failure is reported with its real cause.
 */
internal fun shouldRescueSaveFolder(
    kind: DownloadErrorKind,
    rescueTried: Boolean,
    hasRescueDir: Boolean,
): Boolean =
    !rescueTried && hasRescueDir &&
        (kind == DownloadErrorKind.STORAGE ||
            kind == DownloadErrorKind.SAVE_PATH)

internal fun shouldTryPlainFallback(raw: String): Boolean =
    when (classifyDownloadError(raw)) {
        DownloadErrorKind.POSTPROCESSING -> raw.isNotBlank()
        else -> shouldRetryDownload(raw)
    }

/**
 * The part of a raw yt-dlp log worth showing in Details
 * (v3.47). The old code kept the FIRST 1000 characters:
 * SABR/JS-runtime warnings come first and the real ERROR
 * line comes last, so the cause was cut off every time and
 * the same fault kept being reported without evidence.
 * Keep every ERROR line plus the tail, capped.
 */
internal fun summariseErrorDetails(
    raw: String,
    maxChars: Int = 1000,
): String {
    val clean = raw.trim()
    if (clean.length <= maxChars) return clean
    val errorLines = clean.lines()
        .filter { it.contains("ERROR", ignoreCase = true) }
        .joinToString("\n")
    val tail = clean.takeLast(maxChars)
    val combined = if (errorLines.isBlank() ||
        tail.contains(errorLines)
    ) {
        tail
    } else {
        errorLines + "\n" + tail
    }
    return if (combined.length <= maxChars) {
        combined
    } else {
        val head = errorLines.take(maxChars)
        if (head.length >= maxChars) {
            head
        } else {
            head + "\n" +
                tail.takeLast(maxChars - head.length - 1)
        }
    }
}

/**
 * Shared Details builder for all three engines (R1, v3.52):
 * header first (extractor version + client, where there is
 * one), then the save evidence line, then the ERROR lines +
 * tail of the raw log. SecretScrub runs INSIDE the builder
 * so no engine can forget it — cookie material never
 * reaches the Details view, and a long Facebook/TikTok log
 * can no longer cut the real ERROR line off the end (the
 * v3.47 regression, now pinned on all three engines).
 */
internal fun buildErrorDetails(
    header: String?,
    evidence: String,
    raw: String?,
    maxChars: Int = 1000,
): String {
    val head = listOfNotNull(
        header?.takeIf { it.isNotBlank() },
        evidence.takeIf { it.isNotBlank() },
    ).joinToString("\n").let { SecretScrub.scrub(it) }
    val body = raw
        ?.let { SecretScrub.scrub(it) }
        ?.let { summariseErrorDetails(it, maxChars) }
        ?.takeIf { it.isNotBlank() }
    return when {
        body == null -> head
        head.isBlank() -> body
        else -> "$head\n$body"
    }
}
