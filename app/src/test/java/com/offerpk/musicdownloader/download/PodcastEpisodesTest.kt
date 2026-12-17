package com.offerpk.musicdownloader.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PodcastEpisodesTest {

    private fun episode(
        id: String = "abc12345678",
        title: String = "Episode $id",
        show: String = "Show A",
        durationMs: Long = 3_600_000L,
        positionMs: Long = 0L,
        played: Boolean = false,
        status: PodcastDownloadStatus =
            PodcastDownloadStatus.NOT_DOWNLOADED,
        fileName: String? = null,
        sizeBytes: Long = 0L,
    ) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = title,
        show = show,
        durationMs = durationMs,
        positionMs = positionMs,
        played = played,
        status = status,
        fileName = fileName,
        sizeBytes = sizeBytes,
        addedAtMs = 1_000L,
    )

    @Test
    fun upsertRefreshKeepsResumePlayedAndDownload() {
        val downloaded = episode(
            positionMs = 600_000L,
            played = false,
            status = PodcastDownloadStatus.DOWNLOADED,
            fileName = "podcast-abc12345678.mp3",
            sizeBytes = 42_000_000L,
        )
        val refreshed = PodcastEpisodePlanner.upsert(
            listOf(downloaded),
            episode(title = "Real title", show = "Real show"),
        ).single()
        assertEquals("Real title", refreshed.title)
        assertEquals("Real show", refreshed.show)
        assertEquals(600_000L, refreshed.positionMs)
        assertEquals(PodcastDownloadStatus.DOWNLOADED, refreshed.status)
        assertEquals(42_000_000L, refreshed.sizeBytes)
    }

    @Test
    fun wifiOnlyWaitsOnMeteredAndStartsOnWifi() {
        val queued = PodcastEpisodePlanner.enqueue(
            listOf(episode()), "abc12345678",
            wifiOnly = true, metered = true,
        )
        assertEquals(
            PodcastDownloadStatus.WAITING_WIFI,
            queued.single().status,
        )
        // Blocked: the queue must not hand it out on mobile data.
        assertNull(
            PodcastEpisodePlanner.nextToDownload(
                queued, wifiOnly = true, metered = true,
            ),
        )
        // Wi-Fi arrives: the waiting episode is next.
        assertEquals(
            "abc12345678",
            PodcastEpisodePlanner.nextToDownload(
                queued, wifiOnly = true, metered = false,
            )?.id,
        )
        // Setting off: metered data is allowed.
        assertEquals(
            PodcastDownloadStatus.QUEUED,
            PodcastEpisodePlanner.enqueue(
                listOf(episode()), "abc12345678",
                wifiOnly = false, metered = true,
            ).single().status,
        )
    }

    @Test
    fun queueIsOneAtATimeInAddedOrderAndNeverDoubleQueues() {
        var episodes = listOf(
            episode(id = "aaaaaaaaaaa"),
            episode(id = "bbbbbbbbbbb"),
        )
        episodes = PodcastEpisodePlanner.enqueue(
            episodes, "bbbbbbbbbbb", wifiOnly = false, metered = false,
        )
        episodes = PodcastEpisodePlanner.enqueue(
            episodes, "aaaaaaaaaaa", wifiOnly = false, metered = false,
        )
        // Added order wins, not tap order.
        assertEquals(
            "aaaaaaaaaaa",
            PodcastEpisodePlanner.nextToDownload(
                episodes, wifiOnly = false, metered = false,
            )?.id,
        )
        episodes = PodcastEpisodePlanner.markDownloading(
            episodes, "aaaaaaaaaaa",
        )
        assertNull(
            PodcastEpisodePlanner.nextToDownload(
                episodes, wifiOnly = false, metered = false,
            ),
        )
        // Re-queueing a downloading/downloaded episode changes nothing.
        val again = PodcastEpisodePlanner.enqueue(
            episodes, "aaaaaaaaaaa", wifiOnly = false, metered = false,
        )
        assertEquals(
            PodcastDownloadStatus.DOWNLOADING,
            again.first().status,
        )
    }

    @Test
    fun resumePlanningPerEpisode() {
        assertEquals(
            0L,
            PodcastEpisodePlanner.resumePositionMs(
                episode(positionMs = 5_000L),
            ),
        )
        assertEquals(
            600_000L,
            PodcastEpisodePlanner.resumePositionMs(
                episode(positionMs = 600_000L),
            ),
        )
        assertEquals(
            0L,
            PodcastEpisodePlanner.resumePositionMs(
                episode(positionMs = 600_000L, played = true),
            ),
        )
        assertEquals(
            0L,
            PodcastEpisodePlanner.resumePositionMs(
                episode(positionMs = 3_595_000L),
            ),
        )
    }

    @Test
    fun finishingMarksPlayedAndSeekingBackUnplays() {
        var episodes = listOf(episode())
        episodes = PodcastEpisodePlanner.updatePosition(
            episodes, "abc12345678",
            positionMs = 3_595_000L, durationMs = 3_600_000L,
        )
        assertTrue(episodes.single().played)
        assertEquals(0L, episodes.single().positionMs)

        episodes = PodcastEpisodePlanner.updatePosition(
            episodes, "abc12345678",
            positionMs = 300_000L, durationMs = 3_600_000L,
        )
        assertFalse(episodes.single().played)
        assertEquals(300_000L, episodes.single().positionMs)

        episodes = PodcastEpisodePlanner.setPlayed(
            episodes, "abc12345678", played = true,
        )
        assertTrue(episodes.single().played)
        episodes = PodcastEpisodePlanner.setPlayed(
            episodes, "abc12345678", played = false,
        )
        assertFalse(episodes.single().played)
        assertEquals(0L, episodes.single().positionMs)
    }

    @Test
    fun storageIsPerShowDownloadedOnly() {
        val episodes = listOf(
            episode(
                id = "aaaaaaaaaaa", show = "Show A",
                status = PodcastDownloadStatus.DOWNLOADED,
                fileName = "podcast-aaaaaaaaaaa.mp3",
                sizeBytes = 10_000_000L,
            ),
            episode(
                id = "bbbbbbbbbbb", show = "Show A",
                status = PodcastDownloadStatus.DOWNLOADED,
                fileName = "podcast-bbbbbbbbbbb.mp3",
                sizeBytes = 5_000_000L,
            ),
            episode(
                id = "ccccccccccc", show = "Show B",
                status = PodcastDownloadStatus.DOWNLOADED,
                fileName = "podcast-ccccccccccc.m4a",
                sizeBytes = 20_000_000L,
            ),
            episode(
                id = "ddddddddddd", show = "Show B",
                status = PodcastDownloadStatus.QUEUED,
                sizeBytes = 99_000_000L,
            ),
        )
        assertEquals(
            listOf("Show B" to 20_000_000L, "Show A" to 15_000_000L),
            PodcastEpisodePlanner.storageByShow(episodes),
        )
        assertEquals(
            35_000_000L,
            PodcastEpisodePlanner.totalDownloadedBytes(episodes),
        )
    }

    @Test
    fun deleteNeedsConfirmationAndPodcastFileNameOnly() {
        val downloaded = episode(
            status = PodcastDownloadStatus.DOWNLOADED,
            fileName = "podcast-abc12345678.mp3",
            sizeBytes = 1_000L,
        )
        assertNull(
            PodcastEpisodePlanner.deletableFileName(
                downloaded, confirmed = false,
            ),
        )
        assertEquals(
            "podcast-abc12345678.mp3",
            PodcastEpisodePlanner.deletableFileName(
                downloaded, confirmed = true,
            ),
        )
        // A library song path can never be named for deletion.
        for (unsafe in listOf(
            "../Songs/abc12345678.mp3",
            "Songs/abc12345678.mp3",
            "abc12345678.mp3",
            "..\\podcast-abc12345678.mp3",
        )) {
            assertNull(
                unsafe,
                PodcastEpisodePlanner.deletableFileName(
                    downloaded.copy(fileName = unsafe),
                    confirmed = true,
                ),
            )
        }
        // Not downloaded: nothing to delete.
        assertNull(
            PodcastEpisodePlanner.deletableFileName(
                episode(), confirmed = true,
            ),
        )
    }

    @Test
    fun restartRequeuesStuckDownloading() {
        val restored = PodcastEpisodePlanner.restoreAfterRestart(
            listOf(
                episode(status = PodcastDownloadStatus.DOWNLOADING),
                episode(
                    id = "bbbbbbbbbbb",
                    status = PodcastDownloadStatus.DOWNLOADED,
                    fileName = "podcast-bbbbbbbbbbb.mp3",
                ),
            ),
        )
        assertEquals(PodcastDownloadStatus.QUEUED, restored[0].status)
        assertEquals(PodcastDownloadStatus.DOWNLOADED, restored[1].status)
    }

    @Test
    fun codecRoundTripsAndSkipsCorruptLines() {
        val episodes = listOf(
            episode(
                title = "Title\twith\nbreaks & symbols?",
                positionMs = 123_000L,
                status = PodcastDownloadStatus.DOWNLOADED,
                fileName = "podcast-abc12345678.mp3",
                sizeBytes = 7_654_321L,
            ),
            episode(id = "bbbbbbbbbbb", played = true),
        )
        val decoded = PodcastEpisodeStoreCodec.decode(
            PodcastEpisodeStoreCodec.encode(episodes) +
                "\ncorrupt-line-without-fields",
        )
        assertEquals(2, decoded.size)
        assertEquals(episodes[0].title, decoded[0].title)
        assertEquals(123_000L, decoded[0].positionMs)
        assertEquals(
            PodcastDownloadStatus.DOWNLOADED, decoded[0].status,
        )
        assertEquals(7_654_321L, decoded[0].sizeBytes)
        assertTrue(decoded[1].played)
        assertTrue(PodcastEpisodeStoreCodec.decode(null).isEmpty())
        assertTrue(PodcastEpisodeStoreCodec.decode("").isEmpty())
    }
}
