package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory

/** Where a pasted batch link belongs — decides which engine queues it. */
enum class BatchPlatform {
    YOUTUBE, FACEBOOK, TIKTOK, INSTAGRAM, WEB, UNKNOWN,
}

/** What the intake decided about one pasted link. Only READY is queued. */
enum class BatchLinkStatus {
    READY, DUPLICATE, UNSUPPORTED, PRIVATE_LOOKING,
}

/** Why a link was not queued, so the preview can say it plainly. */
enum class BatchLinkReason {
    NONE,
    DUPLICATE,
    UNSUPPORTED_HOST,
    NOT_A_VIDEO_LINK,
    PRIVATE_PLAYLIST,
    PRIVATE_OR_LOGIN_LINK,
    CREDENTIALS_IN_LINK,
    LOCAL_OR_PRIVATE_HOST,
    MALFORMED,
}

/**
 * One link found in pasted text. [normalizedUrl] is the clean,
 * tracking-free form that would be queued (null when nothing may be
 * queued); [raw] is kept only for the preview and is never opened.
 * [category] is the batch-wide choice the user picked (null = Auto,
 * classify from [titleHint] / the real title later).
 */
data class BatchLinkItem(
    val raw: String,
    val normalizedUrl: String?,
    val platform: BatchPlatform,
    val status: BatchLinkStatus,
    val reason: BatchLinkReason = BatchLinkReason.NONE,
    val titleHint: String = "",
    val category: ContentCategory? = null,
    val isPlaylist: Boolean = false,
) {
    /** Host shown in the preview for problem links (never the full raw link). */
    val displayHost: String
        get() = BatchLinkIntake.hostOf(raw) ?: platform.name.lowercase()
}

/**
 * The whole pasted batch after intake: every link found, in paste
 * order, with duplicates / unsupported / private-looking links marked
 * instead of silently queued. [category] is the one choice preserved
 * for the whole batch (null = Auto per link).
 */
data class BatchIntakeResult(
    val items: List<BatchLinkItem>,
    val category: ContentCategory? = null,
    val truncatedCount: Int = 0,
) {
    val readyItems: List<BatchLinkItem>
        get() = items.filter { it.status == BatchLinkStatus.READY }
    val duplicateCount: Int
        get() = items.count { it.status == BatchLinkStatus.DUPLICATE }
    val unsupportedCount: Int
        get() = items.count { it.status == BatchLinkStatus.UNSUPPORTED }
    val privateLookingCount: Int
        get() = items.count { it.status == BatchLinkStatus.PRIVATE_LOOKING }
    val hasProblems: Boolean
        get() = duplicateCount + unsupportedCount + privateLookingCount > 0

    /** Ready count per platform, for the preview line before queueing. */
    fun readyCount(platform: BatchPlatform): Int =
        readyItems.count { it.platform == platform }
}

/**
 * Batch paste intake: pulls YouTube / Facebook / TikTok (plus the
 * Instagram / generic-web links the batch path already supported) out
 * of multi-line or mixed caption text, normalises tracking parameters
 * away, removes duplicates, and clearly marks unsupported or
 * private-looking links instead of queueing them. Pure and
 * side-effect free — nothing here opens, fetches or queues a link;
 * the user sees the preview counts and taps Download first.
 */
object BatchLinkIntake {

    /** Safety cap: a giant paste can never queue an unbounded batch. */
    const val MAX_LINKS = 200

    private val LINK_TOKEN = Regex(
        "(?i)\\b(?:https?://[^\\s<>\"'()\\[\\]{}]+" +
            "|(?:www\\.|m\\.|music\\.)?" +
            "(?:youtube\\.com|facebook\\.com|tiktok\\.com|instagram\\.com)" +
            "/[^\\s<>\"'()\\[\\]{}]*" +
            "|(?:youtu\\.be|fb\\.watch|vt\\.tiktok\\.com|vm\\.tiktok\\.com)" +
            "/[^\\s<>\"'()\\[\\]{}]*)",
    )

    // v4.42: one sensitive-link policy for share,
    // batch, engines and persistence — no second list
    // here to drift (fragment/key/auth/jwt/code and
    // signed-URL signatures included).
    private val PRIVATE_PLAYLIST = Regex("[?&]list=(WL|LL)(?=&|$|#)")

    /** Hosts that need a login or are not downloadable media at all. */
    private val UNSUPPORTED_HOSTS = listOf(
        "x.com", "twitter.com", "threads.net", "snapchat.com",
        "whatsapp.com", "wa.me", "t.me", "telegram.me",
        "discord.com", "discord.gg", "drive.google.com",
        "docs.google.com", "dropbox.com", "spotify.com",
        "music.apple.com", "tidal.com", "deezer.com",
    )

    private val TRACKING_KEYS = setOf(
        "fbclid", "gclid", "dclid", "msclkid", "igshid", "igsh",
        "si", "feature", "ref", "ref_src", "ref_url", "mibextid",
        "share_id", "_r", "_t", "_d", "ttclid", "twclid", "yclid",
        "mc_cid", "mc_eid", "spm", "scm",
    )

    fun parse(
        text: String,
        category: ContentCategory? = null,
    ): BatchIntakeResult {
        // v3.97: count every match for the honest
        // truncated number, but only keep the first
        // MAX_LINKS matches in memory.
        val matches = mutableListOf<MatchResult>()
        var totalMatches = 0
        for (match in LINK_TOKEN.findAll(text)) {
            totalMatches++
            if (matches.size < MAX_LINKS) matches += match
        }
        val truncated = (totalMatches - MAX_LINKS).coerceAtLeast(0)
        val seen = mutableSetOf<String>()
        val items = matches.mapIndexed { index, match ->
            val raw = match.value.trimEnd('.', ',', ';', ':', '!', '?')
            // v4.44: hint segmented by neighbouring
            // link boundaries — a same-line neighbour's
            // label is not this link's hint.
            val item = classify(
                raw,
                titleHint(
                    text, match.range,
                    prevEnd = matches.getOrNull(index - 1)
                        ?.range?.last?.plus(1),
                    nextStart = matches.getOrNull(index + 1)
                        ?.range?.first,
                ),
                category,
            )
            val key = item.normalizedUrl
            if (item.status == BatchLinkStatus.READY && key != null &&
                !seen.add(key)
            ) {
                item.copy(
                    status = BatchLinkStatus.DUPLICATE,
                    reason = BatchLinkReason.DUPLICATE,
                )
            } else {
                item
            }
        }
        return BatchIntakeResult(items, category, truncated)
    }

    private fun classify(
        raw: String,
        titleHint: String,
        category: ContentCategory?,
    ): BatchLinkItem {
        fun item(
            normalized: String?,
            platform: BatchPlatform,
            status: BatchLinkStatus,
            reason: BatchLinkReason = BatchLinkReason.NONE,
            isPlaylist: Boolean = false,
        ) = BatchLinkItem(
            raw = raw,
            normalizedUrl = normalized,
            platform = platform,
            status = status,
            reason = reason,
            titleHint = titleHint,
            category = category,
            isPlaylist = isPlaylist,
        )

        val host = hostOf(raw)
            ?: return item(
                null, BatchPlatform.UNKNOWN,
                BatchLinkStatus.UNSUPPORTED, BatchLinkReason.MALFORMED,
            )
        val platform = platformOf(host)

        // Private-looking first: these are marked, never queued and
        // never opened, whatever platform they claim to be.
        if (Regex("(?i)^https?://[^/\\s@]+@")
                .containsMatchIn(raw)
        ) {
            return item(
                null, platform, BatchLinkStatus.PRIVATE_LOOKING,
                BatchLinkReason.CREDENTIALS_IN_LINK,
            )
        }
        if (isLocalOrPrivateHost(host)) {
            return item(
                null, platform, BatchLinkStatus.PRIVATE_LOOKING,
                BatchLinkReason.LOCAL_OR_PRIVATE_HOST,
            )
        }
        if (SensitiveLinkPolicy
                .hasCredentialsOrSensitiveParams(raw)
        ) {
            return item(
                null, platform, BatchLinkStatus.PRIVATE_LOOKING,
                BatchLinkReason.PRIVATE_OR_LOGIN_LINK,
            )
        }
        if (platform == BatchPlatform.YOUTUBE &&
            PRIVATE_PLAYLIST.containsMatchIn(raw)
        ) {
            return item(
                null, platform, BatchLinkStatus.PRIVATE_LOOKING,
                BatchLinkReason.PRIVATE_PLAYLIST,
            )
        }
        if (platform == BatchPlatform.FACEBOOK &&
            pathOf(raw).startsWith("/groups/")
        ) {
            return item(
                null, platform, BatchLinkStatus.PRIVATE_LOOKING,
                BatchLinkReason.PRIVATE_OR_LOGIN_LINK,
            )
        }
        if (UNSUPPORTED_HOSTS.any { host == it || host.endsWith(".$it") }) {
            return item(
                null, BatchPlatform.UNKNOWN,
                BatchLinkStatus.UNSUPPORTED,
                BatchLinkReason.UNSUPPORTED_HOST,
            )
        }

        // Supported platforms reuse the share extractors, which
        // already normalise to a clean id-only URL (tracking gone).
        // Bare domains (no scheme) get one so the share extractors,
        // which scan for https:// tokens, can normalise them too.
        val withScheme = if (raw.contains("://")) raw else "https://$raw"
        val normalized = when (platform) {
            BatchPlatform.YOUTUBE -> extractYouTubeUrl(withScheme)
            BatchPlatform.FACEBOOK -> extractFacebookUrl(withScheme)
            BatchPlatform.TIKTOK -> extractTikTokUrl(withScheme)
            BatchPlatform.INSTAGRAM -> extractInstagramUrl(withScheme)
            BatchPlatform.WEB -> normalizeWebUrl(withScheme)
            BatchPlatform.UNKNOWN -> null
        }
        if (normalized == null) {
            // A channel / profile / feed link on a known platform is
            // not a video; a malformed generic link is just unusable.
            val reason = if (platform == BatchPlatform.WEB ||
                platform == BatchPlatform.UNKNOWN
            ) {
                BatchLinkReason.MALFORMED
            } else {
                BatchLinkReason.NOT_A_VIDEO_LINK
            }
            return item(
                null, platform, BatchLinkStatus.UNSUPPORTED, reason,
            )
        }
        return item(
            normalized, platform, BatchLinkStatus.READY,
            isPlaylist = normalized.contains("/playlist?list="),
        )
    }

    private fun platformOf(host: String): BatchPlatform = when {
        // Exact host or a real subdomain only (v3.99, same as
        // TikTok since v3.67): notyoutube.com is a web link,
        // never YouTube — the preview reason stays truthful.
        hostMatches(host, "youtube.com", "youtu.be") ->
            BatchPlatform.YOUTUBE
        hostMatches(host, "facebook.com", "fb.watch") ->
            BatchPlatform.FACEBOOK
        TikTokLink.isTikTokHost(host) -> BatchPlatform.TIKTOK
        hostMatches(host, "instagram.com") ->
            BatchPlatform.INSTAGRAM
        else -> BatchPlatform.WEB
    }

    /** Lowercase host of a link token, or null when there is none. */
    fun hostOf(raw: String): String? {
        val afterScheme = raw.substringAfter("://", raw)
        val authority = afterScheme.substringBefore('/')
            .substringBefore('?').substringBefore('#')
        val hostPort = authority.substringAfterLast('@')
        val host = if (hostPort.startsWith("[")) {
            hostPort.substringBefore(']').lowercase() + "]"
        } else {
            hostPort.substringBefore(':').lowercase()
        }
        return host.takeIf { it.isNotEmpty() }
    }

    private fun pathOf(raw: String): String {
        val afterScheme = raw.substringAfter("://", raw)
        val slash = afterScheme.indexOf('/')
        if (slash < 0) return ""
        return afterScheme.substring(slash)
            .substringBefore('?').substringBefore('#').lowercase()
    }

    // v3.99: shared guard — encoded inet_aton forms, CGNAT
    // and IPv6 literals count as private too, on every path.
    private fun isLocalOrPrivateHost(host: String): Boolean =
        PrivateHostGuard.isPrivateOrLocalHost(host)

    /**
     * Generic web link with tracking parameters and fragment removed,
     * host lowercased, default port dropped and remaining parameters
     * sorted — so the same link pasted twice with different tracking
     * dedupes to one. Null when the host is not a real dotted host.
     */
    fun normalizeWebUrl(raw: String): String? {
        val host = hostOf(raw) ?: return null
        if (!host.contains('.') || host.startsWith(".") ||
            host.endsWith(".")
        ) return null
        val scheme = raw.substringBefore("://", "https").lowercase()
        val afterScheme = raw.substringAfter("://", raw)
        val authority = afterScheme.substringBefore('/')
            .substringBefore('?').substringBefore('#')
        val port = authority.substringAfterLast('@')
            .substringAfter(':', "")
        if (port.isNotEmpty() &&
            (port.toIntOrNull() !in 1..65535)
        ) return null
        val keepPort = port.takeIf {
            it.isNotEmpty() &&
                !(scheme == "https" && it == "443") &&
                !(scheme == "http" && it == "80")
        }
        var rest = afterScheme.removePrefix(authority)
        rest = rest.substringBefore('#')
        val path = rest.substringBefore('?').ifEmpty { "/" }
            .let { if (it.length > 1) it.trimEnd('/') else it }
        val query = rest.substringAfter('?', "")
        val params = query.split('&').filter { it.isNotEmpty() }
            .map { it.substringBefore('=') to it }
            .filter { (key, _) ->
                val k = key.lowercase()
                !k.startsWith("utm_") && k !in TRACKING_KEYS
            }
            .sortedBy { it.second }
            .map { it.second }
        return buildString {
            append(scheme).append("://").append(host)
            if (keepPort != null) append(':').append(keepPort)
            append(path)
            if (params.isNotEmpty()) {
                append('?').append(params.joinToString("&"))
            }
        }
    }

    /**
     * Category from a batch title hint (v4.44): only
     * unambiguous Naat/Qawwali evidence routes the
     * job. Conflicting evidence (both kinds in the
     * segment) returns null — the real title
     * classifies later, sections never mix on a
     * guess. No evidence / Songs evidence also null
     * (auto), exactly as before. An explicit batch
     * category is the caller's and never passes here.
     */
    fun hintCategory(hint: String): ContentCategory? {
        if (hint.isBlank()) return null
        val evidence = com.offerpk.musicdownloader.data
            .ContentCategoryClassifier.evidenceCategories(hint)
        return evidence.singleOrNull()
    }

    /**
     * Non-URL text on the link's own line, segmented
     * by neighbouring link boundaries (v4.44): the
     * segment runs from the previous link's end (or
     * line start) to the next link's start (or line
     * end), so "Naat <link1> Qawwali <link2>" gives
     * link2 only its Qawwali segment, and link1 a
     * conflicting segment that [hintCategory] refuses
     * — never the whole line for both.
     */
    private fun titleHint(
        text: String,
        range: IntRange,
        prevEnd: Int? = null,
        nextStart: Int? = null,
    ): String {
        val lineStart = text.lastIndexOf('\n', range.first)
            .let { if (it < 0) 0 else it + 1 }
        val lineEnd = text.indexOf('\n', range.last)
            .let { if (it < 0) text.length else it }
        val segStart = maxOf(lineStart, prevEnd ?: lineStart)
        val segEnd = minOf(lineEnd, nextStart ?: lineEnd)
        // v3.97: a mega single line is windowed around
        // the link before regex work; hint cap is 120.
        val from = maxOf(segStart, range.first - 1_000)
        val to = minOf(segEnd, range.last + 1_001)
        if (from >= to) return ""
        return LINK_TOKEN.replace(text.substring(from, to), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(120)
    }
}
