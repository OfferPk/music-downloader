package com.offerpk.musicdownloader.download

/**
 * Anti-block retry policy for YouTube / TikTok / Facebook
 * (v3.31, Gemini playbook P4).
 *
 * Before this, each engine improvised: YouTube retried the
 * next player client instantly (hammering a bot-check makes
 * it worse), TikTok and Facebook made exactly one attempt
 * (one transient 403/429/network blip failed the whole
 * download), a stale yt-dlp was never refreshed in response
 * to a block, and a login/age wall had no way forward at
 * all because there was no cookie import.
 *
 * This object is the one shared brain, pure and unit-tested:
 * given the classified failure it decides whether another
 * attempt can help, how long to wait first (bounded
 * exponential backoff, honouring a server Retry-After when
 * yt-dlp surfaces one), whether refreshing yt-dlp first is
 * worthwhile, and whether imported cookies could change
 * the answer. It never decides to retry a cause that fails
 * the same way everywhere (private/removed/storage), and
 * delays are capped so a queue slot is never held hostage.
 */
internal object AntiBlockPolicy {

    /** Extra attempts after the first, per failure kind. */
    fun maxRetries(kind: DownloadErrorKind): Int = when (kind) {
        // A different client / a short pause often clears
        // these; three tries total is the proven shape.
        DownloadErrorKind.BOT_CHECK,
        DownloadErrorKind.FORBIDDEN,
        DownloadErrorKind.FORMAT_UNAVAILABLE,
        DownloadErrorKind.GENERIC,
        -> 2
        // Rate limit: one delayed retry only. Retrying a
        // 429 in a loop extends the limit.
        DownloadErrorKind.RATE_LIMITED -> 1
        // Transient connection drop: one retry after a
        // pause (TikTok/Facebook had none at all).
        DownloadErrorKind.NETWORK -> 2
        // Same answer every time without cookies or a
        // different video; never burn data retrying.
        DownloadErrorKind.AGE_RESTRICTED,
        DownloadErrorKind.LOGIN_REQUIRED,
        DownloadErrorKind.PLAYLIST_PRIVATE,
        DownloadErrorKind.PRIVATE_VIDEO,
        DownloadErrorKind.VIDEO_UNAVAILABLE,
        DownloadErrorKind.POSTPROCESSING,
        DownloadErrorKind.STORAGE,
        DownloadErrorKind.SAVE_PATH,
        // A broken engine bundle fails identically on
        // every attempt (v3.36); re-init is the fix.
        DownloadErrorKind.ENGINE_BROKEN,
        -> 0
    }

    /** First wait before retry [attempt] (1-based retry no). */
    fun baseDelayMs(kind: DownloadErrorKind, attempt: Int): Long {
        val step = attempt.coerceIn(1, 4)
        val base = when (kind) {
            DownloadErrorKind.RATE_LIMITED -> 20_000L
            DownloadErrorKind.BOT_CHECK,
            DownloadErrorKind.FORBIDDEN,
            -> 2_000L
            DownloadErrorKind.NETWORK -> 3_000L
            else -> 1_500L
        }
        // Exponential: 1x, 2x, 4x, 8x the base, hard cap.
        return (base shl (step - 1)).coerceAtMost(MAX_DELAY_MS)
    }

    const val MAX_DELAY_MS: Long = 45_000L

    /**
     * Delay before retry [attempt], or null when no retry
     * is allowed. [retryAfterSec] (from the server, when
     * yt-dlp prints it) wins over the computed backoff.
     * v4.14: a server wait longer than the in-process cap
     * is never capped into an early retry (that deepens
     * the block); the download fails honestly with its
     * real rate-limit message instead.
     */
    fun retryDelayMs(
        kind: DownloadErrorKind,
        attempt: Int,
        retryAfterSec: Long? = null,
        jitterFraction: Double = 0.0,
    ): Long? {
        if (attempt < 1 || attempt > maxRetries(kind)) return null
        val serverSec = retryAfterSec?.takeIf { it > 0L }
        if (serverSec != null) {
            return if (serverSec * 1000L > MAX_DELAY_MS) {
                null
            } else {
                serverSec * 1000L
            }
        }
        val base = baseDelayMs(kind, attempt)
        val extra = (base * jitterFraction.coerceIn(0.0, 0.25))
            .toLong()
        return (base + extra).coerceAtMost(MAX_DELAY_MS)
    }

    /** Queue auto-retry delay with bounded jitter (v4.03). */
    fun queueRetryDelayMs(count: Int, jitterFraction: Double): Long {
        val base = count.coerceIn(1, 3) * 5_000L
        return base + (base * jitterFraction.coerceIn(0.0, 0.25))
            .toLong()
    }

    /**
     * Seconds from a Retry-After hint in yt-dlp output
     * ("Retry-After: 42", "retry after 42 seconds"), or
     * null. Only sane values count; absurd ones are
     * ignored rather than trusted.
     */
    fun parseRetryAfterSec(raw: String): Long? {
        val match = RETRY_AFTER.find(raw) ?: return null
        val seconds = match.groupValues[1].toLongOrNull()
            ?: return null
        return seconds.takeIf { it in 1..86_400L }
    }

    private val RETRY_AFTER = Regex(
        """(?i)retry[- ]after[:\s]+(\d{1,6})""",
    )

    /**
     * True when refreshing yt-dlp before one last attempt
     * is worthwhile: the block smells like a player/
     * extractor change (bot-check, 403, formats gone) AND
     * the last successful update is not recent. A fresh
     * yt-dlp that still gets blocked is blocked for
     * another reason (cookies/rate), and updating again
     * only wastes data.
     */
    fun shouldUpdateYtdlpFirst(
        kind: DownloadErrorKind,
        nowMs: Long,
        lastSuccessMs: Long,
    ): Boolean {
        val blockKind = kind == DownloadErrorKind.BOT_CHECK ||
            kind == DownloadErrorKind.FORBIDDEN ||
            kind == DownloadErrorKind.FORMAT_UNAVAILABLE
        if (!blockKind) return false
        if (lastSuccessMs <= 0L) return true
        // Clock moved backwards: treat as stale, not fresh.
        if (nowMs < lastSuccessMs) return true
        return nowMs - lastSuccessMs >= UPDATE_FRESH_MS
    }

    /** A yt-dlp updated within this window counts as fresh. */
    const val UPDATE_FRESH_MS: Long = 6L * 60L * 60L * 1000L

    /**
     * True when imported cookies could plausibly change
     * this failure — the UI then points at the optional
     * cookie import instead of a dead-end error. Only
     * when the user has none for that platform yet: with
     * cookies already in play, the hint would be noise
     * (they may simply be expired, which the import
     * screen's expiry line already shows).
     */
    fun cookieHintApplies(
        kind: DownloadErrorKind,
        hasCookiesForPlatform: Boolean,
    ): Boolean {
        if (hasCookiesForPlatform) return false
        return when (kind) {
            DownloadErrorKind.LOGIN_REQUIRED,
            DownloadErrorKind.AGE_RESTRICTED,
            DownloadErrorKind.BOT_CHECK,
            DownloadErrorKind.PRIVATE_VIDEO,
            DownloadErrorKind.PLAYLIST_PRIVATE,
            -> true
            else -> false
        }
    }

    /**
     * Search/preview: is trying the next YouTube player
     * client worthwhile? The old rule only retried
     * format-shaped errors, so a bot-check on the first
     * client killed search outright even though another
     * client (or the imported cookies) might answer.
     */
    fun shouldTryNextClient(raw: String): Boolean {
        if (raw.isBlank()) return false
        if (YoutubeClients.isClientRelatedError(raw)) return true
        return when (classifyDownloadError(raw)) {
            DownloadErrorKind.BOT_CHECK,
            DownloadErrorKind.FORBIDDEN,
            DownloadErrorKind.FORMAT_UNAVAILABLE,
            DownloadErrorKind.GENERIC,
            -> true
            else -> false
        }
    }
}
