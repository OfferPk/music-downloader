package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.ContentCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.70 NAV slice: exact-landing routing policy + Tools
 * search words. Pure decisions only — landing never starts
 * playback/downloads and categories never mix.
 */
class NavRoutingV370Test {

    @Test
    fun primaryCtaDownloadsOnlyWhenOnAndKeySaved() {
        assertEquals(
            AiHomePrimaryCta.AI_DOWNLOADS,
            AiNavRouting.primaryCta(
                aiDailyEnabled = true, hasGeminiKey = true,
            ),
        )
        // Off or no key: setup first, never a dead end.
        assertEquals(
            AiHomePrimaryCta.GEMINI_SETTINGS,
            AiNavRouting.primaryCta(
                aiDailyEnabled = false, hasGeminiKey = true,
            ),
        )
        assertEquals(
            AiHomePrimaryCta.GEMINI_SETTINGS,
            AiNavRouting.primaryCta(
                aiDailyEnabled = true, hasGeminiKey = false,
            ),
        )
        assertEquals(
            AiHomePrimaryCta.GEMINI_SETTINGS,
            AiNavRouting.primaryCta(
                aiDailyEnabled = false, hasGeminiKey = false,
            ),
        )
    }

    @Test
    fun aiDownloadsLandingKeepsSectionAndOpensAll() {
        val landing = AiNavRouting.aiDownloadsLanding()
        assertEquals(LibraryLandingKind.AI_DOWNLOADS, landing.kind)
        // Null section = keep Naat/Qawwali/Songs as open.
        assertNull(landing.section)
        assertEquals("ALL", landing.filterName)
    }

    @Test
    fun default100LandingIsSongsSegment() {
        val landing = AiNavRouting.default100Landing()
        assertEquals(LibraryLandingKind.DEFAULT100, landing.kind)
        assertEquals(ContentCategory.SONGS, landing.section)
        assertEquals("DEFAULT100", landing.filterName)
    }

    @Test
    fun toolsDefault100RoutesToExactDestination() {
        val entry = ToolsCatalog.entries
            .first { it.id == "default100" }
        assertEquals(ToolsDestination.DEFAULT100, entry.destination)
        assertTrue(
            ToolsCatalog.search("default 100")
                .any { it.id == "default100" },
        )
        assertTrue(
            ToolsCatalog.search("default100")
                .any { it.id == "default100" },
        )
    }

    @Test
    fun toolsSearchFindsAiByKeyWords() {
        for (query in listOf(
            "key", "chabi", "چابی", "daily5", "daily 5",
            "settings", "gemini key", "ai settings",
        )) {
            assertTrue(
                "query '$query' must find the AI row",
                ToolsCatalog.search(query).any { it.id == "ai" },
            )
        }
    }

    @Test
    fun toolsSearchMatchesTitleAndSubtitleText() {
        // The UI passes each row's shown EN/UR title+subtitle;
        // searching those exact words finds the row even when
        // the word is in no keyword list.
        val shown = mapOf(
            "ai" to "AI — Gemini and daily songs " +
                "AI home, key, daily 5, review, arc, source audit",
            "wifi" to "Download on Wi-Fi only " +
                "Ask before using mobile data (Download tab)",
        )
        assertTrue(
            ToolsCatalog.search("source audit", shown)
                .any { it.id == "ai" },
        )
        assertTrue(
            ToolsCatalog.search("mobile data", shown)
                .any { it.id == "wifi" },
        )
        // Urdu shown text matches too.
        val shownUr = mapOf(
            "ai" to "AI — Gemini اور روزانہ گانے " +
                "AI گھر، چابی، روزانہ 5، جائزہ",
        )
        assertTrue(
            ToolsCatalog.search("روزانہ", shownUr)
                .any { it.id == "ai" },
        )
        // Grouped search honours the same text.
        assertTrue(
            ToolsCatalog.grouped("source audit", shown)
                .flatMap { it.second }
                .any { it.id == "ai" },
        )
    }
}
