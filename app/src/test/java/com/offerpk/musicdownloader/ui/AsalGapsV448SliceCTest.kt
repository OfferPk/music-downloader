package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.widget.NowPlayingWidgetPolicy
import com.offerpk.musicdownloader.widget.WidgetCategory
import com.offerpk.musicdownloader.widget.WidgetNextLabel
import com.offerpk.musicdownloader.widget.WidgetPlayLabel
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.48 slice C asal gaps: Core 7 app language reaches
 * PlaybackService / DownloadService (Android Auto +
 * notifications), Core 8 Preview buffering truth, Core 9
 * Resume truth on widget / podcast / preview + widget
 * disabled Next name, Core 10 Car Mode shuffle state
 * with exact-order truth, Enh3 widget compact threshold
 * 301-355dp, Enh4 World Radio entry one TalkBack stop.
 * Categories never mix; download/updater/library logic
 * untouched. EN/UR parity exact, Urdu aap-form.
 */
class AsalGapsV448SliceCTest {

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

    // ---- Core 7: language reaches both services ----

    @Test
    fun bothServicesWrapAppLanguage() {
        for (rel in listOf(
            "playback/PlaybackService.kt",
            "download/DownloadService.kt",
        )) {
            val src = source(rel)
            assertTrue(
                "$rel wraps attachBaseContext",
                src.contains("override fun attachBaseContext"),
            )
            assertTrue(
                "$rel uses AppLanguageContext.wrap",
                src.contains("AppLanguageContext.wrap(newBase)"),
            )
        }
        // Android Auto labels + media notification read
        // through the wrapped service context.
        val playback = source("playback/PlaybackService.kt")
        assertTrue(playback.contains("getString(R.string.auto_section_all"))
        assertTrue(playback.contains("getString(R.string.pc_stop)"))
        // Download notification + channels likewise.
        val download = source("download/DownloadService.kt")
        assertTrue(
            download.contains(
                "getString(R.string.notif_downloads_channel)",
            ),
        )
    }

    // ---- Core 8: Preview buffering truth ----

    @Test
    fun previewBufferingSpinnerStateAndLive() {
        val preview = source("ui/PreviewScreen.kt")
        assertTrue(preview.contains("isBuffering: Boolean = false"))
        assertTrue(preview.contains("CircularProgressIndicator("))
        assertTrue(
            preview.contains("stateDescription =\n                                    bufferingLabel") ||
                preview.contains("stateDescription ="),
        )
        assertTrue(preview.contains("R.string.playback_buffering"))
        assertTrue(preview.contains("LiveStatusText("))
        // The caller feeds the real playback state.
        val main = source("MainActivity.kt")
        assertTrue(
            main.contains(
                ".isBuffering(playbackStateNow)",
            ),
        )
    }

    // ---- Core 9: Resume truth ----

    @Test
    fun resumeOnlyPastTheStart() {
        // Playing intent always names Pause (tap pauses),
        // buffering included.
        assertEquals(
            PlayPauseLabelKind.PAUSE,
            PlaybackLabelPolicy.playPauseLabel(true, 0L),
        )
        assertEquals(
            PlayPauseLabelKind.PAUSE,
            PlaybackLabelPolicy.playPauseLabel(true, 60_000L),
        )
        // Paused part-way names Resume.
        assertEquals(
            PlayPauseLabelKind.RESUME,
            PlaybackLabelPolicy.playPauseLabel(false, 1_000L),
        )
        assertEquals(
            PlayPauseLabelKind.RESUME,
            PlaybackLabelPolicy.playPauseLabel(false, 95_000L),
        )
        // Not really started yet names Play, never Resume.
        assertEquals(
            PlayPauseLabelKind.PLAY,
            PlaybackLabelPolicy.playPauseLabel(false, 0L),
        )
        assertEquals(
            PlayPauseLabelKind.PLAY,
            PlaybackLabelPolicy.playPauseLabel(false, 999L),
        )
        assertEquals(
            PlayPauseLabelKind.PLAY,
            PlaybackLabelPolicy.playPauseLabel(false, -5L),
        )
    }

    @Test
    fun previewAndPodcastUseResumePolicy() {
        for (rel in listOf(
            "ui/PreviewScreen.kt",
            "ui/PodcastScreen.kt",
        )) {
            val src = source(rel)
            assertTrue(
                "$rel uses PlaybackLabelPolicy",
                src.contains("PlaybackLabelPolicy.playPauseLabel("),
            )
            assertTrue(
                "$rel can name Resume",
                src.contains("R.string.content_resume"),
            )
        }
    }

    @Test
    fun widgetPlayFaceIsResumeAndNextNamesItself() {
        val paused = NowPlayingWidgetPolicy.stateFor(
            mediaId = "42",
            title = "Track",
            artist = "Artist",
            categoryExtra = "SONGS",
            isPlaying = false,
            // v4.49 Enh5: Resume needs the service's
            // isResume boolean (paused past one second).
            isResume = true,
            hasNext = false,
            hasPrevious = true,
            artworkUri = null,
            queueSize = 3,
            playerIdle = false,
        )!!
        assertEquals(
            WidgetCategory.SONGS, paused.category,
        )
        // Live paused session past one second: Resume.
        assertEquals(
            WidgetPlayLabel.RESUME,
            NowPlayingWidgetPolicy.playLabel(paused),
        )
        // Empty face: plain Play (disabled, resumes nothing).
        assertEquals(
            WidgetPlayLabel.PLAY,
            NowPlayingWidgetPolicy.playLabel(null),
        )
        // Playing wears the Pause face; play label unused.
        assertEquals(
            WidgetPlayLabel.PLAY,
            NowPlayingWidgetPolicy.playLabel(
                paused.copy(isPlaying = true),
            ),
        )
        // Disabled Next says so; enabled Next is Next.
        assertEquals(
            WidgetNextLabel.NO_NEXT,
            NowPlayingWidgetPolicy.nextLabel(hasNext = false),
        )
        assertEquals(
            WidgetNextLabel.NEXT,
            NowPlayingWidgetPolicy.nextLabel(hasNext = true),
        )
        val provider = source(
            "widget/NowPlayingWidgetProvider.kt",
        )
        assertTrue(provider.contains("R.string.v448c_widget_resume"))
        assertTrue(provider.contains("R.string.v448c_widget_no_next"))
        assertTrue(provider.contains("setNextFace(views, localized, state.hasNext)"))
        assertTrue(provider.contains("setNextFace(views, localized, hasNext = false)"))
    }

    // ---- Core 10: Car shuffle state, exact-order truth ----

    @Test
    fun carShowsShuffleStateWithExactOrderTruth() {
        val car = source("ui/CarModeScreen.kt")
        assertTrue(car.contains("shuffleEnabled: Boolean = false"))
        assertTrue(car.contains("R.string.v448c_car_shuffle_on"))
        assertTrue(car.contains("R.string.v448c_car_shuffle_off"))
        assertTrue(
            car.contains(
                "R.string.v448c_car_shuffle_exact_order",
            ),
        )
        // Read-only indicator: no toggle wired to shuffle
        // on this screen (exact order stays the design).
        assertFalse(car.contains("onToggleShuffle"))
        val main = source("MainActivity.kt")
        assertTrue(main.contains("shuffleEnabled = shuffleEnabled,"))
    }

    // ---- Enh3: widget compact threshold 301-355dp ----

    @Test
    fun widgetCompactCoversTheSliverWidths() {
        assertEquals(
            355, NowPlayingWidgetPolicy.COMPACT_MAX_WIDTH_DP,
        )
        // Unknown width keeps the full layout, as before.
        assertFalse(NowPlayingWidgetPolicy.isCompactWidth(0))
        // Required probes: 300 / 320 / 360.
        assertTrue(NowPlayingWidgetPolicy.isCompactWidth(300))
        assertTrue(NowPlayingWidgetPolicy.isCompactWidth(320))
        assertFalse(NowPlayingWidgetPolicy.isCompactWidth(360))
        // The whole former sliver band is compact now.
        assertTrue(NowPlayingWidgetPolicy.isCompactWidth(301))
        assertTrue(NowPlayingWidgetPolicy.isCompactWidth(355))
        assertFalse(NowPlayingWidgetPolicy.isCompactWidth(356))
        assertFalse(NowPlayingWidgetPolicy.isCompactWidth(520))
    }

    // ---- Enh4: World Radio entry, one TalkBack stop ----

    @Test
    fun worldRadioEntryIsOneTalkBackStop() {
        val src = source("ui/ToolsStudioNewScreens.kt")
        val card = src.substringAfter("fun WorldRadioEntryCard(")
            .substringBefore("fun LiveRadioSection(")
        assertTrue(card.contains("semantics(mergeDescendants = true)"))
        assertTrue(
            card.contains(
                "contentDescription = title + \". \" + subtitle",
            ),
        )
        // Emoji + chevron silent: two clearAndSetSemantics
        // inside the card (decoration only).
        assertEquals(
            2,
            card.split("clearAndSetSemantics {}").size - 1,
        )
    }

    // ---- Strings: EN/UR parity, Urdu script aap-form ----

    @Test
    fun newStringsHaveEnUrParity() {
        val en = res("values/strings.xml")
        val ur = res("values-ur/strings.xml")
        val names = listOf(
            "v448c_widget_resume",
            "v448c_widget_no_next",
            "v448c_car_shuffle_on",
            "v448c_car_shuffle_off",
            "v448c_car_shuffle_exact_order",
        )
        for (name in names) {
            assertTrue("EN $name", en.contains("name=\"$name\""))
            assertTrue("UR $name", ur.contains("name=\"$name\""))
        }
        // Salees Urdu script, aap-form, no Roman Urdu.
        assertTrue(ur.contains("وہیں سے چلائیں"))
        assertTrue(ur.contains("اگلا ٹریک نہیں ہے"))
        assertTrue(ur.contains("جو آپ کو نظر آ رہی ہے"))
    }
}
