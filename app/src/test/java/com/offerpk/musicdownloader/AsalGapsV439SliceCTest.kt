package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.AppLanguage
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.EffectiveAppLanguage
import com.offerpk.musicdownloader.data.SettingsResetPolicy
import com.offerpk.musicdownloader.download.PublicFileName
import com.offerpk.musicdownloader.playback.CarLabels
import com.offerpk.musicdownloader.playback.CarListKind
import com.offerpk.musicdownloader.ui.DownloadAnchor
import com.offerpk.musicdownloader.ui.DownloadAnchors
import com.offerpk.musicdownloader.ui.SeekBarPolicy
import com.offerpk.musicdownloader.ui.ToolsCatalog
import com.offerpk.musicdownloader.ui.displayArtist
import com.offerpk.musicdownloader.ui.formatSpokenDurationMillis
import com.offerpk.musicdownloader.update.UpdateLogic
import java.io.File
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.39 Slice C: Core 8-10 + Enhancements 1,2,3,5.
 * App language sachai, Car Urdu script, per-filter /
 * queue state, seek setProgress, Urdu derived names,
 * reset door + 15s hoisted undo, selectable text.
 */
class AsalGapsV439SliceCTest {

    private fun source(path: String): String {
        val candidates = listOf(
            File(path),
            File("app/$path"),
            File("../app/$path"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $path")
    }

    private fun mainSource(rel: String): String = source(
        "src/main/java/com/offerpk/musicdownloader/$rel",
    )

    @After
    fun resetLanguage() {
        EffectiveAppLanguage.resetForTest()
    }

    // ---- Core 8: effective app language ----

    @Test
    fun chosenLanguageBeatsPhoneLocale() {
        val englishPhone = Locale.forLanguageTag("en")
        val urduPhone = Locale.forLanguageTag("ur")
        assertTrue(AppLanguage.URDU.isUrdu(englishPhone))
        assertFalse(AppLanguage.ENGLISH.isUrdu(urduPhone))
        // Phone follows the phone exactly.
        assertTrue(AppLanguage.PHONE.isUrdu(urduPhone))
        assertFalse(AppLanguage.PHONE.isUrdu(englishPhone))
        assertEquals(
            "ur",
            AppLanguage.URDU.effectiveLocale(englishPhone).language,
        )
        assertEquals(
            "en",
            AppLanguage.ENGLISH.effectiveLocale(urduPhone).language,
        )
    }

    @Test
    fun formatAndUpdateDefaultsFollowAppLanguage() {
        EffectiveAppLanguage.noteChosen(AppLanguage.URDU)
        assertTrue(EffectiveAppLanguage.isUrdu())
        assertEquals("1 منٹ 23 سیکنڈ", formatSpokenDurationMillis(83_000))
        assertTrue(UpdateLogic.formatBytes(2048).contains("کے بی"))
        EffectiveAppLanguage.noteChosen(AppLanguage.ENGLISH)
        assertFalse(EffectiveAppLanguage.isUrdu())
        assertEquals(
            "1 minute 23 seconds",
            formatSpokenDurationMillis(83_000),
        )
        assertTrue(UpdateLogic.formatBytes(2048).contains("KB"))
        assertEquals("en", EffectiveAppLanguage.languageTag())
    }

    @Test
    fun noPhoneLocaleOutsideAllowList() {
        // Source guard: Locale.getDefault() may live only
        // in the effective-language helper itself (the
        // Phone fallback). Every other reader asks
        // EffectiveAppLanguage. Machine formats keep
        // Locale.US/ROOT and never matched this guard.
        val root = listOf(
            File("src/main/java"),
            File("app/src/main/java"),
        ).first { it.exists() }
        val offenders = root.walkTopDown()
            .filter { it.extension == "kt" }
            .filter { it.name != "AppLanguage.kt" }
            .filter { it.readText().contains("Locale.getDefault()") }
            .map { it.name }
            .toList()
        assertEquals(emptyList<String>(), offenders)
        // The named corners really use the helper.
        assertTrue(
            mainSource("ui/AiUi.kt")
                .contains("EffectiveAppLanguage.isUrdu(context)"),
        )
        assertTrue(
            mainSource("ui/ToolsStudioNewScreens.kt")
                .contains("radioSubTags(") &&
                mainSource("ui/ToolsStudioNewScreens.kt")
                    .contains("EffectiveAppLanguage.isUrdu()"),
        )
        assertTrue(
            mainSource("ui/LyricsSheet.kt")
                .contains("EffectiveAppLanguage.locale().language"),
        )
        assertTrue(
            mainSource("ui/VoiceControl.kt")
                .contains("EffectiveAppLanguage.languageTag()"),
        )
        assertTrue(
            mainSource("widget/NowPlayingWidgetProvider.kt")
                .contains("AppLanguageContext.wrap(context)"),
        )
        // Dates carry the effective locale.
        listOf(
            "ui/Components.kt",
            "ui/DownloadScreen.kt",
            "ui/DownloadsQueueScreen.kt",
            "ui/FacebookScreen.kt",
            "ui/TikTokScreen.kt",
            "ui/NetworkBackupSection.kt",
            "ui/PodcastScreen.kt",
            "ui/SearchScreen.kt",
            "ui/UpdateDialog.kt",
        ).forEach { rel ->
            assertTrue(
                rel,
                Regex("EffectiveAppLanguage\\s*\\.locale\\(\\)")
                    .containsMatchIn(mainSource(rel)),
            )
        }
    }

    // ---- Core 9: Car Mode Urdu script ----

    @Test
    fun carLabelsUrduScriptAapForm() {
        assertEquals("کار موڈ", CarLabels.title.urduScript)
        assertEquals("چلائیں", CarLabels.play.urduScript)
        assertEquals("روکیں", CarLabels.pause.urduScript)
        assertEquals(
            "نعت پسندیدہ",
            CarLabels.listName(
                ContentCategory.NAAT,
                CarListKind.FAVOURITES,
            ).urduScript,
        )
        assertEquals(
            "قوالی دکھائیں",
            CarLabels.sectionTab(ContentCategory.QAWWALI)
                .urduScript,
        )
        assertEquals(
            "گانے چلائیں: Dil",
            CarLabels.playTrack(ContentCategory.SONGS, "Dil")
                .urduScript,
        )
        // Categories stay separate in every script.
        val names = ContentCategory.entries.map {
            CarLabels.sectionName(it).urduScript
        }
        assertEquals(names.size, names.toSet().size)
        // Roman stays for internal voice matching only:
        // the screen never reads or shows it.
        val screen = mainSource("ui/CarModeScreen.kt")
        assertFalse(screen.contains("romanUrdu"))
        assertTrue(screen.contains("label.urduScript"))
        assertTrue(
            screen.contains("EffectiveAppLanguage.isUrdu()"),
        )
        // Sizes/targets unchanged.
        assertTrue(screen.contains("CarControlSizes.MIN_TOUCH_DP"))
        assertTrue(screen.contains("fontSize = 20.sp"))
    }

    // ---- Core 10: state preservation ----

    @Test
    fun podcastPerFilterAndQueueSaveableState() {
        val podcast = mainSource("ui/PodcastScreen.kt")
        assertTrue(podcast.contains("allListState"))
        assertTrue(podcast.contains("unplayedListState"))
        assertTrue(podcast.contains("downloadedListState"))
        assertEquals(
            3,
            Regex("saver = LazyListState.Saver")
                .findAll(podcast).count(),
        )
        assertTrue(
            podcast.contains(
                "PodcastEpisodeFilter.UNPLAYED -> unplayedListState",
            ),
        )
        val queue = mainSource("ui/DownloadsQueueScreen.kt")
        assertTrue(
            queue.contains(
                "var categoryFilter by rememberSaveable",
            ),
        )
        assertTrue(queue.contains("state = queueListState"))
        assertTrue(queue.contains("saver = LazyListState.Saver"))
    }

    // ---- Enh 1: seek setProgress ----

    @Test
    fun seekSetProgressQuantised() {
        // Podcast 15s step, Preview 10s step.
        assertEquals(
            75_000L,
            SeekBarPolicy.accessibilityTargetMs(
                300_000f, 60_000L, 600_000L, stepMs = 15_000L,
            ),
        )
        assertEquals(
            45_000L,
            SeekBarPolicy.accessibilityTargetMs(
                0f + 1f, 60_000L, 600_000L, stepMs = 15_000L,
            ),
        )
        assertEquals(
            70_000L,
            SeekBarPolicy.accessibilityTargetMs(
                300_000f, 60_000L, 600_000L, stepMs = 10_000L,
            ),
        )
        val podcast = mainSource("ui/PodcastScreen.kt")
        assertTrue(podcast.contains("setProgress { requested ->"))
        assertTrue(podcast.contains("stepMs = 15_000L"))
        val preview = mainSource("ui/PreviewScreen.kt")
        assertTrue(preview.contains("setProgress { requested ->"))
        assertTrue(preview.contains("stepMs = 10_000L"))
    }

    // ---- Enh 2: Urdu derived names + unknown artist ----

    @Test
    fun urduStemKeptWithLocalizedSuffix() {
        assertEquals(
            "دل دیوانہ (آہستہ + گونج)",
            PublicFileName.derivedStem(
                "دل دیوانہ", "آہستہ + گونج", "ری مکس",
            ),
        )
        assertEquals(
            "Dil (silence trimmed)",
            PublicFileName.derivedStem(
                "Dil", "silence trimmed", "song",
            ),
        )
        // Nothing file-safe: localized fallback, suffix kept.
        assertEquals(
            "گانا (خاموشی کٹی ہوئی)",
            PublicFileName.derivedStem(
                "///", "خاموشی کٹی ہوئی", "گانا",
            ),
        )
        // Path-dangerous characters never survive.
        val stem = PublicFileName.derivedStem(
            "a/b:c", "x", "song",
        )
        assertFalse(stem.contains("/"))
        assertFalse(stem.contains(":"))
        // Callers use it; the ASCII-strip regex is gone.
        assertFalse(
            mainSource("ui/ToolsStudioNewScreens.kt")
                .contains("[^A-Za-z0-9 ]"),
        )
        assertFalse(
            mainSource("ui/V359Ui.kt").contains("[^A-Za-z0-9 ]"),
        )
        assertTrue(
            mainSource("ui/V359Ui.kt")
                .contains("R.string.file_suffix_silence_trimmed"),
        )
    }

    @Test
    fun unknownArtistDisplayOnly() {
        assertEquals(
            "نامعلوم گلوکار",
            displayArtist("Unknown artist", "نامعلوم گلوکار"),
        )
        assertEquals(
            "نامعلوم گلوکار",
            displayArtist("  ", "نامعلوم گلوکار"),
        )
        assertEquals(
            "Nusrat Fateh Ali Khan",
            displayArtist(
                "Nusrat Fateh Ali Khan", "نامعلوم گلوکار",
            ),
        )
    }

    // ---- Enh 3: reset door/anchor + 15s hoisted undo ----

    @Test
    fun resetSearchDoorAnchorAndUndoWindow() {
        assertEquals(15_000L, SettingsResetPolicy.UNDO_WINDOW_MS)
        val entry = ToolsCatalog.entries
            .first { it.id == "settings_reset" }
        assertEquals(
            DownloadAnchor.SETTINGS_RESET,
            DownloadAnchors.forEntry(entry),
        )
        assertTrue(
            ToolsCatalog.search("reset").any {
                it.id == "settings_reset"
            },
        )
        assertTrue(
            ToolsCatalog.search("ترتیبات").any {
                it.id == "settings_reset"
            },
        )
        val screen = mainSource("ui/DownloadScreen.kt")
        assertTrue(
            screen.contains("DownloadAnchor.SETTINGS_RESET"),
        )
        assertTrue(
            screen.contains(
                "delay(SettingsResetPolicy.UNDO_WINDOW_MS)",
            ),
        )
        // Hoisted: banner renders before the radio card,
        // not down at the reset hub.
        assertTrue(
            screen.indexOf("resetBanner?.let") <
                screen.indexOf("WorldRadioEntryCard("),
        )
    }

    // ---- Enh 5: selectable text + button floor ----

    @Test
    fun lyricsMetadataSelectableAndButtonFloor() {
        val lyrics = mainSource("ui/LyricsSheet.kt")
        assertTrue(lyrics.contains("SelectionContainer {"))
        assertTrue(
            lyrics.contains(
                "private val lyricsButtonModifier = " +
                    "Modifier.heightIn(min = 48.dp)",
            ),
        )
        val metadata = mainSource("ui/MetadataEditorDialog.kt")
        assertTrue(metadata.contains("SelectionContainer {"))
        assertTrue(
            metadata.contains(
                "private val metadataButtonModifier = " +
                    "Modifier.heightIn(min = 48.dp)",
            ),
        )
        // Every TextButton in both files carries the floor.
        listOf(lyrics, metadata).forEach { text ->
            val buttons = Regex("TextButton\\(")
                .findAll(text).count()
            val floored = Regex("ButtonModifier")
                .findAll(text).count()
            assertTrue(floored >= buttons)
        }
    }

    // ---- Strings parity for the new keys ----

    @Test
    fun newStringsEnUrParity() {
        val en = source("src/main/res/values/strings.xml")
        val ur = source("src/main/res/values-ur/strings.xml")
        listOf(
            "tools_settings_reset_sub",
            "file_suffix_silence_trimmed",
            "file_suffix_preview",
            "file_stem_fallback_remix",
            "file_stem_fallback_song",
        ).forEach { name ->
            assertTrue(name, en.contains("name=\"$name\""))
            assertTrue(name, ur.contains("name=\"$name\""))
        }
        assertEquals(
            Regex("<string ").findAll(en).count(),
            Regex("<string ").findAll(ur).count(),
        )
    }
}
