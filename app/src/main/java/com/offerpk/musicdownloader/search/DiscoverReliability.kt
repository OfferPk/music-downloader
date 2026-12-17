package com.offerpk.musicdownloader.search

/**
 * Pure reliability helpers for the Discover tab: cache-freshness
 * buckets, retry backoff, retryable-error classification and
 * cross-section de-duplication. Kept free of Android/coroutine
 * types so every rule is unit-testable on the JVM; the ViewModel
 * and screen only wire these into state and labels.
 */

/** How old a section's results are, for the freshness indicator. */
enum class DiscoverFreshness {
    /** Fetched (or cache-hit) within the last minute. */
    JUST_UPDATED,

    /** Minutes old — still fresh, worth showing the age. */
    MINUTES_OLD,

    /** An hour or more old — saved results, say so plainly. */
    HOURS_OLD,

    /** No fetch timestamp (never loaded / failed): show nothing. */
    UNKNOWN,
}

/** Bucket [fetchedAtMs] relative to [nowMs]. Future timestamps
 *  (clock moved backwards) count as just updated, never negative. */
internal fun discoverFreshness(fetchedAtMs: Long?, nowMs: Long): DiscoverFreshness {
    if (fetchedAtMs == null) return DiscoverFreshness.UNKNOWN
    val ageMs = (nowMs - fetchedAtMs).coerceAtLeast(0L)
    return when {
        ageMs < 60_000L -> DiscoverFreshness.JUST_UPDATED
        ageMs < 60L * 60_000L -> DiscoverFreshness.MINUTES_OLD
        else -> DiscoverFreshness.HOURS_OLD
    }
}

/** Whole minutes of age, at least 1 when shown as "Xm ago". */
internal fun discoverAgeMinutes(fetchedAtMs: Long, nowMs: Long): Long =
    ((nowMs - fetchedAtMs).coerceAtLeast(0L) / 60_000L).coerceAtLeast(1L)

/** Whole hours of age, at least 1 when shown as "Xh ago". */
internal fun discoverAgeHours(fetchedAtMs: Long, nowMs: Long): Long =
    ((nowMs - fetchedAtMs).coerceAtLeast(0L) / 3_600_000L).coerceAtLeast(1L)

/** Total attempts for one Discover search, first try included. */
internal const val DISCOVER_MAX_ATTEMPTS = 3

/**
 * Backoff before retry number [retryIndex] (1 = first retry):
 * 1s, 2s, 4s … capped at 8s. Short on purpose — Discover is a
 * foreground screen the user is looking at, so a long silent wait
 * reads as "broken"; the cap keeps a flaky network from stalling
 * the whole tab.
 */
internal fun discoverBackoffMs(retryIndex: Int): Long {
    if (retryIndex <= 0) return 0L
    val shift = (retryIndex - 1).coerceAtMost(3)
    return (1_000L shl shift).coerceAtMost(8_000L)
}

/**
 * Whether a failed search is worth an automatic retry. Network-ish
 * failures (offline, timeout, DNS, connection reset, HTTP 5xx/429)
 * often clear in a second or two; anything else (bad query, yt-dlp
 * parse failure, unknown) is not retried — the section shows its
 * failed state with a manual Retry instead of spinning.
 */
internal fun isRetryableDiscoverError(message: String?): Boolean {
    val text = message?.lowercase().orEmpty()
    if (text.isBlank()) return false
    return RETRYABLE_MARKERS.any { it in text }
}

private val RETRYABLE_MARKERS = listOf(
    "network",
    "timeout",
    "timed out",
    "unable to resolve host",
    "unknownhost",
    "no address associated",
    "connection reset",
    "connection refused",
    "connection aborted",
    "broken pipe",
    "temporarily unavailable",
    "http error 429",
    "http error 500",
    "http error 502",
    "http error 503",
    "http error 504",
    "eofexception",
    "socket",
)

/**
 * Remove duplicate suggestions across sections: the same videoId
 * suggested by two sections (e.g. "More from X" and trending) is
 * kept only in the first section that offered it, and duplicates
 * inside one section collapse too. Order is preserved; sections
 * keep their other fields untouched.
 */
internal fun dedupeDiscoverSections(
    sections: List<DiscoverSection>,
): List<DiscoverSection> {
    val seen = mutableSetOf<String>()
    return sections.map { section ->
        val unique = section.items.filter { seen.add(it.videoId) }
        if (unique.size == section.items.size) section
        else section.copy(items = unique)
    }
}
