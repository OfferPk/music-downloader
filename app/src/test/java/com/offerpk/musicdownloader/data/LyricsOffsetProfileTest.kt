package com.offerpk.musicdownloader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lyrics sync offset profiles: per-song profile vs all-songs
 * default, tap-to-sync, speed-change timing, unsynced fallback and
 * the backup merge that carries a profile across phones.
 */
class LyricsOffsetProfileTest {

    @Test fun perSongProfileWinsOverGlobalDefault() {
        assertEquals(1_500L, LyricsOffset.resolve(true, 1_500L, -500L))
        assertEquals(-500L, LyricsOffset.resolve(false, 1_500L, -500L))
    }

    @Test fun explicitZeroProfileIsHonoured() {
        // Reset-to-zero for one song must not fall back to a
        // non-zero all-songs default.
        assertEquals(0L, LyricsOffset.resolve(true, 0L, 2_000L))
        assertEquals(2_000L, LyricsOffset.resolve(false, 0L, 2_000L))
    }

    @Test fun resolveClampsBothSides() {
        assertEquals(
            LyricsOffset.MAX_MS,
            LyricsOffset.resolve(true, 99_000L, 0L),
        )
        assertEquals(
            -LyricsOffset.MAX_MS,
            LyricsOffset.resolve(false, 0L, -99_000L),
        )
    }

    @Test fun tapToSyncAlignsLineToCurrentPosition() {
        // Line stamped 12s is being sung at 10s: lyrics run 2s late,
        // so the offset shifts them 2s earlier.
        val offset = LyricsOffset.tapToSyncOffset(12_000L, 10_000L)
        assertEquals(2_000L, offset)
        val lines = LrcParser.parse("[00:12.00]Now\n[00:16.00]Next")
        assertEquals(
            0,
            LrcParser.activeIndex(
                lines,
                LyricsOffset.effectivePosition(10_000L, offset),
            ),
        )
        // Tapping a line stamped earlier than the position (lyrics
        // running early) gives a negative offset.
        assertEquals(-3_000L, LyricsOffset.tapToSyncOffset(7_000L, 10_000L))
        // A stray tap far away is clamped, never minutes off.
        assertEquals(
            LyricsOffset.MAX_MS,
            LyricsOffset.tapToSyncOffset(600_000L, 0L),
        )
        assertEquals(
            -LyricsOffset.MAX_MS,
            LyricsOffset.tapToSyncOffset(0L, 600_000L),
        )
    }

    @Test fun speedChangeKeepsOffsetInMediaTime() {
        // Same media position, any speed: same active line. The
        // offset is not scaled by speed.
        val lines = LrcParser.parse("[00:10.00]A\n[00:20.00]B")
        for (speed in listOf(0.5f, 1f, 1.5f, 2f)) {
            val effective = LyricsOffset.effectivePositionAt(
                positionMs = 19_000L,
                elapsedWallMs = 0L,
                speed = speed,
                offsetMs = 1_500L,
            )
            assertEquals(20_500L, effective)
            assertEquals(1, LrcParser.activeIndex(lines, effective))
        }
        // Wall-clock projection does scale: 1s of wall time at 2x
        // advances the media position by 2s, at 0.5x by 0.5s.
        assertEquals(
            12_000L,
            LyricsOffset.projectedPosition(10_000L, 1_000L, 2f),
        )
        assertEquals(
            10_500L,
            LyricsOffset.projectedPosition(10_000L, 1_000L, 0.5f),
        )
        // Highlight projected between position reports stays in step
        // after a speed change: anchored at 18s, 1s wall at 2x with
        // a +0 offset reaches the 20s line exactly.
        assertEquals(
            1,
            LrcParser.activeIndex(
                lines,
                LyricsOffset.effectivePositionAt(18_000L, 1_000L, 2f, 0L),
            ),
        )
    }

    @Test fun oddSpeedsAndElapsedAreSafe() {
        assertEquals(1f, LyricsOffset.sanitizeSpeed(Float.NaN))
        assertEquals(1f, LyricsOffset.sanitizeSpeed(0f))
        assertEquals(1f, LyricsOffset.sanitizeSpeed(-2f))
        assertEquals(4f, LyricsOffset.sanitizeSpeed(99f))
        assertEquals(0.25f, LyricsOffset.sanitizeSpeed(0.01f))
        // Negative elapsed never rewinds the highlight.
        assertEquals(
            10_000L,
            LyricsOffset.projectedPosition(10_000L, -5_000L, 2f),
        )
    }

    @Test fun unsyncedLyricsFallBackSafely() {
        assertEquals(
            LyricsDisplay.SYNCED,
            LyricsDisplayPolicy.decide("[00:01.00]A\n[00:02.00]B", "plain"),
        )
        // Synced text with no timed lines must not blank the sheet.
        assertEquals(
            LyricsDisplay.PLAIN,
            LyricsDisplayPolicy.decide("[ti:Title]\nno timing here", "words"),
        )
        assertEquals(
            LyricsDisplay.PLAIN,
            LyricsDisplayPolicy.decide(null, "just plain lyrics"),
        )
        assertEquals(
            LyricsDisplay.PLAIN,
            LyricsDisplayPolicy.decide("", "just plain lyrics"),
        )
        assertEquals(
            LyricsDisplay.NONE,
            LyricsDisplayPolicy.decide("[ti:Title]", null),
        )
        assertEquals(LyricsDisplay.NONE, LyricsDisplayPolicy.decide(null, null))
        assertEquals(LyricsDisplay.NONE, LyricsDisplayPolicy.decide(" ", " "))
    }

    @Test fun backupMergeKeepsExplicitZeroProfile() {
        val existing = BackupLyrics(
            syncedLrc = "[00:01.00]A",
            plainLyrics = null,
            offsetMs = 0L,
            hasOffsetProfile = true,
        )
        val backup = BackupLyrics(
            syncedLrc = "[00:01.00]A",
            plainLyrics = null,
            offsetMs = 2_000L,
            hasOffsetProfile = true,
        )
        val merged = mergeLyrics(existing, backup)
        assertEquals(0L, merged.offsetMs)
        assertTrue(merged.hasOffsetProfile)
        assertFalse(merged.changed)
    }

    @Test fun backupMergeAdoptsProfileWhenFollowingDefault() {
        val existing = BackupLyrics(
            syncedLrc = "[00:01.00]A",
            plainLyrics = null,
        )
        val backup = BackupLyrics(
            syncedLrc = "[00:01.00]A",
            plainLyrics = null,
            offsetMs = -1_500L,
            hasOffsetProfile = true,
        )
        val merged = mergeLyrics(existing, backup)
        assertEquals(-1_500L, merged.offsetMs)
        assertTrue(merged.hasOffsetProfile)
        assertTrue(merged.changed)
    }

    @Test fun backupFormatRoundTripsProfileAndGlobalDefault() {
        val data = BackupData(
            version = BackupFormat.VERSION,
            exportedAt = 1L,
            songs = listOf(
                BackupSong(
                    videoId = "abc",
                    title = "Song",
                    uploader = "Uploader",
                    isFavourite = false,
                    lyrics = BackupLyrics(
                        syncedLrc = "[00:01.00]A",
                        plainLyrics = null,
                        offsetMs = 0L,
                        hasOffsetProfile = true,
                    ),
                ),
            ),
            libraries = emptyList(),
            settings = BackupSettings(lyricsGlobalOffsetMs = 1_000L),
        )
        val parsed = BackupFormat.parse(BackupFormat.toJson(data))
        val lyrics = parsed.songs.single().lyrics
        assertEquals(0L, lyrics?.offsetMs)
        assertEquals(true, lyrics?.hasOffsetProfile)
        assertEquals(1_000L, parsed.settings?.lyricsGlobalOffsetMs)
    }
}
