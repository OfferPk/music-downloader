package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.playback.CarSeekPolicy
import com.offerpk.musicdownloader.playback.MutePolicy
import com.offerpk.musicdownloader.playback.VoiceCommand
import com.offerpk.musicdownloader.playback.VoiceCommandParser
import com.offerpk.musicdownloader.playback.VoiceNamedPlayPolicy
import com.offerpk.musicdownloader.playback.VoiceParseResult
import com.offerpk.musicdownloader.playback.VoicePlaybackPolicy
import com.offerpk.musicdownloader.playback.VoiceRefusal
import com.offerpk.musicdownloader.widget.NowPlayingWidgetPolicy
import com.offerpk.musicdownloader.widget.WidgetCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.52 Slice C asal gaps: voice named-play
 * filler titles exact-full first, then stripped,
 * then cross-script alias (Core 6); library
 * voice scope named > shown > playing with the
 * section named in the denial (Core 7); voice
 * grammar kinare — timed band, mute/restore,
 * bare پیچھے, minute-seek clamp (Core 8);
 * Now Playing unknown duration truth (Enh5);
 * Car/widget extras. Pure policies only.
 */
class AsalGapsV452SliceCTest {

    private fun command(raw: String): VoiceCommand {
        val result = VoiceCommandParser.parse(raw)
        assertTrue("$raw -> $result", result is VoiceParseResult.Command)
        return (result as VoiceParseResult.Command).command
    }

    private fun song(
        id: Long,
        title: String = "Title $id",
        category: String = "SONGS",
        trashedAt: Long? = null,
    ) = Song(
        id = id,
        videoId = "video$id",
        title = title,
        uploader = "Artist",
        durationSec = 180L,
        filePath = "/music/$id.mp3",
        thumbnailPath = null,
        isFavourite = false,
        dateAdded = id * 1_000L,
        category = category,
        trashedAt = trashedAt,
    )

    private fun foundId(
        result: VoiceNamedPlayPolicy.Result,
    ): Long {
        assertTrue("$result", result is VoiceNamedPlayPolicy.Result.Found)
        return (result as VoiceNamedPlayPolicy.Result.Found)
            .song.id
    }

    // ---- Core 6: filler titles ----

    @Test fun fillerTitleQueryCarriesFullTokens() {
        assertEquals(
            VoiceCommand.PlayNamed("dil ka rishta", null),
            command("Dil Ka Rishta chalao"),
        )
        assertEquals(
            VoiceCommand.PlayNamed("ek villain", null),
            command("Ek Villain chalao"),
        )
        assertEquals(
            VoiceCommand.PlayNamed(
                "tajdar e haram", ContentCategory.QAWWALI,
            ),
            command("qawwali tajdar e haram chalao"),
        )
        // Bare play readings unchanged.
        assertEquals(VoiceCommand.Play, command("chalao"))
        assertEquals(VoiceCommand.Play, command("gana chalao"))
        assertEquals(
            VoiceCommand.OpenSection(ContentCategory.NAAT),
            command("naat chalao"),
        )
    }

    @Test fun exactFullBeatsStrippedAndContained() {
        val songs = listOf(
            song(1, "Dil Ka Rishta"),
            song(2, "Dil Rishta"),
            song(3, "Dil Ka Rishta Live"),
        )
        assertEquals(
            1L,
            foundId(
                VoiceNamedPlayPolicy.resolve(
                    songs, "dil ka rishta",
                    ContentCategory.SONGS,
                ),
            ),
        )
        // No exact-full: the stripped reading lands.
        assertEquals(
            2L,
            foundId(
                VoiceNamedPlayPolicy.resolve(
                    listOf(song(2, "Dil Rishta")),
                    "dil ka rishta", ContentCategory.SONGS,
                ),
            ),
        )
        // Ek Villain exact, never the contained guess.
        val villain = listOf(
            song(4, "Ek Villain"),
            song(5, "Villain Returns"),
        )
        assertEquals(
            4L,
            foundId(
                VoiceNamedPlayPolicy.resolve(
                    villain, "ek villain",
                    ContentCategory.SONGS,
                ),
            ),
        )
        // Bare "villain" matches both contained:
        // ambiguous, never a coin flip.
        assertTrue(
            VoiceNamedPlayPolicy.resolve(
                villain, "villain", ContentCategory.SONGS,
            ) is VoiceNamedPlayPolicy.Result.Ambiguous,
        )
    }

    @Test fun crossScriptAliasExactUnique() {
        // Roman spoken, Urdu-script title.
        val urduTitle = listOf(song(1, "دل کا رشتہ"))
        assertEquals(
            1L,
            foundId(
                VoiceNamedPlayPolicy.resolve(
                    urduTitle, "dil ka rishta",
                    ContentCategory.SONGS,
                ),
            ),
        )
        // Urdu spoken, Roman title.
        val romanTitle = listOf(song(2, "Dil Ka Rishta"))
        assertEquals(
            2L,
            foundId(
                VoiceNamedPlayPolicy.resolve(
                    romanTitle, "دل کا رشتہ",
                    ContentCategory.SONGS,
                ),
            ),
        )
        // Shared-map alias word (dil / mohabbat).
        assertEquals(
            3L,
            foundId(
                VoiceNamedPlayPolicy.resolve(
                    listOf(song(3, "دل محبت")),
                    "dil mohabbat", ContentCategory.SONGS,
                ),
            ),
        )
        // Alias is token-exact: dil never claims Dilbar.
        assertEquals(
            VoiceNamedPlayPolicy.Result.NotFound,
            VoiceNamedPlayPolicy.resolve(
                listOf(song(4, "Dilbar")),
                "دل", ContentCategory.SONGS,
            ),
        )
    }

    @Test fun aliasUnknownAndTrashedExcluded() {
        val songs = listOf(
            song(1, "دل کا رشتہ", "WHATEVER"),
            song(2, "دل کا رشتہ", trashedAt = 5L),
        )
        assertEquals(
            VoiceNamedPlayPolicy.Result.NotFound,
            VoiceNamedPlayPolicy.resolve(
                songs, "dil ka rishta", null,
            ),
        )
        // Scope pins the section: a Naat copy does
        // not answer a Songs-scoped request.
        assertEquals(
            VoiceNamedPlayPolicy.Result.NotFound,
            VoiceNamedPlayPolicy.resolve(
                listOf(song(3, "Dil Ka Rishta", "NAAT")),
                "dil ka rishta", ContentCategory.SONGS,
            ),
        )
    }

    @Test fun nahiTitleNegationOnlyWhenNotExact() {
        // Title tokens beyond the negation: a
        // negated named candidate, query keeps nahi.
        assertEquals(
            VoiceCommand.PlayNamed(
                "koi nahi", null, negated = true,
            ),
            command("koi nahi chalao"),
        )
        val urdu = command("کوئی نہیں چلاؤ")
        assertTrue(urdu is VoiceCommand.PlayNamed)
        assertTrue((urdu as VoiceCommand.PlayNamed).negated)
        // Plain negations still refuse outright.
        for (raw in listOf(
            "mat chalao", "nahi chalao",
            "ye gana nahi chalao", "نہیں چلاؤ",
        )) {
            assertEquals(
                raw,
                VoiceParseResult.Refused(
                    VoiceRefusal.NEGATED,
                ),
                VoiceCommandParser.parse(raw),
            )
        }
        // Exact-full title plays; contained does not.
        assertEquals(
            1L,
            foundId(
                VoiceNamedPlayPolicy.resolve(
                    listOf(song(1, "Koi Nahi")),
                    "koi nahi", ContentCategory.SONGS,
                    exactOnly = true,
                ),
            ),
        )
        assertEquals(
            VoiceNamedPlayPolicy.Result.NotFound,
            VoiceNamedPlayPolicy.resolve(
                listOf(song(2, "Koi Nahi Live")),
                "koi nahi", ContentCategory.SONGS,
                exactOnly = true,
            ),
        )
        // Cross-script exact title under negation.
        assertEquals(
            3L,
            foundId(
                VoiceNamedPlayPolicy.resolve(
                    listOf(song(3, "کوئی نہیں")),
                    "koi nahi", ContentCategory.SONGS,
                    exactOnly = true,
                ),
            ),
        )
        // Destructive refusal kept over every title.
        assertEquals(
            VoiceParseResult.Refused(
                VoiceRefusal.DESTRUCTIVE,
            ),
            VoiceCommandParser.parse(
                "koi nahi delete karo",
            ),
        )
        // Negated candidate resumes the ducked
        // track; a plain named denial never does.
        assertTrue(
            VoicePlaybackPolicy.shouldResumeDucked(
                VoiceParseResult.Command(
                    VoiceCommand.PlayNamed(
                        "koi nahi", null, negated = true,
                    ),
                ),
                wasPlayingBeforeListening = true,
            ),
        )
        assertFalse(
            VoicePlaybackPolicy.shouldResumeDucked(
                VoiceParseResult.Command(
                    VoiceCommand.PlayNamed("dil", null),
                ),
                wasPlayingBeforeListening = true,
            ),
        )
    }

    // ---- Core 7: scope + denial names section ----

    @Test fun scopeNamedShownPlaying() {
        assertEquals(
            ContentCategory.NAAT,
            VoiceNamedPlayPolicy.scopeFor(
                ContentCategory.NAAT,
                ContentCategory.SONGS, "QAWWALI",
            ),
        )
        assertEquals(
            ContentCategory.SONGS,
            VoiceNamedPlayPolicy.scopeFor(
                null, ContentCategory.SONGS, "QAWWALI",
            ),
        )
        assertEquals(
            ContentCategory.QAWWALI,
            VoiceNamedPlayPolicy.scopeFor(
                null, null, "QAWWALI",
            ),
        )
        // Unknown playing category scopes nothing,
        // never Songs.
        assertNull(
            VoiceNamedPlayPolicy.scopeFor(
                null, null, "WHATEVER",
            ),
        )
        assertNull(
            VoiceNamedPlayPolicy.scopeFor(null, null, null),
        )
    }

    @Test fun denialNamesTheSection() {
        val notFound = namedPlayDenialFeedback(
            "dil ka rishta", ContentCategory.NAAT,
            ambiguous = false,
        )
        assertEquals(
            R.string.v452c_voice_named_not_found_section,
            notFound.messageRes,
        )
        assertEquals("dil ka rishta", notFound.argument)
        assertEquals(
            ContentCategory.NAAT.labelRes,
            notFound.secondArgumentRes,
        )
        val ambiguous = namedPlayDenialFeedback(
            "dil", ContentCategory.QAWWALI,
            ambiguous = true,
        )
        assertEquals(
            R.string.v452c_voice_named_ambiguous_section,
            ambiguous.messageRes,
        )
        assertEquals(
            ContentCategory.QAWWALI.labelRes,
            ambiguous.secondArgumentRes,
        )
        // Unscoped keeps the plain denial.
        val plain = namedPlayDenialFeedback(
            "dil", null, ambiguous = false,
        )
        assertEquals(
            R.string.v451c_voice_named_not_found,
            plain.messageRes,
        )
        assertNull(plain.secondArgumentRes)
    }

    // ---- Core 8: grammar kinare ----

    @Test fun timedBandIsSleepTimer() {
        assertEquals(
            VoiceCommand.SleepTimer(minutes = 10),
            command("10 minute baad band karo"),
        )
        assertEquals(
            VoiceCommand.SleepTimer(minutes = 10),
            command("das minute baad band"),
        )
        assertEquals(
            VoiceCommand.SleepTimer(minutes = 60),
            command("ek ghanta baad band karo"),
        )
        assertEquals(
            VoiceCommand.SleepTimer(minutes = 120),
            command("2 ghante baad band"),
        )
        assertEquals(
            VoiceCommand.SleepTimer(minutes = 30),
            command("aadha ghanta baad band karo"),
        )
        assertEquals(
            VoiceCommand.SleepTimer(minutes = 10),
            command("دس منٹ بعد بند کرو"),
        )
        assertEquals(
            VoiceCommand.SleepTimer(minutes = 60),
            command("ایک گھنٹہ بعد بند"),
        )
        // Bare band karo alone still pauses.
        assertEquals(VoiceCommand.Pause, command("band karo"))
        assertEquals(VoiceCommand.Pause, command("band"))
        assertEquals(
            VoiceCommand.Pause, command("podcast band karo"),
        )
        // No readable count / out of range: refused
        // out loud, never an immediate pause.
        for (raw in listOf(
            "minute baad band karo",
            "25 ghante baad band",
            "thodi der baad band karo",
        )) {
            assertEquals(
                raw,
                VoiceParseResult.Refused(
                    VoiceRefusal.UNSUPPORTED,
                ),
                VoiceCommandParser.parse(raw),
            )
        }
        // End-of-track sleep keeps its reading.
        assertEquals(
            VoiceCommand.SleepTimer(endOfTrack = true),
            command("gana khatam honay ke baad band karo"),
        )
        // Unit-aware sleep word + explicit cancel.
        assertEquals(
            VoiceCommand.SleepTimer(minutes = 60),
            command("sleep ek ghanta"),
        )
        assertEquals(
            VoiceCommand.SleepTimer(cancel = true),
            command("sleep cancel kar do"),
        )
    }

    @Test fun awazBandMuteAndRestore() {
        assertEquals(
            VoiceCommand.Mute(true),
            command("awaz band karo"),
        )
        assertEquals(
            VoiceCommand.Mute(false),
            command("awaz kholo"),
        )
        assertEquals(
            VoiceCommand.Mute(true),
            command("آواز بند کرو"),
        )
        assertEquals(
            VoiceCommand.Mute(false),
            command("آواز کھولو"),
        )
        assertEquals(
            VoiceCommand.Mute(true),
            command("sound band karo"),
        )
        // Volume steps and shuffle-off unchanged.
        assertEquals(
            VoiceCommand.Volume(true),
            command("awaz tez karo"),
        )
        assertEquals(
            VoiceCommand.SetShuffle(false),
            command("shuffle band karo"),
        )
        // Mute policy truth.
        val muted = MutePolicy.decide(
            current = 7, max = 15, saved = null,
            muted = true,
        )
        assertEquals(MutePolicy.Outcome.MUTED, muted.outcome)
        assertEquals(0, muted.targetVolume)
        assertEquals(7, muted.saveVolume)
        val again = MutePolicy.decide(
            current = 0, max = 15, saved = 7,
            muted = true,
        )
        assertEquals(
            MutePolicy.Outcome.ALREADY_MUTED, again.outcome,
        )
        // A second mute never overwrites the level.
        assertNull(again.saveVolume)
        val restored = MutePolicy.decide(
            current = 0, max = 15, saved = 7,
            muted = false,
        )
        assertEquals(
            MutePolicy.Outcome.RESTORED, restored.outcome,
        )
        assertEquals(7, restored.targetVolume)
        assertTrue(restored.clearSaved)
        // Nothing remembered: plainly audible half.
        assertEquals(
            7,
            MutePolicy.decide(
                current = 0, max = 15, saved = null,
                muted = false,
            ).targetVolume,
        )
        assertEquals(
            MutePolicy.Outcome.ALREADY_ON,
            MutePolicy.decide(
                current = 5, max = 15, saved = 7,
                muted = false,
            ).outcome,
        )
        assertEquals(
            MutePolicy.Outcome.UNAVAILABLE,
            MutePolicy.decide(
                current = 0, max = 0, saved = null,
                muted = true,
            ).outcome,
        )
    }

    @Test fun barePeecheAndMinuteSeekClamp() {
        assertEquals(
            VoiceCommand.Previous, command("پیچھے"),
        )
        assertEquals(
            VoiceCommand.Previous, command("پیچھے کرو"),
        )
        assertEquals(
            VoiceCommand.Previous, command("peeche"),
        )
        assertEquals(
            VoiceCommand.SeekBy(-60_000L),
            command("ek minute peeche"),
        )
        assertEquals(
            VoiceCommand.SeekBy(120_000L),
            command("2 minute aage karo"),
        )
        assertEquals(
            VoiceCommand.SeekBy(-60_000L),
            command("ایک منٹ پیچھے"),
        )
        // Minute seek clamps at ten minutes.
        assertEquals(
            VoiceCommand.SeekBy(600_000L),
            command("30 minute aage"),
        )
        assertEquals(
            VoiceCommand.SeekBy(-600_000L),
            command("ek ghanta peeche"),
        )
        // Second seek unchanged; absurd count refused.
        assertEquals(
            VoiceCommand.SeekBy(-10_000L),
            command("das second peeche"),
        )
        assertTrue(
            VoiceCommandParser.parse("900 second aage")
                is VoiceParseResult.Refused,
        )
        // Stream seek refusal kept.
        assertEquals(
            CarSeekPolicy.DisabledReason.STREAM,
            CarSeekPolicy.disabledReason(
                hasLibrarySong = false,
                hasStreamFace = true,
                durationMs = 180_000L,
            ),
        )
    }

    // ---- Enh5: unknown duration label ----

    @Test fun unknownDurationLabelTruth() {
        assertEquals(
            "--:--",
            SeekBarPolicy.endTimeLabel(10_000L, 0L) {
                formatDurationMillis(it)
            },
        )
        assertEquals(
            "-2:00",
            SeekBarPolicy.endTimeLabel(60_000L, 180_000L) {
                formatDurationMillis(it)
            },
        )
        assertEquals(
            "-0:00",
            SeekBarPolicy.endTimeLabel(180_000L, 180_000L) {
                formatDurationMillis(it)
            },
        )
    }

    // ---- Extra: widget favourite fontScale / 48dp ----

    @Test fun widgetFavouriteFontScaleAndHeight() {
        assertEquals(
            48,
            NowPlayingWidgetPolicy.FAVOURITE_BAR_HEIGHT_DP,
        )
        assertEquals(
            104,
            NowPlayingWidgetPolicy
                .favouriteBarMinHeightDp(1f),
        )
        assertEquals(
            104,
            NowPlayingWidgetPolicy
                .favouriteBarMinHeightDp(0.85f),
        )
        assertEquals(
            119,
            NowPlayingWidgetPolicy
                .favouriteBarMinHeightDp(1.3f),
        )
        assertEquals(
            152,
            NowPlayingWidgetPolicy
                .favouriteBarMinHeightDp(2f),
        )
        val state = NowPlayingWidgetPolicy.stateFor(
            mediaId = "42",
            title = "Title",
            artist = "Artist",
            categoryExtra = WidgetCategory.SONGS.name,
            isPlaying = true,
            hasNext = true,
            hasPrevious = true,
            artworkUri = null,
            queueSize = 3,
            playerIdle = false,
            favouriteExtra = false,
        )
        // Large font: the v4.51 floor is no longer
        // tall enough, the bar hides instead of
        // crushing the title.
        assertFalse(
            NowPlayingWidgetPolicy.showFavouriteBar(
                state, 110, fontScale = 1.3f,
            ),
        )
        assertTrue(
            NowPlayingWidgetPolicy.showFavouriteBar(
                state, 119, fontScale = 1.3f,
            ),
        )
        assertTrue(
            NowPlayingWidgetPolicy.showFavouriteBar(
                state, 104, fontScale = 1f,
            ),
        )
    }
}
