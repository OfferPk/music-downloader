package com.offerpk.musicdownloader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsMatchTest {

    private fun candidate(
        track: String = "Tum Hi Ho",
        artist: String = "Arijit Singh",
        duration: Long = 262L,
        synced: String? = "[00:01.00]Hum tere bin\n[00:05.00]Ab reh nahi sakte",
        plain: String? = "Hum tere bin ab reh nahi sakte",
        instrumental: Boolean = false,
    ) = LrclibCandidate(track, artist, duration, synced, plain, instrumental)

    @Test fun exactMatchHighConfidence() {
        val score = LyricsMatch.confidence(
            "Tum Hi Ho", "Arijit Singh", 262L, candidate(),
        )
        assertTrue(score > 0.95)
        assertTrue(
            LyricsMatch.isAcceptable("Tum Hi Ho", "Arijit Singh", 262L, candidate()),
        )
    }

    @Test fun youtubeDecorationStillMatches() {
        // Downloaded titles carry decoration and the uploader is a
        // channel, not the singer — this must still be accepted.
        assertTrue(
            LyricsMatch.isAcceptable(
                "Tum Hi Ho | Official Video | Aashiqui 2",
                "T-Series",
                264L,
                candidate(),
            ),
        )
        assertEquals(
            "tum hi ho aashiqui 2",
            LyricsMatch.normalize("Tum Hi Ho (Official Video) | Aashiqui 2"),
        )
        assertEquals(
            "Tum Hi Ho",
            LyricsMatch.cleanTitleForSearch("Tum Hi Ho | Official Video"),
        )
        assertEquals(
            "Arijit Singh",
            LyricsMatch.cleanArtistForSearch("Arijit Singh - Topic"),
        )
    }

    @Test fun wrongSongRejectedEvenWithSameArtist() {
        val wrong = candidate(track = "Channa Mereya", duration = 262L)
        assertFalse(
            LyricsMatch.isAcceptable("Tum Hi Ho", "Arijit Singh", 262L, wrong),
        )
    }

    @Test fun farDurationRejectedAsDifferentVersion() {
        // Same title/artist but a much longer live version.
        val live = candidate(duration = 420L)
        assertFalse(
            LyricsMatch.isAcceptable("Tum Hi Ho", "Arijit Singh", 262L, live),
        )
    }

    @Test fun instrumentalAndEmptyRejected() {
        assertFalse(
            LyricsMatch.isAcceptable(
                "Tum Hi Ho", "Arijit Singh", 262L,
                candidate(instrumental = true, synced = null, plain = null),
            ),
        )
        assertFalse(
            LyricsMatch.isAcceptable(
                "Tum Hi Ho", "Arijit Singh", 262L,
                candidate(synced = null, plain = "short"),
            ),
        )
    }

    @Test fun syncedRunningPastSongEndDropped() {
        val wrong = candidate(
            synced = "[00:01.00]a line here\n[09:59.00]way past the end",
            plain = null,
        )
        val (synced, plain) = LyricsMatch.usableLyrics(wrong, 262L)
        assertNull(synced)
        assertNull(plain)
        assertFalse(
            LyricsMatch.isAcceptable("Tum Hi Ho", "Arijit Singh", 262L, wrong),
        )
    }

    @Test fun pickBestChoosesClosestAcceptable() {
        val best = candidate(duration = 263L)
        val worse = candidate(track = "Tum Hi Ho Live", duration = 280L)
        val wrong = candidate(track = "Gerua", artist = "Arijit Singh")
        assertEquals(
            best,
            LyricsMatch.pickBest(
                "Tum Hi Ho", "Arijit Singh", 262L, listOf(wrong, worse, best),
            ),
        )
        assertNull(
            LyricsMatch.pickBest("Tum Hi Ho", "Arijit Singh", 262L, listOf(wrong)),
        )
    }

    @Test fun offsetAdjustmentClampedAndApplied() {
        assertEquals(500L, LyricsOffset.adjust(0L, 1))
        assertEquals(-500L, LyricsOffset.adjust(0L, -1))
        assertEquals(LyricsOffset.MAX_MS, LyricsOffset.adjust(9_800L, 5))
        assertEquals(-LyricsOffset.MAX_MS, LyricsOffset.clamp(-99_000L))
        // Positive offset: line becomes active earlier, tap seeks earlier.
        assertEquals(10_500L, LyricsOffset.effectivePosition(10_000L, 500L))
        assertEquals(9_500L, LyricsOffset.seekTarget(10_000L, 500L))
        assertEquals(0L, LyricsOffset.seekTarget(200L, 500L))
        assertEquals(0L, LyricsOffset.effectivePosition(200L, -500L))
    }

    @Test fun lrcOffsetTagShiftsLines() {
        val lines = LrcParser.parse(
            "[offset:+500]\n[00:01.00]First\n[00:05.00]Second",
        )
        assertEquals(500L, lines[0].timeMs)
        assertEquals(4_500L, lines[1].timeMs)
        val delayed = LrcParser.parse("[offset:-500]\n[00:01.00]First")
        assertEquals(1_500L, delayed[0].timeMs)
    }
}
