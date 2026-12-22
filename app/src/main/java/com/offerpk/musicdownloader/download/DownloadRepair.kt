package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory

/**
 * Failed-download Repair Center diagnosis (v2.80): pure logic that
 * turns a failed job's link + error text into a plain cause, honest
 * guidance and only SAFE retry variants.
 *
 * Safety rules baked in here, not left to the UI:
 * - Private / login / paywall / geo-blocked / removed / unreadable
 *   links get NO retry variant at all. The app never bypasses a
 *   login, paywall or region block, and retrying those links as-is
 *   only wastes data.
 * - Retry variants only rewrite the link in ways that keep the
 *   same public item: tracking parameters stripped, a playlist
 *   link narrowed to its single video, a short/share link written
 *   in the standard form. The job's Songs/Naat/Qawwali category is
 *   carried through untouched, so a repaired Naat can never land
 *   in Songs.
 * - Storage failures only advise freeing space by hand; nothing
 *   here (or in the UI) deletes audio to make room.
 *
 * Kept free of Android types so every rule is unit-testable; the
 * queue screen maps [Cause] / [VariantKind] to string resources
 * (English / Roman Urdu).
 */
object DownloadRepair {

    enum class Cause {
        INVALID_LINK,
        PRIVATE_OR_LOGIN,
        GEO_RESTRICTED,
        REMOVED,
        FORMAT_UNAVAILABLE,
        FORBIDDEN,
        STORAGE_FULL,
        RATE_LIMITED,
        NETWORK,
        UNKNOWN,
    }

    enum class VariantKind {
        AS_IS,
        SINGLE_VIDEO,
        NORMALIZED_LINK,
        CLEANED_LINK,
    }

    data class Variant(val kind: VariantKind, val url: String)

    data class Diagnosis(
        val cause: Cause,
        /** The failed job's section, preserved on every retry. */
        val category: ContentCategory?,
        /** Safe retries only; empty when retrying cannot help. */
        val variants: List<Variant>,
    ) {
        val retryable: Boolean get() = variants.isNotEmpty()
    }

    /**
     * Diagnose one failed job. [message] is the friendly line the
     * user already saw, [details] the raw engine log behind the
     * Details toggle; both are searched, in English and in the
     * Roman Urdu wording, so a localized message classifies the
     * same as the raw log.
     */
    fun diagnose(
        owner: String,
        url: String,
        category: ContentCategory?,
        message: String?,
        details: String?,
    ): Diagnosis {
        val text = "${message.orEmpty()} ${details.orEmpty()}".lowercase()
        val cause = when {
            url.isBlank() || hostOf(url).isBlank() ||
                text.hasAny(INVALID_NEEDLES) -> Cause.INVALID_LINK
            // v3.54: a 403/signature refusal is its own
            // cause. Its raw log also says "unable to
            // download" and may mention cookies/sign-in,
            // which used to label it Network/private.
            YoutubeClients.isForbiddenOrSignatureError(text) ->
                Cause.FORBIDDEN
            isProvenStorageFull(message, details) ->
                Cause.STORAGE_FULL
            text.hasAny(GEO_NEEDLES) -> Cause.GEO_RESTRICTED
            text.hasAny(PRIVATE_NEEDLES) -> Cause.PRIVATE_OR_LOGIN
            text.hasAny(REMOVED_NEEDLES) -> Cause.REMOVED
            text.hasAny(FORMAT_NEEDLES) -> Cause.FORMAT_UNAVAILABLE
            text.hasAny(RATE_NEEDLES) -> Cause.RATE_LIMITED
            text.hasAny(NETWORK_NEEDLES) -> Cause.NETWORK
            else -> Cause.UNKNOWN
        }
        val variants = if (cause in RETRYABLE_CAUSES) {
            retryVariants(owner, url)
        } else {
            emptyList()
        }
        return Diagnosis(cause, category, variants)
    }

    /** Causes where a safe retry can genuinely succeed. */
    private val RETRYABLE_CAUSES = setOf(
        Cause.FORMAT_UNAVAILABLE,
        Cause.FORBIDDEN,
        Cause.STORAGE_FULL,
        Cause.RATE_LIMITED,
        Cause.NETWORK,
        Cause.UNKNOWN,
    )

    private fun String.hasAny(needles: List<String>): Boolean =
        needles.any { it in this }

    // Order matters in diagnose(): the unreadable-link wording
    // mentions login ("shayad login chahiye") and must win over
    // the private/login needles, and a geo message must win over
    // the generic "only available" phrasing.
    private val INVALID_NEEDLES = listOf(
        "unsupported url", "invalid url", "not a youtube link",
        "not a facebook video", "not a tiktok video",
        "youtube link nahi", "facebook video link nahi",
        "tiktok link nahi", "link parha nahi", "no url given",
        "is not a valid url",
    )

    // ENOSPC / the shown storage-full message only
    // (v3.53): read-only or permission wording is a
    // save-path failure, never diagnosed as a full disk.
    private val STORAGE_NEEDLES = listOf(
        "enospc", "errno 28", "no space left",
        "jagah kam",
    )

    /**
     * Storage-full only with proof (v3.54): ENOSPC words,
     * the Urdu measured-space message, or a measured
     * free-space figure under 50 MB in Details. An old
     * persisted English "storage is full" line alone is
     * exactly the false label Chief saw on a phone with
     * gigabytes free, so it now diagnoses UNKNOWN —
     * honest, and retryable — never Storage/Network.
     */
    private fun isProvenStorageFull(
        message: String?,
        details: String?,
    ): Boolean {
        val text = "${message.orEmpty()} " +
            details.orEmpty()
        if (text.lowercase().hasAny(STORAGE_NEEDLES)) {
            return true
        }
        val freeBytes = Regex(
            """freeBytes=(\d+)""",
        ).find(text)?.groupValues?.get(1)?.toLongOrNull()
        if (freeBytes != null &&
            freeBytes < 50L * 1024 * 1024
        ) {
            return true
        }
        val freeMb = Regex(
            """freeMB=(\d+)""",
        ).find(text)?.groupValues?.get(1)?.toLongOrNull()
        return freeMb != null && freeMb < 50L
    }

    private val GEO_NEEDLES = listOf(
        "not available in your country", "in your country",
        "in your region", "geo-restricted", "geo restricted",
        "region-restricted", "blocked it in your country",
        "not available in this country",
    )

    private val PRIVATE_NEEDLES = listOf(
        "private", "login", "log in", "sign in", "sign-in",
        "cookies", "age-restricted", "age restricted",
        "members-only", "members only", "join this channel",
        "paywall", "subscription required", "login chahiye",
        "private hai", "sign-in mangti",
    )

    private val REMOVED_NEEDLES = listOf(
        "video unavailable", "removed by", "has been removed",
        "account terminated", "copyright", "not found", "404",
        "does not exist", "no longer available",
        "video is unavailable",
    )

    private val FORMAT_NEEDLES = listOf(
        "requested format is not available",
        "format is not available", "no suitable format",
        "no formats found", "format unavailable", "sabr",
        "only images are available", "no audio stream",
        "no audio format",
    )

    private val RATE_NEEDLES = listOf(
        "429", "too many requests", "rate-limit", "rate limit",
        "rate-limiting",
    )

    private val NETWORK_NEEDLES = listOf(
        "timed out", "timeout", "connection", "network",
        "name resolution", "dns",
        "ssl", "certificate", "http error 5", "502", "503",
        "504", "internet", "offline", "socket",
        "eof occurred", "temporarily unavailable",
    )

    /**
     * The safe retry variants for a retryable failure, safest
     * first, de-duplicated by URL. Every variant points at the
     * same public item as [url]; none of them changes the owner
     * or the category.
     */
    fun retryVariants(owner: String, url: String): List<Variant> {
        val candidates = mutableListOf(Variant(VariantKind.AS_IS, url))
        singleVideoUrl(url)?.let {
            candidates += Variant(VariantKind.SINGLE_VIDEO, it)
        }
        normalizedUrl(url)?.let {
            candidates += Variant(VariantKind.NORMALIZED_LINK, it)
        }
        val cleaned = cleanedUrl(url)
        if (cleaned != url) {
            candidates += Variant(VariantKind.CLEANED_LINK, cleaned)
        }
        val seen = mutableSetOf<String>()
        return candidates.filter { seen.add(it.url) }
    }

    /** Query keys that only track sharing and never identify media. */
    private val TRACKING_KEYS = setOf(
        "si", "feature", "fbclid", "gclid", "igshid", "ref_src",
        "share_id", "utm_source", "utm_medium", "utm_campaign",
        "utm_term", "utm_content",
    )

    /**
     * [url] with tracking parameters and the fragment removed.
     * Identifying parameters (v, list, index, id, ...) and their
     * order are preserved exactly.
     */
    fun cleanedUrl(url: String): String {
        val noFragment = url.substringBefore('#')
        val base = noFragment.substringBefore('?')
        val query = noFragment.substringAfter('?', "")
        if (query.isEmpty()) return base
        val kept = query.split('&').filter { pair ->
            pair.isNotEmpty() &&
                pair.substringBefore('=').lowercase() !in TRACKING_KEYS
        }
        return if (kept.isEmpty()) {
            base
        } else {
            base + "?" + kept.joinToString("&")
        }
    }

    /**
     * A YouTube watch link that also carries a playlist, narrowed
     * to the single video — the repair for "one bad playlist item
     * keeps failing the whole job". Null when not applicable.
     */
    fun singleVideoUrl(url: String): String? {
        if (!isYouTubeHost(hostOf(url))) return null
        val params = queryParams(url)
        val video = params["v"]?.takeIf { it.isNotBlank() } ?: return null
        if (params["list"].isNullOrBlank()) return null
        return "https://www.youtube.com/watch?v=$video"
    }

    /**
     * Short/share forms of a YouTube link written in the standard
     * watch form (youtu.be/<id>, /shorts/<id>, /live/<id>,
     * /embed/<id>, m.youtube.com). Null when already standard or
     * not a YouTube link.
     */
    fun normalizedUrl(url: String): String? {
        val host = hostOf(url)
        val path = pathOf(url)
        if (host == "youtu.be" || host == "www.youtu.be") {
            val id = path.trim('/').substringBefore('/')
            return if (id.isBlank()) {
                null
            } else {
                "https://www.youtube.com/watch?v=$id"
            }
        }
        if (!isYouTubeHost(host)) return null
        val segments = path.trim('/').split('/')
        if (segments.size >= 2 &&
            segments[0] in setOf("shorts", "live", "embed", "v")
        ) {
            val id = segments[1]
            if (id.isNotBlank()) {
                return "https://www.youtube.com/watch?v=$id"
            }
        }
        if (host == "m.youtube.com") {
            val video = queryParams(url)["v"]
            if (!video.isNullOrBlank()) {
                return "https://www.youtube.com/watch?v=$video"
            }
        }
        return null
    }

    private fun isYouTubeHost(host: String): Boolean =
        host == "youtube.com" || host.endsWith(".youtube.com")

    /** Lowercase host without scheme/port, or "" if there is none. */
    fun hostOf(url: String): String {
        val trimmed = url.trim()
        val afterScheme = trimmed.substringAfter("://", trimmed)
        val host = afterScheme
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .substringBefore(':')
            .lowercase()
        return if ('.' in host) host else ""
    }

    private fun pathOf(url: String): String {
        val afterScheme = url.trim().substringAfter("://", url.trim())
        val slash = afterScheme.indexOf('/')
        if (slash < 0) return ""
        return afterScheme.substring(slash)
            .substringBefore('?')
            .substringBefore('#')
    }

    private fun queryParams(url: String): Map<String, String> {
        val query = url.substringBefore('#').substringAfter('?', "")
        if (query.isEmpty()) return emptyMap()
        return query.split('&').mapNotNull { pair ->
            val key = pair.substringBefore('=')
            if (key.isEmpty()) {
                null
            } else {
                key.lowercase() to pair.substringAfter('=', "")
            }
        }.toMap()
    }
}
