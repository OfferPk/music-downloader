package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.ContentCategory

/**
 * Where a launcher (long-press) app shortcut should land.
 *
 * [HOME] is the safe fallback for a shortcut intent whose target is
 * missing or unknown (an old pinned shortcut after an update, a
 * hand-crafted intent): the app simply opens on its normal home
 * (Download) tab instead of guessing a section.
 */
enum class ShortcutTarget { SONGS, NAAT, QAWWALI, DOWNLOAD, HOME }

/**
 * Pure parsing of launcher shortcut intents (see res/xml/shortcuts.xml).
 *
 * A shortcut only ever *navigates*: it opens the matching library
 * section (Songs / Naat / Qawwali, keeping the category isolation
 * intact) or the Download tab. It never starts playback, so a
 * long-press in the car or with Bluetooth connected cannot mix
 * sections or surprise the user with audio.
 */
object AppShortcut {

    /** Intent action every static shortcut in shortcuts.xml sends. */
    const val ACTION = "com.offerpk.musicdownloader.action.APP_SHORTCUT"

    /** String extra naming the target: songs / naat / qawwali / download. */
    const val EXTRA_TARGET = "shortcut_target"

    /**
     * Parses an incoming intent's action + target extra.
     *
     * Returns null when this is not a shortcut intent at all (normal
     * launcher tap, share, ...) so the caller leaves navigation
     * exactly as it was. A shortcut intent with a missing, blank or
     * unknown target returns [ShortcutTarget.HOME].
     */
    fun parse(action: String?, target: String?): ShortcutTarget? {
        if (action != ACTION) return null
        return when (target?.trim()?.lowercase()) {
            "songs" -> ShortcutTarget.SONGS
            "naat" -> ShortcutTarget.NAAT
            "qawwali" -> ShortcutTarget.QAWWALI
            "download" -> ShortcutTarget.DOWNLOAD
            else -> ShortcutTarget.HOME
        }
    }

    /** Library section for a target, or null for Download / Home. */
    fun categoryFor(target: ShortcutTarget): ContentCategory? = when (target) {
        ShortcutTarget.SONGS -> ContentCategory.SONGS
        ShortcutTarget.NAAT -> ContentCategory.NAAT
        ShortcutTarget.QAWWALI -> ContentCategory.QAWWALI
        ShortcutTarget.DOWNLOAD, ShortcutTarget.HOME -> null
    }
}
