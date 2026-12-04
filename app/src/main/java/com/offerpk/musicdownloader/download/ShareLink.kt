package com.offerpk.musicdownloader.download

private val URL_TOKEN = Regex("https?://[^\\s]+")
private val WATCH_ID = Regex("[?&]v=([A-Za-z0-9_-]{11})")
private val SHORT_ID = Regex("youtu\\.be/([A-Za-z0-9_-]{11})")
private val SHORTS_ID = Regex("youtube\\.com/shorts/([A-Za-z0-9_-]{11})")
private val EMBED_ID = Regex("youtube\\.com/embed/([A-Za-z0-9_-]{11})")

/**
 * The first YouTube video URL in shared text, normalised to a plain
 * watch URL — or null when the text holds no YouTube link at all.
 *
 * YouTube shares a video as plain text: usually just the link, sometimes
 * "Title" on one line and the link on the next. Handles watch?v=,
 * youtu.be, /shorts/, music.youtube.com and /embed/ forms, and skips
 * any non-YouTube URL that comes first.
 */
fun extractYouTubeUrl(text: String): String? {
    for (token in URL_TOKEN.findAll(text)) {
        val raw = token.value.trimEnd('.', ',', ')', ']', '!')
        val lower = raw.lowercase()
        if (!lower.contains("youtube.com") && !lower.contains("youtu.be")) continue
        val id = WATCH_ID.find(raw)?.groupValues?.getOrNull(1)
            ?: SHORT_ID.find(raw)?.groupValues?.getOrNull(1)
            ?: SHORTS_ID.find(raw)?.groupValues?.getOrNull(1)
            ?: EMBED_ID.find(raw)?.groupValues?.getOrNull(1)
            ?: continue
        return "https://www.youtube.com/watch?v=$id"
    }
    return null
}
