package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.EXTRA_OPEN_DESTINATION
import com.offerpk.musicdownloader.data.NotificationDestination
import com.offerpk.musicdownloader.data.NotificationDestinationPolicy
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.playback.CarAutoDjPolicy
import com.offerpk.musicdownloader.playback.PlayIntentPolicy
import com.offerpk.musicdownloader.playback.VoiceCommand
import com.offerpk.musicdownloader.playback.VoiceCommandParser
import com.offerpk.musicdownloader.playback.VoiceParseResult
import com.offerpk.musicdownloader.ui.QueueCardIdentity
import com.offerpk.musicdownloader.ui.SeekBarPolicy
import com.offerpk.musicdownloader.ui.displayArtist
import com.offerpk.musicdownloader.ui.selectedChipScrollOffset
import com.offerpk.musicdownloader.widget.NowPlayingWidgetPolicy
import com.offerpk.musicdownloader.widget.WidgetAction
import com.offerpk.musicdownloader.widget.WidgetCategory
import com.offerpk.musicdownloader.widget.WidgetCommand
import com.offerpk.musicdownloader.widget.WidgetSummaryKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v4.45 slice C: widget buffering truth, Preview/Podcast
 * seek + artist truth, Car Auto-DJ disabled-with-reason,
 * shared selected-chip row, queue card identity, and
 * notification destinations.
 */
class AsalGapsV445SliceCTest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
            File("app/src/main/java/com/offerpk/musicdownloader/$rel"),
            File("../app/src/main/java/com/offerpk/musicdownloader/$rel"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $rel")
    }

    private fun song(id: Long, category: String) = Song(
        id = id,
        videoId = "video$id",
        title = "Title $id",
        uploader = "Artist",
        durationSec = 180,
        filePath = "/tmp/$id.mp3",
        thumbnailPath = null,
        dateAdded = id,
        category = category,
        isFavourite = false,
        playCount = 0,
    )

    // ---- Core 8: widget buffering truth ----

    private fun widgetState(
        playWhenReady: Boolean,
        playbackState: Int,
        categoryExtra: String? = "SONGS",
    ) = NowPlayingWidgetPolicy.stateFor(
        mediaId = "1",
        title = "Dil",
        artist = "Artist",
        categoryExtra = categoryExtra,
        isPlaying = PlayIntentPolicy.showsPause(
            playWhenReady, playbackState,
        ),
        isBuffering = PlayIntentPolicy.isBuffering(playbackState),
        hasNext = true,
        hasPrevious = false,
        artworkUri = null,
        queueSize = 2,
        playerIdle = playbackState == 1,
    )

    @Test fun bufferingShowsPauseAndTapPauses() {
        // STATE_BUFFERING=2 with play intent: Pause face,
        // tap pauses, summary says buffering.
        val buffering = widgetState(true, 2)!!
        assertTrue(buffering.isPlaying)
        assertTrue(buffering.isBuffering)
        assertEquals(
            WidgetCommand.PAUSE,
            NowPlayingWidgetPolicy.resolve(
                WidgetAction.PLAY_PAUSE, buffering,
            ),
        )
        assertEquals(
            WidgetSummaryKind.BUFFERING,
            NowPlayingWidgetPolicy.summaryKind(buffering),
        )
    }

    @Test fun playingPausedAndPausedBufferingSummaries() {
        val playing = widgetState(true, 3)!!
        assertEquals(
            WidgetSummaryKind.PLAYING,
            NowPlayingWidgetPolicy.summaryKind(playing),
        )
        assertFalse(playing.isBuffering)
        val paused = widgetState(false, 3)!!
        assertEquals(
            WidgetSummaryKind.PAUSED,
            NowPlayingWidgetPolicy.summaryKind(paused),
        )
        assertEquals(
            WidgetCommand.PLAY,
            NowPlayingWidgetPolicy.resolve(
                WidgetAction.PLAY_PAUSE, paused,
            ),
        )
        // Paused while buffering: Play face, Paused summary,
        // buffering normalised off.
        val pausedBuffering = widgetState(false, 2)!!
        assertFalse(pausedBuffering.isPlaying)
        assertFalse(pausedBuffering.isBuffering)
        assertEquals(
            WidgetSummaryKind.PAUSED,
            NowPlayingWidgetPolicy.summaryKind(pausedBuffering),
        )
    }

    @Test fun widgetUnknownNeverSongsAndNoSessionNoPlay() {
        assertEquals(
            WidgetCategory.UNKNOWN,
            widgetState(true, 3, categoryExtra = "???")!!.category,
        )
        assertEquals(
            WidgetCategory.UNKNOWN,
            widgetState(true, 3, categoryExtra = null)!!.category,
        )
        // Zero autoplay: no session, every tap is NONE.
        assertEquals(
            WidgetCommand.NONE,
            NowPlayingWidgetPolicy.resolve(
                WidgetAction.PLAY_PAUSE, null,
            ),
        )
        // Idle player publishes no state at all.
        assertNull(widgetState(true, 1))
    }

    @Test fun widgetPublishAndTapUsePlayIntent() {
        val service = source("playback/PlaybackService.kt")
        assertEquals(
            2,
            service.split("PlayIntentPolicy.showsPause(").size - 1,
        )
        assertEquals(
            2,
            service.split("PlayIntentPolicy.isBuffering(").size - 1,
        )
        val provider = source("widget/NowPlayingWidgetProvider.kt")
        assertTrue(provider.contains("v445c_widget_pause_buffering"))
        assertTrue(provider.contains("v445c_widget_category_unknown"))
        assertTrue(
            provider.contains("v445c_widget_summary_buffering_a11y"),
        )
        assertTrue(
            provider.contains("v445c_widget_summary_paused_a11y"),
        )
    }

    // ---- Core 9: Preview/Podcast seek + artist ----

    @Test fun unknownDurationThumbStartSeekOff() {
        assertEquals(
            0f,
            SeekBarPolicy.thumbValue(null, 10_000L, 0L),
            0f,
        )
        assertEquals(
            0f,
            SeekBarPolicy.thumbValue(9_000f, 10_000L, 0L),
            0f,
        )
        assertFalse(SeekBarPolicy.seekEnabled(0L))
        assertFalse(SeekBarPolicy.seekEnabled(-5L))
        assertEquals(0L, SeekBarPolicy.dragTargetMs(9_000f, 0L))
        assertNull(SeekBarPolicy.remainingMs(10_000L, 0L))
    }

    @Test fun knownDurationBehaviourExact() {
        assertEquals(
            60_000f,
            SeekBarPolicy.thumbValue(null, 60_000L, 180_000L),
            0f,
        )
        assertEquals(
            180_000f,
            SeekBarPolicy.thumbValue(null, 999_000L, 180_000L),
            0f,
        )
        assertTrue(SeekBarPolicy.seekEnabled(180_000L))
        assertEquals(
            180_000L,
            SeekBarPolicy.dragTargetMs(999_000f, 180_000L),
        )
        assertEquals(
            120_000L,
            SeekBarPolicy.remainingMs(60_000L, 180_000L),
        )
    }

    @Test fun artistDisplayLocalizedStoredUntouched() {
        assertEquals(
            "نامعلوم فنکار",
            displayArtist("", "نامعلوم فنکار"),
        )
        assertEquals(
            "نامعلوم فنکار",
            displayArtist("Unknown artist", "نامعلوم فنکار"),
        )
        assertEquals(
            "Real Name",
            displayArtist("Real Name", "نامعلوم فنکار"),
        )
        val preview = source("ui/PreviewScreen.kt")
        val podcast = source("ui/PodcastScreen.kt")
        for (screen in listOf(preview, podcast)) {
            assertTrue(screen.contains("SeekBarPolicy.thumbValue("))
            assertTrue(screen.contains("SeekBarPolicy.rangeEnd("))
            assertTrue(screen.contains("SeekBarPolicy.seekEnabled("))
            assertTrue(screen.contains("SeekBarPolicy.dragTargetMs("))
            assertTrue(
                screen.contains(
                    "v445c_seek_unknown_duration_state",
                ),
            )
            assertTrue(screen.contains("displayArtist("))
            assertFalse(screen.contains("sliderValue"))
        }
    }

    // ---- Core 10: Car Auto-DJ truth ----

    @Test fun carAutoDjDisabledReasons() {
        assertEquals(
            CarAutoDjPolicy.DisabledReason.CHECKING,
            CarAutoDjPolicy.disabledReason(true, 0),
        )
        assertEquals(
            CarAutoDjPolicy.DisabledReason.CHECKING,
            CarAutoDjPolicy.disabledReason(true, 5),
        )
        assertEquals(
            CarAutoDjPolicy.DisabledReason.EMPTY_SECTION,
            CarAutoDjPolicy.disabledReason(false, 0),
        )
        assertNull(CarAutoDjPolicy.disabledReason(false, 1))
    }

    @Test fun carAutoDjPoolOwnSectionUnknownOut() {
        val songs = listOf(
            song(1, "SONGS"),
            song(2, "NAAT"),
            song(3, "QAWWALI"),
            song(4, "???"),
            song(5, ""),
            song(6, "SONGS"),
        )
        assertEquals(
            listOf(1L, 6L),
            CarAutoDjPolicy.pool(songs, ContentCategory.SONGS)
                .map { it.id },
        )
        assertEquals(
            listOf(2L),
            CarAutoDjPolicy.pool(songs, ContentCategory.NAAT)
                .map { it.id },
        )
    }

    @Test fun voiceAutoDjParsesWithSection() {
        assertEquals(
            VoiceParseResult.Command(
                VoiceCommand.StartAutoDj(null),
            ),
            VoiceCommandParser.parse("auto dj chalao"),
        )
        assertEquals(
            VoiceParseResult.Command(
                VoiceCommand.StartAutoDj(ContentCategory.NAAT),
            ),
            VoiceCommandParser.parse("naat auto dj"),
        )
        assertEquals(
            VoiceParseResult.Command(
                VoiceCommand.StartAutoDj(ContentCategory.QAWWALI),
            ),
            VoiceCommandParser.parse("قوالی آٹو ڈی جے"),
        )
        // Negated / destructive still refused first.
        assertTrue(
            VoiceCommandParser.parse("auto dj mat chalao")
                is VoiceParseResult.Refused,
        )
        val car = source("ui/CarModeScreen.kt")
        assertTrue(car.contains("v445c_car_autodj_checking_reason"))
        assertTrue(car.contains("v445c_car_autodj_empty_reason"))
        assertTrue(car.contains("enabled = autoDjReason == null"))
        assertTrue(car.contains("VoiceCommand.StartAutoDj"))
    }

    // ---- Enhancement 3: selected chip visible ----

    @Test fun chipOffsetLogicalRtlSameMath() {
        // Already visible: no move (manual scroll untouched).
        assertEquals(
            0,
            selectedChipScrollOffset(
                chipStartPx = 16, chipEndPx = 116,
                viewportWidthPx = 360, currentScrollPx = 0,
                maxScrollPx = 500, edgePaddingPx = 16,
            ),
        )
        // Off the end: scrolls just enough, edge padding kept.
        assertEquals(
            500 - 360 + 16,
            selectedChipScrollOffset(
                chipStartPx = 400, chipEndPx = 500,
                viewportWidthPx = 360, currentScrollPx = 0,
                maxScrollPx = 500, edgePaddingPx = 16,
            ),
        )
        // Before the visible window: aligns its start.
        assertEquals(
            84,
            selectedChipScrollOffset(
                chipStartPx = 100, chipEndPx = 200,
                viewportWidthPx = 360, currentScrollPx = 300,
                maxScrollPx = 500, edgePaddingPx = 16,
            ),
        )
        // Wider than viewport: start aligned, clamped.
        assertEquals(
            500,
            selectedChipScrollOffset(
                chipStartPx = 600, chipEndPx = 1100,
                viewportWidthPx = 360, currentScrollPx = 0,
                maxScrollPx = 500, edgePaddingPx = 16,
            ),
        )
    }

    @Test fun sharedChipRowReusedEverywhere() {
        val shared = source("ui/SelectedChipScrollRow.kt")
        assertTrue(shared.contains("internal fun SelectedChipScrollRow"))
        assertTrue(shared.contains("handledIndex != selectedIndex"))
        for (rel in listOf(
            "ui/LibraryScreen.kt",
            "ui/LibraryDetailScreen.kt",
            "ui/SearchScreen.kt",
            "ui/DownloadsQueueScreen.kt",
        )) {
            assertTrue(rel, source(rel).contains("SelectedChipScrollRow("))
        }
        // Library keeps its existing rows on the shared row.
        val library = source("ui/LibraryScreen.kt")
        assertTrue(
            library.split("SelectedChipScrollRow(").size - 1 >= 4,
        )
    }

    // ---- Enhancement 4: queue card identity ----

    @Test fun queueKeyIdentityOnlyOccurrenceForDuplicates() {
        val a = QueueCardIdentity.Identity(
            "youtube", "https://x/1", "SONGS", "mp3",
        )
        val b = QueueCardIdentity.Identity(
            "youtube", "https://x/1", "NAAT", "mp3",
        )
        val keys = QueueCardIdentity.keys(listOf(a, b, a))
        assertEquals(3, keys.toSet().size)
        assertNotEquals(keys[0], keys[2])
        // Same identity, same occurrence: same key whatever
        // the status/title/index around it (not inputs).
        assertEquals(keys[0], QueueCardIdentity.key(a, 0))
        // Delimiter forgery cannot collide.
        val forged = QueueCardIdentity.Identity(
            "youtube|3:https://x/1", "", "SONGS", "mp3",
        )
        assertNotEquals(
            QueueCardIdentity.key(a, 0),
            QueueCardIdentity.key(forged, 0),
        )
        // Null category/options differ from empty strings.
        assertNotEquals(
            QueueCardIdentity.key(
                QueueCardIdentity.Identity("o", "u", null, null), 0,
            ),
            QueueCardIdentity.key(
                QueueCardIdentity.Identity("o", "u", "", ""), 0,
            ),
        )
    }

    @Test fun queueTalkBackLabelHasNoUrl() {
        val label = QueueCardIdentity.talkBackLabel(
            title = "Dil Diyan",
            statusLabel = "Downloading",
            sectionLabel = "Songs",
        )
        assertEquals("Dil Diyan. Downloading. Songs", label)
        assertFalse(label.contains("http"))
        assertEquals(
            "Dil Diyan",
            QueueCardIdentity.talkBackLabel("Dil Diyan", "", " "),
        )
        val screen = source("ui/DownloadsQueueScreen.kt")
        assertFalse(screen.contains("-\${it.status}"))
        assertTrue(screen.contains("maxLines = 2"))
        assertTrue(screen.contains("heightIn(min = 48.dp)"))
        assertTrue(screen.contains("downloads_a11y_copy_link"))
    }

    // ---- Enhancement 5: notification destinations ----

    @Test fun destinationParseExactUnknownGeneric() {
        assertEquals(
            NotificationDestination.DOWNLOADS_QUEUE,
            NotificationDestinationPolicy.parse("DOWNLOADS_QUEUE"),
        )
        assertEquals(
            NotificationDestination.PODCAST_TAB,
            NotificationDestinationPolicy.parse(" PODCAST_TAB "),
        )
        assertNull(NotificationDestinationPolicy.parse("downloads_queue"))
        assertNull(NotificationDestinationPolicy.parse("NOPE"))
        assertNull(NotificationDestinationPolicy.parse(null))
        assertNull(NotificationDestinationPolicy.parse(""))
        assertEquals(
            "com.offerpk.musicdownloader.extra.OPEN_DESTINATION",
            EXTRA_OPEN_DESTINATION,
        )
        // Distinct request codes per destination.
        val codes = NotificationDestination.entries
            .map { it.requestCode }
        assertEquals(codes.size, codes.toSet().size)
    }

    @Test fun downloadLaneDestinationsPerLane() {
        assertEquals(
            NotificationDestination.UPDATE_SETTINGS,
            NotificationDestinationPolicy.forDownloadLanes(
                songsPresent = false,
                podcastPresent = false,
                updaterPresent = true,
            ),
        )
        assertEquals(
            NotificationDestination.PODCAST_TAB,
            NotificationDestinationPolicy.forDownloadLanes(
                songsPresent = false,
                podcastPresent = true,
                updaterPresent = false,
            ),
        )
        assertEquals(
            NotificationDestination.DOWNLOADS_QUEUE,
            NotificationDestinationPolicy.forDownloadLanes(
                songsPresent = true,
                podcastPresent = true,
                updaterPresent = true,
            ),
        )
        assertEquals(
            NotificationDestination.DOWNLOADS_QUEUE,
            NotificationDestinationPolicy.forDownloadLanes(
                songsPresent = false,
                podcastPresent = true,
                updaterPresent = true,
            ),
        )
        assertNull(
            NotificationDestinationPolicy.forDownloadLanes(
                songsPresent = false,
                podcastPresent = false,
                updaterPresent = false,
            ),
        )
    }

    @Test fun destinationSendersAndConsumeWiring() {
        val service = source("download/DownloadService.kt")
        assertTrue(service.contains("EXTRA_OPEN_DESTINATION"))
        assertTrue(service.contains("forDownloadLanes("))
        val goal = source("data/ListeningGoalReminderWorker.kt")
        assertTrue(goal.contains("LIBRARY_GOALS"))
        val backup = source("data/AutoBackupWorker.kt")
        assertTrue(backup.contains("BACKUP_SETTINGS"))
        val main = source("MainActivity.kt")
        // Cold start + onNewIntent both consume.
        assertTrue(
            main.split("handleDestinationIntent(intent)").size - 1 >= 2,
        )
        assertTrue(main.contains("NotificationDestination.PODCAST_TAB"))
        assertTrue(main.contains("DownloadAnchor.UPDATE"))
        assertTrue(main.contains("DownloadAnchor.AUTO_BACKUP"))
        assertTrue(main.contains("listeningGoalsLanding()"))
        assertTrue(main.contains("showDownloads = true"))
    }
}
