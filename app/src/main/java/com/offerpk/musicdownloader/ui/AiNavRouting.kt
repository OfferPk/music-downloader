package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.ContentCategory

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
}

enum class LibraryLandingKind {
    AI_DOWNLOADS, DEFAULT100,
    // Section/filter only, no scroll anchor (v3.71 Tools).
    FILTER_ONLY,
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
