package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.ui.LibraryMissingRedownloadPlanner
import com.offerpk.musicdownloader.update.UpdateDownloadPolicy
import com.offerpk.musicdownloader.update.UpdateManualAction
import com.offerpk.musicdownloader.update.UpdateTruthPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.36 asal gaps: library missing re-download,
 * queue truth (podcast cap-held / failed dismiss /
 * move-to-front / Cancel label rule), held reason +
 * age codec v4, updater manual-action truth.
 * Pure rules only — no engine, no file system.
 */
class AsalGapsV436DownloadTest {

    private fun song(
        id: Long,
        videoId: String,
        category: String = "SONGS",
        filePath: String = "/tmp/$id.mp3",
    ) = Song(
        id = id,
        videoId = videoId,
        title = "Track $id",
        uploader = "Artist",
        durationSec = 180,
        filePath = filePath,
        thumbnailPath = null,
        dateAdded = id,
        category = category,
    )

    private fun episode(
        id: String,
        status: PodcastDownloadStatus,
        capHeld: Boolean = false,
        fileName: String? = null,
        sizeBytes: Long = 0L,
    ) = PodcastEpisode(
        id = id,
        url = "https://www.youtube.com/watch?v=$id",
        title = "Episode $id",
        show = "Show",
        status = status,
        fileName = fileName,
        sizeBytes = sizeBytes,
        capHeld = capHeld,
    )

    // ---- 1. Library missing re-download planner ----

    @Test
    fun redownloadBucketsAlwaysSumToSelected() {
        val selected = listOf(
            song(1, "dQw4w9WgXcQ"), // missing, clean
            song(2, "dQw4w9WgXcR", category = "NAAT"), // present
            song(3, "ig-12345678"), // missing, foreign id
            song(4, "dQw4w9WgXcS", category = "BOGUS"), // unknown
            song(5, "12345678901"), // missing, numeric TikTok
        )
        val plan = LibraryMissingRedownloadPlanner.plan(
            selected,
        ) { path -> path == "/tmp/2.mp3" }
        assertEquals(1, plan.items.size)
        assertEquals(1, plan.presentCount)
        assertEquals(2, plan.notDownloadableCount)
        assertEquals(1, plan.unknownCategoryCount)
        assertEquals(
            plan.selectedCount,
            plan.items.size + plan.presentCount +
                plan.notDownloadableCount +
                plan.unknownCategoryCount,
        )
        assertEquals(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            plan.items[0].watchUrl,
        )
    }

    @Test
    fun redownloadReferencePathCountsPresent() {
        val selected = listOf(
            song(
                1, "dQw4w9WgXcQ",
                filePath = "content://media/external/audio/9",
            ),
        )
        // File check says no plain file; reference wins.
        val plan = LibraryMissingRedownloadPlanner.plan(
            selected,
        ) { false }
        assertEquals(0, plan.items.size)
        assertEquals(1, plan.presentCount)
    }

    @Test
    fun redownloadPresentBeatsUnknownAndForeign() {
        val selected = listOf(
            song(1, "ig-12345678", category = "BOGUS"),
        )
        val plan = LibraryMissingRedownloadPlanner.plan(
            selected,
        ) { true }
        assertEquals(1, plan.presentCount)
        assertEquals(0, plan.unknownCategoryCount)
        assertEquals(0, plan.notDownloadableCount)
    }

    @Test
    fun redownloadKeepsOwnCategoryPerItem() {
        val selected = listOf(
            song(1, "dQw4w9WgXcQ", category = "NAAT"),
            song(2, "dQw4w9WgXcR", category = "QAWWALI"),
            song(3, "dQw4w9WgXcS", category = "NAAT"),
        )
        val plan = LibraryMissingRedownloadPlanner.plan(
            selected,
        ) { false }
        assertEquals(
            listOf(
                ContentCategory.NAAT,
                ContentCategory.QAWWALI,
                ContentCategory.NAAT,
            ),
            plan.items.map { it.category },
        )
        assertEquals(
            mapOf(
                ContentCategory.NAAT to 2,
                ContentCategory.QAWWALI to 1,
            ),
            plan.countsByCategory(),
        )
    }

    @Test
    fun redownloadOutcomesCountedAndSelectionOnlyAcceptedClears() {
        val plan = LibraryMissingRedownloadPlanner.plan(
            listOf(
                song(1, "dQw4w9WgXcQ"),
                song(2, "dQw4w9WgXcR"),
                song(3, "dQw4w9WgXcS"),
                song(4, "dQw4w9WgXcT"),
                song(5, "dQw4w9WgXcU"),
            ),
        ) { false }
        val outcomes = LibraryMissingRedownloadPlanner
            .countOutcomes(
                plan.items,
                listOf(
                    ShareDownloadOutcome.QUEUED,
                    ShareDownloadOutcome.WAITING_WIFI,
                    ShareDownloadOutcome.ALREADY_QUEUED,
                    ShareDownloadOutcome.NOT_STARTED,
                    // 5th unanswered: counts not started.
                ),
            )
        assertEquals(1, outcomes.queued)
        assertEquals(1, outcomes.held)
        assertEquals(1, outcomes.already)
        assertEquals(2, outcomes.notStarted)
        assertEquals(setOf(1L, 2L, 3L), outcomes.acceptedSongIds)
        assertEquals(
            setOf(4L, 5L, 9L),
            LibraryMissingRedownloadPlanner
                .remainingSelection(
                    setOf(1L, 2L, 3L, 4L, 5L, 9L),
                    outcomes.acceptedSongIds,
                ),
        )
    }

    // ---- 2. Queue truth: podcast ----

    @Test
    fun capHeldEpisodeGetsCardAndCount() {
        val jobs = PodcastQueueJobs.fromEpisodes(
            listOf(
                episode(
                    "a",
                    PodcastDownloadStatus.NOT_DOWNLOADED,
                    capHeld = true,
                ),
                episode(
                    "b",
                    PodcastDownloadStatus.NOT_DOWNLOADED,
                ),
                episode("c", PodcastDownloadStatus.QUEUED),
            ),
        )
        assertEquals(listOf("a", "c"), jobs.map { it.id })
        assertEquals(
            PodcastQueueJobs.Kind.CAP_HELD, jobs[0].kind,
        )
        assertTrue(jobs[0].isWaiting)
        assertTrue(jobs[0].cancelClearsMarkerOnly)
        assertFalse(jobs[0].canDownloadNowAnyway)
        assertNull(jobs[0].position)
        val counts = PodcastQueueJobs.counts(jobs)
        assertEquals(1, counts.capHeld)
        assertEquals(1, counts.waiting)
        assertEquals(2, counts.total)
        assertEquals(2, counts.unknownSize)
    }

    @Test
    fun staleCapHeldMarkerOnOtherStatusMakesNoCard() {
        val jobs = PodcastQueueJobs.fromEpisodes(
            listOf(
                episode(
                    "a",
                    PodcastDownloadStatus.DOWNLOADED,
                    capHeld = true,
                ),
                episode(
                    "b",
                    PodcastDownloadStatus.FAILED,
                    capHeld = true,
                ),
            ),
        )
        assertEquals(listOf("b"), jobs.map { it.id })
        assertEquals(
            PodcastQueueJobs.Kind.FAILED, jobs[0].kind,
        )
    }

    @Test
    fun cancelCapHeldClearsMarkerOnly() {
        val episodes = listOf(
            episode(
                "a",
                PodcastDownloadStatus.NOT_DOWNLOADED,
                capHeld = true,
                fileName = "a.part",
                sizeBytes = 123L,
            ),
            episode("b", PodcastDownloadStatus.QUEUED),
        )
        val after = PodcastQueueJobs.cancelCapHeld(episodes, "a")
        assertFalse(after[0].capHeld)
        assertEquals(
            PodcastDownloadStatus.NOT_DOWNLOADED,
            after[0].status,
        )
        assertEquals("a.part", after[0].fileName)
        assertEquals(123L, after[0].sizeBytes)
        assertEquals(episodes[1], after[1])
        // Never dequeues real work.
        assertEquals(
            episodes,
            PodcastQueueJobs.cancelCapHeld(episodes, "b"),
        )
    }

    @Test
    fun dismissOneFailedKeepsPartialAndOthers() {
        val episodes = listOf(
            episode(
                "a",
                PodcastDownloadStatus.FAILED,
                fileName = "a.part",
                sizeBytes = 456L,
            ),
            episode(
                "b",
                PodcastDownloadStatus.FAILED,
                fileName = "b.part",
            ),
            episode("c", PodcastDownloadStatus.QUEUED),
        )
        val after = PodcastQueueJobs.dismissFailed(episodes, "a")
        assertEquals(
            PodcastDownloadStatus.NOT_DOWNLOADED,
            after[0].status,
        )
        assertEquals("a.part", after[0].fileName)
        assertEquals(456L, after[0].sizeBytes)
        assertEquals(
            PodcastDownloadStatus.FAILED, after[1].status,
        )
        assertEquals(episodes[2], after[2])
    }

    @Test
    fun dismissAllFailedOnlyTouchesFailed() {
        val episodes = listOf(
            episode("a", PodcastDownloadStatus.FAILED),
            episode(
                "b",
                PodcastDownloadStatus.NOT_DOWNLOADED,
                capHeld = true,
            ),
            episode("c", PodcastDownloadStatus.FAILED),
            episode("d", PodcastDownloadStatus.DOWNLOADING),
        )
        val after = PodcastQueueJobs.dismissFailed(episodes)
        assertEquals(
            listOf(
                PodcastDownloadStatus.NOT_DOWNLOADED,
                PodcastDownloadStatus.NOT_DOWNLOADED,
                PodcastDownloadStatus.NOT_DOWNLOADED,
                PodcastDownloadStatus.DOWNLOADING,
            ),
            after.map { it.status },
        )
        assertTrue(after[1].capHeld)
    }

    // ---- 2. Queue truth: move-to-front ----

    private fun queueJob(
        url: String,
        category: ContentCategory?,
        status: DownloadQueue.JobStatus =
            DownloadQueue.JobStatus.QUEUED,
        retryWaiting: Boolean = false,
        options: String? = null,
    ) = DownloadQueueUx.Job(
        owner = "youtube",
        url = url,
        status = status,
        category = category,
        options = options,
        retryWaiting = retryWaiting,
    )

    @Test
    fun moveToFrontPairExactOnly() {
        val jobs = listOf(
            queueJob("https://y/1", ContentCategory.SONGS),
            queueJob("https://y/1", ContentCategory.NAAT),
        )
        val target = DownloadQueueUx.moveToFrontTarget(
            jobs, "youtube", "https://y/1",
            ContentCategory.NAAT, null,
        )
        assertEquals(ContentCategory.NAAT, target?.category)
        assertNull(
            DownloadQueueUx.moveToFrontTarget(
                jobs, "youtube", "https://y/1",
                ContentCategory.QAWWALI, null,
            ),
        )
        assertNull(
            DownloadQueueUx.moveToFrontTarget(
                jobs, "facebook", "https://y/1",
                ContentCategory.NAAT, null,
            ),
        )
    }

    @Test
    fun moveToFrontExcludesRetryWaitingAndActive() {
        val backoff = queueJob(
            "https://y/2", ContentCategory.SONGS,
            retryWaiting = true,
        )
        val active = queueJob(
            "https://y/3", ContentCategory.SONGS,
            status = DownloadQueue.JobStatus.ACTIVE,
        )
        assertFalse(DownloadQueueUx.canMoveToFront(backoff))
        assertFalse(DownloadQueueUx.canMoveToFront(active))
        assertNull(
            DownloadQueueUx.moveToFrontTarget(
                listOf(backoff), "youtube", "https://y/2",
                ContentCategory.SONGS, null,
            ),
        )
        assertTrue(
            DownloadQueueUx.canMoveToFront(
                queueJob("https://y/4", ContentCategory.SONGS),
            ),
        )
    }

    // ---- 3. Held reason + age, codec v4 ----

    @Test
    fun heldV4RoundTripsGateAgeAndGrant() {
        val job = DownloadQueueUx.PendingJob(
            owner = "youtube",
            url = "https://y/1?x=|pipe",
            category = ContentCategory.NAAT,
            options = "AUDIO:BEST",
            gateOverride = true,
            gateOverrideAtMs = 111L,
            heldGate = DownloadQueueUx.HeldGate.WIFI,
            heldAtMs = 222L,
        )
        val encoded = DownloadQueueUx.encodeHeld(listOf(job))
        assertTrue(encoded.startsWith("v4|"))
        assertEquals(
            listOf(job),
            DownloadQueueUx.decodePending(encoded),
        )
    }

    @Test
    fun heldV3AndLegacyLinesStillDecode() {
        val v3 = "v3|youtube|NAAT|AUDIO:BEST|1|111|https://y/1"
        val decodedV3 = DownloadQueueUx.decodePending(v3)
        assertEquals(1, decodedV3.size)
        assertTrue(decodedV3[0].gateOverride)
        assertNull(decodedV3[0].heldGate)
        assertEquals(0L, decodedV3[0].heldAtMs)

        val legacy = "youtube|https://y/2"
        val decodedLegacy =
            DownloadQueueUx.decodePending(legacy)
        assertEquals(1, decodedLegacy.size)
        assertEquals("https://y/2", decodedLegacy[0].url)
        assertNull(decodedLegacy[0].heldGate)

        val plain = "youtube|SONGS|https://y/3"
        assertEquals(
            ContentCategory.SONGS,
            DownloadQueueUx.decodePending(plain)[0].category,
        )
    }

    @Test
    fun heldPlainLineStaysByteIdenticalWithoutHeldTruth() {
        val job = DownloadQueueUx.PendingJob(
            "youtube", "https://y/1", ContentCategory.SONGS,
        )
        assertEquals(
            "youtube|SONGS|https://y/1",
            DownloadQueueUx.encodePending(listOf(job)),
        )
    }

    @Test
    fun heldUnknownGateTokenKeepsJobLosesReasonOnly() {
        val line =
            "v4|youtube|NAAT||0|0|BOGUS|222|https://y/1"
        val decoded = DownloadQueueUx.decodePending(line)
        assertEquals(1, decoded.size)
        assertNull(decoded[0].heldGate)
        assertEquals(222L, decoded[0].heldAtMs)
        assertEquals(ContentCategory.NAAT, decoded[0].category)
    }

    @Test
    fun addHeldStampsAgeAndResaveKeepsFirstHeldSince() {
        val job = DownloadQueueUx.PendingJob(
            "youtube", "https://y/1", ContentCategory.NAAT,
            heldGate = DownloadQueueUx.HeldGate.BUDGET,
        )
        var saved = DownloadQueueUx.addHeld("", job, nowMs = 1000L)
        var decoded = DownloadQueueUx.decodePending(saved)
        assertEquals(1000L, decoded[0].heldAtMs)
        assertEquals(
            DownloadQueueUx.HeldGate.BUDGET,
            decoded[0].heldGate,
        )
        // Re-save later must not reset the waiting age.
        saved = DownloadQueueUx.addHeld(saved, job, nowMs = 9000L)
        decoded = DownloadQueueUx.decodePending(saved)
        assertEquals(1, decoded.size)
        assertEquals(1000L, decoded[0].heldAtMs)
    }

    @Test
    fun heldAgeBucketsAndUnknown() {
        val now = 10L * 24 * 60 * 60 * 1000
        assertNull(DownloadQueueUx.heldAge(now, 0L))
        assertEquals(
            DownloadQueueUx.HeldAge.JustNow,
            DownloadQueueUx.heldAge(now, now - 30_000L),
        )
        assertEquals(
            DownloadQueueUx.HeldAge.Minutes(5L),
            DownloadQueueUx.heldAge(now, now - 5 * 60_000L),
        )
        assertEquals(
            DownloadQueueUx.HeldAge.HoursMinutes(2L, 5L),
            DownloadQueueUx.heldAge(
                now, now - (125 * 60_000L),
            ),
        )
        assertEquals(
            DownloadQueueUx.HeldAge.DaysHours(3L, 4L),
            DownloadQueueUx.heldAge(
                now, now - (76 * 60 * 60_000L),
            ),
        )
        // Far future-dated: no age claim.
        assertNull(
            DownloadQueueUx.heldAge(now, now + 60 * 60_000L),
        )
    }

    @Test
    fun heldGateFromBlockMapping() {
        assertEquals(
            DownloadQueueUx.HeldGate.WIFI,
            DownloadQueueUx.HeldGate.fromBlock(
                DownloadGatePolicy.Block.WIFI,
            ),
        )
        assertEquals(
            DownloadQueueUx.HeldGate.BUDGET,
            DownloadQueueUx.HeldGate.fromBlock(
                DownloadGatePolicy.Block.BUDGET,
            ),
        )
        assertEquals(
            DownloadQueueUx.HeldGate.SCHEDULE,
            DownloadQueueUx.HeldGate.fromBlock(
                DownloadGatePolicy.Block.SCHEDULE,
            ),
        )
    }

    // ---- 4. Updater truth ----

    @Test
    fun manualActionNamesExactRoute() {
        assertEquals(
            UpdateManualAction.INSTALL_KEPT_FILE,
            UpdateTruthPolicy.manualAction(
                keptFileExists = true,
                hasTrustedRelease = true,
            ),
        )
        assertEquals(
            UpdateManualAction.OPEN_DOWNLOAD_LINK,
            UpdateTruthPolicy.manualAction(
                keptFileExists = false,
                hasTrustedRelease = true,
            ),
        )
        assertEquals(
            UpdateManualAction.RECHECK,
            UpdateTruthPolicy.manualAction(
                keptFileExists = false,
                hasTrustedRelease = false,
            ),
        )
    }

    @Test
    fun manualButtonHiddenWhenRetryDuplicates() {
        // Kept file: Retry installs it too — hide manual.
        assertFalse(
            UpdateTruthPolicy.showManualButton(
                keptFileExists = true,
                hasTrustedRelease = true,
            ),
        )
        // Nothing trusted: Retry rechecks too — hide.
        assertFalse(
            UpdateTruthPolicy.showManualButton(
                keptFileExists = false,
                hasTrustedRelease = false,
            ),
        )
        // Browser link differs from in-app retry — show.
        assertTrue(
            UpdateTruthPolicy.showManualButton(
                keptFileExists = false,
                hasTrustedRelease = true,
            ),
        )
        assertTrue(
            UpdateTruthPolicy.manualDuplicatesRetry(
                UpdateManualAction.INSTALL_KEPT_FILE,
                UpdateDownloadPolicy.RetryAction.INSTALL_KEPT,
            ),
        )
        assertFalse(
            UpdateTruthPolicy.manualDuplicatesRetry(
                UpdateManualAction.OPEN_DOWNLOAD_LINK,
                UpdateDownloadPolicy.RetryAction.DOWNLOAD,
            ),
        )
    }

    @Test
    fun scrubVersionNeverKeepsPathOrUrl() {
        assertEquals(
            "4.36",
            UpdateTruthPolicy.scrubVersion("4.36"),
        )
        val scrubbed = UpdateTruthPolicy.scrubVersion(
            "/data/user/0/app/files/update.apk",
        )
        assertFalse(scrubbed.contains('/'))
        assertTrue(scrubbed.length <= 24)
        assertEquals(
            "",
            UpdateTruthPolicy.scrubVersion(":// ?#"),
        )
    }
}
