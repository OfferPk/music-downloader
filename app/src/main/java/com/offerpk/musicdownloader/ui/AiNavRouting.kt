package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song

/**
 * Exact-landing navigation policy (v3.70 NAV slice).
 *
 * Pure decisions only: which screen a door opens and exactly
 * where it lands there. No playback, download, library or
 * setting is touched by deciding — the screens apply the
 * landing (filter / section / language / scroll anchor) and
 * nothing auto-plays. Songs / Naat / Qawwali never mix:
 * AI Downloads keeps the section the user already had open,
 * Default 100 is Songs-only by construction.
 */

/** Where the AI-home primary button leads. */
enum class AiHomePrimaryCta {
    /** AI is on and a Gemini key is saved: show the downloads. */
    AI_DOWNLOADS,

    /** AI is off or no key yet: setup first, never a dead end. */
    GEMINI_SETTINGS,
}

object AiNavRouting {

    /**
     * Primary CTA: downloads only when daily AI is on AND a
     * key is saved; otherwise the Gemini settings card (the
     * exact card, scrolled into view) so the tap always helps.
     */
    fun primaryCta(
        aiDailyEnabled: Boolean,
        hasGeminiKey: Boolean,
    ): AiHomePrimaryCta =
        if (aiDailyEnabled && hasGeminiKey) {
            AiHomePrimaryCta.AI_DOWNLOADS
        } else {
            AiHomePrimaryCta.GEMINI_SETTINGS
        }

    /**
     * AI Downloads landing: All filter, section unchanged
     * (null section = keep the section already open, so a
     * Naat/Qawwali AI list is never forced into Songs).
     */
    fun aiDownloadsLanding(): LibraryLanding = LibraryLanding(
        kind = LibraryLandingKind.AI_DOWNLOADS,
        section = null,
        filterName = "ALL",
    )

    /**
     * Listening goals landing (v4.45, goal reminder
     * notification): Smart segment of the section already
     * open (null section keeps it — goals are per section
     * and never mixed), goals card scrolled into view.
     */
    fun listeningGoalsLanding(): LibraryLanding = LibraryLanding(
        kind = LibraryLandingKind.LISTENING_GOALS,
        section = null,
        filterName = "SMART",
    )

    /** Default 100 landing: Songs section, Default 100 segment. */
    fun default100Landing(): LibraryLanding = LibraryLanding(
        kind = LibraryLandingKind.DEFAULT100,
        section = ContentCategory.SONGS,
        filterName = "DEFAULT100",
    )

    /**
     * Tools hub section landing (v3.71): Naat / Qawwali open
     * exactly that section's All list — never mixed, nothing
     * plays. Songs needs no row (it is the Library default).
     */
    fun sectionLanding(section: ContentCategory): LibraryLanding =
        LibraryLanding(
            kind = LibraryLandingKind.FILTER_ONLY,
            section = section,
            filterName = "ALL",
        )

    /**
     * Tools hub Favourites landing (v3.71): favourites of the
     * section already open (null section keeps it), so a Naat
     * listener is never forced into Songs favourites.
     */
    fun favouritesLanding(): LibraryLanding = LibraryLanding(
        kind = LibraryLandingKind.FILTER_ONLY,
        section = null,
        filterName = "FAVOURITES",
    )

    /** Tools hub Smart landing: Smart segment, section kept. */
    fun smartLanding(): LibraryLanding = LibraryLanding(
        kind = LibraryLandingKind.FILTER_ONLY,
        section = null,
        filterName = "SMART",
    )

    /** Tools hub Playlists landing: My Libraries segment. */
    fun playlistsLanding(): LibraryLanding = LibraryLanding(
        kind = LibraryLandingKind.FILTER_ONLY,
        section = null,
        filterName = "LIBRARIES",
    )

    /**
     * Go-To-Artist landing (v4.33): the song's own section,
     * Browse segment, ARTIST dimension, this artist's group
     * open. Null when the category is unknown or the artist
     * is blank — the caller keeps the button disabled with
     * the reason instead of landing in a guessed section,
     * so Songs / Naat / Qawwali can never mix through here.
     */
    fun artistLanding(song: Song): LibraryLanding? {
        val section = ContentCategory.parseStrict(song.category)
            ?: return null
        val key = LibraryBrowseLogic.keyOf(
            song, LibraryBrowseDimension.ARTIST,
        )
        if (key.isEmpty()) return null
        return LibraryLanding(
            kind = LibraryLandingKind.BROWSE_GROUP,
            section = section,
            filterName = "BROWSE",
            browseDimensionName =
                LibraryBrowseDimension.ARTIST.name,
            browseGroupKey = key,
            browseGroupLabel = song.uploader.trim(),
        )
    }

    /**
     * A stored/requested browse dimension name, or null
     * when it names no real dimension — a stale or corrupt
     * landing then opens no group instead of crashing.
     */
    internal fun parseBrowseDimension(
        name: String?,
    ): LibraryBrowseDimension? =
        LibraryBrowseDimension.entries
            .firstOrNull { it.name == name }
}

enum class LibraryLandingKind {
    AI_DOWNLOADS, DEFAULT100,
    // Section/filter only, no scroll anchor (v3.71 Tools).
    FILTER_ONLY,
    // Browse segment with one group open (v4.33 artist).
    BROWSE_GROUP,
    // Smart segment, goals card into view (v4.45).
    LISTENING_GOALS,
}

/**
 * One exact Library landing. [filterName] names the Library
 * filter segment ("ALL" / "DEFAULT100") so this policy stays
 * free of the screen's private filter enum.
 */
data class LibraryLanding(
    val kind: LibraryLandingKind,
    /** Null = keep the section already open. */
    val section: ContentCategory?,
    val filterName: String,
    /**
     * Browse dimension name ("ARTIST" / "ALBUM" / "GENRE" /
     * "YEAR") for a BROWSE_GROUP landing, null otherwise.
     * Named, not the enum, so this policy stays free of the
     * screen's browse types; parse it with
     * [AiNavRouting.parseBrowseDimension].
     */
    val browseDimensionName: String? = null,
    /** Normalised group key to open; null = group list. */
    val browseGroupKey: String? = null,
    /** Group heading until the screen resolves its label. */
    val browseGroupLabel: String = "",
)

/**
 * A landing request with a nonce: each tap is a fresh request
 * (nonce grows), the Library applies it once and consumes it,
 * so returning to the tab later never re-lands by itself.
 */
data class LibraryLandingRequest(
    val landing: LibraryLanding,
    val nonce: Int,
)
