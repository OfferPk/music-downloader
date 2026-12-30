package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiTagPolicy
import com.offerpk.musicdownloader.data.BookmarkKind
import com.offerpk.musicdownloader.data.BookmarkPolicy
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.TrackBookmark
import com.offerpk.musicdownloader.playback.AiMediaLabelPolicy
import com.offerpk.musicdownloader.playback.VoiceCommand
import com.offerpk.musicdownloader.playback.VoiceCommandParser
import com.offerpk.musicdownloader.playback.VoiceParseResult
import com.offerpk.musicdownloader.playback.VoicePlaybackPolicy
import com.offerpk.musicdownloader.playback.VoiceRefusal
import com.offerpk.musicdownloader.playback.VoiceRepeatMode
import com.offerpk.musicdownloader.ui.MixedSectionLabelPolicy
import com.offerpk.musicdownloader.ui.PlaylistPlayLabelPolicy
import com.offerpk.musicdownloader.ui.SleepLabelPolicy
import com.offerpk.musicdownloader.widget.NowPlayingWidgetPolicy
import com.offerpk.musicdownloader.widget.WidgetCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.50 Slice C asal gaps: voice never plays the
 * wrong content (Core 8), the AI tag reaches Car /
 * widget / Auto / Search (Core 9), a mixed playlist
 * names every row's section (Core 10), and the
 * playlist / sleep / bookmarks labels tell the
 * truth (Enh1/2/5). Pure policies only — no
 * microphone, player or file is touched.
 */
class AsalGapsV450SliceCTest {

    private fun command(raw: String): VoiceCommand {
        val result = VoiceCommandParser.parse(raw)
        assertTrue("$raw -> $result", result is VoiceParseResult.Command)
        return (result as VoiceParseResult.Command).command
    }

    private fun song(
        videoId: String = "vid1",
        category: String = "NAAT",
        isAiDownload: Boolean = false,
    ) = Song(
        videoId = videoId,
        title = "Title",
        uploader = "Artist",
        durationSec = 180L,
        filePath = "/tmp/$videoId.mp3",
        thumbnailPath = null,
        category = category,
        isAiDownload = isAiDownload,
    )

    private fun chapter(
        id: Long,
        positionMs: Long,
        kind: BookmarkKind = BookmarkKind.CHAPTER,
    ) = TrackBookmark(
        id = id,
        songId = 7L,
        positionMs = positionMs,
        title = "Chapter $id",
        kind = kind.name,
        category = "NAAT",
        createdAt = 1_000L,
        updatedAt = 1_000L,
    )

    // ---- Core 8: voice wrong content ----

    @Test fun podcastAndRadioNeverResumeLibrary() {
        assertEquals(
            VoiceCommand.OpenPodcast,
            command("podcast chalao"),
        )
        assertEquals(
            VoiceCommand.OpenPodcast,
            command("podcast kholo"),
        )
        assertEquals(
            VoiceCommand.OpenPodcast,
            command("پوڈکاسٹ چلاؤ"),
        )
        assertEquals(
            VoiceCommand.OpenRadio,
            command("radio chalao"),
        )
        assertEquals(
            VoiceCommand.OpenRadio,
            command("live radio play"),
        )
        assertEquals(
            VoiceCommand.OpenRadio,
            command("ریڈیو چلاؤ"),
        )
        // An explicit pause still pauses.
        assertEquals(
            VoiceCommand.Pause,
            command("podcast band karo"),
        )
        assertEquals(
            VoiceCommand.Pause,
            command("radio roko"),
        )
        // Ducked library music is not resumed under
        // the podcast/radio screen.
        assertFalse(
            VoicePlaybackPolicy.shouldResumeDucked(
                VoiceParseResult.Command(
                    VoiceCommand.OpenPodcast,
                ),
                true,
            ),
        )
        assertFalse(
            VoicePlaybackPolicy.shouldResumeDucked(
                VoiceParseResult.Command(
                    VoiceCommand.OpenRadio,
                ),
                true,
            ),
        )
    }

    @Test fun shuffleRepeatSleepAreRealCommands() {
        assertEquals(
            VoiceCommand.SetShuffle(true),
            command("shuffle chalao"),
        )
        assertEquals(
            VoiceCommand.SetShuffle(false),
            command("shuffle band karo"),
        )
        assertEquals(
            VoiceCommand.SetShuffle(null),
            command("shuffle"),
        )
        assertEquals(
            VoiceCommand.SetRepeat(VoiceRepeatMode.ALL),
            command("repeat chalao"),
        )
        assertEquals(
            VoiceCommand.SetRepeat(VoiceRepeatMode.ONE),
            command("repeat one chalao"),
        )
        assertEquals(
            VoiceCommand.SetRepeat(VoiceRepeatMode.OFF),
            command("repeat band karo"),
        )
        assertEquals(
            VoiceCommand.SetRepeat(null),
            command("repeat"),
        )
        assertEquals(
            VoiceCommand.SleepTimer(minutes = 15),
            command("sleep 15 minute"),
        )
        assertEquals(
            VoiceCommand.SleepTimer(minutes = 30),
            command("sleep tees minute"),
        )
        assertEquals(
            VoiceCommand.SleepTimer(minutes = 15),
            command("sleep ۱۵ minute"),
        )
        assertEquals(
            VoiceCommand.SleepTimer(endOfTrack = true),
            command("sleep end of track"),
        )
        assertEquals(
            VoiceCommand.SleepTimer(endOfTrack = true),
            command("gana khatam honay par band karo"),
        )
        assertEquals(
            VoiceCommand.SleepTimer(cancel = true),
            command("sleep band karo"),
        )
        // No length named: refused, never guessed,
        // and never a plain Play.
        assertEquals(
            VoiceParseResult.Refused(
                VoiceRefusal.UNSUPPORTED,
            ),
            VoiceCommandParser.parse("sleep chalao"),
        )
        assertEquals(
            VoiceParseResult.Refused(
                VoiceRefusal.UNSUPPORTED,
            ),
            VoiceCommandParser.parse("sleep 9999 minute"),
        )
    }

    @Test fun nonStopAndBandBajaAreNotPause() {
        assertEquals(
            VoiceCommand.OpenSection(ContentCategory.QAWWALI),
            command("non stop qawwali"),
        )
        assertEquals(
            VoiceCommand.OpenSection(ContentCategory.QAWWALI),
            command("non stop qawwali chalao"),
        )
        assertEquals(
            VoiceCommand.OpenSection(ContentCategory.NAAT),
            command("nonstop naat chalao"),
        )
        // No section named: refused, not Play/Pause.
        assertEquals(
            VoiceParseResult.Refused(
                VoiceRefusal.UNSUPPORTED,
            ),
            VoiceCommandParser.parse("band baja chalao"),
        )
        assertEquals(
            VoiceParseResult.Refused(
                VoiceRefusal.UNSUPPORTED,
            ),
            VoiceCommandParser.parse("non stop chalao"),
        )
        // An explicit pause outside the phrase pauses.
        assertEquals(
            VoiceCommand.Pause,
            command("band baja band karo"),
        )
        assertEquals(
            VoiceCommand.Pause,
            command("band karo"),
        )
        assertEquals(
            VoiceCommand.Pause,
            command("stop"),
        )
    }

    @Test fun existingVoiceBehaviourKept() {
        assertEquals(VoiceCommand.Play, command("chalao"))
        assertEquals(VoiceCommand.Play, command("play this song"))
        assertEquals(VoiceCommand.Pause, command("roko"))
        assertEquals(VoiceCommand.Next, command("agla gana chalao"))
        assertEquals(
            VoiceCommand.OpenSection(ContentCategory.NAAT),
            command("naat chalao"),
        )
        assertEquals(
            VoiceParseResult.Refused(VoiceRefusal.NEGATED),
            VoiceCommandParser.parse("podcast mat chalao"),
        )
        assertEquals(
            VoiceParseResult.Refused(
                VoiceRefusal.DESTRUCTIVE,
            ),
            VoiceCommandParser.parse("delete podcast"),
        )
    }

    // ---- Core 9: AI tag everywhere ----

    @Test fun aiSubtitlePartsAreExact() {
        assertEquals(
            "Naat • AI • Artist",
            AiMediaLabelPolicy.subtitle(
                "Naat", true, "Artist",
            ),
        )
        assertEquals(
            "Naat • Artist",
            AiMediaLabelPolicy.subtitle(
                "Naat", false, "Artist",
            ),
        )
        assertEquals(
            "AI • Artist",
            AiMediaLabelPolicy.subtitle(
                null, true, "Artist",
            ),
        )
        // Non-AI, no section: no subtitle, as before.
        assertNull(
            AiMediaLabelPolicy.subtitle(
                null, false, "Artist",
            ),
        )
        // Unknown section label passes through with
        // the AI mark; it never becomes Songs.
        assertEquals(
            "Section unknown • AI • Artist",
            AiMediaLabelPolicy.subtitle(
                "Section unknown", true, "Artist",
            ),
        )
        assertEquals(
            "Naat • AI",
            AiMediaLabelPolicy.subtitle("Naat", true, ""),
        )
    }

    @Test fun aiSharedAnswerColumnAndEntryKey() {
        val keys = setOf("vid1" to "NAAT")
        assertTrue(
            AiMediaLabelPolicy.isAiDownload(song(), keys),
        )
        assertTrue(
            AiMediaLabelPolicy.isAiDownload(
                song(isAiDownload = true), emptySet(),
            ),
        )
        assertFalse(
            AiMediaLabelPolicy.isAiDownload(
                song(), emptySet(),
            ),
        )
        // The key never crosses sections.
        assertFalse(
            AiMediaLabelPolicy.isAiDownload(
                song(category = "SONGS"), keys,
            ),
        )
    }

    @Test fun aiPairsBadgeExactCopyOnly() {
        val songs = listOf(
            song(videoId = "a", category = "NAAT"),
            song(
                videoId = "a", category = "SONGS",
            ),
            song(
                videoId = "b", category = "SONGS",
                isAiDownload = true,
            ),
        )
        val pairs = AiTagPolicy.aiPairs(
            songs, setOf("a" to "NAAT"),
        )
        assertEquals(
            setOf("a" to "NAAT", "b" to "SONGS"),
            pairs,
        )
        assertFalse(("a" to "SONGS") in pairs)
    }

    @Test fun widgetAiMarkLibraryOnly() {
        assertTrue(
            NowPlayingWidgetPolicy.aiDownloadFor(
                WidgetCategory.NAAT, true,
            ),
        )
        assertTrue(
            NowPlayingWidgetPolicy.aiDownloadFor(
                WidgetCategory.UNKNOWN, true,
            ),
        )
        assertFalse(
            NowPlayingWidgetPolicy.aiDownloadFor(
                WidgetCategory.PODCAST, true,
            ),
        )
        assertFalse(
            NowPlayingWidgetPolicy.aiDownloadFor(
                WidgetCategory.RADIO, true,
            ),
        )
        assertFalse(
            NowPlayingWidgetPolicy.aiDownloadFor(
                WidgetCategory.NAAT, false,
            ),
        )
        val state = NowPlayingWidgetPolicy.stateFor(
            mediaId = "42",
            title = "Title",
            artist = "Artist",
            categoryExtra = "NAAT",
            isPlaying = true,
            hasNext = true,
            hasPrevious = false,
            artworkUri = null,
            queueSize = 3,
            playerIdle = false,
            aiDownloadExtra = true,
        )
        assertEquals(WidgetCategory.NAAT, state?.category)
        assertEquals(true, state?.isAiDownload)
        // Unknown extra stays unknown, AI mark kept.
        val unknown = NowPlayingWidgetPolicy.stateFor(
            mediaId = "43",
            title = "Title",
            artist = "Artist",
            categoryExtra = "WHATEVER",
            isPlaying = true,
            hasNext = true,
            hasPrevious = false,
            artworkUri = null,
            queueSize = 3,
            playerIdle = false,
            aiDownloadExtra = true,
        )
        assertEquals(
            WidgetCategory.UNKNOWN, unknown?.category,
        )
        assertEquals(true, unknown?.isAiDownload)
    }

    // ---- Core 10: mixed playlist identity ----

    @Test fun mixedIdentityRules() {
        assertFalse(
            MixedSectionLabelPolicy.isMixed(
                listOf("NAAT", "NAAT"),
            ),
        )
        assertTrue(
            MixedSectionLabelPolicy.isMixed(
                listOf("NAAT", "QAWWALI"),
            ),
        )
        assertTrue(
            MixedSectionLabelPolicy.isMixed(
                listOf("NAAT", "SONGS", "NAAT"),
            ),
        )
        // Unknown is its own identity, never Songs.
        assertEquals(
            MixedSectionLabelPolicy.UNKNOWN_IDENTITY,
            MixedSectionLabelPolicy.identity("WHATEVER"),
        )
        assertEquals(
            MixedSectionLabelPolicy.UNKNOWN_IDENTITY,
            MixedSectionLabelPolicy.identity(null),
        )
        assertTrue(
            MixedSectionLabelPolicy.isMixed(
                listOf("NAAT", null),
            ),
        )
        // Two corrupt values are one unknown identity.
        assertFalse(
            MixedSectionLabelPolicy.isMixed(
                listOf("WHATEVER", "OTHER"),
            ),
        )
        assertFalse(
            MixedSectionLabelPolicy.showSectionPill(
                emptyList(),
            ),
        )
    }

    // ---- Enh1: playlist detail label truth ----

    @Test fun playlistPlayLabelTruth() {
        assertEquals(
            PlaylistPlayLabelPolicy.Kind.SHUFFLE_ON,
            PlaylistPlayLabelPolicy.label(
                shuffleEnabled = true,
                searchActive = false,
                shownCount = 40,
                totalCount = 40,
            ).kind,
        )
        assertEquals(
            PlaylistPlayLabelPolicy.Kind.SHUFFLE_OFF,
            PlaylistPlayLabelPolicy.label(
                shuffleEnabled = false,
                searchActive = false,
                shownCount = 40,
                totalCount = 40,
            ).kind,
        )
        val filtered = PlaylistPlayLabelPolicy.label(
            shuffleEnabled = false,
            searchActive = true,
            shownCount = 3,
            totalCount = 40,
        )
        assertEquals(
            PlaylistPlayLabelPolicy.Kind
                .SHUFFLE_OFF_FILTERED,
            filtered.kind,
        )
        assertEquals(3, filtered.shownCount)
        assertEquals(40, filtered.totalCount)
        assertEquals(
            PlaylistPlayLabelPolicy.Kind
                .SHUFFLE_ON_FILTERED,
            PlaylistPlayLabelPolicy.label(
                shuffleEnabled = true,
                searchActive = true,
                shownCount = 3,
                totalCount = 40,
            ).kind,
        )
        // Counts clamp into truth.
        val clamped = PlaylistPlayLabelPolicy.label(
            shuffleEnabled = true,
            searchActive = true,
            shownCount = 99,
            totalCount = 40,
        )
        assertEquals(40, clamped.shownCount)
    }

    // ---- Enh2: sleep end-of-track label ----

    @Test fun sleepLabelTruth() {
        // Watcher remaining published for the fade
        // must not read as a countdown.
        assertEquals(
            SleepLabelPolicy.Kind.END_OF_TRACK,
            SleepLabelPolicy.kind(
                endOfTrack = true,
                remainingMs = 204_000L,
                finishTrack = false,
            ),
        )
        assertEquals(
            SleepLabelPolicy.Kind.END_OF_TRACK,
            SleepLabelPolicy.kind(
                endOfTrack = true,
                remainingMs = null,
                finishTrack = false,
            ),
        )
        assertEquals(
            SleepLabelPolicy.Kind.DURATION,
            SleepLabelPolicy.kind(
                endOfTrack = false,
                remainingMs = 204_000L,
                finishTrack = false,
            ),
        )
        assertEquals(
            SleepLabelPolicy.Kind.COMBINED,
            SleepLabelPolicy.kind(
                endOfTrack = false,
                remainingMs = 204_000L,
                finishTrack = true,
            ),
        )
        assertEquals(
            SleepLabelPolicy.Kind.NONE,
            SleepLabelPolicy.kind(
                endOfTrack = false,
                remainingMs = null,
                finishTrack = false,
            ),
        )
    }

    // ---- Enh5: bookmarks dead taps ----

    @Test fun chapterChipsOnlyWithRealChapters() {
        val none = BookmarkPolicy.chapterNavState(
            emptyList(), 90_000L,
        )
        assertFalse(none.hasChapters)
        assertFalse(none.previousEnabled)
        assertFalse(none.nextEnabled)

        val notesOnly = BookmarkPolicy.chapterNavState(
            listOf(
                chapter(1L, 0L, BookmarkKind.NOTE),
                chapter(2L, 60_000L, BookmarkKind.BOOKMARK),
            ),
            90_000L,
        )
        assertFalse(notesOnly.hasChapters)
        assertFalse(notesOnly.previousEnabled)
        assertFalse(notesOnly.nextEnabled)

        val marks = listOf(
            chapter(1L, 60_000L),
            chapter(2L, 120_000L),
        )
        // Before the first chapter: next only.
        val before = BookmarkPolicy.chapterNavState(
            marks, 10_000L,
        )
        assertTrue(before.hasChapters)
        assertFalse(before.previousEnabled)
        assertTrue(before.nextEnabled)
        // Just into the first chapter: no previous
        // chapter exists, so no guessed seek to 0.
        val justIn = BookmarkPolicy.chapterNavState(
            marks, 61_000L,
        )
        assertFalse(justIn.previousEnabled)
        assertNull(justIn.previousTargetMs)
        // Well into the first chapter: previous
        // restarts that real chapter.
        val wellIn = BookmarkPolicy.chapterNavState(
            marks, 90_000L,
        )
        assertTrue(wellIn.previousEnabled)
        assertEquals(60_000L, wellIn.previousTargetMs)
        // Past the last chapter: next disabled.
        val past = BookmarkPolicy.chapterNavState(
            marks, 150_000L,
        )
        assertFalse(past.nextEnabled)
        assertTrue(past.previousEnabled)
    }

    @Test fun previousSeeksOnlyToRealChapter() {
        val marks = listOf(
            chapter(1L, 0L),
            chapter(2L, 60_000L),
        )
        // A chapter really at 0 is a real target.
        assertEquals(
            0L,
            BookmarkPolicy.previousChapterTargetOrNull(
                marks, 61_000L,
            ),
        )
        assertNull(
            BookmarkPolicy.previousChapterTargetOrNull(
                emptyList(), 90_000L,
            ),
        )
        assertNull(
            BookmarkPolicy.previousChapterTargetOrNull(
                marks, -1L,
            ),
        )
        // Legacy target kept for existing callers.
        assertEquals(
            0L,
            BookmarkPolicy.previousChapterTarget(
                emptyList(), 90_000L,
            ),
        )
    }
}
