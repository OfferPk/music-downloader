package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.playback.CarControlSizes
import com.offerpk.musicdownloader.playback.CarStreamFacePolicy
import com.offerpk.musicdownloader.playback.CarStreamKind
import com.offerpk.musicdownloader.playback.PLAYBACK_RESUME_MIN_POSITION_MS
import com.offerpk.musicdownloader.playback.PlaybackTapDestination
import com.offerpk.musicdownloader.playback.PlaybackTapRoutingPolicy
import com.offerpk.musicdownloader.widget.NowPlayingWidgetPolicy
import com.offerpk.musicdownloader.widget.WidgetCategory
import com.offerpk.musicdownloader.widget.WidgetPlayLabel
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.49 slice C asal gaps: Core 10 widget/notification
 * tap routing (library song to Now Playing, podcast to
 * the Podcast tab, radio to the radio section, preview
 * unchanged, no "no song" dead-end) + Car Mode stream
 * face (name, Podcast/Radio label, big pause/resume,
 * never "Nothing playing" over a stream, Play-list
 * still clearly labelled), Enh4 widget live radio
 * category, Enh5 Resume label truth on Now Playing /
 * Mini / Car / widget. Categories never mix; library,
 * signing and download logic untouched. EN/UR parity
 * exact, Urdu salees aap-form.
 */
class AsalGapsV449SliceCTest {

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

    // ---- Core 10: tap routing by media-id proof ----

    @Test
    fun tapDestinationFollowsTheMediaId() {
        assertEquals(
            PlaybackTapDestination.NOW_PLAYING,
            PlaybackTapRoutingPolicy
                .destinationForMediaId("42"),
        )
        assertEquals(
            PlaybackTapDestination.PODCAST,
            PlaybackTapRoutingPolicy
                .destinationForMediaId("podcast:abc123"),
        )
        assertEquals(
            PlaybackTapDestination.RADIO,
            PlaybackTapRoutingPolicy
                .destinationForMediaId("radio:uuid-1"),
        )
        assertEquals(
            PlaybackTapDestination.RADIO,
            PlaybackTapRoutingPolicy
                .destinationForMediaId("radio:url-123"),
        )
        // Preview unchanged: its own screen.
        assertEquals(
            PlaybackTapDestination.PREVIEW,
            PlaybackTapRoutingPolicy
                .destinationForMediaId("preview:xyz"),
        )
        // Unprovable ids open the app only — never a
        // guessed player, never the "no song" dead-end.
        for (id in listOf(null, "", "  ", "section:SONGS",
            "library:3", "unknown:1")) {
            assertEquals(
                "id=$id",
                PlaybackTapDestination.APP,
                PlaybackTapRoutingPolicy
                    .destinationForMediaId(id),
            )
        }
    }

    @Test
    fun tapDestinationExtraRoundTripsExactly() {
        for (destination in PlaybackTapDestination.entries) {
            assertEquals(
                destination,
                PlaybackTapRoutingPolicy.parseExtra(
                    destination.extraValue,
                ),
            )
        }
        assertNull(PlaybackTapRoutingPolicy.parseExtra(null))
        assertNull(PlaybackTapRoutingPolicy.parseExtra(""))
        assertNull(
            PlaybackTapRoutingPolicy.parseExtra("podcasts"),
        )
        assertNull(
            PlaybackTapRoutingPolicy.parseExtra("NOW_PLAYING"),
        )
    }

    @Test
    fun reconcileTrustsColdStartAndLiveEvidence() {
        fun reconcile(
            destination: PlaybackTapDestination,
            song: Boolean = false,
            podcast: Boolean = false,
            radio: Boolean = false,
            preview: Boolean = false,
        ) = PlaybackTapRoutingPolicy.reconcile(
            destination, song, podcast, radio, preview,
        )
        // Cold start: nothing known live, the explicit
        // destination stands for every face.
        for (destination in PlaybackTapDestination.entries) {
            assertEquals(destination, reconcile(destination))
        }
        // Own face live: destination stands.
        assertEquals(
            PlaybackTapDestination.PODCAST,
            reconcile(
                PlaybackTapDestination.PODCAST,
                podcast = true,
            ),
        )
        assertEquals(
            PlaybackTapDestination.RADIO,
            reconcile(
                PlaybackTapDestination.RADIO, radio = true,
            ),
        )
        assertEquals(
            PlaybackTapDestination.NOW_PLAYING,
            reconcile(
                PlaybackTapDestination.NOW_PLAYING,
                song = true,
            ),
        )
        // Stale tap, another face took over: land on
        // the live face, never "no song".
        assertEquals(
            PlaybackTapDestination.PODCAST,
            reconcile(
                PlaybackTapDestination.NOW_PLAYING,
                podcast = true,
            ),
        )
        assertEquals(
            PlaybackTapDestination.RADIO,
            reconcile(
                PlaybackTapDestination.NOW_PLAYING,
                radio = true,
            ),
        )
        assertEquals(
            PlaybackTapDestination.NOW_PLAYING,
            reconcile(
                PlaybackTapDestination.PODCAST, song = true,
            ),
        )
        assertEquals(
            PlaybackTapDestination.NOW_PLAYING,
            reconcile(
                PlaybackTapDestination.RADIO, song = true,
            ),
        )
        assertEquals(
            PlaybackTapDestination.RADIO,
            reconcile(
                PlaybackTapDestination.PODCAST, radio = true,
            ),
        )
        // A live preview keeps its screen, as before.
        assertEquals(
            PlaybackTapDestination.PREVIEW,
            reconcile(
                PlaybackTapDestination.PODCAST,
                preview = true,
            ),
        )
        assertEquals(
            PlaybackTapDestination.PREVIEW,
            reconcile(
                PlaybackTapDestination.PREVIEW,
                preview = true,
            ),
        )
        // APP never claims a player.
        assertEquals(
            PlaybackTapDestination.APP,
            reconcile(
                PlaybackTapDestination.APP, podcast = true,
            ),
        )
    }

    @Test
    fun widgetBodyDestinationAndSendersAreWired() {
        fun widgetState(mediaId: String) =
            NowPlayingWidgetPolicy.stateFor(
                mediaId = mediaId,
                title = "Title",
                artist = "Artist",
                categoryExtra = "SONGS",
                isPlaying = true,
                hasNext = false,
                hasPrevious = false,
                artworkUri = null,
                queueSize = 1,
                playerIdle = false,
            )
        assertEquals(
            PlaybackTapDestination.NOW_PLAYING,
            NowPlayingWidgetPolicy.bodyDestination(
                widgetState("7"),
            ),
        )
        assertEquals(
            PlaybackTapDestination.PODCAST,
            NowPlayingWidgetPolicy.bodyDestination(
                widgetState("podcast:e1"),
            ),
        )
        assertEquals(
            PlaybackTapDestination.RADIO,
            NowPlayingWidgetPolicy.bodyDestination(
                widgetState("radio:u1"),
            ),
        )
        assertEquals(
            PlaybackTapDestination.PREVIEW,
            NowPlayingWidgetPolicy.bodyDestination(
                widgetState("preview:v1"),
            ),
        )
        assertEquals(
            PlaybackTapDestination.APP,
            NowPlayingWidgetPolicy.bodyDestination(null),
        )
        // Widget provider sends the destination extra
        // with a distinct request code per face.
        val provider = source(
            "widget/NowPlayingWidgetProvider.kt",
        )
        assertTrue(provider.contains("bodyDestination(state)"))
        assertTrue(
            provider.contains(
                "EXTRA_PLAYBACK_TAP_DESTINATION",
            ),
        )
        assertTrue(
            provider.contains("PlaybackTapDestination.PODCAST -> 5"),
        )
        assertTrue(
            provider.contains("PlaybackTapDestination.RADIO -> 6"),
        )
        // PlaybackService session activity follows the
        // live item, re-sent only on a real change.
        val service = source("playback/PlaybackService.kt")
        assertTrue(
            service.contains("sessionActivityPendingIntent("),
        )
        assertTrue(
            service.contains(
                "session.setSessionActivity(",
            ),
        )
        assertTrue(
            service.contains(
                "tapDestination != lastSessionTapDestination",
            ),
        )
        assertTrue(
            service.contains("destinationForMediaId(item?.mediaId)"),
        )
        // MainActivity lands each face: Podcast tab,
        // radio section, Now Playing; preview unchanged.
        val main = source("MainActivity.kt")
        assertTrue(main.contains("handleNowPlayingIntent(intent)"))
        assertTrue(
            main.contains("PlaybackTapRoutingPolicy\n                .reconcile(") ||
                main.contains(".reconcile("),
        )
        assertTrue(main.contains("tab = Tab.PODCAST"))
        assertTrue(
            main.contains("toolsNewTab = ToolsNewTab.RADIO.name"),
        )
        assertTrue(main.contains("showNowPlaying = true"))
        assertTrue(
            main.contains("EXTRA_PLAYBACK_TAP_DESTINATION"),
        )
    }

    // ---- Core 10: Car Mode stream face ----

    @Test
    fun carStreamFaceNamesTheLiveStream() {
        // A current library song wins: no stream face.
        assertNull(
            CarStreamFacePolicy.face(
                hasCurrentSong = true,
                podcastName = "Episode",
                podcastSubtitle = "Show",
                radioName = "Station",
                radioSubtitle = "Pakistan",
            ),
        )
        val podcast = CarStreamFacePolicy.face(
            hasCurrentSong = false,
            podcastName = "  Episode 12 ",
            podcastSubtitle = " ISP Show ",
            radioName = null,
            radioSubtitle = null,
        )!!
        assertEquals(CarStreamKind.PODCAST, podcast.kind)
        assertEquals("Episode 12", podcast.name)
        assertEquals("ISP Show", podcast.subtitle)
        val radio = CarStreamFacePolicy.face(
            hasCurrentSong = false,
            podcastName = null,
            podcastSubtitle = null,
            radioName = "FM 93",
            radioSubtitle = "  ",
        )!!
        assertEquals(CarStreamKind.RADIO, radio.kind)
        assertEquals("FM 93", radio.name)
        assertNull(radio.subtitle)
        // Blank name is still a live face — the screen
        // shows unknown-title words, never "Nothing
        // playing" over a sounding stream.
        val unnamed = CarStreamFacePolicy.face(
            hasCurrentSong = false,
            podcastName = null,
            podcastSubtitle = null,
            radioName = "",
            radioSubtitle = null,
        )!!
        assertEquals(CarStreamKind.RADIO, unnamed.kind)
        assertEquals("", unnamed.name)
        // Widget fallback before the flows sync.
        val fallback = CarStreamFacePolicy.face(
            hasCurrentSong = false,
            podcastName = null,
            podcastSubtitle = null,
            radioName = null,
            radioSubtitle = null,
            widgetKind = CarStreamKind.PODCAST,
            widgetName = "Episode",
            widgetSubtitle = "Show",
        )!!
        assertEquals(CarStreamKind.PODCAST, fallback.kind)
        assertEquals("Episode", fallback.name)
        // Nothing live: no face, "Nothing playing" is
        // the truth then.
        assertNull(
            CarStreamFacePolicy.face(
                hasCurrentSong = false,
                podcastName = null,
                podcastSubtitle = null,
                radioName = null,
                radioSubtitle = null,
            ),
        )
    }

    @Test
    fun carStreamFaceUiIsBigAndPlayListStaysLabelled() {
        val car = source("ui/CarModeScreen.kt")
        assertTrue(car.contains("streamFace: CarStreamFace? = null"))
        assertTrue(car.contains("CarStreamKind.PODCAST"))
        assertTrue(car.contains("CarStreamKind.RADIO"))
        assertTrue(
            car.contains("R.string.v449c_widget_category_radio"),
        )
        assertTrue(
            car.contains("R.string.widget_category_podcast"),
        )
        // Big pause/resume: the 104dp play-button size,
        // well over the 72dp Car minimum, full width so
        // 360dp and landscape both hold it.
        assertTrue(CarControlSizes.PLAY_BUTTON_DP >= 72)
        assertTrue(CarControlSizes.MIN_TOUCH_DP >= 72)
        // End at the nothing-playing card: nested
        // if/else inside the stream face (buffering
        // icon) must not truncate the branch early.
        val streamBranch = car
            .substringAfter("} else if (streamFace != null) {")
            .substringBefore("R.string.car_nothing_playing")
        assertTrue(
            streamBranch.contains("CarControlSizes\n                                .PLAY_BUTTON_DP.dp") ||
                streamBranch.contains("PLAY_BUTTON_DP"),
        )
        assertTrue(streamBranch.contains("onTogglePlayPause"))
        // Play-list remains, clearly labelled, under the
        // stream face — and the nothing-playing card
        // keeps the same shared button.
        assertTrue(streamBranch.contains("CarPlayListButton("))
        // Two call sites (stream face + nothing-playing)
        // plus the shared definition.
        assertEquals(
            3,
            car.split("CarPlayListButton(").size - 1,
        )
        // "Nothing playing" appears exactly once: only
        // when neither song nor stream is live.
        assertEquals(
            1,
            car.split("R.string.car_nothing_playing").size - 1,
        )
        // MainActivity feeds the real live stream.
        val main = source("MainActivity.kt")
        assertTrue(main.contains("CarStreamFacePolicy.face("))
        assertTrue(main.contains("streamFace = carStreamFace"))
        assertTrue(main.contains("positionMs = positionMs"))
        assertTrue(main.contains("podcastName = podcast?.title"))
        assertTrue(main.contains("radioName = radioStation?.name"))
    }

    // ---- Enh4: widget live radio category ----

    @Test
    fun widgetRadioCategoryIsStrictByPrefix() {
        assertEquals(
            WidgetCategory.RADIO,
            NowPlayingWidgetPolicy.categoryFor(
                "radio:uuid-1", "RADIO",
            ),
        )
        // Prefix alone proves it, whatever the extra says.
        assertEquals(
            WidgetCategory.RADIO,
            NowPlayingWidgetPolicy.categoryFor(
                "radio:url-9", "SONGS",
            ),
        )
        assertEquals(
            WidgetCategory.RADIO,
            NowPlayingWidgetPolicy.categoryFor(
                "radio:uuid-1", null,
            ),
        )
        // A library row carrying a RADIO extra is corrupt
        // and reads UNKNOWN, never Live Radio — same
        // strict rule as podcast/preview.
        assertEquals(
            WidgetCategory.UNKNOWN,
            NowPlayingWidgetPolicy.categoryFor("42", "RADIO"),
        )
        assertEquals(
            WidgetCategory.UNKNOWN,
            NowPlayingWidgetPolicy.categoryFor(
                "42", " radio ",
            ),
        )
        // Existing strictness unchanged.
        assertEquals(
            WidgetCategory.UNKNOWN,
            NowPlayingWidgetPolicy.categoryFor("42", "PODCAST"),
        )
        assertEquals(
            WidgetCategory.SONGS,
            NowPlayingWidgetPolicy.categoryFor("42", "SONGS"),
        )
        val provider = source(
            "widget/NowPlayingWidgetProvider.kt",
        )
        assertTrue(
            provider.contains(
                "R.string.v449c_widget_category_radio",
            ),
        )
    }

    // ---- Enh5: Resume label truth everywhere ----

    @Test
    fun resumeLabelNeedsOneSecond() {
        assertEquals(1_000L, PLAYBACK_RESUME_MIN_POSITION_MS)
        assertEquals(
            PLAYBACK_RESUME_MIN_POSITION_MS,
            PlaybackLabelPolicy.RESUME_MIN_POSITION_MS,
        )
        assertEquals(
            PlayPauseLabelKind.PLAY,
            PlaybackLabelPolicy.playPauseLabel(false, 0L),
        )
        assertEquals(
            PlayPauseLabelKind.PLAY,
            PlaybackLabelPolicy.playPauseLabel(false, 999L),
        )
        assertEquals(
            PlayPauseLabelKind.RESUME,
            PlaybackLabelPolicy.playPauseLabel(false, 1_000L),
        )
        assertEquals(
            PlayPauseLabelKind.PAUSE,
            PlaybackLabelPolicy.playPauseLabel(true, 0L),
        )
        // Now Playing, Mini Player and Car Mode all read
        // the policy and can name plain Play.
        val nowPlaying = source("ui/NowPlayingScreen.kt")
        assertTrue(
            nowPlaying.contains(
                "PlaybackLabelPolicy.playPauseLabel(",
            ),
        )
        assertTrue(nowPlaying.contains("R.string.content_play"))
        assertTrue(
            nowPlaying.contains("R.string.content_resume"),
        )
        val components = source("ui/Components.kt")
        assertTrue(
            components.contains(
                "PlaybackLabelPolicy.playPauseLabel(",
            ),
        )
        assertTrue(components.contains("R.string.content_play"))
        val car = source("ui/CarModeScreen.kt")
        assertTrue(
            car.contains("PlaybackLabelPolicy.playPauseLabel("),
        )
        assertTrue(car.contains("R.string.car_play"))
        assertTrue(car.contains("R.string.car_resume"))
        assertTrue(car.contains("positionMs: Long = 0L"))
    }

    @Test
    fun widgetResumeIsOneBooleanNoPositionChurn() {
        fun pausedState(isResume: Boolean) =
            NowPlayingWidgetPolicy.stateFor(
                mediaId = "42",
                title = "Track",
                artist = "Artist",
                categoryExtra = "SONGS",
                isPlaying = false,
                isResume = isResume,
                hasNext = true,
                hasPrevious = false,
                artworkUri = null,
                queueSize = 2,
                playerIdle = false,
            )!!
        // Paused at 0:00: Play. Past one second: Resume.
        assertEquals(
            WidgetPlayLabel.PLAY,
            NowPlayingWidgetPolicy.playLabel(
                pausedState(isResume = false),
            ),
        )
        assertEquals(
            WidgetPlayLabel.RESUME,
            NowPlayingWidgetPolicy.playLabel(
                pausedState(isResume = true),
            ),
        )
        // Playing normalises the boolean off (Pause face),
        // so crossing one second while playing can never
        // churn the widget.
        val playing = NowPlayingWidgetPolicy.stateFor(
            mediaId = "42",
            title = "Track",
            artist = "Artist",
            categoryExtra = "SONGS",
            isPlaying = true,
            isResume = true,
            hasNext = true,
            hasPrevious = false,
            artworkUri = null,
            queueSize = 2,
            playerIdle = false,
        )!!
        assertFalse(playing.isResume)
        // shouldUpdate: identical boolean, no update; a
        // flip is a real visible change, one update.
        assertFalse(
            NowPlayingWidgetPolicy.shouldUpdate(
                pausedState(isResume = true),
                pausedState(isResume = true),
            ),
        )
        assertTrue(
            NowPlayingWidgetPolicy.shouldUpdate(
                pausedState(isResume = false),
                pausedState(isResume = true),
            ),
        )
        // The service sends the boolean, never a position.
        val service = source("playback/PlaybackService.kt")
        assertTrue(service.contains("isResume = !showsPause"))
        assertTrue(
            service.contains(
                "PLAYBACK_RESUME_MIN_POSITION_MS",
            ),
        )
        val widgetState = source(
            "widget/NowPlayingWidgetState.kt",
        )
        assertTrue(widgetState.contains("val isResume: Boolean"))
        assertFalse(widgetState.contains("positionMs"))
    }

    // ---- Strings: EN/UR parity, Urdu script aap-form ----

    @Test
    fun newStringsHaveEnUrParity() {
        val en = res("values/strings.xml")
        val ur = res("values-ur/strings.xml")
        val names = listOf(
            "v449c_widget_category_radio",
            "v449c_widget_summary_playing_a11y",
            "v449c_widget_summary_paused_a11y",
            "v449c_widget_summary_buffering_a11y",
            "v449c_widget_summary_playing_no_artist_a11y",
            "v449c_widget_summary_paused_no_artist_a11y",
            "v449c_widget_summary_buffering_no_artist_a11y",
            "v449c_widget_tap_podcast",
            "v449c_widget_tap_radio",
            "v449c_widget_tap_preview",
        )
        for (name in names) {
            assertTrue("EN $name", en.contains("name=\"$name\""))
            assertTrue("UR $name", ur.contains("name=\"$name\""))
        }
        // Exact labels Chief asked for, salees Urdu.
        assertTrue(
            en.contains(
                "<string name=\"v449c_widget_category_radio\">" +
                    "Live Radio</string>",
            ),
        )
        assertTrue(
            ur.contains(
                "<string name=\"v449c_widget_category_radio\">" +
                    "لائیو ریڈیو</string>",
            ),
        )
        assertTrue(ur.contains("پوڈکاسٹ کھولنے کے لیے دبائیں۔"))
        assertTrue(ur.contains("لائیو ریڈیو کھولنے کے لیے دبائیں۔"))
        // Widget TalkBack tap sentence names the real
        // destination for streams.
        val provider = source(
            "widget/NowPlayingWidgetProvider.kt",
        )
        assertTrue(
            provider.contains("R.string.v449c_widget_tap_podcast"),
        )
        assertTrue(
            provider.contains("R.string.v449c_widget_tap_radio"),
        )
    }
}
