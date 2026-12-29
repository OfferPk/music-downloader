package com.offerpk.musicdownloader.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Pure queue / notification state for foreground podcast downloads
 * (v2.62): when the foreground service must run, what its
 * notification says, and that cancelling the podcast queue can
 * never name anything outside the episode list.
 */
class PodcastForegroundTest {

    private fun episode(
        id: String,
        status: PodcastDownloadStatus,
        title: String = "Episode $id",
        progressPercent: Int = -1,
    ) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = title,
        status = status,
        progressPercent = progressPercent,
        addedAtMs = 1_000L,
    )

    @Test
    fun idleAndFinishedQueuesNeedNoForegroundService() {
        assertNull(PodcastForegroundPolicy.from(emptyList(), wifiBlocked = false))
        assertNull(
            PodcastForegroundPolicy.from(
                listOf(
                    episode("a", PodcastDownloadStatus.DOWNLOADED),
                    episode("b", PodcastDownloadStatus.FAILED),
                    episode("c", PodcastDownloadStatus.NOT_DOWNLOADED),
                ),
                wifiBlocked = false,
            ),
        )
    }

    @Test
    fun waitingForWifiAloneDoesNotKeepServiceAlive() {
        // Hours of foreground service (and dataSync budget) must
        // not burn just waiting for Wi-Fi.
        assertNull(
            PodcastForegroundPolicy.from(
                listOf(episode("a", PodcastDownloadStatus.WAITING_WIFI)),
                wifiBlocked = true,
            ),
        )
        // Queued but Wi-Fi-blocked on metered data: same.
        assertNull(
            PodcastForegroundPolicy.from(
                listOf(episode("a", PodcastDownloadStatus.QUEUED)),
                wifiBlocked = true,
            ),
        )
    }

    @Test
    fun queuedEpisodeThatMayStartRunsForeground() {
        val status = PodcastForegroundPolicy.from(
            listOf(
                episode("a", PodcastDownloadStatus.QUEUED),
                episode("b", PodcastDownloadStatus.QUEUED),
            ),
            wifiBlocked = false,
        )
        assertNull(status?.activeId)
        assertEquals("Episode a", status?.title)
        assertEquals(-1, status?.progressPercent)
        // One is next, one remains behind it.
        assertEquals(1, status?.queuedCount)
        assertEquals(0, status?.waitingWifiCount)
    }

    @Test
    fun waitingEpisodeStartsForegroundWhenWifiArrives() {
        val status = PodcastForegroundPolicy.from(
            listOf(episode("a", PodcastDownloadStatus.WAITING_WIFI)),
            wifiBlocked = false,
        )
        assertEquals("Episode a", status?.title)
        assertEquals(0, status?.queuedCount)
        // v4.41: the shown next episode is in
        // neither count (no double count).
        assertEquals(0, status?.waitingWifiCount)
    }

    @Test
    fun activeDownloadKeepsServiceEvenIfWifiDrops() {
        // The Wi-Fi gate applies before an episode starts, never
        // mid-episode: an active download always stays foreground.
        val status = PodcastForegroundPolicy.from(
            listOf(
                episode(
                    "a", PodcastDownloadStatus.DOWNLOADING,
                    progressPercent = 42,
                ),
                episode("b", PodcastDownloadStatus.QUEUED),
                episode("c", PodcastDownloadStatus.WAITING_WIFI),
            ),
            wifiBlocked = true,
        )
        assertEquals("a", status?.activeId)
        assertEquals(42, status?.progressPercent)
        // v4.41: waiting counted once, not also
        // as queued (notification adds both).
        assertEquals(1, status?.queuedCount)
        assertEquals(1, status?.waitingWifiCount)
    }

    @Test
    fun progressIsClampedForNotification() {
        val status = PodcastForegroundPolicy.from(
            listOf(
                episode(
                    "a", PodcastDownloadStatus.DOWNLOADING,
                    progressPercent = 140,
                ),
            ),
            wifiBlocked = false,
        )
        assertEquals(100, status?.progressPercent)
    }

    @Test
    fun cancelAllClearsOnlyPodcastQueueWork() {
        val episodes = listOf(
            episode("a", PodcastDownloadStatus.DOWNLOADING, progressPercent = 10),
            episode("b", PodcastDownloadStatus.QUEUED),
            episode("c", PodcastDownloadStatus.WAITING_WIFI),
            episode("d", PodcastDownloadStatus.DOWNLOADED),
            episode("e", PodcastDownloadStatus.FAILED),
        )
        val cancelled = PodcastEpisodePlanner.cancelAllQueued(episodes)
        assertEquals(
            listOf(
                PodcastDownloadStatus.NOT_DOWNLOADED,
                PodcastDownloadStatus.NOT_DOWNLOADED,
                PodcastDownloadStatus.NOT_DOWNLOADED,
                PodcastDownloadStatus.DOWNLOADED,
                PodcastDownloadStatus.FAILED,
            ),
            cancelled.map { it.status },
        )
        // Nothing left for the foreground service to protect.
        assertNull(PodcastForegroundPolicy.from(cancelled, wifiBlocked = false))
        // A cancelled episode can be queued again (retry resumes
        // the kept partial in the engine).
        val retried = PodcastEpisodePlanner.enqueue(
            cancelled, "a", wifiOnly = false, metered = false,
        )
        assertEquals(
            PodcastDownloadStatus.QUEUED,
            retried.first { it.id == "a" }.status,
        )
    }

    @Test
    fun restartRequeueBecomesForegroundWork() {
        // Process death mid-download: DOWNLOADING restores to
        // QUEUED, which is startable foreground work once the
        // engine is ready — no tab visit needed.
        val restored = PodcastEpisodePlanner.restoreAfterRestart(
            listOf(
                episode(
                    "a", PodcastDownloadStatus.DOWNLOADING,
                    progressPercent = 77,
                ),
            ),
        )
        assertEquals(PodcastDownloadStatus.QUEUED, restored.single().status)
        val status = PodcastForegroundPolicy.from(restored, wifiBlocked = false)
        assertEquals("Episode a", status?.title)
        // But restart on metered data with Wi-Fi-only still waits.
        assertNull(PodcastForegroundPolicy.from(restored, wifiBlocked = true))
    }

    @Test
    fun notificationKeyChangesOnlyWithVisibleState() {
        val downloading = listOf(
            episode(
                "a", PodcastDownloadStatus.DOWNLOADING,
                progressPercent = 10,
            ),
        )
        val key10 = PodcastForegroundPolicy.notificationKey(
            PodcastForegroundPolicy.from(downloading, wifiBlocked = false),
        )
        val same = PodcastForegroundPolicy.notificationKey(
            PodcastForegroundPolicy.from(downloading, wifiBlocked = false),
        )
        val key11 = PodcastForegroundPolicy.notificationKey(
            PodcastForegroundPolicy.from(
                listOf(
                    episode(
                        "a", PodcastDownloadStatus.DOWNLOADING,
                        progressPercent = 11,
                    ),
                ),
                wifiBlocked = false,
            ),
        )
        assertEquals(key10, same)
        assertNotEquals(key10, key11)
        assertNotEquals(
            key10,
            PodcastForegroundPolicy.notificationKey(null),
        )
    }
}
