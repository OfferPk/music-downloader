package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.download.NotificationCancelPolicy
import com.offerpk.musicdownloader.playback.CarTabLayoutPolicy
import com.offerpk.musicdownloader.playback.RadioCountries
import com.offerpk.musicdownloader.ui.displayArtist
import com.offerpk.musicdownloader.ui.reminderTimeLabel
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.40 slice C asal gaps + enhancements: Car tab
 * fit, SongRow unknown artist, radio country
 * labels, sleep finish-track, Preview ±10,
 * notification cancel/queued, lyrics scroll/weight,
 * headings, locale, Urdu Batch H, EN/UR parity.
 */
class AsalGapsV440SliceCTest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
            File("app/src/main/java/com/offerpk/musicdownloader/$rel"),
            File("../app/src/main/java/com/offerpk/musicdownloader/$rel"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $rel")
    }

    private fun res(rel: String): String {
        val candidates = listOf(
            File("src/main/res/$rel"),
            File("app/src/main/res/$rel"),
            File("../app/src/main/res/$rel"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing res $rel")
    }

    private fun stringKeys(xml: String): List<String> =
        Regex("""<string name="([^"]+)"""")
            .findAll(xml).map { it.groupValues[1] }.toList()

    private fun stringValue(xml: String, key: String): String =
        Regex(
            """<string name="$key">(.*?)</string>""",
            RegexOption.DOT_MATCHES_ALL,
        ).find(xml)?.groupValues?.get(1)
            ?: error("missing string $key")

    // ---- Core 8: Car tabs ----

    @Test fun carTabSizesFit360AndKeepWideBig() {
        val at360 = CarTabLayoutPolicy.sizes(360, 1f)
        assertEquals(17, at360.sectionFontSp)
        assertEquals(15, at360.listFontSp)
        assertEquals(8, at360.contentPaddingDp)
        val wide = CarTabLayoutPolicy.sizes(412, 1f)
        assertEquals(20, wide.sectionFontSp)
        assertEquals(17, wide.listFontSp)
        val narrow = CarTabLayoutPolicy.sizes(320, 1f)
        assertTrue(narrow.sectionFontSp < at360.sectionFontSp)
        val bigFont = CarTabLayoutPolicy.sizes(412, 1.6f)
        assertTrue(bigFont.sectionFontSp <= 15)
        val screen = source("ui/CarModeScreen.kt")
        assertTrue(screen.contains("CarTabLayoutPolicy.sizes("))
        assertTrue(screen.contains("contentPadding = tabPadding"))
        assertTrue(screen.contains("TextOverflow.Ellipsis"))
    }

    // ---- Core 9: SongRow + radio countries ----

    @Test fun unknownArtistLocalizedRealNameKept() {
        assertEquals(
            "نامعلوم گلوکار",
            displayArtist("Unknown artist", "نامعلوم گلوکار"),
        )
        assertEquals(
            "نامعلوم گلوکار",
            displayArtist("  ", "نامعلوم گلوکار"),
        )
        assertEquals(
            "Real Singer",
            displayArtist("Real Singer", "نامعلوم گلوکار"),
        )
        val components = source("ui/Components.kt")
        assertTrue(components.contains("displayArtist("))
        assertTrue(
            components.contains("R.string.library_unknown_artist"),
        )
    }

    @Test fun radioCountriesHaveLabelsEnUrParity() {
        assertEquals(30, RadioCountries.list.size)
        assertEquals("PK", RadioCountries.list.first().code)
        val en = res("values/strings.xml")
        val ur = res("values-ur/strings.xml")
        // Exact key parity (sets; file order
        // differs historically in places).
        assertEquals(
            stringKeys(en).toSet(), stringKeys(ur).toSet(),
        )
        assertEquals(stringKeys(en).size, stringKeys(ur).size)
        for (country in RadioCountries.list) {
            val key = "radio_country_" +
                country.code.lowercase()
            assertTrue(stringValue(en, key).isNotBlank())
            assertTrue(stringValue(ur, key).isNotBlank())
        }
        // Urdu labels are Urdu script, not Latin copies.
        assertEquals("پاکستان", stringValue(ur, "radio_country_pk"))
        val tools = source("ui/ToolsStudioNewScreens.kt")
        assertTrue(tools.contains("stringResource(country.labelRes)"))
        assertTrue(tools.contains("stringResource(pakistan.labelRes)"))
        assertFalse(tools.contains("Text(country.name"))
    }

    // ---- Core 10: sleep + Preview ----

    @Test fun sleepFinishTrackLabelEverywhere() {
        val now = source("ui/NowPlayingScreen.kt")
        assertTrue(
            now.split("sleep_combined_label").size - 1 >= 2,
        )
        val components = source("ui/Components.kt")
        assertTrue(components.contains("sleepFinishTrack"))
        assertTrue(components.contains("sleep_combined_label"))
        assertTrue(components.contains("sleep_finish_track_short"))
        val bottom = source("ui/MainBottomBar.kt")
        assertTrue(bottom.contains("sleepFinishTrack = sleepFinishTrack"))
        val main = source("MainActivity.kt")
        assertTrue(main.contains("sleepFinishTrack = sleepFinishTrack"))
    }

    @Test fun previewVisibleSkipButtons() {
        val preview = source("ui/PreviewScreen.kt")
        assertTrue(preview.contains("Icons.Filled.Replay10"))
        assertTrue(preview.contains("Icons.Filled.Forward10"))
        assertTrue(preview.contains("SeekSkipPolicy.back("))
        assertTrue(preview.contains("SeekSkipPolicy.forward("))
        assertTrue(preview.contains("enabled = durationMs > 0"))
        assertTrue(preview.contains("Modifier.size(56.dp)"))
    }

    // ---- Enhancement 1: notification ----

    @Test fun notificationCancelOnlyActiveLane() {
        assertTrue(
            NotificationCancelPolicy.songCancelShown(
                com.offerpk.musicdownloader.download
                    .DownloadQueue.ShownKind.ACTIVE,
            ),
        )
        assertFalse(
            NotificationCancelPolicy.songCancelShown(
                com.offerpk.musicdownloader.download
                    .DownloadQueue.ShownKind.QUEUED,
            ),
        )
        assertFalse(
            NotificationCancelPolicy.songCancelShown(null),
        )
        assertTrue(
            NotificationCancelPolicy.podcastCancelShown("ep1"),
        )
        assertFalse(
            NotificationCancelPolicy.podcastCancelShown(null),
        )
        assertTrue(
            NotificationCancelPolicy.updaterCancelShown(true),
        )
        assertFalse(
            NotificationCancelPolicy.updaterCancelShown(false),
        )
        val service = source("download/DownloadService.kt")
        assertTrue(service.contains("pc_status_queued"))
        assertTrue(service.contains("podcastQueuedOnly"))
    }

    // ---- Enhancements 2+3: lyrics + headings ----

    @Test fun lyricsScrollWeightAndHeadings() {
        val lyrics = source("ui/LyricsSheet.kt")
        assertTrue(lyrics.contains(".verticalScroll(rememberScrollState())"))
        assertTrue(lyrics.contains("FontWeight.ExtraBold"))
        assertTrue(lyrics.contains("FontWeight.SemiBold"))
        assertTrue(lyrics.contains("heading()"))
        val preview = source("ui/PreviewScreen.kt")
        assertTrue(preview.contains("heading()"))
        val autodj = source("ui/AutoDjScreen.kt")
        assertTrue(
            autodj.split("heading()").size - 1 >= 5,
        )
    }

    // ---- Enhancement 4: locale ----

    @Test fun reminderAmPmFollowsLocale() {
        assertEquals(
            "9:00 AM",
            reminderTimeLabel(9 * 60, Locale.US),
        )
        assertEquals(
            "9:00 PM",
            reminderTimeLabel(21 * 60, Locale.US),
        )
        assertEquals(
            "12:00 AM",
            reminderTimeLabel(0, Locale.US),
        )
        val podcast = source("ui/PodcastScreen.kt")
        // retry_at now carries the effective locale.
        val retry = podcast.substringAfter("pc_subs_retry_at")
            .take(500)
        assertTrue(retry.contains("EffectiveAppLanguage"))
        val eq = source("ui/EqualizerScreen.kt")
        assertEquals(
            2,
            eq.split("EffectiveAppLanguage.locale()")
                .size - 1,
        )
    }

    // ---- Enhancement 5: Urdu Batch H ----

    @Test fun urduBatchHNoLatinUiWords() {
        val ur = res("values-ur/strings.xml")
        val checks = mapOf(
            "library_autosort_preview" to listOf("Songs", "Naat", "Qawwali"),
            "ai_home_desc" to listOf("Songs", "Qawwali"),
            "default100_already" to listOf("Library"),
            "default100_no_match" to listOf("Search"),
            "ai_downloads_expand" to listOf("Downloads"),
            "tools_8d_sub" to listOf("Now Playing"),
            "ai_reason_off" to listOf("Settings"),
            "surround_8d_note" to
                listOf("bass", "reverb", "Headphone", "speaker"),
            "surround_8d_mono_note" to
                listOf("Mono", "bass", "reverb", "surround"),
            "pc_ai_cap_reached" to listOf("Skip"),
            "ai_tombstone_noise_label" to listOf("Live/Cover"),
        )
        for ((key, banned) in checks) {
            val value = stringValue(ur, key)
            for (word in banned) {
                assertFalse("$key still has $word", word in value)
            }
        }
        // Folder literal stays truthful.
        assertTrue(
            "MovedDuplicates" in
                stringValue(ur, "health_moved_title"),
        )
    }
}
