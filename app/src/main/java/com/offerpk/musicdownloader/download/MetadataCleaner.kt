package com.offerpk.musicdownloader.download

/**
 * Cleans noisy extractor titles for the library and file tags:
 * "[Official Video]"-style clutter, doubled whitespace and characters
 * that cannot live in a file name go; the real title stays. Pure
 * functions so they are unit-tested without Android.
 */
object MetadataCleaner {

    private val CLUTTER = Regex(
        """(?i)\s*[\[(]\s*(official\s+(music\s+)?video|official\s+audio|official\s+lyric\s+video|lyrics?|hd|4k|full\s+video|video\s+song)\s*[\])]""",
    )
    private val WHITESPACE = Regex("""\s+""")
    private val ILLEGAL_FILE_CHARS = Regex("""[\\/:*?"<>|]""")

    fun cleanTitle(raw: String): String {
        var title = CLUTTER.replace(raw, "")
        title = WHITESPACE.replace(title, " ").trim()
        title = title.trim('-', '–', '|', ' ')
        return title.ifBlank { raw.trim() }
    }

    fun cleanArtist(raw: String?): String =
        raw?.let { WHITESPACE.replace(it, " ").trim() }
            ?.takeIf { it.isNotBlank() } ?: "Unknown artist"

    /** A safe file-name stem: no illegal characters, bounded length. */
    fun safeFileStem(raw: String): String {
        val cleaned = ILLEGAL_FILE_CHARS.replace(cleanTitle(raw), "")
        return WHITESPACE.replace(cleaned, " ").trim().take(80)
            .ifBlank { "song" }
    }

    /** Album tag: playlist name when known, else the source platform. */
    fun albumFor(sourceLabel: String, playlistTitle: String?): String =
        playlistTitle?.let { cleanTitle(it) }?.takeIf { it.isNotBlank() }
            ?: sourceLabel
}
