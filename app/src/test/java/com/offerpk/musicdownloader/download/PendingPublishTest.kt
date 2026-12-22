package com.offerpk.musicdownloader.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R1 pending publish (v3.52): a failed public publish is
 * recorded and retried at next app start, never silent —
 * and reconciliation can never delete user audio.
 */
class PendingPublishTest {

    @Test fun publishReadBackMismatchKeepsPrivateAndPending() {
        assertTrue(
            PendingPublish.publishProven(
                publishedExists = true,
                publishedLength = 5000L,
                sourceLength = 5000L,
            ),
        )
        // Mismatch / missing / zero source: not proven, so
        // the caller keeps the private path + pending entry
        // and Done still tells the truth about the song.
        assertFalse(
            PendingPublish.publishProven(
                publishedExists = true,
                publishedLength = 4999L,
                sourceLength = 5000L,
            ),
        )
        assertFalse(
            PendingPublish.publishProven(
                publishedExists = false,
                publishedLength = 5000L,
                sourceLength = 5000L,
            ),
        )
        assertFalse(
            PendingPublish.publishProven(
                publishedExists = true,
                publishedLength = 0L,
                sourceLength = 0L,
            ),
        )
    }

    @Test fun reconcileMissingFileClearsEntryNeverDeletes() {
        assertEquals(
            PendingPublish.ReconcileDecision.REPUBLISH,
            PendingPublish.reconcileDecision(fileExists = true),
        )
        assertEquals(
            PendingPublish.ReconcileDecision.CLEAR_ENTRY_ONLY,
            PendingPublish.reconcileDecision(fileExists = false),
        )
        // Entry round-trips through the prefs encoding,
        // category and engine intact; junk lines are dropped.
        val entry = PendingPublish.Entry(
            privatePath = "/data/MusicDownloader/Naat/a.mp3",
            isVideo = false,
            categoryFolder = "Naat",
            engine = "facebook",
            atMs = 123456L,
        )
        assertEquals(
            listOf(entry),
            PendingPublish.decode(
                PendingPublish.encode(listOf(entry)) + "\njunk",
            ),
        )
        assertEquals(
            emptyList<PendingPublish.Entry>(),
            PendingPublish.decode(null),
        )
    }
}
