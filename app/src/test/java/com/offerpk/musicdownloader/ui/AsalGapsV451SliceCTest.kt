package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.DuplicateCandidate
import com.offerpk.musicdownloader.data.DuplicateReview
import com.offerpk.musicdownloader.data.OrphanFile
import com.offerpk.musicdownloader.data.RelinkPlanner
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.download.PublicRenamePlanner
import com.offerpk.musicdownloader.download.TikTokLibrary
import com.offerpk.musicdownloader.playback.CarSeekPolicy
import com.offerpk.musicdownloader.playback.LoudnessCandidatePolicy
import com.offerpk.musicdownloader.playback.SeekSkipPolicy
import com.offerpk.musicdownloader.playback.VoiceCommand
import com.offerpk.musicdownloader.playback.VoiceCommandParser
import com.offerpk.musicdownloader.playback.VoiceNamedPlayPolicy
import com.offerpk.musicdownloader.playback.VoiceParseResult
import com.offerpk.musicdownloader.playback.VoicePlaybackPolicy
import com.offerpk.musicdownloader.playback.VolumeStepPolicy
import com.offerpk.musicdownloader.widget.NowPlayingWidgetPolicy
import com.offerpk.musicdownloader.widget.WidgetAction
import com.offerpk.musicdownloader.widget.WidgetCategory
import com.offerpk.musicdownloader.widget.WidgetCommand
import com.offerpk.musicdownloader.widget.WidgetFavouriteFace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.51 Slice C asal gaps: voice named play never
 * resumes the wrong track (Core 7), unknown category
 * stays strict in duplicate / relink / loudness and
 * the swept callers (Core 8), Car seek + voice
 * seek/volume (Core 9), the Library cross-section
 * hint (Enh5) and the widget set-only favourite
 * (Extra). Pure policies only.
 */
class AsalGapsV451SliceCTest {

    private fun command(raw: String): VoiceCommand {
        val result = VoiceCommandParser.parse(raw)
        assertTrue("$raw -> $result", result is VoiceParseResult.Command)
        return (result as VoiceParseResult.Command).command
    }

    private fun song(
        id: Long,
        title: String = "Title $id",
        category: String = "SONGS",
        videoId: String = "video$id",
        filePath: String = "/music/$id.mp3",
        isFavourite: Boolean = false,
        trashedAt: Long? = null,
    ) = Song(
        id = id,
        videoId = videoId,
        title = title,
        uploader = "Artist",
        durationSec = 180L,
        filePath = filePath,
        thumbnailPath = null,
        isFavourite = isFavourite,
        dateAdded = id * 1_000L,
        category = category,
        trashedAt = trashedAt,
    )

    // ---- Core 7: voice named play ----

    @Test fun namedPlayCarriesTitleTokens() {
        assertEquals(
            VoiceCommand.PlayNamed("dil dil pakistan", null),
            command("Dil Dil Pakistan chalao"),
        )
        assertEquals(
            VoiceCommand.PlayNamed(
                "tajdar e haram", ContentCategory.QAWWALI,
            ),
            command("qawwali tajdar e haram chalao"),
        )
        val urdu = command("دل دل پاکستان چلاؤ")
        assertTrue(urdu is VoiceCommand.PlayNamed)
        assertEquals(
            "دل دل پاکستان",
            (urdu as VoiceCommand.PlayNamed).query,
        )
    }

    @Test fun barePlayAndTransportUnchanged() {
        assertEquals(VoiceCommand.Play, command("chalao"))
        assertEquals(VoiceCommand.Play, command("gana chalao"))
        assertEquals(VoiceCommand.Play, command("play this song"))
        assertEquals(VoiceCommand.Next, command("agla gana"))
        assertEquals(
            VoiceCommand.OpenSection(ContentCategory.NAAT),
            command("naat chalao"),
        )
        assertEquals(
            VoiceCommand.Previous, command("peeche"),
        )
    }

    @Test fun namedResolveExactUniqueInScope() {
        val songs = listOf(
            song(1, "Dil Dil Pakistan"),
            song(2, "Dil Dil Pakistan", "NAAT"),
            song(3, "Other Song"),
        )
        val scoped = VoiceNamedPlayPolicy.resolve(
            songs, "dil dil pakistan", ContentCategory.SONGS,
        )
        assertTrue(scoped is VoiceNamedPlayPolicy.Result.Found)
        assertEquals(
            1L,
            (scoped as VoiceNamedPlayPolicy.Result.Found)
                .song.id,
        )
        // Unscoped same title in two sections: refused,
        // never a guessed section.
        val unscoped = VoiceNamedPlayPolicy.resolve(
            songs, "dil dil pakistan", null,
        )
        assertTrue(
            unscoped is VoiceNamedPlayPolicy.Result.Ambiguous,
        )
        assertEquals(
            VoiceNamedPlayPolicy.Result.NotFound,
            VoiceNamedPlayPolicy.resolve(
                songs, "no such title", ContentCategory.SONGS,
            ),
        )
    }

    @Test fun namedResolveUnknownAndTrashedExcluded() {
        val songs = listOf(
            song(1, "Dil Dil Pakistan", "WHATEVER"),
            song(2, "Dil Dil Pakistan", trashedAt = 5L),
        )
        assertEquals(
            VoiceNamedPlayPolicy.Result.NotFound,
            VoiceNamedPlayPolicy.resolve(
                songs, "dil dil pakistan", null,
            ),
        )
        // Contiguous phrase inside a longer title, unique.
        val longer = listOf(
            song(3, "Dil Dil Pakistan Vital Signs"),
        )
        assertTrue(
            VoiceNamedPlayPolicy.resolve(
                longer, "dil dil pakistan",
                ContentCategory.SONGS,
            ) is VoiceNamedPlayPolicy.Result.Found,
        )
        // Non-contiguous tokens never match.
        assertEquals(
            VoiceNamedPlayPolicy.Result.NotFound,
            VoiceNamedPlayPolicy.resolve(
                longer, "dil signs",
                ContentCategory.SONGS,
            ),
        )
    }

    @Test fun namedDenialNeverResumesDucked() {
        val result = VoiceParseResult.Command(
            VoiceCommand.PlayNamed("dil dil pakistan", null),
        )
        assertFalse(
            VoicePlaybackPolicy.shouldResumeDucked(
                result, wasPlayingBeforeListening = true,
            ),
        )
        // Seek / volume act on the same track: resume.
        assertTrue(
            VoicePlaybackPolicy.shouldResumeDucked(
                VoiceParseResult.Command(
                    VoiceCommand.SeekBy(-10_000L),
                ),
                wasPlayingBeforeListening = true,
            ),
        )
    }

    // ---- Core 8: unknown strict ----

    @Test fun duplicateUnknownKeepsOwnIdentity() {
        val hash = "a".repeat(64)
        val groups = DuplicateReview.group(
            listOf(
                DuplicateCandidate(
                    song(1, "Alpha"), hash, 1_000L,
                ),
                DuplicateCandidate(
                    song(2, "Alpha", "WHATEVER"), hash, 1_000L,
                ),
            ),
        )
        val group = groups.single()
        // Unknown is not Songs: known set holds only
        // the real Songs copy, and the boundary warns.
        assertEquals(
            setOf(ContentCategory.SONGS), group.categories,
        )
        assertTrue(group.hasUnknownCategory)
        assertTrue(group.crossCategory)
        // Two unknown copies of one value: one identity.
        val unknownOnly = DuplicateReview.group(
            listOf(
                DuplicateCandidate(
                    song(3, "Beta", "WHATEVER"), hash, 1_000L,
                ),
                DuplicateCandidate(
                    song(4, "Beta", "WHATEVER"), hash, 1_000L,
                ),
            ),
        ).single()
        assertTrue(unknownOnly.categories.isEmpty())
        assertTrue(unknownOnly.hasUnknownCategory)
        assertFalse(unknownOnly.crossCategory)
    }

    @Test fun relinkSkipsUnknown() {
        val missing = listOf(
            song(
                1, "Alpha", "WHATEVER",
                videoId = "abcdefghijk",
                filePath = "/gone/abcdefghijk.mp3",
            ),
            song(
                2, "Beta", "SONGS",
                videoId = "lmnopqrstuv",
                filePath = "/gone/lmnopqrstuv.mp3",
            ),
        )
        val orphans = listOf(
            OrphanFile(
                "/music/Songs/abcdefghijk.mp3",
                "abcdefghijk.mp3", 1_000L,
                ContentCategory.SONGS,
            ),
            OrphanFile(
                "/music/Songs/lmnopqrstuv.mp3",
                "lmnopqrstuv.mp3", 1_000L,
                ContentCategory.SONGS,
            ),
            // Neutral root must not rescue unknown either.
            OrphanFile(
                "/music/Alpha.mp3", "Alpha.mp3", 1_000L, null,
            ),
        )
        val plan = RelinkPlanner.plan(
            missing, orphans, emptySet(),
        )
        assertEquals(
            listOf(2L), plan.matches.map { it.song.id },
        )
        assertEquals(
            listOf(1L), plan.unmatchedMissing.map { it.id },
        )
    }

    @Test fun loudnessSkipsUnknown() {
        assertFalse(
            LoudnessCandidatePolicy.isEligible("WHATEVER") {
                true
            },
        )
        assertFalse(
            LoudnessCandidatePolicy.isEligible(null) { true },
        )
        assertTrue(
            LoudnessCandidatePolicy.isEligible("NAAT") {
                it == ContentCategory.NAAT
            },
        )
        assertFalse(
            LoudnessCandidatePolicy.isEligible("NAAT") {
                it == ContentCategory.SONGS
            },
        )
    }

    @Test fun sweptCallersStrict() {
        // Public rename: unknown row in the Songs
        // folder is skipped, never renamed as Songs.
        val unknown = song(
            1, "Alpha", "WHATEVER",
            videoId = "abcdefghijk",
            filePath = "/storage/Music/MusicDownloader/" +
                "Songs/abcdefghijk.mp3",
        )
        assertTrue(
            PublicRenamePlanner.plan(listOf(unknown))
                .isEmpty(),
        )
        // TikTok: unknown existing value classifies
        // from the title instead of reading as Songs;
        // a known Naat row still keeps its section.
        assertEquals(
            ContentCategory.NAAT,
            TikTokLibrary.resolveCategory(
                null, "WHATEVER", "Naat Sharif", "Artist",
            ),
        )
        assertEquals(
            ContentCategory.NAAT,
            TikTokLibrary.resolveCategory(
                null, "NAAT", "Plain Title", "Artist",
            ),
        )
    }

    // ---- Core 9: car seek + voice seek/volume ----

    @Test fun voiceSeekGrammar() {
        assertEquals(
            VoiceCommand.SeekBy(-10_000L),
            command("das second peeche"),
        )
        assertEquals(
            VoiceCommand.SeekBy(10_000L),
            command("das second aage karo"),
        )
        assertEquals(
            VoiceCommand.SeekBy(-5_000L),
            command("5 seconds back"),
        )
        assertEquals(
            VoiceCommand.SeekBy(30_000L),
            command("tees second aage"),
        )
        assertEquals(
            VoiceCommand.SeekBy(-10_000L),
            command("دس سیکنڈ پیچھے"),
        )
        assertEquals(
            VoiceCommand.SeekBy(10_000L),
            command("seek forward"),
        )
        // Bare peeche stays Previous (checked above);
        // an absurd count is refused, not guessed.
        assertTrue(
            VoiceCommandParser.parse("900 second aage")
                is VoiceParseResult.Refused,
        )
    }

    @Test fun voiceVolumeGrammar() {
        assertEquals(
            VoiceCommand.Volume(true),
            command("awaz tez karo"),
        )
        assertEquals(
            VoiceCommand.Volume(false),
            command("awaz kam karo"),
        )
        assertEquals(
            VoiceCommand.Volume(true),
            command("volume up"),
        )
        assertEquals(
            VoiceCommand.Volume(false),
            command("volume down"),
        )
        assertEquals(
            VoiceCommand.Volume(true),
            command("آواز تیز کریں"),
        )
        assertEquals(
            VoiceCommand.Volume(false),
            command("آواز کم کریں"),
        )
    }

    @Test fun volumeStepLimits() {
        assertEquals(
            VolumeStepPolicy.Outcome.AT_MAX,
            VolumeStepPolicy.decide(15, 15, up = true),
        )
        assertEquals(
            VolumeStepPolicy.Outcome.AT_MIN,
            VolumeStepPolicy.decide(0, 15, up = false),
        )
        assertEquals(
            VolumeStepPolicy.Outcome.STEPPED,
            VolumeStepPolicy.decide(7, 15, up = true),
        )
        assertEquals(
            VolumeStepPolicy.Outcome.AT_MAX,
            VolumeStepPolicy.decide(0, 0, up = true),
        )
    }

    @Test fun carSeekTruthAndClamp() {
        assertTrue(
            CarSeekPolicy.isEnabled(
                hasLibrarySong = true,
                hasStreamFace = false,
                durationMs = 180_000L,
            ),
        )
        assertEquals(
            CarSeekPolicy.DisabledReason.STREAM,
            CarSeekPolicy.disabledReason(
                hasLibrarySong = false,
                hasStreamFace = true,
                durationMs = 180_000L,
            ),
        )
        assertEquals(
            CarSeekPolicy.DisabledReason.UNKNOWN_DURATION,
            CarSeekPolicy.disabledReason(
                hasLibrarySong = true,
                hasStreamFace = false,
                durationMs = 0L,
            ),
        )
        // The shared clamp: never before 0, never
        // past a known end.
        assertEquals(
            0L, SeekSkipPolicy.back(5_000L, 180_000L),
        )
        assertEquals(
            180_000L,
            SeekSkipPolicy.forward(175_000L, 180_000L),
        )
        assertEquals(
            20_000L,
            SeekSkipPolicy.target(
                30_000L, 180_000L, -10_000L,
            ),
        )
    }

    // ---- Enh5: cross-section hint ----

    @Test fun crossSectionHintCounts() {
        val all = listOf(
            song(1, "Dil Dil Pakistan", "SONGS"),
            song(2, "Tajdar e Haram", "NAAT"),
            song(3, "Tajdar e Haram Live", "QAWWALI"),
            song(4, "Tajdar e Haram", "WHATEVER"),
        )
        val hints = LibraryListLogic.crossSectionHints(
            source = all,
            allSongs = all,
            current = ContentCategory.SONGS,
            query = "tajdar",
        )
        assertEquals(
            listOf(
                CrossSectionHint(ContentCategory.NAAT, 1),
                CrossSectionHint(ContentCategory.QAWWALI, 1),
            ),
            hints.other,
        )
        // Unknown counted apart, never as Songs.
        assertEquals(1, hints.unknownCount)
        assertEquals(0, hints.sameSectionAllCount)
        assertFalse(hints.isEmpty)
        // Blank query hints nothing.
        assertTrue(
            LibraryListLogic.crossSectionHints(
                all, all, ContentCategory.SONGS, " ",
            ).isEmpty,
        )
    }

    @Test fun crossSectionHintFavourites() {
        val all = listOf(
            song(1, "Tajdar e Haram", "SONGS"),
            song(
                2, "Tajdar e Haram", "NAAT",
                isFavourite = true,
            ),
        )
        val favourites = all.filter { it.isFavourite }
        val hints = LibraryListLogic.crossSectionHints(
            source = favourites,
            allSongs = all,
            current = ContentCategory.SONGS,
            query = "tajdar",
            favouritesOnly = true,
        )
        // Other count is favourites there; same-section
        // All count answers "not a favourite yet".
        assertEquals(
            listOf(CrossSectionHint(ContentCategory.NAAT, 1)),
            hints.other,
        )
        assertEquals(1, hints.sameSectionAllCount)
    }

    // ---- Extra: widget set-only favourite ----

    private fun widgetState(
        category: WidgetCategory,
        isFavourite: Boolean = false,
    ) = NowPlayingWidgetPolicy.stateFor(
        mediaId = when (category) {
            WidgetCategory.PODCAST -> "podcast:ep1"
            WidgetCategory.RADIO -> "radio:fm1"
            WidgetCategory.PREVIEW -> "preview:vid1"
            else -> "42"
        },
        title = "Title",
        artist = "Artist",
        categoryExtra = category.name,
        isPlaying = true,
        hasNext = true,
        hasPrevious = true,
        artworkUri = null,
        queueSize = 3,
        playerIdle = false,
        favouriteExtra = isFavourite,
    )

    @Test fun widgetFavouriteLibraryOnlySetOnly() {
        val add = widgetState(WidgetCategory.NAAT)
        assertEquals(
            WidgetFavouriteFace.ADD,
            NowPlayingWidgetPolicy.favouriteFace(add),
        )
        assertEquals(
            WidgetCommand.SET_FAVOURITE,
            NowPlayingWidgetPolicy.resolve(
                WidgetAction.FAVOURITE, add,
            ),
        )
        val already = widgetState(
            WidgetCategory.NAAT, isFavourite = true,
        )
        assertTrue(already!!.isFavourite)
        assertEquals(
            WidgetFavouriteFace.ALREADY,
            NowPlayingWidgetPolicy.favouriteFace(already),
        )
        // Already favourite: tap is a no-op, never an
        // unfavourite.
        assertEquals(
            WidgetCommand.NONE,
            NowPlayingWidgetPolicy.resolve(
                WidgetAction.FAVOURITE, already,
            ),
        )
        // Streams and unknown: hidden, never act, and
        // a stray stamp reads not-favourite.
        for (category in listOf(
            WidgetCategory.PODCAST, WidgetCategory.RADIO,
            WidgetCategory.PREVIEW, WidgetCategory.UNKNOWN,
        )) {
            val state = widgetState(
                category, isFavourite = true,
            )
            assertFalse(state!!.isFavourite)
            assertEquals(
                WidgetFavouriteFace.HIDDEN,
                NowPlayingWidgetPolicy.favouriteFace(state),
            )
            assertEquals(
                WidgetCommand.NONE,
                NowPlayingWidgetPolicy.resolve(
                    WidgetAction.FAVOURITE, state,
                ),
            )
        }
        assertEquals(
            WidgetCommand.NONE,
            NowPlayingWidgetPolicy.resolve(
                WidgetAction.FAVOURITE, null,
            ),
        )
    }

    @Test fun widgetFavouriteBarHeightTruth() {
        val add = widgetState(WidgetCategory.SONGS)
        assertTrue(
            NowPlayingWidgetPolicy.showFavouriteBar(add, 0),
        )
        assertTrue(
            NowPlayingWidgetPolicy.showFavouriteBar(
                add,
                NowPlayingWidgetPolicy
                    .FAVOURITE_BAR_MIN_HEIGHT_DP,
            ),
        )
        // Known short widget: bar hides instead of
        // crushing title and controls.
        assertFalse(
            NowPlayingWidgetPolicy.showFavouriteBar(add, 72),
        )
        assertFalse(
            NowPlayingWidgetPolicy.showFavouriteBar(
                widgetState(WidgetCategory.PODCAST), 180,
            ),
        )
    }
}
