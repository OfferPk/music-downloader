package com.offerpk.musicdownloader.ui

/**
 * Merged TalkBack label for a row's main stop
 * (v4.41): title, artist and meta read as one stop
 * instead of four, while favourite / delete / menu /
 * preview / download stay separate button stops.
 * User text (title, artist, album, badges) is
 * bidi-isolated so an Urdu title inside an English
 * sentence — or the reverse — never scrambles the
 * spoken order. Blank parts are skipped, never
 * spoken as empty pauses.
 */
internal object RowMergedLabel {
    fun join(parts: List<String?>): String =
        parts.mapNotNull { part ->
            part?.trim()?.takeIf { it.isNotEmpty() }
        }.joinToString(". ")

    fun userText(text: String?): String? =
        text?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { LibrarySearchText.bidiIsolate(it) }
}

