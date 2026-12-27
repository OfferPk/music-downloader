package com.offerpk.musicdownloader.playback

/** Wrap RTL-script titles in bidi isolates (v4.03) so
 * notification/lock-screen ellipsis lands correctly.
 * Latin-only titles unchanged; full title preserved. */
object BidiTitle {
    fun wrap(text: String): String {
        if (text.isBlank()) return text
        val hasRtl = text.any {
            it.code in 0x0590..0x08FF ||
                it.code in 0xFB1D..0xFDFF ||
                it.code in 0xFE70..0xFEFF
        }
        if (!hasRtl) return text
        if (text.startsWith("\u2068")) return text
        return "\u2068" + text + "\u2069"
    }

    /** Grapheme-safe cap: never split surrogate/combining. */
    fun cap(text: String, max: Int): String {
        if (text.length <= max) return text
        var end = (max - 1).coerceAtLeast(0)
        if (end > 0 && text[end - 1].isHighSurrogate()) end--
        while (end > 0 &&
            Character.getType(text[end]) ==
            Character.NON_SPACING_MARK.toInt()
        ) end--
        return text.take(end) + "…"
    }
}
