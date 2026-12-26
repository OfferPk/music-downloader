package com.offerpk.musicdownloader.download

import java.net.URI

/**
 * TikTok link shapes and the safe short-link resolver (v3.67).
 *
 * Chief's bug: a pasted `vt.tiktok.com/ZSGo6VhJb` auto-download
 * failed with "That link is not a TikTok video" even though the
 * link was a real TikTok post. The short link redirects to a
 * photo/slideshow post (`/@user/photo/<id>`), yt-dlp answers
 * "Unsupported URL" for that form, and the app repeated that as
 * if the user's link were wrong. The same post in `/video/` form
 * gives up its song, so:
 *
 * - direct `/photo/` links are recognised and normalised to the
 *   same user/ID `/video/` form before yt-dlp ever sees them;
 * - short links (`vt.`/`vm.` hosts and `tiktok.com/t/...`) are
 *   resolved here first with a bounded, TikTok-hosts-only
 *   redirect walk, so a photo post becomes its `/video/` form;
 * - if yt-dlp still reports "Unsupported URL" naming a resolved
 *   `/photo/` URL, the engine retries exactly once as `/video/`.
 *
 * Safety: the redirect walk sends no cookies, no tokens and no
 * account material — it is a plain header-only request to the
 * link the user pasted — follows at most [MAX_REDIRECTS] hops,
 * and every hop must stay https on a real TikTok host
 * (`tiktok.com` or a subdomain of it). A hop anywhere else stops
 * the walk instead of being followed. Pure and unit-tested: the
 * network fetch is injected, this file opens nothing itself.
 */
internal object TikTokLink {

    /** Hard cap on short-link redirect hops. Real vt/vm links use 1-2. */
    const val MAX_REDIRECTS = 5

    private val POST_PATH =
        Regex("^/@([^/\\s?#]+)/(video|photo)/(\\d+)/?$")
    private val SHORT_TOKEN = Regex("^/([A-Za-z0-9_-]+)/?$")
    private val T_TOKEN = Regex("^/t/([A-Za-z0-9_-]+)/?$")
    private val URL_IN_TEXT = Regex("https?://[^\\s\"'<>]+")

    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

    /** True only for `tiktok.com` itself or a subdomain of it. */
    fun isTikTokHost(host: String?): Boolean {
        val h = host?.lowercase()?.trimEnd('.') ?: return false
        return h == "tiktok.com" || h.endsWith(".tiktok.com")
    }

    private data class Post(val user: String, val kind: String, val id: String)

    /**
     * The post a URL names, or null when it is not a TikTok
     * `/@user/video/<id>` or `/@user/photo/<id>` link. Scheme must
     * be http/https, host a real TikTok host, and credentials or a
     * non-default port in the link reject it outright — a pasted
     * link never needs either.
     */
    private fun postOf(url: String): Post? {
        val uri = parse(url) ?: return null
        val match = POST_PATH.matchEntire(uri.rawPath ?: return null)
            ?: return null
        return Post(match.groupValues[1], match.groupValues[2], match.groupValues[3])
    }

    private fun parse(url: String): URI? {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "https" && scheme != "http") return null
        if (!isTikTokHost(uri.host)) return null
        if (uri.rawUserInfo != null) return null
        if (uri.port != -1 && uri.port != 443 && uri.port != 80) return null
        return uri
    }

    /**
     * Canonical downloadable form of a post link: always
     * `https://www.tiktok.com/@user/video/<id>`, tracking query
     * dropped, photo/slideshow posts converted to the `/video/`
     * form that carries the song. Null when [url] is not a post.
     */
    fun canonicalPostUrl(url: String): String? =
        postOf(url)?.let {
            "https://www.tiktok.com/@${it.user}/video/${it.id}"
        }

    /**
     * Normalised short link (`vt.`/`vm.` token or
     * `tiktok.com/t/<token>`), or null when [url] is not one.
     * The original short host is kept; query/tracking is dropped.
     */
    fun shortLinkUrl(url: String): String? {
        val uri = parse(url) ?: return null
        val host = uri.host.lowercase()
        val path = uri.rawPath ?: return null
        return when {
            host == "vt.tiktok.com" || host == "vm.tiktok.com" ->
                SHORT_TOKEN.matchEntire(path)?.let {
                    "https://$host/${it.groupValues[1]}"
                }
            host == "tiktok.com" || host == "www.tiktok.com" ||
                host == "m.tiktok.com" ->
                T_TOKEN.matchEntire(path)?.let {
                    "https://www.tiktok.com/t/${it.groupValues[1]}"
                }
            else -> null
        }
    }

    fun isShortLink(url: String): Boolean = shortLinkUrl(url) != null

    /**
     * The clean form a recognised TikTok link is queued as: a post
     * in canonical `/video/` form, or a short link as-is (the
     * engine resolves it before downloading). Null for profiles,
     * other TikTok pages and every non-TikTok host.
     */
    fun normalizedDownloadUrl(url: String): String? =
        canonicalPostUrl(url) ?: shortLinkUrl(url)

    /** True when yt-dlp's own words say the URL form was unsupported. */
    fun isUnsupportedUrlError(raw: String): Boolean =
        "unsupported url" in raw.lowercase()

    /**
     * The one `/video/` retry a failed attempt earns: when yt-dlp
     * said "Unsupported URL" and its log names the resolved
     * `/photo/` post, retry that same user/ID as `/video/`.
     * Null when the retry was already spent, the error is a
     * different cause, or no photo post is named — the same
     * failing link is never retried in a loop.
     */
    fun photoRetryUrl(rawError: String, alreadyRetried: Boolean): String? {
        if (alreadyRetried || !isUnsupportedUrlError(rawError)) return null
        for (token in URL_IN_TEXT.findAll(rawError)) {
            val clean = token.value.trimEnd('.', ',', ')', ']', '!', '"', '\'')
            val post = postOf(clean) ?: continue
            if (post.kind == "photo") {
                return "https://www.tiktok.com/@${post.user}/video/${post.id}"
            }
        }
        return null
    }

    /** One header-only response from the injected fetch. */
    data class RedirectResponse(val status: Int, val location: String?)

    /** How resolving a short link ended. */
    sealed interface ResolveOutcome {
        /** Canonical `/video/` post URL, ready for yt-dlp. */
        data class Canonical(val url: String) : ResolveOutcome

        /**
         * Could not resolve here (network failure, a final page
         * that is not a post, a redirect with no target): the
         * engine falls back to handing yt-dlp the original short
         * link, exactly as before this resolver existed.
         */
        data object Fallback : ResolveOutcome

        /**
         * The chain tried to leave TikTok, downgrade from https,
         * carry credentials, or redirect past the cap. Stopped
         * for safety; the user is told that plainly instead of
         * the link being followed or blamed.
         */
        data object Blocked : ResolveOutcome
    }

    /**
     * The next hop a redirect may take, or null when it must not
     * be followed: past the cap, off TikTok, not https,
     * credential-bearing, or on a non-default port. Relative
     * locations resolve against [current] first.
     */
    fun redirectTarget(
        current: String,
        location: String?,
        redirectsSoFar: Int,
    ): String? {
        if (redirectsSoFar >= MAX_REDIRECTS) return null
        val loc = location?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val target = runCatching {
            URI(current).resolve(loc)
        }.getOrNull() ?: return null
        if (target.scheme?.lowercase() != "https") return null
        if (!isTikTokHost(target.host)) return null
        if (target.rawUserInfo != null) return null
        if (target.port != -1 && target.port != 443) return null
        return target.toString()
    }

    /**
     * Walk a short link's redirects with [fetch] (header-only,
     * no cookies — the engine's fetch sends none) until a post
     * is named. A redirect straight to a post returns its
     * canonical `/video/` form without fetching the post page.
     * [fetch] returning null means the request itself failed.
     */
    fun resolveShortLink(
        url: String,
        fetch: (String) -> RedirectResponse?,
    ): ResolveOutcome {
        var current = shortLinkUrl(url) ?: return ResolveOutcome.Fallback
        var redirects = 0
        while (true) {
            val response = fetch(current) ?: return ResolveOutcome.Fallback
            if (response.status !in REDIRECT_CODES) {
                // Final page: a post only if the chain already
                // landed on one; otherwise yt-dlp gets its turn.
                return canonicalPostUrl(current)
                    ?.let { ResolveOutcome.Canonical(it) }
                    ?: ResolveOutcome.Fallback
            }
            val location = response.location
                ?.takeIf { it.isNotBlank() }
                ?: return ResolveOutcome.Fallback
            val target = redirectTarget(current, location, redirects)
                ?: return ResolveOutcome.Blocked
            redirects++
            canonicalPostUrl(target)?.let {
                return ResolveOutcome.Canonical(it)
            }
            current = target
        }
    }
}
