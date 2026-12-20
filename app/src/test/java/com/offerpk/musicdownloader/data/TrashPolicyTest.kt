package com.offerpk.musicdownloader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 30-day trash rules (v3.09): retention maths only — expiry
 * labels a song, it never deletes one. Permanent deletion
 * exists only behind explicit confirmation in the trash UI.
 */
class TrashPolicyTest {

    private val day = TrashPolicy.DAY_MS
    private val trashedAt = 1_700_000_000_000L

    @Test fun freshTrashHasFullRetention() {
        assertEquals(30, TrashPolicy.daysLeft(trashedAt, trashedAt))
        assertFalse(TrashPolicy.isExpired(trashedAt, trashedAt))
        assertEquals(
            trashedAt + 30 * day,
            TrashPolicy.expiresAt(trashedAt),
        )
    }

    @Test fun daysLeftRoundsUpToLastMoment() {
        assertEquals(
            29,
            TrashPolicy.daysLeft(trashedAt, trashedAt + day),
        )
        assertEquals(
            1,
            TrashPolicy.daysLeft(
                trashedAt, trashedAt + 30 * day - 1L,
            ),
        )
        assertFalse(
            TrashPolicy.isExpired(
                trashedAt, trashedAt + 30 * day - 1L,
            ),
        )
    }

    @Test fun expiredAtExactlyThirtyDays() {
        val at = trashedAt + 30 * day
        assertEquals(0, TrashPolicy.daysLeft(trashedAt, at))
        assertTrue(TrashPolicy.isExpired(trashedAt, at))
        // Long past expiry it stays expired (and kept) — the
        // policy has no delete action at any age.
        assertTrue(
            TrashPolicy.isExpired(trashedAt, at + 365 * day),
        )
        assertEquals(
            0,
            TrashPolicy.daysLeft(trashedAt, at + 365 * day),
        )
    }

    @Test fun clockMovedBackReadsAsFullRetention() {
        assertEquals(
            30,
            TrashPolicy.daysLeft(trashedAt, trashedAt - 5 * day),
        )
        assertFalse(
            TrashPolicy.isExpired(trashedAt, trashedAt - 5 * day),
        )
    }

    @Test fun freeFileNameNeverReusesAnExistingName() {
        // v3.25: trash must never delete/overwrite its target —
        // when source and target were the same file it deleted
        // its own audio.
        assertEquals(
            "7_song.mp3",
            TrashPolicy.freeFileName("7_song.mp3", emptySet()),
        )
        assertEquals(
            "7_song (1).mp3",
            TrashPolicy.freeFileName(
                "7_song.mp3", setOf("7_song.mp3"),
            ),
        )
        assertEquals(
            "7_song (2).mp3",
            TrashPolicy.freeFileName(
                "7_song.mp3",
                setOf("7_song.mp3", "7_song (1).mp3"),
            ),
        )
        assertEquals(
            "noext (1)",
            TrashPolicy.freeFileName("noext", setOf("noext")),
        )
    }

    @Test fun restoredNameKeepsBothCopiesSideBySide() {
        // Original spot free: exact name back.
        assertEquals(
            "Song [abc].m4a",
            TrashPolicy.restoredFileName(
                "Song [abc].m4a", setOf("Other.m4a"),
            ),
        )
        // Re-downloaded copy lives there: restored copy beside
        // it, neither overwritten.
        assertEquals(
            "Song [abc] (restored).m4a",
            TrashPolicy.restoredFileName(
                "Song [abc].m4a", setOf("Song [abc].m4a"),
            ),
        )
        assertEquals(
            "Song [abc] (restored 2).m4a",
            TrashPolicy.restoredFileName(
                "Song [abc].m4a",
                setOf(
                    "Song [abc].m4a",
                    "Song [abc] (restored).m4a",
                ),
            ),
        )
    }

    @Test fun expiredSubsetOnlyTrashedAndOld() {
        fun song(id: Long, trashed: Long?) = Song(
            id = id,
            videoId = "v$id",
            title = "T$id",
            uploader = "U",
            durationSec = 10L,
            filePath = "/music/$id.mp3",
            thumbnailPath = null,
            trashedAt = trashed,
        )
        val now = trashedAt + 31 * day
        val songs = listOf(
            song(1L, trashedAt),
            song(2L, now - day),
            song(3L, null),
        )
        assertEquals(
            listOf(1L),
            TrashPolicy.expired(songs, now).map { it.id },
        )
    }
}
