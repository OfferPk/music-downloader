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
/** Exact host match (v3.98): look-alike hosts that merely
 *  contain a brand name (notyoutube.com, evil.com/youtube.com)
 *  never count — the TikTok path already worked this way. */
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
        val host = raw.substringAfter("://").substringBefore('/').substringBefore('?')
        if (host.contains('.') && !host.startsWith(".") && !host.endsWith(".")) {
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
    val candidates = listOfNotNull(
        extractYouTubeUrl(text)?.let {
            SharedDownload(it, ShareSource.YOUTUBE, titleHint) to
                indexOfFirstHost(text, "youtube.com", "youtu.be")
        },
        extractFacebookUrl(text)?.let {
            SharedDownload(it, ShareSource.FACEBOOK, titleHint) to
                indexOfFirstHost(text, "facebook.com", "fb.watch")
        },
        extractTikTokUrl(text)?.let {
            SharedDownload(it, ShareSource.TIKTOK, titleHint) to
                indexOfFirstHost(text, "tiktok.com")
        },
        extractInstagramUrl(text)?.let {
            SharedDownload(it, ShareSource.INSTAGRAM, titleHint) to
                indexOfFirstHost(text, "instagram.com")
        },
    )
    candidates.minByOrNull { it.second }?.let { return it.first }
    return extractFirstUrl(text)?.let {
        SharedDownload(it, ShareSource.WEB, titleHint)
    }
}

private fun indexOfFirstHost(text: String, vararg hosts: String): Int =
    hosts.map { text.indexOf(it, ignoreCase = true) }
        .filter { it >= 0 }
        .minOrNull() ?: Int.MAX_VALUE
