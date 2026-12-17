package com.offerpk.musicdownloader.download

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DuplicateSafetyTest {

    private val app = "com.offerpk.musicdownloader"

    private fun candidate(
        owner: String? = app,
        pending: Boolean = false,
        size: Long = 1_000L,
    ) = DuplicateSafety.Candidate(owner, pending, size)

    @Test
    fun provenIdenticalOwnedCopyMayBeDeleted() {
        assertEquals(
            DuplicateSafety.Decision.DELETE_IDENTICAL,
            DuplicateSafety.decide(candidate(), app, 1_000L, true),
        )
    }

    @Test
    fun sameNameDifferentContentIsAlwaysKept() {
        // Another song with the same title, a user-edited/replaced
        // file, or a different quality: hash differs, never delete.
        assertEquals(
            DuplicateSafety.Decision.KEEP,
            DuplicateSafety.decide(candidate(), app, 1_000L, false),
        )
    }

    @Test
    fun unprovenContentIsKept() {
        // Existing file unreadable / hash failed: no proof, no delete.
        assertEquals(
            DuplicateSafety.Decision.KEEP,
            DuplicateSafety.decide(candidate(), app, 1_000L, null),
        )
    }

    @Test
    fun differentSizeIsKeptWithoutHashing() {
        val other = candidate(size = 2_000L)
        assertFalse(DuplicateSafety.needsContentProof(other, app, 1_000L))
        assertEquals(
            DuplicateSafety.Decision.KEEP,
            DuplicateSafety.decide(other, app, 1_000L, true),
        )
    }

    @Test
    fun otherAppsRowIsNeverDeleted() {
        val foreign = candidate(owner = "com.example.player")
        assertFalse(DuplicateSafety.needsContentProof(foreign, app, 1_000L))
        assertEquals(
            DuplicateSafety.Decision.KEEP,
            DuplicateSafety.decide(foreign, app, 1_000L, true),
        )
        val unknownOwner = candidate(owner = null)
        assertEquals(
            DuplicateSafety.Decision.KEEP,
            DuplicateSafety.decide(unknownOwner, app, 1_000L, true),
        )
    }

    @Test
    fun pendingRowIsNeverDeleted() {
        // An in-flight publish of ours must not be removed under it.
        val pending = candidate(pending = true)
        assertFalse(DuplicateSafety.needsContentProof(pending, app, 1_000L))
        assertEquals(
            DuplicateSafety.Decision.KEEP,
            DuplicateSafety.decide(pending, app, 1_000L, true),
        )
    }

    @Test
    fun emptyOrUnknownSizesAreKept() {
        assertEquals(
            DuplicateSafety.Decision.KEEP,
            DuplicateSafety.decide(candidate(size = 0L), app, 0L, true),
        )
        assertEquals(
            DuplicateSafety.Decision.KEEP,
            DuplicateSafety.decide(candidate(size = -1L), app, 1_000L, true),
        )
    }

    @Test
    fun hashingIsWorthwhileOnlyForPlausibleDuplicates() {
        assertTrue(DuplicateSafety.needsContentProof(candidate(), app, 1_000L))
    }

    @Test
    fun sha256MatchesKnownVectorAndDistinguishesContent() {
        // SHA-256("abc"), the standard test vector.
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            DuplicateSafety.sha256Hex(
                ByteArrayInputStream("abc".toByteArray()),
            ),
        )
        val a = DuplicateSafety.sha256Hex(
            ByteArrayInputStream(ByteArray(200_000) { 1 }),
        )
        val b = DuplicateSafety.sha256Hex(
            ByteArrayInputStream(ByteArray(200_000) { 2 }),
        )
        assertFalse(a == b)
        assertEquals(
            a,
            DuplicateSafety.sha256Hex(
                ByteArrayInputStream(ByteArray(200_000) { 1 }),
            ),
        )
    }

    @Test
    fun uniqueNameKeepsFreeNameAndSkipsTakenOnes() {
        assertEquals(
            "song.mp3",
            DuplicateSafety.uniqueName("song.mp3", listOf("other.mp3")),
        )
        assertEquals(
            "song (1).mp3",
            DuplicateSafety.uniqueName("song.mp3", listOf("song.mp3")),
        )
        assertEquals(
            "song (2).mp3",
            DuplicateSafety.uniqueName(
                "song.mp3",
                listOf("song.mp3", "song (1).mp3"),
            ),
        )
        // Case-insensitive collision, like display names.
        assertEquals(
            "Song (1).mp3",
            DuplicateSafety.uniqueName("Song.mp3", listOf("song.MP3")),
        )
        // No extension and dotfile names stay intact.
        assertEquals(
            "track (1)",
            DuplicateSafety.uniqueName("track", listOf("track")),
        )
        assertEquals(
            ".hidden (1)",
            DuplicateSafety.uniqueName(".hidden", listOf(".hidden")),
        )
    }
}
