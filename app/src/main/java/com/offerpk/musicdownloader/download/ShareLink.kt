package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ContentCategoryClassifier

private val URL_TOKEN = Regex("https?://[^\\s]+")
private val WATCH_ID = Regex("[?&]v=([A-Za-z0-9_-]{11})")
private val SHORT_ID = Regex("youtu\\.be/([A-Za-z0-9_-]{11})")
private val SHORTS_ID = Regex("youtube\\.com/shorts/([A-Za-z0-9_-]{11})")
private val EMBED_ID = Regex("youtube\\.com/embed/([A-Za-z0-9_-]{11})")
private val LIVE_ID = Regex("youtube\\.com/live/([A-Za-z0-9_-]{11})")
private val PLAYLIST_ID = Regex("[?&]list=([A-Za-z0-9_-]+)")
private val PLAYLIST_ID_NO_SCHEME =
    Regex("youtube\\.com/[^\\s]*?[?&]list=([A-Za-z0-9_-]+)", RegexOption.IGNORE_CASE)

private val FB_WATCH_ID =
    Regex("(?:[a-z]+\\.)?facebook\\.com/watch/?\\?[^\\s]*?v=(\\d+)")
private val FB_VIDEO_PHP_ID =
    Regex("(?:[a-z]+\\.)?facebook\\.com/(?:video/video\\.php|video\\.php)\\?[^\\s]*?v=(\\d+)")
private val FB_REEL_ID = Regex("(?:[a-z]+\\.)?facebook\\.com/reel/(\\d+)")
private val FB_VIDEOS_ID =
    Regex("(?:[a-z]+\\.)?facebook\\.com/([^/\\s]+)/videos/(\\d+)")
private val FB_POSTS_ID =
    Regex("(?:[a-z]+\\.)?facebook\\.com/([^/\\s]+)/posts/(\\d+)")
private val FB_SHARE_TOKEN =
    Regex("(?:[a-z]+\\.)?facebook\\.com/share/([rv])/([A-Za-z0-9]+)")
private val FB_WATCH_SHORT = Regex("fb\\.watch/([A-Za-z0-9_-]+)")


/**
 * The first Facebook video URL in shared text, normalised to a plain
 * watch / reel / videos / posts URL — or the short link as-is when it
 * is a fb.watch or /share/ wrapper (yt-dlp follows the redirect) —
 * or null when the text holds no Facebook video link at all.
 *
 * Same pattern as [extractYouTubeUrl]: Facebook shares a video as
 * plain text, sometimes with a title line above the link, and the
 * link may not be the first URL in the text. Handles watch?v=,
 * video.php?v=, /reel/, /<page>/videos/, /<page>/posts/,
 * /share/r|v/ and fb.watch forms, plus m.facebook.com variants.
 */
/**
 * The ONE sensitive-link policy (v4.42), shared by the
 * share fallback, batch intake, every engine entry and
 * the persistence encoders. Before this, share and
 * batch each kept their own list and both missed real
 * credential shapes: a token in the fragment
 * (#access_token=…), key=/auth=/jwt=/code= parameters
 * and signed-URL signatures (X-Amz-Signature=…). A link
 * matching here must never queue, and never persist in
 * the pending mirror, the held store or failed
 * history — a saved token outlives the share that
 * carried it. Delimiters cover query (?/&), fragment
 * (#/&) and matrix (;) parameters alike.
 */
object SensitiveLinkPolicy {

    private val CREDENTIALS =
        Regex("(?i)^https?://[^/\\s@]+@")

    private val SENSITIVE_PARAM = Regex(
        "(?i)[?&#;](access[-_]token|refresh[-_]token|" +
            "id[-_]token|auth[-_]token|authtoken|auth|jwt|" +
            "code|key|password|passwd|secret|" +
            "client[-_]secret|api[-_]key|apikey|" +
            "session|sessionid|token|sig|signature|" +
            "x-amz-signature|x-amz-credential|" +
            "x-amz-security-token|security[-_]token|" +
            "x-goog-signature|awsaccesskeyid|" +
            "googleaccessid|key-pair-id)=",
    )

    // CloudFront's signed-URL Policy parameter is
    // case-sensitive on the wire; a lower-case
    // ?policy=privacy page is a clean link and stays
    // allowed, the exact Policy= shape is refused.
    private val CLOUDFRONT_POLICY = Regex("[?&#;]Policy=")

    /**
     * Percent-decode ASCII escapes for DETECTION only
     * (v4.43): access%5Ftoken, %61ccess_token and even
     * double-encoded names used to slip past the plain
     * regex and persist. Bounded passes; the decoded
     * text is never used as a link, only checked.
     */
    internal fun decodedForDetection(url: String): String {
        var text = url
        repeat(3) {
            val decoded = PERCENT_ESCAPE.replace(text) { match ->
                val code = match.groupValues[1].toIntOrNull(16)
                if (code != null && code in 32..126) {
                    code.toChar().toString()
                } else {
                    match.value
                }
            }
            if (decoded == text) return text
            text = decoded
        }
        return text
    }

    private val PERCENT_ESCAPE = Regex("%([0-9A-Fa-f]{2})")

    /** True when [url] carries credentials or a token. */
    fun hasCredentialsOrSensitiveParams(url: String): Boolean {
        val decoded = decodedForDetection(url)
        return CREDENTIALS.containsMatchIn(url) ||
            CREDENTIALS.containsMatchIn(decoded) ||
            SENSITIVE_PARAM.containsMatchIn(decoded) ||
            CLOUDFRONT_POLICY.containsMatchIn(decoded)
    }
}

/** Exact host match (v3.98): look-alike hosts that merely
 *  contain a brand name (notyoutube.com, evil.com/youtube.com)
 *  never count — the TikTok path already worked this way. */
/**
 * Private/local host guard (v3.99): one shared check for batch
 * intake, the share fallback and the shared-audio entry, so a
 * link someone else sent can never make yt-dlp GET the home
 * router or another LAN device. Covers the inet_aton forms a
 * resolver still treats as local: 127.1, single-number and hex
 * (0x7f000001), octal (0177.0.0.1), CGNAT 100.64/10, 0/8,
 * link-local, IPv6 loopback/ULA/link-local, localhost/.local.
 */
internal object PrivateHostGuard {
    fun isPrivateOrLocalHost(rawHost: String): Boolean {
        val host = rawHost.trim().trim('[', ']').lowercase()
            .trimEnd('.')
        if (host.isEmpty()) return true
        if (host == "localhost" || host.endsWith(".localhost") ||
            host.endsWith(".local") || host.endsWith(".internal") ||
            host.endsWith(".home.arpa")
        ) return true
        if (':' in host) return isPrivateIpv6(host)
        val addr = parseInetAton(host) ?: return false
        val a = (addr ushr 24).toInt()
        val b = (addr ushr 16).toInt() and 0xff
        return isPrivateIpv4(a, b)
    }

    /**
     * IPv6 literal guard (v4.04): parse all eight groups so
     * expanded loopback, IPv4-compatible ::127.0.0.1,
     * mapped ::ffff:127.0.0.1 and NAT64 forms cannot slip
     * past prefix checks. Invalid literals fail closed.
     */
    private fun isPrivateIpv6(rawHost: String): Boolean {
        val host = rawHost.substringBefore('%')
        val groups = parseIpv6Groups(host) ?: return true
        val first = groups[0]
        if (groups.all { it == 0 }) return true // ::
        if (groups.dropLast(1).all { it == 0 } &&
            groups.last() == 1
        ) return true // ::1, any spelling
        if (first in 0xfe80..0xfebf) return true // link-local
        if (first in 0xfec0..0xfeff) return true // site-local
        if (first and 0xfe00 == 0xfc00) return true // ULA
        if (first and 0xff00 == 0xff00) return true // multicast
        if (first == 0x2001 && groups[1] == 0x0db8) return true
        val embedded = when {
            // ::ffff:a.b.c.d mapped
            groups.take(5).all { it == 0 } && groups[5] == 0xffff ->
                groups[6] to groups[7]
            // ::a.b.c.d compatible (loopback handled above)
            groups.take(6).all { it == 0 } ->
                groups[6] to groups[7]
            // NAT64 64:ff9b::a.b.c.d and local-use 64:ff9b:1::
            first == 0x0064 && groups[1] == 0xff9b &&
                (groups[2] == 0 || groups[2] == 1) ->
                groups[6] to groups[7]
            else -> null
        }
        return embedded?.let { (hi, lo) ->
            isPrivateIpv4((hi ushr 8), (hi and 0xff))
        } ?: false
    }

    private fun parseIpv6Groups(host: String): List<Int>? {
        var text = host
        // Embedded IPv4 tail becomes two hex groups.
        if ('.' in text) {
            val cut = text.lastIndexOf(':')
            if (cut < 0) return null
            val addr = parseInetAton(text.substring(cut + 1))
                ?: return null
            val hi = ((addr ushr 16) and 0xffff).toInt()
            val lo = (addr and 0xffff).toInt()
            text = text.substring(0, cut + 1) +
                hi.toString(16) + ":" + lo.toString(16)
        }
        val halves = text.split("::")
        if (halves.size > 2) return null
        fun side(value: String): List<Int>? {
            if (value.isEmpty()) return emptyList()
            val parts = value.split(':')
            if (parts.any { it.isEmpty() || it.length > 4 }) {
                return null
            }
            return parts.map {
                it.toIntOrNull(16)?.takeIf { n -> n in 0..0xffff }
                    ?: return null
            }
        }
        val left = side(halves[0]) ?: return null
        if (halves.size == 1) {
            return left.takeIf { it.size == 8 }
        }
        val right = side(halves[1]) ?: return null
        val missing = 8 - left.size - right.size
        if (missing < 1) return null
        return left + List(missing) { 0 } + right
    }

    private fun isPrivateIpv4(a: Int, b: Int): Boolean =
        a == 0 || a == 10 || a == 127 ||
            (a == 100 && b in 64..127) ||
            (a == 169 && b == 254) ||
            (a == 172 && b in 16..31) ||
            (a == 192 && (b == 168 || b == 0)) ||
            (a == 198 && (b == 18 || b == 19)) ||
            a in 224..239 || // multicast (v4.11)
            a >= 240

    /** Credentials / token params never queue or persist. */
    fun hasCredentialsOrSensitiveParams(url: String): Boolean =
        SensitiveLinkPolicy.hasCredentialsOrSensitiveParams(url)

    /** Host of a URL token, or null. */
    fun hostOfUrl(url: String): String? {
        val after = url.substringAfter("://", url)
        val authority = after.substringBefore('/')
            .substringBefore('?').substringBefore('#')
            .substringAfterLast('@')
        val host = if (authority.startsWith("[")) {
            authority.substringBefore(']') + "]"
        } else {
            authority.substringBefore(':')
        }
        return host.takeIf { it.isNotEmpty() }
    }

    fun isPrivateOrLocalUrl(url: String): Boolean =
        hostOfUrl(url)?.let { isPrivateOrLocalHost(it) } ?: true

    /** inet_aton: 1-4 parts, decimal/octal/hex; null if not numeric. */
    private fun parseInetAton(host: String): Long? {
        val parts = host.split('.')
        if (parts.size > 4 || parts.any { it.isEmpty() }) return null
        val values = parts.map { part ->
            val v = when {
                part.startsWith("0x") ->
                    part.drop(2).toLongOrNull(16)
                part.length > 1 && part.startsWith("0") &&
                    part.all { it in '0'..'7' } ->
                    part.toLongOrNull(8)
                part.all { it.isDigit() } -> part.toLongOrNull()
                else -> null
            } ?: return null
            if (v < 0) return null
            v
        }
        // Last part carries the remaining bytes.
        val lastBits = 8 * (4 - (values.size - 1))
        if (values.last() >= (1L shl lastBits)) return null
        if (values.dropLast(1).any { it > 255 }) return null
        var addr = values.last()
        values.dropLast(1).forEachIndexed { i, v ->
            addr = addr or (v shl (24 - 8 * i))
        }
        return addr
    }
}

/**
 * Manual redirect rule for plain metadata GETs (v4.30):
 * AiIndex and RadioBrowser used to follow redirects
 * wherever the server pointed, unlike every other
 * client in the app. A hop may only stay on https,
 * carry no userinfo, and never land on a private/local
 * host; anything else is refused, not followed.
 */
object HttpsRedirectPolicy {
    const val MAX_REDIRECTS = 3
    private val CODES = setOf(301, 302, 303, 307, 308)

    fun isRedirect(code: Int): Boolean = code in CODES

    /** Absolute next URL when the hop is safe, else null. */
    fun nextUrl(current: String, location: String?): String? {
        val raw = location?.trim().orEmpty()
        if (raw.isEmpty() || raw.any { it.code <= 32 }) return null
        val resolved = runCatching {
            java.net.URI(current).resolve(raw)
        }.getOrNull() ?: return null
        if (!resolved.scheme.equals("https", ignoreCase = true)) {
            return null
        }
        if (resolved.userInfo != null) return null
        val host = resolved.host ?: return null
        if (host.isBlank() ||
            PrivateHostGuard.isPrivateOrLocalHost(host)
        ) {
            return null
        }
        return resolved.toString()
    }
}

internal fun hostMatches(url: String, vararg domains: String): Boolean {
    val afterScheme = url.substringAfter("://", url)
    val host = afterScheme.substringBefore('/')
        .substringBefore('?').substringBefore('#')
        .substringAfter('@').substringBefore(':')
        .lowercase().trimEnd('.')
    return domains.any { d -> host == d || host.endsWith(".$d") }
}

fun extractFacebookUrl(text: String): String? {
    for (token in URL_TOKEN.findAll(text)) {
        val raw = token.value.trimEnd('.', ',', ')', ']', '!')
        if (!hostMatches(raw, "facebook.com", "fb.watch")) continue
        val watchId = FB_WATCH_ID.find(raw)?.groupValues?.getOrNull(1)
            ?: FB_VIDEO_PHP_ID.find(raw)?.groupValues?.getOrNull(1)
        if (watchId != null) return "https://www.facebook.com/watch/?v=$watchId"
        val reelId = FB_REEL_ID.find(raw)?.groupValues?.getOrNull(1)
        if (reelId != null) return "https://www.facebook.com/reel/$reelId"
        val videos = FB_VIDEOS_ID.find(raw)?.groupValues
        if (videos != null && videos.size >= 3) {
            return "https://www.facebook.com/${videos[1]}/videos/${videos[2]}"
        }
        val posts = FB_POSTS_ID.find(raw)?.groupValues
        if (posts != null && posts.size >= 3) {
            return "https://www.facebook.com/${posts[1]}/posts/${posts[2]}"
        }
        val share = FB_SHARE_TOKEN.find(raw)?.groupValues
        if (share != null && share.size >= 3) {
            return "https://www.facebook.com/share/${share[1]}/${share[2]}"
        }
        val short = FB_WATCH_SHORT.find(raw)?.groupValues?.getOrNull(1)
        if (short != null) return "https://fb.watch/$short"
    }
    return null
}
fun extractYouTubeUrl(text: String): String? {
    for (token in URL_TOKEN.findAll(text)) {
        val raw = token.value.trimEnd('.', ',', ')', ']', '!')
        if (!hostMatches(raw, "youtube.com", "youtu.be")) continue
        val id = WATCH_ID.find(raw)?.groupValues?.getOrNull(1)
            ?: SHORT_ID.find(raw)?.groupValues?.getOrNull(1)
            ?: SHORTS_ID.find(raw)?.groupValues?.getOrNull(1)
            ?: EMBED_ID.find(raw)?.groupValues?.getOrNull(1)
            ?: LIVE_ID.find(raw)?.groupValues?.getOrNull(1)
        if (id != null) return "https://www.youtube.com/watch?v=$id"
        // A pure playlist link (no video id in it) — sharing a
        // playlist means the whole playlist. A watch link that also
        // carries list= stays a single song here: sharing a song from
        // inside a playlist is about that song. Pasting the same link
        // into the Download field and pressing Download does treat
        // list= as a playlist (see DownloadEngine).
        val playlistId = playlistIdIn(raw)
        if (playlistId != null) {
            return "https://www.youtube.com/playlist?list=$playlistId"
        }
    }
    return null
}

/**
 * The playlist id in a YouTube link's `list=` parameter — playlist,
 * watch and youtu.be forms, with or without the https:// scheme (a
 * hand-pasted link often has none) — or null when there is none.
 * Watch Later (WL) and Liked videos (LL) are not playlists yt-dlp can
 * read without a sign-in, so they do not count.
 */
fun extractYouTubePlaylistId(text: String): String? {
    for (token in URL_TOKEN.findAll(text)) {
        val raw = token.value.trimEnd('.', ',', ')', ']', '!')
        if (!hostMatches(raw, "youtube.com", "youtu.be")) continue
        playlistIdIn(raw)?.let { return it }
    }
    val noSchemeMatch = PLAYLIST_ID_NO_SCHEME.find(text)
    val noScheme = noSchemeMatch?.takeIf {
        // The match must start at a host boundary, not inside
        // a look-alike host name (v3.98).
        val before = text.getOrNull(it.range.first - 1)
        before == null || before in " \t\n(/\"'"
    }?.groupValues?.getOrNull(1)
    return noScheme?.takeUnless { it == "WL" || it == "LL" }
}

private fun playlistIdIn(url: String): String? =
    PLAYLIST_ID.find(url)?.groupValues?.getOrNull(1)
        ?.takeUnless { it == "WL" || it == "LL" }

/**
 * The video id in a YouTube URL — watch, youtu.be, shorts, embed and
 * live forms — or null when the text holds no YouTube video link.
 * Same token scan and punctuation trim as [extractYouTubeUrl]; a live
 * stream's audio resolves the same way as a normal video's.
 */
fun extractYouTubeVideoId(text: String): String? {
    for (token in URL_TOKEN.findAll(text)) {
        val raw = token.value.trimEnd('.', ',', ')', ']', '!')
        if (!hostMatches(raw, "youtube.com", "youtu.be")) continue
        val id = WATCH_ID.find(raw)?.groupValues?.getOrNull(1)
            ?: SHORT_ID.find(raw)?.groupValues?.getOrNull(1)
            ?: SHORTS_ID.find(raw)?.groupValues?.getOrNull(1)
            ?: EMBED_ID.find(raw)?.groupValues?.getOrNull(1)
            ?: LIVE_ID.find(raw)?.groupValues?.getOrNull(1)
            ?: continue
        return id
    }
    return null
}

/**
 * The first TikTok post URL in shared text, normalised by
 * [TikTokLink]: a plain tiktok.com/@user/video/<id> URL (a
 * photo/slideshow post's /photo/ form becomes the same user/ID
 * /video/ form that carries the song) — or the short link as-is
 * when it is a vt.tiktok.com, vm.tiktok.com or tiktok.com/t/
 * wrapper (the TikTok engine resolves it safely before
 * downloading) — or null when the text holds no TikTok post
 * link. Host matching is exact: a look-alike host that merely
 * contains "tiktok.com" never counts.
 *
 * Same pattern as [extractFacebookUrl]: TikTok shares a video as
 * plain text, sometimes with a caption line above the link, and the
 * link may not be the first URL in the text.
 */
fun extractTikTokUrl(text: String): String? {
    for (token in URL_TOKEN.findAll(text)) {
        val raw = token.value.trimEnd('.', ',', ')', ']', '!')
        TikTokLink.normalizedDownloadUrl(raw)?.let { return it }
    }
    return null
}

/** Where a shared link came from — decides which engine downloads it. */
enum class ShareSource(val label: String) {
    YOUTUBE("YouTube"),
    FACEBOOK("Facebook"),
    TIKTOK("TikTok"),
    INSTAGRAM("Instagram"),
    WEB("Web link"),
}

/**
 * A clean, downloadable link pulled out of messy share text.
 * [titleHint] is the non-URL text around the link (caption / subject)
 * — the only title signal available before any download starts, used
 * to pre-select the Songs/Naat/Qawwali chip in the share sheet.
 */
data class SharedDownload(
    val url: String,
    val source: ShareSource,
    val titleHint: String = "",
)

/**
 * The category chip pre-selected for this share: auto-classified from
 * the shared caption/subject. No hint (a bare link) means Songs; the
 * user can override with one tap in the sheet, and the selected chip
 * — not a later re-classification — decides the folder/category.
 */
fun preselectedShareCategory(shared: SharedDownload): ContentCategory =
    ContentCategoryClassifier.classify(shared.titleHint)

/**
 * Caption/subject text with every URL token removed and whitespace
 * collapsed, so classifier keywords inside a link (a slug like
 * ".../naat-sharif") never pre-select a category by themselves.
 */
fun shareTitleHint(text: String, subject: String = ""): String =
    URL_TOKEN.replace("$subject $text", " ")
        .replace(Regex("\\s+"), " ")
        .trim()

private val IG_MEDIA_ID =
    Regex("(?:[a-z]+\\.)?instagram\\.com/(reel|reels|p|tv)/([A-Za-z0-9_-]+)")

/**
 * The first Instagram post/reel/tv URL in shared text, normalised to
 * a plain instagram.com/<kind>/<id> URL (tracking query dropped), or
 * null when the text holds no Instagram media link. Profile links do
 * not count — there is nothing to download from a profile page.
 */
fun extractInstagramUrl(text: String): String? {
    for (token in URL_TOKEN.findAll(text)) {
        val raw = token.value.trimEnd('.', ',', ')', ']', '!')
        if (!hostMatches(raw, "instagram.com")) continue
        val media = IG_MEDIA_ID.find(raw)?.groupValues
        if (media != null && media.size >= 3) {
            val kind = if (media[1] == "reels") "reel" else media[1]
            return "https://www.instagram.com/$kind/${media[2]}/"
        }
    }
    return null
}

/**
 * The first plain http/https URL in shared text, with surrounding
 * caption punctuation stripped — or null when there is no URL, or
 * the "URL" has no real host (no dot in it). This is the browser /
 * other-app fallback: yt-dlp tries it as a generic media link.
 */
fun extractFirstUrl(text: String): String? {
    for (token in URL_TOKEN.findAll(text)) {
        val raw = token.value.trimEnd('.', ',', ')', ']', '!', '"', '\'')
        val host = PrivateHostGuard.hostOfUrl(raw) ?: continue
        // v3.99: a shared private/local link is never a web
        // download — it would GET a LAN device, not a song.
        if (PrivateHostGuard.isPrivateOrLocalHost(host)) continue
        if (PrivateHostGuard.hasCredentialsOrSensitiveParams(raw)) {
            continue
        }
        if (host.contains('.') && !host.startsWith(".") &&
            !host.endsWith(".")
        ) {
            return raw
        }
    }
    return null
}

/**
 * The download a share asks for: the first supported link in the
 * text wins, whichever app it came from (a caption may hold several
 * links; the one the user actually shared comes first). YouTube,
 * Facebook and TikTok keep their existing normalised forms and
 * engines — TikTok in particular still lands in its own folder.
 * Instagram and any other web link go to the shared-audio path.
 * Null when the text holds no usable link at all.
 */
fun extractSharedDownload(text: String, subject: String = ""): SharedDownload? {
    val titleHint = shareTitleHint(text, subject)
    // v3.99: order by the matched URL token's own start, not
    // by the first mention of a host name in the caption —
    // "youtube.com par dekha tha" before a Facebook link used
    // to make the later YouTube link win.
    val candidates = listOfNotNull(
        extractYouTubeUrl(text)?.let {
            SharedDownload(it, ShareSource.YOUTUBE, titleHint) to
                indexOfFirstToken(text, "youtube.com", "youtu.be")
        },
        extractFacebookUrl(text)?.let {
            SharedDownload(it, ShareSource.FACEBOOK, titleHint) to
                indexOfFirstToken(text, "facebook.com", "fb.watch")
        },
        extractTikTokUrl(text)?.let {
            SharedDownload(it, ShareSource.TIKTOK, titleHint) to
                indexOfFirstToken(text, "tiktok.com")
        },
        extractInstagramUrl(text)?.let {
            SharedDownload(it, ShareSource.INSTAGRAM, titleHint) to
                indexOfFirstToken(text, "instagram.com")
        },
    )
    candidates.minByOrNull { it.second }?.let { return it.first }
    return extractFirstUrl(text)?.let {
        SharedDownload(it, ShareSource.WEB, titleHint)
    }
}

/** Start of the first URL token whose host matches [hosts]. */
private fun indexOfFirstToken(text: String, vararg hosts: String): Int {
    for (token in URL_TOKEN.findAll(text)) {
        val raw = token.value.trimEnd('.', ',', ')', ']', '!')
        if (hostMatches(raw, *hosts)) return token.range.first
    }
    return Int.MAX_VALUE
}
