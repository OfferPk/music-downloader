package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.playback.CarBrowseNotifyPolicy
import com.offerpk.musicdownloader.playback.EXTRA_OPEN_NOW_PLAYING
import com.offerpk.musicdownloader.ui.LibrarySearchText
import com.offerpk.musicdownloader.ui.VoiceListeningSession
import com.offerpk.musicdownloader.widget.NowPlayingWidgetPolicy
import com.offerpk.musicdownloader.widget.NowPlayingWidgetState
import com.offerpk.musicdownloader.widget.WidgetCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v4.44 slice C: notification/widget Now Playing, voice
 * dispose resume, NFKC search fold + frozen result order,
 * widget language force-render, Android Auto browse
 * notify, CarMode file checks off the main thread.
 */
class AsalGapsV444SliceCTest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
            File("app/src/main/java/com/offerpk/musicdownloader/$rel"),
            File("../app/src/main/java/com/offerpk/musicdownloader/$rel"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $rel")
    }

    private fun song(
        id: Long,
        title: String,
        category: String = "SONGS",
        isFavourite: Boolean = false,
        playCount: Int = 0,
    ) = Song(
        id = id,
        videoId = "video$id",
        title = title,
        uploader = "Artist",
        durationSec = 180,
        filePath = "/tmp/$id.mp3",
        thumbnailPath = null,
        dateAdded = id,
        category = category,
        isFavourite = isFavourite,
        playCount = playCount,
    )

    // ---- Item 9: Now Playing open target ----

    @Test fun widgetBodyOpensPlayerOnlyWithLiveState() {
        assertFalse(
            NowPlayingWidgetPolicy.bodyOpensNowPlaying(null),
        )
        val live = NowPlayingWidgetState(
            mediaId = "1",
            title = "Dil",
            artist = "Artist",
            category = WidgetCategory.SONGS,
            isPlaying = true,
            hasNext = true,
            hasPrevious = false,
            artworkUri = null,
        )
        assertTrue(
            NowPlayingWidgetPolicy.bodyOpensNowPlaying(live),
        )
        assertEquals(
            "com.offerpk.musicdownloader.extra.OPEN_NOW_PLAYING",
            EXTRA_OPEN_NOW_PLAYING,
        )
    }

    @Test fun sessionActivityAndWidgetWiring() {
        val service = source("playback/PlaybackService.kt")
        assertTrue(service.contains(".setSessionActivity("))
        assertTrue(service.contains("EXTRA_OPEN_NOW_PLAYING"))
        val widget = source("widget/NowPlayingWidgetProvider.kt")
        assertTrue(widget.contains("bodyOpensNowPlaying(state)"))
        assertTrue(
            widget.contains("putExtra(EXTRA_OPEN_NOW_PLAYING, true)"),
        )
        val main = source("MainActivity.kt")
        assertTrue(main.contains("handleNowPlayingIntent(intent)"))
        assertTrue(main.contains("showNowPlaying = true"))
    }

    // ---- Item 10: voice exactly-once end ----

    @Test fun voiceSessionEndsExactlyOnce() {
        val session = VoiceListeningSession()
        // End without begin: no resume is owed.
        assertFalse(session.end())
        assertTrue(session.begin())
        // Double begin (double tap) cannot stack sessions.
        assertFalse(session.begin())
        assertTrue(session.isActive)
        // Dispose-while-listening ends it once...
        assertTrue(session.end())
        // ...and a stale result/error after dispose, or a
        // second dispose, can never end (resume) again.
        assertFalse(session.end())
        assertFalse(session.isActive)
        // A fresh listen after that works normally.
        assertTrue(session.begin())
        assertTrue(session.end())
    }

    @Test fun voiceDisposeAndStartFailureWiring() {
        val voice = source("ui/VoiceControl.kt")
        // Dispose ends the session and restores music.
        assertTrue(
            voice.contains("if (session.end()) latestEnd(null)"),
        )
        // Start failure: runCatching + generic error + end.
        assertTrue(
            voice.contains("runCatching { speech.startListening(intent) }"),
        )
        assertTrue(voice.contains("R.string.voice_error_generic"))
        // Stale callbacks are dropped.
        assertTrue(
            voice.contains("if (!session.end()) return"),
        )
    }

    // ---- Enh4: NFKC fold ----

    @Test fun stylizedFullwidthAndPresentationFormsMatch() {
        // 𝗗𝗶𝗹 mathematical bold, Ｄｉｌ fullwidth.
        assertEquals("dil", LibrarySearchText.normalize("𝗗𝗶𝗹"))
        assertEquals("dil", LibrarySearchText.normalize("Ｄｉｌ"))
        // ﻧﻌﺖ Arabic presentation forms fold to نعت.
        assertEquals(
            "نعت",
            LibrarySearchText.normalize("ﻧﻌﺖ"),
        )
        // Stylized title found by a plain query, and a
        // plain title by a stylized query.
        val stylized = song(1, "𝗗𝗶𝗹 Se")
        assertTrue(
            LibrarySearchText.matches(
                stylized, LibrarySearchText.tokens("dil"),
            ),
        )
        val plain = song(2, "Dil Se")
        assertTrue(
            LibrarySearchText.matches(
                plain, LibrarySearchText.tokens("𝗱𝗶𝗹"),
            ),
        )
        val naat = song(3, "ﻧﻌﺖ شریف", category = "NAAT")
        assertTrue(
            LibrarySearchText.matches(
                naat, LibrarySearchText.tokens("نعت"),
            ),
        )
        // Stored titles are never rewritten by matching.
        assertEquals("𝗗𝗶𝗹 Se", stylized.title)
        assertEquals("ﻧﻌﺖ شریف", naat.title)
    }

    @Test fun nfkcHighlightSpansMapToOriginal() {
        // Whole stylized word: three surrogate pairs.
        val stylized = "𝗗𝗶𝗹 Se"
        val ranges = LibrarySearchText.highlightRanges(
            stylized, "dil",
        )
        assertEquals(1, ranges.size)
        assertEquals(0, ranges[0].start)
        assertEquals(6, ranges[0].endExclusive)
        assertEquals(
            "𝗗𝗶𝗹",
            stylized.substring(
                ranges[0].start, ranges[0].endExclusive,
            ),
        )
        // Ligature expansion: "fi" paints only the ﬁ.
        val ligature = "ﬁle"
        val fiRanges = LibrarySearchText.highlightRanges(
            ligature, "fi",
        )
        assertEquals(1, fiRanges.size)
        assertEquals(0, fiRanges[0].start)
        assertEquals(1, fiRanges[0].endExclusive)
        // Presentation forms paint the stored glyphs.
        val presentation = "ﻧﻌﺖ شریف"
        val urduRanges = LibrarySearchText.highlightRanges(
            presentation, "نعت",
        )
        assertEquals(1, urduRanges.size)
        assertEquals(
            "ﻧﻌﺖ",
            presentation.substring(
                urduRanges[0].start, urduRanges[0].endExclusive,
            ),
        )
    }

    @Test fun nfkcMatchKeepsCategoryScopeStrict() {
        // The fold widens spelling, never sections: a
        // stylized Naat title in the Naat scope is not a
        // Songs result, and vice versa.
        val songsScope = listOf(song(1, "𝗗𝗶𝗹 Se", "SONGS"))
        val naatScope = listOf(
            song(2, "𝗗𝗶𝗹 Se", "NAAT"),
        )
        val tokens = LibrarySearchText.tokens("dil")
        assertEquals(
            listOf(1L),
            songsScope.filter {
                LibrarySearchText.matches(it, tokens)
            }.map { it.id },
        )
        assertEquals(
            listOf(2L),
            naatScope.filter {
                LibrarySearchText.matches(it, tokens)
            }.map { it.id },
        )
    }

    @Test fun searchOrderFreezeWiring() {
        val vm = source("search/SearchViewModel.kt")
        // Stats merge keeps the generation; a new search
        // gets a fresh one.
        assertTrue(vm.contains("shown.copy(results = current)"))
        assertTrue(vm.contains("generation = ++searchGeneration"))
        val screen = source("ui/SearchScreen.kt")
        assertTrue(screen.contains("applyFrozenOrder("))
        assertTrue(screen.contains("frozenOrderKey"))
    }

    // ---- Enh5: widget language, Auto notify, Car IO ----

    @Test fun widgetForceRenderWiring() {
        val bridge = source("widget/NowPlayingWidgetProvider.kt")
        assertTrue(bridge.contains("fun forceRender(context: Context)"))
        // The ordinary publish guard is intact.
        assertTrue(
            bridge.contains(
                "if (!NowPlayingWidgetPolicy.shouldUpdate(state, next)) return",
            ),
        )
        val download = source("ui/DownloadScreen.kt")
        assertTrue(
            download.contains(".forceRender(languageContext)"),
        )
        val backup = source("ui/NetworkBackupSection.kt")
        assertTrue(backup.contains(".forceRender(context)"))
    }

    @Test fun carBrowseNotifyPolicy() {
        val nodes = CarBrowseNotifyPolicy.nodesToNotify(
            rootId = "root",
            sectionNodeIds = listOf("section:SONGS"),
            sectionChildNodeIds = listOf(
                "section-all:SONGS", "root",
            ),
            libraryNodeIds = listOf("library:5"),
        )
        assertEquals(
            listOf(
                "root", "section:SONGS",
                "section-all:SONGS", "library:5",
            ),
            nodes,
        )
        // Playback bookkeeping alone is not a browse
        // change; a favourite toggle is.
        val before = CarBrowseNotifyPolicy.songFingerprints(
            listOf(song(1, "Dil", playCount = 3)),
        )
        val played = CarBrowseNotifyPolicy.songFingerprints(
            listOf(song(1, "Dil", playCount = 4)),
        )
        assertEquals(before, played)
        val favourited = CarBrowseNotifyPolicy.songFingerprints(
            listOf(song(1, "Dil", isFavourite = true)),
        )
        assertNotEquals(before, favourited)
        val service = source("playback/PlaybackService.kt")
        assertTrue(service.contains("notifyChildrenChanged("))
        assertTrue(service.contains("scheduleBrowseNotify()"))
        assertTrue(
            service.contains("getLibrariesWithCounts()"),
        )
    }

    @Test fun carModeFileChecksOffMainThread() {
        val car = source("ui/CarModeScreen.kt")
        assertTrue(
            car.contains("kotlinx.coroutines.Dispatchers.IO"),
        )
        assertTrue(car.contains("checkingTracks"))
        assertTrue(car.contains("R.string.car_checking_tracks"))
        // Previous list stays while rechecking: the state
        // is only replaced when the IO result lands.
        assertTrue(car.contains("playableSongs = kotlinx"))
    }
}
