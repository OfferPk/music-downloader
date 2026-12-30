package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.ContentCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Voice control (v2.86): English, Roman Urdu and Urdu script
 * commands parse to the closed non-destructive command set;
 * destructive and negated utterances are refused; section and
 * favourites commands only navigate; and the ducked-music
 * resume policy never overrides an explicit pause.
 */
class VoiceCommandTest {

    private fun command(raw: String): VoiceCommand {
        val result = VoiceCommandParser.parse(raw)
        assertTrue("$raw -> $result", result is VoiceParseResult.Command)
        return (result as VoiceParseResult.Command).command
    }

    @Test fun englishTransport() {
        assertEquals(VoiceCommand.Play, command("play"))
        assertEquals(VoiceCommand.Play, command("Play!"))
        assertEquals(VoiceCommand.Play, command("resume"))
        assertEquals(VoiceCommand.Play, command("play this song"))
        assertEquals(VoiceCommand.Pause, command("pause"))
        assertEquals(VoiceCommand.Pause, command("stop"))
        assertEquals(VoiceCommand.Next, command("next"))
        assertEquals(VoiceCommand.Next, command("next track"))
        assertEquals(VoiceCommand.Next, command("play next"))
        assertEquals(VoiceCommand.Next, command("skip"))
        assertEquals(VoiceCommand.Previous, command("previous"))
        assertEquals(VoiceCommand.Previous, command("previous song"))
    }

    @Test fun romanUrduTransport() {
        assertEquals(VoiceCommand.Play, command("chalao"))
        assertEquals(VoiceCommand.Play, command("gana chalao"))
        assertEquals(VoiceCommand.Play, command("baja do"))
        assertEquals(VoiceCommand.Play, command("shuru karo"))
        assertEquals(VoiceCommand.Pause, command("roko"))
        assertEquals(VoiceCommand.Pause, command("rok do"))
        assertEquals(VoiceCommand.Pause, command("band karo"))
        assertEquals(VoiceCommand.Next, command("agla"))
        assertEquals(VoiceCommand.Next, command("agla gana chalao"))
        assertEquals(VoiceCommand.Next, command("zara agli naat please"))
        assertEquals(VoiceCommand.Previous, command("pichla"))
        assertEquals(VoiceCommand.Previous, command("pichli qawwali"))
    }

    @Test fun urduScriptTransport() {
        assertEquals(VoiceCommand.Play, command("چلاؤ"))
        assertEquals(VoiceCommand.Pause, command("روکو"))
        assertEquals(VoiceCommand.Pause, command("بند کرو"))
        assertEquals(VoiceCommand.Next, command("اگلا"))
        assertEquals(VoiceCommand.Previous, command("پچھلا"))
    }

    @Test fun sectionsNavigateOnly() {
        assertEquals(
            VoiceCommand.OpenSection(ContentCategory.NAAT),
            command("naat kholo"),
        )
        assertEquals(
            VoiceCommand.OpenSection(ContentCategory.NAAT),
            command("open naat section"),
        )
        assertEquals(
            VoiceCommand.OpenSection(ContentCategory.QAWWALI),
            command("qawwali"),
        )
        assertEquals(
            VoiceCommand.OpenSection(ContentCategory.QAWWALI),
            command("قوالی کھولو"),
        )
        assertEquals(
            VoiceCommand.OpenSection(ContentCategory.SONGS),
            command("songs section"),
        )
        assertEquals(
            VoiceCommand.OpenSection(ContentCategory.SONGS),
            command("gano wala hissa kholo"),
        )
        // Naming a section with a play verb still only opens it:
        // voice never starts a queue, so sections cannot mix.
        assertEquals(
            VoiceCommand.OpenSection(ContentCategory.NAAT),
            command("play naat"),
        )
        assertEquals(
            VoiceCommand.OpenSection(ContentCategory.NAAT),
            command("naat chalao"),
        )
    }

    @Test fun favouritesOpenAndMark() {
        assertEquals(
            VoiceCommand.OpenFavourites,
            command("open favourites"),
        )
        assertEquals(
            VoiceCommand.OpenFavourites,
            command("pasandeeda dikhao"),
        )
        assertEquals(
            VoiceCommand.OpenFavourites,
            command("favourites"),
        )
        assertEquals(
            VoiceCommand.OpenFavourites,
            command("پسندیدہ دکھاؤ"),
        )
        assertEquals(
            VoiceCommand.OpenSectionFavourites(ContentCategory.NAAT),
            command("naat ke pasandeeda"),
        )
        assertEquals(
            VoiceCommand.OpenSectionFavourites(
                ContentCategory.QAWWALI,
            ),
            command("qawwali favourites"),
        )
        assertEquals(
            VoiceCommand.FavouriteCurrent,
            command("favourite this"),
        )
        assertEquals(
            VoiceCommand.FavouriteCurrent,
            command("add to favourites"),
        )
        assertEquals(
            VoiceCommand.FavouriteCurrent,
            command("is ko pasandeeda karo"),
        )
        assertEquals(
            VoiceCommand.FavouriteCurrent,
            command("pasandeeda kar do"),
        )
        // Marking wins over the section word in the same breath.
        assertEquals(
            VoiceCommand.FavouriteCurrent,
            command("add this naat to favourites"),
        )
    }

    @Test fun destructiveIsRefusedNeverGuessed() {
        for (raw in listOf(
            "delete this song",
            "delete karo",
            "remove from favourites",
            "unfavourite this",
            "clear the library",
            "pasandeeda se hatao",
            "ye gana mita do",
            "ڈیلیٹ کرو",
        )) {
            assertEquals(
                raw,
                VoiceParseResult.Refused(VoiceRefusal.DESTRUCTIVE),
                VoiceCommandParser.parse(raw),
            )
        }
    }

    @Test fun negatedIsRefused() {
        for (raw in listOf(
            "don't play",
            "do not pause",
            "mat chalao",
            "gana na chalao",
            "agla mat karo",
            "مت چلاؤ",
        )) {
            assertEquals(
                raw,
                VoiceParseResult.Refused(VoiceRefusal.NEGATED),
                VoiceCommandParser.parse(raw),
            )
        }
    }

    @Test fun unknownAndEmptyDoNothing() {
        assertEquals(
            VoiceParseResult.Unknown,
            VoiceCommandParser.parse(""),
        )
        assertEquals(
            VoiceParseResult.Unknown,
            VoiceCommandParser.parse(null),
        )
        assertEquals(
            VoiceParseResult.Unknown,
            VoiceCommandParser.parse("what is the weather"),
        )
        // v4.51 Core 9: volume is a real command now.
        assertEquals(
            VoiceParseResult.Command(
                VoiceCommand.Volume(up = true),
            ),
            VoiceCommandParser.parse("volume up"),
        )
    }

    @Test fun hypothesesFirstMeaningWins() {
        assertEquals(
            VoiceParseResult.Command(VoiceCommand.Next),
            VoiceCommandParser.parseAll(
                listOf("um", "agla gana", "pause"),
            ),
        )
        // A destructive top guess is never corrected into an
        // action by a later, harmless guess.
        assertEquals(
            VoiceParseResult.Refused(VoiceRefusal.DESTRUCTIVE),
            VoiceCommandParser.parseAll(
                listOf("delete this", "play"),
            ),
        )
        assertEquals(
            VoiceParseResult.Unknown,
            VoiceCommandParser.parseAll(emptyList()),
        )
    }

    @Test fun duckedMusicResumesExceptAfterPause() {
        val pause = VoiceParseResult.Command(VoiceCommand.Pause)
        val next = VoiceParseResult.Command(VoiceCommand.Next)
        assertFalse(
            VoicePlaybackPolicy.shouldResumeDucked(pause, true),
        )
        assertTrue(
            VoicePlaybackPolicy.shouldResumeDucked(next, true),
        )
        assertTrue(
            VoicePlaybackPolicy.shouldResumeDucked(
                VoiceParseResult.Unknown,
                true,
            ),
        )
        assertTrue(
            VoicePlaybackPolicy.shouldResumeDucked(null, true),
        )
        // Was paused before listening: stays paused, whatever
        // was said (Play starts it itself, in the handler).
        assertFalse(
            VoicePlaybackPolicy.shouldResumeDucked(next, false),
        )
        assertFalse(
            VoicePlaybackPolicy.shouldResumeDucked(null, false),
        )
    }
}
