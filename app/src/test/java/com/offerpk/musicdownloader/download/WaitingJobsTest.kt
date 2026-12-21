package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WaitingJobsTest {

    @Test
    fun facebookAndTiktokHeldJobsAreCollectedWithTheirOwnChoice() {
        val jobs = WaitingJobs.fromStates(
            youtube = DownloadState.Idle,
            facebook = DownloadState.QueuedForWifi(
                url = "https://facebook.example/watch/1",
                category = ContentCategory.NAAT,
                options = "AUDIO:P128",
            ),
            tiktok = DownloadState.QueuedForSchedule(
                url = "https://tiktok.example/v/2",
                category = ContentCategory.QAWWALI,
                options = "tt:mp3_128",
            ),
        )
        assertEquals(2, jobs.size)
        assertEquals("facebook", jobs[0].owner)
        assertEquals(WaitingJobs.Gate.WIFI, jobs[0].gate)
        assertEquals(ContentCategory.NAAT, jobs[0].category)
        assertEquals("AUDIO:P128", jobs[0].options)
        assertEquals("tiktok", jobs[1].owner)
        assertEquals(WaitingJobs.Gate.SCHEDULE, jobs[1].gate)
        assertEquals(ContentCategory.QAWWALI, jobs[1].category)
        assertEquals("tt:mp3_128", jobs[1].options)
    }

    @Test
    fun allThreeGatesKeepStableSourceOrder() {
        val jobs = WaitingJobs.fromStates(
            youtube = DownloadState.QueuedForBudget(
                "https://youtube.example/watch?v=1",
                ContentCategory.SONGS, "yt:mp3_320",
            ),
            facebook = DownloadState.QueuedForSchedule(
                "https://facebook.example/watch/2",
                null, options = "VIDEO:P720",
            ),
            tiktok = DownloadState.QueuedForWifi(
                "https://tiktok.example/v/3",
                ContentCategory.SONGS, "tt:mp3_128",
            ),
        )
        assertEquals(
            listOf("youtube", "facebook", "tiktok"),
            jobs.map { it.owner },
        )
        assertEquals(
            listOf(
                WaitingJobs.Gate.BUDGET,
                WaitingJobs.Gate.SCHEDULE,
                WaitingJobs.Gate.WIFI,
            ),
            jobs.map { it.gate },
        )
        // Null category stays Auto; it is never filled in from
        // another job.
        assertEquals(null, jobs[1].category)
    }

    @Test
    fun nonHeldAndBlankStatesShowNoCard() {
        val jobs = WaitingJobs.fromStates(
            youtube = DownloadState.Downloading("t", 10f, 1L, "s"),
            facebook = DownloadState.QueuedForWifi("  "),
            tiktok = DownloadState.Error("boom"),
        )
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun sameLinkHeldByTwoEnginesStaysTwoJobs() {
        val url = "https://example.com/same"
        val jobs = WaitingJobs.fromStates(
            youtube = DownloadState.Idle,
            facebook = DownloadState.QueuedForWifi(
                url, ContentCategory.NAAT, "AUDIO:P128",
            ),
            tiktok = DownloadState.QueuedForWifi(
                url, ContentCategory.SONGS, "tt:mp3_128",
            ),
        )
        assertEquals(2, jobs.size)
        assertEquals(ContentCategory.NAAT, jobs[0].category)
        assertEquals(ContentCategory.SONGS, jobs[1].category)
    }
}
