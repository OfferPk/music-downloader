package com.offerpk.musicdownloader.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Gemini P6 (v3.33): one-time battery guide and WhatsApp
 * clip share decisions, plus the Tools hub doors to them.
 */
class BatteryWhatsAppP6Test {

    // --- Battery guide: exactly once, only when it helps ---

    @Test
    fun guideShowsOnceWhenRestricted() {
        assertTrue(
            BatteryGuidePolicy.shouldShowGuide(
                seen = false,
                ignoringOptimizations = false,
            ),
        )
    }

    @Test
    fun guideNeverShowsAgainAfterDismissal() {
        assertFalse(
            BatteryGuidePolicy.shouldShowGuide(
                seen = true,
                ignoringOptimizations = false,
            ),
        )
        assertFalse(
            BatteryGuidePolicy.shouldShowGuide(
                seen = true,
                ignoringOptimizations = true,
            ),
        )
    }

    @Test
    fun unrestrictedPhoneNeverSeesGuide() {
        assertFalse(
            BatteryGuidePolicy.shouldShowGuide(
                seen = false,
                ignoringOptimizations = true,
            ),
        )
        // ...and it is marked seen silently, so the guide
        // cannot pop up later out of nowhere.
        assertTrue(
            BatteryGuidePolicy.shouldMarkSeenSilently(
                seen = false,
                ignoringOptimizations = true,
            ),
        )
        assertFalse(
            BatteryGuidePolicy.shouldMarkSeenSilently(
                seen = false,
                ignoringOptimizations = false,
            ),
        )
        assertFalse(
            BatteryGuidePolicy.shouldMarkSeenSilently(
                seen = true,
                ignoringOptimizations = true,
            ),
        )
    }

    // --- WhatsApp clip share ---

    @Test
    fun whatsappInstalledTargetsWhatsAppDirectly() {
        assertEquals(
            WhatsAppClipShare.Target.WHATSAPP,
            WhatsAppClipShare.targetFor(whatsappInstalled = true),
        )
        assertEquals("com.whatsapp", WhatsAppClipShare.WHATSAPP_PACKAGE)
    }

    @Test
    fun whatsappMissingFallsBackToChooser() {
        assertEquals(
            WhatsAppClipShare.Target.CHOOSER,
            WhatsAppClipShare.targetFor(whatsappInstalled = false),
        )
    }

    @Test
    fun clipTitleNamesTheClipAndSurvivesBlankTitles() {
        assertEquals(
            "Mera Gaana (Clip)",
            WhatsAppClipShare.clipTitle("Mera Gaana"),
        )
        assertEquals(
            "Clip (Clip)",
            WhatsAppClipShare.clipTitle("   "),
        )
    }

    @Test
    fun clipMimeTypeIsRealForTrimmerOutput() {
        // Trimmer writes M4A, WAV only as encoder fallback.
        assertEquals(
            "audio/mp4",
            ShareFile.mimeTypeFor("Mera Gaana (Clip).m4a"),
        )
        assertEquals(
            "audio/x-wav",
            ShareFile.mimeTypeFor("Mera Gaana (Clip).wav"),
        )
    }

    // --- Tools hub doors (existing screens only) ---

    @Test
    fun hubFindsP6SettingsInEveryLanguage() {
        fun ids(query: String) =
            ToolsCatalog.search(query).map { it.id }
        assertTrue("battery" in ids("battery"))
        assertTrue("battery" in ids("بیٹری"))
        assertTrue("audio_focus" in ids("duck"))
        assertTrue("audio_focus" in ids("call prompt"))
        assertTrue("whatsapp_clip" in ids("whatsapp"))
        assertTrue("whatsapp_clip" in ids("واٹس ایپ"))
    }

    @Test
    fun hubP6RowsRouteToExistingScreens() {
        val byId = ToolsCatalog.entries.associateBy { it.id }
        assertEquals(
            ToolsDestination.EQUALIZER,
            byId.getValue("audio_focus").destination,
        )
        assertEquals(
            ToolsDestination.DOWNLOAD_TAB,
            byId.getValue("battery").destination,
        )
        assertEquals(
            ToolsDestination.LIBRARY_TAB,
            byId.getValue("whatsapp_clip").destination,
        )
    }
}
