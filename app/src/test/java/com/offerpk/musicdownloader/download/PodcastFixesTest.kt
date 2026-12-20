package com.offerpk.musicdownloader.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v3.15 podcast audit fixes. */
class PodcastFixesTest {

    private fun episode(
        id: String = "aaaaaaaaaaa",
        status: PodcastDownloadStatus =
            PodcastDownloadStatus.NOT_DOWNLOADED,
        fileName: String? = null,
        durationMs: Long = 600_000L,
        positionMs: Long = 0L,
        sizeBytes: Long = 0L,
    ) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = "Episode $id",
        show = "Show",
        durationMs = durationMs,
        positionMs = positionMs,
        status = status,
        fileName = fileName,
        sizeBytes = sizeBytes,
        addedAtMs = 1_000L,
    )

    @Test fun positionThrottleIsPerEpisode() {
        // A saved at 600s; B at 598s must still save (old shared
        // throttle skipped it as "within 5s").
        assertTrue(
            PodcastPositionSavePolicy.shouldSave(
                episodeId = "b",
                lastSavedEpisodeId = "a",
                lastSavedPositionMs = 600_000L,
                positionMs = 598_000L,
                finished = false,
                storedPositionMs = 100_000L,
            ),
        )
        // Same episode, small movement: throttled.
        assertFalse(
            PodcastPositionSavePolicy.shouldSave(
                episodeId = "a",
                lastSavedEpisodeId = "a",
                lastSavedPositionMs = 600_000L,
                positionMs = 602_000L,
                finished = false,
                storedPositionMs = 600_000L,
            ),
        )
        // Same episode, real movement / finished: saved.
        assertTrue(
            PodcastPositionSavePolicy.shouldSave(
                episodeId = "a",
                lastSavedEpisodeId = "a",
                lastSavedPositionMs = 600_000L,
                positionMs = 590_000L,
                finished = false,
                storedPositionMs = 600_000L,
            ),
        )
        assertTrue(
            PodcastPositionSavePolicy.shouldSave(
                episodeId = "a",
                lastSavedEpisodeId = "a",
                lastSavedPositionMs = 600_000L,
                positionMs = 600_500L,
                finished = true,
                storedPositionMs = 600_000L,
            ),
        )
    }

    @Test fun gateRejectsCancelledAttemptCallbacks() {
        val gate = PodcastDownloadGate()
        val first = gate.begin("ep1")
        assertTrue(gate.isCurrent("ep1", first))
        gate.invalidate() // cancel
        assertFalse(gate.isCurrent("ep1", first))
        val second = gate.begin("ep1") // quick re-queue, same id
        assertFalse(gate.isCurrent("ep1", first))
        assertTrue(gate.isCurrent("ep1", second))
        assertFalse(gate.isCurrent("ep2", second))
        gate.invalidate()
        assertNull(gate.active())
    }

    @Test fun plannerOnlyDownloadingLandsOrFails() {
        val queued = listOf(
            episode(status = PodcastDownloadStatus.QUEUED),
        )
        // Late done/error on a queued (cancelled + re-queued)
        // episode changes nothing.
        assertEquals(
            PodcastDownloadStatus.QUEUED,
            PodcastEpisodePlanner.markDownloaded(
                queued, "aaaaaaaaaaa", "podcast-x.mp3", 10L,
            )[0].status,
        )
        assertEquals(
            PodcastDownloadStatus.QUEUED,
            PodcastEpisodePlanner.markFailed(
                queued, "aaaaaaaaaaa",
            )[0].status,
        )
        // Downloaded cannot be resurrected into downloading.
        val downloaded = listOf(
            episode(
                status = PodcastDownloadStatus.DOWNLOADED,
                fileName = "podcast-x.mp3",
            ),
        )
        assertEquals(
            PodcastDownloadStatus.DOWNLOADED,
            PodcastEpisodePlanner.markDownloading(
                downloaded, "aaaaaaaaaaa",
            )[0].status,
        )
        // The real path still works.
        val downloading = PodcastEpisodePlanner.markDownloading(
            queued, "aaaaaaaaaaa",
        )
        assertEquals(
            PodcastDownloadStatus.DOWNLOADED,
            PodcastEpisodePlanner.markDownloaded(
                downloading, "aaaaaaaaaaa", "podcast-x.mp3", 10L,
            )[0].status,
        )
    }

    @Test fun stuckDownloadedWithoutSafeFileIsRecoverable() {
        val stuck = sanitizeDecodedEpisode(
            episode(
                status = PodcastDownloadStatus.DOWNLOADED,
                fileName = "../songs/secret.mp3",
                sizeBytes = 999L,
            ),
        )
        assertEquals(
            PodcastDownloadStatus.NOT_DOWNLOADED, stuck.status,
        )
        assertNull(stuck.fileName)
        assertEquals(0L, stuck.sizeBytes)
        val fine = sanitizeDecodedEpisode(
            episode(
                status = PodcastDownloadStatus.DOWNLOADED,
                fileName = "podcast-x.mp3",
                sizeBytes = 999L,
            ),
        )
        assertEquals(PodcastDownloadStatus.DOWNLOADED, fine.status)
        assertEquals(999L, fine.sizeBytes)
    }

    @Test fun decodedNumbersAreClamped() {
        val clean = sanitizeDecodedEpisode(
            episode(
                durationMs = -5L, positionMs = -10L,
                sizeBytes = -1L,
            ).copy(addedAtMs = -3L),
        )
        assertEquals(0L, clean.durationMs)
        assertEquals(0L, clean.positionMs)
        assertEquals(0L, clean.addedAtMs)
        val pastEnd = sanitizeDecodedEpisode(
            episode(durationMs = 100_000L, positionMs = 999_000L),
        )
        assertEquals(100_000L, pastEnd.positionMs)
    }

    @Test fun duplicateSavedEpisodesDecodeOnce() {
        val ep = episode()
        val encoded = PodcastEpisodeStoreCodec.encode(
            listOf(ep, ep, episode(id = "bbbbbbbbbbb")),
        )
        val decoded = PodcastEpisodeStoreCodec.decode(encoded)
        assertEquals(
            listOf("aaaaaaaaaaa", "bbbbbbbbbbb"),
            decoded.map { it.id },
        )
    }

    @Test fun emptyFirstCheckStillSeedsBaseline() {
        // First check found an empty channel: checked time set,
        // seen list empty. The next check must seed, not flood.
        val sub = PodcastSubscription(
            url = "https://www.youtube.com/@SomeShow/videos",
            lastCheckedMs = 5_000L,
            seenIds = emptyList(),
        )
        val (updated, newEntries) =
            PodcastSubscriptionPlanner.applyCheck(
                sub,
                listOf(
                    PodcastFeedEntry("id2", "Two", "Show"),
                    PodcastFeedEntry("id1", "One", "Show"),
                ),
                existingEpisodeIds = emptySet(),
                nowMs = 9_000L,
            )
        assertTrue(newEntries.isEmpty())
        assertEquals(listOf("id2", "id1"), updated.seenIds)
    }

    @Test fun customChannelNameIsValidated() {
        assertEquals(
            "https://www.youtube.com/c/SomeShow/videos",
            PodcastSubscriptionPlanner.normalizeSubscriptionUrl(
                "youtube.com/c/SomeShow",
            ),
        )
        assertNull(
            PodcastSubscriptionPlanner.normalizeSubscriptionUrl(
                "youtube.com/c/..",
            ),
        )
        assertNull(
            PodcastSubscriptionPlanner.normalizeSubscriptionUrl(
                "youtube.com/user/%2e%2e",
            ),
        )
    }

    @Test fun duplicateSubscriptionsDecodeOnce() {
        val sub = PodcastSubscription(
            url = "https://www.youtube.com/@SomeShow/videos",
            lastCheckedMs = -1L,
            lastNewCount = -2,
            seenIds = listOf("a", "a", "b"),
        )
        val decoded = PodcastSubscriptionStoreCodec.decode(
            PodcastSubscriptionStoreCodec.encode(listOf(sub, sub)),
        )
        assertEquals(1, decoded.size)
        assertEquals(0L, decoded[0].lastCheckedMs)
        assertEquals(0, decoded[0].lastNewCount)
        assertEquals(listOf("a", "b"), decoded[0].seenIds)
    }
}
