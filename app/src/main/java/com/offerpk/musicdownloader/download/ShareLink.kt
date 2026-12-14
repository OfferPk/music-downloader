package com.offerpk.musicdownloader.download

private val URL_TOKEN = Regex("https?://[^\\s]+")
private val WATCH_ID = Regex("[?&]v=([A-Za-z0-9_-]{11})")
private val SHORT_ID = Regex("youtu\\.be/([A-Za-z0-9_-]{11})")
private val SHORTS_ID = Regex("youtube\\.com/shorts/([A-Za-z0-9_-]{11})")
private val EMBED_ID = Regex("youtube\\.com/embed/([A-Za-z0-9_-]{11})")
private val LIVE_ID = Regex("youtube\\.com/live/([A-Za-z0-9_-]{11})")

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

private val TT_VIDEO_ID =
    Regex("(?:[a-z]+\\.)?tiktok\\.com/@([^/\\s?]+)/video/(\\d+)")
private val TT_SHORT = Regex("(v[mt]\\.tiktok\\.com)/([A-Za-z0-9]+)")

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
fun extractFacebookUrl(text: String): String? {
    for (token in URL_TOKEN.findAll(text)) {
        val raw = token.value.trimEnd('.', ',', ')', ']', '!')
        val lower = raw.lowercase()
        if (!lower.contains("facebook.com") && !lower.contains("fb.watch")) continue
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
        val lower = raw.lowercase()
        if (!lower.contains("youtube.com") && !lower.contains("youtu.be")) continue
        val id = WATCH_ID.find(raw)?.groupValues?.getOrNull(1)
            ?: SHORT_ID.find(raw)?.groupValues?.getOrNull(1)
            ?: SHORTS_ID.find(raw)?.groupValues?.getOrNull(1)
            ?: EMBED_ID.find(raw)?.groupValues?.getOrNull(1)
            ?: LIVE_ID.find(raw)?.groupValues?.getOrNull(1)
            ?: continue
        return "https://www.youtube.com/watch?v=$id"
    }
    return null
}

/**
 * The video id in a YouTube URL — watch, youtu.be, shorts, embed and
 * live forms — or null when the text holds no YouTube video link.
 * Same token scan and punctuation trim as [extractYouTubeUrl]; a live
 * stream's audio resolves the same way as a normal video's.
 */
fun extractYouTubeVideoId(text: String): String? {
    for (token in URL_TOKEN.findAll(text)) {
        val raw = token.value.trimEnd('.', ',', ')', ']', '!')
        val lower = raw.lowercase()
        if (!lower.contains("youtube.com") && !lower.contains("youtu.be")) continue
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
 * The first TikTok video URL in shared text, normalised to a plain
 * tiktok.com/@user/video/<id> URL — or the short link as-is when it
 * is a vt.tiktok.com or vm.tiktok.com wrapper (yt-dlp follows the
 * redirect) — or null when the text holds no TikTok video link.
 *
 * Same pattern as [extractFacebookUrl]: TikTok shares a video as
 * plain text, sometimes with a caption line above the link, and the
 * link may not be the first URL in the text.
 */
fun extractTikTokUrl(text: String): String? {
    for (token in URL_TOKEN.findAll(text)) {
        val raw = token.value.trimEnd('.', ',', ')', ']', '!')
        val lower = raw.lowercase()
        if (!lower.contains("tiktok.com")) continue
        val video = TT_VIDEO_ID.find(raw)?.groupValues
        if (video != null && video.size >= 3) {
            return "https://www.tiktok.com/@${video[1]}/video/${video[2]}"
        }
        val short = TT_SHORT.find(raw)?.groupValues
        if (short != null && short.size >= 3) {
            // Keep the original short host (vt. or vm.) — yt-dlp
            // follows the redirect to the full video link.
            return "https://${short[1]}/${short[2]}"
        }
    }
    return null
}
